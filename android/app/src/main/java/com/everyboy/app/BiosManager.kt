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
        val maxSize: Int = requiredSize,
        val optional: Boolean = false
    ) {
        DMG(
            fileName = "dmg_rom.bin",
            displayTitle = "Game Boy (DMG)",
            sizeSpec = "256 bytes",
            description = "Original Game Boy boot ROM (scrolling Nintendo logo & chime).",
            requiredSize = 256
        ),
        MGB(
            fileName = "mgb_boot.bin",
            displayTitle = "Game Boy Pocket (MGB)",
            sizeSpec = "256 bytes",
            description = "Game Boy Pocket boot ROM (A=0xFF, crisp monochrome olive-silver LCD).",
            requiredSize = 256,
            optional = true
        ),
        GBC(
            fileName = "gbc_bios.bin",
            displayTitle = "Game Boy Color (GBC)",
            sizeSpec = "2,304 bytes (2.25 KB)",
            description = "Game Boy Color boot ROM (color logo, palettes, DMG-compat mode).",
            requiredSize = 2304
        ),
        SGB(
            fileName = "sgb_boot.bin",
            displayTitle = "Super Game Boy (SGB)",
            sizeSpec = "256 bytes",
            description = "Super Game Boy boot ROM (A=0x01, JOYP packets, 256×224 border & palettes).",
            requiredSize = 256,
            optional = true
        ),
        SGB2(
            fileName = "sgb2_boot.bin",
            displayTitle = "Super Game Boy 2 (SGB2)",
            sizeSpec = "256 bytes",
            description = "Super Game Boy 2 boot ROM (A=0xFF, JOYP packets, 256×224 border & palettes).",
            requiredSize = 256,
            optional = true
        ),
        GBA(
            fileName = "gba_bios.bin",
            displayTitle = "Game Boy Advance (GBA)",
            sizeSpec = "16,384 bytes (16 KB)",
            description = "Retail GBA system BIOS (ARM exception vectors, SWI routines & GBA Video).",
            requiredSize = 16384
        ),
        GBA_PROTO(
            fileName = "gba_proto_bios.gba",
            displayTitle = "GBA Prototype BIOS (Optional)",
            sizeSpec = "16 KB – 256 KB (.gba)",
            description = "Prototype GBA BIOS ROM image (selectable in GBA menu when imported).",
            requiredSize = 16384,
            maxSize = 256 * 1024,
            optional = true
        )
    }

    /** Transparently migrates legacy `cgb_boot.bin` to `gbc_bios.bin` if already imported on device. */
    fun migrateLegacyGbcBios(context: Context) {
        val oldFile = File(context.filesDir, "cgb_boot.bin")
        val newFile = fileFor(context, Slot.GBC)
        if (oldFile.exists() && !newFile.exists() && oldFile.length() == 2304L) {
            try {
                oldFile.copyTo(newFile, overwrite = false)
                oldFile.delete()
            } catch (_: Exception) {
            }
        }
    }

    fun fileFor(context: Context, slot: Slot): File = File(context.filesDir, slot.fileName)

    fun isInstalled(context: Context, slot: Slot): Boolean {
        if (slot == Slot.GBC) migrateLegacyGbcBios(context)
        val f = fileFor(context, slot)
        return f.exists() && f.isFile && f.length() in slot.requiredSize.toLong()..slot.maxSize.toLong()
    }

    fun hasConsoleBios(context: Context, console: ConsoleType): Boolean = when (console) {
        ConsoleType.DMG -> isInstalled(context, Slot.DMG)
        ConsoleType.MGB -> isInstalled(context, Slot.MGB)
        ConsoleType.GBC -> isInstalled(context, Slot.GBC)
        ConsoleType.SGB -> isInstalled(context, Slot.SGB)
        ConsoleType.SGB2 -> isInstalled(context, Slot.SGB2)
        ConsoleType.GBA,
        ConsoleType.GBA_OG,
        ConsoleType.GBA_MICRO -> isInstalled(context, Slot.GBA) || isInstalled(context, Slot.GBA_PROTO)
    }

    fun hasAnyCoreBios(context: Context): Boolean {
        migrateLegacyGbcBios(context)
        return Slot.entries.any { isInstalled(context, it) }
    }

    fun readBytes(context: Context, slot: Slot): ByteArray? {
        if (slot == Slot.GBC) migrateLegacyGbcBios(context)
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

    fun importSlot(context: Context, slot: Slot, bytes: ByteArray): String {
        when (slot) {
            Slot.DMG -> {
                if (bytes.size != 256 || !EveryBoyNative.validateDmgBios(bytes)) {
                    throw IllegalArgumentException("Invalid dmg_rom.bin (expected 256 bytes).")
                }
            }
            Slot.MGB -> {
                if (bytes.size != 256 || !EveryBoyNative.validateMgbBios(bytes)) {
                    throw IllegalArgumentException("Invalid mgb_boot.bin (expected 256 bytes).")
                }
            }
            Slot.SGB -> {
                if (bytes.size != 256 || !EveryBoyNative.validateSgbBios(bytes)) {
                    throw IllegalArgumentException("Invalid sgb_boot.bin (expected 256 bytes).")
                }
            }
            Slot.SGB2 -> {
                if (bytes.size != 256 || !EveryBoyNative.validateSgb2Bios(bytes)) {
                    throw IllegalArgumentException("Invalid sgb2_boot.bin (expected 256 bytes).")
                }
            }
            Slot.GBC -> {
                if (bytes.size != 2304 || !EveryBoyNative.validateCgbBios(bytes)) {
                    throw IllegalArgumentException("Invalid gbc_bios.bin (expected 2,304 bytes).")
                }
            }
            Slot.GBA -> {
                if (bytes.size != 16384 || !EveryBoyNative.validateGbaBios(bytes)) {
                    throw IllegalArgumentException("Invalid gba_bios.bin (expected 16,384 bytes with valid ARM vectors).")
                }
            }
            Slot.GBA_PROTO -> {
                if (bytes.size !in 16384..(256 * 1024) || !EveryBoyNative.validateGbaProtoBios(bytes)) {
                    throw IllegalArgumentException("Invalid gba_proto_bios.gba (expected 16 KB – 256 KB with valid ARM vectors).")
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
        return "${sha256Short(bytes)}…"
    }

    fun clearSlot(context: Context, slot: Slot) {
        val f = fileFor(context, slot)
        if (f.exists()) f.delete()
    }

    fun syncAllToNative(context: Context) {
        migrateLegacyGbcBios(context)
        val prefs = context.getSharedPreferences("everyboy_prefs", Context.MODE_PRIVATE)
        val useProto = prefs.getBoolean("gba_use_proto_bios", false)
        readBytes(context, Slot.DMG)?.let { EveryBoyNative.initDmgBios(it) }
        readBytes(context, Slot.MGB)?.let { EveryBoyNative.initMgbBios(it) }
        readBytes(context, Slot.SGB)?.let { EveryBoyNative.initSgbBios(it) }
        readBytes(context, Slot.SGB2)?.let { EveryBoyNative.initSgb2Bios(it) }
        readBytes(context, Slot.GBC)?.let { EveryBoyNative.initCgbBios(it) }
        readBytes(context, Slot.GBA)?.let { EveryBoyNative.initGbaBios(it) }
        readBytes(context, Slot.GBA_PROTO)?.let { EveryBoyNative.initGbaProtoBios(it) }
        EveryBoyNative.setGbaUseProtoBios(useProto && isInstalled(context, Slot.GBA_PROTO))
    }

    fun bestInitialConsole(context: Context, preferred: ConsoleType): ConsoleType {
        if (hasConsoleBios(context, preferred)) return preferred
        return when {
            hasConsoleBios(context, ConsoleType.GBC) -> ConsoleType.GBC
            hasConsoleBios(context, ConsoleType.GBA) -> ConsoleType.GBA
            hasConsoleBios(context, ConsoleType.DMG) -> ConsoleType.DMG
            hasConsoleBios(context, ConsoleType.MGB) -> ConsoleType.MGB
            hasConsoleBios(context, ConsoleType.SGB) -> ConsoleType.SGB
            hasConsoleBios(context, ConsoleType.SGB2) -> ConsoleType.SGB2
            else -> preferred
        }
    }

    fun sha256Short(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }
}
