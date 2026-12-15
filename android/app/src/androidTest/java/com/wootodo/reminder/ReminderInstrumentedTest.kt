package com.wootodo.reminder

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat
import androidx.core.widget.NestedScrollView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.wootodo.R
import com.wootodo.SystemUiTestRule
import com.wootodo.TestUiFocus
import com.wootodo.TestWooTodoApplication
import com.wootodo.domain.Task
import com.wootodo.domain.TaskCategories
import com.wootodo.domain.TaskDateRules
import com.wootodo.domain.TaskDraft
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import com.wootodo.ui.EditTaskActivity
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.allOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 提醒功能的设备级验证：真实 AlarmManager、通知渠道、通知动作、全屏页和
 * SharedPreferences 会话。模拟器上的通知权限和全屏权限由 shell 预先准备。
 */
@RunWith(AndroidJUnit4::class)
class ReminderInstrumentedTest {
    @get:Rule
    val systemUiRule = SystemUiTestRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device: UiDevice by lazy { UiDevice.getInstance(instrumentation) }
    private val app: TestWooTodoApplication
        get() = ApplicationProvider.getApplicationContext()
    private val store get() = TaskReminderSessionStore(app)
    private val manager get() = NotificationManagerCompat.from(app)
    private val alert = RecordingReminderAlert()
    private var originalFullScreenOp: String? = null

    @Before
    fun setUp() {
        alert.reset()
        ReminderAlertFactory.testFactory = { alert }
        app.resetDatabase()
        wakeAndUnlock()
        ensureNotificationPermission()
        // 这些用例需要真实的全屏能力；干净安装时先用 shell 授予，
        // 每个用例结束后再恢复安装前的系统状态。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            originalFullScreenOp = appOp(FULL_SCREEN_OP)
            setAppOp(FULL_SCREEN_OP, "allow")
        }
        recreateChannels()
        manager.cancelAll()
        store.all().forEach { TaskReminderSnoozeScheduler.cancel(app, it.token) }
        app.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(SNOOZE_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        try {
            store.all().forEach {
                TaskReminderSnoozeScheduler.cancel(app, it.token)
                NotificationHelper.cancelTaskReminder(app, it)
            }
            manager.cancelAll()
            app.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
            app.getSharedPreferences(SNOOZE_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
            finishAllActivities()
        } finally {
            ReminderAlertFactory.testFactory = null
            wakeAndUnlock()
            originalFullScreenOp?.let { restoreAppOp(FULL_SCREEN_OP, it) }
            app.resetDatabase()
        }
    }

    @Test
    fun `无通知权限时不发通知也不播放`() {
        val task = createTask("无权限任务")
        val session = activeSession(task)
        store.put(session)
        val denied = object : ContextWrapper(app) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
                if (permission == Manifest.permission.POST_NOTIFICATIONS) {
                    PackageManager.PERMISSION_DENIED
                } else {
                    super.checkPermission(permission, pid, uid)
                }
        }

        assertFalse(
            NotificationHelper.showTaskReminder(
                context = denied,
                task = task,
                openTaskId = task.id,
                sessionToken = session.token,
                fullScreenAllowed = true,
            ),
        )
        assertNull(notificationFor(session.token))
        assertNotNull(store.get(session.token))
    }

    @Test
    fun `全屏通知带全屏意图而退化通知带声音振动`() {
        val (task, session) = prepare("载荷检查")
        try {
            // 锁屏/息屏不可用时的退化路径：有声有振、没有 fullScreenIntent。
            val fallback = requireNotNull(notificationFor(session.token))
            assertNull(fallback.notification.fullScreenIntent)
            assertEquals(
                ReminderPresentationPolicy.fallbackChannel(ReminderMode.BOTH),
                fallback.notification.channelId,
            )
            assertEquals(3, fallback.notification.actions?.size)
            assertNotNull(fallback.notification.deleteIntent)
            assertEquals(Notification.VISIBILITY_PRIVATE, fallback.notification.visibility)
            val fallbackChannel = notificationChannel(fallback.notification.channelId)
            assertNotNull(fallbackChannel)
            assertNotNull(fallbackChannel?.sound)
            assertTrue(fallbackChannel?.shouldVibrate() == true)
            // Android 14 起锁屏可见性由系统统一控制，读取 channel 会得到
            // VISIBILITY_NO_OVERRIDE；应用可控的 Notification.visibility 已在上方
            // 断言为 PRIVATE，不能改成 PUBLIC 绕过系统“隐藏敏感通知”。

            // 全屏可用：使用无声音/无振动的 channel，声音和振动交给 Activity。
            NotificationHelper.cancelTaskReminder(app, session)
            assertTrue(
                NotificationHelper.showTaskReminder(
                    context = app,
                    task = task,
                    openTaskId = task.id,
                    sessionToken = session.token,
                    fullScreenAllowed = true,
                ),
            )
            val fullScreen = requireNotNull(notificationFor(session.token))
            assertNotNull(fullScreen.notification.fullScreenIntent)
            assertEquals(Notification.VISIBILITY_PRIVATE, fullScreen.notification.visibility)
            assertEquals(
                ReminderPresentationPolicy.fullScreenChannel(ReminderMode.BOTH),
                fullScreen.notification.channelId,
            )
            val fullScreenChannel = notificationChannel(fullScreen.notification.channelId)
            assertNull(fullScreenChannel?.sound)
            assertFalse(fullScreenChannel?.shouldVibrate() == true)
            // 同上，锁屏脱敏最终仍以系统设置和 Notification.visibility 为准。
        } finally {
            cancelNotification(session)
        }
    }

    @Test
    fun `息屏时允许全屏亮屏解锁时退化`() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            assumeTrue(
                "系统未授予全屏通知权限，跳过全屏可用性检查",
                notificationManager().canUseFullScreenIntent(),
            )
        }
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        assumeFalse("设备处于锁屏，无法验证亮屏退化", keyguard?.isKeyguardLocked == true)

        assertFalse(NotificationHelper.canPresentFullScreen(app))
        sleepScreen()
        try {
            assertTrue(NotificationHelper.canPresentFullScreen(app))
        } finally {
            wakeAndUnlock()
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 34)
    @Test
    fun `首次未授予全屏系统权限时使用普通通知并恢复权限`() {
        val op = "USE_FULL_SCREEN_INTENT"
        val original = appOp(op)
        setAppOp(op, "deny")
        try {
            assertFalse(
                "模拟器未能撤销全屏权限",
                notificationManager().canUseFullScreenIntent(),
            )
            val task = createTask("无全屏权限")
            val session = activeSession(task)
            store.put(session)

            assertFalse(NotificationHelper.canPresentFullScreen(app))
            assertTrue(
                NotificationHelper.showTaskReminder(
                    context = app,
                    task = task,
                    openTaskId = task.id,
                    sessionToken = session.token,
                    fullScreenAllowed = NotificationHelper.canPresentFullScreen(app),
                ),
            )
            val posted = requireNotNull(notificationFor(session.token))
            assertNull("缺少全屏许可时不能请求全屏", posted.notification.fullScreenIntent)
            assertEquals(
                ReminderPresentationPolicy.fallbackChannel(ReminderMode.BOTH),
                posted.notification.channelId,
            )
            assertEquals(3, posted.notification.actions?.size)
            cancelNotification(session)
            store.dismiss(session.token)
        } finally {
            restoreAppOp(op, original)
        }
        assertTrue(
            "全屏权限测试后没有恢复原状态",
            notificationManager().canUseFullScreenIntent(),
        )
    }

    @Test
    fun `用户禁用的提醒渠道不会被其他渠道绕过`() {
        val fullScreenChannel = ReminderPresentationPolicy.fullScreenChannel(ReminderMode.BOTH)
        val fallbackChannel = ReminderPresentationPolicy.fallbackChannel(ReminderMode.BOTH)
        val manager = notificationManager()
        val temporaryPrefix = "wootodo_test_channel_${UUID.randomUUID()}"
        val disabledId = "$temporaryPrefix-disabled"
        val lowId = "$temporaryPrefix-low"
        manager.createNotificationChannel(
            NotificationChannel(
                disabledId,
                "禁用渠道测试",
                NotificationManager.IMPORTANCE_NONE,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                lowId,
                "低重要性渠道测试",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val originalOverride = NotificationHelper.channelImportanceOverride
        val task = createTask("渠道禁用")
        val session = activeSession(task)
        store.put(session)
        try {
            // 先确认真实系统 channel 状态能被正确识别；产品渠道不直接改成 NONE，
            // 因为 Android 在同一进程内不允许再升回重要性，会污染后续用例。
            assertTrue(
                "系统未把临时渠道标记为禁用",
                NotificationHelper.isChannelBlocked(app, disabledId),
            )
            assertFalse(
                "低重要性不等于禁用，不能自行改写用户设置",
                NotificationHelper.isChannelBlocked(app, lowId),
            )

            NotificationHelper.channelImportanceOverride = { id ->
                when (id) {
                    disabledId -> NotificationManager.IMPORTANCE_NONE
                    fullScreenChannel, fallbackChannel -> NotificationManager.IMPORTANCE_NONE
                    else -> manager.getNotificationChannel(id)?.importance
                }
            }

            // 用户关闭普通提醒渠道：不得改投仍可用的全屏渠道。
            assertFalse(
                NotificationHelper.showTaskReminder(
                    context = app,
                    task = task,
                    openTaskId = task.id,
                    sessionToken = session.token,
                    fullScreenAllowed = false,
                ),
            )
            assertNull(notificationFor(session.token))

            // 用户关闭全屏渠道：即使退化渠道有声音振动，也不能改投。
            assertFalse(
                NotificationHelper.showTaskReminder(
                    context = app,
                    task = task,
                    openTaskId = task.id,
                    sessionToken = session.token,
                    fullScreenAllowed = true,
                ),
            )
            assertNull(notificationFor(session.token))
        } finally {
            NotificationHelper.channelImportanceOverride = originalOverride
            manager.deleteNotificationChannel(disabledId)
            manager.deleteNotificationChannel(lowId)
            store.dismiss(session.token)
        }
    }

    @Test
    fun `推迟选项持久化且到点只能领取一次`() {
        val task = createTask("推迟持久化")
        val active = activeSession(task)
        val now = Instant.now()
        val expectedMinutes = listOf(5, 10, 30, 60, 180, 120)

        for (minutes in expectedMinutes) {
            store.put(active)
            val result = store.snooze(active.token, minutes, now)
            assertTrue("$minutes 分钟没有写入推迟", result is ReminderSnoozeResult.Snoozed)
            // 新实例模拟进程重启后读取同一份持久化数据。
            val persisted = requireNotNull(TaskReminderSessionStore(app).get(active.token))
            assertEquals(ReminderSessionState.SNOOZED, persisted.state)
            assertEquals(minutes, persisted.snoozeMinutes)
            assertEquals(
                now.plusSeconds(minutes * 60L).toEpochMilli(),
                persisted.snoozeUntilMillis,
            )
        }

        // 连点推迟不能顺延第二次设置。
        val already = store.snooze(active.token, 10, now.plusSeconds(1))
        assertTrue(already is ReminderSnoozeResult.AlreadySnoozed)
        val target = requireNotNull(store.get(active.token)).snoozeUntilMillis!!
        assertEquals(
            now.plusSeconds(120 * 60L).toEpochMilli(),
            target,
        )

        val claimed = store.claimSnooze(active.token, target, Instant.ofEpochMilli(target))
        assertNotNull(claimed)
        assertEquals(ReminderSessionState.ACTIVE, claimed?.state)
        assertNull(store.claimSnooze(active.token, target, Instant.ofEpochMilli(target)))
        assertEquals(
            ReminderSessionState.ACTIVE,
            TaskReminderSessionStore(app).get(active.token)?.state,
        )
    }

    @Test
    fun `通知推迟和关闭动作幂等且会撤掉通知`() {
        val (task, session) = prepare("通知动作")
        sendAction(session.token, TaskReminderActionReceiver.ACTION_SNOOZE_DEFAULT)
        await { store.get(session.token)?.isSnoozed == true }
        await { notificationFor(session.token) == null }
        val firstTarget = requireNotNull(store.get(session.token)).snoozeUntilMillis
        assertEquals(10, store.get(session.token)?.snoozeMinutes)

        sendAction(session.token, TaskReminderActionReceiver.ACTION_SNOOZE_DEFAULT)
        Thread.sleep(250)
        assertEquals(firstTarget, store.get(session.token)?.snoozeUntilMillis)
        assertNull(notificationFor(session.token))

        // 恢复为活动会话，验证划掉/关闭动作清理 store 和通知。
        store.put(activeSession(task))
        assertTrue(
            NotificationHelper.showTaskReminder(
                context = app,
                task = task,
                openTaskId = task.id,
                sessionToken = session.token,
                fullScreenAllowed = false,
            ),
        )
        sendAction(session.token, TaskReminderActionReceiver.ACTION_DISMISS)
        await { store.get(session.token) == null && notificationFor(session.token) == null }
    }

    @Test
    fun `推迟闹钟到点只重投一次且任务编辑后清理`() {
        val task = createTask("推迟重投")
        val active = activeSession(task)
        val snoozed = requireNotNull(
            ReminderSessionPolicy.snooze(active, 5, Instant.now().minusSeconds(299)),
        )
        store.put(snoozed)
        sendSnooze(snoozed.token, requireNotNull(snoozed.snoozeUntilMillis))
        await { store.get(snoozed.token)?.state == ReminderSessionState.ACTIVE }
        await { notificationFor(snoozed.token) != null }
        val tag = ReminderPresentationPolicy.notificationTag(snoozed.token)
        assertEquals(1, manager.activeNotifications.count { it.tag == tag })

        // 第二次投递同一个 snoozeUntil：claim 已经是 ACTIVE，不会重复发通知。
        sendSnooze(snoozed.token, requireNotNull(snoozed.snoozeUntilMillis))
        Thread.sleep(300)
        assertEquals(1, manager.activeNotifications.count { it.tag == tag })
        assertEquals(ReminderSessionState.ACTIVE, store.get(snoozed.token)?.state)

        // 任务被编辑后，旧的推迟投递必须拒绝并清理，不再制造幽灵通知。
        val stale = requireNotNull(
            ReminderSessionPolicy.snooze(active, 5, Instant.now().minusSeconds(299)),
        )
        store.put(stale)
        Thread.sleep(5)
        assertTrue(
            runBlocking {
                app.taskRepository.update(
                    task.id,
                    draftOf(task, "推迟后被编辑"),
                )
            },
        )
        sendSnooze(stale.token, requireNotNull(stale.snoozeUntilMillis))
        await { store.get(stale.token) == null && notificationFor(stale.token) == null }
    }

    @Test
    fun `界面推迟的全部固定选项和自定义时间都写入会话`() {
        val fixed = listOf(
            5 to "5 分钟",
            10 to "10 分钟",
            30 to "30 分钟",
            60 to "1 小时",
            180 to "3 小时",
        )
        for ((minutes, label) in fixed) {
            exerciseSnoozeOption(minutes) {
                onView(withId(R.id.reminder_snooze)).perform(click())
                onView(withText(label)).inRoot(isDialog()).perform(click())
            }
        }
        exerciseSnoozeOption(120) {
            onView(withId(R.id.reminder_snooze)).perform(click())
            onView(withText(app.getString(R.string.reminder_snooze_custom)))
                .inRoot(isDialog())
                .perform(click())
            // 选择对话框关闭到自定义对话框获得窗口焦点之间存在空档，Espresso
            // 默认根选择器会落到暂时没有焦点的 Activity 根并等满 10 秒。
            // 这里先按系统里真实可见的输入框确认第二个弹窗已经出现，
            // 再把输入和确定限定到 dialog 根内，交互仍然是真实的点击和输入。
            awaitDialogInput("自定义推迟对话框")
            onView(
                allOf(
                    isAssignableFrom(EditText::class.java),
                    isDisplayed(),
                ),
            ).inRoot(isDialog()).perform(replaceText("120"))
            onView(withText(app.getString(R.string.confirm)))
                .inRoot(isDialog())
                .perform(click())
        }
    }

    @Test
    fun `左右滑动和点按关闭都取消通知及会话`() {
        // 左滑 = 推迟 10 分钟。
        val (leftTask, leftSession) = prepare("左滑")
        val leftScenario = launch(leftSession.token)
        try {
            awaitTitle(leftScenario, leftTask.title)
            swipe(leftScenario, -200)
            await {
                store.get(leftSession.token)?.isSnoozed == true &&
                    store.get(leftSession.token)?.snoozeMinutes == 10 &&
                    notificationFor(leftSession.token) == null
            }
        } finally {
            leftScenario.close()
        }

        // 右滑 = 关闭提醒，不完成任务。
        val (rightTask, rightSession) = prepare("右滑")
        val rightScenario = launch(rightSession.token)
        try {
            awaitTitle(rightScenario, rightTask.title)
            swipe(rightScenario, 200)
            await {
                store.get(rightSession.token) == null &&
                    notificationFor(rightSession.token) == null
            }
            assertNotNull(runBlocking { app.taskRepository.get(rightTask.id) })
        } finally {
            rightScenario.close()
        }

        // 点按关闭按钮。
        val (dismissTask, dismissSession) = prepare("按钮关闭")
        val dismissScenario = launch(dismissSession.token)
        try {
            awaitTitle(dismissScenario, dismissTask.title)
            onView(withId(R.id.reminder_dismiss)).perform(click())
            await {
                store.get(dismissSession.token) == null &&
                    notificationFor(dismissSession.token) == null
            }
        } finally {
            dismissScenario.close()
        }

        // 点按卡片打开编辑页，同时撤掉提醒。
        val (openTask, openSession) = prepare("点按打开")
        val openScenario = launch(openSession.token)
        try {
            awaitTitle(openScenario, openTask.title)
            onView(withId(R.id.reminder_open)).perform(click())
            await { store.get(openSession.token) == null }
            await { resumedActivity(EditTaskActivity::class.java) != null }
        } finally {
            openScenario.close()
        }
    }

    @Test
    fun `编辑完成删除都会撤掉全屏界面和通知`() {
        for (mutation in Mutation.entries) {
            alert.reset()
            val (task, session) = prepare("变更-${mutation.name}", playAudioInActivity = true)
            val scenario = launch(session.token)
            try {
                awaitTitle(scenario, task.title)
                await { alert.starts.isNotEmpty() }
                val stopsBefore = alert.stopTimes.size
                mutate(task, mutation)
                await(6_000) {
                    store.get(session.token) == null &&
                        notificationFor(session.token) == null
                }
                await(2_000) { alert.stopTimes.size > stopsBefore }
                assertFalse("任务变更后仍在播放", alert.playing)
                await(6_000) { scenario.state == Lifecycle.State.DESTROYED }
            } finally {
                scenario.close()
            }
        }
    }

    @Test
    fun `通知推迟动作立即停音而不是等下一轮轮询`() {
        val (task, session) = prepare("推迟停音", playAudioInActivity = true)
        val scenario = launch(session.token)
        try {
            awaitTitle(scenario, task.title)
            await { alert.starts.size == 1 }
            assertTrue(alert.playing)
            sendAction(session.token, TaskReminderActionReceiver.ACTION_SNOOZE_DEFAULT)
            var changedAt = SystemClock.uptimeMillis()
            await(5_000) {
                if (store.get(session.token)?.isSnoozed == true) {
                    changedAt = SystemClock.uptimeMillis()
                    true
                } else {
                    false
                }
            }
            await(2_000) { alert.stopTimes.isNotEmpty() }
            val delayMillis = alert.stopTimes.first() - changedAt
            assertTrue("通知推迟后停音延迟 ${delayMillis}ms", delayMillis < 500)
            assertFalse(alert.playing)
            await(2_000) { scenario.state == Lifecycle.State.DESTROYED }
        } finally {
            scenario.close()
            store.dismiss(session.token)
        }
    }

    @Test
    fun `通知关闭动作立即停音并退出`() {
        val (task, session) = prepare("关闭停音", playAudioInActivity = true)
        val scenario = launch(session.token)
        try {
            awaitTitle(scenario, task.title)
            await { alert.starts.size == 1 }
            sendAction(session.token, TaskReminderActionReceiver.ACTION_DISMISS)
            var changedAt = SystemClock.uptimeMillis()
            await(5_000) {
                if (store.get(session.token) == null) {
                    changedAt = SystemClock.uptimeMillis()
                    true
                } else {
                    false
                }
            }
            await(2_000) { alert.stopTimes.isNotEmpty() }
            val delayMillis = alert.stopTimes.first() - changedAt
            assertTrue("通知关闭后停音延迟 ${delayMillis}ms", delayMillis < 500)
            assertFalse(alert.playing)
            await(2_000) { scenario.state == Lifecycle.State.DESTROYED }
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `切换提醒或进入推迟选择立即停止上一条音振`() {
        val (firstTask, firstSession) = prepare("切换一", playAudioInActivity = true)
        val (secondTask, secondSession) = prepare("切换二", playAudioInActivity = true)
        val scenario = launch(firstSession.token)
        try {
            awaitTitle(scenario, firstTask.title)
            await { alert.starts.size == 1 }
            deliverNewIntent(scenario, secondSession.token)
            // 新 Intent 一到就必须打断旧声音，不能等旧会话异步解析结束。
            // 新会话解析很快时可能已经开始播放，因此用事件顺序证明“先停旧、后播新”，
            // 而不是要求此刻恰好没有声音（那会把合法的快速切换误判为失败）。
            await(2_000) { alert.events.count { it == "stop" } >= 1 }
            if (alert.events.count { it == "start" } >= 2) {
                assertTrue(
                    "新提醒必须在旧声音停止后播放",
                    alert.events.lastIndexOf("start") >
                        alert.events.indexOfFirst { it == "stop" },
                )
            }
            awaitTitle(scenario, secondTask.title)
            await { alert.starts.size == 2 }
            assertTrue(
                "切换后旧声音没有被停止",
                alert.events.indexOfFirst { it == "stop" } <
                    alert.events.lastIndexOf("start"),
            )

            deliverNewIntent(scenario, secondSession.token, snoozeOnly = true)
            await(2_000) { alert.stopTimes.size >= 2 }
            assertFalse(alert.playing)
            Thread.sleep(600)
            assertEquals("推迟选择界面不应重新播放", 2, alert.starts.size)
            assertFalse(alert.playing)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `切到后台立即停音且回到前台不会异步恢复`() {
        val (task, session) = prepare("后台停音", playAudioInActivity = true)
        val scenario = launch(session.token)
        try {
            awaitTitle(scenario, task.title)
            await { alert.starts.isNotEmpty() }
            assertEquals(1, alert.starts.size)
            scenario.moveToState(Lifecycle.State.CREATED)
            assertFalse(alert.playing)
            Thread.sleep(1_200)
            assertEquals("后台解析不得重新拉起声音", 1, alert.starts.size)
            assertFalse(alert.playing)
            scenario.moveToState(Lifecycle.State.RESUMED)
            Thread.sleep(600)
            assertEquals("回到前台不应恢复已停止的提醒声音", 1, alert.starts.size)
            assertFalse(alert.playing)
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `同一会话连续点开只打开一次任务且不留幽灵通知`() {
        val (task, session) = prepare("连续点开")
        // 用 Instrumentation 直接启动全屏入口，避免 ActivityScenario 在页面自行
        // finish 后仍等待 DESTROYED；页面生命周期仍由 ActivityLifecycleMonitor 验证。
        instrumentation.startActivitySync(
            Intent(app, FullScreenReminderActivity::class.java).apply {
                putExtra(FullScreenReminderActivity.EXTRA_TOKEN, session.token)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        await { resumedActivity(FullScreenReminderActivity::class.java) != null }

        val posted = requireNotNull(notificationFor(session.token))
        val contentIntent = requireNotNull(posted.notification.contentIntent)

        // 点真实通知的 content PendingIntent：当前全屏页收到新 Intent 后
        // 打开编辑页并结束自己，同一会话不能重复打开。
        contentIntent.send()
        await(5_000) {
            store.get(session.token) == null && notificationFor(session.token) == null
        }
        await { resumedActivity(EditTaskActivity::class.java) != null }
        Thread.sleep(300)
        assertEquals(
            "同一会话的旧加载不能再次打开任务",
            1,
            activeActivityCount(EditTaskActivity::class.java),
        )

        // 用户再次点同一个迟到通知：会话已清理，全屏入口必须自行退出，
        // 不能复用 token 再打开一个编辑页或复活通知。
        contentIntent.send()
        await(5_000) { resumedActivity(EditTaskActivity::class.java) != null }
        Thread.sleep(300)
        assertEquals(
            "迟到点击不能打开第二个编辑页",
            1,
            activeActivityCount(EditTaskActivity::class.java),
        )
        assertNull(notificationFor(session.token))

        // 迟到的通知动作只能清理，不能重新制造通知。
        sendAction(session.token, TaskReminderActionReceiver.ACTION_DISMISS)
        Thread.sleep(500)
        assertNull(notificationFor(session.token))
    }

    @Test
    fun `迟到的全屏意图不会删除已经推迟的会话`() {
        val (task, session) = prepare("迟到全屏")
        val snoozed = requireNotNull(ReminderSessionPolicy.snooze(session, 10, Instant.now()))
        store.put(snoozed)
        assertTrue(
            NotificationHelper.showTaskReminder(
                context = app,
                task = task,
                openTaskId = task.id,
                sessionToken = snoozed.token,
                fullScreenAllowed = false,
            ),
        )

        val scenario = launch(snoozed.token)
        try {
            await(5_000) { scenario.state == Lifecycle.State.DESTROYED }
            val persisted = requireNotNull(store.get(snoozed.token))
            assertTrue(persisted.isSnoozed)
            assertEquals(snoozed.snoozeUntilMillis, persisted.snoozeUntilMillis)
            assertNull(notificationFor(snoozed.token))
        } finally {
            scenario.close()
            store.dismiss(snoozed.token)
            cancelNotification(snoozed)
        }
    }

    @Test
    fun `同时到点的两个提醒互不覆盖`() {
        val trigger = Instant.now().minusSeconds(120)
        val first = createTask("同时一", trigger)
        val second = createTask("同时二", trigger)
        val firstSession = activeSession(first)
        val secondSession = activeSession(second)
        store.put(firstSession)
        store.put(secondSession)
        show(first, firstSession)
        show(second, secondSession)
        await {
            notificationFor(firstSession.token) != null &&
                notificationFor(secondSession.token) != null
        }

        sendAction(firstSession.token, TaskReminderActionReceiver.ACTION_DISMISS)
        await {
            store.get(firstSession.token) == null &&
                notificationFor(firstSession.token) == null
        }
        assertEquals(ReminderSessionState.ACTIVE, store.get(secondSession.token)?.state)
        assertNotNull(notificationFor(secondSession.token))
        cancelNotification(secondSession)
        store.dismiss(secondSession.token)
    }

    @Test
    fun `重启重排推迟闹钟并清理失效会话`() {
        val task = createTask("重启重排")
        val active = activeSession(task)
        val snoozed = requireNotNull(ReminderSessionPolicy.snooze(active, 30, Instant.now()))
        store.put(snoozed)

        runBlocking { TaskReminderScheduler.scheduleAll(app) }
        val prefs = app.getSharedPreferences(SNOOZE_PREFS, Context.MODE_PRIVATE)
        assertTrue(
            prefs.getStringSet("snoozed_tokens", emptySet())!!.contains(snoozed.token),
        )
        assertEquals(
            ReminderSessionState.SNOOZED,
            TaskReminderSessionStore(app).get(snoozed.token)?.state,
        )

        store.dismiss(snoozed.token)
        runBlocking { TaskReminderScheduler.scheduleAll(app) }
        assertFalse(
            prefs.getStringSet("snoozed_tokens", emptySet())!!.contains(snoozed.token),
        )
    }

    @Test
    fun `任务解析失败会清理幽灵会话和通知`() {
        val missingTaskId = UUID.randomUUID().toString()
        val trigger = Instant.now().minusSeconds(120).toEpochMilli()
        val ghost = ReminderSessionPolicy.active(
            taskId = missingTaskId,
            triggerMillis = trigger,
            openTaskId = missingTaskId,
            taskUpdatedAt = 123L,
            legacyAlarm = false,
        )
        store.put(ghost)
        val titleTask = createTask("幽灵占位")
        assertTrue(
            NotificationHelper.showTaskReminder(
                context = app,
                task = titleTask,
                openTaskId = missingTaskId,
                sessionToken = ghost.token,
                fullScreenAllowed = false,
            ),
        )

        val scenario = launch(ghost.token)
        try {
            await(5_000) { scenario.state == Lifecycle.State.DESTROYED }
            assertNull(store.get(ghost.token))
            assertNull(notificationFor(ghost.token))
        } finally {
            scenario.close()
        }
    }

    @Test
    fun `小屏大字体下全屏提醒可滚动且竖滑不误触横滑`() {
        val originalSize = shell("wm size").trim()
        val originalFontScale = shell("settings get system font_scale").trim()
        val physicalSize = Regex("Physical size: (\\d+x\\d+)")
            .find(originalSize)?.groupValues?.get(1)
        val originalOverride = Regex("Override size: (\\d+x\\d+)")
            .find(originalSize)?.groupValues?.get(1)
        val (task, session) = prepare("小屏滚动")
        val scenario = try {
            shell("wm size 480x800")
            shell("settings put system font_scale 1.5")
            Thread.sleep(800)
            launch(session.token)
        } catch (error: Throwable) {
            restoreDisplay(physicalSize, originalOverride, originalFontScale)
            throw error
        }
        try {
            awaitTitle(scenario, task.title)
            scenario.onActivity { activity ->
                val configuration = activity.resources.configuration
                assertTrue(
                    "字体缩放未生效: ${configuration.fontScale}",
                    configuration.fontScale >= 1.4f,
                )
                assertTrue(
                    "屏幕宽度未缩小: ${configuration.screenWidthDp}dp",
                    configuration.screenWidthDp <= 220,
                )
                val scroll = activity.findViewById<NestedScrollView>(R.id.reminder_scroll)
                assertTrue(
                    "小屏/大字体下内容必须可滚动",
                    scroll.canScrollVertically(1) || scroll.canScrollVertically(-1),
                )

                scroll.scrollTo(0, 0)
                dispatchDrag(scroll, dxDp = 0, dyDp = -160)
                assertTrue("竖向拖动应滚动内容，scrollY=${scroll.scrollY}", scroll.scrollY > 0)
                assertEquals(
                    "竖向滚动不能误触关闭或推迟",
                    ReminderSessionState.ACTIVE,
                    store.get(session.token)?.state,
                )

                val dismiss = activity.findViewById<Button>(R.id.reminder_dismiss)
                scroll.scrollTo(0, scroll.getChildAt(0).height)
                val visible = Rect()
                assertTrue(
                    "滚到底后关闭按钮应可见可点",
                    dismiss.getLocalVisibleRect(visible) && dismiss.isEnabled,
                )

                // 回到顶部后横向滑动仍按原规则工作；直接发给卡片，
                // 与用户在卡片上左滑推迟的路径一致。
                scroll.scrollTo(0, 0)
                dispatchDrag(
                    activity.findViewById<View>(R.id.reminder_root),
                    dxDp = -200,
                    dyDp = 0,
                )
            }
            await {
                store.get(session.token)?.isSnoozed == true &&
                    store.get(session.token)?.snoozeMinutes == 10
            }
            assertNull(notificationFor(session.token))
        } finally {
            scenario.close()
            store.dismiss(session.token)
            restoreDisplay(physicalSize, originalOverride, originalFontScale)
        }
    }

    @Test
    fun `真实闹钟息屏拉起全屏页并可由通知动作推迟停响`() {
        val fullScreenOp = "USE_FULL_SCREEN_INTENT"
        val supportsFullScreenOp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        val originalFullScreen = if (supportsFullScreenOp) appOp(fullScreenOp) else null
        if (supportsFullScreenOp) setAppOp(fullScreenOp, "allow")
        wakeAndUnlock()
        // 使用本机临时数据库中的任务和真实 AlarmManager；触发时间保留秒，避免等整分钟。
        val trigger = Instant.now().plusSeconds(20)
        val task = createTaskAt("真实闹钟端到端", trigger)
        val expectedToken = ReminderPresentationPolicy.sessionToken(
            task.id,
            trigger.toEpochMilli(),
        )
        try {
            if (supportsFullScreenOp) {
                assertTrue("全屏权限未生效", notificationManager().canUseFullScreenIntent())
            }
            runBlocking { TaskReminderScheduler.scheduleAll(app) }
            sleepScreen()

            // 1. 真实 AlarmManager → TaskReminderReceiver → 会话 + 全屏通知。
            await(90_000) { store.get(expectedToken) != null }
            await(90_000) {
                notificationFor(expectedToken)?.notification?.fullScreenIntent != null
            }
            // 2. 息屏状态下系统启动真实 FullScreenReminderActivity。
            await(90_000) {
                resumedActivity(FullScreenReminderActivity::class.java) != null
            }
            // 3. 全屏页接管声音（测试用记录器，不播放真实声音）。
            await(20_000) { alert.starts.isNotEmpty() }

            val posted = requireNotNull(notificationFor(expectedToken))
            val actions = posted.notification.actions.orEmpty()
            assertEquals(3, actions.size)
            assertEquals(
                ReminderPresentationPolicy.notificationTag(expectedToken),
                posted.tag,
            )
            assertEquals(
                ReminderPresentationPolicy.fullScreenChannel(ReminderMode.BOTH),
                posted.notification.channelId,
            )
            assertNotNull(posted.notification.deleteIntent)
            val activity = requireNotNull(
                resumedActivity(FullScreenReminderActivity::class.java),
            )
            val evidence = "E2E activity=${activity.javaClass.name}, " +
                "tag=${posted.tag}, channel=${posted.notification.channelId}, " +
                "actions=${actions.map { it.title }}, " +
                "fullScreenIntent=${posted.notification.fullScreenIntent != null}, " +
                "screenInteractive=${app.getSystemService(PowerManager::class.java)?.isInteractive}"
            println(evidence)
            Log.i("ReminderE2E", evidence)

            // 4. 点击真实通知动作（不是测试内伪造广播）→ 推迟 10 分钟并停响。
            val snoozeAction = requireNotNull(
                actions.firstOrNull {
                    it.title == app.getString(R.string.reminder_snooze_ten_minutes)
                },
            )
            snoozeAction.actionIntent.send()
            await(5_000) {
                store.get(expectedToken)?.isSnoozed == true &&
                    store.get(expectedToken)?.snoozeMinutes == 10
            }
            await(5_000) { notificationFor(expectedToken) == null }
            await(2_000) { alert.stopTimes.isNotEmpty() && !alert.playing }
            await(5_000) {
                resumedActivity(FullScreenReminderActivity::class.java) == null
            }
        } finally {
            wakeAndUnlock()
            store.dismiss(expectedToken)
            TaskReminderSnoozeScheduler.cancel(app, expectedToken)
            NotificationHelper.cancelTaskReminder(
                app,
                expectedToken,
                ReminderPresentationPolicy.notificationId(expectedToken),
            )
            originalFullScreen?.let { restoreAppOp(fullScreenOp, it) }
        }
    }

    private fun exerciseSnoozeOption(
        minutes: Int,
        choose: () -> Unit,
    ) {
        val (task, session) = prepare("界面推迟-$minutes")
        val scenario = launch(session.token)
        try {
            awaitTitle(scenario, task.title)
            choose()
            await {
                store.get(session.token)?.isSnoozed == true &&
                    store.get(session.token)?.snoozeMinutes == minutes
            }
            assertNull(notificationFor(session.token))
        } finally {
            scenario.close()
            store.dismiss(session.token)
        }
    }

    /**
     * 用 UiAutomator 等到自定义推迟弹窗里的输入框真的出现在系统窗口里。
     *
     * 只等到弹窗根可见还不够：旧弹窗的窗口可能还没被系统移除，Espresso
     * 会先选中它并在里面找不到控件。这里按实际可见的 EditText 判定，
     * 确认新弹窗已经就位后再交给 Espresso 在 isDialog() 根内操作。
     */
    private fun awaitDialogInput(
        scope: String,
        timeoutMillis: Long = 5_000,
    ) {
        if (device.wait(Until.hasObject(By.clazz(EditText::class.java)), timeoutMillis)) {
            return
        }
        TestUiFocus.dumpState("等待 $scope 超时")
        throw AssertionError(
            "$scope 的输入框未在 ${timeoutMillis}ms 内出现，无法继续界面推迟；" +
                TestUiFocus.describeState(),
        )
    }

    private fun prepare(
        title: String,
        playAudioInActivity: Boolean = false,
    ): Pair<Task, ReminderSession> {
        val task = createTask(title)
        val session = activeSession(task, playAudioInActivity)
        store.put(session)
        show(task, session)
        return task to session
    }

    /**
     * 与界面分钟精度不同，端到端用例保留秒，允许在 20 秒内真实走完
     * AlarmManager → Receiver → 全屏 Activity，而不必等到下一个整分钟。
     */
    private fun createTaskAt(
        title: String,
        trigger: Instant,
        mode: ReminderMode = ReminderMode.BOTH,
    ): Task {
        val zoned = trigger.atZone(TaskDateRules.zoneId)
        val id = runBlocking {
            app.taskRepository.create(
                TaskDraft(
                    title = title,
                    categoryId = TaskCategories.INBOX_ID,
                    startDate = zoned.toLocalDate(),
                    reminderDate = zoned.toLocalDate(),
                    reminderTime = zoned.toLocalTime(),
                    recurrence = TaskRecurrence.ONCE,
                    scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                    reminderMode = mode.wireValue,
                ),
            )
        }
        return requireNotNull(runBlocking { app.taskRepository.get(id) })
    }

    private fun dispatchDrag(target: View, dxDp: Int, dyDp: Int) {
        val density = target.resources.displayMetrics.density
        val startX = target.width / 2f
        val startY = target.height / 2f
        val maxDistanceX = target.width * 0.6f
        val maxDistanceY = target.height * 0.6f
        val dx = (dxDp * density).coerceIn(-maxDistanceX, maxDistanceX)
        val dy = (dyDp * density).coerceIn(-maxDistanceY, maxDistanceY)
        val downTime = SystemClock.uptimeMillis()
        val events = mutableListOf(
            MotionEvent.obtain(
                downTime,
                downTime,
                MotionEvent.ACTION_DOWN,
                startX,
                startY,
                0,
            ),
        )
        for (step in 1..8) {
            val fraction = step / 8f
            events += MotionEvent.obtain(
                downTime,
                downTime + step * 16L,
                MotionEvent.ACTION_MOVE,
                startX + dx * fraction,
                startY + dy * fraction,
                0,
            )
        }
        events += MotionEvent.obtain(
            downTime,
            downTime + 160L,
            MotionEvent.ACTION_UP,
            startX + dx,
            startY + dy,
            0,
        )
        events.forEach { event ->
            target.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    private fun appOp(op: String): String =
        shell("appops get ${app.packageName} $op").trim()

    private fun setAppOp(op: String, mode: String) {
        shell("appops set ${app.packageName} $op $mode")
    }

    private fun restoreAppOp(op: String, original: String) {
        val mode = when {
            original.contains(": allow") -> "allow"
            original.contains(": deny") -> "deny"
            original.contains(": ignore") -> "ignore"
            else -> "default"
        }
        setAppOp(op, mode)
    }

    private fun restoreDisplay(
        physicalSize: String?,
        originalOverride: String?,
        originalFontScale: String,
    ) {
        if (originalOverride != null) {
            shell("wm size $originalOverride")
        } else {
            shell("wm size reset")
        }
        shell("settings put system font_scale $originalFontScale")
        Thread.sleep(1_000)
        if (physicalSize != null) {
            await(5_000) { shell("wm size").contains(physicalSize) }
        }
    }

    private fun createTask(
        title: String,
        trigger: Instant = Instant.now().minusSeconds(120),
        mode: ReminderMode = ReminderMode.BOTH,
    ): Task {
        val zoned = trigger.atZone(TaskDateRules.zoneId)
            .withSecond(0)
            .withNano(0)
        val id = runBlocking {
            app.taskRepository.create(
                TaskDraft(
                    title = title,
                    categoryId = TaskCategories.INBOX_ID,
                    startDate = zoned.toLocalDate(),
                    reminderDate = zoned.toLocalDate(),
                    reminderTime = zoned.toLocalTime(),
                    recurrence = TaskRecurrence.ONCE,
                    scheduleVersion = TaskScheduleRules.ADVANCED_VERSION,
                    reminderMode = mode.wireValue,
                ),
            )
        }
        return requireNotNull(runBlocking { app.taskRepository.get(id) })
    }

    private fun activeSession(
        task: Task,
        playAudioInActivity: Boolean = false,
    ): ReminderSession =
        ReminderSessionPolicy.active(
            taskId = task.id,
            triggerMillis = requireNotNull(TaskReminderPolicy.triggerAt(task)).toEpochMilli(),
            openTaskId = task.id,
            taskUpdatedAt = task.updatedAt,
            legacyAlarm = false,
            playAudioInActivity = playAudioInActivity,
        )

    private fun show(task: Task, session: ReminderSession) {
        val shown = NotificationHelper.showTaskReminder(
            context = app,
            task = task,
            openTaskId = task.id,
            sessionToken = session.token,
            fullScreenAllowed = false,
        )
        assertTrue("通知未发出", shown)
    }

    private fun launch(token: String): ActivityScenario<FullScreenReminderActivity> =
        ActivityScenario.launch(
            Intent(app, FullScreenReminderActivity::class.java)
                .putExtra(FullScreenReminderActivity.EXTRA_TOKEN, token),
        )

    /** 模拟用户从另一个提醒通知点进已在顶部的 singleTop Activity。 */
    private fun deliverNewIntent(
        scenario: ActivityScenario<FullScreenReminderActivity>,
        token: String,
        snoozeOnly: Boolean = false,
        openTask: Boolean = false,
    ) {
        scenario.onActivity { activity ->
            activity.startActivity(
                Intent(activity, FullScreenReminderActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(FullScreenReminderActivity.EXTRA_TOKEN, token)
                    putExtra(FullScreenReminderActivity.EXTRA_SNOOZE_ONLY, snoozeOnly)
                    putExtra(FullScreenReminderActivity.EXTRA_OPEN_TASK, openTask)
                },
            )
        }
    }

    private fun awaitTitle(
        scenario: ActivityScenario<FullScreenReminderActivity>,
        title: String,
    ) {
        await {
            var actual: String? = null
            runCatching {
                scenario.onActivity { activity ->
                    actual = activity.findViewById<TextView>(R.id.reminder_task_title)
                        .text
                        .toString()
                }
            }
            actual == title
        }
        TestUiFocus.awaitActivityFocus(scenario, "全屏提醒 `$title`")
    }

    private fun swipe(
        scenario: ActivityScenario<FullScreenReminderActivity>,
        dxDp: Int,
    ) {
        scenario.onActivity { activity ->
            val root = activity.findViewById<View>(R.id.reminder_root)
            val x = root.width / 2f
            val y = root.height / 2f
            val distance = dxDp * activity.resources.displayMetrics.density
            val downTime = SystemClock.uptimeMillis()
            val events = listOf(
                MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0),
                MotionEvent.obtain(
                    downTime,
                    downTime + 40,
                    MotionEvent.ACTION_MOVE,
                    x + distance,
                    y,
                    0,
                ),
                MotionEvent.obtain(
                    downTime,
                    downTime + 80,
                    MotionEvent.ACTION_UP,
                    x + distance,
                    y,
                    0,
                ),
            )
            events.forEach { event ->
                root.dispatchTouchEvent(event)
                event.recycle()
            }
        }
    }

    private fun mutate(task: Task, mutation: Mutation) {
        when (mutation) {
            Mutation.EDIT -> {
                Thread.sleep(5)
                assertTrue(
                    runBlocking {
                        app.taskRepository.update(task.id, draftOf(task, "变更后标题"))
                    },
                )
            }

            Mutation.COMPLETE -> assertTrue(
                runBlocking { app.taskRepository.settle(task.id, TaskStatus.COMPLETED) },
            )

            Mutation.DELETE -> assertTrue(
                runBlocking { app.taskRepository.delete(task.id) },
            )
        }
    }

    private fun draftOf(task: Task, title: String): TaskDraft = TaskDraft(
        title = title,
        categoryId = task.categoryId,
        startDate = task.startDate,
        endDate = task.endDate,
        reminderDate = task.reminderDate,
        reminderTime = task.reminderTime,
        sortOrder = task.sortOrder,
        recurrence = task.recurrence,
        scheduleVersion = task.scheduleVersion,
        repeatEveryDays = task.repeatEveryDays,
        alarmEnabled = task.alarmEnabled,
        repeatRule = task.repeatRule,
        reminderMode = task.reminderMode,
    )

    private fun sendAction(token: String, action: String) {
        app.sendBroadcast(
            Intent(app, TaskReminderActionReceiver::class.java).apply {
                putExtra(TaskReminderActionReceiver.EXTRA_TOKEN, token)
                putExtra(TaskReminderActionReceiver.EXTRA_ACTION, action)
            },
        )
    }

    private fun sendSnooze(token: String, until: Long) {
        app.sendBroadcast(
            Intent(app, TaskReminderSnoozeReceiver::class.java).apply {
                putExtra(TaskReminderSnoozeReceiver.EXTRA_TOKEN, token)
                putExtra(TaskReminderSnoozeReceiver.EXTRA_SNOOZE_UNTIL, until)
            },
        )
    }

    private fun notificationFor(token: String): StatusBarNotification? =
        manager.activeNotifications.firstOrNull {
            it.tag == ReminderPresentationPolicy.notificationTag(token)
        }

    private fun cancelNotification(session: ReminderSession) {
        NotificationHelper.cancelTaskReminder(app, session)
    }

    private fun notificationChannel(id: String) = notificationManager().getNotificationChannel(id)

    private fun notificationManager(): NotificationManager =
        requireNotNull(app.getSystemService(NotificationManager::class.java))

    private fun recreateChannels() {
        val manager = notificationManager()
        listOf(
            "planning_reminder",
            ReminderPresentationPolicy.CHANNEL_LEGACY,
            ReminderPresentationPolicy.CHANNEL_LEGACY_ALARM,
        ).forEach(manager::deleteNotificationChannel)
        ReminderMode.entries.forEach { mode ->
            manager.deleteNotificationChannel(ReminderPresentationPolicy.fullScreenChannel(mode))
            manager.deleteNotificationChannel(ReminderPresentationPolicy.fallbackChannel(mode))
        }
        NotificationHelper.createChannel(app)
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (ContextCompat.checkSelfPermission(app, permission) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        shell("pm grant ${app.packageName} $permission")
        await(3_000) {
            ContextCompat.checkSelfPermission(app, permission) ==
                PackageManager.PERMISSION_GRANTED
        }
        assertTrue(
            "无法授予通知权限",
            ContextCompat.checkSelfPermission(app, permission) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    private fun wakeAndUnlock() {
        TestUiFocus.wakeAndUnlock()
    }

    private fun sleepScreen() {
        shell("input keyevent 223")
        await(5_000) {
            app.getSystemService(PowerManager::class.java)?.isInteractive == false
        }
    }

    private fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            input.readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun await(
        timeoutMillis: Long = 5_000,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("等待提醒状态超时", condition())
    }

    private fun resumedActivity(type: Class<out Activity>): Activity? {
        var found: Activity? = null
        instrumentation.runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .firstOrNull { type.isInstance(it) }
        }
        return found
    }

    private fun activeActivityCount(type: Class<out Activity>): Int {
        var count = 0
        instrumentation.runOnMainSync {
            val registry = ActivityLifecycleMonitorRegistry.getInstance()
            listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED).forEach { stage ->
                count += registry.getActivitiesInStage(stage).count { type.isInstance(it) }
            }
        }
        return count
    }

    private fun finishAllActivities() {
        instrumentation.runOnMainSync {
            val registry = ActivityLifecycleMonitorRegistry.getInstance()
            listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED).forEach { stage ->
                registry.getActivitiesInStage(stage).forEach { it.finish() }
            }
        }
    }

    private enum class Mutation {
        EDIT,
        COMPLETE,
        DELETE,
    }

    private class RecordingReminderAlert : ReminderAlert {
        val starts = CopyOnWriteArrayList<ReminderMode?>()
        val stopTimes = CopyOnWriteArrayList<Long>()
        val events = CopyOnWriteArrayList<String>()

        @Volatile
        var playing = false

        override fun start(mode: ReminderMode?) {
            starts += mode
            events += "start"
            playing = true
        }

        override fun stop() {
            stopTimes += SystemClock.uptimeMillis()
            events += "stop"
            playing = false
        }

        fun reset() {
            starts.clear()
            stopTimes.clear()
            events.clear()
            playing = false
        }
    }

    private companion object {
        const val SESSION_PREFS = "task_reminder_sessions"
        const val SNOOZE_PREFS = "task_reminder_snooze"
        const val FULL_SCREEN_OP = "USE_FULL_SCREEN_INTENT"
    }
}
