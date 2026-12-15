package com.wootodo.ui

import android.app.Activity
import android.media.RingtoneManager
import android.net.Uri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wootodo.R
import com.wootodo.reminder.ReminderSoundPreferences

/** 从系统闹钟铃声中挑选提醒铃声，选择只保存在本机。 */
object ReminderRingtoneDialog {
    fun show(activity: Activity, onChanged: () -> Unit = {}) {
        val defaultUri = ReminderSoundPreferences.defaultAlarmUri()
        val entries = mutableListOf<Pair<String, Uri?>>(
            activity.getString(R.string.reminder_ringtone_default) to null,
        )
        val seen = mutableSetOf<Uri>()
        val manager = RingtoneManager(activity).apply {
            setType(RingtoneManager.TYPE_ALARM)
        }
        val cursor = runCatching { manager.cursor }.getOrNull()
        if (cursor != null) {
            try {
                while (cursor.moveToNext()) {
                    val uri = manager.getRingtoneUri(cursor.position) ?: continue
                    if (uri == defaultUri || !seen.add(uri)) continue
                    val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX)
                    if (!title.isNullOrBlank()) entries += title to uri
                }
            } finally {
                cursor.close()
            }
        }
        val current = if (ReminderSoundPreferences.isDefault(activity)) {
            null
        } else {
            ReminderSoundPreferences.ringtoneUri(activity)
        }
        val checked = entries.indexOfFirst { it.second == current }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(activity, R.style.Theme_WooTodo_TimeDialog)
            .setTitle(R.string.reminder_ringtone_title)
            .setSingleChoiceItems(entries.map { it.first }.toTypedArray(), checked) { dialog, which ->
                ReminderSoundPreferences.save(activity, entries[which].second)
                dialog.dismiss()
                onChanged()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
