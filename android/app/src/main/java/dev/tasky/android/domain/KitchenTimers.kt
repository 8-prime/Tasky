package dev.tasky.android.domain

/** Where a timer was started, so its notification can open cooking mode again. */
data class CookingRef(val mealId: String, val planEntryId: String?, val servings: Int)

/**
 * A kitchen timer. Times are on a monotonic clock in milliseconds (elapsedRealtime on Android).
 * Running: [endsAt] is set. Paused: [pausedRemainingMs] is set. Finished: [finishedAt] is set.
 */
data class KitchenTimer(
    val id: String,
    val name: String,
    val totalMs: Long,
    val endsAt: Long?,
    val pausedRemainingMs: Long? = null,
    val finishedAt: Long? = null,
    val ref: CookingRef? = null,
) {
    val running: Boolean get() = endsAt != null && finishedAt == null
    val paused: Boolean get() = pausedRemainingMs != null && finishedAt == null
    val finished: Boolean get() = finishedAt != null

    fun remainingMs(now: Long): Long = when {
        finished -> 0
        paused -> pausedRemainingMs!!
        else -> (endsAt!! - now).coerceAtLeast(0)
    }
}

/** Pure operations on the list of timers; the Android side keeps the list and the clock. */
object KitchenTimers {
    const val MINUTE_MS = 60_000L

    fun start(timers: List<KitchenTimer>, id: String, name: String, seconds: Int, now: Long, ref: CookingRef?): List<KitchenTimer> =
        timers + KitchenTimer(id, name, seconds * 1000L, endsAt = now + seconds * 1000L, ref = ref)

    fun pause(timers: List<KitchenTimer>, id: String, now: Long) = timers.map {
        if (it.id == id && it.running) it.copy(endsAt = null, pausedRemainingMs = it.remainingMs(now)) else it
    }

    fun resume(timers: List<KitchenTimer>, id: String, now: Long) = timers.map {
        if (it.id == id && it.paused) it.copy(endsAt = now + it.pausedRemainingMs!!, pausedRemainingMs = null) else it
    }

    /** One more minute; a finished timer runs again for a minute. */
    fun addMinute(timers: List<KitchenTimer>, id: String, now: Long) = timers.map {
        when {
            it.id != id -> it
            it.finished -> it.copy(endsAt = now + MINUTE_MS, finishedAt = null, pausedRemainingMs = null, totalMs = it.totalMs + MINUTE_MS)
            it.paused -> it.copy(pausedRemainingMs = it.pausedRemainingMs!! + MINUTE_MS, totalMs = it.totalMs + MINUTE_MS)
            else -> it.copy(endsAt = it.endsAt!! + MINUTE_MS, totalMs = it.totalMs + MINUTE_MS)
        }
    }

    fun remove(timers: List<KitchenTimer>, id: String) = timers.filter { it.id != id }

    /** Marks running timers whose time is up as finished. */
    fun finishDue(timers: List<KitchenTimer>, now: Long) = timers.map {
        if (it.running && it.endsAt!! <= now) it.copy(finishedAt = now) else it
    }

    /** When the next running timer ends, or null. */
    fun nextEnd(timers: List<KitchenTimer>): Long? = timers.filter { it.running }.minOfOrNull { it.endsAt!! }

    /** `9:05`, `1:02:03`; rounded up so a timer never shows 0:00 while it still runs. */
    fun format(ms: Long): String {
        val total = (ms + 999) / 1000
        val h = total / 3600
        val m = total % 3600 / 60
        val s = total % 60
        return if (h > 0) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(java.util.Locale.ROOT, "%d:%02d", m, s)
    }
}
