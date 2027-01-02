package com.everyboy.app

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class BiosImportActivity : AppCompatActivity() {

    private var pendingSlot: BiosManager.Slot? = null
    private lateinit var cardsContainer: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var continueButton: Button

    private val pickFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val slot = pendingSlot ?: return@registerForActivityResult
        pendingSlot = null
        if (uri != null) {
            handleImport(slot, uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveFullscreen()

        val root = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.parseColor("#2A2633"),
                    Color.parseColor("#3D2E54"),
                    Color.parseColor("#4B1F29")
                )
            )
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(36), dp(20), dp(32))
        }

        // Header badge
        val logoRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleLogo = TextView(this).apply {
            text = "EVERYBOY"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
            letterSpacing = 0.08f
        }
        logoRow.addView(titleLogo)

        // Small tricolor dot accent representing GB / GBC / GBA
        val dotColors = listOf("#9BBC0F", "#9E78D4", "#E03A49")
        for (hex in dotColors) {
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(hex))
                }
            }
            logoRow.addView(dot, LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                leftMargin = dp(8)
            })
        }
        container.addView(logoRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(6)
        })

        val subtitle = TextView(this).apply {
            text = getString(R.string.bios_subtitle)
            setTextColor(Color.parseColor("#D0CBD8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        container.addView(subtitle, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(18) })

        // Status banner
        statusView = TextView(this).apply {
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        container.addView(statusView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        cardsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        container.addView(cardsContainer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        continueButton = Button(this).apply {
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#7C4DB3"),
                    Color.parseColor("#C22938")
                )
            ).apply {
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener {
                launchMain()
            }
        }
        container.addView(continueButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(54)
        ).apply {
            topMargin = dp(16)
            bottomMargin = dp(10)
        })

        val footer = TextView(this).apply {
            text = getString(R.string.bios_note)
            setTextColor(Color.parseColor("#A7A0B2"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        container.addView(footer, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        root.addView(container)
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(container) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            v.setPadding(dp(20), bars.top + dp(20), dp(20), bars.bottom + dp(24))
            insets
        }

        rebuildCards()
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

    private fun rebuildCards() {
        cardsContainer.removeAllViews()
        val accentMap = mapOf(
            BiosManager.Slot.DMG to "#9BBC0F",
            BiosManager.Slot.MGB to "#9FA4A8",
            BiosManager.Slot.GBC to "#9D76D6",
            BiosManager.Slot.SGB to "#7F6CC4",
            BiosManager.Slot.SGB2 to "#4A90E2",
            BiosManager.Slot.GBA to "#2475CF",
            BiosManager.Slot.EREADER to "#E05A47"
        )

        for (slot in BiosManager.Slot.entries) {
            val installed = BiosManager.isInstalled(this, slot)
            val accent = Color.parseColor(accentMap[slot] ?: "#9D76D6")

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.parseColor("#D81B1A22"))
                    setStroke(dp(1), if (installed) accent else Color.parseColor("#44FFFFFF"))
                }
            }

            // Title row + badge
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(TextView(this).apply {
                text = slot.displayTitle
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val badgeText = when {
                installed -> "READY ✓"
                slot == BiosManager.Slot.EREADER -> "OPTIONAL · GBA ONLY"
                slot.optional -> "OPTIONAL"
                else -> "MISSING"
            }
            val badgeBg = when {
                installed -> "#3328A745"
                slot.optional -> "#33F2A93B"
                else -> "#33FFFFFF"
            }
            val badgeFg = when {
                installed -> "#8CF2AC"
                slot.optional -> "#FFD082"
                else -> "#C4BECB"
            }
            topRow.addView(TextView(this).apply {
                text = badgeText
                setTextColor(Color.parseColor(badgeFg))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.08f
                setPadding(dp(8), dp(4), dp(8), dp(4))
                background = GradientDrawable().apply {
                    cornerRadius = dp(999).toFloat()
                    setColor(Color.parseColor(badgeBg))
                }
            })
            card.addView(topRow)

            // File spec
            card.addView(TextView(this).apply {
                text = "${slot.fileName}  •  ${slot.sizeSpec}"
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.MONOSPACE
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) })

            // Description
            card.addView(TextView(this).apply {
                text = slot.description
                setTextColor(Color.parseColor("#B6B0C2"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) })

            if (installed) {
                val fp = BiosManager.fingerprint(this, slot)
                if (fp != null) {
                    card.addView(TextView(this).apply {
                        text = "SHA-256: $fp…"
                        setTextColor(Color.parseColor("#8FE0A6"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        typeface = Typeface.MONOSPACE
                    }, LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(4) })
                }
            }

            // Action buttons row
            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            if (installed) {
                btnRow.addView(Button(this).apply {
                    text = "Remove"
                    isAllCaps = false
                    setTextColor(Color.parseColor("#FF9E9E"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(Color.parseColor("#2A992222"))
                        setStroke(dp(1), Color.parseColor("#66FF6666"))
                    }
                    setOnClickListener {
                        BiosManager.clearSlot(this@BiosImportActivity, slot)
                        showStatus("Removed ${slot.fileName}.", isError = false)
                        rebuildCards()
                    }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(38)
                ).apply { rightMargin = dp(8) })
            }
            btnRow.addView(Button(this).apply {
                text = if (installed) "Replace ${slot.fileName}" else "Import ${slot.fileName}"
                isAllCaps = false
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setPadding(dp(14), 0, dp(14), 0)
                background = GradientDrawable().apply {
                    cornerRadius = dp(10).toFloat()
                    setColor(accent)
                }
                setOnClickListener {
                    pendingSlot = slot
                    pickFileLauncher.launch(arrayOf("*/*"))
                }
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(38)
            ))

            card.addView(btnRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) })

            cardsContainer.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) })
        }

        val ready = BiosManager.hasAnyCoreBios(this)
        continueButton.isEnabled = ready
        continueButton.alpha = if (ready) 1f else 0.45f
        continueButton.text = if (ready) "Launch EveryBoy →" else "Import at Least 1 Console BIOS"
    }

    private fun handleImport(slot: BiosManager.Slot, uri: Uri) {
        try {
            val fileName = queryDisplayName(uri) ?: slot.fileName
            val bytes = contentResolver.openInputStream(uri)?.use { ins ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                val limit = slot.maxSize
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > limit) {
                        throw IllegalArgumentException("File exceeds ${slot.fileName} limit (${slot.sizeSpec}).")
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: throw IllegalArgumentException("Could not open $fileName.")
            val fp = BiosManager.importSlot(this, slot, bytes)
            BiosManager.syncAllToNative(this)
            showStatus(
                "Imported $fileName as ${slot.fileName} (SHA-256: $fp)",
                isError = false
            )
            rebuildCards()
        } catch (e: Exception) {
            showStatus(e.message ?: "Failed to import ${slot.fileName}.", isError = true)
        }
    }

    private fun launchMain() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        startActivity(intent)
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    private fun showStatus(message: String, isError: Boolean) {
        statusView.visibility = View.VISIBLE
        statusView.text = message
        statusView.setTextColor(Color.parseColor(if (isError) "#FF9E9E" else "#A8F0C6"))
        statusView.background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.parseColor(if (isError) "#3A992222" else "#3A1B7A4B"))
            setStroke(dp(1), Color.parseColor(if (isError) "#AAFF5555" else "#AA3DDC84"))
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
}
