package com.wootodo.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class SchedulePatternTest {
    @Test
    fun `每两天从锚点起算并跳过中间日期`() {
        val pattern = SchedulePattern.parse("D:2")!!
        val anchor = LocalDate.of(2026, 1, 1)

        assertEquals(anchor, pattern.onOrAfter(anchor, anchor))
        assertEquals(LocalDate.of(2026, 1, 3), pattern.onOrAfter(anchor, LocalDate.of(2026, 1, 2)))
        assertEquals(LocalDate.of(2026, 2, 2), pattern.onOrAfter(anchor, LocalDate.of(2026, 2, 1)))
        assertEquals("每 2 天", pattern.label())
    }

    @Test
    fun `每周规则以锚点所在周为第一周并保持星期顺序`() {
        val pattern = SchedulePattern.parse("W:2:13")!!
        val anchor = LocalDate.of(2026, 1, 5) // 周一

        assertEquals(anchor, pattern.onOrAfter(anchor, LocalDate.of(2025, 12, 31)))
        assertEquals(LocalDate.of(2026, 1, 7), pattern.onOrAfter(anchor, LocalDate.of(2026, 1, 6)))
        assertEquals(LocalDate.of(2026, 1, 19), pattern.onOrAfter(anchor, LocalDate.of(2026, 1, 8)))
        assertEquals(LocalDate.of(2026, 1, 21), pattern.onOrAfter(anchor, LocalDate.of(2026, 1, 20)))
        assertEquals(LocalDate.of(2026, 2, 2), pattern.onOrAfter(anchor, LocalDate.of(2026, 1, 22)))
        assertEquals("每 2 周 周一、周三", pattern.label())
    }

    @Test
    fun `每周规则锚点在周中时不会回退到锚点之前的星期`() {
        val pattern = SchedulePattern.parse("W:1:13")!!
        val anchor = LocalDate.of(2026, 1, 7) // 周三

        assertEquals(anchor, pattern.onOrAfter(anchor, anchor))
        assertEquals(LocalDate.of(2026, 1, 12), pattern.onOrAfter(anchor, LocalDate.of(2026, 1, 8)))
    }

    @Test
    fun `每月 31 日遇到短月夹紧但不改变后续规则`() {
        val pattern = SchedulePattern.parse("M:1:31")!!
        val anchor = LocalDate.of(2026, 1, 31)

        assertEquals(LocalDate.of(2026, 2, 28), pattern.onOrAfter(anchor, LocalDate.of(2026, 2, 1)))
        assertEquals(LocalDate.of(2026, 3, 31), pattern.onOrAfter(anchor, LocalDate.of(2026, 3, 1)))
        assertEquals(LocalDate.of(2026, 4, 30), pattern.onOrAfter(anchor, LocalDate.of(2026, 4, 1)))
        assertEquals("每月 31 日", pattern.label())
    }

    @Test
    fun `每两月规则和月末规则各自按原始相位计算`() {
        val everyTwoMonths = SchedulePattern.parse("M:2:31")!!
        val lastDay = SchedulePattern.parse("M:1:L")!!
        val anchor = LocalDate.of(2026, 1, 31)

        assertEquals(
            LocalDate.of(2026, 3, 31),
            everyTwoMonths.onOrAfter(anchor, LocalDate.of(2026, 2, 1)),
        )
        assertEquals(
            LocalDate.of(2026, 2, 28),
            lastDay.onOrAfter(anchor, LocalDate.of(2026, 2, 1)),
        )
        assertEquals(
            LocalDate.of(2026, 3, 31),
            lastDay.onOrAfter(anchor, LocalDate.of(2026, 3, 1)),
        )
        assertEquals("每月 最后一天", lastDay.label())
    }

    @Test
    fun `每年闰日遇到平年夹紧到二月二十八日`() {
        val pattern = SchedulePattern.parse("Y:1:02-29")!!
        val anchor = LocalDate.of(2024, 2, 29)

        assertEquals(LocalDate.of(2025, 2, 28), pattern.onOrAfter(anchor, LocalDate.of(2025, 1, 1)))
        assertEquals(LocalDate.of(2026, 2, 28), pattern.onOrAfter(anchor, LocalDate.of(2026, 1, 1)))
        assertEquals(LocalDate.of(2028, 2, 29), pattern.onOrAfter(anchor, LocalDate.of(2028, 1, 1)))
        assertEquals("每年 2 月 29 日", pattern.label())
    }

    @Test
    fun `每两年闰日保持锚点年份相位`() {
        val pattern = SchedulePattern.parse("Y:2:02-29")!!
        val anchor = LocalDate.of(2024, 2, 29)

        assertEquals(LocalDate.of(2026, 2, 28), pattern.onOrAfter(anchor, LocalDate.of(2026, 1, 1)))
        assertEquals(LocalDate.of(2028, 2, 29), pattern.onOrAfter(anchor, LocalDate.of(2028, 1, 1)))
        assertEquals("每 2 年 2 月 29 日", pattern.label())
    }

    @Test
    fun `工作日规则跳过周末且未知年份不猜测`() {
        val pattern = SchedulePattern.parse("CN_WORKDAY")!!
        val friday = LocalDate.of(2026, 7, 3)

        assertEquals("每个工作日", pattern.label())
        assertEquals(
            LocalDate.of(2026, 7, 6),
            pattern.onOrAfter(friday, LocalDate.of(2026, 7, 4)),
        )
        assertNull(pattern.onOrAfter(friday, LocalDate.of(2099, 1, 1)))
    }

    @Test
    fun `工作日规则遵守工作日历中的法定假期`() {
        val holiday = daysOf2026().firstOrNull { day ->
            day.dayOfWeek.value in 1..5 && CnWorkCalendar.isWorkday(day) == false
        }
        assumeTrue("工作日日历尚未提供 2026 年假期数据", holiday != null)
        holiday ?: return

        val pattern = SchedulePattern.parse("CN_WORKDAY")!!
        val next = pattern.onOrAfter(holiday.minusDays(1), holiday)

        assertTrue(next != null && next.isAfter(holiday))
    }

    @Test
    fun `工作日规则把日历中的周末补班视为工作日`() {
        val makeUpDay = daysOf2026().firstOrNull { day ->
            day.dayOfWeek.value in 6..7 && CnWorkCalendar.isWorkday(day) == true
        }
        assumeTrue("工作日日历尚未提供 2026 年补班数据", makeUpDay != null)
        makeUpDay ?: return

        val pattern = SchedulePattern.parse("CN_WORKDAY")!!

        assertEquals(
            makeUpDay,
            pattern.onOrAfter(LocalDate.of(2026, 1, 1), makeUpDay),
        )
    }

    @Test
    fun `规则字符串严格拒绝非规范格式`() {
        listOf(
            "",
            "D:0",
            "D:01",
            "D:100",
            "W:0:1",
            "W:1:21",
            "W:1:11",
            "W:1:18",
            "M:1:0",
            "M:1:32",
            "M:1:X",
            "Y:1:02-30",
            "Y:1:13-01",
            "Y:1:2-03",
            "CN_WORKDAY_",
            " D:1",
            "D:1 ",
            "D:1\n",
            "\tCN_WORKDAY",
            "CN_WORKDAY ",
        ).forEach { raw ->
            assertNull("应拒绝 $raw", SchedulePattern.parse(raw))
        }
    }

    @Test
    fun `上一期定位不会从锚点之前返回`() {
        val pattern = SchedulePattern.parse("M:1:31")!!
        val anchor = LocalDate.of(2026, 1, 31)

        assertNull(pattern.previousOnOrBefore(anchor, LocalDate.of(2026, 1, 30)))
        assertEquals(
            LocalDate.of(2026, 2, 28),
            pattern.previousOnOrBefore(anchor, LocalDate.of(2026, 3, 30)),
        )
    }

    private fun daysOf2026(): Sequence<LocalDate> =
        generateSequence(LocalDate.of(2026, 1, 1)) { it.plusDays(1) }.take(365)
}
