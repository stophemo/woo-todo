package com.wootodo.reminder

import com.wootodo.domain.Task
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import java.time.Instant
import java.time.ZoneId

internal data class TaskReminderAlarm(
    val taskId: String,
    val triggerAt: Instant,
    /** true 时使用 setAlarmClock 和闹钟铃声 channel；权限缺失时降级为普通提醒。 */
    val useAlarmClock: Boolean = false,
    /**
     * true 时使用 setExactAndAllowWhileIdle，不显示系统闹钟图标。
     * 只用于 v3 显式提醒方式；权限缺失时由调度器降级为普通闹钟。
     */
    val useExactAlarm: Boolean = false,
) {
    val triggerMillis: Long get() = triggerAt.toEpochMilli()
}

internal data class TaskReminderReconciliation(
    val alarmsToSet: List<TaskReminderAlarm>,
    val taskIdsToCancel: List<String>,
    /** 需要继续保留在 SharedPreferences 中的 generation，包括尚未消费的延迟广播。 */
    val scheduledTriggers: Map<String, Long>,
)

/**
 * 只排真实 pending 任务和提醒数列上的最近投影，不预生成未来多天的落库实例。
 * 投影由 [TaskReminderResolver] 按日数除法定位，提前提醒可以跨多条尚未创建的 occurrence。
 */
internal object TaskReminderPlanner {
    fun plan(
        tasks: List<Task>,
        deletedTaskIds: Set<String> = emptySet(),
        now: Instant = Instant.now(),
        zoneId: ZoneId = TaskDateRules.zoneId,
        exactAlarmAllowed: Boolean = false,
    ): List<TaskReminderAlarm> {
        val deletedIds = deletedTaskIds.mapTo(mutableSetOf()) { it.lowercase() }
        val actualIds = tasks
            .filterNot { it.id.lowercase() in deletedIds }
            .mapTo(mutableSetOf()) { it.id }
        // v3 相位按同 series 分组计算，避免每个任务都全量扫描。
        val seriesTasks = tasks.groupBy { it.seriesId.lowercase() }
        fun planAlarm(task: Task, trigger: Instant): TaskReminderAlarm {
            val useAlarmClock = task.alarmEnabled && exactAlarmAllowed
            return TaskReminderAlarm(
                taskId = task.id,
                triggerAt = trigger,
                useAlarmClock = useAlarmClock,
                useExactAlarm = !useAlarmClock &&
                    exactAlarmAllowed &&
                    task.scheduleVersion == TaskScheduleRules.ADVANCED_VERSION &&
                    task.reminderMode != null,
            )
        }
        val alarms = linkedMapOf<String, TaskReminderAlarm>()
        // 同一 series 同一天只保留一条提醒。真实实例优先，并选 updatedAt
        // 最新的一条；投影随后加入时会被这个键挡住。
        val seriesFireDays = mutableSetOf<String>()

        fun seriesFireKey(task: Task): String? {
            if (task.recurrence != TaskRecurrence.DAILY) return null
            val day = task.reminderDate ?: task.startDate ?: return null
            return "${task.seriesId.lowercase()}|$day"
        }

        val preferredActualId = mutableMapOf<String, String>()
        tasks.forEach { task ->
            if (task.status != TaskStatus.PENDING || task.id.lowercase() in deletedIds) {
                return@forEach
            }
            if (!TaskReminderSeriesPhase.isOccurrence(
                    task = task,
                    sameSeriesTasks = seriesTasks[task.seriesId.lowercase()].orEmpty(),
                    deletedTaskIds = deletedIds,
                )
            ) {
                return@forEach
            }
            val key = seriesFireKey(task) ?: return@forEach
            val existingId = preferredActualId[key]
            val existing = existingId?.let { id -> tasks.firstOrNull { it.id == id } }
            if (existing == null || task.updatedAt > existing.updatedAt ||
                (task.updatedAt == existing.updatedAt && task.id < existing.id)
            ) {
                preferredActualId[key] = task.id
            }
        }

        tasks.forEach { task ->
            if (task.id.lowercase() in deletedIds) return@forEach
            if (task.status == TaskStatus.PENDING) {
                // v3 的非发生日锚点只是相位种子：既不能排真实提醒，也不能让
                // 未知年份的工作日规则猜测投递。
                if (!TaskReminderSeriesPhase.isOccurrence(
                        task = task,
                        sameSeriesTasks = seriesTasks[task.seriesId.lowercase()].orEmpty(),
                        deletedTaskIds = deletedIds,
                    )
                ) {
                    return@forEach
                }
                val key = seriesFireKey(task)
                if (key != null && preferredActualId[key] != task.id) return@forEach
                TaskReminderPolicy.triggerAt(task, zoneId)?.let { trigger ->
                    seriesFireKey(task)?.let { key ->
                        if (!seriesFireDays.add(key)) return@let
                    }
                    alarms.putIfAbsent(
                        task.id,
                        planAlarm(task, trigger),
                    )
                }
            }
        }

        TaskReminderResolver(tasks, deletedTaskIds, zoneId).projections(now).forEach { projected ->
            // 真实实例优先；同一天的随机初始 id 或已落库的确定性 id 都不再伪造投影。
            if (projected.task.id in actualIds) return@forEach
            TaskReminderPolicy.triggerAt(projected.task, zoneId)?.let { trigger ->
                seriesFireKey(projected.task)?.let { key ->
                    if (!seriesFireDays.add(key)) return@let
                }
                alarms.putIfAbsent(
                    projected.task.id,
                    planAlarm(projected.task, trigger),
                )
            }
        }
        return alarms.values.toList()
    }

    /**
     * BOOT_COMPLETED 后为重启前已排、尚未消费且仍在迟到窗口内的 generation 补排。
     *
     * 只处理 [reconcile] 保留到 `scheduledTriggers` 的过去条目：它们由用户确认过
     * 的旧 generation，重启丢失后才能补投一次；常规刷新不会调用本方法，避免重复
     * 唤醒。同一目标任务即使对应多条旧记录也只补一条，接收端再用 generation
     * 校验和 consume 保证最多投递一次。
     */
    fun missedGenerations(
        tasks: List<Task>,
        storedTriggers: Map<String, Long>,
        now: Instant,
        zoneId: ZoneId = TaskDateRules.zoneId,
        lateGraceMillis: Long = TaskReminderPolicy.LATE_DELIVERY_GRACE_MILLIS,
        deletedTaskIds: Set<String> = emptySet(),
    ): List<TaskReminderAlarm> {
        if (storedTriggers.isEmpty()) return emptyList()
        val nowMillis = now.toEpochMilli()
        val resolver = TaskReminderResolver(
            tasks = tasks,
            deletedTaskIds = deletedTaskIds,
            zoneId = zoneId,
            lateGraceMillis = lateGraceMillis,
        )
        val replayed = mutableListOf<TaskReminderAlarm>()
        val replayedOccurrences = mutableSetOf<String>()
        storedTriggers.entries
            .filter { (_, trigger) ->
                trigger <= nowMillis && nowMillis - trigger <= lateGraceMillis
            }
            .sortedWith(compareBy({ it.value }, { it.key }))
            .forEach { (taskId, triggerMillis) ->
                val resolved = resolver.resolveByTrigger(taskId, triggerMillis, now)
                    ?: resolver.resolveReplacementFor(taskId, triggerMillis, now)
                    ?: return@forEach
                val occurrenceKey = ReminderPresentationPolicy.sessionToken(
                    resolved.task.id,
                    triggerMillis,
                )
                if (!replayedOccurrences.add(occurrenceKey)) return@forEach
                // 过去到点的补排只需要唤醒一次；保留原 generation 时刻让 receiver
                // 再次校验 12 小时窗口，不显示系统闹钟图标。
                replayed += TaskReminderAlarm(
                    taskId = taskId,
                    triggerAt = Instant.ofEpochMilli(triggerMillis),
                )
            }
        return replayed
    }

    /**
     * 把期望的闹钟与已持久化的 generation 对齐。
     *
     * - 未来 trigger 始终重新 set，用于重启后恢复，重复调用不会改变结果。
     * - 已到点但仍在迟到窗口内的同一 generation 必须保留，不能 cancel 掉可能还在途的广播。
     * - trigger 已变化、任务消失或超出窗口的 generation 才取消。
     */
    fun reconcile(
        tasks: List<Task>,
        storedTriggers: Map<String, Long>,
        now: Instant,
        zoneId: ZoneId = TaskDateRules.zoneId,
        lateGraceMillis: Long = TaskReminderPolicy.LATE_DELIVERY_GRACE_MILLIS,
        deletedTaskIds: Set<String> = emptySet(),
        exactAlarmAllowed: Boolean = false,
    ): TaskReminderReconciliation {
        val planned = plan(
            tasks = tasks,
            deletedTaskIds = deletedTaskIds,
            now = now,
            zoneId = zoneId,
            exactAlarmAllowed = exactAlarmAllowed,
        )
        val plannedIds = planned.mapTo(mutableSetOf()) { it.taskId }
        val nowMillis = now.toEpochMilli()
        val alarmsToSet = mutableListOf<TaskReminderAlarm>()
        val taskIdsToCancel = mutableListOf<String>()
        val scheduledTriggers = linkedMapOf<String, Long>()

        planned.forEach { alarm ->
            val triggerMillis = alarm.triggerMillis
            val storedTrigger = storedTriggers[alarm.taskId]
            when {
                triggerMillis > nowMillis -> {
                    alarmsToSet += alarm
                    scheduledTriggers[alarm.taskId] = triggerMillis
                }

                storedTrigger == triggerMillis &&
                    nowMillis - triggerMillis <= lateGraceMillis -> {
                    scheduledTriggers[alarm.taskId] = triggerMillis
                }

                storedTrigger != null -> taskIdsToCancel += alarm.taskId
            }
        }
        storedTriggers.keys.filterNot { it in plannedIds }.forEach(taskIdsToCancel::add)

        return TaskReminderReconciliation(
            alarmsToSet = alarmsToSet,
            taskIdsToCancel = taskIdsToCancel.distinct(),
            scheduledTriggers = scheduledTriggers,
        )
    }
}
