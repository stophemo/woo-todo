package com.wootodo.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.wootodo.data.TaskRepository
import com.wootodo.data.TaskRepositoryProvider
import com.wootodo.domain.TaskDateRules
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class TaskReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val taskId = intent?.getStringExtra(EXTRA_TASK_ID) ?: return
        val expectedTriggerMillis = intent.getLongExtra(EXTRA_TRIGGER_MILLIS, Long.MIN_VALUE)
        if (expectedTriggerMillis == Long.MIN_VALUE) return
        val scheduledAsAlarm = intent.getBooleanExtra(EXTRA_USE_ALARM, false)
        val appContext = context.applicationContext
        val repository = (appContext as? TaskRepositoryProvider)?.taskRepository ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val now = Instant.now()
                // 先结算再投递：正偏移的通知日可能已经跨过旧 occurrence 的窗口。
                // 先投递旧实例会显示一条即将被自动 PASS 的任务；先结算后，旧的
                // 已排程闹钟会通过同 series、同 trigger 的新当前实例补投，既不
                // 丢通知，也不会把用户手动完成/放弃/删除的任务复活。
                repository.settleRecurringTasks(
                    today = now.atZone(TaskDateRules.zoneId).toLocalDate(),
                )
                deliverIfCurrent(
                    context = appContext,
                    repository = repository,
                    taskId = taskId,
                    expectedTriggerMillis = expectedTriggerMillis,
                    scheduledAsAlarm = scheduledAsAlarm,
                    now = Instant.now(),
                )
            } finally {
                ReminderWeatherRepository.refreshAsync(appContext)
                runCatching { TaskReminderScheduler.scheduleAll(appContext) }
                pendingResult.finish()
            }
        }
    }

    private suspend fun deliverIfCurrent(
        context: Context,
        repository: TaskRepository,
        taskId: String,
        expectedTriggerMillis: Long,
        scheduledAsAlarm: Boolean,
        now: Instant,
    ): Boolean {
        val snapshot = repository.scheduleSnapshot()
        val resolver = TaskReminderResolver(snapshot.tasks, snapshot.deletedTaskIds)
        val resolved = resolver.resolveByTrigger(taskId, expectedTriggerMillis, now)
            ?: resolver.resolveReplacementFor(taskId, expectedTriggerMillis, now)
            ?: return false
        if (!TaskReminderScheduler.consume(context, taskId, expectedTriggerMillis)) return false
        val playAlarm = scheduledAsAlarm &&
            resolved.task.alarmEnabled &&
            TaskReminderAlarmPermission.canScheduleExactAlarms(context)
        val sessionToken = if (resolved.task.reminderMode != null) {
            ReminderPresentationPolicy.sessionToken(taskId, expectedTriggerMillis)
        } else {
            // 旧任务没有 reminderMode：保持直接打开编辑页/主页的旧通知行为。
            null
        }
        val lockedOrScreenOff = NotificationHelper.isLockedOrScreenOff(context)
        // 锁屏/息屏沿用系统全屏通知意图；解锁状态也优先直接拉起全屏界面，
        // 若系统拦截后台启动，稍后自动退回带声音振动的普通通知。
        val fullScreenAllowed = if (lockedOrScreenOff) {
            NotificationHelper.canPresentFullScreen(context)
        } else {
            true
        }
        val plan = ReminderPresentationPolicy.resolve(
            task = resolved.task,
            fullScreenAllowed = fullScreenAllowed,
            legacyAlarm = playAlarm,
        )
        val store = TaskReminderSessionStore(context)
        if (sessionToken != null) {
            store.put(
                ReminderSessionPolicy.active(
                    taskId = taskId,
                    triggerMillis = expectedTriggerMillis,
                    openTaskId = resolved.openTaskId,
                    taskUpdatedAt = resolved.task.updatedAt,
                    legacyAlarm = playAlarm,
                    playAudioInActivity = plan.playAlertInActivity,
                ),
            )
        }
        var notificationFullScreen = fullScreenAllowed
        if (sessionToken != null && fullScreenAllowed && !lockedOrScreenOff) {
            val launched = runCatching {
                context.startActivity(
                    NotificationHelper.fullScreenReminderIntent(context, sessionToken),
                )
                true
            }.getOrDefault(false)
            if (launched) {
                delay(DIRECT_LAUNCH_VERIFY_MILLIS)
                if (FullScreenReminderActivity.isShowing) return true
            }
            notificationFullScreen = false
        }
        val shown = NotificationHelper.showTaskReminder(
            context = context,
            task = resolved.task,
            openTaskId = resolved.openTaskId,
            isAlarm = playAlarm,
            sessionToken = sessionToken,
            fullScreenAllowed = notificationFullScreen,
        )
        if (sessionToken != null && !shown) store.dismiss(sessionToken)
        return shown
    }

    companion object {
        private const val DIRECT_LAUNCH_VERIFY_MILLIS = 700L
        const val EXTRA_TASK_ID = "task_reminder_task_id"
        const val EXTRA_TRIGGER_MILLIS = "task_reminder_trigger_millis"
        const val EXTRA_USE_ALARM = "task_reminder_use_alarm"
    }
}
