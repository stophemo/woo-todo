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
    fun `v3 每日规则按锚点生成当天实例并保留规则`() {
        val anchor = advancedTask(
            title = "v3 每日",
            start = today.minusDays(4),
            rule = "D:1",
            reminderDate = today.minusDays(5),
        )

        val result = RecurringTaskSettler.settle(listOf(anchor), today, now)
        val created = result.createdTasks.single()

        assertEquals(today, created.startDate)
        assertEquals(today.minusDays(1), created.reminderDate)
        assertEquals("D:1", created.repeatRule)
        assertEquals("sound", created.reminderMode)
        assertEquals(TaskScheduleRules.ADVANCED_VERSION, created.scheduleVersion)
        assertEquals(TaskRecurrence.DAILY, created.recurrence)
        assertEquals(1, created.repeatEveryDays)
        assertEquals(
            RecurringTaskSettler.occurrenceId(anchor.seriesId, today),
            created.id,
        )
    }

    @Test
    fun `v3 工作日不延续到周末且下个工作日正常生成`() {
        val anchor = advancedTask(
            title = "v3 每周一三五",
            start = LocalDate.of(2026, 11, 16),
            rule = "W:1:135",
        )

        val weekend = RecurringTaskSettler.settle(
            listOf(anchor),
            LocalDate.of(2026, 11, 21),
            now,
        )
        assertTrue(weekend.createdTasks.isEmpty())
        assertEquals(TaskStatus.PASS, weekend.updatedTasks.single().status)

        val monday = RecurringTaskSettler.settle(
            weekend.updatedTasks,
            LocalDate.of(2026, 11, 23),
            now,
        )
        assertEquals(LocalDate.of(2026, 11, 23), monday.createdTasks.single().startDate)
    }

    @Test
    fun `v3 每月月末在短月夹紧并在长月恢复`() {
        val anchor = advancedTask(
            title = "v3 月末",
            start = LocalDate.of(2026, 1, 31),
            rule = "M:1:31",
        )

        val february = RecurringTaskSettler.settle(
            listOf(anchor),
            LocalDate.of(2026, 2, 28),
            now,
        ).createdTasks.single()
        assertEquals(LocalDate.of(2026, 2, 28), february.startDate)
        assertEquals("M:1:31", february.repeatRule)

        val march = RecurringTaskSettler.settle(
            listOf(anchor.copy(status = TaskStatus.PASS), february),
            LocalDate.of(2026, 3, 31),
            now,
        ).createdTasks.single()
        assertEquals(LocalDate.of(2026, 3, 31), march.startDate)
    }

    @Test
    fun `v3 每三月月末夹紧后仍回到三十一日`() {
        val anchor = advancedTask(
            title = "v3 三月月末",
            start = LocalDate.of(2026, 1, 31),
            rule = "M:3:31",
        )

        val april = RecurringTaskSettler.settle(
            listOf(anchor),
            LocalDate.of(2026, 4, 30),
            now,
        ).createdTasks.single()
        assertEquals(LocalDate.of(2026, 4, 30), april.startDate)

        val july = RecurringTaskSettler.settle(
            listOf(anchor.copy(status = TaskStatus.PASS), april),
            LocalDate.of(2026, 7, 31),
            now,
        ).createdTasks.single()

        assertEquals(LocalDate.of(2026, 7, 31), july.startDate)
    }

    @Test
    fun `v3 工作日序列周末暂停并在下周工作日落库`() {
        val anchor = advancedTask(
            title = "v3 工作日",
            start = LocalDate.of(2026, 7, 3),
            rule = "CN_WORKDAY",
        )

        val saturday = RecurringTaskSettler.settle(
            listOf(anchor),
            LocalDate.of(2026, 7, 4),
            now,
        )
        assertTrue(saturday.createdTasks.isEmpty())
        assertEquals(TaskStatus.PASS, saturday.updatedTasks.single().status)

        val monday = RecurringTaskSettler.settle(
            saturday.updatedTasks,
            LocalDate.of(2026, 7, 6),
            now,
        )

        assertEquals(LocalDate.of(2026, 7, 6), monday.createdTasks.single().startDate)
    }

    @Test
    fun `v3 工作日序列跨国庆假期后继续且不丢期`() {
        val anchor = advancedTask(
            title = "v3 国庆工作日",
            start = LocalDate.of(2026, 9, 30),
            rule = "CN_WORKDAY",
        )

        val holiday = RecurringTaskSettler.settle(
            listOf(anchor),
            LocalDate.of(2026, 10, 1),
            now,
        )
        assertTrue(holiday.createdTasks.isEmpty())
        assertEquals(TaskStatus.PASS, holiday.updatedTasks.single().status)

        val resumed = RecurringTaskSettler.settle(
            holiday.updatedTasks,
            LocalDate.of(2026, 10, 8),
            now,
        )

        assertEquals(LocalDate.of(2026, 10, 8), resumed.createdTasks.single().startDate)
    }

    @Test
    fun `v3 工作日序列把周末补班日算作工作日`() {
        val tasks = listOf(
            advancedTask(
                title = "v3 周末补班",
                start = LocalDate.of(2026, 10, 9),
                rule = "CN_WORKDAY",
            ),
        )

        val result = RecurringTaskSettler.settle(tasks, LocalDate.of(2026, 10, 10), now)

        assertEquals(LocalDate.of(2026, 10, 10), result.createdTasks.single().startDate)
    }

    @Test
    fun `v3 闰日在平年夹紧且在闰年恢复`() {
        val anchor = advancedTask(
            title = "v3 闰日",
            start = LocalDate.of(2024, 2, 29),
            rule = "Y:1:02-29",
        )

        val commonYear = RecurringTaskSettler.settle(
            listOf(anchor),
            LocalDate.of(2025, 2, 28),
            now,
        ).createdTasks.single()
        assertEquals(LocalDate.of(2025, 2, 28), commonYear.startDate)
        assertEquals("Y:1:02-29", commonYear.repeatRule)

        val leapYear = RecurringTaskSettler.settle(
            listOf(commonYear.copy(status = TaskStatus.PASS), anchor.copy(status = TaskStatus.PASS)),
            LocalDate.of(2028, 2, 29),
            now,
        ).createdTasks.single()
        assertEquals(LocalDate.of(2028, 2, 29), leapYear.startDate)
    }

    @Test
    fun `v3 删除跳过的实例后仍保留 tombstone 屏障`() {
        val anchor = advancedTask(
            title = "v3 已删除",
            start = today.minusDays(4),
            rule = "D:1",
        )
        val deleted = RecurringTaskSettler.occurrenceId(anchor.seriesId, today.minusDays(2))

        val result = RecurringTaskSettler.settle(
            listOf(anchor),
            today,
            now,
            deletedTaskIds = setOf(deleted),
        )

        assertTrue(result.createdTasks.isEmpty())
        assertEquals(TaskStatus.PASS, result.updatedTasks.single { it.id == anchor.id }.status)
    }

    @Test
    fun `v3 同一目标日重复结算保持幂等`() {
        val anchor = advancedTask(
            title = "v3 幂等",
            start = today.minusDays(2),
            rule = "D:1",
        )

        val first = RecurringTaskSettler.settle(listOf(anchor), today, now)
        assertEquals(1, first.createdTasks.size)

        val second = RecurringTaskSettler.settle(
            listOf(anchor).filterNot { original ->
                first.updatedTasks.any { it.id == original.id }
            } + first.updatedTasks + first.createdTasks,
            today,
            now,
        )
        assertTrue(second.createdTasks.isEmpty())
        assertTrue(second.updatedTasks.isEmpty())
    }

    @Test
    fun `v3 延迟完成只从当天继续而不补造历史实例`() {
        val anchor = advancedTask(
            title = "v3 延迟完成",
            start = today.minusDays(4),
            rule = "D:1",
        ).copy(
            status = TaskStatus.COMPLETED,
            settledAt = today.minusDays(2).atTime(18, 0)
                .atZone(TaskDateRules.zoneId).toInstant().toEpochMilli(),
        )

        val result = RecurringTaskSettler.settle(listOf(anchor), today, now)

        assertEquals(listOf(today), result.createdTasks.map { it.startDate })
        assertTrue(
            (listOf(anchor) + result.updatedTasks + result.createdTasks)
                .none { it.status == TaskStatus.PENDING && it.startDate != today },
        )
    }

    @Test
    fun `v3 超过截止日的实例不再生成`() {
        val anchor = advancedTask(
            title = "v3 截止",
            start = today.minusDays(4),
            rule = "D:1",
            end = today.minusDays(2),
        )

        val result = RecurringTaskSettler.settle(listOf(anchor), today, now)

        assertTrue(result.createdTasks.isEmpty())
        assertEquals(TaskStatus.PASS, result.updatedTasks.single().status)
    }

    @Test
    fun `v3 提醒日期按发生日加固定偏移`() {
        val anchor = advancedTask(
            title = "v3 正偏移",
            start = today.minusDays(4),
            rule = "D:2",
            reminderDate = today.minusDays(3),
        )

        val created = RecurringTaskSettler.settle(listOf(anchor), today, now).createdTasks.single()

        assertEquals(today, created.startDate)
        assertEquals(today.plusDays(1), created.reminderDate)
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

    private fun advancedTask(
        title: String,
        start: LocalDate,
        rule: String,
        end: LocalDate? = null,
        reminderDate: LocalDate = start,
    ) = task(title, start, end).copy(
        scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
        repeatEveryDays = 1,
        repeatRule = rule,
        reminderMode = "sound",
        reminderDate = reminderDate,
        reminderTime = LocalTime.of(19, 0),
    )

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
