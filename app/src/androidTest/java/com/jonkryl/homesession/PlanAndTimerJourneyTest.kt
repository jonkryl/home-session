package com.jonkryl.homesession

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.jonkryl.homesession.core.HomeRepository
import com.jonkryl.homesession.core.TaskPriority
import com.jonkryl.homesession.reminders.CleaningReminderController
import com.jonkryl.homesession.reminders.ReminderStatus
import com.jonkryl.homesession.timing.SessionTimerController
import com.jonkryl.homesession.timing.SessionTimerState
import org.hamcrest.CoreMatchers.containsString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class PlanAndTimerJourneyTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun resetTestData() {
        listOf("", ".bak", ".new").forEach { context.deleteFile(HomeRepository.FILE_NAME + it) }
        context.getSharedPreferences("cleaning-session-timer", 0).edit().clear().commit()
        context.getSharedPreferences("ad_privacy", 0).edit().putBoolean("choice_set", true)
            .putBoolean("personalized", false).commit()
    }

    @Test
    fun samplePreviewRequiresConfirmationAndOpensARealFiveMinutePlan() {
        ActivityScenario.launch(MainActivity::class.java).use {
            tap(R.id.home_quick_five)
            onView(withText(R.string.cancel)).perform(click())
            assertTrue(savedState().tasks.isEmpty())
            tap(R.id.home_quick_five)
            onView(withText(R.string.quick_five_accept)).perform(click())
            val saved = savedState()
            val draft = requireNotNull(saved.planDraft)
            assertEquals(5, draft.budgetMinutes)
            assertTrue(draft.taskIds.isNotEmpty())
            assertTrue(saved.history.isEmpty())
            assertNull(saved.activeSession)
            onView(withId(R.id.plan_total)).check(matches(withText(containsString("5"))))
            tap(R.id.plan_start)
            assertEquals(draft.taskIds, savedState().activeSession?.items?.map { item -> item.taskId })
        }
    }

    @Test
    fun roomAndReplacementSurviveReopenAndTimerExpiryLeavesTheJournalUntouched() {
        val repo = HomeRepository(context)
        repo.initializeEmpty()
        val kitchen = repo.saveRoom("Kitchen")
        val hall = repo.saveRoom("Hall")
        val counter = repo.newTask("Counter", 4, 7, kitchen.id, priority = TaskPriority.HIGH)
        val handle = repo.newTask("Handle", 2, 7, kitchen.id)
        val hallRug = repo.newTask("Rug", 5, 7, hall.id)
        ActivityScenario.launch(MainActivity::class.java).use {
            tap(R.id.home_pick_5)
            tap(R.id.plan_room_scope)
            onView(withText(hall.name)).perform(click())
            assertEquals(listOf(hallRug.id), savedState().planDraft?.taskIds)
            tap(R.id.plan_room_scope)
            onView(withText(kitchen.name)).perform(click())
            assertEquals(listOf(counter.id), savedState().planDraft?.taskIds)
            onView(withContentDescription(context.getString(R.string.plan_replace_accessibility, counter.title)))
                .perform(scrollTo(), click())
            onView(withText(context.getString(R.string.plan_replace_choice, handle.title, handle.durationMinutes)))
                .perform(click())
            assertEquals(listOf(handle.id), savedState().planDraft?.taskIds)
            onView(withId(R.id.plan_remaining)).check(matches(withText(context.getString(R.string.plan_remaining, 3))))
            assertNull(savedState().tasks.first { task -> task.id == counter.id }.lastDone)
            assertTrue(savedState().history.isEmpty())
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            tap(R.id.home_resume_plan)
            tap(R.id.plan_start)
            val session = requireNotNull(savedState().activeSession)
            assertEquals(listOf(handle.id), session.items.map { it.taskId })
            assertNull(savedState().planDraft)
            val timer = SessionTimerController(context)
            assertEquals(SessionTimerState.OFF, timer.reading(session.id).state)
            tap(R.id.timer_action)
            tap(R.id.timer_action)
            val paused = timer.reading(session.id)
            assertEquals(SessionTimerState.PAUSED, paused.state)
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.recreate()
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertEquals(paused, SessionTimerController(context).reading(session.id))
            tap(R.id.timer_action)
            assertEquals(SessionTimerState.RUNNING, timer.reading(session.id).state)

            // Shorten the saved deadline while backgrounded so the real clock can expire it here.
            scenario.moveToState(Lifecycle.State.CREATED)
            context.getSharedPreferences("cleaning-session-timer", 0).edit().putLong("remaining", 1).commit()
            scenario.moveToState(Lifecycle.State.RESUMED)
            onView(withId(R.id.timer_readout)).perform(scrollTo()).check(matches(withText(R.string.timer_expired)))
            assertEquals(0, savedState().activeSession?.completedCount)
            assertTrue(savedState().history.isEmpty())
        }
    }

    @Test
    fun notificationDenialKeepsSettingsAndDisablingCancelsTheActualAlarm() {
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        val reminder = CleaningReminderController(context)
        assumeTrue(reminder.needsNotificationPermission())
        HomeRepository(context).initializeEmpty()
        assertTrue(reminder.save(reminder.settings().copy(enabled = false)))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val deny = By.res(Pattern.compile(".*:id/permission_deny_button"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            tap(R.id.home_reminder)
            onView(withId(R.id.reminder_enabled)).perform(scrollTo(), click())
            onView(withText(R.string.cleaning_reminder_save)).perform(click())
            val permissionButton = device.wait(Until.findObject(deny), 10_000)
            assertTrue("The app must ask for notification permission", permissionButton != null)
            permissionButton!!.click()
            device.waitForIdle(1_000)
            assertTrue(reminder.settings().enabled)
            assertEquals(ReminderStatus.NOTIFICATIONS_BLOCKED, reminder.refresh())
            assertFalse(scheduledReminderPresent())

            instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
                CleaningReminderController.NOTIFICATION_PERMISSION)
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            assertEquals(ReminderStatus.SCHEDULED, reminder.refresh())
            assertTrue(scheduledReminderPresent())
            tap(R.id.home_reminder)
            onView(withId(R.id.reminder_enabled)).perform(scrollTo(), click())
            onView(withText(R.string.cleaning_reminder_save)).perform(click())
            assertFalse(reminder.settings().enabled)
            assertEquals(ReminderStatus.DISABLED, reminder.refresh())
            assertFalse(scheduledReminderPresent())
        }
    }

    private fun scheduledReminderPresent(): Boolean {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val pendingSection = Regex("(?:\\d+ pending alarms?|pending alarm batches):", RegexOption.IGNORE_CASE)
        val reminderTag = "tag=*walarm*:${context.packageName}.action.CLEANING_REMINDER_ALARM"
        return ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("dumpsys alarm"))
            .bufferedReader().useLines { lines ->
                lines.dropWhile { !pendingSection.matches(it.trim()) }
                    .drop(1)
                    .takeWhile { it.isBlank() || it.startsWith("    ") }
                    .any { it.trim() == reminderTag }
            }
    }
}
