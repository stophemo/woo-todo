import XCTest
@testable import WooTodoSync

final class SyncRequestMetricsTests: XCTestCase {
    func test按方法和状态聚合本轮请求() {
        let metrics = SyncRequestMetrics()
        metrics.record(
            method: "PROPFIND",
            status: 207,
            requestBytes: 498,
            responseBytes: 973,
            retry: false
        )
        metrics.record(
            method: "PROPFIND",
            status: 207,
            requestBytes: 498,
            responseBytes: 973,
            retry: false
        )
        metrics.record(
            method: "PUT",
            status: 204,
            requestBytes: 712,
            responseBytes: 190,
            retry: false
        )
        metrics.record(
            method: "PUT",
            status: 503,
            requestBytes: 712,
            responseBytes: 384,
            retry: false
        )
        metrics.record(
            method: "PUT",
            status: 204,
            requestBytes: 712,
            responseBytes: 190,
            retry: true
        )

        let snapshot = metrics.snapshot()
        XCTAssertEqual(snapshot.attempts, 5)
        XCTAssertEqual(snapshot.retries, 1)
        XCTAssertEqual(snapshot.methods, ["PROPFIND": 2, "PUT": 3])
        XCTAssertEqual(snapshot.statuses, ["204": 2, "207": 2, "503": 1])
        XCTAssertEqual(snapshot.bytesOut, 3_132)
        XCTAssertEqual(snapshot.bytesIn, 2_710)
    }

    func test重置后不会带上上一轮计数() {
        let metrics = SyncRequestMetrics()
        metrics.record(
            method: "PROPFIND",
            status: 207,
            requestBytes: 498,
            responseBytes: 973,
            retry: false
        )
        metrics.reset()

        let snapshot = metrics.snapshot()
        XCTAssertEqual(snapshot.attempts, 0)
        XCTAssertTrue(snapshot.methods.isEmpty)
        XCTAssertTrue(snapshot.statuses.isEmpty)
    }

    func test网络错误计入error状态() {
        let metrics = SyncRequestMetrics()
        metrics.record(
            method: "PROPFIND",
            status: nil,
            requestBytes: 498,
            responseBytes: 0,
            retry: false
        )

        XCTAssertEqual(metrics.snapshot().statuses, ["error": 1])
    }
}
