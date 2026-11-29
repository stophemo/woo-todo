package com.wootodo.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class SyncRequestMetricsTest {
    @Test
    fun `按方法和状态聚合本轮请求`() {
        val metrics = SyncRequestMetrics()
        metrics.record("PROPFIND", 207, requestBytes = 498, responseBytes = 973, isRetry = false)
        metrics.record("PROPFIND", 207, requestBytes = 498, responseBytes = 973, isRetry = false)
        metrics.record("PUT", 204, requestBytes = 712, responseBytes = 190, isRetry = false)
        metrics.record("PUT", 503, requestBytes = 712, responseBytes = 384, isRetry = false)
        metrics.record("PUT", 204, requestBytes = 712, responseBytes = 190, isRetry = true)

        val snapshot = metrics.snapshot()
        assertEquals(5, snapshot.attempts)
        assertEquals(1, snapshot.retries)
        assertEquals(mapOf("PROPFIND" to 2, "PUT" to 3), snapshot.methods)
        assertEquals(mapOf("204" to 2, "207" to 2, "503" to 1), snapshot.statuses)
        assertEquals(3_132L, snapshot.bytesOut)
        assertEquals(2_710L, snapshot.bytesIn)
    }

    @Test
    fun `重置后不会带上上一轮计数`() {
        val metrics = SyncRequestMetrics()
        metrics.record("PROPFIND", 207, 498, 973, isRetry = false)
        metrics.reset()

        val snapshot = metrics.snapshot()
        assertEquals(0, snapshot.attempts)
        assertEquals(emptyMap<String, Int>(), snapshot.methods)
        assertEquals(emptyMap<String, Int>(), snapshot.statuses)
    }

    @Test
    fun `网络错误计入 error 状态`() {
        val metrics = SyncRequestMetrics()
        metrics.record("PROPFIND", null, 498, 0, isRetry = false)

        assertEquals(mapOf("error" to 1), metrics.snapshot().statuses)
    }
}
