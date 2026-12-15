package com.wootodo.reminder

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * 全屏界面的闹钟式响铃/振动。测试可替换工厂实现，验证生命周期和撤销时的停止时机。
 */
internal interface ReminderAlert {
    fun start(mode: ReminderMode?)
    fun stop()
}

internal object ReminderAlertFactory {
    @Volatile
    var testFactory: ((Context) -> ReminderAlert)? = null

    fun create(context: Context): ReminderAlert =
        testFactory?.invoke(context) ?: ReminderAlertPlayer(context)
}

/**
 * 全屏界面的闹钟式响铃/振动：响铃走闹钟音频流，循环播放用户选择的闹钟铃声
 * （默认跟随系统闹钟铃声）；振动使用闹钟属性按闹钟节奏持续，直到界面结束或
 * 用户推迟、关闭、打开任务。不启动任何常驻服务。
 */
internal class ReminderAlertPlayer(private val context: Context) : ReminderAlert {
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    override fun start(mode: ReminderMode?) {
        stop()
        val playback = ReminderPresentationPolicy.alertPlayback(mode)
        if (playback.sound) startAlarmSound()
        if (playback.vibration) startAlarmVibration()
    }

    override fun stop() {
        stopSound()
        stopVibration()
    }

    private fun startAlarmSound() {
        val candidates = listOf(
            ReminderSoundPreferences.ringtoneUri(context),
            ReminderSoundPreferences.defaultAlarmUri(),
        ).distinct()
        for (uri in candidates) {
            val started = runCatching {
                val tone = RingtoneManager.getRingtone(context, uri)
                    ?: return@runCatching false
                tone.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                tone.isLooping = true
                tone.play()
                ringtone = tone
                true
            }.getOrDefault(false)
            if (started) return
        }
    }

    private fun startAlarmVibration() {
        runCatching {
            val device = context.getSystemService(VibratorManager::class.java)
                ?.defaultVibrator
                ?: return@runCatching
            if (!device.hasVibrator()) return@runCatching
            vibrator = device
            device.vibrate(
                VibrationEffect.createWaveform(
                    ReminderPresentationPolicy.ALARM_VIBRATION_TIMINGS,
                    0,
                ),
                VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
            )
        }
    }

    private fun stopSound() {
        runCatching { ringtone?.stop() }
        ringtone = null
    }

    private fun stopVibration() {
        runCatching { vibrator?.cancel() }
        vibrator = null
    }
}
