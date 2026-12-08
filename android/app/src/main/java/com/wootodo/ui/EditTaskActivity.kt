package com.wootodo.ui

import android.app.DatePickerDialog
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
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
import com.wootodo.domain.TaskStatus
import com.wootodo.reminder.ReminderScheduler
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
    private lateinit var dateRangeSwitch: SwitchCompat
    private lateinit var dateRangeContainer: LinearLayout
    private lateinit var startDateButton: Button
    private lateinit var endDateSwitch: SwitchCompat
    private lateinit var endDateButton: Button
    private lateinit var reminderSwitch: SwitchCompat
    private lateinit var reminderDateButton: Button
    private lateinit var reminderTimeContainer: LinearLayout
    private lateinit var reminderHourLayout: TextInputLayout
    private lateinit var reminderHourInput: TextInputEditText
    private lateinit var reminderMinuteLayout: TextInputLayout
    private lateinit var reminderMinuteInput: TextInputEditText
    private lateinit var reminderTimePickButton: Button
    private lateinit var reminderSummary: TextView
    private lateinit var reminderHint: TextView
    private lateinit var repeatDailySwitch: SwitchCompat
    private lateinit var saveButton: Button
    private lateinit var deleteButton: Button
    private var categories: List<TaskCategory> = TaskCategories.defaults
    private var dateRangeEnabled = false
    private var startDate: LocalDate = TaskDateRules.today()
    private var endDateEnabled = false
    private var endDate: LocalDate = TaskDateRules.today()
    /** 空表示跟随任务开始当天；没有任务日期时界面按今天显示。 */
    private var reminderDate: LocalDate? = null
    private val defaultReminderTime = LocalTime.of(9, 0)
    private var repeatDaily = false
    private var editingTask: Task? = null
    private var isLoading = true
    private var initialSnapshot: String? = null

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
        dateRangeSwitch = findViewById(R.id.date_range_switch)
        dateRangeContainer = findViewById(R.id.date_range_container)
        startDateButton = findViewById(R.id.start_date_button)
        endDateSwitch = findViewById(R.id.end_date_switch)
        endDateButton = findViewById(R.id.end_date_button)
        reminderSwitch = findViewById(R.id.reminder_switch)
        reminderDateButton = findViewById(R.id.reminder_date_button)
        reminderTimeContainer = findViewById(R.id.reminder_time_container)
        reminderHourLayout = findViewById(R.id.reminder_hour_layout)
        reminderHourInput = findViewById(R.id.reminder_hour_input)
        reminderMinuteLayout = findViewById(R.id.reminder_minute_layout)
        reminderMinuteInput = findViewById(R.id.reminder_minute_input)
        reminderTimePickButton = findViewById(R.id.reminder_time_pick_button)
        setReminderTime(defaultReminderTime)
        reminderSummary = findViewById(R.id.reminder_summary)
        reminderHint = findViewById(R.id.reminder_hint)
        repeatDailySwitch = findViewById(R.id.repeat_daily_switch)
        saveButton = findViewById(R.id.save_button)
        deleteButton = findViewById(R.id.delete_button)
        repository = (application as TaskRepositoryProvider).taskRepository

        findViewById<View>(R.id.back_button).setOnClickListener { attemptClose() }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = attemptClose()
            },
        )

        categoryInput.doAfterTextChanged { categoryInputLayout.error = null }
        manageCategoriesButton.setOnClickListener { manageCategories() }
        dateRangeSwitch.setOnCheckedChangeListener { _, enabled ->
            dateRangeEnabled = enabled
            dateRangeContainer.isVisible = enabled
            if (enabled && startDate.isAfter(endDate)) endDate = startDate
            if (!enabled) {
                repeatDaily = false
                repeatDailySwitch.isChecked = false
                endDateEnabled = false
                endDateSwitch.isChecked = false
            }
            updateDateButtons()
            updateReminderControls()
        }
        repeatDailySwitch.setOnCheckedChangeListener { _, checked ->
            repeatDaily = checked && dateRangeEnabled
            updateReminderControls()
        }
        endDateSwitch.setOnCheckedChangeListener { _, checked ->
            endDateEnabled = checked && dateRangeEnabled
            if (endDateEnabled && endDate.isBefore(startDate)) endDate = startDate
            updateDateButtons()
            updateReminderControls()
        }
        startDateButton.setOnClickListener { showDatePicker(isStart = true) }
        endDateButton.setOnClickListener { showDatePicker(isStart = false) }
        reminderDateButton.setOnClickListener { showReminderDateDialog() }
        reminderHourInput.doAfterTextChanged {
            reminderHourLayout.error = null
            if (!isLoading) updateReminderControls()
        }
        reminderMinuteInput.doAfterTextChanged {
            reminderMinuteLayout.error = null
            if (!isLoading) updateReminderControls()
        }
        reminderTimePickButton.setOnClickListener { showReminderTimePicker() }
        reminderSwitch.setOnCheckedChangeListener { _, _ ->
            // reminderDate 为空表示跟随任务当天（无任务日期时显示今天），
            // 不能在开启提醒时把它锁成显式今天，否则之后再选任务日期不会跟随。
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
        startDate = today
        endDate = today
        categoryInput.setText(state?.getString(STATE_CATEGORY_INPUT).orEmpty())
        titleInput.setText(state?.getString(STATE_TITLE).orEmpty())
        dateRangeEnabled = state?.getBoolean(STATE_DATE_RANGE_ENABLED) ?: false
        state?.getString(STATE_START_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?.let { startDate = it }
        endDateEnabled = state?.getBoolean(STATE_END_DATE_ENABLED) ?: false
        state?.getString(STATE_END_DATE)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?.let { endDate = it }
        if (!restoreReminderTimeText(state)) setReminderTime(defaultReminderTime)
        reminderDate = restoredReminderDate(state, fallback = null)
        reminderSwitch.isChecked = state?.getBoolean(STATE_REMINDER_ENABLED) ?: false
        repeatDaily = state?.getBoolean(STATE_REPEAT_DAILY) ?: false
        repeatDailySwitch.isChecked = repeatDaily
        endDateSwitch.isChecked = endDateEnabled
        dateRangeSwitch.isChecked = dateRangeEnabled
        dateRangeContainer.isVisible = dateRangeEnabled
        updateDateButtons()
        updateReminderControls()
    }

    private fun applyTask(task: Task, state: Bundle?) {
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
            ?: TaskDateRules.today()
        endDate = state?.getString(STATE_END_DATE)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: task.endDate
            ?: startDate
        endDateEnabled = state?.getBoolean(STATE_END_DATE_ENABLED)
            ?: (task.startDate != null && task.endDate != null && task.endDate.isAfter(task.startDate))
        dateRangeEnabled = state?.getBoolean(STATE_DATE_RANGE_ENABLED)
            ?: (task.startDate != null)
        if (!restoreReminderTimeText(state)) {
            setReminderTime(task.reminderTime ?: defaultReminderTime)
        }
        reminderDate = restoredReminderDate(state, fallback = task.reminderDate)
        reminderSwitch.isChecked = state?.getBoolean(STATE_REMINDER_ENABLED)
            ?: (task.reminderTime != null)
        repeatDaily = state?.getBoolean(STATE_REPEAT_DAILY)
            ?: (task.recurrence == com.wootodo.domain.TaskRecurrence.DAILY)
        repeatDailySwitch.isChecked = repeatDaily
        endDateSwitch.isChecked = endDateEnabled
        dateRangeSwitch.isChecked = dateRangeEnabled
        dateRangeContainer.isVisible = dateRangeEnabled
        updateDateButtons()
        updateReminderControls()
        deleteButton.isVisible = task.status == TaskStatus.PENDING
    }

    private fun applyEditable(editable: Boolean) {
        settledNotice.isVisible = !editable
        listOf(
            titleInput,
            categoryInput,
            manageCategoriesButton,
            dateRangeSwitch,
            startDateButton,
            endDateSwitch,
            endDateButton,
            reminderSwitch,
            reminderDateButton,
            reminderHourLayout,
            reminderHourInput,
            reminderMinuteLayout,
            reminderMinuteInput,
            reminderTimePickButton,
            repeatDailySwitch,
        ).forEach { it.isEnabled = editable }
        saveButton.isVisible = editable
        deleteButton.isVisible = editable &&
            editingTask != null &&
            editingTask?.status == TaskStatus.PENDING
    }

    private fun updateDateButtons() {
        startDateButton.text = getString(
            R.string.date_button_format,
            getString(R.string.start_date_label),
            startDate.format(dateFormatter),
        )
        endDateButton.isVisible = endDateEnabled
        endDateButton.text = getString(
            R.string.date_button_format,
            getString(R.string.end_date_label),
            endDate.format(dateFormatter),
        )
    }

    private fun setReminderTime(value: LocalTime) {
        reminderHourInput.setText(value.hour.toString().padStart(2, '0'))
        reminderMinuteInput.setText(value.minute.toString().padStart(2, '0'))
    }

    private fun parsedReminderTime(): LocalTime? {
        val hour = reminderHourInput.text?.toString().orEmpty().trim().toIntOrNull()
            ?: return null
        val minute = reminderMinuteInput.text?.toString().orEmpty().trim().toIntOrNull()
            ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }

    /** 保存时校验输入框原文，非法值只提示，不回写或四舍五入。 */
    private fun validateReminderTimeInput(): LocalTime? {
        val hourText = reminderHourInput.text?.toString().orEmpty().trim()
        val minuteText = reminderMinuteInput.text?.toString().orEmpty().trim()
        val hour = hourText.toIntOrNull()
        val minute = minuteText.toIntOrNull()
        val hourError = when {
            hourText.isEmpty() -> getString(R.string.task_reminder_hour_required)
            hour == null || hour !in 0..23 -> getString(R.string.task_reminder_hour_invalid)
            else -> null
        }
        val minuteError = when {
            minuteText.isEmpty() -> getString(R.string.task_reminder_minute_required)
            minute == null || minute !in 0..59 -> getString(R.string.task_reminder_minute_invalid)
            else -> null
        }
        reminderHourLayout.error = hourError
        reminderMinuteLayout.error = minuteError
        if (hourError != null || minuteError != null) {
            if (hourError != null) reminderHourInput.requestFocus() else reminderMinuteInput.requestFocus()
            return null
        }
        return LocalTime.of(hour ?: return null, minute ?: return null)
    }

    private fun reminderTimeRawText(): String {
        val hour = reminderHourInput.text?.toString().orEmpty().ifBlank { "--" }
        val minute = reminderMinuteInput.text?.toString().orEmpty().ifBlank { "--" }
        return "$hour:$minute"
    }

    private fun restoreReminderTimeText(state: Bundle?): Boolean {
        val hour = state?.getString(STATE_REMINDER_HOUR_TEXT)
        val minute = state?.getString(STATE_REMINDER_MINUTE_TEXT)
        if (hour != null && minute != null) {
            // 旋屏恢复用户当前原文，不把“9”改写成“09”。
            reminderHourInput.setText(hour)
            reminderMinuteInput.setText(minute)
            return true
        }
        val legacy = state?.getString(STATE_REMINDER_TIME)
            ?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        if (legacy != null) {
            setReminderTime(legacy)
            return true
        }
        return false
    }

    private fun showReminderTimePicker() {
        val initial = parsedReminderTime() ?: defaultReminderTime
        TimePickerDialog(
            this,
            { _, hour, minute ->
                setReminderTime(LocalTime.of(hour, minute))
                updateReminderControls()
            },
            initial.hour,
            initial.minute,
            true,
        ).show()
    }

    private fun restoredReminderDate(state: Bundle?, fallback: LocalDate?): LocalDate? {
        if (state == null || !state.containsKey(STATE_REMINDER_DATE)) return fallback
        // key 存在但值为 null 表示用户明确选择“跟随任务当天”，不能回退到任务上的显式日期。
        return state.getString(STATE_REMINDER_DATE)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    }

    private fun dailyInstanceEndDate(): LocalDate? =
        ReminderDateRules.dailyInstanceEndDate(
            dateRangeEnabled = dateRangeEnabled,
            repeatDaily = repeatDaily,
            startDate = startDate,
            endDateEnabled = endDateEnabled,
            endDate = endDate,
        )

    private fun updateReminderControls() {
        val enabled = reminderSwitch.isChecked
        listOf(reminderTimeContainer, reminderDateButton, reminderSummary, reminderHint)
            .forEach { it.isVisible = enabled }
        if (!enabled) return

        val today = TaskDateRules.today()
        val taskDate = startDate.takeIf { dateRangeEnabled }
        val view = ReminderDateRules.describe(reminderDate, taskDate, today)
        val dateText = ReminderDateRules.formatDate(view.date, today)
        val relationText = reminderRelationText(view)
        val parsedTime = parsedReminderTime()
        val timeText = parsedTime?.toString() ?: reminderTimeRawText()
        val dailyEndText = dailyInstanceEndDate()
            ?.takeIf { ReminderDateRules.isReminderAfterDailyEnd(reminderDate, it) }
            ?.let { ReminderDateRules.formatDate(it, today) }

        reminderDateButton.text = getString(
            R.string.task_reminder_date_button_format,
            dateText,
            relationText,
        )
        reminderDateButton.contentDescription = getString(
            R.string.task_reminder_date_accessibility,
            dateText,
            relationText,
        )
        val finished = editingTask != null && editingTask?.status != TaskStatus.PENDING
        reminderSummary.text = when {
            finished -> getString(R.string.task_reminder_summary_history, dateText, timeText)
            view.date.isBefore(today) ->
                getString(R.string.task_reminder_summary_past, dateText, timeText)
            parsedTime == null ->
                getString(R.string.task_reminder_summary_time_incomplete, dateText)
            else -> getString(R.string.task_reminder_summary_format, dateText, timeText)
        }
        reminderHint.text = when {
            finished -> getString(R.string.task_reminder_history_hint)
            dailyEndText != null -> getString(
                R.string.task_reminder_after_daily_end_hint,
                dailyEndText,
            )
            taskDate == null -> getString(R.string.task_reminder_no_date_hint)
            repeatDaily -> getString(R.string.task_reminder_repeat_hint)
            else -> getString(R.string.task_reminder_hint)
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

    private fun showReminderDateDialog() {
        val today = TaskDateRules.today()
        val taskDate = startDate.takeIf { dateRangeEnabled }
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        fun add(label: String, action: () -> Unit) {
            labels += label
            actions += action
        }

        if (taskDate == null) {
            add(
                getString(
                    R.string.task_reminder_date_today,
                    ReminderDateRules.formatDate(today, today),
                ),
            ) { setReminderDate(today) }
        } else {
            add(
                getString(
                    R.string.task_reminder_date_task_day,
                    ReminderDateRules.formatDate(taskDate, today),
                ),
            ) { setReminderDate(null) }
            val oneDayBefore = ReminderDateRules.oneDayBefore(taskDate, today)
            if (oneDayBefore != null) {
                add(
                    getString(
                        R.string.task_reminder_date_one_day_before,
                        ReminderDateRules.formatDate(oneDayBefore, today),
                    ),
                ) { setReminderDate(oneDayBefore) }
                add(getString(R.string.task_reminder_date_days_before)) {
                    showDaysBeforeDialog(taskDate)
                }
            }
        }
        add(getString(R.string.task_reminder_date_custom)) { showReminderCalendar() }

        AlertDialog.Builder(this)
            .setTitle(R.string.task_reminder_date_title)
            .setItems(labels.toTypedArray()) { _, which -> actions[which].invoke() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showDaysBeforeDialog(taskDate: LocalDate) {
        val today = TaskDateRules.today()
        val maxDays = ReminderDateRules.maximumDaysBefore(taskDate, today)
        if (maxDays < 1) return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.task_reminder_days_before_hint)
            setText("1")
            setSelectAllOnFocus(true)
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.task_reminder_days_before_title)
            .setMessage(getString(R.string.task_reminder_days_before_message, maxDays))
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
                setReminderDate(taskDate.minusDays(days.toLong()))
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun showReminderCalendar() {
        val today = TaskDateRules.today()
        val taskDate = startDate.takeIf { dateRangeEnabled }
        val dailyEndDate = dailyInstanceEndDate()
        val current = ReminderDateRules.effectiveDate(reminderDate, taskDate, today)
        val initial = if (current.isBefore(today)) today else current
        val dialog = DatePickerDialog(
            this,
            { _, year, month, day ->
                val picked = LocalDate.of(year, month + 1, day)
                when {
                    picked.isBefore(today) -> Toast.makeText(
                        this,
                        R.string.task_reminder_date_in_past,
                        Toast.LENGTH_SHORT,
                    ).show()
                    dailyEndDate != null &&
                        ReminderDateRules.isReminderAfterDailyEnd(picked, dailyEndDate) -> {
                        // 仍保留用户的选择，让下面的提示和保存拦截明确说明原因。
                        setReminderDate(picked)
                        Toast.makeText(
                            this,
                            getString(
                                R.string.task_reminder_date_after_daily_end,
                                ReminderDateRules.formatDate(dailyEndDate, today),
                            ),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    taskDate != null && picked == taskDate -> setReminderDate(null)
                    else -> setReminderDate(picked)
                }
            },
            initial.year,
            initial.monthValue - 1,
            initial.dayOfMonth,
        )
        dialog.datePicker.minDate =
            today.atStartOfDay(TaskDateRules.zoneId).toInstant().toEpochMilli()
        dialog.show()
    }

    private fun setReminderDate(date: LocalDate?) {
        reminderDate = date
        reminderSwitch.isChecked = true
        updateReminderControls()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun showDatePicker(isStart: Boolean) {
        val current = if (isStart) startDate else endDate
        DatePickerDialog(
            this,
            { _, year, month, day ->
                val picked = LocalDate.of(year, month + 1, day)
                if (isStart) {
                    startDate = picked
                    if (endDate.isBefore(startDate)) endDate = picked
                } else {
                    endDate = if (picked.isBefore(startDate)) startDate else picked
                }
                updateDateButtons()
                updateReminderControls()
            },
            current.year,
            current.monthValue - 1,
            current.dayOfMonth,
        ).show()
    }

    private fun saveTask() {
        if (isLoading) return
        val title = titleInput.text.toString().trim()
        if (title.isBlank()) {
            titleInput.error = getString(R.string.title_required)
            return
        }
        if (dateRangeEnabled && endDateEnabled && startDate.isAfter(endDate)) {
            Toast.makeText(this, R.string.date_range_invalid, Toast.LENGTH_SHORT).show()
            return
        }
        val reminderEnabled = reminderSwitch.isChecked
        val today = TaskDateRules.today()
        val reminderTime = if (reminderEnabled) {
            validateReminderTimeInput() ?: return
        } else {
            null
        }
        if (
            reminderEnabled &&
            ReminderDateRules.isNewPastExplicitDate(
                reminderDate = reminderDate,
                existingReminderDate = editingTask?.reminderDate,
                today = today,
            )
        ) {
            Toast.makeText(this, R.string.task_reminder_date_in_past, Toast.LENGTH_SHORT).show()
            return
        }
        val dailyEndDate = dailyInstanceEndDate()
        if (
            dailyEndDate != null &&
            ReminderDateRules.isNewReminderAfterDailyEnd(
                reminderEnabled = reminderEnabled,
                reminderDate = reminderDate,
                existingReminderDate = editingTask?.reminderDate,
                dailyInstanceEndDate = dailyEndDate,
            )
        ) {
            Toast.makeText(
                this,
                getString(
                    R.string.task_reminder_date_after_daily_end,
                    ReminderDateRules.formatDate(dailyEndDate, today),
                ),
                Toast.LENGTH_LONG,
            ).show()
            return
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
            val taskDate = startDate.takeIf { dateRangeEnabled }
            val draft = TaskDraft(
                title = title,
                categoryId = category.id,
                startDate = taskDate,
                endDate = endDate.takeIf { dateRangeEnabled && endDateEnabled },
                reminderDate = ReminderDateRules.dateForSave(
                    reminderEnabled = reminderEnabled,
                    reminderDate = reminderDate,
                    taskDate = taskDate,
                    today = today,
                ),
                reminderTime = reminderTime,
                recurrence = if (dateRangeEnabled && repeatDaily) {
                    com.wootodo.domain.TaskRecurrence.DAILY
                } else {
                    com.wootodo.domain.TaskRecurrence.ONCE
                },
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
        dateRangeEnabled,
        startDate,
        endDateEnabled,
        endDate,
        reminderSwitch.isChecked,
        reminderDate,
        parsedReminderTime()?.toString() ?: reminderTimeRawText(),
        repeatDaily,
    ).joinToString("|")

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_TITLE, titleInput.text.toString())
        outState.putString(STATE_CATEGORY_INPUT, categoryInput.text.toString())
        outState.putBoolean(STATE_DATE_RANGE_ENABLED, dateRangeEnabled)
        outState.putString(STATE_START_DATE, startDate.toString())
        outState.putBoolean(STATE_END_DATE_ENABLED, endDateEnabled)
        outState.putString(STATE_END_DATE, endDate.toString())
        outState.putBoolean(STATE_REMINDER_ENABLED, reminderSwitch.isChecked)
        outState.putString(STATE_REMINDER_DATE, reminderDate?.toString())
        outState.putString(
            STATE_REMINDER_HOUR_TEXT,
            reminderHourInput.text?.toString().orEmpty(),
        )
        outState.putString(
            STATE_REMINDER_MINUTE_TEXT,
            reminderMinuteInput.text?.toString().orEmpty(),
        )
        outState.putBoolean(STATE_REPEAT_DAILY, repeatDaily)
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val STATE_TITLE = "editor_title"
        const val STATE_CATEGORY_INPUT = "editor_category_input"
        const val STATE_DATE_RANGE_ENABLED = "editor_date_range_enabled"
        const val STATE_START_DATE = "editor_start_date"
        const val STATE_END_DATE_ENABLED = "editor_end_date_enabled"
        const val STATE_END_DATE = "editor_end_date"
        const val STATE_REMINDER_ENABLED = "editor_reminder_enabled"
        const val STATE_REMINDER_DATE = "editor_reminder_date"
        const val STATE_REMINDER_HOUR_TEXT = "editor_reminder_hour_text"
        const val STATE_REMINDER_MINUTE_TEXT = "editor_reminder_minute_text"

        /** 旧版本只保存规范化时间；保留读取以兼容升级中的恢复状态。 */
        const val STATE_REMINDER_TIME = "editor_reminder_time"
        const val STATE_REPEAT_DAILY = "editor_repeat_daily"
        val dateFormatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)
    }
}
