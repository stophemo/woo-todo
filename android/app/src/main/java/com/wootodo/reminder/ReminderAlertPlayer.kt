package com.wootodo.reminder

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationManagerCompat
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 全屏界面的短时响铃/振动。测试可替换工厂实现，验证生命周期和撤销时的停止时机。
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
 * 全屏界面的短时响铃/振动。只跟随通知声音通道，检查通知开关、铃声模式和勿扰；
 * 最长 [ReminderPresentationPolicy.MAX_ALERT_MILLIS]，不启动任何常驻服务。
 */
internal class ReminderAlertPlayer(private val context: Context) : ReminderAlert {
    private val handler = Handler(Looper.getMainLooper())
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private val stopped = AtomicBoolean(true)
    private val stopRunnable = Runnable { stop() }
    private var activeMode: ReminderMode? = null
    private val guardRunnable = object : Runnable {
        override fun run() {
            if (stopped.get()) return
            val mode = activeMode ?: return
            val playback = ReminderPresentationPolicy.alertPlayback(
                mode = mode,
                notificationsEnabled = NotificationManagerCompat.from(context)
                    .areNotificationsEnabled(),
                ringerMode = ringerMode(),
                dndActive = dndActive(),
            )
            // BOTH 模式下用户把铃声切到“仅振动”时，声音必须立即停，
            // 但振动仍可继续；不能因为振动仍允许就把声音一起保留。
            if (!playback.sound) stopSound()
            if (!playback.vibration) stopVibration()
            if (ringtone == null && vibrator == null) {
                stop()
                return
            }
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun start(mode: ReminderMode?) {
        stop()
        if (mode == null) return
        val playback = ReminderPresentationPolicy.alertPlayback(
            mode = mode,
            notificationsEnabled = NotificationManagerCompat.from(context)
                .areNotificationsEnabled(),
            ringerMode = ringerMode(),
            dndActive = dndActive(),
        )
        if (!playback.sound && !playback.vibration) return
        activeMode = mode
        stopped.set(false)
        if (playback.sound) {
            runCatching {
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    ?: return@runCatching
                ringtone = RingtoneManager.getRingtone(context, uri)?.apply {
                    audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    isLooping = true
                    play()
                }
            }
        }
        if (playback.vibration) {
            runCatching {
                val device = context.getSystemService(VibratorManager::class.java)
                    ?.defaultVibrator
                    ?: return@runCatching
                if (!device.hasVibrator()) return@runCatching
                vibrator = device
                device.vibrate(
                    VibrationEffect.createWaveform(
                        longArrayOf(0, 500, 250, 500),
                        0,
                    ),
                )
            }
        }
        handler.postDelayed(stopRunnable, ReminderPresentationPolicy.MAX_ALERT_MILLIS)
        handler.postDelayed(guardRunnable, 1_000L)
    }

    override fun stop() {
        stopped.set(true)
        handler.removeCallbacks(stopRunnable)
        handler.removeCallbacks(guardRunnable)
        activeMode = null
        stopSound()
        stopVibration()
    }

    private fun stopSound() {
        runCatching { ringtone?.stop() }
        ringtone = null
    }

    private fun stopVibration() {
        runCatching { vibrator?.cancel() }
        vibrator = null
    }

    private fun ringerMode(): ReminderRingerMode =
        when (context.getSystemService(AudioManager::class.java)?.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> ReminderRingerMode.SILENT
            AudioManager.RINGER_MODE_VIBRATE -> ReminderRingerMode.VIBRATE
            else -> ReminderRingerMode.NORMAL
        }

    private fun dndActive(): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return when (manager.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL,
            NotificationManager.INTERRUPTION_FILTER_UNKNOWN,
            -> false

            else -> true
        }
    }
}
