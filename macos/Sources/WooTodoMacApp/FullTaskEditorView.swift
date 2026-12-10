import SwiftUI
import WooTodoCore

struct FullTaskInput {
    let title: String
    let categoryID: String
    /// 新建任务始终有日期；只有编辑旧的无日期任务时才可能为 nil。
    let startDate: Date?
    let endDate: Date?
    let reminderTime: TaskReminderTime?
    let reminderDate: Date?
    let recurrence: TaskRecurrence
    let alarmEnabled: Bool
}

enum FullTaskEditorMode {
    case create
    case edit(TodoTask)
}

struct FullTaskEditorView: View {
    @Environment(\.dismiss) private var dismiss
    @State private var title: String
    @State private var categoryName: String
    @State private var categoryError: String?
    @State private var startDate: Date
    @State private var hasStartDate: Bool
    @State private var endDateEnabled: Bool
    @State private var endDate: Date
    @State private var repeatEnabled: Bool
    @State private var repeatWeekly: Bool
    @State private var reminderEnabled: Bool
    @State private var reminderDate: Date
    @State private var reminderClock: Date
    @State private var alarmEnabled: Bool
    @State private var localCategories: [TaskCategory]
    @State private var showingCategories = false

    let mode: FullTaskEditorMode
    let persistCategories: (([TaskCategory]) -> [TaskCategory])?
    let categoryLimit: Int
    let save: (FullTaskInput) -> Void

    init(
        mode: FullTaskEditorMode,
        categories: [TaskCategory],
        persistCategories: (([TaskCategory]) -> [TaskCategory])? = nil,
        categoryLimit: Int = TaskCategory.defaultMaximumCount,
        save: @escaping (FullTaskInput) -> Void
    ) {
        self.mode = mode
        self.persistCategories = persistCategories
        self.categoryLimit = TaskCategory.clampMaximumCount(categoryLimit)
        self.save = save
        let resolvedCategories = categories.isEmpty ? TaskCategory.defaults : categories
        _localCategories = State(initialValue: resolvedCategories)
        let today = Calendar.current.startOfDay(for: Date())
        switch mode {
        case .create:
            _title = State(initialValue: "")
            _categoryName = State(initialValue: "")
            _startDate = State(initialValue: today)
            _hasStartDate = State(initialValue: true)
            _endDateEnabled = State(initialValue: false)
            _endDate = State(initialValue: today)
            _repeatEnabled = State(initialValue: false)
            _repeatWeekly = State(initialValue: false)
            _reminderEnabled = State(initialValue: false)
            _reminderDate = State(initialValue: today)
            _reminderClock = State(initialValue: Self.defaultReminderClock)
            _alarmEnabled = State(initialValue: false)
        case let .edit(task):
            _title = State(initialValue: task.title)
            _categoryName = State(initialValue: resolvedCategories.first(where: {
                $0.id == task.categoryID && $0.id != TaskCategory.inboxID
            })?.name ?? "")
            _startDate = State(initialValue: task.startDate ?? today)
            _hasStartDate = State(initialValue: task.startDate != nil)
            // 有结束日期就保留；nil 明确表示无限，不能自动补成单日。
            // 旧 v1 重复任务的 end == start 是历史“无截止”，编辑时不要当成单日截止。
            let editEndDate = task.normalizedEditEndDate(task.endDate)
            _endDateEnabled = State(initialValue: editEndDate != nil)
            _endDate = State(initialValue: editEndDate ?? task.startDate ?? today)
            _repeatEnabled = State(initialValue: task.recurrence.isRepeating)
            _repeatWeekly = State(initialValue: task.recurrence == .weekly)
            _reminderEnabled = State(initialValue: task.reminderTime != nil)
            _reminderDate = State(initialValue: task.reminderDate ?? task.startDate ?? today)
            _reminderClock = State(initialValue: Self.clock(for: task.reminderTime))
            _alarmEnabled = State(initialValue: task.alarmEnabled)
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Text(isEditing ? "编辑任务" : "新增任务")
                .font(.title2.weight(.semibold))

            TextField("一句话写下要做的事", text: $title)
                .textFieldStyle(.roundedBorder)
                .onSubmit(commit)

            VStack(alignment: .leading, spacing: 8) {
                Text("标签")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                TextField(
                    "可留空，输入新名称会自动创建",
                    text: $categoryName
                )
                .textFieldStyle(.roundedBorder)
                .onChange(of: categoryName) { _, _ in
                    categoryError = nil
                }
                if let categoryError {
                    Text(categoryError)
                        .font(.caption)
                        .foregroundStyle(.red)
                }
                if persistCategories != nil {
                    Button("管理标签") {
                        showingCategories = true
                    }
                    .font(.caption)
                }
            }

            VStack(alignment: .leading, spacing: 8) {
                if allowsUndatedEditing {
                    Toggle("设置任务日期", isOn: $hasStartDate)
                }
                if hasStartDate {
                    DatePicker("任务日期", selection: $startDate, displayedComponents: .date)
                        .disabled(isPatternTask)
                    if isPatternTask {
                        Text("高级重复规则按首期自动推进；这里不能修改任务日期，以免误推进。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Toggle("设置截止日期", isOn: $endDateEnabled)
                    if endDateEnabled {
                        DatePicker("截止日期", selection: $endDate, displayedComponents: .date)
                        Text("截止日包含当天；关闭开关表示没有截止，任务会一直有效。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        if startDate > endDate {
                            Text("任务日期不能晚于截止日期")
                                .font(.caption)
                                .foregroundStyle(.red)
                        }
                    }
                } else {
                    Text("这是旧版无日期任务，可保持未安排；设置日期后按新规则保存。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }

            if hasStartDate {
                VStack(alignment: .leading, spacing: 8) {
                    Toggle("重复", isOn: $repeatEnabled)
                        .disabled(isV3Task)
                    if isPatternTask {
                        Text("重复规则：\(patternRuleLabel)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        Text("高级规则请在支持 v3 的客户端编辑；这里保留原规则。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else if isV3Task {
                        Text("这是 v3 一次性任务；改成规则重复请使用支持 v3 的客户端。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else if repeatEnabled {
                        Picker("重复周期", selection: $repeatWeekly) {
                            Text("每天").tag(false)
                            Text("每周").tag(true)
                        }
                        .pickerStyle(.segmented)
                        if endDateEnabled {
                            Text("每一期从各自的日期开始，截止日始终按上面设置的系列截止日。")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        } else {
                            Text("没有截止日，会按周期一直生成。")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }

            VStack(alignment: .leading, spacing: 8) {
                Toggle("提醒", isOn: $reminderEnabled)
                if reminderEnabled {
                    DatePicker("提醒日期", selection: $reminderDate, displayedComponents: .date)
                    DatePicker("提醒时间", selection: $reminderClock, displayedComponents: .hourAndMinute)
                    Toggle("系统闹钟", isOn: $alarmEnabled)
                        .disabled(isV3Task)
                    if isV3Task {
                        Text("v3 任务只支持提醒方式，不支持系统闹钟；请在支持 v3 的客户端编辑。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else {
                        Text("系统闹钟仅作用于 Android；macOS 使用本地通知。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
            }

            HStack {
                Spacer()
                Button("取消") { dismiss() }
                    .keyboardShortcut(.cancelAction)
                Button("保存", action: commit)
                    .keyboardShortcut(.defaultAction)
                    .disabled(normalizedTitle.isEmpty || (
                        hasStartDate && endDateEnabled && startDate > endDate
                    ))
            }
        }
        .padding(22)
        .frame(width: 430)
        .sheet(isPresented: $showingCategories) {
            TaskCategorySettingsView(
                categories: localCategories,
                categoryLimit: categoryLimit
            ) { updated in
                let typedName = categoryName.trimmingCharacters(in: .whitespacesAndNewlines)
                let previous = localCategories.first(where: {
                    $0.name.compare(
                        typedName,
                        options: [.caseInsensitive, .diacriticInsensitive]
                    ) == .orderedSame
                })
                let result = persistCategories?(updated) ?? updated
                localCategories = result
                if let previous {
                    categoryName = result.first(where: { $0.id == previous.id })?.name ?? ""
                }
            }
        }
        .onChange(of: endDateEnabled) { _, enabled in
            if enabled && endDate < startDate {
                endDate = startDate
            }
        }
        .onChange(of: startDate) { _, value in
            if endDate < value { endDate = value }
        }
        .onChange(of: hasStartDate) { _, enabled in
            if !enabled {
                endDateEnabled = false
                repeatEnabled = false
            } else if endDate < startDate {
                endDate = startDate
            }
        }
        .onChange(of: reminderEnabled) { _, enabled in
            if !enabled { alarmEnabled = false }
        }
    }

    private var isPatternTask: Bool {
        guard case let .edit(task) = mode else { return false }
        return task.scheduleVersion >= 3 && task.repeatRule != nil
    }

    private var isV3Task: Bool {
        guard case let .edit(task) = mode else { return false }
        return task.scheduleVersion >= 3
    }

    private var patternRuleLabel: String {
        guard case let .edit(task) = mode,
              let raw = task.repeatRule else { return "" }
        return SchedulePattern(raw: raw)?.label ?? raw
    }

    private var isEditing: Bool {
        if case .edit = mode { return true }
        return false
    }

    /// 仅旧的无日期任务允许在编辑时继续保持未安排。
    private var allowsUndatedEditing: Bool {
        guard case let .edit(task) = mode else { return false }
        return task.startDate == nil
    }

    private var normalizedTitle: String {
        title.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func commit() {
        guard !normalizedTitle.isEmpty else { return }
        if hasStartDate && endDateEnabled && startDate > endDate { return }
        guard hasStartDate || (!endDateEnabled && !repeatEnabled) else { return }
        if isV3Task {
            guard hasStartDate, alarmEnabled == false else { return }
            if isPatternTask {
                guard repeatEnabled, !repeatWeekly else { return }
            } else {
                guard !repeatEnabled else { return }
            }
        }
        guard let categoryID = resolvedCategoryID() else { return }
        let reminder = resolvedReminder()
        save(FullTaskInput(
            title: normalizedTitle,
            categoryID: categoryID,
            startDate: hasStartDate ? Calendar.current.startOfDay(for: startDate) : nil,
            endDate: hasStartDate && endDateEnabled
                ? Calendar.current.startOfDay(for: endDate)
                : nil,
            reminderTime: reminder.time,
            reminderDate: reminder.date,
            recurrence: repeatEnabled ? (repeatWeekly ? .weekly : .daily) : .once,
            alarmEnabled: reminder.time != nil && alarmEnabled
        ))
        dismiss()
    }

    private func resolvedCategoryID() -> String? {
        do {
            switch try TaskCategory.resolveInput(
                categoryName,
                categories: localCategories,
                maximumCount: categoryLimit
            ) {
            case .none:
                return TaskCategory.inboxID
            case let .existing(category):
                return category.id
            case let .create(category):
                let updated = persistCategories?(localCategories + [category])
                    ?? TaskCategory.normalizeList(localCategories + [category])
                localCategories = updated
                guard updated.contains(where: { $0.id == category.id }) else {
                    categoryError = "无法创建标签"
                    return nil
                }
                return category.id
            }
        } catch {
            categoryError = error.localizedDescription
            return nil
        }
    }

    private func resolvedReminder() -> (time: TaskReminderTime?, date: Date?) {
        guard reminderEnabled else {
            return (nil, nil)
        }
        let components = Calendar.current.dateComponents(
            [.hour, .minute],
            from: reminderClock
        )
        guard let time = try? TaskReminderTime(
            hour: components.hour ?? 0,
            minute: components.minute ?? 0
        ) else {
            return (nil, nil)
        }
        return (time, Calendar.current.startOfDay(for: reminderDate))
    }

    private static var defaultReminderClock: Date {
        Calendar.current.date(bySettingHour: 9, minute: 0, second: 0, of: Date()) ?? Date()
    }

    private static func clock(for reminderTime: TaskReminderTime?) -> Date {
        guard let reminderTime else { return defaultReminderClock }
        return Calendar.current.date(
            bySettingHour: reminderTime.hour,
            minute: reminderTime.minute,
            second: 0,
            of: Date()
        ) ?? defaultReminderClock
    }
}
