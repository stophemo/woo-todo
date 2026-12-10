package com.wootodo.reminder

import com.wootodo.domain.Task
import java.time.Instant

/**
 * v3 日程的提醒方式。声音和振动彼此独立；全屏请求只由“提醒方式非空”触发，
 * 不把静音模式当成关闭提醒。
 */
enum class ReminderMode(
    val wireValue: String,
    val hasSound: Boolean,
    val hasVibration: Boolean,
) {
    SILENT("silent", hasSound = false, hasVibration = false),
    SOUND("sound", hasSound = true, hasVibration = false),
    VIBRATE("vibrate", hasSound = false, hasVibration = true),
    BOTH("both", hasSound = true, hasVibration = true),
    ;

    companion object {
        fun fromWire(value: String?): ReminderMode? =
            entries.firstOrNull { it.wireValue == value }
    }
}

/**
 * 一个提醒会话的通知呈现方式。
 *
 * 全屏可用时使用无声音/无振动的 channel，由 [FullScreenReminderActivity] 在
 * 界面存续期间播放并受系统铃声模式、勿扰和通知权限约束；全屏不可用时改用
 * 带对应声音/振动的普通高优先级通知，操作按钮保持一致。
 */
internal data class ReminderNotificationPlan(
    val mode: ReminderMode?,
    val fullScreen: Boolean,
    val channelId: String,
    val channelSound: Boolean,
    val channelVibration: Boolean,
    val playAlertInActivity: Boolean,
    val legacyAlarm: Boolean,
)

/** 当前系统是否允许 Activity 自行播放提醒；不越过静音/勿扰和通知开关。 */
internal data class ReminderAlertPlayback(
    val sound: Boolean,
    val vibration: Boolean,
)

internal enum class ReminderRingerMode {
    NORMAL,
    VIBRATE,
    SILENT,
}

internal object ReminderPresentationPolicy {
    const val CHANNEL_LEGACY = "task_reminder"
    const val CHANNEL_LEGACY_ALARM = "task_alarm"
    const val CHANNEL_FULLSCREEN_PREFIX = "task_fullscreen_"
    const val CHANNEL_FALLBACK_PREFIX = "task_fallback_"

    const val DEFAULT_SNOOZE_MINUTES = 10
    const val MAX_SNOOZE_MINUTES = 24 * 60
    val SNOOZE_OPTIONS_MINUTES = listOf(5, 10, 30, 60, 180)

    /** 与 TaskReminderPolicy 的迟到窗口一致；唤醒界面/通知不能无限重放。 */
    const val SESSION_LATE_GRACE_MILLIS = 12L * 60 * 60 * 1000
    const val MAX_ALERT_MILLIS = 30_000L

    private const val NOTIFICATION_TAG_PREFIX = "task_reminder:"

    fun resolve(
        task: Task,
        fullScreenAllowed: Boolean,
        legacyAlarm: Boolean = false,
    ): ReminderNotificationPlan {
        val mode = ReminderMode.fromWire(task.reminderMode)
        if (mode == null) {
            return ReminderNotificationPlan(
                mode = null,
                fullScreen = false,
                channelId = if (legacyAlarm) CHANNEL_LEGACY_ALARM else CHANNEL_LEGACY,
                channelSound = legacyAlarm,
                channelVibration = legacyAlarm,
                playAlertInActivity = false,
                legacyAlarm = legacyAlarm,
            )
        }
        return if (fullScreenAllowed) {
            ReminderNotificationPlan(
                mode = mode,
                fullScreen = true,
                channelId = fullScreenChannel(mode),
                channelSound = false,
                channelVibration = false,
                playAlertInActivity = mode.hasSound || mode.hasVibration,
                legacyAlarm = false,
            )
        } else {
            ReminderNotificationPlan(
                mode = mode,
                fullScreen = false,
                channelId = fallbackChannel(mode),
                channelSound = mode.hasSound,
                channelVibration = mode.hasVibration,
                playAlertInActivity = false,
                legacyAlarm = false,
            )
        }
    }

    fun fullScreenChannel(mode: ReminderMode): String =
        CHANNEL_FULLSCREEN_PREFIX + mode.wireValue

    fun fallbackChannel(mode: ReminderMode): String =
        CHANNEL_FALLBACK_PREFIX + mode.wireValue

    fun sessionToken(taskId: String, triggerMillis: Long): String =
        "$taskId|$triggerMillis"

    fun notificationTag(token: String): String = NOTIFICATION_TAG_PREFIX + token

    fun notificationId(token: String): Int {
        val hash = token.hashCode()
        return if (hash == 0) 1 else hash
    }

    fun isValidSnoozeMinutes(minutes: Int): Boolean =
        minutes in 1..MAX_SNOOZE_MINUTES

    fun snoozeUntil(now: Instant, minutes: Int): Instant {
        require(isValidSnoozeMinutes(minutes)) { "推迟时间必须是 1–$MAX_SNOOZE_MINUTES 分钟" }
        return now.plusSeconds(minutes * 60L)
    }

    /**
     * 只有系统仍允许通知、未处于勿扰、铃声不是静音时才播放；振动在“仅振动”
     * 铃声模式下仍可播放。任何情况下都不使用绕过勿扰的音频属性。
     */
    fun alertPlayback(
        mode: ReminderMode?,
        notificationsEnabled: Boolean,
        ringerMode: ReminderRingerMode,
        dndActive: Boolean,
    ): ReminderAlertPlayback {
        if (mode == null || !notificationsEnabled || dndActive) {
            return ReminderAlertPlayback(sound = false, vibration = false)
        }
        return ReminderAlertPlayback(
            sound = mode.hasSound && ringerMode == ReminderRingerMode.NORMAL,
            vibration = mode.hasVibration && ringerMode != ReminderRingerMode.SILENT,
        )
    }
}
