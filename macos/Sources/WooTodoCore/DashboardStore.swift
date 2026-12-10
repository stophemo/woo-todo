import Combine
import Foundation

@MainActor
public final class DashboardStore: ObservableObject {
    @Published public private(set) var allTasks: [TodoTask] = []
    @Published public private(set) var categories: [TaskCategory] = TaskCategory.defaults
    @Published public private(set) var archivedCategoryNames: [String: String] = [:]
    @Published public private(set) var statistics: StatisticsSnapshot = .empty
    @Published public private(set) var trashedTasks: [TrashedTask] = []
    @Published public private(set) var trashedCount = 0
    @Published public private(set) var referenceDate = Date()
    @Published public private(set) var errorMessage: String?

    private var hasLoadedTrash = false
    private var statisticsDirty = true

    public var onTasksChanged: (() -> Void)?

    private let repository: TaskRepository
    private let statisticsEngine: StatisticsEngine
    private let now: () -> Date
    private let categoryLimitProvider: () -> Int

    public init(
        repository: TaskRepository,
        statisticsEngine: StatisticsEngine = StatisticsEngine(),
        now: @escaping () -> Date = Date.init,
        categoryLimitProvider: @escaping () -> Int = { TaskCategory.defaultMaximumCount }
    ) {
        self.repository = repository
        self.statisticsEngine = statisticsEngine
        self.now = now
        self.categoryLimitProvider = categoryLimitProvider
    }

    /// 当前允许新建的标签数量；调低后不会删除已有标签。
    public var categoryLimit: Int {
        TaskCategory.clampMaximumCount(categoryLimitProvider())
    }

    public var sections: [TaskListSection] {
        TaskListPresenter.sections(
            tasks: allTasks,
            categories: categories,
            on: referenceDate
        )
    }

    public var recentHistory: [TodoTask] { statistics.recentHistory }

    public var history: [TodoTask] {
        allTasks
            .filter { $0.status == .completed || $0.status == .pass }
            .sorted { lhs, rhs in
                let lhsDate = lhs.completedAt ?? lhs.updatedAt
                let rhsDate = rhs.completedAt ?? rhs.updatedAt
                if lhsDate != rhsDate { return lhsDate > rhsDate }
                if lhs.updatedAt != rhs.updatedAt { return lhs.updatedAt > rhs.updatedAt }
                return lhs.id.uuidString < rhs.id.uuidString
            }
    }

    public func categoryName(for id: String) -> String {
        TaskCategory.resolveName(
            id: id,
            categories: categories,
            archivedNames: archivedCategoryNames
        )
    }

    public func reload() {
        do {
            errorMessage = nil
            let hasLoadedStatistics = !statisticsDirty
            let date = now()
            let loaded = try repository.fetchAll()
            allTasks = loaded
            categories = TaskCategory.normalizeList(try repository.fetchCategories())
            archivedCategoryNames = Dictionary(
                uniqueKeysWithValues: try repository.fetchArchivedCategories().map {
                    ($0.category.id, $0.category.name)
                }
            )
            referenceDate = date
            trashedCount = (try? repository.trashCount()) ?? trashedCount
            // 统计只在用户打开过统计页后才计算；第一次打开前不产生趋势与分布开销。
            statisticsDirty = true
            if hasLoadedStatistics {
                reloadStatisticsIfNeeded()
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    /// 结算每天/每周重复任务：过期未完成的上一条记为已放弃，并生成当前期。
    /// 打开可见列表前调用；确定性 occurrence id 保证重复调用幂等。
    @discardableResult
    public func settleRecurringTasks() -> Bool {
        var didChange = false
        do {
            errorMessage = nil
            let date = now()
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
        } catch {
            errorMessage = error.localizedDescription
            return false
        }
        if didChange {
            onTasksChanged?()
        }
        return didChange
    }

    public func reloadStatisticsIfNeeded() {
        guard statisticsDirty else { return }
        statistics = statisticsEngine.calculate(tasks: allTasks, at: referenceDate)
        statisticsDirty = false
    }

    public func reloadTrash() {
        do {
            errorMessage = nil
            hasLoadedTrash = true
            trashedTasks = try repository.fetchTrash()
            trashedCount = trashedTasks.count
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    public func restoreTrash(id: UUID) {
        do {
            errorMessage = nil
            let restoredID = try repository.restoreTrash(id: id, at: now())
            reload()
            if restoredID != nil {
                onTasksChanged?()
            }
            if hasLoadedTrash {
                trashedTasks = try repository.fetchTrash()
                trashedCount = trashedTasks.count
            } else {
                trashedCount = (try? repository.trashCount()) ?? trashedCount
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    public func removeTrash(ids: Set<UUID>? = nil) {
        do {
            errorMessage = nil
            _ = try repository.removeTrash(ids: ids)
            if hasLoadedTrash {
                trashedTasks = try repository.fetchTrash()
                trashedCount = trashedTasks.count
            } else {
                trashedCount = (try? repository.trashCount()) ?? trashedCount
            }
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    public func add(
        title: String,
        categoryID: String = TaskCategory.inboxID,
        startDate: Date? = nil,
        endDate: Date? = nil,
        reminderTime: TaskReminderTime? = nil,
        reminderDate: Date? = nil,
        recurrence: TaskRecurrence = .once,
        alarmEnabled: Bool = false
    ) {
        mutate {
            let date = now()
            let task = try TodoTask(
                title: title,
                categoryID: resolvedCategory(categoryID),
                startDate: startDate ?? Calendar.current.startOfDay(for: date),
                endDate: endDate,
                sortIndex: nextSortIndex(),
                createdAt: date,
                reminderTime: reminderTime,
                reminderDate: reminderDate,
                recurrence: recurrence,
                alarmEnabled: alarmEnabled
            )
            try repository.save(task)
        }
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
        guard allTasks.first(where: { $0.id == id })?.status == .pending else { return }
        mutate {
            guard let existing = allTasks.first(where: { $0.id == id }) else { return }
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
        }
    }

    public func toggleCompletion(id: UUID) {
        guard let current = allTasks.first(where: { $0.id == id }),
              current.status != .pass else { return }
        mutate {
            let date = now()
            switch current.status {
            case .pending:
                var task = current
                task.status = .completed
                task.completedAt = date
                task.updatedAt = date
                try repository.save(task)
            case .completed:
                _ = try repository.reopenCompleted(id: id, at: date)
            case .pass:
                break
            }
        }
    }

    public func delete(id: UUID) {
        guard allTasks.first(where: { $0.id == id })?.status == .pending else { return }
        mutate { try repository.delete(id: id) }
    }

    public func updateCategories(_ categories: [TaskCategory]) {
        let normalized = TaskCategory.normalizeList(categories)
        mutate {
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
        }
    }

    /// 删除所有没有任务使用的自定义标签，返回删除数量。回收站任务也算使用。
    @discardableResult
    public func removeEmptyCategories() -> Int {
        guard let trash = try? repository.fetchTrash() else { return 0 }
        let used = Set((allTasks + trash.map(\.task)).map(\.categoryID))
        let removable = categories.filter {
            $0.id != TaskCategory.inboxID && !used.contains($0.id)
        }
        guard !removable.isEmpty else { return 0 }
        let removableIDs = Set(removable.map(\.id))
        updateCategories(categories.filter { !removableIDs.contains($0.id) })
        return removable.count
    }

    public func clearHistory(ids: Set<UUID>? = nil) {
        let available = Set(history.map(\.id))
        let targets = ids.map { $0.intersection(available) } ?? available
        guard !targets.isEmpty else { return }
        mutate { _ = try repository.clearHistory(ids: targets) }
    }

    public func pass(id: UUID) {
        guard var task = allTasks.first(where: { $0.id == id }),
              task.status == .pending else { return }
        mutate {
            let date = now()
            task.status = .pass
            task.completedAt = date
            task.updatedAt = date
            try repository.save(task)
        }
    }

    private func mutate(_ action: () throws -> Void) {
        do {
            errorMessage = nil
            try action()
            reload()
            onTasksChanged?()
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    private func resolvedCategory(_ categoryID: String) -> String {
        categories.contains(where: { $0.id == categoryID })
            ? categoryID
            : TaskCategory.inboxID
    }

    private func nextSortIndex() -> Int {
        (allTasks.map(\.sortIndex).max() ?? -1) + 1
    }
}
