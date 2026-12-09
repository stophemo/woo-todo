package com.wootodo.ui

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** 提醒日期相对任务日期的位置，仅用于界面说明，不参与持久化。 */
internal enum class ReminderDateRelation {
    TASK_DAY,
    TODAY,
    BEFORE_TASK,
    AFTER_TASK,
    OTHER,
}

internal data class ReminderDateView(
    val date: LocalDate,
    val relation: ReminderDateRelation,
    val daysFromTask: Long,
)

/**
 * 提醒日期的界面规则。
 *
 * reminderDate 为空表示跟随任务开始当天；旧任务不写显式日期也能保持原有语义。
 * 没有任务日期时提醒日期默认今天，但只有用户保存后才落成显式日期。
 */
internal object ReminderDateRules {
    private val monthDayFormatter =
        DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)
    private val yearMonthDayFormatter =
        DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.SIMPLIFIED_CHINESE)

    private const val MAX_REPEAT_DAYS_BEFORE = 30

    fun effectiveDate(
        reminderDate: LocalDate?,
        taskDate: LocalDate?,
        today: LocalDate,
    ): LocalDate = reminderDate ?: taskDate ?: today

    fun describe(
        reminderDate: LocalDate?,
        taskDate: LocalDate?,
        today: LocalDate,
    ): ReminderDateView {
        val date = effectiveDate(reminderDate, taskDate, today)
        val relation = when {
            taskDate != null && date == taskDate -> ReminderDateRelation.TASK_DAY
            date == today -> ReminderDateRelation.TODAY
            taskDate != null && date.isBefore(taskDate) -> ReminderDateRelation.BEFORE_TASK
            taskDate != null && date.isAfter(taskDate) -> ReminderDateRelation.AFTER_TASK
            else -> ReminderDateRelation.OTHER
        }
        return ReminderDateView(
            date = date,
            relation = relation,
            daysFromTask = taskDate?.let { ChronoUnit.DAYS.between(it, date) } ?: 0L,
        )
    }

    /**
     * 生成保存用的提醒日期。
     *
     * 任务当天继续用 null 表示“跟随任务日期”，这样每天重复的任务会随任务顺延；
     * 只有非任务当天的选择才写显式日期。无任务日期时必须把默认今天落成显式日期，
     * 否则仓储无法判断这是“今天”还是一条不提醒的任务。
     */
    fun dateForSave(
        reminderEnabled: Boolean,
        reminderDate: LocalDate?,
        taskDate: LocalDate?,
        today: LocalDate,
    ): LocalDate? = when {
        !reminderEnabled -> null
        taskDate == null -> reminderDate ?: today
        else -> reminderDate?.takeUnless { it == taskDate }
    }

    fun isPastExplicitDate(reminderDate: LocalDate?, today: LocalDate): Boolean =
        reminderDate != null && reminderDate.isBefore(today)

    /**
     * 只拦截用户新选出的过去日期。旧任务已经保存的过去提醒日期保持原样，
     * 这样只改标题或分类时仍能保存，也避免历史数据把编辑页锁死。
     */
    fun isNewPastExplicitDate(
        reminderDate: LocalDate?,
        existingReminderDate: LocalDate?,
        today: LocalDate,
    ): Boolean = isPastExplicitDate(reminderDate, today) && reminderDate != existingReminderDate

    /**
     * 每天重复任务当前实例的结束日。
     *
     * 未开启日期范围或不是每天重复时返回 null，表示不限制提醒日期；
     * 未设置结束日期时，每条实例只持续任务当天。
     */
    fun dailyInstanceEndDate(
        dateRangeEnabled: Boolean,
        repeatDaily: Boolean,
        startDate: LocalDate,
        endDateEnabled: Boolean,
        endDate: LocalDate,
    ): LocalDate? = when {
        !dateRangeEnabled || !repeatDaily -> null
        endDateEnabled -> endDate
        else -> startDate
    }

    /**
     * 每天重复任务的一条实例在结束日到期后会自动放弃，
     * 晚于结束日的提醒不会发送；一次性任务不受此限制。
     */
    fun isReminderAfterDailyEnd(
        reminderDate: LocalDate?,
        dailyInstanceEndDate: LocalDate?,
    ): Boolean = reminderDate != null &&
        dailyInstanceEndDate != null &&
        reminderDate.isAfter(dailyInstanceEndDate)

    /**
     * 只拦截用户新选出的越界提醒日期。
     * 旧任务已经保存的日期保持原样，这样只改标题、分类等普通字段仍能保存。
     */
    fun isNewReminderAfterDailyEnd(
        reminderEnabled: Boolean,
        reminderDate: LocalDate?,
        existingReminderDate: LocalDate?,
        dailyInstanceEndDate: LocalDate?,
    ): Boolean = reminderEnabled &&
        isReminderAfterDailyEnd(reminderDate, dailyInstanceEndDate) &&
        reminderDate != existingReminderDate

    /** “提前 1 天”快捷项；任务当天或已经过去时不能提供（会落在今天之前）。 */
    fun oneDayBefore(taskDate: LocalDate?, today: LocalDate): LocalDate? =
        taskDate?.takeIf { it.isAfter(today) }?.minusDays(1)

    /** “提前几天”允许的最大天数，保证提醒日期不早于今天。 */
    fun maximumDaysBefore(
        taskDate: LocalDate,
        today: LocalDate,
        repeats: Boolean = false,
    ): Int {
        val untilTask = ChronoUnit.DAYS.between(today, taskDate).toInt().coerceAtLeast(0)
        // 今天或更早开始的重复任务，首期即使已过，未来各期仍可使用提前量；
        // 未来开始的重复任务仍保持“提醒日期不早于今天”。
        return if (repeats && !taskDate.isAfter(today)) {
            maxOf(untilTask, MAX_REPEAT_DAYS_BEFORE)
        } else {
            untilTask
        }
    }

    /**
     * 重复任务的快捷提前量是否指向已经过去的首期。
     * 这种日期只作为未来各期的相位，保存时不能被“过去提醒”校验拦截；
     * 用户从日历手选的过去日期仍应被拒绝。
     */
    fun isRepeatShortcutInPast(
        repeatEnabled: Boolean,
        shortcutDays: Int?,
        reminderDate: LocalDate?,
        taskDate: LocalDate?,
    ): Boolean = repeatEnabled &&
        shortcutDays != null &&
        shortcutDays > 0 &&
        reminderDate != null &&
        taskDate != null &&
        reminderDate == taskDate.minusDays(shortcutDays.toLong())

    fun formatDate(date: LocalDate, today: LocalDate): String =
        if (date.year == today.year) {
            date.format(monthDayFormatter)
        } else {
            date.format(yearMonthDayFormatter)
        }
}
