package dev.kira.platform.notifications

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import dev.kira.core.common.SimpleLock
import dev.kira.core.model.KiraError
import dev.kira.core.model.Outcome
import dev.kira.domain.notifications.LocalNotifierPort
import dev.kira.domain.notifications.NotificationPermissionState
import dev.kira.domain.notifications.ScheduledOsNotification

/** BroadcastReceiver invoked by [AlarmManager] when a scheduled Kira reminder fires (T-R1-NOTIF-01, Issue #10). */
class KiraReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra(EXTRA_TITLE) ?: "Kira reminder"
        val body = intent.getStringExtra(EXTRA_BODY) ?: "Open Kira to view details"
        val deepLink = intent.getStringExtra(EXTRA_DEEP_LINK) ?: "kira://inbox"
        val id = intent.getIntExtra(EXTRA_NOTIF_ID, 1)
        val highPriority = intent.getBooleanExtra(EXTRA_HIGH_PRIORITY, true)

        // A fired alarm is no longer pending: a reboot must not arm it again.
        ArmedAlarms(context).remove(id)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureChannel(nm)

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
        val channelId = if (highPriority) CHANNEL_ID else CHANNEL_QUIET
        val builder = Notification.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_kira_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        if (deepLink.startsWith("kira://reminders/")) {
            val snoozeIntent = PendingIntent.getActivity(
                context,
                id xor ACTION_SNOOZE_MASK,
                launcherIntent(context).apply {
                    putExtra(EXTRA_DEEP_LINK, "$deepLink?action=snooze")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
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
            builder.addAction(Notification.Action.Builder(null, "Snooze 15m", snoozeIntent).build())
            builder.addAction(Notification.Action.Builder(null, "Done", doneIntent).build())
        }
        nm.notify(id, builder.build())
    }

    companion object {
        const val CHANNEL_ID = "kira_reminders"
        const val CHANNEL_QUIET = "kira_quiet"
        private const val ACTION_SNOOZE_MASK = 0x5100
        private const val ACTION_DONE_MASK = 0x5200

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

        fun ensureChannel(nm: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "Kira Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                            description = "Local reminders and agent notifications"
                            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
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

    fun all(): List<Entry> = prefs.getStringSet(KEY, emptySet()).orEmpty().mapNotNull(::decode).sortedBy { it.triggerAtMillis }

    fun replace(entries: List<Entry>) {
        prefs.edit().putStringSet(KEY, entries.map(::encode).toSet()).commit()
    }

    @Synchronized
    fun remove(code: Int) {
        val kept = all().filter { it.code != code }
        replace(kept)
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

    override suspend fun replaceScheduled(items: List<ScheduledOsNotification>): Outcome<Int> {
        val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return Outcome.Failure(KiraError.Storage("AlarmManager unavailable"))
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.let(KiraReminderReceiver::ensureChannel)

        cancelAll()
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
        return Outcome.Success(capped.size)
    }

    override suspend fun cancelAll() {
        val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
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
        KiraReminderReceiver.ensureChannel(nm)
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
        val channelId = if (notification.highPriority) KiraReminderReceiver.CHANNEL_ID else KiraReminderReceiver.CHANNEL_QUIET
        val built = Notification.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_kira_notification)
            .setContentTitle(notification.title)
            .setContentText(notification.body)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        nm.notify(id, built)
        return Outcome.Success(Unit)
    }

    private fun pendingIntentFor(item: ScheduledOsNotification, code: Int): PendingIntent {
        val intent = Intent(appContext, KiraReminderReceiver::class.java).apply {
            putExtra(KiraReminderReceiver.EXTRA_TITLE, item.title)
            putExtra(KiraReminderReceiver.EXTRA_BODY, item.body)
            putExtra(KiraReminderReceiver.EXTRA_DEEP_LINK, item.deepLink)
            putExtra(KiraReminderReceiver.EXTRA_NOTIF_ID, code)
            putExtra(KiraReminderReceiver.EXTRA_HIGH_PRIORITY, item.highPriority)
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
