package dev.kira.app

import dev.kira.app.di.KiraRuntime
import dev.kira.core.database.storeDispatcher
import dev.kira.core.logging.KiraLog
import dev.kira.core.logging.LogCategory
import dev.kira.core.logging.LogLevel
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.QuietHoursPolicy
import dev.kira.integrations.daemon.DaemonPairingUri
import dev.kira.integrations.daemon.DaemonReleaseInfo
import dev.kira.integrations.daemon.SshBootstrapOptions
import dev.kira.integrations.daemon.SshConnectionSpec
import dev.kira.security.secrets.SecretRef
import dev.kira.ui.machines.DaemonLanHostUi
import dev.kira.ui.machines.DaemonSetupUiState
import dev.kira.ui.machines.DaemonSshAuthKind
import dev.kira.ui.machines.DaemonSshFingerprintUi
import dev.kira.ui.machines.DaemonSshInstallInput
import dev.kira.ui.machines.DaemonTailscaleInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.concurrent.Volatile

internal const val BUILTIN_DEFAULT_PUSH_RELAY_URL = "https://kira-push-relay.abdofahmymr14.workers.dev"
private const val PUSH_REGISTER_DEDUPE_TTL_MS = 6L * 60L * 60L * 1_000L

/**
 * Coordinates Kira Daemon setup, SSH host probing/installation, Tailscale & URL pairing, LAN scanning,
 * daemon refresh/self-update/removal, and E2EE remote push-token registration with paired daemons.
 */
internal class DaemonPairingCoordinator(
    private val controller: KiraAppController,
) {
    private val nativePushRegisterMutex = Mutex()
    private val pushSyncMutex = Mutex()
    private val lastSyncedDaemonPush = mutableMapOf<String, Pair<String, Long>>()
    private var lastRegisteredNativePushTuple: Pair<String, Long>? = null

    @Volatile
    private var latestDaemonRelease: DaemonReleaseInfo? = null
    @Volatile
    private var lastDaemonReleaseCheckMs: Long = 0L
    private val updatingDaemonIds = mutableSetOf<String>()
    private val reconnectingDaemonIds = mutableSetOf<String>()
    private val daemonUpdateMessages = mutableMapOf<String, String>()

    private data class PendingNativePushToken(
        val platform: String,
        val token: String,
        val sandbox: Boolean,
        val appId: String,
    )

    private var pendingNativePushToken: PendingNativePushToken? = null
    private var pendingNativePushFailure: String? = null

    @Volatile
    internal var lastPushTestStatus: String? = null

    internal val latestReleaseVersion: String?
        get() = latestDaemonRelease?.version

    internal fun statusSnapshots(): Triple<Set<String>, Set<String>, Map<String, String>> =
        controller.draftLock.withLock {
            Triple(updatingDaemonIds.toSet(), reconnectingDaemonIds.toSet(), daemonUpdateMessages.toMap())
        }

    internal fun replayPendingNativePushEvents() {
        controller.draftLock.withLock { pendingNativePushToken }?.let { tok ->
            onRemotePushToken(tok.platform, tok.token, tok.sandbox, tok.appId)
        }
        controller.draftLock.withLock {
            val err = pendingNativePushFailure
            pendingNativePushFailure = null
            err
        }?.let { reason ->
            onRemotePushRegistrationFailed(reason)
        }
    }

    internal fun customPushRelayUrl(rt: KiraRuntime): String {
        val raw = rt.store.settings.get("push.relay_url")?.trim().orEmpty()
        if (raw.equals("off", ignoreCase = true) || raw.equals("none", ignoreCase = true)) return ""
        return raw.trimEnd('/')
    }

    internal fun effectivePushRelayUrl(rt: KiraRuntime): String {
        val raw = rt.store.settings.get("push.relay_url")?.trim().orEmpty()
        if (raw.equals("off", ignoreCase = true) || raw.equals("none", ignoreCase = true)) return ""
        return raw.trimEnd('/').ifEmpty { BUILTIN_DEFAULT_PUSH_RELAY_URL }
    }

    /** Called by iOS APNs / Android FCM delegate when a native remote push device token is minted. */
    fun onRemotePushToken(platform: String, token: String, sandbox: Boolean, appId: String) {
        val cleanToken = token.trim()
        if (cleanToken.isEmpty()) return
        controller.draftLock.withLock {
            pendingNativePushToken = PendingNativePushToken(platform, cleanToken, sandbox, appId)
        }
        controller.scope.launch {
            val rt = controller.runtime ?: return@launch
            val (relayUrl, redactLockScreen) = withContext(storeDispatcher) {
                rt.store.settings.putQuiet("push.native_status", "registered:$platform:${if (sandbox) "sandbox" else "prod"}")
                val url = effectivePushRelayUrl(rt)
                val redact = QuietHoursPolicy.parseBoolFlag(rt.store.settings.get("notif.redact_lock_screen"), default = false)
                url to redact
            }
            if (relayUrl.isBlank()) {
                rt.syncPushExtensionState(null, null, null, redactLockScreen)
                controller.refreshAll()
                return@launch
            }
            registerNativeTokenWithRelayAndDaemons(rt, platform, cleanToken, sandbox, appId, relayUrl, redactLockScreen)
            controller.refreshAll()
        }
    }

    private suspend fun registerNativeTokenWithRelayAndDaemons(
        rt: KiraRuntime,
        platform: String,
        cleanToken: String,
        sandbox: Boolean,
        appId: String,
        relayUrl: String,
        redactLockScreen: Boolean,
        force: Boolean = false,
    ) {
        val nativeTuple = "$platform|$cleanToken|$sandbox|$appId|$relayUrl"
        val kid = "k1"
        val (pushHandle, keyBytes, keyB64) = nativePushRegisterMutex.withLock {
            val nowMs = rt.clock.nowMillis()
            val existingHandle = withContext(storeDispatcher) {
                rt.store.settings.get("push_handle")?.trim().orEmpty()
            }
            val skipRelayRegister = !force && existingHandle.isNotEmpty() && pushSyncMutex.withLock {
                val prev = lastRegisteredNativePushTuple
                prev != null && prev.first == nativeTuple && (nowMs - prev.second) in 0L until PUSH_REGISTER_DEDUPE_TTL_MS
            }
            val keyRef = SecretRef("push.e2ee.$kid")
            val loadedKey = runCatchingCancellable { rt.secrets.get(keyRef) }.getOrNull()
                ?.takeIf { it.size == 32 }
                ?: dev.kira.core.common.SecureRandomSource.random.nextBytes(32).also { generated ->
                    runCatchingCancellable { rt.secrets.put(keyRef, generated) }
                }
            @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
            val encodedKey = kotlin.io.encoding.Base64.encode(loadedKey)
            val handle = if (skipRelayRegister) {
                existingHandle
            } else {
                val origin = dev.kira.security.net.Origin.parse(relayUrl) ?: return
                rt.policy.replaceForPurposes(
                    setOf(dev.kira.security.net.EgressPurpose.PUSH_RELAY),
                    listOf(
                        dev.kira.security.net.AllowedDestination(
                            origin = origin,
                            purposes = setOf(dev.kira.security.net.EgressPurpose.PUSH_RELAY),
                            allowCleartext = origin.host == "127.0.0.1" || origin.host == "localhost",
                            label = "Kira Push Relay",
                        ),
                    ),
                )
                val transport = dev.kira.domain.notifications.RelayPushTransport(
                    egress = rt.broker,
                    relayBaseUrl = relayUrl,
                    clock = rt.clock,
                )
                val kind = if (platform.equals("fcm", ignoreCase = true)) {
                    dev.kira.domain.notifications.PushTransportKind.FCM
                } else {
                    dev.kira.domain.notifications.PushTransportKind.APNS
                }
                val reg = when (
                    val r = transport.register(
                        kind = kind,
                        platformToken = cleanToken,
                        appId = appId,
                        keyId = kid,
                        sandbox = sandbox,
                    )
                ) {
                    is Outcome.Success -> r.value
                    is Outcome.Failure -> {
                        val detail = r.error.detail ?: r.error.messageKey
                        rt.logs.log(LogLevel.WARN, "push", "push relay register failed: $detail")
                        KiraLog.w(LogCategory.NET, "Push", "push relay register failed: $detail")
                        return
                    }
                }
                withContext(storeDispatcher) {
                    rt.store.settings.putQuiet("push_handle", reg.endpointOrHandle)
                }
                pushSyncMutex.withLock {
                    lastRegisteredNativePushTuple = nativeTuple to rt.clock.nowMillis()
                }
                reg.endpointOrHandle
            }
            Triple(handle, loadedKey, encodedKey)
        }
        rt.syncPushExtensionState(pushHandle, kid, keyBytes, redactLockScreen)
        syncDaemonPushRegistrations(rt, relayUrl, pushHandle, kid, keyB64, force = force)
    }

    /** Saves an optional self-hosted Push Relay override (empty resets to built-in default) and immediately syncs paired daemons. */
    fun setPushRelayUrl(rawUrl: String) {
        val clean = rawUrl.trim().trimEnd('/')
        controller.scope.launch {
            val rt = controller.runtime ?: return@launch
            val (effectiveUrl, redact) = withContext(storeDispatcher) {
                if (clean.isEmpty() || clean.equals(BUILTIN_DEFAULT_PUSH_RELAY_URL, ignoreCase = true)) {
                    rt.store.settings.delete("push.relay_url")
                } else {
                    rt.store.settings.put("push.relay_url", clean)
                }
                effectivePushRelayUrl(rt) to QuietHoursPolicy.parseBoolFlag(rt.store.settings.get("notif.redact_lock_screen"), default = false)
            }
            lastPushTestStatus = if (clean.isEmpty() || clean.equals(BUILTIN_DEFAULT_PUSH_RELAY_URL, ignoreCase = true)) {
                "Using built-in Kira Push Relay."
            } else {
                "Custom push relay saved."
            }
            if (effectiveUrl.isNotEmpty()) {
                val tok = controller.draftLock.withLock { pendingNativePushToken }
                if (tok != null) {
                    registerNativeTokenWithRelayAndDaemons(rt, tok.platform, tok.token, tok.sandbox, tok.appId, effectiveUrl, redact, force = true)
                } else {
                    syncDaemonPushRegistrationsFromSaved(rt, force = true)
                }
            }
            controller.refreshAll()
        }
    }

    /** Controls whether lock-screen APNs/NSE & local reminder alerts hide details until unlocked. */
    fun setRedactLockScreen(enabled: Boolean) {
        controller.scope.launch {
            val rt = controller.runtime ?: return@launch
            val handle = withContext(storeDispatcher) {
                rt.store.settings.put("notif.redact_lock_screen", if (enabled) "1" else "0")
                rt.store.settings.get("push_handle")?.trim().orEmpty().ifBlank { null }
            }
            val keyBytes = runCatchingCancellable { rt.secrets.get(SecretRef("push.e2ee.k1")) }.getOrNull()
            rt.syncPushExtensionState(handle, "k1", keyBytes, enabled)
            runCatchingCancellable { rt.notificationReconciler.reconcile() }
            runCatchingCancellable { syncDaemonPushRegistrationsFromSaved(rt, force = true) }
            controller.refreshAll()
        }
    }

    /** Switches reminder & scheduled alert sound between 6s ringtone chime (`"ringtone"`) and `"standard"`. */
    fun setReminderSoundStyle(style: String) {
        val normalized = dev.kira.domain.notifications.ReminderSoundStyle.fromWire(style).wire
        controller.scope.launch {
            val rt = controller.runtime ?: return@launch
            withContext(storeDispatcher) {
                rt.store.settings.put(QuietHoursPolicy.KEY_REMINDER_SOUND, normalized)
            }
            runCatchingCancellable { rt.notificationReconciler.reconcile() }
            runCatchingCancellable { syncDaemonPushRegistrationsFromSaved(rt, force = true) }
            controller.refreshAll()
        }
    }

    /** Sends an end-to-end closed-app test push via the first paired daemon's `push.notify` RPC. */
    fun sendTestDaemonPush() {
        controller.scope.launch {
            val rt = controller.runtime ?: return@launch
            val daemon = withContext(storeDispatcher) {
                rt.store.daemons.list().firstOrNull { it.enabled != 0L }
            }
            if (daemon == null) {
                lastPushTestStatus = "No enabled daemon paired."
                controller.refreshAll()
                return@launch
            }
            val sel = controller.conversationSelection.value
            when (
                val res = rt.daemonClient.sendPushNotification(
                    daemonId = daemon.id,
                    kind = "turn.completed",
                    title = "Kira Push Verification",
                    body = "Closed-app E2EE push from ${daemon.label} is working.",
                    spaceId = sel.spaceId?.value,
                    chatId = sel.chatId?.value,
                    forceImmediate = true,
                )
            ) {
                is Outcome.Success -> {
                    val delivered = res.value["delivered"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                    val subs = res.value["subscriptions"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                    lastPushTestStatus = "Test push sent ($delivered/$subs subscriptions delivered)."
                }
                is Outcome.Failure -> {
                    val msg = res.error.detail ?: res.error.messageKey
                    lastPushTestStatus = "Test push failed: $msg"
                    KiraLog.w(LogCategory.NET, "Push", "test push failed: $msg")
                }
            }
            controller.refreshAll()
        }
    }

    /** Records push event IDs already shown (e.g. by APNs/NSE while closed) so reopen catch-up doesn't double-notify. */
    fun recordSeenPushEventIds(ids: Set<String>) {
        if (ids.isEmpty()) return
        controller.scope.launch {
            recordSeenPushEventIdsNow(ids)
        }
    }

    /** Synchronously persists delivered push event IDs before any daemon event poll can fire a duplicate alert. */
    suspend fun recordSeenPushEventIdsNow(ids: Set<String>) {
        val clean = ids.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return
        val rt = controller.runtime ?: return
        withContext(storeDispatcher) {
            val existing = dev.kira.domain.notifications.PushEventDedupe.parseSeenIds(
                rt.store.settings.get("push.seen_event_ids"),
            )
            var changed = false
            for (id in clean) {
                if (existing.add(id)) changed = true
                if (id.startsWith("daemon:") && existing.add("daemon-event:" + id.removePrefix("daemon:"))) {
                    changed = true
                }
            }
            if (changed) {
                rt.store.settings.putQuiet(
                    "push.seen_event_ids",
                    dev.kira.domain.notifications.PushEventDedupe.encodeSeenIds(existing),
                )
            }
        }
    }

    /**
     * Decrypts a raw `kira-push-v1` E2EE envelope inside the app (fallback when an iOS Notification Service
     * Extension wasn't provisioned or on background wake), records its `eventId` for reopen deduplication,
     * and returns its `kira://` deep link if valid.
     */
    suspend fun decryptRemotePushEnvelope(envelopeB64: String): String? {
        val rt = controller.runtime ?: return null
        val pushHandle = withContext(storeDispatcher) {
            rt.store.settings.get("push_handle")?.trim().orEmpty()
        }
        if (pushHandle.isEmpty()) return null
        val decoded = when (val d = dev.kira.domain.notifications.EncryptedPushEnvelope.decodeEnvelopeBase64(envelopeB64)) {
            is Outcome.Success -> d.value
            is Outcome.Failure -> return null
        }
        val keyBytes = runCatchingCancellable { rt.secrets.get(SecretRef("push.e2ee.${decoded.kid}")) }.getOrNull()
            ?.takeIf { it.size == 32 }
            ?: return null
        val payload = when (
            val opened = dev.kira.domain.notifications.EncryptedPushEnvelope.open(decoded, keyBytes, pushHandle)
        ) {
            is Outcome.Success -> opened.value
            is Outcome.Failure -> return null
        }
        val seenIds = buildSet {
            payload.eventId?.takeIf { it.isNotBlank() }?.let(::add)
            if (!payload.daemonNodeId.isNullOrBlank() && payload.seq != null) {
                add(dev.kira.domain.notifications.PushEventDedupe.canonicalDaemonEventId(payload.daemonNodeId!!, payload.seq!!))
            }
        }
        if (seenIds.isNotEmpty()) {
            recordSeenPushEventIdsNow(seenIds)
        }
        return payload.deepLink.takeIf { it.startsWith("kira://") }
    }

    /** Records graceful fallback to BGAppRefreshTask / JobScheduler when APNs/FCM entitlement is absent (e.g. local dev signing). */
    fun onRemotePushRegistrationFailed(reason: String) {
        val short = reason.trim().take(120)
        if (controller.runtime == null) {
            controller.draftLock.withLock { pendingNativePushFailure = short }
        }
        controller.scope.launch {
            val rt = controller.runtime ?: return@launch
            withContext(storeDispatcher) {
                rt.store.settings.putQuiet("push.native_status", "fallback_bg_refresh:$short")
            }
            rt.logs.log(LogLevel.INFO, "push", "remote push unavailable ($short); BGAppRefreshTask catch-up active")
            KiraLog.w(LogCategory.NET, "Push", "remote push registration failed: $short")
            controller.refreshAll()
        }
    }

    /** Invoked by iOS silent/background push wake to pull paired daemon events immediately even while app is backgrounded. */
    suspend fun pollDaemonsForBackgroundWake(): Boolean {
        val rt = controller.runtime ?: return false
        runCatchingCancellable { rt.daemonClient.reconnectTunnels() }
        val delivered = runCatchingCancellable { controller.pollDaemonEventsOnce(rt) }.getOrDefault(0)
        if (delivered > 0) controller.refreshAll()
        return delivered > 0
    }

    internal suspend fun syncDaemonPushRegistrationsFromSaved(rt: KiraRuntime, force: Boolean = false) {
        val (relayUrl, pushHandle, redact) = withContext(storeDispatcher) {
            Triple(
                effectivePushRelayUrl(rt),
                rt.store.settings.get("push_handle")?.trim().orEmpty(),
                QuietHoursPolicy.parseBoolFlag(rt.store.settings.get("notif.redact_lock_screen"), default = false),
            )
        }
        if (relayUrl.isEmpty()) return
        if (pushHandle.isEmpty()) {
            val tok = controller.draftLock.withLock { pendingNativePushToken } ?: return
            registerNativeTokenWithRelayAndDaemons(rt, tok.platform, tok.token, tok.sandbox, tok.appId, relayUrl, redact, force = force)
            return
        }
        val kid = "k1"
        val keyBytes = runCatchingCancellable { rt.secrets.get(SecretRef("push.e2ee.$kid")) }.getOrNull()
            ?.takeIf { it.size == 32 } ?: return
        rt.syncPushExtensionState(pushHandle, kid, keyBytes, redact)
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        val keyB64 = kotlin.io.encoding.Base64.encode(keyBytes)
        syncDaemonPushRegistrations(rt, relayUrl, pushHandle, kid, keyB64, force = force)
    }

    private suspend fun syncDaemonPushRegistrations(
        rt: KiraRuntime,
        relayUrl: String,
        pushHandle: String,
        kid: String,
        keyB64: String,
        force: Boolean = false,
    ) = pushSyncMutex.withLock {
        val (daemons, redactLockScreen, soundName) = withContext(storeDispatcher) {
            val policy = QuietHoursPolicy.loadFrom(rt.store)
            val sound = if (policy.reminderSoundStyle == dev.kira.domain.notifications.ReminderSoundStyle.RINGTONE) {
                QuietHoursPolicy.RINGTONE_IOS_SOUND
            } else {
                "default"
            }
            Triple(rt.store.daemons.list().filter { it.enabled != 0L }, policy.redactOnLockScreen, sound)
        }
        val fingerprint = "$relayUrl|$pushHandle|$kid|$redactLockScreen|$soundName|${dev.kira.security.crypto.Sha256.hex(keyB64)}"
        val nowMs = rt.clock.nowMillis()
        for (daemon in daemons) {
            if (!force) {
                val prev = lastSyncedDaemonPush[daemon.id]
                if (prev != null && prev.first == fingerprint && (nowMs - prev.second) in 0L until PUSH_REGISTER_DEDUPE_TTL_MS) {
                    continue
                }
            }
            val result = runCatchingCancellable {
                rt.daemonClient.registerPushSubscription(
                    daemonId = daemon.id,
                    relayUrl = relayUrl,
                    pushHandle = pushHandle,
                    kid = kid,
                    keyBase64 = keyB64,
                    redactLockScreen = redactLockScreen,
                    sound = soundName,
                )
            }
            result.onSuccess { outcome ->
                if (outcome is Outcome.Success) {
                    lastSyncedDaemonPush[daemon.id] = fingerprint to rt.clock.nowMillis()
                }
            }.onFailure { err ->
                KiraLog.w(LogCategory.NET, "Push", "daemon push.register failed for ${daemon.id}: ${err::class.simpleName}")
            }
        }
    }

    fun openDaemonSetup() {
        val rt = controller.runtime ?: return
        val customRelay = rt.daemonClient.customDefaultRelayUrl().orEmpty()
        controller._ui.update {
            it.copy(
                daemonSetup = DaemonSetupUiState(
                    sshSupported = rt.daemonSshBootstrap.nativeSshSupported,
                    relayUrl = customRelay,
                    curlCommand = dev.kira.integrations.daemon.DaemonInstallSnippets.oneLineCurlCommand(
                        relayUrl = customRelay.takeIf { r -> r.isNotBlank() },
                    ),
                ),
            )
        }
    }

    fun setDaemonDefaultRelayUrl(rawUrl: String) {
        val rt = controller.runtime ?: return
        val trimmed = rawUrl.trim()
        val effectiveOverride = trimmed.takeIf {
            it.isNotEmpty() && !it.equals(dev.kira.integrations.daemon.KiraDaemonClient.BUILTIN_DEFAULT_RELAY_URL, ignoreCase = true)
        }
        rt.daemonClient.setDefaultRelayUrl(effectiveOverride)
        controller._ui.update { s ->
            s.copy(
                daemonSetup = s.daemonSetup?.copy(
                    relayUrl = effectiveOverride.orEmpty(),
                    curlCommand = dev.kira.integrations.daemon.DaemonInstallSnippets.oneLineCurlCommand(
                        relayUrl = effectiveOverride,
                    ),
                ),
            )
        }
    }

    fun dismissDaemonSetup() {
        controller._ui.update { s -> if (s.daemonSetup?.busy == true) s else s.copy(daemonSetup = null) }
    }

    fun probeDaemonSshHostKey(host: String, port: Int) {
        val rt = controller.runtime ?: return
        if (controller._ui.value.daemonSetup?.busy == true) return
        controller._ui.update { s -> s.copy(daemonSetup = s.daemonSetup?.copy(busy = true, errorMessage = null, statusMessage = null)) }
        controller.scope.launch {
            when (val res = rt.daemonSshBootstrap.probeHostKey(host, port)) {
                is Outcome.Success -> {
                    val info = res.value
                    controller._ui.update { s ->
                        s.copy(
                            daemonSetup = s.daemonSetup?.copy(
                                busy = false,
                                probedHostKey = DaemonSshFingerprintUi(
                                    host = info.host,
                                    port = info.port,
                                    algorithm = info.algorithm,
                                    sha256Fingerprint = info.sha256Fingerprint,
                                ),
                            ),
                        )
                    }
                }
                is Outcome.Failure -> {
                    controller._ui.update { s ->
                        s.copy(
                            daemonSetup = s.daemonSetup?.copy(
                                busy = false,
                                errorMessage = res.error.detail ?: res.error.messageKey,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun installDaemonViaSsh(input: DaemonSshInstallInput) {
        val rt = controller.runtime ?: return
        if (controller._ui.value.daemonSetup?.busy == true) return
        controller._ui.update { s -> s.copy(daemonSetup = s.daemonSetup?.copy(busy = true, errorMessage = null, statusMessage = "Installing & starting kira-daemon…")) }
        controller.scope.launch {
            val spec = SshConnectionSpec(
                host = input.host.trim(),
                port = input.port,
                username = input.username.trim(),
                expectedHostKeySha256 = input.confirmedHostKeySha256.trim(),
                password = if (input.authKind == DaemonSshAuthKind.PASSWORD) input.password else null,
                privateKeyPem = if (input.authKind == DaemonSshAuthKind.SSH_KEY) input.privateKeyPem else null,
            )
            val configuredRelay = rt.daemonClient.defaultRelayUrl()
            val res = rt.daemonSshBootstrap.installAndPair(
                spec = spec,
                options = SshBootstrapOptions(relayUrl = configuredRelay),
                onStage = { stage ->
                    val label = when (stage) {
                        dev.kira.integrations.daemon.SshBootstrapStage.PROBING_HOST_KEY -> "Verifying SSH host key…"
                        dev.kira.integrations.daemon.SshBootstrapStage.INSTALLING_DAEMON -> "Installing & starting kira-daemon…"
                        dev.kira.integrations.daemon.SshBootstrapStage.CLAIMING_PAIRING -> "Pairing securely…"
                        dev.kira.integrations.daemon.SshBootstrapStage.COMPLETED -> "Connected!"
                    }
                    controller._ui.update { s -> s.copy(daemonSetup = s.daemonSetup?.copy(statusMessage = label)) }
                },
            )
            when (res) {
                is Outcome.Success -> {
                    val persisted = withContext(storeDispatcher) { rt.store.daemons.get(res.value.daemon.id) != null }
                    rt.syncAllDestinations()
                    if (persisted) {
                        syncDaemonPushRegistrationsFromSaved(rt, force = true)
                    }
                    controller.refreshAll()
                    if (persisted) {
                        controller._ui.update { s -> s.copy(daemonSetup = null) }
                    } else {
                        controller._ui.update { s ->
                            s.copy(
                                daemonSetup = s.daemonSetup?.copy(
                                    busy = false,
                                    errorMessage = "Pairing succeeded but the daemon record could not be saved locally. Please retry.",
                                ),
                            )
                        }
                    }
                }
                is Outcome.Failure -> {
                    controller._ui.update { s ->
                        s.copy(
                            daemonSetup = s.daemonSetup?.copy(
                                busy = false,
                                errorMessage = res.error.detail ?: res.error.messageKey,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun connectDaemonTailscale(input: DaemonTailscaleInput) {
        val raw = input.nonceOrPairingUrl.trim()
        val parsed = DaemonPairingUri.parse(raw)
        if (parsed != null) {
            val host = input.host.trim()
            val updated = if (host.isNotBlank()) {
                val base = if (host.startsWith("http://") || host.startsWith("https://")) host else "https://$host:${input.port}"
                parsed.copy(
                    endpointUrl = base.trimEnd('/'),
                    label = input.label.trim().ifBlank { parsed.label },
                )
            } else {
                parsed.copy(label = input.label.trim().ifBlank { parsed.label })
            }
            claimParsedDaemonPairing(updated)
        } else {
            controller._ui.update { s ->
                s.copy(
                    daemonSetup = s.daemonSetup?.copy(
                        errorMessage = "Paste the full kira://pair?... URL printed by kira-daemon init --bootstrap-json",
                    ),
                )
            }
        }
    }

    fun claimDaemonPairingUrl(rawUrl: String) {
        val rt = controller.runtime
        val parsed = DaemonPairingUri.parse(rawUrl)
        if (parsed == null) {
            controller._ui.update { s ->
                s.copy(daemonSetup = s.daemonSetup?.copy(errorMessage = "Invalid kira://pair URL"))
            }
            return
        }
        val effective = if (parsed.relayUrl.isNullOrBlank()) {
            val fallbackRelay = rt?.daemonClient?.defaultRelayUrl()
            if (!fallbackRelay.isNullOrBlank()) parsed.copy(relayUrl = fallbackRelay) else parsed
        } else {
            parsed
        }
        claimParsedDaemonPairing(effective)
    }

    private fun claimParsedDaemonPairing(uri: DaemonPairingUri) {
        val rt = controller.runtime ?: return
        if (controller._ui.value.daemonSetup?.busy == true) return
        controller._ui.update { s -> s.copy(daemonSetup = s.daemonSetup?.copy(busy = true, errorMessage = null, statusMessage = "Pairing securely…")) }
        controller.scope.launch {
            when (val res = rt.daemonClient.claimPairing(uri)) {
                is Outcome.Success -> {
                    val persisted = withContext(storeDispatcher) { rt.store.daemons.get(res.value.id) != null }
                    rt.syncAllDestinations()
                    if (persisted) {
                        syncDaemonPushRegistrationsFromSaved(rt, force = true)
                    }
                    controller.refreshAll()
                    if (persisted) {
                        controller._ui.update { s -> s.copy(daemonSetup = null) }
                    } else {
                        controller._ui.update { s ->
                            s.copy(
                                daemonSetup = s.daemonSetup?.copy(
                                    busy = false,
                                    errorMessage = "Pairing succeeded but the daemon record could not be saved locally.",
                                ),
                            )
                        }
                    }
                }
                is Outcome.Failure -> {
                    controller._ui.update { s ->
                        s.copy(
                            daemonSetup = s.daemonSetup?.copy(
                                busy = false,
                                errorMessage = res.error.detail ?: res.error.messageKey,
                            ),
                        )
                    }
                }
            }
        }
    }

    fun refreshDaemon(daemonId: String) {
        val rt = controller.runtime ?: return
        val started = controller.draftLock.withLock { reconnectingDaemonIds.add(daemonId) }
        if (!started) return
        controller.scope.launch(Dispatchers.Default) {
            controller.refreshAll()
            try {
                val res = rt.daemonClient.forceReconnect(daemonId)
                if (res is Outcome.Success) {
                    runCatchingCancellable { syncDaemonPushRegistrationsFromSaved(rt, force = true) }
                    runCatchingCancellable { controller.pollDaemonEventsOnce(rt) }
                    if (rt.clock.nowMillis() - lastDaemonReleaseCheckMs > 15L * 60_000L) {
                        runCatchingCancellable { checkLatestDaemonReleaseInternal(rt, daemonId, reportUpToDate = false) }
                    }
                }
            } finally {
                controller.draftLock.withLock { reconnectingDaemonIds.remove(daemonId) }
                controller.refreshAll()
            }
        }
    }

    /** Updates rotated SSH credentials and/or persistent Kira Link Relay URL for a paired daemon and reconnects. */
    fun updateDaemonConnection(
        daemonId: String,
        sshUsername: String? = null,
        sshPassword: String? = null,
        relayUrl: String? = null,
    ) {
        val rt = controller.runtime ?: return
        val started = controller.draftLock.withLock { reconnectingDaemonIds.add(daemonId) }
        if (!started) return
        controller.scope.launch(Dispatchers.Default) {
            controller.refreshAll()
            try {
                val res = rt.daemonClient.updateConnectionCredentials(
                    daemonId = daemonId,
                    sshUsername = sshUsername,
                    sshPassword = sshPassword,
                    relayUrl = relayUrl,
                )
                if (res is Outcome.Success) {
                    rt.syncAllDestinations()
                    runCatchingCancellable { syncDaemonPushRegistrationsFromSaved(rt, force = true) }
                    runCatchingCancellable { controller.pollDaemonEventsOnce(rt) }
                }
            } finally {
                controller.draftLock.withLock { reconnectingDaemonIds.remove(daemonId) }
                controller.refreshAll()
            }
        }
    }

    /** Checks GitHub Releases for a newer official `kira-daemon` binary and updates the daemon card badge. */
    fun checkDaemonUpdate(daemonId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            checkLatestDaemonReleaseInternal(rt, daemonId, reportUpToDate = true)
            controller.refreshAll()
        }
    }

    private suspend fun checkLatestDaemonReleaseInternal(
        rt: KiraRuntime,
        daemonId: String,
        reportUpToDate: Boolean,
    ) {
        lastDaemonReleaseCheckMs = rt.clock.nowMillis()
        when (val res = rt.daemonClient.fetchLatestRelease()) {
            is Outcome.Success -> {
                latestDaemonRelease = res.value
                val row = rt.store.daemons.get(daemonId)
                val newer = row != null && dev.kira.integrations.daemon.KiraDaemonClient.isNewerVersion(res.value.version, row.version)
                controller.draftLock.withLock {
                    if (newer) {
                        daemonUpdateMessages.remove(daemonId)
                    } else if (reportUpToDate) {
                        daemonUpdateMessages[daemonId] = "up_to_date"
                    }
                }
            }
            is Outcome.Failure -> if (reportUpToDate) {
                controller.draftLock.withLock {
                    daemonUpdateMessages[daemonId] = res.error.detail?.take(120) ?: "Couldn't check for updates."
                }
            }
        }
    }

    /** Triggers signed in-place `daemon.self_update` over direct HTTPS or Kira Link Relay, then auto-reconnects. */
    fun selfUpdateDaemon(daemonId: String) {
        val rt = controller.runtime ?: return
        val alreadyRunning = controller.draftLock.withLock { !updatingDaemonIds.add(daemonId) }
        if (alreadyRunning) return
        controller.scope.launch {
            controller.draftLock.withLock { daemonUpdateMessages.remove(daemonId) }
            controller.refreshAll()
            try {
                val currentRow = withContext(storeDispatcher) { rt.store.daemons.get(daemonId) }
                val cachedRelease = latestDaemonRelease
                if (
                    currentRow != null &&
                    cachedRelease != null &&
                    !dev.kira.integrations.daemon.KiraDaemonClient.isNewerVersion(cachedRelease.version, currentRow.version)
                ) {
                    controller.draftLock.withLock {
                        daemonUpdateMessages[daemonId] = "up_to_date"
                    }
                    return@launch
                }
                val targetTag = cachedRelease?.tag
                when (val res = rt.daemonClient.selfUpdate(daemonId, targetTag)) {
                    is Outcome.Success -> {
                        val obj = res.value
                        val alreadyLatest = obj["alreadyLatest"]?.jsonPrimitive?.contentOrNull == "true"
                        val toVer = obj["to"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        if (alreadyLatest) {
                            controller.draftLock.withLock { daemonUpdateMessages[daemonId] = "up_to_date" }
                        } else {
                            delay(1_500L)
                            var reconnectedVer = toVer
                            for (attempt in 0 until 6) {
                                when (val h = rt.daemonClient.health(daemonId)) {
                                    is Outcome.Success -> {
                                        reconnectedVer = h.value.version.ifBlank { toVer }
                                        break
                                    }
                                    is Outcome.Failure -> delay(1_500L)
                                }
                            }
                            controller.draftLock.withLock {
                                daemonUpdateMessages[daemonId] = if (reconnectedVer.isNotBlank()) "updated:$reconnectedVer" else "up_to_date"
                            }
                        }
                    }
                    is Outcome.Failure -> {
                        val detail = res.error.detail.orEmpty()
                        val msg = when {
                            detail.contains("method_not_found", ignoreCase = true) ||
                                detail.contains("unknown RPC", ignoreCase = true) -> "manual_upgrade"
                            detail.contains("release_key_missing", ignoreCase = true) ||
                                detail.contains("release_pubkey_hex", ignoreCase = true) ->
                                "Signed OTA updates are disabled on this CI/source build (no release signing key configured on daemon)."
                            else -> detail.take(140).ifBlank { "Update failed." }
                        }
                        controller.draftLock.withLock { daemonUpdateMessages[daemonId] = msg }
                    }
                }
            } finally {
                controller.draftLock.withLock { updatingDaemonIds.remove(daemonId) }
                controller.refreshAll()
            }
        }
    }

    fun removeDaemon(daemonId: String) {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            rt.daemonClient.disconnectTunnel(daemonId, clearSavedConfig = true)
            withContext(storeDispatcher) { rt.store.daemons.delete(daemonId) }
            controller.refreshAll()
        }
    }

    fun scanDaemonLan() {
        val rt = controller.runtime ?: return
        controller.scope.launch {
            val existing = withContext(storeDispatcher) {
                rt.store.daemons.list().map { d ->
                    DaemonLanHostUi(
                        nodeId = d.id,
                        label = d.label,
                        endpointUrl = d.endpoint_url,
                        version = d.version,
                        spkiPrefix = d.spki_sha256.take(16),
                    )
                }
            }
            controller._ui.update { s -> s.copy(daemonSetup = s.daemonSetup?.copy(discoveredHosts = existing)) }
        }
    }

    fun selectDaemonLanHost(host: DaemonLanHostUi) {
        controller._ui.update { s ->
            s.copy(
                daemonSetup = s.daemonSetup?.copy(
                    statusMessage = "Selected ${host.label} (${host.endpointUrl}) — paste its kira://pair URL to pair.",
                ),
            )
        }
    }
}
