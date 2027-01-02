package dev.kira.platform.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.UserManager
import dev.kira.core.common.SimpleLock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.NotificationPriority
import dev.kira.domain.notifications.QuietHoursPolicy
import dev.kira.domain.notifications.ScheduledOsNotification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** BroadcastReceiver invoked by [AlarmManager] when a scheduled Kira reminder fires (T-R1-NOTIF-01, Issue #10). */
class KiraReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Kira reminder"
        val body = intent.getStringExtra(EXTRA_BODY) ?: "Open Kira to view details"
        val deepLink = intent.getStringExtra(EXTRA_DEEP_LINK) ?: "kira://inbox"
        val id = intent.getIntExtra(EXTRA_NOTIF_ID, 1)
        val highPriority = intent.getBooleanExtra(EXTRA_HIGH_PRIORITY, true)
        val ringtoneSound = intent.getBooleanExtra(EXTRA_RINGTONE_SOUND, true)
        val publicVisibility = intent.getBooleanExtra(EXTRA_PUBLIC_VISIBILITY, false)

        // A fired alarm is no longer pending: a reboot must not arm it again.
        ArmedAlarms(context).remove(id)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureChannel(context, nm)

        // Kira's launcher activity, named explicitly: no activity declares a `kira://` intent filter, so an implicit
        // ACTION_VIEW intent would resolve to nothing and the tap would do nothing. The activity routes the link.
        val launch = launcherIntent(context).apply {
            putExtra(EXTRA_DEEP_LINK, deepLink)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            id,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val channelId = when {
            !highPriority -> CHANNEL_QUIET
            ringtoneSound -> CHANNEL_RINGTONE
            else -> CHANNEL_ID
        }
        val visibility = if (publicVisibility) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE
        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_kira_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setVisibility(visibility)
        if (deepLink.startsWith("kira://reminders/")) {
            val snooze15Intent = PendingIntent.getActivity(
                context,
                id xor ACTION_SNOOZE_MASK,
                launcherIntent(context).apply {
                    putExtra(EXTRA_DEEP_LINK, "$deepLink?action=snooze&minutes=15")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val customInput = RemoteInput.Builder(KiraReminderActionReceiver.KEY_CUSTOM_SNOOZE)
                .setLabel("Minutes (e.g. 30, 1h, 2h)")
                .setChoices(arrayOf("1h", "30m", "2h"))
                .build()
            val customReplyIntent = Intent(context, KiraReminderActionReceiver::class.java).apply {
                putExtra(EXTRA_DEEP_LINK, deepLink)
                putExtra(EXTRA_NOTIF_ID, id)
            }
            val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val customPending = PendingIntent.getBroadcast(
                context,
                id xor ACTION_CUSTOM_SNOOZE_MASK,
                customReplyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
            )
            val doneIntent = PendingIntent.getActivity(
                context,
                id xor ACTION_DONE_MASK,
                launcherIntent(context).apply {
                    putExtra(EXTRA_DEEP_LINK, "$deepLink?action=done")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(Notification.Action.Builder(null, "Snooze 15m", snooze15Intent).build())
            builder.addAction(
                Notification.Action.Builder(null, "Custom Snooze…", customPending)
                    .addRemoteInput(customInput)
                    .build(),
            )
            builder.addAction(Notification.Action.Builder(null, "Mark Done", doneIntent).build())
        }
        nm.notify(id, builder.build())
    }

    companion object {
        const val CHANNEL_ID = "kira_reminders"
        const val CHANNEL_RINGTONE = "kira_reminders_ringtone"
        const val CHANNEL_QUIET = "kira_quiet"
        private const val ACTION_SNOOZE_MASK = 0x5100
        private const val ACTION_DONE_MASK = 0x5200
        private const val ACTION_CUSTOM_SNOOZE_MASK = 0x5300

        /**
         * Kira's launcher activity as an explicit intent. A reminder can fire before the first unlock after a reboot,
         * and until then PackageManager hides components that are not direct-boot aware: getLaunchIntentForPackage
         * returned null, the notification carried an empty intent, and tapping it did nothing (found by the emulator
         * reboot check, 2026-12-01). The lookup therefore matches aware and unaware components alike.
         */
        internal fun launcherIntent(context: Context): Intent {
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { return it }
            val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
            val flags = PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE
            val matches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.queryIntentActivities(query, flags)
            }
            val activity = matches.firstOrNull()?.activityInfo ?: return query
            return Intent(query).setClassName(activity.packageName, activity.name)
        }
        const val EXTRA_TITLE = "kira.notif.title"
        const val EXTRA_BODY = "kira.notif.body"
        const val EXTRA_DEEP_LINK = "kira.notif.deep_link"
        const val EXTRA_NOTIF_ID = "kira.notif.id"
        const val EXTRA_HIGH_PRIORITY = "kira.notif.high_priority"
        const val EXTRA_RINGTONE_SOUND = "kira.notif.ringtone_sound"
        const val EXTRA_PUBLIC_VISIBILITY = "kira.notif.public_visibility"

        fun ensureChannel(context: Context, nm: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(CHANNEL_RINGTONE) == null) {
                    val soundUri = Uri.parse("android.resource://${context.packageName}/${R.raw.kira_chime}")
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_RINGTONE, "Kira Ringtone Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                            description = "Audible multi-chime reminders and scheduled alerts"
                            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                            setSound(soundUri, attrs)
                            enableVibration(true)
                            vibrationPattern = longArrayOf(0L, 350L, 180L, 350L, 180L, 500L)
                        },
                    )
                }
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "Kira Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                            description = "Standard local reminders and agent notifications"
                            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                        },
                    )
                }
                if (nm.getNotificationChannel(CHANNEL_QUIET) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_QUIET, "Kira Quiet Alerts", NotificationManager.IMPORTANCE_LOW).apply {
                            description = "Silent notifications delivered during Quiet Hours"
                            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                            setSound(null, null)
                            enableVibration(false)
                        },
                    )
                }
            }
        }
    }
}

/** Handles inline `RemoteInput` Custom Snooze responses directly from the Android notification shade. */
class KiraReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val deepLink = intent.getStringExtra(KiraReminderReceiver.EXTRA_DEEP_LINK) ?: return
        val notifId = intent.getIntExtra(KiraReminderReceiver.EXTRA_NOTIF_ID, -1)
        val rawInput = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CUSTOM_SNOOZE)?.toString().orEmpty()
        val minutes = QuietHoursPolicy.parseSnoozeMinutes(rawInput) ?: 15L
        if (notifId != -1) {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.cancel(notifId)
        }
        val launch = KiraReminderReceiver.launcherIntent(context).apply {
            putExtra(KiraReminderReceiver.EXTRA_DEEP_LINK, "$deepLink?action=snooze&minutes=$minutes")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        runCatching { context.startActivity(launch) }
    }

    companion object {
        const val KEY_CUSTOM_SNOOZE = "kira_custom_snooze_input"
    }
}

/**
 * Arms Kira's reminder alarms again after a reboot or an app update, which clear every alarm (T-R1-NOTIF-01). Only
 * what [ArmedAlarms] kept is available here (the encrypted store is not opened), so the notification uses the
 * redacted text, which is what Kira shows on the lock screen by default; opening Kira reconciles the full schedule.
 *
 * On a phone with a lock screen Android sends BOOT_COMPLETED only after the first unlock, so the receiver also takes
 * LOCKED_BOOT_COMPLETED and [ArmedAlarms] lives in device-protected storage. Until 2026-12-01 it read
 * credential-protected storage on BOOT_COMPLETED alone, so after a reboot no reminder was armed until the user
 * unlocked (found by the emulator reboot check, which sets a PIN). Arming twice is harmless: same request codes.
 */
class KiraAlarmRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in RESTORE_ACTIONS) return
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        AndroidLocalNotifier.arm(context, am, ArmedAlarms(context).all())
    }

    companion object {
        val RESTORE_ACTIONS = setOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}

/**
 * The alarms Kira has armed, kept outside the encrypted store so they survive process death and reboots: request
 * code, trigger time, whether it was exact, and the deep link (`kira://reminders/<id>`). Never a title or a body,
 * which is why device-protected storage, readable before the first unlock after a reboot, is acceptable for them.
 */
internal class ArmedAlarms(context: Context) {
    data class Entry(val code: Int, val triggerAtMillis: Long, val exact: Boolean, val deepLink: String)

    private val prefs = run {
        val app = context.applicationContext
        val deviceProtected = app.createDeviceProtectedStorageContext()
        migrateFromCredentialStorage(app, deviceProtected)
        deviceProtected.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    }

    fun all(): List<Entry> = prefsLock.withLock {
        prefs.getStringSet(KEY, emptySet()).orEmpty().mapNotNull(::decode).sortedBy { it.triggerAtMillis }
    }

    fun replace(entries: List<Entry>) {
        prefsLock.withLock {
            prefs.edit().putStringSet(KEY, entries.map(::encode).toSet()).apply()
        }
    }

    fun remove(code: Int) {
        prefsLock.withLock {
            val kept = prefs.getStringSet(KEY, emptySet()).orEmpty()
                .mapNotNull(::decode)
                .filter { it.code != code }
            prefs.edit().putStringSet(KEY, kept.map(::encode).toSet()).apply()
        }
    }

    private fun encode(e: Entry) = "${e.code}|${e.triggerAtMillis}|${if (e.exact) 1 else 0}|${e.deepLink}"

    private fun decode(raw: String): Entry? {
        val parts = raw.split('|', limit = 4)
        if (parts.size != 4) return null
        return Entry(parts[0].toIntOrNull() ?: return null, parts[1].toLongOrNull() ?: return null, parts[2] == "1", parts[3])
    }

    companion object {
        private const val NAME = "kira_armed_alarms"
        private const val KEY = "armed"
        private val prefsLock = SimpleLock()

        @Volatile private var migrated = false

        /**
         * Builds before 2026-12-01 kept the list in credential-protected storage. It is moved once, the first time
         * Kira runs while the user is unlocked; before that unlock the old file can't be read, and nothing is lost.
         */
        private fun migrateFromCredentialStorage(app: Context, deviceProtected: Context) {
            if (migrated) return
            val userManager = app.getSystemService(Context.USER_SERVICE) as? UserManager ?: return
            if (!userManager.isUserUnlocked) return
            synchronized(this) {
                if (migrated) return
                migrated = runCatching { deviceProtected.moveSharedPreferencesFrom(app, NAME) }.getOrDefault(false)
            }
        }
    }
}

/** Real Android [LocalNotifierPort] backed by [AlarmManager] and [NotificationManager] (T-R1-NOTIF-01, Issue #10). */
class AndroidLocalNotifier(private val context: Context) : LocalNotifierPort {
    private val appContext = context.applicationContext
    private val lock = SimpleLock()
    private val scheduleMutex = Mutex()
    private val scheduledRequestCodes = mutableSetOf<Int>()

    override suspend fun permissionState(): NotificationPermissionState {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                return NotificationPermissionState.DENIED
            }
        }
        val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return NotificationPermissionState.UNAVAILABLE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !am.canScheduleExactAlarms()) {
            return NotificationPermissionState.EXACT_ALARM_DENIED
        }
        return NotificationPermissionState.GRANTED
    }

    override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> =
        scheduleMutex.withLock {
            withContext(Dispatchers.IO) {
                val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                    ?: return@withContext Outcome.Failure(KiraError.Storage("AlarmManager unavailable"))
                val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.let { KiraReminderReceiver.ensureChannel(appContext, it) }

                cancelAllLocked(am)
                val capped = items.take(maxPendingSlots)
                val newCodes = mutableSetOf<Int>()
                val armed = mutableListOf<ArmedAlarms.Entry>()
                for (item in capped) {
                    val code = item.id.hashCode()
                    armAlarm(am, item.triggerAtMillis, item.highPriority, pendingIntentFor(item, code))
                    newCodes += code
                    armed += ArmedAlarms.Entry(code, item.triggerAtMillis, item.highPriority, item.deepLink)
                }
                lock.withLock { scheduledRequestCodes.addAll(newCodes) }
                ArmedAlarms(appContext).replace(armed)
                Outcome.Success(capped.size)
            }
        }

    override suspend fun cancelAll() {
        scheduleMutex.withLock {
            withContext(Dispatchers.IO) {
                val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return@withContext
                cancelAllLocked(am)
            }
        }
    }

    private fun cancelAllLocked(am: AlarmManager) {
        // The persisted codes too: after process death the in-memory set is empty, and an alarm armed before it
        // (for a reminder since completed or deleted) would otherwise still fire.
        val persisted = ArmedAlarms(appContext)
        val codes = lock.withLock {
            val copy = (scheduledRequestCodes + persisted.all().map { it.code }).toSet()
            scheduledRequestCodes.clear()
            copy
        }
        persisted.replace(emptyList())
        for (code in codes) {
            val intent = Intent(appContext, KiraReminderReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                appContext,
                code,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )
            if (pi != null) {
                am.cancel(pi)
                pi.cancel()
            }
        }
    }

    override suspend fun postImmediate(notification: ScheduledOsNotification): Outcome<Unit> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            appContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return Outcome.Failure(KiraError.Policy("POST_NOTIFICATIONS not granted"))
        }
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return Outcome.Failure(KiraError.Storage("NotificationManager unavailable"))
        KiraReminderReceiver.ensureChannel(appContext, nm)
        val id = notification.id.hashCode()
        val launch = KiraReminderReceiver.launcherIntent(appContext).apply {
            putExtra(KiraReminderReceiver.EXTRA_DEEP_LINK, notification.deepLink)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            appContext,
            id,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val channelId = when (notification.priority) {
            NotificationPriority.HIGH -> KiraReminderReceiver.CHANNEL_RINGTONE
            NotificationPriority.MEDIUM -> KiraReminderReceiver.CHANNEL_ID
            NotificationPriority.LOW -> KiraReminderReceiver.CHANNEL_QUIET
            null -> when {
                !notification.highPriority -> KiraReminderReceiver.CHANNEL_QUIET
                notification.ringtoneSound -> KiraReminderReceiver.CHANNEL_RINGTONE
                else -> KiraReminderReceiver.CHANNEL_ID
            }
        }
        val visibility = if (notification.publicVisibility) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE
        val extras = android.os.Bundle().apply {
            if (notification.id.startsWith("daemon:") || notification.id.startsWith("daemon-event:")) {
                putString("kira_event_id", notification.id)
            }
        }
        val built = Notification.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_kira_notification)
            .setContentTitle(notification.title)
            .setContentText(notification.body)
            .setStyle(Notification.BigTextStyle().bigText(notification.body))
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setVisibility(visibility)
            .addExtras(extras)
            .build()
        nm.notify(notification.id, id, built)
        return Outcome.Success(Unit)
    }

    override suspend fun deliveredEventIds(): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return emptySet()
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return emptySet()
        return runCatching {
            buildSet<String> {
                nm.activeNotifications.orEmpty().forEach { sbn ->
                    val tag = sbn.tag?.trim().orEmpty()
                    if (tag.startsWith("daemon:") || tag.startsWith("daemon-event:")) {
                        add(tag)
                    }
                    val evId = sbn.notification?.extras?.getString("kira_event_id")?.trim().orEmpty()
                    if (evId.isNotEmpty()) {
                        add(evId)
                        if (evId.startsWith("daemon:")) {
                            add("daemon-event:" + evId.removePrefix("daemon:"))
                        }
                    }
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun pendingIntentFor(item: ScheduledOsNotification, code: Int): PendingIntent {
        val intent = Intent(appContext, KiraReminderReceiver::class.java).apply {
            putExtra(KiraReminderReceiver.EXTRA_TITLE, item.title)
            putExtra(KiraReminderReceiver.EXTRA_BODY, item.body)
            putExtra(KiraReminderReceiver.EXTRA_DEEP_LINK, item.deepLink)
            putExtra(KiraReminderReceiver.EXTRA_NOTIF_ID, code)
            putExtra(KiraReminderReceiver.EXTRA_HIGH_PRIORITY, item.highPriority)
            putExtra(KiraReminderReceiver.EXTRA_RINGTONE_SOUND, item.ringtoneSound)
            putExtra(KiraReminderReceiver.EXTRA_PUBLIC_VISIBILITY, item.publicVisibility)
        }
        return PendingIntent.getBroadcast(
            appContext,
            code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private fun armAlarm(am: AlarmManager, triggerAtMillis: Long, exact: Boolean, pi: PendingIntent) {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (canExact && exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }
        }

        /** Arms [entries] with the receiver's redacted defaults; a time already past fires at once. */
        internal fun arm(context: Context, am: AlarmManager, entries: List<ArmedAlarms.Entry>) {
            for (e in entries) {
                val intent = Intent(context, KiraReminderReceiver::class.java).apply {
                    putExtra(KiraReminderReceiver.EXTRA_DEEP_LINK, e.deepLink)
                    putExtra(KiraReminderReceiver.EXTRA_NOTIF_ID, e.code)
                    putExtra(KiraReminderReceiver.EXTRA_HIGH_PRIORITY, e.exact)
                }
                val pi = PendingIntent.getBroadcast(context, e.code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                armAlarm(am, e.triggerAtMillis, e.exact, pi)
            }
        }
    }
}
