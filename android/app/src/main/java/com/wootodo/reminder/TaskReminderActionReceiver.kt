package com.wootodo.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 通知上的“推迟 10 分钟”“关闭”以及通知被划掉时的统一入口。 */
class TaskReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val token = intent?.getStringExtra(EXTRA_TOKEN) ?: return
        val action = intent.getStringExtra(EXTRA_ACTION) ?: return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                when (action) {
                    ACTION_SNOOZE_DEFAULT -> snoozeDefault(appContext, token)
                    ACTION_DISMISS -> dismiss(appContext, token)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun snoozeDefault(context: Context, token: String) {
        val store = TaskReminderSessionStore(context)
        when (val result = store.snooze(
            token = token,
            minutes = ReminderPresentationPolicy.DEFAULT_SNOOZE_MINUTES,
            now = Instant.now(),
        )) {
            is ReminderSnoozeResult.Snoozed -> {
                NotificationHelper.cancelTaskReminder(context, result.session)
                TaskReminderSnoozeScheduler.schedule(context, result.session)
            }

            is ReminderSnoozeResult.AlreadySnoozed -> {
                // 连点通知按钮：沿用第一次推迟的目标，不重复顺延。
                NotificationHelper.cancelTaskReminder(context, result.session)
                TaskReminderSnoozeScheduler.schedule(context, result.session)
            }

            ReminderSnoozeResult.Missing,
            ReminderSnoozeResult.Invalid,
            -> NotificationHelper.cancelTaskReminder(
                context,
                token,
                ReminderPresentationPolicy.notificationId(token),
            )
        }
    }

    private fun dismiss(context: Context, token: String) {
        val removed = TaskReminderSessionStore(context).dismiss(token)
        NotificationHelper.cancelTaskReminder(
            context,
            token,
            removed?.notificationId ?: ReminderPresentationPolicy.notificationId(token),
        )
        TaskReminderSnoozeScheduler.cancel(context, token)
    }

    companion object {
        const val EXTRA_TOKEN = "task_reminder_session_token"
        const val EXTRA_ACTION = "task_reminder_session_action"
        const val ACTION_SNOOZE_DEFAULT = "com.wootodo.reminder.SNOOZE_DEFAULT"
        const val ACTION_DISMISS = "com.wootodo.reminder.DISMISS"
    }
}
