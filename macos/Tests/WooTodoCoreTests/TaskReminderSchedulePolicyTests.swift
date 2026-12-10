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
            reminderTime: TaskReminderTime(hour: 19, minute: 0),
            reminderDate: day("2026-06-01"),
            completedAt: day("2026-07-30"),
            recurrence: .daily
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now
        )

        // 系列无截止；投影保持 60 天提醒偏移，并从今天附近的 trigger 开始。
        let candidate = try #require(candidates.first)
        #expect(candidates.count == 8)
        #expect(candidate.task.startDate == day("2026-09-25"))
        #expect(candidate.task.endDate == nil)
        #expect(candidate.task.reminderDate == day("2026-08-26"))
        #expect(candidate.task.status == .pending)
        #expect(candidate.fireDate == at("2026-08-26", hour: 19))
        #expect(candidate.task.id == RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: day("2026-09-25")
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
        // 同一天的多条实例按更新时间和 id 稳定择优，后写入的实例成为当前期。
        #expect(candidates.first?.task.id == duplicate.id)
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

    @Test func completedCurrentOccurrenceProjectsTomorrow() throws {
        let now = at("2026-11-22", hour: 8)
        let task = try TodoTask(
            title: "旧项目",
            categoryID: "main",
            status: .completed,
            startDate: day("2026-11-22"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            completedAt: day("2026-11-22"),
            recurrence: .daily
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now
        )

        #expect(candidates.first?.task.startDate == day("2026-11-23"))
        #expect(candidates.allSatisfy { $0.task.startDate != day("2026-11-22") })
    }

    @Test func weeklyProjectionUsesSamePeriodAndFixedDeadline() throws {
        let now = at("2026-11-20", hour: 8)
        let task = try TodoTask(
            title: "每周复盘",
            categoryID: "main",
            startDate: day("2026-11-06"),
            endDate: day("2026-12-04"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            recurrence: .weekly,
            repeatEveryDays: 7,
            scheduleVersion: 2
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            windowDays: 14
        )

        #expect(candidates.map(\.task.startDate) == [
            day("2026-11-20"),
            day("2026-11-27"),
            day("2026-12-04"),
        ])
        #expect(candidates.allSatisfy { $0.task.endDate == day("2026-12-04") })
        #expect(candidates.allSatisfy { $0.task.repeatEveryDays == 7 })
        #expect(candidates.allSatisfy { $0.task.scheduleVersion == 2 })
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

    @Test func completedLongSeriesDoesNotProjectOnCompletionDay() throws {
        let now = at("2026-08-26", hour: 8)
        let task = try TodoTask(
            title: "旧长期项目",
            categoryID: "main",
            status: .completed,
            startDate: day("2026-07-01"),
            updatedAt: at("2026-08-26", hour: 7),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            completedAt: at("2026-08-26", hour: 7),
            recurrence: .daily
        )

        let sameDay = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            windowDays: 2
        )
        #expect(sameDay.allSatisfy { $0.task.startDate != day("2026-08-26") })
        #expect(sameDay.first?.task.startDate == day("2026-08-27"))

        let nextDay = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: at("2026-08-27", hour: 8),
            windowDays: 1
        )
        #expect(nextDay.first?.task.startDate == day("2026-08-27"))
    }

    @Test func onceMemberDisablesOlderRepeatingSeries() throws {
        let seriesID = UUID()
        let oldDaily = try TodoTask(
            seriesID: seriesID,
            title: "旧每日",
            categoryID: "main",
            startDate: day("2026-08-01"),
            updatedAt: day("2026-08-02"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            recurrence: .daily
        )
        let closed = try TodoTask(
            seriesID: seriesID,
            title: "改成一次性",
            categoryID: "main",
            startDate: day("2026-08-05"),
            updatedAt: day("2026-08-26"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            recurrence: .once
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [oldDaily, closed],
            now: at("2026-08-26", hour: 8),
            windowDays: 7
        )

        #expect(candidates.isEmpty)
    }

    @Test func positiveWeeklyOffsetKeepsSelectedFirstReminderDay() throws {
        let now = at("2026-07-15", hour: 8)
        let task = try TodoTask(
            title: "每周当天提醒",
            categoryID: "main",
            startDate: day("2026-07-08"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: day("2026-07-11"),
            recurrence: .weekly,
            repeatEveryDays: 7,
            scheduleVersion: 2
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            windowDays: 10
        )

        let first = try #require(candidates.first)
        #expect(first.task.startDate == day("2026-07-15"))
        #expect(first.task.reminderDate == day("2026-07-18"))
        #expect(first.fireDate == at("2026-07-18", hour: 9))
        #expect(candidates.allSatisfy { $0.fireDate != at("2026-07-15", hour: 9) })
    }

    @Test func positiveDailyOffsetDoesNotDuplicateFirstReminderDay() throws {
        let now = at("2026-07-22", hour: 8)
        let task = try TodoTask(
            title: "隔几天提醒",
            categoryID: "main",
            startDate: day("2026-07-20"),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: day("2026-07-25"),
            recurrence: .daily
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            windowDays: 5
        )

        #expect(candidates.count == 3)
        #expect(candidates[0].task.id == task.id)
        #expect(candidates[0].fireDate == at("2026-07-25", hour: 9))
        #expect(candidates[1].task.startDate == day("2026-07-26"))
        #expect(candidates[1].fireDate == at("2026-07-26", hour: 9))
        #expect(candidates[2].task.startDate == day("2026-07-27"))
    }


    @Test func projectsPatternReminderWithFixedOffsetFromAnchor() throws {
        let now = at("2026-02-27", hour: 8)
        let task = try TodoTask(
            title: "月末提前提醒",
            categoryID: "main",
            startDate: day("2026-01-31"),
            endDate: nil,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: day("2026-01-29"),
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "M:1:31",
            reminderMode: "vibrate"
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            windowDays: 70
        )

        // 二月末这一期的提前提醒已在 2/26 触发，窗口从 2/27 起只剩三月和四月。
        let march = try #require(candidates.first { $0.task.startDate == day("2026-03-31") })
        #expect(march.task.reminderDate == day("2026-03-29"))
        #expect(march.task.repeatRule == "M:1:31")
        #expect(march.task.scheduleVersion == 3)
        #expect(march.fireDate == at("2026-03-29", hour: 9))
        #expect(march.task.reminderMode == "vibrate")

        let april = try #require(candidates.first { $0.task.startDate == day("2026-04-30") })
        #expect(april.task.reminderDate == day("2026-04-28"))
        #expect(april.fireDate == at("2026-04-28", hour: 9))
    }

    @Test func defaultReminderModeStillDeliversOrdinaryReminder() throws {
        let task = try TodoTask(
            title: "缺省提醒方式",
            categoryID: "main",
            startDate: day("2026-07-24"),
            endDate: nil,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: day("2026-07-23"),
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "D:1",
            reminderMode: nil
        )
        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: at("2026-07-23", hour: 8),
            windowDays: 0
        )
        #expect(candidates.count == 1)
        #expect(candidates.first?.task.reminderMode == nil)
        #expect(candidates.first?.fireDate == at("2026-07-23", hour: 9))
    }

    @Test func defaultReminderModeWithoutTimeDoesNotRemind() throws {
        let task = try TodoTask(
            title: "缺省提醒方式无时间",
            categoryID: "main",
            startDate: day("2026-07-24"),
            endDate: nil,
            reminderTime: nil,
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "D:1",
            reminderMode: nil
        )
        #expect(TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: at("2026-07-23", hour: 8),
            windowDays: 0
        ).isEmpty)
    }

    @Test func nonOccurrencePatternAnchorDoesNotRemind() throws {
        let anchor = try TodoTask(
            title: "非发生日锚点",
            categoryID: "main",
            startDate: day("2026-07-24"),
            endDate: nil,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: day("2026-07-23"),
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "W:2:13",
            reminderMode: "both"
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [anchor],
            now: at("2026-07-23", hour: 8),
            windowDays: 14
        )

        // 周五锚点只确定相位；首个双周发生日是 8/3、8/5，提醒各提前一天。
        #expect(candidates.map(\.task.startDate) == [day("2026-08-03"), day("2026-08-05")])
        #expect(candidates.map(\.task.reminderDate) == [day("2026-08-02"), day("2026-08-04")])
        #expect(candidates.allSatisfy { $0.task.id != anchor.id })
    }

    @Test func weekendWorkdayAnchorProjectsMondayWithDefaultReminderMode() throws {
        let reminder = try TaskReminderTime(hour: 9, minute: 0)
        let anchor = try TodoTask(
            title: "周末首期工作日",
            categoryID: "main",
            startDate: day("2026-11-21"),
            endDate: nil,
            reminderTime: reminder,
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "CN_WORKDAY",
            reminderMode: nil
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [anchor],
            now: at("2026-11-21", hour: 8),
            windowDays: 2
        )

        // 周六锚点不是规则发生日，但未来首个合法首期周一仍应正常投影；
        // 缺省提醒方式不能丢掉已设置的提醒时间。
        #expect(candidates.map(\.task.startDate) == [day("2026-11-23")])
        let monday = try #require(candidates.first)
        #expect(monday.task.id != anchor.id)
        #expect(monday.task.reminderTime == reminder)
        #expect(monday.task.reminderDate == nil)
        #expect(monday.task.reminderMode == nil)
        #expect(monday.fireDate == at("2026-11-23", hour: 9))
    }

    @Test func twoWeekWeekdayAnchorProjectsFutureFirstOccurrence() throws {
        let reminder = try TaskReminderTime(hour: 9, minute: 0)
        let anchor = try TodoTask(
            title: "双周首期非发生日",
            categoryID: "main",
            startDate: day("2026-11-21"),
            endDate: nil,
            reminderTime: reminder,
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "W:2:13",
            reminderMode: nil
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [anchor],
            now: at("2026-11-21", hour: 8),
            windowDays: 10
        )

        // 周六锚点所在周为第 0 周，双周规则的首个未来合法首期是 11/30 周一。
        #expect(candidates.map(\.task.startDate) == [day("2026-11-30")])
        let monday = try #require(candidates.first)
        #expect(monday.task.id != anchor.id)
        #expect(monday.task.reminderTime == reminder)
        #expect(monday.task.reminderMode == nil)
        #expect(monday.fireDate == at("2026-11-30", hour: 9))
    }

    @Test func patternProjectionUsesFirstOccurrenceReminderOffset() throws {
        let earliest = try TodoTask(
            title: "月末提前提醒",
            categoryID: "main",
            startDate: day("2026-01-31"),
            endDate: nil,
            updatedAt: at("2026-01-31", hour: 8),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            reminderDate: day("2026-01-29"),
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "M:1:31"
        )
        let later = try TodoTask(
            title: "月末提前提醒",
            categoryID: "main",
            startDate: day("2026-02-28"),
            endDate: nil,
            updatedAt: at("2026-02-28", hour: 8),
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            // 后续实例的提醒日被编辑偏移，但系列相位仍以首期为准。
            reminderDate: day("2026-02-27"),
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "M:1:31"
        )

        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [earliest, later],
            now: at("2026-03-01", hour: 8),
            windowDays: 40
        )

        let march = try #require(candidates.first { $0.task.startDate == day("2026-03-31") })
        #expect(march.task.reminderDate == day("2026-03-29"))
        #expect(march.fireDate == at("2026-03-29", hour: 9))
    }

    @Test func deletedPatternOccurrenceStopsProjection() throws {
        let now = at("2026-02-27", hour: 8)
        let task = try TodoTask(
            title: "隔天提醒",
            categoryID: "main",
            startDate: day("2026-01-01"),
            endDate: nil,
            reminderTime: TaskReminderTime(hour: 9, minute: 0),
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "D:2"
        )
        let deletedID = RecurringTaskSettler.occurrenceID(
            seriesID: task.seriesID,
            startDate: day("2026-03-02")
        )
        let candidates = TaskReminderSchedulePolicy.candidates(
            tasks: [task],
            now: now,
            deletedTaskIDs: [deletedID],
            windowDays: 10
        )
        #expect(candidates.allSatisfy { $0.task.startDate ?? .distantPast < day("2026-03-02") })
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
