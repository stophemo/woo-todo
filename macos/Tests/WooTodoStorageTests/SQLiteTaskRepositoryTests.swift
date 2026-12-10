import Foundation
import Testing
import WooTodoCore
import WooTodoSync
@testable import WooTodoStorage

@Suite("SQLite 本地仓储")
struct SQLiteTaskRepositoryTests {
    @Test("每天重复任务可以持久化并随恢复保留")
    func dailyRecurrenceRoundTrip() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let now = date("2026-11-20T12:00:00+08:00")
        let task = try TodoTask(
            title: "检查库存",
            categoryID: TaskCategory.inboxID,
            startDate: date("2026-11-20"),
            endDate: date("2026-11-20"),
            createdAt: now,
            recurrence: .daily
        )

        try repository.save(task)
        let stored = try #require(try repository.fetchAll().first)
        #expect(stored.recurrence == .daily)

        try repository.delete(id: task.id)
        let trashed = try #require(try repository.fetchTrash().first)
        #expect(trashed.task.recurrence == .daily)

        let restoredID = try #require(
            try repository.restoreTrash(id: task.id, at: now)
        )
        let restored = try #require(
            repository.fetchAll().first { $0.id == restoredID }
        )
        #expect(restored.recurrence == .daily)
    }


    @Test("v3 规则和提醒模式可持久化、进垃圾桶并恢复")
    func patternAndReminderModeRoundTrip() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let now = date("2026-01-31T12:00:00+08:00")
        let task = try TodoTask(
            title: "月末规则",
            categoryID: TaskCategory.inboxID,
            startDate: date("2026-01-31"),
            endDate: nil,
            createdAt: now,
            reminderTime: try TaskReminderTime(hour: 9, minute: 0),
            reminderDate: date("2026-01-29"),
            recurrence: .daily,
            repeatEveryDays: 1,
            scheduleVersion: 3,
            repeatRule: "M:1:31",
            reminderMode: "both"
        )

        try repository.save(task)
        let stored = try #require(try repository.fetchAll().first)
        #expect(stored.scheduleVersion == 3)
        #expect(stored.repeatRule == "M:1:31")
        #expect(stored.reminderMode == "both")
        #expect(stored.repeatEveryDays == 1)
        #expect(stored.alarmEnabled == false)

        try repository.delete(id: task.id)
        let trashed = try #require(try repository.fetchTrash().first?.task)
        #expect(trashed.repeatRule == "M:1:31")
        #expect(trashed.reminderMode == "both")

        let restoredOptional = try repository.restoreTrash(id: task.id, at: now)
        let restoredID = try #require(restoredOptional)
        let allRestored = try repository.fetchAll()
        let restored = try #require(allRestored.first { $0.id == restoredID })
        #expect(restored.repeatRule == "M:1:31")
        #expect(restored.reminderMode == "both")
        #expect(restored.scheduleVersion == 3)
    }

    @Test("可以保存、更新和读取，已结算任务不可改写")
    func repositoryRoundTrip() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let now = date("2026-07-15T12:00:00+08:00")
        var task = try TodoTask(
            title: "完成 M1 骨架",
            categoryID: "main",
            startDate: date("2026-07-15"),
            endDate: date("2026-07-20"),
            sortIndex: 3,
            createdAt: now
        )

        try repository.save(task)
        #expect(try repository.fetchAll() == [task])

        task.status = .completed
        task.completedAt = now.addingTimeInterval(60)
        task.updatedAt = now.addingTimeInterval(60)
        try repository.save(task)
        let stored = try #require(try repository.fetchAll().first)
        #expect(stored.status == .completed)
        #expect(stored.completedAt == task.completedAt)
        #expect(stored.startDate == date("2026-07-15"))
        #expect(stored.endDate == date("2026-07-20"))

        do {
            try repository.delete(id: task.id)
            Issue.record("已完成任务不应允许删除")
        } catch SQLiteRepositoryError.settledTaskImmutable {
            // 预期错误。
        }

        var rewritten = task
        rewritten.title = "改写历史"
        rewritten.updatedAt = now.addingTimeInterval(120)
        do {
            try repository.save(rewritten)
            Issue.record("已完成任务不应允许编辑")
        } catch SQLiteRepositoryError.settledTaskImmutable {
            // 预期错误。
        }
        #expect(try repository.fetchAll() == [task])
    }

    @Test("历史记录可批量清除并生成幂等删除记录")
    func clearHistory() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let now = date("2026-07-15T12:00:00+08:00")
        var completed = try TodoTask(
            title: "已完成",
            categoryID: "main",
            createdAt: now
        )
        var passed = try TodoTask(
            title: "已放弃",
            categoryID: "side",
            createdAt: now.addingTimeInterval(1)
        )
        let pending = try TodoTask(
            title: "保留待办",
            categoryID: "extra",
            createdAt: now.addingTimeInterval(2)
        )
        try repository.save([completed, passed, pending])
        completed.status = .completed
        completed.completedAt = now.addingTimeInterval(3)
        completed.updatedAt = now.addingTimeInterval(3)
        passed.status = .pass
        passed.completedAt = now.addingTimeInterval(4)
        passed.updatedAt = now.addingTimeInterval(4)
        try repository.save([completed, passed])

        #expect(try repository.clearHistory(ids: [completed.id, pending.id]) == 1)
        #expect(try repository.clearHistory(ids: [completed.id]) == 0)
        #expect(Set(try repository.fetchAll().map(\.id)) == [pending.id, passed.id])
        #expect(try repository.clearHistory(ids: nil) == 1)
        #expect(try repository.clearHistory(ids: nil) == 0)
        #expect(try repository.fetchAll().map(\.id) == [pending.id])
        #expect(try repository.deletedTaskIDs() == [completed.id, passed.id])
    }

    @Test("删除会保留本机恢复快照，恢复后生成新任务")
    func deleteKeepsRecoverableTrash() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let createdAt = date("2026-07-15T12:00:00+08:00")
        let task = try TodoTask(
            title: "误删任务",
            categoryID: TaskCategory.inboxID,
            startDate: date("2026-07-15"),
            endDate: date("2026-07-20"),
            sortIndex: 4,
            createdAt: createdAt,
            reminderTime: try TaskReminderTime(hour: 9, minute: 30)
        )
        try repository.save(task)

        try repository.delete(id: task.id)
        #expect(try repository.fetchAll().isEmpty)
        let trash = try repository.fetchTrash()
        #expect(trash.count == 1)
        #expect(trash.first?.task.id == task.id)
        #expect(trash.first?.task.title == task.title)
        #expect(trash.first?.task.startDate == task.startDate)
        #expect(trash.first?.task.endDate == task.endDate)
        #expect(trash.first?.task.reminderTime == task.reminderTime)
        #expect(trash.first?.deletedAt != nil)
        #expect(try repository.trashCount() == 1)
        #expect(try repository.deletedTaskIDs() == [task.id])

        let restoredID = try #require(
            try repository.restoreTrash(id: task.id, at: date("2026-07-16T09:00:00+08:00"))
        )
        #expect(restoredID != task.id)
        #expect(try repository.fetchTrash().isEmpty)
        #expect(try repository.trashCount() == 0)
        let restored = try #require(try repository.fetchAll().first)
        #expect(restored.id == restoredID)
        #expect(restored.seriesID == task.seriesID)
        #expect(restored.title == task.title)
        #expect(restored.startDate == task.startDate)
        #expect(restored.endDate == task.endDate)
        #expect(restored.reminderTime == task.reminderTime)
        #expect(restored.status == .pending)
        // 原任务 ID 仍保持墓碑终态，恢复使用的是新 ID。
        #expect(try repository.deletedTaskIDs() == [task.id])
    }

    @Test("提醒日期在仓储、删除快照与恢复后保留")
    func reminderDateSurvivesTrashAndRestore() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let reminderDate = date("2026-07-14")
        let task = try TodoTask(
            title: "无日期提醒",
            categoryID: TaskCategory.inboxID,
            reminderTime: try TaskReminderTime(hour: 9, minute: 30),
            reminderDate: reminderDate
        )
        try repository.save(task)

        let fetched = try #require(try repository.fetchAll().first)
        #expect(fetched.startDate == nil)
        #expect(fetched.reminderDate == reminderDate)

        try repository.delete(id: task.id)
        #expect(try repository.fetchTrash().first?.task.reminderDate == reminderDate)

        let restoredID = try #require(
            try repository.restoreTrash(id: task.id, at: date("2026-07-16T09:00:00+08:00"))
        )
        let restored = try #require(
            try repository.fetchAll().first(where: { $0.id == restoredID })
        )
        #expect(restored.startDate == nil)
        #expect(restored.reminderDate == reminderDate)
    }

    @Test("从缺少提醒日期列的旧数据库升级会补列并保留任务")
    func reminderDateColumnIsMigrated() throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("woo-todo-reminder-date-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let databaseURL = root.appendingPathComponent("tasks.sqlite")

        do {
            let repository = try SQLiteTaskRepository(databaseURL: databaseURL)
            try repository.save(TodoTask(title: "升级保留", categoryID: TaskCategory.inboxID))
            try repository.downgradeReminderDateSchemaForTesting()
        }

        let reopened = try SQLiteTaskRepository(databaseURL: databaseURL)
        #expect(try reopened.schemaVersion() == 12)
        #expect(try reopened.fetchAll().map(\.title) == ["升级保留"])

        let reminderTask = try TodoTask(
            title: "迁移后提醒",
            categoryID: TaskCategory.inboxID,
            reminderTime: try TaskReminderTime(hour: 9, minute: 0),
            reminderDate: date("2026-08-01")
        )
        try reopened.save(reminderTask)
        #expect(try reopened.fetchAll().contains { $0.reminderDate == date("2026-08-01") })
    }

    @Test("旧数据库升级会补齐排期字段并保留 v1 语义")
    func scheduleColumnsAreMigrated() throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("woo-todo-schedule-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let databaseURL = root.appendingPathComponent("tasks.sqlite")

        let legacy = try TodoTask(
            title: "旧每日任务",
            categoryID: TaskCategory.inboxID,
            startDate: date("2026-11-18"),
            endDate: date("2026-11-18"),
            recurrence: .daily,
            scheduleVersion: 1
        )
        let legacyWeekly = try TodoTask(
            title: "旧每周任务",
            categoryID: TaskCategory.inboxID,
            startDate: date("2026-11-17"),
            endDate: date("2026-11-30"),
            recurrence: .weekly,
            scheduleVersion: 1
        )
        let trashed = try TodoTask(
            title: "旧删除快照",
            categoryID: TaskCategory.inboxID,
            startDate: date("2026-11-19"),
            endDate: date("2026-11-19"),
            recurrence: .daily,
            scheduleVersion: 1
        )
        let trashedWeekly = try TodoTask(
            title: "旧每周删除快照",
            categoryID: TaskCategory.inboxID,
            startDate: date("2026-11-16"),
            endDate: date("2026-11-30"),
            recurrence: .weekly,
            scheduleVersion: 1
        )
        do {
            let repository = try SQLiteTaskRepository(databaseURL: databaseURL)
            try repository.save([legacy, legacyWeekly, trashed, trashedWeekly])
            try repository.delete(id: trashed.id)
            try repository.delete(id: trashedWeekly.id)
            try repository.downgradeScheduleSchemaForTesting()
        }

        let reopened = try SQLiteTaskRepository(databaseURL: databaseURL)
        #expect(try reopened.schemaVersion() == 12)
        let migrated = try #require(try reopened.fetchAll().first { $0.id == legacy.id })
        #expect(migrated.scheduleVersion == 1)
        #expect(migrated.repeatEveryDays == 1)
        #expect(migrated.alarmEnabled == false)
        #expect(migrated.endDate == nil)
        let migratedWeekly = try #require(
            try reopened.fetchAll().first { $0.id == legacyWeekly.id }
        )
        #expect(migratedWeekly.scheduleVersion == 1)
        #expect(migratedWeekly.recurrence == .weekly)
        #expect(migratedWeekly.repeatEveryDays == 7)
        #expect(migratedWeekly.endDate == date("2026-11-30"))

        let trash = try reopened.fetchTrash()
        let trashTask = try #require(trash.first { $0.task.id == trashed.id }?.task)
        #expect(trashTask.scheduleVersion == 1)
        #expect(trashTask.repeatEveryDays == 1)
        #expect(trashTask.alarmEnabled == false)
        let trashedWeeklyTask = try #require(
            trash.first { $0.task.id == trashedWeekly.id }?.task
        )
        #expect(trashedWeeklyTask.recurrence == .weekly)
        #expect(trashedWeeklyTask.repeatEveryDays == 7)

        let current = try TodoTask(
            title: "新每周任务",
            categoryID: TaskCategory.inboxID,
            startDate: date("2026-11-20"),
            endDate: date("2026-12-31"),
            reminderTime: try TaskReminderTime(hour: 9, minute: 30),
            recurrence: .weekly,
            repeatEveryDays: 7,
            alarmEnabled: true,
            scheduleVersion: 2
        )
        try reopened.save(current)
        let fetched = try #require(try reopened.fetchAll().first { $0.id == current.id })
        #expect(fetched.scheduleVersion == 2)
        #expect(fetched.repeatEveryDays == 7)
        #expect(fetched.alarmEnabled)
        #expect(fetched.endDate == date("2026-12-31"))
    }

    @Test("删除与恢复都是幂等的")
    func trashOperationsAreIdempotent() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let task = try TodoTask(title: "幂等", categoryID: TaskCategory.inboxID)
        try repository.save(task)

        try repository.delete(id: task.id)
        try repository.delete(id: task.id)
        #expect(try repository.fetchTrash().count == 1)
        #expect(try repository.fetchAll().isEmpty)

        #expect(try repository.restoreTrash(id: task.id, at: Date()) != nil)
        #expect(try repository.restoreTrash(id: task.id, at: Date()) == nil)
        #expect(try repository.fetchTrash().isEmpty)
        #expect(try repository.fetchAll().count == 1)

        #expect(try repository.removeTrash(ids: nil) == 0)
        #expect(try repository.restoreTrash(id: task.id, at: Date()) == nil)
    }

    @Test("移除本机恢复快照不会产生新的删除记录")
    func removingTrashKeepsDeletionHistory() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let task = try TodoTask(title: "清除副本", categoryID: TaskCategory.inboxID)
        try repository.save(task)
        try repository.delete(id: task.id)

        #expect(try repository.removeTrash(ids: [task.id]) == 1)
        #expect(try repository.removeTrash(ids: [task.id]) == 0)
        #expect(try repository.removeTrash(ids: nil) == 0)
        #expect(try repository.fetchTrash().isEmpty)
        #expect(try repository.deletedTaskIDs() == [task.id])
    }

    @Test("同一 seriesID 的两条恢复任务可以同时存在")
    func restoredTasksMayShareSeries() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let seriesID = UUID()
        let day = date("2026-07-15")
        let first = try TodoTask(
            id: UUID(),
            seriesID: seriesID,
            title: "设备一恢复",
            categoryID: TaskCategory.inboxID,
            startDate: day,
            endDate: day
        )
        let second = try TodoTask(
            id: UUID(),
            seriesID: seriesID,
            title: "设备二恢复",
            categoryID: TaskCategory.inboxID,
            startDate: day,
            endDate: day
        )

        try repository.save([first, second])
        #expect(Set(try repository.fetchAll().map(\.id)) == [first.id, second.id])
    }

    @Test("无日期任务可以保存并读取")
    func anytimeTaskRoundTrip() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let createdAt = date("2026-07-15T12:00:00+08:00")
        let task = try TodoTask(
            title: "闲时阅读",
            categoryID: "extra",
            createdAt: createdAt
        )
        try repository.save(task)

        #expect(try repository.fetchAll() == [task])
    }

    @Test("日期范围写入后读取一致")
    func dateRangeRoundTrip() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let ranged = try TodoTask(
            title: "多日任务",
            categoryID: "work",
            startDate: date("2026-07-13"),
            endDate: date("2026-07-25")
        )
        try repository.save(ranged)

        let stored = try repository.fetchAll()
        let storedRanged = try #require(stored.first { $0.id == ranged.id })
        #expect(storedRanged.categoryID == "work")
        #expect(storedRanged.startDate == date("2026-07-13"))
        #expect(storedRanged.endDate == date("2026-07-25"))
    }

    @Test("完成项可以撤销且不再受周期限制")
    func reopenCompletedTask() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let now = date("2026-07-15T12:00:00+08:00")
        var task = try TodoTask(
            title: "误点完成",
            categoryID: "main",
            startDate: date("2026-07-15"),
            endDate: date("2026-07-15"),
            createdAt: now.addingTimeInterval(-60)
        )
        task.status = .completed
        task.completedAt = now.addingTimeInterval(-30)
        task.updatedAt = now.addingTimeInterval(-30)
        try repository.save(task)

        #expect(try repository.reopenCompleted(id: task.id, at: now))
        var reopened = try #require(try repository.fetchAll().first)
        #expect(reopened.status == .pending)
        #expect(reopened.completedAt == nil)
        #expect(try repository.reopenCompleted(id: task.id, at: now) == false)

        reopened.status = .completed
        reopened.completedAt = date("2026-09-01")
        reopened.updatedAt = date("2026-09-01")
        try repository.save(reopened)
        #expect(try repository.reopenCompleted(id: task.id, at: date("2026-09-02")))
        reopened = try #require(try repository.fetchAll().first { $0.id == task.id })
        #expect(reopened.status == .pending)
    }

    @Test("分类可保存、读取并在删除时重分配待办")
    func categoriesRoundTripAndReassign() throws {
        let repository = try SQLiteTaskRepository(path: ":memory:")
        let work = try TaskCategory(id: "work", name: "工作", order: 4)
        let categories = TaskCategory.normalizeList(TaskCategory.defaults + [work])
        try repository.saveCategories(categories)
        #expect(try repository.fetchCategories() == categories)

        let pending = try TodoTask(title: "工作待办", categoryID: "work")
        let completed = try TodoTask(
            title: "工作完成",
            categoryID: "work",
            status: .completed,
            completedAt: Date()
        )
        try repository.save([pending, completed])

        #expect(try repository.reassignPendingCategory(
            from: "work",
            to: TaskCategory.inboxID,
            at: Date()
        ) == 1)
        let stored = try repository.fetchAll()
        #expect(stored.first { $0.id == pending.id }?.categoryID == TaskCategory.inboxID)
        #expect(stored.first { $0.id == completed.id }?.categoryID == "work")
    }

    @Test("升级会移除未使用的旧默认类型")
    func unusedLegacyDefaultCategoriesAreRemovedOnReopen() throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let databaseURL = directory.appendingPathComponent("tasks.sqlite")

        do {
            let repository = try SQLiteTaskRepository(databaseURL: databaseURL)
            try repository.saveCategories(legacyDefaultCategories())
        }

        let reopened = try SQLiteTaskRepository(databaseURL: databaseURL)
        #expect(try reopened.fetchCategories().map(\.id) == [TaskCategory.inboxID])
    }

    @Test("升级会保留任务正在使用的旧默认类型")
    func usedLegacyDefaultCategoryIsPreservedOnReopen() throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let databaseURL = directory.appendingPathComponent("tasks.sqlite")

        do {
            let repository = try SQLiteTaskRepository(databaseURL: databaseURL)
            try repository.saveCategories(legacyDefaultCategories())
            try repository.save(try TodoTask(title: "保留主线", categoryID: "main"))
        }

        let reopened = try SQLiteTaskRepository(databaseURL: databaseURL)
        #expect(try reopened.fetchCategories().map(\.id) == [
            TaskCategory.inboxID, "main",
        ])
    }

    @Test("显示配置在仓储关闭并重新打开后仍保留")
    func displayConfigurationSurvivesRepositoryReopen() throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let databaseURL = directory.appendingPathComponent("tasks.sqlite")
        let payload = try WireDisplayConfigurationPayload(
            headerTemplate: "{dateLong} · 今日任务",
            subtitleTemplate: "坚持第 {elapsedDays} 天",
            startDate: "2026-01-01",
            deadlineDate: "2026-12-31"
        )

        do {
            let repository = try SQLiteTaskRepository(databaseURL: databaseURL)
            try repository.saveDisplayConfiguration(payload)
            #expect(try repository.displayConfiguration() == payload)
        }

        let reopened = try SQLiteTaskRepository(databaseURL: databaseURL)
        #expect(try reopened.displayConfiguration() == payload)
    }

    @Test("从删除过 WebDAV 表的旧版本升级会重新创建应用表并保留任务")
    func webDavTableRecreatedOnUpgrade() throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("woo-todo-schema-\(UUID().uuidString)", isDirectory: true)
        let databaseURL = root.appendingPathComponent("tasks.sqlite")
        defer { try? FileManager.default.removeItem(at: root) }

        do {
            let repository = try SQLiteTaskRepository(databaseURL: databaseURL)
            #expect(try repository.schemaVersion() == 12)
            try repository.save(TodoTask(
                title: "升级保留任务",
                categoryID: TaskCategory.inboxID
            ))
            // 模拟删除过 WebDAV 表的旧数据库。
            try repository.dropWebDavTableForTesting()
            #expect(try !repository.tableExists("sync_webdav_applied_operations"))
        }

        let reopened = try SQLiteTaskRepository(databaseURL: databaseURL)
        #expect(try reopened.tableExists("sync_webdav_applied_operations"))
        #expect(try reopened.schemaVersion() == 12)
        #expect(try reopened.fetchAll().map(\.title) == ["升级保留任务"])
    }

    private func legacyDefaultCategories() -> [TaskCategory] {
        TaskCategory.normalizeList(TaskCategory.defaults + [
            try! TaskCategory(id: "main", name: "主线", order: 1),
            try! TaskCategory(id: "side", name: "支线", order: 2),
            try! TaskCategory(id: "extra", name: "外传", order: 3),
        ])
    }

    private func date(_ value: String) -> Date {
        if value.count == 10 {
            var calendar = TodoTask.protocolCalendar
            calendar.timeZone = TimeZone(identifier: "Asia/Shanghai")!
            return calendar.date(from: DateComponents(
                year: Int(value.prefix(4)),
                month: Int(value.dropFirst(5).prefix(2)),
                day: Int(value.suffix(2))
            ))!
        }
        return ISO8601DateFormatter().date(from: value)!
    }
}
