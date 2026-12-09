package com.wootodo.ui

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderDateRulesTest {
    private val today = LocalDate.of(2026, 12, 9)
    private val taskDay = LocalDate.of(2026, 12, 12)

    @Test
    fun `显式提醒日期优先于任务日期和今天`() {
        val explicit = LocalDate.of(2026, 12, 10)

        assertEquals(
            explicit,
            ReminderDateRules.effectiveDate(explicit, taskDay, today),
        )
    }

    @Test
    fun `旧任务没有显式日期时默认任务当天`() {
        val view = ReminderDateRules.describe(null, taskDay, today)

        assertEquals(taskDay, view.date)
        assertEquals(ReminderDateRelation.TASK_DAY, view.relation)
        assertEquals(0L, view.daysFromTask)
    }

    @Test
    fun `旧任务任务日就是今天时仍显示任务当天`() {
        val view = ReminderDateRules.describe(null, today, today)

        assertEquals(today, view.date)
        assertEquals(ReminderDateRelation.TASK_DAY, view.relation)
    }

    @Test
    fun `无任务日期时提醒默认今天`() {
        val view = ReminderDateRules.describe(null, null, today)

        assertEquals(today, view.date)
        assertEquals(ReminderDateRelation.TODAY, view.relation)
        assertEquals(0L, view.daysFromTask)
    }

    @Test
    fun `提醒日期能表示提前和任务开始之后`() {
        val before = ReminderDateRules.describe(taskDay.minusDays(2), taskDay, today)
        assertEquals(ReminderDateRelation.BEFORE_TASK, before.relation)
        assertEquals(-2L, before.daysFromTask)

        val after = ReminderDateRules.describe(taskDay.plusDays(3), taskDay, today)
        assertEquals(ReminderDateRelation.AFTER_TASK, after.relation)
        assertEquals(3L, after.daysFromTask)
    }

    @Test
    fun `任务之前的今天标记为今天而不是提前`() {
        val view = ReminderDateRules.describe(today, taskDay, today)

        assertEquals(ReminderDateRelation.TODAY, view.relation)
        assertEquals(-3L, view.daysFromTask)
    }

    @Test
    fun `无任务日期的自选未来日期是指定日期`() {
        val view = ReminderDateRules.describe(taskDay, null, today)

        assertEquals(ReminderDateRelation.OTHER, view.relation)
        assertEquals(0L, view.daysFromTask)
    }

    @Test
    fun `保存时关闭提醒会清空提醒日期`() {
        assertNull(
            ReminderDateRules.dateForSave(
                reminderEnabled = false,
                reminderDate = taskDay,
                taskDate = taskDay,
                today = today,
            ),
        )
    }

    @Test
    fun `保存时无任务日期把默认今天落成显式日期`() {
        assertEquals(
            today,
            ReminderDateRules.dateForSave(
                reminderEnabled = true,
                reminderDate = null,
                taskDate = null,
                today = today,
            ),
        )
    }

    @Test
    fun `保存时任务当天保持空日期以跟随任务`() {
        assertNull(
            ReminderDateRules.dateForSave(
                reminderEnabled = true,
                reminderDate = null,
                taskDate = taskDay,
                today = today,
            ),
        )
    }

    @Test
    fun `保存时显式日期等于任务当天也归一为空`() {
        assertNull(
            ReminderDateRules.dateForSave(
                reminderEnabled = true,
                reminderDate = taskDay,
                taskDate = taskDay,
                today = today,
            ),
        )
    }

    @Test
    fun `保存时非任务当天写显式日期`() {
        val explicit = taskDay.minusDays(1)

        assertEquals(
            explicit,
            ReminderDateRules.dateForSave(
                reminderEnabled = true,
                reminderDate = explicit,
                taskDate = taskDay,
                today = today,
            ),
        )
    }

    @Test
    fun `只有任务日期晚于今天才提供提前一天`() {
        assertEquals(taskDay.minusDays(1), ReminderDateRules.oneDayBefore(taskDay, today))
        assertNull(ReminderDateRules.oneDayBefore(today, today))
        assertNull(ReminderDateRules.oneDayBefore(today.minusDays(1), today))
        assertNull(ReminderDateRules.oneDayBefore(null, today))
    }

    @Test
    fun `提前天数上限保证提醒不早于今天`() {
        assertEquals(3, ReminderDateRules.maximumDaysBefore(taskDay, today))
        assertEquals(0, ReminderDateRules.maximumDaysBefore(today, today))
        assertEquals(0, ReminderDateRules.maximumDaysBefore(today.minusDays(2), today))
    }

    @Test
    fun `重复任务首期已过仍可使用提前量`() {
        assertEquals(30, ReminderDateRules.maximumDaysBefore(today, today, repeats = true))
        assertEquals(30, ReminderDateRules.maximumDaysBefore(today.minusDays(3), today, repeats = true))
        assertEquals(3, ReminderDateRules.maximumDaysBefore(taskDay, today, repeats = true))
    }

    @Test
    fun `只有重复任务的快捷提前量可指向过去首期`() {
        assertTrue(
            ReminderDateRules.isRepeatShortcutInPast(
                repeatEnabled = true,
                shortcutDays = 1,
                reminderDate = today.minusDays(1),
                taskDate = today,
            ),
        )
        assertTrue(
            ReminderDateRules.isRepeatShortcutInPast(
                repeatEnabled = true,
                shortcutDays = 3,
                reminderDate = today.minusDays(3),
                taskDate = today,
            ),
        )
        assertFalse(
            ReminderDateRules.isRepeatShortcutInPast(
                repeatEnabled = false,
                shortcutDays = 1,
                reminderDate = today.minusDays(1),
                taskDate = today,
            ),
        )
        assertFalse(
            ReminderDateRules.isRepeatShortcutInPast(
                repeatEnabled = true,
                shortcutDays = null,
                reminderDate = today.minusDays(1),
                taskDate = today,
            ),
        )
        assertFalse(
            ReminderDateRules.isRepeatShortcutInPast(
                repeatEnabled = true,
                shortcutDays = 2,
                reminderDate = today.minusDays(1),
                taskDate = today,
            ),
        )
    }

    @Test
    fun `只有早于今天的显式日期被视为过期`() {
        assertTrue(ReminderDateRules.isPastExplicitDate(today.minusDays(1), today))
        assertFalse(ReminderDateRules.isPastExplicitDate(today, today))
        assertFalse(ReminderDateRules.isPastExplicitDate(null, today))
    }

    @Test
    fun `旧任务已有的过去提醒日期不阻止只改标题保存`() {
        val existing = today.minusDays(2)

        assertFalse(
            ReminderDateRules.isNewPastExplicitDate(
                reminderDate = existing,
                existingReminderDate = existing,
                today = today,
            ),
        )
    }

    @Test
    fun `新选择的过去提醒日期仍会被拦截`() {
        assertTrue(
            ReminderDateRules.isNewPastExplicitDate(
                reminderDate = today.minusDays(1),
                existingReminderDate = null,
                today = today,
            ),
        )
        assertTrue(
            ReminderDateRules.isNewPastExplicitDate(
                reminderDate = today.minusDays(1),
                existingReminderDate = today.minusDays(2),
                today = today,
            ),
        )
    }

    @Test
    fun `每天重复任务取结束日期作为实例结束日`() {
        assertEquals(
            LocalDate.of(2026, 12, 14),
            ReminderDateRules.dailyInstanceEndDate(
                dateRangeEnabled = true,
                repeatDaily = true,
                startDate = taskDay,
                endDateEnabled = true,
                endDate = LocalDate.of(2026, 12, 14),
            ),
        )
    }

    @Test
    fun `每天重复但未设置结束日期时实例只到任务当天`() {
        assertEquals(
            taskDay,
            ReminderDateRules.dailyInstanceEndDate(
                dateRangeEnabled = true,
                repeatDaily = true,
                startDate = taskDay,
                endDateEnabled = false,
                endDate = taskDay,
            ),
        )
    }

    @Test
    fun `不是每天重复时没有实例结束日限制`() {
        assertNull(
            ReminderDateRules.dailyInstanceEndDate(
                dateRangeEnabled = true,
                repeatDaily = false,
                startDate = taskDay,
                endDateEnabled = true,
                endDate = taskDay.plusDays(2),
            ),
        )
    }

    @Test
    fun `未开启日期范围时不限制每天重复的提醒日期`() {
        assertNull(
            ReminderDateRules.dailyInstanceEndDate(
                dateRangeEnabled = false,
                repeatDaily = true,
                startDate = taskDay,
                endDateEnabled = true,
                endDate = taskDay.plusDays(2),
            ),
        )
    }

    @Test
    fun `每天重复任务提醒晚于实例结束日无效`() {
        assertTrue(
            ReminderDateRules.isReminderAfterDailyEnd(
                reminderDate = LocalDate.of(2026, 12, 15),
                dailyInstanceEndDate = LocalDate.of(2026, 12, 14),
            ),
        )
    }

    @Test
    fun `每天重复任务提醒在结束日当天仍有效`() {
        assertFalse(
            ReminderDateRules.isReminderAfterDailyEnd(
                reminderDate = LocalDate.of(2026, 12, 14),
                dailyInstanceEndDate = LocalDate.of(2026, 12, 14),
            ),
        )
    }

    @Test
    fun `每天重复任务允许提前和区间内的提醒`() {
        val end = taskDay.plusDays(2)

        assertFalse(ReminderDateRules.isReminderAfterDailyEnd(taskDay.minusDays(2), end))
        assertFalse(ReminderDateRules.isReminderAfterDailyEnd(taskDay.plusDays(1), end))
        assertFalse(ReminderDateRules.isReminderAfterDailyEnd(null, end))
        assertFalse(ReminderDateRules.isReminderAfterDailyEnd(taskDay.plusDays(3), null))
    }

    @Test
    fun `一次性任务允许提醒晚于任务日期`() {
        assertFalse(
            ReminderDateRules.isReminderAfterDailyEnd(
                reminderDate = taskDay.plusDays(5),
                dailyInstanceEndDate = null,
            ),
        )
    }

    @Test
    fun `新选择的晚于结束日提醒会被拦截`() {
        assertTrue(
            ReminderDateRules.isNewReminderAfterDailyEnd(
                reminderEnabled = true,
                reminderDate = taskDay.plusDays(1),
                existingReminderDate = null,
                dailyInstanceEndDate = taskDay,
            ),
        )
    }

    @Test
    fun `旧任务已有晚于结束日的提醒只改普通字段仍可保存`() {
        val existing = taskDay.plusDays(5)

        assertFalse(
            ReminderDateRules.isNewReminderAfterDailyEnd(
                reminderEnabled = true,
                reminderDate = existing,
                existingReminderDate = existing,
                dailyInstanceEndDate = taskDay,
            ),
        )
    }

    @Test
    fun `旧任务改成另一个晚于结束日的提醒仍会被拦截`() {
        assertTrue(
            ReminderDateRules.isNewReminderAfterDailyEnd(
                reminderEnabled = true,
                reminderDate = taskDay.plusDays(5),
                existingReminderDate = taskDay.plusDays(6),
                dailyInstanceEndDate = taskDay,
            ),
        )
    }

    @Test
    fun `关闭提醒时不拦截晚于结束日的提醒日期`() {
        assertFalse(
            ReminderDateRules.isNewReminderAfterDailyEnd(
                reminderEnabled = false,
                reminderDate = taskDay.plusDays(5),
                existingReminderDate = null,
                dailyInstanceEndDate = taskDay,
            ),
        )
    }

    @Test
    fun `同年省略年份跨年显示年份`() {
        assertEquals("12月9日", ReminderDateRules.formatDate(today, today))
        assertEquals(
            "2027年1月2日",
            ReminderDateRules.formatDate(LocalDate.of(2027, 1, 2), today),
        )
    }
}
