package com.wootodo.data

import com.wootodo.domain.CategoryInputResult
import com.wootodo.domain.Task
import com.wootodo.domain.TaskCategories
import com.wootodo.domain.TaskCategory
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskDateState
import com.wootodo.domain.RecurringTaskSettler
import com.wootodo.domain.TaskDraft
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import com.wootodo.domain.TrashedTask
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 提醒调度的一次性快照。tombstone 与任务来自同一仓储，
 * 调度器据此避免为已删除的序列继续投影。
 */
data class TaskScheduleSnapshot(
    val tasks: List<Task>,
    val deletedTaskIds: Set<String>,
)

class TaskRepository(
    private val store: TaskStore,
    private val clock: Clock = Clock.system(TaskDateRules.zoneId),
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val categoryIdFactory: (Set<String>) -> String = TaskCategories::newId,
) {
    fun observeAllTasks(): Flow<List<Task>> = store.observeAll().map { entities ->
        entities.map(TaskEntity::toDomain).sortedWith(ordering)
    }

    suspend fun allTasks(): List<Task> =
        store.getAll().map(TaskEntity::toDomain).sortedWith(ordering)

    /** 调度和通知解析共用的快照；先读 tombstone，再过滤已删除任务。 */
    suspend fun scheduleSnapshot(): TaskScheduleSnapshot {
        val deletedTaskIds = store.deletedTaskIds().mapTo(mutableSetOf()) { it.lowercase() }
        val tasks = store.getAll()
            .map(TaskEntity::toDomain)
            .filterNot { it.id.lowercase() in deletedTaskIds }
            .sortedWith(ordering)
        return TaskScheduleSnapshot(tasks, deletedTaskIds)
    }

    fun observeCategories(): Flow<List<TaskCategory>> = store.observeCategories().map { categories ->
        if (categories.isEmpty()) TaskCategories.defaults else categories
    }

    suspend fun allCategories(): List<TaskCategory> =
        store.getCategories().ifEmpty { TaskCategories.defaults }

    suspend fun get(id: String): Task? = store.getById(id)?.toDomain()

    suspend fun create(draft: TaskDraft): String {
        val title = validateTitle(draft.title)
        val (start, end) = validateDates(draft.startDate, draft.endDate, draft.scheduleVersion)
        val (reminderDate, reminderTime) = validateReminder(
            start = start,
            reminderDate = draft.reminderDate,
            reminderTime = draft.reminderTime,
        )
        val repeatEveryDays = validateSchedule(draft, start)
        val categoryId = resolveCategory(draft.categoryId)
        val now = clock.millis()
        val sortOrder = draft.sortOrder
            ?: ((store.getAll().maxOfOrNull { it.sortOrder } ?: -1) + 1)
        val id = idFactory()
        store.insert(
            TaskEntity(
                id = id,
                seriesId = id,
                title = title,
                categoryId = categoryId,
                startDate = start,
                endDate = end,
                status = TaskStatus.PENDING,
                sortOrder = sortOrder,
                createdAt = now,
                updatedAt = now,
                settledAt = null,
                reminderDate = reminderDate,
                reminderTime = reminderTime,
                recurrence = draft.recurrence,
                scheduleVersion = draft.scheduleVersion,
                repeatEveryDays = repeatEveryDays,
                alarmEnabled = draft.alarmEnabled,
                repeatRule = draft.repeatRule,
                reminderMode = draft.reminderMode,
            ),
        )
        return id
    }

    suspend fun update(id: String, draft: TaskDraft): Boolean {
        val current = store.getById(id) ?: return false
        if (current.status != TaskStatus.PENDING) return false
        val title = validateTitle(draft.title)
        val (start, end) = validateDates(draft.startDate, draft.endDate, draft.scheduleVersion)
        val (reminderDate, reminderTime) = validateReminder(
            start = start,
            reminderDate = draft.reminderDate,
            reminderTime = draft.reminderTime,
        )
        val repeatEveryDays = validateSchedule(draft, start)
        val categoryId = resolveCategory(draft.categoryId)
        return store.update(
            current.copy(
                title = title,
                categoryId = categoryId,
                startDate = start,
                endDate = end,
                reminderDate = reminderDate,
                reminderTime = reminderTime,
                sortOrder = draft.sortOrder ?: current.sortOrder,
                updatedAt = clock.millis(),
                recurrence = draft.recurrence,
                scheduleVersion = draft.scheduleVersion,
                repeatEveryDays = repeatEveryDays,
                alarmEnabled = draft.alarmEnabled,
                repeatRule = draft.repeatRule,
                reminderMode = draft.reminderMode,
            ),
        )
    }

    /** 按实际结算规则预览指定日期的任务，不提前修改今天的状态或写入同步记录。 */
    suspend fun previewTasksOn(date: LocalDate): List<Task> {
        val tasks = store.getAll()
        val settlement = RecurringTaskSettler.settle(tasks, date, clock.millis(), store.deletedTaskIds())
        val updates = settlement.updatedTasks.associateBy(TaskEntity::id)
        return (tasks.map { updates[it.id] ?: it } + settlement.createdTasks).map(TaskEntity::toDomain)
    }

    /** 结算每天重复任务：过期未完成的上一条记为放弃，并逐日补齐到今天。 */
    suspend fun settleRecurringTasks(today: LocalDate = TaskDateRules.today()): Int {
        val tasks = store.getAll()
        val settlement = RecurringTaskSettler.settle(
            tasks = tasks,
            today = today,
            now = clock.millis(),
            deletedTaskIds = store.deletedTaskIds(),
        )
        if (settlement.isEmpty) return 0
        store.applyRecurringSettlement(
            settlement.updatedTasks,
            settlement.createdTasks,
        )
        return settlement.updatedTasks.size + settlement.createdTasks.size
    }

    suspend fun delete(id: String): Boolean = store.deletePending(id, clock.millis())

    suspend fun trashTasks(): List<TrashedTask> = store.getTrash().map { trashed ->
        TrashedTask(trashed.task.toDomain(), trashed.deletedAt)
    }

    /** 从本机恢复快照重新创建任务；恢复出的任务会以普通 upsert 同步到其他设备。 */
    suspend fun restoreTrash(id: String): Boolean =
        store.restoreTrash(id, clock.millis(), idFactory) != null

    /** 只移除本机恢复副本，不会产生新的同步删除记录。 */
    suspend fun removeTrash(ids: Set<String>? = null): Int = store.removeTrash(ids)

    suspend fun clearHistory(ids: Set<String>? = null): Int {
        if (ids?.isEmpty() == true) return 0
        return store.deleteSettled(ids, clock.millis())
    }

    suspend fun settle(id: String, status: TaskStatus): Boolean {
        require(status == TaskStatus.COMPLETED || status == TaskStatus.PASS)
        return store.settle(id, status, clock.millis())
    }

    suspend fun toggleCompletion(id: String): Boolean {
        val current = store.getById(id) ?: return false
        return when (current.status) {
            TaskStatus.PENDING -> settle(id, TaskStatus.COMPLETED)
            TaskStatus.COMPLETED -> reopen(id)
            TaskStatus.PASS -> false
        }
    }

    suspend fun reopen(id: String): Boolean {
        val current = store.getById(id) ?: return false
        if (current.status != TaskStatus.COMPLETED) return false
        return store.reopenCompleted(id, clock.millis())
    }

    suspend fun tasksForToday(date: LocalDate = LocalDate.now(clock)): List<Task> {
        val zone = clock.zone
        return allTasks().filter { task ->
            TaskDateState.isRelevantOn(task, date) ||
                TaskDateState.isSettledOn(task, date, zone)
        }
    }

    suspend fun countTasksForDay(date: LocalDate): Int = store.getAll().count { task ->
        task.status == TaskStatus.PENDING &&
            task.startDate != null &&
            TaskDateState.isActiveOn(task.toDomain(), date)
    }

    suspend fun addCategory(name: String): TaskCategory? {
        val current = allCategories()
        if (current.size >= TaskCategories.MAXIMUM_COUNT) return null
        val normalized = TaskCategories.normalizeName(name) ?: return null
        if (current.any { it.name == normalized }) return null
        val category = TaskCategory(
            id = categoryIdFactory(current.mapTo(HashSet()) { it.id }),
            name = normalized,
            order = current.size,
        )
        val updated = TaskCategories.normalizeList(current + category)
        store.replaceCategories(updated, clock.millis())
        return updated.firstOrNull { it.id == category.id }
    }

    suspend fun resolveCategoryInput(input: String): CategoryInputResult {
        val text = input.trim()
        val current = allCategories()
        if (text.isEmpty()) {
            val inbox = current.firstOrNull { it.id == TaskCategories.INBOX_ID }
                ?: TaskCategories.defaults.first()
            return CategoryInputResult.Selected(inbox)
        }
        current.firstOrNull { it.name.equals(text, ignoreCase = true) }?.let {
            return CategoryInputResult.Selected(it)
        }
        if (TaskCategories.normalizeName(text) == null) {
            return CategoryInputResult.InvalidName
        }
        if (current.size >= TaskCategories.MAXIMUM_COUNT) {
            return CategoryInputResult.LimitReached
        }
        val created = addCategory(text) ?: return CategoryInputResult.SaveFailed
        return CategoryInputResult.Selected(created)
    }

    suspend fun reorderCategories(orderedIds: List<String>): Boolean {
        val current = allCategories()
        if (orderedIds.size != current.size ||
            orderedIds.toSet() != current.map { it.id }.toSet()
        ) {
            return false
        }
        val reordered = orderedIds.mapNotNull { id -> current.firstOrNull { it.id == id } }
        if (reordered == current) return false
        store.replaceCategories(TaskCategories.normalizeList(reordered), clock.millis())
        return true
    }

    suspend fun renameCategory(id: String, name: String): Boolean {
        val normalized = TaskCategories.normalizeName(name) ?: return false
        val current = allCategories()
        if (current.none { it.id == id }) return false
        if (current.any { it.id != id && it.name == normalized }) return false
        val updated = current.map { category ->
            if (category.id == id) category.copy(name = normalized) else category
        }
        store.replaceCategories(TaskCategories.normalizeList(updated), clock.millis())
        return true
    }

    suspend fun deleteCategory(id: String): Boolean {
        if (id == TaskCategories.INBOX_ID) return false
        val current = allCategories()
        if (current.none { it.id == id }) return false
        val now = clock.millis()
        store.reassignPendingCategory(id, TaskCategories.INBOX_ID, now)
        store.replaceCategories(
            TaskCategories.normalizeList(current.filterNot { it.id == id }),
            now,
        )
        return true
    }

    private suspend fun resolveCategory(categoryId: String): String {
        val categories = allCategories()
        return categoryId.takeIf { id -> categories.any { it.id == id } }
            ?: TaskCategories.INBOX_ID
    }

    private fun validateTitle(title: String): String {
        val normalized = title.trim()
        require(normalized.isNotEmpty()) { "任务标题不能为空" }
        require(normalized.codePointCount(0, normalized.length) <= 120) {
            "任务标题不能超过 120 个 Unicode 字符"
        }
        return normalized
    }

    private fun validateDates(
        start: LocalDate?,
        end: LocalDate?,
        scheduleVersion: Int?,
    ): Pair<LocalDate?, LocalDate?> {
        if (TaskScheduleRules.isNewSchedule(scheduleVersion)) {
            require(start != null) { "新日程必须设置任务日期" }
            if (end != null) {
                require(!start.isAfter(end)) { "任务日期不能晚于结束日期" }
            }
            return start to end
        }
        require(start != null || end == null) { "设置结束日期时必须同时设置任务日期" }
        if (start != null && end != null) {
            require(!start.isAfter(end)) { "任务日期不能晚于结束日期" }
        }
        return start to (end ?: start)
    }

    private fun validateSchedule(draft: TaskDraft, start: LocalDate?): Int {
        TaskScheduleRules.validate(
            scheduleVersion = draft.scheduleVersion,
            repeatEveryDays = draft.repeatEveryDays,
            alarmEnabled = draft.alarmEnabled,
            reminderTime = draft.reminderTime,
            recurrence = draft.recurrence,
            repeatRule = draft.repeatRule,
            reminderMode = draft.reminderMode,
        )
        if (TaskScheduleRules.isNewSchedule(draft.scheduleVersion)) {
            require(start != null) { "新日程必须设置任务日期" }
        }
        require(draft.recurrence != TaskRecurrence.DAILY || start != null) {
            "每天重复的任务必须设置任务日期"
        }
        return TaskScheduleRules.normalizeRepeatEveryDays(
            draft.recurrence,
            draft.repeatEveryDays,
            draft.scheduleVersion,
        )
    }

    private fun validateReminder(
        start: LocalDate?,
        reminderDate: LocalDate?,
        reminderTime: LocalTime?,
    ): Pair<LocalDate?, LocalTime?> {
        require(reminderDate == null || reminderTime != null) {
            "设置提醒日期时必须同时设置提醒时间"
        }
        require(start != null || reminderTime == null || reminderDate != null) {
            "无任务日期的一次性任务必须设置显式提醒日期"
        }
        return reminderDate to reminderTime
    }

    private val ordering: Comparator<Task> = compareBy<Task> { statusRank(it.status) }
        .thenBy { it.startDate ?: LocalDate.MAX }
        .thenBy { it.sortOrder }
        .thenBy { it.createdAt }
        .thenBy { it.id }

    private fun statusRank(status: TaskStatus): Int = when (status) {
        TaskStatus.PENDING -> 0
        TaskStatus.COMPLETED -> 1
        TaskStatus.PASS -> 2
    }
}
