import Foundation

public struct DailyDigestConfiguration: Equatable, Sendable {
    public var enabled: Bool
    public var time: TaskReminderTime

    public init(enabled: Bool, time: TaskReminderTime) {
        self.enabled = enabled
        self.time = time
    }
}

public struct DailyDigestMessage: Equatable, Sendable {
    public let title: String
    public let body: String

    public init(title: String, body: String) {
        self.title = title
        self.body = body
    }
}

/// 晚间提醒：按选定时间汇总“明天要做”的待办，而不是逐条推送。
public enum DailyDigestBuilder {
    public static func message(
        tasks: [TodoTask],
        on referenceDate: Date,
        deletedTaskIDs: Set<UUID> = [],
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> DailyDigestMessage {
        let tomorrow = calendar.date(
            byAdding: .day,
            value: 1,
            to: calendar.startOfDay(for: referenceDate)
        ) ?? referenceDate

        // 以明天为观察点做只读结算，得到“明天实际会存在的待办”。
        // 不能把任意历史 daily 记录直接补进汇总：已完成、已删除（tombstone）
        // 或长期未结算的任务都可能残留，只有投影后的有效 pending 才能展示。
        let projection = RecurringTaskSettler.settle(
            tasks: tasks,
            today: tomorrow,
            now: referenceDate,
            deletedTaskIDs: deletedTaskIDs
        )
        var projectedByID = Dictionary(uniqueKeysWithValues: tasks.map { ($0.id, $0) })
        for task in projection.updatedTasks {
            projectedByID[task.id] = task
        }
        for task in projection.createdTasks {
            projectedByID[task.id] = task
        }

        let tasksForTomorrow = projectedByID.values
            .filter { task in
                guard task.status == .pending,
                      !deletedTaskIDs.contains(task.id) else { return false }
                return TaskDateState.isActive(task, on: tomorrow, calendar: calendar)
                    || TaskDateState.isOverdue(task, on: tomorrow, calendar: calendar)
            }
            .sorted { lhs, rhs in
                let left = lhs.startDate ?? .distantFuture
                let right = rhs.startDate ?? .distantFuture
                if left != right { return left < right }
                return TodoTask.displayOrder(lhs, rhs)
            }

        guard !tasksForTomorrow.isEmpty else {
            return DailyDigestMessage(
                title: "明天的任务",
                body: "明天暂时没有安排任务。"
            )
        }
        let titles = tasksForTomorrow.prefix(3).map(\.title).joined(separator: "、")
        let suffix = tasksForTomorrow.count > 3 ? " 等 \(tasksForTomorrow.count) 项" : ""
        return DailyDigestMessage(
            title: "明天的任务",
            body: "明天有 \(tasksForTomorrow.count) 项：\(titles)\(suffix)"
        )
    }
}
