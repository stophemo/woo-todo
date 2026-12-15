package com.wootodo.reminder

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri

/** 使用闹钟音频流播放铃声，用于全屏提醒和铃声试听。 */
internal class AlarmTonePlayer(private val context: Context) {
    private var player: MediaPlayer? = null

    fun play(uri: Uri, loop: Boolean = true): Boolean {
        stop()
        val created = MediaPlayer()
        val started = runCatching {
            created.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            created.setDataSource(context, uri)
            created.isLooping = loop
            created.prepare()
            created.start()
        }.isSuccess
        if (!started) {
            runCatching { created.release() }
            return false
        }
        player = created
        return true
    }

    fun stop() {
        player?.let { current ->
            runCatching { if (current.isPlaying) current.stop() }
            runCatching { current.release() }
        }
        player = null
    }
}
