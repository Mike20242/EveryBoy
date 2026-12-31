package com.everyboy.app

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.security.MessageDigest

class MainActivity : AppCompatActivity(), EveryBoyView.Callbacks {

    private lateinit var everyBoyView: EveryBoyView
    private val audioPlayer = AudioPlayer()

    @Volatile
    private var emuRunning = false
    private var emuThread: Thread? = null
    private var activeConsole: ConsoleType = ConsoleType.GBC
    private var currentRomKey: String? = null
    private var colorCorrection = true
    private var fastForward = false
    private var sgbPaletteIdx = 0
    private var sgbCropBorder = false
    private var frameCount = 0
    private var prevLrMask = 0

    private val sgbPaletteNames = arrayOf(
        "SGB 1A (Classic)",
        "SGB 1B (Warm)",
        "SGB2 (Cool Slate)",
        "Game Boy Green",
        "Ocean Blue",
        "Sunset Peach",
        "Soft Lavender",
        "Monochrome"
    )

    private val prefs by lazy { getSharedPreferences("everyboy_prefs", MODE_PRIVATE) }

    private val pickRomLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            loadRomFromUri(uri, persist = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // First-launch gate: require at least one manually imported BIOS before entering.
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

        val savedId = prefs.getInt("last_console", ConsoleType.GBC.id)
        activeConsole = BiosManager.bestInitialConsole(this, ConsoleType.fromId(savedId))
        EveryBoyNative.setActiveConsole(activeConsole.id)

        colorCorrection = prefs.getBoolean("color_correction", true)
        EveryBoyNative.setColorCorrection(colorCorrection)

        sgbPaletteIdx = prefs.getInt("sgb_palette_idx", 0).coerceIn(0, sgbPaletteNames.lastIndex)
        sgbCropBorder = prefs.getBoolean("sgb_crop_border", false)
        if (activeConsole.isSgb) {
            EveryBoyNative.setSgbBuiltinPalette(sgbPaletteIdx)
        }

        everyBoyView = EveryBoyView(this).apply {
            callbacks = this@MainActivity
            consoleType = activeConsole
            biosAvailable = BiosManager.hasConsoleBios(this@MainActivity, activeConsole)
            showLcdGrid = prefs.getBoolean("lcd_grid", true)
            sgbCropBorder = this@MainActivity.sgbCropBorder
            gbaVideoBadge = false
        }
        audioPlayer.muted = prefs.getBoolean("muted", false)

        setContentView(everyBoyView)

        ViewCompat.setOnApplyWindowInsetsListener(everyBoyView) { v, insets ->
            // Use display cutout insets only so the hidden navigation bar leaves zero blank gap.
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            (v as EveryBoyView).topInset = cutout.top
            v.bottomInset = cutout.bottom
            insets
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enableImmersiveFullscreen()
        }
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

    override fun onResume() {
        super.onResume()
        enableImmersiveFullscreen()
        if (!::everyBoyView.isInitialized) return
        // Only sync BIOS files when no cartridge is currently loaded (avoids resetting after OpenDocument picker)
        if (!everyBoyView.romLoaded) {
            BiosManager.syncAllToNative(this)
        }
        val hasBios = if (everyBoyView.compatMode160x144) {
            BiosManager.hasConsoleBios(this, ConsoleType.GBC) ||
                BiosManager.hasConsoleBios(this, ConsoleType.DMG) ||
                BiosManager.hasConsoleBios(this, ConsoleType.MGB)
        } else {
            BiosManager.hasConsoleBios(this, activeConsole)
        }
        everyBoyView.biosAvailable = hasBios
        everyBoyView.gbaVideoBadge = everyBoyView.romLoaded && EveryBoyNative.isGbaVideoActive()
        // Always boot the active console's real BIOS startup screen (or resume loaded ROM)
        if (hasBios) {
            startEmuLoop()
        }
    }

    override fun onPause() {
        super.onPause()
        stopEmuLoop()
        saveBatteryRamIfNeeded()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopEmuLoop()
        saveBatteryRamIfNeeded()
        audioPlayer.release()
    }

    private fun startEmuLoop() {
        if (emuRunning) return
        emuRunning = true
        audioPlayer.start()

        emuThread = Thread({
            val pixels = everyBoyView.getPixelBuffer()
            // Exact 59.7275 Hz frame period (shared by GB, GBC, and GBA!)
            val frameNanos = 16_742_706L
            var nextFrameTime = System.nanoTime()
            var fpsWindowStart = nextFrameTime
            var fpsFrames = 0

            while (emuRunning) {
                val steps = if (fastForward) 2 else 1
                for (i in 0 until steps) {
                    EveryBoyNative.stepFrameAndCopyArgb(pixels)
                }
                everyBoyView.updateFrame(pixels)
                if (activeConsole.isSgb) {
                    everyBoyView.sgbHasCustomBorder = EveryBoyNative.sgbHasCustomBorder()
                }
                audioPlayer.drainAndWrite()

                if (BuildConfig.DEBUG) {
                    fpsFrames++
                    val now = System.nanoTime()
                    val elapsed = now - fpsWindowStart
                    if (elapsed >= 500_000_000L) {
                        everyBoyView.debugFps = fpsFrames * 1_000_000_000f / elapsed.toFloat()
                        fpsFrames = 0
                        fpsWindowStart = now
                    }
                }

                frameCount++
                if (frameCount % 300 == 0 && EveryBoyNative.isRamDirty()) {
                    saveBatteryRamIfNeeded()
                }

                nextFrameTime += frameNanos
                val sleepNanos = nextFrameTime - System.nanoTime()
                if (sleepNanos > 500_000L) {
                    try {
                        Thread.sleep(sleepNanos / 1_000_000L, (sleepNanos % 1_000_000L).toInt())
                    } catch (_: InterruptedException) {
                        break
                    }
                } else if (sleepNanos < -frameNanos * 4) {
                    nextFrameTime = System.nanoTime()
                }
            }
            if (BuildConfig.DEBUG) {
                everyBoyView.debugFps = 0f
            }
        }, "everyboy-emu-thread").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun stopEmuLoop() {
        emuRunning = false
        emuThread?.interrupt()
        try {
            emuThread?.join(500)
        } catch (_: InterruptedException) {
        }
        emuThread = null
    }

    private fun switchConsole(target: ConsoleType) {
        if (target == activeConsole) return
        stopEmuLoop()
        saveBatteryRamIfNeeded()
        activeConsole = target
        currentRomKey = null
        prefs.edit().putInt("last_console", target.id).apply()

        val biosReady = EveryBoyNative.setActiveConsole(target.id)
        if (target.isSgb) {
            EveryBoyNative.setSgbBuiltinPalette(sgbPaletteIdx)
        }
        everyBoyView.consoleType = target
        everyBoyView.setCompatMode(false)
        everyBoyView.gbaVideoBadge = false
        everyBoyView.sgbHasCustomBorder = false
        everyBoyView.romLoaded = false
        everyBoyView.romTitle = ""
        everyBoyView.biosAvailable = biosReady && BiosManager.hasConsoleBios(this, target)

        // Immediately boot the authentic non-ROM BIOS startup screen!
        if (everyBoyView.biosAvailable) {
            startEmuLoop()
        }
    }

    private fun loadLastRom() {
        val uriStr = prefs.getString("last_rom_uri", null) ?: return
        val savedConsoleId = prefs.getInt("last_rom_console", activeConsole.id)
        val savedConsole = ConsoleType.fromId(savedConsoleId)
        if (savedConsole != activeConsole) {
            switchConsole(savedConsole)
        }
        val uri = try {
            Uri.parse(uriStr)
        } catch (_: Exception) {
            clearLastRomPref()
            Toast.makeText(this, "Last ROM link is invalid.", Toast.LENGTH_SHORT).show()
            return
        }
        loadRomFromUri(uri, persist = false)
    }

    private fun clearLastRomPref() {
        prefs.edit()
            .remove("last_rom_uri")
            .remove("last_rom_name")
            .remove("last_rom_console")
            .apply()
    }

    private fun loadRomFromUri(uri: Uri, persist: Boolean = true) {
        val tempFile = File(cacheDir, "active_rom.tmp")
        try {
            if (persist) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                    // Some document providers do not grant persistable permissions.
                }
            }
            val fileName = queryDisplayName(uri)
                ?: prefs.getString("last_rom_name", null)
                ?: "game.rom"
            val ext = fileName.substringAfterLast('.', "").lowercase()
            // Stream ROM directly to a private temp file so large 64 MiB GBA Video ROMs
            // never duplicate inside the JVM heap.
            val stream = contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("Could not read ROM file.")
            stream.use { ins ->
                tempFile.outputStream().buffered(64 * 1024).use { outs ->
                    ins.copyTo(outs, bufferSize = 64 * 1024)
                }
            }
            if (tempFile.length() < 0xC0L) {
                throw IllegalArgumentException("ROM file is too small or empty.")
            }

            // Read only header bytes to detect dual-mode GB/GBC vs GBA cartridges
            val headerBytes = ByteArray(0x150.coerceAtMost(tempFile.length().toInt()))
            tempFile.inputStream().use { it.read(headerBytes) }
            val cgbFlag = if (headerBytes.size > 0x0143) headerBytes[0x0143].toInt() and 0xFF else 0
            val isCgbOnly = cgbFlag == 0xC0

            val targetConsole = when (ext) {
                "gba" -> ConsoleType.GBA
                "gb", "gbc" -> {
                    when (activeConsole) {
                        ConsoleType.DMG, ConsoleType.MGB, ConsoleType.SGB, ConsoleType.SGB2 -> {
                            if (isCgbOnly) {
                                Toast.makeText(
                                    this,
                                    "GBC-only ROM — switching to Game Boy Color",
                                    Toast.LENGTH_SHORT
                                ).show()
                                ConsoleType.GBC
                            } else {
                                activeConsole
                            }
                        }
                        ConsoleType.GBC -> ConsoleType.GBC
                        // Hardware authentic behavior: GBA SP stays on GBA SP and switches
                        // into embedded GB/GBC compatibility mode automatically!
                        ConsoleType.GBA -> ConsoleType.GBA
                    }
                }
                else -> activeConsole
            }

            if (targetConsole != activeConsole) {
                switchConsole(targetConsole)
            }
            if (targetConsole == ConsoleType.GBA && (ext == "gb" || ext == "gbc")) {
                if (!BiosManager.hasConsoleBios(this, ConsoleType.GBC) &&
                    !BiosManager.hasConsoleBios(this, ConsoleType.DMG) &&
                    !BiosManager.hasConsoleBios(this, ConsoleType.MGB)
                ) {
                    Toast.makeText(
                        this,
                        "Import cgb_boot.bin, dmg_rom.bin, or mgb_boot.bin for GBA SP GB/GBC compatibility.",
                        Toast.LENGTH_LONG
                    ).show()
                    startActivity(Intent(this, BiosImportActivity::class.java))
                    return
                }
            } else if (!BiosManager.hasConsoleBios(this, targetConsole)) {
                Toast.makeText(
                    this,
                    "Import ${targetConsole.biosFileName} first in BIOS Manager.",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(Intent(this, BiosImportActivity::class.java))
                return
            }

            val loadedOk = bootRomFile(targetConsole, tempFile, fileName)
            if (loadedOk) {
                prefs.edit()
                    .putString("last_rom_uri", uri.toString())
                    .putString("last_rom_name", fileName)
                    .putInt("last_rom_console", targetConsole.id)
                    .apply()
            }
        } catch (e: Exception) {
            if (!persist) {
                clearLastRomPref()
                Toast.makeText(
                    this,
                    "Last ROM could not be reopened — please select it again.",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(this, e.message ?: "Failed to load ROM", Toast.LENGTH_LONG).show()
            }
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    private fun bootRomFile(console: ConsoleType, romFile: File, fallbackName: String): Boolean {
        stopEmuLoop()
        saveBatteryRamIfNeeded()

        val result = EveryBoyNative.loadRomFromPath(console.id, romFile.absolutePath)
        if (result.startsWith("ERR:")) {
            Toast.makeText(this, result.removePrefix("ERR:"), Toast.LENGTH_LONG).show()
            everyBoyView.setCompatMode(false)
            everyBoyView.gbaVideoBadge = false
            if (everyBoyView.biosAvailable) {
                EveryBoyNative.setActiveConsole(console.id)
                startEmuLoop()
            }
            return false
        }

        val compat = EveryBoyNative.isGbaCompatMode()
        val isVideo = EveryBoyNative.isGbaVideoActive()
        if (console.isSgb) {
            EveryBoyNative.setSgbBuiltinPalette(sgbPaletteIdx)
        }
        everyBoyView.setCompatMode(compat)
        everyBoyView.gbaVideoBadge = isVideo
        everyBoyView.biosAvailable = if (compat) true else BiosManager.hasConsoleBios(this, console)

        val savePrefix = if (compat) "gb" else console.shortName.lowercase()
        currentRomKey = if (EveryBoyNative.hasBattery()) {
            "${savePrefix}_${sha256ShortFile(romFile)}"
        } else {
            null
        }
        loadBatteryRamIfExists()

        everyBoyView.romTitle = result.ifBlank { fallbackName }
        everyBoyView.sgbHasCustomBorder = false
        everyBoyView.romLoaded = true

        startEmuLoop()
        return true
    }

    private fun ejectToBiosStartup() {
        stopEmuLoop()
        saveBatteryRamIfNeeded()
        currentRomKey = null
        everyBoyView.romLoaded = false
        everyBoyView.romTitle = ""
        everyBoyView.gbaVideoBadge = false
        everyBoyView.sgbHasCustomBorder = false
        everyBoyView.setCompatMode(false)
        val biosReady = EveryBoyNative.setActiveConsole(activeConsole.id)
        everyBoyView.biosAvailable = biosReady && BiosManager.hasConsoleBios(this, activeConsole)
        if (everyBoyView.biosAvailable) {
            startEmuLoop()
        }
    }

    private fun saveFileForCurrentRom(): File? {
        val key = currentRomKey ?: return null
        val dir = File(filesDir, "saves").apply { mkdirs() }
        return File(dir, "$key.sav")
    }

    private fun saveBatteryRamIfNeeded() {
        if (!EveryBoyNative.hasBattery() || !EveryBoyNative.isRamDirty()) return
        val file = saveFileForCurrentRom() ?: return
        val data = EveryBoyNative.saveRam()
        if (data.isNotEmpty()) {
            try {
                file.writeBytes(data)
            } catch (_: Exception) {
            }
        }
    }

    private fun loadBatteryRamIfExists() {
        if (!EveryBoyNative.hasBattery()) return
        val file = saveFileForCurrentRom() ?: return
        if (file.exists()) {
            try {
                EveryBoyNative.loadRam(file.readBytes())
            } catch (_: Exception) {
            }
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

    private fun sha256ShortFile(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(64 * 1024).use { ins ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    override fun onButtonsChanged(mask: Int) {
        // Real GBA SP hardware feature: L / R toggles Original (10:9) vs Wide (3:2) aspect in GB/GBC compat mode!
        if (activeConsole == ConsoleType.GBA && everyBoyView.compatMode160x144) {
            val lrMask = mask and ((1 shl 8) or (1 shl 9))
            val rising = lrMask and prevLrMask.inv()
            prevLrMask = lrMask
            if (rising != 0) {
                everyBoyView.compatStretchWide = !everyBoyView.compatStretchWide
            }
        } else {
            prevLrMask = 0
        }
        EveryBoyNative.setButtonsMask(mask)
    }

    override fun onConsoleSelected(console: ConsoleType) {
        switchConsole(console)
    }

    override fun onScreenTapped() {
        if (!BiosManager.hasConsoleBios(this, activeConsole)) {
            startActivity(Intent(this, BiosImportActivity::class.java))
        } else {
            pickRomLauncher.launch(arrayOf("*/*"))
        }
    }

    override fun onMenuTapped() {
        val actions = mutableListOf<ModernMenuSheet.MenuAction>()

        actions += ModernMenuSheet.MenuAction(
            icon = "🎮",
            title = if (everyBoyView.romLoaded) "Change Cartridge" else "Insert Cartridge",
            subtitle = when (activeConsole) {
                ConsoleType.DMG -> "Load .gb or dual-mode .gbc ROM on Game Boy"
                ConsoleType.MGB -> "Load .gb or dual-mode .gbc ROM on Game Boy Pocket"
                ConsoleType.SGB -> "Load .gb / SGB-enhanced ROM on Super Game Boy"
                ConsoleType.SGB2 -> "Load .gb / SGB-enhanced ROM on Super Game Boy 2"
                ConsoleType.GBC -> "Load .gbc or .gb ROM on Game Boy Color"
                ConsoleType.GBA -> "Load .gba, .gbc, or .gb (auto GB/GBC hardware mode)"
            }
        ) {
            pickRomLauncher.launch(arrayOf("*/*"))
        }

        val lastRomUri = prefs.getString("last_rom_uri", null)
        if (lastRomUri != null) {
            val lastRomName = prefs.getString("last_rom_name", "Previous ROM") ?: "Previous ROM"
            val lastConsole = ConsoleType.fromId(prefs.getInt("last_rom_console", activeConsole.id))
            actions += ModernMenuSheet.MenuAction(
                icon = "⏮",
                title = "Load Last ROM",
                subtitle = "$lastRomName • ${lastConsole.shortName}",
                badge = lastConsole.shortName,
                badgeAccent = when (lastConsole) {
                    ConsoleType.DMG -> Color.parseColor("#6E870B")
                    ConsoleType.MGB -> Color.parseColor("#757B80")
                    ConsoleType.GBC -> Color.parseColor("#7C4DB3")
                    ConsoleType.SGB -> Color.parseColor("#6B5AA8")
                    ConsoleType.SGB2 -> Color.parseColor("#3B78C4")
                    ConsoleType.GBA -> Color.parseColor("#C22938")
                }
            ) {
                loadLastRom()
            }
        }

        if (activeConsole.isSgb) {
            val sgbAccent = if (activeConsole == ConsoleType.SGB2) Color.parseColor("#3B78C4") else Color.parseColor("#6B5AA8")
            actions += ModernMenuSheet.MenuAction(
                icon = "🎨",
                title = "SGB Color Palette",
                subtitle = "${sgbPaletteNames[sgbPaletteIdx]} (tap to cycle)",
                badge = "PAL",
                badgeAccent = sgbAccent
            ) {
                sgbPaletteIdx = (sgbPaletteIdx + 1) % sgbPaletteNames.size
                EveryBoyNative.setSgbBuiltinPalette(sgbPaletteIdx)
                prefs.edit().putInt("sgb_palette_idx", sgbPaletteIdx).apply()
            }
            actions += ModernMenuSheet.MenuAction(
                icon = "▣",
                title = "SGB Border Mode",
                subtitle = if (sgbCropBorder) "Cropped 160×144 (GB_BORDER_NEVER)" else "Full 256×224 frame (GB_BORDER_SGB)",
                toggleState = !sgbCropBorder
            ) {
                sgbCropBorder = !sgbCropBorder
                everyBoyView.sgbCropBorder = sgbCropBorder
                prefs.edit().putBoolean("sgb_crop_border", sgbCropBorder).apply()
            }
        }

        if (activeConsole == ConsoleType.GBA) {
            if (everyBoyView.compatMode160x144) {
                actions += ModernMenuSheet.MenuAction(
                    icon = "↔",
                    title = "Screen Aspect (L/R)",
                    subtitle = if (everyBoyView.compatStretchWide) "Wide 3:2 (stretched)" else "Original 10:9 (authentic pillarbox)",
                    toggleState = everyBoyView.compatStretchWide
                ) {
                    everyBoyView.compatStretchWide = !everyBoyView.compatStretchWide
                }
            }
            if (everyBoyView.romLoaded && EveryBoyNative.isGbaVideoActive()) {
                val matrix = EveryBoyNative.isMatrixMapperActive()
                actions += ModernMenuSheet.MenuAction(
                    icon = "🎞",
                    title = "GBA Video Mode",
                    subtitle = if (matrix) {
                        "64 MiB Matrix Memory mapper active (streaming video & audio)"
                    } else {
                        "32 MiB GBA Video cartridge active"
                    },
                    badge = "EXPERIMENTAL",
                    badgeAccent = Color.parseColor("#E08E1B"),
                    highlightColor = Color.parseColor("#F2A93B")
                ) {
                    Toast.makeText(
                        this,
                        if (matrix) "Matrix 64 MiB bank switching active." else "Standard GBA Video playback active.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        actions += ModernMenuSheet.MenuAction(
            icon = "↻",
            title = if (everyBoyView.romLoaded) "Reset Console" else "Replay Startup BIOS",
            subtitle = "Cold boot through ${activeConsole.biosFileName}"
        ) {
            if (everyBoyView.biosAvailable) {
                stopEmuLoop()
                saveBatteryRamIfNeeded()
                EveryBoyNative.reset()
                if (activeConsole.isSgb) {
                    EveryBoyNative.setSgbBuiltinPalette(sgbPaletteIdx)
                }
                if (everyBoyView.romLoaded) {
                    loadBatteryRamIfExists()
                }
                startEmuLoop()
            } else {
                startActivity(Intent(this, BiosImportActivity::class.java))
            }
        }

        if (everyBoyView.romLoaded) {
            actions += ModernMenuSheet.MenuAction(
                icon = "⏏",
                title = "Eject Cartridge",
                subtitle = "Return to non-ROM ${activeConsole.biosFileName} startup screen"
            ) {
                ejectToBiosStartup()
            }
        }

        actions += ModernMenuSheet.MenuAction(
            icon = if (audioPlayer.muted) "🔇" else "🔊",
            title = "Audio Output",
            subtitle = if (audioPlayer.muted) "Muted (48 kHz stereo)" else "Playing (48 kHz stereo)",
            toggleState = !audioPlayer.muted
        ) {
            audioPlayer.muted = !audioPlayer.muted
            prefs.edit().putBoolean("muted", audioPlayer.muted).apply()
        }

        actions += ModernMenuSheet.MenuAction(
            icon = "⚡",
            title = "Fast Forward (2×)",
            subtitle = "Double emulation frame rate",
            toggleState = fastForward
        ) {
            fastForward = !fastForward
        }

        actions += ModernMenuSheet.MenuAction(
            icon = "🎨",
            title = "Authentic LCD Colors",
            subtitle = if (colorCorrection) "Classic handheld palette curve" else "Vivid raw RGB output",
            toggleState = colorCorrection
        ) {
            colorCorrection = !colorCorrection
            EveryBoyNative.setColorCorrection(colorCorrection)
            prefs.edit().putBoolean("color_correction", colorCorrection).apply()
        }

        actions += ModernMenuSheet.MenuAction(
            icon = "▦",
            title = "Pixel LCD Grid",
            subtitle = "Subtle retro dot-matrix scanlines",
            toggleState = everyBoyView.showLcdGrid
        ) {
            everyBoyView.showLcdGrid = !everyBoyView.showLcdGrid
            prefs.edit().putBoolean("lcd_grid", everyBoyView.showLcdGrid).apply()
        }

        actions += ModernMenuSheet.MenuAction(
            icon = "⚙",
            title = "BIOS Manager",
            subtitle = "Import, verify, or replace console BIOS files"
        ) {
            stopEmuLoop()
            saveBatteryRamIfNeeded()
            startActivity(Intent(this, BiosImportActivity::class.java))
        }

        val romCountTitle = if (everyBoyView.compatMode160x144 && everyBoyView.romLoaded) {
            "${everyBoyView.romTitle} (GB/GBC Mode)"
        } else {
            everyBoyView.romTitle
        }

        ModernMenuSheet(
            context = this,
            console = activeConsole,
            romLoaded = everyBoyView.romLoaded,
            romTitle = romCountTitle,
            biosReady = everyBoyView.biosAvailable,
            actions = actions
        ).show()
    }
}
