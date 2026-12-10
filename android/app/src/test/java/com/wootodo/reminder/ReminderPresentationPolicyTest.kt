package com.wootodo.reminder

import com.wootodo.domain.Task
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskStatus
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderPresentationPolicyTest {
    @Test
    fun `旧任务没有提醒方式时沿用旧 channel`() {
        val normal = ReminderPresentationPolicy.resolve(
            task = task(reminderMode = null),
            fullScreenAllowed = true,
            legacyAlarm = false,
        )
        assertFalse(normal.fullScreen)
        assertEquals("task_reminder", normal.channelId)
        assertFalse(normal.channelSound)
        assertFalse(normal.channelVibration)
        assertFalse(normal.playAlertInActivity)

        val alarm = ReminderPresentationPolicy.resolve(
            task = task(reminderMode = null),
            fullScreenAllowed = true,
            legacyAlarm = true,
        )
        assertFalse(alarm.fullScreen)
        assertEquals("task_alarm", alarm.channelId)
        assertTrue(alarm.channelSound)
        assertTrue(alarm.channelVibration)
    }

    @Test
    fun `四种提醒方式只要非空就请求全屏并交给界面播放`() {
        ReminderMode.entries.forEach { mode ->
            val plan = ReminderPresentationPolicy.resolve(
                task = task(reminderMode = mode.wireValue),
                fullScreenAllowed = true,
            )
            assertTrue(mode.wireValue, plan.fullScreen)
            assertEquals("task_fullscreen_${mode.wireValue}", plan.channelId)
            assertFalse("全屏 channel 不能重复响铃", plan.channelSound)
            assertFalse("全屏 channel 不能重复振动", plan.channelVibration)
            assertEquals(mode.hasSound || mode.hasVibration, plan.playAlertInActivity)
            assertFalse(plan.legacyAlarm)
        }
    }

    @Test
    fun `全屏不可用时退回带声音振动的醒目通知`() {
        ReminderMode.entries.forEach { mode ->
            val plan = ReminderPresentationPolicy.resolve(
                task = task(reminderMode = mode.wireValue),
                fullScreenAllowed = false,
            )
            assertFalse(mode.wireValue, plan.fullScreen)
            assertEquals("task_fallback_${mode.wireValue}", plan.channelId)
            assertEquals(mode.hasSound, plan.channelSound)
            assertEquals(mode.hasVibration, plan.channelVibration)
            assertFalse(plan.playAlertInActivity)
        }
    }

    @Test
    fun `静音方式仍请求全屏但不播放声音振动`() {
        val plan = ReminderPresentationPolicy.resolve(
            task = task(reminderMode = ReminderMode.SILENT.wireValue),
            fullScreenAllowed = true,
        )
        assertTrue(plan.fullScreen)
        assertFalse(plan.playAlertInActivity)
    }

    @Test
    fun `会话 token 按任务和 trigger 隔离且通知 id 稳定`() {
        val first = ReminderPresentationPolicy.sessionToken("task-a", 1000)
        val second = ReminderPresentationPolicy.sessionToken("task-a", 2000)
        val otherTask = ReminderPresentationPolicy.sessionToken("task-b", 1000)

        assertNotEquals(first, second)
        assertNotEquals(first, otherTask)
        assertEquals(first, ReminderPresentationPolicy.sessionToken("task-a", 1000))
        assertEquals(
            ReminderPresentationPolicy.notificationId(first),
            ReminderPresentationPolicy.notificationId(first),
        )
        assertEquals(
            "task_reminder:$first",
            ReminderPresentationPolicy.notificationTag(first),
        )
    }

    @Test
    fun `推迟选项固定且自定义时间有上限`() {
        assertEquals(listOf(5, 10, 30, 60, 180), ReminderPresentationPolicy.SNOOZE_OPTIONS_MINUTES)
        assertEquals(10, ReminderPresentationPolicy.DEFAULT_SNOOZE_MINUTES)
        assertTrue(ReminderPresentationPolicy.isValidSnoozeMinutes(1))
        assertTrue(ReminderPresentationPolicy.isValidSnoozeMinutes(1440))
        assertFalse(ReminderPresentationPolicy.isValidSnoozeMinutes(0))
        assertFalse(ReminderPresentationPolicy.isValidSnoozeMinutes(-1))
        assertFalse(ReminderPresentationPolicy.isValidSnoozeMinutes(1441))
    }

    @Test
    fun `界面播放遵守铃声模式勿扰和通知开关`() {
        val normal = ReminderPresentationPolicy.alertPlayback(
            mode = ReminderMode.BOTH,
            notificationsEnabled = true,
            ringerMode = ReminderRingerMode.NORMAL,
            dndActive = false,
        )
        assertTrue(normal.sound)
        assertTrue(normal.vibration)

        val vibrate = ReminderPresentationPolicy.alertPlayback(
            mode = ReminderMode.BOTH,
            notificationsEnabled = true,
            ringerMode = ReminderRingerMode.VIBRATE,
            dndActive = false,
        )
        assertFalse(vibrate.sound)
        assertTrue(vibrate.vibration)

        val silent = ReminderPresentationPolicy.alertPlayback(
            mode = ReminderMode.BOTH,
            notificationsEnabled = true,
            ringerMode = ReminderRingerMode.SILENT,
            dndActive = false,
        )
        assertFalse(silent.sound)
        assertFalse(silent.vibration)

        val dnd = ReminderPresentationPolicy.alertPlayback(
            mode = ReminderMode.BOTH,
            notificationsEnabled = true,
            ringerMode = ReminderRingerMode.NORMAL,
            dndActive = true,
        )
        assertFalse(dnd.sound)
        assertFalse(dnd.vibration)

        val disabled = ReminderPresentationPolicy.alertPlayback(
            mode = ReminderMode.BOTH,
            notificationsEnabled = false,
            ringerMode = ReminderRingerMode.NORMAL,
            dndActive = false,
        )
        assertFalse(disabled.sound)
        assertFalse(disabled.vibration)
    }

    private fun task(reminderMode: String?): Task = Task(
        id = "task-a",
        seriesId = "series-a",
        title = "写周报",
        categoryId = "inbox",
        startDate = LocalDate.of(2026, 7, 21),
        endDate = LocalDate.of(2026, 7, 21),
        status = TaskStatus.PENDING,
        sortOrder = 0,
        createdAt = 1,
        updatedAt = 100,
        settledAt = null,
        reminderDate = LocalDate.of(2026, 7, 21),
        reminderTime = LocalTime.of(9, 0),
        recurrence = TaskRecurrence.ONCE,
        scheduleVersion = 3,
        repeatEveryDays = 1,
        reminderMode = reminderMode,
    )
}

class ReminderSessionPolicyTest {
    private val trigger = Instant.parse("2026-07-21T01:00:00Z")

    @Test
    fun `一次推迟后连点不会继续顺延`() {
        val active = active()
        val now = trigger.plusSeconds(30)
        val snoozed = ReminderSessionPolicy.snooze(active, 10, now)
        assertNotNull(snoozed)
        assertEquals(ReminderSessionState.SNOOZED, snoozed?.state)
        assertEquals(now.plusSeconds(600).toEpochMilli(), snoozed?.snoozeUntilMillis)
        assertEquals(10, snoozed?.snoozeMinutes)
        assertEquals(
            now.plusSeconds(600).toEpochMilli() +
                ReminderPresentationPolicy.SESSION_LATE_GRACE_MILLIS,
            snoozed?.validUntilMillis,
        )

        assertNull(ReminderSessionPolicy.snooze(snoozed!!, 60, now.plusSeconds(5)))
    }

    @Test
    fun `推迟到点只能领取一次且保留有效期`() {
        val now = trigger.plusSeconds(30)
        val snoozed = ReminderSessionPolicy.snooze(active(), 10, now)!!
        val due = snoozed.snoozeUntilMillis!!
        val claimed = ReminderSessionPolicy.claimSnooze(
            session = snoozed,
            expectedSnoozeUntilMillis = due,
            now = Instant.ofEpochMilli(due),
        )
        assertNotNull(claimed)
        assertEquals(ReminderSessionState.ACTIVE, claimed?.state)
        assertNull(claimed?.snoozeUntilMillis)
        assertNull(claimed?.snoozeMinutes)
        assertEquals(snoozed.validUntilMillis, claimed?.validUntilMillis)

        assertNull(
            ReminderSessionPolicy.claimSnooze(
                session = claimed!!,
                expectedSnoozeUntilMillis = due,
                now = Instant.ofEpochMilli(due),
            ),
        )
    }

    @Test
    fun `提前超过一分钟的推迟投递不会被领取`() {
        val snoozed = ReminderSessionPolicy.snooze(
            active(),
            10,
            trigger.plusSeconds(30),
        )!!
        val due = snoozed.snoozeUntilMillis!!
        assertNull(
            ReminderSessionPolicy.claimSnooze(
                session = snoozed,
                expectedSnoozeUntilMillis = due,
                now = Instant.ofEpochMilli(due - 61_000),
            ),
        )
    }

    @Test
    fun `过期会话不能推迟`() {
        val session = active()
        assertNull(
            ReminderSessionPolicy.snooze(
                session,
                10,
                Instant.ofEpochMilli(session.validUntilMillis + 1),
            ),
        )
    }

    @Test
    fun `过期的推迟投递不会被领取`() {
        val snoozed = ReminderSessionPolicy.snooze(
            active(),
            10,
            trigger.plusSeconds(30),
        )!!
        assertNull(
            ReminderSessionPolicy.claimSnooze(
                session = snoozed,
                expectedSnoozeUntilMillis = snoozed.snoozeUntilMillis!!,
                now = Instant.ofEpochMilli(snoozed.validUntilMillis + 1),
            ),
        )
    }

    @Test
    fun `任务更新后旧会话失效`() {
        val session = active()
        val edited = sessionTask().copy(updatedAt = session.taskUpdatedAt + 1)
        assertTrue(ReminderSessionPolicy.isCurrent(session, sessionTask()))
        assertFalse(ReminderSessionPolicy.isCurrent(session, edited))
        assertFalse(ReminderSessionPolicy.isCurrent(session, null))
    }

    @Test
    fun `会话超过有效期后不能保留`() {
        val session = active()
        assertFalse(
            ReminderSessionPolicy.isExpired(
                session,
                Instant.ofEpochMilli(session.validUntilMillis),
            ),
        )
        assertTrue(
            ReminderSessionPolicy.isExpired(
                session,
                Instant.ofEpochMilli(session.validUntilMillis + 1),
            ),
        )
    }

    @Test
    fun `长时间自定义推迟会扩大校验窗口`() {
        val session = ReminderSessionPolicy.snooze(
            active(),
            1440,
            trigger.plusSeconds(30),
        )!!
        assertTrue(
            ReminderSessionPolicy.resolverGraceMillis(session) >
                ReminderPresentationPolicy.SESSION_LATE_GRACE_MILLIS,
        )
    }

    private fun active(): ReminderSession = ReminderSessionPolicy.active(
        taskId = "task-a",
        triggerMillis = trigger.toEpochMilli(),
        openTaskId = "task-a",
        taskUpdatedAt = 100,
        legacyAlarm = false,
    )

    private fun sessionTask(): Task = Task(
        id = "task-a",
        seriesId = "series-a",
        title = "写周报",
        categoryId = "inbox",
        startDate = LocalDate.of(2026, 7, 21),
        endDate = LocalDate.of(2026, 7, 21),
        status = TaskStatus.PENDING,
        sortOrder = 0,
        createdAt = 1,
        updatedAt = 100,
        settledAt = null,
        reminderDate = LocalDate.of(2026, 7, 21),
        reminderTime = LocalTime.of(9, 0),
        recurrence = TaskRecurrence.ONCE,
        scheduleVersion = 3,
        repeatEveryDays = 1,
        reminderMode = "both",
    )
}
