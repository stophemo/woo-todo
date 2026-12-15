package com.wootodo.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.wootodo.data.TaskRepositoryProvider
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
     *
     * reminderMode 只描述通知呈现方式，不是提醒开关。v3 允许省略它（缺失与
     * null 等价）；只要有 reminderTime，就沿用普通通知投递，不请求全屏。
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
        ReminderWeatherRepository.refreshAsync(appContext)
        scope.launch {
            runCatching { scheduleAll(appContext) }
        }
    }

    suspend fun scheduleAll(
        context: Context,
        now: Instant = Instant.now(),
        replayMissedGenerations: Boolean = false,
    ) {
        val appContext = context.applicationContext
        mutex.withLock {
            val repository = (appContext as? TaskRepositoryProvider)?.taskRepository
                ?: return@withLock
            val snapshot = repository.scheduleSnapshot()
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

            // 仅系统重启后补排：重启会清空 AlarmManager，过去 12 小时内已排但
            // 尚未消费的 generation 需要再唤醒一次。常规刷新（编辑、同步、打开
            // 应用）绝不重放，避免同一通知被反复投递。
            if (replayMissedGenerations) {
                TaskReminderPlanner.missedGenerations(
                    tasks = snapshot.tasks,
                    storedTriggers = reconciliation.scheduledTriggers,
                    now = now,
                    deletedTaskIds = snapshot.deletedTaskIds,
                ).forEach { alarm ->
                    scheduleAlarm(appContext, alarm)
                }
            }

            // 任务编辑/完成/删除后撤掉旧 occurrence 的通知；重启/改时区后
            // 把仍在有效期内的推迟重新交给 AlarmManager。
            val sessionStore = TaskReminderSessionStore(appContext)
            val resolvers = mutableMapOf<Long, TaskReminderResolver>()
            val removed = sessionStore.reconcile { session ->
                if (ReminderSessionPolicy.isExpired(session, now)) {
                    return@reconcile false
                }
                val grace = ReminderSessionPolicy.resolverGraceMillis(session)
                val resolver = resolvers.getOrPut(grace) {
                    TaskReminderResolver(
                        tasks = snapshot.tasks,
                        deletedTaskIds = snapshot.deletedTaskIds,
                        lateGraceMillis = grace,
                    )
                }
                val resolved = resolver.resolveByTrigger(
                    taskId = session.taskId,
                    expectedTriggerMillis = session.triggerMillis,
                    now = now,
                ) ?: resolver.resolveReplacementFor(
                    taskId = session.taskId,
                    expectedTriggerMillis = session.triggerMillis,
                    now = now,
                )
                ReminderSessionPolicy.isCurrent(session, resolved?.task)
            }
            removed.forEach { session ->
                NotificationHelper.cancelTaskReminder(appContext, session)
                TaskReminderSnoozeScheduler.cancel(appContext, session.token)
            }
            TaskReminderSnoozeScheduler.reconcile(appContext, sessionStore.all())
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
     * v3 显式提醒方式使用 setExactAndAllowWhileIdle：精确到点但不显示系统闹钟
     * 图标，也不申请新权限。没有精确权限、或权限在排程后被撤销时使用普通
     * setAndAllowWhileIdle；精确闹钟另排一条晚一分钟的普通兜底，系统撤销权限
     * 会取消精确闹钟但不会取消这条兜底。旧 alarmEnabled 仍优先 setAlarmClock。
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
        } else if (alarm.useExactAlarm) {
            manager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerMillis + ALARM_BACKUP_DELAY_MILLIS,
                pendingIntent(context, alarm.taskId, triggerMillis, backup = true),
            )
            try {
                manager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerMillis,
                    pendingIntent(context, alarm.taskId, triggerMillis),
                )
                return
            } catch (_: SecurityException) {
                // 权限刚被撤销：系统已取消精确闹钟，保留普通兜底并立即降级。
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
