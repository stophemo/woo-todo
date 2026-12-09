package com.wootodo.reminder

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import com.wootodo.domain.Task

/**
 * 系统精确闹钟权限（SCHEDULE_EXACT_ALARM）的查询与授权入口，供提醒层和界面共用。
 *
 * Android 12 起须由用户在系统设置中授予；Android 14 起新安装默认不授予。
 * 未授予时提醒仍然保留，只是降级为 setAndAllowWhileIdle + 普通通知 channel。
 */
object TaskReminderAlarmPermission {
    @Volatile
    private var accessOverrideForTests: Access? = null

    enum class Access(val canUseAlarmClock: Boolean) {
        /** 已授予精确闹钟权限，开启闹钟的任务使用 setAlarmClock。 */
        GRANTED(true),

        /** 未授予；开启闹钟的任务降级为普通提醒。 */
        DENIED(false),
    }

    fun access(context: Context): Access {
        accessOverrideForTests?.let { return it }
        return if (alarmManager(context).canScheduleExactAlarms()) {
            Access.GRANTED
        } else {
            Access.DENIED
        }
    }

    /**
     * 仅供进程内 UI 测试模拟系统授权状态变化。
     * 运行时改 appop 会杀死被测进程，因此测试通过该入口切换状态；生产代码保持 null。
     */
    @VisibleForTesting
    internal fun overrideAccessForTests(access: Access?) {
        accessOverrideForTests = access
    }

    /** 简化入口：界面判断当前能否真正使用闹钟语义。 */
    fun canScheduleExactAlarms(context: Context): Boolean =
        access(context).canUseAlarmClock

    /** 任务实际生效的闹钟状态；权限未授予时即使任务开启闹钟也返回 false。 */
    fun effectiveAlarmEnabled(context: Context, task: Task): Boolean =
        task.alarmEnabled && canScheduleExactAlarms(context)

    /**
     * 跳转系统精确闹钟授权页。部分厂商没有该页面时回退到应用详情设置。
     * 调用方应在 onResume 重新查询 [access]，并调用 [refreshSchedules]。
     */
    fun settingsIntent(context: Context): Intent {
        val request = exactAlarmSettingsIntent(context)
        val canResolve = runCatching {
            request.resolveActivity(context.packageManager) != null
        }.getOrDefault(false)
        return if (canResolve) request else appDetailsIntent(context)
    }

    /**
     * 打开授权页；即使系统能解析 Intent，部分 OEM 仍可能在启动时抛异常，
     * 此时再退到应用详情设置，避免用户点按后没有任何反馈。
     */
    fun openSettings(context: Context): Boolean {
        val primary = settingsIntent(context)
        if (runCatching { context.startActivity(primary) }.isSuccess) return true
        if (primary.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) return false
        return runCatching { context.startActivity(appDetailsIntent(context)) }.isSuccess
    }

    private fun exactAlarmSettingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
        "package:${context.packageName}".toUri(),
    )

    private fun appDetailsIntent(context: Context): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        "package:${context.packageName}".toUri(),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * 权限授予或撤销后重建排程：已授权的闹钟任务改回 setAlarmClock，
     * 撤销后所有任务回到 setAndAllowWhileIdle，避免残留精确闹钟。
     */
    fun refreshSchedules(context: Context) {
        TaskReminderScheduler.scheduleAllAsync(context)
    }

    private fun alarmManager(context: Context): AlarmManager =
        context.getSystemService(AlarmManager::class.java)
}
