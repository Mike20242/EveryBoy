package com.everyboy.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Fullscreen C++-rendered startup intro animation with 48 kHz stereo synthesized chime.
 * Tap anywhere to skip straight into EveryBoy.
 */
class SplashActivity : AppCompatActivity() {

    private var audioTrack: AudioTrack? = null
    private var launchedNext = false
    private var startTimeNanos = 0L

    private val introW = EveryBoyIntroNative.getWidth()
    private val introH = EveryBoyIntroNative.getHeight()
    private val totalFrames = EveryBoyIntroNative.getTotalFrames()
    private val pixels = IntArray(introW * introH)
    private val bitmap = Bitmap.createBitmap(introW, introH, Bitmap.Config.ARGB_8888)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveFullscreen()

        // Generate 48 kHz stereo intro chime completely in C++ and play via AudioTrack
        val sampleCount = EveryBoyIntroNative.getAudioSampleCount()
        val pcm = ShortArray(sampleCount)
        EveryBoyIntroNative.generateAudio(pcm)
        try {
            val byteLen = pcm.size * 2
            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(48000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(byteLen)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
                .apply {
                    write(pcm, 0, pcm.size)
                    play()
                }
        } catch (_: Exception) {
            audioTrack = null
        }

        startTimeNanos = System.nanoTime()

        val splashView = object : View(this) {
            private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            private val srcRect = Rect(0, 0, introW, introH)
            private val dstRect = RectF()

            override fun onDraw(canvas: Canvas) {
                canvas.drawColor(Color.parseColor("#0B0916"))
                val elapsedSec = (System.nanoTime() - startTimeNanos) / 1_000_000_000.0
                val frame = (elapsedSec * 60.0).toInt()
                if (frame >= totalFrames) {
                    launchMain()
                    return
                }
                EveryBoyIntroNative.renderFrame(frame, pixels)
                bitmap.setPixels(pixels, 0, introW, 0, 0, introW, introH)

                // Center-crop / cover cleanly while preserving aspect ratio
                val scale = maxOf(width.toFloat() / introW, height.toFloat() / introH)
                val dw = introW * scale
                val dh = introH * scale
                val left = (width - dw) / 2f
                val top = (height - dh) / 2f
                dstRect.set(left, top, left + dw, top + dh)
                canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
                postInvalidateOnAnimation()
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    launchMain()
                    return true
                }
                return super.onTouchEvent(event)
            }
        }

        setContentView(splashView)
    }

    private fun enableImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun launchMain() {
        if (launchedNext) return
        launchedNext = true
        stopAudio()
        startActivity(Intent(this, LibraryActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        })
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
        finish()
    }

    private fun stopAudio() {
        audioTrack?.let {
            try {
                it.stop()
                it.release()
            } catch (_: Exception) {
            }
        }
        audioTrack = null
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAudio()
    }
}
