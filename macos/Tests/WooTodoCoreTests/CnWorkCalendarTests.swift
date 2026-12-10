import Testing
@testable import WooTodoCore

@Suite("中国大陆工作日日历")
struct CnWorkCalendarTests {
    @Test("周末调休上班日按工作日处理")
    func explicitMakeupWorkdaysOverrideWeekends() {
        for value in [
            "2024-02-04",
            "2025-02-08",
            "2026-02-14",
            "2026-10-10",
            "2027-01-31",
            "2027-10-09",
        ] {
            #expect(CnWorkCalendar.isWorkday(value) == true, "\(value)")
        }
    }

    @Test("法定假日和普通周末休息")
    func holidaysAndOrdinaryWeekendsAreOff() {
        for value in [
            "2024-02-12",
            "2025-10-01",
            "2026-02-17",
            "2027-02-08",
            "2027-03-06",
            "2027-03-07",
        ] {
            #expect(CnWorkCalendar.isWorkday(value) == false, "\(value)")
        }
    }

    @Test("春节假期前后边界由通知中的日期决定")
    func springFestivalBoundariesAreExplicit() {
        #expect(CnWorkCalendar.isWorkday("2025-01-27") == true)
        #expect(CnWorkCalendar.isWorkday("2025-02-05") == true)
        #expect(CnWorkCalendar.isWorkday("2026-02-14") == true)
        #expect(CnWorkCalendar.isWorkday("2026-02-24") == true)
        #expect(CnWorkCalendar.isWorkday("2027-02-04") == true)
        #expect(CnWorkCalendar.isWorkday("2027-02-14") == true)
    }

    @Test("跨年边界不泄漏相邻年份规则")
    func yearBoundariesDoNotLeakBetweenYears() {
        #expect(CnWorkCalendar.isWorkday("2024-12-31") == true)
        #expect(CnWorkCalendar.isWorkday("2025-01-01") == false)
        #expect(CnWorkCalendar.isWorkday("2025-12-31") == true)
        #expect(CnWorkCalendar.isWorkday("2026-01-01") == false)
        #expect(CnWorkCalendar.isWorkday("2026-12-31") == true)
        #expect(CnWorkCalendar.isWorkday("2027-01-01") == false)
        #expect(CnWorkCalendar.isWorkday("2027-12-31") == true)
    }

    @Test("未知年份和非法日期返回 nil")
    func unknownYearsAndInvalidDatesReturnNil() {
        #expect(CnWorkCalendar.isWorkday("2023-12-31") == nil)
        #expect(CnWorkCalendar.isWorkday("2028-01-01") == nil)
        #expect(CnWorkCalendar.isWorkday("2099-01-01") == nil)
        #expect(CnWorkCalendar.isWorkday("2027-02-29") == nil)
        #expect(CnWorkCalendar.isWorkday("2026-2-03") == nil)
        #expect(CnWorkCalendar.isWorkday("") == nil)
    }
}
