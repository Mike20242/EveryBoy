package com.everyboy.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
        fun onBackTapped()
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

    var leftInset: Int = 0
        set(value) {
            field = value
            computeLayout(width.toFloat(), height.toFloat())
            invalidate()
        }

    var rightInset: Int = 0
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

    var eReaderBadge: Boolean = false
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
    private var pressedBack: Boolean = false

    // Sleek top navigation bar (‹ Library | Console Badge | ☰ Menu)
    private val switcherBarRect = RectF()
    private val backBtnRect = RectF()
    private val topMenuBtnRect = RectF()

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

    private val tvGrooveRect = RectF()
    private val speakerRect = RectF()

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

    // Authentic transparent RGBA console logos (SGB/SGB2 use their SameBoy border artwork)
    private val logoDmgBitmap: Bitmap? =
        BitmapFactory.decodeResource(resources, R.drawable.logo_dmg)
    private val logoMgbBitmap: Bitmap? =
        BitmapFactory.decodeResource(resources, R.drawable.logo_mgb)
    private val logoGblBitmap: Bitmap? =
        BitmapFactory.decodeResource(resources, R.drawable.logo_gbl)
    private val logoGbcBitmap: Bitmap? =
        BitmapFactory.decodeResource(resources, R.drawable.logo_gbc)
    private val logoGbaBitmap: Bitmap? =
        BitmapFactory.decodeResource(resources, R.drawable.logo_gba)
    private val logoGbaSpBitmap: Bitmap? =
        BitmapFactory.decodeResource(resources, R.drawable.logo_gba_sp)
    private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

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

    // Cached shaders & reusable geometry (zero per-frame heap/shader allocations!)
    private var shellGradient: Shader? = null
    private var bezelGradient: Shader? = null
    private var edgeHighlight: Shader? = null
    private val dpadCrossPath = Path()
    private var cachedDpadR = -1f
    private var cachedDpadArm = -1f
    private var cachedDpadTop = ""
    private var cachedDpadBot = ""
    private var dpadGradient: Shader? = null
    private val roundBtnShaderCache = HashMap<String, Shader>()
    private var gbaSpBandShader: Shader? = null
    private var gbaSpBezelShader: Shader? = null
    private var gbaSpMenuDishShader: Shader? = null
    private var gbaSpDpadDishShader: Shader? = null
    private var gbaSpAbWellShader: Shader? = null
    private var gbaSpSelDishShader: Shader? = null
    private var gbaSpStartDishShader: Shader? = null
    private var gblShellShader: Shader? = null
    private var gblBezelShader: Shader? = null
    private var gblLayoutHash = 0
    private var gbaSpAbAngleDeg = 0f
    private val gbaSpAbWellRect = RectF()
    private var gbaSpLayoutHash = 0

    private fun rebuildBitmapForConsole() {
        synchronized(bitmapLock) {
            if (consoleType.supportsGbGbcCompat && compatMode160x144) {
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
        val safeLeft = leftInset.toFloat()
        val safeRight = rightInset.toFloat()

        // Sleek floating top bar: ‹ Library button | Console badge | ☰ Menu icon button
        val d = resources.displayMetrics.density
        val barH = if (consoleType.isLandscape) 32f * d else 38f * d
        val barMarginX = 12f * d
        val barTop = safeTop + if (consoleType.isLandscape) 4f * d else 6f * d
        switcherBarRect.set(safeLeft + barMarginX, barTop, w - safeRight - barMarginX, barTop + barH)
        val iconW = 42f * d
        backBtnRect.set(switcherBarRect.left + 4f * d, switcherBarRect.top + 3f * d, switcherBarRect.left + 4f * d + iconW, switcherBarRect.bottom - 3f * d)
        topMenuBtnRect.set(switcherBarRect.right - 4f * d - iconW, switcherBarRect.top + 3f * d, switcherBarRect.right - 4f * d, switcherBarRect.bottom - 3f * d)

        val bodyTop = switcherBarRect.bottom + if (consoleType.isLandscape) 5f * d else 8f * d
        val bodyBottom = h - safeBottom - if (consoleType.isLandscape) 5f * d else 8f * d
        val availH = (bodyBottom - bodyTop).coerceAtLeast(180f)
        val padX = if (consoleType.isLandscape) 8f * d else w * 0.025f
        shellRect.set(safeLeft + padX, bodyTop, w - safeRight - padX, bodyTop + availH)

        when (consoleType) {
            ConsoleType.DMG -> computeDmgLayout()
            ConsoleType.MGB, ConsoleType.GBL -> computeMgbLayout()
            ConsoleType.GBC -> computeGbcLayout()
            ConsoleType.SGB, ConsoleType.SGB2 -> computeSgbLayout()
            ConsoleType.GBA -> computeGbaLayout()
            ConsoleType.GBA_OG -> computeGbaOgLayout()
            ConsoleType.GBA_MICRO -> computeGbaMicroLayout()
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

        // Matte Pocketvision-style portable TV casing
        shellGradient = if (isSgb2) {
            LinearGradient(
                shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
                intArrayOf(
                    Color.parseColor("#2E3E54"),
                    Color.parseColor("#1E2A3B"),
                    Color.parseColor("#151D2B"),
                    Color.parseColor("#0E141E")
                ),
                floatArrayOf(0f, 0.28f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        } else {
            LinearGradient(
                shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
                intArrayOf(
                    Color.parseColor("#32343A"),
                    Color.parseColor("#222428"),
                    Color.parseColor("#17181C"),
                    Color.parseColor("#101114")
                ),
                floatArrayOf(0f, 0.28f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        // Glossy jet-black upper TV display bezel (RGB ovals + title above, VHF/UHF scale + brand below)
        val bezelMarginX = sw * 0.055f
        val bezelTop = shellRect.top + sh * 0.042f
        val bezelW = sw - bezelMarginX * 2f
        val maxLcdW = bezelW * 0.86f
        val maxLcdH = sh * 0.37f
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
        val padTop = sh * 0.064f
        val padBot = sh * 0.095f
        bezelRect.set(
            shellRect.left + bezelMarginX,
            bezelTop,
            shellRect.right - bezelMarginX,
            bezelTop + padTop + sH + padBot
        )
        screenRect.set(
            bezelRect.centerX() - sW / 2f,
            bezelRect.top + padTop,
            bezelRect.centerX() + sW / 2f,
            bezelRect.top + padTop + sH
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
                Color.parseColor("#1D1F24"),
                Color.parseColor("#0E0F12"),
                Color.parseColor("#090A0C")
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        // Recessed horizontal CH CALL / TUNING groove directly under the TV bezel
        val controlsTop = bezelRect.bottom
        val controlsH = (shellRect.bottom - controlsTop).coerceAtLeast(180f)
        val grooveTop = controlsTop + controlsH * 0.115f
        val grooveH = (controlsH * 0.105f).coerceIn(30f, 46f)
        tvGrooveRect.set(
            bezelRect.left + sw * 0.01f,
            grooveTop,
            bezelRect.right - sw * 0.01f,
            grooveTop + grooveH
        )

        // Left glossy round dome button inside groove = MENU (CH CALL)
        menuBtnRadius = grooveH * 0.44f
        menuBtnCenter.set(tvGrooveRect.left + grooveH * 0.56f, tvGrooveRect.centerY())
        menuPillRect.set(
            menuBtnCenter.x - menuBtnRadius * 1.1f,
            menuBtnCenter.y - menuBtnRadius * 1.1f,
            menuBtnCenter.x + menuBtnRadius * 1.1f,
            menuBtnCenter.y + menuBtnRadius * 1.1f
        )

        // Dual-segment TUNING rocker bar inside groove = SELECT (◁) | START (▷)
        val rockerLeft = menuBtnCenter.x + menuBtnRadius + sw * 0.025f
        val rockerRight = tvGrooveRect.right - sw * 0.025f
        val rockerMid = (rockerLeft + rockerRight) / 2f
        val rockerPadY = grooveH * 0.24f
        selectRect.set(rockerLeft, tvGrooveRect.top + rockerPadY, rockerMid - 3f, tvGrooveRect.bottom - rockerPadY)
        startRect.set(rockerMid + 3f, tvGrooveRect.top + rockerPadY, rockerRight, tvGrooveRect.bottom - rockerPadY)

        // Ergonomic matte-black D-Pad & B/A buttons below the groove bar
        val playTop = tvGrooveRect.bottom + controlsH * 0.04f
        val playCenterY = playTop + (shellRect.bottom - playTop) * 0.34f
        dpadRadius = min(sw * 0.148f, controlsH * 0.185f)
        dpadArmHalf = dpadRadius * 0.34f
        dpadCenter.set(shellRect.left + sw * 0.24f, playCenterY)

        abRadius = min(sw * 0.088f, controlsH * 0.115f)
        val abMidX = shellRect.left + sw * 0.76f
        btnBCenter.set(abMidX - abRadius * 1.25f, playCenterY + abRadius * 0.48f)
        btnACenter.set(abMidX + abRadius * 1.25f, playCenterY - abRadius * 0.48f)

        // Iconic Pocketvision rectangular perforated speaker grille at bottom center
        val spkW = sw * 0.44f
        val spkH = (controlsH * 0.22f).coerceIn(52f, 92f)
        val spkBot = shellRect.bottom - controlsH * 0.06f
        speakerRect.set(shellRect.centerX() - spkW / 2f, spkBot - spkH, shellRect.centerX() + spkW / 2f, spkBot)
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

        // Boxy Pixel "Unhinged" anodized blue CNC aluminum unibody slab (no hinge, no rubber bumpers)
        shellGradient = LinearGradient(
            shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
            intArrayOf(
                Color.parseColor("#3E95EC"),
                Color.parseColor("#2475CF"),
                Color.parseColor("#185CB2"),
                Color.parseColor("#104486")
            ),
            floatArrayOf(0f, 0.30f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )

        // Full-width glossy black glass lens bezel tucked neatly at top of unibody slab
        val bPadX = sw * 0.048f
        val bPadTop = sh * 0.030f
        val bezelH = sh * 0.435f
        bezelRect.set(
            shellRect.left + bPadX,
            shellRect.top + bPadTop,
            shellRect.right - bPadX,
            shellRect.top + bPadTop + bezelH
        )

        // Authentic 3:2 (240x160) GBA LCD inside glossy black lens
        val maxLcdW = bezelRect.width() * 0.94f
        val maxLcdH = bezelRect.height() * 0.80f
        val sW: Float
        val sH: Float
        if (maxLcdW / maxLcdH > (240f / 160f)) {
            sH = maxLcdH
            sW = sH * (240f / 160f)
        } else {
            sW = maxLcdW
            sH = sW * (160f / 240f)
        }
        val lcdTop = bezelRect.top + (bezelRect.height() * 0.82f - sH) / 2f + bezelRect.height() * 0.02f
        screenRect.set(bezelRect.centerX() - sW / 2f, lcdTop, bezelRect.centerX() + sW / 2f, lcdTop + sH)
        screenOuterRect.set(screenRect.left - 3f, screenRect.top - 3f, screenRect.right + 3f, screenRect.bottom + 3f)

        // Control deck directly below the glass lens
        val dt = bezelRect.bottom
        val dh = (shellRect.bottom - dt).coerceAtLeast(220f)

        // Sleek anodized blue L & R shoulder triggers tucked at upper corners below lens
        val lrW = sw * 0.21f
        val lrH = (dh * 0.072f).coerceIn(24f, 38f)
        btnLRect.set(
            shellRect.left + sw * 0.052f,
            dt + dh * 0.045f,
            shellRect.left + sw * 0.052f + lrW,
            dt + dh * 0.045f + lrH
        )
        btnRRect.set(
            shellRect.right - sw * 0.052f - lrW,
            dt + dh * 0.045f,
            shellRect.right - sw * 0.052f,
            dt + dh * 0.045f + lrH
        )

        // Signature centered machined circular recess + dome MENU/Brightness button
        menuBtnRadius = min(sw * 0.042f, dh * 0.052f)
        menuBtnCenter.set(shellRect.centerX(), dt + dh * 0.11f)
        menuPillRect.set(
            menuBtnCenter.x - menuBtnRadius * 1.45f,
            menuBtnCenter.y - menuBtnRadius * 1.45f,
            menuBtnCenter.x + menuBtnRadius * 1.45f,
            menuBtnCenter.y + menuBtnRadius * 1.45f
        )

        // Two machined right-edge side LED slits (top = green power, bottom = status/video)
        powerLedCenter.set(shellRect.right - sw * 0.028f, dt + dh * 0.08f)
        powerLedRadius = (sw * 0.013f).coerceAtLeast(4f)

        // Circular machined dish + anodized blue CNC D-pad
        dpadRadius = min(sw * 0.156f, dh * 0.19f)
        dpadArmHalf = dpadRadius * 0.34f
        dpadCenter.set(shellRect.left + sw * 0.255f, dt + dh * 0.38f)

        // Slanted stadium machined recess + anodized blue CNC B & A buttons
        abRadius = min(sw * 0.086f, dh * 0.105f)
        val abMidX = shellRect.left + sw * 0.745f
        val abMidY = dt + dh * 0.38f
        btnBCenter.set(abMidX - abRadius * 1.32f, abMidY + abRadius * 0.44f)
        btnACenter.set(abMidX + abRadius * 1.32f, abMidY - abRadius * 0.44f)

        // Signature 4x4 square perforated speaker matrix
        speakerCenter.set(shellRect.centerX(), dt + dh * 0.645f)
        speakerRadius = min(sw * 0.105f, dh * 0.12f)

        // Two circular machined wells + small raised SELECT / START buttons near bottom center
        ssCircleRadius = min(sw * 0.036f, dh * 0.046f)
        val ssY = shellRect.bottom - dh * 0.11f
        val ssGap = sw * 0.185f
        selectCenter.set(shellRect.centerX() - ssGap / 2f, ssY)
        startCenter.set(shellRect.centerX() + ssGap / 2f, ssY)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val backdrop = when (consoleType) {
            ConsoleType.DMG -> Color.parseColor("#8D8B84")
            ConsoleType.MGB -> Color.parseColor("#7D7F82")
            ConsoleType.GBL -> Color.parseColor("#544527")
            ConsoleType.GBC -> Color.parseColor("#3E2D55")
            ConsoleType.SGB -> Color.parseColor("#44474D")
            ConsoleType.SGB2 -> Color.parseColor("#2A394D")
            ConsoleType.GBA -> Color.parseColor("#0D2545")
            ConsoleType.GBA_OG -> Color.parseColor("#2A2256")
            ConsoleType.GBA_MICRO -> Color.parseColor("#2B2E35")
        }
        canvas.drawColor(backdrop)

        drawConsoleSwitcher(canvas)

        when (consoleType) {
            ConsoleType.DMG -> drawDmgConsole(canvas)
            ConsoleType.MGB -> drawMgbConsole(canvas)
            ConsoleType.GBL -> drawGblConsole(canvas)
            ConsoleType.GBC -> drawGbcConsole(canvas)
            ConsoleType.SGB, ConsoleType.SGB2 -> drawSgbConsole(canvas)
            ConsoleType.GBA -> drawGbaConsole(canvas)
            ConsoleType.GBA_OG -> drawGbaOgConsole(canvas)
            ConsoleType.GBA_MICRO -> drawGbaMicroConsole(canvas)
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
        val right = width - rightInset - 10f * density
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
        val d = resources.displayMetrics.density
        val r = switcherBarRect.height() / 2f
        fillPaint.color = Color.argb(145, 14, 14, 20)
        canvas.drawRoundRect(switcherBarRect, r, r, fillPaint)
        strokePaint.color = Color.argb(72, 255, 255, 255)
        strokePaint.strokeWidth = 1.4f
        canvas.drawRoundRect(switcherBarRect, r, r, strokePaint)

        // Left ‹ Library button
        if (pressedBack) {
            fillPaint.color = Color.argb(95, 255, 255, 255)
            canvas.drawRoundRect(backBtnRect, backBtnRect.height() / 2f, backBtnRect.height() / 2f, fillPaint)
        }
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = 2.4f * d
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        val bx = backBtnRect.centerX() + 2f * d
        val by = backBtnRect.centerY()
        val ch = 6f * d
        tempPath.reset()
        tempPath.moveTo(bx + ch * 0.55f, by - ch)
        tempPath.lineTo(bx - ch * 0.55f, by)
        tempPath.lineTo(bx + ch * 0.55f, by + ch)
        canvas.drawPath(tempPath, strokePaint)

        // Center console title pill
        val label = if (consoleType.supportsGbGbcCompat && compatMode160x144) {
            "${consoleType.shortName} · GB/GBC MODE"
        } else {
            consoleType.fullName.uppercase()
        }
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbUiBoldFont
        textPaint.letterSpacing = 0.08f
        textPaint.textSize = 12f * d
        textPaint.color = Color.argb(235, 240, 242, 248)
        canvas.drawText(label, switcherBarRect.centerX(), switcherBarRect.centerY() + textPaint.textSize * 0.35f, textPaint)
        textPaint.letterSpacing = 0f

        // Right ☰ Menu icon button
        if (pressedMenu) {
            fillPaint.color = Color.argb(95, 255, 255, 255)
            canvas.drawRoundRect(topMenuBtnRect, topMenuBtnRect.height() / 2f, topMenuBtnRect.height() / 2f, fillPaint)
        }
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = 2.2f * d
        val mx1 = topMenuBtnRect.centerX() - 8f * d
        val mx2 = topMenuBtnRect.centerX() + 8f * d
        for (k in -1..1) {
            val my = topMenuBtnRect.centerY() + k * 5.2f * d
            canvas.drawLine(mx1, my, mx2, my, strokePaint)
        }
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.MITER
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

        // Navy-blue "Nintendo" + authentic transparent GAME BOY logo + "TM"
        val logoY = bezelRect.bottom + (dpadCenter.y - dpadRadius - bezelRect.bottom) * 0.38f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = Color.parseColor("#1D2E76")
        textPaint.typeface = gbUiBoldFont
        textPaint.letterSpacing = -0.01f
        textPaint.textSize = (sw * 0.044f).coerceAtLeast(13f)
        canvas.drawText("Nintendo ", bezelRect.left, logoY, textPaint)
        val ninW = textPaint.measureText("Nintendo ")
        val dmgBmp = logoDmgBitmap
        val tmX: Float
        if (dmgBmp != null) {
            val targetH = (sw * 0.052f).coerceAtLeast(16f)
            val targetW = targetH * dmgBmp.width.toFloat() / dmgBmp.height.toFloat()
            val maxW = (bezelRect.width() - ninW - sw * 0.08f).coerceAtLeast(targetW * 0.5f)
            val drawW = targetW.coerceAtMost(maxW)
            val drawH = drawW * dmgBmp.height.toFloat() / dmgBmp.width.toFloat()
            val left = bezelRect.left + ninW
            tempRect.set(left, logoY - drawH + drawH * 0.04f, left + drawW, logoY + drawH * 0.04f)
            canvas.drawBitmap(dmgBmp, null, tempRect, logoPaint)
            tmX = tempRect.right + 2f
        } else {
            textPaint.typeface = gbWordmarkFont
            textPaint.letterSpacing = -0.03f
            textPaint.textSize = (sw * 0.062f).coerceAtLeast(17f)
            canvas.drawText("GAME BOY", bezelRect.left + ninW, logoY, textPaint)
            tmX = bezelRect.left + ninW + textPaint.measureText("GAME BOY") + 2f
        }
        textPaint.typeface = gbUiBoldFont
        textPaint.letterSpacing = 0f
        textPaint.textSize = (sw * 0.019f).coerceAtLeast(7f)
        canvas.drawText("TM", tmX, logoY, textPaint)

        // (MENU button moved cleanly to the top navigation bar ☰ icon)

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

        // Bottom-left bezel branding: authentic transparent GAME BOY pocket logo
        val mgbBmp = logoMgbBitmap
        if (mgbBmp != null) {
            val footerH = (bezelRect.bottom - screenOuterRect.bottom).coerceAtLeast(16f)
            val maxW = screenOuterRect.width() * 0.96f
            val maxH = footerH * 0.44f
            drawBitmapFitLeft(canvas, mgbBmp, screenOuterRect.left, screenOuterRect.bottom + footerH * 0.48f, maxW, maxH)
        }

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

        // (MENU button moved cleanly to the top navigation bar ☰ icon)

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

    // ==================== 1B. GAME BOY LIGHT (MGL-001, GOLD EL BACKLIGHT) ====================

    private fun drawGblConsole(canvas: Canvas) {
        val sw = shellRect.width()
        val sh = shellRect.height()
        val path = buildClassicShellPath(shellRect)

        // Metallic brushed gold MGL-001 shell (matches reference photo; cached shaders)
        val gblHash = (shellRect.left.toBits() * 31) xor (shellRect.top.toBits() * 17) xor
            (shellRect.right.toBits() * 13) xor (bezelRect.bottom.toBits())
        if (gblHash != gblLayoutHash) {
            gblLayoutHash = gblHash
            gblShellShader = LinearGradient(
                shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
                intArrayOf(
                    Color.parseColor("#BFA76F"),
                    Color.parseColor("#AE945B"),
                    Color.parseColor("#927946"),
                    Color.parseColor("#735C31")
                ),
                floatArrayOf(0f, 0.28f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            gblBezelShader = LinearGradient(
                bezelRect.left, bezelRect.top, bezelRect.right, bezelRect.bottom,
                intArrayOf(Color.parseColor("#131417"), Color.parseColor("#060708")),
                null, Shader.TileMode.CLAMP
            )
        }
        fillPaint.alpha = 255
        fillPaint.shader = gblShellShader
        canvas.drawPath(path, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(115, 248, 228, 178)
        strokePaint.strokeWidth = 2f
        canvas.drawPath(path, strokePaint)

        // Subtle top-left "OFF • • • ON / LIGHT" slide switch embossing
        val topLblY = shellRect.top + (bezelRect.top - shellRect.top) * 0.62f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = gbFuturaFont
        textPaint.textSize = (sh * 0.0145f).coerceAtLeast(8.5f)
        textPaint.color = Color.parseColor("#4F4023")
        canvas.drawText("OFF  ▸ ▸ ▸  ON / LIGHT", bezelRect.left + sw * 0.01f, topLblY, textPaint)

        // Pure jet-black glossy bezel with rounded bottom-right corner
        val bezelPath = buildClassicShellPath(bezelRect)
        fillPaint.shader = gblBezelShader
        canvas.drawPath(bezelPath, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(95, 232, 204, 140)
        strokePaint.strokeWidth = 1.6f
        canvas.drawPath(bezelPath, strokePaint)

        // Shift LCD slightly right inside the black bezel to match the reference photo's left POWER LED margin
        val savedLeft = screenRect.left
        val savedRight = screenRect.right
        val savedOuterLeft = screenOuterRect.left
        val savedOuterRight = screenOuterRect.right
        val sW = screenRect.width()
        val targetLeft = bezelRect.left + bezelRect.width() * 0.165f
        val targetRight = (targetLeft + sW).coerceAtMost(bezelRect.right - bezelRect.width() * 0.065f)
        val actualShift = targetLeft - savedLeft
        val drawShift = if (targetRight == targetLeft + sW) actualShift else (bezelRect.right - bezelRect.width() * 0.065f - sW) - savedLeft
        screenRect.offset(drawShift, 0f)
        screenOuterRect.offset(drawShift, 0f)

        // Glowing mint-emerald EL backlit LCD
        drawLcdCommon(canvas, "#4AFFB4", "#28CC8A", "#083A2A")

        if (biosAvailable) {
            strokePaint.color = Color.argb(95, 76, 255, 182)
            strokePaint.strokeWidth = 3.5f
            canvas.drawRect(screenRect, strokePaint)
        }

        // Left-side red POWER LED + wave arcs + "POWER" label inside the black bezel margin
        val ledX = (bezelRect.left + screenOuterRect.left) * 0.46f
        val ledY = screenRect.top + screenRect.height() * 0.20f
        val ledR = (sw * 0.017f).coerceAtLeast(5f)
        if (biosAvailable) {
            fillPaint.color = Color.argb(110, 255, 45, 38)
            canvas.drawCircle(ledX, ledY, ledR * 2.1f, fillPaint)
            fillPaint.color = Color.parseColor("#FF2E26")
        } else {
            fillPaint.color = Color.parseColor("#4E1E1D")
        }
        canvas.drawCircle(ledX, ledY, ledR, fillPaint)
        strokePaint.color = Color.argb(190, 220, 224, 228)
        strokePaint.strokeWidth = (ledR * 0.28f).coerceAtLeast(1.3f)
        for (i in 1..2) {
            val ar = ledR * (1.25f + i * 0.72f)
            tempRect.set(ledX - ar, ledY - ar, ledX + ar, ledY + ar)
            canvas.drawArc(tempRect, -32f, 64f, false, strokePaint)
        }
        textPaint.color = Color.argb(215, 220, 224, 228)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbFuturaFont
        textPaint.textSize = (bezelRect.width() * 0.021f).coerceAtLeast(7.5f)
        canvas.drawText("POWER", ledX, ledY + ledR * 2.65f, textPaint)

        // Bottom-left aligned transparent GAME BOY LIGHT logo inside black bezel footer
        val gblBmp = logoGblBitmap
        if (gblBmp != null) {
            val footerH = (bezelRect.bottom - screenOuterRect.bottom).coerceAtLeast(16f)
            drawBitmapFitLeft(
                canvas,
                gblBmp,
                screenOuterRect.left - sw * 0.01f,
                screenOuterRect.bottom + footerH * 0.50f,
                screenOuterRect.width() * 0.76f,
                footerH * 0.42f
            )
        }

        // Restore shared screenRect coordinates
        screenRect.set(savedLeft, screenRect.top, savedRight, screenRect.bottom)
        screenOuterRect.set(savedOuterLeft, screenOuterRect.top, savedOuterRight, screenOuterRect.bottom)

        // Centered embossed gold "Nintendo" oval pill beneath bezel
        val ninY = bezelRect.bottom + (menuPillRect.centerY() - bezelRect.bottom).coerceAtLeast(sh * 0.042f)
        val ninW = sw * 0.28f
        val ninH = (sh * 0.032f).coerceIn(18f, 28f)
        tempRect.set(shellRect.centerX() - ninW / 2f, ninY - ninH / 2f, shellRect.centerX() + ninW / 2f, ninY + ninH / 2f)
        strokePaint.color = Color.parseColor("#5F4B26")
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(tempRect, ninH / 2f, ninH / 2f, strokePaint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.parseColor("#5C4825")
        textPaint.typeface = gbUiBoldFont
        textPaint.textSize = ninH * 0.56f
        canvas.drawText("Nintendo", tempRect.centerX(), tempRect.centerY() + textPaint.textSize * 0.35f, textPaint)

        // Glossy dark charcoal-indigo D-pad (clean, no outer dots)
        drawDpad(canvas, Color.argb(95, 42, 30, 12), "#242838", "#0A0C12", "#4BF2AC")

        // Glossy dark B / A buttons with embossed letters ON the button caps
        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, "#282C3C", "#090B10", (currentMask and 0x20) != 0)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, "#282C3C", "#090B10", (currentMask and 0x10) != 0)
        textPaint.color = Color.argb(135, 165, 175, 195)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = abRadius * 0.80f
        canvas.drawText("B", btnBCenter.x, btnBCenter.y + textPaint.textSize * 0.34f, textPaint)
        canvas.drawText("A", btnACenter.x, btnACenter.y + textPaint.textSize * 0.34f, textPaint)

        // Slim horizontal dark SELECT / START pills with embossed gold labels underneath
        drawFlatPillControl(canvas, selectRect, "SELECT", (currentMask and 0x40) != 0, "#242836", "#0A0C12", "#4D3D20")
        drawFlatPillControl(canvas, startRect, "START", (currentMask and 0x80) != 0, "#242836", "#0A0C12", "#4D3D20")

        // Circular perforated dot-matrix speaker grille in bottom-right corner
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

    // ==================== 1C. SUPER GAME BOY / SGB2 (POCKETVISION TV SHELL) ====================

    private fun drawSgbConsole(canvas: Canvas) {
        val sw = shellRect.width()
        val isSgb2 = consoleType == ConsoleType.SGB2
        val corner = sw * 0.078f

        // Molded matte portable-television casing
        fillPaint.alpha = 255
        fillPaint.shader = shellGradient
        canvas.drawRoundRect(shellRect, corner, corner, fillPaint)
        fillPaint.shader = null
        // Subtle top/side specular plastic rim
        strokePaint.color = Color.argb(if (isSgb2) 85 else 72, 220, 228, 240)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(shellRect, corner, corner, strokePaint)

        // Glossy jet-black upper TV display bezel
        val bezelCorner = sw * 0.046f
        fillPaint.alpha = 255
        fillPaint.shader = bezelGradient
        canvas.drawRoundRect(bezelRect, bezelCorner, bezelCorner, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(65, 255, 255, 255)
        strokePaint.strokeWidth = 1.4f
        canvas.drawRoundRect(bezelRect, bezelCorner, bezelCorner, strokePaint)

        // Signature top-left tilted RGB trio (Pocketvision CRT/LCD motif)
        val rgbCy = bezelRect.top + (screenOuterRect.top - bezelRect.top) * 0.50f
        val rgbBaseX = bezelRect.left + bezelRect.width() * 0.11f
        val rgbW = (bezelRect.width() * 0.042f).coerceAtLeast(10f)
        val rgbH = rgbW * 0.48f
        val rgbColors = intArrayOf(
            Color.parseColor("#D9363E"),
            Color.parseColor("#3CB35A"),
            Color.parseColor("#3B7BE0")
        )
        for (i in 0..2) {
            canvas.save()
            canvas.translate(rgbBaseX + i * rgbW * 1.18f, rgbCy)
            canvas.rotate(-28f)
            fillPaint.color = rgbColors[i]
            tempRect.set(-rgbW / 2f, -rgbH / 2f, rgbW / 2f, rgbH / 2f)
            canvas.drawOval(tempRect, fillPaint)
            canvas.restore()
        }

        // Top bezel model name in crisp geometric sans
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = gbFuturaFont
        textPaint.letterSpacing = 0.08f
        textPaint.color = Color.parseColor(if (isSgb2) "#B8D0EE" else "#C2C6CC")
        textPaint.textSize = (bezelRect.width() * 0.042f).coerceAtLeast(11f)
        canvas.drawText(
            if (isSgb2) "POCKETVISION 25S" else "POCKETVISION 25",
            rgbBaseX + rgbW * 3.85f,
            rgbCy + textPaint.textSize * 0.36f,
            textPaint
        )
        textPaint.letterSpacing = 0f

        // 256x224 SGB / SGB2 display
        drawLcdCommon(
            canvas,
            if (isSgb2) "#1A2C4E" else "#23252B",
            if (isSgb2) "#244374" else "#31343D",
            "#EAE6F8"
        )

        // Vintage VHF / UHF channel tuning scale below screen
        val footerTop = screenOuterRect.bottom
        val footerH = (bezelRect.bottom - footerTop).coerceAtLeast(30f)
        val scaleSize = (bezelRect.width() * 0.025f).coerceAtLeast(7.5f)
        textPaint.typeface = gbFuturaFont
        textPaint.color = Color.parseColor("#A5ABB3")
        textPaint.textSize = scaleSize
        textPaint.letterSpacing = 0.04f
        val scaleLeft = screenOuterRect.left
        val scaleRight = screenOuterRect.right
        val vhfY = footerTop + footerH * 0.25f
        val uhfY = footerTop + footerH * 0.45f
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("VHF ──", scaleLeft, vhfY, textPaint)
        canvas.drawText("UHF ──", scaleLeft, uhfY, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("2  4   5   6       7   11 13", bezelRect.centerX(), vhfY, textPaint)
        canvas.drawText("14   30  40 50 60   69", bezelRect.centerX(), uhfY, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("── CH", scaleRight, vhfY, textPaint)
        canvas.drawText("── CH", scaleRight, uhfY, textPaint)
        textPaint.letterSpacing = 0f

        // Bold crisp brand wordmark centered on lower glass bezel
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbUiBoldFont
        textPaint.letterSpacing = 0.14f
        textPaint.color = Color.parseColor(if (isSgb2) "#D2E4F8" else "#CFD3D8")
        textPaint.textSize = (bezelRect.width() * 0.052f).coerceAtLeast(12f)
        canvas.drawText("EVERYBOY", bezelRect.centerX(), footerTop + footerH * 0.80f, textPaint)
        textPaint.letterSpacing = 0f

        // Embossed CH CALL / ◁ TUNING ▷ labels above recessed horizontal groove
        val lblY = tvGrooveRect.top - (tvGrooveRect.height() * 0.26f).coerceAtLeast(6f)
        textPaint.typeface = gbFuturaFont
        textPaint.color = Color.parseColor(if (isSgb2) "#9EB2CC" else "#9DA0A6")
        textPaint.textSize = (sw * 0.025f).coerceAtLeast(8.5f)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("CH CALL", menuBtnCenter.x, lblY, textPaint)
        val rockerMidX = (selectRect.left + startRect.right) / 2f
        canvas.drawText("◁    TUNING    ▷", rockerMidX, lblY, textPaint)

        // Recessed horizontal groove channel bar
        val gR = tvGrooveRect.height() / 2f
        fillPaint.color = Color.argb(200, 5, 6, 8)
        canvas.drawRoundRect(tvGrooveRect, gR, gR, fillPaint)
        strokePaint.color = Color.argb(55, 255, 255, 255)
        strokePaint.strokeWidth = 1.2f
        canvas.drawRoundRect(tvGrooveRect, gR, gR, strokePaint)

        // Left glossy dome button (aesthetic Pocketvision CH CALL hardware detail)
        fillPaint.shader = RadialGradient(
            menuBtnCenter.x - menuBtnRadius * 0.3f,
            menuBtnCenter.y - menuBtnRadius * 0.3f,
            menuBtnRadius * 1.4f,
            intArrayOf(
                Color.parseColor("#565A62"),
                Color.parseColor("#14161A"),
                Color.parseColor("#08090B")
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(menuBtnCenter.x, menuBtnCenter.y, menuBtnRadius, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(65, 255, 255, 255)
        strokePaint.strokeWidth = 1.2f
        canvas.drawCircle(menuBtnCenter.x, menuBtnCenter.y, menuBtnRadius, strokePaint)

        // Dual-segment TUNING rocker bar = SELECT (left) & START (right)
        drawTvRockerHalf(canvas, selectRect, "SELECT", (currentMask and 0x40) != 0)
        drawTvRockerHalf(canvas, startRect, "START", (currentMask and 0x80) != 0)

        // Ergonomic matte-black D-Pad & B/A buttons
        drawDpad(
            canvas,
            Color.argb(120, 8, 9, 12),
            if (isSgb2) "#2B384C" else "#2F3238",
            "#101216",
            if (isSgb2) "#6FA9EE" else "#8D96A4"
        )
        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, if (isSgb2) "#35465E" else "#363940", "#101216", (currentMask and 0x20) != 0)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, if (isSgb2) "#35465E" else "#363940", "#101216", (currentMask and 0x10) != 0)

        textPaint.color = Color.parseColor(if (isSgb2) "#B0C6E0" else "#A2A6AE")
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbUiBoldFont
        textPaint.textSize = (abRadius * 0.56f).coerceAtLeast(11f)
        canvas.drawText("B", btnBCenter.x, btnBCenter.y + abRadius * 1.56f, textPaint)
        canvas.drawText("A", btnACenter.x, btnACenter.y + abRadius * 1.56f, textPaint)

        // Rectangular perforated speaker dot matrix matching Pocketvision photo
        drawTvSpeakerGrille(canvas)
    }

    private fun drawTvRockerHalf(canvas: Canvas, rect: RectF, label: String, pressed: Boolean) {
        val r = rect.height() / 2f
        val dy = if (pressed) 1.5f else 0f
        fillPaint.alpha = 255
        fillPaint.shader = LinearGradient(
            0f, rect.top, 0f, rect.bottom,
            intArrayOf(
                Color.parseColor(if (pressed) "#23262C" else "#3D414A"),
                Color.parseColor(if (pressed) "#101215" else "#16181C")
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect.left, rect.top + dy, rect.right, rect.bottom + dy, r, r, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(if (pressed) 125 else 55, 255, 255, 255)
        strokePaint.strokeWidth = 1f
        canvas.drawRoundRect(rect.left, rect.top + dy, rect.right, rect.bottom + dy, r, r, strokePaint)

        textPaint.color = Color.parseColor(if (pressed) "#FFFFFF" else "#9DA3AD")
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbFuturaFont
        textPaint.textSize = (rect.height() * 0.52f).coerceAtLeast(7.5f)
        canvas.drawText(label, rect.centerX(), rect.centerY() + dy + textPaint.textSize * 0.34f, textPaint)
    }

    private fun drawTvSpeakerGrille(canvas: Canvas) {
        val cols = 15
        val rows = 7
        val dx = speakerRect.width() / (cols - 1).coerceAtLeast(1)
        val dy = speakerRect.height() / (rows - 1).coerceAtLeast(1)
        val dotR = (min(dx, dy) * 0.32f).coerceAtLeast(2f)
        fillPaint.color = Color.parseColor("#08090B")
        for (r in 0 until rows) {
            val y = speakerRect.top + r * dy
            for (c in 0 until cols) {
                val x = speakerRect.left + c * dx
                canvas.drawCircle(x, y, dotR, fillPaint)
            }
        }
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

        // Controls (MENU button moved cleanly to the top navigation bar ☰ icon)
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
        val gbcBmp = logoGbcBitmap ?: return
        val footerH = (bezelRect.bottom - screenOuterRect.bottom).coerceAtLeast(16f)
        val maxW = bezelRect.width() * 0.84f
        val maxH = footerH * 0.54f
        drawBitmapFitCentered(canvas, gbcBmp, bezelRect.centerX(), screenOuterRect.bottom + footerH * 0.52f, maxW, maxH)
    }

    private fun drawBitmapFitCentered(canvas: Canvas, bmp: Bitmap, cx: Float, cy: Float, maxW: Float, maxH: Float) {
        val aspect = bmp.width.toFloat() / bmp.height.toFloat()
        var w = maxW
        var h = w / aspect
        if (h > maxH) {
            h = maxH
            w = h * aspect
        }
        tempRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        canvas.drawBitmap(bmp, null, tempRect, logoPaint)
    }

    private fun drawBitmapFitLeft(canvas: Canvas, bmp: Bitmap, left: Float, cy: Float, maxW: Float, maxH: Float) {
        val aspect = bmp.width.toFloat() / bmp.height.toFloat()
        var w = maxW
        var h = w / aspect
        if (h > maxH) {
            h = maxH
            w = h * aspect
        }
        tempRect.set(left, cy - h / 2f, left + w, cy + h / 2f)
        canvas.drawBitmap(bmp, null, tempRect, logoPaint)
    }

    // ==================== 3. GAME BOY ADVANCE SP ("UNHINGED" ANODIZED BLUE) ====================

    private fun drawGbaConsole(canvas: Canvas) {
        val sw = shellRect.width()
        val rShell = sw * 0.042f

        // Single-piece machined anodized blue CNC aluminum unibody slab
        fillPaint.alpha = 255
        fillPaint.shader = shellGradient
        canvas.drawRoundRect(shellRect, rShell, rShell, fillPaint)
        fillPaint.shader = null

        // Subtle brushed metallic horizontal highlight band (cached shader)
        val layoutHash = (shellRect.left.toBits() * 31) xor (shellRect.top.toBits() * 17) xor
            (shellRect.right.toBits() * 13) xor (dpadCenter.x.toBits() * 7) xor (btnACenter.y.toBits())
        if (layoutHash != gbaSpLayoutHash) {
            gbaSpLayoutHash = layoutHash
            gbaSpBandShader = LinearGradient(
                shellRect.left, shellRect.top, shellRect.right, shellRect.top,
                intArrayOf(
                    Color.argb(60, 175, 220, 255),
                    Color.argb(0, 255, 255, 255),
                    Color.argb(30, 180, 225, 255),
                    Color.argb(0, 255, 255, 255),
                    Color.argb(55, 10, 40, 88)
                ),
                floatArrayOf(0f, 0.08f, 0.5f, 0.92f, 1f),
                Shader.TileMode.CLAMP
            )
            gbaSpBezelShader = LinearGradient(
                bezelRect.left, bezelRect.top, bezelRect.right, bezelRect.bottom,
                intArrayOf(
                    Color.parseColor("#181A1F"),
                    Color.parseColor("#0D0E12"),
                    Color.parseColor("#08090B")
                ),
                null, Shader.TileMode.CLAMP
            )
            val mDishR = menuBtnRadius * 1.55f
            gbaSpMenuDishShader = RadialGradient(
                menuBtnCenter.x, menuBtnCenter.y - mDishR * 0.2f, mDishR * 1.1f,
                intArrayOf(Color.parseColor("#0D3670"), Color.parseColor("#2A7ED8")),
                null, Shader.TileMode.CLAMP
            )
            val dpDishR = dpadRadius * 1.30f
            gbaSpDpadDishShader = RadialGradient(
                dpadCenter.x, dpadCenter.y - dpDishR * 0.18f, dpDishR * 1.08f,
                intArrayOf(Color.parseColor("#0E3A78"), Color.parseColor("#2574CC"), Color.parseColor("#388BE0")),
                floatArrayOf(0f, 0.72f, 1f), Shader.TileMode.CLAMP
            )
            val abCx0 = (btnBCenter.x + btnACenter.x) / 2f
            val abCy0 = (btnBCenter.y + btnACenter.y) / 2f
            gbaSpAbAngleDeg = Math.toDegrees(atan2((btnACenter.y - btnBCenter.y).toDouble(), (btnACenter.x - btnBCenter.x).toDouble())).toFloat()
            val wellW0 = hypot(btnACenter.x - btnBCenter.x, btnACenter.y - btnBCenter.y) + abRadius * 2.8f
            val wellH0 = abRadius * 2.75f
            gbaSpAbWellRect.set(abCx0 - wellW0 / 2f, abCy0 - wellH0 / 2f, abCx0 + wellW0 / 2f, abCy0 + wellH0 / 2f)
            gbaSpAbWellShader = LinearGradient(
                0f, gbaSpAbWellRect.top, 0f, gbaSpAbWellRect.bottom,
                intArrayOf(Color.parseColor("#0D3874"), Color.parseColor("#2E82D8")),
                null, Shader.TileMode.CLAMP
            )
            val sDishR = ssCircleRadius * 1.95f
            gbaSpSelDishShader = RadialGradient(
                selectCenter.x, selectCenter.y - sDishR * 0.2f, sDishR * 1.05f,
                intArrayOf(Color.parseColor("#0D3670"), Color.parseColor("#2A7FD8")),
                null, Shader.TileMode.CLAMP
            )
            gbaSpStartDishShader = RadialGradient(
                startCenter.x, startCenter.y - sDishR * 0.2f, sDishR * 1.05f,
                intArrayOf(Color.parseColor("#0D3670"), Color.parseColor("#2A7FD8")),
                null, Shader.TileMode.CLAMP
            )
        }

        fillPaint.shader = gbaSpBandShader
        canvas.drawRoundRect(shellRect, rShell, rShell, fillPaint)
        fillPaint.shader = null

        // Outer CNC chamfer rim
        strokePaint.color = Color.argb(120, 140, 200, 255)
        strokePaint.strokeWidth = 2.4f
        canvas.drawRoundRect(shellRect, rShell, rShell, strokePaint)

        // Full-width glossy jet-black glass lens bezel
        val rBezel = sw * 0.018f
        fillPaint.shader = gbaSpBezelShader
        canvas.drawRoundRect(bezelRect, rBezel, rBezel, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(115, 10, 38, 82)
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(bezelRect, rBezel, rBezel, strokePaint)

        // 240x160 3:2 LCD screen
        drawLcdCommon(canvas, "#2A3648", "#35445A", "#D8E6F5")

        // Authentic transparent official GAME BOY ADVANCE SP logo beneath LCD
        val gbaBmp = logoGbaSpBitmap
        if (gbaBmp != null) {
            val footerH = (bezelRect.bottom - screenOuterRect.bottom).coerceAtLeast(14f)
            val maxW = bezelRect.width() * 0.64f
            val maxH = footerH * 0.30f
            drawBitmapFitCentered(canvas, gbaBmp, bezelRect.centerX(), screenOuterRect.bottom + footerH * 0.50f, maxW, maxH)
        }

        // Right-edge side power & charge LED slits (authentic SP hardware placement)
        val slitW = sw * 0.028f
        val slitH = (sw * 0.019f).coerceAtLeast(6f)
        fillPaint.color = if (biosAvailable) Color.parseColor("#4CE664") else Color.parseColor("#1E2C22")
        canvas.drawRect(shellRect.right - slitW, powerLedCenter.y - slitH / 2f, shellRect.right - 2f, powerLedCenter.y + slitH / 2f, fillPaint)
        fillPaint.color = when {
            eReaderBadge -> Color.parseColor("#38D9B8")
            gbaVideoBadge -> Color.parseColor("#F5A623")
            else -> Color.parseColor("#102238")
        }
        canvas.drawRect(shellRect.right - slitW, powerLedCenter.y + slitH * 1.35f, shellRect.right - 2f, powerLedCenter.y + slitH * 2.35f, fillPaint)

        // Sleek anodized blue L & R shoulder buttons
        drawShoulderButton(canvas, btnLRect, "L", (currentMask and (1 shl 9)) != 0)
        drawShoulderButton(canvas, btnRRect, "R", (currentMask and (1 shl 8)) != 0)

        // Signature centered machined circular recess + dome anodized blue brightness/indicator button
        val dishR = menuBtnRadius * 1.55f
        fillPaint.shader = gbaSpMenuDishShader
        canvas.drawCircle(menuBtnCenter.x, menuBtnCenter.y, dishR, fillPaint)
        fillPaint.shader = null
        drawColoredRoundButton(canvas, menuBtnCenter.x, menuBtnCenter.y, menuBtnRadius, "#3A8EE6", "#1654A4", false)

        // Machined circular dish + anodized blue CNC D-pad
        val dpadDishR = dpadRadius * 1.30f
        fillPaint.shader = gbaSpDpadDishShader
        canvas.drawCircle(dpadCenter.x, dpadCenter.y, dpadDishR, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(95, 130, 196, 255)
        strokePaint.strokeWidth = 1.6f
        canvas.drawCircle(dpadCenter.x, dpadCenter.y, dpadDishR, strokePaint)
        drawDpad(canvas, Color.argb(40, 6, 24, 56), "#3C94EC", "#1658AB", "#9ED2FF")

        // Slanted stadium machined recess + anodized blue CNC B & A buttons
        canvas.save()
        canvas.rotate(gbaSpAbAngleDeg, gbaSpAbWellRect.centerX(), gbaSpAbWellRect.centerY())
        val wellH = gbaSpAbWellRect.height()
        fillPaint.shader = gbaSpAbWellShader
        canvas.drawRoundRect(gbaSpAbWellRect, wellH / 2f, wellH / 2f, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(90, 130, 196, 255)
        strokePaint.strokeWidth = 1.6f
        canvas.drawRoundRect(gbaSpAbWellRect, wellH / 2f, wellH / 2f, strokePaint)
        canvas.restore()

        val bPressed = (currentMask and (1 shl 1)) != 0
        val aPressed = (currentMask and (1 shl 0)) != 0
        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, "#3C94EC", "#1554A4", bPressed)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, "#3C94EC", "#1554A4", aPressed)

        // Signature 4x4 square perforated speaker dot matrix
        val gap = speakerRadius * 0.44f
        val dotR = (speakerRadius * 0.088f).coerceAtLeast(3f)
        fillPaint.color = Color.parseColor("#091B36")
        for (r in 0..3) {
            for (c in 0..3) {
                val x = speakerCenter.x + (c - 1.5f) * gap
                val y = speakerCenter.y + (r - 1.5f) * gap
                canvas.drawCircle(x, y, dotR, fillPaint)
            }
        }

        // Two circular machined wells + small raised SELECT & START buttons with engraved labels
        val selPressed = (currentMask and (1 shl 2)) != 0
        val startPressed = (currentMask and (1 shl 3)) != 0
        val ssDishR = ssCircleRadius * 1.95f
        strokePaint.color = Color.argb(80, 130, 196, 255)
        strokePaint.strokeWidth = 1.2f
        fillPaint.shader = gbaSpSelDishShader
        canvas.drawCircle(selectCenter.x, selectCenter.y, ssDishR, fillPaint)
        fillPaint.shader = null
        canvas.drawCircle(selectCenter.x, selectCenter.y, ssDishR, strokePaint)
        fillPaint.shader = gbaSpStartDishShader
        canvas.drawCircle(startCenter.x, startCenter.y, ssDishR, fillPaint)
        fillPaint.shader = null
        canvas.drawCircle(startCenter.x, startCenter.y, ssDishR, strokePaint)
        drawColoredRoundButton(canvas, selectCenter.x, selectCenter.y, ssCircleRadius, "#3A8EE6", "#1654A4", selPressed)
        drawColoredRoundButton(canvas, startCenter.x, startCenter.y, ssCircleRadius, "#3A8EE6", "#1654A4", startPressed)
        textPaint.color = Color.parseColor("#0E2D5A")
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbUiBoldFont
        textPaint.letterSpacing = 0.06f
        textPaint.textSize = (ssCircleRadius * 0.72f).coerceAtLeast(10f)
        canvas.drawText("SELECT", selectCenter.x, selectCenter.y - ssDishR * 1.26f, textPaint)
        canvas.drawText("START", startCenter.x, startCenter.y - ssDishR * 1.26f, textPaint)
        textPaint.letterSpacing = 0f
    }

    private fun drawShoulderButton(canvas: Canvas, rect: RectF, label: String, pressed: Boolean) {
        val r = rect.height() * 0.44f
        fillPaint.color = if (pressed) Color.parseColor("#4DA0F2") else Color.parseColor("#1856A4")
        canvas.drawRoundRect(rect, r, r, fillPaint)
        strokePaint.color = if (pressed) Color.parseColor("#BBE0FF") else Color.argb(120, 140, 200, 255)
        strokePaint.strokeWidth = 1.4f
        canvas.drawRoundRect(rect, r, r, strokePaint)
        textPaint.color = if (pressed) Color.WHITE else Color.parseColor("#C6E2FF")
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbUiBoldFont
        textPaint.textSize = rect.height() * 0.46f
        canvas.drawText(label, rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
    }

    // ==================== 6. ORIGINAL GBA (AGB-001, INDIGO LANDSCAPE) ====================

    private fun computeGbaOgLayout() {
        val sw = shellRect.width()
        val sh = shellRect.height()

        // Clamp ergonomic landscape proportions (~2.02:1 max width so it looks authentic on tall phones)
        val targetW = sw.coerceAtMost(sh * 2.18f)
        val targetH = sh.coerceAtMost(targetW * 0.56f)
        val cx = shellRect.centerX()
        val cy = shellRect.centerY()
        shellRect.set(cx - targetW / 2f, cy - targetH / 2f, cx + targetW / 2f, cy + targetH / 2f)

        val w = shellRect.width()
        val h = shellRect.height()

        shellGradient = LinearGradient(
            shellRect.left, shellRect.top, shellRect.left, shellRect.bottom,
            intArrayOf(
                Color.parseColor("#7365C4"),
                Color.parseColor("#5B4CA8"),
                Color.parseColor("#473A8C"),
                Color.parseColor("#382D72")
            ),
            floatArrayOf(0f, 0.25f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )

        // L & R light-gray shoulder triggers along upper curved corners
        val shW = w * 0.165f
        val shH = (h * 0.115f).coerceIn(22f, 38f)
        btnLRect.set(shellRect.left + w * 0.055f, shellRect.top - 2f, shellRect.left + w * 0.055f + shW, shellRect.top + shH)
        btnRRect.set(shellRect.right - w * 0.055f - shW, shellRect.top - 2f, shellRect.right - w * 0.055f, shellRect.top + shH)

        // Centered curved black glass lens bezel holding 240x160 (3:2) LCD + logo_gba below
        val bezelW = w * 0.50f
        val bezelH = h * 0.78f
        bezelRect.set(cx - bezelW / 2f, shellRect.top + h * 0.125f, cx + bezelW / 2f, shellRect.top + h * 0.125f + bezelH)

        val padX = bezelW * 0.07f
        val padTop = bezelH * 0.065f
        val padBot = bezelH * 0.19f
        val maxLcdW = bezelW - padX * 2f
        val maxLcdH = bezelH - padTop - padBot
        val aspect = 240f / 160f
        val sW: Float
        val sH: Float
        if (maxLcdW / maxLcdH > aspect) {
            sH = maxLcdH; sW = sH * aspect
        } else {
            sW = maxLcdW; sH = sW / aspect
        }
        screenRect.set(
            bezelRect.centerX() - sW / 2f,
            bezelRect.top + padTop + (maxLcdH - sH) / 2f,
            bezelRect.centerX() + sW / 2f,
            bezelRect.top + padTop + (maxLcdH - sH) / 2f + sH
        )
        screenOuterRect.set(screenRect.left - 3f, screenRect.top - 3f, screenRect.right + 3f, screenRect.bottom + 3f)

        // Left ergonomic wing: D-pad + stacked START (top) / SELECT (bottom)
        val leftWingCx = (shellRect.left + w * 0.04f + bezelRect.left) / 2f
        dpadRadius = minOf(bezelRect.left - shellRect.left - w * 0.04f, h) * 0.255f
        dpadRadius = dpadRadius.coerceIn(32f, 64f)
        dpadArmHalf = dpadRadius * 0.34f
        dpadCenter.set(leftWingCx - w * 0.008f, shellRect.top + h * 0.35f)

        ssCircleRadius = (h * 0.042f).coerceIn(10f, 16f)
        val ssX = leftWingCx + w * 0.025f
        startCenter.set(ssX, shellRect.top + h * 0.61f)
        selectCenter.set(ssX, shellRect.top + h * 0.755f)

        // Right ergonomic wing: POWER LED, staggered B / A buttons, 5 horizontal speaker slits
        val rightWingCx = (bezelRect.right + shellRect.right - w * 0.04f) / 2f
        powerLedCenter.set(bezelRect.right + (shellRect.right - bezelRect.right) * 0.22f, shellRect.top + h * 0.225f)

        abRadius = (h * 0.072f).coerceIn(18f, 30f)
        btnBCenter.set(rightWingCx - abRadius * 1.18f, shellRect.top + h * 0.455f)
        btnACenter.set(rightWingCx + abRadius * 1.24f, shellRect.top + h * 0.385f)

        speakerCenter.set(rightWingCx + w * 0.005f, shellRect.top + h * 0.71f)
        speakerRadius = (h * 0.14f).coerceIn(28f, 52f)
    }

    private fun drawGbaOgConsole(canvas: Canvas) {
        val w = shellRect.width()
        val h = shellRect.height()
        val rShell = h * 0.22f

        // Light-gray ergonomic outer side bumper grips (behind main indigo faceplate)
        val gripW = w * 0.055f
        val leftGrip = RectF(shellRect.left - gripW * 0.15f, shellRect.top + h * 0.14f, shellRect.left + gripW * 1.25f, shellRect.bottom - h * 0.08f)
        val rightGrip = RectF(shellRect.right - gripW * 1.25f, shellRect.top + h * 0.14f, shellRect.right + gripW * 0.15f, shellRect.bottom - h * 0.08f)
        fillPaint.shader = LinearGradient(
            0f, leftGrip.top, 0f, leftGrip.bottom,
            intArrayOf(Color.parseColor("#E3E5EA"), Color.parseColor("#C2C6CE"), Color.parseColor("#A5AAB4")),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(leftGrip, h * 0.18f, h * 0.18f, fillPaint)
        canvas.drawRoundRect(rightGrip, h * 0.18f, h * 0.18f, fillPaint)
        fillPaint.shader = null

        // Light-gray L & R shoulder buttons peeking above top curved shoulders
        drawLightGrayTrigger(canvas, btnLRect, "L", (currentMask and (1 shl 9)) != 0)
        drawLightGrayTrigger(canvas, btnRRect, "R", (currentMask and (1 shl 8)) != 0)

        // Drop shadow under main indigo body
        fillPaint.color = Color.argb(120, 12, 8, 28)
        tempRect.set(shellRect.left + 4f, shellRect.top + 8f, shellRect.right + 4f, shellRect.bottom + 8f)
        canvas.drawRoundRect(tempRect, rShell, rShell, fillPaint)

        // Main Indigo AGB-001 shell
        fillPaint.shader = shellGradient
        canvas.drawRoundRect(shellRect, rShell, rShell, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(105, 195, 185, 255)
        strokePaint.strokeWidth = 2.2f
        canvas.drawRoundRect(shellRect, rShell, rShell, strokePaint)

        // Top-center subtle recessed "Nintendo" oval emboss
        val ninW = w * 0.135f
        val ninH = (h * 0.068f).coerceAtLeast(16f)
        tempRect.set(shellRect.centerX() - ninW / 2f, shellRect.top + h * 0.032f, shellRect.centerX() + ninW / 2f, shellRect.top + h * 0.032f + ninH)
        strokePaint.color = Color.argb(75, 255, 255, 255)
        strokePaint.strokeWidth = 1.2f
        canvas.drawRoundRect(tempRect, ninH / 2f, ninH / 2f, strokePaint)
        textPaint.color = Color.argb(135, 210, 205, 245)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbUiBoldFont
        textPaint.textSize = ninH * 0.56f
        canvas.drawText("Nintendo", tempRect.centerX(), tempRect.centerY() + textPaint.textSize * 0.34f, textPaint)

        // Glossy black curved lens bezel
        val rBezel = bezelRect.height() * 0.095f
        fillPaint.shader = LinearGradient(
            bezelRect.left, bezelRect.top, bezelRect.right, bezelRect.bottom,
            intArrayOf(Color.parseColor("#23262D"), Color.parseColor("#111318"), Color.parseColor("#0B0C0F")),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(bezelRect, rBezel, rBezel, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(95, 255, 255, 255)
        strokePaint.strokeWidth = 1.5f
        canvas.drawRoundRect(bezelRect, rBezel, rBezel, strokePaint)

        // 240x160 3:2 LCD
        drawLcdCommon(canvas, "#382E6B", "#4B3F8A", "#DED9F6")

        // Official transparent GAME BOY ADVANCE logo beneath LCD (using user-renamed logo_gba.png)
        val gbaLogo = logoGbaBitmap
        if (gbaLogo != null) {
            val footerH = (bezelRect.bottom - screenOuterRect.bottom).coerceAtLeast(16f)
            drawBitmapFitCentered(
                canvas,
                gbaLogo,
                bezelRect.centerX(),
                screenOuterRect.bottom + footerH * 0.52f,
                bezelRect.width() * 0.66f,
                footerH * 0.48f
            )
        }

        // Light-gray D-pad
        drawDpad(canvas, Color.argb(85, 22, 16, 48), "#E4E6EB", "#A9ADB6", "#6A6E78")

        // Stacked light-gray START (top) & SELECT (bottom) round buttons with embossed labels
        val startPressed = (currentMask and (1 shl 3)) != 0
        val selPressed = (currentMask and (1 shl 2)) != 0
        drawColoredRoundButton(canvas, startCenter.x, startCenter.y, ssCircleRadius, "#E6E8ED", "#A5AAB4", startPressed)
        drawColoredRoundButton(canvas, selectCenter.x, selectCenter.y, ssCircleRadius, "#E6E8ED", "#A5AAB4", selPressed)
        textPaint.color = Color.argb(185, 218, 212, 248)
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.typeface = gbUiBoldFont
        textPaint.textSize = (ssCircleRadius * 0.72f).coerceAtLeast(9.5f)
        canvas.drawText("START", startCenter.x - ssCircleRadius * 1.45f, startCenter.y + textPaint.textSize * 0.34f, textPaint)
        canvas.drawText("SELECT", selectCenter.x - ssCircleRadius * 1.45f, selectCenter.y + textPaint.textSize * 0.34f, textPaint)

        // Upper-right POWER LED indicator
        fillPaint.color = if (biosAvailable) Color.parseColor("#4CE664") else Color.parseColor("#2A2245")
        canvas.drawCircle(powerLedCenter.x, powerLedCenter.y, (h * 0.017f).coerceAtLeast(4f), fillPaint)
        textPaint.color = Color.argb(175, 218, 212, 248)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = (h * 0.032f).coerceAtLeast(9f)
        canvas.drawText("POWER", powerLedCenter.x + h * 0.032f, powerLedCenter.y + textPaint.textSize * 0.34f, textPaint)

        // Staggered light-gray B & A buttons with embossed letters
        val bPressed = (currentMask and (1 shl 1)) != 0
        val aPressed = (currentMask and (1 shl 0)) != 0
        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, "#E6E8ED", "#A5AAB4", bPressed)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, "#E6E8ED", "#A5AAB4", aPressed)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.argb(145, 72, 74, 86)
        textPaint.textSize = abRadius * 0.72f
        canvas.drawText("B", btnBCenter.x, btnBCenter.y + textPaint.textSize * 0.34f, textPaint)
        canvas.drawText("A", btnACenter.x, btnACenter.y + textPaint.textSize * 0.34f, textPaint)

        // 5 horizontal speaker slits on lower-right wing
        val slitW = speakerRadius * 1.48f
        val slitH = (h * 0.015f).coerceAtLeast(3.5f)
        val slitGap = speakerRadius * 0.24f
        fillPaint.color = Color.parseColor("#241C4C")
        for (i in 0..4) {
            val y = speakerCenter.y + (i - 2) * slitGap
            tempRect.set(speakerCenter.x - slitW / 2f, y - slitH / 2f, speakerCenter.x + slitW / 2f, y + slitH / 2f)
            canvas.drawRoundRect(tempRect, slitH / 2f, slitH / 2f, fillPaint)
        }
    }

    private fun drawLightGrayTrigger(canvas: Canvas, rect: RectF, label: String, pressed: Boolean) {
        val r = rect.height() * 0.45f
        fillPaint.color = if (pressed) Color.parseColor("#FFFFFF") else Color.parseColor("#CFD2D9")
        canvas.drawRoundRect(rect, r, r, fillPaint)
        strokePaint.color = if (pressed) Color.parseColor("#9B95C8") else Color.parseColor("#8A8F99")
        strokePaint.strokeWidth = 1.4f
        canvas.drawRoundRect(rect, r, r, strokePaint)
        textPaint.color = Color.parseColor("#4F5360")
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbUiBoldFont
        textPaint.textSize = rect.height() * 0.44f
        canvas.drawText(label, rect.centerX(), rect.centerY() + textPaint.textSize * 0.34f, textPaint)
    }

    // ==================== 7. GAME BOY MICRO (OXY-001, SILVER LANDSCAPE) ====================

    private fun computeGbaMicroLayout() {
        val sw = shellRect.width()
        val sh = shellRect.height()

        // Signature ultra-sleek rectangular Micro aspect ratio (~2.02:1)
        val targetW = sw.coerceAtMost(sh * 2.25f)
        val targetH = sh.coerceAtMost(targetW * 0.50f)
        val cx = shellRect.centerX()
        val cy = shellRect.centerY()
        shellRect.set(cx - targetW / 2f, cy - targetH / 2f, cx + targetW / 2f, cy + targetH / 2f)

        val w = shellRect.width()
        val h = shellRect.height()

        shellGradient = LinearGradient(
            shellRect.left, shellRect.top, shellRect.right, shellRect.bottom,
            intArrayOf(
                Color.parseColor("#DCDEE3"),
                Color.parseColor("#B9BDC4"),
                Color.parseColor("#9FA4AC"),
                Color.parseColor("#C7CBD2")
            ),
            floatArrayOf(0f, 0.32f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )

        // Slim top L & R triggers
        val shW = w * 0.145f
        val shH = (h * 0.105f).coerceIn(20f, 34f)
        btnLRect.set(shellRect.left + w * 0.045f, shellRect.top - 2f, shellRect.left + w * 0.045f + shW, shellRect.top + shH)
        btnRRect.set(shellRect.right - w * 0.045f - shW, shellRect.top - 2f, shellRect.right - w * 0.045f, shellRect.top + shH)

        // Clean centered rectangular 240x160 backlit LCD (no logo on faceplate!)
        val maxLcdW = w * 0.44f
        val maxLcdH = h * 0.65f
        val aspect = 240f / 160f
        val sW: Float
        val sH: Float
        if (maxLcdW / maxLcdH > aspect) {
            sH = maxLcdH; sW = sH * aspect
        } else {
            sW = maxLcdW; sH = sW / aspect
        }
        screenRect.set(cx - sW / 2f, cy - sH / 2f - h * 0.04f, cx + sW / 2f, cy + sH / 2f - h * 0.04f)
        screenOuterRect.set(screenRect.left - 3f, screenRect.top - 3f, screenRect.right + 3f, screenRect.bottom + 3f)
        bezelRect.set(screenOuterRect)

        // Left glossy black D-pad with silver ticks
        dpadRadius = minOf(screenOuterRect.left - shellRect.left, h) * 0.28f
        dpadRadius = dpadRadius.coerceIn(30f, 62f)
        dpadArmHalf = dpadRadius * 0.34f
        dpadCenter.set((shellRect.left + screenOuterRect.left) / 2f, cy - h * 0.04f)

        // Right glossy black lowercase 'b' (lower-left) & 'a' (upper-right) buttons
        abRadius = (h * 0.090f).coerceIn(19f, 34f)
        val rightCx = (screenOuterRect.right + shellRect.right) / 2f
        btnBCenter.set(rightCx - abRadius * 1.18f, cy + h * 0.02f)
        btnACenter.set(rightCx + abRadius * 1.24f, cy - h * 0.11f)

        // 3 tiny horizontal speaker slots beneath b/a
        speakerCenter.set(rightCx + w * 0.01f, shellRect.bottom - h * 0.22f)
        speakerRadius = (w * 0.04f).coerceIn(14f, 26f)

        // Bottom-edge chrome SELECT & START slim pill buttons
        val ssW = (w * 0.085f).coerceIn(48f, 76f)
        val ssH = (h * 0.085f).coerceIn(18f, 28f)
        val ssGap = ssW * 0.34f
        val ssY = shellRect.bottom - ssH * 0.62f
        selectRect.set(cx - ssGap / 2f - ssW, ssY - ssH / 2f, cx - ssGap / 2f, ssY + ssH / 2f)
        startRect.set(cx + ssGap / 2f, ssY - ssH / 2f, cx + ssGap / 2f + ssW, ssY + ssH / 2f)
        selectCenter.set(selectRect.centerX(), selectRect.centerY())
        startCenter.set(startRect.centerX(), startRect.centerY())
        ssCircleRadius = ssH * 0.72f
    }

    private fun drawGbaMicroConsole(canvas: Canvas) {
        val w = shellRect.width()
        val h = shellRect.height()
        val rShell = h * 0.11f

        // Subtle brushed metal shoulder buttons
        drawLightGrayTrigger(canvas, btnLRect, "L", (currentMask and (1 shl 9)) != 0)
        drawLightGrayTrigger(canvas, btnRRect, "R", (currentMask and (1 shl 8)) != 0)

        // Drop shadow under Micro body
        fillPaint.color = Color.argb(125, 10, 12, 16)
        tempRect.set(shellRect.left + 4f, shellRect.top + 8f, shellRect.right + 4f, shellRect.bottom + 8f)
        canvas.drawRoundRect(tempRect, rShell, rShell, fillPaint)

        // Outer metallic silver aluminum chassis
        fillPaint.color = Color.parseColor("#8A8F97")
        canvas.drawRoundRect(shellRect, rShell, rShell, fillPaint)
        strokePaint.color = Color.parseColor("#545860")
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(shellRect, rShell, rShell, strokePaint)

        // Removable brushed silver faceplate framed by glossy black groove
        val fpInset = (h * 0.036f).coerceAtLeast(6f)
        val fpRect = RectF(shellRect.left + fpInset, shellRect.top + fpInset, shellRect.right - fpInset, shellRect.bottom - fpInset * 1.45f)
        fillPaint.shader = shellGradient
        canvas.drawRoundRect(fpRect, rShell * 0.75f, rShell * 0.75f, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.parseColor("#2A2D33")
        strokePaint.strokeWidth = 2.0f
        canvas.drawRoundRect(fpRect, rShell * 0.75f, rShell * 0.75f, strokePaint)

        // Clean rectangular backlit 240x160 LCD (no logo)
        drawLcdCommon(canvas, "#383C44", "#4A4F5A", "#E8ECF2")

        // Glossy black D-pad with crisp white/silver directional dash ticks
        drawDpad(canvas, Color.argb(110, 20, 22, 26), "#23252A", "#0C0D10", "#D0D4DC")

        // Glossy black round buttons with lowercase white 'b' and 'a'
        val bPressed = (currentMask and (1 shl 1)) != 0
        val aPressed = (currentMask and (1 shl 0)) != 0
        drawColoredRoundButton(canvas, btnBCenter.x, btnBCenter.y, abRadius, "#2A2D33", "#0B0C0E", bPressed)
        drawColoredRoundButton(canvas, btnACenter.x, btnACenter.y, abRadius, "#2A2D33", "#0B0C0E", aPressed)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = gbUiBoldFont
        textPaint.color = Color.parseColor("#F0F2F5")
        textPaint.textSize = abRadius * 0.92f
        canvas.drawText("b", btnBCenter.x, btnBCenter.y + textPaint.textSize * 0.30f, textPaint)
        canvas.drawText("a", btnACenter.x, btnACenter.y + textPaint.textSize * 0.30f, textPaint)

        // 3 tiny horizontal speaker slots below buttons
        val slotW = speakerRadius * 0.56f
        val slotH = (h * 0.022f).coerceAtLeast(4f)
        val slotGap = slotW * 1.48f
        fillPaint.color = Color.parseColor("#181A1E")
        for (i in -1..1) {
            val sx = speakerCenter.x + i * slotGap
            tempRect.set(sx - slotW / 2f, speakerCenter.y - slotH / 2f, sx + slotW / 2f, speakerCenter.y + slotH / 2f)
            canvas.drawRoundRect(tempRect, slotH / 2f, slotH / 2f, fillPaint)
        }

        // Bottom-edge chrome SELECT & START pill buttons with subtle backlit LED glow
        val selPressed = (currentMask and (1 shl 2)) != 0
        val startPressed = (currentMask and (1 shl 3)) != 0
        val glowColor = if (biosAvailable) Color.argb(120, 120, 195, 255) else Color.argb(50, 0, 0, 0)
        for ((rBtn, label, pressed) in listOf(
            Triple(selectRect, "SELECT", selPressed),
            Triple(startRect, "START", startPressed)
        )) {
            tempRect.set(rBtn.left - 2f, rBtn.top - 2f, rBtn.right + 2f, rBtn.bottom + 2f)
            fillPaint.color = glowColor
            canvas.drawRoundRect(tempRect, rBtn.height() * 0.45f, rBtn.height() * 0.45f, fillPaint)
            fillPaint.shader = LinearGradient(
                0f, rBtn.top, 0f, rBtn.bottom,
                intArrayOf(
                    Color.parseColor(if (pressed) "#FFFFFF" else "#ECEDF0"),
                    Color.parseColor(if (pressed) "#B8BDC6" else "#9DA3AD")
                ),
                null, Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rBtn, rBtn.height() * 0.38f, rBtn.height() * 0.38f, fillPaint)
            fillPaint.shader = null
            strokePaint.color = Color.parseColor("#2E3238")
            strokePaint.strokeWidth = 1.2f
            canvas.drawRoundRect(rBtn, rBtn.height() * 0.38f, rBtn.height() * 0.38f, strokePaint)
            textPaint.color = Color.parseColor("#2B2F36")
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = rBtn.height() * 0.45f
            canvas.drawText(label, rBtn.centerX(), rBtn.centerY() + textPaint.textSize * 0.34f, textPaint)
        }
    }

    // ==================== Shared Drawing Helpers ====================

    private fun drawLcdCommon(canvas: Canvas, idleTop: String, idleBot: String, idleText: String) {
        fillPaint.color = Color.parseColor("#111317")
        canvas.drawRoundRect(screenOuterRect, 4f, 4f, fillPaint)

        if (biosAvailable) {
            val drawRect = if (consoleType.supportsGbGbcCompat && compatMode160x144 && !compatStretchWide) {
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

        val (right, left, up, down) = if (consoleType.isGbaFamily) {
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

        // Reuse cached origin-centered D-pad cross Path & gradient (eliminates per-frame Path.Op.UNION)
        if (cachedDpadR != r || cachedDpadArm != arm) {
            cachedDpadR = r
            cachedDpadArm = arm
            dpadCrossPath.reset()
            dpadCrossPath.addRoundRect(-r, -arm, r, arm, corner, corner, Path.Direction.CW)
            tempPath.reset()
            tempPath.addRoundRect(-arm, -r, arm, r, corner, corner, Path.Direction.CW)
            dpadCrossPath.op(tempPath, Path.Op.UNION)
            cachedDpadTop = ""
        }
        if (cachedDpadTop != topHex || cachedDpadBot != botHex || dpadGradient == null) {
            cachedDpadTop = topHex
            cachedDpadBot = botHex
            dpadGradient = LinearGradient(
                -r, -r, r, r,
                intArrayOf(Color.parseColor(topHex), Color.parseColor(botHex)),
                null, Shader.TileMode.CLAMP
            )
        }

        canvas.save()
        canvas.translate(ox, oy + 5f)
        fillPaint.color = Color.argb(120, 0, 0, 0)
        canvas.drawPath(dpadCrossPath, fillPaint)
        canvas.restore()

        canvas.save()
        canvas.translate(ox, oy)
        fillPaint.alpha = 255
        fillPaint.shader = dpadGradient
        canvas.drawPath(dpadCrossPath, fillPaint)
        fillPaint.shader = null
        strokePaint.color = Color.argb(75, 190, 195, 205)
        strokePaint.strokeWidth = 1.6f
        canvas.drawPath(dpadCrossPath, strokePaint)
        canvas.restore()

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
        val key = "${r.toInt()}_${topHex}_$botHex"
        val shader = roundBtnShaderCache.getOrPut(key) {
            RadialGradient(
                -r * 0.25f, -r * 0.3f, r * 1.35f,
                intArrayOf(Color.parseColor(topHex), Color.parseColor(botHex)),
                null, Shader.TileMode.CLAMP
            )
        }
        canvas.save()
        canvas.translate(cx, cy + pressOff)
        fillPaint.alpha = 255
        fillPaint.shader = shader
        canvas.drawCircle(0f, 0f, r, fillPaint)
        fillPaint.shader = null
        strokePaint.color = if (pressed) Color.argb(160, 255, 255, 255) else Color.argb(75, 255, 255, 255)
        strokePaint.strokeWidth = 1.8f
        canvas.drawCircle(0f, 0f, r - 1f, strokePaint)
        canvas.restore()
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

                // Top bar ‹ Back to Library button
                if (backBtnRect.insetContains(x, y, 10f)) {
                    pressedBack = true
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    invalidate()
                    return true
                }

                // Top bar ☰ Menu icon button
                if (topMenuBtnRect.insetContains(x, y, 10f)) {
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
                if (pressedBack) {
                    if (!backBtnRect.insetContains(event.getX(0), event.getY(0), 20f)) {
                        pressedBack = false
                        invalidate()
                    }
                    return true
                }
                if (pressedMenu) {
                    if (!topMenuBtnRect.insetContains(event.getX(0), event.getY(0), 20f)) {
                        pressedMenu = false
                        invalidate()
                    }
                    return true
                }
                updateButtonsFromPointers(event, -1)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (pressedBack) {
                    pressedBack = false
                    invalidate()
                    if (backBtnRect.insetContains(event.getX(0), event.getY(0), 20f)) {
                        callbacks?.onBackTapped()
                    }
                    return true
                }
                if (pressedMenu) {
                    pressedMenu = false
                    invalidate()
                    if (topMenuBtnRect.insetContains(event.getX(0), event.getY(0), 20f)) {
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
                pressedBack = false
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
        val isGba = consoleType.isGbaFamily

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
                // Circular or pill SELECT / START & L / R shoulders
                if (consoleType == ConsoleType.GBA_MICRO) {
                    if (selectRect.insetContains(x, y, 18f)) mask = mask or (1 shl 2)
                    if (startRect.insetContains(x, y, 18f)) mask = mask or (1 shl 3)
                } else {
                    if (hypot(x - selectCenter.x, y - selectCenter.y) <= ssCircleRadius * 1.6f) {
                        mask = mask or (1 shl 2)
                    }
                    if (hypot(x - startCenter.x, y - startCenter.y) <= ssCircleRadius * 1.6f) {
                        mask = mask or (1 shl 3)
                    }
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
