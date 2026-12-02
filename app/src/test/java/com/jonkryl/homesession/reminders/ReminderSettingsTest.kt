package com.jonkryl.homesession.reminders

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class ReminderSettingsTest {
    @Test
    fun disabledAndEmptySchedulesCannotGetAnAlarm() {
        val now = Instant.parse("2026-12-02T08:00:00Z")
        val schedule = ReminderSettings(false, setOf(DayOfWeek.WEDNESDAY), 10, 0)
        assertNull(schedule.nextAfter(now, ZoneOffset.UTC))
        assertNull(schedule.copy(enabled = true, days = emptySet()).nextAfter(now, ZoneOffset.UTC))
    }

    @Test
    fun nextAlarmUsesSelectedWeekdaysAndStrictlyFutureWallTime() {
        val schedule = ReminderSettings(true, setOf(DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY), 9, 15)
        assertEquals(Instant.parse("2026-12-02T09:15:00Z"),
            schedule.nextAfter(Instant.parse("2026-12-02T08:58:00Z"), ZoneOffset.UTC))
        assertEquals(Instant.parse("2026-12-04T09:15:00Z"),
            schedule.nextAfter(Instant.parse("2026-12-02T09:15:00Z"), ZoneOffset.UTC))
    }

    @Test
    fun timezoneChangePreservesLocalHourAndInvalidatesPreviousDelivery() {
        val now = Instant.parse("2026-12-02T06:00:00Z")
        val schedule = ReminderSettings(true, setOf(DayOfWeek.WEDNESDAY), 10, 30)
        val kaliningrad = ZoneId.of("Europe/Kaliningrad")
        val moscow = ZoneId.of("Europe/Moscow")
        val utcTwo = schedule.nextAfter(now, kaliningrad)
        val utcThree = schedule.nextAfter(now, moscow)
        assertEquals(Instant.parse("2026-12-02T08:30:00Z"), utcTwo)
        assertEquals(Instant.parse("2026-12-02T07:30:00Z"), utcThree)
        val old = ReminderOccurrence(utcTwo!!, kaliningrad.id, "old")
        assertFalse(old.shouldNotify(schedule, true, "old", utcTwo, moscow))
        val replacement = ReminderOccurrence(utcThree!!, moscow.id, "new")
        assertTrue(replacement.shouldNotify(schedule, true, "new", utcThree, moscow))
    }

    @Test
    fun daylightSavingGapShiftsForwardAndOverlapDoesNotDuplicate() {
        val zone = ZoneId.of("Europe/Berlin")
        val schedule = ReminderSettings(true, setOf(DayOfWeek.SUNDAY), 2, 30)
        assertEquals(Instant.parse("2026-03-29T01:30:00Z"),
            schedule.nextAfter(Instant.parse("2026-03-29T00:00:00Z"), zone))
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"),
            schedule.nextAfter(Instant.parse("2026-10-25T00:00:00Z"), zone))
        assertEquals(Instant.parse("2026-11-01T01:30:00Z"),
            schedule.nextAfter(Instant.parse("2026-10-25T00:45:00Z"), zone))
    }

    @Test
    fun notificationRequiresCurrentTokenPermissionAndActiveScheduleWithinDeliveryWindow() {
        val planned = Instant.parse("2026-12-02T09:15:00Z")
        val schedule = ReminderSettings(true, setOf(DayOfWeek.WEDNESDAY), 9, 15)
        val occurrence = ReminderOccurrence(planned, ZoneOffset.UTC.id, "current")
        fun canNotify(at: Instant, allowed: Boolean = true, token: String? = "current",
                      enabled: Boolean = true) =
            occurrence.shouldNotify(schedule.copy(enabled = enabled), allowed, token, at, ZoneOffset.UTC)
        assertFalse(canNotify(planned.minusSeconds(1)))
        assertFalse(canNotify(planned, allowed = false))
        assertFalse(canNotify(planned, enabled = false))
        assertFalse(canNotify(planned, token = "stale"))
        assertFalse(canNotify(planned, token = null))
        assertTrue(canNotify(planned.plusSeconds(5 * 60)))
        assertFalse(canNotify(planned.plusSeconds(24 * 60 * 60)))
    }
}
