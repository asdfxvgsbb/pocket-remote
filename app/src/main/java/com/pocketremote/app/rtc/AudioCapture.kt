package com.pocketremote.app.rtc

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * 抓取被控端正在播放的声音（AudioPlaybackCapture），
 * 输出 16kHz / 单声道 / PCM16，每 20ms 一帧（640 字节）。
 */
class AudioCapture(
    private val projection: MediaProjection,
    private val onFrame: (ByteArray, Int) -> Unit,
) {

    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    fun start(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val rec = runCatching { createRecord() }.getOrNull() ?: return false
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            return false
        }
        return runCatching {
            rec.startRecording()
            record = rec
            running = true
            thread = Thread {
                val buffer = ByteArray(FRAME_BYTES)
                while (running) {
                    val n = rec.read(buffer, 0, buffer.size)
                    if (n > 0) {
                        onFrame(buffer.copyOf(n), n)
                    } else if (n < 0) {
                        break
                    }
                }
            }.also {
                it.name = "remote-audio-capture"
                it.start()
            }
            true
        }.getOrElse {
            Log.w(TAG, "startRecording failed", it)
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createRecord(): AudioRecord {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        val min = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        return AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(min, FRAME_BYTES * 6))
            .setAudioPlaybackCaptureConfig(config)
            .build()
    }

    fun stop() {
        running = false
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        thread = null
    }

    companion object {
        private const val TAG = "AudioCapture"
        const val SAMPLE_RATE = 16000
        private const val FRAME_MS = 20
        const val FRAME_BYTES = SAMPLE_RATE / 1000 * FRAME_MS * 2
    }
}
