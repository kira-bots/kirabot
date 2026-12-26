package dev.kira.app

import dev.kira.app.di.PlatformServices
import dev.kira.core.common.KiraClock
import dev.kira.core.database.FileBlobStorage
import dev.kira.core.database.JvmEncryptedDriverFactory
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.security.secrets.SecretStore
import dev.kira.security.secrets.UserPresenceVault
import dev.kira.domain.notifications.BackgroundJobKind
import dev.kira.domain.notifications.BackgroundSchedulerPort
import dev.kira.domain.notifications.CalendarEventDto
import dev.kira.domain.notifications.CalendarPort
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification
import dev.kira.domain.voice.AudioIOPort
import dev.kira.domain.voice.AudioRoute
import dev.kira.domain.voice.PcmFrame
import dev.kira.security.oauth.OAuthBrowser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.File

/** Real encrypted JVM store in [directory] with inert OS adapters, for app-level tests. */
fun testPlatform(
    directory: File,
    secrets: SecretStore,
    userPresence: UserPresenceVault = UserPresenceVault.Unsupported,
    clock: KiraClock = KiraClock.System,
    audio: AudioIOPort = InertAudio,
    oauthBrowser: OAuthBrowser = OAuthBrowser.Unsupported,
    notifier: LocalNotifierPort = InertNotifier,
    calendar: CalendarPort = NoCalendar,
) = PlatformServices(
    driverFactory = JvmEncryptedDriverFactory(directory),
    secrets = secrets,
    blobs = FileBlobStorage(File(directory, "blobs")),
    notifier = notifier,
    backgroundScheduler = object : BackgroundSchedulerPort {
        override suspend fun schedulePeriodic(kind: BackgroundJobKind, intervalMinutes: Long) = Outcome.Success(Unit)
        override suspend fun cancel(kind: BackgroundJobKind) {}
    },
    calendar = calendar,
    audio = audio,
    userPresence = userPresence,
    clock = clock,
    appVersion = "test",
    oauthBrowser = oauthBrowser,
)

/** A device without calendar access. */
object NoCalendar : CalendarPort {
    override val isSupported = false
    override suspend fun readEvents(fromEpochMillis: Long, toEpochMillis: Long): Outcome<List<CalendarEventDto>> =
        Outcome.Failure(KiraError.Policy("unsupported"))
}

/** No microphone and no speaker. */
object InertAudio : AudioIOPort {
    override val route = MutableStateFlow(AudioRoute.SYSTEM_DEFAULT)
    override val micActive = MutableStateFlow(false)
    override fun startCapture(sampleRateHz: Int) = emptyFlow<PcmFrame>()
    override suspend fun playPcm(frame: PcmFrame) {}
    override fun stopPlaybackNow() {}
    override fun stopCapture() {}
}

/** Notifications are allowed and every schedule is accepted. */
object InertNotifier : LocalNotifierPort {
    override suspend fun permissionState() = NotificationPermissionState.GRANTED
    override suspend fun replaceScheduled(items: List<ScheduledOsNotification>) = Outcome.Success(items.size)
    override suspend fun cancelAll() {}
}
