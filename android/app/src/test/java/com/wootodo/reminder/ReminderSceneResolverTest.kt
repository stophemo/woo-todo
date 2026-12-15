package com.wootodo.reminder

import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderSceneResolverTest {
    private fun weather(
        kind: ReminderWeatherKind,
        isDay: Boolean,
        sunrise: String = "06:30",
        sunset: String = "18:00",
    ) = ReminderWeatherSnapshot(
        kind = kind,
        isDay = isDay,
        sunrise = LocalTime.parse(sunrise),
        sunset = LocalTime.parse(sunset),
        fetchedAtMillis = 1L,
    )

    @Test
    fun `早上八点下雪时选择雪景`() {
        val result = ReminderSceneResolver.resolveSmart(
            LocalDateTime.of(2026, 12, 16, 8, 0),
            weather(ReminderWeatherKind.SNOW, true, sunrise = "07:15", sunset = "17:00"),
        )
        assertEquals("snow", result.scene.key)
        assertTrue(result.isDay)
        assertTrue(result.isSmart)
    }

    @Test
    fun `日落时分的晴天选择落日余晖`() {
        val result = ReminderSceneResolver.resolveSmart(
            LocalDateTime.of(2026, 12, 16, 17, 20),
            weather(ReminderWeatherKind.CLEAR, true, sunrise = "07:15", sunset = "17:30"),
        )
        assertEquals("sunset", result.scene.key)
        assertTrue(result.isDay)
    }

    @Test
    fun `按天气选择雨雾云场景`() {
        val noon = LocalDateTime.of(2026, 7, 10, 12, 0)
        assertEquals(
            "rain",
            ReminderSceneResolver.resolveSmart(noon, weather(ReminderWeatherKind.RAIN, true)).scene.key,
        )
        assertEquals(
            "rain",
            ReminderSceneResolver.resolveSmart(noon, weather(ReminderWeatherKind.THUNDER, true)).scene.key,
        )
        assertEquals(
            "fog",
            ReminderSceneResolver.resolveSmart(noon, weather(ReminderWeatherKind.FOG, true)).scene.key,
        )
        assertEquals(
            "cloudy",
            ReminderSceneResolver.resolveSmart(noon, weather(ReminderWeatherKind.CLOUDY, true)).scene.key,
        )
    }

    @Test
    fun `晴天按时间与季节选择场景`() {
        val clearDay = weather(ReminderWeatherKind.CLEAR, true)
        assertEquals(
            "dawn",
            ReminderSceneResolver.resolveSmart(
                LocalDateTime.of(2026, 4, 10, 6, 50), clearDay,
            ).scene.key,
        )
        assertEquals(
            "spring",
            ReminderSceneResolver.resolveSmart(
                LocalDateTime.of(2026, 4, 10, 12, 0), clearDay,
            ).scene.key,
        )
        assertEquals(
            "autumn",
            ReminderSceneResolver.resolveSmart(
                LocalDateTime.of(2026, 10, 10, 15, 0), clearDay,
            ).scene.key,
        )
        val clearNight = weather(ReminderWeatherKind.CLEAR, false)
        assertEquals(
            "summer_night",
            ReminderSceneResolver.resolveSmart(
                LocalDateTime.of(2026, 7, 10, 23, 0), clearNight,
            ).scene.key,
        )
        assertEquals(
            "night",
            ReminderSceneResolver.resolveSmart(
                LocalDateTime.of(2026, 1, 10, 23, 0), clearNight,
            ).scene.key,
        )
    }

    @Test
    fun `没有天气数据时仍按时间与季节兜底`() {
        assertEquals(
            "clear_day",
            ReminderSceneResolver.resolveSmart(
                LocalDateTime.of(2026, 1, 10, 12, 0), null,
            ).scene.key,
        )
        val night = ReminderSceneResolver.resolveSmart(
            LocalDateTime.of(2026, 1, 10, 23, 0), null,
        )
        assertEquals("night", night.scene.key)
        assertFalse(night.isDay)
    }

    @Test
    fun `WMO 天气代码映射到情景天气类别`() {
        assertEquals(ReminderWeatherKind.CLEAR, ReminderWeatherRepository.kindFromWmoCode(0))
        assertEquals(ReminderWeatherKind.CLOUDY, ReminderWeatherRepository.kindFromWmoCode(3))
        assertEquals(ReminderWeatherKind.FOG, ReminderWeatherRepository.kindFromWmoCode(48))
        assertEquals(ReminderWeatherKind.RAIN, ReminderWeatherRepository.kindFromWmoCode(61))
        assertEquals(ReminderWeatherKind.SNOW, ReminderWeatherRepository.kindFromWmoCode(73))
        assertEquals(ReminderWeatherKind.SNOW, ReminderWeatherRepository.kindFromWmoCode(86))
        assertEquals(ReminderWeatherKind.THUNDER, ReminderWeatherRepository.kindFromWmoCode(95))
    }
}
