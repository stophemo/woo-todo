import Foundation

/// v3 重复规则。字符串是跨端协议，只接受以下规范形式：
///
/// - `CN_WORKDAY`：中国大陆实际工作日（调用 `CnWorkCalendar`，未知年份不猜测）
/// - `D:n`：每 n 天，1 <= n <= 99
/// - `W:n:digits`：每 n 周的指定 ISO 星期（1=周一...7=周日，升序且不重复）
/// - `M:n:(1..31|L)`：每 n 个月的第几天或最后一天
/// - `Y:n:MM-DD`：每 n 年的指定月日，闰日遇到平年夹紧到 2 月 28 日
///
/// 所有规则都以系列首期 `onOrAfter` 的 anchor 为相位起点。规则本身不修改：
/// 例如 `M:1:31` 在二月返回 28/29 日后，三月仍按原始 31 日计算。
public enum SchedulePattern: Equatable, Sendable {
    case cnWorkday
    case everyDays(Int)
    case everyWeeks(Int, [Int])
    case everyMonths(Int, dayOfMonth: Int?)
    case everyYears(Int, month: Int, day: Int)

    public static let maximumInterval = 99

    private static let dailyPattern = try! NSRegularExpression(pattern: #"^D:([1-9][0-9]?)$"#)
    private static let weeklyPattern = try! NSRegularExpression(pattern: #"^W:([1-9][0-9]?):([1-7]+)$"#)
    private static let monthlyPattern = try! NSRegularExpression(pattern: #"^M:([1-9][0-9]?):(L|[1-9][0-9]?)$"#)
    private static let yearlyPattern = try! NSRegularExpression(pattern: #"^Y:([1-9][0-9]?):([0-9]{2})-([0-9]{2})$"#)

    public init?(raw: String) {
        // 规则字符串是跨端协议，必须与 JSON Schema 的锚定 pattern 一致；
        // 不能 trim，否则带首尾空白的坏数据会被静默接受并写回各端。
        let value = raw
        guard !value.isEmpty else { return nil }
        if value == "CN_WORKDAY" {
            self = .cnWorkday
            return
        }
        if let match = Self.match(Self.dailyPattern, value),
           let every = Self.integer(match, 1, in: value),
           (1...Self.maximumInterval).contains(every) {
            self = .everyDays(every)
            return
        }
        if let match = Self.match(Self.weeklyPattern, value),
           let every = Self.integer(match, 1, in: value),
           (1...Self.maximumInterval).contains(every) {
            let weekdays = Self.substring(match, 2, in: value).compactMap { Int(String($0)) }
            guard weekdays.count == Self.substring(match, 2, in: value).count,
                  weekdays.allSatisfy({ (1...7).contains($0) }),
                  zip(weekdays, weekdays.dropFirst()).allSatisfy({ $0 < $1 }) else {
                return nil
            }
            self = .everyWeeks(every, weekdays)
            return
        }
        if let match = Self.match(Self.monthlyPattern, value),
           let every = Self.integer(match, 1, in: value),
           (1...Self.maximumInterval).contains(every) {
            let dayText = Self.substring(match, 2, in: value)
            if dayText == "L" {
                self = .everyMonths(every, dayOfMonth: nil)
                return
            }
            guard let day = Int(dayText), (1...31).contains(day) else { return nil }
            self = .everyMonths(every, dayOfMonth: day)
            return
        }
        if let match = Self.match(Self.yearlyPattern, value),
           let every = Self.integer(match, 1, in: value),
           (1...Self.maximumInterval).contains(every),
           let month = Self.integer(match, 2, in: value),
           let day = Self.integer(match, 3, in: value),
           (1...12).contains(month),
           Self.isValidGregorianMonthDay(month: month, day: day) {
            self = .everyYears(every, month: month, day: day)
            return
        }
        return nil
    }

    /// 返回不早于 `max(anchor, date)` 的最近一次发生。
    ///
    /// 工作日规则在所需年份的日历数据未知时返回 nil；调用方必须保留序列，
    /// 等数据可用后再继续，不能假设周一至周五都是工作日。
    public func onOrAfter(
        anchor: Date,
        date: Date,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> Date? {
        let anchorDay = calendar.startOfDay(for: anchor)
        let floor = max(calendar.startOfDay(for: date), anchorDay)
        switch self {
        case .cnWorkday:
            var candidate = floor
            for _ in 0..<62 {
                guard let workday = CnWorkCalendar.isWorkday(Self.isoDate(candidate, calendar: calendar)) else {
                    return nil
                }
                if workday { return candidate }
                guard let next = calendar.date(byAdding: .day, value: 1, to: candidate),
                      next > candidate else { return nil }
                candidate = next
            }
            return nil
        case .everyDays(let every):
            let passed = Self.days(from: anchorDay, to: floor, calendar: calendar)
            let steps = Self.ceilDiv(passed, every)
            return calendar.date(byAdding: .day, value: steps * every, to: anchorDay)
        case .everyWeeks(let every, let weekdays):
            let anchorMonday = Self.isoMonday(for: anchorDay, calendar: calendar)
            let floorMonday = Self.isoMonday(for: floor, calendar: calendar)
            let weeks = Self.days(from: anchorMonday, to: floorMonday, calendar: calendar) / 7
            var block = Self.floorDiv(weeks, every)
            for _ in 0..<2 {
                if let candidate = Self.weeklyCandidate(
                    block: block,
                    every: every,
                    weekdays: weekdays,
                    anchorMonday: anchorMonday,
                    floor: floor,
                    calendar: calendar
                ) {
                    return candidate
                }
                block += 1
            }
            while true {
                if let candidate = Self.weeklyCandidate(
                    block: block,
                    every: every,
                    weekdays: weekdays,
                    anchorMonday: anchorMonday,
                    floor: floor,
                    calendar: calendar
                ) {
                    return candidate
                }
                block += 1
            }
        case .everyMonths(let every, let dayOfMonth):
            let anchorMonth = Self.monthIndex(for: anchorDay, calendar: calendar)
            let floorMonth = Self.monthIndex(for: floor, calendar: calendar)
            var block = Self.floorDiv(floorMonth - anchorMonth, every)
            for _ in 0..<2 {
                if let candidate = Self.monthlyCandidate(
                    block: block,
                    every: every,
                    dayOfMonth: dayOfMonth,
                    anchorMonth: anchorMonth,
                    floor: floor,
                    calendar: calendar
                ) {
                    return candidate
                }
                block += 1
            }
            while true {
                if let candidate = Self.monthlyCandidate(
                    block: block,
                    every: every,
                    dayOfMonth: dayOfMonth,
                    anchorMonth: anchorMonth,
                    floor: floor,
                    calendar: calendar
                ) {
                    return candidate
                }
                block += 1
            }
        case .everyYears(let every, let month, let day):
            let anchorYear = calendar.component(.year, from: anchorDay)
            let floorYear = calendar.component(.year, from: floor)
            var block = Self.floorDiv(floorYear - anchorYear, every)
            for _ in 0..<2 {
                if let candidate = Self.yearlyCandidate(
                    block: block,
                    every: every,
                    month: month,
                    day: day,
                    anchorYear: anchorYear,
                    floor: floor,
                    calendar: calendar
                ) {
                    return candidate
                }
                block += 1
            }
            while true {
                if let candidate = Self.yearlyCandidate(
                    block: block,
                    every: every,
                    month: month,
                    day: day,
                    anchorYear: anchorYear,
                    floor: floor,
                    calendar: calendar
                ) {
                    return candidate
                }
                block += 1
            }
        }
    }

    public func matches(
        anchor: Date,
        date: Date,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> Bool {
        guard let occurrence = onOrAfter(anchor: anchor, date: date, calendar: calendar) else {
            return false
        }
        return calendar.isDate(occurrence, inSameDayAs: date)
    }

    /// 返回不晚于 `date` 且不早于 anchor 的最近一次发生。
    public func previousOnOrBefore(
        anchor: Date,
        date: Date,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> Date? {
        let anchorDay = calendar.startOfDay(for: anchor)
        let target = calendar.startOfDay(for: date)
        guard target >= anchorDay else { return nil }
        let searchStart = max(
            anchorDay,
            calendar.date(byAdding: .day, value: -maximumGapDays, to: target) ?? anchorDay
        )
        guard var candidate = onOrAfter(anchor: anchorDay, date: searchStart, calendar: calendar) else {
            return nil
        }
        var previous: Date?
        while candidate <= target {
            previous = candidate
            guard let next = onOrAfter(
                anchor: anchorDay,
                date: calendar.date(byAdding: .day, value: 1, to: candidate) ?? candidate,
                calendar: calendar
            ), next > candidate else { break }
            candidate = next
        }
        return previous
    }

    /// 供 UI 展示的简体中文摘要。
    public var label: String {
        switch self {
        case .cnWorkday:
            return "每个工作日"
        case .everyDays(let every):
            return every == 1 ? "每天" : "每 \(every) 天"
        case .everyWeeks(let every, let weekdays):
            let days = weekdays.map { weekday -> String in
                switch weekday {
                case 1: "周一"
                case 2: "周二"
                case 3: "周三"
                case 4: "周四"
                case 5: "周五"
                case 6: "周六"
                default: "周日"
                }
            }.joined(separator: "、")
            return every == 1 ? "每周 \(days)" : "每 \(every) 周 \(days)"
        case .everyMonths(let every, let dayOfMonth):
            let dayLabel = dayOfMonth.map { "\($0) 日" } ?? "最后一天"
            return every == 1 ? "每月 \(dayLabel)" : "每 \(every) 个月 \(dayLabel)"
        case .everyYears(let every, let month, let day):
            return every == 1
                ? "每年 \(month) 月 \(day) 日"
                : "每 \(every) 年 \(month) 月 \(day) 日"
        }
    }

    /// 两次发生之间的最大天数，用于从某个日期向前定位上一期。
    public var maximumGapDays: Int {
        switch self {
        case .cnWorkday:
            return 62
        case .everyDays(let every):
            return every
        case .everyWeeks(let every, _):
            return every * 7
        case .everyMonths(let every, _):
            return every * 31
        case .everyYears(let every, _, _):
            return every * 366
        }
    }

    /// ISO 1=周一...7=周日。
    public static func isoWeekday(
        _ date: Date,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> Int {
        let weekday = calendar.component(.weekday, from: date)
        return ((weekday + 5) % 7) + 1
    }

    public static func isoDate(
        _ date: Date,
        calendar: Calendar = TodoTask.protocolCalendar
    ) -> String {
        let components = calendar.dateComponents([.year, .month, .day], from: date)
        return String(
            format: "%04d-%02d-%02d",
            components.year ?? 0,
            components.month ?? 0,
            components.day ?? 0
        )
    }

    private static func weeklyCandidate(
        block: Int,
        every: Int,
        weekdays: [Int],
        anchorMonday: Date,
        floor: Date,
        calendar: Calendar
    ) -> Date? {
        guard let blockMonday = calendar.date(
            byAdding: .day,
            value: block * every * 7,
            to: anchorMonday
        ) else { return nil }
        for weekday in weekdays {
            guard let candidate = calendar.date(
                byAdding: .day,
                value: weekday - 1,
                to: blockMonday
            ) else { continue }
            if candidate >= floor { return candidate }
        }
        return nil
    }

    private static func monthlyCandidate(
        block: Int,
        every: Int,
        dayOfMonth: Int?,
        anchorMonth: Int,
        floor: Date,
        calendar: Calendar
    ) -> Date? {
        let monthIndex = anchorMonth + block * every
        let year = floorDiv(monthIndex, 12)
        let month = floorMod(monthIndex, 12) + 1
        guard let firstDay = calendar.date(from: DateComponents(year: year, month: month, day: 1)) else {
            return nil
        }
        let length = calendar.range(of: .day, in: .month, for: firstDay)?.count ?? 31
        let day = dayOfMonth.map { min($0, length) } ?? length
        guard let candidate = calendar.date(
            from: DateComponents(year: year, month: month, day: day)
        ) else { return nil }
        return candidate >= floor ? candidate : nil
    }

    private static func yearlyCandidate(
        block: Int,
        every: Int,
        month: Int,
        day: Int,
        anchorYear: Int,
        floor: Date,
        calendar: Calendar
    ) -> Date? {
        let year = anchorYear + block * every
        guard let firstDay = calendar.date(from: DateComponents(year: year, month: month, day: 1)) else {
            return nil
        }
        let length = calendar.range(of: .day, in: .month, for: firstDay)?.count ?? 31
        guard let candidate = calendar.date(
            from: DateComponents(year: year, month: month, day: min(day, length))
        ) else { return nil }
        return candidate >= floor ? candidate : nil
    }

    private static func isoMonday(for date: Date, calendar: Calendar) -> Date {
        let day = calendar.startOfDay(for: date)
        return calendar.date(byAdding: .day, value: -(isoWeekday(day, calendar: calendar) - 1), to: day) ?? day
    }

    private static func monthIndex(for date: Date, calendar: Calendar) -> Int {
        calendar.component(.year, from: date) * 12 + calendar.component(.month, from: date) - 1
    }

    private static func days(from start: Date, to end: Date, calendar: Calendar) -> Int {
        calendar.dateComponents([.day], from: start, to: end).day ?? 0
    }

    private static func ceilDiv(_ value: Int, _ divisor: Int) -> Int {
        guard value > 0 else { return 0 }
        return (value + divisor - 1) / divisor
    }

    private static func floorDiv(_ value: Int, _ divisor: Int) -> Int {
        let quotient = value / divisor
        return value % divisor < 0 ? quotient - 1 : quotient
    }

    private static func floorMod(_ value: Int, _ divisor: Int) -> Int {
        let remainder = value % divisor
        return remainder < 0 ? remainder + divisor : remainder
    }

    private static func isValidGregorianMonthDay(month: Int, day: Int) -> Bool {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        guard let firstDay = calendar.date(from: DateComponents(year: 2000, month: month, day: 1)) else {
            return false
        }
        let length = calendar.range(of: .day, in: .month, for: firstDay)?.count ?? 0
        return day <= length
    }

    private static func match(_ regex: NSRegularExpression, _ value: String) -> NSTextCheckingResult? {
        let range = NSRange(value.startIndex..<value.endIndex, in: value)
        guard let match = regex.firstMatch(in: value, range: range),
              match.range == range else { return nil }
        return match
    }

    private static func substring(
        _ match: NSTextCheckingResult,
        _ index: Int,
        in value: String
    ) -> String {
        guard let range = Range(match.range(at: index), in: value) else { return "" }
        return String(value[range])
    }

    private static func integer(
        _ match: NSTextCheckingResult,
        _ index: Int,
        in value: String
    ) -> Int? {
        Int(substring(match, index, in: value))
    }
}
