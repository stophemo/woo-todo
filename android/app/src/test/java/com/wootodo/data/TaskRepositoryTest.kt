package com.wootodo.data

import com.wootodo.domain.CategoryInputResult
import com.wootodo.domain.Task
import com.wootodo.domain.TaskCategories
import com.wootodo.domain.TaskCategory
import com.wootodo.domain.TaskDraft
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import com.wootodo.reminder.DailyDigestText
import com.wootodo.reminder.TaskReminderPolicy
import com.wootodo.ui.toRestoreDraft
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskRepositoryTest {
    private val date = LocalDate.of(2026, 7, 15)
    private val store = FakeTaskStore()
    private val ids = ArrayDeque((1..20).map { "task-$it" })
    private val repository = TaskRepository(
        store = store,
        clock = Clock.fixed(Instant.parse("2026-07-15T04:00:00Z"), ZoneId.of("Asia/Shanghai")),
        idFactory = { ids.removeFirst() },
    )

    @Test
    fun `创建无日期任务默认未分类并清理标题`() = runBlocking {
        val id = repository.create(TaskDraft(title = "  写周报  "))

        val task = repository.get(id)!!
        assertEquals("写周报", task.title)
        assertEquals(TaskCategories.INBOX_ID, task.categoryId)
        assertNull(task.startDate)
        assertNull(task.endDate)
        assertEquals(0, task.sortOrder)
    }

    @Test
    fun `默认只有未分类类型`() = runBlocking {
        assertEquals(
            listOf(TaskCategories.INBOX_ID),
            repository.allCategories().map(TaskCategory::id),
        )
    }

    @Test
    fun `任务日期必填且结束日期可选`() = runBlocking {
        val work = repository.addCategory("整理")!!
        val id = repository.create(
            TaskDraft(
                title = "整理方案",
                categoryId = work.id,
                startDate = date,
                endDate = date.plusDays(2),
            ),
        )

        val task = repository.get(id)!!
        assertEquals(work.id, task.categoryId)
        assertEquals(date, task.startDate)
        assertEquals(date.plusDays(2), task.endDate)

        val singleDay = repository.create(
            TaskDraft(title = "单日任务", startDate = date),
        )
        val single = repository.get(singleDay)!!
        assertEquals(date, single.startDate)
        assertEquals(date, single.endDate)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(
                    TaskDraft(
                        title = "错误范围",
                        startDate = date.plusDays(1),
                        endDate = date,
                    ),
                )
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(
                    TaskDraft(title = "只有结束日期", endDate = date),
                )
            }
        }
        Unit
    }

    @Test
    fun `新版日程开始日期必填且结束日期可为空`() = runBlocking {
        val id = repository.create(
            TaskDraft(
                title = "无限日程",
                startDate = date,
                endDate = null,
                scheduleVersion = TaskScheduleRules.VERSION,
            ),
        )
        val task = repository.get(id)!!
        assertEquals(date, task.startDate)
        assertNull(task.endDate)
        assertEquals(TaskScheduleRules.VERSION, task.scheduleVersion)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(
                    TaskDraft(
                        title = "缺少开始",
                        startDate = null,
                        endDate = date,
                        scheduleVersion = TaskScheduleRules.VERSION,
                    ),
                )
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(
                    TaskDraft(
                        title = "倒置截止",
                        startDate = date.plusDays(1),
                        endDate = date,
                        scheduleVersion = TaskScheduleRules.VERSION,
                    ),
                )
            }
        }
        Unit
    }

    @Test
    fun `新版日程校验重复间隔与提醒开关`() = runBlocking {
        val reminderTime = LocalTime.of(9, 0)
        val id = repository.create(
            TaskDraft(
                title = "每周重复",
                startDate = date,
                endDate = null,
                recurrence = TaskRecurrence.DAILY,
                scheduleVersion = TaskScheduleRules.VERSION,
                repeatEveryDays = 7,
                alarmEnabled = true,
                reminderTime = reminderTime,
            ),
        )
        val task = repository.get(id)!!
        assertEquals(7, task.repeatEveryDays)
        assertTrue(task.alarmEnabled)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(
                    TaskDraft(
                        title = "非法间隔",
                        startDate = date,
                        recurrence = TaskRecurrence.DAILY,
                        scheduleVersion = TaskScheduleRules.VERSION,
                        repeatEveryDays = 2,
                    ),
                )
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(
                    TaskDraft(
                        title = "提醒缺少时间",
                        startDate = date,
                        scheduleVersion = TaskScheduleRules.VERSION,
                        alarmEnabled = true,
                    ),
                )
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(
                    TaskDraft(
                        title = "一次性多天重复",
                        startDate = date,
                        scheduleVersion = TaskScheduleRules.VERSION,
                        repeatEveryDays = 7,
                    ),
                )
            }
        }
        Unit
    }

    @Test
    fun `v3日程保存重复规则与提醒方式并拒绝非法组合`() = runBlocking {
        val reminderTime = LocalTime.of(9, 0)
        val id = repository.create(
            TaskDraft(
                title = "工作日重复",
                startDate = date,
                recurrence = TaskRecurrence.DAILY,
                scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                reminderTime = reminderTime,
                repeatRule = "CN_WORKDAY",
                reminderMode = "vibrate",
            ),
        )
        val task = repository.get(id)!!
        assertEquals(TaskScheduleRules.ADVANCED_VERSION, task.scheduleVersion)
        assertEquals(1, task.repeatEveryDays)
        assertEquals("CN_WORKDAY", task.repeatRule)
        assertEquals("vibrate", task.reminderMode)
        assertFalse(task.alarmEnabled)

        assertTrue(
            repository.update(
                id,
                TaskDraft(
                    title = "工作日重复",
                    startDate = date,
                    recurrence = TaskRecurrence.DAILY,
                    scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                    reminderTime = reminderTime,
                    repeatRule = "W:2:135",
                    reminderMode = "silent",
                ),
            ),
        )
        assertEquals("W:2:135", repository.get(id)!!.repeatRule)
        assertEquals("silent", repository.get(id)!!.reminderMode)

        val invalidDrafts = listOf(
            TaskDraft(
                title = "缺少规则",
                startDate = date,
                recurrence = TaskRecurrence.DAILY,
                scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
            ),
            TaskDraft(
                title = "一次性带规则",
                startDate = date,
                scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                repeatRule = "D:2",
            ),
            TaskDraft(
                title = "规则无效",
                startDate = date,
                recurrence = TaskRecurrence.DAILY,
                scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                repeatRule = "W:1:21",
            ),
            TaskDraft(
                title = "提醒方式缺少时间",
                startDate = date,
                scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                reminderMode = "sound",
            ),
            TaskDraft(
                title = "旧提醒开关",
                startDate = date,
                scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                reminderTime = reminderTime,
                alarmEnabled = true,
            ),
            TaskDraft(
                title = "多天间隔",
                startDate = date,
                recurrence = TaskRecurrence.DAILY,
                scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                repeatEveryDays = 7,
                repeatRule = "D:7",
            ),
            TaskDraft(
                title = "提醒方式非法",
                startDate = date,
                scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                reminderTime = reminderTime,
                reminderMode = "loud",
            ),
        )
        invalidDrafts.forEach { draft ->
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { repository.create(draft) }
            }
        }
        Unit
    }

    @Test
    fun `无日期任务可设置显式提醒日期和时间`() = runBlocking {
        val reminderDate = date.plusDays(3)
        val reminderTime = LocalTime.of(9, 30)
        val id = repository.create(
            TaskDraft(
                title = "无日期提醒",
                reminderDate = reminderDate,
                reminderTime = reminderTime,
            ),
        )

        val task = repository.get(id)!!
        assertNull(task.startDate)
        assertNull(task.endDate)
        assertEquals(reminderDate, task.reminderDate)
        assertEquals(reminderTime, task.reminderTime)

        assertTrue(
            repository.update(
                id,
                TaskDraft(
                    title = "改期提醒",
                    reminderDate = reminderDate.plusDays(1),
                    reminderTime = LocalTime.of(8, 0),
                ),
            ),
        )
        val updated = repository.get(id)!!
        assertEquals(reminderDate.plusDays(1), updated.reminderDate)
        assertEquals(LocalTime.of(8, 0), updated.reminderTime)
    }

    @Test
    fun `旧任务提醒时间继续使用任务日期而不写显式日期`() = runBlocking {
        val id = repository.create(
            TaskDraft(
                title = "旧提醒",
                startDate = date,
                reminderTime = LocalTime.of(18, 0),
            ),
        )

        val task = repository.get(id)!!
        assertEquals(date, task.startDate)
        assertNull(task.reminderDate)
        assertEquals(LocalTime.of(18, 0), task.reminderTime)
    }

    @Test
    fun `提醒日期与时间必须成对且无日期任务需要显式日期`() = runBlocking {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(
                    TaskDraft(
                        title = "缺时间",
                        reminderDate = date.plusDays(1),
                    ),
                )
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(
                    TaskDraft(
                        title = "缺日期",
                        reminderTime = LocalTime.of(9, 0),
                    ),
                )
            }
        }

        val id = repository.create(
            TaskDraft(
                title = "有效提醒",
                startDate = date,
                reminderDate = date.plusDays(1),
                reminderTime = LocalTime.of(9, 0),
            ),
        )
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.update(
                    id,
                    TaskDraft(
                        title = "更新缺时间",
                        startDate = date,
                        reminderDate = date.plusDays(2),
                    ),
                )
            }
        }
        Unit
    }

    @Test
    fun `标题上限按Unicode code point计算`() = runBlocking {
        val valid = "😀".repeat(120)
        val id = repository.create(TaskDraft(title = valid))
        assertEquals(valid, repository.get(id)?.title)

        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repository.create(TaskDraft(title = "😀".repeat(121)))
            }
        }
        Unit
    }

    @Test
    fun `完成撤销和放弃的状态规则`() = runBlocking {
        val id = repository.create(TaskDraft(title = "状态测试"))

        assertTrue(repository.toggleCompletion(id))
        assertEquals(TaskStatus.COMPLETED, repository.get(id)?.status)
        assertTrue(repository.toggleCompletion(id))
        assertEquals(TaskStatus.PENDING, repository.get(id)?.status)

        assertTrue(repository.settle(id, TaskStatus.PASS))
        assertEquals(TaskStatus.PASS, repository.get(id)?.status)
        assertFalse(repository.reopen(id))
    }

    @Test
    fun `删除后可恢复为新任务并保留原字段`() = runBlocking {
        val id = repository.create(
            TaskDraft(
                title = "误删任务",
                startDate = date,
                endDate = date.plusDays(1),
                reminderDate = date.plusDays(1),
                reminderTime = LocalTime.of(9, 30),
            ),
        )
        val original = repository.get(id)!!

        assertTrue(repository.delete(id))
        assertNull(repository.get(id))
        val trash = repository.trashTasks()
        assertEquals(1, trash.size)
        assertEquals("误删任务", trash.first().task.title)
        assertEquals(date, trash.first().task.startDate)

        assertTrue(repository.restoreTrash(id))
        assertFalse(repository.restoreTrash(id))
        assertTrue(repository.trashTasks().isEmpty())
        val restored = repository.allTasks().single()
        assertNotEquals(id, restored.id)
        assertEquals(original.seriesId, restored.seriesId)
        assertEquals(original.title, restored.title)
        assertEquals(original.startDate, restored.startDate)
        assertEquals(original.endDate, restored.endDate)
        assertEquals(original.reminderDate, restored.reminderDate)
        assertEquals(original.reminderTime, restored.reminderTime)
        assertEquals(TaskStatus.PENDING, restored.status)
        assertNull(repository.get(id))
    }

    @Test
    fun `清空最近删除不会影响已删除任务`() = runBlocking {
        val id = repository.create(TaskDraft(title = "只清副本"))
        assertTrue(repository.delete(id))
        assertEquals(1, repository.removeTrash())
        assertTrue(repository.trashTasks().isEmpty())
        assertFalse(repository.restoreTrash(id))
    }

    @Test
    fun `只有待办任务可以删除`() = runBlocking {
        val pending = repository.create(TaskDraft(title = "待删除"))
        assertTrue(repository.delete(pending))
        assertNull(repository.get(pending))

        val completed = repository.create(TaskDraft(title = "已完成"))
        repository.settle(completed, TaskStatus.COMPLETED)
        assertFalse(repository.delete(completed))
    }

    @Test
    fun `今日任务包含逾期覆盖今天无日期和今天结算`() = runBlocking {
        val overdue = repository.create(
            TaskDraft(title = "逾期", startDate = date.minusDays(2), endDate = date.minusDays(1)),
        )
        val active = repository.create(
            TaskDraft(title = "进行中", startDate = date.minusDays(1), endDate = date.plusDays(1)),
        )
        val undated = repository.create(TaskDraft(title = "无日期"))
        val future = repository.create(
            TaskDraft(title = "未来", startDate = date.plusDays(2), endDate = date.plusDays(3)),
        )
        val settledToday = repository.create(TaskDraft(title = "今天完成"))
        repository.settle(settledToday, TaskStatus.COMPLETED)
        val settledYesterday = repository.create(TaskDraft(title = "昨天完成"))
        store.items.value = store.items.value.map { task ->
            if (task.id == settledYesterday) {
                task.copy(
                    status = TaskStatus.COMPLETED,
                    settledAt = date.minusDays(1).atTime(10, 0)
                        .atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli(),
                )
            } else {
                task
            }
        }

        val ids = repository.tasksForToday(date).map(Task::id).toSet()
        assertEquals(setOf(overdue, active, undated, settledToday), ids)
        assertFalse(future in ids)
        assertFalse(settledYesterday in ids)
    }

    @Test
    fun `长日期范围内已完成的每日任务在明日恢复下一期`() = runBlocking {
        val completed = repository.create(
            TaskDraft("检查库存", startDate = date.minusDays(10), endDate = date.plusYears(3), recurrence = TaskRecurrence.DAILY),
        )
        repository.settle(completed, TaskStatus.COMPLETED)
        repository.create(
            TaskDraft("整理报表", startDate = date.minusDays(7), endDate = date.plusYears(6), recurrence = TaskRecurrence.DAILY),
        )
        for (targetDate in listOf(date.plusDays(1), date.plusDays(2))) {
            val summary = DailyDigestText.summary(repository.previewTasksOn(targetDate), targetDate)
            // 完成本期不结束系列：长区间每日任务会恢复下一期，但不补造中间历史。
            assertEquals(setOf("检查库存", "整理报表"), summary.titles.toSet())
            assertEquals(2, summary.count)
        }
    }

    @Test
    fun `明日预览只汇总真实下一条且重复预览不结算今天`() = runBlocking {
        val time = LocalTime.of(19, 0)
        val id = repository.create(
            TaskDraft("整理报表", startDate = date, reminderTime = time, recurrence = TaskRecurrence.DAILY),
        )
        val tomorrow = date.plusDays(1)
        suspend fun preview() = repository.previewTasksOn(tomorrow)
        val initial = repository.allTasks()
        val pendingPreview = preview()
        assertEquals(listOf("整理报表"), DailyDigestText.summary(pendingPreview, tomorrow).titles)
        val next = pendingPreview.single { it.status == TaskStatus.PENDING }
        assertEquals(tomorrow, next.startDate)
        assertEquals(
            tomorrow.atTime(time).atZone(ZoneId.of("Asia/Shanghai")).toInstant(),
            TaskReminderPolicy.triggerAt(next),
        )
        assertEquals(pendingPreview, preview())
        assertEquals(initial, repository.allTasks())

        repository.settle(id, TaskStatus.COMPLETED)
        assertEquals(listOf("整理报表"), DailyDigestText.summary(preview(), tomorrow).titles)
        repository.settleRecurringTasks(tomorrow)
        assertEquals(listOf("整理报表"), DailyDigestText.summary(preview(), tomorrow).titles)
        assertTrue(repository.delete(next.id))
        for (day in listOf(tomorrow, tomorrow.plusDays(1))) {
            assertEquals(0, DailyDigestText.summary(repository.previewTasksOn(day), day).count)
        }
    }

    @Test
    fun `统计某天任务数包含覆盖当天和当天开始`() = runBlocking {
        repository.create(TaskDraft(title = "覆盖", startDate = date.minusDays(1), endDate = date))
        repository.create(TaskDraft(title = "当天开始", startDate = date, endDate = date.plusDays(2)))
        repository.create(TaskDraft(title = "未来", startDate = date.plusDays(1), endDate = date.plusDays(1)))

        assertEquals(2, repository.countTasksForDay(date))
    }

    @Test
    fun `分类新增改名删除与重分配`() = runBlocking {
        val work = repository.addCategory("工作")!!
        assertEquals("工作", work.name)
        assertTrue(repository.renameCategory(work.id, "工作项目"))
        assertEquals("工作项目", repository.allCategories().first { it.id == work.id }.name)

        val taskId = repository.create(TaskDraft(title = "归入工作", categoryId = work.id))
        assertTrue(repository.deleteCategory(work.id))
        assertEquals(TaskCategories.INBOX_ID, repository.get(taskId)?.categoryId)
        assertFalse(repository.deleteCategory(TaskCategories.INBOX_ID))
    }

    @Test
    fun `分类最多三十二个且名称不能重复`() = runBlocking {
        assertEquals(1, repository.allCategories().size)
        repeat(31) { index ->
            assertTrue(repository.addCategory("自定义$index") != null)
        }
        assertEquals(32, repository.allCategories().size)
        assertNull(repository.addCategory("第三十三个"))
        assertNull(repository.addCategory("自定义0"))
    }

    @Test
    fun `标签输入留空匹配已有或自动新建`() = runBlocking {
        val work = repository.addCategory("工作")!!

        val matched = repository.resolveCategoryInput("  工作 ")
        assertEquals(work.id, (matched as CategoryInputResult.Selected).category.id)

        val none = repository.resolveCategoryInput("   ")
        assertEquals(
            TaskCategories.INBOX_ID,
            (none as CategoryInputResult.Selected).category.id,
        )

        val created = repository.resolveCategoryInput("学习")
        val category = (created as CategoryInputResult.Selected).category
        assertEquals("学习", category.name)
        assertTrue(repository.allCategories().any { it.id == category.id })
    }

    @Test
    fun `标签输入匹配忽略大小写`() = runBlocking {
        val work = repository.addCategory("Work")!!

        val matched = repository.resolveCategoryInput("work")

        assertEquals(work.id, (matched as CategoryInputResult.Selected).category.id)
        assertEquals(2, repository.allCategories().size)
    }

    @Test
    fun `标签输入校验名称和数量上限`() = runBlocking {
        assertEquals(
            CategoryInputResult.InvalidName,
            repository.resolveCategoryInput("字".repeat(13)),
        )

        repeat(31) { index ->
            assertTrue(repository.addCategory("标签$index") != null)
        }
        assertEquals(
            CategoryInputResult.LimitReached,
            repository.resolveCategoryInput("新标签"),
        )
    }

    @Test
    fun `标签可以整体重排并持久化优先级`() = runBlocking {
        val work = repository.addCategory("工作")!!
        val life = repository.addCategory("生活")!!
        assertEquals(
            listOf(TaskCategories.INBOX_ID, work.id, life.id),
            repository.allCategories().map(TaskCategory::id),
        )

        assertTrue(repository.reorderCategories(listOf(life.id, work.id, TaskCategories.INBOX_ID)))
        assertEquals(
            listOf(life.id, work.id, TaskCategories.INBOX_ID),
            repository.allCategories().map(TaskCategory::id),
        )
    }

    @Test
    fun `标签重排拒绝缺失或多余的 ID`() = runBlocking {
        val work = repository.addCategory("工作")!!
        val life = repository.addCategory("生活")!!

        assertFalse(repository.reorderCategories(listOf(work.id, life.id)))
        assertFalse(
            repository.reorderCategories(
                listOf(TaskCategories.INBOX_ID, work.id, life.id, "missing"),
            ),
        )
        assertEquals(
            listOf(TaskCategories.INBOX_ID, work.id, life.id),
            repository.allCategories().map(TaskCategory::id),
        )
    }

    @Test
    fun `标签重排顺序未变化时不写入`() = runBlocking {
        val work = repository.addCategory("工作")!!
        val life = repository.addCategory("生活")!!

        assertFalse(
            repository.reorderCategories(
                listOf(TaskCategories.INBOX_ID, work.id, life.id),
            ),
        )
    }

    @Test
    fun `撤销删除恢复原分类和日期`() = runBlocking {
        val side = repository.addCategory("支线")!!
        val id = repository.create(
            TaskDraft(
                title = "恢复任务",
                categoryId = side.id,
                startDate = date,
                endDate = date.plusDays(2),
                reminderDate = date.minusDays(1),
                reminderTime = LocalTime.of(8, 15),
            ),
        )
        val original = repository.get(id)!!
        assertTrue(repository.delete(id))

        val restored = repository.create(original.toRestoreDraft())
        val task = repository.get(restored)!!
        assertEquals(side.id, task.categoryId)
        assertEquals(date, task.startDate)
        assertEquals(date.plusDays(2), task.endDate)
        assertEquals(date.minusDays(1), task.reminderDate)
        assertEquals(LocalTime.of(8, 15), task.reminderTime)
        assertEquals(original.sortOrder, task.sortOrder)
    }

    @Test
    fun `提醒调度快照同时返回真实任务和删除标记`() = runBlocking {
        val kept = repository.create(
            TaskDraft(
                title = "保留",
                startDate = date,
                endDate = date,
                recurrence = TaskRecurrence.DAILY,
            ),
        )
        val deleted = repository.create(
            TaskDraft(
                title = "删除",
                startDate = date,
                endDate = date,
                recurrence = TaskRecurrence.DAILY,
            ),
        )
        assertTrue(repository.delete(deleted))

        val snapshot = repository.scheduleSnapshot()

        assertEquals(listOf(kept), snapshot.tasks.map(Task::id))
        assertEquals(setOf(deleted.lowercase()), snapshot.deletedTaskIds)
    }
}

private class FakeTaskStore : TaskStore {
    val items = MutableStateFlow<List<TaskEntity>>(emptyList())
    val trash = MutableStateFlow<List<TrashedTaskEntity>>(emptyList())
    val categories = MutableStateFlow(TaskCategories.defaults)
    private val deletedIds = mutableSetOf<String>()

    override fun observeAll(): Flow<List<TaskEntity>> = items

    override suspend fun getAll(): List<TaskEntity> = items.value

    override fun observeCategories(): Flow<List<TaskCategory>> = categories

    override suspend fun getCategories(): List<TaskCategory> = categories.value

    override suspend fun replaceCategories(
        categories: List<TaskCategory>,
        updatedAt: Long,
    ) {
        this.categories.value = categories
    }

    override suspend fun getById(id: String): TaskEntity? = items.value.firstOrNull { it.id == id }

    override suspend fun insert(task: TaskEntity) {
        check(items.value.none { it.id == task.id })
        items.value = items.value + task
    }

    override suspend fun update(task: TaskEntity): Boolean {
        if (items.value.none { it.id == task.id }) return false
        items.value = items.value.map { if (it.id == task.id) task else it }
        return true
    }

    override suspend fun deletePending(id: String, deletedAt: Long): Boolean {
        val task = getById(id) ?: return false
        if (task.status != TaskStatus.PENDING) return false
        deletedIds += task.id.lowercase()
        trash.value = trash.value + TrashedTaskEntity(task, deletedAt)
        items.value = items.value.filterNot { it.id == id }
        return true
    }

    override suspend fun deletedTaskIds(): Set<String> = deletedIds.toSet()

    override suspend fun applyRecurringSettlement(updated: List<TaskEntity>, created: List<TaskEntity>): Boolean {
        updated.forEach { update(it) }
        created.forEach { insert(it) }
        return updated.isNotEmpty() || created.isNotEmpty()
    }

    override suspend fun getTrash(): List<TrashedTaskEntity> = trash.value

    override suspend fun restoreTrash(
        id: String,
        restoredAt: Long,
        idFactory: () -> String,
    ): String? {
        val trashed = trash.value.firstOrNull { it.task.id == id } ?: return null
        val newId = idFactory()
        val restored = trashed.task.copy(
            id = newId,
            status = TaskStatus.PENDING,
            settledAt = null,
            updatedAt = restoredAt,
        )
        trash.value = trash.value.filterNot { it.task.id == id }
        items.value = items.value + restored
        return newId
    }

    override suspend fun removeTrash(ids: Set<String>?): Int {
        if (ids?.isEmpty() == true) return 0
        val before = trash.value.size
        trash.value = trash.value.filterNot { ids == null || it.task.id in ids }
        return before - trash.value.size
    }

    override suspend fun deleteSettled(ids: Set<String>?, deletedAt: Long): Int {
        if (ids?.isEmpty() == true) return 0
        val before = items.value.size
        items.value = items.value.filterNot { task ->
            task.status != TaskStatus.PENDING && (ids == null || task.id in ids)
        }
        return before - items.value.size
    }

    override suspend fun settle(id: String, status: TaskStatus, settledAt: Long): Boolean {
        val current = getById(id) ?: return false
        if (current.status != TaskStatus.PENDING) return false
        items.value = items.value.map { task ->
            if (task.id == id) {
                task.copy(status = status, settledAt = settledAt, updatedAt = settledAt)
            } else {
                task
            }
        }
        return true
    }

    override suspend fun reopenCompleted(id: String, updatedAt: Long): Boolean {
        val current = getById(id) ?: return false
        if (current.status != TaskStatus.COMPLETED) return false
        items.value = items.value.map { task ->
            if (task.id == id) {
                task.copy(status = TaskStatus.PENDING, settledAt = null, updatedAt = updatedAt)
            } else {
                task
            }
        }
        return true
    }

    override suspend fun reassignPendingCategory(
        from: String,
        to: String,
        updatedAt: Long,
    ): List<String> {
        val changed = items.value.filter { it.status == TaskStatus.PENDING && it.categoryId == from }
        items.value = items.value.map { task ->
            if (task.status == TaskStatus.PENDING && task.categoryId == from) {
                task.copy(categoryId = to, updatedAt = updatedAt)
            } else {
                task
            }
        }
        return changed.map(TaskEntity::id)
    }
}
