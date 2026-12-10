import Foundation

/// 标签输入解析结果。none 表示留空、不设置标签。
public enum TaskCategoryInput: Equatable, Sendable {
    case none
    case existing(TaskCategory)
    case create(TaskCategory)
}

/// 任务标签（分类）。order 越小越靠前。
public struct TaskCategory: Identifiable, Codable, Equatable, Hashable, Sendable {
    public static let inboxID = "inbox"
    /// 新建标签的默认上限；实际值可由设置覆盖。
    public static let defaultMaximumCount = 32
    /// 协议与本地存储允许的硬上限，避免异常数据无限增长。
    public static let maximumAllowedCount = 200
    public static let maximumNameLength = 12

    private static let idPattern = "^[a-z0-9][a-z0-9_-]{0,31}$"
    private static let customIDCharacters = Array("abcdefghijklmnopqrstuvwxyz0123456789")

    public let id: String
    public var name: String
    public var order: Int

    public static let defaults: [TaskCategory] = [
        try! TaskCategory(id: inboxID, name: "未分类", order: 0),
    ]

    public init(id: String, name: String, order: Int) throws {
        guard Self.isValidID(id) else { throw TaskValidationError.invalidCategory }
        let normalizedName = try Self.normalizeName(name)
        guard (0..<Self.maximumAllowedCount).contains(order) else {
            throw TaskValidationError.invalidCategory
        }
        self.id = id
        self.name = normalizedName
        self.order = order
    }

    public static func clampMaximumCount(_ value: Int) -> Int {
        min(max(value, 1), maximumAllowedCount)
    }

    public static func isValidID(_ value: String) -> Bool {
        value.range(of: idPattern, options: .regularExpression) != nil
    }

    public static func normalizeName(_ value: String) throws -> String {
        let normalized = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty,
              normalized.unicodeScalars.count <= maximumNameLength,
              !normalized.contains(where: { $0.isNewline }) else {
            throw TaskValidationError.invalidCategory
        }
        return normalized
    }

    /// 去重、保留当前优先级顺序并重排 order；缺少 inbox 时补在最前。
    public static func normalizeList(_ input: [TaskCategory]) -> [TaskCategory] {
        var hasInbox = false
        var seenIds = Set<String>()
        var seenNames = Set<String>()
        var values: [TaskCategory] = []
        for category in input {
            guard let name = try? normalizeName(category.name),
                  isValidID(category.id),
                  seenIds.insert(category.id).inserted,
                  seenNames.insert(name).inserted else {
                continue
            }
            let normalized = try? TaskCategory(id: category.id, name: name, order: 0)
            guard let normalized else { continue }
            if category.id == inboxID { hasInbox = true }
            values.append(normalized)
        }
        if !hasInbox {
            values.insert(
                try! TaskCategory(id: inboxID, name: "未分类", order: 0),
                at: 0
            )
        }
        var limited = Array(values.prefix(maximumAllowedCount))
        if !limited.contains(where: { $0.id == inboxID }) {
            limited[limited.count - 1] = try! TaskCategory(
                id: inboxID,
                name: "未分类",
                order: 0
            )
        }
        return limited.enumerated().map { index, category in
            try! TaskCategory(id: category.id, name: category.name, order: index)
        }
    }

    /// 解析标签输入：留空表示无标签；优先匹配已有名称，否则生成待持久化的新标签。
    public static func resolveInput(
        _ input: String,
        categories: [TaskCategory],
        maximumCount: Int = defaultMaximumCount
    ) throws -> TaskCategoryInput {
        let text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return .none }

        let current = normalizeList(categories)
        if let matched = current.first(where: { $0.name.matchesInput(text) }) {
            return .existing(matched)
        }

        let name = try normalizeName(text)
        let limit = clampMaximumCount(maximumCount)
        guard current.count < limit else {
            throw TaskValidationError.categoryLimitReached(limit: limit)
        }
        return .create(try TaskCategory(
            id: newID(existing: Set(current.map(\.id))),
            name: name,
            order: current.count
        ))
    }

    public static func newID(existing: Set<String>) -> String {
        for _ in 0..<64 {
            let suffix = String((0..<7).map { _ in customIDCharacters.randomElement()! })
            let candidate = "c\(suffix)"
            if !existing.contains(candidate) { return candidate }
        }
        preconditionFailure("无法生成唯一分类 ID")
    }

    public static func resolveName(
        id: String,
        categories: [TaskCategory],
        archivedNames: [String: String] = [:]
    ) -> String {
        categories.first(where: { $0.id == id })?.name
            ?? archivedNames[id]
            ?? defaults.first(where: { $0.id == id })?.name
            ?? "未分类"
    }
}

private extension String {
    func matchesInput(_ input: String) -> Bool {
        compare(input, options: [.caseInsensitive, .diacriticInsensitive]) == .orderedSame
    }
}

/// Pass 是放弃后的最终状态，会进入历史；不再自动产生。
public enum TaskStatus: String, Codable, CaseIterable, Sendable {
    case pending
    case completed
    case pass

    public var displayName: String {
        switch self {
        case .pending: "待完成"
        case .completed: "已完成"
        case .pass: "已放弃"
        }
    }
}

/// 任务重复规则。daily/weekly 分别按 1/7 天生成下一期。
public enum TaskRecurrence: String, Codable, CaseIterable, Sendable {
    case once
    case daily
    case weekly

    public var displayName: String {
        switch self {
        case .once: "不重复"
        case .daily: "每天"
        case .weekly: "每周"
        }
    }

    /// 周期天数；不重复任务没有生成周期，按 1 天处理。
    public var periodDays: Int {
        switch self {
        case .once, .daily: 1
        case .weekly: 7
        }
    }

    public var isRepeating: Bool { self != .once }
}

public enum TaskValidationError: LocalizedError, Equatable {
    case emptyTitle
    case titleTooLong
    case invalidDates
    case invalidCategory
    case categoryLimitReached(limit: Int)
    case invalidReminderTime
    case invalidReminderDate
    case invalidState
    case invalidRecurrence
    case invalidRepeatRule
    case invalidReminderMode
    case invalidAlarm
    case invalidPatternEdit

    public var errorDescription: String? {
        switch self {
        case .emptyTitle: "任务内容不能为空"
        case .titleTooLong: "任务内容不能超过 120 个 Unicode 字符"
        case .invalidDates: "结束日期不能早于任务日期，且设置结束日期时必须同时设置任务日期"
        case .invalidCategory: "标签无效：名称需为 1–12 个字符，标识需为 1–32 位小写字母、数字、下划线或连字符"
        case let .categoryLimitReached(limit):
            "最多只能有 \(limit) 个标签，请先删除或合并一个已有标签"
        case .invalidReminderTime: "提醒时间必须是 00:00 到 23:59，且需要任务日期或提醒日期"
        case .invalidReminderDate: "提醒日期必须是有效日期，且必须同时设置提醒时间"
        case .invalidState: "任务状态与结算时间组合无效"
        case .invalidRecurrence: "重复任务必须设置任务日期，周期只能是每天或每周"
        case .invalidRepeatRule: "v3 重复任务的重复规则无效"
        case .invalidReminderMode: "v3 提醒方式无效，或未同时设置提醒时间"
        case .invalidAlarm: "只有设置了提醒时间才能开启系统闹钟"
        case .invalidPatternEdit:
            "v3 任务必须保留任务日期；规则重复和提醒方式不能在旧编辑器中修改"
        }
    }
}

public struct TaskReminderTime: Codable, Equatable, Hashable, Sendable {
    public let hour: Int
    public let minute: Int

    public init(hour: Int, minute: Int) throws {
        guard (0...23).contains(hour), (0...59).contains(minute) else {
            throw TaskValidationError.invalidReminderTime
        }
        self.hour = hour
        self.minute = minute
    }

    public init?(wireValue: String) {
        guard wireValue.range(
            of: #"^(?:[01][0-9]|2[0-3]):[0-5][0-9]$"#,
            options: .regularExpression
        ) != nil else { return nil }
        let values = wireValue.split(separator: ":").compactMap { Int($0) }
        guard values.count == 2,
              let value = try? TaskReminderTime(hour: values[0], minute: values[1]) else {
            return nil
        }
        self = value
    }

    public var wireValue: String {
        String(format: "%02d:%02d", hour, minute)
    }
}

/// 已删除任务的本机恢复快照。任务本身已通过同步删除记录从其他设备移除。
public struct TrashedTask: Identifiable, Equatable, Sendable {
    public let task: TodoTask
    public let deletedAt: Date

    public var id: UUID { task.id }

    public init(task: TodoTask, deletedAt: Date) {
        self.task = task
        self.deletedAt = deletedAt
    }
}

/// 一条任务。任务日期为空表示“未安排”；有任务日期时可额外设置结束日期，
/// 结束日期为空表示没有截止（无限）。重复任务每一期的 start 是该期日期，end 是固定的系列截止。
public struct TodoTask: Identifiable, Codable, Equatable, Sendable {
    public let id: UUID
    public let seriesID: UUID
    public var title: String
    public var categoryID: String
    public var status: TaskStatus
    public var startDate: Date?
    public var endDate: Date?
    public var sortIndex: Int
    public let createdAt: Date
    public var updatedAt: Date
    public var reminderTime: TaskReminderTime?
    /// 显式提醒日期；为 nil 时按任务日期提醒。只有设置提醒时间时才允许存在。
    public var reminderDate: Date?
    public var completedAt: Date?
    public var recurrence: TaskRecurrence
    /// 重复周期天数：每天为 1，每周为 7。
    public var repeatEveryDays: Int
    /// Android 系统闹钟；macOS 只使用本地通知，但会原样同步该字段。
    public var alarmEnabled: Bool
    /// 共享 wire 协议版本；旧任务为 1，固定周期间隔任务为 2，规则重复任务为 3。
    public var scheduleVersion: Int
    /// v3 重复规则，例如 `D:3`、`W:2:135`、`M:1:L`；旧任务与一次性任务为 nil。
    public var repeatRule: String?
    /// v3 提醒方式；只有同时设置了提醒时间才允许存在。
    public var reminderMode: String?

    public init(
        id: UUID = UUID(),
        seriesID: UUID? = nil,
        title: String,
        categoryID: String,
        status: TaskStatus = .pending,
        startDate: Date? = nil,
        endDate: Date? = nil,
        sortIndex: Int = 0,
        createdAt: Date = Date(),
        updatedAt: Date? = nil,
        reminderTime: TaskReminderTime? = nil,
        reminderDate: Date? = nil,
        completedAt: Date? = nil,
        recurrence: TaskRecurrence = .once,
        repeatEveryDays: Int? = nil,
        alarmEnabled: Bool = false,
        scheduleVersion: Int? = nil,
        repeatRule: String? = nil,
        reminderMode: String? = nil
    ) throws {
        let normalizedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalizedTitle.isEmpty else { throw TaskValidationError.emptyTitle }
        guard normalizedTitle.unicodeScalars.count <= 120 else {
            throw TaskValidationError.titleTooLong
        }
        guard TaskCategory.isValidID(categoryID) else {
            throw TaskValidationError.invalidCategory
        }
        guard startDate != nil || endDate == nil else {
            throw TaskValidationError.invalidDates
        }
        let calendar = Self.protocolCalendar
        let normalizedStart = startDate.map { calendar.startOfDay(for: $0) }
        var normalizedEnd = endDate.map { calendar.startOfDay(for: $0) }
        let normalizedReminderDate = reminderDate.map { calendar.startOfDay(for: $0) }
        // 无开始日期的任务只能是旧语义 v1；v2 必须带开始日期。
        let resolvedScheduleVersion = scheduleVersion ?? (normalizedStart == nil ? 1 : 2)
        guard (1...3).contains(resolvedScheduleVersion) else {
            throw TaskValidationError.invalidRecurrence
        }
        if resolvedScheduleVersion >= 2, normalizedStart == nil {
            throw TaskValidationError.invalidDates
        }
        let resolvedRepeatDays = repeatEveryDays ?? recurrence.periodDays
        // 规则字符串按协议原样校验，不能修正首尾空白或大小写。
        let resolvedRule = repeatRule
        if resolvedScheduleVersion >= 3 {
            guard resolvedRepeatDays == 1 else {
                throw TaskValidationError.invalidRecurrence
            }
            guard !alarmEnabled else {
                throw TaskValidationError.invalidAlarm
            }
            if recurrence.isRepeating {
                guard recurrence == .daily,
                      let resolvedRule,
                      SchedulePattern(raw: resolvedRule) != nil else {
                    throw TaskValidationError.invalidRepeatRule
                }
            } else {
                guard resolvedRule == nil else {
                    throw TaskValidationError.invalidRepeatRule
                }
            }
        } else {
            guard resolvedRepeatDays == recurrence.periodDays else {
                throw TaskValidationError.invalidRecurrence
            }
            guard resolvedRule == nil, reminderMode == nil else {
                throw TaskValidationError.invalidRepeatRule
            }
        }
        if let reminderMode {
            let allowedModes = ["silent", "sound", "vibrate", "both"]
            guard resolvedScheduleVersion >= 3,
                  reminderTime != nil,
                  allowedModes.contains(reminderMode) else {
                throw TaskValidationError.invalidReminderMode
            }
        }
        // 旧协议中 daily 的 end 与 start 相同或为空都表示没有系列截止。
        if resolvedScheduleVersion == 1,
           recurrence.isRepeating,
           let start = normalizedStart,
           let end = normalizedEnd,
           calendar.isDate(start, inSameDayAs: end) {
            normalizedEnd = nil
        }
        if let start = normalizedStart, let end = normalizedEnd, start > end {
            throw TaskValidationError.invalidDates
        }
        if normalizedReminderDate != nil, reminderTime == nil {
            throw TaskValidationError.invalidReminderDate
        }
        if reminderTime != nil, normalizedStart == nil, normalizedReminderDate == nil {
            throw TaskValidationError.invalidReminderTime
        }
        if recurrence.isRepeating, normalizedStart == nil {
            throw TaskValidationError.invalidRecurrence
        }
        if alarmEnabled, reminderTime == nil {
            throw TaskValidationError.invalidAlarm
        }
        if status == .pending {
            guard completedAt == nil else { throw TaskValidationError.invalidState }
        } else {
            guard completedAt != nil else { throw TaskValidationError.invalidState }
        }

        self.id = id
        self.seriesID = seriesID ?? id
        self.title = normalizedTitle
        self.categoryID = categoryID
        self.status = status
        self.startDate = normalizedStart
        self.endDate = normalizedEnd
        self.sortIndex = sortIndex
        self.createdAt = createdAt
        self.updatedAt = updatedAt ?? createdAt
        self.reminderTime = normalizedStart == nil && normalizedReminderDate == nil
            ? nil
            : reminderTime
        self.reminderDate = self.reminderTime == nil ? nil : normalizedReminderDate
        self.completedAt = completedAt
        self.recurrence = recurrence
        self.repeatEveryDays = resolvedRepeatDays
        self.alarmEnabled = alarmEnabled
        self.scheduleVersion = resolvedScheduleVersion
        self.repeatRule = resolvedScheduleVersion >= 3 ? resolvedRule : nil
        self.reminderMode = self.reminderTime == nil ? nil : reminderMode
    }

    /// v3 规则重复任务：当天有效，进度由规则而不是固定天数推进。
    public var usesSchedulePattern: Bool {
        scheduleVersion >= 3 && recurrence.isRepeating
    }

    /// 旧编辑器不提供 v3 规则与提醒方式入口；冲突参数必须报错，不能静默降级或改周期。
    func validateLegacyEdit(
        startDate: Date?,
        recurrence: TaskRecurrence,
        alarmEnabled: Bool
    ) throws {
        guard scheduleVersion >= 3 else { return }
        guard startDate != nil, !alarmEnabled else {
            throw TaskValidationError.invalidPatternEdit
        }
        if repeatRule != nil {
            guard recurrence == .daily else {
                throw TaskValidationError.invalidPatternEdit
            }
        } else {
            guard recurrence == .once else {
                throw TaskValidationError.invalidPatternEdit
            }
        }
    }

    /// 编辑时保留旧 v1 重复任务的兼容语义：截止日等于原开始日表示“无系列截止”。
    /// 一次性任务的同日截止仍是旧单日任务，v2 的同日截止是显式单日截止，都不放宽。
    public func normalizedEditEndDate(_ endDate: Date?) -> Date? {
        guard scheduleVersion < 2,
              recurrence.isRepeating,
              let start = startDate,
              let end = endDate,
              Self.protocolCalendar.isDate(start, inSameDayAs: end)
        else {
            return endDate
        }
        return nil
    }

    public static func displayOrder(_ lhs: TodoTask, _ rhs: TodoTask) -> Bool {
        if lhs.status != rhs.status {
            return lhs.status == .pending
        }
        if lhs.sortIndex != rhs.sortIndex {
            return lhs.sortIndex < rhs.sortIndex
        }
        return lhs.createdAt < rhs.createdAt
    }

    public static var protocolCalendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.locale = Locale(identifier: "zh_CN")
        calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
        calendar.firstWeekday = 2
        calendar.minimumDaysInFirstWeek = 4
        return calendar
    }
}
