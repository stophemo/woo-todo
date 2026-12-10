package com.wootodo.domain

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * v3 重复规则。
 *
 * 字符串是跨端协议，只能使用以下规范形式：
 *
 * - `CN_WORKDAY`：中国大陆实际工作日（调用 [CnWorkCalendar]，未知年份不猜测）
 * - `D:n`：每 n 天，1 <= n <= 99
 * - `W:n:digits`：每 n 周的指定 ISO 星期（1=周一...7=周日，升序且不重复）
 * - `M:n:(1..31|L)`：每 n 个月的第几天或最后一天
 * - `Y:n:MM-DD`：每 n 年的指定月日，闰日遇到平年夹紧到 2 月 28 日
 *
 * 所有规则都以系列首期 [onOrAfter] 的 anchor 为相位起点，并且只返回
 * `>= max(anchor, date)` 的最近一次发生。规则本身不修改，例如 `M:1:31`
 * 在二月返回 28/29 日后，三月仍按 31 日计算。
 */
sealed class SchedulePattern {
    /**
     * 返回不早于 `max(anchor, date)` 的最近一次发生。
     *
     * 工作日规则在所需年份的日历数据未知时返回 null；调用方必须保留序列，
     * 等数据可用后再继续，不能假设周一至周五都是工作日。
     */
    abstract fun onOrAfter(anchor: LocalDate, date: LocalDate): LocalDate?

    /** 供 UI 展示的简体中文摘要。 */
    abstract fun label(): String

    /** 两次发生之间的最大天数，用于从某个日期向前定位上一期。 */
    internal abstract val maximumGapDays: Long

    /** date 当天是否是一次发生。 */
    fun matches(anchor: LocalDate, date: LocalDate): Boolean =
        onOrAfter(anchor, date) == date

    /**
     * 返回不晚于 [date] 且不早于 anchor 的最近一次发生。
     *
     * 只在提醒投影内部用来定位 now 附近的 occurrence，不参与结算主路径。
     * 各规则的最大间隔有上界，因此不需要从 anchor 开始逐日扫描多年。
     */
    internal fun previousOnOrBefore(anchor: LocalDate, date: LocalDate): LocalDate? {
        if (date.isBefore(anchor)) return null
        val searchStart = maxOf(anchor, date.minusDays(maximumGapDays))
        var candidate = onOrAfter(anchor, searchStart) ?: return null
        var previous: LocalDate? = null
        while (!candidate.isAfter(date)) {
            previous = candidate
            candidate = onOrAfter(anchor, candidate.plusDays(1)) ?: break
        }
        return previous
    }

    companion object {
        private val DAILY = Regex("""D:([1-9][0-9]?)""")
        private val WEEKLY = Regex("""W:([1-9][0-9]?):([1-7]+)""")
        private val MONTHLY = Regex("""M:([1-9][0-9]?):(L|[1-9][0-9]?)""")
        private val YEARLY = Regex("""Y:([1-9][0-9]?):([0-9]{2})-([0-9]{2})""")

        fun parse(raw: String): SchedulePattern? {
            // 规则字符串是跨端协议，必须与 JSON Schema 的锚定 pattern 一致；
            // 不能 trim，否则带首尾空白的坏数据会被静默接受并写回各端。
            val value = raw
            if (value.isEmpty()) return null
            if (value == "CN_WORKDAY") return Workday

            DAILY.matchEntire(value)?.let { match ->
                val every = match.groupValues[1].toIntOrNull() ?: return null
                if (every !in 1..99) return null
                return EveryDays(every)
            }

            WEEKLY.matchEntire(value)?.let { match ->
                val every = match.groupValues[1].toIntOrNull() ?: return null
                if (every !in 1..99) return null
                val digits = match.groupValues[2]
                val weekdays = digits.map { it - '0' }
                if (weekdays.any { it !in 1..7 }) return null
                if (weekdays.zipWithNext().any { (left, right) -> left >= right }) return null
                return EveryWeeks(every, weekdays)
            }

            MONTHLY.matchEntire(value)?.let { match ->
                val every = match.groupValues[1].toIntOrNull() ?: return null
                if (every !in 1..99) return null
                val dayText = match.groupValues[2]
                if (dayText == "L") return EveryMonths(every, null)
                val day = dayText.toIntOrNull() ?: return null
                if (day !in 1..31) return null
                return EveryMonths(every, day)
            }

            YEARLY.matchEntire(value)?.let { match ->
                val every = match.groupValues[1].toIntOrNull() ?: return null
                if (every !in 1..99) return null
                val month = match.groupValues[2].toIntOrNull() ?: return null
                val day = match.groupValues[3].toIntOrNull() ?: return null
                if (month !in 1..12) return null
                val monthDay = runCatching { MonthDay.of(month, day) }.getOrNull() ?: return null
                return EveryYears(every, monthDay)
            }

            return null
        }
    }

    private object Workday : SchedulePattern() {
        override val maximumGapDays: Long = 62

        override fun onOrAfter(anchor: LocalDate, date: LocalDate): LocalDate? {
            var candidate = if (date.isAfter(anchor)) date else anchor
            // 国内最长连续假期也远小于一个月；上限只防御损坏的日历数据。
            repeat(62) {
                val workday = CnWorkCalendar.isWorkday(candidate) ?: return null
                if (workday) return candidate
                candidate = candidate.plusDays(1)
            }
            return null
        }

        override fun label(): String = "每个工作日"
    }

    private data class EveryDays(val every: Int) : SchedulePattern() {
        override val maximumGapDays: Long = every.toLong()

        override fun onOrAfter(anchor: LocalDate, date: LocalDate): LocalDate {
            val floor = if (date.isAfter(anchor)) date else anchor
            val passed = ChronoUnit.DAYS.between(anchor, floor)
            val steps = Math.floorDiv(passed + every - 1, every.toLong())
            return anchor.plusDays(steps * every)
        }

        override fun label(): String =
            if (every == 1) "每天" else "每 $every 天"
    }

    private data class EveryWeeks(
        val every: Int,
        val weekdays: List<Int>,
    ) : SchedulePattern() {
        override val maximumGapDays: Long = every.toLong() * 7

        override fun onOrAfter(anchor: LocalDate, date: LocalDate): LocalDate {
            val floor = if (date.isAfter(anchor)) date else anchor
            val anchorMonday = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val floorMonday = floor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val weeks = ChronoUnit.WEEKS.between(anchorMonday, floorMonday)
            var block = Math.floorDiv(weeks, every.toLong())

            repeat(2) {
                val blockMonday = anchorMonday.plusWeeks(block * every)
                val candidate = weekdays.asSequence()
                    .map { blockMonday.plusDays((it - 1).toLong()) }
                    .firstOrNull { !it.isBefore(floor) }
                if (candidate != null) return candidate
                block += 1
            }
            // 理论上第一轮之后最多再进一个块；保留安全兜底。
            var blockMonday = anchorMonday.plusWeeks(block * every)
            while (true) {
                val candidate = weekdays.asSequence()
                    .map { blockMonday.plusDays((it - 1).toLong()) }
                    .firstOrNull { !it.isBefore(floor) }
                if (candidate != null) return candidate
                blockMonday = blockMonday.plusWeeks(every.toLong())
            }
        }

        override fun label(): String {
            val days = weekdays.joinToString("、") {
                when (it) {
                    1 -> "周一"
                    2 -> "周二"
                    3 -> "周三"
                    4 -> "周四"
                    5 -> "周五"
                    6 -> "周六"
                    else -> "周日"
                }
            }
            return if (every == 1) "每周 $days" else "每 $every 周 $days"
        }
    }

    private data class EveryMonths(
        val every: Int,
        /** null 表示 L（月末），否则保留原始 day，夹紧只作用于单次计算。 */
        val dayOfMonth: Int?,
    ) : SchedulePattern() {
        override val maximumGapDays: Long = every.toLong() * 31

        override fun onOrAfter(anchor: LocalDate, date: LocalDate): LocalDate {
            val floor = if (date.isAfter(anchor)) date else anchor
            val anchorMonth = anchor.year.toLong() * 12 + anchor.monthValue - 1
            val floorMonth = floor.year.toLong() * 12 + floor.monthValue - 1
            var block = Math.floorDiv(floorMonth - anchorMonth, every.toLong())

            repeat(2) {
                val candidateMonth = anchorMonth + block * every
                val candidate = occurrenceInMonth(candidateMonth)
                if (!candidate.isBefore(floor)) return candidate
                block += 1
            }
            var candidateMonth = anchorMonth + block * every
            while (true) {
                val candidate = occurrenceInMonth(candidateMonth)
                if (!candidate.isBefore(floor)) return candidate
                candidateMonth += every
            }
        }

        private fun occurrenceInMonth(monthIndex: Long): LocalDate {
            val year = Math.floorDiv(monthIndex, 12L).toInt()
            val month = Math.floorMod(monthIndex, 12L).toInt() + 1
            val yearMonth = YearMonth.of(year, month)
            val day = dayOfMonth?.coerceAtMost(yearMonth.lengthOfMonth())
                ?: yearMonth.lengthOfMonth()
            return yearMonth.atDay(day)
        }

        override fun label(): String {
            val dayLabel = dayOfMonth?.let { "$it 日" } ?: "最后一天"
            return if (every == 1) "每月 $dayLabel" else "每 $every 个月 $dayLabel"
        }
    }

    private data class EveryYears(
        val every: Int,
        val monthDay: MonthDay,
    ) : SchedulePattern() {
        override val maximumGapDays: Long = every.toLong() * 366

        override fun onOrAfter(anchor: LocalDate, date: LocalDate): LocalDate {
            val floor = if (date.isAfter(anchor)) date else anchor
            var block = Math.floorDiv(
                (floor.year - anchor.year).toLong(),
                every.toLong(),
            )
            repeat(2) {
                val candidate = monthDay.atYear(anchor.year + (block * every).toInt())
                if (!candidate.isBefore(floor)) return candidate
                block += 1
            }
            var year = anchor.year + (block * every).toInt()
            while (true) {
                val candidate = monthDay.atYear(year)
                if (!candidate.isBefore(floor)) return candidate
                year += every
            }
        }

        override fun label(): String {
            val month = monthDay.monthValue
            val day = monthDay.dayOfMonth
            return if (every == 1) "每年 $month 月 $day 日" else "每 $every 年 $month 月 $day 日"
        }
    }
}
