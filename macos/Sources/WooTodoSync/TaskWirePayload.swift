import Foundation

public enum WireTaskTimeType: String, Codable, Sendable {
    case day
    case week
    case month
    case someday
}

public struct WireQuestLineDefinition: Codable, Equatable, Sendable {
    public let id: String
    public let name: String
    public let order: Int

    public static let maximumCount = 200

    public init(id: String, name: String, order: Int) throws {
        guard Self.isValidID(id),
              (1...12).contains(name.unicodeScalars.count),
              !name.contains(where: { $0.isNewline }),
              (0..<WireQuestLineDefinition.maximumCount).contains(order) else {
            throw TaskPayloadValidationError.invalidField("questLines")
        }
        self.id = id
        self.name = name
        self.order = order
    }

    public init(from decoder: Decoder) throws {
        try requireTaskPayloadKeys(
            decoder,
            required: ["id", "name", "order"],
            optional: []
        )
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try container.decode(String.self, forKey: .id)
        self.name = try container.decode(String.self, forKey: .name)
        self.order = try container.decode(Int.self, forKey: .order)
        try validate()
    }

    public func validate() throws {
        _ = try Self(id: id, name: name, order: order)
    }

    static func isValidID(_ value: String) -> Bool {
        value.range(
            of: #"^[a-z0-9][a-z0-9_-]{0,31}$"#,
            options: .regularExpression
        ) != nil
    }
}

public enum WireTaskState: String, Codable, Sendable {
    case pending
    case completed
    case pass
}

public enum WireRecurrence: String, Codable, Sendable {
    case once
    case repeatRule = "repeat"
}

public enum TaskPayloadValidationError: Error, Equatable, LocalizedError {
    case unsupportedProtocolVersion(Int)
    case invalidEntityType(String)
    case invalidField(String)
    case invalidStateCombination

    public var errorDescription: String? {
        switch self {
        case .unsupportedProtocolVersion(let value): "不支持任务正文协议版本：\(value)"
        case .invalidEntityType(let value): "不支持任务正文实体类型：\(value)"
        case .invalidField(let field): "任务正文的 \(field) 字段无效"
        case .invalidStateCombination: "任务正文的时间类型、状态或结算字段组合无效"
        }
    }
}

public struct WireTaskPayload: Codable, Equatable, Sendable {
    public static let fixedTimeZone = "Asia/Shanghai"
    public static let maximumSortOrder = Int64(Int32.max)
    public static let maximumSafeInteger: Int64 = 9_007_199_254_740_991

    private enum CodingKeys: String, CodingKey {
        case protocolVersion
        case entityType
        case id
        case seriesId
        case title
        case timeType
        case periodStart
        case deadlineDate
        case timezone
        case questLine
        case state
        case recurrence
        case sortOrder
        case createdAt
        case updatedAt
        case reminderTime
        case reminderDate
        case settledAt
        case scheduleVersion
        case repeatEveryDays
        case alarmEnabled
        case repeatRule
        case reminderMode
    }

    public let protocolVersion: Int
    public let entityType: String
    public let id: String
    public let seriesId: String
    public let title: String
    public let timeType: WireTaskTimeType
    public let periodStart: String?
    public let deadlineDate: String?
    public let timezone: String
    public let questLine: String
    public let state: WireTaskState
    public let recurrence: WireRecurrence
    public let sortOrder: Int64
    public let createdAt: Int64
    public let updatedAt: Int64
    public let reminderTime: String?
    public let reminderDate: String?
    public let settledAt: Int64?
    public let scheduleVersion: Int?
    public let repeatEveryDays: Int?
    public let alarmEnabled: Bool?
    public let repeatRule: String?
    public let reminderMode: String?

    public init(
        id: String,
        seriesId: String,
        title: String,
        timeType: WireTaskTimeType,
        periodStart: String?,
        deadlineDate: String? = nil,
        timezone: String,
        questLine: String,
        state: WireTaskState,
        recurrence: WireRecurrence,
        sortOrder: Int64,
        createdAt: Int64,
        updatedAt: Int64,
        reminderTime: String? = nil,
        reminderDate: String? = nil,
        settledAt: Int64?,
        scheduleVersion: Int? = nil,
        repeatEveryDays: Int? = nil,
        alarmEnabled: Bool? = nil,
        repeatRule: String? = nil,
        reminderMode: String? = nil
    ) throws {
        self.protocolVersion = 1
        self.entityType = "task"
        self.id = id
        self.seriesId = seriesId
        self.title = title
        self.timeType = timeType
        self.periodStart = periodStart
        self.deadlineDate = deadlineDate
        self.timezone = timezone
        self.questLine = questLine
        self.state = state
        self.recurrence = recurrence
        self.sortOrder = sortOrder
        self.createdAt = createdAt
        self.updatedAt = updatedAt
        self.reminderTime = reminderTime
        self.reminderDate = reminderDate
        self.settledAt = settledAt
        self.scheduleVersion = scheduleVersion
        self.repeatEveryDays = repeatEveryDays
        self.alarmEnabled = alarmEnabled
        self.repeatRule = repeatRule
        self.reminderMode = reminderMode
        try validate()
    }

    public init(from decoder: Decoder) throws {
        try requireTaskPayloadKeys(
            decoder,
            required: [
                "protocolVersion", "entityType", "id", "seriesId", "title",
                "timeType", "periodStart", "timezone", "questLine", "state",
                "recurrence", "sortOrder", "createdAt", "updatedAt", "settledAt",
            ],
            optional: [
                "reminderTime", "reminderDate", "deadlineDate",
                "scheduleVersion", "repeatEveryDays", "alarmEnabled",
                "repeatRule", "reminderMode",
            ]
        )
        let container = try decoder.container(keyedBy: CodingKeys.self)
        guard container.contains(.periodStart), container.contains(.settledAt) else {
            let missingKey: CodingKeys = container.contains(.periodStart) ? .settledAt : .periodStart
            throw DecodingError.keyNotFound(
                missingKey,
                DecodingError.Context(
                    codingPath: decoder.codingPath,
                    debugDescription: "任务正文必须显式包含 periodStart 与 settledAt"
                )
            )
        }
        self.protocolVersion = try container.decode(Int.self, forKey: .protocolVersion)
        self.entityType = try container.decode(String.self, forKey: .entityType)
        self.id = try container.decode(String.self, forKey: .id)
        self.seriesId = try container.decode(String.self, forKey: .seriesId)
        self.title = try container.decode(String.self, forKey: .title)
        self.timeType = try container.decode(WireTaskTimeType.self, forKey: .timeType)
        self.periodStart = try container.decodeIfPresent(String.self, forKey: .periodStart)
        self.deadlineDate = try container.decodeIfPresent(String.self, forKey: .deadlineDate)
        self.timezone = try container.decode(String.self, forKey: .timezone)
        self.questLine = try container.decode(String.self, forKey: .questLine)
        self.state = try container.decode(WireTaskState.self, forKey: .state)
        self.recurrence = try container.decode(WireRecurrence.self, forKey: .recurrence)
        self.sortOrder = try container.decode(Int64.self, forKey: .sortOrder)
        self.createdAt = try container.decode(Int64.self, forKey: .createdAt)
        self.updatedAt = try container.decode(Int64.self, forKey: .updatedAt)
        self.reminderTime = try container.decodeIfPresent(String.self, forKey: .reminderTime)
        self.reminderDate = try container.decodeIfPresent(String.self, forKey: .reminderDate)
        self.settledAt = try container.decodeIfPresent(Int64.self, forKey: .settledAt)
        self.scheduleVersion = try container.decodeIfPresent(Int.self, forKey: .scheduleVersion)
        self.repeatEveryDays = try container.decodeIfPresent(Int.self, forKey: .repeatEveryDays)
        self.alarmEnabled = try container.decodeIfPresent(Bool.self, forKey: .alarmEnabled)
        self.repeatRule = try container.decodeIfPresent(String.self, forKey: .repeatRule)
        self.reminderMode = try container.decodeIfPresent(String.self, forKey: .reminderMode)
        try validate()
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(protocolVersion, forKey: .protocolVersion)
        try container.encode(entityType, forKey: .entityType)
        try container.encode(id, forKey: .id)
        try container.encode(seriesId, forKey: .seriesId)
        try container.encode(title, forKey: .title)
        try container.encode(timeType, forKey: .timeType)
        if let periodStart {
            try container.encode(periodStart, forKey: .periodStart)
        } else {
            try container.encodeNil(forKey: .periodStart)
        }
        if let deadlineDate {
            try container.encode(deadlineDate, forKey: .deadlineDate)
        }
        try container.encode(timezone, forKey: .timezone)
        try container.encode(questLine, forKey: .questLine)
        try container.encode(state, forKey: .state)
        try container.encode(recurrence, forKey: .recurrence)
        try container.encode(sortOrder, forKey: .sortOrder)
        try container.encode(createdAt, forKey: .createdAt)
        try container.encode(updatedAt, forKey: .updatedAt)
        if let reminderTime {
            try container.encode(reminderTime, forKey: .reminderTime)
        }
        if let reminderDate {
            try container.encode(reminderDate, forKey: .reminderDate)
        }
        if let settledAt {
            try container.encode(settledAt, forKey: .settledAt)
        } else {
            try container.encodeNil(forKey: .settledAt)
        }
        if let scheduleVersion {
            try container.encode(scheduleVersion, forKey: .scheduleVersion)
        }
        if let repeatEveryDays {
            try container.encode(repeatEveryDays, forKey: .repeatEveryDays)
        }
        if let alarmEnabled {
            try container.encode(alarmEnabled, forKey: .alarmEnabled)
        }
        if let repeatRule {
            try container.encode(repeatRule, forKey: .repeatRule)
        }
        if let reminderMode {
            try container.encode(reminderMode, forKey: .reminderMode)
        }
    }

    public func validate() throws {
        guard protocolVersion == 1 else {
            throw TaskPayloadValidationError.unsupportedProtocolVersion(protocolVersion)
        }
        guard entityType == "task" else {
            throw TaskPayloadValidationError.invalidEntityType(entityType)
        }
        guard isValidTaskIdentifier(id) else {
            throw TaskPayloadValidationError.invalidField("id")
        }
        guard isValidTaskIdentifier(seriesId) else {
            throw TaskPayloadValidationError.invalidField("seriesId")
        }
        guard (1...120).contains(title.unicodeScalars.count) else {
            throw TaskPayloadValidationError.invalidField("title")
        }
        guard WireQuestLineDefinition.isValidID(questLine) else {
            throw TaskPayloadValidationError.invalidField("questLine")
        }
        guard timezone == Self.fixedTimeZone,
              (0...Self.maximumSortOrder).contains(sortOrder),
              (0...Self.maximumSafeInteger).contains(createdAt),
              (0...Self.maximumSafeInteger).contains(updatedAt),
              deadlineDate.map({ Self.isValidPeriodStart($0, for: .day) }) ?? true,
              deadlineDate == nil || periodStart == nil || deadlineDate! >= periodStart!,
              reminderTime.map(Self.isValidReminderTime) ?? true,
              reminderDate.map({ Self.isValidPeriodStart($0, for: .day) }) ?? true,
              reminderDate == nil || reminderTime != nil,
              scheduleVersion.map({ $0 == 2 || $0 == 3 }) ?? true,
              repeatEveryDays.map({ $0 == 1 || $0 == 7 }) ?? true,
              repeatEveryDays == nil || recurrence == .repeatRule || repeatEveryDays == 1,
              scheduleVersion != 2 || periodStart != nil,
              scheduleVersion != 2 || timeType == .day,
              alarmEnabled != true || reminderTime != nil,
              repeatRule == nil || scheduleVersion == 3,
              reminderMode == nil || scheduleVersion == 3,
              Self.reminderModeIsValid(reminderMode, reminderTime: reminderTime),
              scheduleVersion != 3 || periodStart != nil,
              scheduleVersion != 3 || timeType == .day,
              scheduleVersion != 3 || alarmEnabled != true,
              scheduleVersion != 3 || (repeatEveryDays ?? 1) == 1,
              scheduleVersion != 3 || Self.repeatRuleMatchesRecurrence(
                  repeatRule,
                  recurrence: recurrence
              ),
              settledAt.map({ (0...Self.maximumSafeInteger).contains($0) }) ?? true else {
            throw TaskPayloadValidationError.invalidField("range")
        }

        if timeType == .someday {
            // 无任务日期时仍可使用显式提醒日期加时间；仅设置提醒时间而没有日期保持无效。
            guard periodStart == nil,
                  recurrence == .once,
                  reminderTime == nil || reminderDate != nil else {
                throw TaskPayloadValidationError.invalidStateCombination
            }
        } else {
            guard let periodStart,
                  Self.isValidPeriodStart(periodStart, for: timeType) else {
                throw TaskPayloadValidationError.invalidField("periodStart")
            }
        }
        if state == .pending {
            guard settledAt == nil else {
                throw TaskPayloadValidationError.invalidStateCombination
            }
        } else if settledAt == nil {
            throw TaskPayloadValidationError.invalidStateCombination
        }
    }

    private static func reminderModeIsValid(_ mode: String?, reminderTime: String?) -> Bool {
        guard let mode else { return true }
        guard reminderTime != nil else { return false }
        return ["silent", "sound", "vibrate", "both"].contains(mode)
    }

    private static func repeatRuleMatchesRecurrence(
        _ rule: String?,
        recurrence: WireRecurrence
    ) -> Bool {
        switch recurrence {
        case .once:
            return rule == nil
        case .repeatRule:
            guard let rule else { return false }
            return isValidSchedulePattern(rule)
        }
    }

    /// 与 WooTodoCore.SchedulePattern 保持一致的 v3 规则语法校验。
    private static func isValidSchedulePattern(_ raw: String) -> Bool {
        if raw == "CN_WORKDAY" { return true }
        if let groups = capture(#"^D:([1-9][0-9]?)$"#, raw),
           groups.count == 1,
           let every = Int(groups[0]),
           (1...99).contains(every) {
            return true
        }
        if let groups = capture(#"^W:([1-9][0-9]?):([1-7]+)$"#, raw),
           groups.count == 2,
           let every = Int(groups[0]),
           (1...99).contains(every) {
            let weekdays = groups[1].compactMap { Int(String($0)) }
            return weekdays.count == groups[1].count
                && weekdays.allSatisfy { (1...7).contains($0) }
                && zip(weekdays, weekdays.dropFirst()).allSatisfy { $0 < $1 }
        }
        if let groups = capture(#"^M:([1-9][0-9]?):(L|[1-9][0-9]?)$"#, raw),
           groups.count == 2,
           let every = Int(groups[0]),
           (1...99).contains(every) {
            if groups[1] == "L" { return true }
            guard let day = Int(groups[1]) else { return false }
            return (1...31).contains(day)
        }
        if let groups = capture(#"^Y:([1-9][0-9]?):([0-9]{2})-([0-9]{2})$"#, raw),
           groups.count == 3,
           let every = Int(groups[0]),
           (1...99).contains(every),
           let month = Int(groups[1]),
           let day = Int(groups[2]),
           (1...12).contains(month) {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
            guard let firstDay = calendar.date(
                from: DateComponents(year: 2000, month: month, day: 1)
            ) else { return false }
            let length = calendar.range(of: .day, in: .month, for: firstDay)?.count ?? 0
            return day >= 1 && day <= length
        }
        return false
    }

    private static func capture(_ pattern: String, _ value: String) -> [String]? {
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return nil }
        let range = NSRange(value.startIndex..<value.endIndex, in: value)
        guard let match = regex.firstMatch(in: value, range: range),
              match.range == range else { return nil }
        return (1..<match.numberOfRanges).compactMap { index in
            Range(match.range(at: index), in: value).map { String(value[$0]) }
        }
    }

    private static func isValidPeriodStart(
        _ value: String,
        for timeType: WireTaskTimeType
    ) -> Bool {
        guard value.range(
            of: #"^[0-9]{4}-[0-9]{2}-[0-9]{2}$"#,
            options: .regularExpression
        ) != nil else { return false }
        let components = value.split(separator: "-")
        guard components.count == 3,
              let year = Int(components[0]),
              let month = Int(components[1]),
              let day = Int(components[2]),
              (1...9_999).contains(year) else { return false }

        var calendar = Calendar(identifier: .gregorian)
        calendar.locale = Locale(identifier: "en_US_POSIX")
        calendar.timeZone = TimeZone(identifier: fixedTimeZone)!
        var dateComponents = DateComponents()
        dateComponents.calendar = calendar
        dateComponents.timeZone = calendar.timeZone
        dateComponents.year = year
        dateComponents.month = month
        dateComponents.day = day
        guard let date = calendar.date(from: dateComponents) else { return false }
        let normalized = calendar.dateComponents(
            [.year, .month, .day, .weekday],
            from: date
        )
        guard normalized.year == year,
              normalized.month == month,
              normalized.day == day else { return false }

        switch timeType {
        case .day:
            return true
        case .week:
            return normalized.weekday == 2
        case .month:
            return day == 1
        case .someday:
            return false
        }
    }

    private static func isValidReminderTime(_ value: String) -> Bool {
        value.range(
            of: #"^(?:[01][0-9]|2[0-3]):[0-5][0-9]$"#,
            options: .regularExpression
        ) != nil
    }
}

public struct WireTombstonePayload: Codable, Equatable, Sendable {
    public let protocolVersion: Int
    public let entityType: String
    public let id: String
    public let deletedAt: Int64

    public init(id: String, deletedAt: Int64) throws {
        self.protocolVersion = 1
        self.entityType = "tombstone"
        self.id = id
        self.deletedAt = deletedAt
        try validate()
    }

    public init(from decoder: Decoder) throws {
        try requireExactTaskPayloadKeys(
            decoder,
            expected: ["protocolVersion", "entityType", "id", "deletedAt"]
        )
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.protocolVersion = try container.decode(Int.self, forKey: .protocolVersion)
        self.entityType = try container.decode(String.self, forKey: .entityType)
        self.id = try container.decode(String.self, forKey: .id)
        self.deletedAt = try container.decode(Int64.self, forKey: .deletedAt)
        try validate()
    }

    public func validate() throws {
        guard protocolVersion == 1 else {
            throw TaskPayloadValidationError.unsupportedProtocolVersion(protocolVersion)
        }
        guard entityType == "tombstone" else {
            throw TaskPayloadValidationError.invalidEntityType(entityType)
        }
        guard isValidTaskIdentifier(id),
              (0...WireTaskPayload.maximumSafeInteger).contains(deletedAt) else {
            throw TaskPayloadValidationError.invalidField("tombstone")
        }
    }
}

public struct WireDisplayConfigurationPayload: Codable, Equatable, Sendable {
    public static let fixedID = "display.today.configuration"

    private enum CodingKeys: String, CodingKey {
        case protocolVersion
        case entityType
        case id
        case headerTemplate
        case subtitleTemplate
        case startDate
        case deadlineDate
        case questLines
    }

    public let protocolVersion: Int
    public let entityType: String
    public let id: String
    public let headerTemplate: String
    public let subtitleTemplate: String
    public let startDate: String
    public let deadlineDate: String
    public let questLines: [WireQuestLineDefinition]

    public init(
        headerTemplate: String,
        subtitleTemplate: String,
        startDate: String,
        deadlineDate: String,
        questLines: [WireQuestLineDefinition] = []
    ) throws {
        self.protocolVersion = 1
        self.entityType = "displayConfiguration"
        self.id = Self.fixedID
        self.headerTemplate = headerTemplate
        self.subtitleTemplate = subtitleTemplate
        self.startDate = startDate
        self.deadlineDate = deadlineDate
        self.questLines = questLines
        try validate()
    }

    public init(from decoder: Decoder) throws {
        try requireTaskPayloadKeys(
            decoder,
            required: [
                "protocolVersion", "entityType", "id", "headerTemplate",
                "subtitleTemplate", "startDate", "deadlineDate",
            ],
            optional: ["questLines"]
        )
        let container = try decoder.container(keyedBy: CodingKeys.self)
        protocolVersion = try container.decode(Int.self, forKey: .protocolVersion)
        entityType = try container.decode(String.self, forKey: .entityType)
        id = try container.decode(String.self, forKey: .id)
        headerTemplate = try container.decode(String.self, forKey: .headerTemplate)
        subtitleTemplate = try container.decode(String.self, forKey: .subtitleTemplate)
        startDate = try container.decode(String.self, forKey: .startDate)
        deadlineDate = try container.decode(String.self, forKey: .deadlineDate)
        questLines = try container.decodeIfPresent(
            [WireQuestLineDefinition].self,
            forKey: .questLines
        ) ?? []
        try validate()
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(protocolVersion, forKey: .protocolVersion)
        try container.encode(entityType, forKey: .entityType)
        try container.encode(id, forKey: .id)
        try container.encode(headerTemplate, forKey: .headerTemplate)
        try container.encode(subtitleTemplate, forKey: .subtitleTemplate)
        try container.encode(startDate, forKey: .startDate)
        try container.encode(deadlineDate, forKey: .deadlineDate)
        if !questLines.isEmpty {
            try container.encode(questLines, forKey: .questLines)
        }
    }

    public func validate() throws {
        guard protocolVersion == 1 else {
            throw TaskPayloadValidationError.unsupportedProtocolVersion(protocolVersion)
        }
        guard entityType == "displayConfiguration" else {
            throw TaskPayloadValidationError.invalidEntityType(entityType)
        }
        guard id == Self.fixedID,
              headerTemplate.unicodeScalars.count <= 80,
              subtitleTemplate.unicodeScalars.count <= 160,
              !headerTemplate.contains(where: { $0.isNewline }),
              !subtitleTemplate.contains(where: { $0.isNewline }),
              Self.isValidISODate(startDate),
              Self.isValidISODate(deadlineDate) else {
            throw TaskPayloadValidationError.invalidField("displayConfiguration")
        }
        if !questLines.isEmpty {
            guard questLines.count <= WireQuestLineDefinition.maximumCount else {
                throw TaskPayloadValidationError.invalidField("questLines")
            }
            var ids = Set<String>()
            var orders = Set<Int>()
            for line in questLines {
                try line.validate()
                guard ids.insert(line.id).inserted, orders.insert(line.order).inserted else {
                    throw TaskPayloadValidationError.invalidField("questLines")
                }
            }
        }
    }

    private static func isValidISODate(_ value: String) -> Bool {
        guard value.range(
            of: #"^[0-9]{4}-[0-9]{2}-[0-9]{2}$"#,
            options: .regularExpression
        ) != nil else { return false }
        let formatter = DateFormatter()
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: WireTaskPayload.fixedTimeZone)
        formatter.dateFormat = "yyyy-MM-dd"
        formatter.isLenient = false
        return formatter.date(from: value).map { formatter.string(from: $0) == value } ?? false
    }
}

private func isValidTaskIdentifier(_ value: String) -> Bool {
    (8...128).contains(value.unicodeScalars.count)
        && value.range(
            of: #"^[A-Za-z0-9._:-]+$"#,
            options: .regularExpression
        ) != nil
}

private struct TaskPayloadAnyCodingKey: CodingKey {
    let stringValue: String
    let intValue: Int?

    init?(stringValue: String) {
        self.stringValue = stringValue
        self.intValue = nil
    }

    init?(intValue: Int) {
        self.stringValue = String(intValue)
        self.intValue = intValue
    }
}

private func requireExactTaskPayloadKeys(
    _ decoder: Decoder,
    expected: Set<String>
) throws {
    let container = try decoder.container(keyedBy: TaskPayloadAnyCodingKey.self)
    let actual = Set(container.allKeys.map(\.stringValue))
    guard actual == expected else {
        throw DecodingError.dataCorrupted(
            DecodingError.Context(
                codingPath: decoder.codingPath,
                debugDescription: "任务正文 JSON 字段不匹配"
            )
        )
    }
}

private func requireTaskPayloadKeys(
    _ decoder: Decoder,
    required: Set<String>,
    optional: Set<String>
) throws {
    let container = try decoder.container(keyedBy: TaskPayloadAnyCodingKey.self)
    let actual = Set(container.allKeys.map(\.stringValue))
    guard required.isSubset(of: actual), actual.subtracting(required).isSubset(of: optional) else {
        throw DecodingError.dataCorrupted(
            DecodingError.Context(
                codingPath: decoder.codingPath,
                debugDescription: "任务正文 JSON 字段不匹配"
            )
        )
    }
}

public enum WireTaskEntity: Codable, Equatable, Sendable {
    case task(WireTaskPayload)
    case tombstone(WireTombstonePayload)
    case displayConfiguration(WireDisplayConfigurationPayload)

    private enum CodingKeys: String, CodingKey {
        case entityType
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        switch try container.decode(String.self, forKey: .entityType) {
        case "task": self = .task(try WireTaskPayload(from: decoder))
        case "tombstone": self = .tombstone(try WireTombstonePayload(from: decoder))
        case "displayConfiguration":
            self = .displayConfiguration(try WireDisplayConfigurationPayload(from: decoder))
        case let type: throw TaskPayloadValidationError.invalidEntityType(type)
        }
    }

    public func encode(to encoder: Encoder) throws {
        switch self {
        case .task(let payload): try payload.encode(to: encoder)
        case .tombstone(let payload): try payload.encode(to: encoder)
        case .displayConfiguration(let payload): try payload.encode(to: encoder)
        }
    }
}

public enum TaskPayloadCodec {
    public static func encode(_ payload: WireTaskEntity) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return try encoder.encode(payload)
    }

    public static func decode(_ data: Data) throws -> WireTaskEntity {
        try JSONDecoder().decode(WireTaskEntity.self, from: data)
    }

    public static func seal(
        _ payload: WireTaskEntity,
        vaultKey: Data,
        metadata: SyncAADMetadata,
        nonce: Data? = nil
    ) throws -> EncryptedEnvelope {
        try AES256GCM.seal(
            encode(payload),
            key: vaultKey,
            nonce: nonce,
            authenticating: SyncAAD.data(metadata)
        )
    }

    public static func open(
        _ envelope: EncryptedEnvelope,
        vaultKey: Data,
        metadata: SyncAADMetadata
    ) throws -> WireTaskEntity {
        let data = try AES256GCM.open(
            envelope,
            key: vaultKey,
            authenticating: SyncAAD.data(metadata)
        )
        return try decode(data)
    }
}
