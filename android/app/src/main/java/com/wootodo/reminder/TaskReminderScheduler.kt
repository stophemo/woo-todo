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
import com.wootodo.ui.MainActivity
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
     * 提醒日期与 occurrence 相互独立：可以提前、当天或延后，重复任务也不会因为
     * 提醒日期晚于单日实例而被丢弃；序列截止日只限制后续 occurrence 的起点。
     */
    fun triggerAt(task: Task, zoneId: ZoneId = TaskDateRules.zoneId): Instant? {
        if (task.status != TaskStatus.PENDING) return null
        val date = task.reminderDate ?: task.startDate ?: task.endDate ?: return null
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

    /** 精确闹钟被系统撤销/取消时，由晚一分钟的普通闹钟兜底，避免提醒丢失。 */
    private const val ALARM_BACKUP_DELAY_MILLIS = 60_000L
    private const val BACKUP_REQUEST_XOR = 0x5A5A5A5A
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
            val exactAlarmAllowed = TaskReminderAlarmPermission.canScheduleExactAlarms(appContext)
            val reconciliation = TaskReminderPlanner.reconcile(
                tasks = snapshot.tasks,
                storedTriggers = storedTriggers,
                now = now,
                deletedTaskIds = snapshot.deletedTaskIds,
                exactAlarmAllowed = exactAlarmAllowed,
            )

            reconciliation.taskIdsToCancel.forEach { cancelAlarmLocked(appContext, it) }
            reconciliation.alarmsToSet.forEach { alarm ->
                scheduleAlarm(appContext, alarm)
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
        // 同一次投递的精确闹钟/普通兜底全部取消，避免迟到窗口内再次唤醒。
        cancelAlarmLocked(appContext, taskId)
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
        val manager = alarmManager(context)
        manager.cancel(pendingIntent(context, taskId, null))
        manager.cancel(pendingIntent(context, taskId, null, backup = true))
    }

    /**
     * 只有用户开启闹钟且系统允许精确闹钟时才使用 setAlarmClock；否则保持普通提醒。
     * 精确闹钟额外保留一个晚一分钟的普通闹钟：权限被撤销时系统会取消精确闹钟，
     * 普通闹钟仍在，receiver 会因权限缺失自动改用普通通知 channel。
     * setAlarmClock 抛 SecurityException 时也回退到普通闹钟，并同步更新
     * PendingIntent 的闹钟标记，避免投递时误用闹钟 channel。
     */
    private fun scheduleAlarm(context: Context, alarm: TaskReminderAlarm) {
        val manager = alarmManager(context)
        val triggerMillis = alarm.triggerMillis
        if (alarm.useAlarmClock) {
            manager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerMillis + ALARM_BACKUP_DELAY_MILLIS,
                pendingIntent(context, alarm.taskId, triggerMillis, backup = true),
            )
            try {
                manager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(
                        triggerMillis,
                        alarmClockShowIntent(context, alarm.taskId),
                    ),
                    pendingIntent(context, alarm.taskId, triggerMillis, useAlarmClock = true),
                )
                return
            } catch (_: SecurityException) {
                // 权限刚被撤销，继续走普通提醒。
            }
        }
        // 普通模式下不能留下上一次精确闹钟的兜底，否则会多一次无意义唤醒。
        manager.cancel(pendingIntent(context, alarm.taskId, null, backup = true))
        manager.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            triggerMillis,
            pendingIntent(context, alarm.taskId, triggerMillis, useAlarmClock = false),
        )
    }

    private fun alarmManager(context: Context): AlarmManager =
        context.getSystemService(AlarmManager::class.java)

    /** 系统闹钟图标/锁屏点击入口；投影 id 不对应真实任务，因此统一回到主页。 */
    private fun alarmClockShowIntent(context: Context, taskId: String): PendingIntent =
        PendingIntent.getActivity(
            context,
            taskId.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun pendingIntent(
        context: Context,
        taskId: String,
        triggerMillis: Long?,
        useAlarmClock: Boolean = false,
        backup: Boolean = false,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            taskId.hashCode() xor if (backup) BACKUP_REQUEST_XOR else 0,
            Intent(context, TaskReminderReceiver::class.java).apply {
                data = Uri.parse(
                    "wootodo://task-reminder/$taskId" + if (backup) "?backup=1" else "",
                )
                putExtra(TaskReminderReceiver.EXTRA_TASK_ID, taskId)
                putExtra(TaskReminderReceiver.EXTRA_USE_ALARM, useAlarmClock)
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
