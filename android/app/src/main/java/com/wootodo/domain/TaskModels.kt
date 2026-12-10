package com.wootodo.domain

import java.time.LocalDate
import java.time.LocalTime

/** 任务标签（分类）。order 越小越靠前。 */
data class TaskCategory(
    val id: String,
    val name: String,
    val order: Int,
)

object TaskCategories {
    const val INBOX_ID = "inbox"
    private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")
    private val CUSTOM_ID_CHARS = ('a'..'z') + ('0'..'9')
    const val MAXIMUM_COUNT = 32
    const val MAXIMUM_SYNCED_COUNT = 200
    const val MAXIMUM_NAME_LENGTH = 12

    val defaults: List<TaskCategory> = listOf(
        TaskCategory(INBOX_ID, "未分类", 0),
    )

    fun isValidId(id: String): Boolean = ID_PATTERN.matches(id)

    fun normalizeName(name: String): String? {
        val normalized = name.trim()
        if (normalized.isEmpty() ||
            normalized.codePointCount(0, normalized.length) > MAXIMUM_NAME_LENGTH
        ) {
            return null
        }
        if (normalized.any { it == '\r' || it == '\n' || it == '\u000B' || it == '\u000C' }) {
            return null
        }
        return normalized
    }

    /** 去重、保留当前优先级顺序并重排 order；缺少 inbox 时补在最前。 */
    fun normalizeList(input: List<TaskCategory>): List<TaskCategory> {
        val seenIds = HashSet<String>()
        val seenNames = HashSet<String>()
        var hasInbox = false
        val values = buildList {
            input.forEach { category ->
                val name = normalizeName(category.name) ?: return@forEach
                if (!isValidId(category.id) || !seenIds.add(category.id)) return@forEach
                if (!seenNames.add(name)) return@forEach
                if (category.id == INBOX_ID) hasInbox = true
                add(category.copy(name = name))
            }
            if (!hasInbox) {
                add(0, TaskCategory(INBOX_ID, "未分类", 0))
            }
        }
        val limited = values.take(MAXIMUM_SYNCED_COUNT).toMutableList()
        if (limited.none { it.id == INBOX_ID }) {
            limited[limited.lastIndex] = TaskCategory(INBOX_ID, "未分类", 0)
        }
        return limited.mapIndexed { index, category ->
            category.copy(order = index)
        }
    }

    fun newId(existing: Set<String>): String {
        repeat(64) {
            val candidate = buildString {
                append('c')
                repeat(7) { append(CUSTOM_ID_CHARS.random()) }
            }
            if (candidate !in existing) return candidate
        }
        error("无法生成唯一分类 ID")
    }

    fun resolveName(id: String, categories: List<TaskCategory>): String =
        categories.firstOrNull { it.id == id }?.name
            ?: defaults.firstOrNull { it.id == id }?.name
            ?: "未分类"
}

/** 标签输入解析结果；留空会落到 inbox，由界面显示为“无标签”。 */
sealed interface CategoryInputResult {
    data class Selected(val category: TaskCategory) : CategoryInputResult

    data object InvalidName : CategoryInputResult

    data object LimitReached : CategoryInputResult

    data object SaveFailed : CategoryInputResult
}

enum class TaskRecurrence(val rawValue: String) {
    ONCE("once"),
    DAILY("daily");

    companion object {
        fun fromRaw(value: String?): TaskRecurrence =
            entries.firstOrNull { it.rawValue == value?.lowercase() } ?: ONCE
    }
}

enum class TaskStatus(val rawValue: String) {
    PENDING("pending"),
    COMPLETED("completed"),
    PASS("pass");

    companion object {
        fun fromRaw(value: String): TaskStatus =
            entries.firstOrNull { it.rawValue == value }
                ?: entries.first { it.name.equals(value, ignoreCase = true) }
    }
}

/**
 * 日程协议版本与重复间隔约束。
 *
 * scheduleVersion = 2 表示新日程语义：开始日期必填，endDate 为系列截止日
 * （重复任务）或空（无限持续）。
 * scheduleVersion = 3 在 v2 的 day + 开始日期基础上增加 repeatRule 与
 * reminderMode，重复间隔固定为 1 天，并禁用旧 alarmEnabled 开关。
 * 旧数据保持 null，按旧版规则读取和回写；任何 v3 数据都不能降级成 v2。
 */
object TaskScheduleRules {
    const val VERSION = 2
    const val ADVANCED_VERSION = 3
    const val DEFAULT_REPEAT_EVERY_DAYS = 1
    val REPEAT_INTERVAL_OPTIONS = setOf(1, 7)
    val REMINDER_MODES = setOf("silent", "sound", "vibrate", "both")

    fun isNewSchedule(version: Int?): Boolean = version == VERSION || version == ADVANCED_VERSION

    fun isAdvancedSchedule(version: Int?): Boolean = version == ADVANCED_VERSION

    /** 校验并归一化重复间隔；一次性任务只能是 1 天，v3 固定为 1 天。 */
    fun normalizeRepeatEveryDays(
        recurrence: TaskRecurrence,
        value: Int?,
        scheduleVersion: Int? = null,
    ): Int {
        val normalized = value ?: DEFAULT_REPEAT_EVERY_DAYS
        require(normalized in REPEAT_INTERVAL_OPTIONS) { "重复间隔只能是 1 或 7 天" }
        require(recurrence == TaskRecurrence.DAILY || normalized == DEFAULT_REPEAT_EVERY_DAYS) {
            "一次性任务不能设置多天重复间隔"
        }
        require(!isAdvancedSchedule(scheduleVersion) || normalized == DEFAULT_REPEAT_EVERY_DAYS) {
            "v3 日程的重复间隔固定为 1 天"
        }
        return normalized
    }

    fun validate(
        scheduleVersion: Int?,
        repeatEveryDays: Int,
        alarmEnabled: Boolean,
        reminderTime: LocalTime?,
        recurrence: TaskRecurrence,
        repeatRule: String? = null,
        reminderMode: String? = null,
    ) = validateAdvancedFields(
        scheduleVersion = scheduleVersion,
        repeatEveryDays = repeatEveryDays,
        alarmEnabled = alarmEnabled,
        reminderTime = reminderTime,
        isRepeat = recurrence == TaskRecurrence.DAILY,
        repeatRule = repeatRule,
        reminderMode = reminderMode,
    )

    /** 与 wire 模型共用的 v3 字段校验；isRepeat 对应任务是否重复。 */
    fun validateAdvancedFields(
        scheduleVersion: Int?,
        repeatEveryDays: Int,
        alarmEnabled: Boolean,
        reminderTime: LocalTime?,
        isRepeat: Boolean,
        repeatRule: String? = null,
        reminderMode: String? = null,
    ) {
        require(
            scheduleVersion == null ||
                scheduleVersion == VERSION ||
                scheduleVersion == ADVANCED_VERSION,
        ) {
            "不支持的任务日程版本"
        }
        require(repeatEveryDays in REPEAT_INTERVAL_OPTIONS) { "重复间隔只能是 1 或 7 天" }
        require(!alarmEnabled || reminderTime != null) { "开启提醒时必须设置提醒时间" }
        require(reminderMode == null || reminderTime != null) { "提醒方式必须同时设置提醒时间" }
        require(reminderMode == null || reminderMode in REMINDER_MODES) { "不支持的提醒方式" }
        if (isAdvancedSchedule(scheduleVersion)) {
            require(repeatEveryDays == DEFAULT_REPEAT_EVERY_DAYS) { "v3 日程的重复间隔固定为 1 天" }
            require(!alarmEnabled) { "v3 日程不能使用旧版提醒开关" }
            if (isRepeat) {
                require(repeatRule != null) { "v3 重复任务必须设置重复规则" }
                require(SchedulePattern.parse(repeatRule) != null) { "重复规则格式无效" }
            } else {
                require(repeatRule == null) { "一次性任务不能设置重复规则" }
            }
        } else {
            require(repeatRule == null) { "只有 v3 日程可以设置重复规则" }
            require(reminderMode == null) { "只有 v3 日程可以设置提醒方式" }
        }
    }
}

data class Task(
    val id: String,
    val seriesId: String,
    val title: String,
    val categoryId: String,
    val startDate: LocalDate?,
    val endDate: LocalDate?,
    val status: TaskStatus,
    val sortOrder: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val settledAt: Long?,
    val reminderDate: LocalDate? = null,
    val reminderTime: LocalTime? = null,
    val recurrence: TaskRecurrence = TaskRecurrence.ONCE,
    val scheduleVersion: Int? = null,
    val repeatEveryDays: Int = TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS,
    val alarmEnabled: Boolean = false,
    val repeatRule: String? = null,
    val reminderMode: String? = null,
)

/** 本机恢复快照；任务已通过同步删除记录从其他设备移除。 */
data class TrashedTask(
    val task: Task,
    val deletedAt: Long,
)

data class TaskDraft(
    val title: String,
    val categoryId: String = TaskCategories.INBOX_ID,
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
    val reminderDate: LocalDate? = null,
    val reminderTime: LocalTime? = null,
    val sortOrder: Int? = null,
    val recurrence: TaskRecurrence = TaskRecurrence.ONCE,
    val scheduleVersion: Int? = null,
    val repeatEveryDays: Int = TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS,
    val alarmEnabled: Boolean = false,
    val repeatRule: String? = null,
    val reminderMode: String? = null,
)
