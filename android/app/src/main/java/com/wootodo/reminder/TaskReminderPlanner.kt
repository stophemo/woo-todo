package com.wootodo.reminder

import com.wootodo.domain.Task
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskStatus
import java.time.Instant
import java.time.ZoneId

internal data class TaskReminderAlarm(
    val taskId: String,
    val triggerAt: Instant,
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
    ): List<TaskReminderAlarm> {
        val actualIds = tasks.mapTo(mutableSetOf()) { it.id }
        val alarms = linkedMapOf<String, TaskReminderAlarm>()

        tasks.forEach { task ->
            if (task.status == TaskStatus.PENDING) {
                TaskReminderPolicy.triggerAt(task, zoneId)?.let { trigger ->
                    alarms.putIfAbsent(task.id, TaskReminderAlarm(task.id, trigger))
                }
            }
        }

        TaskReminderResolver(tasks, deletedTaskIds, zoneId).projections(now).forEach { projected ->
            // 真实实例优先；同一天的随机初始 id 或已落库的确定性 id 都不再伪造投影。
            if (projected.task.id in actualIds) return@forEach
            TaskReminderPolicy.triggerAt(projected.task, zoneId)?.let { trigger ->
                alarms.putIfAbsent(projected.task.id, TaskReminderAlarm(projected.task.id, trigger))
            }
        }
        return alarms.values.toList()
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
    ): TaskReminderReconciliation {
        val planned = plan(tasks, deletedTaskIds, now, zoneId)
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
