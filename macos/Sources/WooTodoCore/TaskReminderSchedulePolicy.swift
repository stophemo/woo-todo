import Foundation

/// 一条待调度的任务提醒。`fireDate` 已按协议时区换算为绝对时间。
public struct TaskReminderCandidate: Equatable, Sendable {
    public let task: TodoTask
    public let fireDate: Date

    public init(task: TodoTask, fireDate: Date) {
        self.task = task
        self.fireDate = fireDate
    }
}

public enum TaskReminderSchedulePolicy {
    public static let protocolTimeZone = TimeZone(identifier: "Asia/Shanghai")!

    /// 应用活跃时滚动投影的未来天数。只读投影，不创建任务。
    public static let projectionWindowDays = 7

    /// 当前与未来窗口内需要注册的本地通知。
    ///
    /// 真实任务优先。每天重复的任务以每个 series 最新的真实实例为锚点，
    /// 按开始/结束日期跨度平移，并直接按提醒触发日定位未来窗口内的 occurrence；
    /// 只做内存投影，不调用结算器，也不写回任务库。只要相邻下一条已被删除，
    /// 整条序列就停止，避免越过 tombstone 复活。
    public static func candidates(
        tasks: [TodoTask],
        now: Date,
        deletedTaskIDs: Set<UUID> = [],
        windowDays: Int = projectionWindowDays
    ) -> [TaskReminderCandidate] {
        let calendar = TodoTask.protocolCalendar
        var candidates: [TaskReminderCandidate] = []
        var candidateIDs = Set<UUID>()
        var candidateOccurrenceKeys = Set<String>()
        let actualIDs = Set(tasks.map(\.id))
        let actualOccurrenceKeys = Set(tasks.compactMap { task -> String? in
            guard task.recurrence == .daily, let start = task.startDate else { return nil }
            return occurrenceKey(
                seriesID: task.seriesID,
                startDate: start,
                calendar: calendar
            )
        })

        func addCandidate(_ task: TodoTask, fireDate: Date) {
            guard task.status == .pending,
                  !deletedTaskIDs.contains(task.id),
                  fireDate > now,
                  !candidateIDs.contains(task.id) else { return }
            if let start = task.startDate, task.recurrence == .daily {
                let key = occurrenceKey(
                    seriesID: task.seriesID,
                    startDate: start,
                    calendar: calendar
                )
                guard candidateOccurrenceKeys.insert(key).inserted else { return }
            }
            candidateIDs.insert(task.id)
            candidates.append(TaskReminderCandidate(task: task, fireDate: fireDate))
        }

        // 已存在的真实任务优先于投影，pending 任务按展示顺序排在最前。
        for task in tasks.sorted(by: TodoTask.displayOrder) {
            guard let fireDate = fireDate(for: task) else { continue }
            addCandidate(task, fireDate: fireDate)
        }

        guard windowDays > 0 else { return sorted(candidates) }
        let today = calendar.startOfDay(for: now)
        guard let horizonDay = calendar.date(
            byAdding: .day,
            value: windowDays,
            to: today
        ) else { return sorted(candidates) }

        for series in reminderSeries(from: tasks, calendar: calendar) {
            // 相邻的下一条 occurrence 已被删除时，结算器不会继续生成后续任务。
            guard !series.isTombstoned(1, in: deletedTaskIDs) else { continue }

            var index = max(1, series.indexNear(today))
            while let occurrence = series.occurrence(at: index) {
                guard let triggerDate = occurrence.reminderDate ?? occurrence.startDate else {
                    break
                }
                guard calendar.startOfDay(for: triggerDate) <= horizonDay else { break }
                // 遇到 tombstone 后停止整条序列，不能跳过它去投影更远的 occurrence。
                guard !deletedTaskIDs.contains(occurrence.id) else { break }

                let key = occurrenceKey(
                    seriesID: occurrence.seriesID,
                    startDate: occurrence.startDate ?? triggerDate,
                    calendar: calendar
                )
                // 真实实例（无论完成、放弃还是 pending）都优先于同一天的投影。
                if !actualIDs.contains(occurrence.id),
                   !actualOccurrenceKeys.contains(key),
                   let fireDate = fireDate(for: occurrence) {
                    addCandidate(occurrence, fireDate: fireDate)
                }
                index += 1
            }
        }

        return sorted(candidates)
    }

    public static func fireDate(
        for task: TodoTask,
        timeZone: TimeZone = protocolTimeZone
    ) -> Date? {
        guard task.status == .pending,
              let date = task.reminderDate ?? task.startDate ?? task.endDate,
              let reminderTime = task.reminderTime else { return nil }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        var components = calendar.dateComponents([.year, .month, .day], from: date)
        components.timeZone = timeZone
        components.hour = reminderTime.hour
        components.minute = reminderTime.minute
        components.second = 0
        return calendar.date(from: components)
    }

    private static func sorted(
        _ candidates: [TaskReminderCandidate]
    ) -> [TaskReminderCandidate] {
        candidates.sorted { lhs, rhs in
            if lhs.fireDate != rhs.fireDate { return lhs.fireDate < rhs.fireDate }
            return TodoTask.displayOrder(lhs.task, rhs.task)
        }
    }

    private static func occurrenceKey(
        seriesID: UUID,
        startDate: Date,
        calendar: Calendar
    ) -> String {
        let components = calendar.dateComponents([.year, .month, .day], from: startDate)
        return String(
            format: "%@|%04d-%02d-%02d",
            seriesID.uuidString.lowercased(),
            components.year ?? 0,
            components.month ?? 0,
            components.day ?? 0
        )
    }

    /// 每个 series 只保留开始日期最新的真实实例作为锚点，并记录跨度与提醒偏移。
    private static func reminderSeries(
        from tasks: [TodoTask],
        calendar: Calendar
    ) -> [ReminderSeries] {
        var latestBySeries: [UUID: TodoTask] = [:]
        for task in tasks {
            guard task.recurrence == .daily,
                  task.startDate != nil,
                  task.endDate != nil else { continue }
            if let current = latestBySeries[task.seriesID] {
                if isLater(task, than: current, calendar: calendar) {
                    latestBySeries[task.seriesID] = task
                }
            } else {
                latestBySeries[task.seriesID] = task
            }
        }
        return latestBySeries.values.compactMap {
            ReminderSeries(anchor: $0, calendar: calendar)
        }
    }

    private static func isLater(
        _ lhs: TodoTask,
        than rhs: TodoTask,
        calendar: Calendar
    ) -> Bool {
        guard let lhsStart = lhs.startDate, let rhsStart = rhs.startDate else {
            return false
        }
        let lhsDay = calendar.startOfDay(for: lhsStart)
        let rhsDay = calendar.startOfDay(for: rhsStart)
        if lhsDay != rhsDay { return lhsDay > rhsDay }
        if lhs.updatedAt != rhs.updatedAt { return lhs.updatedAt > rhs.updatedAt }
        return lhs.id.uuidString.lowercased() > rhs.id.uuidString.lowercased()
    }

    private struct ReminderSeries {
        let anchor: TodoTask
        let anchorStart: Date
        let anchorEnd: Date
        let anchorReminderDate: Date
        let explicitReminderDate: Date?
        let periodDays: Int
        let calendar: Calendar

        init?(anchor: TodoTask, calendar: Calendar) {
            guard anchor.recurrence == .daily,
                  let start = anchor.startDate,
                  let end = anchor.endDate else { return nil }
            let startDay = calendar.startOfDay(for: start)
            let endDay = calendar.startOfDay(for: end)
            guard startDay <= endDay,
                  let span = calendar.dateComponents(
                      [.day],
                      from: startDay,
                      to: endDay
                  ).day,
                  span >= 0 else { return nil }
            let periodDays = span + 1
            guard periodDays > 0 else { return nil }

            self.anchor = anchor
            self.anchorStart = startDay
            self.anchorEnd = endDay
            self.anchorReminderDate = calendar.startOfDay(
                for: anchor.reminderDate ?? start
            )
            self.explicitReminderDate = anchor.reminderDate.map {
                calendar.startOfDay(for: $0)
            }
            self.periodDays = periodDays
            self.calendar = calendar
        }

        func occurrence(at index: Int) -> TodoTask? {
            guard index >= 0 else { return nil }
            let shift = index * periodDays
            guard let start = calendar.date(byAdding: .day, value: shift, to: anchorStart),
                  let end = calendar.date(byAdding: .day, value: shift, to: anchorEnd) else {
                return nil
            }
            let occurrenceReminderDate: Date?
            if let explicitReminderDate {
                guard let shiftedReminder = calendar.date(
                    byAdding: .day,
                    value: shift,
                    to: explicitReminderDate
                ) else { return nil }
                occurrenceReminderDate = shiftedReminder
            } else {
                occurrenceReminderDate = nil
            }
            return try? TodoTask(
                id: RecurringTaskSettler.occurrenceID(
                    seriesID: anchor.seriesID,
                    startDate: start
                ),
                seriesID: anchor.seriesID,
                title: anchor.title,
                categoryID: anchor.categoryID,
                startDate: start,
                endDate: end,
                sortIndex: anchor.sortIndex,
                createdAt: anchor.createdAt,
                updatedAt: anchor.updatedAt,
                reminderTime: anchor.reminderTime,
                reminderDate: occurrenceReminderDate,
                recurrence: .daily
            )
        }

        func isTombstoned(_ index: Int, in deletedTaskIDs: Set<UUID>) -> Bool {
            guard let occurrence = occurrence(at: index) else { return false }
            return deletedTaskIDs.contains(occurrence.id)
        }

        /// 与 `now` 当天或之前最近的 occurrence 序号，可能为负。
        func indexNear(_ day: Date) -> Int {
            let days = calendar.dateComponents(
                [.day],
                from: anchorReminderDate,
                to: calendar.startOfDay(for: day)
            ).day ?? 0
            return floorDiv(days, by: periodDays)
        }

        private func floorDiv(_ value: Int, by divisor: Int) -> Int {
            let quotient = value / divisor
            return value % divisor < 0 ? quotient - 1 : quotient
        }
    }
}
