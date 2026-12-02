package com.jonkryl.homesession.timing

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/** Stores one timer separately from the active cleaning session. */
class SessionTimerController(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("cleaning-session-timer", Context.MODE_PRIVATE)
    private val bootCount = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private val timer = SessionTimer(::load, ::store) {
        TimerClockReading(SystemClock.elapsedRealtime(), System.currentTimeMillis(), bootCount)
    }

    fun reading(sessionId: String): SessionTimerReading = timer.reading(sessionId)
    fun start(sessionId: String, budgetMinutes: Int): Boolean = timer.start(sessionId, budgetMinutes)
    fun pause(sessionId: String): Boolean = timer.pause(sessionId)
    fun resume(sessionId: String): Boolean = timer.resume(sessionId)
    fun stop(sessionId: String): Boolean = timer.stop(sessionId)
    fun clearUnless(activeSessionId: String?): Boolean = timer.clearUnless(activeSessionId)

    private fun load(): TimerCheckpoint? = runCatching {
        val owner = prefs.getString("session", null)?.takeIf(String::isNotBlank) ?: return null
        val remaining = prefs.getLong("remaining", -1)
        if (remaining !in 0L..30 * 60_000L) return null
        val anchor = if (prefs.getBoolean("running", false)) {
            val elapsed = prefs.getLong("elapsed", -1)
            if (elapsed < 0 || !prefs.contains("wall")) return null
            TimerClockReading(elapsed, prefs.getLong("wall", 0), prefs.getInt("boot", -1))
        } else null
        TimerCheckpoint(owner, remaining, anchor)
    }.getOrNull()

    @android.annotation.SuppressLint("ApplySharedPref") // Pause and resume must survive a process restart immediately.
    private fun store(saved: TimerCheckpoint?): Boolean {
        val editor = prefs.edit().clear()
        if (saved != null) {
            editor.putString("session", saved.sessionId)
                .putLong("remaining", saved.remainingMillis)
                .putBoolean("running", saved.startedAt != null)
            saved.startedAt?.let { anchor ->
                editor.putLong("elapsed", anchor.elapsedMillis)
                    .putLong("wall", anchor.wallMillis)
                    .putInt("boot", anchor.bootCount)
            }
        }
        return editor.commit()
    }
}
