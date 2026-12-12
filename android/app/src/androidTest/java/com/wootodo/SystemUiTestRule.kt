package com.wootodo

import android.app.Activity
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.espresso.base.DefaultFailureHandler
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * 让每条界面用例都在“可交互”的模拟器状态里开始和结束。
 *
 * CI 的真实模拟器会被锁屏、通知栏、系统无响应对话框或上一个用例残留的
 * Activity 抢走窗口焦点，Espresso 随后会在所有用例里报
 * RootViewWithoutFocusException。这里只修复测试环境，不改变生产行为，
 * 也不跳过任何用例：无法恢复交互时直接让用例失败并打印现场。
 */
class SystemUiTestRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                TestUiFocus.prepare(description.methodName)
                try {
                    base.evaluate()
                } finally {
                    TestUiFocus.settle(description.methodName)
                }
            }
        }
}

object TestUiFocus {
    private const val TAG = "WooTodoTestUi"
    private const val DEFAULT_TIMEOUT_MILLIS = 10_000L

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val device: UiDevice by lazy { UiDevice.getInstance(instrumentation) }
    private val espressoDiagnosticsInstalled = AtomicBoolean(false)

    /** 用例开始前：结束残留界面，唤醒并解锁，收起通知栏，检查是否有系统错误对话框。 */
    fun prepare(scope: String) {
        installEspressoDiagnostics()
        finishAllActivities()
        wakeAndUnlock()
        dismissBlockingSystemWindows()
        Log.i(TAG, "用例开始 $scope：${describeState()}")
    }

    /** 用例结束后恢复环境，保证下一条用例和手动操作都能立即交互。 */
    fun settle(scope: String) {
        runCatching { finishAllActivities() }
        runCatching {
            wakeAndUnlock()
            dismissBlockingSystemWindows()
        }
        Log.i(TAG, "用例结束 $scope：${describeState()}")
    }

    /**
     * 等待 Activity 真正拿到窗口焦点。等待期间会持续清理锁屏、下拉通知栏和
     * 系统错误对话框；超过时限仍拿不到焦点时失败并附带现场，避免把问题
     * 留到后续用例里变成一串难以定位的 RootViewWithoutFocusException。
     */
    fun awaitActivityFocus(
        scenario: androidx.test.core.app.ActivityScenario<out Activity>,
        scope: String,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    ) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        var lastError: Throwable? = null
        var nextRecovery = 0L
        while (SystemClock.uptimeMillis() < deadline) {
            var focused = false
            try {
                scenario.onActivity { activity ->
                    focused = !activity.isFinishing && activity.hasWindowFocus()
                }
            } catch (error: Throwable) {
                lastError = error
            }
            if (focused) return
            // 恢复动作涉及 shell 查询，最多每 500ms 做一次。
            val now = SystemClock.uptimeMillis()
            if (now >= nextRecovery) {
                dismissBlockingSystemWindows()
                nextRecovery = now + 500
            }
            Thread.sleep(100)
        }
        dumpState("Activity 未取得焦点 $scope")
        val suffix = lastError?.let { "；最后异常：${it.message}" }.orEmpty()
        throw AssertionError(
            "Activity 未在 ${timeoutMillis}ms 内取得窗口焦点（$scope）$suffix\n" +
                describeState(),
        )
    }

    /** 唤醒屏幕并等待锁屏真正解除，而不是只等到屏幕点亮。 */
    fun wakeAndUnlock(timeoutMillis: Long = 8_000) {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        var attempts = 0
        while (SystemClock.uptimeMillis() < deadline) {
            if (power?.isInteractive == true && keyguard?.isKeyguardLocked != true) {
                return
            }
            if (power?.isInteractive != true) {
                shell("input keyevent 224")
            } else if (keyguard?.isKeyguardLocked == true) {
                if (attempts == 0) {
                    shell("wm dismiss-keyguard")
                } else {
                    // 部分系统镜像不再响应 MENU 键，仍作为 wm 失败后的兜底。
                    shell("input keyevent 82")
                }
                attempts++
            }
            Thread.sleep(200)
        }
        throw AssertionError(
            "屏幕未在 ${timeoutMillis}ms 内唤醒并解锁，后续界面操作无法进行。" +
                describeState(),
        )
    }

    /** 收起下拉通知栏；通知栏窗口会持有焦点，导致应用窗口永远拿不到焦点。 */
    fun collapseNotificationShade() {
        if (!isShadeFocused()) return
        Log.w(TAG, "检测到通知栏持有焦点，执行收起")
        shell("cmd statusbar collapse")
        Thread.sleep(300)
        if (isShadeFocused()) {
            // 只在通知栏确实仍有焦点时按返回，避免误结束被测 Activity。
            device.pressBack()
            Thread.sleep(500)
        }
    }

    /**
     * 清理通知栏和锁屏造成的遮挡；对崩溃或无响应对话框直接报错。
     */
    fun dismissBlockingSystemWindows() {
        if (!isInteractive()) {
            shell("input keyevent 224")
            waitFor(2_000) { isInteractive() }
        }
        collapseNotificationShade()
        assertNoErrorDialog()
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) {
            wakeAndUnlock()
            collapseNotificationShade()
        }
    }

    fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            input.readBytes().toString(Charsets.UTF_8)
        }
    }

    fun describeState(): String {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return buildString {
            append("focus=${currentFocus()}")
            append("; interactive=${power?.isInteractive}")
            append("; keyguardLocked=${keyguard?.isKeyguardLocked}")
        }
    }

    fun dumpState(scope: String) {
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val fullScreenAllowed = if (android.os.Build.VERSION.SDK_INT >=
            android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        ) {
            runCatching { notificationManager?.canUseFullScreenIntent() }.getOrNull()
        } else {
            null
        }
        val policy = shell("dumpsys window policy")
        val policyLines = policy.lineSequence()
            .filter { it.contains("showing=") || it.contains("screenState=") }
            .joinToString("; ") { it.trim() }
        val state = describeState() +
            "; screenOffTimeout=${shell("settings get system screen_off_timeout").trim()}" +
            "; animations=${shell("settings get global window_animation_scale").trim()}" +
            "; fullScreenAllowed=$fullScreenAllowed" +
            "; $policyLines"
        Log.e(TAG, "$scope\n$state")
        println("WooTodoTestUi $scope\n$state")
        val windows = shell("dumpsys window windows")
            .lineSequence()
            .filter { it.contains("Window #") }
            .take(40)
            .joinToString("\n")
        Log.e(TAG, "$scope 窗口列表\n$windows")
        println("WooTodoTestUi $scope 窗口列表\n$windows")
    }

    private fun installEspressoDiagnostics() {
        if (!espressoDiagnosticsInstalled.compareAndSet(false, true)) return
        val defaultHandler = DefaultFailureHandler(context)
        Espresso.setFailureHandler { throwable, viewMatcher ->
            dumpState("Espresso 失败：${throwable.javaClass.simpleName}")
            defaultHandler.handle(throwable, viewMatcher)
        }
    }

    private fun assertNoErrorDialog() {
        if (device.hasObject(By.res("android:id/aerr_wait")) ||
            device.hasObject(By.res("android:id/aerr_close"))
        ) {
            dumpState("设备出现崩溃或无响应对话框")
            throw AssertionError("检测到崩溃或无响应对话框，不自动关闭或继续测试")
        }
    }

    private fun finishAllActivities() {
        instrumentation.runOnMainSync {
            val registry = ActivityLifecycleMonitorRegistry.getInstance()
            listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED).forEach { stage ->
                registry.getActivitiesInStage(stage).forEach { it.finish() }
            }
        }
        waitFor(2_000) {
            var remaining = false
            instrumentation.runOnMainSync {
                val registry = ActivityLifecycleMonitorRegistry.getInstance()
                remaining = listOf(Stage.RESUMED, Stage.STARTED, Stage.PAUSED)
                    .any { registry.getActivitiesInStage(it).isNotEmpty() }
            }
            !remaining
        }
    }

    private fun isInteractive(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isInteractive == true

    private fun isShadeFocused(): Boolean {
        val focus = currentFocus() ?: return false
        return focus.contains("NotificationShade") || focus.contains("StatusBar")
    }

    private fun currentFocus(): String? {
        val dump = shell("dumpsys window")
        return dump.lineSequence()
            .firstOrNull { it.contains("mCurrentFocus=") }
            ?.substringAfter("mCurrentFocus=")
            ?.trim()
    }

    private fun waitFor(timeoutMillis: Long, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMillis
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
    }
}
