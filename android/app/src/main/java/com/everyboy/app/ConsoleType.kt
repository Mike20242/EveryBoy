package com.everyboy.app

enum class ConsoleType(
    val id: Int,
    val shortName: String,
    val fullName: String,
    val romExtHint: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val biosFileName: String
) {
    DMG(
        id = 0,
        shortName = "GB",
        fullName = "Game Boy",
        romExtHint = ".GB ROM",
        screenWidth = 160,
        screenHeight = 144,
        biosFileName = "dmg_rom.bin"
    ),
    MGB(
        id = 3,
        shortName = "GBP",
        fullName = "Game Boy Pocket",
        romExtHint = ".GB ROM",
        screenWidth = 160,
        screenHeight = 144,
        biosFileName = "mgb_boot.bin"
    ),
    GBC(
        id = 1,
        shortName = "GBC",
        fullName = "Game Boy Color",
        romExtHint = ".GBC / .GB ROM",
        screenWidth = 160,
        screenHeight = 144,
        biosFileName = "gbc_bios.bin"
    ),
    SGB(
        id = 4,
        shortName = "SGB",
        fullName = "Super Game Boy",
        romExtHint = ".GB ROM",
        screenWidth = 256,
        screenHeight = 224,
        biosFileName = "sgb_boot.bin"
    ),
    SGB2(
        id = 5,
        shortName = "SGB2",
        fullName = "Super Game Boy 2",
        romExtHint = ".GB ROM",
        screenWidth = 256,
        screenHeight = 224,
        biosFileName = "sgb2_boot.bin"
    ),
    GBA(
        id = 2,
        shortName = "GBA",
        fullName = "Game Boy Advance SP",
        romExtHint = ".GBA ROM",
        screenWidth = 240,
        screenHeight = 160,
        biosFileName = "gba_bios.bin"
    );

    val isSgb: Boolean get() = this == SGB || this == SGB2
    val isDmgFamily: Boolean get() = this == DMG || this == MGB || this == SGB || this == SGB2

    companion object {
        fun fromId(id: Int): ConsoleType = entries.firstOrNull { it.id == id } ?: GBC
    }
}
