package com.wootodo.reminder

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.wootodo.R
import com.wootodo.domain.Task
import com.wootodo.ui.EditTaskActivity
import com.wootodo.ui.MainActivity

object NotificationHelper {
    private const val CHANNEL_ID = "planning_reminder"
    private const val TASK_CHANNEL_ID = "task_reminder"
    private const val TASK_ALARM_CHANNEL_ID = "task_alarm"
    private const val NOTIFICATION_ID = 2310

    fun createChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.reminder_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.reminder_channel_description)
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val taskChannel = NotificationChannel(
            TASK_CHANNEL_ID,
            context.getString(R.string.task_reminder_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.task_reminder_channel_description)
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(taskChannel)
        createTaskAlarmChannel(context)
    }

    private fun createTaskAlarmChannel(context: Context) {
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: Settings.System.DEFAULT_ALARM_ALERT_URI
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val alarmChannel = NotificationChannel(
            TASK_ALARM_CHANNEL_ID,
            context.getString(R.string.task_alarm_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.task_alarm_channel_description)
            setSound(sound, audioAttributes)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 500, 250, 500)
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(alarmChannel)
    }

    fun showPlanningReminder(context: Context, summary: DailyDigestSummary) {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val planningIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            planningIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val body = if (summary.count == 0) {
            context.getString(R.string.reminder_text)
        } else {
            val preview = summary.titles.joinToString("、") +
                if (summary.count > summary.titles.size) " 等" else ""
            context.getString(R.string.reminder_tomorrow_tasks, summary.count, preview)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.reminder_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    }

    /**
     * 投影 occurrence 尚未落库，点击时打开真实锚点任务；没有可用锚点则回到主页，
     * 不能把不存在的虚拟 id 传给编辑页。
     */
    fun showTaskReminder(
        context: Context,
        task: Task,
        openTaskId: String? = task.id,
        isAlarm: Boolean = false,
    ) {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notificationId = task.id.hashCode()
        val targetTaskId = openTaskId?.takeIf { it.isNotBlank() }
        val contentIntent = PendingIntent.getActivity(
            context,
            notificationId,
            if (targetTaskId != null) {
                Intent(context, EditTaskActivity::class.java).apply {
                    putExtra(EditTaskActivity.EXTRA_TASK_ID, targetTaskId)
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            } else {
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(
            context,
            if (isAlarm) TASK_ALARM_CHANNEL_ID else TASK_CHANNEL_ID,
        )
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.task_reminder_title))
            .setContentText(task.title)
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setCategory(
                if (isAlarm) NotificationCompat.CATEGORY_ALARM
                else NotificationCompat.CATEGORY_REMINDER,
            )
            .setPriority(
                if (isAlarm) NotificationCompat.PRIORITY_MAX
                else NotificationCompat.PRIORITY_HIGH,
            )
            .build()
        NotificationManagerCompat.from(context).notify(notificationId, notification)
    }
}
