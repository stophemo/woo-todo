import Foundation
import Testing
@testable import WooTodoMacApp

@Suite("标签上限设置")
@MainActor
struct TagLimitSettingsStoreTests {
    @Test("默认 32，限制在 1–200 并持久化")
    func clampsAndPersistsLimit() throws {
        let suite = "woo-todo-tag-limit-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }

        let store = TagLimitSettingsStore(defaults: defaults)
        #expect(store.limit == 32)

        store.setLimit(0)
        #expect(store.limit == 1)
        store.setLimit(201)
        #expect(store.limit == 200)
        store.setLimit(50)
        #expect(store.limit == 50)

        let reloaded = TagLimitSettingsStore(defaults: defaults)
        #expect(reloaded.limit == 50)
    }
}
