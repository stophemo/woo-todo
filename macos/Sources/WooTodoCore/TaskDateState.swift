import Foundation

/// 任务与日期的关系判断，列表、悬浮面板与提醒共用。
public enum TaskDateState {
    /// 当前实例的结束日。
    ///
    /// 重复任务按周期推进，`endDate` 只是系列截止日；单个实例的有效期是
    /// `[startDate, startDate + periodDays - 1]`，再受系列截止日约束。
    /// 一次性任务仍使用 `endDate`，nil 表示从开始日起无限持续。
    public static func occurrenceEndDate(
        _ task: TodoTask,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> Date? {
        guard task.recurrence.isRepeating, let start = task.startDate else {
            return task.endDate
        }
        let startDay = calendar.startOfDay(for: start)
        // v3 规则任务只在当天有效；下一期由规则决定，不按固定周期顺延。
        if task.scheduleVersion >= 3 {
            if let cutoff = task.endDate.map({ calendar.startOfDay(for: $0) }) {
                return min(cutoff, startDay)
            }
            return startDay
        }
        let span = max(task.recurrence.periodDays, 1)
        guard let naturalEnd = calendar.date(
            byAdding: .day,
            value: span - 1,
            to: startDay
        ) else { return task.endDate }
        guard let cutoff = task.endDate.map({ calendar.startOfDay(for: $0) }) else {
            return naturalEnd
        }
        return min(cutoff, naturalEnd)
    }

    public static func isOverdue(
        _ task: TodoTask,
        on date: Date,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> Bool {
        guard task.status == .pending else { return false }
        guard let end = occurrenceEndDate(task, calendar: calendar) else { return false }
        return calendar.startOfDay(for: end) < calendar.startOfDay(for: date)
    }

    public static func isActive(
        _ task: TodoTask,
        on date: Date,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> Bool {
        guard let start = task.startDate else { return false }
        let day = calendar.startOfDay(for: date)
        let startDay = calendar.startOfDay(for: start)
        guard startDay <= day else { return false }
        if task.recurrence.isRepeating {
            guard let end = occurrenceEndDate(task, calendar: calendar) else {
                return false
            }
            return day <= calendar.startOfDay(for: end)
        }
        guard let end = task.endDate else { return true }
        return day <= calendar.startOfDay(for: end)
    }

    public static func isRelevant(
        _ task: TodoTask,
        on date: Date,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> Bool {
        guard task.status == .pending else { return false }
        if task.startDate == nil && task.endDate == nil { return true }
        return isOverdue(task, on: date, calendar: calendar) ||
            isActive(task, on: date, calendar: calendar)
    }

    public static func isSettled(
        _ task: TodoTask,
        on date: Date,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> Bool {
        guard task.status != .pending, let completedAt = task.completedAt else {
            return false
        }
        return calendar.isDate(completedAt, inSameDayAs: date)
    }
}
