package com.wootodo.ui

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.AutoCompleteTextView
import android.widget.Button
import android.widget.DatePicker
import android.widget.EditText
import android.widget.TimePicker
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onIdle
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wootodo.R
import com.wootodo.TestWooTodoApplication
import com.wootodo.domain.Task
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskDraft
import com.wootodo.domain.TaskStatus
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    }

    @After
    fun closeDatabase() {
        app.resetDatabase()
    }

    @Test
    fun `先开启提醒再选择未来任务日期时提醒跟随任务日期`() {
        val today = TaskDateRules.today()
        val future = today.plusDays(3)
        val title = "跟随任务日期"
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            scenario.onActivity { activity ->
                activity.findViewById<SwitchCompat>(R.id.reminder_switch).performClick()
                activity.findViewById<SwitchCompat>(R.id.date_range_switch).performClick()
            }
            scenario.onActivity { activity ->
                val text = activity.findViewById<Button>(R.id.reminder_date_button).text.toString()
                assertTrue(text, text.contains(ReminderDateRules.formatDate(today, today)))
            }

            onIdle()
            scenario.onActivity { activity ->
                val picker = activity.findViewById<TimePicker>(R.id.reminder_time_picker)
                val inputs = picker.editTexts().filter { it.isShown }
                assertEquals(2, inputs.size)
                inputs[0].requestFocus()
                inputs[0].setText("10")
                inputs[1].requestFocus()
                inputs[1].setText("45")
            }

            scenario.onActivity { activity ->
                activity.findViewById<Button>(R.id.start_date_button).performClick()
            }
            onView(isAssignableFrom(DatePicker::class.java)).perform(setDate(future))
            onView(withText(android.R.string.ok)).perform(click())

            scenario.onActivity { activity ->
                val text = activity.findViewById<Button>(R.id.reminder_date_button).text.toString()
                assertTrue(text, text.contains(ReminderDateRules.formatDate(future, today)))
                activity.findViewById<EditText>(R.id.title_input).setText(title)
                activity.findViewById<Button>(R.id.save_button).performClick()
            }

            val task = awaitTask(title)
            assertEquals(future, task.startDate)
            assertEquals(future, task.endDate)
            assertNull(task.reminderDate)
            assertEquals(LocalTime.of(10, 45), task.reminderTime)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旋转后保留键盘输入的提醒时间`() {
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            scenario.onActivity { activity ->
                activity.findViewById<SwitchCompat>(R.id.reminder_switch).performClick()
            }
            onIdle()
            scenario.onActivity { activity ->
                val picker = activity.findViewById<TimePicker>(R.id.reminder_time_picker)
                val inputs = picker.editTexts().filter { it.isShown }
                assertEquals(2, inputs.size)
                inputs[0].requestFocus()
                inputs[0].setText("10")
                inputs[1].requestFocus()
                inputs[1].setText("45")
            }

            scenario.recreate()
            awaitReady(scenario)
            onIdle()

            scenario.onActivity { activity ->
                assertTrue(activity.findViewById<SwitchCompat>(R.id.reminder_switch).isChecked)
                val picker = activity.findViewById<TimePicker>(R.id.reminder_time_picker)
                assertEquals(10, picker.hour)
                assertEquals(45, picker.minute)
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `键盘输入的提醒时间保存为十点四十五`() {
        val title = "键盘时间保存"
        val today = TaskDateRules.today()
        val scenario = launch(null)
        try {
            awaitReady(scenario)
            scenario.onActivity { activity ->
                activity.findViewById<SwitchCompat>(R.id.reminder_switch).performClick()
            }
            onIdle()
            scenario.onActivity { activity ->
                val picker = activity.findViewById<TimePicker>(R.id.reminder_time_picker)
                val inputs = picker.editTexts().filter { it.isShown }
                assertEquals(2, inputs.size)
                inputs[0].requestFocus()
                inputs[0].setText("10")
                inputs[1].requestFocus()
                inputs[1].setText("45")
                activity.findViewById<EditText>(R.id.title_input).setText(title)
                activity.findViewById<Button>(R.id.save_button).performClick()
            }

            val task = awaitTask(title)
            assertEquals(LocalTime.of(10, 45), task.reminderTime)
            assertEquals(today, task.reminderDate)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `已完成任务的提醒开关保持禁用`() {
        val title = "已完成的提醒任务"
        val id = runBlocking {
            val id = app.taskRepository.create(
                TaskDraft(
                    title = title,
                    startDate = TaskDateRules.today(),
                    reminderTime = LocalTime.of(9, 30),
                ),
            )
            app.taskRepository.settle(id, TaskStatus.COMPLETED)
            id
        }
        val scenario = launch(id)
        try {
            awaitReady(scenario, title)
            scenario.onActivity { activity ->
                assertFalse(activity.findViewById<SwitchCompat>(R.id.reminder_switch).isEnabled)
                assertFalse(activity.findViewById<Button>(R.id.reminder_date_button).isEnabled)
                assertFalse(activity.findViewById<TimePicker>(R.id.reminder_time_picker).isEnabled)
                assertFalse(activity.findViewById<Button>(R.id.save_button).isVisible)
                assertTrue(activity.findViewById<View>(R.id.settled_notice).isVisible)
            }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `旧任务已有过去提醒日期时只改标题仍可保存`() {
        val today = TaskDateRules.today()
        val title = "只改标题"
        val originalReminderDate = today.minusDays(2)
        val id = runBlocking {
            app.taskRepository.create(
                TaskDraft(
                    title = "旧标题",
                    startDate = today.minusDays(3),
                    reminderDate = originalReminderDate,
                    reminderTime = LocalTime.of(8, 15),
                ),
            )
        }
        val scenario = launch(id)
        try {
            awaitReady(scenario, "旧标题")
            scenario.onActivity { activity ->
                activity.findViewById<EditText>(R.id.title_input).setText(title)
                activity.findViewById<Button>(R.id.save_button).performClick()
            }

            val task = awaitTask(id) { it.title == title }
            assertEquals(originalReminderDate, task.reminderDate)
            assertEquals(LocalTime.of(8, 15), task.reminderTime)
        } finally {
            scenario.close()
        }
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

        override fun getDescription(): String = "将日期选择器设为 ${date}"

        override fun perform(uiController: UiController, view: View) {
            val picker = view as DatePicker
            picker.updateDate(date.year, date.monthValue - 1, date.dayOfMonth)
            uiController.loopMainThreadUntilIdle()
        }
    }

    private fun ViewGroup.editTexts(): List<EditText> = buildList {
        for (index in 0 until childCount) {
            when (val child = getChildAt(index)) {
                is EditText -> add(child)
                is ViewGroup -> addAll(child.editTexts())
            }
        }
    }
}
