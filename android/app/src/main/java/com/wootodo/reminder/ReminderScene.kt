package com.wootodo.reminder

import android.content.Context
import com.wootodo.R
import com.wootodo.domain.TaskDateRules
import java.time.LocalDateTime
import java.time.LocalTime

enum class SceneEffect { STARS, SNOW, RAIN, CLOUDS, PETALS, LEAVES, FIREFLIES, MIST, SUN_HAZE }

enum class SceneCelestial { SUN, MOON, NONE, AUTO }

/** 一套全屏提醒的视觉情景：背景渐变、光晕、主色、时钟字体与动态效果。 */
data class ReminderScene(
    val key: String,
    val titleRes: Int,
    val descriptionRes: Int,
    val skyTop: Int,
    val skyMid: Int,
    val skyBottom: Int,
    val glowColor: Int,
    val accentColor: Int,
    val onAccentColor: Int,
    val dismissColor: Int,
    val clockColor: Int,
    val clockFontFamily: String,
    val effects: List<SceneEffect>,
    val celestial: SceneCelestial,
    val swatchStart: Int,
    val swatchEnd: Int,
)

data class ReminderSceneSelection(
    val scene: ReminderScene,
    val isDay: Boolean,
    val isSmart: Boolean,
)

object ReminderSceneCatalog {
    val DAWN = ReminderScene(
        key = "dawn",
        titleRes = R.string.reminder_scene_dawn,
        descriptionRes = R.string.reminder_scene_dawn_desc,
        skyTop = 0xFF171A32.toInt(),
        skyMid = 0xFF3A3356.toInt(),
        skyBottom = 0xFF141522.toInt(),
        glowColor = 0xFFE7968B.toInt(),
        accentColor = 0xFFF1B8C0.toInt(),
        onAccentColor = 0xFF241820.toInt(),
        dismissColor = 0xFFFF9F8A.toInt(),
        clockColor = 0xFFFFF5F2.toInt(),
        clockFontFamily = "serif",
        effects = listOf(SceneEffect.MIST, SceneEffect.CLOUDS, SceneEffect.SUN_HAZE),
        celestial = SceneCelestial.SUN,
        swatchStart = 0xFF171A32.toInt(),
        swatchEnd = 0xFFE7968B.toInt(),
    )
    val CLEAR_DAY = ReminderScene(
        key = "clear_day",
        titleRes = R.string.reminder_scene_clear_day,
        descriptionRes = R.string.reminder_scene_clear_day_desc,
        skyTop = 0xFF0C2639.toInt(),
        skyMid = 0xFF1B4C68.toInt(),
        skyBottom = 0xFF0B1D2A.toInt(),
        glowColor = 0xFFFFE1A6.toInt(),
        accentColor = 0xFFFFE0A3.toInt(),
        onAccentColor = 0xFF1F1608.toInt(),
        dismissColor = 0xFFFF9F7A.toInt(),
        clockColor = 0xFFFFFDF6.toInt(),
        clockFontFamily = "sans-serif-light",
        effects = listOf(SceneEffect.CLOUDS, SceneEffect.SUN_HAZE),
        celestial = SceneCelestial.SUN,
        swatchStart = 0xFF0C2639.toInt(),
        swatchEnd = 0xFFFFE1A6.toInt(),
    )
    val SPRING = ReminderScene(
        key = "spring",
        titleRes = R.string.reminder_scene_spring,
        descriptionRes = R.string.reminder_scene_spring_desc,
        skyTop = 0xFF241729.toInt(),
        skyMid = 0xFF56364F.toInt(),
        skyBottom = 0xFF1A1019.toInt(),
        glowColor = 0xFFFFC0D0.toInt(),
        accentColor = 0xFFFFC2D1.toInt(),
        onAccentColor = 0xFF2A1420.toInt(),
        dismissColor = 0xFFFF9E8E.toInt(),
        clockColor = 0xFFFFF7FA.toInt(),
        clockFontFamily = "serif",
        effects = listOf(SceneEffect.PETALS, SceneEffect.CLOUDS, SceneEffect.SUN_HAZE),
        celestial = SceneCelestial.SUN,
        swatchStart = 0xFF241729.toInt(),
        swatchEnd = 0xFFFFC0D0.toInt(),
    )
    val SUMMER_NIGHT = ReminderScene(
        key = "summer_night",
        titleRes = R.string.reminder_scene_summer_night,
        descriptionRes = R.string.reminder_scene_summer_night_desc,
        skyTop = 0xFF051417.toInt(),
        skyMid = 0xFF0E2E35.toInt(),
        skyBottom = 0xFF041012.toInt(),
        glowColor = 0xFF7FE0C0.toInt(),
        accentColor = 0xFF9FE8D2.toInt(),
        onAccentColor = 0xFF08201C.toInt(),
        dismissColor = 0xFFFFB199.toInt(),
        clockColor = 0xFFF3FBF8.toInt(),
        clockFontFamily = "sans-serif-thin",
        effects = listOf(SceneEffect.STARS, SceneEffect.FIREFLIES),
        celestial = SceneCelestial.MOON,
        swatchStart = 0xFF051417.toInt(),
        swatchEnd = 0xFF7FE0C0.toInt(),
    )
    val AUTUMN = ReminderScene(
        key = "autumn",
        titleRes = R.string.reminder_scene_autumn,
        descriptionRes = R.string.reminder_scene_autumn_desc,
        skyTop = 0xFF21130E.toInt(),
        skyMid = 0xFF532B1B.toInt(),
        skyBottom = 0xFF160D09.toInt(),
        glowColor = 0xFFFFB168.toInt(),
        accentColor = 0xFFFFC48A.toInt(),
        onAccentColor = 0xFF2A1808.toInt(),
        dismissColor = 0xFFFF9A7A.toInt(),
        clockColor = 0xFFFFF7EE.toInt(),
        clockFontFamily = "serif",
        effects = listOf(SceneEffect.LEAVES, SceneEffect.CLOUDS, SceneEffect.SUN_HAZE),
        celestial = SceneCelestial.SUN,
        swatchStart = 0xFF21130E.toInt(),
        swatchEnd = 0xFFFFB168.toInt(),
    )
    val SUNSET = ReminderScene(
        key = "sunset",
        titleRes = R.string.reminder_scene_sunset,
        descriptionRes = R.string.reminder_scene_sunset_desc,
        skyTop = 0xFF1E122A.toInt(),
        skyMid = 0xFF592A38.toInt(),
        skyBottom = 0xFF1A0E15.toInt(),
        glowColor = 0xFFFF9E70.toInt(),
        accentColor = 0xFFFFB68A.toInt(),
        onAccentColor = 0xFF2A1A12.toInt(),
        dismissColor = 0xFFFF8A73.toInt(),
        clockColor = 0xFFFFF6EF.toInt(),
        clockFontFamily = "serif",
        effects = listOf(SceneEffect.CLOUDS, SceneEffect.SUN_HAZE),
        celestial = SceneCelestial.SUN,
        swatchStart = 0xFF1E122A.toInt(),
        swatchEnd = 0xFFFF9E70.toInt(),
    )
    val NIGHT = ReminderScene(
        key = "night",
        titleRes = R.string.reminder_scene_night,
        descriptionRes = R.string.reminder_scene_night_desc,
        skyTop = 0xFF040714.toInt(),
        skyMid = 0xFF0E1734.toInt(),
        skyBottom = 0xFF03050C.toInt(),
        glowColor = 0xFF8FA8FF.toInt(),
        accentColor = 0xFFB8C8FF.toInt(),
        onAccentColor = 0xFF0C1226.toInt(),
        dismissColor = 0xFFFF9A8A.toInt(),
        clockColor = 0xFFF4F6FF.toInt(),
        clockFontFamily = "sans-serif-light",
        effects = listOf(SceneEffect.STARS),
        celestial = SceneCelestial.MOON,
        swatchStart = 0xFF040714.toInt(),
        swatchEnd = 0xFF8FA8FF.toInt(),
    )
    val RAIN = ReminderScene(
        key = "rain",
        titleRes = R.string.reminder_scene_rain,
        descriptionRes = R.string.reminder_scene_rain_desc,
        skyTop = 0xFF081318.toInt(),
        skyMid = 0xFF142C35.toInt(),
        skyBottom = 0xFF071013.toInt(),
        glowColor = 0xFF6FBFBA.toInt(),
        accentColor = 0xFFA8E0D8.toInt(),
        onAccentColor = 0xFF0A1E1C.toInt(),
        dismissColor = 0xFFFFB199.toInt(),
        clockColor = 0xFFF1FAF8.toInt(),
        clockFontFamily = "sans-serif-light",
        effects = listOf(SceneEffect.RAIN, SceneEffect.MIST),
        celestial = SceneCelestial.AUTO,
        swatchStart = 0xFF081318.toInt(),
        swatchEnd = 0xFF6FBFBA.toInt(),
    )
    val SNOW = ReminderScene(
        key = "snow",
        titleRes = R.string.reminder_scene_snow,
        descriptionRes = R.string.reminder_scene_snow_desc,
        skyTop = 0xFF0F1624.toInt(),
        skyMid = 0xFF27384F.toInt(),
        skyBottom = 0xFF0A0F17.toInt(),
        glowColor = 0xFFBBD6FF.toInt(),
        accentColor = 0xFFD6E8FF.toInt(),
        onAccentColor = 0xFF0E1B2E.toInt(),
        dismissColor = 0xFFFFB3A3.toInt(),
        clockColor = 0xFFF7FAFF.toInt(),
        clockFontFamily = "sans-serif-thin",
        effects = listOf(SceneEffect.SNOW, SceneEffect.MIST),
        celestial = SceneCelestial.AUTO,
        swatchStart = 0xFF0F1624.toInt(),
        swatchEnd = 0xFFBBD6FF.toInt(),
    )
    val CLOUDY = ReminderScene(
        key = "cloudy",
        titleRes = R.string.reminder_scene_cloudy,
        descriptionRes = R.string.reminder_scene_cloudy_desc,
        skyTop = 0xFF10161E.toInt(),
        skyMid = 0xFF2A3742.toInt(),
        skyBottom = 0xFF0B0F14.toInt(),
        glowColor = 0xFFB9C8D8.toInt(),
        accentColor = 0xFFC9D8E8.toInt(),
        onAccentColor = 0xFF14202C.toInt(),
        dismissColor = 0xFFFFAD9A.toInt(),
        clockColor = 0xFFF4F8FC.toInt(),
        clockFontFamily = "sans-serif-light",
        effects = listOf(SceneEffect.CLOUDS, SceneEffect.MIST),
        celestial = SceneCelestial.AUTO,
        swatchStart = 0xFF10161E.toInt(),
        swatchEnd = 0xFFB9C8D8.toInt(),
    )
    val FOG = ReminderScene(
        key = "fog",
        titleRes = R.string.reminder_scene_fog,
        descriptionRes = R.string.reminder_scene_fog_desc,
        skyTop = 0xFF15181E.toInt(),
        skyMid = 0xFF30363D.toInt(),
        skyBottom = 0xFF0F1115.toInt(),
        glowColor = 0xFFD0D6DE.toInt(),
        accentColor = 0xFFD8DEE6.toInt(),
        onAccentColor = 0xFF1A1E24.toInt(),
        dismissColor = 0xFFFFB3A3.toInt(),
        clockColor = 0xFFF6F8FA.toInt(),
        clockFontFamily = "sans-serif-thin",
        effects = listOf(SceneEffect.MIST),
        celestial = SceneCelestial.NONE,
        swatchStart = 0xFF15181E.toInt(),
        swatchEnd = 0xFFD0D6DE.toInt(),
    )

    val scenes: List<ReminderScene> = listOf(
        DAWN,
        CLEAR_DAY,
        SPRING,
        SUMMER_NIGHT,
        AUTUMN,
        SUNSET,
        NIGHT,
        RAIN,
        SNOW,
        CLOUDY,
        FOG,
    )

    fun find(key: String?): ReminderScene? = scenes.firstOrNull { it.key == key }
}

/** 选择智能情景（null）或固定情景；只保存在本机，不随任务同步。 */
object ReminderScenePreferences {
    private const val PREFERENCES = "reminder_scene"
    private const val KEY_SCENE = "scene"

    fun fixedScene(context: Context): ReminderScene? =
        ReminderSceneCatalog.find(
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getString(KEY_SCENE, null),
        )

    fun save(context: Context, sceneKey: String?) {
        val editor = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit()
        if (sceneKey.isNullOrBlank()) {
            editor.remove(KEY_SCENE)
        } else {
            editor.putString(KEY_SCENE, sceneKey)
        }
        editor.apply()
    }
}

object ReminderSceneResolver {
    fun resolve(
        context: Context,
        now: LocalDateTime = LocalDateTime.now(TaskDateRules.zoneId),
        weather: ReminderWeatherSnapshot? = ReminderWeatherRepository.loadFresh(context),
    ): ReminderSceneSelection {
        val fixed = ReminderScenePreferences.fixedScene(context)
        val daylight = isDaylight(now, weather)
        if (fixed != null) {
            return ReminderSceneSelection(fixed, daylight, isSmart = false)
        }
        return resolveSmart(now, weather)
    }

    internal fun resolveSmart(
        now: LocalDateTime,
        weather: ReminderWeatherSnapshot?,
    ): ReminderSceneSelection {
        val minutes = now.hour * 60 + now.minute
        val sunrise = weather?.sunrise ?: LocalTime.of(6, 30)
        val sunset = weather?.sunset ?: LocalTime.of(18, 0)
        val sunriseMinute = sunrise.hour * 60 + sunrise.minute
        val sunsetMinute = sunset.hour * 60 + sunset.minute
        val daylight = weather?.isDay ?: (minutes in sunriseMinute until sunsetMinute)
        val dawn = minutes in (sunriseMinute - 75).coerceAtLeast(0)..(sunriseMinute + 85)
        val dusk = minutes in (sunsetMinute - 75)..(sunsetMinute + 85)
        val kind = weather?.kind
        val scene = when {
            kind == ReminderWeatherKind.SNOW -> ReminderSceneCatalog.SNOW
            kind == ReminderWeatherKind.RAIN || kind == ReminderWeatherKind.THUNDER ->
                ReminderSceneCatalog.RAIN
            kind == ReminderWeatherKind.FOG -> ReminderSceneCatalog.FOG
            kind == ReminderWeatherKind.CLOUDY ->
                if (dawn) ReminderSceneCatalog.DAWN else ReminderSceneCatalog.CLOUDY
            dusk -> ReminderSceneCatalog.SUNSET
            dawn -> ReminderSceneCatalog.DAWN
            !daylight -> {
                if (kind == ReminderWeatherKind.CLEAR && now.monthValue in 6..8) {
                    ReminderSceneCatalog.SUMMER_NIGHT
                } else {
                    ReminderSceneCatalog.NIGHT
                }
            }
            else -> {
                val clear = kind == null || kind == ReminderWeatherKind.CLEAR
                when (now.monthValue) {
                    3, 4, 5 -> if (clear) ReminderSceneCatalog.SPRING else ReminderSceneCatalog.CLEAR_DAY
                    9, 10, 11 -> if (clear) ReminderSceneCatalog.AUTUMN else ReminderSceneCatalog.CLEAR_DAY
                    else -> ReminderSceneCatalog.CLEAR_DAY
                }
            }
        }
        return ReminderSceneSelection(scene, daylight, isSmart = true)
    }

    private fun isDaylight(now: LocalDateTime, weather: ReminderWeatherSnapshot?): Boolean {
        if (weather != null) return weather.isDay
        val minutes = now.hour * 60 + now.minute
        return minutes in 390 until 1080
    }
}
