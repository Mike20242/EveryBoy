package com.everyboy.app

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * Manages manually imported, app-private console BIOS files.
 * No proprietary BIOS or ROM data is ever bundled inside the APK.
 */
object BiosManager {
    enum class Slot(
        val fileName: String,
        val displayTitle: String,
        val sizeSpec: String,
        val description: String,
        val requiredSize: Int,
        val optional: Boolean = false
    ) {
        DMG(
            fileName = "dmg_rom.bin",
            displayTitle = "Game Boy (DMG)",
            sizeSpec = "256 bytes",
            description = "Original Game Boy boot ROM (scrolling Nintendo logo & chime).",
            requiredSize = 256
        ),
        GBC(
            fileName = "cgb_boot.bin",
            displayTitle = "Game Boy Color (GBC)",
            sizeSpec = "2,304 bytes (2.25 KB)",
            description = "Game Boy Color boot ROM (color logo, palettes, DMG-compat mode).",
            requiredSize = 2304
        ),
        GBA(
            fileName = "gba_bios.bin",
            displayTitle = "Game Boy Advance (GBA)",
            sizeSpec = "16,384 bytes (16 KB)",
            description = "GBA system BIOS (ARM exception vectors, SWI math/decompression & experimental GBA Video).",
            requiredSize = 16384
        )
    }

    fun fileFor(context: Context, slot: Slot): File = File(context.filesDir, slot.fileName)

    fun isInstalled(context: Context, slot: Slot): Boolean {
        val f = fileFor(context, slot)
        return f.exists() && f.isFile && f.length().toInt() == slot.requiredSize
    }

    fun hasConsoleBios(context: Context, console: ConsoleType): Boolean = when (console) {
        ConsoleType.DMG -> isInstalled(context, Slot.DMG)
        ConsoleType.GBC -> isInstalled(context, Slot.GBC)
        ConsoleType.GBA -> isInstalled(context, Slot.GBA)
    }

    fun hasAnyCoreBios(context: Context): Boolean {
        return isInstalled(context, Slot.DMG) ||
            isInstalled(context, Slot.GBC) ||
            isInstalled(context, Slot.GBA)
    }

    fun readBytes(context: Context, slot: Slot): ByteArray? {
        val f = fileFor(context, slot)
        if (!f.exists() || !f.isFile) return null
        return try {
            f.readBytes()
        } catch (_: Exception) {
            null
        }
    }

    fun fingerprint(context: Context, slot: Slot): String? {
        val f = fileFor(context, slot)
        if (!f.exists()) return null
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { ins ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().take(6).joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Validates and atomically writes the selected BIOS file to app-private storage.
     * Returns a short status description containing SHA-256 fingerprint.
     */
    fun importSlot(context: Context, slot: Slot, bytes: ByteArray): String {
        when (slot) {
            Slot.DMG -> {
                if (bytes.size != 256) {
                    throw IllegalArgumentException(
                        "Invalid dmg_rom.bin size (${bytes.size} bytes). Expected exactly 256 bytes."
                    )
                }
                if (!EveryBoyNative.validateDmgBios(bytes)) {
                    throw IllegalArgumentException("dmg_rom.bin appears empty or corrupted.")
                }
            }
            Slot.GBC -> {
                if (bytes.size != 2304) {
                    throw IllegalArgumentException(
                        "Invalid cgb_boot.bin size (${bytes.size} bytes). Expected exactly 2,304 bytes."
                    )
                }
                if (!EveryBoyNative.validateCgbBios(bytes)) {
                    throw IllegalArgumentException("cgb_boot.bin appears empty or corrupted.")
                }
            }
            Slot.GBA -> {
                if (bytes.size != 16384) {
                    throw IllegalArgumentException(
                        "Invalid gba_bios.bin size (${bytes.size} bytes). Expected exactly 16,384 bytes."
                    )
                }
                if (!EveryBoyNative.validateGbaBios(bytes)) {
                    throw IllegalArgumentException(
                        "gba_bios.bin failed ARM exception vector validation."
                    )
                }
            }
        }

        val target = fileFor(context, slot)
        val tmp = File(context.filesDir, "${slot.fileName}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }

        val fp = sha256Short(bytes)
        return "$fp…"
    }

    fun clearSlot(context: Context, slot: Slot) {
        val f = fileFor(context, slot)
        if (f.exists()) f.delete()
    }

    /**
     * Loads all installed BIOS images into the native Rust backend.
     */
    fun syncAllToNative(context: Context) {
        readBytes(context, Slot.DMG)?.let { EveryBoyNative.initDmgBios(it) }
        readBytes(context, Slot.GBC)?.let { EveryBoyNative.initCgbBios(it) }
        readBytes(context, Slot.GBA)?.let { EveryBoyNative.initGbaBios(it) }
    }

    fun bestInitialConsole(context: Context, preferred: ConsoleType): ConsoleType {
        if (hasConsoleBios(context, preferred)) return preferred
        return when {
            hasConsoleBios(context, ConsoleType.GBC) -> ConsoleType.GBC
            hasConsoleBios(context, ConsoleType.GBA) -> ConsoleType.GBA
            hasConsoleBios(context, ConsoleType.DMG) -> ConsoleType.DMG
            else -> preferred
        }
    }

    fun sha256Short(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }
}
