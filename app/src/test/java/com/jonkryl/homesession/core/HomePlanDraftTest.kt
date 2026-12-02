package com.jonkryl.homesession.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HomePlanDraftTest {
    @Test
    fun explicitQuickStartCanUseAnEmptyScheduleWithExistingRooms() {
        val disk = JsonMemoryPersistence()
        val store = testStore(disk)
        store.initializeEmpty()
        val kitchen = store.saveRoom("kitchen")
        val balcony = store.saveRoom("Balcony")
        val before = store.state
        val writesBefore = disk.writes

        assertTrue(before.tasks.isEmpty())
        assertNull(before.planDraft)
        val plan = store.startFiveMinutePlanWithTemplates("en-US")

        assertEquals(PlanOutcome.READY, plan.outcome)
        assertEquals(5, plan.totalMinutes)
        assertEquals(0, plan.remainingMinutes)
        assertEquals("Clear and wipe the worktop", plan.items.single().title)
        assertEquals("kitchen", plan.items.single().roomName)
        assertEquals(listOf(kitchen, balcony), store.state.rooms.take(2))
        assertEquals(4, store.state.rooms.size)
        assertEquals(9, store.state.tasks.size)
        assertEquals(writesBefore + 1, disk.writes)
        assertEquals(plan.items.map { it.taskId }, store.state.planDraft?.taskIds)
        assertNull(store.state.activeSession)
        assertTrue(store.state.history.isEmpty())
        assertThrows(IllegalStateException::class.java) {
            store.startFiveMinutePlanWithTemplates("ru-RU")
        }
        assertEquals(9, store.state.tasks.size)
    }

    @Test
    fun filteredDraftSwitchesRoomsWithoutEditingTheSchedule() {
        val disk = JsonMemoryPersistence()
        val store = testStore(disk)
        val kitchen = store.saveRoom("Kitchen")
        val hall = store.saveRoom("Hall")
        val first = store.newTask("Sweep the kitchen", 3, 5, kitchen.id)
        val second = store.newTask("Wipe the hall shelves", 4, 5, hall.id)
        val originalSchedule = store.state.tasks

        assertEquals(listOf(first.id), store.preparePlan(5, kitchen.id).items.map { it.taskId })
        val restarted = testStore(disk)
        assertEquals(kitchen.id, restarted.state.planDraft?.roomId)
        val hallPlan = restarted.preparePlan(5, hall.id)
        assertEquals(listOf(second.id), hallPlan.items.map { it.taskId })
        assertEquals(1, hallPlan.remainingMinutes)
        assertTrue(hallPlan.excluded.isEmpty())
        assertEquals(originalSchedule, restarted.state.tasks)

        restarted.deleteRoom(hall.id)
        assertNull(restarted.state.planDraft)
        assertEquals(originalSchedule.first(), restarted.state.tasks.first())
        assertNull(restarted.state.tasks[1].roomId)
    }

    @Test
    fun validReplacementSurvivesRestartAndSessionUsesItsExactOrder() {
        val disk = JsonMemoryPersistence()
        val store = testStore(disk)
        val kitchen = store.saveRoom("Kitchen")
        val hall = store.saveRoom("Hall")
        val original = store.newTask("Worktop", 10, 4, kitchen.id,
            lastDone = store.today.minusDays(8), priority = TaskPriority.HIGH)
        val remaining = store.newTask("Mirror", 4, 1, kitchen.id)
        val alternate = store.newTask("Pantry", 8, 1, kitchen.id, priority = TaskPriority.LOW)
        val tooLong = store.newTask("Fridge", 12, 1, kitchen.id)
        val notDue = store.newTask("Shelf", 7, 4, kitchen.id, lastDone = store.today)
        val otherRoom = store.newTask("Floor", 6, 1, hall.id)
        val schedule = store.state.tasks

        val initial = store.preparePlan(15, kitchen.id)
        assertEquals(listOf(original.id, remaining.id), initial.items.map { it.taskId })
        assertEquals(listOf(alternate.id), store.replacementOptions(15, kitchen.id, original.id).map { it.taskId })
        for (invalid in listOf(remaining, tooLong, notDue, otherRoom)) {
            assertThrows(IllegalArgumentException::class.java) {
                store.replacePlanTask(15, kitchen.id, original.id, invalid.id)
            }
        }
        val replaced = store.replacePlanTask(15, kitchen.id, original.id, alternate.id)
        assertEquals(listOf(alternate.id, remaining.id), replaced.items.map { it.taskId })
        assertEquals(12, replaced.totalMinutes)
        assertEquals(3, replaced.remainingMinutes)
        assertEquals(ExclusionReason.MANUAL, replaced.excluded.first { it.taskId == original.id }.reason)

        val reopened = testStore(disk)
        assertEquals(replaced, reopened.preparePlan(15, kitchen.id))
        assertEquals(schedule, reopened.state.tasks)
        assertEquals(replaced, reopened.startSession(15, kitchen.id))
        assertNull(reopened.state.planDraft)
        assertEquals(replaced.items, reopened.state.activeSession?.items)
        assertEquals(schedule, reopened.state.tasks)
        assertTrue(reopened.state.history.isEmpty())
    }

    @Test
    fun staleManualChoiceRequiresAnExplicitRefreshInsteadOfStartingAnUnexpectedTask() {
        val store = testStore()
        val first = store.newTask("Counter", 5, 2, null, priority = TaskPriority.HIGH)
        val second = store.newTask("Mirror", 4, 2, null)
        store.preparePlan(5)
        store.replacePlanTask(5, null, first.id, second.id)
        store.saveTask(second.copy(lastDone = store.today))

        assertEquals(PlanOutcome.NEEDS_REFRESH, store.planSession(5).outcome)
        assertEquals(PlanOutcome.NEEDS_REFRESH, store.startSession(5).outcome)
        assertNull(store.state.activeSession)
        assertEquals(listOf(second.id), store.state.planDraft?.taskIds)
        val refreshed = store.resetPlan(5)
        assertEquals(listOf(first.id), refreshed.items.map { it.taskId })
        assertEquals(store.today, store.state.tasks.last().lastDone)
    }

    @Test
    fun failedWritesNeverPublishTemplatesReplacementOrActiveSession() {
        val disk = JsonMemoryPersistence()
        val store = testStore(disk)
        store.initializeEmpty()
        val initial = store.state
        disk.failWrites = true
        assertThrows(IOException::class.java) {
            store.startFiveMinutePlanWithTemplates("ru")
        }
        assertEquals(initial, store.state)
        assertEquals(initial, disk.load())

        disk.failWrites = false
        val task = store.newTask("Counter", 5, 2, null, priority = TaskPriority.HIGH)
        val replacement = store.newTask("Mirror", 4, 2, null)
        store.preparePlan(5)
        val proposed = store.state
        disk.failWrites = true
        assertThrows(IOException::class.java) {
            store.replacePlanTask(5, null, task.id, replacement.id)
        }
        assertEquals(proposed, store.state)
        assertEquals(proposed, disk.load())

        disk.failWrites = false
        store.replacePlanTask(5, null, task.id, replacement.id)
        val customized = store.state
        disk.failWrites = true
        assertThrows(IOException::class.java) { store.startSession(5) }
        assertEquals(customized, store.state)
        assertEquals(customized, disk.load())
    }

    @Test
    fun originalVersionOneStateStillLoadsWithoutADraft() {
        val legacy = """{"version":1,"onboardingComplete":true,
            "rooms":[{"id":"hall","name":"Hall"}],
            "tasks":[{"id":"task","title":"Sweep","durationMinutes":5,"intervalDays":3,"roomId":"hall",
            "lastDone":"2026-09-20","priority":"NORMAL","lastDoneCompletionId":null}],
            "history":[],"activeSession":null}""".trimIndent()

        val state = HomeJson.decode(legacy)
        assertNull(state.planDraft)
        assertEquals("Sweep", state.tasks.single().title)
        assertEquals("2026-09-20", state.tasks.single().lastDone.toString())
        assertFalse(HomeJson.encode(state).contains("planDraft"))
    }
}
