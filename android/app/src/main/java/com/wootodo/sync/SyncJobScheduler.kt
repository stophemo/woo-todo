package com.wootodo.sync

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import com.wootodo.WooTodoApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

object SyncJobScheduler {
    private const val IMMEDIATE_JOB_ID = 0x574F01
    private const val PERIODIC_JOB_ID = 0x574F02
    private const val BACKOFF_MILLIS = 30_000L
    private const val PERIOD_MILLIS = 15L * 60L * 1_000L
    private const val FLEX_MILLIS = 5L * 60L * 1_000L
    // 此前版本删除了 transport mode，递增版本号确保升级后替换旧持久 Job。
    private const val SCHEDULER_VERSION = 3
    private const val EXTRA_SCHEDULER_VERSION = "sync_scheduler_version"
    private const val RETRY_PREFS_NAME = "sync_job_retry"
    private const val KEY_IMMEDIATE_RETRY_COUNT = "immediate_retry_count"

    fun enqueueImmediate(context: Context, replaceExisting: Boolean = false): Boolean {
        if (!activeConfigured(context)) return false
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val pending = scheduler.getPendingJob(IMMEDIATE_JOB_ID)
        if (!replaceExisting && pending?.matchesVersion() == true) return true
        if (replaceExisting && pending != null) scheduler.cancel(IMMEDIATE_JOB_ID)
        val info = baseBuilder(context, IMMEDIATE_JOB_ID)
            .setBackoffCriteria(BACKOFF_MILLIS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .build()
        val scheduled = scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
        if (scheduled) clearImmediateRetryCount(context)
        return scheduled
    }

    fun ensurePeriodic(context: Context): Boolean {
        if (!activeConfigured(context)) return false
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(PERIODIC_JOB_ID)?.matchesVersion() == true) return true
        val info = baseBuilder(context, PERIODIC_JOB_ID)
            .setPeriodic(PERIOD_MILLIS, FLEX_MILLIS)
            .build()
        return scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
    }

    fun cancelImmediate(context: Context) {
        context.getSystemService(JobScheduler::class.java).cancel(IMMEDIATE_JOB_ID)
    }

    /** 诊断日志里区分周期任务与即时任务。 */
    internal fun triggerFor(jobId: Int): String = when (jobId) {
        PERIODIC_JOB_ID -> "periodic"
        IMMEDIATE_JOB_ID -> "immediate"
        else -> "job"
    }

    fun cancel(context: Context) {
        context.getSystemService(JobScheduler::class.java).apply {
            cancel(IMMEDIATE_JOB_ID)
            cancel(PERIODIC_JOB_ID)
        }
    }

    private fun baseBuilder(context: Context, jobId: Int): JobInfo.Builder =
        JobInfo.Builder(
            jobId,
            ComponentName(context.applicationContext, SyncJobService::class.java),
        )
            .setExtras(PersistableBundle().apply {
                putInt(EXTRA_SCHEDULER_VERSION, SCHEDULER_VERSION)
            })
            .setPersisted(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)

    private fun activeConfigured(context: Context): Boolean = runCatching {
        (context.applicationContext as WooTodoApplication).activeSyncConfigured()
    }.getOrDefault(false)

    private fun JobInfo.matchesVersion(): Boolean =
        extras.getInt(EXTRA_SCHEDULER_VERSION, 0) == SCHEDULER_VERSION

    /**
     * 决定 Job 失败后是否由系统按退避策略再次调度。连续自动重试超过上限后停止，
     * 只依赖 periodic job、网络恢复回调或下次本地变更重新发起同步。
     */
    internal fun shouldReschedule(
        context: Context,
        jobId: Int,
        result: SyncExecutionResult,
    ): Boolean {
        if (jobId != IMMEDIATE_JOB_ID) return false
        if (result !is SyncExecutionResult.Failed || !result.retryable) {
            if (result is SyncExecutionResult.Succeeded) clearImmediateRetryCount(context)
            return false
        }
        val attempts = immediateRetryCount(context) + 1
        persistImmediateRetryCount(context, attempts)
        return SyncJobRetryPolicy.shouldReschedule(
            isImmediate = true,
            retryable = true,
            retryCount = attempts,
        )
    }

    private fun retryPreferences(context: Context): android.content.SharedPreferences =
        context.applicationContext.getSharedPreferences(RETRY_PREFS_NAME, android.content.Context.MODE_PRIVATE)

    private fun immediateRetryCount(context: Context): Int =
        retryPreferences(context).getInt(KEY_IMMEDIATE_RETRY_COUNT, 0)

    private fun persistImmediateRetryCount(context: Context, count: Int) {
        retryPreferences(context).edit().putInt(KEY_IMMEDIATE_RETRY_COUNT, count).apply()
    }

    private fun clearImmediateRetryCount(context: Context) {
        retryPreferences(context).edit().remove(KEY_IMMEDIATE_RETRY_COUNT).apply()
    }
}

internal object SyncJobRetryPolicy {
    /** 一次由外部事件发起后的最大连续自动重试次数。 */
    const val MAX_IMMEDIATE_RETRIES = 10

    /**
     * 只有即时同步任务在可重试失败后由系统退避重试；周期任务失败不额外调度。
     * 连续失败计数达到上限后停止，等待外部事件（periodic job、网络恢复、本地变更）再次发起。
     */
    fun shouldReschedule(isImmediate: Boolean, retryable: Boolean, retryCount: Int = 0): Boolean =
        isImmediate && retryable && retryCount < MAX_IMMEDIATE_RETRIES
}

/** 只在系统授予的短时后台窗口执行，不创建前台服务。 */
class SyncJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runningJobs = ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val runtime = (application as WooTodoApplication).syncRuntime
        runningJobs.remove(params.jobId)?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = runtime.synchronize(trigger = SyncJobScheduler.triggerFor(params.jobId))
            // 还有积压时不走失败退避：直接排一个新的即时任务继续推送，避免退避累积成几小时。
            val moreWork = (result as? SyncExecutionResult.Succeeded)?.summary?.moreWork == true
            if (moreWork) SyncJobScheduler.enqueueImmediate(this@SyncJobService)
            val shouldRetry = !moreWork && SyncJobScheduler.shouldReschedule(
                this@SyncJobService,
                params.jobId,
                result,
            )
            runningJobs.remove(params.jobId)
            jobFinished(params, shouldRetry)
        }
        runningJobs[params.jobId] = job
        job.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        runningJobs.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
