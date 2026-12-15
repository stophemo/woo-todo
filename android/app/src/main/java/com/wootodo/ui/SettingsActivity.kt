package com.wootodo.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.wootodo.BuildConfig
import com.wootodo.R
import com.wootodo.WooTodoApplication
import com.wootodo.display.DayCounterPreferences
import com.wootodo.domain.TaskDateRules
import com.wootodo.reminder.ReminderPreferences
import com.wootodo.reminder.ReminderScheduler
import com.wootodo.reminder.ReminderSettings
import com.wootodo.reminder.ReminderSceneCatalog
import com.wootodo.reminder.ReminderScenePreferences
import com.wootodo.reminder.ReminderSoundPreferences
import com.wootodo.reminder.ReminderWeatherRepository
import com.wootodo.update.AppUpdatePreferences
import com.wootodo.widget.TodayWidgetPreferences
import com.wootodo.widget.TodayWidgetUpdater
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 统一设置页：提醒、任务、同步与关于，替代右上角长菜单。 */
class SettingsActivity : AppCompatActivity() {
    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private lateinit var planningSwitch: SwitchCompat
    private lateinit var planningTimeButton: MaterialButton
    private lateinit var ringtoneSummary: TextView
    private lateinit var styleOptions: LinearLayout
    private lateinit var updateSummary: TextView
    private lateinit var overlayNotice: TextView
    private var planningHour = 23
    private var planningMinute = 10

    private val ringtonePicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) renderRingtoneSummary()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        applySystemBarInsets(findViewById(R.id.settings_root))
        findViewById<View>(R.id.settings_back).setOnClickListener { finish() }
        overlayNotice = findViewById(R.id.settings_overlay_notice)
        overlayNotice.setOnClickListener { openOverlaySettings() }
        setupPlanningReminder()
        setupRingtone()
        setupSceneOptions()
        setupNavigationRows()
        ReminderWeatherRepository.refreshAsync(this)
    }

    override fun onResume() {
        super.onResume()
        renderUpdateSummary()
        renderOverlayNotice()
    }

    private fun renderOverlayNotice() {
        overlayNotice.isVisible = !Settings.canDrawOverlays(this)
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName"),
        )
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, R.string.settings_overlay_open_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun setupPlanningReminder() {
        val settings = ReminderPreferences.load(this)
        planningHour = settings.hour
        planningMinute = settings.minute
        planningSwitch = findViewById(R.id.planning_enabled_switch)
        planningTimeButton = findViewById(R.id.planning_time_button)
        planningSwitch.isChecked = settings.enabled
        renderPlanningTime()
        planningSwitch.setOnCheckedChangeListener { _, checked ->
            setPlanningTimeEnabled(checked)
            savePlanningReminder(checked)
        }
        planningTimeButton.setOnClickListener {
            ReminderTimePickerDialog.show(
                this,
                LocalTime.of(planningHour, planningMinute),
            ) { picked ->
                planningHour = picked.hour
                planningMinute = picked.minute
                renderPlanningTime()
                savePlanningReminder(planningSwitch.isChecked)
            }
        }
    }

    private fun renderPlanningTime() {
        planningTimeButton.text = LocalTime.of(planningHour, planningMinute).format(timeFormatter)
        setPlanningTimeEnabled(planningSwitch.isChecked)
    }

    private fun setPlanningTimeEnabled(enabled: Boolean) {
        planningTimeButton.isEnabled = enabled
        planningTimeButton.alpha = if (enabled) 1f else 0.5f
    }

    private fun savePlanningReminder(enabled: Boolean) {
        ReminderPreferences.save(
            this,
            ReminderSettings(enabled = enabled, hour = planningHour, minute = planningMinute),
        )
        ReminderScheduler.schedule(this)
    }

    private fun setupRingtone() {
        ringtoneSummary = findViewById(R.id.settings_ringtone_summary)
        renderRingtoneSummary()
        findViewById<View>(R.id.settings_ringtone_row).setOnClickListener {
            ringtonePicker.launch(Intent(this, ReminderRingtoneActivity::class.java))
        }
    }

    private fun renderRingtoneSummary() {
        ringtoneSummary.text = ReminderSoundPreferences.displayName(this)
    }

    private fun setupSceneOptions() {
        styleOptions = findViewById(R.id.settings_style_options)
        renderSceneOptions()
    }

    private fun renderSceneOptions() {
        styleOptions.removeAllViews()
        val fixed = ReminderScenePreferences.fixedScene(this)
        addSceneOption(
            title = getString(R.string.reminder_scene_auto),
            description = getString(R.string.reminder_scene_auto_desc),
            swatchColors = intArrayOf(
                ReminderSceneCatalog.DAWN.skyTop,
                ReminderSceneCatalog.SUNSET.glowColor,
                ReminderSceneCatalog.NIGHT.glowColor,
            ),
            selected = fixed == null,
        ) {
            ReminderScenePreferences.save(this, null)
            renderSceneOptions()
        }
        ReminderSceneCatalog.scenes.forEach { scene ->
            addSceneDivider()
            addSceneOption(
                title = getString(scene.titleRes),
                description = getString(scene.descriptionRes),
                swatchColors = intArrayOf(scene.swatchStart, scene.swatchEnd),
                selected = fixed?.key == scene.key,
            ) {
                ReminderScenePreferences.save(this, scene.key)
                renderSceneOptions()
            }
        }
    }

    private fun addSceneDivider() {
        styleOptions.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * density()).toInt(),
            )
            setBackgroundColor(ContextCompat.getColor(this@SettingsActivity, R.color.line))
        })
    }

    private fun addSceneOption(
        title: String,
        description: String,
        swatchColors: IntArray,
        selected: Boolean,
        onClick: () -> Unit,
    ) {
        val density = density()
        val primary = ContextCompat.getColor(this, R.color.primary)
        val line = ContextCompat.getColor(this, R.color.line)
        val titleColor = ContextCompat.getColor(this, R.color.task_text)
        val mutedColor = ContextCompat.getColor(this, R.color.muted)
        val selectable = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, selectable, true)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (64 * density).toInt()
            isClickable = true
            isFocusable = true
            setBackgroundResource(selectable.resourceId)
            setPadding(0, (8 * density).toInt(), 0, (8 * density).toInt())
        }
        val swatch = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (40 * density).toInt(),
                (40 * density).toInt(),
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                swatchColors,
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(
                    ((if (selected) 2f else 1f) * density).toInt(),
                    if (selected) primary else line,
                )
            }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            setPadding((14 * density).toInt(), 0, (8 * density).toInt(), 0)
        }
        texts.addView(TextView(this).apply {
            text = title
            setTextColor(if (selected) primary else titleColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
        })
        texts.addView(TextView(this).apply {
            text = description
            setTextColor(mutedColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, (2 * density).toInt(), 0, 0)
        })
        val check = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                (24 * density).toInt(),
                (24 * density).toInt(),
            )
            setImageResource(R.drawable.ic_notification)
            imageTintList = ColorStateList.valueOf(primary)
            visibility = if (selected) View.VISIBLE else View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(swatch)
        row.addView(texts)
        row.addView(check)
        row.setOnClickListener { onClick() }
        styleOptions.addView(row)
    }

    private fun density(): Float = resources.displayMetrics.density

    private fun setupNavigationRows() {
        updateSummary = findViewById(R.id.settings_update_summary)
        findViewById<View>(R.id.settings_day_counter_row).setOnClickListener {
            showDayCounterSettings()
        }
        findViewById<View>(R.id.settings_categories_row).setOnClickListener {
            manageCategories()
        }
        findViewById<View>(R.id.settings_trash_row).setOnClickListener {
            showTrashDialog()
        }
        findViewById<View>(R.id.settings_cross_device_row).setOnClickListener {
            startActivity(Intent(this, CrossDeviceSettingsActivity::class.java))
        }
        findViewById<View>(R.id.settings_update_row).setOnClickListener {
            requestUpdateCheck()
        }
        renderUpdateSummary()
    }

    private fun renderUpdateSummary() {
        val version = currentVersionLabel()
        val release = AppUpdatePreferences(this).loadAvailableRelease(version)
        updateSummary.text = if (release != null) {
            getString(R.string.update_available_menu, release.versionLabel)
        } else {
            getString(R.string.settings_version_summary, version)
        }
    }

    private fun currentVersionLabel(): String = BuildConfig.VERSION_NAME.let { version ->
        if (version.startsWith("v", ignoreCase = true)) version else "v$version"
    }

    private fun requestUpdateCheck() {
        startActivity(
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_CHECK_UPDATE, true)
            },
        )
        finish()
    }

    private fun showDayCounterSettings() {
        TodayDisplaySettingsDialog.show(
            activity = this,
            initial = DayCounterPreferences.load(this),
            initialWidgetOpacity = TodayWidgetPreferences.loadBackgroundOpacity(this),
            today = TaskDateRules.today(),
        ) { settings, widgetOpacity ->
            lifecycleScope.launch {
                val recorded = withContext(Dispatchers.IO) {
                    TodayWidgetPreferences.saveBackgroundOpacity(
                        this@SettingsActivity,
                        widgetOpacity,
                    )
                    DayCounterPreferences.save(this@SettingsActivity, settings)
                }
                TodayWidgetUpdater.updateAllAsync(applicationContext)
                if (recorded) {
                    (application as WooTodoApplication).notifyLocalMutation()
                }
            }
        }
    }

    private fun manageCategories() {
        val app = application as WooTodoApplication
        CategoryManagerDialog.show(this, app.taskRepository) {
            app.notifyLocalMutation()
            TodayWidgetUpdater.updateAllAsync(applicationContext)
        }
    }

    private fun showTrashDialog() {
        val app = application as WooTodoApplication
        TrashDialog.show(this, app.taskRepository) {
            app.notifyLocalMutation()
            TodayWidgetUpdater.updateAllAsync(applicationContext)
        }
    }
}
