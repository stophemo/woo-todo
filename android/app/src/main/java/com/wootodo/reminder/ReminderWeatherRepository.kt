package com.wootodo.reminder

import android.content.Context
import com.wootodo.BuildConfig
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

enum class ReminderWeatherKind { CLEAR, CLOUDY, RAIN, SNOW, FOG, THUNDER }

data class ReminderWeatherSnapshot(
    val kind: ReminderWeatherKind,
    val isDay: Boolean,
    val sunrise: LocalTime?,
    val sunset: LocalTime?,
    val fetchedAtMillis: Long,
) {
    fun isFresh(nowMillis: Long): Boolean =
        nowMillis - fetchedAtMillis in 0..FRESH_MILLIS

    companion object {
        const val FRESH_MILLIS = 6 * 60 * 60 * 1000L
    }
}

/**
 * 为全屏提醒情景获取粗略天气：通过 IP 获取大致经纬度，再请求 Open-Meteo 当前天气。
 * 只在本机缓存天气类别与日出日落时间，不保存 IP 或精确位置；失败时不影响提醒。
 */
object ReminderWeatherRepository {
    private const val PREFERENCES = "reminder_weather"
    private const val KEY_KIND = "kind"
    private const val KEY_IS_DAY = "is_day"
    private const val KEY_SUNRISE = "sunrise"
    private const val KEY_SUNSET = "sunset"
    private const val KEY_FETCHED_AT = "fetched_at"
    private const val KEY_ATTEMPT_AT = "attempt_at"
    private const val ATTEMPT_INTERVAL_MILLIS = 30 * 60 * 1000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val formatter = DateTimeFormatter.ofPattern("HH:mm")
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    fun loadFresh(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
    ): ReminderWeatherSnapshot? {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val fetchedAt = preferences.getLong(KEY_FETCHED_AT, 0L)
        if (fetchedAt == 0L || nowMillis - fetchedAt !in 0..ReminderWeatherSnapshot.FRESH_MILLIS) {
            return null
        }
        val kind = ReminderWeatherKind.entries.firstOrNull {
            it.name == preferences.getString(KEY_KIND, null)
        } ?: return null
        return ReminderWeatherSnapshot(
            kind = kind,
            isDay = preferences.getBoolean(KEY_IS_DAY, true),
            sunrise = preferences.getString(KEY_SUNRISE, null)?.let(::parseTime),
            sunset = preferences.getString(KEY_SUNSET, null)?.let(::parseTime),
            fetchedAtMillis = fetchedAt,
        )
    }

    fun refreshAsync(context: Context) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        if (now - preferences.getLong(KEY_ATTEMPT_AT, 0L) < ATTEMPT_INTERVAL_MILLIS) return
        preferences.edit().putLong(KEY_ATTEMPT_AT, now).apply()
        scope.launch {
            runCatching { fetch() }.onSuccess { snapshot ->
                appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_KIND, snapshot.kind.name)
                    .putBoolean(KEY_IS_DAY, snapshot.isDay)
                    .putString(KEY_SUNRISE, snapshot.sunrise?.format(formatter))
                    .putString(KEY_SUNSET, snapshot.sunset?.format(formatter))
                    .putLong(KEY_FETCHED_AT, snapshot.fetchedAtMillis)
                    .apply()
            }
        }
    }

    internal fun kindFromWmoCode(code: Int): ReminderWeatherKind = when (code) {
        0, 1 -> ReminderWeatherKind.CLEAR
        2, 3 -> ReminderWeatherKind.CLOUDY
        45, 48 -> ReminderWeatherKind.FOG
        in 51..67, in 80..82 -> ReminderWeatherKind.RAIN
        in 71..77, 85, 86 -> ReminderWeatherKind.SNOW
        in 95..99 -> ReminderWeatherKind.THUNDER
        else -> ReminderWeatherKind.CLOUDY
    }

    private fun fetch(): ReminderWeatherSnapshot {
        val geo = getJson("https://ipwho.is/")
        if (!geo.optBoolean("success", true)) error("IP 定位失败")
        val latitude = geo.getDouble("latitude")
        val longitude = geo.getDouble("longitude")
        val weather = getJson(
            "https://api.open-meteo.com/v1/forecast" +
                "?latitude=$latitude&longitude=$longitude" +
                "&current=weather_code,is_day&daily=sunrise,sunset&timezone=auto&forecast_days=1",
        )
        val current = weather.getJSONObject("current")
        val daily = weather.optJSONObject("daily")
        return ReminderWeatherSnapshot(
            kind = kindFromWmoCode(current.getInt("weather_code")),
            isDay = current.optInt("is_day", 1) != 0,
            sunrise = daily?.optJSONArray("sunrise")?.optString(0)?.substringAfter('T')?.take(5)
                ?.let(::parseTime),
            sunset = daily?.optJSONArray("sunset")?.optString(0)?.substringAfter('T')?.take(5)
                ?.let(::parseTime),
            fetchedAtMillis = System.currentTimeMillis(),
        )
    }

    private fun getJson(url: String): JSONObject {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "WooTodo/${BuildConfig.VERSION_NAME} (Android)")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body?.string() ?: error("empty body")
            return JSONObject(body)
        }
    }

    private fun parseTime(value: String): LocalTime? =
        runCatching { LocalTime.parse(value, formatter) }.getOrNull()
}
