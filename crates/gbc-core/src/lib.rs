pub mod apu;
pub mod cart;
pub mod cpu;
pub mod joypad;
pub mod mmu;
pub mod ppu;
pub mod serial;
pub mod timer;

pub use apu::SAMPLE_RATE;
pub use cart::Cartridge;
pub use joypad::ButtonState;
pub use mmu::{CGB_BOOT_ROM_SIZE, ConsoleMode, DMG_BOOT_ROM_SIZE, Mmu};
pub use ppu::{FRAMEBUFFER_BYTES, SCREEN_HEIGHT, SCREEN_WIDTH};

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
        if dmg_boot_rom.len() != DMG_BOOT_ROM_SIZE {
            return Err(format!(
                "Invalid dmg_rom.bin size: expected {DMG_BOOT_ROM_SIZE} bytes, got {}",
                dmg_boot_rom.len()
            ));
        }
        let cart = Cartridge::empty();
        let mmu = Mmu::with_mode(cart, ConsoleMode::Dmg, Some(dmg_boot_rom), None);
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
        let cart = Cartridge::from_bytes(rom_bytes)?;
        let title = cart.title.clone();
        self.mmu.cart = cart;
        self.rom_loaded = true;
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
        self.total_frames += 1;
    }

    pub fn framebuffer(&self) -> &[u8] {
        &self.mmu.ppu.framebuffer
    }

    pub fn drain_audio_samples(&mut self, out: &mut Vec<i16>) {
        self.mmu.apu.drain_samples(out);
    }
}
