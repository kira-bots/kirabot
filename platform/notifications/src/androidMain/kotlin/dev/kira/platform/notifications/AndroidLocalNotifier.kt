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
import android.net.Uri
import android.os.Build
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

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        ensureChannel(nm)

        val launch = Intent(Intent.ACTION_VIEW, Uri.parse(deepLink)).apply {
            setPackage(context.packageName)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            id,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        nm.notify(id, notification)
    }

    companion object {
        const val CHANNEL_ID = "kira_reminders"
        const val EXTRA_TITLE = "kira.notif.title"
        const val EXTRA_BODY = "kira.notif.body"
        const val EXTRA_DEEP_LINK = "kira.notif.deep_link"
        const val EXTRA_NOTIF_ID = "kira.notif.id"

        fun ensureChannel(nm: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Kira Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Local reminders and agent notifications"
                        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    },
                )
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
        val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        val newCodes = mutableSetOf<Int>()
        for (item in capped) {
            val code = item.id.hashCode()
            val pi = pendingIntentFor(item, code)
            if (canExact && item.highPriority) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.triggerAtMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.triggerAtMillis, pi)
            }
            newCodes += code
        }
        lock.withLock { scheduledRequestCodes.addAll(newCodes) }
        return Outcome.Success(capped.size)
    }

    override suspend fun cancelAll() {
        val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val codes = lock.withLock {
            val copy = scheduledRequestCodes.toList()
            scheduledRequestCodes.clear()
            copy
        }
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

    private fun pendingIntentFor(item: ScheduledOsNotification, code: Int): PendingIntent {
        val intent = Intent(appContext, KiraReminderReceiver::class.java).apply {
            putExtra(KiraReminderReceiver.EXTRA_TITLE, item.title)
            putExtra(KiraReminderReceiver.EXTRA_BODY, item.body)
            putExtra(KiraReminderReceiver.EXTRA_DEEP_LINK, item.deepLink)
            putExtra(KiraReminderReceiver.EXTRA_NOTIF_ID, code)
        }
        return PendingIntent.getBroadcast(
            appContext,
            code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
