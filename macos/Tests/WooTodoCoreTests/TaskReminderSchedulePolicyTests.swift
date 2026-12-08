import Foundation
import Testing
@testable import WooTodoCore

struct TaskReminderSchedulePolicyTests {
    @Test func usesStartDateAndFixedWallClockTime() throws {
        let timeZone = try #require(TimeZone(identifier: "Asia/Shanghai"))
        var calendar = TodoTask.protocolCalendar
        calendar.timeZone = timeZone
        let start = try #require(calendar.date(from: DateComponents(
            year: 2026,
            month: 7,
            day: 21
        )))
        let task = try TodoTask(
            title: "测试提醒",
            categoryID: "main",
            startDate: start,
            endDate: start,
            reminderTime: TaskReminderTime(hour: 23, minute: 10)
        )

        #expect(TaskReminderSchedulePolicy.fireDate(for: task, timeZone: timeZone) ==
            Date(timeIntervalSince1970: 1_784_646_600))
        #expect(TaskReminderSchedulePolicy.protocolTimeZone.identifier == "Asia/Shanghai")
        #expect(TaskReminderSchedulePolicy.fireDate(for: task) ==
            Date(timeIntervalSince1970: 1_784_646_600))
    }

    @Test func explicitReminderDateOverridesTaskDate() throws {
        let timeZone = try #require(TimeZone(identifier: "Asia/Shanghai"))
        var calendar = TodoTask.protocolCalendar
        calendar.timeZone = timeZone
        let start = try #require(calendar.date(from: DateComponents(
            year: 2026,
            month: 7,
            day: 21
        )))
        let reminderDate = try #require(calendar.date(from: DateComponents(
            year: 2026,
            month: 7,
            day: 19
        )))
        let task = try TodoTask(
            title: "提前提醒",
            categoryID: "main",
            startDate: start,
            endDate: start,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: reminderDate
        )

        let expected = try #require(calendar.date(from: DateComponents(
            year: 2026,
            month: 7,
            day: 19,
            hour: 9
        )))
        #expect(TaskReminderSchedulePolicy.fireDate(for: task, timeZone: timeZone) == expected)
    }

    @Test func ignoresSettledOrUnconfiguredTasks() throws {
        let undated = try TodoTask(title: "无提醒", categoryID: "main")
        #expect(TaskReminderSchedulePolicy.fireDate(for: undated) == nil)

        let start = Date(timeIntervalSince1970: 1_784_630_400)
        let settled = try TodoTask(
            title: "已完成",
            categoryID: "main",
            status: .completed,
            startDate: start,
            endDate: start,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            completedAt: start
        )
        #expect(TaskReminderSchedulePolicy.fireDate(for: settled) == nil)
    }

    @Test func projectsAdvanceReminderForTomorrowDailyTask() throws {
        let now = at("2026-11-22", hour: 8)
        let task = try TodoTask(
            title: "检查库存",
            categoryID: "main",
            startDate: day("2026-11-22"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: day("2026-11-21"),
            recurrence: .daily
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            windowDays: 1
        )

        // 今天的 occurrence 提醒时间已过；投影出的明天 occurrence 应在今天 09:00 提前提醒，
        // 后天的 occurrence 会在明天 09:00 提醒，仍在同一个触发日窗口内。
        #expect(candidates.count == 2)
        let candidate = try #require(candidates.first)
        #expect(candidate.task.startDate == day("2026-11-23"))
        #expect(candidate.task.reminderDate == day("2026-11-22"))
        #expect(candidate.fireDate == at("2026-11-22", hour: 9))
        #expect(candidates[1].task.startDate == day("2026-11-24"))
        #expect(candidates[1].task.reminderDate == day("2026-11-23"))
        #expect(candidates[1].fireDate == at("2026-11-23", hour: 9))
    }

    @Test func projectsAdvanceReminderWhenTaskStartsThirtyDaysAhead() throws {
        let now = at("2026-11-22", hour: 8)
        let task = try TodoTask(
            title: "跨月提前提醒",
            categoryID: "main",
            startDate: day("2026-12-22"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: day("2026-11-22"),
            recurrence: .daily
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            windowDays: 1
        )

        // 开始日在 30 天后，但提醒日从今天开始；明天的通知不能被开始日窗口漏掉。
        #expect(candidates.map(\.task.startDate) == [
            day("2026-12-22"),
            day("2026-12-23"),
        ])
        #expect(candidates.map(\.task.reminderDate) == [
            day("2026-11-22"),
            day("2026-11-23"),
        ])
        #expect(candidates.map(\.fireDate) == [
            at("2026-11-22", hour: 9),
            at("2026-11-23", hour: 9),
        ])
    }

    @Test func projectsLongSpanAfterCompletedOccurrenceUsingTriggerWindow() throws {
        let now = at("2026-08-26", hour: 8)
        let task = try TodoTask(
            title: "长跨度已完成",
            categoryID: "main",
            status: .completed,
            startDate: day("2026-07-01"),
            endDate: day("2026-07-30"),
            reminderTime: TaskReminderTime(hour: 19, minute: 0),
            reminderDate: day("2026-06-01"),
            completedAt: day("2026-07-30"),
            recurrence: .daily
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now
        )

        // 跨度为 30 天：index 3 的任务日期从 9 月 29 日开始，但提醒日是 8 月 30 日。
        let candidate = try #require(candidates.first)
        #expect(candidates.count == 1)
        #expect(candidate.task.startDate == day("2026-09-29"))
        #expect(candidate.task.endDate == day("2026-10-28"))
        #expect(candidate.task.reminderDate == day("2026-08-30"))
        #expect(candidate.task.status == .pending)
        #expect(candidate.fireDate == at("2026-08-30", hour: 19))
        #expect(candidate.task.id == RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: day("2026-09-29")
        ))
    }

    @Test func stopsLongSpanProjectionAtAdjacentOrFutureTombstone() throws {
        let now = at("2026-08-26", hour: 8)
        let task = try TodoTask(
            title: "长跨度删除",
            categoryID: "main",
            status: .completed,
            startDate: day("2026-07-01"),
            endDate: day("2026-07-30"),
            reminderTime: TaskReminderTime(hour: 19, minute: 0),
            reminderDate: day("2026-06-01"),
            completedAt: day("2026-07-30"),
            recurrence: .daily
        )
        let adjacentID = RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: day("2026-07-31")
        )
        let nextTriggerID = RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: day("2026-09-29")
        )

        let adjacentDeleted = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            deletedTaskIDs: [adjacentID]
        )
        let futureDeleted = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            deletedTaskIDs: [nextTriggerID]
        )

        // 相邻下一条被删除时整条序列停止；窗口内下一期被删除时也不能越过它。
        #expect(adjacentDeleted.isEmpty)
        #expect(futureDeleted.isEmpty)
    }

    @Test func deduplicatesSameOccurrenceFromTasksAndProjection() throws {
        let now = at("2026-11-22", hour: 8)
        let current = try TodoTask(
            title: "检查库存",
            categoryID: "main",
            startDate: day("2026-11-22"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            recurrence: .daily
        )
        let duplicate = try TodoTask(
            id: UUID(),
            seriesID: current.seriesID,
            title: current.title,
            categoryID: current.categoryID,
            startDate: current.startDate,
            endDate: current.endDate,
            reminderTime: current.reminderTime,
            recurrence: .daily
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [current, duplicate],
            now: now,
            windowDays: 0
        )

        #expect(candidates.count == 1)
        #expect(candidates.first?.task.id == current.id)
    }

    @Test func stopsProjectionAtTombstonedOccurrence() throws {
        let now = at("2026-11-22", hour: 10)
        let task = try TodoTask(
            title: "检查库存",
            categoryID: "main",
            startDate: day("2026-11-22"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            recurrence: .daily
        )
        let deletedID = RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: day("2026-11-23")
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            deletedTaskIDs: [deletedID]
        )

        #expect(candidates.isEmpty)
    }

    @Test func ignoresCompletedTaskCoveringNow() throws {
        let now = at("2026-11-22", hour: 8)
        let task = try TodoTask(
            title: "旧项目",
            categoryID: "main",
            status: .completed,
            startDate: day("2026-11-22"),
            endDate: day("2026-11-30"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            completedAt: day("2026-11-22"),
            recurrence: .daily
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now
        )

        #expect(candidates.isEmpty)
    }

    @Test func projectsOnlyLimitedFutureWindow() throws {
        let now = at("2026-11-22", hour: 8)
        let task = try TodoTask(
            title: "检查库存",
            categoryID: "main",
            startDate: day("2026-11-22"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            recurrence: .daily
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            windowDays: 2
        )

        #expect(candidates.map(\.task.startDate) == [
            day("2026-11-22"),
            day("2026-11-23"),
            day("2026-11-24"),
        ])
    }

    private func day(_ value: String) -> Date {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = TodoTask.protocolCalendar
        formatter.timeZone = TodoTask.protocolCalendar.timeZone
        formatter.dateFormat = "yyyy-MM-dd"
        formatter.isLenient = false
        return formatter.date(from: value)!
    }

    private func at(_ value: String, hour: Int, minute: Int = 0) -> Date {
        TodoTask.protocolCalendar.date(
            bySettingHour: hour,
            minute: minute,
            second: 0,
            of: day(value)
        )!
    }
}
