package com.wootodo.sync

import android.content.Context
import android.util.Log
import com.wootodo.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 单轮同步的 HTTP 请求计数；只在诊断版本启用，不参与同步决策。 */
class SyncRequestMetrics {
    private val lock = Any()
    private val methods = mutableMapOf<String, Int>()
    private val statuses = mutableMapOf<String, Int>()
    private var attempts = 0
    private var retries = 0
    private var bytesOut = 0L
    private var bytesIn = 0L

    fun reset() = synchronized(lock) {
        methods.clear()
        statuses.clear()
        attempts = 0
        retries = 0
        bytesOut = 0L
        bytesIn = 0L
    }

    fun record(
        method: String,
        status: Int?,
        requestBytes: Long,
        responseBytes: Long,
        isRetry: Boolean,
    ) {
        synchronized(lock) {
            attempts += 1
            if (isRetry) retries += 1
            methods[method] = (methods[method] ?: 0) + 1
            val statusKey = status?.toString() ?: "error"
            statuses[statusKey] = (statuses[statusKey] ?: 0) + 1
            bytesOut += requestBytes
            bytesIn += responseBytes
        }
    }

    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(
            attempts = attempts,
            retries = retries,
            methods = methods.toSortedMap(),
            statuses = statuses.toSortedMap(),
            bytesOut = bytesOut,
            bytesIn = bytesIn,
        )
    }

    data class Snapshot(
        val attempts: Int,
        val retries: Int,
        val methods: Map<String, Int>,
        val statuses: Map<String, Int>,
        val bytesOut: Long,
        val bytesIn: Long,
    )
}

/**
 * 同步请求诊断日志：每轮同步写一行汇总，失败时附带错误类型。
 * 只记录方法、状态码、耗时、重试和字节数，不记录任务正文、账号或同步密钥。
 */
internal object SyncDiagnostics {
    private const val TAG = "WooTodoSync"
    private const val FILE_NAME = "sync-diagnostics.log"
    private const val MAX_BYTES = 512L * 1024L
    private const val MAX_LINES = 1_000

    private val lock = Any()
    private var logFile: File? = null
    private var version: String = ""

    @Volatile
    private var activeTrigger: String = "unknown"

    fun init(context: Context, appVersion: String = BuildConfig.VERSION_NAME) {
        synchronized(lock) {
            logFile = File(context.filesDir, FILE_NAME)
            version = appVersion
        }
    }

    fun begin(trigger: String) {
        activeTrigger = trigger
    }

    fun end() {
        activeTrigger = "unknown"
    }

    fun currentTrigger(): String = activeTrigger

    fun recordRun(
        trigger: String,
        startedAtMillis: Long,
        durationMillis: Long,
        summary: SyncRunSummary?,
        error: Throwable?,
        metrics: SyncRequestMetrics.Snapshot?,
    ) {
        if (metrics == null) return
        val file = synchronized(lock) { logFile } ?: return
        val line = buildString {
            append(formatTime(startedAtMillis))
            append(" trigger=").append(trigger)
            append(" result=").append(if (error == null) "ok" else "failed")
            append(" duration=").append(durationMillis).append("ms")
            append(" requests=").append(metrics.attempts)
            append(" methods=").append(formatCounts(metrics.methods))
            append(" statuses=").append(formatCounts(metrics.statuses))
            append(" retries=").append(metrics.retries)
            append(" bytesOut=").append(metrics.bytesOut)
            append(" bytesIn=").append(metrics.bytesIn)
            if (summary != null) {
                append(" pushed=").append(summary.pushed)
                append(" pulled=").append(summary.pulled)
                append(" pages=").append(summary.pages)
                append(" moreWork=").append(summary.moreWork)
            }
            if (error != null) {
                append(" error=").append(error::class.java.simpleName)
                error.message
                    ?.replace('\n', ' ')
                    ?.take(160)
                    ?.takeIf(String::isNotBlank)
                    ?.let { append(": ").append(it) }
            }
        }
        Log.i(TAG, line)
        runCatching {
            synchronized(lock) {
                if (file.length() > MAX_BYTES) {
                    file.writeText(
                        file.readLines()
                            .takeLast(MAX_LINES)
                            .joinToString("\n", postfix = "\n")
                    )
                }
                file.appendText(line + "\n")
            }
        }
    }

    /** 最近日志文本；供“复制同步日志”使用，不依赖 adb。 */
    fun readRecentText(maxLines: Int = MAX_LINES): String {
        val file = synchronized(lock) { logFile } ?: return ""
        val lines = runCatching { file.readLines().takeLast(maxLines) }.getOrElse { return "" }
        if (lines.isEmpty()) return ""
        return buildString {
            appendLine("Woo Todo $version 同步诊断日志")
            appendLine("导出时间：${formatTime(System.currentTimeMillis())}")
            appendLine("行数：${lines.size}")
            appendLine()
            appendLine(lines.joinToString("\n"))
        }
    }

    private fun formatCounts(values: Map<String, Int>): String =
        values.entries.joinToString(",") { "${it.key}:${it.value}" }

    private fun formatTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(millis))
}
