package com.jonkryl.homesession.timing

import com.jonkryl.homesession.core.HomePersistence
import com.jonkryl.homesession.core.HomeState
import com.jonkryl.homesession.core.HomeStore
import org.junit.Assert.*
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class SessionTimerTest {
    private var saved: TimerCheckpoint? = null
    private var elapsed = 120_000L
    private var wall = 1_798_000_000_000L
    private var boot = 5

    @Test
    fun backgroundAndProcessRestartUseElapsedTimeWithinBoot() {
        val timer = newTimer()
        assertEquals(SessionTimerReading(SessionTimerState.OFF, 0), timer.reading("A"))
        assertTrue(timer.start("A", 5))
        assertFalse(timer.start("A", 15))
        elapsed += 75_000
        // A manual wall-clock change must not consume the timer within the same boot.
        wall -= 3_600_000
        assertEquals(SessionTimerReading(SessionTimerState.RUNNING, 225_000), newTimer().reading("A"))
    }

    @Test
    fun pauseAndResumeRemainStableAcrossRecreationAndReboot() {
        val timer = newTimer()
        assertTrue(timer.start("A", 15))
        elapsed += 60_000
        assertTrue(timer.pause("A"))
        boot++
        elapsed = 10
        wall += 4_000_000
        val resumedProcess = newTimer()
        assertEquals(SessionTimerReading(SessionTimerState.PAUSED, 840_000), resumedProcess.reading("A"))
        assertTrue(resumedProcess.resume("A"))
        assertFalse(resumedProcess.resume("A"))
        elapsed += 15_000
        assertEquals(SessionTimerReading(SessionTimerState.RUNNING, 825_000), resumedProcess.reading("A"))
    }

    @Test
    fun rebootUsesWallClockAndExpiredCheckpointCannotBecomeRunningAgain() {
        assertTrue(newTimer().start("A", 5))
        boot++
        elapsed = 500
        wall += 100_000
        assertEquals(SessionTimerReading(SessionTimerState.RUNNING, 200_000), newTimer().reading("A"))
        wall += 200_000
        assertEquals(SessionTimerReading(SessionTimerState.EXPIRED, 0), newTimer().reading("A"))
        wall -= 800_000
        assertEquals(SessionTimerReading(SessionTimerState.EXPIRED, 0), newTimer().reading("A"))
    }

    @Test
    fun expiryKeepsRealSessionMarksAndJournalUnchanged() {
        val memory = object : HomePersistence {
            var value: HomeState? = null
            override fun load() = value
            override fun save(state: HomeState) { value = state }
        }
        val home = HomeStore(memory, Clock.fixed(Instant.parse("2026-12-02T10:00:00Z"), ZoneOffset.UTC))
        val done = home.newTask("Wipe table", 2, 1, null)
        val pending = home.newTask("Put away shoes", 2, 1, null)
        home.startSession(5)
        assertTrue(home.markDone(done.id))
        val before = home.state
        val owner = before.activeSession!!.id
        assertTrue(newTimer().start(owner, 5))
        elapsed += 310_000
        assertEquals(SessionTimerState.EXPIRED, newTimer().reading(owner).state)
        assertEquals(before, home.state)
        assertTrue(home.state.activeSession!!.items.first { it.taskId == done.id }.isCompleted)
        assertFalse(home.state.activeSession!!.items.first { it.taskId == pending.id }.isCompleted)
        assertEquals(1, home.state.history.size)
    }

    @Test
    fun staleOwnerCannotChangeOrInheritNewSessionTimer() {
        val timer = newTimer()
        assertFalse(timer.start("A", 7))
        assertTrue(timer.start("A", 5))
        assertFalse(timer.pause("B"))
        assertFalse(timer.stop("B"))
        assertEquals(SessionTimerState.OFF, timer.reading("B").state)
        assertTrue(timer.clearUnless("B"))
        assertEquals(SessionTimerState.OFF, timer.reading("A").state)
        assertTrue(timer.start("B", 30))
        assertTrue(timer.clearUnless("B"))
        assertEquals(1_800_000L, timer.reading("B").remainingMillis)
        assertTrue(timer.clearUnless(null))
        assertEquals(SessionTimerState.OFF, timer.reading("B").state)
    }

    private fun newTimer() = SessionTimer(
        load = { saved },
        store = { saved = it; true },
        clock = { TimerClockReading(elapsed, wall, boot) },
    )
}
