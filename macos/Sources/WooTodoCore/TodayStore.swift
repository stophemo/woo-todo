import Combine
import Foundation

@MainActor
public final class TodayStore: ObservableObject {
    @Published public private(set) var tasks: [TodoTask] = []
    @Published public private(set) var upcomingTasks: [TodoTask] = []
    @Published public private(set) var referenceDate = Date()
    @Published public private(set) var categories: [TaskCategory] = TaskCategory.defaults
    @Published public private(set) var errorMessage: String?

    public var onTasksChanged: (() -> Void)?

    private let repository: TaskRepository
    private let now: () -> Date
    private let categoryLimitProvider: () -> Int

    public init(
        repository: TaskRepository,
        now: @escaping () -> Date = Date.init,
        categoryLimitProvider: @escaping () -> Int = { TaskCategory.defaultMaximumCount }
    ) {
        self.repository = repository
        self.now = now
        self.categoryLimitProvider = categoryLimitProvider
    }

    /// 当前允许新建的标签数量；调低后不会删除已有标签。
    public var categoryLimit: Int {
        TaskCategory.clampMaximumCount(categoryLimitProvider())
    }

    public func reload() {
        perform {
            let date = now()
            categories = TaskCategory.normalizeList(try repository.fetchCategories())
            referenceDate = date
            let allTasks = try repository.fetchAll()
            tasks = allTasks
                .filter {
                    TaskDateState.isRelevant($0, on: date) ||
                        TaskDateState.isSettled($0, on: date)
                }
                .sorted(by: dashboardOrder)
            let today = TodoTask.protocolCalendar.startOfDay(for: date)
            upcomingTasks = allTasks
                .filter { task in
                    task.status == .pending
                        && task.startDate.map {
                            TodoTask.protocolCalendar.startOfDay(for: $0) > today
                        } == true
                }
                .sorted {
                    let left = $0.startDate ?? .distantFuture
                    let right = $1.startDate ?? .distantFuture
                    if left != right { return left < right }
                    return TodoTask.displayOrder($0, $1)
                }
        }
    }

    /// 返回任务是否已写入本地仓储；写入后的列表刷新失败不会反转已完成的写入。
    @discardableResult
    public func add(
        title: String,
        categoryID: String = TaskCategory.inboxID,
        startDate: Date? = nil,
        endDate: Date? = nil,
        reminderTime: TaskReminderTime? = nil,
        reminderDate: Date? = nil,
        recurrence: TaskRecurrence = .once,
        alarmEnabled: Bool = false
    ) -> Bool {
        addTask(
            title: title,
            categoryID: categoryID,
            startDate: startDate,
            endDate: endDate,
            reminderTime: reminderTime,
            reminderDate: reminderDate,
            recurrence: recurrence,
            alarmEnabled: alarmEnabled
        ) != nil
    }

    /// 与 add 相同，但把写入的任务返回给调用方，便于本机 MCP 服务回传任务标识。
    @discardableResult
    public func addTask(
        title: String,
        categoryID: String = TaskCategory.inboxID,
        startDate: Date? = nil,
        endDate: Date? = nil,
        reminderTime: TaskReminderTime? = nil,
        reminderDate: Date? = nil,
        recurrence: TaskRecurrence = .once,
        alarmEnabled: Bool = false
    ) -> TodoTask? {
        var created: TodoTask?
        let didAdd = perform {
            let date = now()
            // 新建任务必须带开始日期；未显式指定时默认今天，旧的无日期任务仍可读取。
            let task = try TodoTask(
                title: title,
                categoryID: resolvedCategory(categoryID),
                startDate: startDate ?? TodoTask.protocolCalendar.startOfDay(for: date),
                endDate: endDate,
                sortIndex: nextSortIndex(),
                createdAt: date,
                reminderTime: reminderTime,
                reminderDate: reminderDate,
                recurrence: recurrence,
                alarmEnabled: alarmEnabled
            )
            try repository.save(task)
            created = task
        }
        if didAdd {
            reload()
            onTasksChanged?()
        }
        return didAdd ? created : nil
    }

    public func edit(
        id: UUID,
        title: String,
        categoryID: String,
        startDate: Date?,
        endDate: Date?,
        reminderTime: TaskReminderTime?,
        reminderDate: Date? = nil,
        recurrence: TaskRecurrence = .once,
        alarmEnabled: Bool = false
    ) {
        guard task(id: id)?.status == .pending else { return }
        if perform({
            guard let existing = task(id: id) else { return }
            let effectiveReminderDate = reminderTime == nil
                ? nil
                : (reminderDate ?? existing.reminderDate)
            let normalizedEndDate = existing.normalizedEditEndDate(endDate)
            try existing.validateLegacyEdit(
                startDate: startDate,
                recurrence: recurrence,
                alarmEnabled: alarmEnabled
            )
            // 旧编辑器没有高级规则入口：v3 任务一律保留规则、提醒方式和版本，
            // 不支持的改动由 validateLegacyEdit 明确报错，不能静默降级或抹掉。
            let keepsPattern = existing.scheduleVersion >= 3
                && existing.repeatRule != nil
            let resolvedRecurrence: TaskRecurrence = keepsPattern
                ? .daily
                : (existing.scheduleVersion >= 3 ? .once : recurrence)
            let resolvedRule = existing.scheduleVersion >= 3 ? existing.repeatRule : nil
            let resolvedVersion: Int
            if startDate == nil {
                resolvedVersion = 1
            } else if existing.scheduleVersion >= 3 {
                resolvedVersion = 3
            } else {
                resolvedVersion = 2
            }
            let resolvedMode = resolvedVersion == 3 && reminderTime != nil
                ? existing.reminderMode
                : nil
            let replacement = try TodoTask(
                id: existing.id,
                seriesID: existing.seriesID,
                title: title,
                categoryID: resolvedCategory(categoryID),
                status: existing.status,
                startDate: startDate,
                endDate: normalizedEndDate,
                sortIndex: existing.sortIndex,
                createdAt: existing.createdAt,
                updatedAt: now(),
                reminderTime: reminderTime,
                reminderDate: effectiveReminderDate,
                completedAt: existing.completedAt,
                recurrence: resolvedRecurrence,
                repeatEveryDays: resolvedVersion == 3 ? 1 : nil,
                alarmEnabled: resolvedVersion == 3 ? false : alarmEnabled,
                scheduleVersion: resolvedVersion,
                repeatRule: resolvedRule,
                reminderMode: resolvedMode
            )
            try repository.save(replacement)
            reload()
        }) {
            onTasksChanged?()
        }
    }

    public func toggleCompletion(id: UUID) {
        guard let current = task(id: id),
              current.status != .pass else { return }
        var didChange = false
        if perform({
            let date = now()
            switch current.status {
            case .pending:
                var task = current
                task.status = .completed
                task.completedAt = date
                task.updatedAt = date
                try repository.save(task)
                didChange = true
            case .completed:
                didChange = try repository.reopenCompleted(id: id, at: date)
            case .pass:
                break
            }
            if didChange { reload() }
        }), didChange {
            onTasksChanged?()
        }
    }

    public func pass(id: UUID) {
        guard var task = self.task(id: id),
              task.status == .pending else { return }
        if perform({
            let date = now()
            task.status = .pass
            task.completedAt = date
            task.updatedAt = date
            try repository.save(task)
            reload()
        }) {
            onTasksChanged?()
        }
    }

    /// 按输入名称查找或创建标签，不改动已有待办的标签归属。
    @discardableResult
    public func addCategory(named name: String) -> TaskCategory? {
        var result: TaskCategory?
        var didCreate = false
        if perform({
            let normalized = try TaskCategory.normalizeName(name)
            if let existing = categories.first(where: {
                $0.name.compare(
                    normalized,
                    options: [.caseInsensitive, .diacriticInsensitive]
                ) == .orderedSame
            }) {
                result = existing
                return
            }
            guard categories.count < categoryLimit else {
                throw TaskValidationError.categoryLimitReached(limit: categoryLimit)
            }
            let category = try TaskCategory(
                id: TaskCategory.newID(existing: Set(categories.map(\.id))),
                name: normalized,
                order: categories.count
            )
            try repository.saveCategories(
                TaskCategory.normalizeList(categories + [category])
            )
            result = category
            didCreate = true
        }), didCreate {
            reload()
            onTasksChanged?()
        }
        return result
    }

    /// 仅供面板内编辑器管理标签；删除标签时待办归入未分类，历史保留原标签。
    @discardableResult
    public func updateCategories(_ categories: [TaskCategory]) -> [TaskCategory] {
        let normalized = TaskCategory.normalizeList(categories)
        if perform({
            let known = Set(self.categories.map(\.id))
            let addsNewCategory = normalized.contains { !known.contains($0.id) }
            // 调低上限后，改名、排序或删除仍然可用；只拦截继续新增。
            guard !addsNewCategory || normalized.count <= categoryLimit else {
                throw TaskValidationError.categoryLimitReached(limit: categoryLimit)
            }
            let date = now()
            let knownAfterSave = Set(normalized.map(\.id))
            for category in self.categories where !knownAfterSave.contains(category.id) {
                _ = try repository.reassignPendingCategory(
                    from: category.id,
                    to: TaskCategory.inboxID,
                    at: date
                )
            }
            try repository.saveCategories(normalized)
            reload()
        }) {
            onTasksChanged?()
        }
        return self.categories
    }

    /// 结算每天重复任务：过期未完成的上一条记为已放弃，并生成下一条。
    /// 多次调用、跨设备调用都依赖确定性 occurrence id 保持幂等。
    @discardableResult
    public func settleRecurringTasks() -> Bool {
        let date = now()
        var didChange = false
        let didSettle = perform {
            let allTasks = try repository.fetchAll()
            let deleted = try repository.deletedTaskIDs()
            let settlement = RecurringTaskSettler.settle(
                tasks: allTasks,
                today: date,
                now: date,
                deletedTaskIDs: deleted
            )
            if !settlement.isEmpty {
                try repository.save(
                    settlement.updatedTasks + settlement.createdTasks
                )
                didChange = true
            }
            reload()
        }
        if didSettle, didChange {
            onTasksChanged?()
        }
        return didChange
    }

    public func delete(id: UUID) {
        guard task(id: id)?.status == .pending else { return }
        if perform({
            try repository.delete(id: id)
            reload()
        }) {
            onTasksChanged?()
        }
    }

    /// 小组件的「接下来」分组来自 upcomingTasks，写入操作必须同时覆盖两份列表。
    private func task(id: UUID) -> TodoTask? {
        tasks.first(where: { $0.id == id })
            ?? upcomingTasks.first(where: { $0.id == id })
    }

    @discardableResult
    private func perform(_ action: () throws -> Void) -> Bool {
        do {
            errorMessage = nil
            try action()
            return true
        } catch {
            errorMessage = error.localizedDescription
            return false
        }
    }

    private func resolvedCategory(_ categoryID: String) -> String {
        categories.contains(where: { $0.id == categoryID })
            ? categoryID
            : TaskCategory.inboxID
    }

    private func nextSortIndex() -> Int {
        let persisted = (try? repository.fetchAll())?.map(\.sortIndex).max() ?? -1
        return max(persisted, tasks.map(\.sortIndex).max() ?? -1) + 1
    }

    private func dashboardOrder(_ lhs: TodoTask, _ rhs: TodoTask) -> Bool {
        let lhsDate = lhs.startDate ?? .distantFuture
        let rhsDate = rhs.startDate ?? .distantFuture
        if lhsDate != rhsDate { return lhsDate < rhsDate }
        let lhsEnd = lhs.endDate ?? .distantFuture
        let rhsEnd = rhs.endDate ?? .distantFuture
        if lhsEnd != rhsEnd { return lhsEnd < rhsEnd }
        let lhsOrder = categories.first(where: { $0.id == lhs.categoryID })?.order ?? Int.max
        let rhsOrder = categories.first(where: { $0.id == rhs.categoryID })?.order ?? Int.max
        if lhsOrder != rhsOrder { return lhsOrder < rhsOrder }
        return TodoTask.displayOrder(lhs, rhs)
    }
}
