import Foundation
import Testing
@testable import WooTodoCore

@Suite("v3 重复规则")
struct SchedulePatternTests {
    private let calendar = TodoTask.protocolCalendar

    @Test("只接受规范语法")
    func rejectsNonCanonicalSyntax() {
        let valid = [
            "CN_WORKDAY", "D:1", "D:99", "W:1:1", "W:2:135", "W:1:1234567",
            "M:1:1", "M:3:31", "M:2:L", "Y:1:02-29", "Y:99:12-31",
        ]
        for raw in valid {
            #expect(SchedulePattern(raw: raw) != nil, "\(raw) 应合法")
        }
        let invalid = [
            "", " CN_WORKDAY", "CN_WORKDAY ", "D:1\n",
            "D:0", "D:01", "D:100", "W:1:", "W:1:11", "W:1:21",
            "W:0:1", "W:1:12345671", "M:1:0", "M:1:32", "M:1:01",
            "M:1:l", "Y:1:02-30", "Y:1:13-01", "Y:1:00-01", "Y:01:01-01",
            "d:1",
        ]
        for raw in invalid {
            #expect(SchedulePattern(raw: raw) == nil, "\(raw) 应拒绝")
        }
    }

    @Test("按天规则保持锚点相位")
    func everyDaysKeepsPhase() throws {
        let pattern = try #require(SchedulePattern(raw: "D:3"))
        let anchor = day("2026-01-01")
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2026-01-02"), calendar: calendar) == day("2026-01-04"))
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2026-01-04"), calendar: calendar) == day("2026-01-04"))
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2026-01-05"), calendar: calendar) == day("2026-01-07"))
    }

    @Test("每周规则以首期所在周为第 1 周")
    func everyWeeksCountsFromAnchorWeek() throws {
        let pattern = try #require(SchedulePattern(raw: "W:2:13"))
        let anchor = day("2026-01-07") // 周三，所在周为第 1 周。
        #expect(pattern.onOrAfter(anchor: anchor, date: anchor, calendar: calendar) == anchor)
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2026-01-08"), calendar: calendar) == day("2026-01-19"))
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2026-01-20"), calendar: calendar) == day("2026-01-21"))
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2026-01-22"), calendar: calendar) == day("2026-02-02"))
    }

    @Test("每月规则夹紧月末后仍保留原始日锚点")
    func everyMonthsKeepsOriginalDay() throws {
        let pattern = try #require(SchedulePattern(raw: "M:1:31"))
        let anchor = day("2026-01-31")
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2026-02-01"), calendar: calendar) == day("2026-02-28"))
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2026-03-01"), calendar: calendar) == day("2026-03-31"))
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2026-04-01"), calendar: calendar) == day("2026-04-30"))
    }

    @Test("每年闰日规则在平年夹紧并在闰年恢复")
    func everyYearsLeapDayClamp() throws {
        let pattern = try #require(SchedulePattern(raw: "Y:1:02-29"))
        let anchor = day("2024-02-29")
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2025-01-01"), calendar: calendar) == day("2025-02-28"))
        #expect(pattern.onOrAfter(anchor: anchor, date: day("2028-01-01"), calendar: calendar) == day("2028-02-29"))
    }

    @Test("工作日日历未知时返回 nil，不猜测周一至周五")
    func cnWorkdayUnknownReturnsNil() throws {
        let pattern = try #require(SchedulePattern(raw: "CN_WORKDAY"))
        #expect(pattern.onOrAfter(
            anchor: day("2028-01-01"),
            date: day("2028-01-02"),
            calendar: calendar
        ) == nil)
    }

    @Test("工作日规则使用官方调休和放假数据")
    func cnWorkdayUsesCalendarData() throws {
        let pattern = try #require(SchedulePattern(raw: "CN_WORKDAY"))
        #expect(pattern.onOrAfter(
            anchor: day("2026-02-13"),
            date: day("2026-02-14"),
            calendar: calendar
        ) == day("2026-02-14"))
        #expect(pattern.onOrAfter(
            anchor: day("2026-02-13"),
            date: day("2026-02-15"),
            calendar: calendar
        ) == day("2026-02-24"))
    }

    @Test("上一期查询不会越过锚点")
    func previousOnOrBeforeRespectsAnchor() throws {
        let pattern = try #require(SchedulePattern(raw: "M:1:31"))
        let anchor = day("2026-01-31")
        #expect(pattern.previousOnOrBefore(anchor: anchor, date: day("2026-02-27"), calendar: calendar) == anchor)
        #expect(pattern.previousOnOrBefore(anchor: anchor, date: day("2026-03-30"), calendar: calendar) == day("2026-02-28"))
    }

    private func day(_ value: String) -> Date {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = TodoTask.protocolCalendar
        formatter.timeZone = calendar.timeZone
        formatter.dateFormat = "yyyy-MM-dd"
        formatter.isLenient = false
        return formatter.date(from: value)!
    }
}
