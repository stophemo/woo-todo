import Foundation
import Testing
@testable import WooTodoCore

struct TaskDateStateTests {
    @Test func repeatingTaskUsesOccurrenceWindowInsteadOfSeriesDeadline() throws {
        let start = day("2026-07-15")
        let task = try TodoTask(
            title: "每周复盘",
            categoryID: "main",
            startDate: start,
            endDate: day("2026-07-30"),
            recurrence: .weekly,
            repeatEveryDays: 7,
            scheduleVersion: 2
        )

        #expect(TaskDateState.occurrenceEndDate(task) == day("2026-07-21"))
        #expect(TaskDateState.isActive(task, on: day("2026-07-21")))
        #expect(!TaskDateState.isOverdue(task, on: day("2026-07-21")))
        #expect(!TaskDateState.isActive(task, on: day("2026-07-22")))
        #expect(TaskDateState.isOverdue(task, on: day("2026-07-22")))
        #expect(TaskDateState.isRelevant(task, on: day("2026-07-22")))
    }

    @Test func occurrenceWindowIsClampedBySeriesDeadline() throws {
        let task = try TodoTask(
            title: "每周复盘",
            categoryID: "main",
            startDate: day("2026-07-29"),
            endDate: day("2026-07-30"),
            recurrence: .weekly,
            repeatEveryDays: 7,
            scheduleVersion: 2
        )

        #expect(TaskDateState.occurrenceEndDate(task) == day("2026-07-30"))
        #expect(TaskDateState.isActive(task, on: day("2026-07-30")))
        #expect(TaskDateState.isOverdue(task, on: day("2026-07-31")))
    }

    @Test func onceTaskKeepsExplicitEndDateBehavior() throws {
        let task = try TodoTask(
            title: "一次性任务",
            categoryID: "main",
            startDate: day("2026-07-15"),
            endDate: day("2026-07-20")
        )

        #expect(TaskDateState.isActive(task, on: day("2026-07-20")))
        #expect(TaskDateState.isOverdue(task, on: day("2026-07-21")))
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
}
