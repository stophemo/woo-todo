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
    /// 真实任务优先。每天/每周重复的任务以每个 series 最新的真实实例为锚点，
    /// 按固定周期和同一系列截止日投影未来窗口内的 occurrence；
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
        var candidateSeriesFireDays = Set<String>()
        let actualIDs = Set(tasks.map(\.id))
        let actualOccurrenceKeys = Set(tasks.compactMap { task -> String? in
            guard task.recurrence.isRepeating, let start = task.startDate else { return nil }
            return occurrenceKey(
                seriesID: task.seriesID,
                startDate: start,
                calendar: calendar
            )
        })
        // 结算器和提醒共用同一条 series 的停用规则：最新成员改成 once/无日期后，
        // 旧的历史重复实例不能再产生投影或真实提醒。
        let groupedTasks = Dictionary(grouping: tasks, by: \.seriesID)
        let seriesList = reminderSeries(
            from: groupedTasks,
            deletedTaskIDs: deletedTaskIDs,
            calendar: calendar
        )
        let patternSeriesList = groupedTasks.values.compactMap {
            PatternReminderSeries(
                group: $0,
                deletedTaskIDs: deletedTaskIDs,
                calendar: calendar
            )
        }
        let activeAnchorIDs = Set(seriesList.map(\.anchor.id))
            .union(patternSeriesList.map(\.anchor.id))

        func addCandidate(_ task: TodoTask, fireDate: Date) {
            guard task.status == .pending,
                  !deletedTaskIDs.contains(task.id),
                  fireDate > now,
                  !candidateIDs.contains(task.id) else { return }
            if let start = task.startDate, task.recurrence.isRepeating {
                let key = occurrenceKey(
                    seriesID: task.seriesID,
                    startDate: start,
                    calendar: calendar
                )
                guard candidateOccurrenceKeys.insert(key).inserted else { return }
            }
            // 正偏移的首个通知日可能覆盖多个 occurrence；每个 series 每天
            // 只保留一条通知，真实实例先加入，因此投影不会重复打扰。
            if task.recurrence.isRepeating,
               let reminder = task.reminderDate ?? task.startDate {
                let key = seriesFireKey(
                    seriesID: task.seriesID,
                    day: reminder,
                    calendar: calendar
                )
                guard candidateSeriesFireDays.insert(key).inserted else { return }
            }
            candidateIDs.insert(task.id)
            candidates.append(TaskReminderCandidate(task: task, fireDate: fireDate))
        }

        // 已存在的真实任务优先于投影，pending 任务按展示顺序排在最前。
        // 重复序列只允许当前锚点实例提醒，历史 pending 实例不能继续骚扰用户。
        for task in tasks.sorted(by: TodoTask.displayOrder) {
            guard let fireDate = fireDate(for: task) else { continue }
            if task.recurrence.isRepeating && !activeAnchorIDs.contains(task.id) {
                continue
            }
            // v3 锚点可能不是规则发生日（例如周五首期配 W:2:13），
            // 它只用于确定相位，不能作为真实提醒投递。
            if task.scheduleVersion >= 3,
               task.recurrence.isRepeating,
               let start = task.startDate,
               let series = patternSeriesList.first(where: { $0.anchor.id == task.id }),
               !series.pattern.matches(
                   anchor: series.patternAnchor,
                   date: start,
                   calendar: calendar
               ) {
                continue
            }
            addCandidate(task, fireDate: fireDate)
        }

        guard windowDays > 0 else { return sorted(candidates) }
        let today = calendar.startOfDay(for: now)
        guard let horizonDay = calendar.date(
            byAdding: .day,
            value: windowDays,
            to: today
        ) else { return sorted(candidates) }

        for series in patternSeriesList {
            guard !deletedTaskIDs.contains(series.anchor.id) else { continue }
            let offset = series.reminderOffsetDays ?? 0
            let searchDay = calendar.date(
                byAdding: .day,
                value: -abs(offset),
                to: today
            ) ?? today
            var lowerBound = calendar.date(
                byAdding: .day,
                value: 1,
                to: series.anchorStart
            ) ?? series.anchorStart
            if series.anchor.status != .pending {
                let settlementDay = calendar.startOfDay(
                    for: series.anchor.completedAt ?? series.anchor.updatedAt
                )
                if let afterSettlement = calendar.date(
                    byAdding: .day,
                    value: 1,
                    to: settlementDay
                ) {
                    lowerBound = max(lowerBound, afterSettlement)
                }
            }
            let scanStart = max(lowerBound, searchDay)
            guard var start = series.pattern.onOrAfter(
                anchor: series.patternAnchor,
                date: scanStart,
                calendar: calendar
            ) else { continue }
            if series.hasTombstone(before: start, in: deletedTaskIDs) { continue }
            let lastStart = calendar.date(
                byAdding: .day,
                value: max(0, -offset),
                to: horizonDay
            ) ?? horizonDay
            while start <= lastStart {
                if let deadline = series.seriesDeadline, start > deadline { break }
                let occurrenceID = RecurringTaskSettler.occurrenceID(
                    seriesID: series.anchor.seriesID,
                    startDate: start
                )
                guard !deletedTaskIDs.contains(occurrenceID) else { break }
                if start >= lowerBound,
                   let occurrence = series.occurrence(at: start),
                   let triggerDate = occurrence.reminderDate ?? occurrence.startDate,
                   calendar.startOfDay(for: triggerDate) <= horizonDay,
                   let fireDate = fireDate(for: occurrence) {
                    addCandidate(occurrence, fireDate: fireDate)
                }
                guard let next = series.pattern.onOrAfter(
                    anchor: series.patternAnchor,
                    date: calendar.date(byAdding: .day, value: 1, to: start) ?? start,
                    calendar: calendar
                ), next > start else { break }
                start = next
            }
        }

        for series in seriesList {
            // 锚点本身被删除时整条序列停止，不能从历史继续推进。
            guard !series.isTombstoned(0, in: deletedTaskIDs) else { continue }

            var index = max(series.firstProjectionIndex, series.indexNear(today))
            // 上一期在窗口起点当天完成或自动放弃后，当天不能再额外投影一期；
            // 从完成日的下一对齐期开始恢复相位。
            index = max(index, series.firstProjectionAfterSettlementIndex)
            // 从锚点到窗口起点之间若有任何 tombstone，序列已经终止。
            if series.firstTombstoneIndex(before: index, in: deletedTaskIDs) != nil {
                continue
            }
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

    private static func seriesFireKey(
        seriesID: UUID,
        day: Date,
        calendar: Calendar
    ) -> String {
        let components = calendar.dateComponents([.year, .month, .day], from: day)
        return String(
            format: "%@|%04d-%02d-%02d",
            seriesID.uuidString.lowercased(),
            components.year ?? 0,
            components.month ?? 0,
            components.day ?? 0
        )
    }

    /// 每个 series 只保留开始日期最新的重复实例作为锚点；最新成员一旦改成
    /// once/无日期就关闭整条序列。锚点被删除时也不再生效。
    private static func reminderSeries(
        from groupedTasks: [UUID: [TodoTask]],
        deletedTaskIDs: Set<UUID>,
        calendar: Calendar
    ) -> [ReminderSeries] {
        groupedTasks.values.compactMap { group in
            let sortedByUpdate = group.sorted {
                isOrderedBefore($0, $1, startFirst: false, calendar: calendar)
            }
            guard let latestOverall = sortedByUpdate.last,
                  !deletedTaskIDs.contains(latestOverall.id),
                  latestOverall.recurrence.isRepeating,
                  latestOverall.startDate != nil,
                  latestOverall.scheduleVersion < 3 else { return nil }

            let sortedByStart = group.filter {
                $0.recurrence.isRepeating && $0.startDate != nil
            }.sorted {
                isOrderedBefore($0, $1, startFirst: true, calendar: calendar)
            }
            guard let anchor = sortedByStart.last,
                  !deletedTaskIDs.contains(anchor.id) else { return nil }
            return ReminderSeries(anchor: anchor, calendar: calendar)
        }
    }

    private static func isOrderedBefore(
        _ lhs: TodoTask,
        _ rhs: TodoTask,
        startFirst: Bool,
        calendar: Calendar
    ) -> Bool {
        let lhsStart = lhs.startDate.map { calendar.startOfDay(for: $0) } ?? .distantPast
        let rhsStart = rhs.startDate.map { calendar.startOfDay(for: $0) } ?? .distantPast
        if startFirst && lhsStart != rhsStart { return lhsStart < rhsStart }
        if lhs.updatedAt != rhs.updatedAt { return lhs.updatedAt < rhs.updatedAt }
        if !startFirst && lhsStart != rhsStart { return lhsStart < rhsStart }
        return lhs.id.uuidString.lowercased() < rhs.id.uuidString.lowercased()
    }

    /// v3 规则系列的内存投影。规则锚点取同规则最早的真实实例，
    /// 每期提醒日始终是“本期开始日 + 相对首期的固定天数”。
    private struct PatternReminderSeries {
        let anchor: TodoTask
        let pattern: SchedulePattern
        let patternAnchor: Date
        let anchorStart: Date
        let seriesDeadline: Date?
        let reminderOffsetDays: Int?
        let calendar: Calendar

        init?(
            group: [TodoTask],
            deletedTaskIDs: Set<UUID>,
            calendar: Calendar
        ) {
            let sortedByUpdate = group.sorted {
                TaskReminderSchedulePolicy.isOrderedBefore(
                    $0,
                    $1,
                    startFirst: false,
                    calendar: calendar
                )
            }
            guard let latestOverall = sortedByUpdate.last,
                  !deletedTaskIDs.contains(latestOverall.id),
                  latestOverall.scheduleVersion >= 3,
                  latestOverall.recurrence.isRepeating,
                  latestOverall.startDate != nil,
                  let rule = latestOverall.repeatRule,
                  let parsed = SchedulePattern(raw: rule) else { return nil }
            let candidates = group.filter {
                !deletedTaskIDs.contains($0.id)
                    && $0.scheduleVersion >= 3
                    && $0.recurrence.isRepeating
                    && $0.repeatRule == rule
                    && $0.startDate != nil
            }
            guard let anchor = candidates.max(by: {
                guard let lhs = $0.startDate, let rhs = $1.startDate else { return false }
                return calendar.startOfDay(for: lhs) < calendar.startOfDay(for: rhs)
            }), let anchorStartRaw = anchor.startDate else {
                return nil
            }
            let anchorStart = calendar.startOfDay(for: anchorStartRaw)
            guard let earliest = candidates.min(by: {
                guard let lhs = $0.startDate, let rhs = $1.startDate else { return false }
                return calendar.startOfDay(for: lhs) < calendar.startOfDay(for: rhs)
            }), let earliestRaw = earliest.startDate else { return nil }
            let patternAnchor = calendar.startOfDay(for: earliestRaw)
            let deadline = anchor.endDate.map { calendar.startOfDay(for: $0) }
            if let deadline, deadline < anchorStart { return nil }
            // 提醒相位与结算保持一致：优先使用首期实例的提醒日，首期没有时
            // 才退回最新实例，避免两端从不同实例推导相对偏移。
            let offset: Int?
            if let earliestReminder = earliest.reminderDate {
                offset = calendar.dateComponents(
                    [.day],
                    from: patternAnchor,
                    to: calendar.startOfDay(for: earliestReminder)
                ).day
            } else if let latestReminder = anchor.reminderDate {
                offset = calendar.dateComponents(
                    [.day],
                    from: anchorStart,
                    to: calendar.startOfDay(for: latestReminder)
                ).day
            } else {
                offset = nil
            }
            self.anchor = anchor
            self.pattern = parsed
            self.patternAnchor = patternAnchor
            self.anchorStart = anchorStart
            self.seriesDeadline = deadline
            self.reminderOffsetDays = offset
            self.calendar = calendar
        }

        func occurrence(at start: Date) -> TodoTask? {
            let reminderDate = reminderOffsetDays.flatMap {
                calendar.date(byAdding: .day, value: $0, to: start)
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
                endDate: seriesDeadline,
                sortIndex: anchor.sortIndex,
                createdAt: anchor.createdAt,
                updatedAt: anchor.updatedAt,
                reminderTime: anchor.reminderTime,
                reminderDate: reminderDate,
                recurrence: .daily,
                repeatEveryDays: 1,
                alarmEnabled: false,
                scheduleVersion: 3,
                repeatRule: anchor.repeatRule,
                reminderMode: anchor.reminderMode
            )
        }

        func hasTombstone(
            before start: Date,
            in deletedTaskIDs: Set<UUID>
        ) -> Bool {
            guard !deletedTaskIDs.isEmpty else { return false }
            guard var cursor = pattern.onOrAfter(
                anchor: patternAnchor,
                date: calendar.date(byAdding: .day, value: 1, to: anchorStart) ?? anchorStart,
                calendar: calendar
            ) else { return false }
            while cursor < start {
                if deletedTaskIDs.contains(
                    RecurringTaskSettler.occurrenceID(
                        seriesID: anchor.seriesID,
                        startDate: cursor
                    )
                ) {
                    return true
                }
                guard let next = pattern.onOrAfter(
                    anchor: patternAnchor,
                    date: calendar.date(byAdding: .day, value: 1, to: cursor) ?? cursor,
                    calendar: calendar
                ), next > cursor else { return false }
                cursor = next
            }
            return false
        }
    }

    private struct ReminderSeries {
        let anchor: TodoTask
        let anchorStart: Date
        /// 固定系列截止日；nil 表示无限重复。
        let seriesDeadline: Date?
        /// 系列锚点的提醒日；nil 表示按每一项的开始日提醒。
        let anchorReminderDay: Date?
        /// 相对锚点开始日的原始偏移；负数为提前提醒，非负为首个通知日。
        let reminderOffsetDays: Int?
        let periodDays: Int
        let calendar: Calendar

        init?(anchor: TodoTask, calendar: Calendar) {
            guard anchor.recurrence.isRepeating,
                  let start = anchor.startDate else { return nil }
            let startDay = calendar.startOfDay(for: start)
            let deadline: Date?
            if anchor.scheduleVersion >= 2 {
                deadline = anchor.endDate.map { calendar.startOfDay(for: $0) }
            } else {
                let legacyEnd = anchor.endDate.map { calendar.startOfDay(for: $0) }
                if let legacyEnd, legacyEnd < startDay { return nil }
                deadline = legacyEnd.flatMap { $0 > startDay ? $0 : nil }
            }
            if let deadline, deadline < startDay { return nil }

            let periodDays = anchor.recurrence.periodDays
            var offset: Int?
            var reminderDay: Date?
            if let reminder = anchor.reminderDate {
                let day = calendar.startOfDay(for: reminder)
                reminderDay = day
                offset = calendar.dateComponents(
                    [.day],
                    from: startDay,
                    to: day
                ).day ?? 0
            }

            self.anchor = anchor
            self.anchorStart = startDay
            self.seriesDeadline = deadline
            self.anchorReminderDay = reminderDay
            self.reminderOffsetDays = offset
            self.periodDays = periodDays
            self.calendar = calendar
        }

        /// 正偏移的首次提醒可能晚于多个 occurrence 的开始日；投影必须从
        /// 第一个越过首个通知日的 occurrence 开始，否则会为同一提醒日
        /// 再造一条更早的假实例。负偏移仍从下一期开始投影。
        var firstProjectionIndex: Int {
            guard let offset = reminderOffsetDays, offset >= 0, periodDays > 0 else {
                return 1
            }
            return max(1, (offset + periodDays - 1) / periodDays)
        }

        func occurrenceReminderDate(for start: Date, index: Int) -> Date? {
            guard let offset = reminderOffsetDays,
                  let anchorReminderDay else { return nil }
            if offset < 0 {
                return calendar.date(
                    byAdding: .day,
                    value: index * periodDays,
                    to: anchorReminderDay
                )
            }
            // 首个通知日尚未过去时，锚点周期及提前生成的当前实例都沿用
            // 这一通知日；越过之后按固定间隔推进，保持相位不再取模。
            if anchorReminderDay >= start { return anchorReminderDay }
            let gap = calendar.dateComponents(
                [.day],
                from: anchorReminderDay,
                to: start
            ).day ?? 0
            let jumps = (gap + periodDays - 1) / periodDays
            return calendar.date(
                byAdding: .day,
                value: jumps * periodDays,
                to: anchorReminderDay
            )
        }

        func occurrence(at index: Int) -> TodoTask? {
            guard index >= 0 else { return nil }
            let shift = index * periodDays
            guard let start = calendar.date(byAdding: .day, value: shift, to: anchorStart) else {
                return nil
            }
            // 系列截止日固定，不随每一期平移；超过截止日就不再投影。
            if let seriesDeadline, start > seriesDeadline { return nil }
            let occurrenceReminderDate = occurrenceReminderDate(for: start, index: index)
            return try? TodoTask(
                id: RecurringTaskSettler.occurrenceID(
                    seriesID: anchor.seriesID,
                    startDate: start
                ),
                seriesID: anchor.seriesID,
                title: anchor.title,
                categoryID: anchor.categoryID,
                startDate: start,
                endDate: seriesDeadline,
                sortIndex: anchor.sortIndex,
                createdAt: anchor.createdAt,
                updatedAt: anchor.updatedAt,
                reminderTime: anchor.reminderTime,
                reminderDate: occurrenceReminderDate,
                recurrence: anchor.recurrence,
                repeatEveryDays: periodDays,
                alarmEnabled: anchor.alarmEnabled,
                scheduleVersion: 2
            )
        }

        func isTombstoned(_ index: Int, in deletedTaskIDs: Set<UUID>) -> Bool {
            guard index >= 0,
                  let id = index == 0 ? anchor.id : occurrence(at: index)?.id else {
                return false
            }
            return deletedTaskIDs.contains(id)
        }

        /// 返回 [0, endIndex) 内最早被删除的 occurrence。
        func firstTombstoneIndex(
            before endIndex: Int,
            in deletedTaskIDs: Set<UUID>
        ) -> Int? {
            guard !deletedTaskIDs.isEmpty, endIndex > 0 else { return nil }
            guard !isTombstoned(0, in: deletedTaskIDs) else { return 0 }
            var index = 1
            while index < endIndex {
                guard occurrence(at: index) != nil else { return nil }
                if isTombstoned(index, in: deletedTaskIDs) { return index }
                index += 1
            }
            return nil
        }

        /// 已完成/已放弃的锚点只从结算日之后的第一个对齐期恢复投影，
        /// 避免在完成当天又生成一条当前期。pending 锚点为 0。
        var firstProjectionAfterSettlementIndex: Int {
            guard anchor.status != .pending else { return 0 }
            let settlementDay = calendar.startOfDay(
                for: anchor.completedAt ?? anchor.updatedAt
            )
            let phase = anchorReminderDay ?? anchorStart
            let days = calendar.dateComponents(
                [.day],
                from: phase,
                to: settlementDay
            ).day ?? 0
            return max(1, floorDiv(days, by: periodDays) + 1)
        }

        /// 与 `now` 当天或之前最近的 occurrence 序号，可能为负。
        func indexNear(_ day: Date) -> Int {
            let phase = anchorReminderDay ?? anchorStart
            let days = calendar.dateComponents(
                [.day],
                from: phase,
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