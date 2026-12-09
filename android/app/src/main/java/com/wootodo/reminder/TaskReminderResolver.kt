package com.wootodo.reminder

import com.wootodo.domain.RecurringSeriesRules
import com.wootodo.domain.RecurringTaskSettler
import com.wootodo.domain.Task
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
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
 * 重复任务的提醒数列。以每个 series 最后一个真实实例为锚点，
 * 按 1 天或 7 天的固定相位推进，reminderDate 相对 occurrence 起点的偏移保持不变。
 *
 * 新协议（scheduleVersion=2）的 endDate 是系列截止日，null 表示无限；
 * 旧版 daily 的 endDate 也按新规则解释：end == start 或缺失表示无限，
 * end > start 表示截止。截止日只限制 occurrence 起点，显式提醒日期仍可落在截止日之后。
 *
 * index 0 永远是真实锚点，即使它的 id 是首次创建时的随机 UUID；
 * 后续 index 的 id 与结算器使用同一套确定性算法。
 */
internal class TaskReminderSeries private constructor(
    val anchor: Task,
    private val anchorStart: LocalDate,
    private val anchorReminderDate: LocalDate?,
    private val cutoff: LocalDate?,
    private val periodDays: Int,
    private val zoneId: ZoneId,
) {
    /**
     * 已完成/已放弃的锚点如果结算得比 occurrence 起点晚，投影必须从
     * “结算日之后”的第一期开始，和结算器使用同一个推进锚点。否则在
     * 迟到窗口内会把结算前的那一期重新投影成幽灵通知。
     */
    val firstAllowedIndex: Long =
        if (anchor.status == TaskStatus.PENDING) {
            0
        } else {
            val settledDay = anchor.settledAt?.let {
                Instant.ofEpochMilli(it).atZone(zoneId).toLocalDate()
            }
            if (settledDay == null || !settledDay.isAfter(anchorStart)) {
                1
            } else {
                ChronoUnit.DAYS.between(anchorStart, settledDay) / periodDays + 1
            }
        }

    /** 正偏移的首个通知日可能晚于多个 occurrence 起点，投影从第一期不再共享该通知日的位置开始。 */
    val firstProjectionIndex: Long =
        anchorReminderDate?.let { reminder ->
            val offset = ChronoUnit.DAYS.between(anchorStart, reminder)
            if (offset < 0) 1L
            else maxOf(1L, (offset + periodDays - 1) / periodDays)
        } ?: 1L

    fun occurrence(index: Long): Task {
        val shift = index * periodDays
        val start = startAt(index)
        return anchor.copy(
            id = RecurringTaskSettler.occurrenceId(anchor.seriesId, start),
            startDate = start,
            endDate = cutoff,
            status = TaskStatus.PENDING,
            settledAt = null,
            reminderDate = occurrenceReminderDate(start, index),
            recurrence = TaskRecurrence.DAILY,
            scheduleVersion = TaskScheduleRules.VERSION,
            repeatEveryDays = periodDays,
        )
    }

    /**
     * reminderDate 是系列相位。正偏移以用户选定的首个通知日为锚点：
     * 首个通知日之前生成的当前实例仍使用这一天，越过之后按固定间隔推进，
     * 不再对偏移取模把通知提前到本期开始那天。负偏移保持原提前量。
     */
    private fun occurrenceReminderDate(start: LocalDate, index: Long): LocalDate? {
        val anchorReminder = anchorReminderDate ?: return null
        val offset = ChronoUnit.DAYS.between(anchorStart, anchorReminder)
        if (offset < 0) return anchorReminder.plusDays(index * periodDays)
        if (!anchorReminder.isBefore(start)) return anchorReminder
        val gap = ChronoUnit.DAYS.between(anchorReminder, start)
        val jumps = (gap + periodDays - 1) / periodDays
        return anchorReminder.plusDays(jumps * periodDays)
    }

    /** occurrence 的起点必须落在系列截止日之前或当天；提醒日期本身不受此限制。 */
    fun startAt(index: Long): LocalDate = anchorStart.plusDays(index * periodDays)

    fun isWithinSeries(index: Long): Boolean {
        if (index < 0) return false
        val start = startAt(index)
        return cutoff == null || !start.isAfter(cutoff)
    }

    fun triggerAt(index: Long): Instant? {
        if (!isWithinSeries(index)) return null
        return TaskReminderPolicy.triggerAt(occurrence(index), zoneId)
    }

    /** 与 [now] 同一天或之前最近的 occurrence 序号，可能为负。 */
    fun indexNear(now: Instant): Long {
        val phase = anchorReminderDate ?: anchorStart
        val days = ChronoUnit.DAYS.between(
            phase,
            now.atZone(zoneId).toLocalDate(),
        )
        return Math.floorDiv(days, periodDays.toLong())
    }

    /** 由 expected trigger 反推它属于哪一期，日期、时刻或截止日不吻合时返回 null。 */
    fun indexForTrigger(expectedTriggerMillis: Long): Long? {
        val expectedDate = Instant.ofEpochMilli(expectedTriggerMillis)
            .atZone(zoneId)
            .toLocalDate()
        val phase = anchorReminderDate ?: anchorStart
        val days = ChronoUnit.DAYS.between(phase, expectedDate)
        if (days < 0 || days % periodDays != 0L) return null
        val index = days / periodDays
        if (!isWithinSeries(index)) return null
        if (triggerAt(index)?.toEpochMilli() != expectedTriggerMillis) return null
        return index
    }

    fun isTombstoned(index: Long, deletedTaskIds: Set<String>): Boolean {
        val id = if (index == 0L) anchor.id else occurrence(index).id
        return id.lowercase() in deletedTaskIds
    }

    /** 结算器只会从锚点的下一条继续；若它已被删除，整个序列停止。 */
    fun isContinuationDeleted(deletedTaskIds: Set<String>): Boolean =
        isTombstoned(1, deletedTaskIds)

    fun isAnchorTombstoned(deletedTaskIds: Set<String>): Boolean =
        isTombstoned(0, deletedTaskIds)

    /**
     * 返回 index 之前（含 index）最早的 tombstone。
     *
     * 删除某一期后，结算器不会跨过它继续推进；解析器也必须用同一屏障，
     * 否则“下一期已删、再下一期未删”时会把中间 tombstone 当空气，
     * 在多年后复活幽灵通知。扫描结果缓存，并按需向后扩展。
     */
    fun barrierThrough(index: Long, deletedTaskIds: Set<String>): Long? {
        if (index < 0) return null
        if (isAnchorTombstoned(deletedTaskIds)) return 0
        firstBarrier?.let { return it }
        if (index <= scannedThrough) return null

        var cursor = scannedThrough + 1
        val target = minOf(index, MAX_BARRIER_SCAN_INDEX)
        while (cursor <= target && isWithinSeries(cursor)) {
            if (isTombstoned(cursor, deletedTaskIds)) {
                firstBarrier = cursor
                break
            }
            cursor += 1
        }
        scannedThrough = maxOf(scannedThrough, target)
        return firstBarrier
    }

    private var scannedThrough: Long = 0
    private var firstBarrier: Long? = null

    companion object {
        fun from(task: Task, zoneId: ZoneId): TaskReminderSeries? {
            if (task.recurrence != TaskRecurrence.DAILY) return null
            val start = task.startDate ?: return null
            val isNewSchedule = TaskScheduleRules.isNewSchedule(task.scheduleVersion)
            val periodDays = if (isNewSchedule) {
                task.repeatEveryDays.takeIf { it in TaskScheduleRules.REPEAT_INTERVAL_OPTIONS }
                    ?: TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS
            } else {
                TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS
            }
            val cutoff = if (isNewSchedule) {
                task.endDate
            } else {
                val legacyEnd = task.endDate
                if (legacyEnd != null && legacyEnd.isBefore(start)) return null
                legacyEnd?.takeIf { it.isAfter(start) }
            }
            if (cutoff != null && cutoff.isBefore(start)) return null
            return TaskReminderSeries(
                anchor = task,
                anchorStart = start,
                anchorReminderDate = task.reminderDate,
                cutoff = cutoff,
                periodDays = periodDays,
                zoneId = zoneId,
            )
        }

        /** 只用于防御时间戳损坏导致的超长扫描，不限制正常的多年重复序列。 */
        private const val MAX_BARRIER_SCAN_INDEX = 100_000L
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
    private val actualStartsBySeries: Map<String, Set<LocalDate>> =
        tasks.asSequence()
            .mapNotNull { task ->
                val start = task.startDate ?: return@mapNotNull null
                task.seriesId.lowercase() to start
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, starts) -> starts.toSet() }
    private val tasksBySeries = tasks.groupBy { it.seriesId.lowercase() }
    private val activeBySeries: Map<String, RecurringSeriesRules.Member> =
        tasksBySeries.mapNotNull { (seriesKey, group) ->
            // 与结算器共用停用规则：最新成员一旦改成 once/无日期，就不再投影。
            val active = RecurringSeriesRules.activeDailyAnchor(
                group.map { task ->
                    RecurringSeriesRules.Member(
                        id = task.id,
                        startDate = task.startDate,
                        recurrence = task.recurrence,
                        updatedAt = task.updatedAt,
                    )
                },
            ) ?: return@mapNotNull null
            seriesKey to active
        }.toMap()
    private val seriesById: Map<String, TaskReminderSeries> =
        activeBySeries.mapNotNull { (seriesKey, active) ->
            val anchor = tasksBySeries[seriesKey]
                ?.firstOrNull { it.id.equals(active.id, ignoreCase = true) }
                ?: return@mapNotNull null
            seriesKey to TaskReminderSeries.from(anchor, zoneId)
        }.mapNotNull { (seriesKey, series) -> series?.let { seriesKey to it } }.toMap()

    /**
     * 冷启动和 receiver 共用：先看真实实例，再按 expected trigger 反推投影。
     * 已落库的完成/放弃状态、改过的提醒时间和 tombstone 都优先于投影。
     */
    fun resolveByTrigger(
        taskId: String,
        expectedTriggerMillis: Long,
        now: Instant,
    ): TaskReminderOccurrence? {
        actualById[taskId]?.takeIf { it.id.lowercase() !in deletedIds }?.let { actual ->
            // 已关闭的 daily 序列里残留的旧 pending 实例，不能因为旧闹钟还在途就投递。
            if (actual.recurrence == TaskRecurrence.DAILY &&
                !activeBySeries[actual.seriesId.lowercase()]
                    ?.id
                    .equals(actual.id, ignoreCase = true)
            ) {
                return null
            }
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
            if (series.isAnchorTombstoned(deletedIds)) return@forEach
            val index = series.indexForTrigger(expectedTriggerMillis) ?: return@forEach
            // index 0 是真实锚点，永远不能伪造一个同日起始的投影。
            if (index <= 0) return@forEach
            // 正偏移的首个通知日之前，不能让多个 occurrence 共享同一个提醒。
            if (index < series.firstProjectionIndex) return@forEach
            // 较晚完成的锚点已经覆盖到结算日；它之前的期不能再被投影。
            if (index < series.firstAllowedIndex) return@forEach
            // 任何更早的 tombstone 都让序列停止；不能因为只检查 index1 就跨过中间删除。
            val barrier = series.barrierThrough(index, deletedIds)
            if (barrier != null && barrier <= index) return@forEach
            if (series.isTombstoned(index, deletedIds)) return@forEach
            val occurrence = series.occurrence(index)
            if (occurrence.id != taskId) return@forEach
            // 同一起始日已经有真实实例（可能是首次创建的随机 id）时不能重复投递。
            if (hasActualOn(series, series.startAt(index))) return@forEach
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
     * receiver 先结算、再投递时的补偿：旧实例刚被自动 PASS，但新的当前实例
     * 已经在同一提醒时刻落库。只接受同一 series、仍在 pending、trigger 完全
     * 吻合的真实实例，因此不会复活用户手动完成、放弃或删除的任务。
     */
    fun resolveReplacementFor(
        taskId: String,
        expectedTriggerMillis: Long,
        now: Instant,
    ): TaskReminderOccurrence? {
        val replaced = actualById[taskId] ?: return null
        if (replaced.id.lowercase() in deletedIds) return null
        // 只有“结算后已不再是同一提醒”的旧实例才允许指向新当前实例；
        // 用户刚改了时间但旧任务仍 pending 时，旧闹钟不能投递另一期。
        val replacedTrigger = TaskReminderPolicy.triggerAt(replaced, zoneId)?.toEpochMilli()
        if (replaced.status == TaskStatus.PENDING && replacedTrigger == expectedTriggerMillis) {
            return null
        }
        val seriesKey = replaced.seriesId.lowercase()
        val today = now.atZone(zoneId).toLocalDate()
        val active = activeBySeries[seriesKey] ?: return null
        val replacement = actualById.values.asSequence()
            .filter { it.id != replaced.id }
            .filter { it.seriesId.lowercase() == seriesKey }
            .filter { it.recurrence == TaskRecurrence.DAILY }
            .filter { it.status == TaskStatus.PENDING }
            .filter { it.id.lowercase() !in deletedIds }
            // 补偿也必须遵守序列停用规则：当前成员改成 once/无日期后，
            // 不能从同 series 的旧 pending daily 里再找一个来投递。
            .filter { it.id.equals(active.id, ignoreCase = true) }
            .filter { it.startDate == null || !it.startDate.isAfter(today) }
            .filter {
                TaskReminderPolicy.triggerAt(it, zoneId)?.toEpochMilli() ==
                    expectedTriggerMillis
            }
            .filter {
                TaskReminderPolicy.isDeliverable(
                    it,
                    expectedTriggerMillis,
                    now,
                    zoneId,
                    lateGraceMillis,
                )
            }
            .maxByOrNull { it.startDate ?: LocalDate.MIN }
            ?: return null
        return TaskReminderOccurrence(
            task = replacement,
            isProjected = false,
            openTaskId = replacement.id,
        )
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
                if (series.isAnchorTombstoned(deletedIds)) return@forEach

                val near = series.indexNear(now)
                var index = maxOf(
                    0L,
                    near - 1,
                    series.firstAllowedIndex,
                    series.firstProjectionIndex,
                )
                // 先检查过去是否存在 tombstone；这是“删除第 3 期后隔多日打开”
                // 仍不会从当前期继续投影的关键。
                val barrier = series.barrierThrough(index, deletedIds)
                if (barrier != null && barrier <= index) return@forEach

                var current: Long? = null
                var steps = 0
                while (steps < MAX_PROJECTION_STEPS &&
                    series.isWithinSeries(index) &&
                    (barrier == null || index < barrier)
                ) {
                    steps += 1
                    // 向前遇到 tombstone 同样必须停止整个序列，不能只跳过它。
                    if (index > 0 && series.isTombstoned(index, deletedIds)) {
                        return@forEach
                    }
                    if (index > 0 &&
                        !hasActualOn(series, series.startAt(index))
                    ) {
                        val task = series.occurrence(index)
                        if (task.id !in actualById) {
                            val trigger = series.triggerAt(index)
                            if (trigger == null) return@forEach
                            if (trigger.toEpochMilli() >= earliest) {
                                if (trigger.toEpochMilli() > nowMillis) {
                                    // 未来第一期：没有已到点窗口时只返回它。
                                    add(
                                        TaskReminderOccurrence(
                                            task,
                                            isProjected = true,
                                            openTaskId = series.anchor.id,
                                        ),
                                    )
                                    return@forEach
                                }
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

                var next = currentIndex + 1
                steps = 0
                while (steps < MAX_PROJECTION_STEPS &&
                    series.isWithinSeries(next) &&
                    (barrier == null || next < barrier)
                ) {
                    steps += 1
                    if (series.isTombstoned(next, deletedIds)) {
                        return@forEach
                    }
                    if (!hasActualOn(series, series.startAt(next))) {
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
                    }
                    next += 1
                }
            }
        }
    }

    private fun hasActualOn(series: TaskReminderSeries, start: LocalDate): Boolean =
        actualStartsBySeries[series.anchor.seriesId.lowercase()]?.contains(start) == true

    private companion object {
        /** 周期至少一天，正常最多跨过一个已到点窗口；保留余量防止坏数据死循环。 */
        const val MAX_PROJECTION_STEPS = 32
    }
}
