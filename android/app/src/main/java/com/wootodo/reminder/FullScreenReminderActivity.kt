package com.wootodo.reminder

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wootodo.R
import com.wootodo.data.TaskRepositoryProvider
import com.wootodo.ui.EditTaskActivity
import com.wootodo.ui.MainActivity
import java.time.Instant
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 到点全屏提醒。会话必须仍在本机 store 中且任务未被编辑/完成/删除，
 * 否则立即退出，避免恢复旧界面留下幽灵提醒。Activity 结束时不会完成任务。
 */
class FullScreenReminderActivity : AppCompatActivity() {
    private lateinit var titleView: TextView
    private lateinit var alertPlayer: ReminderAlert
    private var token: String? = null
    private var session: ReminderSession? = null
    private var actionInProgress = false
    private var snoozeOnly = false
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var loadJob: Job? = null
    private var loadGeneration = 0
    private var pendingAlertMode: ReminderMode? = null
    private var alertConsumed = false
    /** 本次前台展示是否还允许播放；onStop 后即使解析协程迟到也不能重新拉起声音。 */
    private var alertAllowed = false
    private var activeDialog: AlertDialog? = null
    private val sessionListener = TaskReminderSessionListener {
        handleSessionStoreChanged()
    }
    private val clearScreenOn = Runnable {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_full_screen_reminder)
        showOverLockScreen()
        alertPlayer = ReminderAlertFactory.create(this)
        titleView = findViewById(R.id.reminder_task_title)
        setupGesture()
        setupButtons()
        observeTaskChanges()
        snoozeOnly = intent.getBooleanExtra(EXTRA_SNOOZE_ONLY, false)
        onBackPressedDispatcher.addCallback(this) {
            if (snoozeOnly) finishReminder() else dismissReminder()
        }
        token = savedInstanceState?.getString(KEY_TOKEN)
            ?: intent.getStringExtra(EXTRA_TOKEN)
        if (token == null) {
            finish()
            return
        }
        loadSession()
    }

    override fun onStart() {
        super.onStart()
        TaskReminderSessionStore.addListener(sessionListener)
        validateStoredSession()
    }

    override fun onResume() {
        super.onResume()
        // onCreate 中很快完成的解析可能在 Lifecycle 进入 RESUMED 之前就完成；
        // 等这一帧的 resume 状态落定后再播放，避免丢掉第一次前台提醒。
        window.decorView.post { startPendingAlertIfResumed() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 新提醒、点开或推迟选择都必须同步打断上一条音振；
        // 旧会话的异步解析也会因 generation 变化而作废。
        alertPlayer.stop()
        pendingAlertMode = null
        alertConsumed = false
        session = null
        dismissActiveDialog()
        val nextToken = intent.getStringExtra(EXTRA_TOKEN)
        if (nextToken == null) {
            finishReminder()
            return
        }
        token = nextToken
        snoozeOnly = intent.getBooleanExtra(EXTRA_SNOOZE_ONLY, false)
        actionInProgress = false
        loadSession()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_TOKEN, token)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        TaskReminderSessionStore.removeListener(sessionListener)
        alertAllowed = false
        pendingAlertMode = null
        alertPlayer.stop()
        super.onStop()
    }

    override fun onDestroy() {
        TaskReminderSessionStore.removeListener(sessionListener)
        dismissActiveDialog()
        alertPlayer.stop()
        window.decorView.removeCallbacks(clearScreenOn)
        super.onDestroy()
    }

    private fun showOverLockScreen() {
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 全屏提醒不常驻；亮屏只维持一小段时间，之后交还系统息屏策略。
        window.decorView.postDelayed(clearScreenOn, SCREEN_ON_TIMEOUT_MILLIS)
    }

    private fun loadSession() {
        val currentToken = token ?: return
        loadJob?.cancel()
        alertAllowed = true
        val generation = ++loadGeneration
        session = null
        pendingAlertMode = null
        alertConsumed = false
        val store = TaskReminderSessionStore(this)
        val current = store.get(currentToken)
        if (current == null) {
            // 会话已被清理但通知尚未撤掉时，不能留下一个点不开的幽灵通知。
            NotificationHelper.cancelTaskReminder(
                this,
                currentToken,
                ReminderPresentationPolicy.notificationId(currentToken),
            )
            finishReminder()
            return
        }
        if (current.isSnoozed) {
            // 用户已经通过通知动作推迟；后到的全屏 Intent 不能把新推迟误删。
            NotificationHelper.cancelTaskReminder(this, current)
            finishReminder()
            return
        }
        if (ReminderSessionPolicy.isExpired(current, Instant.now())) {
            dismissSession(current)
            finishReminder()
            return
        }
        session = current
        val shouldOpenTask = intent.getBooleanExtra(EXTRA_OPEN_TASK, false)
        titleView.text = getString(R.string.reminder_loading_task)
        loadJob = lifecycleScope.launch {
            val resolved = resolveCurrent(current)
            if (generation != loadGeneration || isFinishing || token != currentToken) {
                return@launch
            }
            if (resolved == null) {
                // 此时 session 尚未赋值，必须直接按 current 清理，否则会留下幽灵会话。
                dismissSession(current)
                finishReminder()
                return@launch
            }
            if (shouldOpenTask) {
                openTask(current, resolved.task.id)
                return@launch
            }
            session = current
            titleView.text = resolved.task.title
            if (snoozeOnly) {
                showSnoozeChoices()
            } else if (current.playAudioInActivity) {
                // 解析可能在 onCreate 返回前就完成（此时 lifecycle 仍是 INITIALIZED），
                // 不能因此丢弃声音；统一先排队，等真正 RESUMED 再播放。
                // alertAllowed 在 onStop 清零，避免后台完成的旧解析重新拉起声音。
                if (alertAllowed) {
                    pendingAlertMode = ReminderMode.fromWire(resolved.task.reminderMode)
                    startPendingAlertIfResumed()
                }
            }
        }
    }

    private fun startPendingAlertIfResumed() {
        val current = session ?: return
        val mode = pendingAlertMode ?: return
        if (alertConsumed || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            return
        }
        val stored = TaskReminderSessionStore(this).get(current.token)
        if (stored == null || stored.isSnoozed) {
            finishReminder()
            return
        }
        if (ReminderSessionPolicy.isExpired(stored, Instant.now())) {
            dismissSession(stored)
            finishReminder()
            return
        }
        pendingAlertMode = null
        alertConsumed = true
        alertPlayer.start(mode)
    }

    private suspend fun resolveCurrent(current: ReminderSession): TaskReminderOccurrence? =
        withContext(Dispatchers.IO) {
            val repository = (application as? TaskRepositoryProvider)?.taskRepository
                ?: return@withContext null
            val snapshot = repository.scheduleSnapshot()
            val resolver = TaskReminderResolver(
                tasks = snapshot.tasks,
                deletedTaskIds = snapshot.deletedTaskIds,
                lateGraceMillis = ReminderSessionPolicy.resolverGraceMillis(current),
            )
            (
                resolver.resolveByTrigger(
                    taskId = current.taskId,
                    expectedTriggerMillis = current.triggerMillis,
                    now = Instant.now(),
                ) ?: resolver.resolveReplacementFor(
                    taskId = current.taskId,
                    expectedTriggerMillis = current.triggerMillis,
                    now = Instant.now(),
                )
            )?.takeIf { ReminderSessionPolicy.isCurrent(current, it.task) }
        }

    /** 任务在本界面打开期间被编辑、完成或删除时立即撤掉界面和通知。 */
    private fun observeTaskChanges() {
        val repository = (application as? TaskRepositoryProvider)?.taskRepository ?: return
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.observeAllTasks().collectLatest {
                    val current = session ?: return@collectLatest
                    if (actionInProgress || isFinishing) return@collectLatest
                    if (resolveCurrent(current) == null && token == current.token) {
                        dismissReminder()
                    }
                }
            }
        }
    }

    /**
     * 通知动作只改进程内 store，因此监听写操作立即停音并退出；
     * 监听只在 onStart…onStop 注册，后台不会因为迟到写入重新播放。
     */
    private fun handleSessionStoreChanged() {
        // 监听可能在 store 写锁内、receiver 线程上触发；统一切回主线程且不内联执行，
        // 避免在写锁内读 store，同时保证通知动作后第一帧就停音。
        lifecycleScope.launch(Dispatchers.Main) {
            if (isFinishing || actionInProgress) return@launch
            validateStoredSession()
        }
    }

    /** 会话被动作撤掉、已推迟或过期时结束界面；仍有效时保持现状，不重启音振。 */
    private fun validateStoredSession() {
        val currentToken = token ?: return
        val current = TaskReminderSessionStore(this).get(currentToken)
        when {
            current == null || current.isSnoozed -> {
                dismissActiveDialog()
                finishReminder()
            }

            ReminderSessionPolicy.isExpired(current, Instant.now()) -> {
                dismissSession(current)
                dismissActiveDialog()
                finishReminder()
            }
        }
    }

    private fun setupGesture() {
        val root = findViewById<View>(R.id.reminder_root)
        val minimumDistance = 72 * resources.displayMetrics.density
        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchDownX = event.x
                    touchDownY = event.y
                    false
                }

                MotionEvent.ACTION_UP -> {
                    val dx = event.x - touchDownX
                    val dy = event.y - touchDownY
                    // 竖向拖动交给 ScrollView；只有明显以横向为主的手势才触发
                    // 左滑推迟/右滑关闭，避免小屏滚动时误触。
                    if (abs(dx) >= minimumDistance && abs(dx) > abs(dy) * 1.5f) {
                        if (dx < 0) {
                            snoozeReminder(ReminderPresentationPolicy.DEFAULT_SNOOZE_MINUTES)
                        } else {
                            dismissReminder()
                        }
                        true
                    } else {
                        false
                    }
                }

                MotionEvent.ACTION_CANCEL -> {
                    touchDownX = event.x
                    touchDownY = event.y
                    false
                }

                else -> false
            }
        }
        root.setOnClickListener { session?.let { openTask(it) } }
    }

    private fun setupButtons() {
        findViewById<Button>(R.id.reminder_snooze).setOnClickListener {
            if (session != null) showSnoozeChoices()
        }
        findViewById<Button>(R.id.reminder_open).setOnClickListener {
            session?.let { openTask(it) }
        }
        findViewById<Button>(R.id.reminder_dismiss).setOnClickListener {
            dismissReminder()
        }
    }

    private fun showSnoozeChoices() {
        dismissActiveDialog()
        val labels = ReminderPresentationPolicy.SNOOZE_OPTIONS_MINUTES
            .map { minutes -> snoozeLabel(minutes) }
            .toMutableList()
        labels += getString(R.string.reminder_snooze_custom)
        val dialog = MaterialAlertDialogBuilder(this, R.style.Theme_WooTodo_FullScreenReminder_Dialog)
            .setTitle(R.string.reminder_snooze_title)
            .setItems(labels.toTypedArray()) { _, index ->
                if (index < ReminderPresentationPolicy.SNOOZE_OPTIONS_MINUTES.size) {
                    snoozeReminder(ReminderPresentationPolicy.SNOOZE_OPTIONS_MINUTES[index])
                } else {
                    showCustomSnoozeDialog()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        activeDialog = dialog
        dialog.show()
    }

    private fun showCustomSnoozeDialog() {
        dismissActiveDialog()
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.reminder_snooze_custom_hint)
            setText("15")
            setSelection(text.length)
        }
        val dialog = MaterialAlertDialogBuilder(this, R.style.Theme_WooTodo_FullScreenReminder_Dialog)
            .setTitle(R.string.reminder_snooze_custom_title)
            .setMessage(
                getString(
                    R.string.reminder_snooze_custom_message,
                    ReminderPresentationPolicy.MAX_SNOOZE_MINUTES,
                ),
            )
            .setView(input)
            .setPositiveButton(R.string.confirm, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val minutes = input.text.toString().toIntOrNull()
                if (minutes == null ||
                    !ReminderPresentationPolicy.isValidSnoozeMinutes(minutes)
                ) {
                    input.error = getString(
                        R.string.reminder_snooze_custom_invalid,
                        ReminderPresentationPolicy.MAX_SNOOZE_MINUTES,
                    )
                } else {
                    dialog.dismiss()
                    snoozeReminder(minutes)
                }
            }
        }
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        activeDialog = dialog
        dialog.show()
    }

    private fun dismissActiveDialog() {
        val dialog = activeDialog
        activeDialog = null
        dialog?.dismiss()
    }

    private fun snoozeLabel(minutes: Int): String = when (minutes) {
        60 -> getString(R.string.reminder_snooze_one_hour)
        180 -> getString(R.string.reminder_snooze_three_hours)
        else -> getString(R.string.reminder_snooze_minutes, minutes)
    }

    private fun snoozeReminder(minutes: Int) {
        if (actionInProgress) return
        val current = session ?: return
        actionInProgress = true
        when (val result = TaskReminderSessionStore(this).snooze(
            token = current.token,
            minutes = minutes,
            now = Instant.now(),
        )) {
            is ReminderSnoozeResult.Snoozed -> {
                NotificationHelper.cancelTaskReminder(this, result.session)
                TaskReminderSnoozeScheduler.schedule(this, result.session)
                finishReminder()
            }

            is ReminderSnoozeResult.AlreadySnoozed -> {
                NotificationHelper.cancelTaskReminder(this, result.session)
                TaskReminderSnoozeScheduler.schedule(this, result.session)
                finishReminder()
            }

            ReminderSnoozeResult.Missing,
            ReminderSnoozeResult.Invalid,
            -> {
                actionInProgress = false
                dismissReminder()
            }
        }
    }

    private fun openTask(current: ReminderSession, resolvedTaskId: String? = null) {
        if (actionInProgress) return
        actionInProgress = true
        dismissSession(current)
        val openTaskId = resolvedTaskId ?: current.openTaskId
        val intent = if (openTaskId.isNullOrBlank()) {
            Intent(this, MainActivity::class.java)
        } else {
            Intent(this, EditTaskActivity::class.java).apply {
                putExtra(EditTaskActivity.EXTRA_TASK_ID, openTaskId)
            }
        }
        startActivity(intent)
        finishReminder()
    }

    private fun dismissReminder() {
        if (actionInProgress) return
        actionInProgress = true
        session?.let { dismissSession(it) }
        finishReminder()
    }

    private fun dismissSession(current: ReminderSession) {
        TaskReminderSessionStore(this).dismiss(current.token)
        TaskReminderSnoozeScheduler.cancel(this, current.token)
        NotificationHelper.cancelTaskReminder(this, current)
    }

    private fun finishReminder() {
        pendingAlertMode = null
        alertConsumed = true
        dismissActiveDialog()
        alertPlayer.stop()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        finish()
    }

    companion object {
        const val EXTRA_TOKEN = "task_reminder_fullscreen_token"
        const val EXTRA_OPEN_TASK = "task_reminder_fullscreen_open_task"
        const val EXTRA_SNOOZE_ONLY = "task_reminder_fullscreen_snooze_only"
        private const val KEY_TOKEN = "task_reminder_fullscreen_saved_token"
        private const val SCREEN_ON_TIMEOUT_MILLIS = 5 * 60 * 1000L
    }
}
