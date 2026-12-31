package com.everyboy.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.content.res.ResourcesCompat
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * Multi-console EveryBoy handheld canvas featuring three faithful designs:
 * - DMG (Classic Original Game Boy — warm light grey shell, olive LCD, magenta A/B, diagonal speaker slots)
 * - GBC (Atomic Purple translucent Game Boy Color — internal PCB window, multicolor COLOR logo, dot grille)
 * - GBA (Flame Red Game Boy Advance SP clamshell — rubber bumpers, metallic hinge, L/R triggers, 4x4 speaker grid)
 */
class EveryBoyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Callbacks {
        fun onButtonsChanged(mask: Int)
        fun onScreenTapped()
        fun onMenuTapped()
        fun onConsoleSelected(console: ConsoleType)
    }

    var callbacks: Callbacks? = null

    var consoleType: ConsoleType = ConsoleType.GBC
        set(value) {
            if (field != value) {
                field = value
                compatMode160x144 = false
                compatStretchWide = false
                currentMask = 0
                rebuildBitmapForConsole()
                computeLayout(width.toFloat(), height.toFloat())
                invalidate()
            }
        }

    /**
     * When a GB or GBC cartridge is inserted into the Flame Red GBA SP, hardware switches
     * automatically to 160x144 GB/GBC compatibility mode right inside the GBA SP 3:2 display.
     */
    var compatMode160x144: Boolean = false
        private set

    /** Authentic GBA SP L/R trigger aspect toggle: false = Original 10:9, true = Wide 3:2. */
    var compatStretchWide: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    fun setCompatMode(enabled: Boolean) {
        if (compatMode160x144 != enabled) {
            compatMode160x144 = enabled
            if (!enabled) compatStretchWide = false
            rebuildBitmapForConsole()
            invalidate()
        }
    }

    var biosAvailable: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var topInset: Int = 0
        set(value) {
            field = value
            computeLayout(width.toFloat(), height.toFloat())
            invalidate()
        }

    var bottomInset: Int = 0
        set(value) {
            field = value
            computeLayout(width.toFloat(), height.toFloat())
            invalidate()
        }

    var romLoaded: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var romTitle: String = ""
        set(value) {
            field = value
            invalidate()
        }

    var showLcdGrid: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var gbaVideoBadge: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    @Volatile
    var debugFps: Float = 0f

    @Volatile
    var sgbHasCustomBorder: Boolean = false

    /** SameBoy-style border toggle: false = full 256×224 border, true = cropped 160×144 screen. */
    var sgbCropBorder: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (consoleType.isSgb) {
                    computeLayout(width.toFloat(), height.toFloat())
                }
                gridCacheW = -1
                invalidate()
            }
        }

    private val sgbCropSrcRect = Rect(48, 40, 208, 184)

    private val bitmapLock = Any()
    private var gridLines = FloatArray(0)
    private var gridCacheW = -1
    private var gridCacheH = -1
    private var gridCacheRect = RectF()

    private var lcdW: Int = 160
    private var lcdH: Int = 144
    private var lcdBitmap: Bitmap = Bitmap.createBitmap(160, 144, Bitmap.Config.ARGB_8888)
    private var lcdPixels: IntArray = IntArray(160 * 144)
    private val screenSrcRect = Rect(0, 0, 160, 144)

    private var currentMask: Int = 0
    private var pressedMenu: Boolean = false

    // Top console switcher pills (GB | GBP | GBC | SGB | SGB2 | GBA)
    private val switcherBarRect = RectF()
    private val switcherTabRects = Array(ConsoleType.entries.size) { RectF() }

    // Shared layout geometry
    private val shellRect = RectF()
    private val upperLidRect = RectF()
    private val hingeRect = RectF()
    private val lowerDeckRect = RectF()
    private val bezelRect = RectF()
    private val bezelPath = Path()
    private val screenRect = RectF()
    private val screenOuterRect = RectF()
    private val menuPillRect = RectF()
    private val menuBtnCenter = PointF()
    private var menuBtnRadius = 0f

    private val dpadCenter = PointF()
    private var dpadRadius = 0f
    private var dpadArmHalf = 0f

    private val btnBCenter = PointF()
    private val btnACenter = PointF()
    private var abRadius = 0f

    private val btnLRect = RectF()
    private val btnRRect = RectF()

    private val selectRect = RectF()
    private val startRect = RectF()
    private val selectCenter = PointF()
    private val startCenter = PointF()
    private var ssCircleRadius = 0f

    private val speakerCenter = PointF()
    private var speakerRadius = 0f
    private val powerLedCenter = PointF()
    private var powerLedRadius = 0f

    // Typography matched to Game Boy console & packaging references (Fonts In Use #60930):
    // Gill-Sans-style bold italic (Lato Black Italic) for "GAME BOY" wordmarks,
    // humanist bold (Lato Bold) for "Nintendo" & control labels,
    // Futura-style geometric sans (Jost) for "DOT MATRIX WITH STEREO SOUND" / "BATTERY" / "POWER".
    private val gbWordmarkFont: Typeface =
        ResourcesCompat.getFont(context, R.font.lato_black_italic)
            ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
    private val gbUiBoldFont: Typeface =
        ResourcesCompat.getFont(context, R.font.lato_bold)
            ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    private val gbFuturaFont: Typeface =
        ResourcesCompat.getFont(context, R.font.jost)
            ?: Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

    // Paints
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val lcdPaint = Paint().apply {
        isFilterBitmap = false
        isDither = false
        isAntiAlias = false
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint().apply {
        color = Color.argb(26, 0, 0, 0)
        strokeWidth = 1f
    }
    private val tempPath = Path()
    private val tempRect = RectF()

    // Cached shaders
    private var shellGradient: Shader? = null
    private var bezelGradient: Shader? = null
    private var edgeHighlight: Shader? = null

    private fun rebuildBitmapForConsole() {
        synchronized(bitmapLock) {
            if (consoleType == ConsoleType.GBA && compatMode160x144) {
                lcdW = 160
                lcdH = 144
            } else {
                lcdW = consoleType.screenWidth
                lcdH = consoleType.screenHeight
            }
            lcdBitmap = Bitmap.createBitmap(lcdW, lcdH, Bitmap.Config.ARGB_8888)
            lcdPixels = IntArray(lcdW * lcdH)
            screenSrcRect.set(0, 0, lcdW, lcdH)
            gridCacheW = -1
        }
    }

    fun getPixelBuffer(): IntArray = lcdPixels

    fun updateFrame(pixels: IntArray) {
        synchronized(bitmapLock) {
            if (pixels.size != lcdPixels.size) return
            if (pixels !== lcdPixels) {
                System.arraycopy(pixels, 0, lcdPixels, 0, lcdPixels.size)
            }
            lcdBitmap.setPixels(lcdPixels, 0, lcdW, 0, 0, lcdW, lcdH)
        }
        postInvalidateOnAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeLayout(w.toFloat(), h.toFloat())
    }

    private fun computeLayout(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        val safeTop = topInset.toFloat()
        val safeBottom = bottomInset.toFloat()

        // Compact floating console switcher bar above the handheld body
        val tabCount = ConsoleType.entries.size
        val switchH = 34f * resources.displayMetrics.density
        val switchW = min(w * 0.94f, 380f * resources.displayMetrics.density)
        val switchTop = safeTop + 6f * resources.displayMetrics.density
        switcherBarRect.set(
            w / 2f - switchW / 2f,
            switchTop,
            w / 2f + switchW / 2f,
            switchTop + switchH
        )
        val tabW = switchW / tabCount
        for (i in 0 until tabCount) {
            switcherTabRects[i].set(
                switcherBarRect.left + i * tabW + 2f,
                switcherBarRect.top + 3f,
                switcherBarRect.left + (i + 1) * tabW - 2f,
                switcherBarRect.bottom - 3f
            )
        }

        val bodyTop = switcherBarRect.bottom + 8f * resources.displayMetrics.density
        val bodyBottom = h - safeBottom - 8f * resources.displayMetrics.density
        val availH = (bodyBottom - bodyTop).coerceAtLeast(320f)
        val padX = w * 0.025f
        shellRect.set(padX, bodyTop, w - padX, bodyTop + availH)

        when (consoleType) {
            ConsoleType.DMG -> computeDmgLayout()
            ConsoleType.MGB -> computeMgbLayout()
            ConsoleType.GBC -> computeGbcLayout()
            ConsoleType.SGB, ConsoleType.SGB2 -> computeSgbLayout()
            ConsoleType.GBA -> computeGbaLayout()
        }
    }

    private fun computeDmgLayout() {
        val sw = shellRect.width()
        val sh = shellRect.height()

        shellGradient = LinearGradient(
            shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
            intArrayOf(
                Color.parseColor("#DDDBD4"),
                Color.parseColor("#D1CFC8"),
                Color.parseColor("#C3C1B9"),
                Color.parseColor("#B5B3AB")
            ),
            floatArrayOf(0f, 0.25f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )

        val bezelMarginX = sw * 0.055f
        val bezelTop = shellRect.top + sh * 0.065f
        val bezelW = sw - bezelMarginX * 2f
        val maxLcdW = bezelW * 0.69f
        val maxLcdH = sh * 0.355f
        val sW: Float
        val sH: Float
        if (maxLcdW / maxLcdH > (160f / 144f)) {
            sH = maxLcdH
            sW = sH * (160f / 144f)
        } else {
            sW = maxLcdW
            sH = sW * (144f / 160f)
        }
        val bezelPadTop = sH * 0.145f
        val bezelPadBot = sH * 0.135f
        bezelRect.set(
            shellRect.left + bezelMarginX,
            bezelTop,
            shellRect.right - bezelMarginX,
            bezelTop + bezelPadTop + sH + bezelPadBot
        )
        val lcdLeft = bezelRect.centerX() - sW * 0.46f
        screenRect.set(lcdLeft, bezelTop + bezelPadTop, lcdLeft + sW, bezelTop + bezelPadTop + sH)
        screenOuterRect.set(
            screenRect.left - sw * 0.012f,
            screenRect.top - sw * 0.012f,
            screenRect.right + sw * 0.012f,
            screenRect.bottom + sw * 0.012f
        )

        powerLedCenter.set(
            bezelRect.left + (screenOuterRect.left - bezelRect.left) * 0.44f,
            screenRect.top + sH * 0.32f
        )
        powerLedRadius = (sw * 0.013f).coerceAtLeast(4f)

        bezelGradient = LinearGradient(
            bezelRect.left, bezelRect.top, bezelRect.right, bezelRect.bottom,
            intArrayOf(
                Color.parseColor("#8A8D95"),
                Color.parseColor("#73767E"),
                Color.parseColor("#5E6169")
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        val controlsTop = bezelRect.bottom
        val controlsH = (shellRect.bottom - controlsTop).coerceAtLeast(200f)

        // Menu pill tucked right beside/under wordmark
        val pillW = sw * 0.22f
        val pillH = (controlsH * 0.062f).coerceIn(24f, 38f)
        menuPillRect.set(
            shellRect.right - bezelMarginX - pillW,
            controlsTop + controlsH * 0.055f,
            shellRect.right - bezelMarginX,
            controlsTop + controlsH * 0.055f + pillH
        )

        dpadRadius = min(sw * 0.165f, controlsH * 0.20f)
        dpadArmHalf = dpadRadius * 0.34f
        dpadCenter.set(shellRect.left + sw * 0.245f, controlsTop + controlsH * 0.37f)

        abRadius = min(sw * 0.095f, controlsH * 0.12f)
        val abMidX = shellRect.left + sw * 0.76f
        val abMidY = controlsTop + controlsH * 0.36f
        btnBCenter.set(abMidX - abRadius * 1.25f, abMidY + abRadius * 0.58f)
        btnACenter.set(abMidX + abRadius * 1.25f, abMidY - abRadius * 0.58f)

        val ssW = sw * 0.145f
        val ssH = (controlsH * 0.044f).coerceIn(18f, 30f)
        val ssY = controlsTop + controlsH * 0.675f
        val ssGap = sw * 0.06f
        selectRect.set(
            shellRect.centerX() - ssGap / 2f - ssW - sw * 0.04f,
            ssY - ssH / 2f,
            shellRect.centerX() - ssGap / 2f - sw * 0.04f,
            ssY + ssH / 2f
        )
        startRect.set(
            shellRect.centerX() + ssGap / 2f - sw * 0.04f,
            ssY - ssH / 2f,
            shellRect.centerX() + ssGap / 2f + ssW - sw * 0.04f,
            ssY + ssH / 2f
        )

        speakerRadius = min(sw * 0.16f, controlsH * 0.18f)
        speakerCenter.set(shellRect.right - sw * 0.22f, shellRect.bottom - controlsH * 0.16f)
    }

    // Layout faithful to gbpocket-reference.jpg (metallic silver MGB-001)
    private fun computeMgbLayout() {
        val sw = shellRect.width()
        val sh = shellRect.height()

        shellGradient = LinearGradient(
            shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
            intArrayOf(
                Color.parseColor("#DCDBD7"),
                Color.parseColor("#CECECA"),
                Color.parseColor("#BEBEBA"),
                Color.parseColor("#AAA9A5")
            ),
            floatArrayOf(0f, 0.28f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )

        val bezelMarginX = sw * 0.068f
        val bezelTop = shellRect.top + sh * 0.062f
        val bezelW = sw - bezelMarginX * 2f
        val maxLcdW = bezelW * 0.77f
        val maxLcdH = sh * 0.37f
        val sW: Float
        val sH: Float
        if (maxLcdW / maxLcdH > (160f / 144f)) {
            sH = maxLcdH
            sW = sH * (160f / 144f)
        } else {
            sW = maxLcdW
            sH = sW * (144f / 160f)
        }
        val bezelPadTop = sH * 0.09f
        val bezelPadBot = sH * 0.18f
        bezelRect.set(
            shellRect.left + bezelMarginX,
            bezelTop,
            shellRect.right - bezelMarginX,
            bezelTop + bezelPadTop + sH + bezelPadBot
        )
        val lcdLeft = bezelRect.centerX() - sW / 2f
        screenRect.set(lcdLeft, bezelTop + bezelPadTop, lcdLeft + sW, bezelTop + bezelPadTop + sH)
        screenOuterRect.set(
            screenRect.left - sw * 0.01f,
            screenRect.top - sw * 0.01f,
            screenRect.right + sw * 0.01f,
            screenRect.bottom + sw * 0.01f
        )

        powerLedCenter.set(shellRect.left + sw * 0.19f, shellRect.top + sh * 0.032f)
        powerLedRadius = (sw * 0.011f).coerceAtLeast(3.5f)

        bezelGradient = LinearGradient(
            bezelRect.left, bezelRect.top, bezelRect.right, bezelRect.bottom,
            intArrayOf(
                Color.parseColor("#C2C0BA"),
                Color.parseColor("#B0AEA8"),
                Color.parseColor("#9C9A94")
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )

        val controlsTop = bezelRect.bottom
        val controlsH = (shellRect.bottom - controlsTop).coerceAtLeast(200f)

        val pillW = sw * 0.22f
        val pillH = (controlsH * 0.062f).coerceIn(24f, 38f)
        menuPillRect.set(
            shellRect.right - bezelMarginX - pillW,
            controlsTop + controlsH * 0.05f,
            shellRect.right - bezelMarginX,
            controlsTop + controlsH * 0.05f + pillH
        )

        dpadRadius = min(sw * 0.155f, controlsH * 0.19f)
        dpadArmHalf = dpadRadius * 0.34f
        dpadCenter.set(shellRect.left + sw * 0.235f, controlsTop + controlsH * 0.365f)

        abRadius = min(sw * 0.09f, controlsH * 0.115f)
        val abMidX = shellRect.left + sw * 0.77f
        val abMidY = controlsTop + controlsH * 0.355f
        btnBCenter.set(abMidX - abRadius * 1.32f, abMidY + abRadius * 0.52f)
        btnACenter.set(abMidX + abRadius * 1.32f, abMidY - abRadius * 0.52f)

        val ssW = sw * 0.135f
        val ssH = (controlsH * 0.036f).coerceIn(14f, 24f)
        val ssY = controlsTop + controlsH * 0.675f
        val ssGap = sw * 0.065f
        selectRect.set(
            shellRect.centerX() - ssGap / 2f - ssW,
            ssY - ssH / 2f,
            shellRect.centerX() - ssGap / 2f,
            ssY + ssH / 2f
        )
        startRect.set(
            shellRect.centerX() + ssGap / 2f,
            ssY - ssH / 2f,
            shellRect.centerX() + ssGap / 2f + ssW,
            ssY + ssH / 2f
        )

        speakerRadius = min(sw * 0.145f, controlsH * 0.165f)
        speakerCenter.set(shellRect.right - sw * 0.185f, shellRect.bottom - controlsH * 0.15f)
    }

    private fun computeSgbLayout() {
        val sw = shellRect.width()
        val sh = shellRect.height()
        val isSgb2 = consoleType == ConsoleType.SGB2

        shellGradient = if (isSgb2) {
            LinearGradient(
                shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
                intArrayOf(
                    Color.parseColor("#4F84C4"),
                    Color.parseColor("#3D6CA8"),
                    Color.parseColor("#2B4F80"),
                    Color.parseColor("#1D365C")
                ),
                floatArrayOf(0f, 0.3f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
                intArrayOf(
                    Color.parseColor("#D5D2CB"),
                    Color.parseColor("#C2BFB8"),
                    Color.parseColor("#ABA8A2"),
                    Color.parseColor("#93908A")
                ),
                floatArrayOf(0f, 0.3f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        val bezelMarginX = sw * 0.045f
        val bezelTop = shellRect.top + sh * 0.048f
        val bezelW = sw - bezelMarginX * 2f
        val maxLcdW = bezelW * 0.90f
        val maxLcdH = sh * 0.42f
        val aspect = if (sgbCropBorder) (160f / 144f) else (256f / 224f)
        val sW: Float
        val sH: Float
        if (maxLcdW / maxLcdH > aspect) {
            sH = maxLcdH
            sW = sH * aspect
        } else {
            sW = maxLcdW
            sH = sW / aspect
        }
        val padX = sw * 0.028f
        val padY = sh * 0.016f
        bezelRect.set(
            shellRect.left + bezelMarginX,
            bezelTop,
            shellRect.right - bezelMarginX,
            bezelTop + padY * 2f + sH
        )
        screenRect.set(
            bezelRect.centerX() - sW / 2f,
            bezelRect.top + padY,
            bezelRect.centerX() + sW / 2f,
            bezelRect.top + padY + sH
        )
        screenOuterRect.set(
            screenRect.left - sw * 0.008f,
            screenRect.top - sw * 0.008f,
            screenRect.right + sw * 0.008f,
            screenRect.bottom + sw * 0.008f
        )

        bezelGradient = LinearGradient(
            bezelRect.left, bezelRect.top, bezelRect.right, bezelRect.bottom,
            intArrayOf(
                Color.parseColor("#1D1E22"),
                Color.parseColor("#111215")
            ),
            null,
            Shader.TileMode.CLAMP
        )

        val controlsTop = bezelRect.bottom
        val controlsH = (shellRect.bottom - controlsTop).coerceAtLeast(180f)

        val pillW = sw * 0.24f
        val pillH = (controlsH * 0.072f).coerceIn(26f, 40f)
        menuPillRect.set(
            shellRect.centerX() - pillW / 2f,
            controlsTop + controlsH * 0.06f,
            shellRect.centerX() + pillW / 2f,
            controlsTop + controlsH * 0.06f + pillH
        )

        dpadRadius = min(sw * 0.16f, controlsH * 0.21f)
        dpadArmHalf = dpadRadius * 0.34f
        dpadCenter.set(shellRect.left + sw * 0.245f, controlsTop + controlsH * 0.44f)

        abRadius = min(sw * 0.095f, controlsH * 0.13f)
        val abMidX = shellRect.left + sw * 0.76f
        val abMidY = controlsTop + controlsH * 0.43f
        btnBCenter.set(abMidX - abRadius * 1.25f, abMidY + abRadius * 0.55f)
        btnACenter.set(abMidX + abRadius * 1.25f, abMidY - abRadius * 0.55f)

        val ssW = sw * 0.145f
        val ssH = (controlsH * 0.048f).coerceIn(18f, 30f)
        val ssY = controlsTop + controlsH * 0.78f
        val ssGap = sw * 0.08f
        selectRect.set(shellRect.centerX() - ssGap / 2f - ssW, ssY - ssH / 2f, shellRect.centerX() - ssGap / 2f, ssY + ssH / 2f)
        startRect.set(shellRect.centerX() + ssGap / 2f, ssY - ssH / 2f, shellRect.centerX() + ssGap / 2f + ssW, ssY + ssH / 2f)
    }

    private fun computeGbcLayout() {
        val sw = shellRect.width()
        val sh = shellRect.height()

        shellGradient = LinearGradient(
            shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
            intArrayOf(
                Color.parseColor("#8D76AB"),
                Color.parseColor("#A592BE"),
                Color.parseColor("#8A74A8"),
                Color.parseColor("#765F94"),
                Color.parseColor("#5C467A")
            ),
            floatArrayOf(0f, 0.24f, 0.56f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )
        edgeHighlight = LinearGradient(
            shellRect.left, shellRect.top, shellRect.right, shellRect.top,
            intArrayOf(
                Color.argb(120, 232, 220, 250),
                Color.argb(20, 255, 255, 255),
                Color.argb(0, 255, 255, 255),
                Color.argb(15, 255, 255, 255),
                Color.argb(110, 225, 210, 248)
            ),
            floatArrayOf(0f, 0.08f, 0.5f, 0.92f, 1f),
            Shader.TileMode.CLAMP
        )

        val bezelMarginX = sw * 0.055f
        val bezelTop = shellRect.top + sh * 0.04f
        val bezelW = sw - bezelMarginX * 2f
        val maxLcdW = bezelW * 0.72f
        val maxLcdH = sh * 0.365f
        val sW: Float
        val sH: Float
        if (maxLcdW / maxLcdH > (160f / 144f)) {
            sH = maxLcdH
            sW = sH * (160f / 144f)
        } else {
            sW = maxLcdW
            sH = sW * (144f / 160f)
        }

        val bezelPadTop = sH * 0.135f
        val bezelLogoSpace = sH * 0.25f
        bezelRect.set(
            shellRect.left + bezelMarginX,
            bezelTop,
            shellRect.right - bezelMarginX,
            bezelTop + bezelPadTop + sH + bezelLogoSpace
        )
        val lcdLeft = (bezelRect.centerX() - sW * 0.465f).coerceIn(
            bezelRect.left + bezelW * 0.165f,
            bezelRect.right - bezelW * 0.085f - sW
        )
        screenRect.set(lcdLeft, bezelTop + bezelPadTop, lcdLeft + sW, bezelTop + bezelPadTop + sH)
        screenOuterRect.set(
            screenRect.left - sw * 0.014f,
            screenRect.top - sw * 0.014f,
            screenRect.right + sw * 0.014f,
            screenRect.bottom + sw * 0.014f
        )

        val cr = sw * 0.055f
        val curveDip = sh * 0.022f
        bezelPath.reset()
        bezelPath.moveTo(bezelRect.left + cr, bezelRect.top)
        bezelPath.lineTo(bezelRect.right - cr, bezelRect.top)
        bezelPath.quadTo(bezelRect.right, bezelRect.top, bezelRect.right, bezelRect.top + cr)
        bezelPath.lineTo(bezelRect.right, bezelRect.bottom - cr * 0.9f)
        bezelPath.quadTo(
            bezelRect.right, bezelRect.bottom,
            bezelRect.right - cr * 0.9f, bezelRect.bottom - curveDip * 0.2f
        )
        bezelPath.quadTo(
            bezelRect.centerX(), bezelRect.bottom + curveDip,
            bezelRect.left + cr * 0.9f, bezelRect.bottom - curveDip * 0.2f
        )
        bezelPath.quadTo(
            bezelRect.left, bezelRect.bottom,
            bezelRect.left, bezelRect.bottom - cr * 0.9f
        )
        bezelPath.lineTo(bezelRect.left, bezelRect.top + cr)
        bezelPath.quadTo(bezelRect.left, bezelRect.top, bezelRect.left + cr, bezelRect.top)
        bezelPath.close()

        bezelGradient = LinearGradient(
            bezelRect.left, bezelRect.top, bezelRect.right, bezelRect.bottom,
            intArrayOf(
                Color.parseColor("#212328"),
                Color.parseColor("#14161B"),
                Color.parseColor("#0E1014")
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )

        powerLedCenter.set(
            bezelRect.left + (screenOuterRect.left - bezelRect.left) * 0.34f,
            screenRect.top + sH * 0.30f
        )
        powerLedRadius = (sw * 0.015f).coerceAtLeast(4f)

        val controlsTop = bezelRect.bottom + curveDip
        val controlsH = (shellRect.bottom - controlsTop).coerceAtLeast(200f)

        val pillW = sw * 0.27f
        val pillH = (controlsH * 0.072f).coerceIn(26f, 40f)
        val pillCy = controlsTop + controlsH * 0.085f
        menuPillRect.set(
            shellRect.centerX() - pillW / 2f,
            pillCy - pillH / 2f,
            shellRect.centerX() + pillW / 2f,
            pillCy + pillH / 2f
        )

        dpadRadius = min(sw * 0.162f, controlsH * 0.21f)
        dpadArmHalf = dpadRadius * 0.335f
        dpadCenter.set(shellRect.left + sw * 0.25f, controlsTop + controlsH * 0.35f)

        abRadius = min(sw * 0.092f, controlsH * 0.12f)
        val abMidX = shellRect.left + sw * 0.75f
        val abMidY = controlsTop + controlsH * 0.355f
        btnBCenter.set(abMidX - abRadius * 1.28f, abMidY + abRadius * 0.62f)
        btnACenter.set(abMidX + abRadius * 1.28f, abMidY - abRadius * 0.62f)

        val ssW = sw * 0.142f
        val ssH = (controlsH * 0.044f).coerceIn(18f, 30f)
        val ssY = controlsTop + controlsH * 0.665f
        val ssGap = sw * 0.055f
        selectRect.set(
            shellRect.centerX() - ssGap / 2f - ssW,
            ssY - ssH / 2f,
            shellRect.centerX() - ssGap / 2f,
            ssY + ssH / 2f
        )
        startRect.set(
            shellRect.centerX() + ssGap / 2f,
            ssY - ssH / 2f,
            shellRect.centerX() + ssGap / 2f + ssW,
            ssY + ssH / 2f
        )

        speakerRadius = min(sw * 0.145f, controlsH * 0.175f)
        speakerCenter.set(shellRect.right - sw * 0.24f, shellRect.bottom - controlsH * 0.18f)
    }

    private fun computeGbaLayout() {
        val sw = shellRect.width()
        val sh = shellRect.height()

        // Flame Red clamshell proportions inspired by gba-reference.png
        val hingeH = (sh * 0.064f).coerceIn(30f, 54f)
        val upperH = sh * 0.445f
        upperLidRect.set(shellRect.left, shellRect.top, shellRect.right, shellRect.top + upperH)
        hingeRect.set(
            shellRect.left - 2f,
            upperLidRect.bottom - 2f,
            shellRect.right + 2f,
            upperLidRect.bottom + hingeH
        )
        lowerDeckRect.set(
            shellRect.left,
            hingeRect.bottom - 2f,
            shellRect.right,
            shellRect.bottom
        )

        shellGradient = LinearGradient(
            shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
            intArrayOf(
                Color.parseColor("#D63644"),
                Color.parseColor("#BE2332"),
                Color.parseColor("#AA1B2A"),
                Color.parseColor("#971523")
            ),
            floatArrayOf(0f, 0.35f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )

        // Black glossy screen bezel inside upper lid (leaving room for 5 corner rubber bumpers)
        val bPadX = sw * 0.088f
        val bPadTop = upperH * 0.115f
        val bPadBot = upperH * 0.105f
        bezelRect.set(
            upperLidRect.left + bPadX,
            upperLidRect.top + bPadTop,
            upperLidRect.right - bPadX,
            upperLidRect.bottom - bPadBot
        )

        // Authentic 3:2 (240x160) GBA LCD
        val maxLcdW = bezelRect.width() * 0.90f
        val maxLcdH = bezelRect.height() * 0.78f
        val sW: Float
        val sH: Float
        if (maxLcdW / maxLcdH > (240f / 160f)) {
            sH = maxLcdH
            sW = sH * (240f / 160f)
        } else {
            sW = maxLcdW
            sH = sW * (160f / 240f)
        }
        val lcdTop = bezelRect.top + (bezelRect.height() * 0.84f - sH) / 2f
        screenRect.set(bezelRect.centerX() - sW / 2f, lcdTop, bezelRect.centerX() + sW / 2f, lcdTop + sH)
        screenOuterRect.set(screenRect.left - 3f, screenRect.top - 3f, screenRect.right + 3f, screenRect.bottom + 3f)

        // Lower deck controls
        val dh = lowerDeckRect.height()
        val dt = lowerDeckRect.top

        // L & R shoulder buttons tucked neatly at top corners of lower deck
        val lrW = sw * 0.22f
        val lrH = (dh * 0.088f).coerceIn(28f, 44f)
        btnLRect.set(
            lowerDeckRect.left + sw * 0.045f,
            dt + dh * 0.035f,
            lowerDeckRect.left + sw * 0.045f + lrW,
            dt + dh * 0.035f + lrH
        )
        btnRRect.set(
            lowerDeckRect.right - sw * 0.045f - lrW,
            dt + dh * 0.035f,
            lowerDeckRect.right - sw * 0.045f,
            dt + dh * 0.035f + lrH
        )

        // Signature centered SP brightness/menu button
        menuBtnRadius = min(sw * 0.044f, dh * 0.056f)
        menuBtnCenter.set(lowerDeckRect.centerX(), dt + dh * 0.11f)
        menuPillRect.set(
            menuBtnCenter.x - menuBtnRadius * 1.4f,
            menuBtnCenter.y - menuBtnRadius * 1.4f,
            menuBtnCenter.x + menuBtnRadius * 1.4f,
            menuBtnCenter.y + menuBtnRadius * 1.4f
        )

        // Power LED on right side edge
        powerLedCenter.set(lowerDeckRect.right - sw * 0.03f, dt + dh * 0.15f)
        powerLedRadius = (sw * 0.014f).coerceAtLeast(4f)

        // D-pad in recessed circular dish
        dpadRadius = min(sw * 0.158f, dh * 0.195f)
        dpadArmHalf = dpadRadius * 0.34f
        dpadCenter.set(lowerDeckRect.left + sw * 0.255f, dt + dh * 0.37f)

        // Angled B & A buttons inside stadium well
        abRadius = min(sw * 0.088f, dh * 0.11f)
        val abMidX = lowerDeckRect.left + sw * 0.745f
        val abMidY = dt + dh * 0.37f
        btnBCenter.set(abMidX - abRadius * 1.28f, abMidY + abRadius * 0.45f)
        btnACenter.set(abMidX + abRadius * 1.28f, abMidY - abRadius * 0.45f)

        // 4x4 speaker dot grid center
        speakerCenter.set(lowerDeckRect.centerX(), dt + dh * 0.625f)
        speakerRadius = min(sw * 0.11f, dh * 0.13f)

        // Two circular SELECT / START buttons near bottom center
        ssCircleRadius = min(sw * 0.048f, dh * 0.062f)
        val ssY = lowerDeckRect.bottom - dh * 0.135f
        val ssGap = sw * 0.19f
        selectCenter.set(lowerDeckRect.centerX() - ssGap / 2f, ssY)
        startCenter.set(lowerDeckRect.centerX() + ssGap / 2f, ssY)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val backdrop = when (consoleType) {
            ConsoleType.DMG -> Color.parseColor("#8D8B84")
            ConsoleType.MGB -> Color.parseColor("#7D7F82")
            ConsoleType.GBC -> Color.parseColor("#3E2D55")
            ConsoleType.SGB -> Color.parseColor("#2B263B")
            ConsoleType.SGB2 -> Color.parseColor("#182B47")
            ConsoleType.GBA -> Color.parseColor("#54101A")
        }
        canvas.drawColor(backdrop)

        drawConsoleSwitcher(canvas)

        when (consoleType) {
            ConsoleType.DMG -> drawDmgConsole(canvas)
            ConsoleType.MGB -> drawMgbConsole(canvas)
            ConsoleType.GBC -> drawGbcConsole(canvas)
            ConsoleType.SGB, ConsoleType.SGB2 -> drawSgbConsole(canvas)
            ConsoleType.GBA -> drawGbaConsole(canvas)
        }

        if (BuildConfig.DEBUG) {
            drawDebugFps(canvas)
        }
    }

    private fun drawDebugFps(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val fps = debugFps
        val label = if (fps > 0f) "%.1f FPS".format(fps) else "--.- FPS"
        val dotColor = when {
            fps >= 55f -> Color.parseColor("#3DDC84")
            fps >= 40f -> Color.parseColor("#F2A93B")
            else -> Color.parseColor("#FF5A65")
        }

        textPaint.textSize = 11.5f * density
        textPaint.typeface = Typeface.MONOSPACE
        textPaint.textAlign = Paint.Align.RIGHT
        val textW = textPaint.measureText(label)
        val padH = 8f * density
        val pillH = 22f * density
        val pillW = textW + padH * 2f + 10f * density
        val right = width - 10f * density
        val top = switcherBarRect.bottom + 6f * density
        tempRect.set(right - pillW, top, right, top + pillH)

        fillPaint.color = Color.argb(185, 16, 14, 22)
        canvas.drawRoundRect(tempRect, pillH / 2f, pillH / 2f, fillPaint)
        strokePaint.color = Color.argb(90, 255, 255, 255)
        strokePaint.strokeWidth = 1f
        canvas.drawRoundRect(tempRect, pillH / 2f, pillH / 2f, strokePaint)

        fillPaint.color = dotColor
        canvas.drawCircle(tempRect.left + padH + 2.5f * density, tempRect.centerY(), 3f * density, fillPaint)

        textPaint.color = Color.WHITE
        val fm = textPaint.fontMetrics
        val baseline = tempRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, tempRect.right - padH, baseline, textPaint)
    }

    private fun drawConsoleSwitcher(canvas: Canvas) {
        val r = switcherBarRect.height() / 2f
        fillPaint.color = Color.argb(120, 14, 12, 18)
        canvas.drawRoundRect(switcherBarRect, r, r, fillPaint)
        strokePaint.color = Color.argb(75, 255, 255, 255)
        strokePaint.strokeWidth = 1.5f
        canvas.drawRoundRect(switcherBarRect, r, r, strokePaint)

        val entries = ConsoleType.entries
        for (i in entries.indices) {
            val c = entries[i]
            val rect = switcherTabRects[i]
            val selected = c == consoleType
            if (selected) {
                fillPaint.color = when (c) {
                    ConsoleType.DMG -> Color.parseColor("#9BBC0F")
                    ConsoleType.MGB -> Color.parseColor("#C7C9CC")
                    ConsoleType.GBC -> Color.parseColor("#8F6EC2")
                    ConsoleType.SGB -> Color.parseColor("#7F6CC4")
                    ConsoleType.SGB2 -> Color.parseColor("#4A90E2")
                    ConsoleType.GBA -> Color.parseColor("#D63644")
                }
                canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, fillPaint)
            }
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textPaint.textSize = rect.height() * 0.37f
            textPaint.color = when {
                selected && (c == ConsoleType.DMG || c == ConsoleType.MGB) -> Color.parseColor("#182210")
                selected -> Color.WHITE
                else -> Color.argb(195, 235, 232, 240)
            }
            canvas.drawText(
                c.shortName,
                rect.centerX(),
                rect.centerY() + textPaint.textSize * 0.36f,
                textPaint
            )
        }
    }

    // ==================== 1. ORIGINAL GAME BOY (DMG) ====================

    private fun buildClassicShellPath(rect: RectF): Path {
        val sw = rect.width()
        val rTop = sw * 0.045f
        val rBotL = sw * 0.045f
        val rBotR = sw * 0.16f
        tempPath.reset()
        tempPath.moveTo(rect.left + rTop, rect.top)
        tempPath.lineTo(rect.right - rTop, rect.top)
        tempPath.quadTo(rect.right, rect.top, rect.right, rect.top + rTop)
        tempPath.lineTo(rect.right, rect.bottom - rBotR)
        tempPath.quadTo(rect.right, rect.bottom, rect.right - rBotR, rect.bottom)
        tempPath.lineTo(rect.left + rBotL, rect.bottom)
        tempPath.quadTo(rect.left, rect.bottom, rect.left, rect.bottom - rBotL)
        tempPath.lineTo(rect.left, rect.top + rTop)
        tempPath.quadTo(rect.left, rect.top, rect.left + rTop, rect.top)
        tempPath.close()
        return tempPath
    }

    private fun drawDmgConsole(canvas: Canvas) {
        val sw = shellRect.width()
        val sh = shellRect.height()
        val path = buildClassicShellPath(shellRect)

        // Shell body
        fillPaint.alpha = 255
        fillPaint.shader = shellGradient
        canvas.drawPath(path, fillPaint)
        fillPaint.shader = null

        // Classic top horizontal seam & subtle vertical corner notches
        strokePaint.color = Color.argb(90, 90, 88, 80)
        strokePaint.strokeWidth = 2.5f
        val topLineY = shellRect.top + sh * 0.036f
        canvas.drawLine(shellRect.left + sw * 0.01f, topLineY, shellRect.right - sw * 0.01f, topLineY, strokePaint)
        canvas.drawLine(shellRect.left + sw * 0.07f, shellRect.top, shellRect.left + sw * 0.07f, topLineY, strokePaint)
        canvas.drawLine(shellRect.right - sw * 0.07f, shellRect.top, shellRect.right - sw * 0.07f, topLineY, strokePaint)

        // Border highlight
        strokePaint.color = Color.argb(120, 255, 255, 250)
        strokePaint.strokeWidth = 2.5f
        canvas.drawPath(path, strokePaint)

        // Slate-grey screen bezel with classic rounded bottom-right curve
        val bPath = Path().apply {
            val br = sw * 0.03f
            val brBig = sw * 0.11f
            moveTo(bezelRect.left + br, bezelRect.top)
            lineTo(bezelRect.right - br, bezelRect.top)
            quadTo(bezelRect.right, bezelRect.top, bezelRect.right, bezelRect.top + br)
            lineTo(bezelRect.right, bezelRect.bottom - brBig)
            quadTo(bezelRect.right, bezelRect.bottom, bezelRect.right - brBig, bezelRect.bottom)
            lineTo(bezelRect.left + br, bezelRect.bottom)
            quadTo(bezelRect.left, bezelRect.bottom, bezelRect.left, bezelRect.bottom - br)
            lineTo(bezelRect.left, bezelRect.top + br)
            quadTo(bezelRect.left, bezelRect.top, bezelRect.left + br, bezelRect.top)
            close()
        }
        fillPaint.alpha = 255
        fillPaint.shader = bezelGradient
        canvas.drawPath(bPath, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(95, 55, 57, 64)
        strokePaint.strokeWidth = 2f
        canvas.drawPath(bPath, strokePaint)

        // Twin signature decorative stripes (magenta + navy) & DOT MATRIX text
        val stripeY1 = bezelRect.top + (screenOuterRect.top - bezelRect.top) * 0.40f
        val stripeY2 = stripeY1 + 5.5f
        val sLeft = bezelRect.left + sw * 0.04f
        val sRight = bezelRect.right - sw * 0.04f

        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbFuturaFont
        textPaint.letterSpacing = 0.03f
        textPaint.textSize = (sw * 0.022f).coerceAtLeast(8f)
        val dotLabel = "DOT MATRIX WITH STEREO SOUND"
        val dotW = textPaint.measureText(dotLabel) + 14f
        textPaint.color = Color.parseColor("#DFE2E8")
        canvas.drawText(dotLabel, bezelRect.centerX() + sw * 0.035f, stripeY2 + 1f, textPaint)
        textPaint.letterSpacing = 0f

        strokePaint.strokeWidth = 2.4f
        strokePaint.color = Color.parseColor("#8C2452")
        canvas.drawLine(sLeft, stripeY1, bezelRect.centerX() + sw * 0.035f - dotW / 2f, stripeY1, strokePaint)
        canvas.drawLine(bezelRect.centerX() + sw * 0.035f + dotW / 2f, stripeY1, sRight, stripeY1, strokePaint)
        strokePaint.color = Color.parseColor("#2A3A7E")
        canvas.drawLine(sLeft, stripeY2, bezelRect.centerX() + sw * 0.035f - dotW / 2f, stripeY2, strokePaint)
        canvas.drawLine(bezelRect.centerX() + sw * 0.035f + dotW / 2f, stripeY2, sRight, stripeY2, strokePaint)

        // BATTERY LED
        if (biosAvailable) {
            fillPaint.alpha = 255
            fillPaint.shader = RadialGradient(
                powerLedCenter.x, powerLedCenter.y, powerLedRadius * 2.8f,
                intArrayOf(Color.argb(190, 255, 50, 40), Color.argb(0, 255, 0, 0)),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawCircle(powerLedCenter.x, powerLedCenter.y, powerLedRadius * 2.8f, fillPaint)
            fillPaint.shader = null
            fillPaint.color = Color.parseColor("#E62A24")
        } else {
            fillPaint.color = Color.parseColor("#4C1F22")
        }
        canvas.drawCircle(powerLedCenter.x, powerLedCenter.y, powerLedRadius, fillPaint)
        textPaint.color = Color.parseColor("#DCE0E6")
        textPaint.typeface = gbFuturaFont
        textPaint.letterSpacing = 0.05f
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = (sw * 0.021f).coerceAtLeast(8f)
        canvas.drawText("BATTERY", powerLedCenter.x, powerLedCenter.y + powerLedRadius * 3.4f, textPaint)
        textPaint.letterSpacing = 0f

        // LCD Screen
        drawLcdCommon(canvas, "#6F7F1E", "#8A9C28", "#26360D")

        // Navy-blue "Nintendo GAME BOY™" wordmark matching original DMG photo & Gill Sans styling
        val logoY = bezelRect.bottom + (dpadCenter.y - dpadRadius - bezelRect.bottom) * 0.36f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = Color.parseColor("#1D2E76")
        textPaint.typeface = gbUiBoldFont
        textPaint.letterSpacing = -0.01f
        textPaint.textSize = (sw * 0.044f).coerceAtLeast(13f)
        canvas.drawText("Nintendo ", bezelRect.left, logoY, textPaint)
        val ninW = textPaint.measureText("Nintendo ")
        textPaint.typeface = gbWordmarkFont
        textPaint.letterSpacing = -0.03f
        textPaint.textSize = (sw * 0.062f).coerceAtLeast(17f)
        canvas.drawText("GAME BOY", bezelRect.left + ninW, logoY, textPaint)
        val gbW = textPaint.measureText("GAME BOY")
        textPaint.typeface = gbUiBoldFont
        textPaint.letterSpacing = 0f
        textPaint.textSize = (sw * 0.019f).coerceAtLeast(7f)
        canvas.drawText("TM", bezelRect.left + ninW + gbW + 2f, logoY, textPaint)

        // Menu pill (subtle grey embossed)
        drawSimpleMenuPill(canvas, Color.parseColor("#B6B4AC"), Color.parseColor("#1D2E76"), pressedMenu)

        // Navy-black D-Pad
        drawDpad(canvas, Color.argb(40, 60, 60, 60), "#25293A", "#151722", "#8E96B8")

        // Magenta B & A buttons (signature DMG Berry Red/Magenta!)
        val bPressed = (currentMask and 0x20) != 0
        val aPressed = (currentMask and 0x10) != 0
        // Angled recessed oval well
        canvas.save()
        canvas.rotate(-25f, (btnBCenter.x + btnACenter.x) / 2f, (btnBCenter.y + btnACenter.y) / 2f)
        val wellW = hypot(btnACenter.x - btnBCenter.x, btnACenter.y - btnBCenter.y) + abRadius * 2.55f
        val wellH = abRadius * 2.5f
        tempRect.set(
            (btnBCenter.x + btnACenter.x) / 2f - wellW / 2f,
            (btnBCenter.y + btnACenter.y) / 2f - wellH / 2f,
            (btnBCenter.x + btnACenter.x) / 2f + wellW / 2f,
            (btnBCenter.y + btnACenter.y) / 2f + wellH / 2f
        )
        fillPaint.color = Color.argb(45, 70, 68, 62)
        canvas.drawRoundRect(tempRect, wellH / 2f, wellH / 2f, fillPaint)
        canvas.restore()

        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, "#B71D68", "#7E1044", bPressed)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, "#B71D68", "#7E1044", aPressed)

        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.parseColor("#1D2E76")
        textPaint.typeface = gbWordmarkFont
        textPaint.textSize = (abRadius * 0.60f).coerceAtLeast(12f)
        canvas.drawText("B", btnBCenter.x + abRadius * 0.3f, btnBCenter.y + abRadius * 1.55f, textPaint)
        canvas.drawText("A", btnACenter.x + abRadius * 0.3f, btnACenter.y + abRadius * 1.55f, textPaint)

        // Grey angled SELECT / START pills
        drawPillControl(canvas, selectRect, "SELECT", (currentMask and 0x40) != 0, "#8E9098", "#5F6169", "#1D2E76")
        drawPillControl(canvas, startRect, "START", (currentMask and 0x80) != 0, "#8E9098", "#5F6169", "#1D2E76")

        // 6 diagonal recessed speaker slots
        drawDmgSpeakerSlots(canvas)
    }

    private fun drawDmgSpeakerSlots(canvas: Canvas) {
        val slotLen = speakerRadius * 1.25f
        val slotW = (speakerRadius * 0.12f).coerceAtLeast(5f)
        val spacing = speakerRadius * 0.31f
        canvas.save()
        canvas.translate(speakerCenter.x, speakerCenter.y)
        canvas.rotate(-30f)
        for (i in 0 until 6) {
            val x = (i - 2.5f) * spacing
            tempRect.set(x - slotW / 2f, -slotLen / 2f, x + slotW / 2f, slotLen / 2f)
            fillPaint.color = Color.argb(175, 48, 46, 42)
            canvas.drawRoundRect(tempRect, slotW / 2f, slotW / 2f, fillPaint)
            strokePaint.color = Color.argb(95, 240, 238, 232)
            strokePaint.strokeWidth = 1.5f
            canvas.drawRoundRect(tempRect, slotW / 2f, slotW / 2f, strokePaint)
        }
        canvas.restore()
    }

    // ==================== 1B. GAME BOY POCKET (MGB-001 SILVER) ====================

    private fun drawMgbConsole(canvas: Canvas) {
        val sw = shellRect.width()
        val sh = shellRect.height()
        val path = buildClassicShellPath(shellRect)

        // Brushed metallic silver shell
        fillPaint.alpha = 255
        fillPaint.shader = shellGradient
        canvas.drawPath(path, fillPaint)
        fillPaint.shader = null

        // Subtle outer specular rim
        strokePaint.color = Color.argb(120, 255, 255, 255)
        strokePaint.strokeWidth = 2f
        canvas.drawPath(path, strokePaint)

        // Iconic top-left "OFF •  • ON" slide switch indicator
        val indY = powerLedCenter.y
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.typeface = gbFuturaFont
        textPaint.textSize = (sh * 0.018f).coerceAtLeast(10f)
        textPaint.color = Color.parseColor("#55575A")
        canvas.drawText("OFF", powerLedCenter.x - sw * 0.045f, indY + textPaint.textSize * 0.35f, textPaint)
        fillPaint.color = Color.argb(120, 90, 92, 95)
        canvas.drawCircle(powerLedCenter.x - sw * 0.025f, indY, powerLedRadius * 0.65f, fillPaint)
        // Small power LED next to ON
        fillPaint.color = if (biosAvailable) Color.parseColor("#DF3545") else Color.parseColor("#5A4246")
        canvas.drawCircle(powerLedCenter.x + sw * 0.005f, indY, powerLedRadius, fillPaint)
        if (biosAvailable) {
            fillPaint.color = Color.argb(95, 255, 90, 100)
            canvas.drawCircle(powerLedCenter.x + sw * 0.005f, indY, powerLedRadius * 2.1f, fillPaint)
        }
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("ON", powerLedCenter.x + sw * 0.028f, indY + textPaint.textSize * 0.35f, textPaint)

        // Recessed warm-silver bezel (rounded bottom-right corner like reference photo!)
        val bezelPath = buildClassicShellPath(bezelRect)
        fillPaint.alpha = 255
        fillPaint.shader = bezelGradient
        canvas.drawPath(bezelPath, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(135, 70, 68, 64)
        strokePaint.strokeWidth = 2f
        canvas.drawPath(bezelPath, strokePaint)

        // Screen aperture (crisp Pocket olive-silver monochrome LCD)
        drawLcdCommon(canvas, "#C4CFA1", "#8B956D", "#1F1F1F")

        // Bottom-left bezel branding: "GAME BOY" + black rounded badge "pocket"
        val brandY = screenOuterRect.bottom + (bezelRect.bottom - screenOuterRect.bottom) * 0.60f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = Color.parseColor("#2A2B2E")
        textPaint.typeface = gbWordmarkFont
        textPaint.letterSpacing = -0.03f
        textPaint.textSize = (bezelRect.width() * 0.068f).coerceAtLeast(13f)
        val gbText = "GAME BOY"
        canvas.drawText(gbText, screenOuterRect.left, brandY, textPaint)
        val gbW = textPaint.measureText(gbText)

        textPaint.textSize = (bezelRect.width() * 0.043f).coerceAtLeast(9.5f)
        textPaint.letterSpacing = 0.01f
        val pkText = "pocket"
        val pkW = textPaint.measureText(pkText)
        val pkPadX = sw * 0.014f
        val pkH = textPaint.textSize * 1.18f
        tempRect.set(
            screenOuterRect.left + gbW + sw * 0.016f,
            brandY - pkH * 0.80f,
            screenOuterRect.left + gbW + sw * 0.016f + pkW + pkPadX * 2f,
            brandY + pkH * 0.20f
        )
        fillPaint.color = Color.parseColor("#232427")
        canvas.drawRoundRect(tempRect, pkH * 0.18f, pkH * 0.18f, fillPaint)
        textPaint.color = Color.parseColor("#E6E6E2")
        textPaint.typeface = gbWordmarkFont
        canvas.drawText(pkText, tempRect.left + pkPadX, brandY - textPaint.textSize * 0.05f, textPaint)
        textPaint.letterSpacing = 0f

        // Centered embossed "Nintendo" oval pill beneath bezel
        val ninY = bezelRect.bottom + (menuPillRect.centerY() - bezelRect.bottom).coerceAtLeast(sh * 0.042f)
        val ninW = sw * 0.28f
        val ninH = (sh * 0.032f).coerceIn(18f, 28f)
        tempRect.set(shellRect.centerX() - ninW / 2f, ninY - ninH / 2f, shellRect.centerX() + ninW / 2f, ninY + ninH / 2f)
        strokePaint.color = Color.argb(110, 90, 90, 88)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(tempRect, ninH / 2f, ninH / 2f, strokePaint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.parseColor("#6C6E70")
        textPaint.typeface = gbUiBoldFont
        textPaint.textSize = ninH * 0.56f
        canvas.drawText("Nintendo", tempRect.centerX(), tempRect.centerY() + textPaint.textSize * 0.35f, textPaint)

        drawSimpleMenuPill(canvas, Color.argb(175, 86, 88, 92), Color.WHITE, pressedMenu)

        // Matte black D-pad + 4 tiny embossed silver directional dots (from reference photo)
        drawDpad(canvas, Color.argb(85, 65, 65, 62), "#2B2D30", "#17181A", "#4A4D52")
        val dotDist = dpadRadius * 1.24f
        val dotR = (sw * 0.009f).coerceAtLeast(2.5f)
        fillPaint.color = Color.parseColor("#8D8E8C")
        canvas.drawCircle(dpadCenter.x, dpadCenter.y - dotDist, dotR, fillPaint)
        canvas.drawCircle(dpadCenter.x, dpadCenter.y + dotDist, dotR, fillPaint)
        canvas.drawCircle(dpadCenter.x - dotDist, dpadCenter.y, dotR, fillPaint)
        canvas.drawCircle(dpadCenter.x + dotDist, dpadCenter.y, dotR, fillPaint)

        // Matte black B / A buttons with clean labels underneath
        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, "#2D2F32", "#16171A", (currentMask and 0x20) != 0)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, "#2D2F32", "#16171A", (currentMask and 0x10) != 0)
        textPaint.color = Color.parseColor("#2A2B2E")
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = (abRadius * 0.56f).coerceAtLeast(11f)
        canvas.drawText("B", btnBCenter.x, btnBCenter.y + abRadius * 1.62f, textPaint)
        canvas.drawText("A", btnACenter.x, btnACenter.y + abRadius * 1.62f, textPaint)

        // Horizontal matte black SELECT / START pills matching gbpocket-reference.jpg
        drawFlatPillControl(canvas, selectRect, "SELECT", (currentMask and 0x40) != 0, "#2C2E31", "#17181A", "#2E3033")
        drawFlatPillControl(canvas, startRect, "START", (currentMask and 0x80) != 0, "#2C2E31", "#17181A", "#2E3033")

        // Iconic circular dot-matrix speaker grille in bottom-right corner
        drawMgbSpeakerDots(canvas)
    }

    private fun drawMgbSpeakerDots(canvas: Canvas) {
        val spacing = speakerRadius * 0.24f
        val dotR = (speakerRadius * 0.055f).coerceAtLeast(2f)
        fillPaint.color = Color.parseColor("#232427")
        for (ry in -3..3) {
            for (rx in -3..3) {
                val dist = hypot(rx.toFloat(), ry.toFloat())
                if (dist > 3.25f) continue
                canvas.drawCircle(
                    speakerCenter.x + rx * spacing,
                    speakerCenter.y + ry * spacing,
                    dotR,
                    fillPaint
                )
            }
        }
    }

    // ==================== 1C. SUPER GAME BOY / SGB2 (EXPERIMENTAL) ====================

    private fun drawSgbConsole(canvas: Canvas) {
        val sw = shellRect.width()
        val isSgb2 = consoleType == ConsoleType.SGB2
        val corner = sw * 0.055f

        // SNES-inspired body shell
        fillPaint.alpha = 255
        fillPaint.shader = shellGradient
        canvas.drawRoundRect(shellRect, corner, corner, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(if (isSgb2) 110 else 135, 255, 255, 255)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(shellRect, corner, corner, strokePaint)

        // Clean matte-black screen bezel framing the 256x224 SGB/SGB2 viewport (no extra text or LED)
        val bezelCorner = sw * 0.032f
        fillPaint.alpha = 255
        fillPaint.shader = bezelGradient
        canvas.drawRoundRect(bezelRect, bezelCorner, bezelCorner, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(90, 255, 255, 255)
        strokePaint.strokeWidth = 1.6f
        canvas.drawRoundRect(bezelRect, bezelCorner, bezelCorner, strokePaint)

        drawLcdCommon(
            canvas,
            if (isSgb2) "#1A2C4E" else "#262333",
            if (isSgb2) "#244374" else "#3B3552",
            "#EAE6F8"
        )

        drawSimpleMenuPill(
            canvas,
            Color.parseColor(if (isSgb2) "#1E3860" else "#4C446B"),
            Color.WHITE,
            pressedMenu
        )

        // D-pad & SNES-accented B / A buttons
        drawDpad(
            canvas,
            Color.argb(95, 20, 20, 28),
            if (isSgb2) "#2B323D" else "#423F4A",
            if (isSgb2) "#171C24" else "#26232E",
            if (isSgb2) "#5B9CE6" else "#7F6CC4"
        )
        val bTop = if (isSgb2) "#5BA3EA" else "#9685D6"
        val bBot = if (isSgb2) "#2B69AB" else "#6452A6"
        val aTop = if (isSgb2) "#4987CC" else "#7C68BD"
        val aBot = if (isSgb2) "#23538A" else "#4F3F87"
        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, bTop, bBot, (currentMask and 0x20) != 0)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, aTop, aBot, (currentMask and 0x10) != 0)

        val lblColor = if (isSgb2) "#D2E6FF" else "#3A3648"
        textPaint.color = Color.parseColor(lblColor)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = (abRadius * 0.56f).coerceAtLeast(11f)
        canvas.drawText("B", btnBCenter.x, btnBCenter.y + abRadius * 1.62f, textPaint)
        canvas.drawText("A", btnACenter.x, btnACenter.y + abRadius * 1.62f, textPaint)

        val ssHexTop = if (isSgb2) "#1D2C44" else "#4A4656"
        val ssHexBot = if (isSgb2) "#0E1726" else "#2D2A36"
        drawFlatPillControl(canvas, selectRect, "SELECT", (currentMask and 0x40) != 0, ssHexTop, ssHexBot, lblColor)
        drawFlatPillControl(canvas, startRect, "START", (currentMask and 0x80) != 0, ssHexTop, ssHexBot, lblColor)
    }

    private fun drawFlatPillControl(
        canvas: Canvas,
        rect: RectF,
        label: String,
        pressed: Boolean,
        topHex: String,
        botHex: String,
        labelHex: String
    ) {
        val r = rect.height() / 2f
        val dy = if (pressed) 2.5f else 0f
        if (!pressed) {
            fillPaint.color = Color.argb(105, 0, 0, 0)
            canvas.drawRoundRect(rect.left, rect.top + 3.5f, rect.right, rect.bottom + 3.5f, r, r, fillPaint)
        }
        fillPaint.color = Color.parseColor(if (pressed) botHex else topHex)
        canvas.drawRoundRect(rect.left, rect.top + dy, rect.right, rect.bottom + dy, r, r, fillPaint)
        strokePaint.color = Color.argb(80, 255, 255, 255)
        strokePaint.strokeWidth = 1.2f
        canvas.drawRoundRect(rect.left, rect.top + dy, rect.right, rect.bottom + dy, r, r, strokePaint)

        textPaint.color = Color.parseColor(labelHex)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = (rect.height() * 0.68f).coerceAtLeast(9f)
        canvas.drawText(label, rect.centerX(), rect.bottom + rect.height() * 1.15f, textPaint)
    }

    // ==================== 2. GAME BOY COLOR (ATOMIC PURPLE) ====================

    private fun drawGbcConsole(canvas: Canvas) {
        val sw = shellRect.width()
        val sh = shellRect.height()
        val path = buildClassicShellPath(shellRect)

        fillPaint.alpha = 255
        fillPaint.shader = shellGradient
        canvas.drawPath(path, fillPaint)
        fillPaint.shader = null

        // Subtle smoky inner vignette
        fillPaint.shader = RadialGradient(
            shellRect.centerX(), shellRect.top + sh * 0.45f, sw * 0.85f,
            intArrayOf(Color.argb(38, 224, 212, 245), Color.argb(0, 120, 96, 150), Color.argb(90, 42, 26, 66)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawPath(path, fillPaint)
        fillPaint.shader = null

        // Internal translucent PCB details
        canvas.save()
        canvas.clipPath(path)
        fillPaint.color = Color.argb(46, 50, 36, 72)
        tempRect.set(shellRect.left + sw * 0.08f, bezelRect.bottom - sh * 0.01f, shellRect.right - sw * 0.08f, shellRect.bottom - sh * 0.055f)
        canvas.drawRoundRect(tempRect, sw * 0.05f, sw * 0.05f, fillPaint)

        // Green PCB corner window under D-pad
        val pcbL = shellRect.left + sw * 0.065f
        val pcbT = dpadCenter.y + dpadRadius * 1.18f
        val pcbR = shellRect.left + sw * 0.295f
        val pcbB = (pcbT + sw * 0.22f).coerceAtMost(shellRect.bottom - sh * 0.09f)
        tempRect.set(pcbL, pcbT, pcbR, pcbB)
        fillPaint.color = Color.argb(72, 34, 98, 76)
        canvas.drawRoundRect(tempRect, sw * 0.016f, sw * 0.016f, fillPaint)
        fillPaint.color = Color.argb(65, 18, 28, 24)
        canvas.drawRect(pcbL + tempRect.width() * 0.12f, pcbT + tempRect.height() * 0.18f, pcbL + tempRect.width() * 0.44f, pcbT + tempRect.height() * 0.56f, fillPaint)
        canvas.drawRect(pcbL + tempRect.width() * 0.56f, pcbT + tempRect.height() * 0.48f, pcbL + tempRect.width() * 0.86f, pcbT + tempRect.height() * 0.82f, fillPaint)

        // Screw posts
        val postR = sw * 0.026f
        val posts = listOf(
            PointF(shellRect.left + sw * 0.09f, dpadCenter.y + dpadRadius * 0.72f),
            PointF(dpadCenter.x + dpadRadius * 1.12f, dpadCenter.y + dpadRadius * 0.52f),
            PointF(btnBCenter.x - abRadius * 0.35f, btnBCenter.y + abRadius * 1.65f),
            PointF(btnACenter.x + abRadius * 0.92f, btnACenter.y + abRadius * 1.35f),
            PointF(shellRect.centerX() - sw * 0.02f, selectRect.top - sw * 0.09f)
        )
        for (p in posts) {
            fillPaint.color = Color.argb(62, 62, 42, 92)
            canvas.drawCircle(p.x, p.y, postR, fillPaint)
            strokePaint.color = Color.argb(68, 224, 208, 248)
            strokePaint.strokeWidth = 2f
            canvas.drawCircle(p.x, p.y, postR * 0.78f, strokePaint)
        }

        // Speaker cone glow
        fillPaint.alpha = 255
        fillPaint.shader = RadialGradient(
            speakerCenter.x, speakerCenter.y, speakerRadius * 1.05f,
            intArrayOf(Color.argb(120, 212, 184, 128), Color.argb(95, 130, 114, 120), Color.argb(0, 68, 52, 86)),
            floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(speakerCenter.x, speakerCenter.y, speakerRadius * 1.05f, fillPaint)
        fillPaint.shader = null

        edgeHighlight?.let {
            fillPaint.alpha = 255
            fillPaint.shader = it
            canvas.drawRect(shellRect, fillPaint)
            fillPaint.shader = null
        }
        canvas.restore()

        // Arched charcoal bezel
        canvas.save()
        canvas.translate(0f, 3f)
        fillPaint.color = Color.argb(95, 20, 12, 34)
        canvas.drawPath(bezelPath, fillPaint)
        canvas.restore()
        fillPaint.alpha = 255
        fillPaint.shader = bezelGradient
        canvas.drawPath(bezelPath, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(80, 165, 172, 186)
        strokePaint.strokeWidth = 1.8f
        canvas.drawPath(bezelPath, strokePaint)

        // POWER LED + wave arcs
        if (biosAvailable) {
            fillPaint.alpha = 255
            fillPaint.shader = RadialGradient(
                powerLedCenter.x, powerLedCenter.y, powerLedRadius * 3f,
                intArrayOf(Color.argb(200, 255, 50, 40), Color.argb(0, 255, 0, 0)),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawCircle(powerLedCenter.x, powerLedCenter.y, powerLedRadius * 3f, fillPaint)
            fillPaint.shader = null
            fillPaint.color = Color.parseColor("#FF3830")
        } else {
            fillPaint.color = Color.parseColor("#4C1F22")
        }
        canvas.drawCircle(powerLedCenter.x, powerLedCenter.y, powerLedRadius, fillPaint)

        strokePaint.color = Color.parseColor("#9DA4AE")
        strokePaint.strokeWidth = (powerLedRadius * 0.35f).coerceAtLeast(1.8f)
        for (i in 1..3) {
            val r = powerLedRadius * (1.25f + i * 0.85f)
            tempRect.set(powerLedCenter.x - r, powerLedCenter.y - r, powerLedCenter.x + r, powerLedCenter.y + r)
            canvas.drawArc(tempRect, -34f, 68f, false, strokePaint)
        }
        textPaint.color = Color.parseColor("#9DA4AE")
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = gbFuturaFont
        textPaint.letterSpacing = 0.04f
        textPaint.textSize = (bezelRect.width() * 0.025f).coerceAtLeast(9f)
        canvas.drawText("POWER", powerLedCenter.x - powerLedRadius * 1.15f, powerLedCenter.y + powerLedRadius * 3.6f, textPaint)
        textPaint.letterSpacing = 0f

        // Multicolor GAME BOY COLOR wordmark
        drawGbcWordmark(canvas)

        // LCD
        drawLcdCommon(canvas, "#B6BEB0", "#C2C9BC", "#232C24")

        // Controls
        drawSimpleMenuPill(canvas, Color.argb(50, 232, 220, 250), Color.argb(190, 46, 30, 70), pressedMenu)
        drawDpad(canvas, Color.argb(65, 42, 28, 64), "#353841", "#1B1D22", "#D6C6EE")
        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, "#484B55", "#181A1F", (currentMask and 0x20) != 0)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, "#484B55", "#181A1F", (currentMask and 0x10) != 0)
        textPaint.color = Color.parseColor("#6E7280")
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = abRadius * 0.85f
        canvas.drawText("B", btnBCenter.x, btnBCenter.y + textPaint.textSize * 0.34f, textPaint)
        canvas.drawText("A", btnACenter.x, btnACenter.y + textPaint.textSize * 0.34f, textPaint)

        drawPillControl(canvas, selectRect, "SELECT", (currentMask and 0x40) != 0, "#2B2D34", "#181A1F", "#2A1A42")
        drawPillControl(canvas, startRect, "START", (currentMask and 0x80) != 0, "#2B2D34", "#181A1F", "#2A1A42")

        // Circular dot speaker grille
        val spacing = speakerRadius * 0.255f
        val dotR = spacing * 0.25f
        canvas.save()
        canvas.translate(speakerCenter.x, speakerCenter.y)
        canvas.rotate(-12f)
        for (row in -4..4) {
            for (col in -4..4) {
                if (abs(row) + abs(col) > 6) continue
                val x = col * spacing
                val y = row * spacing
                if (hypot(x, y) > speakerRadius * 0.96f) continue
                val alt = (row + col) % 2 == 0
                fillPaint.color = if (alt) Color.argb(175, 32, 22, 48) else Color.argb(135, 58, 42, 82)
                canvas.drawCircle(x, y, if (alt) dotR * 1.05f else dotR * 0.85f, fillPaint)
            }
        }
        canvas.restore()

        strokePaint.color = Color.argb(125, 232, 220, 250)
        strokePaint.strokeWidth = 3f
        canvas.drawPath(path, strokePaint)
    }

    private fun drawGbcWordmark(canvas: Canvas) {
        val logoY = screenOuterRect.bottom + (bezelRect.bottom - screenOuterRect.bottom) * 0.64f
        val baseSize = (bezelRect.width() * 0.064f).coerceAtLeast(17f)
        val gbText = "GAME BOY"
        textPaint.typeface = gbWordmarkFont
        textPaint.letterSpacing = -0.03f
        textPaint.textSize = baseSize * 0.86f
        textPaint.textAlign = Paint.Align.LEFT
        val gbGap = baseSize * 0.28f
        val gbW = textPaint.measureText(gbText) + gbGap
        val glyphs = listOf(
            Triple("C", "#C93275", -8f),
            Triple("O", "#7C4DB3", 6f),
            Triple("L", "#7BB635", -6f),
            Triple("O", "#E5C322", 8f),
            Triple("R", "#2997D8", -4f)
        )
        var cw = 0f
        textPaint.typeface = gbUiBoldFont
        textPaint.letterSpacing = 0f
        textPaint.textSize = baseSize
        for ((ch, _, _) in glyphs) cw += textPaint.measureText(ch) * 0.94f
        var cx = bezelRect.centerX() - (gbW + cw) / 2f
        textPaint.typeface = gbWordmarkFont
        textPaint.letterSpacing = -0.03f
        textPaint.textSize = baseSize * 0.86f
        textPaint.color = Color.parseColor("#A0A7B2")
        canvas.drawText(gbText, cx, logoY, textPaint)
        textPaint.letterSpacing = 0f
        cx += gbW
        textPaint.typeface = gbUiBoldFont
        textPaint.textSize = baseSize
        for ((ch, hex, ang) in glyphs) {
            val gw = textPaint.measureText(ch)
            canvas.save()
            canvas.translate(cx + gw * 0.48f, logoY)
            canvas.rotate(ang)
            textPaint.color = Color.parseColor(hex)
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(ch, 0f, 0f, textPaint)
            canvas.restore()
            cx += gw * 0.94f
        }
    }

    // ==================== 3. GAME BOY ADVANCE SP (FLAME RED) ====================

    private fun drawGbaConsole(canvas: Canvas) {
        val sw = shellRect.width()
        val rLid = sw * 0.048f

        // Upper lid
        fillPaint.alpha = 255
        fillPaint.shader = LinearGradient(
            upperLidRect.left, upperLidRect.top, upperLidRect.right, upperLidRect.bottom,
            intArrayOf(
                Color.parseColor("#D93B49"),
                Color.parseColor("#C22534"),
                Color.parseColor("#AD1C2A")
            ),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(upperLidRect, rLid, rLid, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(115, 255, 195, 200)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(upperLidRect, rLid, rLid, strokePaint)

        // 5 iconic matte-black rubber bumpers around SP upper lid
        val bumpR = (sw * 0.022f).coerceAtLeast(7f)
        val bOff = sw * 0.055f
        val bumpers = listOf(
            PointF(upperLidRect.left + bOff, upperLidRect.top + bOff),
            PointF(upperLidRect.centerX(), upperLidRect.top + bOff * 0.85f),
            PointF(upperLidRect.right - bOff, upperLidRect.top + bOff),
            PointF(upperLidRect.left + bOff, upperLidRect.bottom - bOff * 0.95f),
            PointF(upperLidRect.right - bOff, upperLidRect.bottom - bOff * 0.95f)
        )
        for (p in bumpers) {
            fillPaint.color = Color.parseColor("#18191D")
            canvas.drawCircle(p.x, p.y, bumpR, fillPaint)
            fillPaint.color = Color.argb(70, 255, 255, 255)
            canvas.drawCircle(p.x - bumpR * 0.28f, p.y - bumpR * 0.28f, bumpR * 0.26f, fillPaint)
        }

        // Glossy dark bezel on upper lid
        fillPaint.color = Color.parseColor("#121316")
        canvas.drawRoundRect(bezelRect, sw * 0.024f, sw * 0.024f, fillPaint)
        strokePaint.color = Color.argb(70, 255, 255, 255)
        strokePaint.strokeWidth = 1.6f
        canvas.drawRoundRect(bezelRect, sw * 0.024f, sw * 0.024f, strokePaint)

        // 240x160 3:2 LCD screen
        drawLcdCommon(canvas, "#3D4648", "#4B5557", "#D8E2E0")

        // "GAME BOY ADVANCE SP" wordmark beneath LCD (Gill-Sans-style bold italic)
        val logoY = screenOuterRect.bottom + (bezelRect.bottom - screenOuterRect.bottom) * 0.65f
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.parseColor("#C6CCD6")
        textPaint.typeface = gbWordmarkFont
        textPaint.textSize = (bezelRect.width() * 0.044f).coerceAtLeast(11f)
        textPaint.letterSpacing = 0.01f
        canvas.drawText("GAME BOY ADVANCE SP", bezelRect.centerX(), logoY, textPaint)
        textPaint.letterSpacing = 0f

        // Lower deck
        fillPaint.alpha = 255
        fillPaint.shader = LinearGradient(
            lowerDeckRect.left, lowerDeckRect.top, lowerDeckRect.right, lowerDeckRect.bottom,
            intArrayOf(
                Color.parseColor("#C42635"),
                Color.parseColor("#B51F2E"),
                Color.parseColor("#9C1522")
            ),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(lowerDeckRect, rLid, rLid, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(105, 255, 195, 200)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(lowerDeckRect, rLid, rLid, strokePaint)

        // Cylindrical metallic red center hinge
        fillPaint.alpha = 255
        fillPaint.shader = LinearGradient(
            0f, hingeRect.top, 0f, hingeRect.bottom,
            intArrayOf(
                Color.parseColor("#540B12"),
                Color.parseColor("#D84250"),
                Color.parseColor("#EE7480"),
                Color.parseColor("#B41F2D"),
                Color.parseColor("#4E0910")
            ),
            floatArrayOf(0f, 0.25f, 0.44f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(hingeRect, hingeRect.height() * 0.35f, hingeRect.height() * 0.35f, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(130, 62, 10, 16)
        strokePaint.strokeWidth = 2.5f
        canvas.drawLine(hingeRect.left + sw * 0.44f, hingeRect.top, hingeRect.left + sw * 0.44f, hingeRect.bottom, strokePaint)
        canvas.drawLine(hingeRect.right - sw * 0.16f, hingeRect.top, hingeRect.right - sw * 0.16f, hingeRect.bottom, strokePaint)

        // Right-edge side power & charge LEDs
        fillPaint.color = if (biosAvailable) Color.parseColor("#4CE664") else Color.parseColor("#2B352D")
        canvas.drawRect(
            lowerDeckRect.right - sw * 0.025f,
            powerLedCenter.y - 6f,
            lowerDeckRect.right,
            powerLedCenter.y + 6f,
            fillPaint
        )
        fillPaint.color = if (gbaVideoBadge) Color.parseColor("#F5A623") else Color.parseColor("#4A1219")
        canvas.drawRect(
            lowerDeckRect.right - sw * 0.025f,
            powerLedCenter.y + 18f,
            lowerDeckRect.right,
            powerLedCenter.y + 30f,
            fillPaint
        )

        // L & R shoulder buttons (integrated cleanly for responsive GBA gameplay)
        drawShoulderButton(canvas, btnLRect, "L", (currentMask and (1 shl 9)) != 0)
        drawShoulderButton(canvas, btnRRect, "R", (currentMask and (1 shl 8)) != 0)

        // Centered SP Brightness / Menu circular button
        fillPaint.color = if (pressedMenu) Color.parseColor("#353840") else Color.parseColor("#18191D")
        canvas.drawCircle(menuBtnCenter.x, menuBtnCenter.y, menuBtnRadius, fillPaint)
        strokePaint.color = Color.argb(95, 255, 195, 200)
        strokePaint.strokeWidth = 1.6f
        canvas.drawCircle(menuBtnCenter.x, menuBtnCenter.y, menuBtnRadius * 1.2f, strokePaint)
        textPaint.color = Color.argb(215, 255, 232, 235)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = (menuBtnRadius * 0.56f).coerceAtLeast(8f)
        canvas.drawText("MENU", menuBtnCenter.x, menuBtnCenter.y + menuBtnRadius * 2.1f, textPaint)

        // Recessed circular D-pad dish + matte black cross
        fillPaint.color = Color.argb(55, 70, 8, 16)
        canvas.drawCircle(dpadCenter.x, dpadCenter.y, dpadRadius * 1.25f, fillPaint)
        strokePaint.color = Color.argb(85, 255, 175, 185)
        strokePaint.strokeWidth = 2f
        canvas.drawCircle(dpadCenter.x, dpadCenter.y, dpadRadius * 1.25f, strokePaint)
        drawDpad(canvas, Color.argb(35, 35, 4, 8), "#22242A", "#121317", "#F28B95")

        // Recessed stadium well for B & A
        canvas.save()
        val abCx = (btnBCenter.x + btnACenter.x) / 2f
        val abCy = (btnBCenter.y + btnACenter.y) / 2f
        val angleDeg = Math.toDegrees(atan2((btnACenter.y - btnBCenter.y).toDouble(), (btnACenter.x - btnBCenter.x).toDouble())).toFloat()
        canvas.rotate(angleDeg, abCx, abCy)
        val wellW = hypot(btnACenter.x - btnBCenter.x, btnACenter.y - btnBCenter.y) + abRadius * 2.6f
        val wellH = abRadius * 2.55f
        tempRect.set(abCx - wellW / 2f, abCy - wellH / 2f, abCx + wellW / 2f, abCy + wellH / 2f)
        fillPaint.color = Color.argb(55, 70, 8, 16)
        canvas.drawRoundRect(tempRect, wellH / 2f, wellH / 2f, fillPaint)
        strokePaint.color = Color.argb(80, 255, 175, 185)
        strokePaint.strokeWidth = 1.8f
        canvas.drawRoundRect(tempRect, wellH / 2f, wellH / 2f, strokePaint)
        canvas.restore()

        val bPressed = (currentMask and (1 shl 1)) != 0
        val aPressed = (currentMask and (1 shl 0)) != 0
        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, "#2B2D34", "#121317", bPressed)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, "#2B2D34", "#121317", aPressed)
        textPaint.color = Color.parseColor("#8A8F9A")
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = abRadius * 0.85f
        canvas.drawText("B", btnBCenter.x, btnBCenter.y + textPaint.textSize * 0.34f, textPaint)
        canvas.drawText("A", btnACenter.x, btnACenter.y + textPaint.textSize * 0.34f, textPaint)

        // Signature 4x4 speaker dot matrix
        val gap = speakerRadius * 0.44f
        val dotR = (speakerRadius * 0.082f).coerceAtLeast(3f)
        for (r in 0..3) {
            for (c in 0..3) {
                val x = speakerCenter.x + (c - 1.5f) * gap
                val y = speakerCenter.y + (r - 1.5f) * gap
                fillPaint.color = Color.parseColor("#2A080D")
                canvas.drawCircle(x, y, dotR, fillPaint)
            }
        }

        // Circular SELECT & START buttons with labels above
        val selPressed = (currentMask and (1 shl 2)) != 0
        val startPressed = (currentMask and (1 shl 3)) != 0
        drawColoredRoundButton(canvas, selectCenter.x, selectCenter.y, ssCircleRadius, "#2A2C32", "#121316", selPressed)
        drawColoredRoundButton(canvas, startCenter.x, startCenter.y, ssCircleRadius, "#2A2C32", "#121316", startPressed)
        textPaint.color = Color.argb(215, 255, 212, 218)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = (ssCircleRadius * 0.48f).coerceAtLeast(9f)
        canvas.drawText("SELECT", selectCenter.x, selectCenter.y - ssCircleRadius * 1.42f, textPaint)
        canvas.drawText("START", startCenter.x, startCenter.y - ssCircleRadius * 1.42f, textPaint)
    }

    private fun drawShoulderButton(canvas: Canvas, rect: RectF, label: String, pressed: Boolean) {
        val r = rect.height() * 0.42f
        fillPaint.color = if (pressed) Color.parseColor("#474A54") else Color.parseColor("#23252C")
        canvas.drawRoundRect(rect, r, r, fillPaint)
        strokePaint.color = if (pressed) Color.parseColor("#FFB4BC") else Color.argb(120, 255, 195, 200)
        strokePaint.strokeWidth = 1.6f
        canvas.drawRoundRect(rect, r, r, strokePaint)
        textPaint.color = if (pressed) Color.WHITE else Color.parseColor("#CFD4DC")
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = rect.height() * 0.48f
        canvas.drawText(label, rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
    }

    // ==================== Shared Drawing Helpers ====================

    private fun drawLcdCommon(canvas: Canvas, idleTop: String, idleBot: String, idleText: String) {
        fillPaint.color = Color.parseColor("#111317")
        canvas.drawRoundRect(screenOuterRect, 4f, 4f, fillPaint)

        if (biosAvailable) {
            val drawRect = if (consoleType == ConsoleType.GBA && compatMode160x144 && !compatStretchWide) {
                // Authentic GBA SP unstretched 10:9 pillarbox inside 3:2 LCD
                fillPaint.color = Color.parseColor("#0B0C0E")
                canvas.drawRect(screenRect, fillPaint)
                val targetW = screenRect.height() * (160f / 144f)
                val left = screenRect.centerX() - targetW / 2f
                tempRect.set(left, screenRect.top, left + targetW, screenRect.bottom)
                tempRect
            } else {
                screenRect
            }
            val croppedSgb = consoleType.isSgb && sgbCropBorder
            val activeSrcRect = if (croppedSgb) sgbCropSrcRect else screenSrcRect
            val gridCols = if (croppedSgb) 160 else lcdW
            val gridRows = if (croppedSgb) 144 else lcdH

            synchronized(bitmapLock) {
                canvas.drawBitmap(lcdBitmap, activeSrcRect, drawRect, lcdPaint)
            }
            if (showLcdGrid && drawRect.width() > gridCols) {
                if (gridCacheW != gridCols || gridCacheH != gridRows || gridCacheRect != drawRect) {
                    val count = (gridCols - 1) + (gridRows - 1)
                    val arr = FloatArray(count * 4)
                    val sx = drawRect.width() / gridCols
                    val sy = drawRect.height() / gridRows
                    var p = 0
                    for (i in 1 until gridCols) {
                        val x = drawRect.left + i * sx
                        arr[p++] = x
                        arr[p++] = drawRect.top
                        arr[p++] = x
                        arr[p++] = drawRect.bottom
                    }
                    for (j in 1 until gridRows) {
                        val y = drawRect.top + j * sy
                        arr[p++] = drawRect.left
                        arr[p++] = y
                        arr[p++] = drawRect.right
                        arr[p++] = y
                    }
                    gridLines = arr
                    gridCacheW = gridCols
                    gridCacheH = gridRows
                    gridCacheRect.set(drawRect)
                }
                canvas.drawLines(gridLines, gridPaint)
            }
        } else {
            fillPaint.alpha = 255
            fillPaint.shader = LinearGradient(
                screenRect.left, screenRect.top, screenRect.right, screenRect.bottom,
                intArrayOf(Color.parseColor(idleTop), Color.parseColor(idleBot)),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawRect(screenRect, fillPaint)
            fillPaint.shader = null

            val lw = screenRect.width()
            val lh = screenRect.height()

            val badgeW = lw * 0.62f
            val badgeH = lh * 0.14f
            tempRect.set(
                screenRect.centerX() - badgeW / 2f,
                screenRect.top + lh * 0.22f,
                screenRect.centerX() + badgeW / 2f,
                screenRect.top + lh * 0.22f + badgeH
            )
            fillPaint.color = Color.argb(185, 22, 24, 28)
            canvas.drawRoundRect(tempRect, badgeH * 0.35f, badgeH * 0.35f, fillPaint)

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = Typeface.MONOSPACE
            textPaint.color = Color.parseColor(if (biosAvailable) "#A8F0C6" else "#FFD082")
            textPaint.textSize = (lh * 0.068f).coerceAtLeast(10f)
            canvas.drawText(
                if (biosAvailable) "${consoleType.biosFileName} READY" else "BIOS MISSING",
                screenRect.centerX(),
                tempRect.centerY() + textPaint.textSize * 0.35f,
                textPaint
            )

            textPaint.color = Color.parseColor(idleText)
            textPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textPaint.textSize = (lh * 0.088f).coerceAtLeast(12f)
            canvas.drawText(
                if (biosAvailable) "NO CARTRIDGE" else "SETUP REQUIRED",
                screenRect.centerX(),
                screenRect.top + lh * 0.56f,
                textPaint
            )

            textPaint.typeface = Typeface.MONOSPACE
            textPaint.textSize = (lh * 0.056f).coerceAtLeast(9.5f)
            canvas.drawText(
                if (biosAvailable) "TAP SCREEN TO LOAD" else "TAP SCREEN TO IMPORT",
                screenRect.centerX(),
                screenRect.top + lh * 0.70f,
                textPaint
            )
            canvas.drawText(
                if (biosAvailable) consoleType.romExtHint else consoleType.biosFileName,
                screenRect.centerX(),
                screenRect.top + lh * 0.80f,
                textPaint
            )
        }
    }

    private fun drawSimpleMenuPill(canvas: Canvas, fillColor: Int, textColor: Int, pressed: Boolean) {
        val r = menuPillRect.height() / 2f
        fillPaint.color = if (pressed) Color.argb(135, 30, 24, 42) else fillColor
        canvas.drawRoundRect(menuPillRect, r, r, fillPaint)
        strokePaint.color = Color.argb(110, 42, 34, 58)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(menuPillRect, r, r, strokePaint)
        textPaint.color = if (pressed) Color.WHITE else textColor
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = (menuPillRect.height() * 0.42f).coerceAtLeast(10f)
        textPaint.letterSpacing = 0.12f
        canvas.drawText("MENU", menuPillRect.centerX(), menuPillRect.centerY() + textPaint.textSize * 0.34f, textPaint)
        textPaint.letterSpacing = 0f
    }

    private fun drawDpad(canvas: Canvas, wellColor: Int, topHex: String, botHex: String, activeHex: String) {
        val cx = dpadCenter.x
        val cy = dpadCenter.y
        val r = dpadRadius
        val arm = dpadArmHalf
        val corner = arm * 0.24f

        fillPaint.color = wellColor
        canvas.drawCircle(cx, cy, r * 1.12f, fillPaint)

        val (right, left, up, down) = if (consoleType == ConsoleType.GBA) {
            listOf(
                (currentMask and (1 shl 4)) != 0,
                (currentMask and (1 shl 5)) != 0,
                (currentMask and (1 shl 6)) != 0,
                (currentMask and (1 shl 7)) != 0
            )
        } else {
            listOf(
                (currentMask and 0x01) != 0,
                (currentMask and 0x02) != 0,
                (currentMask and 0x04) != 0,
                (currentMask and 0x08) != 0
            )
        }

        val dx = (if (right) 1f else 0f) - (if (left) 1f else 0f)
        val dy = (if (down) 1f else 0f) - (if (up) 1f else 0f)
        val ox = cx + dx * 3.5f
        val oy = cy + dy * 3.5f

        val crossPath = Path().apply {
            addRoundRect(ox - r, oy - arm, ox + r, oy + arm, corner, corner, Path.Direction.CW)
            val v = Path().apply {
                addRoundRect(ox - arm, oy - r, ox + arm, oy + r, corner, corner, Path.Direction.CW)
            }
            op(v, Path.Op.UNION)
        }
        canvas.save()
        canvas.translate(0f, 5f)
        fillPaint.color = Color.argb(120, 0, 0, 0)
        canvas.drawPath(crossPath, fillPaint)
        canvas.restore()

        fillPaint.alpha = 255
        fillPaint.shader = LinearGradient(
            ox - r, oy - r, ox + r, oy + r,
            intArrayOf(Color.parseColor(topHex), Color.parseColor(botHex)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawPath(crossPath, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(75, 190, 195, 205)
        strokePaint.strokeWidth = 1.6f
        canvas.drawPath(crossPath, strokePaint)

        // Center dimple
        fillPaint.color = Color.argb(95, 0, 0, 0)
        canvas.drawCircle(ox, oy, arm * 0.72f, fillPaint)

        val triDist = r * 0.66f
        val triSize = arm * 0.34f
        drawTriangle(canvas, ox, oy - triDist, triSize, 0f, if (up) activeHex else "#101216")
        drawTriangle(canvas, ox, oy + triDist, triSize, 180f, if (down) activeHex else "#101216")
        drawTriangle(canvas, ox - triDist, oy, triSize, -90f, if (left) activeHex else "#101216")
        drawTriangle(canvas, ox + triDist, oy, triSize, 90f, if (right) activeHex else "#101216")
    }

    private fun drawTriangle(canvas: Canvas, cx: Float, cy: Float, size: Float, angleDeg: Float, hex: String) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(angleDeg)
        tempPath.reset()
        tempPath.moveTo(0f, -size)
        tempPath.lineTo(size * 0.85f, size * 0.7f)
        tempPath.lineTo(-size * 0.85f, size * 0.7f)
        tempPath.close()
        fillPaint.color = Color.parseColor(hex)
        canvas.drawPath(tempPath, fillPaint)
        canvas.restore()
    }

    private fun drawColoredRoundButton(canvas: Canvas, cx: Float, cy: Float, r: Float, topHex: String, botHex: String, pressed: Boolean) {
        val pressOff = if (pressed) 3.5f else 0f
        if (!pressed) {
            fillPaint.color = Color.argb(125, 0, 0, 0)
            canvas.drawCircle(cx, cy + 5f, r, fillPaint)
        }
        fillPaint.alpha = 255
        fillPaint.shader = RadialGradient(
            cx - r * 0.25f, cy - r * 0.3f + pressOff, r * 1.35f,
            intArrayOf(Color.parseColor(topHex), Color.parseColor(botHex)),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy + pressOff, r, fillPaint)
        fillPaint.shader = null
        strokePaint.color = if (pressed) Color.argb(160, 255, 255, 255) else Color.argb(75, 255, 255, 255)
        strokePaint.strokeWidth = 1.8f
        canvas.drawCircle(cx, cy + pressOff, r - 1f, strokePaint)
    }

    private fun drawPillControl(
        canvas: Canvas,
        rect: RectF,
        label: String,
        pressed: Boolean,
        topHex: String,
        botHex: String,
        labelHex: String
    ) {
        val r = rect.height() / 2f
        canvas.save()
        canvas.rotate(-22f, rect.centerX(), rect.centerY())
        val dy = if (pressed) 2.5f else 0f
        if (!pressed) {
            fillPaint.color = Color.argb(100, 0, 0, 0)
            canvas.drawRoundRect(rect.left, rect.top + 3.5f, rect.right, rect.bottom + 3.5f, r, r, fillPaint)
        }
        fillPaint.color = Color.parseColor(if (pressed) botHex else topHex)
        canvas.drawRoundRect(rect.left, rect.top + dy, rect.right, rect.bottom + dy, r, r, fillPaint)
        strokePaint.color = Color.argb(85, 255, 255, 255)
        strokePaint.strokeWidth = 1.4f
        canvas.drawRoundRect(rect.left, rect.top + dy, rect.right, rect.bottom + dy, r, r, strokePaint)
        canvas.restore()

        textPaint.color = Color.parseColor(labelHex)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = (rect.height() * 0.60f).coerceAtLeast(9.5f)
        canvas.drawText(label, rect.centerX(), rect.bottom + rect.height() * 1.25f, textPaint)
    }

    // ==================== Multi-touch Handling ====================

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val idx = event.actionIndex

        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val x = event.getX(idx)
                val y = event.getY(idx)

                // Top console switcher bar
                if (switcherBarRect.insetContains(x, y, 6f)) {
                    for (i in switcherTabRects.indices) {
                        if (switcherTabRects[i].insetContains(x, y, 4f)) {
                            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            callbacks?.onConsoleSelected(ConsoleType.entries[i])
                            return true
                        }
                    }
                }

                // Menu pill / SP center button
                if (menuPillRect.insetContains(x, y, 16f)) {
                    pressedMenu = true
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    invalidate()
                    return true
                }

                // Tap idle LCD screen to load ROM or import BIOS
                if (!romLoaded && screenRect.contains(x, y)) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    callbacks?.onScreenTapped()
                    return true
                }

                updateButtonsFromPointers(event, -1)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedMenu) {
                    if (!menuPillRect.insetContains(event.getX(0), event.getY(0), 28f)) {
                        pressedMenu = false
                        invalidate()
                    }
                    return true
                }
                updateButtonsFromPointers(event, -1)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (pressedMenu) {
                    pressedMenu = false
                    invalidate()
                    if (menuPillRect.insetContains(event.getX(0), event.getY(0), 28f)) {
                        callbacks?.onMenuTapped()
                    }
                    return true
                }
                setButtonsMask(0)
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                updateButtonsFromPointers(event, idx)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedMenu = false
                setButtonsMask(0)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun RectF.insetContains(x: Float, y: Float, pad: Float): Boolean {
        return x >= left - pad && x <= right + pad && y >= top - pad && y <= bottom + pad
    }

    private fun updateButtonsFromPointers(event: MotionEvent, ignoreIndex: Int) {
        var mask = 0
        val isGba = consoleType == ConsoleType.GBA

        for (i in 0 until event.pointerCount) {
            if (i == ignoreIndex) continue
            val x = event.getX(i)
            val y = event.getY(i)

            // D-pad (8-way with diagonal overlap)
            val ddx = x - dpadCenter.x
            val ddy = y - dpadCenter.y
            val dist = hypot(ddx, ddy)
            if (dist <= dpadRadius * 1.45f && dist >= dpadRadius * 0.22f) {
                val angle = Math.toDegrees(atan2(ddy.toDouble(), ddx.toDouble()))
                val rightBit = if (isGba) 1 shl 4 else 0x01
                val leftBit = if (isGba) 1 shl 5 else 0x02
                val upBit = if (isGba) 1 shl 6 else 0x04
                val downBit = if (isGba) 1 shl 7 else 0x08
                if (angle in -67.5..67.5) mask = mask or rightBit
                if (angle >= 112.5 || angle <= -112.5) mask = mask or leftBit
                if (angle in -157.5..-22.5) mask = mask or upBit
                if (angle in 22.5..157.5) mask = mask or downBit
            }

            // A & B
            if (hypot(x - btnACenter.x, y - btnACenter.y) <= abRadius * 1.38f) {
                mask = mask or if (isGba) 1 shl 0 else 0x10
            }
            if (hypot(x - btnBCenter.x, y - btnBCenter.y) <= abRadius * 1.38f) {
                mask = mask or if (isGba) 1 shl 1 else 0x20
            }

            if (isGba) {
                // Circular SELECT / START & L / R shoulders
                if (hypot(x - selectCenter.x, y - selectCenter.y) <= ssCircleRadius * 1.6f) {
                    mask = mask or (1 shl 2)
                }
                if (hypot(x - startCenter.x, y - startCenter.y) <= ssCircleRadius * 1.6f) {
                    mask = mask or (1 shl 3)
                }
                if (btnRRect.insetContains(x, y, 16f)) {
                    mask = mask or (1 shl 8)
                }
                if (btnLRect.insetContains(x, y, 16f)) {
                    mask = mask or (1 shl 9)
                }
            } else {
                if (selectRect.insetContains(x, y, 22f)) mask = mask or 0x40
                if (startRect.insetContains(x, y, 22f)) mask = mask or 0x80
            }
        }
        setButtonsMask(mask)
    }

    private fun setButtonsMask(next: Int) {
        if (next != currentMask) {
            if ((next and currentMask.inv()) != 0) {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            }
            currentMask = next
            callbacks?.onButtonsChanged(next)
            invalidate()
        }
    }
}
