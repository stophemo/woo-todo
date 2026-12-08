package com.wootodo.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.wootodo.WooTodoApplication
import com.wootodo.domain.Task
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskStatus
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object TaskReminderPolicy {
    const val DELIVERY_TOLERANCE_SECONDS = 60L
    const val LATE_DELIVERY_GRACE_MILLIS = 12L * 60 * 60 * 1000

    /**
     * 显式提醒日期优先，其次旧任务的开始/结束日期；无日期的一次性任务依赖显式提醒日期。
     *
     * 每天重复的实例到期后会自动放弃，晚于实例结束日的提醒不会发送。
     * 未设置结束日期的实例只持续任务当天，因此显式提醒必须不晚于开始日。
     */
    fun triggerAt(task: Task, zoneId: ZoneId = TaskDateRules.zoneId): Instant? {
        if (task.status != TaskStatus.PENDING) return null
        val explicitReminderDate = task.reminderDate
        if (task.recurrence == TaskRecurrence.DAILY && explicitReminderDate != null) {
            val instanceEnd = task.endDate ?: task.startDate
            if (instanceEnd != null && explicitReminderDate.isAfter(instanceEnd)) return null
        }
        val date = explicitReminderDate ?: task.startDate ?: task.endDate ?: return null
        val time = task.reminderTime ?: return null
        return date.atTime(time).atZone(zoneId).toInstant()
    }

    /** 同时校验 generation、未来容差和迟到窗口；窗口与调度器保留逻辑保持一致。 */
    fun isDeliverable(
        task: Task,
        expectedTriggerMillis: Long,
        now: Instant,
        zoneId: ZoneId = TaskDateRules.zoneId,
        lateGraceMillis: Long = LATE_DELIVERY_GRACE_MILLIS,
    ): Boolean {
        val trigger = triggerAt(task, zoneId) ?: return false
        if (trigger.toEpochMilli() != expectedTriggerMillis) return false
        if (trigger.isAfter(now.plusSeconds(DELIVERY_TOLERANCE_SECONDS))) return false
        return !trigger.isBefore(now.minusMillis(lateGraceMillis))
    }
}

object TaskReminderScheduler {
    private const val FILE_NAME = "task_reminder_schedule"
    private const val KEY_IDS = "scheduled_task_ids"
    private const val KEY_TRIGGER_PREFIX = "trigger_"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    fun scheduleAllAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            runCatching { scheduleAll(appContext) }
        }
    }

    suspend fun scheduleAll(context: Context, now: Instant = Instant.now()) {
        val appContext = context.applicationContext
        mutex.withLock {
            val snapshot = (appContext as WooTodoApplication).taskRepository.scheduleSnapshot()
            val prefs = preferences(appContext)
            val storedTriggers = prefs.getStringSet(KEY_IDS, emptySet()).orEmpty()
                .mapNotNull { taskId ->
                    val trigger = prefs.getLong(triggerKey(taskId), Long.MIN_VALUE)
                    if (trigger == Long.MIN_VALUE) null else taskId to trigger
                }
                .toMap()
            val reconciliation = TaskReminderPlanner.reconcile(
                tasks = snapshot.tasks,
                storedTriggers = storedTriggers,
                now = now,
                deletedTaskIds = snapshot.deletedTaskIds,
            )

            reconciliation.taskIdsToCancel.forEach { cancelAlarmLocked(appContext, it) }
            reconciliation.alarmsToSet.forEach { alarm ->
                alarmManager(appContext).setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    alarm.triggerMillis,
                    pendingIntent(appContext, alarm.taskId, alarm.triggerMillis),
                )
            }

            val editor = prefs.edit()
                .putStringSet(KEY_IDS, reconciliation.scheduledTriggers.keys.toSet())
            (storedTriggers.keys - reconciliation.scheduledTriggers.keys)
                .forEach { editor.remove(triggerKey(it)) }
            reconciliation.alarmsToSet.forEach { alarm ->
                editor.putLong(triggerKey(alarm.taskId), alarm.triggerMillis)
            }
            editor.apply()
        }
    }

    suspend fun cancel(context: Context, taskId: String) {
        mutex.withLock { cancelLocked(context.applicationContext, taskId) }
    }

    /** 消费一个已触发的 generation；过期广播不会取消后来重排的闹钟。 */
    suspend fun consume(
        context: Context,
        taskId: String,
        expectedTriggerMillis: Long,
    ): Boolean = mutex.withLock {
        val appContext = context.applicationContext
        val storedTrigger = preferences(appContext).getLong(triggerKey(taskId), Long.MIN_VALUE)
        if (storedTrigger != expectedTriggerMillis) return@withLock false
        val ids = preferences(appContext).getStringSet(KEY_IDS, emptySet()).orEmpty() - taskId
        preferences(appContext).edit()
            .putStringSet(KEY_IDS, ids)
            .remove(triggerKey(taskId))
            .apply()
        true
    }

    private fun cancelLocked(context: Context, taskId: String) {
        cancelAlarmLocked(context, taskId)
        val ids = preferences(context).getStringSet(KEY_IDS, emptySet()).orEmpty() - taskId
        preferences(context).edit()
            .putStringSet(KEY_IDS, ids)
            .remove(triggerKey(taskId))
            .apply()
    }

    private fun cancelAlarmLocked(context: Context, taskId: String) {
        alarmManager(context).cancel(pendingIntent(context, taskId, null))
    }

    private fun alarmManager(context: Context): AlarmManager =
        context.getSystemService(AlarmManager::class.java)

    private fun pendingIntent(
        context: Context,
        taskId: String,
        triggerMillis: Long?,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            taskId.hashCode(),
            Intent(context, TaskReminderReceiver::class.java).apply {
                data = Uri.parse("wootodo://task-reminder/$taskId")
                putExtra(TaskReminderReceiver.EXTRA_TASK_ID, taskId)
                if (triggerMillis != null) {
                    putExtra(TaskReminderReceiver.EXTRA_TRIGGER_MILLIS, triggerMillis)
                }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun triggerKey(taskId: String): String = KEY_TRIGGER_PREFIX + taskId

    private fun preferences(context: Context) =
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
}
