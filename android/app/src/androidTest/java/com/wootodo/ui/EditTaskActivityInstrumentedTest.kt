package com.wootodo.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.DatePicker
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.pressImeActionButton
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.Visibility
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.wootodo.R
import com.wootodo.SystemUiTestRule
import com.wootodo.TestWooTodoApplication
import com.wootodo.TestUiFocus
import com.wootodo.domain.SchedulePattern
import com.wootodo.domain.Task
import com.wootodo.domain.TaskCategories
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskDraft
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditTaskActivityInstrumentedTest {
    @get:Rule
    val systemUiRule = SystemUiTestRule()

    private val app: TestWooTodoApplication
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun resetDatabase() {
        app.resetDatabase()
    }

    @After
    fun closeDatabase() {
        app.resetDatabase()
    }

    @Test
    fun `输入标题即可保存并写入 v3 单次日程`() {
        val today = TaskDateRules.today()
        val title = "标题直接保存"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title), pressImeActionButton())

            val task = awaitTask(title)
            assertEquals(today, task.startDate)
            assertNull(task.endDate)
            assertEquals(TaskRecurrence.ONCE, task.recurrence)
            assertEquals(TaskScheduleRules.ADVANCED_VERSION, task.scheduleVersion)
            assertEquals(1, task.repeatEveryDays)
            assertFalse(task.alarmEnabled)
            assertNull(task.repeatRule)
            assertNull(task.reminderMode)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `首页只显示单行安排与标签入口`() {
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.schedule_editor))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.repeat_chip_group))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.schedule_preview))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.category_chips))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.tag_container))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.reminder_container))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.schedule_toggle)).check(matches(isDisplayed()))
            onView(withId(R.id.tag_toggle)).perform(scrollTo()).check(matches(isDisplayed()))
            onView(withId(R.id.reminder_switch)).perform(scrollTo()).check(matches(isDisplayed()))
            scenario.onActivity { activity ->
                val schedule = activity.findViewById<TextView>(R.id.schedule_summary)
                val tag = activity.findViewById<TextView>(R.id.tag_summary)
                assertEquals("今天", schedule.text.toString())
                assertEquals(1, schedule.maxLines)
                assertEquals(1, tag.maxLines)
                assertFalse(
                    activity.findViewById<View>(R.id.notification_permission_notice).isVisible,
                )
                assertFalse(
                    activity.findViewById<View>(R.id.fullscreen_permission_notice).isVisible,
                )
            }
            onView(withId(R.id.schedule_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.schedule_editor)).check(matches(isDisplayed()))
            onView(withId(R.id.schedule_collapse_button)).perform(scrollTo(), click())
            onView(withId(R.id.schedule_editor))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.tag_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.category_chips)).check(matches(isDisplayed()))
            onView(withId(R.id.manage_categories_button)).check(matches(isDisplayed()))
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `点击安排入口选择工作日并收起`() {
        val title = "点选工作日"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            onView(withId(R.id.repeat_workday_chip)).perform(scrollTo(), click())
            onView(withId(R.id.schedule_collapse_button)).perform(scrollTo(), click())
            onView(withId(R.id.schedule_editor))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.schedule_summary))
                .perform(scrollTo())
                .check(matches(withText("工作日")))
            save()
            val task = awaitTask(title)
            assertEquals("CN_WORKDAY", task.repeatRule)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `星期与自定义单位在窄屏大字下不截字`() {
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            openSchedule()
            selectRepeat(R.id.repeat_weekly_chip)
            scenario.onActivity { activity ->
                listOf(
                    R.id.weekday_mon,
                    R.id.weekday_tue,
                    R.id.weekday_wed,
                    R.id.weekday_thu,
                    R.id.weekday_fri,
                    R.id.weekday_sat,
                    R.id.weekday_sun,
                ).forEach { id -> assertChipTextFits(activity.findViewById(id)) }
            }
            selectRepeat(R.id.repeat_custom_chip)
            scenario.onActivity { activity ->
                listOf(
                    R.id.custom_unit_day,
                    R.id.custom_unit_week,
                    R.id.custom_unit_month,
                    R.id.custom_unit_year,
                ).forEach { id -> assertChipTextFits(activity.findViewById(id)) }
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `同日截止可保存且旋转保留`() {
        val today = TaskDateRules.today()
        val title = "同日截止"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            openDates()
            setSwitch(scenario, R.id.end_date_switch, true)
            selectDate(R.id.end_date_button, today)

            scenario.onActivity { activity ->
                val text = activity.findViewById<Button>(R.id.end_date_button).text.toString()
                assertTrue(text, text.contains("同一天"))
            }
            scenario.recreate()
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.end_date_switch).isChecked)
                assertTrue(activity.findViewById<Button>(R.id.end_date_button).isVisible)
            }
            save()
            val task = awaitTask(title)
            assertEquals(today, task.startDate)
            assertEquals(today, task.endDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `提醒可用时间选择器与常用时段快速设置`() {
        val title = "常用提醒时间"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            setSwitch(scenario, R.id.reminder_switch, true)
            onView(withId(R.id.reminder_time_evening)).perform(scrollTo(), click())
            scenario.onActivity { activity ->
                assertEquals("18:00", activity.findViewById<Button>(R.id.reminder_time_button).text.toString())
            }
            onView(withId(R.id.reminder_time_button)).perform(scrollTo(), click())
            onView(withId(R.id.time_hour_input)).perform(replaceText("19"))
            onView(withId(R.id.time_minute_input)).perform(replaceText("30"))
            closeSoftKeyboard()
            onView(withText(app.getString(R.string.confirm)))
                .inRoot(isDialog())
                .perform(click())
            scenario.onActivity { activity ->
                assertEquals("19:30", activity.findViewById<Button>(R.id.reminder_time_button).text.toString())
            }
            onView(withId(R.id.reminder_time_button)).perform(scrollTo(), click())
            onView(withId(R.id.time_hour_input)).perform(replaceText("24"))
            onView(withId(R.id.time_minute_input)).perform(replaceText("00"))
            closeSoftKeyboard()
            onView(withText(app.getString(R.string.confirm)))
                .inRoot(isDialog())
                .perform(click())
            onView(withId(R.id.time_input_hint))
                .inRoot(isDialog())
                .check(matches(withText(app.getString(R.string.editor_reminder_time_invalid))))
            onView(withText(app.getString(R.string.cancel)))
                .inRoot(isDialog())
                .perform(click())
            save()
            val task = awaitTask(title)
            assertEquals(LocalTime.of(19, 30), task.reminderTime)
            assertNull(task.reminderDate)
            assertEquals("both", task.reminderMode)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `关闭响铃时隐藏铃声入口`() {
        val title = "铃声入口"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            setSwitch(scenario, R.id.reminder_switch, true)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.reminder_ringtone_row).isVisible)
            }
            setSwitch(scenario, R.id.reminder_sound_switch, false)
            scenario.onActivity { activity ->
                assertFalse(activity.findViewById<View>(R.id.reminder_ringtone_row).isVisible)
            }
            setSwitch(scenario, R.id.reminder_sound_switch, true)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.reminder_ringtone_row).isVisible)
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `响铃与震动独立选择并在旋转后保留`() {
        val title = "只响铃"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            setSwitch(scenario, R.id.reminder_switch, true)
            onView(withId(R.id.reminder_time_morning)).perform(scrollTo(), click())
            setSwitch(scenario, R.id.reminder_vibrate_switch, false)

            scenario.recreate()
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertTrue(
                    activity.findViewById<SwitchCompat>(R.id.reminder_sound_switch).isChecked,
                )
                assertFalse(
                    activity.findViewById<SwitchCompat>(R.id.reminder_vibrate_switch).isChecked,
                )
                assertEquals("09:00", activity.findViewById<Button>(R.id.reminder_time_button).text.toString())
            }
            save()
            val task = awaitTask(title)
            assertEquals(LocalTime.of(9, 0), task.reminderTime)
            assertEquals("sound", task.reminderMode)
            assertEquals(1, task.repeatEveryDays)
            assertFalse(task.alarmEnabled)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `关闭提醒后 v3 不再写提醒方式`() {
        val title = "关闭提醒"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            setSwitch(scenario, R.id.reminder_switch, true)
            setSwitch(scenario, R.id.reminder_switch, false)
            save()
            val task = awaitTask(title)
            assertNull(task.reminderTime)
            assertNull(task.reminderMode)
            assertNull(task.reminderDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `每天规则预览未来三次并保存 D1`() {
        val title = "每天预览"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            selectRepeat(R.id.repeat_daily_chip)
            scenario.onActivity { activity ->
                val preview = activity.findViewById<android.widget.TextView>(
                    R.id.schedule_preview,
                ).text.toString()
                assertTrue(preview, preview.contains("未来三次"))
                assertEquals(2, "·".toRegex().findAll(preview).count())
            }
            save()
            val task = awaitTask(title)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals("D:1", task.repeatRule)
            assertEquals(TaskDateRules.today(), task.startDate)
            assertNull(task.endDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `工作日规则从会后首个实际工作日开始`() {
        val today = TaskDateRules.today()
        val title = "实际工作日"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            selectRepeat(R.id.repeat_workday_chip)
            save()
            val task = awaitTask(title)
            assertEquals("CN_WORKDAY", task.repeatRule)
            val expected = SchedulePattern.parse("CN_WORKDAY")!!.onOrAfter(today, today)
            assertEquals(expected, task.startDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `工作日跨到未公布年份时明确提示而不是显示锚点`() {
        val start = LocalDate.of(2030, 1, 2)
        val title = "未公布工作日"
        val id = createScheduledTask(
            title = title,
            start = start,
            repeatRule = "CN_WORKDAY",
        )
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            openSchedule()
            onView(withId(R.id.dates_summary))
                .check(matches(withText(containsString("该年安排待公布"))))
            onView(withId(R.id.schedule_preview))
                .check(matches(withText(containsString("该年安排待公布"))))
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧 v3 仅通知提醒保存标题后仍保留时间`() {
        val start = TaskDateRules.today().minusDays(1)
        val time = LocalTime.of(9, 15)
        val title = "仅通知提醒"
        val id = createScheduledTask(
            title = title,
            start = start,
            repeatRule = "D:1",
            reminderTime = time,
            reminderMode = null,
        )
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.reminder_switch).isChecked)
                assertFalse(
                    activity.findViewById<SwitchCompat>(R.id.reminder_sound_switch).isChecked,
                )
                assertFalse(
                    activity.findViewById<SwitchCompat>(R.id.reminder_vibrate_switch).isChecked,
                )
            }
            onView(withId(R.id.title_input)).perform(replaceText("仅通知提醒已编辑"))
            save()
            val task = awaitTask(id) { it.title == "仅通知提醒已编辑" }
            assertEquals(TaskScheduleRules.ADVANCED_VERSION, task.scheduleVersion)
            assertEquals(time, task.reminderTime)
            assertNull(task.reminderMode)
            assertEquals("D:1", task.repeatRule)
            assertEquals(start, task.startDate)
            assertNull(task.endDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `每周多选按星期升序保存并旋转保留`() {
        val today = TaskDateRules.today()
        val title = "每周多选"
        val secondDay = (today.dayOfWeek.value % 7) + 1
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            selectRepeat(R.id.repeat_weekly_chip)
            onView(withId(weekdayChipId(secondDay))).perform(scrollTo(), click())

            scenario.recreate()
            awaitReady(scenario, title)
            onView(withId(R.id.schedule_editor)).check(matches(isDisplayed()))
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<Chip>(weekdayChipId(today.dayOfWeek.value)).isChecked)
                assertTrue(activity.findViewById<Chip>(weekdayChipId(secondDay)).isChecked)
            }
            save()
            val task = awaitTask(title)
            val days = setOf(today.dayOfWeek.value, secondDay).sorted().joinToString("")
            assertEquals("W:1:$days", task.repeatRule)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(
                SchedulePattern.parse("W:1:$days")!!.onOrAfter(today, today),
                task.startDate,
            )
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `自定义每五天规则按锚点对齐`() {
        val today = TaskDateRules.today()
        val title = "每五天"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            selectRepeat(R.id.repeat_custom_chip)
            onView(withId(R.id.custom_interval_input)).perform(scrollTo(), replaceText("5"))
            save()
            val task = awaitTask(title)
            assertEquals("D:5", task.repeatRule)
            assertEquals(today, task.startDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `日期默认收起展开后旋转保留`() {
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            openSchedule()
            onView(withId(R.id.dates_container))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.dates_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.dates_container)).check(matches(isDisplayed()))
            scenario.recreate()
            awaitReady(scenario)
            onView(withId(R.id.schedule_editor)).check(matches(isDisplayed()))
            onView(withId(R.id.dates_container)).check(matches(isDisplayed()))
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `自定义每两周按所选星期保存`() {
        val today = TaskDateRules.today()
        val title = "每两周"
        val secondDay = (today.dayOfWeek.value % 7) + 1
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            selectRepeat(R.id.repeat_custom_chip)
            onView(withId(R.id.custom_unit_week)).perform(scrollTo(), click())
            onView(withId(R.id.custom_interval_input)).perform(scrollTo(), replaceText("2"))
            onView(withId(weekdayChipId(secondDay))).perform(scrollTo(), click())
            save()
            val task = awaitTask(title)
            val days = setOf(today.dayOfWeek.value, secondDay).sorted().joinToString("")
            assertEquals("W:2:$days", task.repeatRule)
            assertEquals(
                SchedulePattern.parse("W:2:$days")!!.onOrAfter(today, today),
                task.startDate,
            )
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `每月月末规则保存 L`() {
        val today = TaskDateRules.today()
        val title = "每月月末"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            selectRepeat(R.id.repeat_custom_chip)
            onView(withId(R.id.custom_unit_month)).perform(scrollTo(), click())
            setSwitch(scenario, R.id.custom_month_last_switch, true)
            save()
            val task = awaitTask(title)
            assertEquals("M:1:L", task.repeatRule)
            assertEquals(
                SchedulePattern.parse("M:1:L")!!.onOrAfter(today, today),
                task.startDate,
            )
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `每年日期输入自动补横线并保存 MM-DD`() {
        val today = TaskDateRules.today()
        val title = "每年生日"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            selectRepeat(R.id.repeat_custom_chip)
            onView(withId(R.id.custom_unit_year)).perform(scrollTo(), click())
            onView(withId(R.id.custom_year_mmdd_input)).perform(scrollTo(), replaceText("0229"))
            closeSoftKeyboard()
            scenario.onActivity { activity ->
                assertEquals(
                    "02-29",
                    activity.findViewById<EditText>(R.id.custom_year_mmdd_input).text.toString(),
                )
            }
            save()
            val task = awaitTask(title)
            assertEquals("Y:1:02-29", task.repeatRule)
            assertEquals(
                SchedulePattern.parse("Y:1:02-29")!!.onOrAfter(today, today),
                task.startDate,
            )
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧每日任务同日结束仅改标题保持无截止`() {
        val start = TaskDateRules.today().minusDays(3)
        val title = "旧每日任务"
        val editedTitle = "旧每日任务已编辑"
        val id = createLegacyTask(
            title = title,
            start = start,
            end = start,
            recurrence = TaskRecurrence.DAILY,
            repeatEveryDays = 1,
        )
        val original = runBlocking { app.taskRepository.get(id)!! }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<Chip>(R.id.repeat_daily_chip).isChecked)
                assertFalse(activity.findViewById<SwitchCompat>(R.id.end_date_switch).isChecked)
            }
            onView(withId(R.id.title_input)).perform(replaceText(editedTitle))
            save()
            val task = awaitTask(id) { it.title == editedTitle }
            assertNull(task.scheduleVersion)
            assertEquals(original.startDate, task.startDate)
            assertEquals(original.endDate, task.endDate)
            assertEquals(start, task.startDate)
            assertEquals(start, task.endDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(1, task.repeatEveryDays)
            assertFalse(task.alarmEnabled)
            assertNull(task.repeatRule)
            assertNull(task.reminderMode)
            assertNull(task.reminderTime)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧精确闹钟仅改标题保留开关与时间`() {
        val start = TaskDateRules.today().minusDays(2)
        val title = "旧闹钟任务"
        val editedTitle = "旧闹钟任务已编辑"
        val reminderTime = LocalTime.of(8, 0)
        val id = createLegacyTask(
            title = title,
            start = start,
            end = null,
            recurrence = TaskRecurrence.DAILY,
            repeatEveryDays = 1,
            alarmEnabled = true,
            reminderTime = reminderTime,
        )
        val original = runBlocking { app.taskRepository.get(id)!! }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.reminder_switch).isChecked)
                assertTrue(
                    activity.findViewById<SwitchCompat>(R.id.reminder_sound_switch).isChecked,
                )
                assertTrue(
                    activity.findViewById<SwitchCompat>(R.id.reminder_vibrate_switch).isChecked,
                )
            }
            onView(withId(R.id.title_input)).perform(replaceText(editedTitle))
            save()
            val task = awaitTask(id) { it.title == editedTitle }
            assertNull(task.scheduleVersion)
            assertEquals(original.startDate, task.startDate)
            assertEquals(original.endDate, task.endDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(1, task.repeatEveryDays)
            assertTrue(task.alarmEnabled)
            assertEquals(reminderTime, task.reminderTime)
            assertNull(task.reminderDate)
            assertNull(task.reminderMode)
            assertNull(task.repeatRule)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧普通提醒仅改标题保留时间与提醒方式`() {
        val start = TaskDateRules.today().minusDays(1)
        val title = "旧普通提醒"
        val editedTitle = "旧普通提醒已编辑"
        val reminderTime = LocalTime.of(9, 15)
        val id = createLegacyTask(
            title = title,
            start = start,
            end = null,
            recurrence = TaskRecurrence.DAILY,
            repeatEveryDays = 1,
            alarmEnabled = false,
            reminderTime = reminderTime,
        )
        val original = runBlocking { app.taskRepository.get(id)!! }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.reminder_switch).isChecked)
                assertTrue(
                    activity.findViewById<SwitchCompat>(R.id.reminder_sound_switch).isChecked,
                )
                assertTrue(
                    activity.findViewById<SwitchCompat>(R.id.reminder_vibrate_switch).isChecked,
                )
            }
            onView(withId(R.id.title_input)).perform(replaceText(editedTitle))
            save()
            val task = awaitTask(id) { it.title == editedTitle }
            assertNull(task.scheduleVersion)
            assertEquals(original.startDate, task.startDate)
            assertEquals(original.endDate, task.endDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(1, task.repeatEveryDays)
            assertFalse(task.alarmEnabled)
            assertEquals(reminderTime, task.reminderTime)
            assertNull(task.reminderDate)
            assertNull(task.reminderMode)
            assertNull(task.repeatRule)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧 v2 每周仅改标题和标签原样保留整个窗口`() {
        val start = TaskDateRules.today().minusDays(10)
        val end = start.plusDays(30)
        val reminderDate = start.minusDays(1)
        val reminderTime = LocalTime.of(8, 15)
        val title = "旧 v2 每周窗口"
        val editedTitle = "旧 v2 每周窗口已编辑"
        val category = checkNotNull(
            runBlocking { app.taskRepository.addCategory("旧版标签") },
        ) { "无法创建测试标签" }
        val id = createV2Task(
            title = title,
            start = start,
            end = end,
            recurrence = TaskRecurrence.DAILY,
            repeatEveryDays = 7,
            alarmEnabled = true,
            reminderDate = reminderDate,
            reminderTime = reminderTime,
        )
        val original = runBlocking { app.taskRepository.get(id)!! }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            onView(withId(R.id.title_input)).perform(replaceText(editedTitle))
            onView(withId(R.id.tag_toggle)).perform(scrollTo(), click())
            onView(withText("旧版标签")).perform(scrollTo(), click())
            save()
            val task = awaitTask(id) { it.title == editedTitle }
            assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)
            assertEquals(original.startDate, task.startDate)
            assertEquals(original.endDate, task.endDate)
            assertEquals(start, task.startDate)
            assertEquals(end, task.endDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(7, task.repeatEveryDays)
            assertTrue(task.alarmEnabled)
            assertEquals(reminderDate, task.reminderDate)
            assertEquals(reminderTime, task.reminderTime)
            assertNull(task.repeatRule)
            assertNull(task.reminderMode)
            assertEquals(category.id, task.categoryId)
        } finally {
            scenario.close()
            runBlocking { app.taskRepository.deleteCategory(category.id) }
        }
    }

    @Test
    fun `旧版 null 每日系列仅改标题保留区间与提醒`() {
        val start = TaskDateRules.today().minusDays(4)
        val end = start.plusDays(10)
        val reminderDate = start.minusDays(1)
        val reminderTime = LocalTime.of(7, 45)
        val title = "旧 null 每日系列"
        val editedTitle = "旧 null 每日系列已编辑"
        val id = createLegacyTask(
            title = title,
            start = start,
            end = end,
            recurrence = TaskRecurrence.DAILY,
            repeatEveryDays = 1,
            reminderDate = reminderDate,
            reminderTime = reminderTime,
        )
        val original = runBlocking { app.taskRepository.get(id)!! }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            onView(withId(R.id.title_input)).perform(replaceText(editedTitle))
            save()
            val task = awaitTask(id) { it.title == editedTitle }
            assertNull(task.scheduleVersion)
            assertEquals(original.startDate, task.startDate)
            assertEquals(original.endDate, task.endDate)
            assertEquals(start, task.startDate)
            assertEquals(end, task.endDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(1, task.repeatEveryDays)
            assertFalse(task.alarmEnabled)
            assertEquals(reminderDate, task.reminderDate)
            assertEquals(reminderTime, task.reminderTime)
            assertNull(task.repeatRule)
            assertNull(task.reminderMode)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `v2 同日截止回显为明确结束日期`() {
        val today = TaskDateRules.today()
        val title = "v2 同日截止"
        val id = createV2Task(
            title = title,
            start = today,
            end = today,
            recurrence = TaskRecurrence.DAILY,
            repeatEveryDays = 1,
        )
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            openSchedule()
            openDates()
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.end_date_switch).isChecked)
                assertTrue(activity.findViewById<Button>(R.id.end_date_button).isVisible)
            }
            onView(withId(R.id.title_input)).perform(replaceText("v2 同日截止已编辑"))
            save()
            val task = awaitTask(id) { it.title == "v2 同日截止已编辑" }
            assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)
            assertEquals(today, task.startDate)
            assertEquals(today, task.endDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧 v2 修改提醒后转为 v3`() {
        val today = TaskDateRules.today()
        val start = today.minusDays(2)
        val end = start.plusDays(20)
        val weekday = start.dayOfWeek.value
        val title = "旧 v2 改提醒"
        val id = createV2Task(
            title = title,
            start = start,
            end = end,
            recurrence = TaskRecurrence.DAILY,
            repeatEveryDays = 7,
            alarmEnabled = true,
            reminderTime = LocalTime.of(8, 0),
        )
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            onView(withId(R.id.reminder_time_noon)).perform(scrollTo(), click())
            save()
            val task = awaitTask(id) { it.scheduleVersion == TaskScheduleRules.ADVANCED_VERSION }
            assertEquals(TaskScheduleRules.ADVANCED_VERSION, task.scheduleVersion)
            assertEquals("W:1:$weekday", task.repeatRule)
            assertEquals(1, task.repeatEveryDays)
            assertFalse(task.alarmEnabled)
            assertEquals(LocalTime.of(12, 0), task.reminderTime)
            assertEquals("both", task.reminderMode)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `编辑任务回显并保留原有标签`() {
        val category = checkNotNull(
            runBlocking { app.taskRepository.addCategory("界面标签") },
        ) { "无法创建测试标签" }
        val title = "带标签任务"
        val id = runBlocking {
            app.taskRepository.create(
                TaskDraft(
                    title = title,
                    categoryId = TaskCategories.INBOX_ID,
                    startDate = TaskDateRules.today(),
                ),
            )
        }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            onView(withId(R.id.tag_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.category_chips)).check(matches(isDisplayed()))
            onView(withId(R.id.manage_categories_button)).check(matches(isDisplayed()))
            onView(withText("界面标签")).perform(scrollTo(), click())
            onView(withId(R.id.tag_container))
                .check(matches(withEffectiveVisibility(Visibility.GONE)))
            onView(withId(R.id.tag_summary)).check(matches(withText("界面标签")))
            save()
            val task = awaitTask(id) { it.categoryId == category.id }
            assertNull(task.scheduleVersion)
            assertEquals(TaskDateRules.today(), task.startDate)
            assertEquals(TaskDateRules.today(), task.endDate)
            assertEquals(category.id, task.categoryId)
        } finally {
            scenario.close()
            runBlocking { app.taskRepository.deleteCategory(category.id) }
        }
    }

    @Test
    fun `旧任务的提前提醒天数正确回显并保留`() {
        val start = TaskDateRules.today().plusDays(5)
        val reminderDate = start.minusDays(2)
        val title = "旧提前提醒"
        val id = createLegacyTask(
            title = title,
            start = start,
            end = start,
            recurrence = TaskRecurrence.ONCE,
            reminderTime = LocalTime.of(9, 30),
            reminderDate = reminderDate,
        )
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertEquals(
                    "2",
                    activity.findViewById<EditText>(R.id.reminder_lead_input).text.toString(),
                )
            }
            onView(withId(R.id.title_input)).perform(replaceText("旧提前提醒已编辑"))
            save()
            val task = awaitTask(id) { it.title == "旧提前提醒已编辑" }
            assertNull(task.scheduleVersion)
            assertEquals(reminderDate, task.reminderDate)
            assertEquals(LocalTime.of(9, 30), task.reminderTime)
            assertEquals(start, task.startDate)
            assertEquals(start, task.endDate)
            assertEquals(TaskRecurrence.ONCE, task.recurrence)
            assertEquals(1, task.repeatEveryDays)
            assertFalse(task.alarmEnabled)
            assertNull(task.reminderMode)
            assertNull(task.repeatRule)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧无日期待办仅改标题仍保持无日期`() {
        val title = "旧无日期待办"
        val editedTitle = "旧无日期待办已编辑"
        val id = createLegacyTask(title = title, start = null, end = null)
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            openSchedule()
            openDates()
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.legacy_date_notice).isVisible)
            }
            onView(withId(R.id.title_input)).perform(replaceText(editedTitle))
            save()
            val task = awaitTask(id) { it.title == editedTitle }
            assertNull(task.startDate)
            assertNull(task.endDate)
            assertNull(task.scheduleVersion)
            assertNull(task.repeatRule)
            assertNull(task.reminderDate)
            assertNull(task.reminderTime)
            assertEquals(TaskRecurrence.ONCE, task.recurrence)
            assertEquals(1, task.repeatEveryDays)
            assertFalse(task.alarmEnabled)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `只展开收起查看面板不触发丢弃确认`() {
        val title = "只看面板"
        val id = createV2Task(
            title = title,
            start = TaskDateRules.today(),
            end = TaskDateRules.today().plusDays(1),
            recurrence = TaskRecurrence.DAILY,
            repeatEveryDays = 1,
        )
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            openSchedule()
            onView(withId(R.id.dates_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.dates_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.schedule_collapse_button)).perform(scrollTo(), click())
            onView(withId(R.id.tag_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.tag_toggle)).perform(scrollTo(), click())
            scenario.onActivity { activity ->
                activity.onBackPressedDispatcher.onBackPressed()
                assertTrue("只展开收起不应弹丢弃确认", activity.isFinishing)
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧任务只展开收起后保存仍保持原始字段`() {
        val start = TaskDateRules.today().minusDays(2)
        val end = start.plusDays(5)
        val reminderDate = start.minusDays(1)
        val reminderTime = LocalTime.of(8, 30)
        val title = "只展开不改内容"
        val id = createLegacyTask(
            title = title,
            start = start,
            end = end,
            recurrence = TaskRecurrence.DAILY,
            repeatEveryDays = 1,
            alarmEnabled = true,
            reminderDate = reminderDate,
            reminderTime = reminderTime,
        )
        val original = runBlocking { app.taskRepository.get(id)!! }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            openSchedule()
            onView(withId(R.id.dates_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.dates_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.schedule_collapse_button)).perform(scrollTo(), click())
            onView(withId(R.id.tag_toggle)).perform(scrollTo(), click())
            onView(withId(R.id.tag_toggle)).perform(scrollTo(), click())
            save()
            awaitDestroyed(scenario)
            val task = runBlocking { app.taskRepository.get(id)!! }
            assertNull(task.scheduleVersion)
            assertEquals(original.startDate, task.startDate)
            assertEquals(original.endDate, task.endDate)
            assertEquals(start, task.startDate)
            assertEquals(end, task.endDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(1, task.repeatEveryDays)
            assertTrue(task.alarmEnabled)
            assertEquals(reminderDate, task.reminderDate)
            assertEquals(reminderTime, task.reminderTime)
            assertNull(task.reminderMode)
            assertNull(task.repeatRule)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `已完成任务只读且不显示保存删除`() {
        val title = "已完成只读"
        val id = createLegacyTask(
            title = title,
            start = TaskDateRules.today().minusDays(1),
            end = null,
        )
        runBlocking { app.taskRepository.settle(id, TaskStatus.COMPLETED) }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertFalse(activity.findViewById<View>(R.id.save_button).isVisible)
                assertFalse(activity.findViewById<View>(R.id.delete_button).isVisible)
                assertFalse(activity.findViewById<EditText>(R.id.title_input).isEnabled)
                assertFalse(activity.findViewById<View>(R.id.reminder_time_morning).isEnabled)
                assertFalse(activity.findViewById<View>(R.id.reminder_time_noon).isEnabled)
                assertFalse(activity.findViewById<View>(R.id.reminder_time_evening).isEnabled)
                assertTrue(activity.findViewById<View>(R.id.settled_notice).isVisible)
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `提醒权限与全屏权限只在提醒开启后就地提示`() {
        val title = "权限提示"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            val notificationsGranted = notificationsGranted()
            scenario.onActivity { activity ->
                assertFalse(
                    activity.findViewById<View>(R.id.notification_permission_notice).isVisible,
                )
                assertFalse(
                    activity.findViewById<View>(R.id.fullscreen_permission_notice).isVisible,
                )
            }
            setSwitch(scenario, R.id.reminder_switch, true)
            scenario.onActivity { activity ->
                assertEquals(
                    !notificationsGranted,
                    activity.findViewById<View>(R.id.notification_permission_notice).isVisible,
                )
                if (Build.VERSION.SDK_INT >= 34) {
                    val manager = activity.getSystemService(android.app.NotificationManager::class.java)
                    val allowed = manager?.canUseFullScreenIntent() == true
                    assertEquals(
                        !allowed,
                        activity.findViewById<View>(R.id.fullscreen_permission_notice).isVisible,
                    )
                } else {
                    assertFalse(
                        activity.findViewById<View>(R.id.fullscreen_permission_notice).isVisible,
                    )
                }
            }
            setSwitch(scenario, R.id.reminder_switch, false)
            scenario.onActivity { activity ->
                assertFalse(
                    activity.findViewById<View>(R.id.notification_permission_notice).isVisible,
                )
                assertFalse(
                    activity.findViewById<View>(R.id.fullscreen_permission_notice).isVisible,
                )
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `修改开始日期后每周首期按新锚点重新对齐`() {
        val today = TaskDateRules.today()
        val newStart = today.plusDays(10)
        val title = "锚点对齐"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            openSchedule()
            selectRepeat(R.id.repeat_weekly_chip)
            openDates()
            selectDate(R.id.start_date_button, newStart)
            save()
            val task = awaitTask(title)
            val expected = SchedulePattern
                .parse("W:1:${today.dayOfWeek.value}")
                ?.onOrAfter(newStart, newStart)
            assertEquals(expected, task.startDate)
            assertNotEquals(today, task.startDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `横屏旋转后安排入口和星期选择仍可操作`() {
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            openSchedule()
            scenario.onActivity {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            awaitOrientation(scenario, Configuration.ORIENTATION_LANDSCAPE)
            onView(withId(R.id.schedule_toggle)).perform(scrollTo()).check(matches(isDisplayed()))
            openScheduleIfClosed(scenario)
            selectRepeat(R.id.repeat_weekly_chip)
            onView(withId(R.id.weekday_mon)).perform(scrollTo(), click())
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<Chip>(R.id.weekday_mon).isChecked)
                assertTrue(activity.findViewById<View>(R.id.schedule_editor).isShown)
            }
        } finally {
            scenario.onActivity {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            scenario.close()
        }
    }

    private fun awaitOrientation(
        scenario: ActivityScenario<EditTaskActivity>,
        expected: Int,
    ) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var matched = false
            scenario.onActivity { activity ->
                matched = activity.resources.configuration.orientation == expected
            }
            if (matched) return
            Thread.sleep(50)
        }
        fail("界面未在 5 秒内旋转到 $expected")
    }

    private fun awaitDestroyed(scenario: ActivityScenario<EditTaskActivity>) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (scenario.state == Lifecycle.State.DESTROYED) return
            Thread.sleep(20)
        }
        fail("编辑页未在 5 秒内关闭")
    }

    private fun notificationsGranted(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun weekdayChipId(day: Int): Int = when (day) {
        1 -> R.id.weekday_mon
        2 -> R.id.weekday_tue
        3 -> R.id.weekday_wed
        4 -> R.id.weekday_thu
        5 -> R.id.weekday_fri
        6 -> R.id.weekday_sat
        else -> R.id.weekday_sun
    }

    private fun launch(taskId: String?): ActivityScenario<EditTaskActivity> {
        val context: Context = app
        val intent = Intent(context, EditTaskActivity::class.java).apply {
            if (taskId != null) putExtra(EditTaskActivity.EXTRA_TASK_ID, taskId)
        }
        return ActivityScenario.launch(intent)
    }

    private fun awaitReady(
        scenario: ActivityScenario<EditTaskActivity>,
        expectedTitle: String? = null,
    ) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { activity ->
                val categoriesReady =
                    activity.findViewById<ChipGroup>(R.id.category_chips).childCount > 0
                val titleReady = expectedTitle == null ||
                    activity.findViewById<EditText>(R.id.title_input)
                        .text.toString() == expectedTitle
                ready = categoriesReady && titleReady
            }
            if (ready) {
                TestUiFocus.awaitActivityFocus(scenario, "编辑页加载")
                return
            }
            Thread.sleep(20)
        }
        fail("编辑页未在 5 秒内加载完成")
    }

    private fun awaitTask(title: String): Task {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            val task = runBlocking {
                app.taskRepository.allTasks().firstOrNull { it.title == title }
            }
            if (task != null) return task
            Thread.sleep(20)
        }
        fail("任务“$title”未在 5 秒内保存")
        error("unreachable")
    }

    private fun awaitTask(id: String, predicate: (Task) -> Boolean): Task {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            val task = runBlocking { app.taskRepository.get(id) }
            if (task != null && predicate(task)) return task
            Thread.sleep(20)
        }
        fail("任务“$id”未在 5 秒内更新")
        error("unreachable")
    }

    private fun createScheduledTask(
        title: String,
        start: LocalDate,
        repeatRule: String,
        reminderTime: LocalTime? = null,
        reminderMode: String? = null,
    ): String = runBlocking {
        app.taskRepository.create(
            TaskDraft(
                title = title,
                categoryId = TaskCategories.INBOX_ID,
                startDate = start,
                endDate = null,
                reminderDate = null,
                reminderTime = reminderTime,
                recurrence = TaskRecurrence.DAILY,
                scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                repeatEveryDays = TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS,
                alarmEnabled = false,
                repeatRule = repeatRule,
                reminderMode = reminderMode,
            ),
        )
    }

    private fun createV2Task(
        title: String,
        start: LocalDate,
        end: LocalDate?,
        recurrence: TaskRecurrence = TaskRecurrence.ONCE,
        repeatEveryDays: Int = 1,
        alarmEnabled: Boolean = false,
        reminderDate: LocalDate? = null,
        reminderTime: LocalTime? = null,
    ): String = runBlocking {
        app.taskRepository.create(
            TaskDraft(
                title = title,
                categoryId = TaskCategories.INBOX_ID,
                startDate = start,
                endDate = end,
                reminderDate = reminderDate,
                reminderTime = reminderTime,
                recurrence = recurrence,
                scheduleVersion = TaskScheduleRules.VERSION,
                repeatEveryDays = repeatEveryDays,
                alarmEnabled = alarmEnabled,
            ),
        )
    }

    private fun createLegacyTask(
        title: String,
        start: LocalDate?,
        end: LocalDate?,
        recurrence: TaskRecurrence = TaskRecurrence.ONCE,
        repeatEveryDays: Int = 1,
        alarmEnabled: Boolean = false,
        reminderTime: LocalTime? = null,
        reminderDate: LocalDate? = null,
    ): String = runBlocking {
        app.taskRepository.create(
            TaskDraft(
                title = title,
                categoryId = TaskCategories.INBOX_ID,
                startDate = start,
                endDate = end,
                reminderDate = reminderDate,
                reminderTime = reminderTime,
                recurrence = recurrence,
                scheduleVersion = null,
                repeatEveryDays = repeatEveryDays,
                alarmEnabled = alarmEnabled,
            ),
        )
    }

    private fun openSchedule() {
        onView(withId(R.id.schedule_editor))
            .check(matches(withEffectiveVisibility(Visibility.GONE)))
        onView(withId(R.id.schedule_toggle)).perform(scrollTo(), click())
        onView(withId(R.id.schedule_editor)).check(matches(isDisplayed()))
    }

    private fun openScheduleIfClosed(scenario: ActivityScenario<EditTaskActivity>) {
        var open = false
        scenario.onActivity { activity ->
            open = activity.findViewById<View>(R.id.schedule_editor).isShown
        }
        if (!open) {
            onView(withId(R.id.schedule_toggle)).perform(scrollTo(), click())
        }
        onView(withId(R.id.schedule_editor)).check(matches(isDisplayed()))
    }

    private fun selectRepeat(chipId: Int) {
        onView(withId(R.id.schedule_editor)).check(matches(isDisplayed()))
        onView(withId(chipId)).perform(scrollTo(), click())
    }

    private fun openDates() {
        onView(withId(R.id.schedule_editor)).check(matches(isDisplayed()))
        onView(withId(R.id.dates_toggle)).perform(scrollTo(), click())
    }

    private fun assertChipTextFits(chip: Chip) {
        assertTrue("${chip.text} 尚未测量", chip.width > 0)
        val available = chip.width - chip.totalPaddingLeft - chip.totalPaddingRight
        val needed = chip.paint.measureText(chip.text.toString())
        assertTrue(
            "${chip.text} 需要 ${needed}px，实际可用 ${available}px",
            available + 1f >= needed,
        )
    }

    private fun setSwitch(
        scenario: ActivityScenario<EditTaskActivity>,
        viewId: Int,
        checked: Boolean,
    ) {
        scenario.onActivity { activity ->
            val view = activity.findViewById<View>(viewId)
            val current = when (view) {
                is SwitchCompat -> view.isChecked
                is com.google.android.material.switchmaterial.SwitchMaterial -> view.isChecked
                else -> error("不是开关控件")
            }
            if (current != checked) view.performClick()
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    private fun selectDate(buttonId: Int, date: LocalDate) {
        onView(withId(buttonId)).perform(scrollTo(), click())
        onView(isAssignableFrom(DatePicker::class.java)).perform(setDate(date))
        onView(withText(android.R.string.ok)).perform(click())
    }

    private fun save() {
        closeSoftKeyboard()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        // 等输入法收起动画结束，避免窄屏大字体下按钮仍被输入法覆盖。
        Thread.sleep(350)
        onView(withId(R.id.save_button)).perform(scrollTo())
        onView(withId(R.id.save_button)).perform(clickVisiblePart)
    }

    // 大字体下 scrollTo 可能把按钮顶到状态栏下，只露出一部分。
    // 点可见区域而不是控件几何中心，仍走真实触摸分发。
    private val clickVisiblePart = object : ViewAction {
        override fun getConstraints() = isDisplayed()

        override fun getDescription(): String = "点击控件可见区域"

        override fun perform(uiController: UiController, view: View) {
            val rect = Rect()
            check(view.getGlobalVisibleRect(rect)) { "控件没有可见区域" }
            val x = rect.exactCenterX()
            val y = rect.top + rect.height() * 0.7f
            val down = SystemClock.uptimeMillis()
            uiController.injectMotionEvent(
                MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0),
            )
            uiController.injectMotionEvent(
                MotionEvent.obtain(down, down + 100, MotionEvent.ACTION_UP, x, y, 0),
            )
            uiController.loopMainThreadForAtLeast(100)
        }
    }

    private fun setDate(date: LocalDate): ViewAction = object : ViewAction {
        override fun getConstraints() = allOf(
            isDisplayed(),
            isAssignableFrom(DatePicker::class.java),
        )

        override fun getDescription(): String = "将日期选择器设为 $date"

        override fun perform(uiController: UiController, view: View) {
            val picker = view as DatePicker
            picker.updateDate(date.year, date.monthValue - 1, date.dayOfMonth)
            uiController.loopMainThreadUntilIdle()
        }
    }
}
