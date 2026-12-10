package com.wootodo.sync

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.wootodo.data.TaskDatabase
import com.wootodo.data.TaskEntity
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskScheduleRules
import com.wootodo.domain.TaskStatus
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

class SQLiteBackupDatabase(private val database: TaskDatabase) : BackupDatabase {
    @Synchronized
    override fun readState(): BackupDatabaseState = readState(database.readableDatabase)

    @Synchronized
    override fun readTaskSnapshot(): BackupTaskSnapshot {
        val sqlite = database.readableDatabase
        sqlite.beginTransaction()
        return try {
            val snapshot = readTaskSnapshot(sqlite)
            sqlite.setTransactionSuccessful()
            snapshot
        } finally {
            sqlite.endTransaction()
        }
    }

    @Synchronized
    override fun <T> inTransaction(block: (BackupRestoreTransaction) -> T): T {
        val sqlite = database.writableDatabase
        sqlite.beginTransaction()
        return try {
            val result = block(SQLiteTransaction(sqlite))
            sqlite.setTransactionSuccessful()
            result
        } finally {
            sqlite.endTransaction()
        }
    }

    private class SQLiteTransaction(
        private val sqlite: SQLiteDatabase,
    ) : BackupRestoreTransaction {
        override fun readState(): BackupDatabaseState = readState(sqlite)

        override fun insertTask(task: TaskInstancePayload) {
            val normalized = task.withCanonicalEntityId()
            check(!hasDeletionBarrier(sqlite, normalized.id)) {
                "已删除任务不能以相同 ID 恢复"
            }
            val entity = normalized.toTaskEntity()
            sqlite.insertOrThrow(TABLE_TASKS, null, entity.toContentValues())
        }

        override fun insertTombstone(tombstone: TombstonePayload) {
            val normalized = tombstone.withCanonicalEntityId()
            check(!hasTask(sqlite, normalized.id)) {
                "同一备份不能同时包含相同 ID 的任务和删除记录"
            }
            val values = ContentValues(2).apply {
                put("entity_id", normalized.id)
                put("deleted_at", normalized.deletedAt)
            }
            sqlite.insertOrThrow(TABLE_DEFERRED_DELETIONS, null, values)
        }

        override fun bindIdentityAndCreateBaseline(credentials: SyncCredentials) {
            credentials.validate()
            val identity = ContentValues(2).apply {
                put("vault_id", credentials.vaultId)
                put("device_id", credentials.deviceId)
            }
            check(
                sqlite.update(
                    TABLE_SYNC_STATE,
                    identity,
                    "id = 1 AND vault_id = '' AND device_id = ''",
                    null,
                ) == 1,
            ) { "恢复期间本地同步身份发生变化" }

            sqlite.query(
                TABLE_TASKS,
                null,
                null,
                null,
                null,
                null,
                "created_at ASC, id ASC",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    SQLiteLocalMutationRecorder.recordTask(
                        sqlite,
                        cursor.toTaskEntity(),
                        SyncOperationKind.UPSERT,
                    )
                }
            }
            val deferredDeletions = sqlite.query(
                TABLE_DEFERRED_DELETIONS,
                arrayOf("entity_id", "deleted_at"),
                null,
                null,
                null,
                null,
                "deleted_at ASC, entity_id ASC",
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(cursor.getString(0) to cursor.getLong(1))
                    }
                }
            }
            deferredDeletions.forEach { (entityId, deletedAt) ->
                SQLiteLocalMutationRecorder.recordDeletion(sqlite, entityId, deletedAt)
            }
        }
    }
}

private fun readTaskSnapshot(sqlite: SQLiteDatabase): BackupTaskSnapshot = BackupTaskSnapshot(
    state = readState(sqlite),
    tasks = sqlite.query(
        TABLE_TASKS,
        null,
        null,
        null,
        null,
        null,
        "created_at ASC, id ASC",
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(cursor.toTaskEntity().toWirePayload())
        }
    },
    tombstones = readTombstones(sqlite),
)

private fun readTombstones(sqlite: SQLiteDatabase): List<TombstonePayload> = sqlite.rawQuery(
    """
    SELECT LOWER(entity_id) AS entity_id, MAX(deleted_at) AS deleted_at
    FROM (
        SELECT entity_id, deleted_at FROM sync_tombstones
        UNION ALL
        SELECT entity_id, deleted_at FROM sync_deferred_deletions
    )
    GROUP BY LOWER(entity_id)
    ORDER BY deleted_at ASC, entity_id ASC
    """.trimIndent(),
    null,
).use { cursor ->
    buildList {
        while (cursor.moveToNext()) {
            add(TombstonePayload(id = cursor.getString(0), deletedAt = cursor.getLong(1)))
        }
    }
}

private fun hasTask(sqlite: SQLiteDatabase, entityId: String): Boolean = sqlite.rawQuery(
    "SELECT 1 FROM tasks WHERE id = ? COLLATE NOCASE LIMIT 1",
    arrayOf(canonicalEntityId(entityId)),
).use(Cursor::moveToFirst)

private fun hasDeletionBarrier(sqlite: SQLiteDatabase, entityId: String): Boolean = sqlite.rawQuery(
    """
    SELECT 1 FROM sync_entity_versions
    WHERE entity_id = ? COLLATE NOCASE AND is_tombstone = 1
    UNION ALL
    SELECT 1 FROM sync_tombstones
    WHERE entity_id = ? COLLATE NOCASE
    UNION ALL
    SELECT 1 FROM sync_deferred_deletions
    WHERE entity_id = ? COLLATE NOCASE
    LIMIT 1
    """.trimIndent(),
    canonicalEntityId(entityId).let { arrayOf(it, it, it) },
).use(Cursor::moveToFirst)

private fun readState(sqlite: SQLiteDatabase): BackupDatabaseState = sqlite.rawQuery(
    """
    SELECT
        cursor,
        lamport,
        vault_id,
        device_id,
        (SELECT COUNT(*) FROM tasks),
        (SELECT COUNT(*) FROM sync_outbox),
        (SELECT COUNT(*) FROM sync_entity_versions),
        (SELECT COUNT(*) FROM sync_tombstones) +
            (SELECT COUNT(*) FROM sync_deferred_deletions),
        (SELECT COUNT(*) FROM sync_applied_operations)
    FROM sync_state
    WHERE id = 1
    """.trimIndent(),
    null,
).use { cursor ->
    check(cursor.moveToFirst()) { "同步状态未初始化" }
    BackupDatabaseState(
        cursor = cursor.getLong(0),
        lamport = cursor.getLong(1),
        vaultId = cursor.getString(2),
        deviceId = cursor.getString(3),
        taskCount = cursor.getInt(4),
        outboxCount = cursor.getInt(5),
        entityVersionCount = cursor.getInt(6),
        tombstoneCount = cursor.getInt(7),
        appliedOperationCount = cursor.getInt(8),
    )
}

private fun TaskEntity.toContentValues(): ContentValues = ContentValues(20).apply {
    put("id", id)
    put("series_id", seriesId)
    put("title", title)
    put("time_type", if (TaskScheduleRules.isNewSchedule(scheduleVersion) || startDate != null || endDate != null) "day" else "someday")
    if (startDate == null) putNull("target_date") else put("target_date", startDate.toString())
    put("quest_line", categoryId)
    put("status", status.rawValue)
    put("recurrence", recurrence.rawValue)
    put("sort_order", sortOrder)
    put("created_at", createdAt)
    put("updated_at", updatedAt)
    if (settledAt == null) putNull("settled_at") else put("settled_at", settledAt)
    if (reminderTime == null) putNull("reminder_time") else put("reminder_time", reminderTime.toString())
    if (reminderDate == null) putNull("reminder_date") else put("reminder_date", reminderDate.toString())
    if (endDate == null) putNull("deadline_date") else put("deadline_date", endDate.toString())
    if (scheduleVersion == null) putNull("schedule_version") else put("schedule_version", scheduleVersion)
    put("repeat_every_days", repeatEveryDays)
    put("alarm_enabled", if (alarmEnabled) 1 else 0)
    if (repeatRule == null) putNull("repeat_rule") else put("repeat_rule", repeatRule)
    if (reminderMode == null) putNull("reminder_mode") else put("reminder_mode", reminderMode)
}

private fun Cursor.toTaskEntity(): TaskEntity {
    val start = getColumnIndexOrThrow("target_date").let { index ->
        if (isNull(index)) null else LocalDate.parse(getString(index))
    }
    val deadline = getColumnIndexOrThrow("deadline_date").let { index ->
        if (isNull(index)) null else LocalDate.parse(getString(index))
    }
    val timeType = getString(getColumnIndexOrThrow("time_type")).lowercase()
    val scheduleVersion = getColumnIndex("schedule_version").let { index ->
        if (index < 0 || isNull(index)) null else getInt(index)
    }
    val defaultEnd = when (timeType) {
        "day" -> start
        "week" -> start?.plusDays(6)
        "month" -> start?.let { YearMonth.from(it).atEndOfMonth() }
        else -> null
    }
    val end = if (TaskScheduleRules.isNewSchedule(scheduleVersion) && start != null) {
        deadline
    } else {
        when {
            start == null && deadline == null -> null
            start == null -> deadline
            deadline == null -> defaultEnd ?: start
            defaultEnd == null -> maxOf(start, deadline)
            else -> maxOf(defaultEnd, deadline)
        }
    }
    val effectiveStart = if (start == null && end != null) end else start
    val repeatEveryDays = getColumnIndex("repeat_every_days").let { index ->
        if (index < 0) TaskScheduleRules.DEFAULT_REPEAT_EVERY_DAYS else getInt(index)
    }
    val alarmEnabled = getColumnIndex("alarm_enabled").let { index ->
        index >= 0 && getInt(index) != 0
    }
    val repeatRule = getColumnIndex("repeat_rule").let { index ->
        if (index < 0 || isNull(index)) null else getString(index)
    }
    val reminderMode = getColumnIndex("reminder_mode").let { index ->
        if (index < 0 || isNull(index)) null else getString(index)
    }
    val parsedReminderDate = getColumnIndexOrThrow("reminder_date").let { index ->
        if (isNull(index)) null else LocalDate.parse(getString(index))
    }
    return TaskEntity(
        id = getString(getColumnIndexOrThrow("id")),
        seriesId = getString(getColumnIndexOrThrow("series_id")),
        title = getString(getColumnIndexOrThrow("title")),
        categoryId = getString(getColumnIndexOrThrow("quest_line")),
        startDate = effectiveStart,
        endDate = end,
        status = TaskStatus.fromRaw(getString(getColumnIndexOrThrow("status"))),
        sortOrder = getInt(getColumnIndexOrThrow("sort_order")),
        createdAt = getLong(getColumnIndexOrThrow("created_at")),
        updatedAt = getLong(getColumnIndexOrThrow("updated_at")),
        settledAt = getColumnIndexOrThrow("settled_at").let { index ->
            if (isNull(index)) null else getLong(index)
        },
        reminderDate = parsedReminderDate,
        reminderTime = getColumnIndexOrThrow("reminder_time").let { index ->
            if (isNull(index) || (effectiveStart == null && parsedReminderDate == null)) {
                null
            } else {
                LocalTime.parse(getString(index))
            }
        },
        recurrence = TaskRecurrence.fromRaw(getString(getColumnIndexOrThrow("recurrence"))),
        scheduleVersion = scheduleVersion,
        repeatEveryDays = repeatEveryDays,
        alarmEnabled = alarmEnabled,
        repeatRule = repeatRule,
        reminderMode = reminderMode,
    )
}

private const val TABLE_TASKS = "tasks"
private const val TABLE_SYNC_STATE = "sync_state"
private const val TABLE_DEFERRED_DELETIONS = "sync_deferred_deletions"
