package com.wootodo.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CnWorkCalendarTest {
    @Test
    fun `调休周末按实际工作日处理`() {
        listOf(
            "2024-02-04",
            "2025-02-08",
            "2026-02-14",
            "2026-10-10",
            "2027-01-31",
            "2027-10-09",
        ).forEach { raw ->
            val date = LocalDate.parse(raw)
            assertEquals(raw, true, CnWorkCalendar.isWorkday(date))
        }
    }

    @Test
    fun `元旦连休后的调休周日是工作日`() {
        assertEquals(false, CnWorkCalendar.isWorkday(LocalDate.of(2026, 1, 2)))
        assertEquals(true, CnWorkCalendar.isWorkday(LocalDate.of(2026, 1, 4)))
    }

    @Test
    fun `法定假日和普通周末休息`() {
        listOf(
            "2024-02-12",
            "2025-10-01",
            "2026-02-17",
            "2027-02-08",
            "2026-10-01",
            "2027-03-06",
        ).forEach { raw ->
            val date = LocalDate.parse(raw)
            assertFalse(raw, CnWorkCalendar.isWorkday(date) ?: true)
        }
    }

    @Test
    fun `春节前后和跨年边界明确`() {
        assertEquals(true, CnWorkCalendar.isWorkday(LocalDate.of(2025, 1, 27)))
        assertEquals(true, CnWorkCalendar.isWorkday(LocalDate.of(2025, 2, 5)))
        assertEquals(true, CnWorkCalendar.isWorkday(LocalDate.of(2026, 2, 24)))
        assertEquals(true, CnWorkCalendar.isWorkday(LocalDate.of(2027, 2, 4)))

        assertEquals(true, CnWorkCalendar.isWorkday(LocalDate.of(2024, 12, 31)))
        assertEquals(false, CnWorkCalendar.isWorkday(LocalDate.of(2025, 1, 1)))
        assertEquals(true, CnWorkCalendar.isWorkday(LocalDate.of(2025, 12, 31)))
        assertEquals(false, CnWorkCalendar.isWorkday(LocalDate.of(2026, 1, 1)))
        assertEquals(true, CnWorkCalendar.isWorkday(LocalDate.of(2026, 12, 31)))
        assertEquals(false, CnWorkCalendar.isWorkday(LocalDate.of(2027, 1, 1)))
        assertEquals(true, CnWorkCalendar.isWorkday(LocalDate.of(2027, 12, 31)))
    }

    @Test
    fun `未公布年份不按周一至周五猜测`() {
        assertNull(CnWorkCalendar.isWorkday(LocalDate.of(2028, 1, 4)))
        assertNull(CnWorkCalendar.isWorkday(LocalDate.of(2023, 12, 29)))
    }

    @Test
    fun `工作日规则跨春节从节后首个工作日开始`() {
        val pattern = SchedulePattern.parse("CN_WORKDAY")!!
        val anchor = LocalDate.of(2026, 2, 13)

        assertEquals(
            LocalDate.of(2026, 2, 24),
            pattern.onOrAfter(anchor, LocalDate.of(2026, 2, 15)),
        )
        assertTrue(pattern.matches(anchor, LocalDate.of(2026, 2, 13)))
    }
}
