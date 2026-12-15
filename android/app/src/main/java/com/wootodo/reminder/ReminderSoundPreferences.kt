package com.wootodo.reminder

import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.provider.Settings
import com.wootodo.R

/** 全屏提醒使用的闹钟铃声偏好；只保存在本机，不随任务同步。 */
object ReminderSoundPreferences {
    private const val PREFERENCES = "reminder_sound"
    private const val KEY_RINGTONE_URI = "ringtone_uri"

    fun defaultAlarmUri(): Uri =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: Settings.System.DEFAULT_ALARM_ALERT_URI

    fun isDefault(context: Context): Boolean =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString(KEY_RINGTONE_URI, null) == null

    fun ringtoneUri(context: Context): Uri =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getString(KEY_RINGTONE_URI, null)
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?: defaultAlarmUri()

    /** 传 null 或系统默认 URI 时恢复为跟随系统默认闹钟铃声。 */
    fun save(context: Context, uri: Uri?) {
        val editor = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
        if (uri == null || uri == defaultAlarmUri()) {
            editor.remove(KEY_RINGTONE_URI)
        } else {
            editor.putString(KEY_RINGTONE_URI, uri.toString())
        }
        editor.apply()
    }

    fun displayName(context: Context): String {
        if (isDefault(context)) return context.getString(R.string.reminder_ringtone_default)
        val uri = ringtoneUri(context)
        val title = runCatching {
            RingtoneManager.getRingtone(context, uri)?.getTitle(context)
        }.getOrNull()
        return title?.takeIf { it.isNotBlank() }
            ?: context.getString(R.string.reminder_ringtone_default)
    }
}
