package com.wootodo.reminder

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.wootodo.WooTodoApplication
import com.wootodo.data.TaskRepositoryProvider
import com.wootodo.widget.TodayWidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SystemScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        val appContext = context.applicationContext
        // 重启/应用更新时进程可能刚被拉起，广播返回后随时会被回收。
        // goAsync 保证结算、重排和组件刷新全部完成后再结束接收器。
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val repository = (appContext as? TaskRepositoryProvider)?.taskRepository
                val settled = if (repository != null) {
                    // 先结算出当天真实实例，排程和通知解析才能看到最新 occurrence。
                    runCatching { repository.settleRecurringTasks() }.getOrDefault(0)
                } else {
                    0
                }
                runCatching { ReminderScheduler.schedule(appContext) }
                // 只有系统重启会清空 AlarmManager；此时补排过去 12 小时内已排
                // 未消费的 generation。日期/时区变化等普通刷新不重放旧提醒。
                runCatching {
                    TaskReminderScheduler.scheduleAll(
                        context = appContext,
                        replayMissedGenerations = action == Intent.ACTION_BOOT_COMPLETED,
                    )
                }
                if (settled > 0) {
                    (appContext as? WooTodoApplication)?.notifyLocalMutation()
                }
                runCatching { TodayWidgetUpdater.updateAll(appContext) }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}
