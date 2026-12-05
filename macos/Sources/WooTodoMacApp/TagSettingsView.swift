import SwiftUI
import WooTodoCore

struct TagSettingsView: View {
    @ObservedObject var store: TagLimitSettingsStore

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("标签")
                .font(.title2.weight(.semibold))

            Stepper(
                value: Binding(
                    get: { store.limit },
                    set: { store.setLimit($0) }
                ),
                in: TagLimitSettingsStore.allowedRange
            ) {
                Text("最多 \(store.limit) 个标签")
            }

            Text("默认 32 个，可设置为 1–200 个（含“未分类”）。调低上限不会删除已有标签，只会阻止继续新增；达到上限时 MCP 会返回 code=TAG_LIMIT_REACHED、limit 和当前标签名列表。")
                .font(.caption)
                .foregroundStyle(.secondary)

            Text("标签名称忽略大小写，最长 12 个字符。删除标签时，其下待办会移入“未分类”。")
                .font(.caption)
                .foregroundStyle(.secondary)

            Spacer()
        }
        .padding(24)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
