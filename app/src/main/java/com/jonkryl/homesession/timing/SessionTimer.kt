package com.jonkryl.homesession.timing

import com.jonkryl.homesession.core.HomePlanner

enum class SessionTimerState { OFF, RUNNING, PAUSED, EXPIRED }

data class SessionTimerReading(val state: SessionTimerState, val remainingMillis: Long)

internal data class TimerClockReading(val elapsedMillis: Long, val wallMillis: Long, val bootCount: Int)

internal data class TimerCheckpoint(
    val sessionId: String,
    val remainingMillis: Long,
    val startedAt: TimerClockReading? = null,
)

/** Counts time for an existing session without editing its plan, task marks, or journal. */
internal class SessionTimer(
    private val load: () -> TimerCheckpoint?,
    private val store: (TimerCheckpoint?) -> Boolean,
    private val clock: () -> TimerClockReading,
) {
    fun reading(sessionId: String): SessionTimerReading {
        val saved = ownedBy(sessionId) ?: return SessionTimerReading(SessionTimerState.OFF, 0)
        val anchor = saved.startedAt
        if (saved.remainingMillis == 0L) return SessionTimerReading(SessionTimerState.EXPIRED, 0)
        if (anchor == null) return SessionTimerReading(SessionTimerState.PAUSED, saved.remainingMillis)
        val remaining = remaining(saved, anchor, clock())
        if (remaining > 0) return SessionTimerReading(SessionTimerState.RUNNING, remaining)
        store(TimerCheckpoint(sessionId, 0))
        return SessionTimerReading(SessionTimerState.EXPIRED, 0)
    }

    fun start(sessionId: String, budgetMinutes: Int): Boolean {
        if (sessionId.isBlank() || budgetMinutes !in HomePlanner.BUDGETS) return false
        val reading = reading(sessionId)
        if (reading.state == SessionTimerState.RUNNING || reading.state == SessionTimerState.PAUSED) return false
        return store(TimerCheckpoint(sessionId, budgetMinutes * MILLIS_PER_MINUTE, clock()))
    }

    fun pause(sessionId: String): Boolean {
        val saved = ownedBy(sessionId) ?: return false
        val anchor = saved.startedAt ?: return false
        return store(TimerCheckpoint(sessionId, remaining(saved, anchor, clock())))
    }

    fun resume(sessionId: String): Boolean {
        val saved = ownedBy(sessionId) ?: return false
        if (saved.startedAt != null || saved.remainingMillis == 0L) return false
        return store(saved.copy(startedAt = clock()))
    }

    fun stop(sessionId: String): Boolean {
        if (ownedBy(sessionId) == null) return false
        return store(null)
    }

    fun clearUnless(activeSessionId: String?): Boolean {
        val saved = load()
        return saved == null || saved.sessionId == activeSessionId || store(null)
    }

    private fun ownedBy(sessionId: String): TimerCheckpoint? = load()?.takeIf { it.sessionId == sessionId }

    private fun remaining(
        saved: TimerCheckpoint,
        anchor: TimerClockReading,
        now: TimerClockReading,
    ): Long {
        val sameBoot = anchor.bootCount >= 0 && anchor.bootCount == now.bootCount
        val started = if (sameBoot) anchor.elapsedMillis else anchor.wallMillis
        val current = if (sameBoot) now.elapsedMillis else now.wallMillis
        if (current <= started) return saved.remainingMillis
        val elapsed = current - started
        return if (elapsed < 0L) 0L else (saved.remainingMillis - elapsed).coerceAtLeast(0L)
    }

    companion object {
        private const val MILLIS_PER_MINUTE = 60_000L
    }
}
