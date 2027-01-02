package com.everyboy.app

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Placeholder Settings screen opened from the gear icon on the main bookshelf library.
 */
class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveFullscreen()

        val d = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#3D2915"))
        }

        // Oak-tinted header bar matching LibraryActivity
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(18), dp(12))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#EED2A5"),
                    Color.parseColor("#DCB57D"),
                    Color.parseColor("#B68548")
                )
            )
        }

        val backBtn = TextView(this).apply {
            text = "‹"
            textSize = 24f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFF4DF"))
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#C99F66"), Color.parseColor("#9E723C"))
            ).apply {
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#5B3A16"))
            }
            setOnClickListener { finish() }
        }
        header.addView(backBtn, LinearLayout.LayoutParams(dp(42), dp(38)))

        val title = TextView(this).apply {
            text = "Settings"
            textSize = 23f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.parseColor("#543414"))
            setPadding(dp(14), 0, 0, 0)
        }
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Scrollable parchment placeholder body
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#5C3D1E"))
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(28))
        }

        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(22), dp(20), dp(22))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#F5EFE2"))
                setStroke(dp(2), Color.parseColor("#C2A982"))
            }
        }
        banner.addView(TextView(this).apply {
            text = "⚙"
            textSize = 36f
            setTextColor(Color.parseColor("#7A5224"))
        })
        banner.addView(TextView(this).apply {
            text = "Settings (Placeholder)"
            textSize = 19f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(Color.parseColor("#2A1F14"))
            setPadding(0, dp(6), 0, dp(4))
        })
        banner.addView(TextView(this).apply {
            text = "Global emulator preferences will live here in a future update. For now, use the in-game menu for per-console options and the ☰ icon on the shelf for BIOS Manager."
            textSize = 12.5f
            gravity = Gravity.CENTER
            setLineSpacing(dp(2).toFloat(), 1.15f)
            setTextColor(Color.parseColor("#6D5942"))
        })
        body.addView(banner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) })

        val sections = listOf(
            "Display & Scaling" to "Coming soon — aspect ratios, filters, and orientation",
            "Audio" to "Coming soon — global volume and latency controls",
            "Controls & Haptics" to "Coming soon — button size, opacity, and vibration",
            "Saves & Storage" to "Coming soon — backup and export options",
            "About EveryBoy" to "Version ${BuildConfig.VERSION_NAME} (${if (BuildConfig.DEBUG) "Debug" else "Release"})"
        )
        for ((sectionTitle, sectionDesc) in sections) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(Color.parseColor("#EAE0CD"))
                    setStroke(dp(1), Color.parseColor("#CBB896"))
                }
            }
            row.addView(TextView(this).apply {
                text = sectionTitle
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#3B2B1B"))
            })
            row.addView(TextView(this).apply {
                text = sectionDesc
                textSize = 12f
                setTextColor(Color.parseColor("#756046"))
                setPadding(0, dp(2), 0, 0)
            })
            body.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })
        }

        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            header.setPadding(dp(14), dp(12) + cutout.top, dp(18), dp(12))
            body.setPadding(dp(18), dp(20), dp(18), dp(28) + cutout.bottom)
            insets
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableImmersiveFullscreen()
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
}
