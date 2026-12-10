package com.wootodo.reminder

import android.content.Context
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject

internal fun interface TaskReminderSessionListener {
    fun onSessionsChanged()
}

internal sealed interface ReminderSnoozeResult {
    data class Snoozed(val session: ReminderSession) : ReminderSnoozeResult
    data class AlreadySnoozed(val session: ReminderSession) : ReminderSnoozeResult
    data object Missing : ReminderSnoozeResult
    data object Invalid : ReminderSnoozeResult
}

/**
 * 通知会话的本机持久化。推迟时间只存在这里，AlarmManager 中只有短时闹钟，
 * 不引入常驻服务；重启后由 TaskReminderScheduler.scheduleAll 重新排程。
 */
internal class TaskReminderSessionStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        FILE_NAME,
        Context.MODE_PRIVATE,
    )

    fun all(): List<ReminderSession> = synchronized(lock) { read() }

    fun get(token: String): ReminderSession? = synchronized(lock) {
        read().firstOrNull { it.token == token }
    }

    fun put(session: ReminderSession) = synchronized(lock) {
        val sessions = read().filterNot { it.token == session.token } + session
        write(sessions)
    }

    fun snooze(token: String, minutes: Int, now: Instant): ReminderSnoozeResult =
        synchronized(lock) {
            if (!ReminderPresentationPolicy.isValidSnoozeMinutes(minutes)) {
                return@synchronized ReminderSnoozeResult.Invalid
            }
            val sessions = read()
            val existing = sessions.firstOrNull { it.token == token }
                ?: return@synchronized ReminderSnoozeResult.Missing
            if (ReminderSessionPolicy.isExpired(existing, now)) {
                return@synchronized ReminderSnoozeResult.Invalid
            }
            if (existing.isSnoozed) {
                return@synchronized ReminderSnoozeResult.AlreadySnoozed(existing)
            }
            val updated = ReminderSessionPolicy.snooze(existing, minutes, now)
                ?: return@synchronized ReminderSnoozeResult.Invalid
            write(sessions.filterNot { it.token == token } + updated)
            ReminderSnoozeResult.Snoozed(updated)
        }

    /** 只能由 SnoozeReceiver 调用；重复投递时第二次会得到 null。 */
    fun claimSnooze(
        token: String,
        expectedSnoozeUntilMillis: Long,
        now: Instant,
    ): ReminderSession? = synchronized(lock) {
        val sessions = read()
        val existing = sessions.firstOrNull { it.token == token } ?: return@synchronized null
        val updated = ReminderSessionPolicy.claimSnooze(
            existing,
            expectedSnoozeUntilMillis,
            now,
        ) ?: return@synchronized null
        write(sessions.filterNot { it.token == token } + updated)
        updated
    }

    fun dismiss(token: String): ReminderSession? = synchronized(lock) {
        val sessions = read()
        val removed = sessions.firstOrNull { it.token == token } ?: return@synchronized null
        write(sessions.filterNot { it.token == token })
        removed
    }

    /**
     * 清理已经失效的会话并返回被移除项，供调用方撤通知/撤推迟闹钟。
     * 任务编辑、完成、放弃、删除或超过会话有效期时都不会留下幽灵通知。
     */
    fun reconcile(keep: (ReminderSession) -> Boolean): List<ReminderSession> =
        synchronized(lock) {
            val sessions = read()
            val kept = sessions.filter(keep)
            if (kept.size == sessions.size) return@synchronized emptyList()
            write(kept)
            sessions.filterNot { it.token in kept.mapTo(mutableSetOf()) { item -> item.token } }
        }

    private fun read(): List<ReminderSession> {
        val raw = preferences.getString(KEY_SESSIONS, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optJSONObject(index) ?: continue
                runCatching { value.toSession() }.getOrNull()?.let(::add)
            }
        }
    }

    private fun write(sessions: List<ReminderSession>) {
        val array = JSONArray()
        sessions.forEach { array.put(it.toJson()) }
        preferences.edit().putString(KEY_SESSIONS, array.toString()).commit()
        // 前台提醒借此立即停音并退出，不依赖 1 秒轮询。监听器只做转发，
        // 需要读 store 时必须异步，避免在写锁内长时间阻塞。
        listeners.forEach { listener ->
            runCatching { listener.onSessionsChanged() }
        }
    }

    private fun ReminderSession.toJson(): JSONObject = JSONObject().apply {
        put("token", token)
        put("task_id", taskId)
        put("trigger_millis", triggerMillis)
        if (openTaskId == null) put("open_task_id", JSONObject.NULL) else {
            put("open_task_id", openTaskId)
        }
        put("task_updated_at", taskUpdatedAt)
        put("notification_id", notificationId)
        put("legacy_alarm", legacyAlarm)
        put("play_audio_in_activity", playAudioInActivity)
        put("state", state.name)
        put("valid_until_millis", validUntilMillis)
        if (snoozeUntilMillis == null) put("snooze_until_millis", JSONObject.NULL) else {
            put("snooze_until_millis", snoozeUntilMillis)
        }
        if (snoozeMinutes == null) put("snooze_minutes", JSONObject.NULL) else {
            put("snooze_minutes", snoozeMinutes)
        }
    }

    private fun JSONObject.toSession(): ReminderSession = ReminderSession(
        token = getString("token"),
        taskId = getString("task_id"),
        triggerMillis = getLong("trigger_millis"),
        openTaskId = if (isNull("open_task_id")) null else getString("open_task_id"),
        taskUpdatedAt = getLong("task_updated_at"),
        notificationId = getInt("notification_id"),
        legacyAlarm = optBoolean("legacy_alarm", false),
        playAudioInActivity = optBoolean("play_audio_in_activity", false),
        state = ReminderSessionState.valueOf(getString("state")),
        validUntilMillis = getLong("valid_until_millis"),
        snoozeUntilMillis = if (isNull("snooze_until_millis")) {
            null
        } else {
            getLong("snooze_until_millis")
        },
        snoozeMinutes = if (isNull("snooze_minutes")) null else getInt("snooze_minutes"),
    )

    companion object {
        fun addListener(listener: TaskReminderSessionListener) {
            listeners.addIfAbsent(listener)
        }

        fun removeListener(listener: TaskReminderSessionListener) {
            listeners.remove(listener)
        }

        private const val FILE_NAME = "task_reminder_sessions"
        private const val KEY_SESSIONS = "sessions"

        /** 进程内所有 store 实例共享；Activity 只需在生命周期内注册。 */
        private val listeners = CopyOnWriteArrayList<TaskReminderSessionListener>()

        /**
         * 同一进程内 receiver、全屏页和调度器会各自创建 store；
         * 进程级共享锁保证「读-改-写」不会互相覆盖推迟结果。
         */
        val lock = Any()
    }
}
