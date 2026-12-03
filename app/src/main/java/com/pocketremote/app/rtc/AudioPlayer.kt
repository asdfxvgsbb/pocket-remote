package com.pocketremote.app.rtc

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log

/**
 * 控制端播放被控端传过来的 PCM（16kHz / 单声道 / PCM16）。
 */
class AudioPlayer {

    private var track: AudioTrack? = null
    private var muted = false

    fun write(data: ByteArray, length: Int) {
        if (length <= 0) return
        val t = ensure() ?: return
        runCatching { t.write(data, 0, length) }
    }

    private fun ensure(): AudioTrack? {
        track?.let { return it }
        return runCatching {
            val min = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(min, SAMPLE_RATE / 50 * 2 * 6))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            t.play()
            t.setVolume(if (muted) 0f else 1f)
            track = t
            t
        }.getOrElse {
            Log.w(TAG, "AudioTrack init failed", it)
            null
        }
    }

    fun setMuted(value: Boolean) {
        muted = value
        runCatching { track?.setVolume(if (value) 0f else 1f) }
    }

    fun release() {
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
    }

    companion object {
        private const val TAG = "AudioPlayer"
        private const val SAMPLE_RATE = 16000
    }
}
