package com.wootodo.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 任务与日期的关系判断，列表、Widget、提醒和统计共用。 */
object TaskDateState {
    /**
     * 当前实例的结束日。
     *
     * 旧版重复任务每天/每 7 天推进一次，endDate 只是系列截止日，
     * 因此单个实例的有效期是 [startDate, startDate + repeatEveryDays - 1]，
     * 再受系列截止日约束。
     *
     * v3 高级规则只匹配当日：工作日序列不会从周五延续到周末，自定义间隔的
     * “当前期”也只在发生日成立；逾期由 isOverdue 判断。一次性任务仍使用
     * endDate，null 表示无限持续。
     */
    fun occurrenceEndDate(task: Task): LocalDate? {
        if (task.recurrence != TaskRecurrence.DAILY) return task.endDate
        val start = task.startDate ?: return null
        if (task.scheduleVersion == TaskScheduleRules.ADVANCED_VERSION) {
            // 与 macOS 对齐：v3 实例只在发生日当天有效；异常数据里截止日早于
            // 开始日时，仍不能把实例延长到截止日之后。
            val cutoff = task.endDate
            return if (cutoff != null && cutoff.isBefore(start)) cutoff else start
        }
        val span = if (task.scheduleVersion == TaskScheduleRules.VERSION) {
            task.repeatEveryDays.coerceAtLeast(1)
        } else {
            TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS
        }
        val naturalEnd = start.plusDays((span - 1).toLong())
        val cutoff = task.endDate ?: return naturalEnd
        return if (cutoff.isBefore(naturalEnd)) cutoff else naturalEnd
    }

    fun isOverdue(task: Task, today: LocalDate): Boolean {
        if (task.status != TaskStatus.PENDING) return false
        if (task.recurrence != TaskRecurrence.DAILY) {
            // 一次性任务 endDate=null 表示从开始日起无限持续，永远不会过期。
            if (task.endDate == null) return false
        } else if (task.startDate == null) {
            return false
        }
        return occurrenceEndDate(task)?.isBefore(today) == true
    }

    fun isActiveOn(task: Task, date: LocalDate): Boolean {
        val start = task.startDate ?: return false
        if (date.isBefore(start)) return false
        // 一次性任务没有结束日时从开始日持续有效；重复任务始终有当前 occurrence 窗口。
        val end = occurrenceEndDate(task) ?: return task.recurrence != TaskRecurrence.DAILY
        return !date.isAfter(end)
    }

    fun isRelevantOn(task: Task, date: LocalDate): Boolean {
        if (task.status != TaskStatus.PENDING) return false
        if (task.startDate == null && task.endDate == null) return true
        return isOverdue(task, date) || isActiveOn(task, date)
    }

    fun isSettledOn(task: Task, date: LocalDate, zoneId: ZoneId): Boolean {
        if (task.status == TaskStatus.PENDING) return false
        val settledAt = task.settledAt ?: return false
        return Instant.ofEpochMilli(settledAt).atZone(zoneId).toLocalDate() == date
    }
}
