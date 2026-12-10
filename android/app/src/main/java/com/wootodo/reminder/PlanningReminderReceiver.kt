package com.wootodo.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.wootodo.data.TaskRepositoryProvider
import com.wootodo.domain.TaskDateRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PlanningReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            val handledDate = TaskDateRules.today()
            if (!ReminderPreferences.load(appContext).enabled) {
                ReminderScheduler.schedule(appContext)
                pendingResult.finish()
                return@launch
            }
            try {
                val repository = (appContext as? TaskRepositoryProvider)?.taskRepository
                if (repository == null) return@launch
                val tomorrow = handledDate.plusDays(1)
                val summary = DailyDigestText.summary(repository.previewTasksOn(tomorrow), tomorrow)
                NotificationHelper.showPlanningReminder(appContext, summary)
            } finally {
                ReminderPreferences.markHandled(appContext, handledDate)
                ReminderScheduler.schedule(appContext)
                pendingResult.finish()
            }
        }
    }
}
