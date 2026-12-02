package dev.tasky.android.cooking

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.tasky.android.MainActivity
import dev.tasky.android.R
import dev.tasky.android.domain.CookingRef
import dev.tasky.android.domain.KitchenTimer
import dev.tasky.android.domain.KitchenTimers

/** The two notification channels of cooking timers and their notifications. */
object TimerNotifications {
    const val CHANNEL_RUNNING = "cooking_timers"
    const val CHANNEL_DONE = "cooking_timer_done"
    const val ONGOING_ID = 7_100

    private val VIBRATION = longArrayOf(0, 600, 400, 600, 400, 600)

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RUNNING, context.getString(R.string.cook_channel_running), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.cook_channel_running_description)
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, context.getString(R.string.cook_channel_done), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.cook_channel_done_description)
                val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                enableVibration(true)
                vibrationPattern = VIBRATION
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    fun canPost(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /** Posts [n] if the app may (on Android 13+ that needs POST_NOTIFICATIONS); otherwise drops it. */
    fun notify(context: Context, id: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (_: SecurityException) {
            // Revoked between the check and the call.
        }
    }

    private fun alertId(timerId: String) = 7_200 + (timerId.hashCode() and 0xFFFFF)

    /** Opens cooking mode for the meal the timer belongs to (or just the app). */
    private fun openIntent(context: Context, ref: CookingRef?, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (ref != null) {
                putExtra(MainActivity.EXTRA_COOK_MEAL, ref.mealId)
                putExtra(MainActivity.EXTRA_COOK_ENTRY, ref.planEntryId)
                putExtra(MainActivity.EXTRA_COOK_SERVINGS, ref.servings)
            }
        }
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun action(context: Context, action: String, timerId: String): PendingIntent {
        val intent = Intent(context, TimerActionReceiver::class.java).setAction(action).putExtra(TimerActionReceiver.EXTRA_ID, timerId)
        return PendingIntent.getBroadcast(context, (action + timerId).hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** The foreground notification: a countdown to the next timer, the others listed. */
    fun ongoing(context: Context, timers: List<KitchenTimer>, now: Long): Notification {
        val running = timers.filter { it.running }.sortedBy { it.endsAt }
        val finished = timers.filter { it.finished }
        val next = running.firstOrNull()
        val title = when {
            finished.isNotEmpty() -> context.resources.getQuantityString(R.plurals.cook_timers_done, finished.size, finished.size)
            running.size == 1 -> name(context, running[0])
            else -> context.resources.getQuantityString(R.plurals.cook_timers_running, running.size, running.size)
        }
        val lines = timers.map { t ->
            val left = if (t.finished) context.getString(R.string.cook_timer_done_short) else KitchenTimers.format(t.remainingMs(now))
            "${name(context, t)} · $left" + if (t.paused) " (${context.getString(R.string.cook_timer_paused)})" else ""
        }
        val b = NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(title)
            .setContentText(lines.joinToString(", "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent(context, (next ?: timers.firstOrNull())?.ref, ONGOING_ID))
        if (next != null) {
            b.setUsesChronometer(true).setChronometerCountDown(true).setShowWhen(true)
                .setWhen(System.currentTimeMillis() + next.remainingMs(now))
        }
        return b.build()
    }

    /** The ringing "timer done" notification; rings until it's dismissed, opened or acted on. */
    fun alert(context: Context, timer: KitchenTimer) {
        if (!canPost(context)) return
        val n = NotificationCompat.Builder(context, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(context.getString(R.string.cook_timer_done_title, name(context, timer)))
            .setContentText(context.getString(R.string.cook_timer_done_text, KitchenTimers.format(timer.totalMs)))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openIntent(context, timer.ref, alertId(timer.id)))
            .setDeleteIntent(action(context, TimerActionReceiver.ACTION_DISMISS, timer.id))
            .addAction(0, context.getString(R.string.cook_timer_stop), action(context, TimerActionReceiver.ACTION_DISMISS, timer.id))
            .addAction(0, context.getString(R.string.cook_timer_add_minute), action(context, TimerActionReceiver.ACTION_ADD_MINUTE, timer.id))
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        notify(context, alertId(timer.id), n)
    }

    fun cancelAlert(context: Context, timerId: String) = NotificationManagerCompat.from(context).cancel(alertId(timerId))

    fun name(context: Context, timer: KitchenTimer): String = timer.name.ifBlank { context.getString(R.string.cook_timer_unnamed) }
}
