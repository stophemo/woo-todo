package com.wootodo.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * 推迟只是短时的一次性闹钟，不是前台服务。精确闹钟权限缺失时使用
 * setAndAllowWhileIdle 降级；精确闹钟另排一条晚一分钟的普通兜底，权限在
 * 排程后被撤销时系统只取消精确闹钟，兜底仍能唤醒。重启或时区变化后由
 * scheduleAll 重排。
 */
internal object TaskReminderSnoozeScheduler {
    private const val PRIMARY_REQUEST_XOR = 0x2B2B2B2B
    private const val BACKUP_REQUEST_XOR = 0x4C4C4C4C
    private const val ALARM_BACKUP_DELAY_MILLIS = 60_000L
    private const val PREFS_FILE = "task_reminder_snooze"
    private const val KEY_IDS = "snoozed_tokens"

    fun schedule(context: Context, session: ReminderSession) {
        val until = session.snoozeUntilMillis ?: return
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pendingIntent = pendingIntent(appContext, session.token, until)
        if (TaskReminderAlarmPermission.canScheduleExactAlarms(appContext)) {
            manager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                until + ALARM_BACKUP_DELAY_MILLIS,
                pendingIntent(appContext, session.token, until, backup = true),
            )
            try {
                manager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    until,
                    pendingIntent,
                )
                record(appContext, session.token)
                return
            } catch (_: SecurityException) {
                // 权限刚被撤销：取消刚排的精确闹钟，继续走普通闹钟。
            }
        }
        manager.cancel(pendingIntent(appContext, session.token, null, backup = true))
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, until, pendingIntent)
        record(appContext, session.token)
    }

    private fun record(context: Context, token: String) {
        val tokens = preferences(context).getStringSet(KEY_IDS, emptySet()).orEmpty()
            .toMutableSet()
            .apply { add(token) }
        preferences(context).edit().putStringSet(KEY_IDS, tokens).apply()
    }

    fun cancel(context: Context, token: String) {
        val appContext = context.applicationContext
        cancelAlarm(appContext, token)
        val tokens = preferences(appContext).getStringSet(KEY_IDS, emptySet()).orEmpty()
            .toMutableSet()
            .apply { remove(token) }
        preferences(appContext).edit().putStringSet(KEY_IDS, tokens).apply()
    }

    /**
     * 让 AlarmManager 与持久化会话一致：先取消已经不在集合里的 token，
     * 再为每个推迟会话重新 set（重启后系统闹钟会丢失，必须重投）。
     */
    fun reconcile(context: Context, sessions: List<ReminderSession>) {
        val appContext = context.applicationContext
        val desired = sessions.filter { it.isSnoozed && it.snoozeUntilMillis != null }
        val desiredTokens = desired.mapTo(mutableSetOf()) { it.token }
        val stored = preferences(appContext).getStringSet(KEY_IDS, emptySet()).orEmpty()
        (stored - desiredTokens).forEach { cancelAlarm(appContext, it) }
        desired.forEach { schedule(appContext, it) }
        preferences(appContext).edit().putStringSet(KEY_IDS, desiredTokens).apply()
    }

    private fun cancelAlarm(context: Context, token: String) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        manager.cancel(pendingIntent(context, token, null))
        manager.cancel(pendingIntent(context, token, null, backup = true))
    }

    private fun pendingIntent(
        context: Context,
        token: String,
        snoozeUntilMillis: Long?,
        backup: Boolean = false,
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        token.hashCode() xor if (backup) BACKUP_REQUEST_XOR else PRIMARY_REQUEST_XOR,
        Intent(context, TaskReminderSnoozeReceiver::class.java).apply {
            data = Uri.parse(
                "wootodo://task-reminder-snooze/${Uri.encode(token)}" +
                    if (backup) "?backup=1" else "",
            )
            putExtra(TaskReminderSnoozeReceiver.EXTRA_TOKEN, token)
            if (snoozeUntilMillis != null) {
                putExtra(TaskReminderSnoozeReceiver.EXTRA_SNOOZE_UNTIL, snoozeUntilMillis)
            }
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
}
