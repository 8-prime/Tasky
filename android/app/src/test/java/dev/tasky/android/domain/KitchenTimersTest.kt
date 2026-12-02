package dev.tasky.android.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KitchenTimersTest {
    private val start = KitchenTimers.start(emptyList(), "t", "Simmer sauce", 600, now = 1_000, ref = null)

    @Test
    fun runsDown() {
        val t = start.single()
        assertTrue(t.running)
        assertEquals(600_000L, t.remainingMs(1_000))
        assertEquals(1_000L, t.remainingMs(600_000))
        assertEquals(0L, t.remainingMs(700_000))
    }

    @Test
    fun pauseKeepsRemainingAndResumeContinues() {
        val paused = KitchenTimers.pause(start, "t", now = 61_000)
        assertTrue(paused.single().paused)
        assertEquals(540_000L, paused.single().remainingMs(500_000))
        val resumed = KitchenTimers.resume(paused, "t", now = 500_000)
        assertEquals(1_040_000L, resumed.single().endsAt)
        assertNull(KitchenTimers.nextEnd(paused))
    }

    @Test
    fun addMinuteToRunningPausedAndFinished() {
        assertEquals(661_000L, KitchenTimers.addMinute(start, "t", 5_000).single().endsAt)
        val paused = KitchenTimers.addMinute(KitchenTimers.pause(start, "t", 1_000), "t", 2_000)
        assertEquals(660_000L, paused.single().pausedRemainingMs)
        val done = KitchenTimers.finishDue(start, 601_000)
        assertTrue(done.single().finished)
        val again = KitchenTimers.addMinute(done, "t", 700_000).single()
        assertTrue(again.running)
        assertEquals(760_000L, again.endsAt)
    }

    @Test
    fun finishDueOnlyFinishesTimersThatAreUp() {
        val two = KitchenTimers.start(start, "u", "Rest", 30, now = 1_000, ref = null)
        val after = KitchenTimers.finishDue(two, 31_000)
        assertFalse(after[0].finished)
        assertTrue(after[1].finished)
        assertEquals(601_000L, KitchenTimers.nextEnd(after))
        assertEquals(listOf("t"), KitchenTimers.remove(after, "u").map { it.id })
    }

    @Test
    fun format() {
        assertEquals("10:00", KitchenTimers.format(600_000))
        assertEquals("0:01", KitchenTimers.format(1))
        assertEquals("0:00", KitchenTimers.format(0))
        assertEquals("1:15:00", KitchenTimers.format(4_500_000))
    }
}
