package com.wootodo.ui

import android.Manifest
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog as AppCompatAlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import com.wootodo.R
import com.wootodo.data.TaskRepository
import com.wootodo.data.TaskRepositoryProvider
import com.wootodo.domain.SchedulePattern
import com.wootodo.domain.Task
import com.wootodo.domain.TaskCategories
import com.wootodo.domain.TaskCategory
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskDraft
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import com.wootodo.reminder.ReminderScheduler
import com.wootodo.reminder.TaskReminderScheduler
import com.wootodo.widget.TodayWidgetUpdater
import java.time.LocalDate
import java.time.LocalTime
import java.time.MonthDay
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 任务编辑与查看页。
 *
 * v3 日程把“重复”和“提醒”拆开：重复规则只写 repeatRule，提醒方式只写
 * reminderMode。旧任务打开时先映射成新控件；只有用户实际改动日程或提醒时
 * 才升级到 v3，只改标题/标签或查看面板时按原始字段回写。
 */
class EditTaskActivity : AppCompatActivity() {
    private lateinit var repository: TaskRepository
    private lateinit var pageTitle: TextView
    private lateinit var settledNotice: TextView
    private lateinit var titleInput: EditText
    private lateinit var repeatChipGroup: ChipGroup
    private lateinit var repeatOnceChip: Chip
    private lateinit var repeatDailyChip: Chip
    private lateinit var repeatWorkdayChip: Chip
    private lateinit var repeatWeeklyChip: Chip
    private lateinit var repeatCustomChip: Chip
    private lateinit var onceOptions: View
    private lateinit var weeklyOptions: ChipGroup
    private lateinit var customOptions: View
    private lateinit var customIntervalInput: EditText
    private lateinit var customUnitGroup: ChipGroup
    private lateinit var customUnitDay: Chip
    private lateinit var customUnitWeek: Chip
    private lateinit var customUnitMonth: Chip
    private lateinit var customUnitYear: Chip
    private lateinit var customMonthOptions: View
    private lateinit var customMonthDayInput: EditText
    private lateinit var customMonthLastSwitch: SwitchMaterial
    private lateinit var customYearOptions: View
    private lateinit var customYearInput: EditText
    private lateinit var schedulePreview: TextView
    private lateinit var datesToggle: View
    private lateinit var datesSummary: TextView
    private lateinit var datesChevron: TextView
    private lateinit var datesContainer: View
    private lateinit var startDateButton: MaterialButton
    private lateinit var endDateSwitch: SwitchCompat
    private lateinit var endDateButton: MaterialButton
    private lateinit var legacyDateNotice: TextView
    private lateinit var reminderSwitch: SwitchCompat
    private lateinit var reminderContainer: View
    private lateinit var reminderTimeInput: TextView
    private lateinit var reminderTimeButton: MaterialButton
    private lateinit var reminderLeadInput: EditText
    private lateinit var reminderSoundSwitch: SwitchMaterial
    private lateinit var reminderVibrateSwitch: SwitchMaterial
    private lateinit var reminderSummary: TextView
    private lateinit var notificationPermissionNotice: TextView
    private lateinit var fullscreenPermissionNotice: TextView
    private lateinit var categoryChips: ChipGroup
    private lateinit var manageCategoriesButton: MaterialButton
    private lateinit var scheduleToggle: View
    private lateinit var scheduleSummary: TextView
    private lateinit var scheduleChevron: TextView
    private lateinit var scheduleEditor: View
    private lateinit var scheduleCollapseButton: MaterialButton
    private lateinit var tagToggle: View
    private lateinit var tagSummary: TextView
    private lateinit var tagChevron: TextView
    private lateinit var tagContainer: View
    private lateinit var saveButton: MaterialButton
    private lateinit var deleteButton: MaterialButton

    private var categories: List<TaskCategory> = TaskCategories.defaults
    private var selectedCategoryId: String = TaskCategories.INBOX_ID
    private var repeatKind: RepeatKind = RepeatKind.ONCE
    private var anchorDate: LocalDate = TaskDateRules.today()
    private var startDateWasUnset = false
    private var endDateEnabled = false
    private var endDate: LocalDate = TaskDateRules.today()
    private val weekdays = linkedSetOf<Int>()
    private var customUnit: CustomUnit = CustomUnit.DAY
    private var customMonthLast = false
    private var reminderSound = true
    private var reminderVibrate = true
    private var datesExpanded = false
    private var scheduleExpanded = false
    private var tagsExpanded = false

    private var editingTask: Task? = null
    private var isEditable = true
    private var isLoading = true
    private var updatingControls = false
    private var saveInProgress = false
    private var initialSnapshot: String? = null
    private var originalScheduleKey: String? = null
    private var originalReminderKey: String? = null

    private val weekdayChips: List<Pair<Int, Chip>> by lazy {
        listOf(
            1 to findViewById<Chip>(R.id.weekday_mon),
            2 to findViewById<Chip>(R.id.weekday_tue),
            3 to findViewById<Chip>(R.id.weekday_wed),
            4 to findViewById<Chip>(R.id.weekday_thu),
            5 to findViewById<Chip>(R.id.weekday_fri),
            6 to findViewById<Chip>(R.id.weekday_sat),
            7 to findViewById<Chip>(R.id.weekday_sun),
        )
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissionNotices()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit_task)
        applySystemBarInsets(findViewById(R.id.edit_task_root))
        bindViews()
        repository = (application as TaskRepositoryProvider).taskRepository

        findViewById<View>(R.id.back_button).setOnClickListener { attemptClose() }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = attemptClose()
            },
        )

        installListeners()
        lifecycleScope.launch {
            categories = repository.allCategories()
            setupCategoryChips()
            val taskId = intent.getStringExtra(EXTRA_TASK_ID)
            if (taskId == null) {
                resetEditorState()
                applyState(savedInstanceState)
                applyEditable(true)
            } else {
                val task = runCatching { repository.get(taskId) }.getOrNull()
                if (task == null) {
                    finish()
                    return@launch
                }
                editingTask = task
                applyTask(task)
                applyState(savedInstanceState)
                applyEditable(task.status == TaskStatus.PENDING)
            }
            renderCategoryChips()
            isLoading = false
            renderAll()
            initialSnapshot = currentSnapshot()
            originalScheduleKey = currentScheduleKey()
            originalReminderKey = currentReminderKey()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::repository.isInitialized) return
        refreshPermissionNotices()
    }

    private fun bindViews() {
        pageTitle = findViewById(R.id.page_title)
        settledNotice = findViewById(R.id.settled_notice)
        titleInput = findViewById(R.id.title_input)
        titleInput.enableEditableTextActions()
        repeatChipGroup = findViewById(R.id.repeat_chip_group)
        repeatOnceChip = findViewById(R.id.repeat_once_chip)
        repeatDailyChip = findViewById(R.id.repeat_daily_chip)
        repeatWorkdayChip = findViewById(R.id.repeat_workday_chip)
        repeatWeeklyChip = findViewById(R.id.repeat_weekly_chip)
        repeatCustomChip = findViewById(R.id.repeat_custom_chip)
        onceOptions = findViewById(R.id.once_options)
        weeklyOptions = findViewById(R.id.weekly_options)
        customOptions = findViewById(R.id.custom_options)
        customIntervalInput = findViewById(R.id.custom_interval_input)
        customUnitGroup = findViewById(R.id.custom_unit_group)
        customUnitDay = findViewById(R.id.custom_unit_day)
        customUnitWeek = findViewById(R.id.custom_unit_week)
        customUnitMonth = findViewById(R.id.custom_unit_month)
        customUnitYear = findViewById(R.id.custom_unit_year)
        customMonthOptions = findViewById(R.id.custom_month_options)
        customMonthDayInput = findViewById(R.id.custom_month_day_input)
        customMonthLastSwitch = findViewById(R.id.custom_month_last_switch)
        customYearOptions = findViewById(R.id.custom_year_options)
        customYearInput = findViewById(R.id.custom_year_mmdd_input)
        schedulePreview = findViewById(R.id.schedule_preview)
        datesToggle = findViewById(R.id.dates_toggle)
        datesSummary = findViewById(R.id.dates_summary)
        datesChevron = findViewById(R.id.dates_chevron)
        datesContainer = findViewById(R.id.dates_container)
        startDateButton = findViewById(R.id.start_date_button)
        endDateSwitch = findViewById(R.id.end_date_switch)
        endDateButton = findViewById(R.id.end_date_button)
        legacyDateNotice = findViewById(R.id.legacy_date_notice)
        reminderSwitch = findViewById(R.id.reminder_switch)
        reminderContainer = findViewById(R.id.reminder_container)
        reminderTimeInput = findViewById(R.id.reminder_time_input)
        reminderTimeButton = findViewById(R.id.reminder_time_button)
        reminderLeadInput = findViewById(R.id.reminder_lead_input)
        reminderSoundSwitch = findViewById(R.id.reminder_sound_switch)
        reminderVibrateSwitch = findViewById(R.id.reminder_vibrate_switch)
        reminderSummary = findViewById(R.id.reminder_summary)
        notificationPermissionNotice = findViewById(R.id.notification_permission_notice)
        fullscreenPermissionNotice = findViewById(R.id.fullscreen_permission_notice)
        categoryChips = findViewById(R.id.category_chips)
        manageCategoriesButton = findViewById(R.id.manage_categories_button)
        scheduleToggle = findViewById(R.id.schedule_toggle)
        scheduleSummary = findViewById(R.id.schedule_summary)
        scheduleChevron = findViewById(R.id.schedule_chevron)
        scheduleEditor = findViewById(R.id.schedule_editor)
        scheduleCollapseButton = findViewById(R.id.schedule_collapse_button)
        tagToggle = findViewById(R.id.tag_toggle)
        tagSummary = findViewById(R.id.tag_summary)
        tagChevron = findViewById(R.id.tag_chevron)
        tagContainer = findViewById(R.id.tag_container)
        saveButton = findViewById(R.id.save_button)
        deleteButton = findViewById(R.id.delete_button)
    }

    private fun installListeners() {
        repeatChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (updatingControls || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val kind = when (checkedIds.first()) {
                R.id.repeat_daily_chip -> RepeatKind.DAILY
                R.id.repeat_workday_chip -> RepeatKind.WORKDAY
                R.id.repeat_weekly_chip -> RepeatKind.WEEKLY
                R.id.repeat_custom_chip -> RepeatKind.CUSTOM
                else -> RepeatKind.ONCE
            }
            selectRepeatKind(kind)
        }
        findViewById<Chip>(R.id.once_today_chip).setOnClickListener {
            selectRepeatKind(RepeatKind.ONCE)
            setAnchorDate(TaskDateRules.today())
        }
        findViewById<Chip>(R.id.once_tomorrow_chip).setOnClickListener {
            selectRepeatKind(RepeatKind.ONCE)
            setAnchorDate(TaskDateRules.today().plusDays(1))
        }
        findViewById<Chip>(R.id.once_calendar_chip).setOnClickListener {
            selectRepeatKind(RepeatKind.ONCE)
            showDatePicker(isStart = true)
        }
        weekdayChips.forEach { (day, chip) ->
            chip.setOnCheckedChangeListener { _, checked ->
                if (updatingControls) return@setOnCheckedChangeListener
                if (checked) weekdays.add(day) else weekdays.remove(day)
                updateSchedulePreview()
            }
        }
        customUnitGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (updatingControls || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            val unit = when (checkedIds.first()) {
                R.id.custom_unit_week -> CustomUnit.WEEK
                R.id.custom_unit_month -> CustomUnit.MONTH
                R.id.custom_unit_year -> CustomUnit.YEAR
                else -> CustomUnit.DAY
            }
            if (repeatKind != RepeatKind.CUSTOM) {
                repeatKind = RepeatKind.CUSTOM
                checkRepeatChip(RepeatKind.CUSTOM)
            }
            if (unit == CustomUnit.WEEK && weekdays.isEmpty()) {
                weekdays.add(anchorDate.dayOfWeek.value)
            }
            if (unit == CustomUnit.MONTH && customMonthDayInput.text.isNullOrBlank()) {
                customMonthDayInput.setText(anchorDate.dayOfMonth.toString())
            }
            if (unit == CustomUnit.YEAR && customYearInput.text.isNullOrBlank()) {
                customYearInput.setText(formatYearMonthDay(anchorDate))
            }
            customUnit = unit
            renderAll()
        }
        customIntervalInput.doAfterTextChanged {
            if (!updatingControls) updateSchedulePreview()
        }
        customMonthDayInput.doAfterTextChanged {
            if (!updatingControls) updateSchedulePreview()
        }
        customMonthLastSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingControls) return@setOnCheckedChangeListener
            customMonthLast = checked
            customMonthDayInput.isEnabled = isEditable && !checked
            updateSchedulePreview()
        }
        customYearInput.doAfterTextChanged {
            if (!updatingControls) updateSchedulePreview()
        }
        installYearFormatter(customYearInput)

        scheduleToggle.setOnClickListener {
            scheduleExpanded = !scheduleExpanded
            renderSchedulePanel()
            if (!scheduleExpanded) scheduleToggle.requestFocus()
        }
        scheduleCollapseButton.setOnClickListener {
            scheduleExpanded = false
            renderSchedulePanel()
            scheduleToggle.requestFocus()
        }
        tagToggle.setOnClickListener {
            tagsExpanded = !tagsExpanded
            renderTagPanel()
            if (!tagsExpanded) tagToggle.requestFocus()
        }

        datesToggle.setOnClickListener {
            datesExpanded = !datesExpanded
            renderDateControls()
        }
        startDateButton.setOnClickListener { showDatePicker(isStart = true) }
        endDateButton.setOnClickListener { showDatePicker(isStart = false) }
        endDateSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingControls) return@setOnCheckedChangeListener
            endDateEnabled = checked
            if (checked && endDate.isBefore(anchorDate)) endDate = anchorDate
            renderDateControls()
            updateSchedulePreview()
        }

        reminderSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingControls) return@setOnCheckedChangeListener
            if (checked) {
                if (reminderTimeInput.text.isNullOrBlank()) {
                    updatingControls = true
                    reminderTimeInput.setText(DEFAULT_REMINDER_TIME.format(timeFormatter))
                    updatingControls = false
                }
                if (reminderLeadInput.text.isNullOrBlank()) {
                    updatingControls = true
                    reminderLeadInput.setText("0")
                    updatingControls = false
                }
            }
            renderReminderControls()
        }
        reminderTimeButton.setOnClickListener { showReminderTimePicker() }
        findViewById<Chip>(R.id.reminder_time_morning).setOnClickListener {
            setReminderTime(LocalTime.of(9, 0))
        }
        findViewById<Chip>(R.id.reminder_time_noon).setOnClickListener {
            setReminderTime(LocalTime.NOON)
        }
        findViewById<Chip>(R.id.reminder_time_evening).setOnClickListener {
            setReminderTime(LocalTime.of(18, 0))
        }
        reminderLeadInput.doAfterTextChanged {
            if (!updatingControls) updateReminderSummary()
        }
        reminderSoundSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingControls) return@setOnCheckedChangeListener
            reminderSound = checked
            updateReminderSummary()
        }
        reminderVibrateSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingControls) return@setOnCheckedChangeListener
            reminderVibrate = checked
            updateReminderSummary()
        }
        notificationPermissionNotice.setOnClickListener { requestNotificationPermission() }
        fullscreenPermissionNotice.setOnClickListener { openFullscreenSettings() }

        manageCategoriesButton.setOnClickListener { manageCategories() }
        saveButton.setOnClickListener { saveTask() }
        deleteButton.setOnClickListener { confirmDelete() }
        titleInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE && isEditable) {
                saveTask()
                true
            } else {
                false
            }
        }
    }

    private fun resetEditorState() {
        val today = TaskDateRules.today()
        updatingControls = true
        try {
            titleInput.setText("")
            selectedCategoryId = TaskCategories.INBOX_ID
            repeatKind = RepeatKind.ONCE
            anchorDate = today
            startDateWasUnset = false
            endDateEnabled = false
            endDate = today
            endDateSwitch.isChecked = false
            weekdays.clear()
            customUnit = CustomUnit.DAY
            customMonthLast = false
            customIntervalInput.setText("1")
            customMonthDayInput.setText("")
            customMonthLastSwitch.isChecked = false
            customYearInput.setText("")
            reminderSwitch.isChecked = false
            reminderTimeInput.setText(DEFAULT_REMINDER_TIME.format(timeFormatter))
            reminderLeadInput.setText("0")
            reminderSound = true
            reminderVibrate = true
            reminderSoundSwitch.isChecked = true
            reminderVibrateSwitch.isChecked = true
            datesExpanded = false
            scheduleExpanded = false
            tagsExpanded = false
        } finally {
            updatingControls = false
        }
    }

    private fun applyTask(task: Task) {
        val today = TaskDateRules.today()
        val start = task.startDate ?: today
        val advanced = task.scheduleVersion == TaskScheduleRules.ADVANCED_VERSION
        updatingControls = true
        try {
            titleInput.setText(task.title)
            selectedCategoryId = task.categoryId
            anchorDate = start
            startDateWasUnset = task.startDate == null

            // 只有旧版（scheduleVersion=null）的同日每日任务表示“无截止、一直重复”；
            // v2/v3 的同日结束是用户明确选择的单日截止，不能当成无限。
            val legacyInfiniteDaily = task.scheduleVersion == null &&
                task.recurrence == TaskRecurrence.DAILY &&
                task.startDate != null &&
                task.endDate == task.startDate
            endDateEnabled = task.endDate != null && !legacyInfiniteDaily
            endDate = task.endDate ?: start
            endDateSwitch.isChecked = endDateEnabled

            weekdays.clear()
            customMonthLast = false
            customMonthDayInput.setText("")
            customYearInput.setText("")
            if (advanced && task.recurrence == TaskRecurrence.DAILY) {
                applyAdvancedRule(task.repeatRule, start)
            } else if (task.recurrence == TaskRecurrence.DAILY) {
                val every = task.repeatEveryDays.coerceIn(1, 99)
                if (every >= 7) {
                    repeatKind = RepeatKind.WEEKLY
                    weekdays.add(start.dayOfWeek.value)
                    customIntervalInput.setText("1")
                } else if (every == 1) {
                    repeatKind = RepeatKind.DAILY
                    customIntervalInput.setText("1")
                } else {
                    repeatKind = RepeatKind.CUSTOM
                    customUnit = CustomUnit.DAY
                    customIntervalInput.setText(every.toString())
                }
            } else {
                repeatKind = RepeatKind.ONCE
                customIntervalInput.setText("1")
            }

            // v3 允许“有提醒时间但 mode 为空”的旧通知，不能把它当成无提醒丢弃。
            val hasReminder = task.reminderTime != null
            reminderSwitch.isChecked = hasReminder
            if (task.reminderTime != null) {
                reminderTimeInput.setText(task.reminderTime.format(timeFormatter))
            } else {
                reminderTimeInput.setText(DEFAULT_REMINDER_TIME.format(timeFormatter))
            }
            val lead = if (task.reminderDate != null && task.startDate != null) {
                ChronoUnit.DAYS.between(task.reminderDate, task.startDate).toInt()
            } else {
                0
            }
            reminderLeadInput.setText(lead.coerceIn(0, MAX_REMINDER_LEAD_DAYS).toString())
            val mode = when {
                advanced -> task.reminderMode
                // v2 的普通提醒与闹钟提醒都会响铃/振动；没有 mode 时按旧行为两开。
                else -> MODE_BOTH
            }
            reminderSound = mode == MODE_SOUND || mode == MODE_BOTH
            reminderVibrate = mode == MODE_VIBRATE || mode == MODE_BOTH
            reminderSoundSwitch.isChecked = reminderSound
            reminderVibrateSwitch.isChecked = reminderVibrate
            datesExpanded = false
            scheduleExpanded = false
            tagsExpanded = false
        } finally {
            updatingControls = false
        }
    }

    /** 把已存 v3 规则还原到自定义控件，避免编辑后改变原规则。 */
    private fun applyAdvancedRule(raw: String?, start: LocalDate) {
        val value = raw?.trim().orEmpty()
        customIntervalInput.setText("1")
        when {
            value == "CN_WORKDAY" -> repeatKind = RepeatKind.WORKDAY
            value.startsWith("D:") -> {
                val every = value.removePrefix("D:").toIntOrNull() ?: 1
                if (every == 1) {
                    repeatKind = RepeatKind.DAILY
                } else {
                    repeatKind = RepeatKind.CUSTOM
                    customUnit = CustomUnit.DAY
                    customIntervalInput.setText(every.coerceIn(1, 99).toString())
                }
            }
            value.startsWith("W:") -> {
                val parts = value.split(":")
                val every = parts.getOrNull(1)?.toIntOrNull() ?: 1
                val days = parts.getOrNull(2).orEmpty().mapNotNull { it - '0' }
                    .filter { it in 1..7 }
                weekdays.addAll(days)
                if (weekdays.isEmpty()) weekdays.add(start.dayOfWeek.value)
                if (every == 1) {
                    repeatKind = RepeatKind.WEEKLY
                } else {
                    repeatKind = RepeatKind.CUSTOM
                    customUnit = CustomUnit.WEEK
                    customIntervalInput.setText(every.coerceIn(1, 99).toString())
                }
            }
            value.startsWith("M:") -> {
                val parts = value.split(":")
                val every = parts.getOrNull(1)?.toIntOrNull() ?: 1
                val dayPart = parts.getOrNull(2).orEmpty()
                repeatKind = RepeatKind.CUSTOM
                customUnit = CustomUnit.MONTH
                customIntervalInput.setText(every.coerceIn(1, 99).toString())
                customMonthLast = dayPart == "L"
                customMonthLastSwitch.isChecked = customMonthLast
                if (!customMonthLast) {
                    customMonthDayInput.setText(
                        (dayPart.toIntOrNull() ?: start.dayOfMonth).coerceIn(1, 31).toString(),
                    )
                }
            }
            value.startsWith("Y:") -> {
                val parts = value.split(":")
                val every = parts.getOrNull(1)?.toIntOrNull() ?: 1
                repeatKind = RepeatKind.CUSTOM
                customUnit = CustomUnit.YEAR
                customIntervalInput.setText(every.coerceIn(1, 99).toString())
                customYearInput.setText(parts.getOrNull(2) ?: formatYearMonthDay(start))
            }
            else -> {
                repeatKind = RepeatKind.DAILY
            }
        }
    }

    private fun applyState(state: Bundle?) {
        if (state == null) return
        if (!state.containsKey(STATE_TITLE)) return
        updatingControls = true
        try {
            titleInput.setText(state.getString(STATE_TITLE).orEmpty())
            selectedCategoryId = state.getString(STATE_CATEGORY_ID)
                ?.takeIf { id -> categories.any { it.id == id } }
                ?: selectedCategoryId
            repeatKind = runCatching {
                RepeatKind.valueOf(state.getString(STATE_REPEAT_KIND).orEmpty())
            }.getOrDefault(repeatKind)
            anchorDate = parseDate(state.getString(STATE_ANCHOR_DATE)) ?: anchorDate
            startDateWasUnset = state.getBoolean(STATE_START_DATE_WAS_UNSET, startDateWasUnset)
            endDateEnabled = state.getBoolean(STATE_END_DATE_ENABLED, endDateEnabled)
            endDate = parseDate(state.getString(STATE_END_DATE)) ?: endDate
            endDateSwitch.isChecked = endDateEnabled
            weekdays.clear()
            state.getString(STATE_WEEKDAYS).orEmpty()
                .mapNotNull { it - '0' }
                .filter { it in 1..7 }
                .forEach(weekdays::add)
            customUnit = runCatching {
                CustomUnit.valueOf(state.getString(STATE_CUSTOM_UNIT).orEmpty())
            }.getOrDefault(customUnit)
            customIntervalInput.setText(state.getString(STATE_CUSTOM_EVERY) ?: "1")
            customMonthDayInput.setText(state.getString(STATE_CUSTOM_MONTH_DAY).orEmpty())
            customMonthLast = state.getBoolean(STATE_CUSTOM_MONTH_LAST, customMonthLast)
            customMonthLastSwitch.isChecked = customMonthLast
            customYearInput.setText(state.getString(STATE_CUSTOM_YEAR).orEmpty())
            reminderSwitch.isChecked = state.getBoolean(STATE_REMINDER_ENABLED, false)
            reminderTimeInput.setText(
                state.getString(STATE_REMINDER_TIME_TEXT)
                    ?: DEFAULT_REMINDER_TIME.format(timeFormatter),
            )
            reminderLeadInput.setText(state.getString(STATE_REMINDER_LEAD) ?: "0")
            reminderSound = state.getBoolean(STATE_REMINDER_SOUND, true)
            reminderVibrate = state.getBoolean(STATE_REMINDER_VIBRATE, true)
            reminderSoundSwitch.isChecked = reminderSound
            reminderVibrateSwitch.isChecked = reminderVibrate
            datesExpanded = state.getBoolean(STATE_DATES_EXPANDED, false)
            scheduleExpanded = state.getBoolean(STATE_SCHEDULE_EXPANDED, false)
            tagsExpanded = state.getBoolean(STATE_TAGS_EXPANDED, false)
        } finally {
            updatingControls = false
        }
        renderCategoryChips()
    }

    private fun selectRepeatKind(kind: RepeatKind) {
        repeatKind = kind
        if ((kind == RepeatKind.WEEKLY ||
                (kind == RepeatKind.CUSTOM && customUnit == CustomUnit.WEEK)) &&
            weekdays.isEmpty()
        ) {
            weekdays.add(anchorDate.dayOfWeek.value)
        }
        renderAll()
    }

    private fun setAnchorDate(date: LocalDate) {
        anchorDate = date
        startDateWasUnset = false
        if (endDateEnabled && endDate.isBefore(anchorDate)) endDate = anchorDate
        if (endDateEnabled.not()) endDate = if (endDate.isBefore(anchorDate)) anchorDate else endDate
        renderDateControls()
        updateSchedulePreview()
    }

    private fun renderAll() {
        updatingControls = true
        try {
            checkRepeatChip(repeatKind)
            when (repeatKind) {
                RepeatKind.ONCE -> repeatOnceChip.isChecked = true
                RepeatKind.DAILY -> repeatDailyChip.isChecked = true
                RepeatKind.WORKDAY -> repeatWorkdayChip.isChecked = true
                RepeatKind.WEEKLY -> repeatWeeklyChip.isChecked = true
                RepeatKind.CUSTOM -> repeatCustomChip.isChecked = true
            }
            customUnitDay.isChecked = customUnit == CustomUnit.DAY
            customUnitWeek.isChecked = customUnit == CustomUnit.WEEK
            customUnitMonth.isChecked = customUnit == CustomUnit.MONTH
            customUnitYear.isChecked = customUnit == CustomUnit.YEAR
            weekdayChips.forEach { (day, chip) -> chip.isChecked = day in weekdays }
            customMonthLastSwitch.isChecked = customMonthLast
            customMonthDayInput.isEnabled = isEditable && !customMonthLast
        } finally {
            updatingControls = false
        }
        renderVisibility()
        renderDateControls()
        renderReminderControls()
        renderSchedulePanel()
        renderTagPanel()
        updateSchedulePreview()
    }

    private fun checkRepeatChip(kind: RepeatKind) {
        val chip = when (kind) {
            RepeatKind.ONCE -> repeatOnceChip
            RepeatKind.DAILY -> repeatDailyChip
            RepeatKind.WORKDAY -> repeatWorkdayChip
            RepeatKind.WEEKLY -> repeatWeeklyChip
            RepeatKind.CUSTOM -> repeatCustomChip
        }
        if (!chip.isChecked) chip.isChecked = true
    }

    private fun renderVisibility() {
        onceOptions.isVisible = repeatKind == RepeatKind.ONCE
        weeklyOptions.isVisible = repeatKind == RepeatKind.WEEKLY ||
            (repeatKind == RepeatKind.CUSTOM && customUnit == CustomUnit.WEEK)
        customOptions.isVisible = repeatKind == RepeatKind.CUSTOM
        customMonthOptions.isVisible = repeatKind == RepeatKind.CUSTOM &&
            customUnit == CustomUnit.MONTH
        customYearOptions.isVisible = repeatKind == RepeatKind.CUSTOM &&
            customUnit == CustomUnit.YEAR
        customMonthDayInput.isEnabled = isEditable && !customMonthLast
    }

    private fun renderDateControls() {
        datesContainer.isVisible = datesExpanded
        datesChevron.text = if (datesExpanded) "⌃" else "⌄"
        datesToggle.contentDescription = getString(
            if (datesExpanded) R.string.editor_collapse else R.string.editor_expand,
        )
        startDateButton.text = getString(R.string.editor_start_date, formatDate(anchorDate))
        startDateButton.isEnabled = isEditable
        endDateSwitch.isEnabled = isEditable
        endDateButton.isVisible = endDateEnabled
        endDateButton.text = if (endDate == anchorDate) {
            getString(R.string.editor_end_date_same_day, formatDate(endDate))
        } else {
            getString(R.string.editor_end_date, formatDate(endDate))
        }
        endDateButton.isEnabled = isEditable
        legacyDateNotice.isVisible = isEditable && startDateWasUnset
        updateDateSummary()
    }

    private fun updateDateSummary() {
        val occurrence = if (repeatKind == RepeatKind.ONCE) {
            anchorDate
        } else {
            buildRule().pattern?.onOrAfter(anchorDate, maxOf(anchorDate, TaskDateRules.today()))
        }
        // 工作日历只覆盖已公布年份；宁可直接说未知，也不要把锚点伪装成首期。
        val first = occurrence?.let(::formatDate)
            ?: if (repeatKind == RepeatKind.WORKDAY) {
                getString(R.string.editor_workday_year_pending)
            } else {
                formatDate(anchorDate)
            }
        datesSummary.text = if (endDateEnabled) {
            getString(R.string.editor_date_range_summary, first, formatDate(endDate))
        } else {
            getString(R.string.editor_date_summary, first, getString(R.string.editor_no_deadline))
        }
    }

    private fun renderSchedulePanel() {
        if (!::scheduleEditor.isInitialized) return
        scheduleEditor.isVisible = scheduleExpanded
        scheduleChevron.text = if (scheduleExpanded) "⌃" else "›"
        updateScheduleSummary()
    }

    private fun updateScheduleSummary() {
        if (!::scheduleSummary.isInitialized) return
        val summary = scheduleSummaryText()
        scheduleSummary.text = summary
        val action = getString(
            if (scheduleExpanded) R.string.editor_collapse_schedule
            else R.string.editor_expand_schedule,
        )
        scheduleToggle.contentDescription = getString(
            R.string.editor_schedule_accessibility,
            summary,
            action,
        )
    }

    private fun scheduleSummaryText(): String {
        val base = when (repeatKind) {
            RepeatKind.ONCE -> if (anchorDate == TaskDateRules.today()) {
                getString(R.string.editor_today)
            } else {
                formatDate(anchorDate)
            }
            RepeatKind.DAILY -> getString(R.string.repeat_daily)
            RepeatKind.WORKDAY -> getString(R.string.editor_workday_summary)
            RepeatKind.WEEKLY -> weeklySummary(1)
            RepeatKind.CUSTOM -> customScheduleSummary()
        }
        return if (endDateEnabled && !(repeatKind == RepeatKind.ONCE && endDate == anchorDate)) {
            getString(R.string.editor_date_range_summary, base, formatDate(endDate))
        } else {
            base
        }
    }

    private fun weeklySummary(every: Int): String {
        val labels = weekdays.sorted().joinToString("") { weekdayShortLabel(it) }
        if (labels.isEmpty()) return getString(R.string.repeat_weekly)
        return if (every == 1) {
            getString(R.string.editor_weekly_summary, labels)
        } else {
            getString(R.string.editor_custom_weeks_summary, every, labels)
        }
    }

    private fun customScheduleSummary(): String {
        val every = customIntervalInput.text.toString().trim().toIntOrNull()
            ?.takeIf { it in 1..99 }
            ?: return getString(R.string.editor_custom)
        return when (customUnit) {
            CustomUnit.DAY -> if (every == 1) {
                getString(R.string.repeat_daily)
            } else {
                getString(R.string.editor_custom_days_summary, every)
            }
            CustomUnit.WEEK -> weeklySummary(every)
            CustomUnit.MONTH -> {
                val day = if (customMonthLast) {
                    getString(R.string.editor_month_last_value)
                } else {
                    val parsed = customMonthDayInput.text.toString().trim().toIntOrNull()
                        ?.takeIf { it in 1..31 }
                        ?: return getString(R.string.editor_custom)
                    getString(R.string.editor_month_day_value, parsed)
                }
                if (every == 1) {
                    getString(R.string.editor_monthly_summary, day)
                } else {
                    getString(R.string.editor_custom_months_summary, every, day)
                }
            }
            CustomUnit.YEAR -> {
                val monthDay = parseMonthDay(customYearInput.text.toString())
                    ?: return getString(R.string.editor_custom)
                val value = formatMonthDay(monthDay)
                if (every == 1) {
                    getString(R.string.editor_yearly_summary, value)
                } else {
                    getString(R.string.editor_custom_years_summary, every, value)
                }
            }
        }
    }

    private fun weekdayShortLabel(day: Int): String = getString(
        when (day) {
            1 -> R.string.editor_weekday_mon
            2 -> R.string.editor_weekday_tue
            3 -> R.string.editor_weekday_wed
            4 -> R.string.editor_weekday_thu
            5 -> R.string.editor_weekday_fri
            6 -> R.string.editor_weekday_sat
            else -> R.string.editor_weekday_sun
        },
    )

    private fun renderTagPanel() {
        if (!::tagContainer.isInitialized) return
        tagContainer.isVisible = tagsExpanded
        tagChevron.text = if (tagsExpanded) "⌃" else "›"
        updateTagSummary()
    }

    private fun updateTagSummary() {
        if (!::tagSummary.isInitialized) return
        val name = categories.firstOrNull { it.id == selectedCategoryId }?.name
            ?: categories.firstOrNull()?.name
            ?: getString(R.string.trash_category_fallback)
        tagSummary.text = name
        val action = getString(
            if (tagsExpanded) R.string.editor_collapse_tags else R.string.editor_expand_tags,
        )
        tagToggle.contentDescription = getString(
            R.string.editor_tags_accessibility,
            name,
            action,
        )
    }

    private fun showReminderTimePicker() {
        val content = layoutInflater.inflate(R.layout.dialog_reminder_time, null)
        val hourInput = content.findViewById<EditText>(R.id.time_hour_input)
        val minuteInput = content.findViewById<EditText>(R.id.time_minute_input)
        val hint = content.findViewById<TextView>(R.id.time_input_hint)
        val current = parseTimeInput(reminderTimeInput.text.toString()) ?: DEFAULT_REMINDER_TIME
        hourInput.setText(String.format(Locale.US, "%02d", current.hour))
        minuteInput.setText(String.format(Locale.US, "%02d", current.minute))
        val defaultHint = getString(R.string.reminder_time_input_hint)
        val invalidHint = getString(R.string.editor_reminder_time_invalid)
        fun resetHint() {
            hint.text = defaultHint
            hint.setTextColor(ContextCompat.getColor(this, R.color.muted))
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
        val dialog = MaterialAlertDialogBuilder(this, R.style.Theme_WooTodo_TimeDialog)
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
                hint.setTextColor(ContextCompat.getColor(this, R.color.orange_text))
                val invalidField = if (hour == null || hour !in 0..23) hourInput else minuteInput
                invalidField.requestFocus()
                invalidField.selectAll()
                return
            }
            dialog.dismiss()
            setReminderTime(LocalTime.of(hour, minute))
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
            dialog.getButton(AppCompatAlertDialog.BUTTON_POSITIVE).setOnClickListener { confirm() }
            hourInput.requestFocus()
            hourInput.selectAll()
        }
        dialog.show()
    }

    private fun setReminderTime(time: LocalTime) {
        if (!isEditable) return
        updatingControls = true
        reminderTimeInput.setText(time.format(timeFormatter))
        updatingControls = false
        updateReminderSummary()
        reminderTimeButton.text = time.format(timeFormatter)
    }

    private fun renderReminderControls() {
        val enabled = reminderSwitch.isChecked
        reminderContainer.isVisible = enabled
        reminderTimeInput.isEnabled = isEditable
        reminderTimeButton.isEnabled = isEditable
        reminderTimeButton.text = parseTimeInput(reminderTimeInput.text.toString())
            ?.format(timeFormatter) ?: getString(R.string.editor_time_hint)
        reminderLeadInput.isEnabled = isEditable
        reminderSoundSwitch.isEnabled = isEditable
        reminderVibrateSwitch.isEnabled = isEditable
        updateReminderSummary()
        refreshPermissionNotices()
    }

    private fun updateReminderSummary() {
        if (isLoading && !::reminderSwitch.isInitialized) return
        val enabled = reminderSwitch.isChecked
        if (!enabled) {
            reminderSummary.isVisible = false
            reminderSummary.text = ""
            return
        }
        val time = parseTimeInput(reminderTimeInput.text.toString()) ?: run {
            reminderSummary.isVisible = true
            reminderSummary.text = getString(R.string.editor_reminder_time_invalid)
            return
        }
        val lead = parseLeadDays() ?: 0
        val date = previewReminderDate(lead)
        if (date == null) {
            reminderSummary.isVisible = false
            return
        }
        reminderSummary.isVisible = true
        reminderSummary.text = getString(
            R.string.editor_reminder_when_mode,
            formatDate(date),
            time.format(timeFormatter),
            reminderModeLabel(),
        )
    }

    private fun previewReminderDate(lead: Int): LocalDate? {
        if (repeatKind == RepeatKind.ONCE) return anchorDate.minusDays(lead.toLong())
        val pattern = buildRule().pattern ?: return null
        val first = pattern.onOrAfter(anchorDate, maxOf(anchorDate, TaskDateRules.today()))
            ?: return null
        return first.minusDays(lead.toLong())
    }

    private fun reminderModeLabel(): String = when {
        reminderSound && reminderVibrate -> getString(R.string.editor_reminder_mode_both)
        reminderSound -> getString(R.string.editor_reminder_mode_sound)
        reminderVibrate -> getString(R.string.editor_reminder_mode_vibrate)
        else -> getString(R.string.editor_reminder_mode_silent)
    }

    private fun updateSchedulePreview() {
        updateScheduleSummary()
        if (repeatKind == RepeatKind.ONCE) {
            schedulePreview.isVisible = false
            updateDateSummary()
            updateReminderSummary()
            return
        }
        schedulePreview.isVisible = true
        val result = buildRule()
        if (result.errorRes != null || result.pattern == null) {
            schedulePreview.text = getString(result.errorRes ?: R.string.editor_custom_interval_invalid)
            updateDateSummary()
            updateReminderSummary()
            return
        }
        val pattern = result.pattern
        val from = maxOf(anchorDate, TaskDateRules.today())
        val dates = mutableListOf<LocalDate>()
        var cursor = from
        while (dates.size < 3) {
            val occurrence = pattern.onOrAfter(anchorDate, cursor) ?: break
            dates.add(occurrence)
            cursor = occurrence.plusDays(1)
        }
        // 工作日历跨到未公布年份时只展示已确定的首期，并明确提示后续未知。
        val workdayPending = repeatKind == RepeatKind.WORKDAY && dates.size < 3 &&
            pattern.onOrAfter(anchorDate, cursor) == null
        schedulePreview.text = when {
            dates.isEmpty() && repeatKind == RepeatKind.WORKDAY ->
                getString(R.string.editor_preview_workday_unavailable)
            dates.isEmpty() -> getString(R.string.editor_preview_empty)
            workdayPending -> getString(
                R.string.editor_preview_workday_partial,
                dates.joinToString(" · ") { formatDate(it) },
            )
            else -> getString(
                R.string.editor_preview,
                dates.joinToString(" · ") { formatDate(it) },
            )
        }
        updateDateSummary()
        updateReminderSummary()
    }

    private fun renderCategoryChips() {
        if (!::categoryChips.isInitialized) return
        updatingControls = true
        try {
            categoryChips.removeAllViews()
            categories = categories.ifEmpty { TaskCategories.defaults }
            if (categories.none { it.id == selectedCategoryId }) {
                selectedCategoryId = categories.first().id
            }
            val chips = categories.map { category ->
                Chip(this).apply {
                    text = category.name
                    isCheckable = true
                    isCheckedIconVisible = true
                    chipMinHeight = dp(34).toFloat()
                    setOnClickListener {
                        selectedCategoryId = category.id
                        tagsExpanded = false
                        renderTagPanel()
                    }
                }
            }
            chips.forEach(categoryChips::addView)
            val index = categories.indexOfFirst { it.id == selectedCategoryId }
            chips.getOrNull(index)?.isChecked = true
            chips.forEach { it.isEnabled = isEditable }
        } finally {
            updatingControls = false
        }
        renderTagPanel()
    }

    private fun setupCategoryChips() {
        renderCategoryChips()
    }

    private fun applyEditable(editable: Boolean) {
        isEditable = editable
        titleInput.isEnabled = editable
        saveButton.isVisible = editable
        deleteButton.isVisible = editable && editingTask?.status == TaskStatus.PENDING
        repeatChipGroup.children().forEach { it.isEnabled = editable }
        onceOptions.children().forEach { it.isEnabled = editable }
        weeklyOptions.children().forEach { it.isEnabled = editable }
        customOptions.children().forEach { it.isEnabled = editable }
        customIntervalInput.isEnabled = editable
        customUnitGroup.children().forEach { it.isEnabled = editable }
        customMonthDayInput.isEnabled = editable && !customMonthLast
        customMonthLastSwitch.isEnabled = editable
        customYearInput.isEnabled = editable
        endDateSwitch.isEnabled = editable
        startDateButton.isEnabled = editable
        endDateButton.isEnabled = editable
        reminderSwitch.isEnabled = editable
        reminderTimeInput.isEnabled = editable
        reminderTimeButton.isEnabled = editable
        findViewById<Chip>(R.id.reminder_time_morning).isEnabled = editable
        findViewById<Chip>(R.id.reminder_time_noon).isEnabled = editable
        findViewById<Chip>(R.id.reminder_time_evening).isEnabled = editable
        reminderLeadInput.isEnabled = editable
        reminderSoundSwitch.isEnabled = editable
        reminderVibrateSwitch.isEnabled = editable
        manageCategoriesButton.isEnabled = editable
        categoryChips.children().forEach { it.isEnabled = editable }
        if (!editable) {
            notificationPermissionNotice.isVisible = false
            fullscreenPermissionNotice.isVisible = false
        }
        pageTitle.text = getString(
            when {
                !editable -> R.string.view_task_title
                editingTask == null -> R.string.add_task
                else -> R.string.edit_task
            },
        )
        settledNotice.isVisible = !editable
    }

    private fun View.children(): List<View> {
        if (this !is android.view.ViewGroup) return emptyList()
        return (0 until childCount).map(::getChildAt)
    }

    private fun buildRule(): RuleBuild {
        return when (repeatKind) {
            RepeatKind.ONCE -> RuleBuild(null, null)
            RepeatKind.DAILY -> ruleFor("D:1")
            RepeatKind.WORKDAY -> ruleFor("CN_WORKDAY")
            RepeatKind.WEEKLY -> {
                if (weekdays.isEmpty()) {
                    RuleBuild(null, null, R.string.editor_weekday_required)
                } else {
                    ruleFor("W:1:${weekdayDigits()}")
                }
            }
            RepeatKind.CUSTOM -> buildCustomRule()
        }
    }

    private fun buildCustomRule(): RuleBuild {
        val every = customIntervalInput.text.toString().trim().toIntOrNull()
        if (every == null || every !in 1..99) {
            return RuleBuild(null, null, R.string.editor_custom_interval_invalid, customIntervalInput)
        }
        return when (customUnit) {
            CustomUnit.DAY -> ruleFor("D:$every")
            CustomUnit.WEEK -> {
                if (weekdays.isEmpty()) {
                    RuleBuild(null, null, R.string.editor_weekday_required)
                } else {
                    ruleFor("W:$every:${weekdayDigits()}")
                }
            }
            CustomUnit.MONTH -> {
                val day = if (customMonthLast) {
                    "L"
                } else {
                    val parsed = customMonthDayInput.text.toString().trim().toIntOrNull()
                    if (parsed == null || parsed !in 1..31) {
                        return RuleBuild(
                            null,
                            null,
                            R.string.editor_month_day_invalid,
                            customMonthDayInput,
                        )
                    }
                    parsed.toString()
                }
                ruleFor("M:$every:$day")
            }
            CustomUnit.YEAR -> {
                val monthDay = parseMonthDay(customYearInput.text.toString())
                    ?: return RuleBuild(
                        null,
                        null,
                        R.string.editor_year_date_invalid,
                        customYearInput,
                    )
                ruleFor("Y:$every:${formatMonthDay(monthDay)}")
            }
        }
    }

    private fun ruleFor(raw: String): RuleBuild {
        val pattern = SchedulePattern.parse(raw)
        return if (pattern == null) {
            RuleBuild(null, null, R.string.editor_custom_interval_invalid)
        } else {
            RuleBuild(raw, pattern)
        }
    }

    private fun weekdayDigits(): String = weekdays.sorted().joinToString("")

    private fun currentScheduleKey(): String {
        val rule = buildRule()
        return listOf(
            repeatKind.name,
            rule.raw ?: "error:${rule.errorRes}",
            anchorDate,
            endDateEnabled,
            endDate,
            startDateWasUnset,
        ).joinToString("|")
    }

    private fun currentReminderKey(): String = listOf(
        reminderSwitch.isChecked,
        reminderTimeInput.text.toString(),
        reminderLeadInput.text.toString(),
        reminderSound,
        reminderVibrate,
    ).joinToString("|")

    private fun currentSnapshot(): String = captureState().copy(
        // 展开/收起只影响查看，不应被当成未保存修改而弹丢弃确认。
        datesExpanded = false,
        scheduleExpanded = false,
        tagsExpanded = false,
    ).toString()

    private fun captureState(): EditorState = EditorState(
        title = if (::titleInput.isInitialized) titleInput.text.toString() else "",
        categoryId = selectedCategoryId,
        repeatKind = repeatKind,
        anchorDate = anchorDate,
        startDateWasUnset = startDateWasUnset,
        endDateEnabled = endDateEnabled,
        endDate = endDate,
        weekdays = weekdays.sorted(),
        customUnit = customUnit,
        customEvery = if (::customIntervalInput.isInitialized) {
            customIntervalInput.text.toString()
        } else {
            "1"
        },
        customMonthDay = if (::customMonthDayInput.isInitialized) {
            customMonthDayInput.text.toString()
        } else {
            ""
        },
        customMonthLast = customMonthLast,
        customYear = if (::customYearInput.isInitialized) customYearInput.text.toString() else "",
        reminderEnabled = ::reminderSwitch.isInitialized && reminderSwitch.isChecked,
        reminderTime = if (::reminderTimeInput.isInitialized) {
            reminderTimeInput.text.toString()
        } else {
            ""
        },
        reminderLead = if (::reminderLeadInput.isInitialized) {
            reminderLeadInput.text.toString()
        } else {
            "0"
        },
        reminderSound = reminderSound,
        reminderVibrate = reminderVibrate,
        datesExpanded = datesExpanded,
        scheduleExpanded = scheduleExpanded,
        tagsExpanded = tagsExpanded,
    )

    private fun saveTask() {
        if (isLoading || !isEditable || saveInProgress) return
        val title = titleInput.text.toString().trim()
        if (title.isBlank()) {
            titleInput.error = getString(R.string.title_required)
            titleInput.requestFocus()
            return
        }
        titleInput.error = null

        val scheduleChanged = currentScheduleKey() != originalScheduleKey
        val reminderChanged = currentReminderKey() != originalReminderKey
        val categoryId = categories.firstOrNull { it.id == selectedCategoryId }?.id
            ?: TaskCategories.INBOX_ID
        val original = editingTask
        // 只改标题、标签或查看面板时，按原始字段回写。旧任务（包括 scheduleVersion=null）
        // 不静默升级到 v3，保留 v2 的整段周期、精确闹钟和旧提醒日期。
        if (original != null && !scheduleChanged && !reminderChanged) {
            submitSave(
                draft = TaskDraft(
                    title = title,
                    categoryId = categoryId,
                    startDate = original.startDate,
                    endDate = original.endDate,
                    reminderDate = original.reminderDate,
                    reminderTime = original.reminderTime,
                    recurrence = original.recurrence,
                    scheduleVersion = original.scheduleVersion,
                    repeatEveryDays = original.repeatEveryDays,
                    alarmEnabled = original.alarmEnabled,
                    repeatRule = original.repeatRule,
                    reminderMode = original.reminderMode,
                ),
                awaitReminderSchedule = false,
            )
            return
        }

        val today = TaskDateRules.today()
        val repeat = repeatKind != RepeatKind.ONCE
        val rule = if (repeat) buildRule() else RuleBuild(null, null)
        if (repeat && (rule.errorRes != null || rule.pattern == null || rule.raw == null)) {
            showRuleError(rule)
            return
        }
        val alignedStart = if (repeat && (editingTask == null || scheduleChanged)) {
            rule.pattern!!.onOrAfter(anchorDate, maxOf(anchorDate, today))
        } else {
            anchorDate
        }
        if (repeat && alignedStart == null) {
            Toast.makeText(this, R.string.editor_workday_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val start = alignedStart ?: anchorDate
        val end = endDate.takeIf { endDateEnabled }
        if (end != null && end.isBefore(start)) {
            Toast.makeText(this, R.string.date_range_invalid, Toast.LENGTH_SHORT).show()
            return
        }

        val reminderEnabled = reminderSwitch.isChecked
        val reminderTime = if (reminderEnabled) {
            parseTimeInput(reminderTimeInput.text.toString())
        } else {
            null
        }
        if (reminderEnabled && reminderTime == null) {
            Toast.makeText(this, R.string.editor_reminder_time_invalid, Toast.LENGTH_SHORT).show()
            return
        }
        val lead = if (reminderEnabled) parseLeadDays() else 0
        if (reminderEnabled && lead == null) {
            reminderLeadInput.error = getString(R.string.editor_reminder_lead_invalid)
            reminderLeadInput.requestFocus()
            return
        }
        val reminderDate = when {
            !reminderEnabled -> null
            lead == null || lead == 0 -> null
            else -> start.minusDays(lead.toLong())
        }
        if (reminderEnabled &&
            repeatKind == RepeatKind.ONCE &&
            reminderDate != null &&
            reminderDate.isBefore(today) &&
            (editingTask == null || scheduleChanged || reminderChanged)
        ) {
            Toast.makeText(this, R.string.editor_reminder_past, Toast.LENGTH_SHORT).show()
            return
        }
        val mode = when {
            reminderSound && reminderVibrate -> MODE_BOTH
            reminderSound -> MODE_SOUND
            reminderVibrate -> MODE_VIBRATE
            else -> MODE_SILENT
        }
        // 旧 v3 的“仅通知”没有 mode；静音/振动都没开时继续保留原语义，
        // 不擅自升级成全屏静音提醒。
        val legacyNotificationOnly = editingTask?.reminderTime != null &&
            editingTask?.reminderMode == null && !reminderSound && !reminderVibrate
        val savedMode = if (reminderEnabled && legacyNotificationOnly) null else mode
        val draft = TaskDraft(
            title = title,
            categoryId = categoryId,
            startDate = start,
            endDate = end,
            reminderDate = reminderDate,
            reminderTime = reminderTime,
            recurrence = if (repeat) TaskRecurrence.DAILY else TaskRecurrence.ONCE,
            scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
            repeatEveryDays = TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS,
            alarmEnabled = false,
            repeatRule = rule.raw.takeIf { repeat },
            reminderMode = if (reminderEnabled) savedMode else null,
        )
        submitSave(draft, awaitReminderSchedule = true)
    }

    private fun submitSave(draft: TaskDraft, awaitReminderSchedule: Boolean) {
        saveInProgress = true
        saveButton.isEnabled = false
        lifecycleScope.launch {
            val saved = runCatching {
                editingTask?.let { repository.update(it.id, draft) } ?: run {
                    repository.create(draft)
                    true
                }
            }.getOrDefault(false)
            if (saved) {
                TodayWidgetUpdater.updateAllAsync(applicationContext)
                ReminderScheduler.schedule(applicationContext)
                if (awaitReminderSchedule) {
                    // 日期/提醒变化后确认重排完成，再收起编辑页；任务已落库，
                    // 排程失败只记录失败，不回滚也不提示保存失败。
                    withContext(Dispatchers.IO) {
                        runCatching { TaskReminderScheduler.scheduleAll(applicationContext) }
                    }
                } else {
                    TaskReminderScheduler.scheduleAllAsync(applicationContext)
                }
                (application as TaskRepositoryProvider).notifyLocalMutation()
                finish()
            } else {
                saveInProgress = false
                saveButton.isEnabled = true
                Toast.makeText(
                    this@EditTaskActivity,
                    R.string.save_failed,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun showRuleError(rule: RuleBuild) {
        Toast.makeText(
            this,
            rule.errorRes ?: R.string.editor_custom_interval_invalid,
            Toast.LENGTH_SHORT,
        ).show()
        rule.errorField?.let {
            it.error = getString(rule.errorRes ?: R.string.editor_custom_interval_invalid)
            it.requestFocus()
        }
    }

    private fun showDatePicker(isStart: Boolean) {
        val current = if (isStart) anchorDate else endDate
        val dialog = DatePickerDialog(
            this,
            { _, year, month, day ->
                val picked = LocalDate.of(year, month + 1, day)
                if (isStart) {
                    setAnchorDate(picked)
                } else {
                    endDate = if (picked.isBefore(anchorDate)) anchorDate else picked
                    renderDateControls()
                    updateSchedulePreview()
                }
            },
            current.year,
            current.monthValue - 1,
            current.dayOfMonth,
        )
        if (!isStart) {
            dialog.datePicker.minDate =
                anchorDate.atStartOfDay(TaskDateRules.zoneId).toInstant().toEpochMilli()
        }
        dialog.show()
    }

    private fun manageCategories() {
        CategoryManagerDialog.show(this, repository) { updated ->
            categories = updated
            if (categories.none { it.id == selectedCategoryId }) {
                selectedCategoryId = categories.firstOrNull()?.id ?: TaskCategories.INBOX_ID
            }
            renderCategoryChips()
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
                TaskReminderScheduler.scheduleAllAsync(applicationContext)
                (application as TaskRepositoryProvider).notifyLocalMutation()
                finish()
            } else {
                deleteButton.isEnabled = true
                Toast.makeText(
                    this@EditTaskActivity,
                    R.string.delete_failed,
                    Toast.LENGTH_SHORT,
                ).show()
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

    private fun refreshPermissionNotices() {
        if (!::repository.isInitialized || isLoading || !isEditable) {
            if (::notificationPermissionNotice.isInitialized) {
                notificationPermissionNotice.isVisible = false
                fullscreenPermissionNotice.isVisible = false
            }
            return
        }
        val reminderOn = reminderSwitch.isChecked
        notificationPermissionNotice.isVisible = reminderOn && !hasNotificationPermission()
        fullscreenPermissionNotice.isVisible = reminderOn &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            !canUseFullScreenIntent()
    }

    private fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun canUseFullScreenIntent(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        val manager = getSystemService(NotificationManager::class.java) ?: return false
        return runCatching { manager.canUseFullScreenIntent() }.getOrDefault(false)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            openNotificationSettings()
            return
        }
        val preferences = getSharedPreferences(PERMISSION_STATE, MODE_PRIVATE)
        val requested = preferences.getBoolean(KEY_NOTIFICATION_REQUESTED, false)
        if (!requested || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            preferences.edit().putBoolean(KEY_NOTIFICATION_REQUESTED, true).apply()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings()
        }
    }

    private fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        runCatching { startActivity(intent) }.onFailure { openAppDetails() }
    }

    private fun openFullscreenSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val intent = Intent(
            Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }.onFailure {
            runCatching { openNotificationSettings() }.onFailure {
                Toast.makeText(
                    this,
                    R.string.editor_permission_settings_failed,
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    private fun openAppDetails() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(
                this,
                R.string.editor_permission_settings_failed,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun installYearFormatter(input: EditText) {
        input.doAfterTextChanged { editable ->
            if (updatingControls) return@doAfterTextChanged
            val raw = editable?.toString().orEmpty()
            if (raw.length == 4 && raw.all(Char::isDigit)) {
                updatingControls = true
                editable?.replace(0, editable.length, "${raw.substring(0, 2)}-${raw.substring(2)}")
                updatingControls = false
            }
        }
    }

    private fun parseTimeInput(raw: String): LocalTime? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val parts = value.split(":")
        val hour: Int
        val minute: Int
        if (parts.size == 2) {
            hour = parts[0].toIntOrNull() ?: return null
            minute = parts[1].toIntOrNull() ?: return null
        } else {
            val digits = value.filter(Char::isDigit)
            when (digits.length) {
                1, 2 -> {
                    hour = digits.toIntOrNull() ?: return null
                    minute = 0
                }
                3 -> {
                    hour = digits.substring(0, 1).toIntOrNull() ?: return null
                    minute = digits.substring(1).toIntOrNull() ?: return null
                }
                4 -> {
                    hour = digits.substring(0, 2).toIntOrNull() ?: return null
                    minute = digits.substring(2).toIntOrNull() ?: return null
                }
                else -> return null
            }
        }
        if (hour !in 0..23 || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }

    private fun parseLeadDays(): Int? = reminderLeadInput.text.toString().trim().toIntOrNull()
        ?.takeIf { it in 0..MAX_REMINDER_LEAD_DAYS }

    private fun parseMonthDay(raw: String): MonthDay? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val parts = value.split("-")
        val month: Int
        val day: Int
        if (parts.size == 2) {
            month = parts[0].toIntOrNull() ?: return null
            day = parts[1].toIntOrNull() ?: return null
        } else {
            val digits = value.filter(Char::isDigit)
            when (digits.length) {
                1, 2 -> return null
                3 -> {
                    month = digits.substring(0, 1).toIntOrNull() ?: return null
                    day = digits.substring(1).toIntOrNull() ?: return null
                }
                4 -> {
                    month = digits.substring(0, 2).toIntOrNull() ?: return null
                    day = digits.substring(2).toIntOrNull() ?: return null
                }
                else -> return null
            }
        }
        return runCatching { MonthDay.of(month, day) }.getOrNull()
    }

    private fun formatMonthDay(value: MonthDay): String =
        "%02d-%02d".format(Locale.ROOT, value.monthValue, value.dayOfMonth)

    private fun formatYearMonthDay(value: LocalDate): String =
        "%02d-%02d".format(Locale.ROOT, value.monthValue, value.dayOfMonth)

    private fun parseDate(raw: String?): LocalDate? =
        raw?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private fun formatDate(date: LocalDate): String = date.format(dateFormatter)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onSaveInstanceState(outState: Bundle) {
        val state = captureState()
        outState.putString(STATE_TITLE, state.title)
        outState.putString(STATE_CATEGORY_ID, state.categoryId)
        outState.putString(STATE_REPEAT_KIND, state.repeatKind.name)
        outState.putString(STATE_ANCHOR_DATE, state.anchorDate.toString())
        outState.putBoolean(STATE_START_DATE_WAS_UNSET, state.startDateWasUnset)
        outState.putBoolean(STATE_END_DATE_ENABLED, state.endDateEnabled)
        outState.putString(STATE_END_DATE, state.endDate.toString())
        outState.putString(STATE_WEEKDAYS, state.weekdays.joinToString(""))
        outState.putString(STATE_CUSTOM_UNIT, state.customUnit.name)
        outState.putString(STATE_CUSTOM_EVERY, state.customEvery)
        outState.putString(STATE_CUSTOM_MONTH_DAY, state.customMonthDay)
        outState.putBoolean(STATE_CUSTOM_MONTH_LAST, state.customMonthLast)
        outState.putString(STATE_CUSTOM_YEAR, state.customYear)
        outState.putBoolean(STATE_REMINDER_ENABLED, state.reminderEnabled)
        outState.putString(STATE_REMINDER_TIME_TEXT, state.reminderTime)
        outState.putString(STATE_REMINDER_LEAD, state.reminderLead)
        outState.putBoolean(STATE_REMINDER_SOUND, state.reminderSound)
        outState.putBoolean(STATE_REMINDER_VIBRATE, state.reminderVibrate)
        outState.putBoolean(STATE_DATES_EXPANDED, state.datesExpanded)
        outState.putBoolean(STATE_SCHEDULE_EXPANDED, state.scheduleExpanded)
        outState.putBoolean(STATE_TAGS_EXPANDED, state.tagsExpanded)
        super.onSaveInstanceState(outState)
    }

    private data class RuleBuild(
        val raw: String?,
        val pattern: SchedulePattern?,
        val errorRes: Int? = null,
        val errorField: EditText? = null,
    )

    private data class EditorState(
        val title: String,
        val categoryId: String,
        val repeatKind: RepeatKind,
        val anchorDate: LocalDate,
        val startDateWasUnset: Boolean,
        val endDateEnabled: Boolean,
        val endDate: LocalDate,
        val weekdays: List<Int>,
        val customUnit: CustomUnit,
        val customEvery: String,
        val customMonthDay: String,
        val customMonthLast: Boolean,
        val customYear: String,
        val reminderEnabled: Boolean,
        val reminderTime: String,
        val reminderLead: String,
        val reminderSound: Boolean,
        val reminderVibrate: Boolean,
        val datesExpanded: Boolean,
        val scheduleExpanded: Boolean,
        val tagsExpanded: Boolean,
    )

    private enum class RepeatKind { ONCE, DAILY, WORKDAY, WEEKLY, CUSTOM }

    private enum class CustomUnit { DAY, WEEK, MONTH, YEAR }

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val STATE_TITLE = "editor_title"
        const val STATE_CATEGORY_ID = "editor_category_id"
        const val STATE_REPEAT_KIND = "editor_repeat_kind"
        const val STATE_ANCHOR_DATE = "editor_anchor_date"
        const val STATE_START_DATE_WAS_UNSET = "editor_start_date_was_unset"
        const val STATE_END_DATE_ENABLED = "editor_end_date_enabled"
        const val STATE_END_DATE = "editor_end_date"
        const val STATE_WEEKDAYS = "editor_weekdays"
        const val STATE_CUSTOM_UNIT = "editor_custom_unit"
        const val STATE_CUSTOM_EVERY = "editor_custom_every"
        const val STATE_CUSTOM_MONTH_DAY = "editor_custom_month_day"
        const val STATE_CUSTOM_MONTH_LAST = "editor_custom_month_last"
        const val STATE_CUSTOM_YEAR = "editor_custom_year"
        const val STATE_REMINDER_ENABLED = "editor_reminder_enabled"
        const val STATE_REMINDER_TIME_TEXT = "editor_reminder_time_text"
        const val STATE_REMINDER_LEAD = "editor_reminder_lead"
        const val STATE_REMINDER_SOUND = "editor_reminder_sound"
        const val STATE_REMINDER_VIBRATE = "editor_reminder_vibrate"
        const val STATE_DATES_EXPANDED = "editor_dates_expanded"
        const val STATE_SCHEDULE_EXPANDED = "editor_schedule_expanded"
        const val STATE_TAGS_EXPANDED = "editor_tags_expanded"

        private const val MODE_SILENT = "silent"
        private const val MODE_SOUND = "sound"
        private const val MODE_VIBRATE = "vibrate"
        private const val MODE_BOTH = "both"
        private const val MAX_REMINDER_LEAD_DAYS = 30
        private const val PERMISSION_STATE = "notification_permission_state"
        private const val KEY_NOTIFICATION_REQUESTED = "notification_permission_requested"
        private val DEFAULT_REMINDER_TIME: LocalTime = LocalTime.of(9, 0)
        private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        val dateFormatter: DateTimeFormatter =
            DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)
    }
}
