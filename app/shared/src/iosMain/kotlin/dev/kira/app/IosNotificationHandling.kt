package dev.kira.app

import dev.kira.app.di.processKiraControllerOrNull
import dev.kira.core.secrets.SecretRef
import dev.kira.platform.keystore.KeychainSecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

private const val DEFAULT_APP_GROUP_ID = "group.dev.kira.app"
private const val PUSH_KEYCHAIN_SERVICE = "dev.kira.push.keys"
private const val PUSH_HANDLE_DEFAULTS_KEY = "kira.push.handle"
private const val SEEN_EVENT_IDS_DEFAULTS_KEY = "kira.push.seen_event_ids"
private const val REDACT_LOCK_SCREEN_DEFAULTS_KEY = "notif.redact_lock_screen"

private val pushKeychainStore by lazy { KeychainSecretStore(service = PUSH_KEYCHAIN_SERVICE) }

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
        CoroutineScope(Dispatchers.Default).launch {
            runCatching { pushKeychainStore.put(SecretRef(cleanKid), copy) }
        }
    }
}

/**
 * Reads and clears any `eventId` entries written by `KiraNotificationService` while the app was closed
 * so reopen catch-up updates chat history without re-firing duplicate local notifications.
 */
internal fun drainIosSeenPushEventIds(): Set<String> = runCatching {
    val defaults = sharedPushDefaults()
    val raw = defaults.stringForKey(SEEN_EVENT_IDS_DEFAULTS_KEY).orEmpty()
    if (raw.isBlank()) return@runCatching emptySet()
    defaults.removeObjectForKey(SEEN_EVENT_IDS_DEFAULTS_KEY)
    defaults.synchronize()
    raw.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()
}.getOrDefault(emptySet())

/**
 * Kira's [UNUserNotificationCenter] delegate. Without one, iOS drops a reminder that comes due while Kira is open,
 * and a tapped reminder only opens the app. Android opens the Inbox (`KiraReminderReceiver.EXTRA_DEEP_LINK`). This
 * delegate shows notifications as banners while Kira is open, supports both local (`deep_link`) and remote APNs/NSE
 * (`kira_deep_link` / encrypted `kira_e2ee`) taps, and records seen event IDs for reopen deduplication.
 */
private class KiraNotificationDelegate : NSObject(), UNUserNotificationCenterDelegateProtocol {
    val tappedLinks = MutableStateFlow<String?>(null)

    override fun userNotificationCenter(
        center: UNUserNotificationCenter,
        willPresentNotification: UNNotification,
        withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
    ) {
        val info = willPresentNotification.request.content.userInfo
        (info["kira_event_id"] as? String)?.takeIf { it.isNotBlank() }?.let { eventId ->
            processKiraControllerOrNull()?.recordSeenPushEventIds(setOf(eventId))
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
            processKiraControllerOrNull()?.recordSeenPushEventIds(setOf(seenEventId))
        }
        val link = (info["deep_link"] as? String)?.trim()?.takeIf { it.startsWith("kira://") }
            ?: (info["kira_deep_link"] as? String)?.trim()?.takeIf { it.startsWith("kira://") }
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
                }
            }
        }
        withCompletionHandler()
    }
}

/** The center holds its delegate weakly, so this reference keeps it alive for the process. */
private val notificationDelegate = KiraNotificationDelegate()

/** Deep links from tapped notifications and `kira://` URL launches, for [KiraApp]'s `deepLinks`. */
internal val notificationDeepLinks: StateFlow<String?> get() = notificationDelegate.tappedLinks

/** Routes an inbound `kira://` URL scheme launch (e.g. `kira://voice/start`, `kira://chat/new`) into [KiraApp]. */
internal fun publishIosDeepLink(url: String): Boolean {
    val clean = url.trim()
    if (!clean.startsWith("kira://", ignoreCase = true)) return false
    // Reset to null first so repeated launches of the same deep link (e.g. kira://chat/new) still re-trigger StateFlow.
    notificationDelegate.tappedLinks.value = null
    notificationDelegate.tappedLinks.value = clean
    return true
}

/**
 * Installs the delegate. The SwiftUI host calls this from its `init`, before launch finishes, so a tap that cold-starts
 * Kira is delivered too. [MainViewController] calls it again; installing twice is harmless.
 */
@Suppress("unused")
fun installNotificationHandling() {
    UNUserNotificationCenter.currentNotificationCenter().delegate = notificationDelegate
    dev.kira.platform.background.IosBackgroundScheduler.registerLaunchHandlers()
}
