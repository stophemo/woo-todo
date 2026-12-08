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
        val appContext = context.applicationContext
        val app = appContext as? WooTodoApplication ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val now = Instant.now()
                val deliveredBeforeSettle = deliverIfCurrent(
                    app = app,
                    taskId = taskId,
                    expectedTriggerMillis = expectedTriggerMillis,
                    now = now,
                )
                app.taskRepository.settleRecurringTasks(
                    today = now.atZone(TaskDateRules.zoneId).toLocalDate(),
                )
                // 投影的下一条 occurrence 可能刚刚由 settle 落库，落库后再尝试一次。
                if (!deliveredBeforeSettle) {
                    deliverIfCurrent(
                        app = app,
                        taskId = taskId,
                        expectedTriggerMillis = expectedTriggerMillis,
                        now = Instant.now(),
                    )
                }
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
        now: Instant,
    ): Boolean {
        val snapshot = app.taskRepository.scheduleSnapshot()
        val resolved = TaskReminderResolver(snapshot.tasks, snapshot.deletedTaskIds)
            .resolveByTrigger(taskId, expectedTriggerMillis, now) ?: return false
        if (!TaskReminderScheduler.consume(app, taskId, expectedTriggerMillis)) return false
        NotificationHelper.showTaskReminder(app, resolved.task, resolved.openTaskId)
        return true
    }

    companion object {
        const val EXTRA_TASK_ID = "task_reminder_task_id"
        const val EXTRA_TRIGGER_MILLIS = "task_reminder_trigger_millis"
    }
}
