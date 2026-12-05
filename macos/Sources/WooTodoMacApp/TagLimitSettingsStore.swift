import Combine
import Foundation
import WooTodoCore

/// 标签数量上限设置。调低上限不会删除已有标签，只阻止继续新增。
@MainActor
final class TagLimitSettingsStore: ObservableObject {
    static let defaultLimit = TaskCategory.defaultMaximumCount
    static let allowedRange = 1...TaskCategory.maximumAllowedCount

    private static let defaultsKey = "tags.limit.v1"

    @Published private(set) var limit: Int

    var onChange: ((Int) -> Void)?

    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        let stored = defaults.object(forKey: Self.defaultsKey) as? Int
        limit = Self.clamp(stored ?? Self.defaultLimit)
    }

    func setLimit(_ value: Int) {
        let clamped = Self.clamp(value)
        guard clamped != limit else { return }
        limit = clamped
        defaults.set(clamped, forKey: Self.defaultsKey)
        onChange?(clamped)
    }

    private static func clamp(_ value: Int) -> Int {
        min(max(value, allowedRange.lowerBound), allowedRange.upperBound)
    }
}
