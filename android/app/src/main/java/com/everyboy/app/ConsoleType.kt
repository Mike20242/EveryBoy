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
    GBC(
        id = 1,
        shortName = "GBC",
        fullName = "Game Boy Color",
        romExtHint = ".GBC / .GB ROM",
        screenWidth = 160,
        screenHeight = 144,
        biosFileName = "cgb_boot.bin"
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

    companion object {
        fun fromId(id: Int): ConsoleType = entries.firstOrNull { it.id == id } ?: GBC
    }
}
