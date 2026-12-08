package com.wootodo.reminder

import com.wootodo.data.TaskEntity
import com.wootodo.data.toDomain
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskReminderPlannerTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val seriesId = "00000000-0000-4000-8000-000000000001"
    private val beforeTrigger = Instant.parse("2026-07-21T10:00:00Z")

    @Test
    fun `单日每天重复只投影下一条并保持固定时间`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )

        val alarms = TaskReminderPlanner.plan(listOf(current), now = beforeTrigger, zoneId = zone)

        assertEquals(
            listOf(
                current.id,
                RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 22)),
            ),
            alarms.map(TaskReminderAlarm::taskId),
        )
        assertEquals(Instant.parse("2026-07-21T11:00:00Z"), alarms[0].triggerAt)
        assertEquals(Instant.parse("2026-07-22T11:00:00Z"), alarms[1].triggerAt)
    }

    @Test
    fun `已存在下一条真实 occurrence 时不会重复投影`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val next = dailyOccurrence(
            current,
            start = LocalDate.of(2026, 7, 22),
            status = TaskStatus.PENDING,
        )

        val alarms = TaskReminderPlanner.plan(
            tasks = listOf(current, next),
            now = beforeTrigger,
            zoneId = zone,
        )

        assertEquals(
            listOf(
                current.id,
                next.id,
                RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 23)),
            ),
            alarms.map(TaskReminderAlarm::taskId),
        )
    }

    @Test
    fun `每日提前提醒跨多条尚未落库的 occurrence`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 24),
            endDate = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )

        val alarms = TaskReminderPlanner.plan(listOf(current), now = beforeTrigger, zoneId = zone)

        assertEquals(
            listOf(
                current.id,
                RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25)),
            ),
            alarms.map(TaskReminderAlarm::taskId),
        )
        assertEquals(Instant.parse("2026-07-21T11:00:00Z"), alarms[0].triggerAt)
        assertEquals(Instant.parse("2026-07-22T11:00:00Z"), alarms[1].triggerAt)
    }

    @Test
    fun `每日区间内显式提醒日期按持续时间平移到下一条`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 22),
            reminderDate = LocalDate.of(2026, 7, 22),
            recurrence = TaskRecurrence.DAILY,
        )
        val now = Instant.parse("2026-07-22T10:00:00Z")
        val next = dailyOccurrence(current, start = LocalDate.of(2026, 7, 23))

        assertEquals(LocalDate.of(2026, 7, 24), next.endDate)
        assertEquals(LocalDate.of(2026, 7, 24), next.reminderDate)
        assertEquals(
            listOf(
                Instant.parse("2026-07-22T11:00:00Z"),
                Instant.parse("2026-07-24T11:00:00Z"),
            ),
            TaskReminderPlanner.plan(listOf(current), now = now, zoneId = zone)
                .map(TaskReminderAlarm::triggerAt),
        )
    }

    @Test
    fun `已完成的每天重复任务仍投影下一条`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            status = TaskStatus.COMPLETED,
            recurrence = TaskRecurrence.DAILY,
        )

        val alarms = TaskReminderPlanner.plan(listOf(current), now = beforeTrigger, zoneId = zone)

        assertEquals(
            listOf(RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 22))),
            alarms.map(TaskReminderAlarm::taskId),
        )
    }

    @Test
    fun `已完成或已落库的真实下一条覆盖同 id 投影`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            status = TaskStatus.COMPLETED,
            recurrence = TaskRecurrence.DAILY,
        )
        val completedNext = dailyOccurrence(
            current,
            start = LocalDate.of(2026, 7, 22),
            status = TaskStatus.COMPLETED,
        )

        val alarms = TaskReminderPlanner.plan(
            tasks = listOf(current, completedNext),
            now = beforeTrigger,
            zoneId = zone,
        )

        assertEquals(
            listOf(RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 23))),
            alarms.map(TaskReminderAlarm::taskId),
        )
    }

    @Test
    fun `未来闹钟重复对账仍然幂等`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val stored = TaskReminderPlanner.plan(listOf(current), now = beforeTrigger, zoneId = zone)
            .associate { it.taskId to it.triggerMillis }

        val first = TaskReminderPlanner.reconcile(
            listOf(current),
            stored,
            beforeTrigger,
            zone,
        )
        val second = TaskReminderPlanner.reconcile(
            listOf(current),
            stored,
            beforeTrigger,
            zone,
        )

        assertEquals(first, second)
        assertEquals(emptyList<String>(), first.taskIdsToCancel)
        assertEquals(stored, first.scheduledTriggers)
        assertEquals(stored.keys.toList(), first.alarmsToSet.map(TaskReminderAlarm::taskId))
    }

    @Test
    fun `已到点且在迟到窗口内的 generation 不被取消`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val tomorrowId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 22))
        val currentTrigger = Instant.parse("2026-07-21T11:00:00Z").toEpochMilli()
        val now = Instant.parse("2026-07-21T12:00:00Z") // 已迟到 1 小时

        val result = TaskReminderPlanner.reconcile(
            tasks = listOf(current),
            storedTriggers = mapOf(current.id to currentTrigger),
            now = now,
            zoneId = zone,
        )

        assertEquals(emptyList<String>(), result.taskIdsToCancel)
        assertEquals(currentTrigger, result.scheduledTriggers[current.id])
        assertEquals(
            Instant.parse("2026-07-22T11:00:00Z"),
            result.alarmsToSet.single().triggerAt,
        )
        assertEquals(tomorrowId, result.alarmsToSet.single().taskId)
    }

    @Test
    fun `跨午夜但仍在迟到窗口内的投影 generation 不被取消`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 24),
            endDate = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val projectedId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25))
        val projectedTrigger = Instant.parse("2026-07-22T11:00:00Z").toEpochMilli()
        val now = Instant.parse("2026-07-22T23:00:00Z") // 次日 07:00，迟到 12 小时

        val result = TaskReminderPlanner.reconcile(
            tasks = listOf(current),
            storedTriggers = mapOf(projectedId to projectedTrigger),
            now = now,
            zoneId = zone,
        )

        assertEquals(emptyList<String>(), result.taskIdsToCancel)
        assertEquals(projectedTrigger, result.scheduledTriggers[projectedId])
        assertEquals(
            Instant.parse("2026-07-23T11:00:00Z"),
            result.alarmsToSet.single().triggerAt,
        )
    }

    @Test
    fun `超出迟到窗口的 generation 会被取消`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val storedTrigger = Instant.parse("2026-07-21T11:00:00Z").toEpochMilli()
        val now = Instant.parse("2026-07-22T00:00:00Z") // 迟到 13 小时，超过 12 小时窗口

        val result = TaskReminderPlanner.reconcile(
            tasks = listOf(current),
            storedTriggers = mapOf(current.id to storedTrigger),
            now = now,
            zoneId = zone,
        )

        assertEquals(listOf(current.id), result.taskIdsToCancel)
        assertFalse(current.id in result.scheduledTriggers)
        assertEquals(
            Instant.parse("2026-07-22T11:00:00Z"),
            result.alarmsToSet.single().triggerAt,
        )
    }

    @Test
    fun `变更或未知的 generation 会被取消`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val now = Instant.parse("2026-07-21T12:00:00Z")
        val oldTrigger = Instant.parse("2026-07-21T10:00:00Z").toEpochMilli()

        val result = TaskReminderPlanner.reconcile(
            tasks = listOf(current),
            storedTriggers = mapOf(
                current.id to oldTrigger,
                "ghost-task" to now.toEpochMilli(),
            ),
            now = now,
            zoneId = zone,
        )

        assertEquals(listOf(current.id, "ghost-task"), result.taskIdsToCancel)
        assertEquals(
            listOf(RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 22))),
            result.alarmsToSet.map(TaskReminderAlarm::taskId),
        )
    }

    @Test
    fun `编辑序列提醒日期后旧投影取消并排入新投影`() {
        val before = task(
            startDate = LocalDate.of(2026, 7, 22),
            endDate = LocalDate.of(2026, 7, 22),
            reminderDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val oldProjectedId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 23))
        val oldStored = mapOf(
            before.id to Instant.parse("2026-07-21T11:00:00Z").toEpochMilli(),
            oldProjectedId to Instant.parse("2026-07-22T11:00:00Z").toEpochMilli(),
        )
        val edited = before.copy(
            startDate = LocalDate.of(2026, 7, 24),
            endDate = LocalDate.of(2026, 7, 24),
        )
        val newProjectedId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25))

        val result = TaskReminderPlanner.reconcile(
            tasks = listOf(edited),
            storedTriggers = oldStored,
            now = beforeTrigger,
            zoneId = zone,
        )

        assertEquals(listOf(oldProjectedId), result.taskIdsToCancel)
        assertEquals(
            setOf(edited.id, newProjectedId),
            result.scheduledTriggers.keys,
        )
        assertEquals(
            Instant.parse("2026-07-22T11:00:00Z"),
            result.scheduledTriggers[newProjectedId]?.let(Instant::ofEpochMilli),
        )
    }

    @Test
    fun `关闭提醒后不再投影并取消旧 generation`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 24),
            endDate = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val stored = TaskReminderPlanner.plan(listOf(current), now = beforeTrigger, zoneId = zone)
        val closed = current.copy(reminderTime = null)

        val result = TaskReminderPlanner.reconcile(
            tasks = listOf(closed),
            storedTriggers = stored.associate { it.taskId to it.triggerMillis },
            now = beforeTrigger,
            zoneId = zone,
        )

        assertTrue(result.alarmsToSet.isEmpty())
        assertTrue(result.scheduledTriggers.isEmpty())
        assertEquals(stored.map(TaskReminderAlarm::taskId).sorted(), result.taskIdsToCancel.sorted())
    }

    @Test
    fun `删除下一期 tombstone 后停止投影且不越过删除序列`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 24),
            endDate = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val deletedNextId = RecurringTaskSettler.occurrenceId(seriesId, LocalDate.of(2026, 7, 25))

        val alarms = TaskReminderPlanner.plan(
            tasks = listOf(current),
            deletedTaskIds = setOf(deletedNextId),
            now = beforeTrigger,
            zoneId = zone,
        )

        assertEquals(listOf(current.id), alarms.map(TaskReminderAlarm::taskId))
        assertFalse(alarms.any { it.taskId == deletedNextId })
    }

    @Test
    fun `删除锚点后没有真实序列可供投影`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )

        assertTrue(
            TaskReminderPlanner.plan(
                tasks = emptyList(),
                deletedTaskIds = setOf(current.id),
                now = beforeTrigger,
                zoneId = zone,
            ).isEmpty(),
        )
    }

    @Test
    fun `提前三天提醒在连续多日不打开应用时逐日接力`() {
        val anchor = task(
            startDate = LocalDate.of(2026, 7, 24),
            endDate = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        var stored = TaskReminderPlanner.plan(listOf(anchor), now = beforeTrigger, zoneId = zone)
            .associate { it.taskId to it.triggerMillis }

        for (day in 0..5) {
            val triggerDate = LocalDate.of(2026, 7, 21).plusDays(day.toLong())
            val trigger = triggerDate.atTime(19, 0).atZone(zone).toInstant()
            val scheduled = stored.entries.singleOrNull { it.value == trigger.toEpochMilli() }
            assertNotNull("第 ${day + 1} 天应已排入闹钟", scheduled)

            val resolver = TaskReminderResolver(listOf(anchor), emptySet(), zone)
            val resolved = resolver.resolveByTrigger(
                taskId = scheduled!!.key,
                expectedTriggerMillis = trigger.toEpochMilli(),
                now = trigger,
            )
            assertNotNull("第 ${day + 1} 天应由 expected trigger 反推出当期", resolved)
            assertEquals(anchor.id, resolved!!.openTaskId)
            assertEquals(day > 0, resolved.isProjected)
            assertEquals(
                LocalDate.of(2026, 7, 24).plusDays(day.toLong()),
                resolved.task.startDate,
            )

            stored = stored - scheduled.key
            val result = TaskReminderPlanner.reconcile(
                tasks = listOf(anchor),
                storedTriggers = stored,
                now = trigger.plusSeconds(300),
                zoneId = zone,
            )
            stored = result.scheduledTriggers
            assertTrue(
                "第 ${day + 1} 天后应继续排入下一天",
                stored.values.any { it == trigger.plus(1, ChronoUnit.DAYS).toEpochMilli() },
            )
        }
    }

    @Test
    fun `提前三天提醒隔天唤醒且不打开应用仍持续接力`() {
        val anchor = task(
            startDate = LocalDate.of(2026, 7, 24),
            endDate = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        var entities = listOf(anchor.toEntity())
        var stored = emptyMap<String, Long>()

        listOf(21, 23, 25, 27).forEach { day ->
            val date = LocalDate.of(2026, 7, day)
            val trigger = date.atTime(19, 0).atZone(zone).toInstant()
            val before = trigger.minusSeconds(60)
            val planned = TaskReminderPlanner.plan(
                tasks = entities.map(TaskEntity::toDomain),
                now = before,
                zoneId = zone,
            )
            stored = planned.associate { it.taskId to it.triggerMillis }
            val latestActualId = entities.maxByOrNull { it.startDate!! }!!.id
            val due = planned.singleOrNull { it.triggerAt == trigger }
            assertNotNull("${date} 应有一期提前提醒到点", due)

            val resolved = TaskReminderResolver(
                entities.map(TaskEntity::toDomain),
                emptySet(),
                zone,
            ).resolveByTrigger(
                taskId = due!!.taskId,
                expectedTriggerMillis = due.triggerMillis,
                now = trigger.plusSeconds(60),
            )
            assertNotNull("${date} 应由 expected trigger 反推出当期", resolved)
            assertEquals(date.plusDays(3), resolved!!.task.startDate)
            assertEquals(latestActualId, resolved.openTaskId)

            stored = stored - due.taskId
            val settlement = RecurringTaskSettler.settle(
                tasks = entities,
                today = date,
                now = trigger.plusSeconds(120).toEpochMilli(),
            )
            val updated = settlement.updatedTasks.associateBy(TaskEntity::id)
            entities = entities.map { updated[it.id] ?: it } + settlement.createdTasks

            val next = TaskReminderPlanner.reconcile(
                tasks = entities.map(TaskEntity::toDomain),
                storedTriggers = stored,
                now = trigger.plusSeconds(300),
                zoneId = zone,
            )
            stored = next.scheduledTriggers
            assertTrue(
                "${date} 唤醒并结算后仍有下一期闹钟",
                stored.values.any { it > trigger.toEpochMilli() },
            )
        }
    }

    @Test
    fun `十年跨度仍按日数除法直接定位最近投影`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 21),
            reminderDate = LocalDate.of(2026, 7, 18),
            recurrence = TaskRecurrence.DAILY,
        )
        val now = Instant.parse("2036-07-21T10:00:00Z")
        val nowDate = LocalDate.of(2036, 7, 21)
        val index = ChronoUnit.DAYS.between(LocalDate.of(2026, 7, 18), nowDate)
        val expectedId = RecurringTaskSettler.occurrenceId(
            seriesId,
            LocalDate.of(2026, 7, 21).plusDays(index),
        )

        val alarms = TaskReminderPlanner.plan(listOf(current), now = now, zoneId = zone)

        assertEquals(2, alarms.size)
        assertEquals(expectedId, alarms[1].taskId)
        assertEquals(nowDate.atTime(19, 0).atZone(zone).toInstant(), alarms[1].triggerAt)
    }

    @Test
    fun `每天重复显式提醒晚于实例结束日不排程且取消旧闹钟`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 21),
            endDate = LocalDate.of(2026, 7, 22),
            reminderDate = LocalDate.of(2026, 7, 23),
            recurrence = TaskRecurrence.DAILY,
        )
        val legacyTrigger = beforeTrigger.plusSeconds(3600).toEpochMilli()

        val planned = TaskReminderPlanner.plan(listOf(current), now = beforeTrigger, zoneId = zone)
        val reconciled = TaskReminderPlanner.reconcile(
            tasks = listOf(current),
            storedTriggers = mapOf(current.id to legacyTrigger),
            now = beforeTrigger,
            zoneId = zone,
        )

        assertTrue(planned.isEmpty())
        assertEquals(listOf(current.id), reconciled.taskIdsToCancel)
        assertTrue(reconciled.alarmsToSet.isEmpty())
        assertTrue(reconciled.scheduledTriggers.isEmpty())
    }

    @Test
    fun `旧版按任务日期排的闹钟升级后改为显式提醒日期`() {
        val current = task(
            startDate = LocalDate.of(2026, 7, 24),
            endDate = LocalDate.of(2026, 7, 24),
            reminderDate = LocalDate.of(2026, 7, 21),
            recurrence = TaskRecurrence.DAILY,
        )
        val legacyTrigger = LocalDate.of(2026, 7, 24)
            .atTime(19, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

        val reconciled = TaskReminderPlanner.reconcile(
            tasks = listOf(current),
            storedTriggers = mapOf(current.id to legacyTrigger),
            now = beforeTrigger,
            zoneId = zone,
        )

        assertEquals(
            beforeTrigger.plusSeconds(3600).toEpochMilli(),
            reconciled.alarmsToSet.single { it.taskId == current.id }.triggerMillis,
        )
        assertEquals(
            beforeTrigger.plusSeconds(3600).toEpochMilli(),
            reconciled.scheduledTriggers[current.id],
        )
        assertFalse(reconciled.taskIdsToCancel.contains(current.id))
    }

    private fun task(
        startDate: LocalDate,
        endDate: LocalDate,
        reminderDate: LocalDate? = null,
        status: TaskStatus = TaskStatus.PENDING,
        recurrence: TaskRecurrence = TaskRecurrence.ONCE,
    ): Task = Task(
        id = seriesId,
        seriesId = seriesId,
        title = "测试提醒",
        categoryId = "main",
        startDate = startDate,
        endDate = endDate,
        status = status,
        sortOrder = 0,
        createdAt = 1,
        updatedAt = 1,
        settledAt = null,
        reminderDate = reminderDate,
        reminderTime = LocalTime.of(19, 0),
        recurrence = recurrence,
    )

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
    )

    private fun dailyOccurrence(
        anchor: Task,
        start: LocalDate,
        status: TaskStatus = TaskStatus.PENDING,
    ): Task {
        val shift = ChronoUnit.DAYS.between(anchor.startDate, start)
        return anchor.copy(
            id = RecurringTaskSettler.occurrenceId(anchor.seriesId, start),
            startDate = start,
            endDate = anchor.endDate!!.plusDays(shift),
            reminderDate = anchor.reminderDate?.plusDays(shift),
            status = status,
            settledAt = if (status == TaskStatus.PENDING) null else 2,
            recurrence = TaskRecurrence.DAILY,
        )
    }
}
