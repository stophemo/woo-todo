import Foundation
import OSLog

/// 单轮同步的 HTTP 请求计数；只用于诊断，不参与同步决策。
final class SyncRequestMetrics: @unchecked Sendable {
    struct Snapshot: Sendable {
        let attempts: Int
        let retries: Int
        let methods: [String: Int]
        let statuses: [String: Int]
        let bytesOut: Int
        let bytesIn: Int
    }

    private let lock = NSLock()
    private var attempts = 0
    private var retries = 0
    private var methods: [String: Int] = [:]
    private var statuses: [String: Int] = [:]
    private var bytesOut = 0
    private var bytesIn = 0

    func reset() {
        lock.lock()
        defer { lock.unlock() }
        attempts = 0
        retries = 0
        methods.removeAll()
        statuses.removeAll()
        bytesOut = 0
        bytesIn = 0
    }

    func record(
        method: String,
        status: Int?,
        requestBytes: Int,
        responseBytes: Int,
        retry: Bool
    ) {
        lock.lock()
        defer { lock.unlock() }
        attempts += 1
        if retry { retries += 1 }
        methods[method, default: 0] += 1
        let statusKey = status.map(String.init) ?? "error"
        statuses[statusKey, default: 0] += 1
        bytesOut += requestBytes
        bytesIn += responseBytes
    }

    func snapshot() -> Snapshot {
        lock.lock()
        defer { lock.unlock() }
        return Snapshot(
            attempts: attempts,
            retries: retries,
            methods: methods,
            statuses: statuses,
            bytesOut: bytesOut,
            bytesIn: bytesIn
        )
    }
}

/// 每轮同步写一行可检索的汇总，便于用 `log show` 核对请求量和请求频率。
enum SyncDiagnostics {
    private static let logger = Logger(
        subsystem: "io.github.stophemo.woo-todo",
        category: "同步诊断"
    )

    static func record(
        trigger: String,
        duration: TimeInterval,
        summary: SyncRunSummary?,
        error: Error?,
        metrics: SyncRequestMetrics.Snapshot?
    ) {
        guard let metrics else { return }
        var parts = [
            "trigger=\(trigger)",
            "result=\(error == nil ? "ok" : "failed")",
            "duration=\(String(format: "%.2f", duration))s",
            "requests=\(metrics.attempts)",
            "methods=\(formatCounts(metrics.methods))",
            "statuses=\(formatCounts(metrics.statuses))",
            "retries=\(metrics.retries)",
            "bytesOut=\(metrics.bytesOut)",
            "bytesIn=\(metrics.bytesIn)",
        ]
        if let summary {
            parts.append("pushed=\(summary.pushed)")
            parts.append("pulled=\(summary.pulled)")
            parts.append("pages=\(summary.pages)")
            parts.append("moreWork=\(summary.moreWork)")
        }
        if let error {
            let detail = error.localizedDescription
                .replacingOccurrences(of: "\n", with: " ")
                .prefix(160)
            parts.append("error=\(type(of: error)): \(detail)")
        }
        logger.notice("\(parts.joined(separator: " "), privacy: .public)")
    }

    private static func formatCounts(_ values: [String: Int]) -> String {
        values
            .sorted { $0.key < $1.key }
            .map { "\($0.key):\($0.value)" }
            .joined(separator: ",")
    }
}
