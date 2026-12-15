package com.wootodo.ui

import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wootodo.R
import java.time.LocalTime
import java.util.Locale

/** 自定义提醒时间输入弹窗：大号「时 : 分」输入框，替代系统圆盘时钟。 */
object ReminderTimePickerDialog {
    fun show(activity: AppCompatActivity, initial: LocalTime, onPicked: (LocalTime) -> Unit) {
        val content = activity.layoutInflater.inflate(R.layout.dialog_reminder_time, null)
        val hourInput = content.findViewById<EditText>(R.id.time_hour_input)
        val minuteInput = content.findViewById<EditText>(R.id.time_minute_input)
        val hint = content.findViewById<TextView>(R.id.time_input_hint)
        hourInput.setText(String.format(Locale.US, "%02d", initial.hour))
        minuteInput.setText(String.format(Locale.US, "%02d", initial.minute))
        val defaultHint = activity.getString(R.string.reminder_time_input_hint)
        val invalidHint = activity.getString(R.string.editor_reminder_time_invalid)
        fun resetHint() {
            hint.text = defaultHint
            hint.setTextColor(ContextCompat.getColor(activity, R.color.muted))
        }
        hourInput.doAfterTextChanged {
            resetHint()
            // 两位小时合法后自动跳到分钟，减少一次点按。
            if (hourInput.text.length == 2 && hourInput.hasFocus()) {
                val hour = hourInput.text.toString().toIntOrNull()
                if (hour != null && hour in 0..23) {
                    hourInput.post {
                        if (hourInput.hasFocus() && hourInput.text.length == 2) {
                            minuteInput.requestFocus()
                            minuteInput.selectAll()
                        }
                    }
                }
            }
        }
        minuteInput.doAfterTextChanged { resetHint() }
        hourInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_NEXT) {
                minuteInput.requestFocus()
                minuteInput.selectAll()
                true
            } else {
                false
            }
        }
        val dialog = MaterialAlertDialogBuilder(activity, R.style.Theme_WooTodo_TimeDialog)
            .setTitle(R.string.reminder_time_picker_title)
            .setView(content)
            .setPositiveButton(R.string.confirm, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        fun confirm() {
            val hour = hourInput.text.toString().toIntOrNull()
            val minute = minuteInput.text.toString().toIntOrNull()
            if (hour == null || hour !in 0..23 || minute == null || minute !in 0..59) {
                hint.text = invalidHint
                hint.setTextColor(ContextCompat.getColor(activity, R.color.orange_text))
                val invalidField = if (hour == null || hour !in 0..23) hourInput else minuteInput
                invalidField.requestFocus()
                invalidField.selectAll()
                return
            }
            dialog.dismiss()
            onPicked(LocalTime.of(hour, minute))
        }
        minuteInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                confirm()
                true
            } else {
                false
            }
        }
        dialog.setOnShowListener {
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { confirm() }
            hourInput.requestFocus()
            hourInput.selectAll()
        }
        dialog.show()
    }
}
