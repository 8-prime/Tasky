package dev.tasky.android.cooking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.tasky.android.TaskyApp

/** "Stop" and "+1 min" on a finished timer's notification (and swiping it away). */
class TimerActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val timers = (context.applicationContext as TaskyApp).container.timers
        when (intent.action) {
            ACTION_DISMISS -> timers.remove(id)
            ACTION_ADD_MINUTE -> timers.addMinute(id)
        }
    }

    companion object {
        const val ACTION_DISMISS = "dev.tasky.android.cooking.DISMISS"
        const val ACTION_ADD_MINUTE = "dev.tasky.android.cooking.ADD_MINUTE"
        const val EXTRA_ID = "timer_id"
    }
}
