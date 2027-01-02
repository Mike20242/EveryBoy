pub mod apu;
pub mod cart;
pub mod cpu;
pub mod joypad;
pub mod mmu;
pub mod ppu;
pub mod serial;
pub mod sgb;
pub mod sgb_border;
pub mod sgb_logo;
pub mod timer;

pub use apu::SAMPLE_RATE;
pub use cart::Cartridge;
pub use joypad::ButtonState;
pub use mmu::{
    CGB_BOOT_ROM_SIZE, ConsoleMode, DMG_BOOT_ROM_SIZE, MGB_BOOT_ROM_SIZE,
    SGB2_BOOT_ROM_SIZE, SGB_BOOT_ROM_SIZE, Mmu,
};
pub use ppu::{FRAMEBUFFER_BYTES, SCREEN_HEIGHT, SCREEN_WIDTH};
pub use sgb::{SGB_FRAMEBUFFER_BYTES, SGB_SCREEN_HEIGHT, SGB_SCREEN_WIDTH};

use cpu::Cpu;
use mmu::IRQ_JOYPAD;

/// Complete pure Rust Game Boy Color emulator instance.
pub struct Emulator {
    pub cpu: Cpu,
    pub mmu: Mmu,
    pub total_frames: u64,
    pub rom_loaded: bool,
}

impl Emulator {
    /// Creates a new GBC emulator instance requiring a valid 2304-byte `cgb_boot.bin`.
    pub fn with_bios(boot_rom: Vec<u8>) -> Result<Self, String> {
        if boot_rom.len() != CGB_BOOT_ROM_SIZE {
            return Err(format!(
                "Invalid cgb_boot.bin size: expected {CGB_BOOT_ROM_SIZE} bytes, got {}",
                boot_rom.len()
            ));
        }
        let cart = Cartridge::empty();
        let mmu = Mmu::with_mode(cart, ConsoleMode::Gbc, None, Some(boot_rom));
        Ok(Self {
            cpu: Cpu::new(),
            mmu,
            total_frames: 0,
            rom_loaded: false,
        })
    }

    /// Creates a new original Game Boy (DMG) emulator instance requiring a valid 256-byte `dmg_rom.bin`.
    pub fn with_dmg_bios(dmg_boot_rom: Vec<u8>) -> Result<Self, String> {
        Self::with_256_bios(dmg_boot_rom, ConsoleMode::Dmg, "dmg_rom.bin")
    }

    /// Creates a new Game Boy Pocket (MGB) emulator instance requiring a valid 256-byte `mgb_boot.bin`.
    pub fn with_mgb_bios(mgb_boot_rom: Vec<u8>) -> Result<Self, String> {
        Self::with_256_bios(mgb_boot_rom, ConsoleMode::Mgb, "mgb_boot.bin")
    }

    /// Creates a new Game Boy Light (MGL-001) instance using `mgb_boot.bin` or `dmg_rom.bin`.
    pub fn with_gbl_bios(boot_rom: Vec<u8>) -> Result<Self, String> {
        Self::with_256_bios(boot_rom, ConsoleMode::Gbl, "mgb_boot.bin")
    }

    /// Creates a new experimental Super Game Boy (SGB) instance requiring a valid 256-byte `sgb_boot.bin`.
    pub fn with_sgb_bios(sgb_boot_rom: Vec<u8>) -> Result<Self, String> {
        Self::with_256_bios(sgb_boot_rom, ConsoleMode::Sgb, "sgb_boot.bin")
    }

    /// Creates a new experimental Super Game Boy 2 (SGB2) instance requiring a valid 256-byte `sgb2_boot.bin`.
    pub fn with_sgb2_bios(sgb2_boot_rom: Vec<u8>) -> Result<Self, String> {
        Self::with_256_bios(sgb2_boot_rom, ConsoleMode::Sgb2, "sgb2_boot.bin")
    }

    fn with_256_bios(boot_rom: Vec<u8>, mode: ConsoleMode, name: &str) -> Result<Self, String> {
        if boot_rom.len() != DMG_BOOT_ROM_SIZE {
            return Err(format!(
                "Invalid {name} size: expected {DMG_BOOT_ROM_SIZE} bytes, got {}",
                boot_rom.len()
            ));
        }
        let cart = Cartridge::empty();
        let mmu = Mmu::with_mode(cart, mode, Some(boot_rom), None);
        Ok(Self {
            cpu: Cpu::new(),
            mmu,
            total_frames: 0,
            rom_loaded: false,
        })
    }

    /// Replaces the active CGB BIOS (must be 2304 bytes) and switches to GBC mode.
    pub fn set_bios(&mut self, boot_rom: Vec<u8>) -> Result<(), String> {
        if boot_rom.len() != CGB_BOOT_ROM_SIZE {
            return Err(format!(
                "Invalid cgb_boot.bin size: expected {CGB_BOOT_ROM_SIZE} bytes, got {}",
                boot_rom.len()
            ));
        }
        self.mmu.boot_rom = Some(boot_rom);
        self.mmu.console_mode = ConsoleMode::Gbc;
        self.reset();
        Ok(())
    }

    /// Replaces the active DMG BIOS (must be 256 bytes) and switches to DMG mode.
    pub fn set_dmg_bios(&mut self, dmg_boot_rom: Vec<u8>) -> Result<(), String> {
        if dmg_boot_rom.len() != DMG_BOOT_ROM_SIZE {
            return Err(format!(
                "Invalid dmg_rom.bin size: expected {DMG_BOOT_ROM_SIZE} bytes, got {}",
                dmg_boot_rom.len()
            ));
        }
        self.mmu.dmg_boot_rom = Some(dmg_boot_rom);
        self.mmu.console_mode = ConsoleMode::Dmg;
        self.reset();
        Ok(())
    }

    pub fn console_mode(&self) -> ConsoleMode {
        self.mmu.console_mode
    }

    /// Loads a `.gbc` or `.gb` cartridge ROM and resets straight into `cgb_boot.bin` BIOS boot.
    pub fn load_rom(&mut self, rom_bytes: Vec<u8>) -> Result<String, String> {
        let sgb_enhanced = rom_bytes.len() > 0x014B
            && rom_bytes[0x0146] == 0x03
            && rom_bytes[0x014B] == 0x33;
        let cart = Cartridge::from_bytes(rom_bytes)?;
        let title = cart.title.clone();
        self.mmu.cart = cart;
        self.rom_loaded = true;
        if let Some(ref mut sgb) = self.mmu.sgb {
            sgb.rom_loaded = true;
            sgb.sgb_enhanced = sgb_enhanced;
        }
        self.reset();
        Ok(title)
    }

    /// Resets hardware and starts executing `cgb_boot.bin` at `PC = 0x0000`.
    pub fn reset(&mut self) {
        self.cpu.reset_for_boot_rom();
        self.mmu.reset();
        self.total_frames = 0;
    }

    pub fn rom_title(&self) -> &str {
        &self.mmu.cart.title
    }

    pub fn is_boot_rom_active(&self) -> bool {
        self.mmu.boot_rom_enabled
    }

    pub fn has_battery(&self) -> bool {
        self.mmu.cart.has_battery()
    }

    pub fn is_ram_dirty(&self) -> bool {
        self.mmu.cart.ram_dirty
    }

    pub fn save_ram(&mut self) -> Vec<u8> {
        self.mmu.cart.save_ram()
    }

    pub fn load_ram(&mut self, data: &[u8]) {
        self.mmu.cart.load_ram(data);
    }

    pub fn set_muted(&mut self, muted: bool) {
        self.mmu.apu.muted = muted;
    }

    pub fn set_color_correction(&mut self, enabled: bool) {
        self.mmu.ppu.color_correction = enabled;
    }

    pub fn set_buttons_mask(&mut self, mask: u8) {
        let irq = self.mmu.joypad.set_buttons(ButtonState::from_mask(mask));
        if irq {
            self.mmu.if_reg |= IRQ_JOYPAD;
        }
    }

    /// Executes one CPU instruction and ticks all subsystems accordingly.
    pub fn step_instruction(&mut self) -> u32 {
        let cycles = self.cpu.step(&mut self.mmu);
        self.mmu.tick(cycles);
        cycles
    }

    /// Runs the emulator until the next frame is ready (or a safety cap of 1x cycles).
    pub fn step_frame(&mut self) {
        self.mmu.ppu.frame_ready = false;
        let max_cpu_cycles: u32 = if self.mmu.double_speed {
            70_224 * 2 + 1024
        } else {
            70_224 + 512
        };
        let mut elapsed: u32 = 0;
        while !self.mmu.ppu.frame_ready && elapsed < max_cpu_cycles {
            elapsed += self.step_instruction();
        }
        if let Some(ref mut sgb) = self.mmu.sgb {
            sgb.boot_frame = sgb.boot_frame.saturating_add(1);
            sgb.composite_gb_frame(&self.mmu.ppu.sgb_shade_indices);
        }
        self.total_frames += 1;
    }

    pub fn sgb_boot_frame(&self) -> u32 {
        self.mmu.sgb.as_ref().map(|s| s.boot_frame).unwrap_or(0)
    }

    pub fn sgb_has_custom_border(&self) -> bool {
        self.mmu.sgb.as_ref().map(|s| s.has_border).unwrap_or(false)
    }

    pub fn set_sgb_builtin_palette(&mut self, idx: usize) {
        if let Some(ref mut sgb) = self.mmu.sgb {
            sgb.set_builtin_palette(idx);
        }
    }

    pub fn framebuffer(&self) -> &[u8] {
        &self.mmu.ppu.framebuffer
    }

    pub fn sgb_framebuffer(&self) -> Option<&[u8]> {
        self.mmu.sgb.as_ref().map(|s| s.framebuffer.as_slice())
    }

    pub fn drain_audio_samples(&mut self, out: &mut Vec<i16>) {
        let start = out.len();
        self.mmu.apu.drain_samples(out);
        if let Some(ref mut sgb) = self.mmu.sgb {
            sgb.mix_boot_audio(&mut out[start..], self.mmu.apu.muted);
        }
    }
}
