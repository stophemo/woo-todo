package com.wootodo.sync

import android.os.SystemClock

/**
 * 只在应用真正回到前台时放行一次同步。
 *
 * 仅监听 Activity 的启动/停止计数，应用内跳转（主界面 ↔ 跨设备设置、任务编辑页等）
 * 不会触发同步；退出应用后短时间内重新进入也会被节流，避免每次切换都跑一轮 WebDAV。
 */
internal class ForegroundSyncGate(
    private val minimumIntervalMillis: Long = DEFAULT_MINIMUM_INTERVAL_MILLIS,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private var startedActivities = 0
    private var lastSyncRequestAt: Long? = null

    /** 返回 true 表示这是应用回到前台且已超过节流窗口，调用方应发起一次同步。 */
    @Synchronized
    fun onActivityStarted(): Boolean {
        startedActivities += 1
        if (startedActivities > 1) return false

        val now = clock()
        val last = lastSyncRequestAt
        if (last != null && now - last < minimumIntervalMillis) return false

        lastSyncRequestAt = now
        return true
    }

    @Synchronized
    fun onActivityStopped() {
        if (startedActivities > 0) startedActivities -= 1
    }

    companion object {
        /** 应用回到前台的最小同步间隔，合并快速切换应用产生的重复触发。 */
        const val DEFAULT_MINIMUM_INTERVAL_MILLIS = 60_000L
    }
}
