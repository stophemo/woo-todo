package com.wootodo.domain

import com.wootodo.data.TaskEntity
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecurringTaskSettlerTest {
    private val today = LocalDate.of(2026, 11, 20)
    private val now = today.atTime(12, 0).atZone(TaskDateRules.zoneId).toInstant().toEpochMilli()

    @Test
    fun `未完成的每日任务记为放弃并生成今天的新任务`() {
        val task = task("检查库存", LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 19))

        val result = RecurringTaskSettler.settle(listOf(task), today, now)

        assertEquals(1, result.updatedTasks.size)
        assertEquals(TaskStatus.PASS, result.updatedTasks.single().status)
        assertEquals(1, result.createdTasks.size)
        val next = result.createdTasks.single()
        assertEquals("检查库存", next.title)
        assertEquals(task.seriesId, next.seriesId)
        assertEquals(TaskStatus.PENDING, next.status)
        assertEquals(today, next.startDate)
        // 旧版 end == start 按无限系列处理，新实例没有固定截止日。
        assertEquals(null, next.endDate)
        assertEquals(TaskRecurrence.DAILY, next.recurrence)
        assertEquals(
            RecurringTaskSettler.occurrenceId(task.seriesId, today),
            next.id,
        )
    }

    @Test
    fun `连续漏做只放弃上一条并只补今天一期`() {
        val task = task("检查库存", LocalDate.of(2026, 11, 17), LocalDate.of(2026, 11, 17))

        val result = RecurringTaskSettler.settle(listOf(task), today, now)

        assertEquals(1, result.updatedTasks.size)
        assertEquals(TaskStatus.PASS, result.updatedTasks.single().status)
        assertEquals(1, result.createdTasks.size)
        val pending = result.createdTasks.single()
        assertEquals(TaskStatus.PENDING, pending.status)
        assertEquals(today, pending.startDate)
        // 中间漏掉的日期不伪造历史记录。
        assertEquals(
            RecurringTaskSettler.occurrenceId(task.seriesId, today),
            pending.id,
        )
    }

    @Test
    fun `显式提醒日期按两次开始日期之差平移`() {
        val task = task(
            "跨日提醒",
            LocalDate.of(2026, 11, 18),
            null,
        ).copy(
            scheduleVersion = TaskScheduleRules.VERSION,
            reminderDate = LocalDate.of(2026, 11, 17),
            reminderTime = LocalTime.of(9, 0),
        )

        val next = RecurringTaskSettler.settle(listOf(task), today, now).createdTasks.single()

        assertEquals(today, next.startDate)
        assertEquals(null, next.endDate)
        assertEquals(today.minusDays(1), next.reminderDate)
        assertEquals(LocalTime.of(9, 0), next.reminderTime)
    }

    @Test
    fun `已完成的上一条不会改写但仍生成下一条`() {
        val task = task(
            "检查库存",
            LocalDate.of(2026, 11, 19),
            LocalDate.of(2026, 11, 19),
        ).copy(
            status = TaskStatus.COMPLETED,
            settledAt = today.minusDays(1).atTime(12, 0)
                .atZone(TaskDateRules.zoneId).toInstant().toEpochMilli(),
        )

        val result = RecurringTaskSettler.settle(listOf(task), today, now)

        assertTrue(result.updatedTasks.isEmpty())
        assertEquals(1, result.createdTasks.size)
        assertEquals(today, result.createdTasks.single().startDate)
    }

    @Test
    fun `重复结算保持幂等`() {
        val task = task("检查库存", LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 19))
        val first = RecurringTaskSettler.settle(listOf(task), today, now)
        val settled = listOf(task)
            .filterNot { original -> first.updatedTasks.any { it.id == original.id } } +
            first.updatedTasks + first.createdTasks

        val second = RecurringTaskSettler.settle(settled, today, now)

        assertTrue(second.isEmpty)
    }

    @Test
    fun `删除下一条后序列停止`() {
        val task = task("检查库存", LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 19))
        val nextId = RecurringTaskSettler.occurrenceId(task.seriesId, today)

        val result = RecurringTaskSettler.settle(
            listOf(task),
            today,
            now,
            deletedTaskIds = setOf(nextId),
        )

        assertTrue(result.createdTasks.isEmpty())
    }

    @Test
    fun `一次性任务不参与重复结算`() {
        val task = task(
            "一次性",
            LocalDate.of(2026, 11, 19),
            LocalDate.of(2026, 11, 19),
            TaskRecurrence.ONCE,
        )

        val result = RecurringTaskSettler.settle(listOf(task), today, now)

        assertTrue(result.isEmpty)
    }


    @Test
    fun `旧版长区间已完成只恢复今天一期不伪造历史`() {
        val task = task(
            "十年库存",
            LocalDate.of(2010, 1, 1),
            LocalDate.of(2030, 1, 1),
        ).copy(
            status = TaskStatus.COMPLETED,
            settledAt = LocalDate.of(2015, 6, 1).atTime(10, 0)
                .atZone(TaskDateRules.zoneId).toInstant().toEpochMilli(),
        )

        val result = RecurringTaskSettler.settle(listOf(task), today, now)

        assertTrue(result.updatedTasks.isEmpty())
        assertEquals(1, result.createdTasks.size)
        val current = result.createdTasks.single()
        assertEquals(today, current.startDate)
        assertEquals(TaskStatus.PENDING, current.status)
        assertEquals(LocalDate.of(2030, 1, 1), current.endDate)
        assertEquals(TaskScheduleRules.VERSION, current.scheduleVersion)
    }

    @Test
    fun `当天完成不复活同一期`() {
        val task = task("检查库存", today, today).copy(
            status = TaskStatus.COMPLETED,
            settledAt = today.atTime(12, 0)
                .atZone(TaskDateRules.zoneId).toInstant().toEpochMilli(),
        )

        val result = RecurringTaskSettler.settle(listOf(task), today, now)

        assertTrue(result.isEmpty)
    }

    @Test
    fun `每七天重复按相位推进到最近一期`() {
        val task = task("每周复盘", today.minusDays(9), null).copy(
            scheduleVersion = TaskScheduleRules.VERSION,
            repeatEveryDays = 7,
        )

        val result = RecurringTaskSettler.settle(listOf(task), today, now)

        assertEquals(1, result.updatedTasks.size)
        assertEquals(TaskStatus.PASS, result.updatedTasks.single().status)
        val next = result.createdTasks.single()
        assertEquals(today.minusDays(2), next.startDate)
        assertEquals(7, next.repeatEveryDays)
        assertEquals(TaskStatus.PENDING, next.status)
    }

    @Test
    fun `系列截止日已过不再生成`() {
        val task = task("检查库存", today.minusDays(3), today.minusDays(1)).copy(
            scheduleVersion = TaskScheduleRules.VERSION,
            status = TaskStatus.COMPLETED,
            settledAt = today.minusDays(1).atTime(9, 0)
                .atZone(TaskDateRules.zoneId).toInstant().toEpochMilli(),
        )

        val result = RecurringTaskSettler.settle(listOf(task), today, now)

        assertTrue(result.isEmpty)
    }

    @Test
    fun `删除中间实例后不越过 tombstone 继续系列`() {
        val task = task("检查库存", today.minusDays(3), null)
        val deletedMiddle = RecurringTaskSettler.occurrenceId(task.seriesId, today.minusDays(1))

        val result = RecurringTaskSettler.settle(
            listOf(task),
            today,
            now,
            deletedTaskIds = setOf(deletedMiddle),
        )

        assertEquals(1, result.updatedTasks.size)
        assertTrue(result.createdTasks.isEmpty())
    }

    @Test
    fun `已删除的最新实例不会被旧实例绕过复活`() {
        val latest = task("检查库存", today, null).copy(id = "deleted-latest")

        val result = RecurringTaskSettler.settle(
            listOf(latest),
            today,
            now,
            deletedTaskIds = setOf("deleted-latest"),
        )

        assertTrue(result.isEmpty)
    }

    @Test
    fun `mixed version 只推进最新一期并清理旧 pending`() {
        val old = task("检查库存", today.minusDays(10), today.minusDays(10))
        val latest = task("检查库存", today.minusDays(3), null).copy(
            scheduleVersion = TaskScheduleRules.VERSION,
            repeatEveryDays = 7,
        )

        val result = RecurringTaskSettler.settle(listOf(old, latest), today, now)

        assertEquals(1, result.updatedTasks.size)
        assertEquals(old.id, result.updatedTasks.single().id)
        assertEquals(TaskStatus.PASS, result.updatedTasks.single().status)
        assertTrue(result.createdTasks.isEmpty())
    }

    @Test
    fun `先创建的未来实例保持不变`() {
        val future = task("检查库存", today.plusDays(2), null)

        val result = RecurringTaskSettler.settle(listOf(future), today, now)

        assertTrue(result.isEmpty)
    }

    @Test
    fun `旧版 end 大于 start 时作为系列截止日`() {
        val cutoff = today.plusDays(7)
        val task = task("检查库存", today.minusDays(2), cutoff).copy(
            status = TaskStatus.COMPLETED,
            settledAt = today.minusDays(1).atTime(9, 0)
                .atZone(TaskDateRules.zoneId).toInstant().toEpochMilli(),
        )

        val result = RecurringTaskSettler.settle(listOf(task), today, now)

        assertEquals(cutoff, result.createdTasks.single().endDate)
    }

    @Test
    fun `当前实例改成 once 后旧 daily 不会复活`() {
        val oldDaily = task("检查库存", today.minusDays(10), null).copy(
            updatedAt = now - 10_000,
        )
        val currentOnce = oldDaily.copy(
            id = "current-once",
            startDate = today.minusDays(20),
            recurrence = TaskRecurrence.ONCE,
            updatedAt = now,
        )

        val result = RecurringTaskSettler.settle(
            listOf(oldDaily, currentOnce),
            today,
            now,
        )

        assertTrue(result.isEmpty)
    }

    @Test
    fun `历史 once 不会关闭后来创建的 daily 序列`() {
        val oldOnce = task(
            "检查库存",
            today.minusDays(30),
            null,
            TaskRecurrence.ONCE,
        ).copy(id = "old-once", updatedAt = now - 10_000)
        val currentDaily = task("检查库存", today.minusDays(1), null).copy(
            updatedAt = now,
        )

        val result = RecurringTaskSettler.settle(
            listOf(oldOnce, currentDaily),
            today,
            now,
        )

        assertEquals(1, result.updatedTasks.size)
        assertEquals(1, result.createdTasks.size)
        assertEquals(today, result.createdTasks.single().startDate)
    }

    @Test
    fun `跨日结算正偏移提醒仍落在当前实例的通知日`() {
        val task = task("下午提醒", today.minusDays(1), null).copy(
            scheduleVersion = TaskScheduleRules.VERSION,
            reminderDate = today,
            reminderTime = LocalTime.of(15, 0),
        )

        val result = RecurringTaskSettler.settle(listOf(task), today, now)
        val current = result.createdTasks.single()

        assertEquals(today, current.startDate)
        assertEquals(today, current.reminderDate)
        assertEquals(TaskStatus.PASS, result.updatedTasks.single().status)
    }

    @Test
    fun `正偏移两天在首个通知日之前不会提前提醒`() {
        val anchor = task("隔日提醒", today.minusDays(2), null).copy(
            scheduleVersion = TaskScheduleRules.VERSION,
            reminderDate = today,
            reminderTime = LocalTime.of(15, 0),
        )

        val firstSettlement = RecurringTaskSettler.settle(
            listOf(anchor),
            today.minusDays(1),
            now,
        )
        val beforeFirst = firstSettlement.createdTasks.single()

        assertEquals(today.minusDays(1), beforeFirst.startDate)
        assertEquals(today, beforeFirst.reminderDate)

        val onFirst = RecurringTaskSettler.settle(
            listOf(beforeFirst),
            today,
            now,
        ).createdTasks.single()

        assertEquals(today, onFirst.startDate)
        assertEquals(today, onFirst.reminderDate)

        val afterFirst = RecurringTaskSettler.settle(
            listOf(onFirst),
            today.plusDays(1),
            now,
        ).createdTasks.single()

        assertEquals(today.plusDays(1), afterFirst.startDate)
        assertEquals(today.plusDays(1), afterFirst.reminderDate)
    }

    @Test
    fun `删除第三期后隔多日仍不生成 pending`() {
        val anchor = task("检查库存", today.minusDays(10), null)
        val deletedIndex3 = RecurringTaskSettler.occurrenceId(
            anchor.seriesId,
            today.minusDays(7),
        )

        val result = RecurringTaskSettler.settle(
            listOf(anchor),
            today,
            now,
            deletedTaskIds = setOf(deletedIndex3),
        )

        assertTrue(result.createdTasks.isEmpty())
        assertTrue(result.updatedTasks.none { it.status == TaskStatus.PENDING })
    }

    @Test
    fun `删除当前实例后隔三天仍不生成 pending`() {
        val anchor = task("检查库存", today.minusDays(3), null)

        val result = RecurringTaskSettler.settle(
            listOf(anchor),
            today,
            now,
            deletedTaskIds = setOf(anchor.id),
        )

        assertTrue(result.isEmpty)
    }

    @Test
    fun `occurrence id 与 macOS 和旧周期任务保持一致`() {
        assertEquals(
            "ca7b0dc3-d6fa-57db-ad8f-568c71426692",
            RecurringTaskSettler.occurrenceId(
                "550e8400-e29b-41d4-a716-446655440000",
                LocalDate.of(2026, 11, 20),
            ),
        )
    }

    private fun task(
        title: String,
        start: LocalDate,
        end: LocalDate?,
        recurrence: TaskRecurrence = TaskRecurrence.DAILY,
    ) = TaskEntity(
        id = "task-$title",
        seriesId = "series-$title",
        title = title,
        categoryId = TaskCategories.INBOX_ID,
        startDate = start,
        endDate = end,
        status = TaskStatus.PENDING,
        sortOrder = 0,
        createdAt = now,
        updatedAt = now,
        settledAt = null,
        recurrence = recurrence,
    )
}
