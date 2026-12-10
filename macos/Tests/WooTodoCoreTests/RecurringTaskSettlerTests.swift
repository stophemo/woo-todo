import Foundation
import Testing
import WooTodoCore

@Suite("每天重复任务结算")
struct RecurringTaskSettlerTests {
    private let calendar = TodoTask.protocolCalendar
    private let now = RecurringTaskSettlerTests.day("2026-11-20", hour: 12)
    private let today = RecurringTaskSettlerTests.day("2026-11-20")

    @Test("未完成的每日任务记为放弃并生成今天的新任务")
    func missedTaskBecomesPassAndNextIsCreated() throws {
        let task = try makeTask(
            title: "检查库存",
            start: "2026-11-19",
            end: "2026-11-19",
            recurrence: .daily
        )
        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )

        #expect(result.updatedTasks.count == 1)
        #expect(result.createdTasks.count == 1)
        let missed = try #require(result.updatedTasks.first)
        #expect(missed.status == .pass)
        #expect(missed.completedAt == Self.day("2026-11-19"))
        let next = try #require(result.createdTasks.first)
        #expect(next.title == task.title)
        #expect(next.seriesID == task.seriesID)
        #expect(next.status == .pending)
        #expect(next.startDate == today)
        #expect(next.endDate == nil)
        #expect(next.recurrence == .daily)
        #expect(next.id == RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: today
        ))
    }

    @Test("连续漏做只结算旧一期并生成今天，不重造历史")
    func missedDaysAreNotRecreated() throws {
        let task = try makeTask(
            title: "检查库存",
            start: "2026-11-17",
            end: "2026-11-17",
            recurrence: .daily
        )
        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )

        #expect(result.updatedTasks.count == 1)
        #expect(result.createdTasks.count == 1)
        #expect(result.updatedTasks.first?.status == .pass)
        #expect(result.createdTasks.first?.status == .pending)
        #expect(result.createdTasks.first?.startDate == today)
    }

    @Test("已完成的上一条不会改写，但仍生成下一条")
    func completedTaskStillGeneratesNext() throws {
        var task = try makeTask(
            title: "检查库存",
            start: "2026-11-19",
            end: "2026-11-19",
            recurrence: .daily
        )
        task.status = .completed
        task.completedAt = Self.day("2026-11-19", hour: 9)
        task.updatedAt = Self.day("2026-11-19", hour: 9)

        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )
        #expect(result.updatedTasks.isEmpty)
        #expect(result.createdTasks.count == 1)
        #expect(result.createdTasks.first?.startDate == today)
    }

    @Test("已完成的旧长期 daily 只生成今天这一期，不重造历史")
    func completedLegacyLongRunningDailyGeneratesTodayOnly() throws {
        var task = try makeTask(
            title: "旧长期项目",
            start: "2023-01-01",
            end: "2026-12-31",
            recurrence: .daily
        )
        task.status = .completed
        task.completedAt = Self.day("2023-01-02", hour: 9)
        task.updatedAt = Self.day("2023-01-02", hour: 9)

        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )
        #expect(result.updatedTasks.isEmpty)
        #expect(result.createdTasks.count == 1)
        let next = try #require(result.createdTasks.first)
        #expect(next.startDate == today)
        #expect(next.endDate == Self.day("2026-12-31"))
        #expect(next.id == RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: today
        ))
    }

    @Test("旧 daily 的 end 等于 start 表示无截止，完成后仍生成今天")
    func completedLegacyNoDeadlineDailyGeneratesToday() throws {
        var task = try makeTask(
            title: "旧无截止项目",
            start: "2023-01-01",
            end: "2023-01-01",
            recurrence: .daily
        )
        task.status = .completed
        task.completedAt = Self.day("2023-01-02", hour: 9)
        task.updatedAt = Self.day("2023-01-02", hour: 9)

        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )
        #expect(result.createdTasks.count == 1)
        #expect(result.createdTasks.first?.startDate == today)
        #expect(result.createdTasks.first?.endDate == nil)
    }

    @Test("重复结算保持幂等")
    func settlementIsIdempotent() throws {
        let task = try makeTask(
            title: "检查库存",
            start: "2026-11-19",
            end: "2026-11-19",
            recurrence: .daily
        )
        let first = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )
        var settled = [task]
        for updated in first.updatedTasks {
            settled.removeAll { $0.id == updated.id }
            settled.append(updated)
        }
        settled.append(contentsOf: first.createdTasks)
        let second = RecurringTaskSettler.settle(
            tasks: settled,
            today: today,
            now: now
        )
        #expect(second.isEmpty)
    }

    @Test("删除下一条后序列停止，不会每天复活")
    func deletedOccurrenceStopsSeries() throws {
        let task = try makeTask(
            title: "检查库存",
            start: "2026-11-19",
            end: "2026-11-19",
            recurrence: .daily
        )
        let nextID = RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: today
        )
        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now,
            deletedTaskIDs: [nextID]
        )
        #expect(result.createdTasks.isEmpty)
    }

    @Test("一次性任务不参与重复结算")
    func onceTaskIsIgnored() throws {
        let task = try makeTask(
            title: "一次性",
            start: "2026-11-19",
            end: "2026-11-19",
            recurrence: .once
        )
        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )
        #expect(result.isEmpty)
    }

    @Test("occurrence id 与 Android 和旧周期任务保持一致")
    func occurrenceIDMatchesSharedAlgorithm() {
        let seriesID = UUID(uuidString: "550e8400-e29b-41d4-a716-446655440000")!
        #expect(
            RecurringTaskSettler.occurrenceID(
                seriesID: seriesID,
                startDate: Self.day("2026-11-20")
            ).uuidString.lowercased()
                == "ca7b0dc3-d6fa-57db-ad8f-568c71426692"
        )
    }

    @Test("每日下一个实例会平移显式提醒日期")
    func nextOccurrenceShiftsReminderDate() throws {
        let task = try TodoTask(
            title: "提前提醒",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2026-11-19"),
            endDate: nil,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: Self.day("2026-11-18"),
            recurrence: .daily
        )
        let result = RecurringTaskSettler.settle(tasks: [task], today: today, now: now)

        let next = try #require(result.createdTasks.first)
        #expect(next.reminderDate == Self.day("2026-11-19"))
        #expect(next.reminderTime == task.reminderTime)
    }

    @Test("每天重复必须设置日期")
    func dailyRequiresDates() {
        #expect(throws: TaskValidationError.invalidRecurrence) {
            try TodoTask(
                title: "没有日期",
                categoryID: TaskCategory.inboxID,
                recurrence: .daily
            )
        }
    }


    @Test("新规则重复实例使用固定系列截止日，并支持每周周期")
    func fixedDeadlineAndWeeklyPeriod() throws {
        let task = try makeTask(
            title: "周会",
            start: "2026-11-06",
            end: "2026-11-27",
            recurrence: .weekly,
            scheduleVersion: 2
        )
        let result = RecurringTaskSettler.settle(tasks: [task], today: today, now: now)

        let next = try #require(result.createdTasks.first)
        #expect(next.startDate == today)
        #expect(next.endDate == Self.day("2026-11-27"))
        #expect(next.repeatEveryDays == 7)

        let afterDeadline = RecurringTaskSettler.settle(
            tasks: [next],
            today: Self.day("2026-11-28"),
            now: now
        )
        #expect(afterDeadline.createdTasks.isEmpty)
    }

    @Test("旧跨天每日任务把 end 当作固定系列截止日")
    func legacyRangeEndBecomesSeriesDeadline() throws {
        let task = try makeTask(
            title: "旧跨天",
            start: "2026-11-18",
            end: "2026-11-21",
            recurrence: .daily
        )
        let result = RecurringTaskSettler.settle(tasks: [task], today: today, now: now)

        #expect(result.createdTasks.first?.startDate == today)
        #expect(result.createdTasks.first?.endDate == Self.day("2026-11-21"))
    }

    @Test("截止日当天仍生成最后一期")
    func generatesOnDeadlineDay() throws {
        let task = try makeTask(
            title: "最后一天",
            start: "2026-11-19",
            end: "2026-11-20",
            recurrence: .daily,
            scheduleVersion: 2
        )
        let result = RecurringTaskSettler.settle(tasks: [task], today: today, now: now)

        #expect(result.createdTasks.first?.startDate == today)
        #expect(result.createdTasks.first?.endDate == today)
    }

    @Test("同 series 改成 once 后旧 daily 不会复活，即使 once 改了日期")
    func onceDisablesOlderDailySeries() throws {
        let seriesID = UUID()
        let oldDaily = try TodoTask(
            id: UUID(),
            seriesID: seriesID,
            title: "旧每日",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2026-11-16"),
            endDate: nil,
            updatedAt: Self.day("2026-11-18", hour: 9),
            recurrence: .daily,
            scheduleVersion: 1
        )
        let closed = try TodoTask(
            id: UUID(),
            seriesID: seriesID,
            title: "改成一次性",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2026-11-10"),
            endDate: nil,
            updatedAt: Self.day("2026-11-19", hour: 9),
            recurrence: .once
        )

        let result = RecurringTaskSettler.settle(
            tasks: [oldDaily, closed],
            today: today,
            now: now
        )

        #expect(result.isEmpty)
    }

    @Test("多条同日起始的实例按更新时间和 id 确定唯一当前期")
    func duplicateSameStartChoosesLatestMember() throws {
        let seriesID = UUID()
        let older = try TodoTask(
            id: UUID(),
            seriesID: seriesID,
            title: "重复旧实例",
            categoryID: TaskCategory.inboxID,
            startDate: today,
            endDate: nil,
            updatedAt: Self.day("2026-11-19", hour: 9),
            recurrence: .daily
        )
        let latest = try TodoTask(
            id: UUID(),
            seriesID: seriesID,
            title: "当前实例",
            categoryID: TaskCategory.inboxID,
            startDate: today,
            endDate: nil,
            updatedAt: Self.day("2026-11-20", hour: 9),
            recurrence: .daily
        )

        let result = RecurringTaskSettler.settle(
            tasks: [older, latest],
            today: today,
            now: now
        )

        #expect(result.updatedTasks.map(\.id) == [older.id])
        #expect(result.updatedTasks.first?.status == .pass)
        #expect(result.createdTasks.isEmpty)
    }

    @Test("旧长期系列在完成当天不额外生成，次日起按原相位恢复")
    func legacyLongSeriesCompletedTodayDoesNotGenerateSameDay() throws {
        var task = try makeTask(
            title: "旧长期项目",
            start: "2023-01-01",
            end: "2026-12-31",
            recurrence: .daily
        )
        task.status = .completed
        task.completedAt = Self.day("2026-11-20", hour: 9)
        task.updatedAt = Self.day("2026-11-20", hour: 9)

        let sameDay = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )
        #expect(sameDay.isEmpty)

        let tomorrow = Self.day("2026-11-21")
        let nextDay = RecurringTaskSettler.settle(
            tasks: [task],
            today: tomorrow,
            now: Self.day("2026-11-21", hour: 12)
        )
        #expect(nextDay.createdTasks.first?.startDate == tomorrow)
        #expect(nextDay.createdTasks.first?.endDate == Self.day("2026-12-31"))
    }

    @Test("跨日结算正偏移提醒仍落在当前实例的通知日")
    func positiveReminderOffsetStaysInCurrentOccurrence() throws {
        let task = try TodoTask(
            title: "当天晚些提醒",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2026-11-19"),
            endDate: nil,
            reminderTime: TaskReminderTime(hour: 19, minute: 0),
            reminderDate: Self.day("2026-11-20"),
            recurrence: .daily
        )

        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )

        let next = try #require(result.createdTasks.first)
        #expect(next.startDate == today)
        #expect(next.reminderDate == today)
    }

    @Test("每周正偏移只把通知相位归入当前 occurrence 窗口")
    func weeklyPositiveReminderOffsetNormalizesPhase() throws {
        let task = try TodoTask(
            title: "每周当天提醒",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2026-11-06"),
            endDate: nil,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: Self.day("2026-11-13"),
            recurrence: .weekly,
            repeatEveryDays: 7,
            scheduleVersion: 2
        )

        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: today,
            now: now
        )

        let next = try #require(result.createdTasks.first)
        #expect(next.startDate == today)
        #expect(next.reminderDate == today)
        #expect(next.repeatEveryDays == 7)
    }

    @Test("每周正偏移跨过首个通知日后按固定间隔推进")
    func weeklyPositiveReminderOffsetAdvancesAfterFirstReminder() throws {
        let task = try TodoTask(
            title: "每周当天提醒",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2026-07-08"),
            endDate: nil,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: Self.day("2026-07-11"),
            recurrence: .weekly,
            repeatEveryDays: 7,
            scheduleVersion: 2
        )

        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: Self.day("2026-07-15"),
            now: Self.day("2026-07-15", hour: 8)
        )

        let next = try #require(result.createdTasks.first)
        #expect(next.startDate == Self.day("2026-07-15"))
        #expect(next.reminderDate == Self.day("2026-07-18"))
    }


    @Test("v3 每月规则保留原始日锚点，跨月夹紧后回到 31 日")
    func patternMonthlySettlementKeepsOriginalAnchor() throws {
        let seriesID = UUID()
        let january = try TodoTask(
            id: RecurringTaskSettler.occurrenceID(
                seriesID: seriesID,
                startDate: Self.day("2026-01-31")
            ),
            seriesID: seriesID,
            title: "月末结算",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2026-01-31"),
            endDate: nil,
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "M:1:31"
        )

        let februaryResult = RecurringTaskSettler.settle(
            tasks: [january],
            today: Self.day("2026-02-28"),
            now: Self.day("2026-02-28", hour: 12)
        )
        #expect(februaryResult.updatedTasks.first?.status == .pass)
        let february = try #require(februaryResult.createdTasks.first)
        #expect(february.startDate == Self.day("2026-02-28"))
        #expect(february.repeatRule == "M:1:31")
        #expect(february.repeatEveryDays == 1)
        #expect(february.scheduleVersion == 3)

        let marchResult = RecurringTaskSettler.settle(
            tasks: februaryResult.createdTasks,
            today: Self.day("2026-03-31"),
            now: Self.day("2026-03-31", hour: 12)
        )
        let march = try #require(marchResult.createdTasks.first)
        #expect(march.startDate == Self.day("2026-03-31"))
        #expect(march.repeatRule == "M:1:31")
    }

    @Test("v3 规则结算幂等且保留提醒相对锚点偏移")
    func patternSettlementIsIdempotentAndShiftsReminder() throws {
        let task = try TodoTask(
            title: "月初提前提醒",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2026-01-31"),
            endDate: nil,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: Self.day("2026-01-29"),
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "M:1:31",
            reminderMode: "sound"
        )

        let first = RecurringTaskSettler.settle(
            tasks: [task],
            today: Self.day("2026-02-28"),
            now: Self.day("2026-02-28", hour: 12)
        )
        let next = try #require(first.createdTasks.first)
        #expect(next.reminderDate == Self.day("2026-02-26"))
        #expect(next.reminderMode == "sound")

        let second = RecurringTaskSettler.settle(
            tasks: first.createdTasks,
            today: Self.day("2026-02-28"),
            now: Self.day("2026-02-28", hour: 12)
        )
        #expect(second.isEmpty)
    }

    @Test("工作日规则未知时不结算也不误放弃")
    func patternWorkdayUnknownLeavesSeriesUntouched() throws {
        let task = try TodoTask(
            title: "工作日",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2028-01-05"),
            endDate: nil,
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "CN_WORKDAY"
        )
        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: Self.day("2028-01-06"),
            now: Self.day("2028-01-06", hour: 12)
        )
        #expect(result.isEmpty)
    }

    @Test("v3 已删除的下一期会终止整条系列")
    func patternDeletedOccurrenceStopsSeries() throws {
        let task = try TodoTask(
            title: "隔天",
            categoryID: TaskCategory.inboxID,
            startDate: Self.day("2026-01-01"),
            endDate: nil,
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "D:2"
        )
        let nextID = RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: Self.day("2026-01-05")
        )
        let result = RecurringTaskSettler.settle(
            tasks: [task],
            today: Self.day("2026-01-05"),
            now: Self.day("2026-01-05", hour: 12),
            deletedTaskIDs: [nextID]
        )
        #expect(result.createdTasks.isEmpty)
    }

    private func makeTask(
        title: String,
        start: String,
        end: String,
        recurrence: TaskRecurrence,
        scheduleVersion: Int = 1
    ) throws -> TodoTask {
        try TodoTask(
            title: title,
            categoryID: TaskCategory.inboxID,
            startDate: Self.day(start),
            endDate: Self.day(end),
            recurrence: recurrence,
            scheduleVersion: scheduleVersion
        )
    }

    private static func day(_ value: String, hour: Int = 0) -> Date {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = TodoTask.protocolCalendar
        formatter.timeZone = TodoTask.protocolCalendar.timeZone
        formatter.dateFormat = "yyyy-MM-dd HH"
        formatter.isLenient = false
        return formatter.date(from: "\(value) \(hour)")!
    }
}
