package dev.kira.app

import dev.kira.app.di.processKiraControllerOrNull
import dev.kira.security.secrets.SecretRef
import dev.kira.domain.notifications.QuietHoursPolicy
import dev.kira.security.keystore.KeychainSecretStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationAction
import platform.UserNotifications.UNNotificationCategory
import platform.UserNotifications.UNNotificationCategoryOptionCustomDismissAction
import platform.UserNotifications.UNNotificationDefaultActionIdentifier
import platform.UserNotifications.UNNotificationDismissActionIdentifier
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNTextInputNotificationAction
import platform.UserNotifications.UNTextInputNotificationResponse
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

private const val DEFAULT_APP_GROUP_ID = "group.dev.kira.app"
private const val PUSH_KEYCHAIN_SERVICE = "dev.kira.push.keys"
private const val PUSH_HANDLE_DEFAULTS_KEY = "kira.push.handle"
private const val SEEN_EVENT_IDS_DEFAULTS_KEY = "kira.push.seen_event_ids"
private const val REDACT_LOCK_SCREEN_DEFAULTS_KEY = "notif.redact_lock_screen"

private const val ACTION_SNOOZE_15M = "KIRA_SNOOZE_15M"
private const val ACTION_SNOOZE_1H = "KIRA_SNOOZE_1H"
private const val ACTION_SNOOZE_CUSTOM = "KIRA_SNOOZE_CUSTOM"
private const val ACTION_MARK_DONE = "KIRA_MARK_DONE"

private val iosPushScope = CoroutineScope(
    SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> },
)

private val pushKeychainStore by lazy {
    val accessGroup = (NSBundle.mainBundle.objectForInfoDictionaryKey("KiraKeychainAccessGroup") as? String)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    KeychainSecretStore(service = PUSH_KEYCHAIN_SERVICE, accessGroup = accessGroup)
}

private fun sharedPushDefaults(): NSUserDefaults {
    val configuredGroup = (NSBundle.mainBundle.objectForInfoDictionaryKey("KiraAppGroupIdentifier") as? String)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: DEFAULT_APP_GROUP_ID
    return NSUserDefaults(suiteName = configuredGroup) ?: NSUserDefaults.standardUserDefaults
}

/**
 * Mirrors the active push handle, lock-screen redaction preference, and ChaCha20 key into the shared
 * App Group UserDefaults and Keychain (`dev.kira.push.keys`) so `KiraNotificationService` can decrypt
 * `kira-push-v1` alerts while Kira is force-closed/terminated.
 */
internal fun syncIosPushExtensionState(
    pushHandle: String?,
    kid: String?,
    keyBytes: ByteArray?,
    redactLockScreen: Boolean,
) {
    runCatching {
        val defaults = sharedPushDefaults()
        defaults.setBool(redactLockScreen, forKey = REDACT_LOCK_SCREEN_DEFAULTS_KEY)
        val cleanHandle = pushHandle?.trim().orEmpty()
        if (cleanHandle.isNotEmpty()) {
            defaults.setObject(cleanHandle, forKey = PUSH_HANDLE_DEFAULTS_KEY)
        }
        defaults.synchronize()
    }

    val cleanKid = kid?.trim().orEmpty()
    if (cleanKid.isNotEmpty() && keyBytes != null && keyBytes.size == 32) {
        val copy = keyBytes.copyOf()
        iosPushScope.launch {
            try {
                runCatching { pushKeychainStore.put(SecretRef(cleanKid), copy) }
            } finally {
                copy.fill(0)
            }
        }
    }
}

/**
 * Persists a delivered/tapped remote push `eventId` synchronously into BOTH the shared App Group defaults
 * and `standardUserDefaults` so cold-start launches (before Koin finishes booting) or builds without an App
 * Group entitlement never lose the deduplication watermark.
 */
internal fun persistIosSeenPushEventId(eventId: String) {
    val clean = eventId.trim()
    if (clean.isEmpty()) return
    val canonicalIds = buildList {
        add(clean)
        if (clean.startsWith("daemon:")) {
            add("daemon-event:" + clean.removePrefix("daemon:"))
        }
    }
    listOf(sharedPushDefaults(), NSUserDefaults.standardUserDefaults).distinct().forEach { defaults ->
        runCatching {
            val existing = defaults.stringForKey(SEEN_EVENT_IDS_DEFAULTS_KEY).orEmpty()
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toMutableList()
            for (cid in canonicalIds) {
                existing.removeAll { it == cid }
                existing.add(cid)
            }
            val trimmed = if (existing.size > 256) existing.takeLast(256) else existing
            defaults.setObject(trimmed.joinToString("\n"), forKey = SEEN_EVENT_IDS_DEFAULTS_KEY)
            defaults.synchronize()
        }
    }
}

/**
 * Reads and clears any `eventId` entries written by `KiraNotificationService`, `didReceiveRemoteNotification`,
 * or `UNUserNotificationCenterDelegate` while the app was closed so reopen catch-up updates chat history
 * without re-firing duplicate local notifications.
 */
internal fun drainIosSeenPushEventIds(): Set<String> = runCatching {
    buildSet {
        listOf(sharedPushDefaults(), NSUserDefaults.standardUserDefaults).distinct().forEach { defaults ->
            val raw = defaults.stringForKey(SEEN_EVENT_IDS_DEFAULTS_KEY).orEmpty()
            if (raw.isNotBlank()) {
                defaults.removeObjectForKey(SEEN_EVENT_IDS_DEFAULTS_KEY)
                defaults.synchronize()
                raw.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .forEach { evId ->
                        add(evId)
                        if (evId.startsWith("daemon:")) {
                            add("daemon-event:" + evId.removePrefix("daemon:"))
                        }
                    }
            }
        }
    }
}.getOrDefault(emptySet())

/**
 * Kira's [UNUserNotificationCenter] delegate. Without one, iOS drops a reminder that comes due while Kira is open,
 * and a tapped reminder only opens the app. Supports interactive Snooze 15m, Snooze 1h, Custom Snooze (text input),
 * and Mark Done directly from the lock screen, plus local (`deep_link`) and remote APNs/NSE deep links.
 */
private class KiraNotificationDelegate : NSObject(), UNUserNotificationCenterDelegateProtocol {
    val tappedLinks = MutableStateFlow<String?>(null)
    private val presentLock = dev.kira.core.common.SimpleLock()
    private val presentedEventIds = mutableListOf<String>()

    private fun claimPresentOnce(eventId: String?): Boolean {
        val clean = eventId?.trim().orEmpty()
        if (clean.isEmpty()) return true
        val canonical = if (clean.startsWith("daemon-event:")) {
            "daemon:" + clean.removePrefix("daemon-event:")
        } else {
            clean
        }
        return presentLock.withLock {
            if (canonical in presentedEventIds) {
                false
            } else {
                presentedEventIds += canonical
                if (presentedEventIds.size > 256) {
                    presentedEventIds.removeAt(0)
                }
                true
            }
        }
    }

    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        willPresentNotification: UNNotification,
        withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
    ) {
        val reqId = willPresentNotification.request.identifier.trim()
        val info = willPresentNotification.request.content.userInfo
        val eventId = (info["kira_event_id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: reqId.takeIf { it.startsWith("daemon:") || it.startsWith("daemon-event:") }
        if (eventId != null) {
            persistIosSeenPushEventId(eventId)
            processKiraControllerOrNull()?.recordSeenPushEventIds(setOf(eventId))
        }
        if (!claimPresentOnce(eventId)) {
            withCompletionHandler(0uL)
            return
        }
        val link = (info["deep_link"] as? String)?.trim()
            ?: (info["kira_deep_link"] as? String)?.trim()
        val chatId = (info["kira_chat_id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: link?.takeIf { it.startsWith("kira://chat/") }
                ?.removePrefix("kira://chat/")
                ?.substringBefore("?")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val kind = (info["kira_kind"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: willPresentNotification.request.content.categoryIdentifier.trim()
        val kindLower = kind.lowercase()
        val titleLower = willPresentNotification.request.content.title.lowercase()
        val isHitlApproval = "approval" in kindLower ||
            "hitl" in kindLower ||
            "permission" in kindLower ||
            kindLower == "effect_completed" ||
            kindLower == "effect_failed" ||
            "approval needed" in titleLower
        val appIsActive = platform.UIKit.UIApplication.sharedApplication.applicationState ==
            platform.UIKit.UIApplicationState.UIApplicationStateActive
        if (appIsActive && isHitlApproval) {
            // Section 1.1: NEVER fire OS banner/sound notifications for HITL permission requests while Kira is active in foreground!
            withCompletionHandler(0uL)
            return
        }
        val suppress = processKiraControllerOrNull()?.shouldSuppressForegroundBanner(
            eventId = eventId,
            chatId = chatId,
            kind = kind,
        ) == true
        if (suppress) {
            withCompletionHandler(0uL)
            return
        }
        withCompletionHandler(UNNotificationPresentationOptionBanner or UNNotificationPresentationOptionList or UNNotificationPresentationOptionSound)
    }

    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        didReceiveNotificationResponse: UNNotificationResponse,
        withCompletionHandler: () -> Unit,
    ) {
        val info = didReceiveNotificationResponse.notification.request.content.userInfo
        val seenEventId = (info["kira_event_id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        if (seenEventId != null) {
            persistIosSeenPushEventId(seenEventId)
            processKiraControllerOrNull()?.recordSeenPushEventIds(setOf(seenEventId))
        }

        val actionId = didReceiveNotificationResponse.actionIdentifier
        val link = (info["deep_link"] as? String)?.trim()?.takeIf { it.startsWith("kira://") }
            ?: (info["kira_deep_link"] as? String)?.trim()?.takeIf { it.startsWith("kira://") }
        val reminderId = (info["reminder_id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: link?.takeIf { it.startsWith("kira://reminders/") }
                ?.removePrefix("kira://reminders/")
                ?.substringBefore("?")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        if (reminderId != null && actionId in setOf(ACTION_SNOOZE_15M, ACTION_SNOOZE_1H, ACTION_SNOOZE_CUSTOM, ACTION_MARK_DONE)) {
            val userText = (didReceiveNotificationResponse as? UNTextInputNotificationResponse)?.userText?.trim().orEmpty()
            CoroutineScope(Dispatchers.Default).launch {
                runCatching {
                    val ctrl = processKiraControllerOrNull()
                    if (ctrl != null) {
                        when (actionId) {
                            ACTION_SNOOZE_15M -> ctrl.snoozeReminderSync(reminderId, 15L)
                            ACTION_SNOOZE_1H -> ctrl.snoozeReminderSync(reminderId, 60L)
                            ACTION_SNOOZE_CUSTOM -> {
                                val mins = QuietHoursPolicy.parseSnoozeMinutes(userText) ?: 15L
                                ctrl.snoozeReminderSync(reminderId, mins)
                            }
                            ACTION_MARK_DONE -> ctrl.markReminderDoneSync(reminderId)
                        }
                    } else {
                        val fallbackLink = when (actionId) {
                            ACTION_SNOOZE_15M -> "kira://reminders/$reminderId?action=snooze&minutes=15"
                            ACTION_SNOOZE_1H -> "kira://reminders/$reminderId?action=snooze&minutes=60"
                            ACTION_SNOOZE_CUSTOM -> {
                                val mins = QuietHoursPolicy.parseSnoozeMinutes(userText) ?: 15L
                                "kira://reminders/$reminderId?action=snooze&minutes=$mins"
                            }
                            ACTION_MARK_DONE -> "kira://reminders/$reminderId?action=done"
                            else -> null
                        }
                        if (fallbackLink != null) publishIosDeepLink(fallbackLink)
                    }
                }
                dispatch_async(dispatch_get_main_queue()) {
                    withCompletionHandler()
                }
            }
            return
        }

        if (actionId == UNNotificationDismissActionIdentifier) {
            withCompletionHandler()
            return
        }

        if (actionId == UNNotificationDefaultActionIdentifier || link != null) {
            if (link != null) {
                publishIosDeepLink(link)
            } else {
                val envelopeB64 = (info["kira_e2ee"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                if (envelopeB64 != null) {
                    CoroutineScope(Dispatchers.Default).launch {
                        val resolved = processKiraControllerOrNull()?.decryptRemotePushEnvelope(envelopeB64)
                        if (!resolved.isNullOrBlank() && resolved.startsWith("kira://")) {
                            publishIosDeepLink(resolved)
                        } else {
                            publishIosDeepLink("kira://home")
                        }
                        dispatch_async(dispatch_get_main_queue()) {
                            withCompletionHandler()
                        }
                    }
                    return
                }
            }
        }
        withCompletionHandler()
    }
}

private fun registerNotificationCategories(center: UNUserNotificationCenter) {
    val snooze15 = UNNotificationAction.actionWithIdentifier(
        identifier = ACTION_SNOOZE_15M,
        title = "Snooze 15 min",
        options = 0uL,
    )
    val snooze60 = UNNotificationAction.actionWithIdentifier(
        identifier = ACTION_SNOOZE_1H,
        title = "Snooze 1 hour",
        options = 0uL,
    )
    val snoozeCustom = UNTextInputNotificationAction.actionWithIdentifier(
        identifier = ACTION_SNOOZE_CUSTOM,
        title = "Custom Snooze…",
        options = 0uL,
        textInputButtonTitle = "Snooze",
        textInputPlaceholder = "Minutes (e.g. 30 or 2h)",
    )
    val markDone = UNNotificationAction.actionWithIdentifier(
        identifier = ACTION_MARK_DONE,
        title = "Mark Done",
        options = 0uL,
    )
    val actions = listOf(snooze15, snooze60, snoozeCustom, markDone)
    val primaryCat = UNNotificationCategory.categoryWithIdentifier(
        identifier = QuietHoursPolicy.REMINDER_CATEGORY,
        actions = actions,
        intentIdentifiers = emptyList<Any>(),
        options = UNNotificationCategoryOptionCustomDismissAction,
    )
    val legacyCat = UNNotificationCategory.categoryWithIdentifier(
        identifier = "reminder",
        actions = actions,
        intentIdentifiers = emptyList<Any>(),
        options = UNNotificationCategoryOptionCustomDismissAction,
    )
    center.setNotificationCategories(setOf(primaryCat, legacyCat))
}

/** The center holds its delegate weakly, so this reference keeps it alive for the process. */
private val notificationDelegate = KiraNotificationDelegate()

private val deepLinkQueueLock = dev.kira.core.common.SimpleLock()
private var iosSceneActive: Boolean = false
private val pendingIosDeepLinks = mutableListOf<String>()

private fun isIosApplicationActive(): Boolean =
    iosSceneActive && UIApplication.sharedApplication.applicationState == UIApplicationState.UIApplicationStateActive

internal fun setIosSceneActive(active: Boolean) {
    deepLinkQueueLock.withLock { iosSceneActive = active }
}

/** Flushes buffered notification-tap deep links strictly AFTER the iOS scene reaches `.active` and ComposeRoot mounts. */
internal fun flushPendingIosDeepLinks() {
    val queued = deepLinkQueueLock.withLock {
        if (!isIosApplicationActive() || pendingIosDeepLinks.isEmpty()) {
            emptyList()
        } else {
            pendingIosDeepLinks.toList().also { pendingIosDeepLinks.clear() }
        }
    }
    if (queued.isEmpty()) return
    dispatch_async(dispatch_get_main_queue()) {
        if (!isIosApplicationActive()) {
            deepLinkQueueLock.withLock { pendingIosDeepLinks.addAll(0, queued) }
            return@dispatch_async
        }
        val latest = queued.lastOrNull() ?: return@dispatch_async
        notificationDelegate.tappedLinks.value = null
        notificationDelegate.tappedLinks.value = latest
    }
}

/** Deep links from tapped notifications and `kira://` URL launches, for [KiraApp]'s `deepLinks`. */
internal val notificationDeepLinks: StateFlow<String?> get() = notificationDelegate.tappedLinks

/**
 * Routes an inbound `kira://` URL scheme launch (e.g. `kira://voice/start`, `kira://chat/new`) into [KiraApp].
 * When invoked while iOS is `.background` or `.inactive` (e.g., tapping a notification while suspended),
 * buffers the link until `UIApplicationDidBecomeActiveNotification` + post-rebuild main-runloop tick so
 * Compose/Skia Metal NEVER renders into an unactivated/purged surface.
 */
internal fun publishIosDeepLink(url: String): Boolean {
    val clean = url.trim()
    if (!clean.startsWith("kira://", ignoreCase = true)) return false
    val emitNow = deepLinkQueueLock.withLock {
        if (isIosApplicationActive()) {
            true
        } else {
            pendingIosDeepLinks.removeAll { it == clean }
            pendingIosDeepLinks += clean
            if (pendingIosDeepLinks.size > 16) pendingIosDeepLinks.removeAt(0)
            false
        }
    }
    if (emitNow) {
        dispatch_async(dispatch_get_main_queue()) {
            // Reset to null first so repeated launches of the same deep link (e.g. kira://chat/new) still re-trigger StateFlow.
            notificationDelegate.tappedLinks.value = null
            notificationDelegate.tappedLinks.value = clean
        }
    }
    return true
}

/**
 * Installs the delegate and rich interactive reminder categories. The SwiftUI host calls this from its `init`,
 * before launch finishes, so a tap or lock-screen Snooze/Done action that cold-starts Kira is delivered too.
 */
@Suppress("unused")
fun installNotificationHandling() {
    val center = UNUserNotificationCenter.currentNotificationCenter()
    center.delegate = notificationDelegate
    registerNotificationCategories(center)
    dev.kira.platform.background.IosBackgroundScheduler.registerLaunchHandlers()
}
