package com.everyboy.app

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.security.MessageDigest

class MainActivity : AppCompatActivity(), EveryBoyView.Callbacks {

    companion object {
        const val EXTRA_CONSOLE_ID = "extra_console_id"
    }

    private lateinit var everyBoyView: EveryBoyView
    private val audioPlayer = AudioPlayer()
    private var multicastLock: WifiManager.MulticastLock? = null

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
            loadRomFromUri(uri)
        }
    }

    private val importBatteryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importBatteryFromUri(uri)
        }
    }

    private val pickECardLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            stageECardFromUri(uri)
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

        val requestedId = intent.getIntExtra(EXTRA_CONSOLE_ID, prefs.getInt("last_console", ConsoleType.GBC.id))
        activeConsole = BiosManager.bestInitialConsole(this, ConsoleType.fromId(requestedId))
        applyOrientationForConsole(activeConsole)
        prefs.edit().putInt("last_console", activeConsole.id).apply()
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
            eReaderBadge = false
        }
        audioPlayer.muted = prefs.getBoolean("muted", false)

        setContentView(everyBoyView)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                onBackTapped()
            }
        })

        ViewCompat.setOnApplyWindowInsetsListener(everyBoyView) { v, insets ->
            // Use display cutout insets only so the hidden navigation bar leaves zero blank gap.
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            (v as EveryBoyView).topInset = cutout.top
            v.bottomInset = cutout.bottom
            v.leftInset = cutout.left
            v.rightInset = cutout.right
            insets
        }
    }

    private fun applyOrientationForConsole(console: ConsoleType) {
        requestedOrientation = if (console.isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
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
        everyBoyView.eReaderBadge = everyBoyView.romLoaded && EveryBoyNative.isEReaderActive()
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
        EveryBoyNative.wirelessDisconnect()
        releaseMulticastLock()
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
        applyOrientationForConsole(target)
        currentRomKey = null
        prefs.edit().putInt("last_console", target.id).apply()

        val biosReady = EveryBoyNative.setActiveConsole(target.id)
        if (target.isSgb) {
            EveryBoyNative.setSgbBuiltinPalette(sgbPaletteIdx)
        }
        everyBoyView.consoleType = target
        everyBoyView.setCompatMode(false)
        everyBoyView.gbaVideoBadge = false
        everyBoyView.eReaderBadge = false
        everyBoyView.sgbHasCustomBorder = false
        everyBoyView.romLoaded = false
        everyBoyView.romTitle = ""
        everyBoyView.biosAvailable = biosReady && BiosManager.hasConsoleBios(this, target)

        // Immediately boot the authentic non-ROM BIOS startup screen!
        if (everyBoyView.biosAvailable) {
            startEmuLoop()
        }
    }

    private fun loadRomFromUri(uri: Uri) {
        val tempFile = File(cacheDir, "active_rom.tmp")
        try {
            val fileName = queryDisplayName(uri) ?: "game.rom"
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
                "gba" -> if (activeConsole.isGbaFamily) activeConsole else ConsoleType.GBA
                "gb", "gbc" -> {
                    when (activeConsole) {
                        ConsoleType.DMG, ConsoleType.MGB, ConsoleType.GBL, ConsoleType.SGB, ConsoleType.SGB2 -> {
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
                        // Hardware authentic behavior: GBA & GBA SP switch into embedded GB/GBC mode;
                        // Game Boy Micro hardware lacks GB/GBC backward compatibility.
                        ConsoleType.GBA, ConsoleType.GBA_OG -> activeConsole
                        ConsoleType.GBA_MICRO -> {
                            Toast.makeText(
                                this,
                                "Game Boy Micro does not support Game Boy or Game Boy Color games.",
                                Toast.LENGTH_LONG
                            ).show()
                            return
                        }
                    }
                }
                else -> activeConsole
            }

            if (targetConsole != activeConsole) {
                switchConsole(targetConsole)
            }
            if (targetConsole.supportsGbGbcCompat && (ext == "gb" || ext == "gbc")) {
                if (!BiosManager.hasConsoleBios(this, ConsoleType.GBC) &&
                    !BiosManager.hasConsoleBios(this, ConsoleType.DMG) &&
                    !BiosManager.hasConsoleBios(this, ConsoleType.MGB)
                ) {
                    Toast.makeText(
                        this,
                        "Import gbc_bios.bin, dmg_rom.bin, or mgb_boot.bin for ${targetConsole.fullName} GB/GBC compatibility.",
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

            bootRomFile(targetConsole, tempFile, fileName)
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "Failed to load ROM", Toast.LENGTH_LONG).show()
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
            everyBoyView.eReaderBadge = false
            if (everyBoyView.biosAvailable) {
                EveryBoyNative.setActiveConsole(console.id)
                startEmuLoop()
            }
            return false
        }

        val compat = EveryBoyNative.isGbaCompatMode()
        val isVideo = EveryBoyNative.isGbaVideoActive()
        val isEReader = EveryBoyNative.isEReaderActive()
        if (console.isSgb) {
            EveryBoyNative.setSgbBuiltinPalette(sgbPaletteIdx)
        }
        everyBoyView.setCompatMode(compat)
        everyBoyView.gbaVideoBadge = isVideo
        everyBoyView.eReaderBadge = isEReader
        everyBoyView.biosAvailable = if (compat) true else BiosManager.hasConsoleBios(this, console)

        // Cross-compatibility save key: all GB/GBC/GBP/SGB/SGB2/GBA-compat consoles share
        // `gb_<sha256>.sav`; native GBA cartridges use `gba_<sha256>.sav`.
        val isGbFamily = !console.isGbaFamily || compat
        val savePrefix = if (isGbFamily) "gb" else "gba"
        val romHash = sha256ShortFile(romFile)
        currentRomKey = if (EveryBoyNative.hasBattery()) {
            "${savePrefix}_${romHash}"
        } else {
            null
        }
        loadBatteryRamIfExists(romHash, isGbFamily)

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
        everyBoyView.eReaderBadge = false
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

    private fun loadBatteryRamIfExists(romHash: String? = null, isGbFamily: Boolean = false) {
        if (!EveryBoyNative.hasBattery()) return
        val file = saveFileForCurrentRom() ?: return
        var sourceFile: File? = if (file.exists()) file else null
        // Migrate/share legacy per-console GB save files transparently on cross-console load.
        if (sourceFile == null && isGbFamily && romHash != null) {
            val dir = File(filesDir, "saves")
            val legacyPrefixes = listOf("dmg", "gbp", "mgb", "gbc", "sgb", "sgb2")
            sourceFile = legacyPrefixes
                .map { File(dir, "${it}_${romHash}.sav") }
                .filter { it.exists() }
                .maxByOrNull { it.lastModified() }
        }
        if (sourceFile != null) {
            try {
                EveryBoyNative.loadRam(sourceFile.readBytes())
                if (sourceFile != file) {
                    file.writeBytes(sourceFile.readBytes())
                }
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
        // Real GBA/GBA SP hardware feature: L / R toggles Original (10:9) vs Wide (3:2) aspect in GB/GBC compat mode!
        if (activeConsole.supportsGbGbcCompat && everyBoyView.compatMode160x144) {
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

    private fun importBatteryFromUri(uri: Uri) {
        if (!everyBoyView.romLoaded || !EveryBoyNative.hasBattery() || currentRomKey == null) {
            Toast.makeText(this, "Load a cartridge with battery save support first.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw IllegalArgumentException("Could not read save file.")
            if (bytes.isEmpty() || bytes.size > 1024 * 1024) {
                throw IllegalArgumentException("Invalid battery save size (${bytes.size} bytes).")
            }
            stopEmuLoop()
            val target = saveFileForCurrentRom()
                ?: throw IllegalStateException("No active save target.")
            target.writeBytes(bytes)
            EveryBoyNative.reset()
            if (activeConsole.isSgb) {
                EveryBoyNative.setSgbBuiltinPalette(sgbPaletteIdx)
            }
            EveryBoyNative.loadRam(bytes)
            startEmuLoop()
            Toast.makeText(this, "Battery save imported (${bytes.size} bytes).", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "Failed to import battery save.", Toast.LENGTH_LONG).show()
            if (everyBoyView.biosAvailable) startEmuLoop()
        }
    }

    private fun stageECardFromUri(uri: Uri) {
        if (!activeConsole.isGbaFamily || !everyBoyView.romLoaded || !EveryBoyNative.isEReaderActive()) {
            Toast.makeText(this, "Launch Card e-Reader on a GBA console first.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val fileName = queryDisplayName(uri) ?: "card.raw"
            val bytes = contentResolver.openInputStream(uri)?.use { ins ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > 1024 * 1024) {
                        throw IllegalArgumentException("e-Card file is too large (max 1 MiB).")
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: throw IllegalArgumentException("Could not read e-Card file.")

            if (bytes.isEmpty()) {
                throw IllegalArgumentException("e-Card file is empty.")
            }
            val ok = EveryBoyNative.loadEReaderCard(bytes)
            Toast.makeText(
                this,
                if (ok) "Staged e-Card: $fileName (${bytes.size} bytes)" else "Failed to stage e-Card.",
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "Failed to load e-Card.", Toast.LENGTH_LONG).show()
        }
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        try {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager ?: return
            multicastLock = wm.createMulticastLock("everyboy_rfu").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseMulticastLock() {
        try {
            multicastLock?.release()
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun showWirelessDialog() {
        val status = EveryBoyNative.wirelessStatus()
        val items = mutableListOf(
            "Host Wireless Room (Wi-Fi / Hotspot)",
            "Scan Nearby Rooms",
            "Join by IP Address"
        )
        if (status != "OFF") {
            items += "Disconnect Wireless"
        }
        AlertDialog.Builder(this)
            .setTitle("Pokémon Wireless Link ($status)")
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    "Host Wireless Room (Wi-Fi / Hotspot)" -> {
                        acquireMulticastLock()
                        val res = EveryBoyNative.wirelessHost()
                        Toast.makeText(
                            this,
                            if (res == "OK") "Hosting on UDP 55110 — enter Union Room / Direct Corner!" else res.removePrefix("ERR:"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    "Scan Nearby Rooms" -> {
                        acquireMulticastLock()
                        val res = EveryBoyNative.wirelessScan()
                        if (res != "OK") {
                            Toast.makeText(this, res.removePrefix("ERR:"), Toast.LENGTH_LONG).show()
                        } else {
                            everyBoyView.postDelayed({
                                val csv = EveryBoyNative.wirelessPeersCsv()
                                val peers = csv.split(',').filter { it.isNotBlank() }
                                if (peers.isEmpty()) {
                                    Toast.makeText(this, "No hosts found yet. Make sure both phones share Wi-Fi/hotspot or use Join by IP.", Toast.LENGTH_LONG).show()
                                } else {
                                    AlertDialog.Builder(this)
                                        .setTitle("Nearby Wireless Rooms")
                                        .setItems(peers.toTypedArray()) { _, idx ->
                                            val cRes = EveryBoyNative.wirelessConnect(peers[idx])
                                            Toast.makeText(this, if (cRes == "OK") "Connecting to ${peers[idx]}…" else cRes.removePrefix("ERR:"), Toast.LENGTH_SHORT).show()
                                        }
                                        .setNegativeButton("Cancel", null)
                                        .show()
                                }
                            }, 1600L)
                        }
                    }
                    "Join by IP Address" -> {
                        val input = EditText(this).apply {
                            hint = "192.168.1.42"
                            inputType = InputType.TYPE_CLASS_TEXT
                        }
                        AlertDialog.Builder(this)
                            .setTitle("Enter Host IP Address")
                            .setView(input)
                            .setPositiveButton("Connect") { _, _ ->
                                val ip = input.text.toString().trim()
                                if (ip.isNotEmpty()) {
                                    acquireMulticastLock()
                                    val cRes = EveryBoyNative.wirelessConnect(ip)
                                    Toast.makeText(this, if (cRes == "OK") "Connecting to $ip…" else cRes.removePrefix("ERR:"), Toast.LENGTH_SHORT).show()
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    "Disconnect Wireless" -> {
                        EveryBoyNative.wirelessDisconnect()
                        releaseMulticastLock()
                        Toast.makeText(this, "Wireless disconnected.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onBackTapped() {
        stopEmuLoop()
        saveBatteryRamIfNeeded()
        EveryBoyNative.wirelessDisconnect()
        releaseMulticastLock()
        startActivity(Intent(this, LibraryActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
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
                ConsoleType.GBL -> "Load .gb or dual-mode .gbc ROM on Game Boy Light"
                ConsoleType.SGB -> "Load .gb / SGB-enhanced ROM on Super Game Boy"
                ConsoleType.SGB2 -> "Load .gb / SGB-enhanced ROM on Super Game Boy 2"
                ConsoleType.GBC -> "Load .gbc or .gb ROM on Game Boy Color"
                ConsoleType.GBA, ConsoleType.GBA_OG -> "Load .gba, .gbc, or .gb (auto GB/GBC hardware mode)"
                ConsoleType.GBA_MICRO -> "Load .gba ROM only (no GB/GBC hardware support)"
            }
        ) {
            pickRomLauncher.launch(arrayOf("*/*"))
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

        if (activeConsole.isGbaFamily) {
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
            if (everyBoyView.romLoaded && EveryBoyNative.isPokemonGbaRom() && !everyBoyView.compatMode160x144) {
                val wStatus = EveryBoyNative.wirelessStatus()
                actions += ModernMenuSheet.MenuAction(
                    icon = "📡",
                    title = "Pokémon Wireless Link",
                    subtitle = when {
                        wStatus.startsWith("HOST_LINKED") || wStatus.startsWith("CLIENT_LINKED") -> wStatus
                        wStatus == "HOST_WAITING" -> "Hosting room on Wi-Fi / Hotspot (UDP 55110)"
                        else -> "Battle & trade with another EveryBoy device on Wi-Fi/hotspot"
                    },
                    badge = if (wStatus == "OFF") "AGB-015" else "LINKED",
                    badgeAccent = if (wStatus == "OFF") Color.parseColor("#2475CF") else Color.parseColor("#3DDC84")
                ) {
                    showWirelessDialog()
                }
            }
            if (BiosManager.isInstalled(this, BiosManager.Slot.EREADER)) {
                actions += ModernMenuSheet.MenuAction(
                    icon = "🃏",
                    title = "Launch Card e-Reader",
                    subtitle = "Boot optional eReader.bin on ${activeConsole.fullName}",
                    badge = "GBA ONLY",
                    badgeAccent = Color.parseColor("#E05A47")
                ) {
                    if (!BiosManager.hasConsoleBios(this, activeConsole)) {
                        Toast.makeText(this, "Import gba_bios.bin first.", Toast.LENGTH_SHORT).show()
                        startActivity(Intent(this, BiosImportActivity::class.java))
                    } else {
                        bootRomFile(
                            activeConsole,
                            BiosManager.fileFor(this, BiosManager.Slot.EREADER),
                            "Nintendo e-Reader"
                        )
                    }
                }
            }
            if (everyBoyView.romLoaded && EveryBoyNative.isEReaderActive()) {
                actions += ModernMenuSheet.MenuAction(
                    icon = "▭",
                    title = "Stage e-Card (.raw / .bin)",
                    subtitle = if (EveryBoyNative.hasEReaderCard()) {
                        "Replace currently staged e-Reader dotcode strip"
                    } else {
                        "Load an e-Card strip (up to 1 MiB) for Card e-Reader"
                    },
                    badge = if (EveryBoyNative.hasEReaderCard()) "STAGED" else "OPTIONAL",
                    badgeAccent = if (EveryBoyNative.hasEReaderCard()) Color.parseColor("#38D9B8") else Color.parseColor("#E05A47")
                ) {
                    pickECardLauncher.launch(arrayOf("*/*"))
                }
                if (EveryBoyNative.hasEReaderCard()) {
                    actions += ModernMenuSheet.MenuAction(
                        icon = "⏏",
                        title = "Eject Staged e-Card",
                        subtitle = "Clear the currently staged e-Reader card strip"
                    ) {
                        EveryBoyNative.clearEReaderCard()
                        Toast.makeText(this, "Staged e-Card cleared.", Toast.LENGTH_SHORT).show()
                    }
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

        if (everyBoyView.romLoaded && EveryBoyNative.hasBattery()) {
            actions += ModernMenuSheet.MenuAction(
                icon = "💾",
                title = "Import Battery (.sav)",
                subtitle = "Override current ROM save data with a .sav file"
            ) {
                importBatteryLauncher.launch(arrayOf("*/*"))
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
