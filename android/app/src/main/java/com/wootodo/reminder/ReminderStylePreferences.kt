package com.wootodo.reminder

import android.content.Context
import com.wootodo.R

/** 全屏提醒的可选视觉样式；只保存在本机，不随任务同步。 */
enum class ReminderVisualStyle(
    val key: String,
    val titleRes: Int,
    val descriptionRes: Int,
    val backgroundRes: Int,
    val accentColor: Int,
    val onAccentColor: Int,
    val dismissColor: Int,
    val clockColor: Int,
    val clockFontFamily: String,
    val swatchStartColor: Int,
    val swatchEndColor: Int,
) {
    PURPLE(
        key = "purple",
        titleRes = R.string.reminder_style_purple,
        descriptionRes = R.string.reminder_style_purple_desc,
        backgroundRes = R.drawable.bg_reminder_screen,
        accentColor = 0xFFA99AE8.toInt(),
        onAccentColor = 0xFF171817.toInt(),
        dismissColor = 0xFFED7043.toInt(),
        clockColor = 0xFFFFFFFF.toInt(),
        clockFontFamily = "sans-serif-light",
        swatchStartColor = 0xFF211E2B.toInt(),
        swatchEndColor = 0xFFA99AE8.toInt(),
    ),
    SUNSET(
        key = "sunset",
        titleRes = R.string.reminder_style_sunset,
        descriptionRes = R.string.reminder_style_sunset_desc,
        backgroundRes = R.drawable.bg_reminder_screen_sunset,
        accentColor = 0xFFFFB68A.toInt(),
        onAccentColor = 0xFF2A1A12.toInt(),
        dismissColor = 0xFFFF8A73.toInt(),
        clockColor = 0xFFFFF6EF.toInt(),
        clockFontFamily = "serif",
        swatchStartColor = 0xFF2E1F1B.toInt(),
        swatchEndColor = 0xFFFFB68A.toInt(),
    ),
    MINT(
        key = "mint",
        titleRes = R.string.reminder_style_mint,
        descriptionRes = R.string.reminder_style_mint_desc,
        backgroundRes = R.drawable.bg_reminder_screen_mint,
        accentColor = 0xFF8FD8C0.toInt(),
        onAccentColor = 0xFF0E221C.toInt(),
        dismissColor = 0xFFFF9E8C.toInt(),
        clockColor = 0xFFF3FBF8.toInt(),
        clockFontFamily = "sans-serif-thin",
        swatchStartColor = 0xFF122521.toInt(),
        swatchEndColor = 0xFF8FD8C0.toInt(),
    ),
    MONO(
        key = "mono",
        titleRes = R.string.reminder_style_mono,
        descriptionRes = R.string.reminder_style_mono_desc,
        backgroundRes = R.drawable.bg_reminder_screen_mono,
        accentColor = 0xFFFFFFFF.toInt(),
        onAccentColor = 0xFF111111.toInt(),
        dismissColor = 0xFFFFFFFF.toInt(),
        clockColor = 0xFFFFFFFF.toInt(),
        clockFontFamily = "sans-serif-condensed",
        swatchStartColor = 0xFF1A1A1A.toInt(),
        swatchEndColor = 0xFFEDEDED.toInt(),
    ),
    ;

    companion object {
        fun fromKey(key: String?): ReminderVisualStyle =
            entries.firstOrNull { it.key == key } ?: PURPLE
    }
}

object ReminderStylePreferences {
    private const val PREFERENCES = "reminder_style"
    private const val KEY_STYLE = "style"

    fun load(context: Context): ReminderVisualStyle =
        ReminderVisualStyle.fromKey(
            context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getString(KEY_STYLE, null),
        )

    fun save(context: Context, style: ReminderVisualStyle) {
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_STYLE, style.key)
            .apply()
    }
}
