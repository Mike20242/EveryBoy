package com.everyboy.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

class AudioPlayer {
    companion object {
        const val SAMPLE_RATE = 48_000
    }

    private var track: AudioTrack? = null
    private val scratch = ShortArray(4096)

    @Volatile
    var muted: Boolean = false
        set(value) {
            field = value
            EveryBoyNative.setMuted(value)
        }

    fun start() {
        if (track != null) return
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 4)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .apply { play() }
    }

    fun drainAndWrite() {
        val t = track ?: return
        while (true) {
            val count = EveryBoyNative.drainAudio(scratch)
            if (count <= 0) break
            if (!muted) {
                var offset = 0
                var retries = 0
                while (offset < count && retries < 6) {
                    val written = t.write(scratch, offset, count - offset, AudioTrack.WRITE_NON_BLOCKING)
                    if (written > 0) {
                        offset += written
                    } else if (written == 0) {
                        Thread.yield()
                        retries++
                    } else {
                        break
                    }
                }
            }
            if (count < scratch.size) break
        }
    }

    fun release() {
        track?.let {
            try {
                it.pause()
                it.flush()
                it.release()
            } catch (_: Exception) {
            }
        }
        track = null
    }
}
