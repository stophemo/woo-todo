package com.wootodo.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.wootodo.data.TaskRepositoryProvider
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 推迟到点后的重投；token 和原 trigger 不变，重复投递只会成功一次。 */
class TaskReminderSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val token = intent?.getStringExtra(EXTRA_TOKEN) ?: return
        val expectedUntil = intent.getLongExtra(EXTRA_SNOOZE_UNTIL, Long.MIN_VALUE)
        if (expectedUntil == Long.MIN_VALUE) return
        val appContext = context.applicationContext
        val repository = (appContext as? TaskRepositoryProvider)?.taskRepository ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val store = TaskReminderSessionStore(appContext)
                val current = store.get(token) ?: return@launch
                val now = Instant.now()
                if (ReminderSessionPolicy.isExpired(current, now)) {
                    store.dismiss(token)
                    NotificationHelper.cancelTaskReminder(appContext, current)
                    return@launch
                }
                if (now.toEpochMilli() +
                    ReminderSessionPolicy.EARLY_TOLERANCE_MILLIS < expectedUntil
                ) {
                    // 系统提前投递：保持 SNOOZED，重新设置同一个目标。
                    if (current.snoozeUntilMillis == expectedUntil) {
                        TaskReminderSnoozeScheduler.schedule(appContext, current)
                    }
                    return@launch
                }
                val claimed = store.claimSnooze(token, expectedUntil, now) ?: return@launch
                TaskReminderSnoozeScheduler.cancel(appContext, token)
                val snapshot = repository.scheduleSnapshot()
                val resolver = TaskReminderResolver(
                    tasks = snapshot.tasks,
                    deletedTaskIds = snapshot.deletedTaskIds,
                    lateGraceMillis = ReminderSessionPolicy.resolverGraceMillis(claimed),
                )
                val resolved = resolver.resolveByTrigger(
                    taskId = claimed.taskId,
                    expectedTriggerMillis = claimed.triggerMillis,
                    now = now,
                ) ?: resolver.resolveReplacementFor(
                    taskId = claimed.taskId,
                    expectedTriggerMillis = claimed.triggerMillis,
                    now = now,
                )
                if (resolved == null ||
                    !ReminderSessionPolicy.isCurrent(claimed, resolved.task)
                ) {
                    store.dismiss(token)
                    NotificationHelper.cancelTaskReminder(appContext, claimed)
                    return@launch
                }
                val playAlarm = claimed.legacyAlarm &&
                    resolved.task.alarmEnabled &&
                    TaskReminderAlarmPermission.canScheduleExactAlarms(appContext)
                val fullScreenAllowed = NotificationHelper.canPresentFullScreen(appContext)
                val plan = ReminderPresentationPolicy.resolve(
                    task = resolved.task,
                    fullScreenAllowed = fullScreenAllowed,
                    legacyAlarm = playAlarm,
                )
                val active = claimed.copy(
                    playAudioInActivity = plan.playAlertInActivity,
                )
                store.put(active)
                val shown = NotificationHelper.showTaskReminder(
                    context = appContext,
                    task = resolved.task,
                    openTaskId = resolved.openTaskId,
                    isAlarm = playAlarm,
                    sessionToken = token,
                    fullScreenAllowed = fullScreenAllowed,
                )
                if (!shown) {
                    store.dismiss(token)
                    NotificationHelper.cancelTaskReminder(appContext, active)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val EXTRA_TOKEN = "task_reminder_snooze_token"
        const val EXTRA_SNOOZE_UNTIL = "task_reminder_snooze_until"
    }
}
