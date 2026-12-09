package com.wootodo.domain

import com.wootodo.data.TaskEntity
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

data class RecurringSettlement(
    val updatedTasks: List<TaskEntity>,
    val createdTasks: List<TaskEntity>,
) {
    val isEmpty: Boolean get() = updatedTasks.isEmpty() && createdTasks.isEmpty()
}

/**
 * 每天/每 7 天重复任务的本机结算。
 *
 * 新协议（scheduleVersion=2）中 startDate 是当前 occurrence 的日期，endDate 是
 * 系列固定截止日；旧版 daily 的 endDate 也按新规则解释：end == start 或缺失表示
 * 无限，end > start 表示系列截止。结算只生成“当前这一期”，不批量重建历史：
 * 旧版长区间任务可能从十几年前开始，升级时不能据此复制出大量过去任务。
 * 已完成/已放弃的上一期不会被修改或删除，也不会在完成当天复活同一期。
 *
 * occurrence id 与 macOS/旧周期任务使用同一算法，保证多设备生成结果一致。
 */
object RecurringTaskSettler {
    fun settle(
        tasks: List<TaskEntity>,
        today: LocalDate,
        now: Long,
        deletedTaskIds: Set<String> = emptySet(),
    ): RecurringSettlement {
        val originalById = tasks.associateBy { it.id }
        val tasksById = originalById.toMutableMap()
        val deleted = deletedTaskIds.mapTo(mutableSetOf()) { it.lowercase() }
        val occurrenceKeys = tasks.mapNotNullTo(mutableSetOf()) { task ->
            val start = task.startDate ?: return@mapNotNullTo null
            occurrenceKey(task.seriesId, start)
        }

        // seriesId 在把当前实例改成 once 时保持不变；分组必须包含非 daily 成员，
        // 否则会跳过“已关闭”的当前实例并从更早的 daily 继续复活序列。
        val seriesGroups = tasks.groupBy { it.seriesId.lowercase() }

        seriesGroups.values.forEach { seriesTasks ->
            settleSeries(
                seriesTasks = seriesTasks,
                tasksById = tasksById,
                occurrenceKeys = occurrenceKeys,
                deleted = deleted,
                today = today,
                now = now,
            )
        }

        val updated = tasksById.values.filter { task ->
            val original = originalById[task.id]
            original != null && original != task
        }
        val created = tasksById.values.filter { originalById[it.id] == null }
        return RecurringSettlement(
            updatedTasks = updated,
            createdTasks = created,
        )
    }

    private fun settleSeries(
        seriesTasks: List<TaskEntity>,
        tasksById: MutableMap<String, TaskEntity>,
        occurrenceKeys: MutableSet<String>,
        deleted: Set<String>,
        today: LocalDate,
        now: Long,
    ) {
        // 已删除但尚未同步移除的实例不能作为推进起点。
        val liveTasks = seriesTasks.filterNot { it.id.lowercase() in deleted }
        if (liveTasks.isEmpty()) return

        // 先看系列“最新成员”是否仍开启；否则即使 once 改了日期也不能复活。
        val allLatest = seriesTasks.maxWithOrNull(
            compareBy<TaskEntity> { it.updatedAt }
                .thenBy { it.startDate }
                .thenBy { it.id },
        )
        if (allLatest != null && allLatest.id.lowercase() in deleted) return
        val activeMember = RecurringSeriesRules.activeDailyAnchor(
            seriesTasks.map { task ->
                RecurringSeriesRules.Member(
                    id = task.id,
                    startDate = task.startDate,
                    recurrence = task.recurrence,
                    updatedAt = task.updatedAt,
                )
            },
        ) ?: return
        val latest = liveTasks.firstOrNull {
            it.id.equals(activeMember.id, ignoreCase = true) &&
                it.startDate == activeMember.startDate &&
                it.recurrence == activeMember.recurrence &&
                it.updatedAt == activeMember.updatedAt
        } ?: liveTasks.firstOrNull {
            it.id.equals(activeMember.id, ignoreCase = true)
        } ?: return
        val latestStart = latest.startDate ?: return
        val interval = repeatInterval(latest)
        val cutoff = seriesCutoff(latest)

        // 同一系列如果残留更早的 pending daily（多端/断点），统一记为过期，
        // 避免同时出现多个当前实例；当前 once 不是重复实例，不能改写。
        liveTasks.forEach { task ->
            if (task.recurrence != TaskRecurrence.DAILY) return@forEach
            if (task.status != TaskStatus.PENDING) return@forEach
            val start = task.startDate ?: return@forEach
            val redundant = start.isBefore(latestStart) ||
                (start == latestStart && task.id != latest.id)
            if (!redundant) return@forEach
            val expiration = minOf(occurrenceWindowEnd(start, interval, cutoff), today)
            passTask(tasksById, task, expiration)
        }

        val latestExpired = today > occurrenceWindowEnd(latestStart, interval, cutoff)
        if (latest.status == TaskStatus.PENDING && latestExpired) {
            passTask(
                tasksById,
                latest,
                occurrenceWindowEnd(latestStart, interval, cutoff),
            )
        }

        // 已结算的上一期从“它之后的下一个对齐日期”继续推进：
        // 旧版长区间的完成时间可能远晚于 startDate，不能把 startDate 当作最近实际发生日；
        // 也不能在完成当天再生成一份同周期的 pending。
        val anchor = if (latest.status == TaskStatus.PENDING) {
            latestStart
        } else {
            latest.settledAt?.let { settledAt ->
                val settledDay = java.time.Instant.ofEpochMilli(settledAt)
                    .atZone(TaskDateRules.zoneId)
                    .toLocalDate()
                nextOccurrenceAfter(latestStart, interval, settledDay)
            } ?: latestStart
        }

        if (anchor.isAfter(today)) return
        // 系列截止日已过，不再恢复新实例；已经存在的当前 pending 仍按过期规则放弃。
        if (cutoff != null && cutoff.isBefore(today)) return

        val steps = ChronoUnit.DAYS.between(anchor, today) / interval
        val current = anchor.plusDays(steps * interval)
        if (current.isBefore(anchor)) return
        if (cutoff != null && current.isAfter(cutoff)) return
        if (!current.isAfter(latestStart) &&
            latest.status != TaskStatus.PENDING
        ) {
            return
        }
        if (current == latestStart &&
            latest.status == TaskStatus.PENDING &&
            !latestExpired
        ) {
            return
        }

        // 任何被删除的中间实例都是系列屏障，不能跳过它复活系列。
        if (hasTombstoneBarrier(latest, latestStart, current, interval, deleted)) return

        createIfMissing(
            latest = latest,
            start = current,
            interval = interval,
            cutoff = cutoff,
            now = now,
            tasksById = tasksById,
            occurrenceKeys = occurrenceKeys,
            deleted = deleted,
        )
    }

    private fun createIfMissing(
        latest: TaskEntity,
        start: LocalDate,
        interval: Int,
        cutoff: LocalDate?,
        now: Long,
        tasksById: MutableMap<String, TaskEntity>,
        occurrenceKeys: MutableSet<String>,
        deleted: Set<String>,
    ): TaskEntity? {
        val id = occurrenceId(latest.seriesId, start)
        if (id.lowercase() in deleted) return null
        tasksById[id]?.let { return it }
        val key = occurrenceKey(latest.seriesId, start)
        if (key in occurrenceKeys) return null
        val latestStart = latest.startDate ?: return null
        val reminderOffsetDays = latest.reminderDate?.let {
            ChronoUnit.DAYS.between(latestStart, it)
        }
        // reminderDate 是“系列通知相位”。正偏移（晚于 occurrence 起点）先保留
        // 用户选定的首个通知日；首个通知日过去后，再按重复间隔推进。这样 daily
        // 今天开始、明天提醒时，跨日结算不会把通知提前到今天，也不会被自动
        // PASS 的旧期吞掉；weekly 的 +N 天相位同样保持不变。
        val nextReminderDate = latest.reminderDate?.let { latestReminder ->
            if (reminderOffsetDays!! < 0) {
                start.plusDays(reminderOffsetDays)
            } else {
                var candidate = latestReminder
                if (candidate.isBefore(start)) {
                    val gap = ChronoUnit.DAYS.between(candidate, start)
                    val jumps = (gap + interval - 1) / interval
                    candidate = candidate.plusDays(jumps * interval)
                }
                candidate
            }
        }
        val created = TaskEntity(
            id = id,
            seriesId = latest.seriesId,
            title = latest.title,
            categoryId = latest.categoryId,
            startDate = start,
            endDate = cutoff,
            status = TaskStatus.PENDING,
            sortOrder = latest.sortOrder,
            createdAt = now,
            updatedAt = now,
            settledAt = null,
            reminderDate = nextReminderDate,
            reminderTime = latest.reminderTime,
            recurrence = TaskRecurrence.DAILY,
            scheduleVersion = TaskScheduleRules.VERSION,
            repeatEveryDays = interval,
            alarmEnabled = latest.alarmEnabled,
        )
        tasksById[id] = created
        occurrenceKeys += key
        return created
    }

    /** 从 start 起、严格晚于 day 的第一个对齐日期，保持原系列的 1/7 天相位。 */
    private fun nextOccurrenceAfter(
        start: LocalDate,
        interval: Int,
        day: LocalDate,
    ): LocalDate {
        if (!day.isAfter(start)) return start
        val passed = ChronoUnit.DAYS.between(start, day) / interval
        return start.plusDays((passed + 1) * interval)
    }

    private fun hasTombstoneBarrier(
        latest: TaskEntity,
        latestStart: LocalDate,
        current: LocalDate,
        interval: Int,
        deleted: Set<String>,
    ): Boolean {
        if (deleted.isEmpty() || !current.isAfter(latestStart)) return false
        var cursor = latestStart.plusDays(interval.toLong())
        while (!cursor.isAfter(current)) {
            if (occurrenceId(latest.seriesId, cursor).lowercase() in deleted) return true
            cursor = cursor.plusDays(interval.toLong())
        }
        return false
    }

    private fun passTask(
        tasksById: MutableMap<String, TaskEntity>,
        task: TaskEntity,
        expirationDate: LocalDate,
    ) {
        val expiration = expirationDate.atStartOfDay(TaskDateRules.zoneId)
            .toInstant()
            .toEpochMilli()
        tasksById[task.id] = task.copy(
            status = TaskStatus.PASS,
            settledAt = expiration,
            updatedAt = maxOf(task.updatedAt, expiration),
        )
    }

    private fun repeatInterval(task: TaskEntity): Int =
        if (task.scheduleVersion == TaskScheduleRules.VERSION) {
            task.repeatEveryDays.takeIf { it in TaskScheduleRules.REPEAT_INTERVAL_OPTIONS } ?: 1
        } else {
            TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS
        }

    private fun seriesCutoff(task: TaskEntity): LocalDate? {
        val start = task.startDate ?: return task.endDate
        if (task.scheduleVersion == TaskScheduleRules.VERSION) return task.endDate
        val end = task.endDate ?: return null
        return if (end.isAfter(start)) end else null
    }

    private fun occurrenceWindowEnd(
        start: LocalDate,
        interval: Int,
        cutoff: LocalDate?,
    ): LocalDate {
        val natural = start.plusDays((interval - 1).toLong())
        if (cutoff == null || !cutoff.isBefore(natural)) return natural
        return if (cutoff.isBefore(start)) start else cutoff
    }

    fun occurrenceId(seriesId: String, startDate: LocalDate): String {
        val source = "woo-todo-occurrence-v1|${seriesId.lowercase()}|day|$startDate"
        val digest = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
        digest[6] = ((digest[6].toInt() and 0x0f) or 0x50).toByte()
        digest[8] = ((digest[8].toInt() and 0x3f) or 0x80).toByte()
        val bytes = ByteBuffer.wrap(digest.copyOf(16))
        return UUID(bytes.long, bytes.long).toString()
    }

    private fun occurrenceKey(seriesId: String, startDate: LocalDate): String =
        "${seriesId.lowercase()}|$startDate"
}
