package com.wootodo.reminder

import com.wootodo.domain.RecurringTaskSettler
import com.wootodo.domain.Task
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 解析出的提醒 occurrence；投影实例只存在于内存，不写入任务库。 */
internal data class TaskReminderOccurrence(
    val task: Task,
    val isProjected: Boolean,
    /** 投影尚未落库时用于通知点击的真实任务；没有真实锚点时为 null。 */
    val openTaskId: String?,
)

/**
 * 每天重复任务的提醒数列。以每个 series 最后一个真实实例为锚点，
 * 开始/结束日期跨度与 reminderDate 一起按周期平移，用日数除法直接定位。
 *
 * index 0 永远是真实锚点，即使它的 id 是首次创建时的随机 UUID；
 * 后续 index 的 id 才与结算器使用同一套确定性算法。
 */
internal class TaskReminderSeries private constructor(
    val anchor: Task,
    private val anchorStart: LocalDate,
    private val anchorEnd: LocalDate,
    private val anchorReminderDate: LocalDate,
    private val periodDays: Long,
    private val zoneId: ZoneId,
) {
    fun occurrence(index: Long): Task {
        val shift = index * periodDays
        val start = anchorStart.plusDays(shift)
        return anchor.copy(
            id = RecurringTaskSettler.occurrenceId(anchor.seriesId, start),
            startDate = start,
            endDate = anchorEnd.plusDays(shift),
            status = TaskStatus.PENDING,
            settledAt = null,
            reminderDate = anchor.reminderDate?.plusDays(shift),
            recurrence = TaskRecurrence.DAILY,
        )
    }

    fun triggerAt(index: Long): Instant? =
        TaskReminderPolicy.triggerAt(occurrence(index), zoneId)

    /** 与 [now] 同一天或之前最近的 occurrence 序号，可能为负。 */
    fun indexNear(now: Instant): Long {
        val days = ChronoUnit.DAYS.between(
            anchorReminderDate,
            now.atZone(zoneId).toLocalDate(),
        )
        return Math.floorDiv(days, periodDays)
    }

    /** 由 expected trigger 反推它属于哪一期，日期或时刻不吻合时返回 null。 */
    fun indexForTrigger(expectedTriggerMillis: Long): Long? {
        val expectedDate = Instant.ofEpochMilli(expectedTriggerMillis)
            .atZone(zoneId)
            .toLocalDate()
        val days = ChronoUnit.DAYS.between(anchorReminderDate, expectedDate)
        if (days < 0 || days % periodDays != 0L) return null
        val index = days / periodDays
        if (triggerAt(index)?.toEpochMilli() != expectedTriggerMillis) return null
        return index
    }

    fun isTombstoned(index: Long, deletedTaskIds: Set<String>): Boolean =
        occurrence(index).id.lowercase() in deletedTaskIds

    /** 结算器只会从锚点的下一条继续；若它已被删除，整个序列停止。 */
    fun isContinuationDeleted(deletedTaskIds: Set<String>): Boolean =
        isTombstoned(1, deletedTaskIds)

    companion object {
        fun from(task: Task, zoneId: ZoneId): TaskReminderSeries? {
            if (task.recurrence != TaskRecurrence.DAILY) return null
            val start = task.startDate ?: return null
            val end = task.endDate ?: return null
            if (end.isBefore(start)) return null
            val period = ChronoUnit.DAYS.between(start, end) + 1
            if (period <= 0) return null
            return TaskReminderSeries(
                anchor = task,
                anchorStart = start,
                anchorEnd = end,
                anchorReminderDate = task.reminderDate ?: start,
                periodDays = period,
                zoneId = zoneId,
            )
        }
    }
}

/** 调度器与 receiver 共用的只读解析入口。 */
internal class TaskReminderResolver(
    tasks: List<Task>,
    deletedTaskIds: Set<String>,
    private val zoneId: ZoneId = TaskDateRules.zoneId,
    private val lateGraceMillis: Long = TaskReminderPolicy.LATE_DELIVERY_GRACE_MILLIS,
) {
    private val deletedIds = deletedTaskIds.mapTo(mutableSetOf()) { it.lowercase() }
    private val actualById = tasks.associateBy { it.id }
    private val seriesById: Map<String, TaskReminderSeries> =
        tasks.asSequence()
            .filter { it.recurrence == TaskRecurrence.DAILY }
            .filter { it.startDate != null && it.endDate != null }
            .groupBy { it.seriesId.lowercase() }
            .values
            .mapNotNull { group ->
                val anchor = group.maxWithOrNull(
                    compareBy<Task> { it.startDate!! }
                        .thenBy { it.updatedAt }
                        .thenBy { it.id },
                ) ?: return@mapNotNull null
                TaskReminderSeries.from(anchor, zoneId)
            }
            .associateBy { it.anchor.seriesId.lowercase() }

    /**
     * 冷启动和 receiver 共用：先看真实实例，再按 expected trigger 反推投影。
     * 已落库的完成/放弃状态、改过的提醒时间和 tombstone 都优先于投影。
     */
    fun resolveByTrigger(
        taskId: String,
        expectedTriggerMillis: Long,
        now: Instant,
    ): TaskReminderOccurrence? {
        actualById[taskId]?.let { actual ->
            return if (TaskReminderPolicy.isDeliverable(
                    actual,
                    expectedTriggerMillis,
                    now,
                    zoneId,
                    lateGraceMillis,
                )
            ) {
                TaskReminderOccurrence(actual, isProjected = false, openTaskId = actual.id)
            } else {
                null
            }
        }

        seriesById.values.forEach { series ->
            if (series.isContinuationDeleted(deletedIds)) return@forEach
            val index = series.indexForTrigger(expectedTriggerMillis) ?: return@forEach
            // index 0 是真实锚点，永远不能伪造一个同日起始的投影。
            if (index <= 0 || series.isTombstoned(index, deletedIds)) return@forEach
            val occurrence = series.occurrence(index)
            if (occurrence.id != taskId) return@forEach
            if (!TaskReminderPolicy.isDeliverable(
                    occurrence,
                    expectedTriggerMillis,
                    now,
                    zoneId,
                    lateGraceMillis,
                )
            ) {
                return@forEach
            }
            return TaskReminderOccurrence(
                occurrence,
                isProjected = true,
                openTaskId = series.anchor.id,
            )
        }
        return null
    }

    /**
     * 每个 series 最多返回两个内存投影：一个已到点但仍在迟到窗口内的当前期，
     * 以及紧随其后的最近未来期。没有这两个窗口时只返回最近未来期。
     */
    fun projections(now: Instant): List<TaskReminderOccurrence> {
        val nowMillis = now.toEpochMilli()
        val earliest = nowMillis - lateGraceMillis
        return buildList {
            seriesById.values.forEach { series ->
                if (series.isContinuationDeleted(deletedIds)) return@forEach

                var index = maxOf(0L, series.indexNear(now) - 1)
                var current: Long? = null
                var steps = 0
                while (steps < MAX_PROJECTION_STEPS) {
                    steps += 1
                    // index 0 是真实锚点；之后遇到 tombstone 表示序列已停止，不能越过。
                    if (index > 0) {
                        if (series.isTombstoned(index, deletedIds)) return@forEach
                        val task = series.occurrence(index)
                        if (task.id !in actualById) {
                            val trigger = series.triggerAt(index)
                            if (trigger == null) return@forEach
                            if (trigger.toEpochMilli() >= earliest) {
                                current = index
                                add(
                                    TaskReminderOccurrence(
                                        task,
                                        isProjected = true,
                                        openTaskId = series.anchor.id,
                                    ),
                                )
                                break
                            }
                        }
                    }
                    index += 1
                }
                val currentIndex = current ?: return@forEach

                val currentTrigger = series.triggerAt(currentIndex)?.toEpochMilli()
                    ?: return@forEach
                if (currentTrigger > nowMillis) return@forEach

                var next = currentIndex + 1
                steps = 0
                while (steps < MAX_PROJECTION_STEPS) {
                    steps += 1
                    if (series.isTombstoned(next, deletedIds)) return@forEach
                    val task = series.occurrence(next)
                    if (task.id !in actualById) {
                        val trigger = series.triggerAt(next) ?: return@forEach
                        if (trigger.toEpochMilli() > nowMillis) {
                            add(
                                TaskReminderOccurrence(
                                    task,
                                    isProjected = true,
                                    openTaskId = series.anchor.id,
                                ),
                            )
                            return@forEach
                        }
                    }
                    next += 1
                }
            }
        }
    }

    private companion object {
        /** 周期至少一天，正常最多跨过一个已到点窗口；保留余量防止坏数据死循环。 */
        const val MAX_PROJECTION_STEPS = 32
    }
}
