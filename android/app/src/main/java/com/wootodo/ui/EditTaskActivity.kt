package com.wootodo.ui

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import com.wootodo.R
import com.wootodo.data.TaskRepository
import com.wootodo.data.TaskRepositoryProvider
import com.wootodo.domain.CategoryInputResult
import com.wootodo.domain.Task
import com.wootodo.domain.TaskCategories
import com.wootodo.domain.TaskCategory
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskDraft
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import com.wootodo.reminder.ReminderScheduler
import com.wootodo.reminder.TaskReminderAlarmPermission
import com.wootodo.widget.TodayWidgetUpdater
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

class EditTaskActivity : AppCompatActivity() {
    private lateinit var repository: TaskRepository
    private lateinit var pageTitle: TextView
    private lateinit var settledNotice: TextView
    private lateinit var titleInput: EditText
    private lateinit var categoryInputLayout: TextInputLayout
    private lateinit var categoryInput: MaterialAutoCompleteTextView
    private lateinit var manageCategoriesButton: Button
    private lateinit var startDateButton: Button
    private lateinit var startDateHint: TextView
    private lateinit var endDateSwitch: SwitchCompat
    private lateinit var endDateButton: Button
    private lateinit var repeatSwitch: SwitchCompat
    private lateinit var repeatOptions: RadioGroup
    private lateinit var repeatDailyButton: RadioButton
    private lateinit var repeatWeeklyButton: RadioButton
    private lateinit var repeatHint: TextView
    private lateinit var reminderSwitch: SwitchCompat
    private lateinit var reminderContainer: View
    private lateinit var reminderTodayChip: Chip
    private lateinit var reminderOneDayChip: Chip
    private lateinit var reminderDaysBeforeChip: Chip
    private lateinit var reminderCustomChip: Chip
    private lateinit var reminderDateSummary: TextView
    private lateinit var reminderTimeButton: Button
    private lateinit var reminderSummary: TextView
    private lateinit var alarmSwitch: SwitchCompat
    private lateinit var alarmHint: TextView
    private lateinit var alarmPermissionNotice: TextView
    private lateinit var reminderHint: TextView
    private lateinit var saveButton: Button
    private lateinit var deleteButton: Button
    private var categories: List<TaskCategory> = TaskCategories.defaults
    private var startDate: LocalDate = TaskDateRules.today()
    private var startDateWasUnset = false
    private var endDateEnabled = false
    private var endDate: LocalDate = TaskDateRules.today()
    /** 显式提醒日期；仅在用户选择后落值，开启提醒时默认任务当天（任务日期已过则今天）。 */
    private var reminderDate: LocalDate? = null
    /** 快捷提前量天数；用于区分重复任务的未来相位与用户手选的过去日期。 */
    private var reminderShortcutDays: Int? = null
    private var reminderTime: LocalTime = DEFAULT_REMINDER_TIME
    private var repeatEnabled = false
    private var repeatWeekly = false
    private var alarmEnabled = false
    private var editingTask: Task? = null
    private var isEditable = true
    private var isLoading = true
    private var updatingControls = false
    private var initialSnapshot: String? = null
    private var lastAlarmPermission: TaskReminderAlarmPermission.Access? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit_task)
        applySystemBarInsets(findViewById(R.id.edit_task_root))
        pageTitle = findViewById(R.id.page_title)
        settledNotice = findViewById(R.id.settled_notice)
        titleInput = findViewById(R.id.title_input)
        titleInput.enableEditableTextActions()
        categoryInputLayout = findViewById(R.id.category_input_layout)
        categoryInput = findViewById(R.id.category_input)
        manageCategoriesButton = findViewById(R.id.manage_categories_button)
        startDateButton = findViewById(R.id.start_date_button)
        startDateHint = findViewById(R.id.start_date_hint)
        endDateSwitch = findViewById(R.id.end_date_switch)
        endDateButton = findViewById(R.id.end_date_button)
        repeatSwitch = findViewById(R.id.repeat_switch)
        repeatOptions = findViewById(R.id.repeat_options)
        repeatDailyButton = findViewById(R.id.repeat_daily_button)
        repeatWeeklyButton = findViewById(R.id.repeat_weekly_button)
        repeatHint = findViewById(R.id.repeat_hint)
        reminderSwitch = findViewById(R.id.reminder_switch)
        reminderContainer = findViewById(R.id.reminder_container)
        reminderTodayChip = findViewById(R.id.reminder_date_today_chip)
        reminderOneDayChip = findViewById(R.id.reminder_date_one_day_chip)
        reminderDaysBeforeChip = findViewById(R.id.reminder_date_days_before_chip)
        reminderCustomChip = findViewById(R.id.reminder_date_custom_chip)
        reminderDateSummary = findViewById(R.id.reminder_date_summary)
        reminderTimeButton = findViewById(R.id.reminder_time_button)
        reminderSummary = findViewById(R.id.reminder_summary)
        alarmSwitch = findViewById(R.id.alarm_switch)
        alarmHint = findViewById(R.id.alarm_hint)
        alarmPermissionNotice = findViewById(R.id.alarm_permission_notice)
        reminderHint = findViewById(R.id.reminder_hint)
        saveButton = findViewById(R.id.save_button)
        deleteButton = findViewById(R.id.delete_button)
        repository = (application as TaskRepositoryProvider).taskRepository
        lastAlarmPermission = TaskReminderAlarmPermission.access(this)
        alarmPermissionNotice.setOnClickListener { openAlarmPermissionSettings() }

        findViewById<View>(R.id.back_button).setOnClickListener { attemptClose() }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = attemptClose()
            },
        )

        categoryInput.doAfterTextChanged { categoryInputLayout.error = null }
        manageCategoriesButton.setOnClickListener { manageCategories() }

        endDateSwitch.setOnCheckedChangeListener { _, checked ->
            if (isLoading) return@setOnCheckedChangeListener
            endDateEnabled = checked
            if (endDateEnabled && endDate.isBefore(startDate)) endDate = startDate
            updateDateButtons()
            updateReminderControls()
        }
        startDateButton.setOnClickListener { showDatePicker(isStart = true) }
        endDateButton.setOnClickListener { showDatePicker(isStart = false) }

        repeatSwitch.setOnCheckedChangeListener { _, checked ->
            if (isLoading) return@setOnCheckedChangeListener
            repeatEnabled = checked
            if (checked && !repeatDailyButton.isChecked && !repeatWeeklyButton.isChecked) {
                repeatDailyButton.isChecked = true
            }
            updateRepeatControls()
        }
        repeatOptions.setOnCheckedChangeListener { _, checkedId ->
            if (isLoading) return@setOnCheckedChangeListener
            when (checkedId) {
                R.id.repeat_weekly_button -> repeatWeekly = true
                R.id.repeat_daily_button -> repeatWeekly = false
            }
        }

        reminderSwitch.setOnCheckedChangeListener { _, checked ->
            if (isLoading) return@setOnCheckedChangeListener
            if (!checked) {
                alarmEnabled = false
                updatingControls = true
                alarmSwitch.isChecked = false
                updatingControls = false
            }
            updateReminderControls()
        }
        reminderTodayChip.setOnClickListener { setReminderDate(startDate, shortcutDays = 0) }
        reminderOneDayChip.setOnClickListener {
            setReminderDate(startDate.minusDays(1), shortcutDays = 1)
        }
        reminderDaysBeforeChip.setOnClickListener { showDaysBeforeDialog() }
        reminderCustomChip.setOnClickListener { showReminderCalendar() }
        reminderTimeButton.setOnClickListener { showReminderTimePicker() }
        alarmSwitch.setOnCheckedChangeListener { _, checked ->
            if (isLoading || updatingControls) return@setOnCheckedChangeListener
            alarmEnabled = checked && reminderSwitch.isChecked
            if (checked && !alarmEnabled) {
                updatingControls = true
                alarmSwitch.isChecked = false
                updatingControls = false
            }
            updateReminderControls()
        }

        saveButton.setOnClickListener { saveTask() }
        deleteButton.setOnClickListener { confirmDelete() }

        lifecycleScope.launch {
            categories = repository.allCategories()
            setupCategoryInput()
            val taskId = intent.getStringExtra(EXTRA_TASK_ID)
            if (taskId == null) {
                applyDraftDefaults(savedInstanceState)
                applyEditable(true)
            } else {
                val task = repository.get(taskId)
                if (task == null) {
                    finish()
                    return@launch
                }
                editingTask = task
                applyTask(task, savedInstanceState)
                applyEditable(task.status == TaskStatus.PENDING)
            }
            isLoading = false
            initialSnapshot = currentSnapshot()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::repository.isInitialized) return
        val access = TaskReminderAlarmPermission.access(this)
        if (access == lastAlarmPermission) return
        lastAlarmPermission = access
        // 权限变化会影响所有闹钟排程，仅在状态变化时重建，避免每次返回都重复请求。
        TaskReminderAlarmPermission.refreshSchedules(this)
        if (!isLoading) updateReminderControls()
    }

    private fun openAlarmPermissionSettings() {
        if (!TaskReminderAlarmPermission.openSettings(this)) {
            Toast.makeText(
                this,
                R.string.task_alarm_permission_open_failed,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun setupCategoryInput() {
        categoryInput.setAdapter(
            ArrayAdapter(
                this,
                android.R.layout.simple_dropdown_item_1line,
                categories.map(TaskCategory::name),
            ),
        )
    }

    private fun applyDraftDefaults(state: Bundle?) {
        val today = TaskDateRules.today()
        startDate = state?.getString(STATE_START_DATE)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: today
        startDateWasUnset = false
        endDate = state?.getString(STATE_END_DATE)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: startDate
        endDateEnabled = state?.getBoolean(STATE_END_DATE_ENABLED) ?: false
        repeatEnabled = state?.getBoolean(STATE_REPEAT_ENABLED) ?: false
        repeatWeekly = state?.getBoolean(STATE_REPEAT_WEEKLY) ?: false
        reminderTime = state?.getString(STATE_REMINDER_TIME)
            ?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
            ?: DEFAULT_REMINDER_TIME
        reminderDate = restoredReminderDate(state, fallback = null)
        reminderShortcutDays = state?.getInt(STATE_REMINDER_SHORTCUT_DAYS, -1)
            ?.takeIf { it >= 0 }
        alarmEnabled = state?.getBoolean(STATE_ALARM_ENABLED) ?: false
        categoryInput.setText(state?.getString(STATE_CATEGORY_INPUT).orEmpty())
        titleInput.setText(state?.getString(STATE_TITLE).orEmpty())

        reminderSwitch.isChecked = state?.getBoolean(STATE_REMINDER_ENABLED) ?: false
        if (!reminderSwitch.isChecked) alarmEnabled = false
        alarmSwitch.isChecked = alarmEnabled
        repeatSwitch.isChecked = repeatEnabled
        repeatDailyButton.isChecked = !repeatWeekly
        repeatWeeklyButton.isChecked = repeatWeekly
        endDateSwitch.isChecked = endDateEnabled
        updateDateButtons()
        updateRepeatControls()
        updateReminderControls()
    }

    /**
     * 旧版每日重复把 endDate 存成与 startDate 相同，表示“无截止、一直重复”；
     * 编辑时必须继续显示为无限，避免一改标题就被归一化成单日截止。
     */
    private fun defaultEndDateEnabled(task: Task): Boolean {
        if (task.endDate == null) return false
        val legacySameDayDaily = task.recurrence == TaskRecurrence.DAILY &&
            !TaskScheduleRules.isNewSchedule(task.scheduleVersion) &&
            task.endDate == task.startDate
        return !legacySameDayDaily
    }

    private fun applyTask(task: Task, state: Bundle?) {
        val today = TaskDateRules.today()
        isEditable = task.status == TaskStatus.PENDING
        pageTitle.setText(
            if (task.status == TaskStatus.PENDING) R.string.edit_task else R.string.view_task_title,
        )
        categoryInput.setText(
            state?.getString(STATE_CATEGORY_INPUT)
                ?: categories.firstOrNull { it.id == task.categoryId }
                    ?.takeIf { it.id != TaskCategories.INBOX_ID }
                    ?.name
                    .orEmpty(),
        )
        titleInput.setText(state?.getString(STATE_TITLE) ?: task.title)
        startDate = state?.getString(STATE_START_DATE)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: task.startDate
            ?: today
        startDateWasUnset = state?.getBoolean(STATE_START_DATE_WAS_UNSET)
            ?: (task.startDate == null)
        endDate = state?.getString(STATE_END_DATE)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: task.endDate
            ?: startDate
        endDateEnabled = state?.getBoolean(STATE_END_DATE_ENABLED)
            ?: defaultEndDateEnabled(task)
        repeatEnabled = state?.getBoolean(STATE_REPEAT_ENABLED)
            ?: (task.recurrence == TaskRecurrence.DAILY)
        repeatWeekly = state?.getBoolean(STATE_REPEAT_WEEKLY)
            ?: (task.repeatEveryDays >= WEEKLY_REPEAT_EVERY_DAYS)
        reminderTime = state?.getString(STATE_REMINDER_TIME)
            ?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
            ?: task.reminderTime
            ?: DEFAULT_REMINDER_TIME
        reminderDate = restoredReminderDate(state, fallback = task.reminderDate)
        reminderShortcutDays = state?.getInt(STATE_REMINDER_SHORTCUT_DAYS, -1)
            ?.takeIf { it >= 0 }
        val reminderOn = state?.getBoolean(STATE_REMINDER_ENABLED)
            ?: (task.reminderTime != null)
        alarmEnabled = state?.getBoolean(STATE_ALARM_ENABLED)
            ?: (reminderOn && task.alarmEnabled)

        reminderSwitch.isChecked = reminderOn
        if (!reminderOn) alarmEnabled = false
        alarmSwitch.isChecked = alarmEnabled
        repeatSwitch.isChecked = repeatEnabled
        repeatDailyButton.isChecked = !repeatWeekly
        repeatWeeklyButton.isChecked = repeatWeekly
        endDateSwitch.isChecked = endDateEnabled
        updateDateButtons()
        updateRepeatControls()
        updateReminderControls()
        deleteButton.isVisible = task.status == TaskStatus.PENDING
    }

    private fun applyEditable(editable: Boolean) {
        isEditable = editable
        settledNotice.isVisible = !editable
        listOf(
            titleInput,
            categoryInput,
            manageCategoriesButton,
            startDateButton,
            endDateSwitch,
            endDateButton,
            repeatSwitch,
            repeatDailyButton,
            repeatWeeklyButton,
            reminderSwitch,
            reminderTodayChip,
            reminderOneDayChip,
            reminderDaysBeforeChip,
            reminderCustomChip,
            reminderTimeButton,
            alarmSwitch,
        ).forEach { it.isEnabled = editable }
        alarmSwitch.isEnabled = editable && reminderSwitch.isChecked
        saveButton.isVisible = editable
        deleteButton.isVisible = editable &&
            editingTask != null &&
            editingTask?.status == TaskStatus.PENDING
        updateDateButtons()
        updateRepeatControls()
        updateReminderControls()
    }

    private fun updateDateButtons() {
        startDateHint.isVisible = startDateWasUnset
        startDateButton.text = if (startDateWasUnset) {
            getString(
                R.string.date_button_format,
                getString(R.string.start_date_label),
                getString(R.string.date_not_set),
            )
        } else {
            getString(R.string.start_date_button_format, formatDate(startDate))
        }
        startDateButton.contentDescription = startDateButton.text
        endDateButton.isVisible = endDateEnabled
        if (endDateEnabled) {
            endDateButton.text = if (endDate == startDate) {
                getString(R.string.end_date_same_day_button_format, formatDate(endDate))
            } else {
                getString(R.string.end_date_button_format, formatDate(endDate))
            }
            endDateButton.contentDescription = endDateButton.text
        }
    }

    private fun updateRepeatControls() {
        repeatOptions.isVisible = repeatEnabled
        repeatHint.isVisible = repeatEnabled
        repeatDailyButton.isEnabled = isEditable
        repeatWeeklyButton.isEnabled = isEditable
    }

    private fun updateReminderControls() {
        if (updatingControls) return
        updatingControls = true
        try {
            val enabled = reminderSwitch.isChecked
            reminderContainer.isVisible = enabled
            if (!enabled) {
                alarmEnabled = false
                alarmSwitch.isChecked = false
                alarmSwitch.isEnabled = false
                alarmPermissionNotice.isVisible = false
                return
            }

            val today = TaskDateRules.today()
            val date = reminderDate ?: defaultReminderDate()
            val view = ReminderDateRules.describe(date, startDate, today)
            val dateText = formatDate(date)
            val relationText = reminderRelationText(view)
            val taskDay = date == startDate
            val oneDayBefore = date == startDate.minusDays(1)
            val daysBefore = view.relation == ReminderDateRelation.BEFORE_TASK && !oneDayBefore
            val maxDaysBefore = ReminderDateRules.maximumDaysBefore(startDate, today, repeatEnabled)
            // 重复任务的首期可能已经过去，但同一提前量仍适用于未来各期。
            val repeatPastOffset = repeatEnabled && !startDate.isAfter(today)
            val alarmAllowed = TaskReminderAlarmPermission.canScheduleExactAlarms(this)
            val alarmDegraded = alarmEnabled && !alarmAllowed

            reminderTodayChip.text = if (taskDay) {
                getString(R.string.task_reminder_date_task_day_chip_format, dateText)
            } else {
                getString(R.string.task_reminder_date_task_day_chip)
            }
            reminderTodayChip.isChecked = taskDay
            reminderTodayChip.isEnabled = isEditable && (startDate >= today || taskDay)

            reminderOneDayChip.text = if (oneDayBefore) {
                getString(R.string.task_reminder_date_one_day_chip_format, dateText)
            } else {
                getString(R.string.task_reminder_date_one_day_chip)
            }
            reminderOneDayChip.isChecked = oneDayBefore
            reminderOneDayChip.isEnabled = isEditable &&
                (startDate.minusDays(1) >= today || oneDayBefore || repeatPastOffset)

            reminderDaysBeforeChip.text = if (daysBefore) {
                getString(
                    R.string.task_reminder_date_days_chip_format,
                    -view.daysFromTask,
                    dateText,
                )
            } else {
                getString(R.string.task_reminder_date_days_chip)
            }
            reminderDaysBeforeChip.isChecked = daysBefore
            reminderDaysBeforeChip.isEnabled = isEditable &&
                (maxDaysBefore >= 1 || daysBefore || repeatPastOffset)

            reminderCustomChip.text = if (!taskDay && !oneDayBefore && !daysBefore) {
                getString(R.string.task_reminder_date_custom_chip_format, dateText)
            } else {
                getString(R.string.task_reminder_date_custom_chip)
            }
            reminderCustomChip.isChecked = !taskDay && !oneDayBefore && !daysBefore
            reminderCustomChip.isEnabled = isEditable

            reminderDateSummary.text = getString(
                R.string.task_reminder_date_button_format,
                dateText,
                relationText,
            )
            reminderTimeButton.text = getString(
                R.string.task_reminder_time_button_format,
                reminderTime.toString(),
            )
            reminderTimeButton.contentDescription = reminderTimeButton.text
            alarmSwitch.isEnabled = isEditable
            alarmSwitch.isChecked = alarmEnabled
            alarmPermissionNotice.isVisible = isEditable && alarmDegraded
            alarmHint.text = if (alarmDegraded) {
                getString(R.string.task_alarm_degraded_hint)
            } else if (alarmEnabled) {
                getString(R.string.task_alarm_permission_hint)
            } else {
                getString(R.string.task_alarm_hint)
            }

            val finished = editingTask != null && editingTask?.status != TaskStatus.PENDING
            reminderSummary.text = when {
                finished -> getString(R.string.task_reminder_summary_history, dateText, reminderTime.toString())
                date.isBefore(today) && repeatEnabled -> getString(
                    R.string.task_reminder_summary_repeat_past,
                    dateText,
                    reminderTime.toString(),
                )
                date.isBefore(today) ->
                    getString(R.string.task_reminder_summary_past, dateText, reminderTime.toString())
                alarmDegraded -> getString(
                    R.string.task_alarm_summary_degraded,
                    dateText,
                    reminderTime.toString(),
                )
                alarmEnabled -> getString(
                    R.string.task_alarm_summary_format,
                    dateText,
                    reminderTime.toString(),
                )
                else -> getString(R.string.task_reminder_summary_format, dateText, reminderTime.toString())
            }
            reminderHint.text = when {
                finished -> getString(R.string.task_reminder_history_hint)
                alarmDegraded -> getString(R.string.task_alarm_degraded_hint)
                alarmEnabled -> getString(R.string.task_alarm_permission_hint)
                repeatEnabled && date.isBefore(today) ->
                    getString(R.string.task_reminder_repeat_hint)
                else -> getString(R.string.task_reminder_hint)
            }
        } finally {
            updatingControls = false
        }
    }

    private fun reminderRelationText(view: ReminderDateView): String = when (view.relation) {
        ReminderDateRelation.TASK_DAY -> getString(R.string.task_reminder_relation_task_day)
        ReminderDateRelation.TODAY -> getString(R.string.task_reminder_relation_today)
        ReminderDateRelation.BEFORE_TASK -> getString(
            R.string.task_reminder_relation_before,
            -view.daysFromTask,
        )
        ReminderDateRelation.AFTER_TASK -> getString(
            R.string.task_reminder_relation_after,
            view.daysFromTask,
        )
        ReminderDateRelation.OTHER -> getString(R.string.task_reminder_relation_custom)
    }

    private fun defaultReminderDate(): LocalDate {
        val today = TaskDateRules.today()
        return if (startDate.isBefore(today)) today else startDate
    }

    private fun setReminderDate(date: LocalDate, shortcutDays: Int? = null) {
        reminderDate = date
        reminderShortcutDays = shortcutDays
        if (!reminderSwitch.isChecked) reminderSwitch.isChecked = true
        updateReminderControls()
    }

    /** 任务日期改变时，明确选过“当天/提前 N 天”的提醒随新日期平移。 */
    private fun followStartDate(newStart: LocalDate) {
        val days = reminderShortcutDays ?: return
        val candidate = newStart.minusDays(days.toLong())
        val keep = days == 0 || candidate >= TaskDateRules.today() || repeatEnabled
        reminderDate = candidate.takeIf { keep }
        reminderShortcutDays = days.takeIf { keep }
    }

    private fun showDaysBeforeDialog() {
        val today = TaskDateRules.today()
        val maxDays = ReminderDateRules.maximumDaysBefore(startDate, today, repeatEnabled)
        if (maxDays < 1) {
            Toast.makeText(this, R.string.task_reminder_no_days_before, Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            id = R.id.reminder_days_before_input
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.task_reminder_days_before_hint)
            setText("1")
            setSelectAllOnFocus(true)
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.task_reminder_days_before_title)
            .setMessage(
                getString(
                    if (repeatEnabled) {
                        R.string.task_reminder_days_before_repeat_message
                    } else {
                        R.string.task_reminder_days_before_message
                    },
                    maxDays,
                ),
            )
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val days = input.text.toString().trim().toIntOrNull()
                if (days == null || days !in 1..maxDays) {
                    input.error = getString(
                        R.string.task_reminder_days_before_invalid,
                        maxDays,
                    )
                    return@setOnClickListener
                }
                setReminderDate(startDate.minusDays(days.toLong()), shortcutDays = days)
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun showReminderCalendar() {
        val today = TaskDateRules.today()
        val current = reminderDate ?: defaultReminderDate()
        val initial = if (current.isBefore(today)) today else current
        val dialog = DatePickerDialog(
            this,
            { _, year, month, day ->
                setReminderDate(LocalDate.of(year, month + 1, day))
            },
            initial.year,
            initial.monthValue - 1,
            initial.dayOfMonth,
        )
        dialog.datePicker.minDate =
            today.atStartOfDay(TaskDateRules.zoneId).toInstant().toEpochMilli()
        dialog.show()
    }

    private fun showReminderTimePicker() {
        // 主题显式指定 timePickerMode=clock，初始即钟面；不再通过隐藏的 setMode 反射切换。
        val dialog = TimePickerDialog(
            this,
            R.style.Theme_WooTodo_TimePickerDialog,
            { _, hour, minute ->
                reminderTime = LocalTime.of(hour, minute)
                updateReminderControls()
            },
            reminderTime.hour,
            reminderTime.minute,
            true,
        )
        dialog.show()
    }

    private fun showDatePicker(isStart: Boolean) {
        val current = if (isStart) startDate else endDate
        val dialog = DatePickerDialog(
            this,
            { _, year, month, day ->
                val picked = LocalDate.of(year, month + 1, day)
                if (isStart) {
                    followStartDate(picked)
                    startDate = picked
                    startDateWasUnset = false
                    if (endDate.isBefore(startDate)) endDate = startDate
                } else {
                    endDate = if (picked.isBefore(startDate)) startDate else picked
                }
                updateDateButtons()
                updateReminderControls()
            },
            current.year,
            current.monthValue - 1,
            current.dayOfMonth,
        )
        if (!isStart) {
            dialog.datePicker.minDate =
                startDate.atStartOfDay(TaskDateRules.zoneId).toInstant().toEpochMilli()
        }
        dialog.show()
    }

    private fun saveTask() {
        if (isLoading || !isEditable) return
        val title = titleInput.text.toString().trim()
        if (title.isBlank()) {
            titleInput.error = getString(R.string.title_required)
            return
        }
        if (endDateEnabled && startDate.isAfter(endDate)) {
            Toast.makeText(this, R.string.date_range_invalid, Toast.LENGTH_SHORT).show()
            return
        }
        val reminderEnabled = reminderSwitch.isChecked
        val today = TaskDateRules.today()
        val effectiveReminderDate = if (reminderEnabled) {
            reminderDate ?: defaultReminderDate()
        } else {
            null
        }
        if (reminderEnabled && effectiveReminderDate != null) {
            val existingReminderDate = editingTask?.let {
                ReminderDateRules.effectiveDate(it.reminderDate, it.startDate, today)
            }
            val repeatShortcutInPast = ReminderDateRules.isRepeatShortcutInPast(
                repeatEnabled = repeatEnabled,
                shortcutDays = reminderShortcutDays,
                reminderDate = effectiveReminderDate,
                taskDate = startDate,
            )
            if (
                !repeatShortcutInPast &&
                ReminderDateRules.isNewPastExplicitDate(
                    reminderDate = effectiveReminderDate,
                    existingReminderDate = existingReminderDate,
                    today = today,
                )
            ) {
                Toast.makeText(this, R.string.task_reminder_date_in_past, Toast.LENGTH_SHORT).show()
                return
            }
        }

        saveButton.isEnabled = false
        lifecycleScope.launch {
            val category = when (val result = repository.resolveCategoryInput(
                categoryInput.text.toString(),
            )) {
                is CategoryInputResult.Selected -> result.category
                CategoryInputResult.InvalidName -> {
                    showCategoryError(getString(R.string.category_name_invalid))
                    return@launch
                }
                CategoryInputResult.LimitReached -> {
                    showCategoryError(getString(R.string.category_limit_reached))
                    return@launch
                }
                CategoryInputResult.SaveFailed -> {
                    saveButton.isEnabled = true
                    Toast.makeText(
                        this@EditTaskActivity,
                        R.string.save_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@launch
                }
            }
            categories = repository.allCategories()
            setupCategoryInput()
            val draft = TaskDraft(
                title = title,
                categoryId = category.id,
                startDate = startDate,
                endDate = endDate.takeIf { endDateEnabled },
                reminderDate = ReminderDateRules.dateForSave(
                    reminderEnabled = reminderEnabled,
                    reminderDate = effectiveReminderDate,
                    taskDate = startDate,
                    today = today,
                ),
                reminderTime = reminderTime.takeIf { reminderEnabled },
                recurrence = if (repeatEnabled) TaskRecurrence.DAILY else TaskRecurrence.ONCE,
                scheduleVersion = TaskScheduleRules.VERSION,
                repeatEveryDays = when {
                    !repeatEnabled -> TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS
                    repeatWeekly -> WEEKLY_REPEAT_EVERY_DAYS
                    else -> TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS
                },
                alarmEnabled = reminderEnabled && alarmEnabled,
            )
            val saved = runCatching {
                editingTask?.let { repository.update(it.id, draft) } ?: run {
                    repository.create(draft)
                    true
                }
            }.getOrDefault(false)
            if (saved) {
                TodayWidgetUpdater.updateAllAsync(applicationContext)
                ReminderScheduler.schedule(applicationContext)
                (application as TaskRepositoryProvider).notifyLocalMutation()
                finish()
            } else {
                saveButton.isEnabled = true
                Toast.makeText(this@EditTaskActivity, R.string.save_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showCategoryError(message: String) {
        saveButton.isEnabled = true
        categoryInputLayout.error = message
        categoryInput.requestFocus()
    }

    private fun manageCategories() {
        CategoryManagerDialog.show(this, repository) { updated ->
            val typedName = categoryInput.text.toString().trim()
            val previous = categories.firstOrNull {
                it.name.equals(typedName, ignoreCase = true)
            }
            categories = updated
            if (previous != null) {
                categoryInput.setText(
                    updated.firstOrNull { it.id == previous.id }?.name.orEmpty(),
                )
            }
            setupCategoryInput()
            (application as TaskRepositoryProvider).notifyLocalMutation()
            TodayWidgetUpdater.updateAllAsync(applicationContext)
        }
    }

    private fun confirmDelete() {
        val task = editingTask ?: return
        if (task.status != TaskStatus.PENDING) return
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_task_title)
            .setMessage(R.string.delete_task_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> deleteTask(task.id) }
            .show()
    }

    private fun deleteTask(taskId: String) {
        deleteButton.isEnabled = false
        lifecycleScope.launch {
            if (repository.delete(taskId)) {
                TodayWidgetUpdater.updateAllAsync(applicationContext)
                (application as TaskRepositoryProvider).notifyLocalMutation()
                finish()
            } else {
                deleteButton.isEnabled = true
                Toast.makeText(this@EditTaskActivity, R.string.delete_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun attemptClose() {
        if (isLoading || !hasUnsavedChanges()) {
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.editor_discard_title)
            .setMessage(R.string.editor_discard_message)
            .setNegativeButton(R.string.editor_discard_cancel, null)
            .setPositiveButton(R.string.editor_discard_confirm) { _, _ -> finish() }
            .show()
    }

    private fun hasUnsavedChanges(): Boolean {
        val baseline = initialSnapshot ?: return false
        return currentSnapshot() != baseline
    }

    private fun currentSnapshot(): String = listOf(
        titleInput.text.toString(),
        categoryInput.text.toString().trim(),
        startDate,
        startDateWasUnset,
        endDateEnabled,
        endDate,
        repeatEnabled,
        repeatWeekly,
        reminderSwitch.isChecked,
        reminderDate,
        reminderTime,
        alarmEnabled,
    ).joinToString("|")

    private fun restoredReminderDate(state: Bundle?, fallback: LocalDate?): LocalDate? {
        if (state == null || !state.containsKey(STATE_REMINDER_DATE)) return fallback
        // key 存在但值为 null 表示用户明确选择了“跟随任务当天”，不能回退到任务上的显式日期。
        return state.getString(STATE_REMINDER_DATE)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    }

    private fun formatDate(date: LocalDate): String = date.format(dateFormatter)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_TITLE, titleInput.text.toString())
        outState.putString(STATE_CATEGORY_INPUT, categoryInput.text.toString())
        outState.putString(STATE_START_DATE, startDate.toString())
        outState.putBoolean(STATE_START_DATE_WAS_UNSET, startDateWasUnset)
        outState.putBoolean(STATE_END_DATE_ENABLED, endDateEnabled)
        outState.putString(STATE_END_DATE, endDate.toString())
        outState.putBoolean(STATE_REPEAT_ENABLED, repeatEnabled)
        outState.putBoolean(STATE_REPEAT_WEEKLY, repeatWeekly)
        outState.putBoolean(STATE_REMINDER_ENABLED, reminderSwitch.isChecked)
        outState.putString(STATE_REMINDER_DATE, reminderDate?.toString())
        outState.putInt(STATE_REMINDER_SHORTCUT_DAYS, reminderShortcutDays ?: -1)
        outState.putString(STATE_REMINDER_TIME, reminderTime.toString())
        outState.putBoolean(STATE_ALARM_ENABLED, alarmEnabled)
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val STATE_TITLE = "editor_title"
        const val STATE_CATEGORY_INPUT = "editor_category_input"
        const val STATE_START_DATE = "editor_start_date"
        const val STATE_START_DATE_WAS_UNSET = "editor_start_date_was_unset"
        const val STATE_END_DATE_ENABLED = "editor_end_date_enabled"
        const val STATE_END_DATE = "editor_end_date"
        const val STATE_REPEAT_ENABLED = "editor_repeat_enabled"
        const val STATE_REPEAT_WEEKLY = "editor_repeat_weekly"
        const val STATE_REMINDER_ENABLED = "editor_reminder_enabled"
        const val STATE_REMINDER_DATE = "editor_reminder_date"
        const val STATE_REMINDER_SHORTCUT_DAYS = "editor_reminder_shortcut_days"
        const val STATE_REMINDER_TIME = "editor_reminder_time"
        const val STATE_ALARM_ENABLED = "editor_alarm_enabled"
        private const val WEEKLY_REPEAT_EVERY_DAYS = 7
        private val DEFAULT_REMINDER_TIME: LocalTime = LocalTime.of(9, 0)
        val dateFormatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)
    }
}
