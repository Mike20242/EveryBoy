package com.everyboy.app

object EveryBoyNative {
    init {
        System.loadLibrary("everyboy_android")
    }

    external fun validateDmgBios(biosBytes: ByteArray): Boolean
    external fun validateMgbBios(biosBytes: ByteArray): Boolean
    external fun validateSgbBios(biosBytes: ByteArray): Boolean
    external fun validateSgb2Bios(biosBytes: ByteArray): Boolean
    external fun validateCgbBios(biosBytes: ByteArray): Boolean
    external fun validateGbaBios(biosBytes: ByteArray): Boolean

    external fun initDmgBios(biosBytes: ByteArray): Boolean
    external fun initMgbBios(biosBytes: ByteArray): Boolean
    external fun initSgbBios(biosBytes: ByteArray): Boolean
    external fun initSgb2Bios(biosBytes: ByteArray): Boolean
    external fun initCgbBios(biosBytes: ByteArray): Boolean
    external fun initGbaBios(biosBytes: ByteArray): Boolean

    external fun setActiveConsole(consoleId: Int): Boolean
    external fun loadRom(consoleId: Int, romBytes: ByteArray): String
    external fun loadRomFromPath(consoleId: Int, path: String): String
    external fun isGbaCompatMode(): Boolean
    external fun isGbaVideoActive(): Boolean
    external fun isMatrixMapperActive(): Boolean
    external fun validateEReader(romBytes: ByteArray): Boolean
    external fun isEReaderActive(): Boolean
    external fun loadEReaderCard(cardBytes: ByteArray): Boolean
    external fun clearEReaderCard()
    external fun hasEReaderCard(): Boolean
    external fun isPokemonGbaRom(): Boolean
    external fun wirelessHost(): String
    external fun wirelessScan(): String
    external fun wirelessPeersCsv(): String
    external fun wirelessConnect(ip: String): String
    external fun wirelessDisconnect()
    external fun wirelessStatus(): String
    external fun sgbBootFrame(): Int
    external fun sgbHasCustomBorder(): Boolean
    external fun setSgbBuiltinPalette(paletteIdx: Int)
    external fun reset()
    external fun stepFrameAndCopyArgb(outPixels: IntArray): Boolean
    external fun drainAudio(outSamples: ShortArray): Int
    external fun setButtonsMask(mask: Int)
    external fun setMuted(muted: Boolean)
    external fun setColorCorrection(enabled: Boolean)
    external fun hasBattery(): Boolean
    external fun isRamDirty(): Boolean
    external fun saveRam(): ByteArray
    external fun loadRam(data: ByteArray)
}
