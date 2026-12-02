package dev.tasky.android.cooking

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.tasky.android.domain.CookingRef
import dev.tasky.android.domain.KitchenTimer
import dev.tasky.android.domain.KitchenTimers
import dev.tasky.android.sync.Uuids
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The kitchen timers of this process (one per app, in [dev.tasky.android.AppContainer]). They
 * are local only, never synced, and don't survive a reboot or the app being killed.
 *
 * While a timer runs or has finished without being dismissed, [CookingTimerService] runs in the
 * foreground: it keeps the countdown notification up, holds a wake lock so the timer ends on time
 * with the screen off, and rings when it does.
 */
class CookingTimers(
    private val context: Context,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val startService: (Context) -> Unit = ::startTimerService,
) {
    private val state = MutableStateFlow<List<KitchenTimer>>(emptyList())
    val timers: StateFlow<List<KitchenTimer>> = state.asStateFlow()

    /** Set when a timer notification is tapped: cooking mode should open for this meal. */
    val openRequests = MutableStateFlow<CookingRef?>(null)

    fun now(): Long = clock()

    fun start(name: String, seconds: Int, ref: CookingRef?): String {
        val id = Uuids.v7()
        state.update { KitchenTimers.start(it, id, name, seconds, clock(), ref) }
        startService(context)
        return id
    }

    fun pause(id: String) = state.update { KitchenTimers.pause(it, id, clock()) }

    fun resume(id: String) {
        state.update { KitchenTimers.resume(it, id, clock()) }
        startService(context)
    }

    fun addMinute(id: String) {
        TimerNotifications.cancelAlert(context, id)
        state.update { KitchenTimers.addMinute(it, id, clock()) }
        startService(context)
    }

    /** Cancels a timer, or dismisses it once it has finished. */
    fun remove(id: String) {
        TimerNotifications.cancelAlert(context, id)
        state.update { KitchenTimers.remove(it, id) }
    }

    /** Marks timers whose time is up as finished (the service rings for them). */
    fun finishDue() = state.update { KitchenTimers.finishDue(it, clock()) }

    companion object {
        fun startTimerService(context: Context) {
            // Only ever called from a user action (the app is visible, or a notification action),
            // where starting a foreground service is allowed. Don't crash if the system says no.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CookingTimerService::class.java)) }
        }
    }
}
