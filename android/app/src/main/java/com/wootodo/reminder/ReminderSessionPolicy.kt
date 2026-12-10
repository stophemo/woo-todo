package com.wootodo.reminder

import com.wootodo.domain.Task
import java.time.Instant

internal enum class ReminderSessionState {
    ACTIVE,
    SNOOZED,
}

/**
 * 一次任务 occurrence 的通知会话。token 固定为 taskId + 原 trigger，
 * 因而重复广播、通知按钮被连点或推迟闹钟重投都只会命中同一会话。
 */
internal data class ReminderSession(
    val token: String,
    val taskId: String,
    val triggerMillis: Long,
    val openTaskId: String?,
    val taskUpdatedAt: Long,
    val notificationId: Int,
    val legacyAlarm: Boolean,
    val playAudioInActivity: Boolean = false,
    val state: ReminderSessionState,
    val validUntilMillis: Long,
    val snoozeUntilMillis: Long? = null,
    val snoozeMinutes: Int? = null,
) {
    init {
        require(token == ReminderPresentationPolicy.sessionToken(taskId, triggerMillis)) {
            "会话 token 与任务触发时间不一致"
        }
        require(notificationId == ReminderPresentationPolicy.notificationId(token)) {
            "会话通知 id 与 token 不一致"
        }
        if (state == ReminderSessionState.SNOOZED) {
            require(snoozeUntilMillis != null) { "推迟会话必须有目标时间" }
            require(snoozeMinutes != null) { "推迟会话必须记录推迟分钟数" }
        } else {
            require(snoozeUntilMillis == null && snoozeMinutes == null) {
                "活动会话不能保留推迟时间"
            }
        }
    }

    val isSnoozed: Boolean get() = state == ReminderSessionState.SNOOZED
}

internal object ReminderSessionPolicy {
    /** AlarmManager 可能略早投递；小于一分钟的提前仍视为有效。 */
    const val EARLY_TOLERANCE_MILLIS = 60_000L

    fun active(
        taskId: String,
        triggerMillis: Long,
        openTaskId: String?,
        taskUpdatedAt: Long,
        legacyAlarm: Boolean,
        playAudioInActivity: Boolean = false,
    ): ReminderSession {
        val token = ReminderPresentationPolicy.sessionToken(taskId, triggerMillis)
        return ReminderSession(
            token = token,
            taskId = taskId,
            triggerMillis = triggerMillis,
            openTaskId = openTaskId,
            taskUpdatedAt = taskUpdatedAt,
            notificationId = ReminderPresentationPolicy.notificationId(token),
            legacyAlarm = legacyAlarm,
            playAudioInActivity = playAudioInActivity,
            state = ReminderSessionState.ACTIVE,
            validUntilMillis = triggerMillis + ReminderPresentationPolicy.SESSION_LATE_GRACE_MILLIS,
        )
    }

    /** 已推迟的会话保持第一次选择，连点推迟不会不断顺延。 */
    fun snooze(session: ReminderSession, minutes: Int, now: Instant): ReminderSession? {
        if (session.isSnoozed) return null
        if (isExpired(session, now)) return null
        if (!ReminderPresentationPolicy.isValidSnoozeMinutes(minutes)) return null
        val until = ReminderPresentationPolicy.snoozeUntil(now, minutes)
        return session.copy(
            state = ReminderSessionState.SNOOZED,
            snoozeUntilMillis = until.toEpochMilli(),
            snoozeMinutes = minutes,
            validUntilMillis = maxOf(
                session.validUntilMillis,
                until.toEpochMilli() + ReminderPresentationPolicy.SESSION_LATE_GRACE_MILLIS,
            ),
        )
    }

    /** 原子领取到点的推迟；token + 目标时间都吻合才允许重新变成活动会话。 */
    fun claimSnooze(
        session: ReminderSession,
        expectedSnoozeUntilMillis: Long,
        now: Instant,
    ): ReminderSession? {
        if (!session.isSnoozed) return null
        if (session.snoozeUntilMillis != expectedSnoozeUntilMillis) return null
        if (isExpired(session, now)) return null
        if (now.toEpochMilli() + EARLY_TOLERANCE_MILLIS < expectedSnoozeUntilMillis) {
            return null
        }
        return session.copy(
            state = ReminderSessionState.ACTIVE,
            snoozeUntilMillis = null,
            snoozeMinutes = null,
        )
    }

    /** 任务被编辑、完成、删除/放弃后，旧 occurrence 的会话不能再保留。 */
    fun isCurrent(session: ReminderSession, resolvedTask: Task?): Boolean =
        resolvedTask != null && resolvedTask.updatedAt == session.taskUpdatedAt

    fun isExpired(session: ReminderSession, now: Instant): Boolean =
        now.toEpochMilli() > session.validUntilMillis

    fun resolverGraceMillis(session: ReminderSession): Long =
        maxOf(
            ReminderPresentationPolicy.SESSION_LATE_GRACE_MILLIS,
            session.validUntilMillis - session.triggerMillis,
        )
}
