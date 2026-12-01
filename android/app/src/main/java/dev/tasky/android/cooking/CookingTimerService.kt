package dev.tasky.android.cooking

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import dev.tasky.android.TaskyApp
import dev.tasky.android.domain.KitchenTimers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps kitchen timers on time while the app is in the background or the screen is locked.
 *
 * Why a foreground service (type `specialUse`) and not alarms: exact alarms need
 * `SCHEDULE_EXACT_ALARM`, which Android 14+ denies by default (users would have to find a
 * settings page first), and `USE_EXACT_ALARM` is reserved by Play policy for alarm-clock and
 * calendar apps. `shortService` stops after about 3 minutes, and none of the other types fit
 * a kitchen timer. A `specialUse` service runs only while a timer the user started is running
 * or ringing, shows the countdown in its notification, and holds a partial wake lock until the
 * next timer is due (honoured in Doze for apps with a foreground service), so the timer ends on
 * time. The Play Console declaration for `specialUse` uses the subtype in the manifest.
 */
class CookingTimerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var ringtone: Ringtone? = null
    private val alerted = mutableSetOf<String>()

    private val timers get() = (application as TaskyApp).container.timers

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TimerNotifications.ensureChannels(this)
        // Must happen for every startForegroundService call, even when there's nothing left to do.
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        runCatching {
            ServiceCompat.startForeground(this, TimerNotifications.ONGOING_ID, TimerNotifications.ongoing(this, timers.timers.value, timers.now()), type)
        }.onFailure {
            stopSelf()
            return START_NOT_STICKY
        }
        if (job == null) job = scope.launch { watch() }
        return START_NOT_STICKY
    }

    private suspend fun watch() {
        timers.timers.collectLatest { list ->
            val finished = list.filter { it.finished }
            for (t in finished) if (alerted.add(t.id)) ring(t)
            alerted.retainAll(finished.map { it.id }.toSet())
            if (finished.isEmpty()) stopRingtone()

            if (list.none { it.running || it.finished }) {
                releaseWakeLock()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@collectLatest
            }
            val next = KitchenTimers.nextEnd(list)
            if (next == null) releaseWakeLock()
            // Refresh the notification every few seconds so the other timers' remaining times stay right.
            while (true) {
                val now = timers.now()
                TimerNotifications.notify(this@CookingTimerService, TimerNotifications.ONGOING_ID, TimerNotifications.ongoing(this@CookingTimerService, list, now))
                if (next == null) return@collectLatest
                if (next <= now) {
                    timers.finishDue()
                    return@collectLatest
                }
                acquireWakeLock(next - now + 60_000)
                delay(minOf(next - now, 5_000))
            }
        }
    }

    private fun ring(timer: dev.tasky.android.domain.KitchenTimer) {
        if (TimerNotifications.canPost(this)) {
            TimerNotifications.alert(this, timer)
            return
        }
        // Notifications are off: still make a sound so the timer isn't missed.
        if (ringtone?.isPlaying == true) return
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            runCatching { play() }
        }
        scope.launch {
            delay(20_000)
            stopRingtone()
        }
    }

    private fun stopRingtone() {
        ringtone?.stop()
        ringtone = null
    }

    @Suppress("WakelockTimeout")
    private fun acquireWakeLock(timeoutMs: Long) {
        val lock = wakeLock ?: (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tasky:cooking-timer").apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        lock.acquire(timeoutMs)
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
    }

    override fun onDestroy() {
        releaseWakeLock()
        stopRingtone()
        scope.cancel()
        job = null
        super.onDestroy()
    }
}
