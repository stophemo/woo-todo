package com.wootodo.ui

import com.wootodo.R
import com.wootodo.domain.Task
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskStatus
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskRowActionsTest {
    @Test
    fun `待办任务提供完成 Pass 编辑与删除`() {
        assertEquals(
            listOf(
                TaskRowAction.COMPLETE,
                TaskRowAction.PASS,
                TaskRowAction.EDIT,
                TaskRowAction.DELETE,
            ),
            taskRowActions(TaskStatus.PENDING),
        )
    }

    @Test
    fun `已完成任务只能撤销完成或查看详情`() {
        assertEquals(
            listOf(TaskRowAction.REOPEN, TaskRowAction.EDIT),
            taskRowActions(TaskStatus.COMPLETED),
        )
    }

    @Test
    fun `Pass任务只能查看详情`() {
        assertEquals(listOf(TaskRowAction.EDIT), taskRowActions(TaskStatus.PASS))
    }

    @Test
    fun `右滑只在可逆状态生效`() {
        assertEquals(TaskRowAction.COMPLETE, swipeRightAction(TaskStatus.PENDING))
        assertEquals(TaskRowAction.REOPEN, swipeRightAction(TaskStatus.COMPLETED))
        assertNull(swipeRightAction(TaskStatus.PASS))
    }

    @Test
    fun `左滑删除只对待办任务生效`() {
        assertEquals(TaskRowAction.DELETE, swipeLeftAction(TaskStatus.PENDING))
        assertNull(swipeLeftAction(TaskStatus.COMPLETED))
        assertNull(swipeLeftAction(TaskStatus.PASS))
    }

    @Test
    fun `已结算任务的编辑入口改为查看详情`() {
        assertEquals(R.string.task_menu_edit, TaskRowAction.EDIT.labelRes(TaskStatus.PENDING))
        assertEquals(R.string.task_menu_view, TaskRowAction.EDIT.labelRes(TaskStatus.COMPLETED))
        assertEquals(R.string.task_menu_view, TaskRowAction.EDIT.labelRes(TaskStatus.PASS))
    }

    @Test
    fun `已结算任务为只读`() {
        assertEquals(false, isReadOnly(TaskStatus.PENDING))
        assertEquals(true, isReadOnly(TaskStatus.COMPLETED))
        assertEquals(true, isReadOnly(TaskStatus.PASS))
    }

    @Test
    fun `撤销删除保留原任务全部可编辑字段`() {
        val task = Task(
            id = "task-1",
            seriesId = "series-1",
            title = "写周报",
            categoryId = "side",
            startDate = LocalDate.of(2026, 7, 13),
            endDate = LocalDate.of(2026, 7, 19),
            status = TaskStatus.PENDING,
            sortOrder = 4,
            createdAt = 1_000,
            updatedAt = 2_000,
            settledAt = null,
            reminderDate = LocalDate.of(2026, 7, 16),
            reminderTime = LocalTime.of(9, 30),
            recurrence = TaskRecurrence.DAILY,
            scheduleVersion = 2,
            repeatEveryDays = 7,
            alarmEnabled = true,
        )

        val draft = task.toRestoreDraft()

        assertEquals(task.title, draft.title)
        assertEquals(task.categoryId, draft.categoryId)
        assertEquals(task.startDate, draft.startDate)
        assertEquals(task.endDate, draft.endDate)
        assertEquals(task.sortOrder, draft.sortOrder)
        assertEquals(task.reminderDate, draft.reminderDate)
        assertEquals(task.reminderTime, draft.reminderTime)
        assertEquals(task.recurrence, draft.recurrence)
        assertEquals(task.scheduleVersion, draft.scheduleVersion)
        assertEquals(task.repeatEveryDays, draft.repeatEveryDays)
        assertEquals(task.alarmEnabled, draft.alarmEnabled)
    }
}
