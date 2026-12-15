package com.wootodo.reminder

import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import com.wootodo.R

data class ReminderRingtone(
    val uri: Uri,
    val title: String,
    val isDefault: Boolean,
)

/** 全屏提醒使用的闹钟铃声偏好；只保存在本机，不随任务同步。 */
object ReminderSoundPreferences {
    private const val PREFERENCES = "reminder_sound"
    private const val KEY_RINGTONE_URI = "ringtone_uri"
    private const val KEY_RINGTONE_TITLE = "ringtone_title"

    fun defaultAlarmUri(): Uri =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: Settings.System.DEFAULT_ALARM_ALERT_URI

    fun current(context: Context): ReminderRingtone {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val stored = preferences.getString(KEY_RINGTONE_URI, null)
        if (stored.isNullOrBlank()) {
            return ReminderRingtone(
                uri = defaultAlarmUri(),
                title = context.getString(R.string.reminder_ringtone_default),
                isDefault = true,
            )
        }
        val uri = runCatching { Uri.parse(stored) }.getOrNull()
        if (uri == null || uri == defaultAlarmUri()) {
            return ReminderRingtone(
                uri = defaultAlarmUri(),
                title = context.getString(R.string.reminder_ringtone_default),
                isDefault = true,
            )
        }
        val title = preferences.getString(KEY_RINGTONE_TITLE, null)?.takeIf { it.isNotBlank() }
            ?: displayNameForUri(context, uri)
            ?: context.getString(R.string.reminder_ringtone_custom)
        return ReminderRingtone(uri = uri, title = title, isDefault = false)
    }

    fun ringtoneUri(context: Context): Uri = current(context).uri

    fun displayName(context: Context): String = current(context).title

    /** 传 null 或系统默认 URI 时恢复为跟随系统默认闹钟铃声。 */
    fun save(context: Context, uri: Uri?, title: String? = null) {
        val editor = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
        if (uri == null || uri == defaultAlarmUri()) {
            editor.remove(KEY_RINGTONE_URI).remove(KEY_RINGTONE_TITLE)
        } else {
            editor.putString(KEY_RINGTONE_URI, uri.toString())
            val resolved = title?.takeIf { it.isNotBlank() }
                ?: displayNameForUri(context, uri)
                ?: context.getString(R.string.reminder_ringtone_custom)
            editor.putString(KEY_RINGTONE_TITLE, resolved)
        }
        editor.apply()
    }

    fun displayNameForUri(context: Context, uri: Uri): String? {
        val documentName = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (documentName != null) return documentName
        val ringtoneTitle = runCatching {
            RingtoneManager.getRingtone(context, uri)?.getTitle(context)
        }.getOrNull()
        if (!ringtoneTitle.isNullOrBlank() && !ringtoneTitle.startsWith("msf:")) {
            return ringtoneTitle
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }
}
