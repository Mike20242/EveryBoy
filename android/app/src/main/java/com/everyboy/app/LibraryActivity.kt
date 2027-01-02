package com.everyboy.app

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 3-box collector's shelf grouping EveryBoy consoles into:
 * - GB (4 handhelds): OG Game Boy, Game Boy Pocket, Game Boy Light (placeholder), Game Boy Color
 * - SNES (2 consoles): Super Game Boy, Super Game Boy 2
 * - GBA (3 handhelds): Original GBA (placeholder), GBA SP, GBA Micro (placeholder · no GB/GBC)
 */
private enum class ConsoleBox(
    val label: String,
    val subtitle: String,
    val topHex: String,
    val botHex: String,
    val trimHex: String,
    val stripeHex: String,
    val labelHex: String
) {
    GB(
        label = "GB",
        subtitle = "OG • Pocket • Light • Color",
        topHex = "#DFDDD5",
        botHex = "#AEACA2",
        trimHex = "#5A5850",
        stripeHex = "#9E1F63",
        labelHex = "#242A5E"
    ),
    SNES(
        label = "SNES",
        subtitle = "SGB • SGB2",
        topHex = "#B9B7C2",
        botHex = "#7A7688",
        trimHex = "#3E3B4B",
        stripeHex = "#6250A8",
        labelHex = "#F4F2FA"
    ),
    GBA(
        label = "GBA",
        subtitle = "Advance • SP • Micro",
        topHex = "#3878CF",
        botHex = "#163B78",
        trimHex = "#0D244D",
        stripeHex = "#F2D698",
        labelHex = "#FFFFFF"
    )
}

private enum class MiniForm {
    VERTICAL,
    LANDSCAPE_GBA,
    MICRO
}

private data class LibraryItem(
    val id: String,
    val box: ConsoleBox,
    val shortName: String,
    val fullName: String,
    val consoleType: ConsoleType?, // null for placeholders
    val badgeNote: String? = null,
    val bodyTop: String,
    val bodyBot: String,
    val bezelHex: String,
    val screenHex: String,
    val accentHex: String,
    val dpadHex: String = "#24262C",
    val form: MiniForm = MiniForm.VERTICAL,
    val supportsGbGbc: Boolean = true
) {
    val isPlaceholder: Boolean get() = consoleType == null
}

private object LibraryCatalog {
    val items: List<LibraryItem> = listOf(
        // Box 1: GB (4 handhelds)
        LibraryItem(
            id = "DMG", box = ConsoleBox.GB, shortName = "GB", fullName = "Game Boy",
            consoleType = ConsoleType.DMG,
            bodyTop = "#DDDBD4", bodyBot = "#B3B1A9", bezelHex = "#6D7078",
            screenHex = "#7F9124", accentHex = "#B71D68"
        ),
        LibraryItem(
            id = "MGB", box = ConsoleBox.GB, shortName = "GBP", fullName = "Game Boy Pocket",
            consoleType = ConsoleType.MGB,
            bodyTop = "#DCDBD7", bodyBot = "#A8A7A2", bezelHex = "#A4A29C",
            screenHex = "#B8C496", accentHex = "#2C2E31"
        ),
        LibraryItem(
            id = "GBL", box = ConsoleBox.GB, shortName = "GB Light", fullName = "Game Boy Light",
            consoleType = ConsoleType.GBL, badgeNote = "JP",
            bodyTop = "#C2AA72", bodyBot = "#7B6538", bezelHex = "#0B0D10",
            screenHex = "#48F5AE", accentHex = "#1A1C24"
        ),
        LibraryItem(
            id = "GBC", box = ConsoleBox.GB, shortName = "GBC", fullName = "Game Boy Color",
            consoleType = ConsoleType.GBC,
            bodyTop = "#957DB5", bodyBot = "#5C467A", bezelHex = "#131519",
            screenHex = "#23252A", accentHex = "#2997D8"
        ),
        // Box 2: SNES (2 consoles)
        LibraryItem(
            id = "SGB", box = ConsoleBox.SNES, shortName = "SGB", fullName = "Super Game Boy",
            consoleType = ConsoleType.SGB,
            bodyTop = "#34373D", bodyBot = "#121317", bezelHex = "#131519",
            screenHex = "#1F2229", accentHex = "#D9363E"
        ),
        LibraryItem(
            id = "SGB2", box = ConsoleBox.SNES, shortName = "SGB2", fullName = "Super Game Boy 2",
            consoleType = ConsoleType.SGB2,
            bodyTop = "#2F4159", bodyBot = "#111926", bezelHex = "#131519",
            screenHex = "#182438", accentHex = "#4A90E2"
        ),
        // Box 3: GBA (3 handhelds — all share gba_bios.bin)
        LibraryItem(
            id = "GBA_OG", box = ConsoleBox.GBA, shortName = "GBA", fullName = "Game Boy Advance",
            consoleType = ConsoleType.GBA_OG,
            bodyTop = "#6458C2", bodyBot = "#352D7E", bezelHex = "#1E1F28",
            screenHex = "#23283A", accentHex = "#A7A2C8", dpadHex = "#7A7B88",
            form = MiniForm.LANDSCAPE_GBA
        ),
        LibraryItem(
            id = "GBA_SP", box = ConsoleBox.GBA, shortName = "GBA SP", fullName = "Game Boy Advance SP",
            consoleType = ConsoleType.GBA,
            bodyTop = "#3C94EC", bodyBot = "#12488E", bezelHex = "#131519",
            screenHex = "#121419", accentHex = "#9ED2FF", dpadHex = "#1658AB"
        ),
        LibraryItem(
            id = "GBA_MICRO", box = ConsoleBox.GBA, shortName = "Micro", fullName = "Game Boy Micro",
            consoleType = ConsoleType.GBA_MICRO, badgeNote = "NO GB/GBC",
            bodyTop = "#D4D7DC", bodyBot = "#8C929C", bezelHex = "#24272E",
            screenHex = "#2F7ED8", accentHex = "#1E2026", dpadHex = "#2A2D34",
            form = MiniForm.MICRO, supportsGbGbc = false
        )
    )

    fun itemsIn(box: ConsoleBox): List<LibraryItem> = items.filter { it.box == box }
}

/**
 * Skeuomorphic wooden-bookshelf console library inspired by the classic iOS Newsstand UI.
 * Displays 3 collector boxes (GB, SNES, GBA); tap a box to browse its handhelds.
 */
class LibraryActivity : AppCompatActivity() {

    private lateinit var shelfView: NewsstandLibraryView
    private val prefs by lazy { getSharedPreferences("everyboy_prefs", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // First-launch gate: require at least one manually imported BIOS before entering library.
        if (!BiosManager.hasAnyCoreBios(this)) {
            startActivity(Intent(this, BiosImportActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            })
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            finish()
            return
        }

        enableImmersiveFullscreen()
        BiosManager.syncAllToNative(this)

        shelfView = NewsstandLibraryView(this).apply {
            onItemTap = { item -> handleItemTap(item) }
            onItemHold = { item ->
                ConsoleWikiSheet.showById(this@LibraryActivity, item.id) {
                    item.consoleType?.let { launchConsole(it) }
                }
            }
            onSettingsTap = {
                startActivity(Intent(this@LibraryActivity, SettingsActivity::class.java))
            }
            onMenuTap = {
                startActivity(Intent(this@LibraryActivity, BiosImportActivity::class.java))
            }
        }
        setContentView(shelfView)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (shelfView.activeBox != null) {
                    shelfView.activeBox = null
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        ViewCompat.setOnApplyWindowInsetsListener(shelfView) { v, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            (v as NewsstandLibraryView).topInset = cutout.top
            v.bottomInset = cutout.bottom
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        enableImmersiveFullscreen()
        if (::shelfView.isInitialized) {
            BiosManager.syncAllToNative(this)
            shelfView.invalidate()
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

    private fun handleItemTap(item: LibraryItem) {
        val console = item.consoleType
        if (console == null) {
            val extra = if (!item.supportsGbGbc) " (GBA games only — no GB/GBC support)" else ""
            Toast.makeText(
                this,
                "${item.fullName} — placeholder, coming soon!$extra",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        launchConsole(console)
    }

    private fun launchConsole(console: ConsoleType) {
        if (!BiosManager.hasConsoleBios(this, console)) {
            Toast.makeText(
                this,
                "Import ${console.biosFileName} in BIOS Manager first.",
                Toast.LENGTH_SHORT
            ).show()
            startActivity(Intent(this, BiosImportActivity::class.java))
            return
        }
        prefs.edit().putInt("last_console", console.id).apply()
        startActivity(Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_CONSOLE_ID, console.id)
        })
    }
}

/**
 * Custom Canvas renderer producing a warm skeuomorphic oak-wood bookshelf library.
 * - Top level: 3 collector boxes (GB, SNES, GBA) sitting on oak shelves.
 * - Inside box: miniature handhelds resting on wooden shelves; live consoles launch,
 *   placeholders display status pills, and long-pressing any console opens its wiki sheet.
 */
private class NewsstandLibraryView(context: Context) : View(context) {

    var topInset = 0
        set(value) { field = value; requestLayout(); invalidate() }
    var bottomInset = 0
        set(value) { field = value; requestLayout(); invalidate() }

    var activeBox: ConsoleBox? = null
        set(value) {
            if (field != value) {
                field = value
                pressedBoxIdx = -1
                pressedItemIdx = -1
                removeCallbacks(longPressRunnable)
                invalidate()
            }
        }

    var onItemTap: ((LibraryItem) -> Unit)? = null
    var onItemHold: ((LibraryItem) -> Unit)? = null
    var onSettingsTap: (() -> Unit)? = null
    var onMenuTap: (() -> Unit)? = null

    private val boxes = ConsoleBox.entries
    private val boxRects = Array(boxes.size) { RectF() }
    private val itemRects = mutableListOf<RectF>()
    private var visibleItems: List<LibraryItem> = emptyList()

    private val backBtnRect = RectF()
    private val settingsBtnRect = RectF()
    private val menuBtnRect = RectF()
    private val tempRect = RectF()
    private val gearPath = Path()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)

    private var pressedBoxIdx = -1
    private var pressedItemIdx = -1
    private var pressedBack = false
    private var pressedSettings = false
    private var pressedMenu = false
    private var longPressFired = false

    private val longPressRunnable = Runnable {
        if (activeBox != null && pressedItemIdx in visibleItems.indices) {
            longPressFired = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onItemHold?.invoke(visibleItems[pressedItemIdx])
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val d = resources.displayMetrics.density
        val headerTop = topInset.toFloat()
        val headerH = 68f * d
        val headerBot = headerTop + headerH
        val footerH = 38f * d
        val shelfAreaBot = h - bottomInset - footerH

        // 1) Deep warm oak bookshelf backwall
        fill.shader = LinearGradient(
            0f, headerBot, w, headerBot,
            intArrayOf(
                Color.parseColor("#6D4A27"),
                Color.parseColor("#A47949"),
                Color.parseColor("#BD9360"),
                Color.parseColor("#A87D4C"),
                Color.parseColor("#694623")
            ),
            floatArrayOf(0f, 0.12f, 0.50f, 0.88f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.shader = null

        stroke.strokeWidth = 1.5f * d
        for (i in 0 until 24) {
            val gx = (i + 0.5f) * (w / 24f)
            stroke.color = Color.argb(if (i % 3 == 0) 20 else 10, 62, 36, 12)
            canvas.drawLine(gx, headerBot, gx, h, stroke)
        }

        // 2) Draw either the 3 collector boxes OR the selected box's handhelds
        val box = activeBox
        if (box == null) {
            drawThreeBoxes(canvas, w, headerBot, shelfAreaBot, d)
        } else {
            drawOpenBoxContents(canvas, box, w, headerBot, shelfAreaBot, d)
        }

        // 3) Skeuomorphic light-oak Newsstand top header bar
        drawHeader(canvas, w, headerTop, headerH, headerBot, d, box)

        // 4) Wooden footer hint
        fill.color = Color.parseColor("#4B3117")
        canvas.drawRect(0f, shelfAreaBot, w, h, fill)
        text.textAlign = Paint.Align.CENTER
        text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        text.textSize = 12f * d
        text.color = Color.parseColor("#DFC79F")
        val hint = if (box == null) {
            "Tap a box to open  •  GB, SNES & GBA collections"
        } else {
            "Tap a console to play  •  Hold for history & specs"
        }
        canvas.drawText(hint, w / 2f, shelfAreaBot + footerH * 0.60f, text)
    }

    private fun drawThreeBoxes(canvas: Canvas, w: Float, headerBot: Float, shelfAreaBot: Float, d: Float) {
        val shelfAreaH = (shelfAreaBot - headerBot).coerceAtLeast(300f)
        val rowH = shelfAreaH / 3f
        val plankH = 20f * d
        val sideMargin = w * 0.06f

        for (row in boxes.indices) {
            val box = boxes[row]
            val items = LibraryCatalog.itemsIn(box)
            val rowTop = headerBot + row * rowH
            val rowBot = rowTop + rowH
            val plankTop = rowBot - plankH

            // Recessed shadow under upper shelf
            drawShelfShadow(canvas, w, rowTop, d)

            // Collector box resting cleanly on the oak shelf plank
            val boxW = w - sideMargin * 2f
            val boxH = (plankTop - rowTop - 24f * d).coerceAtMost(168f * d)
            val left = sideMargin
            val bottom = plankTop - 2f * d
            val top = bottom - boxH
            boxRects[row].set(left, top, left + boxW, bottom)

            val scale = if (row == pressedBoxIdx) 0.97f else 1f
            canvas.save()
            canvas.scale(scale, scale, boxRects[row].centerX(), boxRects[row].centerY())

            // Ground shadow
            fill.color = Color.argb(120, 22, 12, 4)
            tempRect.set(left + 8f * d, bottom - 6f * d, left + boxW - 6f * d, bottom + 6f * d)
            canvas.drawOval(tempRect, fill)

            drawCollectorBox(canvas, boxRects[row], box, items, d)
            canvas.restore()

            drawShelfPlank(canvas, w, plankTop, plankH, d)
        }
    }

    private fun drawCollectorBox(
        canvas: Canvas,
        rect: RectF,
        box: ConsoleBox,
        items: List<LibraryItem>,
        d: Float
    ) {
        val r = 14f * d
        val bw = rect.width()
        val bh = rect.height()

        // Main 3D-shaded collector box body
        fill.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            intArrayOf(Color.parseColor(box.topHex), Color.parseColor(box.botHex)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, fill)
        fill.shader = null

        // Top lid seam lip
        val lidH = bh * 0.20f
        fill.color = Color.argb(38, 255, 255, 255)
        tempRect.set(rect.left, rect.top, rect.right, rect.top + lidH)
        canvas.drawRoundRect(tempRect, r, r, fill)
        stroke.color = Color.argb(90, 0, 0, 0)
        stroke.strokeWidth = 1.3f * d
        canvas.drawLine(rect.left + 6f * d, rect.top + lidH, rect.right - 6f * d, rect.top + lidH, stroke)

        // Colored accent ribbon along left spine
        val stripeW = 10f * d
        fill.color = Color.parseColor(box.stripeHex)
        tempRect.set(rect.left + 12f * d, rect.top + lidH + 10f * d, rect.left + 12f * d + stripeW, rect.bottom - 12f * d)
        canvas.drawRoundRect(tempRect, 4f * d, 4f * d, fill)

        // Outer border bevel
        stroke.color = Color.parseColor(box.trimHex)
        stroke.strokeWidth = 2f * d
        canvas.drawRoundRect(rect, r, r, stroke)
        stroke.color = Color.argb(120, 255, 255, 255)
        stroke.strokeWidth = 1.2f * d
        tempRect.set(rect.left + 1.5f * d, rect.top + 1.5f * d, rect.right - 1.5f * d, rect.bottom - 1.5f * d)
        canvas.drawRoundRect(tempRect, r - 1f * d, r - 1f * d, stroke)

        // Left side: Big bold box label ("GB", "SNES", "GBA") + subtitle + count/BIOS badge
        val contentLeft = rect.left + 30f * d
        val windowW = (bw * 0.39f).coerceIn(106f * d, 160f * d)
        val bodyTop = rect.top + lidH + 9f * d
        val bodyBot = rect.bottom - 11f * d
        val bodyH = (bodyBot - bodyTop).coerceAtLeast(60f * d)
        val windowRect = RectF(
            rect.right - windowW - 12f * d,
            bodyTop,
            rect.right - 12f * d,
            bodyBot
        )
        val maxTextW = (windowRect.left - 12f * d - contentLeft).coerceAtLeast(60f * d)

        // Reserve bottom band for count/BIOS pill so title + subtitle never collide with it
        val pillH = (bodyH * 0.22f).coerceIn(19f * d, 24f * d)
        val pillTop = bodyBot - pillH
        val upperH = (pillTop - bodyTop - 6f * d).coerceAtLeast(36f * d)

        text.textAlign = Paint.Align.LEFT
        text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        var labelSize = (upperH * 0.56f).coerceIn(24f * d, 38f * d)
        text.textSize = labelSize
        while (labelSize > 18f * d && text.measureText(box.label) > maxTextW) {
            labelSize -= 1f * d
            text.textSize = labelSize
        }
        val labelY = bodyTop + labelSize * 0.92f
        text.color = Color.argb(95, 0, 0, 0)
        canvas.drawText(box.label, contentLeft, labelY + 1.5f * d, text)
        text.color = Color.parseColor(box.labelHex)
        canvas.drawText(box.label, contentLeft, labelY, text)

        // Subtitle strictly constrained to maxTextW (auto-shrinks or splits cleanly onto 2 lines)
        text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        var subSize = (upperH * 0.19f).coerceIn(9.5f * d, 12f * d)
        text.textSize = subSize
        val subColor = if (box == ConsoleBox.GB) Color.parseColor("#3E3D3A") else Color.argb(232, 240, 244, 255)
        text.color = subColor
        val subTop = labelY + (upperH - labelSize * 0.92f) * 0.18f + subSize * 0.98f
        if (text.measureText(box.subtitle) <= maxTextW) {
            canvas.drawText(box.subtitle, contentLeft, subTop.coerceAtMost(pillTop - 7f * d), text)
        } else {
            val parts = box.subtitle.split(" • ")
            val mid = (parts.size + 1) / 2
            val line1 = parts.take(mid).joinToString(" • ")
            val line2 = parts.drop(mid).joinToString(" • ")
            while (subSize > 8.2f * d && (text.measureText(line1) > maxTextW || text.measureText(line2) > maxTextW)) {
                subSize -= 0.5f * d
                text.textSize = subSize
            }
            val lineGap = subSize * 1.25f
            val l1Y = (labelY + subSize * 1.15f).coerceAtMost(pillTop - 6f * d - lineGap)
            canvas.drawText(line1, contentLeft, l1Y, text)
            if (line2.isNotEmpty()) {
                canvas.drawText(line2, contentLeft, l1Y + lineGap, text)
            }
        }

        // Count & BIOS readiness pill strictly constrained to maxTextW
        val liveItems = items.filter { it.consoleType != null }
        val readyCount = liveItems.count { BiosManager.hasConsoleBios(context, it.consoleType!!) }
        var countText = "${items.size} CONSOLES • $readyCount/${liveItems.size} BIOS"
        var pillTextSize = 9.2f * d
        text.textSize = pillTextSize
        if (text.measureText(countText) + 20f * d > maxTextW) {
            countText = "${items.size} SYSTEMS • $readyCount/${liveItems.size} BIOS"
        }
        while (pillTextSize > 7.5f * d && text.measureText(countText) + 20f * d > maxTextW) {
            pillTextSize -= 0.4f * d
            text.textSize = pillTextSize
        }
        val pillW = (text.measureText(countText) + 20f * d).coerceAtMost(maxTextW)
        tempRect.set(contentLeft, pillTop, contentLeft + pillW, pillTop + pillH)
        fill.color = Color.argb(if (box == ConsoleBox.GB) 195 else 135, 18, 18, 22)
        canvas.drawRoundRect(tempRect, 999f, 999f, fill)
        fill.color = Color.parseColor(if (readyCount == liveItems.size) "#3DDC84" else "#F2A93B")
        canvas.drawCircle(tempRect.left + 8f * d, tempRect.centerY(), 3.0f * d, fill)
        text.color = Color.WHITE
        canvas.drawText(countText, tempRect.left + 15f * d, tempRect.centerY() + pillTextSize * 0.34f, text)

        // Right side: Recessed showcase window displaying miniature icons of the box's handhelds
        fill.color = Color.argb(125, 16, 16, 20)
        canvas.drawRoundRect(windowRect, 9f * d, 9f * d, fill)
        stroke.color = Color.argb(95, 255, 255, 255)
        stroke.strokeWidth = 1f * d
        canvas.drawRoundRect(windowRect, 9f * d, 9f * d, stroke)

        val pad = 7f * d
        val cols = if (items.size <= 2) items.size else if (items.size == 4) 2 else 3
        val rows = if (items.size == 4) 2 else 1
        val cellW = (windowRect.width() - pad * (cols + 1)) / cols
        val cellH = (windowRect.height() - pad * (rows + 1)) / rows
        for (i in items.indices) {
            val item = items[i]
            val c = i % cols
            val rw = i / cols
            val cx = windowRect.left + pad + c * (cellW + pad)
            val cy = windowRect.top + pad + rw * (cellH + pad)
            val miniBounds = RectF(cx, cy, cx + cellW, cy + cellH)
            canvas.save()
            drawMiniConsoleSilhouette(canvas, miniBounds, item, d, compact = true)
            canvas.restore()
        }
    }

    private fun drawOpenBoxContents(
        canvas: Canvas,
        box: ConsoleBox,
        w: Float,
        headerBot: Float,
        shelfAreaBot: Float,
        d: Float
    ) {
        visibleItems = LibraryCatalog.itemsIn(box)
        while (itemRects.size < visibleItems.size) itemRects.add(RectF())

        val shelfAreaH = (shelfAreaBot - headerBot).coerceAtLeast(300f)
        val rowCount = when (visibleItems.size) {
            4 -> 2
            3 -> 2
            else -> 1
        }
        val rowH = shelfAreaH / rowCount.coerceAtLeast(2)
        val plankH = 20f * d
        val sideMargin = w * 0.09f
        val gap = w * 0.07f

        // Always draw 2 wooden shelf rows for visual consistency with the oak bookcase
        val shelvesToDraw = 2
        for (row in 0 until shelvesToDraw) {
            val rowTop = headerBot + row * (shelfAreaH / 2f)
            val rowBot = rowTop + (shelfAreaH / 2f)
            val plankTop = rowBot - plankH

            drawShelfShadow(canvas, w, rowTop, d)

            val rowItems: List<Int> = when (visibleItems.size) {
                2 -> if (row == 0) listOf(0, 1) else emptyList()
                3 -> if (row == 0) listOf(0, 1) else listOf(2)
                else -> if (row == 0) listOf(0, 1) else listOf(2, 3)
            }

            if (rowItems.isNotEmpty()) {
                val maxCardW = (w - sideMargin * 2f - gap) / 2f
                val maxCardH = (plankTop - rowTop - 28f * d).coerceAtLeast(120f * d)
                for (slot in rowItems.indices) {
                    val idx = rowItems[slot]
                    val item = visibleItems[idx]
                    val isWide = item.form == MiniForm.LANDSCAPE_GBA || item.form == MiniForm.MICRO
                    val cardW = if (rowItems.size == 1 && isWide) {
                        (w - sideMargin * 2f).coerceAtMost(maxCardW * 1.55f)
                    } else {
                        maxCardW
                    }
                    val cardH = when (item.form) {
                        MiniForm.MICRO -> (cardW * 0.56f).coerceAtMost(maxCardH * 0.68f)
                        MiniForm.LANDSCAPE_GBA -> (cardW * 0.72f).coerceAtMost(maxCardH * 0.80f)
                        MiniForm.VERTICAL -> (maxCardW * 1.30f).coerceAtMost(maxCardH)
                    }
                    val totalRowW = if (rowItems.size == 1) cardW else (maxCardW * 2f + gap)
                    val rowStart = (w - totalRowW) / 2f
                    val left = rowStart + slot * (maxCardW + gap)
                    val bottom = plankTop - 2f * d
                    val top = bottom - cardH
                    itemRects[idx].set(left, top, left + cardW, bottom)

                    val isPressed = idx == pressedItemIdx && !longPressFired
                    val scale = if (isPressed) 0.96f else 1f
                    canvas.save()
                    canvas.scale(scale, scale, itemRects[idx].centerX(), itemRects[idx].centerY())

                    fill.color = Color.argb(115, 24, 14, 4)
                    tempRect.set(left + 6f * d, bottom - 6f * d, left + cardW - 4f * d, bottom + 5f * d)
                    canvas.drawOval(tempRect, fill)

                    drawMiniConsoleSilhouette(canvas, itemRects[idx], item, d, compact = false)
                    canvas.restore()
                }
            }

            drawShelfPlank(canvas, w, plankTop, plankH, d)
        }
    }

    private fun drawMiniConsoleSilhouette(
        canvas: Canvas,
        bounds: RectF,
        item: LibraryItem,
        d: Float,
        compact: Boolean
    ) {
        val rect = if (compact) {
            // Fit aspect nicely inside showcase cell
            val aspect = when (item.form) {
                MiniForm.MICRO -> 1.9f
                MiniForm.LANDSCAPE_GBA -> 1.55f
                MiniForm.VERTICAL -> 0.72f
            }
            val bw = bounds.width()
            val bh = bounds.height()
            val w: Float
            val h: Float
            if (bw / bh > aspect) {
                h = bh; w = h * aspect
            } else {
                w = bw; h = w / aspect
            }
            RectF(bounds.centerX() - w / 2f, bounds.centerY() - h / 2f, bounds.centerX() + w / 2f, bounds.centerY() + h / 2f)
        } else {
            bounds
        }

        val cw = rect.width()
        val ch = rect.height()
        val r = (minOf(cw, ch) * 0.14f).coerceAtLeast(3f * d)

        if (item.isPlaceholder && !compact) {
            fill.alpha = 232
        }
        fill.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(Color.parseColor(item.bodyTop), Color.parseColor(item.bodyBot)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, fill)
        fill.shader = null
        fill.alpha = 255

        stroke.color = Color.argb(if (item.isPlaceholder) 90 else 120, 255, 255, 255)
        stroke.strokeWidth = if (compact) 1f * d else 1.4f * d
        canvas.drawRoundRect(rect, r, r, stroke)

        if (item.form == MiniForm.VERTICAL) {
            // Vertical handheld layout (DMG, GBP, GBL, GBC, SGB, SGB2, GBA SP)
            val padX = cw * 0.11f
            val padTop = ch * 0.08f
            val bezelH = ch * 0.44f
            tempRect.set(rect.left + padX, rect.top + padTop, rect.right - padX, rect.top + padTop + bezelH)
            fill.color = Color.parseColor(item.bezelHex)
            canvas.drawRoundRect(tempRect, r * 0.55f, r * 0.55f, fill)

            val lPad = cw * 0.045f
            tempRect.inset(lPad, lPad)
            fill.color = Color.parseColor(item.screenHex)
            canvas.drawRect(tempRect, fill)

            if (item.consoleType?.isSgb == true) {
                val rgb = intArrayOf(Color.parseColor("#D9363E"), Color.parseColor("#3CB35A"), Color.parseColor("#3B7BE0"))
                val dotR = if (compact) 1.3f * d else 2.3f * d
                for (i in 0..2) {
                    fill.color = rgb[i]
                    canvas.drawCircle(
                        rect.left + padX + (if (compact) 4f + i * 3.8f else 8f + i * 7f) * d,
                        rect.top + padTop + (if (compact) 3f else 5f) * d,
                        dotR, fill
                    )
                }
            }

            val ctrlY = rect.top + ch * 0.67f
            val dpCx = rect.left + cw * 0.28f
            val dpSz = cw * 0.11f
            fill.color = Color.parseColor(item.dpadHex)
            canvas.drawRect(dpCx - dpSz, ctrlY - dpSz * 0.34f, dpCx + dpSz, ctrlY + dpSz * 0.34f, fill)
            canvas.drawRect(dpCx - dpSz * 0.34f, ctrlY - dpSz, dpCx + dpSz * 0.34f, ctrlY + dpSz, fill)

            val abR = cw * 0.068f
            fill.color = Color.parseColor(item.accentHex)
            canvas.drawCircle(rect.right - cw * 0.32f, ctrlY + abR * 0.4f, abR, fill)
            canvas.drawCircle(rect.right - cw * 0.19f, ctrlY - abR * 0.4f, abR, fill)
        } else {
            // Horizontal layout (Original GBA / Game Boy Micro)
            val sW = if (item.form == MiniForm.MICRO) cw * 0.42f else cw * 0.48f
            val sH = if (item.form == MiniForm.MICRO) ch * 0.56f else ch * 0.58f
            tempRect.set(rect.centerX() - sW / 2f, rect.centerY() - sH / 2f - ch * 0.04f, rect.centerX() + sW / 2f, rect.centerY() + sH / 2f - ch * 0.04f)
            fill.color = Color.parseColor(item.bezelHex)
            canvas.drawRoundRect(tempRect, r * 0.35f, r * 0.35f, fill)
            val inset = minOf(cw, ch) * 0.035f
            tempRect.inset(inset, inset)
            fill.color = Color.parseColor(item.screenHex)
            canvas.drawRect(tempRect, fill)

            val dpCx = rect.left + cw * 0.15f
            val dpCy = rect.centerY() - ch * 0.03f
            val dpSz = minOf(cw, ch) * 0.14f
            fill.color = Color.parseColor(item.dpadHex)
            canvas.drawRect(dpCx - dpSz, dpCy - dpSz * 0.34f, dpCx + dpSz, dpCy + dpSz * 0.34f, fill)
            canvas.drawRect(dpCx - dpSz * 0.34f, dpCy - dpSz, dpCx + dpSz * 0.34f, dpCy + dpSz, fill)

            val abR = minOf(cw, ch) * 0.085f
            fill.color = Color.parseColor(item.accentHex)
            canvas.drawCircle(rect.right - cw * 0.18f, dpCy + abR * 0.55f, abR, fill)
            canvas.drawCircle(rect.right - cw * 0.10f, dpCy - abR * 0.55f, abR, fill)
        }

        if (compact) {
            if (item.isPlaceholder) {
                fill.color = Color.argb(120, 0, 0, 0)
                canvas.drawRoundRect(rect, r, r, fill)
            }
            return
        }

        // Bottom name plaque + status dot / placeholder tag
        val plaqueH = (ch * 0.19f).coerceIn(22f * d, 30f * d)
        tempRect.set(rect.left + 6f * d, rect.bottom - plaqueH - 6f * d, rect.right - 6f * d, rect.bottom - 6f * d)
        fill.color = Color.argb(195, 20, 16, 12)
        canvas.drawRoundRect(tempRect, 6f * d, 6f * d, fill)

        val console = item.consoleType
        text.textAlign = Paint.Align.CENTER
        text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        if (console != null) {
            val ready = BiosManager.hasConsoleBios(context, console)
            text.textSize = (plaqueH * 0.48f).coerceAtLeast(10f * d)
            text.color = Color.WHITE
            canvas.drawText(item.shortName, tempRect.centerX() - 4f * d, tempRect.centerY() + text.textSize * 0.34f, text)
            fill.color = Color.parseColor(if (ready) "#3DDC84" else "#F2A93B")
            canvas.drawCircle(tempRect.right - 9f * d, tempRect.centerY(), 3.6f * d, fill)
        } else {
            text.textSize = (plaqueH * 0.44f).coerceAtLeast(9.5f * d)
            text.color = Color.parseColor("#E6DCCB")
            canvas.drawText(item.shortName, tempRect.centerX(), tempRect.centerY() + text.textSize * 0.34f, text)
        }

        // Corner pill for placeholders (e.g. "JP • SOON", "SOON", "SOON • NO GB/GBC")
        val note = item.badgeNote
        if (note != null) {
            text.textSize = 8.4f * d
            text.textAlign = Paint.Align.CENTER
            val pw = (text.measureText(note) + 12f * d).coerceAtMost(rect.width() - 10f * d)
            val ph = 15.5f * d
            val px = rect.centerX() - pw / 2f
            val py = rect.top + 5f * d
            tempRect.set(px, py, px + pw, py + ph)
            fill.color = Color.argb(215, 32, 24, 18)
            canvas.drawRoundRect(tempRect, 999f, 999f, fill)
            stroke.color = Color.argb(140, 242, 210, 140)
            stroke.strokeWidth = 0.8f * d
            canvas.drawRoundRect(tempRect, 999f, 999f, stroke)
            text.color = Color.parseColor("#F5DFB0")
            canvas.drawText(note, tempRect.centerX(), tempRect.centerY() + 2.9f * d, text)
        }
    }

    private fun drawShelfShadow(canvas: Canvas, w: Float, rowTop: Float, d: Float) {
        fill.shader = LinearGradient(
            0f, rowTop, 0f, rowTop + 26f * d,
            intArrayOf(Color.argb(115, 28, 16, 4), Color.argb(0, 28, 16, 4)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, rowTop, w, rowTop + 26f * d, fill)
        fill.shader = null
    }

    private fun drawShelfPlank(canvas: Canvas, w: Float, plankTop: Float, plankH: Float, d: Float) {
        fill.shader = LinearGradient(
            0f, plankTop, 0f, plankTop + plankH,
            intArrayOf(
                Color.parseColor("#E3C291"),
                Color.parseColor("#C99E67"),
                Color.parseColor("#A87943"),
                Color.parseColor("#754E24")
            ),
            floatArrayOf(0f, 0.25f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, plankTop, w, plankTop + plankH, fill)
        fill.shader = null
        stroke.color = Color.argb(135, 255, 240, 210)
        stroke.strokeWidth = 1.5f * d
        canvas.drawLine(0f, plankTop + 1f, w, plankTop + 1f, stroke)
    }

    private fun drawHeader(
        canvas: Canvas,
        w: Float,
        headerTop: Float,
        headerH: Float,
        headerBot: Float,
        d: Float,
        box: ConsoleBox?
    ) {
        fill.shader = LinearGradient(
            0f, 0f, 0f, headerBot,
            intArrayOf(
                Color.parseColor("#EED2A5"),
                Color.parseColor("#DCB57D"),
                Color.parseColor("#C99A5C"),
                Color.parseColor("#A4763E")
            ),
            floatArrayOf(0f, 0.35f, 0.85f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, headerBot, fill)
        fill.shader = null

        stroke.strokeWidth = 1f * d
        for (i in 0 until 7) {
            val gy = headerTop + (i + 1) * (headerH / 8f)
            stroke.color = Color.argb(24, 110, 68, 24)
            canvas.drawLine(0f, gy, w, gy, stroke)
        }

        fill.shader = LinearGradient(
            0f, headerBot, 0f, headerBot + 10f * d,
            intArrayOf(Color.argb(130, 30, 18, 4), Color.argb(0, 30, 18, 4)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, headerBot, w, headerBot + 10f * d, fill)
        fill.shader = null

        var titleX = 20f * d
        val btnH = 38f * d
        val btnR = 8f * d
        if (box != null) {
            val backW = 42f * d
            backBtnRect.set(
                14f * d,
                headerTop + (headerH - btnH) / 2f,
                14f * d + backW,
                headerTop + (headerH + btnH) / 2f
            )
            fill.shader = LinearGradient(
                0f, backBtnRect.top, 0f, backBtnRect.bottom,
                intArrayOf(
                    Color.parseColor(if (pressedBack) "#A27742" else "#C99F66"),
                    Color.parseColor(if (pressedBack) "#7A5224" else "#9E723C")
                ),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(backBtnRect, btnR, btnR, fill)
            fill.shader = null
            stroke.color = Color.parseColor("#5B3A16")
            stroke.strokeWidth = 1.4f * d
            canvas.drawRoundRect(backBtnRect, btnR, btnR, stroke)

            text.textAlign = Paint.Align.CENTER
            text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            text.textSize = 24f * d
            text.color = Color.parseColor("#FFF4DF")
            canvas.drawText("‹", backBtnRect.centerX(), backBtnRect.centerY() + 7.5f * d, text)
            titleX = backBtnRect.right + 14f * d
        } else {
            backBtnRect.setEmpty()
        }

        val headerTitle = if (box == null) "EveryBoy" else "${box.label} Box"
        text.textAlign = Paint.Align.LEFT
        text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        text.textSize = 26f * d
        val titleY = headerTop + headerH * 0.65f
        text.color = Color.argb(110, 255, 244, 220)
        canvas.drawText(headerTitle, titleX, titleY + 1.5f * d, text)
        text.color = Color.parseColor("#543414")
        canvas.drawText(headerTitle, titleX, titleY, text)

        // Beveled wooden Menu icon button (☰) on top-right
        val btnW = 46f * d
        val btnGap = 8f * d
        menuBtnRect.set(
            w - 16f * d - btnW,
            headerTop + (headerH - btnH) / 2f,
            w - 16f * d,
            headerTop + (headerH + btnH) / 2f
        )
        fill.shader = LinearGradient(
            0f, menuBtnRect.top, 0f, menuBtnRect.bottom,
            intArrayOf(
                Color.parseColor(if (pressedMenu) "#A27742" else "#C99F66"),
                Color.parseColor(if (pressedMenu) "#7A5224" else "#9E723C")
            ),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(menuBtnRect, btnR, btnR, fill)
        fill.shader = null
        stroke.color = Color.parseColor("#5B3A16")
        stroke.strokeWidth = 1.4f * d
        canvas.drawRoundRect(menuBtnRect, btnR, btnR, stroke)

        stroke.color = Color.parseColor("#FFF4DF")
        stroke.strokeWidth = 2.6f * d
        stroke.strokeCap = Paint.Cap.ROUND
        val lx1 = menuBtnRect.left + 12f * d
        val lx2 = menuBtnRect.right - 12f * d
        for (k in -1..1) {
            val ly = menuBtnRect.centerY() + k * 7f * d
            canvas.drawLine(lx1, ly, lx2, ly, stroke)
        }
        stroke.strokeCap = Paint.Cap.BUTT

        // Beveled wooden Settings gear icon button directly left of ☰
        settingsBtnRect.set(
            menuBtnRect.left - btnGap - btnW,
            headerTop + (headerH - btnH) / 2f,
            menuBtnRect.left - btnGap,
            headerTop + (headerH + btnH) / 2f
        )
        fill.shader = LinearGradient(
            0f, settingsBtnRect.top, 0f, settingsBtnRect.bottom,
            intArrayOf(
                Color.parseColor(if (pressedSettings) "#A27742" else "#C99F66"),
                Color.parseColor(if (pressedSettings) "#7A5224" else "#9E723C")
            ),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(settingsBtnRect, btnR, btnR, fill)
        fill.shader = null
        stroke.color = Color.parseColor("#5B3A16")
        stroke.strokeWidth = 1.4f * d
        canvas.drawRoundRect(settingsBtnRect, btnR, btnR, stroke)

        drawGearIcon(canvas, settingsBtnRect.centerX(), settingsBtnRect.centerY(), 11.2f * d)
    }

    private fun drawGearIcon(canvas: Canvas, cx: Float, cy: Float, outerR: Float) {
        val teeth = 8
        val innerR = outerR * 0.72f
        val holeR = outerR * 0.34f
        val step = (Math.PI * 2.0) / teeth
        gearPath.reset()
        for (i in 0 until teeth) {
            val a0 = i * step
            val a1 = a0 + step * 0.22
            val a2 = a0 + step * 0.42
            val a3 = a0 + step * 0.64
            val x0 = cx + (kotlin.math.cos(a0) * innerR).toFloat()
            val y0 = cy + (kotlin.math.sin(a0) * innerR).toFloat()
            val x1 = cx + (kotlin.math.cos(a1) * outerR).toFloat()
            val y1 = cy + (kotlin.math.sin(a1) * outerR).toFloat()
            val x2 = cx + (kotlin.math.cos(a2) * outerR).toFloat()
            val y2 = cy + (kotlin.math.sin(a2) * outerR).toFloat()
            val x3 = cx + (kotlin.math.cos(a3) * innerR).toFloat()
            val y3 = cy + (kotlin.math.sin(a3) * innerR).toFloat()
            if (i == 0) gearPath.moveTo(x0, y0) else gearPath.lineTo(x0, y0)
            gearPath.lineTo(x1, y1)
            gearPath.lineTo(x2, y2)
            gearPath.lineTo(x3, y3)
        }
        gearPath.close()
        gearPath.addCircle(cx, cy, holeR, Path.Direction.CCW)
        gearPath.fillType = Path.FillType.EVEN_ODD
        fill.color = Color.parseColor("#FFF4DF")
        canvas.drawPath(gearPath, fill)
        gearPath.fillType = Path.FillType.WINDING
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressFired = false
                if (menuBtnRect.insetContains(x, y, 8f)) {
                    pressedMenu = true
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    invalidate()
                    return true
                }
                if (settingsBtnRect.insetContains(x, y, 8f)) {
                    pressedSettings = true
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    invalidate()
                    return true
                }
                if (activeBox != null && !backBtnRect.isEmpty && backBtnRect.insetContains(x, y, 10f)) {
                    pressedBack = true
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    invalidate()
                    return true
                }
                if (activeBox == null) {
                    for (i in boxRects.indices) {
                        if (boxRects[i].contains(x, y)) {
                            pressedBoxIdx = i
                            invalidate()
                            return true
                        }
                    }
                } else {
                    for (i in visibleItems.indices) {
                        if (itemRects[i].contains(x, y)) {
                            pressedItemIdx = i
                            invalidate()
                            postDelayed(longPressRunnable, 480L)
                            return true
                        }
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedBoxIdx in boxRects.indices && !boxRects[pressedBoxIdx].contains(x, y)) {
                    pressedBoxIdx = -1
                    invalidate()
                }
                if (pressedItemIdx in visibleItems.indices && !itemRects[pressedItemIdx].contains(x, y)) {
                    removeCallbacks(longPressRunnable)
                    pressedItemIdx = -1
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                if (pressedMenu) {
                    pressedMenu = false
                    invalidate()
                    if (menuBtnRect.insetContains(x, y, 14f)) onMenuTap?.invoke()
                    return true
                }
                if (pressedSettings) {
                    pressedSettings = false
                    invalidate()
                    if (settingsBtnRect.insetContains(x, y, 14f)) onSettingsTap?.invoke()
                    return true
                }
                if (pressedBack) {
                    pressedBack = false
                    invalidate()
                    if (!backBtnRect.isEmpty && backBtnRect.insetContains(x, y, 18f)) {
                        activeBox = null
                    }
                    return true
                }
                if (activeBox == null) {
                    val idx = pressedBoxIdx
                    pressedBoxIdx = -1
                    invalidate()
                    if (idx in boxes.indices && boxRects[idx].contains(x, y)) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        activeBox = boxes[idx]
                    }
                    return true
                } else {
                    val idx = pressedItemIdx
                    pressedItemIdx = -1
                    invalidate()
                    if (idx in visibleItems.indices && !longPressFired && itemRects[idx].contains(x, y)) {
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onItemTap?.invoke(visibleItems[idx])
                    }
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                pressedBoxIdx = -1
                pressedItemIdx = -1
                pressedBack = false
                pressedSettings = false
                pressedMenu = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun RectF.insetContains(x: Float, y: Float, pad: Float): Boolean {
        return x >= left - pad && x <= right + pad && y >= top - pad && y <= bottom + pad
    }
}
