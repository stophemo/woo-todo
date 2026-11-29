package com.wootodo.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundSyncGateTest {
    private var now = 1_000_000L
    private val gate = ForegroundSyncGate(
        minimumIntervalMillis = 60_000L,
        clock = { now },
    )

    @Test
    fun `首次进入应用允许同步`() {
        assertTrue(gate.onActivityStarted())
    }

    @Test
    fun `应用内打开其他页面不重复触发`() {
        assertTrue(gate.onActivityStarted())
        gate.onActivityStarted()
        gate.onActivityStopped()

        assertFalse(gate.onActivityStarted())
        gate.onActivityStopped()
    }

    @Test
    fun `退出后一分钟内重新进入不触发`() {
        assertTrue(gate.onActivityStarted())
        gate.onActivityStopped()

        now += 59_999L
        assertFalse(gate.onActivityStarted())
    }

    @Test
    fun `退出超过一分钟重新进入触发`() {
        assertTrue(gate.onActivityStarted())
        gate.onActivityStopped()

        now += 60_000L
        assertTrue(gate.onActivityStarted())
    }

    @Test
    fun `多余停止回调不会让前台计数变负`() {
        gate.onActivityStopped()
        gate.onActivityStopped()

        assertTrue(gate.onActivityStarted())
        gate.onActivityStopped()
        gate.onActivityStopped()
        now += 60_000L
        assertTrue(gate.onActivityStarted())
    }
}
