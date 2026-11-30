package com.nishith.usageguard

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The timed pause: it must always end, never exceed the daily budget, and refund unused time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PauseTest {

    private lateinit var prefs: GuardPrefs
    private val min = 60_000L
    // Mid-day "now", so a pause never crosses midnight in these tests.
    private val noon = java.time.LocalDate.now().atTime(12, 0)
        .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("guard", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = GuardPrefs(ctx)
    }

    @Test
    fun pauseRunsForChosenLengthThenExpiresByItself() {
        val until = prefs.startPause(15, "bored", noon)
        assertEquals(noon + 15 * min, until)
        assertTrue(prefs.isPaused(noon + 14 * min))
        assertFalse(prefs.isPaused(noon + 15 * min))
        assertTrue(prefs.settleExpiredPause(noon + 20 * min))
        assertEquals(0L, prefs.pausedUntil)
        // Only the 15 minutes it ran count, not the 5 after it ended.
        assertEquals(15 * min, prefs.pauseUsedTodayMs(noon + 20 * min))
        assertEquals(45 * min, prefs.pauseLeftTodayMs(noon + 20 * min))
    }

    @Test
    fun resumingEarlyGivesTheRestBack() {
        prefs.startPause(30, "work call", noon)
        assertTrue(prefs.endPause(noon + 10 * min))
        assertFalse(prefs.isPaused(noon + 10 * min))
        assertEquals(50 * min, prefs.pauseLeftTodayMs(noon + 10 * min))
    }

    @Test
    fun pauseIsCappedByWhatIsLeftOfTheBudget() {
        prefs.startPause(60, "first", noon)
        prefs.endPause(noon + 50 * min)               // 10 min left today
        val until = prefs.startPause(30, "again", noon + 60 * min)
        assertEquals(noon + 70 * min, until)         // capped at 10, not 30
        prefs.settleExpiredPause(noon + 70 * min)
        assertEquals(0L, prefs.pauseLeftTodayMs(noon + 70 * min))
        assertEquals(0L, prefs.startPause(15, "no more", noon + 80 * min)) // budget used up
        assertEquals(2, prefs.pauseCountToday())
    }

    @Test
    fun runningPauseCountsTowardTheBudgetWhileItRuns() {
        prefs.startPause(30, "bored", noon)
        assertEquals(20 * min, prefs.pauseUsedTodayMs(noon + 20 * min))
        assertEquals(40 * min, prefs.pauseLeftTodayMs(noon + 20 * min))
    }

    @Test
    fun startingAPauseWhilePausedDoesNotExtendIt() {
        val first = prefs.startPause(15, "a", noon)
        assertEquals(first, prefs.startPause(60, "b", noon + 5 * min))
        assertEquals(1, prefs.pauseCountToday())
    }

    @Test
    fun reasonsAreKeptNewestFirst() {
        prefs.startPause(15, "bored", noon)
        prefs.endPause(noon + min)
        prefs.startPause(15, "work call", noon + 2 * min)
        val log = prefs.pauseLog()
        assertEquals(listOf("work call", "bored"), log.map { it.third })
    }

    @Test
    fun guardLeftOffByAnOlderVersionIsTurnedBackOn() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.getSharedPreferences("guard", Context.MODE_PRIVATE).edit().clear()
            .putBoolean("setup_done", true).putBoolean("guard_on", false).commit()
        assertTrue(GuardPrefs(ctx).guardOn)
    }
}
