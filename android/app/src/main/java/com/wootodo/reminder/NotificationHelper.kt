package com.wootodo.reminder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.wootodo.R
import com.wootodo.domain.Task
import com.wootodo.ui.EditTaskActivity
import com.wootodo.ui.MainActivity

object NotificationHelper {
    /**
     * 设备测试注入渠道重要性：真实渠道一旦被设为 IMPORTANCE_NONE，系统在
     * 同一进程内不允许再升回原重要性，会污染后续用例；测试只用它模拟用户设置。
     */
    @Volatile
    internal var channelImportanceOverride: ((String) -> Int?)? = null

    private const val CHANNEL_ID = "planning_reminder"
    private const val TASK_CHANNEL_ID = ReminderPresentationPolicy.CHANNEL_LEGACY
    private const val TASK_ALARM_CHANNEL_ID = ReminderPresentationPolicy.CHANNEL_LEGACY_ALARM
    private const val NOTIFICATION_ID = 2310
    private val VIBRATION_PATTERN = longArrayOf(0, 500, 250, 500)
    private const val REQUEST_FULLSCREEN_XOR = 0x1F1F1F1F
    private const val REQUEST_CONTENT_XOR = 0x2E2E2E2E
    private const val REQUEST_SNOOZE_XOR = 0x3D3D3D3D
    private const val REQUEST_SNOOZE_CHOOSE_XOR = 0x6A6A6A6A
    private const val REQUEST_DISMISS_XOR = 0x4C4C4C4C
    private const val REQUEST_DELETE_XOR = 0x5B5B5B5B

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
        createTaskModeChannels(context)
    }

    private fun createTaskAlarmChannel(context: Context) {
        val sound = alarmSoundUri()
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
            vibrationPattern = VIBRATION_PATTERN
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(alarmChannel)
    }

    /**
     * 每种提醒方式都有“全屏（界面播放声音/振动）”和“退化通知（渠道播放）”
     * 两套独立 channel。channel 创建后声音/振动不可修改，因此不能复用旧 channel。
     */
    private fun createTaskModeChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val notificationSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        ReminderMode.entries.forEach { mode ->
            val label = modeLabel(context, mode)
            val fullScreen = NotificationChannel(
                ReminderPresentationPolicy.fullScreenChannel(mode),
                context.getString(R.string.task_fullscreen_channel_name, label),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.task_fullscreen_channel_description)
                setSound(null, null)
                enableVibration(false)
                // 锁屏内容遵循系统“敏感通知”设置：保持 PRIVATE，
                // 不能用 PUBLIC 强制在锁屏展示任务标题。
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
            manager.createNotificationChannel(fullScreen)

            val fallback = NotificationChannel(
                ReminderPresentationPolicy.fallbackChannel(mode),
                context.getString(R.string.task_fallback_channel_name, label),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.task_fallback_channel_description)
                if (mode.hasSound && notificationSound != null) {
                    setSound(notificationSound, audioAttributes)
                } else {
                    setSound(null, null)
                }
                enableVibration(mode.hasVibration)
                if (mode.hasVibration) vibrationPattern = VIBRATION_PATTERN
                // 与全屏 channel 一致，让系统决定锁屏是否脱敏。
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            }
            manager.createNotificationChannel(fallback)
        }
    }

    private fun modeLabel(context: Context, mode: ReminderMode): String = when (mode) {
        ReminderMode.SILENT -> context.getString(R.string.reminder_mode_silent)
        ReminderMode.SOUND -> context.getString(R.string.reminder_mode_sound)
        ReminderMode.VIBRATE -> context.getString(R.string.reminder_mode_vibrate)
        ReminderMode.BOTH -> context.getString(R.string.reminder_mode_both)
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
     *
     * [sessionToken] 非空时启用 v3 会话：全屏 Intent、左滑/右滑操作按钮和
     * 点按打开任务都走同一条 session 校验链路。返回 false 表示通知没有发出。
     */
    fun showTaskReminder(
        context: Context,
        task: Task,
        openTaskId: String? = task.id,
        isAlarm: Boolean = false,
        sessionToken: String? = null,
        fullScreenAllowed: Boolean = canPresentFullScreen(context),
    ): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return false
        }
        val plan = ReminderPresentationPolicy.resolve(
            task = task,
            fullScreenAllowed = sessionToken != null && fullScreenAllowed,
            legacyAlarm = isAlarm,
        )
        if (isChannelBlocked(context, plan.channelId)) {
            // 用户关掉了对应渠道：不能借用其他高优先级渠道绕过去。
            return false
        }
        val notificationId = sessionToken?.let(ReminderPresentationPolicy::notificationId)
            ?: task.id.hashCode()
        val notificationTag = sessionToken?.let(ReminderPresentationPolicy::notificationTag)
        val targetTaskId = openTaskId?.takeIf { it.isNotBlank() }
        val contentIntent = if (sessionToken != null) {
            fullScreenActivityIntent(
                context = context,
                token = sessionToken,
                openTask = true,
                requestCode = notificationId xor REQUEST_CONTENT_XOR,
            )
        } else {
            PendingIntent.getActivity(
                context,
                notificationId,
                if (targetTaskId != null) {
                    Intent(context, EditTaskActivity::class.java).apply {
                        putExtra(EditTaskActivity.EXTRA_TASK_ID, targetTaskId)
                        addFlags(
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP,
                        )
                    }
                } else {
                    Intent(context, MainActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP,
                        )
                    }
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val builder = NotificationCompat.Builder(context, plan.channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.task_reminder_title))
            .setContentText(task.title)
            .setContentIntent(contentIntent)
            .setAutoCancel(sessionToken == null)
            .setCategory(
                if (plan.fullScreen) {
                    NotificationCompat.CATEGORY_REMINDER
                } else if (plan.legacyAlarm) {
                    NotificationCompat.CATEGORY_ALARM
                } else {
                    NotificationCompat.CATEGORY_REMINDER
                },
            )
            .setPriority(
                if (plan.fullScreen || plan.legacyAlarm) {
                    NotificationCompat.PRIORITY_MAX
                } else {
                    NotificationCompat.PRIORITY_HIGH
                },
            )
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            // 不覆盖系统锁屏隐私策略；设备设置为隐藏敏感内容时由系统脱敏。
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

        if (sessionToken != null && !plan.fullScreen && shouldSilenceFallback(context)) {
            // 退化通知仍要服从用户当前静音/勿扰状态，不能借高优先级渠道绕过。
            builder.setSilent(true)
        }

        if (sessionToken != null) {
            if (plan.fullScreen) {
                builder.setFullScreenIntent(
                    fullScreenActivityIntent(
                        context = context,
                        token = sessionToken,
                        openTask = false,
                        requestCode = notificationId xor REQUEST_FULLSCREEN_XOR,
                    ),
                    true,
                )
            }
            builder.addAction(
                0,
                context.getString(R.string.reminder_snooze_ten_minutes),
                actionPendingIntent(
                    context,
                    sessionToken,
                    TaskReminderActionReceiver.ACTION_SNOOZE_DEFAULT,
                    notificationId xor REQUEST_SNOOZE_XOR,
                ),
            )
            builder.addAction(
                0,
                context.getString(R.string.reminder_snooze_choose),
                fullScreenActivityIntent(
                    context = context,
                    token = sessionToken,
                    openTask = false,
                    requestCode = notificationId xor REQUEST_SNOOZE_CHOOSE_XOR,
                    snoozeOnly = true,
                ),
            )
            builder.addAction(
                0,
                context.getString(R.string.reminder_close),
                actionPendingIntent(
                    context,
                    sessionToken,
                    TaskReminderActionReceiver.ACTION_DISMISS,
                    notificationId xor REQUEST_DISMISS_XOR,
                ),
            )
            builder.setDeleteIntent(
                actionPendingIntent(
                    context,
                    sessionToken,
                    TaskReminderActionReceiver.ACTION_DISMISS,
                    notificationId xor REQUEST_DELETE_XOR,
                ),
            )
        }

        val notification = builder.build()
        val manager = NotificationManagerCompat.from(context)
        return runCatching {
            if (notificationTag != null) {
                manager.notify(notificationTag, notificationId, notification)
            } else {
                manager.notify(notificationId, notification)
            }
            true
        }.getOrDefault(false)
    }

    internal fun isChannelBlocked(context: Context, channelId: String): Boolean {
        val importance = channelImportanceOverride?.invoke(channelId)
            ?: NotificationManagerCompat.from(context)
                .getNotificationChannel(channelId)
                ?.importance
        return importance == NotificationManager.IMPORTANCE_NONE
    }

    internal fun cancelTaskReminder(context: Context, session: ReminderSession) {
        cancelTaskReminder(context, session.token, session.notificationId)
    }

    fun cancelTaskReminder(context: Context, token: String, notificationId: Int) {
        NotificationManagerCompat.from(context).cancel(
            ReminderPresentationPolicy.notificationTag(token),
            notificationId,
        )
        // 兼容旧版本没有 tag 的通知，重复 cancel 是幂等的。
        NotificationManagerCompat.from(context).cancel(notificationId)
    }

    private fun fullScreenActivityIntent(
        context: Context,
        token: String,
        openTask: Boolean,
        requestCode: Int,
        snoozeOnly: Boolean = false,
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        Intent(context, FullScreenReminderActivity::class.java).apply {
            data = Uri.parse(
                "wootodo://fullscreen-reminder/${Uri.encode(token)}" +
                    "?open_task=$openTask&snooze_only=$snoozeOnly",
            )
            putExtra(FullScreenReminderActivity.EXTRA_TOKEN, token)
            putExtra(FullScreenReminderActivity.EXTRA_OPEN_TASK, openTask)
            putExtra(FullScreenReminderActivity.EXTRA_SNOOZE_ONLY, snoozeOnly)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun actionPendingIntent(
        context: Context,
        token: String,
        action: String,
        requestCode: Int,
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(context, TaskReminderActionReceiver::class.java).apply {
            data = Uri.parse(
                "wootodo://task-reminder-action/${Uri.encode(token)}/${Uri.encode(action)}",
            )
            putExtra(TaskReminderActionReceiver.EXTRA_TOKEN, token)
            putExtra(TaskReminderActionReceiver.EXTRA_ACTION, action)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun shouldSilenceFallback(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio != null && audio.ringerMode == AudioManager.RINGER_MODE_SILENT) {
            return true
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return when (manager.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL,
            NotificationManager.INTERRUPTION_FILTER_UNKNOWN,
            -> false

            else -> true
        }
    }

    internal fun canUseFullScreenIntent(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.getSystemService(NotificationManager::class.java)
                ?.canUseFullScreenIntent() == true
        } else {
            true
        }

    internal fun isLockedOrScreenOff(context: Context): Boolean {
        val power = context.getSystemService(PowerManager::class.java)
            ?: return true
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return !power.isInteractive || keyguard?.isKeyguardLocked == true
    }

    /**
     * 锁屏或息屏时全屏 Activity 由系统全屏通知意图可靠拉起；屏幕点亮且已解锁时
     * 需要 [canDrawOverApps] 才能直接启动 Activity，否则退化为普通高优先级通知。
     */
    internal fun canPresentFullScreen(context: Context): Boolean =
        canUseFullScreenIntent(context) && isLockedOrScreenOff(context)

    internal fun fullScreenReminderIntent(context: Context, token: String): Intent =
        Intent(context, FullScreenReminderActivity::class.java).apply {
            data = Uri.parse(
                "wootodo://fullscreen-reminder/${Uri.encode(token)}?open_task=false&snooze_only=false",
            )
            putExtra(FullScreenReminderActivity.EXTRA_TOKEN, token)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }

    private fun alarmSoundUri(): Uri =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: Settings.System.DEFAULT_ALARM_ALERT_URI
}
