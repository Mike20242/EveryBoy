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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Skeuomorphic wooden-bookshelf console library inspired by the classic iOS Newsstand UI.
 * - Tap any handheld to launch it straight into its live BIOS startup screen.
 * - Hold (long-press) any handheld to open its editorial wiki & release history.
 * - Tap the top-right menu icon (☰) for BIOS Manager, GBA BIOS selection, and info.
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
            onConsoleTap = { launchConsole(it) }
            onConsoleHold = { console ->
                ConsoleWikiSheet.show(this@LibraryActivity, console) {
                    launchConsole(console)
                }
            }
            onMenuTap = { showLibraryMenu() }
        }
        setContentView(shelfView)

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

    private fun showLibraryMenu() {
        val actions = mutableListOf<ModernMenuSheet.MenuAction>()
        actions += ModernMenuSheet.MenuAction(
            icon = "⚙",
            title = "BIOS Manager",
            subtitle = "Import or manage console BIOS files (incl. gbc_bios.bin & gba_proto_bios.gba)"
        ) {
            startActivity(Intent(this, BiosImportActivity::class.java))
        }

        if (BiosManager.isInstalled(this, BiosManager.Slot.GBA_PROTO)) {
            val useProto = prefs.getBoolean("gba_use_proto_bios", false)
            actions += ModernMenuSheet.MenuAction(
                icon = "🧪",
                title = "GBA Prototype BIOS",
                subtitle = if (useProto) "Using gba_proto_bios.gba" else "Using retail gba_bios.bin",
                toggleState = useProto
            ) {
                val next = !useProto
                prefs.edit().putBoolean("gba_use_proto_bios", next).apply()
                EveryBoyNative.setGbaUseProtoBios(next)
            }
        }

        actions += ModernMenuSheet.MenuAction(
            icon = "📖",
            title = "Console Wiki",
            subtitle = "Long-press any handheld on the bookshelf to read its history"
        ) {
            ConsoleWikiSheet.show(this, ConsoleType.DMG) { launchConsole(ConsoleType.DMG) }
        }

        ModernMenuSheet(
            context = this,
            console = ConsoleType.GBC,
            romLoaded = false,
            romTitle = "Console Library",
            biosReady = BiosManager.hasAnyCoreBios(this),
            actions = actions
        ).show()
    }
}

/**
 * Custom Canvas renderer producing a warm skeuomorphic oak-wood bookshelf library
 * matching the aesthetic of the classic iOS Newsstand shelf.
 */
private class NewsstandLibraryView(context: Context) : View(context) {

    var topInset = 0
        set(value) { field = value; requestLayout(); invalidate() }
    var bottomInset = 0
        set(value) { field = value; requestLayout(); invalidate() }

    var onConsoleTap: ((ConsoleType) -> Unit)? = null
    var onConsoleHold: ((ConsoleType) -> Unit)? = null
    var onMenuTap: (() -> Unit)? = null

    private val consoles = listOf(
        ConsoleType.DMG, ConsoleType.MGB,
        ConsoleType.GBC, ConsoleType.SGB,
        ConsoleType.SGB2, ConsoleType.GBA
    )
    private val cardRects = Array(consoles.size) { RectF() }
    private val menuBtnRect = RectF()
    private val tempRect = RectF()
    private val tempPath = Path()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)

    private var pressedIdx = -1
    private var pressedMenu = false
    private var longPressFired = false
    private val longPressRunnable = Runnable {
        if (pressedIdx in consoles.indices) {
            longPressFired = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onConsoleHold?.invoke(consoles[pressedIdx])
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

        // Subtle vertical wood-grain streaks
        stroke.strokeWidth = 1.5f * d
        for (i in 0 until 24) {
            val gx = (i + 0.5f) * (w / 24f)
            stroke.color = Color.argb(if (i % 3 == 0) 20 else 10, 62, 36, 12)
            canvas.drawLine(gx, headerBot, gx, h, stroke)
        }

        // 2) Wooden shelf rows (3 rows × 2 handhelds each)
        val shelfAreaH = (shelfAreaBot - headerBot).coerceAtLeast(300f)
        val rowH = shelfAreaH / 3f
        val plankH = 20f * d
        val cardSideMargin = w * 0.10f
        val cardGap = w * 0.08f
        val cardW = (w - cardSideMargin * 2f - cardGap) / 2f

        for (row in 0..2) {
            val rowTop = headerBot + row * rowH
            val rowBot = rowTop + rowH
            val plankTop = rowBot - plankH

            // Recessed shadow under upper shelf
            fill.shader = LinearGradient(
                0f, rowTop, 0f, rowTop + 26f * d,
                intArrayOf(Color.argb(115, 28, 16, 4), Color.argb(0, 28, 16, 4)),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, rowTop, w, rowTop + 26f * d, fill)
            fill.shader = null

            // Left & right handheld console items resting right on top of the wooden shelf
            val cardH = (plankTop - rowTop - 22f * d).coerceAtMost(cardW * 1.38f)
            for (col in 0..1) {
                val idx = row * 2 + col
                val console = consoles[idx]
                val left = cardSideMargin + col * (cardW + cardGap)
                val bottom = plankTop - 2f * d
                val top = bottom - cardH
                cardRects[idx].set(left, top, left + cardW, bottom)

                val isPressed = idx == pressedIdx && !longPressFired
                val scale = if (isPressed) 0.96f else 1f
                canvas.save()
                canvas.scale(scale, scale, cardRects[idx].centerX(), cardRects[idx].centerY())
                // Soft contact shadow on wooden shelf plank
                fill.color = Color.argb(110, 24, 14, 4)
                tempRect.set(left + 6f * d, bottom - 6f * d, left + cardW - 4f * d, bottom + 5f * d)
                canvas.drawOval(tempRect, fill)
                drawMiniatureHandheld(canvas, cardRects[idx], console, d)
                canvas.restore()
            }

            // 3D beveled oak shelf plank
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
            // Crisp top specular highlight along shelf lip
            stroke.color = Color.argb(135, 255, 240, 210)
            stroke.strokeWidth = 1.5f * d
            canvas.drawLine(0f, plankTop + 1f, w, plankTop + 1f, stroke)
        }

        // 3) Skeuomorphic light-oak Newsstand top header bar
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

        // Subtle horizontal wood grain on header bar
        stroke.strokeWidth = 1f * d
        for (i in 0 until 7) {
            val gy = headerTop + (i + 1) * (headerH / 8f)
            stroke.color = Color.argb(24, 110, 68, 24)
            canvas.drawLine(0f, gy, w, gy, stroke)
        }

        // Header bottom shadow lip
        fill.shader = LinearGradient(
            0f, headerBot, 0f, headerBot + 10f * d,
            intArrayOf(Color.argb(130, 30, 18, 4), Color.argb(0, 30, 18, 4)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, headerBot, w, headerBot + 10f * d, fill)
        fill.shader = null

        // Engraved dark-brown "EveryBoy" title (matching iOS Newsstand "Newsstand" look)
        text.textAlign = Paint.Align.LEFT
        text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        text.textSize = 26f * d
        val titleY = headerTop + headerH * 0.65f
        text.color = Color.argb(110, 255, 244, 220)
        canvas.drawText("EveryBoy", 20f * d, titleY + 1.5f * d, text)
        text.color = Color.parseColor("#543414")
        canvas.drawText("EveryBoy", 20f * d, titleY, text)

        // Beveled wooden Menu icon button (☰) on top-right
        val btnW = 46f * d
        val btnH = 38f * d
        val btnR = 8f * d
        menuBtnRect.set(w - 18f * d - btnW, headerTop + (headerH - btnH) / 2f, w - 18f * d, headerTop + (headerH + btnH) / 2f)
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

        // Crisp ☰ hamburger lines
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

        // 4) Wooden footer hint
        fill.color = Color.parseColor("#4B3117")
        canvas.drawRect(0f, shelfAreaBot, w, h, fill)
        text.textAlign = Paint.Align.CENTER
        text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        text.textSize = 12f * d
        text.color = Color.parseColor("#DFC79F")
        canvas.drawText(
            "Tap a console to play  •  Hold for history & specs",
            w / 2f,
            shelfAreaBot + footerH * 0.60f,
            text
        )
    }

    private fun drawMiniatureHandheld(canvas: Canvas, rect: RectF, c: ConsoleType, d: Float) {
        val cw = rect.width()
        val ch = rect.height()
        val ready = BiosManager.hasConsoleBios(context, c)

        val (bodyTop, bodyBot, screenColor, accentHex) = when (c) {
            ConsoleType.DMG -> arrayOf("#DDDBD4", "#B3B1A9", "#7F9124", "#B71D68")
            ConsoleType.MGB -> arrayOf("#DCDBD7", "#A8A7A2", "#B8C496", "#2C2E31")
            ConsoleType.GBC -> arrayOf("#957DB5", "#5C467A", "#23252A", "#2997D8")
            ConsoleType.SGB -> arrayOf("#34373D", "#121317", "#1F2229", "#D9363E")
            ConsoleType.SGB2 -> arrayOf("#2F4159", "#111926", "#182438", "#4A90E2")
            ConsoleType.GBA -> arrayOf("#3C94EC", "#12488E", "#121419", "#9ED2FF")
        }

        // Miniature handheld body
        val r = cw * 0.09f
        fill.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            intArrayOf(Color.parseColor(bodyTop), Color.parseColor(bodyBot)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, fill)
        fill.shader = null
        stroke.color = Color.argb(110, 255, 255, 255)
        stroke.strokeWidth = 1.4f * d
        canvas.drawRoundRect(rect, r, r, stroke)

        // Screen bezel & mini LCD
        val padX = cw * 0.11f
        val padTop = ch * 0.08f
        val bezelH = ch * 0.44f
        tempRect.set(rect.left + padX, rect.top + padTop, rect.right - padX, rect.top + padTop + bezelH)
        fill.color = when (c) {
            ConsoleType.DMG -> Color.parseColor("#6D7078")
            ConsoleType.MGB -> Color.parseColor("#A4A29C")
            else -> Color.parseColor("#131519")
        }
        canvas.drawRoundRect(tempRect, r * 0.55f, r * 0.55f, fill)

        val lPad = cw * 0.045f
        tempRect.inset(lPad, lPad)
        fill.color = Color.parseColor(screenColor)
        canvas.drawRect(tempRect, fill)

        // RGB ovals on Pocketvision SGB / SGB2 mini TVs
        if (c.isSgb) {
            val rgb = intArrayOf(Color.parseColor("#D9363E"), Color.parseColor("#3CB35A"), Color.parseColor("#3B7BE0"))
            for (i in 0..2) {
                fill.color = rgb[i]
                canvas.drawCircle(rect.left + padX + (8f + i * 7f) * d, rect.top + padTop + 5f * d, 2.3f * d, fill)
            }
        }

        // Mini D-pad & A/B buttons
        val ctrlY = rect.top + ch * 0.67f
        val dpCx = rect.left + cw * 0.28f
        val dpSz = cw * 0.11f
        fill.color = if (c == ConsoleType.GBA) Color.parseColor("#1658AB") else Color.parseColor("#24262C")
        canvas.drawRect(dpCx - dpSz, ctrlY - dpSz * 0.34f, dpCx + dpSz, ctrlY + dpSz * 0.34f, fill)
        canvas.drawRect(dpCx - dpSz * 0.34f, ctrlY - dpSz, dpCx + dpSz * 0.34f, ctrlY + dpSz, fill)

        val abR = cw * 0.068f
        fill.color = Color.parseColor(accentHex)
        canvas.drawCircle(rect.right - cw * 0.32f, ctrlY + abR * 0.4f, abR, fill)
        canvas.drawCircle(rect.right - cw * 0.19f, ctrlY - abR * 0.4f, abR, fill)

        // Name plaque at bottom of handheld card
        val plaqueH = ch * 0.16f
        tempRect.set(rect.left + 6f * d, rect.bottom - plaqueH - 6f * d, rect.right - 6f * d, rect.bottom - 6f * d)
        fill.color = Color.argb(185, 22, 16, 12)
        canvas.drawRoundRect(tempRect, 6f * d, 6f * d, fill)

        text.textAlign = Paint.Align.CENTER
        text.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        text.textSize = (plaqueH * 0.48f).coerceAtLeast(10f * d)
        text.color = Color.WHITE
        canvas.drawText(c.shortName, tempRect.centerX() - 4f * d, tempRect.centerY() + text.textSize * 0.34f, text)

        // BIOS ready indicator dot
        fill.color = Color.parseColor(if (ready) "#3DDC84" else "#F2A93B")
        canvas.drawCircle(tempRect.right - 9f * d, tempRect.centerY(), 3.6f * d, fill)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressFired = false
                if (menuBtnRect.insetContains(x, y, 10f)) {
                    pressedMenu = true
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    invalidate()
                    return true
                }
                for (i in cardRects.indices) {
                    if (cardRects[i].contains(x, y)) {
                        pressedIdx = i
                        invalidate()
                        postDelayed(longPressRunnable, 480L)
                        return true
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedIdx in cardRects.indices && !cardRects[pressedIdx].contains(x, y)) {
                    removeCallbacks(longPressRunnable)
                    pressedIdx = -1
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                if (pressedMenu) {
                    pressedMenu = false
                    invalidate()
                    if (menuBtnRect.insetContains(x, y, 18f)) onMenuTap?.invoke()
                    return true
                }
                val idx = pressedIdx
                pressedIdx = -1
                invalidate()
                if (idx in consoles.indices && !longPressFired && cardRects[idx].contains(x, y)) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onConsoleTap?.invoke(consoles[idx])
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                pressedIdx = -1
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
