pub mod apu;
pub mod arm7;
pub mod bios;
pub mod bus;
pub mod dma;
pub mod matrix;
pub mod ppu;
pub mod rfu;
pub mod save;
pub mod timer;

pub use apu::SAMPLE_RATE;
pub use bios::{
    validate_ereader_rom, validate_gba_bios, GbaRomHeader, EREADER_MAX_SIZE, EREADER_MIN_SIZE,
    GBA_BIOS_SIZE, STANDARD_GBA_ROM_LIMIT,
};
pub use ppu::{FRAMEBUFFER_BYTES, SCREEN_HEIGHT, SCREEN_WIDTH};

use arm7::Arm7;
use bus::GbaBus;

const CYCLES_PER_FRAME: u32 = 280_896; // 1232 * 228

/// Complete pure Rust Game Boy Advance emulator requiring `gba_bios.bin`.
pub struct GbaEmulator {
    pub cpu: Arm7,
    pub bus: GbaBus,
    pub total_frames: u64,
    pub rom_loaded: bool,
    pub gba_video_active: bool,
    pub ereader_active: bool,
}

impl GbaEmulator {
    /// Creates a new GBA emulator with a manually imported 16 KiB `gba_bios.bin`.
    pub fn with_bios(bios_bytes: Vec<u8>) -> Result<Self, String> {
        validate_gba_bios(&bios_bytes)?;
        let mut cpu = Arm7::new();
        cpu.reset_for_bios();
        Ok(Self {
            cpu,
            bus: GbaBus::new(bios_bytes),
            total_frames: 0,
            rom_loaded: false,
            gba_video_active: false,
            ereader_active: false,
        })
    }

    pub fn set_bios(&mut self, bios_bytes: Vec<u8>) -> Result<(), String> {
        validate_gba_bios(&bios_bytes)?;
        self.bus.bios = bios_bytes;
        self.reset();
        Ok(())
    }

    /// Loads a `.gba` ROM (including experimental 32/64 MiB GBA Video ROMs) and resets into `gba_bios.bin`.
    pub fn load_rom(&mut self, rom_bytes: Vec<u8>) -> Result<String, String> {
        let header = self.bus.load_rom(rom_bytes)?;
        self.rom_loaded = true;
        self.gba_video_active = header.is_gba_video;
        self.ereader_active = header.is_ereader;
        self.bus.rfu.set_game_code(&header.game_code);
        self.reset();
        Ok(if header.title.is_empty() {
            header.game_code
        } else {
            header.title
        })
    }

    /// True for Pokémon FireRed / LeafGreen / Emerald / Ruby / Sapphire GBA ROMs.
    pub fn is_pokemon_rom(&self) -> bool {
        let code = self.game_code();
        matches!(
            code,
            "BPRE" | "BPRJ" | "BPRP" | "BPRD" | "BPRF" | "BPRI" | "BPRS"
                | "BPGE" | "BPGJ" | "BPGP" | "BPGD" | "BPGF" | "BPGI" | "BPGS"
                | "BPEE" | "BPEJ" | "BPEP" | "BPED" | "BPEF" | "BPEI" | "BPES"
                | "AXVE" | "AXVJ" | "AXVP" | "AXVD" | "AXVF" | "AXVI" | "AXVS"
                | "AXPE" | "AXPJ" | "AXPP" | "AXPD" | "AXPF" | "AXPI" | "AXPS"
        ) || self.rom_title().to_ascii_uppercase().contains("POKEMON")
    }

    pub fn reset(&mut self) {
        self.cpu.reset_for_bios();
        self.bus.reset();
        self.total_frames = 0;
    }

    pub fn rom_title(&self) -> &str {
        self.bus
            .rom_header
            .as_ref()
            .map(|h| h.title.as_str())
            .unwrap_or("")
    }

    pub fn game_code(&self) -> &str {
        self.bus
            .rom_header
            .as_ref()
            .map(|h| h.game_code.as_str())
            .unwrap_or("")
    }

    pub fn is_bios_active(&self) -> bool {
        !self.bus.bios_finished
    }

    pub fn is_gba_video_rom(&self) -> bool {
        self.gba_video_active
    }

    pub fn is_ereader_rom(&self) -> bool {
        self.ereader_active
    }

    pub fn load_ereader_card(&mut self, card_bytes: Vec<u8>) -> Result<(), String> {
        if card_bytes.is_empty() || card_bytes.len() > 1024 * 1024 {
            return Err("Invalid e-Card data (expected 1 byte – 1 MiB).".to_string());
        }
        self.bus.ereader_card = Some(card_bytes);
        Ok(())
    }

    pub fn clear_ereader_card(&mut self) {
        self.bus.ereader_card = None;
    }

    pub fn has_ereader_card(&self) -> bool {
        self.bus.ereader_card.is_some()
    }

    pub fn is_matrix_mapper_active(&self) -> bool {
        self.bus.matrix.active
    }

    pub fn has_save(&self) -> bool {
        self.bus.save.has_save()
    }

    pub fn is_save_dirty(&self) -> bool {
        self.bus.save.dirty
    }

    pub fn save_data(&mut self) -> Vec<u8> {
        self.bus.save.save_bytes()
    }

    pub fn load_data(&mut self, data: &[u8]) {
        self.bus.save.load_bytes(data);
    }

    pub fn set_muted(&mut self, muted: bool) {
        self.bus.apu.muted = muted;
    }

    pub fn set_color_correction(&mut self, enabled: bool) {
        self.bus.ppu.color_correction = enabled;
    }

    /// Button bitmask matching GBA KEYINPUT active-high convention:
    /// 0:A, 1:B, 2:Select, 3:Start, 4:Right, 5:Left, 6:Up, 7:Down, 8:R, 9:L
    pub fn set_buttons_mask(&mut self, mask: u16) {
        self.bus.set_buttons_mask(mask);
    }

    pub fn step_frame(&mut self) {
        if self.bus.rfu.is_enabled() {
            self.bus.rfu.poll_network();
        }
        self.bus.ppu.frame_ready = false;
        let mut elapsed = 0u32;
        while !self.bus.ppu.frame_ready && elapsed < CYCLES_PER_FRAME + 2048 {
            if self.bus.halted {
                // Fast-forward cleanly to the next PPU event when CPU is halted (IntrWait/VBlankIntrWait)
                let to_ppu = if self.bus.ppu.in_hblank {
                    272u32.saturating_sub(self.bus.ppu.cycle_acc).max(4)
                } else {
                    960u32.saturating_sub(self.bus.ppu.cycle_acc).max(4)
                };
                let cap = if self.bus.timers.any_enabled() { 128 } else { 512 };
                let step = to_ppu.min(cap);
                self.bus.tick(step);
                elapsed += step;
                continue;
            }
            let cycles = self.cpu.step(&mut self.bus).max(1);
            self.bus.tick(cycles);
            elapsed += cycles;
        }
        self.total_frames += 1;
    }

    pub fn framebuffer(&self) -> &[u8] {
        &self.bus.ppu.framebuffer
    }

    pub fn drain_audio_samples(&mut self, out: &mut Vec<i16>) {
        self.bus.apu.drain_samples(out);
    }
}
