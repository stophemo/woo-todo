package com.wootodo.ui

import android.content.Context
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wootodo.R
import com.wootodo.domain.Task
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TaskRowContractInstrumentedTest {
    // 行布局引用了应用主题里的 ?attr/selectableItemBackground，用默认平台主题
    // 会在 inflation 阶段抛 UnsupportedOperationException，因此这里显式套用应用主题。
    private val context: Context
        get() = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_WooTodo,
        )

    @Test
    fun `每一行都提供更多操作入口而不是常驻Pass按钮`() {
        val row = bindRow(task(status = TaskStatus.PENDING))

        assertNotNull(row.findViewById<View>(R.id.task_actions))
        assertNotNull(row.findViewById<View>(R.id.task_check))
    }

    @Test
    fun `Pass任务隐藏复选框避免误认为可勾选`() {
        val row = bindRow(task(status = TaskStatus.PASS))

        assertEquals(View.INVISIBLE, row.findViewById<CheckBox>(R.id.task_check).visibility)
    }

    @Test
    fun `任意状态的行都能打开详情`() {
        TaskStatus.entries.forEach { status ->
            var opened: String? = null
            val row = bindRow(task(status = status), onEdit = { opened = it.id })

            row.findViewById<View>(R.id.task_row).performClick()

            assertEquals("点击 $status 行应打开详情", "task-$status", opened)
        }
    }

    @Test
    fun `重复任务行使用 v3 规则文案`() {
        val task = task(status = TaskStatus.PENDING).copy(
            recurrence = TaskRecurrence.DAILY,
            scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
            repeatEveryDays = 1,
            repeatRule = "W:2:13",
        )

        val meta = bindRow(task).findViewById<TextView>(R.id.task_status).text.toString()
        assertTrue(meta, meta.contains("每 2 周 周一、周三"))
    }

    @Test
    fun `提醒行同时显示日期和时间`() {
        val row = bindRow(
            task(status = TaskStatus.PENDING).copy(
                reminderDate = LocalDate.of(2026, 7, 14),
                reminderTime = LocalTime.of(9, 30),
            ),
        )

        val meta = row.findViewById<TextView>(R.id.task_status).text.toString()
        assertTrue(meta, meta.contains("7月14日"))
        assertTrue(meta, meta.contains("09:30"))
    }

    @Test
    fun `点击复选框按状态分发完成或撤销`() {
        val pending = mutableListOf<TaskStatus>()
        bindRow(task(status = TaskStatus.PENDING), onCheck = { pending += it.status })
            .findViewById<CheckBox>(R.id.task_check)
            .performClick()
        assertEquals(listOf(TaskStatus.PENDING), pending)

        val completed = mutableListOf<TaskStatus>()
        bindRow(task(status = TaskStatus.COMPLETED), onCheck = { completed += it.status })
            .findViewById<CheckBox>(R.id.task_check)
            .performClick()
        assertEquals(listOf(TaskStatus.COMPLETED), completed)

        val passed = mutableListOf<TaskStatus>()
        bindRow(task(status = TaskStatus.PASS), onCheck = { passed += it.status })
            .findViewById<CheckBox>(R.id.task_check)
            .performClick()
        assertTrue(passed.isEmpty())
    }

    private fun bindRow(
        task: Task,
        onCheck: (Task) -> Unit = {},
        onEdit: (Task) -> Unit = {},
    ): View {
        val adapter = TaskAdapter(
            context = context,
            onCheck = onCheck,
            onMenu = { _, _ -> },
            onEdit = onEdit,
        )
        adapter.submitSections(
            sections = listOf(TaskListSection(TaskSectionKind.TODAY, listOf(task))),
            categories = listOf(com.wootodo.domain.TaskCategory("main", "主线", 0)),
        )
        val parent = FrameLayout(context)
        val rowIndex = (0 until adapter.itemCount).first {
            adapter.getItemViewType(it) == 1
        }
        val holder = adapter.onCreateViewHolder(parent, 1)
        adapter.onBindViewHolder(holder, rowIndex)
        return holder.itemView
    }

    private fun task(status: TaskStatus): Task = Task(
        id = "task-$status",
        seriesId = "series-$status",
        title = "写周报",
        categoryId = "main",
        startDate = LocalDate.of(2026, 7, 15),
        endDate = LocalDate.of(2026, 7, 15),
        status = status,
        sortOrder = 0,
        createdAt = 0,
        updatedAt = 0,
        settledAt = null,
    )
}
