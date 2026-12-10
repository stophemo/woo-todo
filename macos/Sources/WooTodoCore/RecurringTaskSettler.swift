import CryptoKit
import Foundation

public struct RecurringSettlement: Equatable, Sendable {
    public let updatedTasks: [TodoTask]
    public let createdTasks: [TodoTask]

    public var isEmpty: Bool {
        updatedTasks.isEmpty && createdTasks.isEmpty
    }

    public init(updatedTasks: [TodoTask], createdTasks: [TodoTask]) {
        self.updatedTasks = updatedTasks
        self.createdTasks = createdTasks
    }
}

/// 每天/每周重复任务的本机结算：
/// 过期未完成的那一期标记为放弃；已完成/已放弃后继续生成当前这一期。
/// 每一期的 start 是该期日期，end 固定为系列截止（nil 表示无限）。
/// 同一台设备重复执行、不同设备并发执行都使用确定性的 occurrence id，结果保持幂等；
/// 旧系列只补当前这一期，不重建多年历史。
public enum RecurringTaskSettler {
    public static func settle(
        tasks: [TodoTask],
        today: Date,
        now: Date,
        deletedTaskIDs: Set<UUID> = []
    ) -> RecurringSettlement {
        let calendar = TodoTask.protocolCalendar
        let todayStart = calendar.startOfDay(for: today)
        let originalTasksByID = Dictionary(uniqueKeysWithValues: tasks.map { ($0.id, $0) })
        var tasksByID = originalTasksByID
        var occurrenceKeys = Set(tasks.compactMap { task -> String? in
            guard let start = task.startDate else { return nil }
            return occurrenceKey(seriesID: task.seriesID, startDate: start)
        })

        // 同一条 series 可能同时包含历史 daily 实例和当前已改成 once/无日期的实例，
        // 因此分组必须包含全部成员，不能先过滤重复任务。
        let seriesGroups = Dictionary(grouping: tasks, by: \.seriesID)

        for (seriesID, seriesTasks) in seriesGroups {
            let liveTasks = seriesTasks.filter { !deletedTaskIDs.contains($0.id) }
            guard !liveTasks.isEmpty else { continue }

            // seriesId 在编辑重复或日期时保持不变；最新成员改成 once 或无日期表示
            // 用户已关闭重复，即使它后来改了日期，也不能从更早的历史实例复活。
            let sortedByUpdate = seriesTasks.sorted {
                isOrderedBefore($0, $1, startFirst: false, calendar: calendar)
            }
            guard let latestOverall = sortedByUpdate.last,
                  !deletedTaskIDs.contains(latestOverall.id),
                  latestOverall.recurrence.isRepeating,
                  latestOverall.startDate != nil else { continue }

            if latestOverall.scheduleVersion >= 3 {
                settlePatternSeries(
                    seriesID: seriesID,
                    liveTasks: liveTasks,
                    latest: latestOverall,
                    todayStart: todayStart,
                    now: now,
                    deletedTaskIDs: deletedTaskIDs,
                    tasksByID: &tasksByID,
                    occurrenceKeys: &occurrenceKeys,
                    calendar: calendar
                )
                continue
            }

            let sortedByStart = seriesTasks.filter {
                $0.recurrence.isRepeating && $0.startDate != nil
            }.sorted {
                isOrderedBefore($0, $1, startFirst: true, calendar: calendar)
            }
            guard let latest = sortedByStart.last,
                  !deletedTaskIDs.contains(latest.id),
                  let latestStartRaw = latest.startDate else { continue }
            let latestStart = calendar.startOfDay(for: latestStartRaw)
            let periodDays = latest.recurrence.periodDays
            let cutoff = seriesCutoff(latest, calendar: calendar)

            // 同一系列残留的更早 pending 重复实例统一记为过期，避免同时出现多个当前实例。
            for task in liveTasks
            where task.status == .pending && task.recurrence.isRepeating {
                guard let rawStart = task.startDate else { continue }
                let start = calendar.startOfDay(for: rawStart)
                let redundant = start < latestStart
                    || (start == latestStart && task.id != latest.id)
                guard redundant else { continue }
                let expiration = min(
                    occurrenceWindowEnd(start: start, periodDays: periodDays, cutoff: cutoff, calendar: calendar),
                    todayStart
                )
                guard start <= expiration else { continue }
                pass(task, expiration: expiration, tasksByID: &tasksByID)
            }

            let latestExpired = todayStart > occurrenceWindowEnd(
                start: latestStart,
                periodDays: periodDays,
                cutoff: cutoff,
                calendar: calendar
            )
            if latest.status == .pending && latestExpired {
                pass(
                    latest,
                    expiration: occurrenceWindowEnd(
                        start: latestStart,
                        periodDays: periodDays,
                        cutoff: cutoff,
                        calendar: calendar
                    ),
                    tasksByID: &tasksByID
                )
            }

            // 已结算的上一期从它之后的下一个对齐日期继续推进；完成当天不再生成同一期，
            // 旧长期系列的完成时间也不会被误当成 startDate。
            let anchorDay: Date
            if latest.status == .pending {
                anchorDay = latestStart
            } else {
                let settlementDay = calendar.startOfDay(
                    for: latest.completedAt ?? latest.updatedAt
                )
                anchorDay = nextOccurrenceAfter(
                    start: latestStart,
                    periodDays: periodDays,
                    day: settlementDay,
                    calendar: calendar
                )
            }

            guard anchorDay <= todayStart else { continue }
            // 系列截止日已过，不再恢复新实例；已存在的当前 pending 仍按过期规则放弃。
            if let cutoff, cutoff < todayStart { continue }

            let days = calendar.dateComponents(
                [.day],
                from: anchorDay,
                to: todayStart
            ).day ?? 0
            let steps = days / periodDays
            guard let currentStart = calendar.date(
                byAdding: .day,
                value: steps * periodDays,
                to: anchorDay
            ), currentStart >= anchorDay else { continue }
            if let cutoff, currentStart > cutoff { continue }
            if currentStart <= latestStart && latest.status != .pending { continue }
            if currentStart == latestStart && latest.status == .pending && !latestExpired {
                continue
            }
            if hasTombstoneBarrier(
                seriesID: seriesID,
                latestStart: latestStart,
                currentStart: currentStart,
                periodDays: periodDays,
                deletedTaskIDs: deletedTaskIDs,
                calendar: calendar
            ) {
                continue
            }

            let nextID = occurrenceID(seriesID: seriesID, startDate: currentStart)
            if deletedTaskIDs.contains(nextID) { continue }
            let key = occurrenceKey(seriesID: seriesID, startDate: currentStart)
            if tasksByID[nextID] != nil || occurrenceKeys.contains(key) { continue }

            let shift = calendar.dateComponents(
                [.day],
                from: latestStart,
                to: currentStart
            ).day ?? periodDays
            // reminderDate 是系列通知相位。正偏移的首个通知日属于系列锚点，
            // 跨过它以后按 occurrence 间隔推进，不能被取模后重新提前。
            let nextReminderDate = latest.reminderDate.flatMap { reminder -> Date? in
                let reminderDay = calendar.startOfDay(for: reminder)
                let offset = calendar.dateComponents(
                    [.day],
                    from: latestStart,
                    to: reminderDay
                ).day ?? 0
                if offset < 0 {
                    return calendar.date(byAdding: .day, value: offset, to: currentStart)
                }
                var candidate = reminderDay
                if candidate < currentStart {
                    let gap = calendar.dateComponents(
                        [.day],
                        from: candidate,
                        to: currentStart
                    ).day ?? 0
                    let jumps = (gap + periodDays - 1) / periodDays
                    candidate = calendar.date(
                        byAdding: .day,
                        value: jumps * periodDays,
                        to: candidate
                    ) ?? candidate
                }
                return candidate
            }
            guard let nextTask = try? TodoTask(
                id: nextID,
                seriesID: latest.seriesID,
                title: latest.title,
                categoryID: latest.categoryID,
                startDate: currentStart,
                endDate: cutoff,
                sortIndex: latest.sortIndex,
                createdAt: now,
                updatedAt: now,
                reminderTime: latest.reminderTime,
                reminderDate: nextReminderDate,
                recurrence: latest.recurrence,
                repeatEveryDays: periodDays,
                alarmEnabled: latest.alarmEnabled,
                scheduleVersion: 2
            ) else {
                continue
            }
            tasksByID[nextID] = nextTask
            occurrenceKeys.insert(key)
        }

        let updatedTasks = tasksByID.compactMap { id, task in
            guard let original = originalTasksByID[id],
                  original != task else { return nil }
            return task
        }.sorted(by: TodoTask.displayOrder)
        let createdTasks = tasksByID.values
            .filter { originalTasksByID[$0.id] == nil }
            .sorted(by: TodoTask.displayOrder)
        return RecurringSettlement(
            updatedTasks: updatedTasks,
            createdTasks: createdTasks
        )
    }

    /// v3 规则系列结算。模式锚点取同规则最早的真实实例，保留原始月日相位；
    /// 日历未知或规则无法解析时整条系列保持不动，绝不降级成固定周期。
    private static func settlePatternSeries(
        seriesID: UUID,
        liveTasks: [TodoTask],
        latest: TodoTask,
        todayStart: Date,
        now: Date,
        deletedTaskIDs: Set<UUID>,
        tasksByID: inout [UUID: TodoTask],
        occurrenceKeys: inout Set<String>,
        calendar: Calendar
    ) {
        guard let rule = latest.repeatRule,
              let pattern = SchedulePattern(raw: rule),
              let latestStartRaw = latest.startDate else { return }
        let latestStart = calendar.startOfDay(for: latestStartRaw)
        let anchorCandidates = liveTasks.compactMap { task -> TodoTask? in
            guard task.scheduleVersion >= 3,
                  task.recurrence.isRepeating,
                  task.repeatRule == rule,
                  task.startDate != nil else { return nil }
            return task
        }
        guard let anchor = anchorCandidates.min(by: {
            guard let lhs = $0.startDate, let rhs = $1.startDate else { return false }
            return calendar.startOfDay(for: lhs) < calendar.startOfDay(for: rhs)
        }), let anchorStartRaw = anchor.startDate else { return }
        let anchorStart = calendar.startOfDay(for: anchorStartRaw)
        let cutoff = latest.endDate.map { calendar.startOfDay(for: $0) }

        let settlementDay: Date?
        if latest.status == .pending {
            settlementDay = nil
        } else {
            settlementDay = calendar.startOfDay(for: latest.completedAt ?? latest.updatedAt)
        }
        var lowerBound = max(todayStart, calendar.date(byAdding: .day, value: 1, to: latestStart) ?? latestStart)
        if let settlementDay,
           let afterSettlement = calendar.date(byAdding: .day, value: 1, to: settlementDay) {
            lowerBound = max(lowerBound, afterSettlement)
        }
        guard let currentStart = pattern.onOrAfter(
            anchor: anchorStart,
            date: lowerBound,
            calendar: calendar
        ) else { return }

        // 更早的 pending v3 实例统一记为过期，避免同一系列同时存在多期。
        for task in liveTasks
        where task.status == .pending && task.scheduleVersion >= 3 && task.recurrence.isRepeating {
            guard let rawStart = task.startDate else { continue }
            let start = calendar.startOfDay(for: rawStart)
            // 今天这一期不能因为下一期在别的日期就被误判为过期；
            // 只放弃严格早于今天的 pending 实例。
            guard start < todayStart,
                  start < currentStart,
                  cutoff == nil || start <= cutoff! else { continue }
            pass(task, expiration: min(start, todayStart), tasksByID: &tasksByID)
        }

        if latest.status == .pending, latestStart < todayStart {
            pass(latest, expiration: min(latestStart, todayStart), tasksByID: &tasksByID)
        }

        guard currentStart == todayStart else { return }
        if let cutoff, currentStart > cutoff { return }
        guard currentStart > latestStart else { return }

        // 从锚点之后逐期检查已删除的 occurrence，遇到即终止整条序列。
        if !deletedTaskIDs.isEmpty {
            var cursor = pattern.onOrAfter(
                anchor: anchorStart,
                date: calendar.date(byAdding: .day, value: 1, to: latestStart) ?? latestStart,
                calendar: calendar
            )
            while let occurrence = cursor, occurrence <= currentStart {
                if deletedTaskIDs.contains(occurrenceID(seriesID: seriesID, startDate: occurrence)) {
                    return
                }
                guard let next = pattern.onOrAfter(
                    anchor: anchorStart,
                    date: calendar.date(byAdding: .day, value: 1, to: occurrence) ?? occurrence,
                    calendar: calendar
                ), next > occurrence else { return }
                cursor = next
            }
        }

        let nextID = occurrenceID(seriesID: seriesID, startDate: currentStart)
        if deletedTaskIDs.contains(nextID) { return }
        let key = occurrenceKey(seriesID: seriesID, startDate: currentStart)
        if tasksByID[nextID] != nil || occurrenceKeys.contains(key) { return }

        var reminderOffset: Int?
        if let anchorReminder = anchor.reminderDate {
            reminderOffset = calendar.dateComponents(
                [.day],
                from: anchorStart,
                to: calendar.startOfDay(for: anchorReminder)
            ).day
        } else if let latestReminder = latest.reminderDate {
            reminderOffset = calendar.dateComponents(
                [.day],
                from: latestStart,
                to: calendar.startOfDay(for: latestReminder)
            ).day
        }
        let nextReminderDate = reminderOffset.flatMap {
            calendar.date(byAdding: .day, value: $0, to: currentStart)
        }
        guard let nextTask = try? TodoTask(
            id: nextID,
            seriesID: seriesID,
            title: latest.title,
            categoryID: latest.categoryID,
            startDate: currentStart,
            endDate: cutoff,
            sortIndex: latest.sortIndex,
            createdAt: now,
            updatedAt: now,
            reminderTime: latest.reminderTime,
            reminderDate: nextReminderDate,
            recurrence: .daily,
            repeatEveryDays: 1,
            alarmEnabled: false,
            scheduleVersion: 3,
            repeatRule: rule,
            reminderMode: latest.reminderMode
        ) else { return }
        tasksByID[nextID] = nextTask
        occurrenceKeys.insert(key)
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

    /// v2 的 end 是固定系列截止日；旧版 end 等于/早于 start 或缺失表示无限。
    private static func seriesCutoff(_ task: TodoTask, calendar: Calendar) -> Date? {
        guard let rawEnd = task.endDate else { return nil }
        let end = calendar.startOfDay(for: rawEnd)
        if task.scheduleVersion >= 2 { return end }
        guard let start = task.startDate else { return end }
        return end > calendar.startOfDay(for: start) ? end : nil
    }

    private static func occurrenceWindowEnd(
        start: Date,
        periodDays: Int,
        cutoff: Date?,
        calendar: Calendar
    ) -> Date {
        let natural = calendar.date(
            byAdding: .day,
            value: periodDays - 1,
            to: start
        ) ?? start
        guard let cutoff, cutoff < natural else { return natural }
        return max(cutoff, start)
    }

    /// 从 start 起、严格晚于 day 的第一个对齐日期，保持原系列的 1/7 天相位。
    private static func nextOccurrenceAfter(
        start: Date,
        periodDays: Int,
        day: Date,
        calendar: Calendar
    ) -> Date {
        guard day > start else { return start }
        let passed = (calendar.dateComponents([.day], from: start, to: day).day ?? 0)
            / periodDays
        return calendar.date(
            byAdding: .day,
            value: (passed + 1) * periodDays,
            to: start
        ) ?? start
    }

    private static func hasTombstoneBarrier(
        seriesID: UUID,
        latestStart: Date,
        currentStart: Date,
        periodDays: Int,
        deletedTaskIDs: Set<UUID>,
        calendar: Calendar
    ) -> Bool {
        guard !deletedTaskIDs.isEmpty, currentStart > latestStart else { return false }
        var cursor = calendar.date(
            byAdding: .day,
            value: periodDays,
            to: latestStart
        ) ?? latestStart
        while cursor <= currentStart {
            if deletedTaskIDs.contains(occurrenceID(seriesID: seriesID, startDate: cursor)) {
                return true
            }
            guard let next = calendar.date(byAdding: .day, value: periodDays, to: cursor),
                  next > cursor else { return false }
            cursor = next
        }
        return false
    }

    private static func pass(
        _ task: TodoTask,
        expiration: Date,
        tasksByID: inout [UUID: TodoTask]
    ) {
        var updated = task
        updated.status = .pass
        updated.completedAt = expiration
        updated.updatedAt = max(task.updatedAt, expiration)
        tasksByID[updated.id] = updated
    }

    /// 与旧周期任务、Android 端共用的确定性 occurrence 标识。
    public static func occurrenceID(seriesID: UUID, startDate: Date) -> UUID {
        let source = "woo-todo-occurrence-v1|"
            + seriesID.uuidString.lowercased()
            + "|day|"
            + dateKey(startDate)
        let digest = SHA256.hash(data: Data(source.utf8))
        var bytes = Array(digest.prefix(16))
        bytes[6] = (bytes[6] & 0x0f) | 0x50
        bytes[8] = (bytes[8] & 0x3f) | 0x80
        return UUID(uuid: (
            bytes[0], bytes[1], bytes[2], bytes[3],
            bytes[4], bytes[5], bytes[6], bytes[7],
            bytes[8], bytes[9], bytes[10], bytes[11],
            bytes[12], bytes[13], bytes[14], bytes[15]
        ))
    }

    private static func occurrenceKey(seriesID: UUID, startDate: Date) -> String {
        seriesID.uuidString.lowercased() + "|" + dateKey(startDate)
    }

    private static func dateKey(_ date: Date) -> String {
        let components = TodoTask.protocolCalendar.dateComponents(
            [.year, .month, .day],
            from: date
        )
        return String(
            format: "%04d-%02d-%02d",
            components.year ?? 0,
            components.month ?? 0,
            components.day ?? 0
        )
    }
}
