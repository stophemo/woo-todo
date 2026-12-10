package com.wootodo.reminder

import com.wootodo.data.TaskEntity
import com.wootodo.data.toDomain
import com.wootodo.domain.RecurringTaskSettler
import com.wootodo.domain.SchedulePattern
import com.wootodo.domain.Task
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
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
    fun `每周重复按七天推进并保留提前提醒偏移`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 8),
            reminderDate = LocalDate.of(2026, 7, 5),
            repeatEveryDays = 7,
        )
        val nextStart = LocalDate.of(2026, 7, 15)
        val nextId = RecurringTaskSettler.occurrenceId(seriesId, nextStart)
        val trigger = Instant.parse("2026-07-12T11:00:00Z")

        val resolved = resolver(listOf(anchor)).resolveByTrigger(
            taskId = nextId,
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = trigger,
        )

        assertTrue(resolved?.isProjected == true)
        assertEquals(anchor.id, resolved?.openTaskId)
        assertEquals(nextStart, resolved?.task?.startDate)
        assertEquals(LocalDate.of(2026, 7, 12), resolved?.task?.reminderDate)
        assertEquals(7, resolved?.task?.repeatEveryDays)
    }

    @Test
    fun `v2 空结束日期表示无限序列`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 8),
            endDate = null,
            reminderDate = LocalDate.of(2026, 7, 5),
            repeatEveryDays = 7,
        )

        val projections = resolver(listOf(anchor)).projections(
            Instant.parse("2026-07-06T10:00:00Z"),
        )

        assertEquals(listOf(LocalDate.of(2026, 7, 15)), projections.map { it.task.startDate })
    }

    @Test
    fun `v2 截止日只限制 occurrence 起点且不会越过`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 1, 1),
            endDate = LocalDate.of(2026, 1, 15),
            reminderDate = LocalDate.of(2025, 12, 29),
            repeatEveryDays = 7,
        )
        val now = Instant.parse("2026-01-05T20:00:00Z")

        val projections = resolver(listOf(anchor)).projections(now)

        assertEquals(
            listOf(LocalDate.of(2026, 1, 8), LocalDate.of(2026, 1, 15)),
            projections.map { it.task.startDate },
        )
        assertTrue(projections.all { !it.task.startDate!!.isAfter(LocalDate.of(2026, 1, 15)) })
    }

    @Test
    fun `截止日之后即使 trigger 吻合也不解析投影`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 1, 1),
            endDate = LocalDate.of(2026, 1, 1),
            reminderDate = LocalDate.of(2026, 1, 1),
            repeatEveryDays = 7,
        )
        val afterCutoff = LocalDate.of(2026, 1, 8)
        val forgedId = RecurringTaskSettler.occurrenceId(seriesId, afterCutoff)
        val trigger = LocalDate.of(2026, 1, 8).atTime(19, 0).atZone(zone).toInstant()

        assertNull(
            resolver(listOf(anchor)).resolveByTrigger(
                taskId = forgedId,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )
        assertTrue(
            resolver(listOf(anchor)).projections(trigger.minusSeconds(86400)).isEmpty(),
        )
    }

    @Test
    fun `旧版 daily 结束日晚于开始日作为截止`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 1, 1),
            endDate = LocalDate.of(2026, 1, 8),
            reminderDate = LocalDate.of(2026, 1, 1),
            scheduleVersion = null,
        )

        val projections = resolver(listOf(anchor)).projections(
            Instant.parse("2026-01-02T10:00:00Z"),
        )
        assertEquals(listOf(LocalDate.of(2026, 1, 2)), projections.map { it.task.startDate })

        assertTrue(
            resolver(listOf(anchor)).projections(
                Instant.parse("2026-01-10T10:00:00Z"),
            ).isEmpty(),
        )
    }

    @Test
    fun `旧版 daily 结束日等于开始日表示无限序列`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 1, 1),
            endDate = LocalDate.of(2026, 1, 1),
            reminderDate = LocalDate.of(2026, 1, 1),
            scheduleVersion = null,
        )

        val projections = resolver(listOf(anchor)).projections(
            Instant.parse("2026-01-02T10:00:00Z"),
        )

        assertEquals(listOf(LocalDate.of(2026, 1, 2)), projections.map { it.task.startDate })
        assertEquals(1, projections.single().task.repeatEveryDays)
    }

    @Test
    fun `旧版 daily 结束日早于开始日不生成投影`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 1, 1),
            endDate = LocalDate.of(2025, 12, 31),
            reminderDate = LocalDate.of(2026, 1, 1),
            scheduleVersion = null,
        )

        assertTrue(
            resolver(listOf(anchor)).projections(
                Instant.parse("2026-01-01T10:00:00Z"),
            ).isEmpty(),
        )
    }

    @Test
    fun `真实完成实例优先于同 id 投影并继续投影更晚一期`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val nextStart = LocalDate.of(2026, 7, 25)
        val realNext = anchor.copy(
            id = RecurringTaskSettler.occurrenceId(seriesId, nextStart),
            startDate = nextStart,
            endDate = null,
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
        val projections = resolver(listOf(anchor, realNext)).projections(
            Instant.parse("2026-07-21T10:00:00Z"),
        )
        assertFalse(projections.any { it.task.startDate == nextStart })
        assertEquals(LocalDate.of(2026, 7, 26), projections.first().task.startDate)
    }

    @Test
    fun `较晚完成当天不投影结算前的周期`() {
        val settledAt = Instant.parse("2026-07-23T16:20:00Z") // 上海 7 月 24 日 00:20
        val completed = anchorTask(
            start = LocalDate.of(2026, 7, 22),
            reminderDate = LocalDate.of(2026, 7, 22),
        ).copy(
            status = TaskStatus.COMPLETED,
            settledAt = settledAt.toEpochMilli(),
        )
        val now = Instant.parse("2026-07-23T16:30:00Z") // 7 月 24 日 00:30
        val resolver = resolver(listOf(completed))
        val projections = resolver.projections(now)

        assertEquals(LocalDate.of(2026, 7, 25), projections.first().task.startDate)
        assertTrue(projections.none { it.task.startDate == LocalDate.of(2026, 7, 24) })

        val staleId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 23))
        val staleTrigger = LocalDate.of(2026, 7, 23).atTime(19, 0).atZone(zone).toInstant()
        assertNull(
            resolver.resolveByTrigger(
                taskId = staleId,
                expectedTriggerMillis = staleTrigger.toEpochMilli(),
                now = now,
            ),
        )
    }

    @Test
    fun `真实 pending 实例仍按自己的提醒投递`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val nextStart = LocalDate.of(2026, 7, 25)
        val realNext = anchor.copy(
            id = RecurringTaskSettler.occurrenceId(seriesId, nextStart),
            startDate = nextStart,
            endDate = null,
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
        assertEquals(nextStart, resolved?.task?.startDate)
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
    fun `当前实例改成 once 后旧 daily 的真实提醒也不投递`() {
        val oldDaily = anchorTask(
            start = LocalDate.of(2026, 7, 10),
            reminderDate = LocalDate.of(2026, 7, 10),
        ).copy(updatedAt = 1)
        val currentOnce = oldDaily.copy(
            id = "22222222-2222-4222-8222-222222222222",
            startDate = LocalDate.of(2026, 8, 10),
            recurrence = TaskRecurrence.ONCE,
            updatedAt = 2,
        )
        val trigger = LocalDate.of(2026, 7, 10).atTime(19, 0).atZone(zone).toInstant()

        assertNull(
            resolver(listOf(oldDaily, currentOnce)).resolveByTrigger(
                taskId = oldDaily.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger.plusSeconds(30),
            ),
        )
    }

    @Test
    fun `当前实例改成未来日期的 once 后不再投影`() {
        val oldDaily = anchorTask(
            start = LocalDate.of(2026, 7, 10),
            reminderDate = LocalDate.of(2026, 7, 10),
        ).copy(updatedAt = 1)
        val currentOnce = oldDaily.copy(
            id = "22222222-2222-4222-8222-222222222222",
            startDate = LocalDate.of(2026, 8, 10),
            recurrence = TaskRecurrence.ONCE,
            updatedAt = 2,
        )
        val resolver = resolver(listOf(oldDaily, currentOnce))
        val nextId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 11))
        val trigger = Instant.parse("2026-07-11T11:00:00Z")

        assertTrue(resolver.projections(trigger).isEmpty())
        assertNull(
            resolver.resolveByTrigger(
                taskId = nextId,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )
    }

    @Test
    fun `删除当前真实实例后该实例的提醒不投递`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 21),
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val trigger = LocalDate.of(2026, 7, 21).atTime(19, 0).atZone(zone).toInstant()

        assertNull(
            resolver(listOf(anchor), setOf(anchor.id)).resolveByTrigger(
                taskId = anchor.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )
    }

    @Test
    fun `删除第三期后隔多日既不能投递也不能跨过屏障`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 1),
            reminderDate = LocalDate.of(2026, 7, 1),
        )
        val deletedIndex3 = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 4))
        val laterStart = LocalDate.of(2026, 7, 11)
        val laterId = RecurringTaskSettler.occurrenceId(seriesId, laterStart)
        val trigger = LocalDate.of(2026, 7, 10).atTime(19, 0).atZone(zone).toInstant()
        val resolver = resolver(listOf(anchor), setOf(deletedIndex3))

        assertTrue(resolver.projections(trigger).isEmpty())
        assertNull(
            resolver.resolveByTrigger(
                taskId = laterId,
                expectedTriggerMillis = trigger.plus(1, ChronoUnit.DAYS).toEpochMilli(),
                now = trigger.plus(1, ChronoUnit.DAYS),
            ),
        )
    }

    @Test
    fun `删除当前锚点后隔三日仍无投影和通知`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 1),
            reminderDate = LocalDate.of(2026, 7, 1),
        )
        val laterStart = LocalDate.of(2026, 7, 4)
        val laterId = RecurringTaskSettler.occurrenceId(seriesId, laterStart)
        val trigger = LocalDate.of(2026, 7, 4).atTime(19, 0).atZone(zone).toInstant()
        val resolver = resolver(listOf(anchor), setOf(anchor.id))

        assertTrue(resolver.projections(trigger).isEmpty())
        assertNull(
            resolver.resolveByTrigger(
                taskId = laterId,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )
    }

    @Test
    fun `正偏移提醒在跨日结算后仍投递当前真实实例`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 25),
        )
        val trigger = LocalDate.of(2026, 7, 25).atTime(19, 0).atZone(zone).toInstant()

        // 结算前，晚于当日的提醒仍属于当前真实 pending 实例。
        val beforeSettle = resolver(listOf(anchor)).resolveByTrigger(
            taskId = anchor.id,
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = trigger.plusSeconds(30),
        )
        assertEquals(false, beforeSettle?.isProjected)
        assertEquals(anchor.id, beforeSettle?.task?.id)

        // 跨日打开应用时自动 PASS 旧期，但新期提醒日不能顺延到再下一天。
        val settlement = RecurringTaskSettler.settle(
            listOf(anchor.toEntity()),
            LocalDate.of(2026, 7, 25),
            trigger.minusSeconds(9 * 3600).toEpochMilli(),
        )
        val current = settlement.createdTasks.single()
        assertEquals(LocalDate.of(2026, 7, 25), current.reminderDate)

        val afterSettle = resolver((settlement.updatedTasks + current).map { it.toDomain() }).resolveByTrigger(
            taskId = current.id,
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = trigger.plusSeconds(30),
        )
        assertEquals(false, afterSettle?.isProjected)
        assertEquals(current.id, afterSettle?.task?.id)
        assertEquals(LocalDate.of(2026, 7, 25), afterSettle?.task?.startDate)
    }

    @Test
    fun `结算后旧实例的已排程提醒补投新当前实例`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 25),
        )
        val trigger = LocalDate.of(2026, 7, 25).atTime(19, 0).atZone(zone).toInstant()
        val settlement = RecurringTaskSettler.settle(
            listOf(anchor.toEntity()),
            LocalDate.of(2026, 7, 25),
            trigger.minusSeconds(9 * 3600).toEpochMilli(),
        )
        val current = settlement.createdTasks.single()
        val tasks = (settlement.updatedTasks + current).map { it.toDomain() }
        val resolver = resolver(tasks)

        assertNull(
            resolver.resolveByTrigger(
                taskId = anchor.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger.plusSeconds(30),
            ),
        )
        val replacement = resolver.resolveReplacementFor(
            taskId = anchor.id,
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = trigger.plusSeconds(30),
        )
        assertEquals(current.id, replacement?.task?.id)
        assertEquals(current.id, replacement?.openTaskId)
    }

    @Test
    fun `结算补偿不会复活手动放弃或已删除的新实例`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 25),
        )
        val trigger = LocalDate.of(2026, 7, 25).atTime(19, 0).atZone(zone).toInstant()
        val manuallyPassed = anchor.copy(
            status = TaskStatus.PASS,
            settledAt = trigger.minusSeconds(3600).toEpochMilli(),
            updatedAt = trigger.minusSeconds(3600).toEpochMilli(),
        )
        val resolver = resolver(listOf(manuallyPassed))

        assertNull(
            resolver.resolveReplacementFor(
                taskId = anchor.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger.plusSeconds(30),
            ),
        )

        val settlement = RecurringTaskSettler.settle(
            listOf(anchor.toEntity()),
            LocalDate.of(2026, 7, 25),
            trigger.minusSeconds(9 * 3600).toEpochMilli(),
        )
        val current = settlement.createdTasks.single()
        val withDeletedCurrent = resolver(
            (settlement.updatedTasks + current).map { it.toDomain() },
            deletedIds = setOf(current.id),
        )
        assertNull(
            withDeletedCurrent.resolveReplacementFor(
                taskId = anchor.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger.plusSeconds(30),
            ),
        )
    }

    @Test
    fun `每周正偏移只把通知相位归入当前 occurrence 窗口`() {
        val anchor = anchorTask(
            start = LocalDate.of(2026, 7, 8),
            reminderDate = LocalDate.of(2026, 7, 11),
            repeatEveryDays = 7,
        )
        val settlement = RecurringTaskSettler.settle(
            listOf(anchor.toEntity()),
            LocalDate.of(2026, 7, 15),
            Instant.parse("2026-07-15T02:00:00Z").toEpochMilli(),
        )
        val current = settlement.createdTasks.single()

        assertEquals(LocalDate.of(2026, 7, 15), current.startDate)
        assertEquals(LocalDate.of(2026, 7, 18), current.reminderDate)
    }

    @Test
    fun `正偏移投影从首个通知日覆盖的 occurrence 开始`() {
        val weekly = anchorTask(
            start = LocalDate.of(2026, 7, 8),
            reminderDate = LocalDate.of(2026, 7, 11),
            repeatEveryDays = 7,
        ).copy(startDate = LocalDate.of(2026, 7, 15), reminderDate = LocalDate.of(2026, 7, 18))
        val weeklyProjections = resolver(listOf(weekly)).projections(
            LocalDate.of(2026, 7, 15).atTime(8, 0).atZone(zone).toInstant()
        )
        assertEquals(LocalDate.of(2026, 7, 22), weeklyProjections.first().task.startDate)
        assertEquals(LocalDate.of(2026, 7, 25), weeklyProjections.first().task.reminderDate)
        assertTrue(weeklyProjections.none { it.task.reminderDate == LocalDate.of(2026, 7, 18) })

        val daily = anchorTask(
            start = LocalDate.of(2026, 7, 20),
            reminderDate = LocalDate.of(2026, 7, 25),
        )
        val dailyProjections = resolver(listOf(daily)).projections(
            LocalDate.of(2026, 7, 22).atTime(8, 0).atZone(zone).toInstant()
        )
        assertEquals(LocalDate.of(2026, 7, 25), dailyProjections.first().task.startDate)
        assertEquals(LocalDate.of(2026, 7, 25), dailyProjections.first().task.reminderDate)
        assertTrue(dailyProjections.none { it.task.startDate == LocalDate.of(2026, 7, 21) })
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
    fun `编辑提醒时间后旧 expected trigger 失效新 trigger 仍可解析`() {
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
            reminderDate = LocalDate.of(2026, 7, 21),
        )
        val index = ChronoUnit.DAYS.between(
            LocalDate.of(2026, 7, 21),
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
    fun `v3 每三月投影保持首期相位而不随夹紧漂移`() {
        val january = patternTask(
            rule = "M:3:31",
            start = LocalDate.of(2026, 1, 31),
        ).copy(
            id = "january",
            status = TaskStatus.COMPLETED,
            updatedAt = 1,
            settledAt = LocalDate.of(2026, 1, 31).atTime(18, 0).atZone(zone).toInstant().toEpochMilli(),
        )
        val april = patternTask(
            rule = "M:3:31",
            start = LocalDate.of(2026, 4, 30),
        ).copy(
            id = "april",
            status = TaskStatus.COMPLETED,
            updatedAt = 2,
            settledAt = LocalDate.of(2026, 4, 30).atTime(18, 0).atZone(zone).toInstant().toEpochMilli(),
        )

        val projection = resolver(listOf(january, april))
            .projections(Instant.parse("2026-07-01T04:00:00Z"))
            .single()

        assertEquals(LocalDate.of(2026, 7, 31), projection.task.startDate)
    }

    @Test
    fun `v3 每日规则投影下一期并保留确定性 id`() {
        val anchor = patternTask(rule = "D:1", start = LocalDate.of(2026, 11, 20))
        val now = Instant.parse("2026-11-20T04:00:00Z")

        val projection = resolver(listOf(anchor)).projections(now).single()

        assertEquals(LocalDate.of(2026, 11, 21), projection.task.startDate)
        assertEquals(LocalDate.of(2026, 11, 21), projection.task.reminderDate)
        assertEquals(RecurringTaskSettler.occurrenceId(seriesId, projection.task.startDate!!), projection.task.id)
        assertEquals(anchor.id, projection.openTaskId)
        assertTrue(projection.isProjected)
        assertEquals("D:1", projection.task.repeatRule)
        assertEquals("sound", projection.task.reminderMode)
    }

    @Test
    fun `v3 anchor 已完成时仍能投影下一期`() {
        val settledAt = LocalDate.of(2026, 11, 19).atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        val anchor = patternTask(
            rule = "D:1",
            start = LocalDate.of(2026, 11, 18),
        ).copy(status = TaskStatus.COMPLETED, settledAt = settledAt)

        val projection = resolver(listOf(anchor)).projections(Instant.parse("2026-11-20T04:00:00Z")).single()

        assertEquals(LocalDate.of(2026, 11, 20), projection.task.startDate)
        assertEquals(LocalDate.of(2026, 11, 20), projection.task.reminderDate)
    }

    @Test
    fun `v3 无提醒模式时投影普通通知且不请求全屏`() {
        val anchor = patternTask(rule = "D:1", start = LocalDate.of(2026, 11, 20), mode = null)
        val now = Instant.parse("2026-11-21T04:00:00Z")
        val trigger = Instant.parse("2026-11-21T11:00:00Z")
        val resolver = resolver(listOf(anchor))

        val projection = resolver.projections(now).single()
        assertEquals(LocalDate.of(2026, 11, 21), projection.task.startDate)
        assertNull(projection.task.reminderMode)

        val resolved = resolver.resolveByTrigger(
            taskId = projection.task.id,
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = trigger,
        )
        assertEquals(projection.task.id, resolved?.task?.id)
        assertNull(resolved?.task?.reminderMode)

        val plan = ReminderPresentationPolicy.resolve(
            task = resolved!!.task,
            fullScreenAllowed = true,
        )
        assertFalse(plan.fullScreen)
        assertEquals("task_reminder", plan.channelId)
    }

    @Test
    fun `v3 工作日锚点在周末时投影首个合法工作日`() {
        val anchor = patternTask(
            rule = "CN_WORKDAY",
            start = LocalDate.of(2026, 7, 4),
        )

        val projection = resolver(listOf(anchor))
            .projections(Instant.parse("2026-07-04T04:00:00Z"))
            .single()

        assertEquals(LocalDate.of(2026, 7, 6), projection.task.startDate)
        assertEquals(LocalDate.of(2026, 7, 6), projection.task.reminderDate)
    }

    @Test
    fun `v3 删除未来一期后投影在当前期停止`() {
        val anchor = patternTask(rule = "D:1", start = LocalDate.of(2026, 11, 20))
        val deleted = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 11, 22))

        val projections = resolver(
            listOf(anchor),
            deletedIds = setOf(deleted),
        ).projections(Instant.parse("2026-11-21T12:00:00Z"))

        assertEquals(listOf(LocalDate.of(2026, 11, 21)), projections.map { it.task.startDate })
    }

    @Test
    fun `v3 删除日期之后不会补造跨多日投影`() {
        val anchor = patternTask(rule = "D:1", start = LocalDate.of(2026, 11, 20))
        val deleted = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 11, 22))

        val projections = resolver(
            listOf(anchor),
            deletedIds = setOf(deleted),
        ).projections(Instant.parse("2026-11-25T04:00:00Z"))

        assertTrue(projections.isEmpty())
    }

    @Test
    fun `v3 正提醒偏移按触发日反推发生日`() {
        val anchor = patternTask(
            rule = "D:1",
            start = LocalDate.of(2026, 11, 20),
            reminderDate = LocalDate.of(2026, 11, 21),
        )
        val expectedStart = LocalDate.of(2026, 11, 21)
        val trigger = LocalDate.of(2026, 11, 22).atTime(19, 0).atZone(zone).toInstant()

        val resolved = resolver(listOf(anchor)).resolveByTrigger(
            taskId = RecurringTaskSettler.occurrenceId(seriesId, expectedStart),
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = trigger,
        )

        assertEquals(expectedStart, resolved?.task?.startDate)
        assertEquals(LocalDate.of(2026, 11, 22), resolved?.task?.reminderDate)
        assertEquals(anchor.id, resolved?.openTaskId)
        assertTrue(resolved?.isProjected == true)
    }

    @Test
    fun `v3 正偏移且锚点尚未到提醒日时仍投影下一期`() {
        val anchor = patternTask(
            rule = "D:1",
            start = LocalDate.of(2026, 11, 20),
            reminderDate = LocalDate.of(2026, 11, 21),
        )

        val projection = resolver(listOf(anchor))
            .projections(Instant.parse("2026-11-20T04:00:00Z"))
            .single()

        assertEquals(LocalDate.of(2026, 11, 21), projection.task.startDate)
        assertEquals(LocalDate.of(2026, 11, 22), projection.task.reminderDate)
    }

    @Test
    fun `v3 投影与结算使用同一规则且不补投影已跳过日期`() {
        val anchor = patternTask(rule = "D:2", start = LocalDate.of(2026, 11, 16)).toEntity()
        val settled = RecurringTaskSettler.settle(
            listOf(anchor),
            LocalDate.of(2026, 11, 20),
            LocalDate.of(2026, 11, 20).atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
        )

        val projections = resolver((settled.updatedTasks + settled.createdTasks).map { it.toDomain() })
            .projections(Instant.parse("2026-11-20T12:00:00Z"))

        assertTrue(projections.none { it.task.startDate == LocalDate.of(2026, 11, 18) })
        assertTrue(projections.all { it.task.startDate == null || SchedulePattern.parse("D:2")!!.matches(LocalDate.of(2026, 11, 16), it.task.startDate!!) })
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

    @Test
    fun `v3 非发生日真实实例既不投递也不能被补偿复活`() {
        val anchor = patternTask(
            rule = "W:2:13",
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 23),
        )
        val trigger = LocalDate.of(2026, 7, 23)
            .atTime(19, 0)
            .atZone(zone)
            .toInstant()
        val resolver = resolver(listOf(anchor))

        assertNull(
            resolver.resolveByTrigger(
                taskId = anchor.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )

        val completed = anchor.copy(status = TaskStatus.COMPLETED)
        assertNull(
            resolver(listOf(completed)).resolveReplacementFor(
                taskId = anchor.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )

        // 同 series 另一条 pending 也不是发生日时，补偿不能把它当成新当前实例。
        val anotherNonOccurrence = anchor.copy(
            id = "22222222-2222-4222-8222-222222222222",
            startDate = LocalDate.of(2026, 7, 25),
            updatedAt = 2,
        )
        assertNull(
            resolver(listOf(completed, anotherNonOccurrence)).resolveReplacementFor(
                taskId = anchor.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )
    }

    @Test
    fun `v3 非发生日锚点之后仍从首个规则日投影`() {
        val anchor = patternTask(
            rule = "W:2:13",
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 23),
        )
        val firstStart = LocalDate.of(2026, 8, 3)
        val trigger = LocalDate.of(2026, 8, 2)
            .atTime(19, 0)
            .atZone(zone)
            .toInstant()

        val projection = resolver(listOf(anchor))
            .projections(Instant.parse("2026-07-24T00:00:00Z"))
            .single()

        assertEquals(firstStart, projection.task.startDate)
        assertEquals(LocalDate.of(2026, 8, 2), projection.task.reminderDate)

        val resolved = resolver(listOf(anchor)).resolveByTrigger(
            taskId = RecurringTaskSettler.occurrenceId(seriesId, firstStart),
            expectedTriggerMillis = trigger.toEpochMilli(),
            now = trigger,
        )
        assertEquals(firstStart, resolved?.task?.startDate)
        assertEquals(anchor.id, resolved?.openTaskId)
    }

    @Test
    fun `v3 工作日未知年份不投影也不投递真实实例`() {
        val anchor = patternTask(
            rule = "CN_WORKDAY",
            start = LocalDate.of(2099, 3, 1),
        )
        val trigger = LocalDate.of(2099, 3, 1)
            .atTime(19, 0)
            .atZone(zone)
            .toInstant()

        assertNull(
            resolver(listOf(anchor)).resolveByTrigger(
                taskId = anchor.id,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            ),
        )
        assertTrue(resolver(listOf(anchor)).projections(trigger).isEmpty())
    }

    @Test
    fun `v3 同规则最早日期确定相位并让夹紧实例继续规则日`() {
        val earliest = patternTask(
            rule = "M:1:31",
            start = LocalDate.of(2026, 1, 31),
            reminderDate = LocalDate.of(2026, 2, 2),
        )
        // 当前实例是 2 月夹紧后的 28 日，提醒偏移与首期不同也不能带偏相位。
        val clamped = earliest.copy(
            id = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 2, 28)),
            startDate = LocalDate.of(2026, 2, 28),
            reminderDate = LocalDate.of(2026, 2, 28),
            updatedAt = 2,
        )
        val nextStart = LocalDate.of(2026, 3, 31)
        val nextTrigger = LocalDate.of(2026, 4, 2)
            .atTime(19, 0)
            .atZone(zone)
            .toInstant()

        val projection = resolver(listOf(earliest, clamped))
            .projections(Instant.parse("2026-02-28T12:00:00Z"))
            .single()

        assertEquals(nextStart, projection.task.startDate)
        assertEquals(LocalDate.of(2026, 4, 2), projection.task.reminderDate)

        val resolved = resolver(listOf(earliest, clamped)).resolveByTrigger(
            taskId = RecurringTaskSettler.occurrenceId(seriesId, nextStart),
            expectedTriggerMillis = nextTrigger.toEpochMilli(),
            now = nextTrigger,
        )
        assertEquals(nextStart, resolved?.task?.startDate)
    }

    @Test
    fun `v3 工作日投影遵守调休上班和法定休假`() {
        val beforeHoliday = patternTask(
            rule = "CN_WORKDAY",
            start = LocalDate.of(2026, 2, 27),
            reminderDate = LocalDate.of(2026, 2, 27),
        )
        val makeup = resolver(listOf(beforeHoliday)).projections(
            Instant.parse("2026-02-27T12:00:00Z"),
        ).single()
        assertEquals(LocalDate.of(2026, 2, 28), makeup.task.startDate)

        val beforeQingming = patternTask(
            rule = "CN_WORKDAY",
            start = LocalDate.of(2026, 4, 3),
            reminderDate = LocalDate.of(2026, 4, 3),
        )
        val resumed = resolver(listOf(beforeQingming)).projections(
            Instant.parse("2026-04-03T12:00:00Z"),
        ).single()
        assertEquals(LocalDate.of(2026, 4, 7), resumed.task.startDate)
    }

    @Test
    fun `v3 MCP 非发生日首期之后仍按首期相位投影`() {
        val seed = patternTask(
            rule = "W:2:13",
            start = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 23),
        )
        val currentStart = LocalDate.of(2026, 8, 3)
        val current = seed.copy(
            id = RecurringTaskSettler.occurrenceId(seriesId, currentStart),
            startDate = currentStart,
            reminderDate = LocalDate.of(2026, 8, 2),
            updatedAt = 2,
        )
        val nextStart = LocalDate.of(2026, 8, 5)
        val nextTrigger = LocalDate.of(2026, 8, 4)
            .atTime(19, 0)
            .atZone(zone)
            .toInstant()

        val projection = resolver(listOf(seed, current))
            .projections(Instant.parse("2026-08-03T00:00:00Z"))
            .single()
        assertEquals(nextStart, projection.task.startDate)
        assertEquals(LocalDate.of(2026, 8, 4), projection.task.reminderDate)

        val resolved = resolver(listOf(seed, current)).resolveByTrigger(
            taskId = RecurringTaskSettler.occurrenceId(seriesId, nextStart),
            expectedTriggerMillis = nextTrigger.toEpochMilli(),
            now = nextTrigger,
        )
        assertEquals(nextStart, resolved?.task?.startDate)
    }

    private fun resolver(
        tasks: List<Task>,
        deletedIds: Set<String> = emptySet(),
    ) = TaskReminderResolver(tasks, deletedIds, zone)

    private fun Task.toEntity(): TaskEntity = TaskEntity(
        id = id,
        seriesId = seriesId,
        title = title,
        categoryId = categoryId,
        startDate = startDate,
        endDate = endDate,
        status = status,
        sortOrder = sortOrder,
        createdAt = createdAt,
        updatedAt = updatedAt,
        settledAt = settledAt,
        reminderDate = reminderDate,
        reminderTime = reminderTime,
        recurrence = recurrence,
        scheduleVersion = scheduleVersion,
        repeatEveryDays = repeatEveryDays,
        repeatRule = repeatRule,
        reminderMode = reminderMode,
        alarmEnabled = alarmEnabled,
    )

    private fun patternTask(
        rule: String,
        start: LocalDate,
        reminderDate: LocalDate = start,
        mode: String? = "sound",
    ): Task = anchorTask(
        start = start,
        reminderDate = reminderDate,
        scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
    ).copy(
        repeatEveryDays = 1,
        repeatRule = rule,
        reminderMode = mode,
    )

    private fun anchorTask(
        start: LocalDate,
        reminderDate: LocalDate,
        endDate: LocalDate? = null,
        repeatEveryDays: Int = 1,
        scheduleVersion: Int? = 2,
    ): Task = Task(
        id = anchorId,
        seriesId = seriesId,
        title = "测试提前提醒",
        categoryId = "main",
        startDate = start,
        endDate = endDate,
        status = TaskStatus.PENDING,
        sortOrder = 0,
        createdAt = 1,
        updatedAt = 1,
        settledAt = null,
        reminderDate = reminderDate,
        reminderTime = LocalTime.of(19, 0),
        recurrence = TaskRecurrence.DAILY,
        scheduleVersion = scheduleVersion,
        repeatEveryDays = repeatEveryDays,
    )
}
