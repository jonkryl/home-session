package com.jonkryl.homesession.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Only tasks due on the local calendar day are suggested; a fresh task is never invented to fill time. */
object HomePlanner {
    val BUDGETS: Set<Int> = setOf(5, 15, 30)
    fun dueDate(task: HomeTask): LocalDate? = task.lastDone?.plusDays(task.intervalDays.toLong())
    fun daysUntilDue(task: HomeTask, today: LocalDate): Long? = dueDate(task)?.let { ChronoUnit.DAYS.between(today, it) }
    fun status(task: HomeTask, today: LocalDate): TaskStatus {
        val days = daysUntilDue(task, today) ?: return TaskStatus.OVERDUE
        return when {
            days <= 0 -> TaskStatus.OVERDUE
            days <= 2 -> TaskStatus.SOON
            else -> TaskStatus.FRESH
        }
    }

    fun reason(task: HomeTask, today: LocalDate): SelectionReason {
        // With no history we treat the task as moderately due, rather than assuming infinite age.
        // Known severe overdue age can therefore outrank a newly created task.
        val lastDone = task.lastDone ?: return SelectionReason(ReasonKind.NEVER_DONE, 0, 150 + task.priority.scoreBonus)
        val overdue = maxOf(0, ChronoUnit.DAYS.between(dueDate(task), today))
        val age = maxOf(0, ChronoUnit.DAYS.between(lastDone, today))
        // Relative age lets a daily task ignored for a week outrank a recently due monthly task.
        val score = age * 100 / task.intervalDays + task.priority.scoreBonus
        return SelectionReason(if (overdue == 0L) ReasonKind.DUE_TODAY else ReasonKind.OVERDUE, overdue, score)
    }

    fun plan(state: HomeState, budgetMinutes: Int, today: LocalDate, roomId: String? = null): SessionPlan =
        buildPlan(state, budgetMinutes, today, roomId, null)

    internal fun planDraft(state: HomeState, draft: PlanDraft, today: LocalDate): SessionPlan =
        buildPlan(state, draft.budgetMinutes, today, draft.roomId, draft.takeIf { it.omittedTaskIds.isNotEmpty() })

    internal fun replacementOptions(
        state: HomeState,
        plan: SessionPlan,
        roomId: String?,
        taskId: String,
    ): List<SessionItem> {
        val selected = plan.items.firstOrNull { it.taskId == taskId } ?: return emptyList()
        val capacity = plan.remainingMinutes + selected.durationMinutes
        val usedTaskIds = plan.items.mapTo(mutableSetOf(), SessionItem::taskId)
        return dueItems(state, plan.plannedOn, roomId).filter {
            it.taskId !in usedTaskIds && it.durationMinutes <= capacity
        }
    }

    private fun buildPlan(
        state: HomeState,
        budgetMinutes: Int,
        today: LocalDate,
        roomId: String?,
        draft: PlanDraft?,
    ): SessionPlan {
        require(budgetMinutes in BUDGETS) { "Choose a 5, 15 or 30 minute session" }
        validateDate(today)
        validateState(state)
        require(roomId == null || state.rooms.any { it.id == roomId }) { "Unknown plan room" }
        val due = dueItems(state, today, roomId)
        val selection = if (draft == null) due else {
            val byId = due.associateBy(SessionItem::taskId)
            draft.taskIds.mapNotNull(byId::get)
        }
        var remaining = budgetMinutes
        val items = mutableListOf<SessionItem>()
        for (item in selection) {
            if (item.durationMinutes <= remaining) {
                items += item
                remaining -= item.durationMinutes
            }
        }
        val includedIds = items.mapTo(mutableSetOf(), SessionItem::taskId)
        val excluded = due.mapNotNull { item ->
            val reason = when {
                item.taskId in includedIds -> return@mapNotNull null
                draft != null && item.taskId in draft.omittedTaskIds -> ExclusionReason.MANUAL
                draft != null && item.taskId in draft.taskIds -> ExclusionReason.TASK_UPDATED
                item.durationMinutes > budgetMinutes -> ExclusionReason.TOO_LONG
                item.durationMinutes > remaining -> ExclusionReason.BUDGET
                else -> return@mapNotNull null
            }
            ExcludedTask(item.taskId, item.title, item.durationMinutes, reason)
        }
        val outcome = when {
            items.isNotEmpty() -> PlanOutcome.READY
            due.isEmpty() -> PlanOutcome.NO_DUE_TASKS
            draft != null && due.any { it.durationMinutes <= budgetMinutes } -> PlanOutcome.NEEDS_REFRESH
            else -> PlanOutcome.NO_TASK_FITS
        }
        return SessionPlan(budgetMinutes, today, items, excluded, outcome)
    }

    private fun dueItems(state: HomeState, today: LocalDate, roomId: String?): List<SessionItem> {
        val roomNames = state.rooms.associate { it.id to it.name }
        return state.tasks.asSequence()
            .filter { (roomId == null || it.roomId == roomId) && status(it, today) == TaskStatus.OVERDUE }
            .map { SessionItem(it.id, it.title, roomNames[it.roomId], it.durationMinutes, it.priority, reason(it, today)) }
            .sortedWith(compareByDescending<SessionItem> { it.reason.urgencyScore }
                .thenByDescending { it.reason.daysOverdue }
                .thenBy { it.taskId })
            .toList()
    }
}
