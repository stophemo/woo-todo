package com.wootodo.sync

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wootodo.data.SQLiteTaskStore
import com.wootodo.data.TaskDatabase
import com.wootodo.data.TaskEntity
import com.wootodo.domain.TaskRecurrence
import com.wootodo.domain.TaskStatus
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SQLiteBackupDatabaseInstrumentedTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private lateinit var database: TaskDatabase

    @Before
    fun setUp() {
        context.deleteDatabase(DATABASE_NAME)
        database = TaskDatabase(context)
        database.writableDatabase
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) database.close()
        context.deleteDatabase(DATABASE_NAME)
    }

    @Test
    fun `SQLite快照读取完整保留已结束任务历史`() = runBlocking {
        val original = taskEntity("task-snapshot-0001", TaskStatus.COMPLETED, 8_888)
        SQLiteTaskStore(database).insert(original)

        val snapshot = SQLiteBackupDatabase(database).readTaskSnapshot()
        val payload = snapshot.tasks.single()

        assertEquals(original.id, payload.id)
        assertEquals(original.seriesId, payload.seriesId)
        assertEquals(WireTaskState.COMPLETED, payload.state)
        assertEquals(original.settledAt, payload.settledAt)
        assertEquals(original.createdAt, payload.createdAt)
        assertEquals(original.updatedAt, payload.updatedAt)
    }

    @Test
    fun `备份快照与恢复保留无日期任务的显式提醒`() = runBlocking {
        val reminderDate = LocalDate.of(2026, 7, 22)
        val task = taskEntity("task-backup-reminder", TaskStatus.PENDING, null).copy(
            startDate = null,
            endDate = null,
            reminderDate = reminderDate,
            reminderTime = LocalTime.of(9, 30),
        )
        SQLiteTaskStore(database).insert(task)

        val backupDatabase = SQLiteBackupDatabase(database)
        val snapshot = backupDatabase.readTaskSnapshot()
        val payload = snapshot.tasks.single() as TaskInstancePayload
        assertEquals("2026-07-22", payload.reminderDate)
        assertEquals("09:30", payload.reminderTime)
        assertEquals(WireTimeType.SOMEDAY, payload.timeType)

        database.writableDatabase.delete("tasks", null, null)
        BackupRestoreCoordinator(backupDatabase, MemoryCredentialsStore())
            .restore(
                BackupSnapshot(
                    exportedAt = 20_000,
                    tasks = snapshot.tasks,
                    syncCredentials = null,
                ),
            )

        val restored = requireNotNull(SQLiteTaskStore(database).getById(task.id))
        assertEquals(reminderDate, restored.reminderDate)
        assertEquals(LocalTime.of(9, 30), restored.reminderTime)
        assertEquals(null, restored.startDate)
    }

    @Test
    fun `备份快照与恢复保留调度版本重复间隔和提醒开关`() = runBlocking {
        val reminderDate = LocalDate.of(2026, 7, 22)
        val task = taskEntity("task-backup-schedule-v2", TaskStatus.PENDING, null).copy(
            recurrence = TaskRecurrence.DAILY,
            scheduleVersion = 2,
            repeatEveryDays = 7,
            alarmEnabled = true,
            endDate = null,
            reminderDate = reminderDate,
            reminderTime = LocalTime.of(9, 30),
        )
        SQLiteTaskStore(database).insert(task)

        val backupDatabase = SQLiteBackupDatabase(database)
        val snapshot = backupDatabase.readTaskSnapshot()
        val payload = snapshot.tasks.single() as TaskInstancePayload
        assertEquals(2, payload.scheduleVersion)
        assertEquals(7, payload.repeatEveryDays)
        assertTrue(payload.alarmEnabled)
        assertEquals(WireRecurrence.REPEAT, payload.recurrence)
        assertEquals(null, payload.deadlineDate)
        assertEquals("2026-07-22", payload.reminderDate)
        assertEquals("09:30", payload.reminderTime)

        database.writableDatabase.delete("tasks", null, null)
        BackupRestoreCoordinator(backupDatabase, MemoryCredentialsStore())
            .restore(
                BackupSnapshot(
                    exportedAt = 20_000,
                    tasks = snapshot.tasks,
                    syncCredentials = null,
                ),
            )

        val restored = requireNotNull(SQLiteTaskStore(database).getById(task.id))
        assertEquals(TaskRecurrence.DAILY, restored.recurrence)
        assertEquals(2, restored.scheduleVersion)
        assertEquals(7, restored.repeatEveryDays)
        assertTrue(restored.alarmEnabled)
        assertEquals(null, restored.endDate)
        assertEquals(reminderDate, restored.reminderDate)
        assertEquals(LocalTime.of(9, 30), restored.reminderTime)
    }

    @Test
    fun `备份快照与恢复保留v3重复规则和提醒方式`() = runBlocking {
        val reminderDate = LocalDate.of(2026, 7, 22)
        val task = taskEntity("task-backup-schedule-v3", TaskStatus.PENDING, null).copy(
            recurrence = TaskRecurrence.DAILY,
            scheduleVersion = 3,
            repeatEveryDays = 1,
            alarmEnabled = false,
            endDate = null,
            reminderDate = reminderDate,
            reminderTime = LocalTime.of(9, 30),
            repeatRule = "CN_WORKDAY",
            reminderMode = "both",
        )
        SQLiteTaskStore(database).insert(task)

        val backupDatabase = SQLiteBackupDatabase(database)
        val snapshot = backupDatabase.readTaskSnapshot()
        val payload = snapshot.tasks.single() as TaskInstancePayload
        assertEquals(3, payload.scheduleVersion)
        assertEquals(1, payload.repeatEveryDays)
        assertFalse(payload.alarmEnabled)
        assertEquals(WireRecurrence.REPEAT, payload.recurrence)
        assertEquals(null, payload.deadlineDate)
        assertEquals("CN_WORKDAY", payload.repeatRule)
        assertEquals("both", payload.reminderMode)

        database.writableDatabase.delete("tasks", null, null)
        BackupRestoreCoordinator(backupDatabase, MemoryCredentialsStore())
            .restore(
                BackupSnapshot(
                    exportedAt = 20_000,
                    tasks = snapshot.tasks,
                    syncCredentials = null,
                ),
            )

        val restored = requireNotNull(SQLiteTaskStore(database).getById(task.id))
        assertEquals(TaskRecurrence.DAILY, restored.recurrence)
        assertEquals(3, restored.scheduleVersion)
        assertEquals(1, restored.repeatEveryDays)
        assertFalse(restored.alarmEnabled)
        assertEquals(null, restored.endDate)
        assertEquals("CN_WORKDAY", restored.repeatRule)
        assertEquals("both", restored.reminderMode)
    }

    @Test
    fun `空库恢复Worker备份只写任务且不绑定身份`() {
        val credentialsStore = MemoryCredentialsStore()
        val completed = taskPayload("task-restore-0001", WireTaskState.COMPLETED, 8_888)
        val passed = taskPayload("task-restore-0002", WireTaskState.PASS, 9_999)
        val deleted = TombstonePayload(id = "task-restore-deleted", deletedAt = 10_001)

        val result = BackupRestoreCoordinator(
            SQLiteBackupDatabase(database),
            credentialsStore,
        ).restore(
            BackupSnapshot(
                exportedAt = 20_000,
                tasks = listOf(completed, passed),
                syncCredentials = BackupSyncCredentials.from(credentials()),
                tombstones = listOf(deleted),
            ),
        )

        assertEquals(2, result.restoredTaskCount)
        assertFalse(result.syncCredentialsRestored)
        assertTrue(result.requiresRePairing)
        assertEquals(2, count("tasks"))
        assertEquals(0, count("sync_outbox"))
        assertEquals(0, count("sync_entity_versions"))
        assertEquals(0, count("sync_tombstones"))
        assertEquals(1, count("sync_deferred_deletions"))
        assertEquals("" to "", boundIdentity())
        assertEquals(0L, lamport())
        assertEquals(8_888L, settledAt(completed.id))
        assertEquals(9_999L, settledAt(passed.id))
        assertEquals(listOf(deleted), SQLiteBackupDatabase(database).readTaskSnapshot().tombstones)
        assertEquals(null, credentialsStore.load())
    }

    @Test
    fun `无身份恢复删除屏障后重启不复活且首次绑定转为正式tombstone`() = runBlocking {
        val deleted = TombstonePayload(id = "task-restored-barrier", deletedAt = 11_234)
        val backupDatabase = SQLiteBackupDatabase(database)
        val credentialsStore = MemoryCredentialsStore()

        BackupRestoreCoordinator(backupDatabase, credentialsStore).restore(
            BackupSnapshot(
                exportedAt = 20_000,
                tasks = emptyList(),
                syncCredentials = null,
                tombstones = listOf(deleted),
            ),
        )

        assertEquals(1, backupDatabase.readState().tombstoneCount)
        assertEquals(listOf(deleted), backupDatabase.readTaskSnapshot().tombstones)
        assertEquals(1, count("sync_deferred_deletions"))
        assertEquals(0, count("sync_tombstones"))
        assertThrows(BackupTransferException.ResidualSyncState::class.java) {
            BackupRestoreCoordinator(backupDatabase, credentialsStore).requireReady()
        }

        database.close()
        database = TaskDatabase(context)
        database.writableDatabase
        val reopenedTaskStore = SQLiteTaskStore(database)
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                reopenedTaskStore.insert(
                    taskEntity(deleted.id, TaskStatus.PENDING, settledAt = null),
                )
            }
        }
        assertEquals(0, count("tasks"))
        assertEquals(1, count("sync_deferred_deletions"))

        val credentials = credentials()
        val operation = SQLiteSyncStore(database, credentials).pendingOperations(50).single()

        assertEquals(SyncOperationKind.DELETE, operation.kind)
        assertEquals(deleted.id, operation.entityId)
        assertEquals(deleted, outboxPayload(deleted.id))
        assertEquals(0, count("sync_deferred_deletions"))
        assertEquals(1, count("sync_tombstones"))
        assertEquals(deleted.deletedAt, tombstoneDeletedAt(deleted.id))
        assertEquals(credentials.vaultId to credentials.deviceId, boundIdentity())

        SQLiteSyncStore(database, credentials)
        assertEquals(1, count("sync_outbox"))
        assertEquals(1, count("sync_tombstones"))
    }

    @Test
    fun `恢复中任一任务冲突会原子回滚全部任务`() {
        val duplicate = taskPayload("task-duplicate-01", WireTaskState.PENDING, null)

        assertThrows(SQLiteConstraintException::class.java) {
            BackupRestoreCoordinator(
                SQLiteBackupDatabase(database),
                MemoryCredentialsStore(),
            ).restore(
                BackupSnapshot(
                    exportedAt = 20_000,
                    tasks = listOf(duplicate, duplicate.copy(title = "重复 ID")),
                    syncCredentials = null,
                ),
            )
        }

        assertEquals(0, count("tasks"))
        assertEquals(0, count("sync_outbox"))
        assertEquals("" to "", boundIdentity())
        assertEquals(0L, lamport())
    }

    private fun taskEntity(id: String, status: TaskStatus, settledAt: Long?): TaskEntity =
        TaskEntity(
            id = id,
            seriesId = "series-$id",
            title = "SQLite 备份任务",
            categoryId = "main",
            startDate = LocalDate.of(2026, 7, 16),
            endDate = LocalDate.of(2026, 7, 16),
            status = status,
            sortOrder = 4,
            createdAt = 1_000,
            updatedAt = 2_000,
            settledAt = settledAt,
        )

    private fun taskPayload(
        id: String,
        state: WireTaskState,
        settledAt: Long?,
    ): TaskInstancePayload = TaskInstancePayload(
        id = id,
        seriesId = "series-$id",
        title = "SQLite 恢复任务",
        timeType = WireTimeType.DAY,
        periodStart = "2026-07-16",
        deadlineDate = "2026-07-16",
        timezone = WIRE_FIXED_TIMEZONE,
        questLine = "main",
        state = state,
        recurrence = WireRecurrence.ONCE,
        sortOrder = 4,
        createdAt = 1_000,
        updatedAt = 2_000,
        settledAt = settledAt,
    )

    private fun credentials(): SyncCredentials = SyncCredentials(
        endpoint = "https://sync.example.test",
        vaultId = "vault-backup-instrumented",
        deviceId = "device-backup-instrumented",
        deviceToken = Base64Url.encode(ByteArray(32) { 4 }),
        vaultKey = ByteArray(32) { (it + 2).toByte() },
    )

    private fun count(table: String): Int {
        assertTrue(table in COUNTABLE_TABLES)
        return database.readableDatabase.rawQuery("SELECT COUNT(*) FROM $table", null).use {
            assertTrue(it.moveToFirst())
            it.getInt(0)
        }
    }

    private fun settledAt(id: String): Long? = database.readableDatabase.rawQuery(
        "SELECT settled_at FROM tasks WHERE id = ?",
        arrayOf(id),
    ).use {
        if (!it.moveToFirst() || it.isNull(0)) null else it.getLong(0)
    }

    private fun boundIdentity(): Pair<String, String> = database.readableDatabase.rawQuery(
        "SELECT vault_id, device_id FROM sync_state WHERE id = 1",
        null,
    ).use {
        assertTrue(it.moveToFirst())
        it.getString(0) to it.getString(1)
    }

    private fun lamport(): Long = database.readableDatabase.rawQuery(
        "SELECT lamport FROM sync_state WHERE id = 1",
        null,
    ).use {
        assertTrue(it.moveToFirst())
        it.getLong(0)
    }

    private fun tombstoneDeletedAt(id: String): Long? = database.readableDatabase.rawQuery(
        "SELECT deleted_at FROM sync_tombstones WHERE entity_id = ?",
        arrayOf(id),
    ).use {
        if (it.moveToFirst()) it.getLong(0) else null
    }

    private fun outboxPayload(id: String): TaskWirePayload? = database.readableDatabase.rawQuery(
        "SELECT payload_json FROM sync_outbox WHERE entity_id = ?",
        arrayOf(id),
    ).use {
        if (it.moveToFirst()) SyncJsonCodec.decodeTaskPayload(it.getString(0)) else null
    }

    private class MemoryCredentialsStore : SyncCredentialsStore {
        private var credentials: SyncCredentials? = null

        override fun save(credentials: SyncCredentials) {
            this.credentials = SyncCredentials(
                endpoint = credentials.endpoint,
                vaultId = credentials.vaultId,
                deviceId = credentials.deviceId,
                deviceToken = credentials.deviceToken,
                vaultKey = credentials.vaultKey,
            )
        }

        override fun saveIfAbsent(credentials: SyncCredentials): Boolean {
            if (this.credentials != null) return false
            save(credentials)
            return true
        }

        override fun load(): SyncCredentials? = credentials

        override fun delete() {
            credentials = null
        }
    }

    private companion object {
        const val DATABASE_NAME = "woo-todo.db"
        val COUNTABLE_TABLES = setOf(
            "tasks",
            "sync_outbox",
            "sync_entity_versions",
            "sync_tombstones",
            "sync_deferred_deletions",
        )
    }
}
