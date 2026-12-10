package com.wootodo.sync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SyncJsonCodecTest {
    @Test
    fun `同步body不携带vault和device且字段严格`() {
        val request = SyncRequest(
            cursor = 41,
            ack = 41,
            pullLimit = 100,
            push = listOf(
                SyncPushOperation(
                    opId = "op_01JZ7X0B8E6V5P4N3M2K",
                    entityId = "task_01JZ7WZX2WQ9A8B7C6D5",
                    kind = SyncOperationKind.UPSERT,
                    lamport = 12,
                    nonce = "AAECAwQFBgcICQoL",
                    ciphertext = "VGhpcy1pcy1hLXRlc3QtY2lwaGVydGV4dA",
                ),
            ),
        )

        val objectValue = JSONObject(SyncJsonCodec.encode(request))

        assertEquals(setOf("cursor", "ack", "pullLimit", "push"), objectValue.keys().asSequence().toSet())
        assertFalse(objectValue.has("vaultId"))
        assertFalse(objectValue.has("deviceId"))
    }

    @Test
    fun `成功响应忽略未知字段且缺少必需字段仍拒绝`() {
        val source = """
            {"ok":true,"data":{"push":{"received":0,"inserted":0,"duplicates":0},
            "pull":[],"cursor":0,"hasMore":false,"serverTime":1,"extra":true},
            "requestId":"req-1"}
        """.trimIndent()

        assertEquals(
            SyncData(SyncPushSummary(0, 0, 0), emptyList(), 0, hasMore = false, serverTime = 1),
            SyncJsonCodec.decodeSyncData(source),
        )

        val missingRequired = """
            {"ok":true,"data":{"push":{"received":0,"inserted":0,"duplicates":0},
            "pull":[],"cursor":0,"hasMore":false},"requestId":"req-1"}
        """.trimIndent()
        assertThrows(ProtocolJsonException::class.java) {
            SyncJsonCodec.decodeSyncData(missingRequired)
        }
    }

    @Test
    fun `含未知字段的拉取操作仍可正常解码`() {
        val source = """
            {"ok":true,"data":{"push":{"received":0,"inserted":0,"duplicates":0},
            "pull":[{"serverSeq":1,"opId":"op_01JZ7X0B8E6V5P4N3M2K",
            "deviceId":"device_01JZ7WZX2WQ9A8B7C6D5","entityId":"task_01JZ7WZX2WQ9A8B7C6D5",
            "kind":"upsert","lamport":12,"ciphertext":"VGhpcy1pcy1hLXRlc3QtY2lwaGVydGV4dA",
            "nonce":"AAECAwQFBgcICQoL","createdAt":123,"futureField":"any"}],
            "cursor":1,"hasMore":false,"serverTime":1},"requestId":"req-2"}
        """.trimIndent()

        val data = SyncJsonCodec.decodeSyncData(source)
        assertEquals(1, data.pull.size)
        assertEquals(1L, data.pull.single().serverSeq)
        assertEquals("op_01JZ7X0B8E6V5P4N3M2K", data.pull.single().opId)
    }

    @Test
    fun `任务payload覆盖实例快照与墓碑`() {
        val taskSource = """
            {
              "protocolVersion":1,"entityType":"task",
              "id":"550e8400-e29b-41d4-a716-446655440000",
              "seriesId":"550e8400-e29b-41d4-a716-446655440000",
              "title":"整理明日工作","timeType":"day","periodStart":"2026-07-16",
              "deadlineDate":"2026-07-20",
              "timezone":"Asia/Shanghai","questLine":"main","state":"pending",
              "recurrence":"repeat","sortOrder":0,"createdAt":1,"updatedAt":1,"settledAt":null
            }
        """.trimIndent()
        val payload = SyncJsonCodec.decodeTaskPayload(taskSource) as TaskInstancePayload

        assertEquals("550e8400-e29b-41d4-a716-446655440000", payload.seriesId)
        assertEquals("2026-07-16", payload.periodStart)
        assertEquals("2026-07-20", payload.deadlineDate)
        assertEquals(WireRecurrence.REPEAT, payload.recurrence)
        val encodedTask = SyncJsonCodec.encodeTaskPayload(payload)
        assertTrue(encodedTask.contains("\"entityType\":\"task\""))
        assertTrue(encodedTask.contains("\"deadlineDate\":\"2026-07-20\""))

        val legacyPayload = SyncJsonCodec.decodeTaskPayload(
            JSONObject(taskSource).apply { remove("deadlineDate") }.toString(),
        ) as TaskInstancePayload
        assertEquals(null, legacyPayload.deadlineDate)

        val tombstone = SyncJsonCodec.decodeTaskPayload(
            """{"protocolVersion":1,"entityType":"tombstone","id":"task_12345678","deletedAt":2}""",
        )
        assertTrue(tombstone is TombstonePayload)
    }

    @Test
    fun `重复间隔与提醒开关在协议中可选且严格校验`() {
        val base = TaskInstancePayload(
            id = "550e8400-e29b-41d4-a716-446655440000",
            seriesId = "550e8400-e29b-41d4-a716-446655440000",
            title = "每周复盘",
            timeType = WireTimeType.DAY,
            periodStart = "2026-07-16",
            deadlineDate = null,
            timezone = "Asia/Shanghai",
            questLine = "main",
            state = WireTaskState.PENDING,
            recurrence = WireRecurrence.REPEAT,
            sortOrder = 0,
            createdAt = 1,
            updatedAt = 1,
            settledAt = null,
            reminderDate = "2026-07-15",
            reminderTime = "09:00",
        )
        val upgraded = base.copy(
            scheduleVersion = 2,
            repeatEveryDays = 7,
            alarmEnabled = true,
        )

        val encoded = SyncJsonCodec.encodeTaskPayload(upgraded)
        val json = JSONObject(encoded)
        assertEquals(2, json.getInt("scheduleVersion"))
        assertEquals(7, json.getInt("repeatEveryDays"))
        assertEquals(true, json.getBoolean("alarmEnabled"))
        assertEquals(upgraded, SyncJsonCodec.decodeTaskPayload(encoded))

        val legacyJson = JSONObject(SyncJsonCodec.encodeTaskPayload(base))
        assertFalse(legacyJson.has("scheduleVersion"))
        assertFalse(legacyJson.has("repeatEveryDays"))
        assertFalse(legacyJson.has("alarmEnabled"))
        assertEquals(base, SyncJsonCodec.decodeTaskPayload(legacyJson.toString()))

        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(upgraded.copy(scheduleVersion = 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(upgraded.copy(repeatEveryDays = 2))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(upgraded.copy(recurrence = WireRecurrence.ONCE))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(upgraded.copy(alarmEnabled = true, reminderTime = null))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(
                upgraded.copy(
                    timeType = WireTimeType.SOMEDAY,
                    periodStart = null,
                    deadlineDate = null,
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(upgraded.copy(deadlineDate = "2026-07-15"))
        }
    }

    @Test
    fun `v3重复规则与提醒方式在协议中可选且严格校验`() {
        val base = TaskInstancePayload(
            id = "550e8400-e29b-41d4-a716-446655440000",
            seriesId = "550e8400-e29b-41d4-a716-446655440000",
            title = "v3 工作日",
            timeType = WireTimeType.DAY,
            periodStart = "2026-07-16",
            deadlineDate = null,
            timezone = "Asia/Shanghai",
            questLine = "main",
            state = WireTaskState.PENDING,
            recurrence = WireRecurrence.REPEAT,
            sortOrder = 0,
            createdAt = 1,
            updatedAt = 1,
            settledAt = null,
            reminderDate = "2026-07-15",
            reminderTime = "09:00",
            scheduleVersion = 3,
            repeatEveryDays = 1,
            alarmEnabled = false,
            repeatRule = "CN_WORKDAY",
            reminderMode = "sound",
        )

        val encoded = SyncJsonCodec.encodeTaskPayload(base)
        val json = JSONObject(encoded)
        assertEquals(3, json.getInt("scheduleVersion"))
        assertFalse(json.has("repeatEveryDays"))
        assertFalse(json.has("alarmEnabled"))
        assertEquals("CN_WORKDAY", json.getString("repeatRule"))
        assertEquals("sound", json.getString("reminderMode"))
        assertEquals(base, SyncJsonCodec.decodeTaskPayload(encoded))

        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(base.copy(repeatRule = null))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(base.copy(recurrence = WireRecurrence.ONCE))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(base.copy(repeatEveryDays = 7))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(base.copy(alarmEnabled = true))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(base.copy(reminderTime = null))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(base.copy(repeatRule = "W:1:21"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(base.copy(repeatRule = " CN_WORKDAY"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(base.copy(repeatRule = "CN_WORKDAY "))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.encodeTaskPayload(base.copy(reminderMode = "loud"))
        }
        assertThrows(ProtocolJsonException::class.java) {
            SyncJsonCodec.decodeTaskPayload(JSONObject(encoded).remove("repeatRule").toString())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SyncJsonCodec.decodeTaskPayload(
                JSONObject(encoded).put("repeatRule", " CN_WORKDAY").toString(),
            )
        }
    }

    @Test
    fun `无日期任务payload保留显式提醒日期和时间`() {
        val payload = TaskInstancePayload(
            id = "550e8400-e29b-41d4-a716-446655440000",
            seriesId = "550e8400-e29b-41d4-a716-446655440000",
            title = "无日期提醒",
            timeType = WireTimeType.SOMEDAY,
            periodStart = null,
            timezone = "Asia/Shanghai",
            questLine = "main",
            state = WireTaskState.PENDING,
            recurrence = WireRecurrence.ONCE,
            sortOrder = 0,
            createdAt = 1,
            updatedAt = 1,
            settledAt = null,
            reminderDate = "2026-07-20",
            reminderTime = "09:30",
        )

        val encoded = SyncJsonCodec.encodeTaskPayload(payload)
        val json = JSONObject(encoded)
        assertEquals("2026-07-20", json.getString("reminderDate"))
        assertEquals("09:30", json.getString("reminderTime"))
        assertEquals(payload, SyncJsonCodec.decodeTaskPayload(encoded))

        val legacy = JSONObject(encoded)
            .put("reminderDate", JSONObject.NULL)
            .put("reminderTime", JSONObject.NULL)
        assertEquals(
            payload.copy(reminderDate = null, reminderTime = null),
            SyncJsonCodec.decodeTaskPayload(legacy.toString()),
        )
    }

    @Test
    fun `显式提醒日期必须与时间成对且无日期任务不能只有时间`() {
        val valid = JSONObject(
            SyncJsonCodec.encodeTaskPayload(
                TaskInstancePayload(
                    id = "550e8400-e29b-41d4-a716-446655440000",
                    seriesId = "550e8400-e29b-41d4-a716-446655440000",
                    title = "提醒校验",
                    timeType = WireTimeType.SOMEDAY,
                    periodStart = null,
                    timezone = "Asia/Shanghai",
                    questLine = "main",
                    state = WireTaskState.PENDING,
                    recurrence = WireRecurrence.ONCE,
                    sortOrder = 0,
                    createdAt = 1,
                    updatedAt = 1,
                    settledAt = null,
                    reminderDate = "2026-07-20",
                    reminderTime = "09:30",
                ),
            ),
        )

        assertThrows(Exception::class.java) {
            SyncJsonCodec.decodeTaskPayload(JSONObject(valid.toString()).remove("reminderTime").toString())
        }
        assertThrows(Exception::class.java) {
            SyncJsonCodec.decodeTaskPayload(JSONObject(valid.toString()).remove("reminderDate").toString())
        }
        assertThrows(Exception::class.java) {
            SyncJsonCodec.decodeTaskPayload(
                JSONObject(valid.toString()).put("reminderDate", "2026-02-30").toString(),
            )
        }
    }

    @Test
    fun `自定义分类和日期范围payload字段正确`() {
        val ranged = TaskInstancePayload(
            id = "550e8400-e29b-41d4-a716-446655440000",
            seriesId = "550e8400-e29b-41d4-a716-446655440000",
            title = "工作范围",
            timeType = WireTimeType.DAY,
            periodStart = "2026-07-15",
            deadlineDate = "2026-07-20",
            timezone = "Asia/Shanghai",
            questLine = "work",
            state = WireTaskState.PENDING,
            recurrence = WireRecurrence.ONCE,
            sortOrder = 0,
            createdAt = 1,
            updatedAt = 1,
            settledAt = null,
        )
        val rangedJson = JSONObject(SyncJsonCodec.encodeTaskPayload(ranged))
        assertEquals("day", rangedJson.getString("timeType"))
        assertEquals("2026-07-15", rangedJson.getString("periodStart"))
        assertEquals("2026-07-20", rangedJson.getString("deadlineDate"))
        assertEquals("work", rangedJson.getString("questLine"))
        assertEquals(ranged, SyncJsonCodec.decodeTaskPayload(rangedJson.toString()))

        val undated = ranged.copy(
            timeType = WireTimeType.SOMEDAY,
            periodStart = null,
            deadlineDate = null,
            reminderTime = null,
        )
        val undatedJson = JSONObject(SyncJsonCodec.encodeTaskPayload(undated))
        assertEquals("someday", undatedJson.getString("timeType"))
        assertTrue(undatedJson.isNull("periodStart"))
        assertFalse(undatedJson.has("deadlineDate"))
        assertEquals(undated, SyncJsonCodec.decodeTaskPayload(undatedJson.toString()))
    }

    @Test
    fun `非法分类标识被拒绝`() {
        val valid = JSONObject(
            SyncJsonCodec.encodeTaskPayload(
                TaskInstancePayload(
                    id = "550e8400-e29b-41d4-a716-446655440000",
                    seriesId = "550e8400-e29b-41d4-a716-446655440000",
                    title = "分类",
                    timeType = WireTimeType.SOMEDAY,
                    periodStart = null,
                    timezone = "Asia/Shanghai",
                    questLine = "work",
                    state = WireTaskState.PENDING,
                    recurrence = WireRecurrence.ONCE,
                    sortOrder = 0,
                    createdAt = 1,
                    updatedAt = 1,
                    settledAt = null,
                ),
            ),
        )
        listOf("Work", "work space", "", "工作").forEach { invalid ->
            assertThrows(Exception::class.java) {
                SyncJsonCodec.decodeTaskPayload(
                    JSONObject(valid.toString()).put("questLine", invalid).toString(),
                )
            }
        }
    }

    @Test
    fun `显示配置payload严格编解码并携带questLines`() {
        val payload = DisplayConfigurationPayload(
            headerTemplate = "{dateLong} {weekdayEn}",
            subtitleTemplate = "已走过 {elapsedMonthsDays}，距截止 {deadlineMonthsDays}",
            startDate = "2020-01-01",
            deadlineDate = "2026-12-31",
            questLines = listOf(
                QuestLineDefinition("inbox", "未分类", 0),
                QuestLineDefinition("work", "工作", 1),
            ),
        )

        val encoded = SyncJsonCodec.encodeTaskPayload(payload)
        val objectValue = JSONObject(encoded)

        assertEquals(
            setOf(
                "protocolVersion", "entityType", "id", "headerTemplate",
                "subtitleTemplate", "startDate", "deadlineDate", "questLines",
            ),
            objectValue.keys().asSequence().toSet(),
        )
        assertEquals(payload, SyncJsonCodec.decodeTaskPayload(encoded))

        val withoutCategories = DisplayConfigurationPayload(
            headerTemplate = "",
            subtitleTemplate = "",
            startDate = "2000-01-01",
            deadlineDate = "2000-01-01",
        )
        val legacy = JSONObject(SyncJsonCodec.encodeTaskPayload(withoutCategories))
        assertFalse(legacy.has("questLines"))
        assertEquals(
            withoutCategories,
            SyncJsonCodec.decodeTaskPayload(legacy.toString()),
        )
    }

    @Test
    fun `显示配置questLines拒绝重复和超限`() {
        fun payload(categories: List<QuestLineDefinition>) = DisplayConfigurationPayload(
            headerTemplate = "",
            subtitleTemplate = "",
            startDate = "2000-01-01",
            deadlineDate = "2000-01-01",
            questLines = categories,
        )
        val valid = JSONObject(
            SyncJsonCodec.encodeTaskPayload(
                payload(listOf(QuestLineDefinition("inbox", "未分类", 0))),
            ),
        )
        val invalid = listOf(
            payload(
                listOf(
                    QuestLineDefinition("inbox", "未分类", 0),
                    QuestLineDefinition("inbox", "重复", 1),
                ),
            ),
            payload(
                listOf(
                    QuestLineDefinition("inbox", "未分类", 0),
                    QuestLineDefinition("work", "工作", 0),
                ),
            ),
            payload(listOf(QuestLineDefinition("inbox", "", 0))),
            payload((0 until 201).map { QuestLineDefinition("c$it", "分类$it", it) }),
        )
        invalid.forEach { value ->
            assertThrows(Exception::class.java) {
                SyncJsonCodec.decodeTaskPayload(
                    JSONObject(SyncJsonCodec.encodeTaskPayload(payload(value.questLines))
                        .let { if (value.questLines.isEmpty()) it else it })
                        .toString(),
                )
            }
        }
        val nine = JSONObject(
            SyncJsonCodec.encodeTaskPayload(
                payload((0 until 9).map { QuestLineDefinition("c$it", "分类$it", it) }),
            ),
        )
        assertTrue(SyncJsonCodec.decodeTaskPayload(nine.toString()) is DisplayConfigurationPayload)
        assertTrue(SyncJsonCodec.decodeTaskPayload(valid.toString()) is DisplayConfigurationPayload)
    }

    @Test
    fun `显示配置payload拒绝非法值`() {
        val valid = JSONObject(
            SyncJsonCodec.encodeTaskPayload(
                DisplayConfigurationPayload(
                    headerTemplate = "{dateLong} {weekdayEn}",
                    subtitleTemplate = "已走过 {elapsedMonthsDays}",
                    startDate = "2020-01-01",
                    deadlineDate = "2026-12-31",
                ),
            ),
        )
        val invalidPayloads = listOf(
            JSONObject(valid.toString()).put("id", "display.today.other"),
            JSONObject(valid.toString()).put("headerTemplate", "标".repeat(81)),
            JSONObject(valid.toString()).put("subtitleTemplate", "题".repeat(161)),
            JSONObject(valid.toString()).put("subtitleTemplate", "第一行\n第二行"),
            JSONObject(valid.toString()).put("headerTemplate", "第一行\u2028第二行"),
            JSONObject(valid.toString()).put("deadlineDate", "2026-02-30"),
            JSONObject(valid.toString()).apply { remove("startDate") },
            // 未知字段按向前兼容策略忽略，不在此处断言拒绝；见“成功响应忽略未知字段”用例。
        )

        invalidPayloads.forEach { invalid ->
            assertThrows(Exception::class.java) {
                SyncJsonCodec.decodeTaskPayload(invalid.toString())
            }
        }
    }

    @Test
    fun `共享Wire v1边界正反例在Kotlin中严格一致`() {
        val source = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("task-validation-cases.json"),
        ) { "缺少共享 Wire v1 校验 fixture" }
            .bufferedReader()
            .use { it.readText() }
        val root = JSONObject(source)
        val valid = root.getJSONArray("valid")
        val invalid = root.getJSONArray("invalid")
        assertTrue(valid.length() >= 4)
        assertTrue(invalid.length() >= 10)

        repeat(valid.length()) { index ->
            val testCase = valid.getJSONObject(index)
            val name = testCase.getString("name")
            try {
                SyncJsonCodec.decodeTaskPayload(testCase.getJSONObject("payload").toString())
            } catch (error: Exception) {
                fail("有效 fixture 被拒绝：$name，${error.message}")
            }
        }

        repeat(invalid.length()) { index ->
            val testCase = invalid.getJSONObject(index)
            val name = testCase.getString("name")
            val accepted = runCatching {
                SyncJsonCodec.decodeTaskPayload(testCase.getJSONObject("payload").toString())
            }.isSuccess
            if (accepted) fail("无效 fixture 未被拒绝：$name")
        }
    }
}
