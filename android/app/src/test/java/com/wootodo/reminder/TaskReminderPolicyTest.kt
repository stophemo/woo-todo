package com.wootodo.reminder

import com.wootodo.domain.Task
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskStatus
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskReminderPolicyTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun `按任务日期与固定时区生成触发时间`() {
        val task = task(reminderTime = LocalTime.of(23, 10))

        assertEquals(
            Instant.parse("2026-07-21T15:10:00Z"),
            TaskReminderPolicy.triggerAt(task, zone),
        )
    }

    @Test
    fun `提醒锚点优先开始日期否则结束日期`() {
        val startAnchored = task(reminderTime = LocalTime.of(23, 10)).copy(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 25),
        )
        assertEquals(
            Instant.parse("2026-07-21T15:10:00Z"),
            TaskReminderPolicy.triggerAt(startAnchored, zone),
        )

        val endAnchored = task(reminderTime = LocalTime.of(23, 10)).copy(
            startDate = null,
            endDate = LocalDate.of(2026, 7, 25),
        )
        assertEquals(
            Instant.parse("2026-07-25T15:10:00Z"),
            TaskReminderPolicy.triggerAt(endAnchored, zone),
        )
    }

    @Test
    fun `显式提醒日期优先于任务日期`() {
        val task = task(reminderTime = LocalTime.of(23, 10)).copy(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 25),
            reminderDate = LocalDate.of(2026, 7, 23),
        )

        assertEquals(
            Instant.parse("2026-07-23T15:10:00Z"),
            TaskReminderPolicy.triggerAt(task, zone),
        )
    }

    @Test
    fun `显式提醒晚于单日任务日期仍排程`() {
        val task = task(reminderTime = LocalTime.of(19, 0)).copy(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            reminderDate = LocalDate.of(2026, 7, 25),
        )

        assertEquals(
            Instant.parse("2026-07-25T11:00:00Z"),
            TaskReminderPolicy.triggerAt(task, zone),
        )
    }

    @Test
    fun `每天重复的长区间显式提醒晚于结束日仍排程`() {
        val task = task(reminderTime = LocalTime.of(19, 0)).copy(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 22),
            reminderDate = LocalDate.of(2026, 7, 23),
            recurrence = TaskRecurrence.DAILY,
        )

        assertEquals(
            Instant.parse("2026-07-23T11:00:00Z"),
            TaskReminderPolicy.triggerAt(task, zone),
        )
    }

    @Test
    fun `重复周期显式提醒可以提前于 occurrence 起点`() {
        val task = task(reminderTime = LocalTime.of(19, 0)).copy(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = null,
            reminderDate = LocalDate.of(2026, 7, 18),
            recurrence = TaskRecurrence.DAILY,
            scheduleVersion = 2,
            repeatEveryDays = 7,
        )

        assertEquals(
            Instant.parse("2026-07-18T11:00:00Z"),
            TaskReminderPolicy.triggerAt(task, zone),
        )
    }

    @Test
    fun `无日期一次性任务使用显式提醒日期`() {
        val task = task(reminderTime = LocalTime.of(19, 0)).copy(
            startDate = null,
            endDate = null,
            reminderDate = LocalDate.of(2026, 7, 21),
        )

        assertEquals(
            Instant.parse("2026-07-21T11:00:00Z"),
            TaskReminderPolicy.triggerAt(task, zone),
        )
    }

    @Test
    fun `已完成无日期或无时间的任务不排程`() {
        assertNull(TaskReminderPolicy.triggerAt(task(reminderTime = null), zone))
        assertNull(
            TaskReminderPolicy.triggerAt(
                task(reminderTime = LocalTime.NOON).copy(status = TaskStatus.COMPLETED),
                zone,
            ),
        )
        assertNull(
            TaskReminderPolicy.triggerAt(
                task(reminderTime = LocalTime.NOON).copy(
                    startDate = null,
                    endDate = null,
                ),
                zone,
            ),
        )
    }

    @Test
    fun `v3 省略提醒方式时仍按普通通知投递`() {
        val task = task(reminderTime = LocalTime.of(19, 0)).copy(
            recurrence = TaskRecurrence.DAILY,
            scheduleVersion = 3,
            repeatEveryDays = 1,
            repeatRule = "D:1",
            reminderMode = null,
        )
        val trigger = Instant.parse("2026-07-21T11:00:00Z")

        assertEquals(trigger, TaskReminderPolicy.triggerAt(task, zone))
        assertTrue(
            TaskReminderPolicy.isDeliverable(
                task = task,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
                zoneId = zone,
            ),
        )
        assertNull(TaskReminderPolicy.triggerAt(task.copy(reminderTime = null), zone))
    }

    @Test
    fun `闹钟开关不改变触发时刻`() {
        val normal = task(reminderTime = LocalTime.of(19, 0))
        val alarm = normal.copy(alarmEnabled = true)

        assertEquals(
            TaskReminderPolicy.triggerAt(normal, zone),
            TaskReminderPolicy.triggerAt(alarm, zone),
        )
    }

    private fun task(reminderTime: LocalTime?): Task = Task(
        id = "00000000-0000-4000-8000-000000000001",
        seriesId = "00000000-0000-4000-8000-000000000001",
        title = "测试提醒",
        categoryId = "main",
        startDate = LocalDate.of(2026, 7, 21),
        endDate = LocalDate.of(2026, 7, 21),
        status = TaskStatus.PENDING,
        sortOrder = 0,
        createdAt = 1,
        updatedAt = 1,
        settledAt = null,
        reminderTime = reminderTime,
    )
}
