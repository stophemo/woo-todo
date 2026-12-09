package com.wootodo.ui

import android.app.Instrumentation.ActivityResult
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.view.View
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.DatePicker
import android.widget.EditText
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.TimePicker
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
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.espresso.intent.matcher.IntentMatchers.hasData
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withClassName
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wootodo.R
import com.wootodo.TestWooTodoApplication
import com.wootodo.domain.Task
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskDraft
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import com.wootodo.reminder.TaskReminderAlarmPermission
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.anyOf
import org.hamcrest.Matchers.containsString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditTaskActivityInstrumentedTest {
    private val app: TestWooTodoApplication
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun resetDatabase() {
        app.resetDatabase()
        TaskReminderAlarmPermission.overrideAccessForTests(null)
        setExactAlarmPermission(true)
    }

    @After
    fun closeDatabase() {
        TaskReminderAlarmPermission.overrideAccessForTests(null)
        app.resetDatabase()
    }

    @Test
    fun `开始日期默认今天且结束日期默认持续进行`() {
        val today = TaskDateRules.today()
        val title = "默认日期"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            scenario.onActivity { activity ->
                assertEquals(
                    activity.getString(
                        R.string.start_date_button_format,
                        today.format(EditTaskActivity.dateFormatter),
                    ),
                    activity.findViewById<Button>(R.id.start_date_button).text.toString(),
                )
                assertFalse(activity.findViewById<SwitchCompat>(R.id.end_date_switch).isChecked)
                assertFalse(activity.findViewById<Button>(R.id.end_date_button).isVisible)
            }

            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())

            val task = awaitTask(title)
            assertEquals(today, task.startDate)
            assertNull(task.endDate)
            assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)
            assertEquals(1, task.repeatEveryDays)
            assertEquals(TaskRecurrence.ONCE, task.recurrence)
            assertFalse(task.alarmEnabled)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `结束日期与开始日期同一天可单独选择并旋屏保留`() {
        val today = TaskDateRules.today()
        val title = "同一天结束"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.end_date_switch)).perform(scrollTo(), click())
            onView(withId(R.id.end_date_button)).perform(scrollTo(), click())
            onView(isAssignableFrom(DatePicker::class.java)).perform(setDate(today))
            onView(withText(android.R.string.ok)).perform(click())

            scenario.onActivity { activity ->
                val text = activity.findViewById<Button>(R.id.end_date_button).text.toString()
                assertTrue(text, text.contains("同一天"))
            }

            scenario.recreate()
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.end_date_switch).isChecked)
                assertTrue(activity.findViewById<Button>(R.id.end_date_button).isVisible)
                val text = activity.findViewById<Button>(R.id.end_date_button).text.toString()
                assertTrue(text, text.contains("同一天"))
            }

            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())
            val task = awaitTask(title)
            assertEquals(today, task.startDate)
            assertEquals(today, task.endDate)
            assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `提醒时间通过真实钟面选择十九点且旧数字输入框已移除`() {
        val title = "钟面十九点"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            scenario.onActivity { activity ->
                assertEquals(
                    0,
                    activity.resources.getIdentifier(
                        "reminder_hour_input",
                        "id",
                        activity.packageName,
                    ),
                )
                assertEquals(
                    0,
                    activity.resources.getIdentifier(
                        "reminder_minute_input",
                        "id",
                        activity.packageName,
                    ),
                )
            }

            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            onView(withId(R.id.reminder_time_button)).perform(scrollTo(), click())
            onView(withClassName(containsString("RadialTimePickerView")))
                .check(matches(isDisplayed()))
            onView(isAssignableFrom(TimePicker::class.java)).check { view, noView ->
                if (view !is TimePicker) {
                    throw AssertionError("未找到时间钟面: ${noView?.message}")
                }
                assertTrue(view.is24HourView)
            }
            onView(isAssignableFrom(TimePicker::class.java)).perform(setClockTime(19, 0))
            assertPickerShows(19, 0)
            onView(withText(android.R.string.ok)).perform(click())

            scenario.onActivity { activity ->
                assertTrue(
                    activity.findViewById<Button>(R.id.reminder_time_button).text
                        .toString()
                        .contains("19:00"),
                )
                assertTrue(
                    activity.findViewById<TextView>(R.id.reminder_summary).text
                        .toString()
                        .contains("19:00"),
                )
            }

            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())
            val task = awaitTask(title)
            assertEquals(LocalTime.of(19, 0), task.reminderTime)
            assertFalse(task.alarmEnabled)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `提前一天提醒可选择十分钟面时间并独立保存`() {
        val today = TaskDateRules.today()
        val future = today.plusDays(3)
        val reminderDate = future.minusDays(1)
        val title = "提前一天"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.start_date_button)).perform(scrollTo(), click())
            onView(isAssignableFrom(DatePicker::class.java)).perform(setDate(future))
            onView(withText(android.R.string.ok)).perform(click())

            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            onView(withId(R.id.reminder_time_button)).perform(scrollTo(), click())
            onView(withClassName(containsString("RadialTimePickerView")))
                .check(matches(isDisplayed()))
            onView(isAssignableFrom(TimePicker::class.java)).perform(setClockTime(10, 45))
            assertPickerShows(10, 45)
            onView(withText(android.R.string.ok)).perform(click())
            onView(withId(R.id.reminder_date_one_day_chip)).perform(scrollTo(), click())

            scenario.onActivity { activity ->
                val summary = activity.findViewById<TextView>(R.id.reminder_date_summary)
                    .text.toString()
                assertTrue(summary, summary.contains(ReminderDateRules.formatDate(reminderDate, today)))
                assertTrue(summary, summary.contains("提前 1 天"))
            }

            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())
            val task = awaitTask(title)
            assertEquals(future, task.startDate)
            assertNull(task.endDate)
            assertEquals(reminderDate, task.reminderDate)
            assertEquals(LocalTime.of(10, 45), task.reminderTime)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `每周重复与闹钟开关可保存并在旋屏后回显`() {
        val title = "每周闹钟"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.repeat_switch)).perform(scrollTo(), click())
            onView(withId(R.id.repeat_weekly_button)).perform(click())
            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            onView(withId(R.id.reminder_time_button)).perform(scrollTo(), click())
            onView(isAssignableFrom(TimePicker::class.java)).perform(setClockTime(10, 45))
            onView(withText(android.R.string.ok)).perform(click())
            onView(withId(R.id.alarm_switch)).perform(scrollTo(), click())

            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.repeat_switch).isChecked)
                assertTrue(activity.findViewById<View>(R.id.repeat_options).isVisible)
                assertTrue(activity.findViewById<SwitchCompat>(R.id.reminder_switch).isChecked)
                assertTrue(activity.findViewById<SwitchCompat>(R.id.alarm_switch).isChecked)
                assertTrue(
                    activity.findViewById<TextView>(R.id.reminder_summary).text
                        .toString()
                        .contains("响铃提醒"),
                )
            }

            scenario.recreate()
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.repeat_switch).isChecked)
                assertTrue(activity.findViewById<View>(R.id.repeat_options).isVisible)
                assertTrue(
                    activity.findViewById<RadioButton>(R.id.repeat_weekly_button).isChecked,
                )
                assertTrue(activity.findViewById<SwitchCompat>(R.id.reminder_switch).isChecked)
                assertTrue(activity.findViewById<SwitchCompat>(R.id.alarm_switch).isChecked)
                assertTrue(
                    activity.findViewById<TextView>(R.id.reminder_summary).text
                        .toString()
                        .contains("10:45"),
                )
            }

            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())
            val task = awaitTask(title)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(7, task.repeatEveryDays)
            assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)
            assertTrue(task.alarmEnabled)
            assertEquals(LocalTime.of(10, 45), task.reminderTime)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `每天重复使用一天间隔保存`() {
        val title = "每天重复"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.repeat_switch)).perform(scrollTo(), click())
            onView(withId(R.id.repeat_daily_button)).perform(click())
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<View>(R.id.repeat_options).isVisible)
                assertTrue(activity.findViewById<RadioButton>(R.id.repeat_daily_button).isChecked)
                assertFalse(activity.findViewById<RadioButton>(R.id.repeat_weekly_button).isChecked)
            }

            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())
            val task = awaitTask(title)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(1, task.repeatEveryDays)
            assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)
            assertEquals(TaskDateRules.today(), task.startDate)
            assertNull(task.endDate)
            assertFalse(task.alarmEnabled)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `关闭提醒会同时关闭闹钟且不保存提醒`() {
        val title = "关闭提醒"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            onView(withId(R.id.alarm_switch)).perform(scrollTo(), click())
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.alarm_switch).isChecked)
            }

            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            scenario.onActivity { activity ->
                assertFalse(activity.findViewById<SwitchCompat>(R.id.alarm_switch).isChecked)
                assertFalse(activity.findViewById<SwitchCompat>(R.id.alarm_switch).isEnabled)
                assertFalse(activity.findViewById<View>(R.id.reminder_container).isVisible)
            }

            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())
            val task = awaitTask(title)
            assertNull(task.reminderDate)
            assertNull(task.reminderTime)
            assertFalse(task.alarmEnabled)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧无日期已完成任务只读显示未设置且不改写历史`() {
        val title = "旧无日期已完成"
        val id = runBlocking {
            val id = app.taskRepository.create(TaskDraft(title = title))
            app.taskRepository.settle(id, TaskStatus.COMPLETED)
            id
        }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                val startText = activity.findViewById<Button>(R.id.start_date_button).text.toString()
                assertTrue(startText, startText.contains("未设置"))
                assertTrue(activity.findViewById<View>(R.id.start_date_hint).isVisible)
                assertFalse(activity.findViewById<Button>(R.id.save_button).isVisible)
                assertTrue(activity.findViewById<View>(R.id.settled_notice).isVisible)
            }
        } finally {
            scenario.close()
        }

        val task = runBlocking { app.taskRepository.get(id) }
        assertNotNull(task)
        assertNull(task?.startDate)
        assertNull(task?.endDate)
        assertNull(task?.scheduleVersion)
        assertEquals(TaskStatus.COMPLETED, task?.status)
    }

    @Test
    fun `旧无日期待办显示未设置并保存时从今天开始`() {
        val today = TaskDateRules.today()
        val title = "旧无日期待办"
        val newTitle = "旧无日期待办已编辑"
        val id = runBlocking { app.taskRepository.create(TaskDraft(title = title)) }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                val startText = activity.findViewById<Button>(R.id.start_date_button).text.toString()
                assertTrue(startText, startText.contains("未设置"))
                assertTrue(activity.findViewById<View>(R.id.start_date_hint).isVisible)
            }
            onView(withId(R.id.title_input)).perform(replaceText(newTitle))
            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())

            val task = awaitTask(id) { it.title == newTitle }
            assertEquals(today, task.startDate)
            assertNull(task.endDate)
            assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `长系列编辑不会把结束日期截成今天`() {
        val today = TaskDateRules.today()
        val start = today.minusDays(100)
        val end = today.plusDays(100)
        val title = "长系列"
        val newTitle = "长系列已编辑"
        val id = runBlocking {
            app.taskRepository.create(
                TaskDraft(
                    title = title,
                    startDate = start,
                    endDate = end,
                    recurrence = TaskRecurrence.DAILY,
                    scheduleVersion = TaskScheduleRules.VERSION,
                    repeatEveryDays = 7,
                ),
            )
        }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            onView(withId(R.id.title_input)).perform(replaceText(newTitle))
            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())

            val task = awaitTask(id) { it.title == newTitle }
            assertEquals(start, task.startDate)
            assertEquals(end, task.endDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(7, task.repeatEveryDays)
            assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `精确闹钟权限被拒时降级提示并可跳转授权`() {
        TaskReminderAlarmPermission.overrideAccessForTests(
            TaskReminderAlarmPermission.Access.DENIED,
        )
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            onView(withId(R.id.alarm_switch)).perform(scrollTo(), click())

            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.alarm_switch).isChecked)
                assertTrue(activity.findViewById<View>(R.id.alarm_permission_notice).isVisible)
                val summary = activity.findViewById<TextView>(R.id.reminder_summary).text.toString()
                assertTrue(summary, summary.contains("普通通知"))
                assertTrue(summary, summary.contains("不会响铃"))
                val hint = activity.findViewById<TextView>(R.id.alarm_hint).text.toString()
                assertTrue(hint, hint.contains("降级") || hint.contains("普通通知"))
            }

            Intents.init()
            try {
                intending(hasAction(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM))
                    .respondWith(ActivityResult(android.app.Activity.RESULT_OK, null))
                intending(hasAction(Settings.ACTION_APPLICATION_DETAILS_SETTINGS))
                    .respondWith(ActivityResult(android.app.Activity.RESULT_OK, null))

                onView(withId(R.id.alarm_permission_notice)).perform(scrollTo(), click())
                intended(
                    anyOf(
                        allOf(
                            hasAction(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM),
                            hasData(Uri.parse("package:${app.packageName}")),
                        ),
                        allOf(
                            hasAction(Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
                            hasData(Uri.parse("package:${app.packageName}")),
                        ),
                    ),
                )
            } finally {
                Intents.release()
            }

            // 模拟从系统设置返回：权限变化后刷新降级文案。
            TaskReminderAlarmPermission.overrideAccessForTests(
                TaskReminderAlarmPermission.Access.GRANTED,
            )
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity { activity ->
                assertFalse(activity.findViewById<View>(R.id.alarm_permission_notice).isVisible)
                val summary = activity.findViewById<TextView>(R.id.reminder_summary).text.toString()
                assertTrue(summary, summary.contains("响铃提醒"))
            }
        } finally {
            scenario.close()
            TaskReminderAlarmPermission.overrideAccessForTests(null)
        }
    }

    @Test
    fun `只读历史任务不显示权限降级入口`() {
        val today = TaskDateRules.today()
        val title = "历史闹钟任务"
        TaskReminderAlarmPermission.overrideAccessForTests(
            TaskReminderAlarmPermission.Access.DENIED,
        )
        val id = runBlocking {
            val id = app.taskRepository.create(
                TaskDraft(
                    title = title,
                    startDate = today,
                    reminderDate = today,
                    reminderTime = LocalTime.of(10, 0),
                    scheduleVersion = TaskScheduleRules.VERSION,
                    alarmEnabled = true,
                ),
            )
            app.taskRepository.settle(id, TaskStatus.COMPLETED)
            id
        }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertFalse(activity.findViewById<View>(R.id.alarm_permission_notice).isVisible)
                assertFalse(activity.findViewById<SwitchCompat>(R.id.alarm_switch).isEnabled)
                assertFalse(activity.findViewById<Button>(R.id.save_button).isVisible)
                assertTrue(activity.findViewById<View>(R.id.settled_notice).isVisible)
            }
        } finally {
            scenario.close()
            TaskReminderAlarmPermission.overrideAccessForTests(null)
        }
    }

    @Test
    fun `旧版每日结束日期等于开始编辑标题后仍保持无限重复`() {
        val today = TaskDateRules.today()
        val start = today.minusDays(3)
        val title = "旧每日无限"
        val newTitle = "旧每日无限已编辑"
        val id = runBlocking {
            app.taskRepository.create(
                TaskDraft(
                    title = title,
                    startDate = start,
                    endDate = start,
                    recurrence = TaskRecurrence.DAILY,
                    scheduleVersion = null,
                ),
            )
        }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.repeat_switch).isChecked)
                assertTrue(activity.findViewById<RadioButton>(R.id.repeat_daily_button).isChecked)
                assertFalse(activity.findViewById<SwitchCompat>(R.id.end_date_switch).isChecked)
                assertFalse(activity.findViewById<Button>(R.id.end_date_button).isVisible)
            }

            onView(withId(R.id.title_input)).perform(replaceText(newTitle))
            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())

            val task = awaitTask(id) { it.title == newTitle }
            assertEquals(start, task.startDate)
            assertNull(task.endDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
            assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `修改开始日期时当天提醒随动且不变成显式日期`() {
        val today = TaskDateRules.today()
        val newStart = today.plusDays(2)
        val title = "提醒随日期"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            onView(withId(R.id.reminder_date_today_chip)).perform(scrollTo(), click())

            onView(withId(R.id.start_date_button)).perform(scrollTo(), click())
            onView(isAssignableFrom(DatePicker::class.java)).perform(setDate(newStart))
            onView(withText(android.R.string.ok)).perform(click())

            scenario.onActivity { activity ->
                val summary = activity.findViewById<TextView>(R.id.reminder_date_summary)
                    .text.toString()
                assertTrue(summary, summary.contains(ReminderDateRules.formatDate(newStart, today)))
                assertTrue(summary, summary.contains("当天"))
            }

            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())
            val task = awaitTask(title)
            assertEquals(newStart, task.startDate)
            // 当天提醒继续跟随任务日期，不落成新的显式提醒日期。
            assertNull(task.reminderDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `一次性任务今天不能选择过去提醒`() {
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            scenario.onActivity { activity ->
                assertFalse(
                    activity.findViewById<com.google.android.material.chip.Chip>(
                        R.id.reminder_date_one_day_chip,
                    ).isEnabled,
                )
                assertFalse(
                    activity.findViewById<com.google.android.material.chip.Chip>(
                        R.id.reminder_date_days_before_chip,
                    ).isEnabled,
                )
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `今天开始的每日重复可选提前一天用于未来各期`() {
        val today = TaskDateRules.today()
        val title = "重复提前一天"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.repeat_switch)).perform(scrollTo(), click())
            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            onView(withId(R.id.reminder_date_one_day_chip)).perform(scrollTo(), click())

            scenario.onActivity { activity ->
                assertTrue(
                    activity.findViewById<com.google.android.material.chip.Chip>(
                        R.id.reminder_date_one_day_chip,
                    ).isChecked,
                )
                val summary = activity.findViewById<TextView>(R.id.reminder_summary).text.toString()
                assertTrue(summary, summary.contains("不会补发"))
            }

            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())
            val task = awaitTask(title)
            assertEquals(today.minusDays(1), task.reminderDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `今天开始的每日重复可提前几天且首期不补发`() {
        val today = TaskDateRules.today()
        val title = "重复提前三天"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            onView(withId(R.id.title_input)).perform(replaceText(title))
            onView(withId(R.id.repeat_switch)).perform(scrollTo(), click())
            onView(withId(R.id.reminder_switch)).perform(scrollTo(), click())
            onView(withId(R.id.reminder_date_days_before_chip)).perform(scrollTo(), click())
            onView(withId(R.id.reminder_days_before_input)).perform(replaceText("3"))
            onView(withText(R.string.confirm)).perform(click())

            scenario.onActivity { activity ->
                val summary = activity.findViewById<TextView>(R.id.reminder_summary).text.toString()
                assertTrue(summary, summary.contains("不会补发"))
            }

            onView(withId(R.id.edit_task_root)).perform(scrollToBottom())
            dismissKeyboard(scenario)
            onView(withId(R.id.save_button)).perform(click())
            val task = awaitTask(title)
            assertEquals(today.minusDays(3), task.reminderDate)
            assertEquals(TaskRecurrence.DAILY, task.recurrence)
        } finally {
            scenario.close()
        }
    }

    /** 钟面模式下顶部时/分是真实控件，确认不是只有输入框。 */
    private fun assertPickerShows(hour: Int, minute: Int) {
        onView(isAssignableFrom(TimePicker::class.java)).check { view, _ ->
            val picker = view as TimePicker
            val hours = picker.findViewById<TextView>(
                picker.resources.getIdentifier("hours", "id", "android"),
            )
            val minutes = picker.findViewById<TextView>(
                picker.resources.getIdentifier("minutes", "id", "android"),
            )
            assertNotNull("钟面缺少时针控件", hours)
            assertNotNull("钟面缺少分针控件", minutes)
            assertEquals("%02d".format(hour), hours.text.toString())
            assertEquals("%02d".format(minute), minutes.text.toString())
        }
    }

    private fun setExactAlarmPermission(allowed: Boolean) {
        val mode = if (allowed) "allow" else "default"
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("appops set ${app.packageName} SCHEDULE_EXACT_ALARM $mode")
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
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
                val adapterReady =
                    activity.findViewById<AutoCompleteTextView>(R.id.category_input).adapter != null
                val titleReady = expectedTitle == null ||
                    activity.findViewById<EditText>(R.id.title_input)
                        .text.toString() == expectedTitle
                ready = adapterReady && titleReady
            }
            if (ready) return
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



    private fun dismissKeyboard(scenario: ActivityScenario<EditTaskActivity>) {
        closeSoftKeyboard()
        scenario.onActivity { activity ->
            activity.currentFocus?.clearFocus()
            val inputMethodManager =
                activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            inputMethodManager.hideSoftInputFromWindow(
                activity.window.decorView.windowToken,
                0,
            )
        }
        Thread.sleep(250)
    }

    private fun scrollToBottom(): ViewAction = object : ViewAction {
        override fun getConstraints() = isAssignableFrom(ScrollView::class.java)

        override fun getDescription(): String = "滚动编辑页到底部"

        override fun perform(uiController: UiController, view: View) {
            (view as ScrollView).fullScroll(View.FOCUS_DOWN)
            uiController.loopMainThreadUntilIdle()
        }
    }

    private fun setClockTime(hour: Int, minute: Int): ViewAction = object : ViewAction {
        override fun getConstraints() = allOf(
            isDisplayed(),
            isAssignableFrom(TimePicker::class.java),
        )

        override fun getDescription(): String = "将钟面时间设为 %02d:%02d".format(hour, minute)

        override fun perform(uiController: UiController, view: View) {
            val picker = view as TimePicker
            picker.setHour(hour)
            picker.setMinute(minute)
            uiController.loopMainThreadUntilIdle()
        }
    }
}
