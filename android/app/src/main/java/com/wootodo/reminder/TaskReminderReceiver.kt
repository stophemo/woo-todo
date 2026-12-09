package com.wootodo.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.wootodo.WooTodoApplication
import com.wootodo.domain.TaskDateRules
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class TaskReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val taskId = intent?.getStringExtra(EXTRA_TASK_ID) ?: return
        val expectedTriggerMillis = intent.getLongExtra(EXTRA_TRIGGER_MILLIS, Long.MIN_VALUE)
        if (expectedTriggerMillis == Long.MIN_VALUE) return
        val scheduledAsAlarm = intent.getBooleanExtra(EXTRA_USE_ALARM, false)
        val appContext = context.applicationContext
        val app = appContext as? WooTodoApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val now = Instant.now()
                // 先结算再投递：正偏移的通知日可能已经跨过旧 occurrence 的窗口。
                // 先投递旧实例会显示一条即将被自动 PASS 的任务；先结算后，旧的
                // 已排程闹钟会通过同 series、同 trigger 的新当前实例补投，既不
                // 丢通知，也不会把用户手动完成/放弃/删除的任务复活。
                app.taskRepository.settleRecurringTasks(
                    today = now.atZone(TaskDateRules.zoneId).toLocalDate(),
                )
                deliverIfCurrent(
                    app = app,
                    taskId = taskId,
                    expectedTriggerMillis = expectedTriggerMillis,
                    scheduledAsAlarm = scheduledAsAlarm,
                    now = Instant.now(),
                )
            } finally {
                runCatching { TaskReminderScheduler.scheduleAll(appContext) }
                pendingResult.finish()
            }
        }
    }

    private suspend fun deliverIfCurrent(
        app: WooTodoApplication,
        taskId: String,
        expectedTriggerMillis: Long,
        scheduledAsAlarm: Boolean,
        now: Instant,
    ): Boolean {
        val snapshot = app.taskRepository.scheduleSnapshot()
        val resolver = TaskReminderResolver(snapshot.tasks, snapshot.deletedTaskIds)
        val resolved = resolver.resolveByTrigger(taskId, expectedTriggerMillis, now)
            ?: resolver.resolveReplacementFor(taskId, expectedTriggerMillis, now)
            ?: return false
        if (!TaskReminderScheduler.consume(app, taskId, expectedTriggerMillis)) return false
        val playAlarm = scheduledAsAlarm &&
            resolved.task.alarmEnabled &&
            TaskReminderAlarmPermission.canScheduleExactAlarms(app)
        NotificationHelper.showTaskReminder(
            context = app,
            task = resolved.task,
            openTaskId = resolved.openTaskId,
            isAlarm = playAlarm,
        )
        return true
    }

    companion object {
        const val EXTRA_TASK_ID = "task_reminder_task_id"
        const val EXTRA_TRIGGER_MILLIS = "task_reminder_trigger_millis"
        const val EXTRA_USE_ALARM = "task_reminder_use_alarm"
    }
}
