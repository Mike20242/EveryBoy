/// GBA BIOS (`gba_bios.bin`) metadata, header validation, experimental GBA Video &
/// optional Nintendo Card e-Reader detection, and SWI reference definitions.

pub const GBA_BIOS_SIZE: usize = 16 * 1024; // 16,384 bytes (0x4000)
pub const STANDARD_GBA_ROM_LIMIT: usize = 32 * 1024 * 1024; // 32 MiB (0x0200_0000)
pub const EREADER_MIN_SIZE: usize = 256 * 1024; // 256 KiB
pub const EREADER_MAX_SIZE: usize = STANDARD_GBA_ROM_LIMIT; // 32 MiB

/// Official Nintendo Game Boy Advance header logo bytes (0x04..0xA0, 156 bytes).
/// First 16 bytes checked for quick ROM header identification.
pub const GBA_LOGO_PREFIX: [u8; 16] = [
    0x24, 0xFF, 0xAE, 0x51, 0x69, 0x9A, 0xA2, 0x21,
    0x3D, 0x84, 0x82, 0x0A, 0x84, 0xE4, 0x09, 0xAD,
];

/// Metadata parsed from a GBA cartridge header (0x00..0xC0).
#[derive(Clone, Debug)]
pub struct GbaRomHeader {
    pub title: String,
    pub game_code: String,
    pub maker_code: String,
    pub fixed_96: u8,
    pub version: u8,
    pub header_checksum: u8,
    pub computed_checksum: u8,
    pub is_valid_checksum: bool,
    pub is_gba_video: bool,
    pub uses_matrix_mapper: bool,
    pub is_ereader: bool,
}

impl GbaRomHeader {
    pub fn parse(rom: &[u8]) -> Result<Self, String> {
        if rom.len() < 0xC0 {
            return Err("GBA ROM is too small (must be at least 192 bytes)".to_string());
        }
        let title = rom[0xA0..0xAC]
            .iter()
            .take_while(|&&b| b != 0)
            .map(|&b| if b.is_ascii_graphic() || b == b' ' { b as char } else { ' ' })
            .collect::<String>()
            .trim()
            .to_string();

        let game_code = rom[0xAC..0xB0]
            .iter()
            .map(|&b| if b.is_ascii_graphic() { b as char } else { '?' })
            .collect::<String>();

        let maker_code = rom[0xB0..0xB2]
            .iter()
            .map(|&b| if b.is_ascii_graphic() { b as char } else { '?' })
            .collect::<String>();

        let fixed_96 = rom[0xB2];
        let version = rom[0xBC];
        let header_checksum = rom[0xBD];

        let mut chk: u8 = 0;
        for &b in &rom[0xA0..0xBD] {
            chk = chk.wrapping_sub(b);
        }
        chk = chk.wrapping_sub(0x19);

        // GBA Video cartridges: 64 MiB Matrix Memory carts (`rom.len() > 32 MiB`),
        // or 32 MiB Majesco / Pokemon / Nickelodeon GBA Video releases (`M...`, `F...`, maker `5G`).
        let upper_title = title.to_ascii_uppercase();
        let uses_matrix_mapper = rom.len() > STANDARD_GBA_ROM_LIMIT;
        let is_gba_video = uses_matrix_mapper
            || (maker_code == "5G" && (game_code.starts_with('M') || upper_title.contains("MOVIE") || upper_title.contains("VIDEO")))
            || upper_title.contains("GBA VIDEO")
            || upper_title.contains("SHREK MOVIE")
            || upper_title.contains("SHARK TALE");

        // Nintendo Card e-Reader detection (US PSAE, JP PEAJ/PSAJ, plus title heuristics)
        let is_ereader = matches!(game_code.as_str(), "PSAE" | "PEAJ" | "PSAJ" | "PEAP" | "PSAP")
            || upper_title.contains("E-READER")
            || upper_title.contains("CARD E")
            || upper_title.contains("CARD-E");

        Ok(Self {
            title,
            game_code,
            maker_code,
            fixed_96,
            version,
            header_checksum,
            computed_checksum: chk,
            is_valid_checksum: header_checksum == chk,
            is_gba_video,
            uses_matrix_mapper,
            is_ereader,
        })
    }
}

/// Validates a manually imported `gba_bios.bin` (16 KiB) by checking size, entropy,
/// and ARM exception vector table entries (Reset, SWI, IRQ).
pub fn validate_gba_bios(bytes: &[u8]) -> Result<(), String> {
    if bytes.len() != GBA_BIOS_SIZE {
        return Err(format!(
            "Invalid gba_bios.bin size ({} bytes). Expected exactly {GBA_BIOS_SIZE} bytes (16 KiB).",
            bytes.len()
        ));
    }
    validate_arm_vectors(bytes, "gba_bios.bin")
}

/// Validates an optional manually imported Nintendo Card e-Reader ROM (`eReader.bin`, GBA only).
pub fn validate_ereader_rom(bytes: &[u8]) -> Result<GbaRomHeader, String> {
    if bytes.len() < EREADER_MIN_SIZE || bytes.len() > EREADER_MAX_SIZE {
        return Err(format!(
            "Invalid eReader.bin size ({} bytes). Expected 256 KiB – 32 MiB.",
            bytes.len()
        ));
    }
    let header = GbaRomHeader::parse(bytes)?;
    if header.fixed_96 != 0x96 || bytes[0x04..0x14] != GBA_LOGO_PREFIX {
        return Err("Invalid eReader.bin: missing valid GBA cartridge header/logo.".to_string());
    }
    if !header.is_ereader {
        return Err(format!(
            "Not a recognized Nintendo e-Reader ROM (game code '{}', title '{}').",
            header.game_code, header.title
        ));
    }
    Ok(header)
}

fn validate_arm_vectors(bytes: &[u8], label: &str) -> Result<(), String> {
    let first = bytes[0];
    if bytes.iter().all(|&b| b == first) {
        return Err(format!("Invalid {label}: file appears empty or uniform."));
    }
    // Check ARM exception vectors at 0x00 (Reset), 0x08 (SWI), 0x18 (IRQ) are unconditional branches (0xEA...)
    // or LDR PC instructions (0xE59F...) — compatible with retail, prototype & open-source GBA BIOS.
    let reset = u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
    let swi = u32::from_le_bytes([bytes[8], bytes[9], bytes[10], bytes[11]]);
    let irq = u32::from_le_bytes([bytes[24], bytes[25], bytes[26], bytes[27]]);

    let is_valid_vec = |ins: u32| -> bool {
        (ins & 0xFF00_0000) == 0xEA00_0000 // B <offset>
            || (ins & 0xFFFF_F000) == 0xE59F_F000 // LDR PC, [PC, #imm]
            || (ins & 0xFFFF_F000) == 0xE51F_F000 // LDR PC, [PC, #-imm]
    };

    if !is_valid_vec(reset) || !is_valid_vec(swi) || !is_valid_vec(irq) {
        return Err(format!(
            "Invalid {label}: ARM exception vector table (Reset/SWI/IRQ) is unrecognized."
        ));
    }
    Ok(())
}

/// Key GBA BIOS Software Interrupt (SWI) function names for reference/diagnostics.
pub fn swi_name(num: u8) -> &'static str {
    match num {
        0x00 => "SoftReset",
        0x01 => "RegisterRamReset",
        0x02 => "Halt",
        0x03 => "Stop",
        0x04 => "IntrWait",
        0x05 => "VBlankIntrWait",
        0x06 => "Div",
        0x07 => "DivArm",
        0x08 => "Sqrt",
        0x09 => "ArcTan",
        0x0A => "ArcTan2",
        0x0B => "CpuSet",
        0x0C => "CpuFastSet",
        0x0D => "GetBiosChecksum",
        0x0E => "BgAffineSet",
        0x0F => "ObjAffineSet",
        0x10 => "BitUnPack",
        0x11 => "LZ77UnCompReadNormalWrite8bit",
        0x12 => "LZ77UnCompReadNormalWrite16bit",
        0x13 => "HuffUnCompReadNormal",
        0x14 => "RLUnCompReadNormalWrite8bit",
        0x15 => "RLUnCompReadNormalWrite16bit",
        0x16 => "Diff8bitUnFilterWrite8bit",
        0x17 => "Diff8bitUnFilterWrite16bit",
        0x18 => "Diff16bitUnFilter",
        0x19 => "SoundBias",
        0x1A => "SoundDriverInit",
        0x1B => "SoundDriverMode",
        0x1C => "SoundDriverMain",
        0x1D => "SoundDriverVSync",
        0x1E => "SoundChannelClear",
        0x1F => "MidiKey2Freq",
        0x25 => "MultiBoot",
        0x2A => "SoundDriverVSyncOff",
        0x2B => "SoundDriverVSyncOn",
        _ => "UnknownSWI",
    }
}
