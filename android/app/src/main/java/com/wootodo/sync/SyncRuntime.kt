package com.wootodo.sync

import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

fun interface SyncRunner {
    fun synchronize(): SyncRunSummary
}

sealed interface SyncRuntimeState {
    /** 凭据仍在从 Android 安全存储读取，界面暂不应把设备当作未配对。 */
    data object Loading : SyncRuntimeState
    data object Unpaired : SyncRuntimeState
    data object Idle : SyncRuntimeState
    data object Running : SyncRuntimeState

    data class Succeeded(
        val summary: SyncRunSummary,
        val finishedAt: Long,
    ) : SyncRuntimeState

    data class Failed(
        val message: String,
        val retryable: Boolean,
        val finishedAt: Long,
    ) : SyncRuntimeState
}

sealed interface SyncExecutionResult {
    data object NotConfigured : SyncExecutionResult
    data class Succeeded(val summary: SyncRunSummary) : SyncExecutionResult
    data class Failed(val retryable: Boolean) : SyncExecutionResult
}

data class SyncFailureDescription(
    val message: String,
    val retryable: Boolean,
)

internal data class AutomaticSyncRequest(
    val replacePendingJob: Boolean,
    val trigger: String,
)

internal class AutomaticSyncRequestGate {
    private var draining = false
    private var pending = false
    private var replacePendingJob = false
    private var trigger = "automatic"

    @Synchronized
    fun request(replacePendingJob: Boolean, trigger: String = "automatic"): Boolean {
        pending = true
        this.replacePendingJob = this.replacePendingJob || replacePendingJob
        this.trigger = trigger
        if (draining) return false
        draining = true
        return true
    }

    @Synchronized
    fun takeNext(): AutomaticSyncRequest? {
        if (!pending) {
            draining = false
            return null
        }
        val request = AutomaticSyncRequest(replacePendingJob, trigger)
        pending = false
        replacePendingJob = false
        trigger = "automatic"
        return request
    }
}

object SyncFailurePolicy {
    fun describe(error: Exception): SyncFailureDescription = when (error) {
        is SyncApiException.Transport ->
            SyncFailureDescription("同步服务暂时不可达，网络恢复后会自动重试", true)
        is SyncApiException.Server -> {
            val capacityReached = error.payload.code == "VAULT_CAPACITY_REACHED"
            val retryable = !capacityReached && (
                error.statusCode in setOf(408, 425, 429) || error.statusCode in 500..599
                )
            val message = when {
                error.statusCode == 401 || error.statusCode == 403 ->
                    "设备授权已失效，请检查设备是否被撤销"

                capacityReached ->
                    "同步空间已达到存储上限，本地待发送任务仍会保留；请切换同步空间或稍后重试"

                retryable -> "同步服务暂时不可用，稍后会自动重试"
                else -> "同步服务拒绝了本次请求（${error.payload.code}）"
            }
            SyncFailureDescription(message, retryable)
        }

        is SyncApiException.InvalidEndpoint -> SyncFailureDescription("同步服务地址无效", false)
        is SyncApiException.Decoding -> SyncFailureDescription("同步协议响应无法识别", false)
        is SyncBindingConflictException ->
            SyncFailureDescription("此设备已绑定其他同步空间，请先解绑再切换", false)
        is SyncCoordinatorException -> SyncFailureDescription("同步数据校验失败，已保留本地待发送任务", false)
        is WebDavException.InvalidCredentials ->
            SyncFailureDescription("WebDAV 账号或应用密码无效，请重新配置账号", false)
        is WebDavException.Transport ->
            SyncFailureDescription("WebDAV 服务暂时不可达，网络恢复后会自动重试", true)
        is WebDavException.RateLimited -> SyncFailureDescription(
            "${error.message}；本地任务不受影响，请勿连续重试",
            false,
        )
        is WebDavException.Http -> {
            val retryable = WebDavRetryPolicy.isRetryableHttpStatus(error.statusCode)
            val message = when {
                error.statusCode == 401 || error.statusCode == 403 ->
                    "WebDAV 账号或应用密码无效，请重新配置账号"
                error.statusCode == 404 ->
                    "WebDAV 同步目录不存在，请检查服务器地址"
                retryable -> "WebDAV 服务暂时不可用，稍后会自动重试"
                else -> "WebDAV 服务拒绝了本次请求（HTTP ${error.statusCode}）"
            }
            SyncFailureDescription(message, retryable)
        }
        is WebDavException.ObjectConflict ->
            SyncFailureDescription("WebDAV 同步对象冲突，请稍后重试", true)
        is WebDavException.MalformedObject ->
            SyncFailureDescription("WebDAV 同步数据无效，未应用远端数据", false)
        is SyncCryptoException -> SyncFailureDescription("同步密文校验失败，未应用远端数据", false)
        else -> SyncFailureDescription(
            "同步未完成（${error.summaryForFailure()}），已保留本地待发送任务；请点「立即同步」重试",
            true,
        )
    }

    /** 未分类异常保留错误类型与简短说明，便于用户反馈和日志定位。 */
    private fun Exception.summaryForFailure(): String {
        val detail = message?.replace('\n', ' ')?.trim()?.take(80)
        return if (detail.isNullOrEmpty()) {
            this::class.java.simpleName
        } else {
            "${this::class.java.simpleName}: $detail"
        }
    }
}

/** 应用进程内的单飞同步入口，前台、Widget 与 JobScheduler 共用同一个互斥锁。 */
class SyncRuntime(
    private val runnerFactory: () -> SyncRunner?,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** 未分类失败需要堆栈日志；默认空实现便于单元测试。 */
    private val logFailure: (Exception) -> Unit = {},
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<SyncRuntimeState>(SyncRuntimeState.Loading)
    val state: StateFlow<SyncRuntimeState> = mutableState.asStateFlow()

    fun refreshConfiguration(configured: Boolean) {
        if (mutableState.value == SyncRuntimeState.Running) return
        mutableState.value = if (configured) SyncRuntimeState.Idle else SyncRuntimeState.Unpaired
    }

    /**
     * 与同步共用单飞锁执行凭据和 SQLite 身份重绑，避免运行中的旧同步与切换互相覆盖。
     */
    suspend fun <T> withExclusiveConfiguration(block: suspend () -> T): T =
        mutex.withLock { block() }

    suspend fun synchronize(trigger: String = "automatic"): SyncExecutionResult = mutex.withLock {
        SyncDiagnostics.begin(trigger)
        try {
            val runner = try {
                withContext(ioDispatcher) { runnerFactory() }
            } catch (error: Exception) {
                return@withLock recordFailure(error)
            }
            if (runner == null) {
                mutableState.value = SyncRuntimeState.Unpaired
                return@withLock SyncExecutionResult.NotConfigured
            }

            mutableState.value = SyncRuntimeState.Running
            try {
                val summary = withContext(ioDispatcher) { runner.synchronize() }
                mutableState.value = SyncRuntimeState.Succeeded(summary, clockMillis())
                SyncExecutionResult.Succeeded(summary)
            } catch (error: CancellationException) {
                mutableState.value = SyncRuntimeState.Idle
                throw error
            } catch (error: Exception) {
                recordFailure(error)
            }
        } finally {
            SyncDiagnostics.end()
        }
    }

    private fun recordFailure(error: Exception): SyncExecutionResult.Failed {
        logFailure(error)
        val failure = SyncFailurePolicy.describe(error)
        mutableState.value = SyncRuntimeState.Failed(
            message = failure.message,
            retryable = failure.retryable,
            finishedAt = clockMillis(),
        )
        return SyncExecutionResult.Failed(failure.retryable)
    }
}
