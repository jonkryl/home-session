package com.jonkryl.homesession.reminders

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

enum class ReminderStatus { DISABLED, NOTIFICATIONS_BLOCKED, SCHEDULED, UNAVAILABLE }

data class ReminderSettings(
    val enabled: Boolean,
    val days: Set<DayOfWeek>,
    val hour: Int,
    val minute: Int,
) {
    init {
        require(hour in 0..23 && minute in 0..59)
    }

    fun nextAfter(now: Instant, zone: ZoneId): Instant? {
        if (!enabled || days.isEmpty()) return null
        val today = now.atZone(zone).toLocalDate()
        val time = LocalTime.of(hour, minute)
        // A spring gap moves forward by the gap. A fall overlap offers one reminder at the
        // earlier occurrence only, preserving the selected wall time without a duplicate.
        return (0L..7L).asSequence()
            .map(today::plusDays)
            .filter { it.dayOfWeek in days }
            .map { it.atTime(time).atZone(zone).withEarlierOffsetAtOverlap().toInstant() }
            .firstOrNull { it.isAfter(now) }
    }
}

internal data class ReminderOccurrence(
    val time: Instant,
    val zoneId: String,
    val token: String,
) {
    fun stillRelevant(now: Instant, zone: ZoneId): Boolean =
        zone.id == zoneId && now.isBefore(time.plusSeconds(MAX_DELAY_SECONDS))

    fun shouldNotify(
        settings: ReminderSettings,
        notificationsAllowed: Boolean,
        deliveredToken: String?,
        now: Instant,
        zone: ZoneId,
    ): Boolean = settings.enabled && notificationsAllowed && deliveredToken == token &&
        !now.isBefore(time) && stillRelevant(now, zone)

    companion object {
        private const val MAX_DELAY_SECONDS = 6 * 60 * 60L
    }
}
