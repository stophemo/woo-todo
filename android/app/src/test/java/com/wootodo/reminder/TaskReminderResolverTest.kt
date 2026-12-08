package com.wootodo.reminder

import com.wootodo.domain.RecurringTaskSettler
import com.wootodo.domain.Task
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskStatus
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskReminderResolverTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val seriesId = "00000000-0000-4000-8000-000000000001"
    private val anchorId = "11111111-1111-4111-8111-111111111111"

    @Test
    fun `由 expected trigger 反推跨多期投影并保留真实锚点`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val projectedId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 27))
        val trigger = Instant.parse("2026-07-24T11:00:00Z")

        val resolved = resolver(listOf(anchor)).resolveByTrigger(
            taskId = projectedId,
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = Instant.parse("2026-07-24T11:05:00Z"),
        )

        assertEquals(true, resolved?.isProjected)
        assertEquals(anchor.id, resolved?.openTaskId)
        assertEquals(LocalDate.of(2026, 7, 27), resolved?.task?.startDate)
        assertEquals(LocalDate.of(2026, 7, 24), resolved?.task?.reminderDate)
    }

    @Test
    fun `真实实例优先于同 id 投影并遵守完成状态`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val realNext = anchor.copy(
            id = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25)),
            startDate = LocalDate.of(2026, 7, 25),
            endDate = LocalDate.of(2026, 7, 25),
            reminderDate = LocalDate.of(2026, 7, 22),
            status = TaskStatus.COMPLETED,
            settledAt = 2,
        )
        val trigger = Instant.parse("2026-07-22T11:00:00Z")

        assertNull(
            resolver(listOf(anchor, realNext)).resolveByTrigger(
                taskId = realNext.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = Instant.parse("2026-07-22T12:00:00Z"),
            ),
        )
    }

    @Test
    fun `真实 pending 实例仍按自己的提醒投递`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val realNext = anchor.copy(
            id = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25)),
            startDate = LocalDate.of(2026, 7, 25),
            endDate = LocalDate.of(2026, 7, 25),
            reminderDate = LocalDate.of(2026, 7, 22),
        )
        val trigger = Instant.parse("2026-07-22T11:00:00Z")

        val resolved = resolver(listOf(anchor, realNext)).resolveByTrigger(
            taskId = realNext.id,
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = Instant.parse("2026-07-22T12:00:00Z"),
        )

        assertEquals(false, resolved?.isProjected)
        assertEquals(realNext.id, resolved?.openTaskId)
        assertEquals(LocalDate.of(2026, 7, 25), resolved?.task?.startDate)
    }

    @Test
    fun `删除下一期 tombstone 后既不能投递也不能越过`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val deletedNextId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25))
        val laterId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 27))
        val trigger = Instant.parse("2026-07-24T11:00:00Z")
        val resolver = resolver(listOf(anchor), setOf(deletedNextId))

        assertNull(
            resolver.resolveByTrigger(
                taskId = laterId,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )
        assertTrue(resolver.projections(trigger).isEmpty())
    }

    @Test
    fun `锚点同日起始的确定性 id 不会被当作投影`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val forgedId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 24))
        val trigger = Instant.parse("2026-07-21T11:00:00Z")

        assertNull(
            resolver(listOf(anchor)).resolveByTrigger(
                taskId = forgedId,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )
    }

    @Test
    fun `日期或时刻不吻合的 expected trigger 被拒绝`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val projectedId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25))
        val resolver = resolver(listOf(anchor))

        assertNull(
            resolver.resolveByTrigger(
                taskId = projectedId,
                expectedTriggerMillis = Instant.parse("2026-07-23T11:00:00Z").toEpochMilli(),
                now = Instant.parse("2026-07-23T11:00:00Z"),
            ),
        )
        assertNull(
            resolver.resolveByTrigger(
                taskId = projectedId,
                expectedTriggerMillis = Instant.parse("2026-07-22T11:00:01Z").toEpochMilli(),
                now = Instant.parse("2026-07-22T11:01:00Z"),
            ),
        )
    }

    @Test
    fun `编辑提醒时间后旧 expected trigger 失效新 trigger 按同一 id 解析`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val projectedId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25))
        val resolver = resolver(listOf(anchor.copy(reminderTime = LocalTime.of(20, 0))))

        assertNull(
            resolver.resolveByTrigger(
                taskId = projectedId,
                expectedTriggerMillis = Instant.parse("2026-07-22T11:00:00Z").toEpochMilli(),
                now = Instant.parse("2026-07-22T11:00:00Z"),
            ),
        )
        val newTrigger = Instant.parse("2026-07-22T12:00:00Z")
        val resolved = resolver.resolveByTrigger(
            taskId = projectedId,
            expectedTriggerMillis = newTrigger.toEpochMilli(),
            now = newTrigger,
        )
        assertTrue(resolved?.isProjected == true)
    }

    @Test
    fun `关闭提醒后投影不可投递`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        ).copy(reminderTime = null)
        val projectedId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25))
        val trigger = Instant.parse("2026-07-22T11:00:00Z")

        assertNull(
            resolver(listOf(anchor)).resolveByTrigger(
                taskId = projectedId,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )
    }

    @Test
    fun `十年跨度仍由 expected trigger 反推出正确当期`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 21),
            reminderDate = LocalDate.of(2026, 7, 18),
        )
        val index = ChronoUnit.DAYS.between(
            LocalDate.of(2026, 7, 18),
            LocalDate.of(2036, 7, 21),
        )
        val expectedStart = LocalDate.of(2026, 7, 21).plusDays(index)
        val projectedId = RecurringTaskSettler.occurrenceId(seriesId, expectedStart)
        val trigger = LocalDate.of(2036, 7, 21).atTime(19, 0).atZone(zone).toInstant()

        val resolved = resolver(listOf(anchor)).resolveByTrigger(
            taskId = projectedId,
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = trigger,
        )

        assertEquals(expectedStart, resolved?.task?.startDate)
        assertEquals(anchor.id, resolved?.openTaskId)
        assertEquals(true, resolved?.isProjected)
    }

    @Test
    fun `当前期已到点且未来期同时存在时只返回两个投影`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val now = Instant.parse("2026-07-22T11:00:30Z") // 当日提醒已到点 30 秒

        val projections = resolver(listOf(anchor)).projections(now)

        assertEquals(2, projections.size)
        assertEquals(LocalDate.of(2026, 7, 25), projections[0].task.startDate)
        assertEquals(LocalDate.of(2026, 7, 26), projections[1].task.startDate)
        assertFalse(projections[0].task.id == projections[1].task.id)
    }

    private fun resolver(
        tasks: List<Task>,
        deletedIds: Set<String> = emptySet(),
    ) = TaskReminderResolver(tasks, deletedIds, zone)

    private fun anchorTask(start: LocalDate, reminderDate: LocalDate): Task = Task(
        id = anchorId,
        seriesId = seriesId,
        title = "测试提前提醒",
        categoryId = "main",
        startDate = start,
        endDate = start,
        status = TaskStatus.PENDING,
        sortOrder = 0,
        createdAt = 1,
        updatedAt = 1,
        settledAt = null,
        reminderDate = reminderDate,
        reminderTime = LocalTime.of(19, 0),
        recurrence = TaskRecurrence.DAILY,
    )
}
