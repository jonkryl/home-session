package com.jonkryl.homesession.reminders

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.jonkryl.homesession.MainActivity
import com.jonkryl.homesession.R
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class CleaningReminderController(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("cleaning-reminder", Context.MODE_PRIVATE)
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private val notifications = app.getSystemService(NotificationManager::class.java)

    fun settings(): ReminderSettings = runCatching {
        val mask = prefs.getInt("days", DEFAULT_MASK)
        ReminderSettings(
            enabled = prefs.getBoolean("enabled", false),
            days = DayOfWeek.values().filterTo(linkedSetOf()) { mask and dayBit(it) != 0 },
            hour = prefs.getInt("hour", 18),
            minute = prefs.getInt("minute", 0),
        )
    }.getOrDefault(ReminderSettings(false, setOf(DayOfWeek.MONDAY, DayOfWeek.THURSDAY), 18, 0))

    fun needsNotificationPermission(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        app.checkSelfPermission(NOTIFICATION_PERMISSION) != PackageManager.PERMISSION_GRANTED

    @SuppressLint("ApplySharedPref") // Record the user's choice and invalidate old alarms before any delivery.
    fun save(settings: ReminderSettings): Boolean = synchronized(lock) {
        if (settings.enabled && settings.days.isEmpty()) return false
        val mask = settings.days.fold(0) { bits, day -> bits or dayBit(day) }
        val saved = prefs.edit()
            .putBoolean("enabled", settings.enabled)
            .putInt("days", mask)
            .putInt("hour", settings.hour)
            .putInt("minute", settings.minute)
            .remove("time").remove("zone").remove("token")
            .commit()
        if (!saved) return false
        cancelAlarm()
        notifications?.cancel(NOTIFICATION_ID)
        refreshLocked(recalculate = true)
        true
    }

    fun refresh(): ReminderStatus = synchronized(lock) { refreshLocked(recalculate = false) }

    internal fun onClockChanged() {
        synchronized(lock) { refreshLocked(recalculate = true) }
    }

    private fun refreshLocked(recalculate: Boolean): ReminderStatus {
        val choice = settings()
        if (!choice.enabled) {
            cancelAlarm()
            notifications?.cancel(NOTIFICATION_ID)
            clearOccurrence()
            return ReminderStatus.DISABLED
        }
        if (!canNotify()) {
            cancelAlarm()
            notifications?.cancel(NOTIFICATION_ID)
            clearOccurrence()
            return ReminderStatus.NOTIFICATIONS_BLOCKED
        }
        val manager = alarms ?: return ReminderStatus.UNAVAILABLE
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        val last = occurrence()
        val current = if (!recalculate && last?.stillRelevant(now, zone) == true) {
            last
        } else {
            val next = choice.nextAfter(now, zone) ?: return ReminderStatus.UNAVAILABLE
            ReminderOccurrence(next, zone.id, UUID.randomUUID().toString())
        }
        if (last != current && !saveOccurrence(current)) return ReminderStatus.UNAVAILABLE
        return try {
            val pending = PendingIntent.getBroadcast(app, ALARM_REQUEST, alarmIntent(current.token),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, current.time.toEpochMilli(), pending)
            ReminderStatus.SCHEDULED
        } catch (_: IllegalStateException) {
            cancelAlarm()
            clearOccurrence()
            ReminderStatus.UNAVAILABLE
        } catch (_: SecurityException) {
            cancelAlarm()
            clearOccurrence()
            ReminderStatus.UNAVAILABLE
        }
    }

    internal fun onAlarm(token: String?) {
        synchronized(lock) {
            val current = occurrence() ?: return
            if (token != current.token || !clearOccurrence()) return
            if (current.shouldNotify(settings(), canNotify(), token, Instant.now(), ZoneId.systemDefault())) {
                showNotification()
            }
            refreshLocked(recalculate = true)
        }
    }

    private fun canNotify(): Boolean {
        val manager = notifications ?: return false
        if (needsNotificationPermission() || !manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, app.getString(R.string.home_reminder_channel), NotificationManager.IMPORTANCE_DEFAULT,
        ))
        val channel = manager.getNotificationChannel(CHANNEL) ?: return false
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    @SuppressLint("MissingPermission") // The permission and reminder channel were checked for this alarm.
    private fun showNotification() {
        val title = app.getString(R.string.home_reminder_notification_title)
        val body = app.getString(R.string.home_reminder_notification_body)
        val openPlan = Intent(app, MainActivity::class.java)
            .setAction(ACTION_OPEN_PLAN)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val opening = PendingIntent.getActivity(app, OPEN_REQUEST, openPlan,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(app, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(app)
        }
        try {
            notifications?.notify(NOTIFICATION_ID, builder.setSmallIcon(R.drawable.ic_cleaning_reminder)
                .setContentTitle(title).setContentText(body).setContentIntent(opening).setAutoCancel(true)
                .setCategory(Notification.CATEGORY_REMINDER).build())
        } catch (_: SecurityException) {
            // Permission may be revoked after the OS check and before notify().
        }
    }

    private fun alarmIntent(token: String? = null): Intent = Intent(app, CleaningReminderReceiver::class.java)
        .setAction(ACTION_ALARM).putExtra(EXTRA_TOKEN, token)

    private fun cancelAlarm() {
        val pending = PendingIntent.getBroadcast(app, ALARM_REQUEST, alarmIntent(),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
        if (pending != null) {
            alarms?.cancel(pending)
            pending.cancel()
        }
    }

    private fun occurrence(): ReminderOccurrence? = runCatching {
        val token = prefs.getString("token", null) ?: return null
        val zone = prefs.getString("zone", null) ?: return null
        if (!prefs.contains("time")) return null
        ReminderOccurrence(Instant.ofEpochMilli(prefs.getLong("time", 0)), zone, token)
    }.getOrNull()

    @SuppressLint("ApplySharedPref") // Alarm delivery must observe the exact scheduled token.
    private fun saveOccurrence(current: ReminderOccurrence): Boolean = prefs.edit()
        .putLong("time", current.time.toEpochMilli()).putString("zone", current.zoneId)
        .putString("token", current.token).commit()

    @SuppressLint("ApplySharedPref") // Consume an alarm before showing it to prevent duplicate delivery.
    private fun clearOccurrence(): Boolean = !prefs.contains("token") ||
        prefs.edit().remove("time").remove("zone").remove("token").commit()

    companion object {
        const val ACTION_OPEN_PLAN = "com.jonkryl.homesession.action.OPEN_REMINDER_PLAN"
        const val NOTIFICATION_PERMISSION = Manifest.permission.POST_NOTIFICATIONS
        internal const val ACTION_ALARM = "com.jonkryl.homesession.action.CLEANING_REMINDER_ALARM"
        internal const val EXTRA_TOKEN = "reminder_token"
        private const val CHANNEL = "cleaning_reminders"
        private const val ALARM_REQUEST = 480
        private const val OPEN_REQUEST = 481
        private const val NOTIFICATION_ID = 482
        private const val DEFAULT_MASK = 0b0001001
        private val lock = Any()

        private fun dayBit(day: DayOfWeek): Int = 1 shl (day.value - 1)
    }
}

class CleaningReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reminders = CleaningReminderController(context)
        when (intent.action) {
            CleaningReminderController.ACTION_ALARM ->
                reminders.onAlarm(intent.getStringExtra(CleaningReminderController.EXTRA_TOKEN))
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> reminders.onClockChanged()
        }
    }
}
