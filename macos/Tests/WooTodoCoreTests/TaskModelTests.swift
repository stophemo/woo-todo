import Foundation
import Testing
@testable import WooTodoCore

@Suite("任务领域模型")
struct TaskModelTests {
    @Test("任务内容会去除首尾空白")
    func titleIsTrimmed() throws {
        let task = try TodoTask(title: "  写周报  \n", categoryID: "side")
        #expect(task.title == "写周报")
    }

    @Test("空任务不能创建")
    func emptyTitleIsRejected() {
        #expect(throws: TaskValidationError.emptyTitle) {
            try TodoTask(title: "  \n", categoryID: "extra")
        }
    }

    @Test("标题上限按 Unicode scalar 而不是字形簇计算")
    func titleLimitUsesUnicodeScalars() throws {
        let valid = String(repeating: "😀", count: 120)
        #expect(try TodoTask(title: valid, categoryID: "main").title == valid)
        #expect(throws: TaskValidationError.titleTooLong) {
            try TodoTask(
                title: String(repeating: "👨‍👩‍👧‍👦", count: 18),
                categoryID: "main"
            )
        }
    }

    @Test("任务日期必填，结束日期可选且不能早于任务日期")
    func dateRangeValidation() throws {
        let start = date("2026-07-20")
        #expect(throws: TaskValidationError.invalidDates) {
            try TodoTask(title: "只有结束日期", categoryID: "main", endDate: start)
        }
        #expect(throws: TaskValidationError.invalidDates) {
            try TodoTask(
                title: "倒置范围",
                categoryID: "main",
                startDate: start,
                endDate: date("2026-07-19")
            )
        }
        let singleDay = try TodoTask(
            title: "单日任务",
            categoryID: "main",
            startDate: date("2026-07-20T18:00:00+08:00")
        )
        #expect(singleDay.startDate == start)
        #expect(singleDay.endDate == nil)

        let sameDayDeadline = try TodoTask(
            title: "同日截止",
            categoryID: "main",
            startDate: start,
            endDate: start
        )
        #expect(sameDayDeadline.endDate == start)

        let task = try TodoTask(
            title: "跨天任务",
            categoryID: "main",
            startDate: date("2026-07-20T18:00:00+08:00"),
            endDate: date("2026-07-25T03:00:00+08:00")
        )
        #expect(task.startDate == start)
        #expect(task.endDate == date("2026-07-25"))
    }

    @Test("编辑截止日只放宽旧 v1 重复任务的同日截止")
    func editEndDateNormalizationPreservesOtherSingleDayTasks() throws {
        let start = date("2026-07-20")

        let legacyDaily = try TodoTask(
            title: "旧每日",
            categoryID: "main",
            startDate: start,
            endDate: start,
            recurrence: .daily,
            scheduleVersion: 1
        )
        #expect(legacyDaily.endDate == nil)
        #expect(legacyDaily.normalizedEditEndDate(start) == nil)

        let legacyOnce = try TodoTask(
            title: "旧单日",
            categoryID: "main",
            startDate: start,
            endDate: start,
            recurrence: .once,
            scheduleVersion: 1
        )
        #expect(legacyOnce.endDate == start)
        #expect(legacyOnce.normalizedEditEndDate(start) == start)

        let v2Daily = try TodoTask(
            title: "新显式单日截止",
            categoryID: "main",
            startDate: start,
            endDate: start,
            recurrence: .daily,
            scheduleVersion: 2
        )
        #expect(v2Daily.endDate == start)
        #expect(v2Daily.normalizedEditEndDate(start) == start)
    }

    @Test("提醒只允许有日期的任务")
    func reminderRequiresDates() throws {
        let reminder = try TaskReminderTime(hour: 9, minute: 0)
        #expect(throws: TaskValidationError.invalidReminderTime) {
            try TodoTask(title: "无日期提醒", categoryID: "main", reminderTime: reminder)
        }
        let task = try TodoTask(
            title: "有日期提醒",
            categoryID: "main",
            startDate: date("2026-07-20"),
            endDate: date("2026-07-20"),
            reminderTime: reminder
        )
        #expect(task.reminderTime == reminder)
    }

    @Test("无任务日期可使用显式提醒日期")
    func reminderDateAllowsUndatedTask() throws {
        let reminder = try TaskReminderTime(hour: 9, minute: 0)
        let reminderDate = date("2026-08-01")
        let task = try TodoTask(
            title: "闲时提醒",
            categoryID: "main",
            reminderTime: reminder,
            reminderDate: reminderDate
        )
        #expect(task.startDate == nil)
        #expect(task.reminderTime == reminder)
        #expect(task.reminderDate == reminderDate)

        #expect(throws: TaskValidationError.invalidReminderDate) {
            try TodoTask(
                title: "只有提醒日期",
                categoryID: "main",
                reminderDate: reminderDate
            )
        }
    }

    @Test("分类定义校验并补齐未分类")
    func categoryValidationAndNormalization() throws {
        #expect(TaskCategory.defaults.map(\.id) == ["inbox"])
        #expect(throws: TaskValidationError.invalidCategory) {
            try TaskCategory(id: "Work", name: "工作", order: 0)
        }
        #expect(throws: TaskValidationError.invalidCategory) {
            try TaskCategory(id: "work", name: " ", order: 0)
        }
        let normalized = TaskCategory.normalizeList([
            try TaskCategory(id: "work", name: "工作", order: 8),
            try TaskCategory(id: "life", name: "生活", order: 9),
        ])
        #expect(normalized.map(\.id) == ["inbox", "work", "life"])
        #expect(normalized.map(\.order) == [0, 1, 2])
        #expect(TaskCategory.newID(existing: ["cabcdefg"]) != "cabcdefg")
    }

    @Test("标签输入留空表示不设置标签")
    func categoryInputEmptyMeansNone() throws {
        #expect(
            try TaskCategory.resolveInput(
                "  \n",
                categories: TaskCategory.defaults
            ) == .none
        )
    }

    @Test("标签输入优先匹配已有标签并忽略大小写")
    func categoryInputMatchesExisting() throws {
        let work = try TaskCategory(id: "work", name: "Work", order: 1)
        let categories = TaskCategory.normalizeList([work])

        #expect(
            try TaskCategory.resolveInput("  work ", categories: categories)
                == .existing(try #require(categories.first { $0.id == "work" }))
        )
        #expect(
            try TaskCategory.resolveInput("未分类", categories: categories)
                == .existing(try #require(categories.first { $0.id == "inbox" }))
        )
    }

    @Test("标签输入不匹配时生成新标签")
    func categoryInputCreatesNewCategory() throws {
        let result = try TaskCategory.resolveInput(
            "  学习 ",
            categories: TaskCategory.defaults
        )

        guard case let .create(category) = result else {
            Issue.record("应生成新标签")
            return
        }
        #expect(category.name == "学习")
        #expect(category.order == 1)
        #expect(TaskCategory.isValidID(category.id))
    }

    @Test("标签输入校验名称与数量上限")
    func categoryInputValidation() throws {
        #expect(throws: TaskValidationError.invalidCategory) {
            try TaskCategory.resolveInput(
                String(repeating: "字", count: 13),
                categories: TaskCategory.defaults
            )
        }

        let full = TaskCategory.normalizeList(
            (1...31).map { index in
                try! TaskCategory(id: "c\(index)", name: "标签\(index)", order: index)
            }
        )
        #expect(full.count == 32)
        #expect(throws: TaskValidationError.categoryLimitReached(limit: 32)) {
            try TaskCategory.resolveInput("新标签", categories: full)
        }
        let raised = try TaskCategory.resolveInput(
            "新标签",
            categories: full,
            maximumCount: 33
        )
        guard case .create = raised else {
            Issue.record("提高上限后应允许创建第 33 个标签")
            return
        }
    }

    @Test("分类规范化保留未分类的当前排序位置")
    func categoryNormalizationPreservesInboxOrder() throws {
        let work = try TaskCategory(id: "work", name: "工作", order: 0)
        let inbox = try TaskCategory(
            id: TaskCategory.inboxID,
            name: "未分类",
            order: 1
        )
        let life = try TaskCategory(id: "life", name: "生活", order: 2)

        let normalized = TaskCategory.normalizeList([work, inbox, life])

        #expect(normalized.map(\.id) == ["work", "inbox", "life"])
        #expect(normalized.map(\.order) == [0, 1, 2])
    }

    @Test("分类达到硬上限时仍保留未分类兜底")
    func categoryNormalizationKeepsInboxOverLimit() throws {
        let customs = try (1...200).map { index in
            try TaskCategory(
                id: "c\(index)",
                name: "标签\(index)",
                order: 0
            )
        }
        let inbox = try TaskCategory(
            id: TaskCategory.inboxID,
            name: "未分类",
            order: 0
        )

        let normalized = TaskCategory.normalizeList(customs + [inbox])

        #expect(normalized.count == TaskCategory.maximumAllowedCount)
        #expect(normalized.contains(where: { $0.id == TaskCategory.inboxID }))
    }

    @Test("v3 重复规则拒绝非规范文本而不静默修正")
    func patternRuleIsValidatedWithoutTrimming() throws {
        let start = date("2026-07-20")
        for raw in [" CN_WORKDAY", "CN_WORKDAY ", "D:1\n", "\tD:1", ""] {
            #expect(throws: TaskValidationError.invalidRepeatRule) {
                try TodoTask(
                    title: "规则带空白",
                    categoryID: "main",
                    startDate: start,
                    recurrence: .daily,
                    scheduleVersion: 3,
                    repeatRule: raw
                )
            }
        }

        let task = try TodoTask(
            title: "规范规则",
            categoryID: "main",
            startDate: start,
            recurrence: .daily,
            scheduleVersion: 3,
            repeatRule: "W:2:13"
        )
        #expect(task.repeatRule == "W:2:13")
    }

    @Test("待办任务排在已结算任务前")
    func displayOrderPutsPendingFirst() throws {
        let pending = try TodoTask(title: "待办", categoryID: "main")
        let completed = try TodoTask(
            title: "完成",
            categoryID: "main",
            status: .completed,
            completedAt: Date()
        )
        #expect([completed, pending].sorted(by: TodoTask.displayOrder).map(\.title) == [
            "待办", "完成"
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
