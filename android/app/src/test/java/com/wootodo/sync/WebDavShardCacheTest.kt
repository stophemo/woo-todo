package com.wootodo.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavShardCacheTest {
    @Test
    fun `分片指纹不变时复用缓存变化时失效`() {
        val cache = WebDavShardCache()
        val key = "https://dav.example.com|personal-vault"
        val aaPaths = listOf(listOf("v1", "personal-vault", "ops", "aa", "aa1.json"))
        val bbPaths = listOf(listOf("v1", "personal-vault", "ops", "bb", "bb1.json"))

        assertTrue(cache.shouldFullScan(key, nowMillis = 0L))
        cache.finishScan(
            vaultKey = key,
            listed = mapOf(
                "aa" to WebDavShardCache.Entry("rev-1", aaPaths),
                "bb" to WebDavShardCache.Entry("rev-1", bbPaths),
            ),
            visible = setOf("aa", "bb"),
            fullScan = true,
            nowMillis = 0L,
        )

        assertFalse(cache.shouldFullScan(key, nowMillis = 1L))
        assertEquals(aaPaths, cache.cachedPaths(key, "aa", "rev-1"))
        assertNull(cache.cachedPaths(key, "aa", "rev-2"))

        // 新分片出现、旧分片消失后，只保留仍可见的缓存。
        cache.finishScan(
            vaultKey = key,
            listed = mapOf(
                "aa" to WebDavShardCache.Entry("rev-2", aaPaths),
            ),
            visible = setOf("aa", "cc"),
            fullScan = false,
            nowMillis = 1L,
        )
        assertEquals(aaPaths, cache.cachedPaths(key, "aa", "rev-2"))
        assertNull(cache.cachedPaths(key, "bb", "rev-1"))
    }

    @Test
    fun `超过全量扫描间隔后重新扫描`() {
        val cache = WebDavShardCache()
        val key = "vault"
        cache.finishScan(
            vaultKey = key,
            listed = emptyMap(),
            visible = emptySet(),
            fullScan = true,
            nowMillis = 1_000L,
        )

        assertFalse(
            cache.shouldFullScan(
                key,
                nowMillis = 1_000L + WebDavShardCache.FULL_SCAN_INTERVAL_MILLIS - 1,
            )
        )
        assertTrue(
            cache.shouldFullScan(
                key,
                nowMillis = 1_000L + WebDavShardCache.FULL_SCAN_INTERVAL_MILLIS,
            )
        )
    }
}
