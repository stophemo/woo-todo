import Foundation
import Testing
@testable import WooTodoCore

@Suite("DashboardStore 本地管理")
@MainActor
struct DashboardStoreTests {
    @Test("创建和编辑任务使用类型与起止日期")
    func createAndEditTask() throws {
        let repository = DashboardMemoryRepository()
        let now = date("2026-07-15T12:00:00+08:00")
        let store = DashboardStore(repository: repository, now: { now })
        store.reload()

        store.add(
            title: "完成周目标",
            categoryID: "main",
            startDate: date("2026-07-13"),
            endDate: date("2026-07-19")
        )
        let created = try #require(repository.tasks.first)
        #expect(created.title == "完成周目标")
        #expect(created.categoryID == "main")
        #expect(created.startDate == date("2026-07-13"))
        #expect(created.endDate == date("2026-07-19"))
        #expect(created.status == .pending)

        store.edit(
            id: created.id,
            title: "有空再完成",
            categoryID: "extra",
            startDate: nil,
            endDate: nil,
            reminderTime: nil
        )
        let edited = try #require(repository.tasks.first)
        #expect(edited.title == "有空再完成")
        #expect(edited.categoryID == "extra")
        #expect(edited.startDate == nil)
        #expect(edited.endDate == nil)
        // 旧的无日期任务保持 v1，不能在编辑时被悄悄升级。
        #expect(edited.scheduleVersion == 1)
    }

    @Test("旧每日任务改标题不会把同日结束升级为单日截止")
    func editingLegacyDailyTitleKeepsNoDeadline() throws {
        let now = date("2026-07-17T10:00:00+08:00")
        var legacy = try TodoTask(
            title: "旧每日",
            categoryID: "main",
            startDate: date("2026-07-17"),
            endDate: date("2026-07-17"),
            createdAt: now,
            recurrence: .daily,
            scheduleVersion: 1
        )
        // 模拟备份恢复等绕过构造器归一化的旧 v1 原始记录。
        legacy.endDate = legacy.startDate
        let repository = DashboardMemoryRepository(tasks: [legacy])
        let store = DashboardStore(repository: repository, now: { now })
        store.reload()

        store.edit(
            id: legacy.id,
            title: "改过标题的旧每日",
            categoryID: "main",
            startDate: legacy.startDate,
            endDate: legacy.endDate,
            reminderTime: nil,
            recurrence: .daily
        )

        let edited = try #require(repository.tasks.first)
        #expect(edited.title == "改过标题的旧每日")
        #expect(edited.endDate == nil)
        #expect(edited.scheduleVersion == 2)
    }

    @Test("旧编辑器不能静默把 v3 规则降级或改周期")
    func editingPatternTaskRejectsDowngrade() throws {
        let now = date("2026-01-31T10:00:00+08:00")
        let task = try TodoTask(
            title: "月末任务",
            categoryID: "main",
            startDate: date("2026-01-31"),
            endDate: nil,
            reminderTime: try TaskReminderTime(hour: 9, minute: 0),
            reminderDate: date("2026-01-29"),
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "M:1:31",
            reminderMode: "both"
        )
        let repository = DashboardMemoryRepository(tasks: [task])
        let store = DashboardStore(repository: repository, now: { now })
        store.reload()

        store.edit(
            id: task.id,
            title: "改成一次性",
            categoryID: "main",
            startDate: task.startDate,
            endDate: task.endDate,
            reminderTime: task.reminderTime,
            reminderDate: task.reminderDate,
            recurrence: .once
        )

        #expect(store.errorMessage == TaskValidationError.invalidPatternEdit.localizedDescription)
        let unchanged = try #require(repository.tasks.first)
        #expect(unchanged.title == "月末任务")
        #expect(unchanged.recurrence == .daily)
        #expect(unchanged.repeatRule == "M:1:31")
        #expect(unchanged.reminderMode == "both")
        #expect(unchanged.scheduleVersion == 3)
    }

    @Test("列表分组包含逾期、今天、未安排和今天完成")
    func sectionsGroupTasks() throws {
        let now = date("2026-07-15T12:00:00+08:00")
        let overdue = try TodoTask(
            title: "逾期",
            categoryID: "main",
            startDate: date("2026-07-10"),
            endDate: date("2026-07-12")
        )
        let today = try TodoTask(
            title: "今天",
            categoryID: "main",
            startDate: date("2026-07-15"),
            endDate: date("2026-07-15")
        )
        let unscheduled = try TodoTask(title: "未安排", categoryID: "inbox")
        var completedToday = try TodoTask(
            title: "今天完成",
            categoryID: "side",
            startDate: date("2026-07-14"),
            endDate: date("2026-07-14")
        )
        completedToday.status = .completed
        completedToday.completedAt = now
        var completedYesterday = try TodoTask(
            title: "昨天完成",
            categoryID: "side",
            startDate: date("2026-07-14"),
            endDate: date("2026-07-14")
        )
        completedYesterday.status = .completed
        completedYesterday.completedAt = date("2026-07-14T10:00:00+08:00")
        let repository = DashboardMemoryRepository(tasks: [
            overdue, today, unscheduled, completedToday, completedYesterday,
        ])
        let store = DashboardStore(repository: repository, now: { now })

        store.reload()

        #expect(store.sections.map(\.kind) == [.overdue, .today, .unscheduled, .settledToday])
        #expect(store.sections[0].tasks.map(\.id) == [overdue.id])
        #expect(store.sections[1].tasks.map(\.id) == [today.id])
        #expect(store.sections[2].tasks.map(\.id) == [unscheduled.id])
        #expect(store.sections[3].tasks.map(\.id) == [completedToday.id])
    }

    @Test("统计只在需要时计算")
    func statisticsLoadLazily() throws {
        let now = date("2026-07-18T10:00:00+08:00")
        let task = try TodoTask(title: "待办", categoryID: "main", createdAt: now)
        let repository = DashboardMemoryRepository(tasks: [task])
        let store = DashboardStore(repository: repository, now: { now })

        store.reload()
        #expect(store.statistics == .empty)
        store.reloadStatisticsIfNeeded()
        #expect(store.statistics.pendingCount == 1)
    }

    @Test("移除最近删除副本不会广播任务变更")
    func removingTrashDoesNotBroadcastTasksChanged() throws {
        let task = try TodoTask(title: "副本", categoryID: "main")
        let repository = DashboardMemoryRepository(tasks: [task])
        let store = DashboardStore(repository: repository)
        store.reload()
        store.delete(id: task.id)
        store.reloadTrash()

        var changes = 0
        store.onTasksChanged = { changes += 1 }
        store.removeTrash(ids: [task.id])
        #expect(store.trashedTasks.isEmpty)
        #expect(changes == 0)
    }

    @Test("删除待办会进入最近删除并可恢复为新任务")
    func deleteAndRestoreTrash() throws {
        let now = date("2026-07-18T10:00:00+08:00")
        let task = try TodoTask(title: "误删", categoryID: "main", createdAt: now)
        let repository = DashboardMemoryRepository(tasks: [task])
        let store = DashboardStore(repository: repository, now: { now })
        store.reload()

        store.delete(id: task.id)
        #expect(store.allTasks.isEmpty)
        #expect(store.trashedCount == 1)
        store.reloadTrash()
        #expect(store.trashedTasks.map(\.task.id) == [task.id])
        #expect(store.trashedCount == 1)

        store.restoreTrash(id: task.id)
        let restored = try #require(store.allTasks.first)
        #expect(restored.id != task.id)
        #expect(restored.title == task.title)
        #expect(store.trashedTasks.isEmpty)
        #expect(store.trashedCount == 0)
    }

    @Test("可以多选清除历史且保留待办")
    func clearSelectedHistory() throws {
        let now = date("2026-07-18T10:00:00+08:00")
        var completed = try TodoTask(title: "已完成", categoryID: "main", createdAt: now)
        completed.status = .completed
        completed.completedAt = now
        let pending = try TodoTask(title: "待办", categoryID: "side", createdAt: now)
        let repository = DashboardMemoryRepository(tasks: [completed, pending])
        let store = DashboardStore(repository: repository, now: { now })
        store.reload()

        store.clearHistory(ids: [completed.id, pending.id])
        store.clearHistory(ids: [completed.id])

        #expect(repository.tasks.map(\.id) == [pending.id])
        #expect(store.history.isEmpty)
    }

    private func date(_ value: String) -> Date {
        if value.count == 10 {
            return TodoTask.protocolCalendar.date(from: DateComponents(
                year: Int(value.prefix(4)),
                month: Int(value.dropFirst(5).prefix(2)),
                day: Int(value.suffix(2))
            ))!
        }
        return ISO8601DateFormatter().date(from: value)!
    }
}

private final class DashboardMemoryRepository: TaskRepository {
    var tasks: [TodoTask]
    var trash: [TrashedTask] = []
    var categories: [TaskCategory] = TaskCategory.normalizeList(
        TaskCategory.defaults + [
            try! TaskCategory(id: "main", name: "主线", order: 1),
            try! TaskCategory(id: "side", name: "支线", order: 2),
            try! TaskCategory(id: "extra", name: "外传", order: 3),
        ]
    )

    init(tasks: [TodoTask] = []) {
        self.tasks = tasks
    }

    func fetchAll() throws -> [TodoTask] { tasks }

    func save(_ updated: [TodoTask]) throws {
        for task in updated {
            if let index = tasks.firstIndex(where: { $0.id == task.id }) {
                tasks[index] = task
            } else {
                tasks.append(task)
            }
        }
    }

    func reopenCompleted(id: UUID, at date: Date) throws -> Bool {
        guard let index = tasks.firstIndex(where: { $0.id == id }),
              tasks[index].status == .completed else { return false }
        tasks[index].status = .pending
        tasks[index].completedAt = nil
        tasks[index].updatedAt = date
        return true
    }

    func delete(id: UUID) throws {
        guard let task = tasks.first(where: { $0.id == id }) else { return }
        tasks.removeAll { $0.id == id }
        trash.append(TrashedTask(task: task, deletedAt: Date()))
    }

    func fetchTrash() throws -> [TrashedTask] { trash }

    func trashCount() throws -> Int { trash.count }

    @discardableResult
    func restoreTrash(id: UUID, at date: Date) throws -> UUID? {
        guard let index = trash.firstIndex(where: { $0.task.id == id }) else { return nil }
        let snapshot = trash.remove(at: index)
        let restored = try TodoTask(
            id: UUID(),
            seriesID: snapshot.task.seriesID,
            title: snapshot.task.title,
            categoryID: snapshot.task.categoryID,
            startDate: snapshot.task.startDate,
            endDate: snapshot.task.endDate,
            sortIndex: snapshot.task.sortIndex,
            createdAt: snapshot.task.createdAt,
            updatedAt: date,
            reminderTime: snapshot.task.reminderTime
        )
        tasks.append(restored)
        return restored.id
    }

    @discardableResult
    func removeTrash(ids: Set<UUID>?) throws -> Int {
        let before = trash.count
        trash.removeAll { ids == nil || ids?.contains($0.task.id) == true }
        return before - trash.count
    }

    func clearHistory(ids: Set<UUID>?) throws -> Int {
        let before = tasks.count
        tasks.removeAll { task in
            task.status != .pending && (ids == nil || ids?.contains(task.id) == true)
        }
        return before - tasks.count
    }

    func fetchCategories() throws -> [TaskCategory] { categories }

    func saveCategories(_ categories: [TaskCategory]) throws {
        self.categories = categories
    }

    @discardableResult
    func reassignPendingCategory(
        from: String,
        to: String,
        at date: Date
    ) throws -> Int {
        var count = 0
        for index in tasks.indices where tasks[index].status == .pending &&
            tasks[index].categoryID == from {
            tasks[index].categoryID = to
            tasks[index].updatedAt = date
            count += 1
        }
        return count
    }
}
