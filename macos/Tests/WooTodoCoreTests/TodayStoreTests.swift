import Foundation
import Testing
@testable import WooTodoCore

@Suite("TodayStore 今日任务管理")
@MainActor
struct TodayStoreTests {
    @Test("快速新增默认创建今天的未分类任务")
    func quickAddCreatesTodayInboxTask() throws {
        let now = date("2026-07-17T22:30:00+08:00")
        let repository = TodayMemoryRepository()
        let store = TodayStore(repository: repository, now: { now })
        var changeCount = 0
        store.onTasksChanged = { changeCount += 1 }

        let didAdd = store.add(title: "  写明日计划\n")

        let task = try #require(repository.tasks.only)
        #expect(didAdd)
        #expect(task.title == "写明日计划")
        #expect(task.categoryID == TaskCategory.inboxID)
        #expect(task.startDate == date("2026-07-17"))
        #expect(task.endDate == nil)
        #expect(task.status == .pending)
        #expect(task.createdAt == now)
        #expect(changeCount == 1)
    }

    @Test("默认日期按时区协议取上海当天而非本机时区")
    func quickAddDefaultsToProtocolDayAcrossTimeZones() throws {
        // UTC 7 月 17 日 23:30 已是上海 7 月 18 日 07:30。
        let now = date("2026-07-17T23:30:00+00:00")
        let repository = TodayMemoryRepository()
        let store = TodayStore(repository: repository, now: { now })

        let didAdd = store.add(title: "跨时区默认日期")

        let task = try #require(repository.tasks.only)
        #expect(didAdd)
        #expect(task.startDate == date("2026-07-18"))
    }

    @Test("面板会结算每日重复任务并只回调一次")
    func settlesDailyRecurringTasks() throws {
        let now = date("2026-11-20T10:00:00+08:00")
        let yesterday = date("2026-11-19T00:00:00+08:00")
        let repository = TodayMemoryRepository(tasks: [
            try TodoTask(
                title: "检查库存",
                categoryID: TaskCategory.inboxID,
                startDate: yesterday,
                endDate: yesterday,
                createdAt: yesterday,
                recurrence: .daily,
                scheduleVersion: 1
            ),
        ])
        let store = TodayStore(repository: repository, now: { now })
        var changeCount = 0
        store.onTasksChanged = { changeCount += 1 }
        store.reload()

        #expect(store.settleRecurringTasks())
        #expect(repository.tasks.count == 2)
        #expect(repository.tasks.filter { $0.status == .pass }.count == 1)
        let pending = try #require(repository.tasks.first { $0.status == .pending })
        #expect(pending.startDate == TodoTask.protocolCalendar.startOfDay(for: now))
        #expect(pending.endDate == nil)
        #expect(changeCount == 1)
        #expect(!store.settleRecurringTasks())
        #expect(changeCount == 1)
    }

    @Test("未来的待办会进入小组件的接下来列表")
    func futureTasksAreExposedSeparately() throws {
        let now = date("2026-11-20T10:00:00+08:00")
        let future = date("2026-11-22T00:00:00+08:00")
        let repository = TodayMemoryRepository(tasks: [
            try TodoTask(
                title: "未来兼职",
                categoryID: TaskCategory.inboxID,
                startDate: future,
                endDate: future,
                createdAt: now
            ),
            try TodoTask(
                title: "今天无日期",
                categoryID: TaskCategory.inboxID,
                createdAt: now
            ),
        ])
        let store = TodayStore(repository: repository, now: { now })

        store.reload()

        #expect(store.tasks.map(\.title) == ["今天无日期"])
        #expect(store.upcomingTasks.map(\.title) == ["未来兼职"])
    }

    @Test("小组件接下来分组的任务可以勾选完成并撤销")
    func completesUpcomingTaskFromWidget() throws {
        let now = date("2026-11-20T10:00:00+08:00")
        let future = date("2026-11-22")
        let task = try TodoTask(
            title: "未来兼职",
            categoryID: TaskCategory.inboxID,
            startDate: future,
            endDate: future,
            createdAt: now
        )
        let repository = TodayMemoryRepository(tasks: [task])
        let store = TodayStore(repository: repository, now: { now })
        var changeCount = 0
        store.onTasksChanged = { changeCount += 1 }
        store.reload()
        #expect(store.upcomingTasks.map(\.id) == [task.id])

        store.toggleCompletion(id: task.id)

        #expect(repository.tasks.only?.status == .completed)
        #expect(repository.tasks.only?.completedAt == now)
        #expect(store.upcomingTasks.isEmpty)
        #expect(store.tasks.map(\.id) == [task.id])
        #expect(changeCount == 1)

        store.toggleCompletion(id: task.id)

        #expect(repository.tasks.only?.status == .pending)
        #expect(repository.tasks.only?.completedAt == nil)
        #expect(store.tasks.isEmpty)
        #expect(store.upcomingTasks.map(\.id) == [task.id])
        #expect(changeCount == 2)
    }

    @Test("小组件接下来分组的任务可以放弃、编辑和删除")
    func managesUpcomingTaskFromWidget() throws {
        let now = date("2026-11-20T10:00:00+08:00")
        let future = date("2026-11-22")
        let passed = try TodoTask(
            title: "放弃未来任务",
            categoryID: TaskCategory.inboxID,
            startDate: future,
            endDate: future,
            createdAt: now
        )
        let edited = try TodoTask(
            title: "改名未来任务",
            categoryID: TaskCategory.inboxID,
            startDate: future,
            endDate: future,
            createdAt: now
        )
        let deleted = try TodoTask(
            title: "删除未来任务",
            categoryID: TaskCategory.inboxID,
            startDate: future,
            endDate: future,
            createdAt: now
        )
        let repository = TodayMemoryRepository(tasks: [passed, edited, deleted])
        let store = TodayStore(repository: repository, now: { now })
        store.reload()
        #expect(store.upcomingTasks.count == 3)

        store.pass(id: passed.id)
        store.edit(
            id: edited.id,
            title: "已改名的未来任务",
            categoryID: "main",
            startDate: future,
            endDate: future,
            reminderTime: nil
        )
        store.delete(id: deleted.id)

        #expect(repository.tasks.first { $0.id == passed.id }?.status == .pass)
        #expect(repository.tasks.first { $0.id == edited.id }?.title == "已改名的未来任务")
        #expect(repository.tasks.first { $0.id == edited.id }?.categoryID == "main")
        #expect(repository.tasks.contains { $0.id == deleted.id } == false)
        #expect(Set(store.upcomingTasks.map(\.id)) == [edited.id])
    }

    @Test("面板内删除类型会把待办归入未分类")
    func updateCategoriesReassignsRemovedCategory() throws {
        let now = date("2026-07-17T22:30:00+08:00")
        let work = try TaskCategory(id: "work", name: "工作", order: 1)
        let repository = TodayMemoryRepository()
        repository.categories = TaskCategory.normalizeList(
            TaskCategory.defaults + [work]
        )
        repository.tasks = [
            try TodoTask(
                title: "工作待办",
                categoryID: work.id,
                createdAt: now
            ),
        ]
        let store = TodayStore(repository: repository, now: { now })
        var changeCount = 0
        store.onTasksChanged = { changeCount += 1 }
        store.reload()

        let updated = store.updateCategories(TaskCategory.defaults)

        #expect(updated.map(\.id) == [TaskCategory.inboxID])
        #expect(store.categories.map(\.id) == [TaskCategory.inboxID])
        #expect(repository.tasks.first?.categoryID == TaskCategory.inboxID)
        #expect(repository.categories.map(\.id) == [TaskCategory.inboxID])
        #expect(changeCount == 1)
    }

    @Test("今日任务按标签优先级排列")
    func tasksFollowCategoryPriority() throws {
        let now = date("2026-07-17T10:00:00+08:00")
        let life = try TaskCategory(id: "life", name: "生活", order: 0)
        let work = try TaskCategory(id: "work", name: "工作", order: 1)
        let inbox = try TaskCategory(
            id: TaskCategory.inboxID,
            name: "未分类",
            order: 2
        )
        let repository = TodayMemoryRepository(tasks: [
            try TodoTask(title: "低优先级", categoryID: work.id, createdAt: now),
            try TodoTask(title: "高优先级", categoryID: life.id, createdAt: now),
        ])
        repository.categories = [life, work, inbox]
        let store = TodayStore(repository: repository, now: { now })

        store.reload()

        #expect(store.categories.map(\.id) == ["life", "work", "inbox"])
        #expect(store.tasks.map(\.title) == ["高优先级", "低优先级"])
    }

    @Test("按名称添加标签会复用已有名称或创建新标签")
    func addCategoryByNameMatchesOrCreates() throws {
        let now = date("2026-07-17T22:30:00+08:00")
        let work = try TaskCategory(id: "work", name: "工作", order: 1)
        let repository = TodayMemoryRepository()
        repository.categories = TaskCategory.normalizeList(
            TaskCategory.defaults + [work]
        )
        let store = TodayStore(repository: repository, now: { now })
        store.reload()

        let existing = store.addCategory(named: " 工作 ")
        #expect(existing?.id == work.id)

        let created = try #require(store.addCategory(named: "学习"))
        #expect(created.name == "学习")
        #expect(store.categories.contains(where: { $0.id == created.id }))
        #expect(repository.categories.contains(where: { $0.id == created.id }))
    }

    @Test("按名称添加标签在达到上限时失败")
    func addCategoryByNameRejectsLimit() throws {
        let now = date("2026-07-17T22:30:00+08:00")
        let repository = TodayMemoryRepository()
        repository.categories = TaskCategory.normalizeList(
            (1...31).map { index in
                try! TaskCategory(id: "c\(index)", name: "标签\(index)", order: index)
            }
        )
        let store = TodayStore(repository: repository, now: { now })
        store.reload()

        #expect(store.addCategory(named: "新标签") == nil)
        #expect(
            store.errorMessage
                == TaskValidationError.categoryLimitReached(limit: 32).localizedDescription
        )
        #expect(repository.categories.count == 32)
    }

    @Test("标签上限可按配置调整且调低不删除已有标签")
    func addCategoryUsesConfigurableLimit() throws {
        let now = date("2026-07-17T22:30:00+08:00")
        let repository = TodayMemoryRepository()
        repository.categories = TaskCategory.normalizeList(
            (1...2).map { index in
                try! TaskCategory(id: "c\(index)", name: "标签\(index)", order: index)
            }
        )
        let store = TodayStore(
            repository: repository,
            now: { now },
            categoryLimitProvider: { 4 }
        )
        store.reload()

        #expect(store.categoryLimit == 4)
        #expect(store.addCategory(named: "新标签")?.name == "新标签")
        #expect(store.addCategory(named: "再一个") == nil)
        #expect(
            store.errorMessage
                == TaskValidationError.categoryLimitReached(limit: 4).localizedDescription
        )

        let lowered = TodayStore(
            repository: repository,
            now: { now },
            categoryLimitProvider: { 2 }
        )
        lowered.reload()
        #expect(lowered.categories.count == 4)
        #expect(lowered.updateCategories(lowered.categories).count == 4)
        #expect(lowered.addCategory(named: "仍然不行") == nil)
        let extra = try TaskCategory(id: "extra", name: "超限", order: 4)
        #expect(lowered.updateCategories(lowered.categories + [extra]).count == 4)
        #expect(repository.categories.contains(where: { $0.id == "extra" }) == false)
    }

    @Test("按名称添加标签不会改动既有待办的标签")
    func addCategoryByNameKeepsPendingAssignments() throws {
        let now = date("2026-07-17T22:30:00+08:00")
        let work = try TaskCategory(id: "work", name: "工作", order: 1)
        let repository = TodayMemoryRepository(tasks: [
            try TodoTask(title: "工作待办", categoryID: work.id, createdAt: now),
        ])
        repository.categories = TaskCategory.normalizeList(
            TaskCategory.defaults + [work]
        )
        let store = TodayStore(repository: repository, now: { now })
        store.reload()

        _ = try #require(store.addCategory(named: "学习"))

        #expect(repository.tasks.first?.categoryID == work.id)
        #expect(repository.categories.count == 3)
        #expect(repository.categories.contains(where: { $0.id == "inbox" }))
        #expect(repository.categories.contains(where: { $0.id == "work" }))
    }

    @Test("快速新增空白任务时不写入也不发送变更回调")
    func quickAddRejectsBlankTitle() throws {
        let now = date("2026-07-17T22:30:00+08:00")
        let repository = TodayMemoryRepository()
        let store = TodayStore(repository: repository, now: { now })
        var changeCount = 0
        store.onTasksChanged = { changeCount += 1 }

        let didAdd = store.add(title: " \n ")

        #expect(!didAdd)
        #expect(repository.tasks.isEmpty)
        #expect(store.errorMessage != nil)
        #expect(changeCount == 0)
    }

    @Test("面板只显示逾期、今天、无日期和今天结算任务")
    func reloadFiltersRelevantTasks() throws {
        let now = date("2026-07-18T10:00:00+08:00")
        let overdue = try TodoTask(
            title: "逾期",
            categoryID: "main",
            startDate: date("2026-07-16"),
            endDate: date("2026-07-17")
        )
        let active = try TodoTask(
            title: "进行中",
            categoryID: "main",
            startDate: date("2026-07-18"),
            endDate: date("2026-07-20")
        )
        let undated = try TodoTask(title: "无日期", categoryID: "inbox")
        let future = try TodoTask(
            title: "未来",
            categoryID: "main",
            startDate: date("2026-07-20"),
            endDate: date("2026-07-21")
        )
        var completedToday = try TodoTask(
            title: "今天完成",
            categoryID: "side",
            startDate: date("2026-07-18"),
            endDate: date("2026-07-18")
        )
        completedToday.status = .completed
        completedToday.completedAt = now
        var completedYesterday = try TodoTask(
            title: "昨天完成",
            categoryID: "side",
            startDate: date("2026-07-17"),
            endDate: date("2026-07-17")
        )
        completedYesterday.status = .completed
        completedYesterday.completedAt = date("2026-07-17T10:00:00+08:00")
        let repository = TodayMemoryRepository(tasks: [
            overdue, active, undated, future, completedToday, completedYesterday,
        ])
        let store = TodayStore(repository: repository, now: { now })

        store.reload()

        #expect(Set(store.tasks.map(\.id)) == [
            overdue.id, active.id, undated.id, completedToday.id,
        ])
    }

    @Test("完成和撤销完成会更新面板")
    func toggleCompletionUpdatesTasks() throws {
        let now = date("2026-07-17T10:00:00+08:00")
        let task = try TodoTask(title: "误点完成", categoryID: "main", createdAt: now)
        let repository = TodayMemoryRepository(tasks: [task])
        let store = TodayStore(repository: repository, now: { now })
        var changeCount = 0
        store.onTasksChanged = { changeCount += 1 }
        store.reload()

        store.toggleCompletion(id: task.id)
        #expect(repository.tasks.only?.status == .completed)
        #expect(repository.tasks.only?.completedAt == now)
        #expect(changeCount == 1)

        store.toggleCompletion(id: task.id)
        #expect(repository.tasks.only?.status == .pending)
        #expect(repository.tasks.only?.completedAt == nil)
        #expect(changeCount == 2)
    }

    @Test("编辑日期范围会移入或移出面板")
    func editDateRangeMovesTaskInAndOut() throws {
        let now = date("2026-07-17T10:00:00+08:00")
        let task = try TodoTask(title: "安排今天", categoryID: "main", createdAt: now)
        let repository = TodayMemoryRepository(tasks: [task])
        let store = TodayStore(repository: repository, now: { now })
        store.reload()
        #expect(store.tasks.map(\.id) == [task.id])

        store.edit(
            id: task.id,
            title: "安排今天",
            categoryID: "main",
            startDate: date("2026-07-17"),
            endDate: date("2026-07-17"),
            reminderTime: nil
        )
        #expect(store.tasks.map(\.id) == [task.id])

        store.edit(
            id: task.id,
            title: "安排未来",
            categoryID: "main",
            startDate: date("2026-07-20"),
            endDate: date("2026-07-20"),
            reminderTime: nil
        )
        #expect(store.tasks.isEmpty)
        #expect(repository.tasks.only?.startDate == date("2026-07-20"))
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
        let repository = TodayMemoryRepository(tasks: [legacy])
        let store = TodayStore(repository: repository, now: { now })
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

        let edited = try #require(repository.tasks.only)
        #expect(edited.title == "改过标题的旧每日")
        #expect(edited.endDate == nil)
        #expect(edited.scheduleVersion == 2)
    }


    @Test("旧编辑器改标题和状态不会抹掉 v3 规则或误推进")
    func editingPatternTaskKeepsRuleAndAnchor() throws {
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
        let repository = TodayMemoryRepository(tasks: [task])
        let store = TodayStore(repository: repository, now: { now })
        store.reload()

        store.edit(
            id: task.id,
            title: "改过标题的月末任务",
            categoryID: "main",
            startDate: task.startDate,
            endDate: task.endDate,
            reminderTime: task.reminderTime,
            reminderDate: task.reminderDate,
            recurrence: .daily
        )

        var edited = try #require(repository.tasks.only)
        #expect(edited.title == "改过标题的月末任务")
        #expect(edited.startDate == date("2026-01-31"))
        #expect(edited.repeatRule == "M:1:31")
        #expect(edited.reminderMode == "both")
        #expect(edited.scheduleVersion == 3)
        #expect(edited.repeatEveryDays == 1)
        #expect(edited.alarmEnabled == false)

        store.toggleCompletion(id: task.id)
        edited = try #require(repository.tasks.only)
        #expect(edited.status == .completed)
        #expect(edited.repeatRule == "M:1:31")
        #expect(edited.reminderMode == "both")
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
        let repository = TodayMemoryRepository(tasks: [task])
        let store = TodayStore(repository: repository, now: { now })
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
        let unchanged = try #require(repository.tasks.only)
        #expect(unchanged.title == "月末任务")
        #expect(unchanged.recurrence == .daily)
        #expect(unchanged.repeatRule == "M:1:31")
        #expect(unchanged.reminderMode == "both")
        #expect(unchanged.scheduleVersion == 3)
    }

    @Test("旧编辑器不能静默给 v3 一次性任务加规则或闹钟")
    func editingOnceV3RejectsPatternAndAlarm() throws {
        let now = date("2026-01-31T10:00:00+08:00")
        let task = try TodoTask(
            title: "v3 一次性",
            categoryID: "main",
            startDate: date("2026-01-31"),
            endDate: nil,
            reminderTime: try TaskReminderTime(hour: 9, minute: 0),
            recurrence: .once,
            scheduleVersion: 3,
            reminderMode: "sound"
        )
        let repository = TodayMemoryRepository(tasks: [task])
        let store = TodayStore(repository: repository, now: { now })
        store.reload()

        store.edit(
            id: task.id,
            title: "不该被改",
            categoryID: "main",
            startDate: task.startDate,
            endDate: task.endDate,
            reminderTime: task.reminderTime,
            reminderDate: task.reminderDate,
            recurrence: .daily,
            alarmEnabled: true
        )

        #expect(store.errorMessage == TaskValidationError.invalidPatternEdit.localizedDescription)
        let unchanged = try #require(repository.tasks.only)
        #expect(unchanged.title == "v3 一次性")
        #expect(unchanged.recurrence == .once)
        #expect(unchanged.scheduleVersion == 3)
        #expect(unchanged.reminderMode == "sound")
        #expect(unchanged.alarmEnabled == false)
    }

    @Test("新增排序值取现有最大值加一")
    func quickAddUsesPersistedMaxSortIndex() throws {
        let now = date("2026-07-17T22:30:00+08:00")
        let existing = try TodoTask(
            title: "已有任务",
            categoryID: "main",
            sortIndex: 4,
            createdAt: now
        )
        let repository = TodayMemoryRepository(tasks: [existing])
        let store = TodayStore(repository: repository, now: { now })

        let didAdd = store.add(title: "新增任务")

        let added = try #require(repository.tasks.first { $0.title == "新增任务" })
        #expect(didAdd)
        #expect(added.sortIndex == 5)
    }

    @Test("放弃后任务以已结算状态留在今天")
    func passKeepsTaskAsSettledToday() throws {
        let now = date("2026-07-18T10:00:00+08:00")
        let task = try TodoTask(
            title: "昨日未完成",
            categoryID: "main",
            startDate: date("2026-07-17"),
            endDate: date("2026-07-17")
        )
        let repository = TodayMemoryRepository(tasks: [task])
        let store = TodayStore(repository: repository, now: { now })
        store.reload()
        #expect(store.tasks.map(\.id) == [task.id])

        store.pass(id: task.id)

        #expect(store.tasks.only?.status == .pass)
        #expect(repository.tasks.only?.status == .pass)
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

private extension Array {
    var only: Element? { count == 1 ? first : nil }
}

private final class TodayMemoryRepository: TaskRepository {
    var tasks: [TodoTask]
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
        tasks.removeAll { $0.id == id }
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
