/// Memory Management Unit (MMU) with CGB boot ROM mapping, WRAM/VRAM banking,
/// KEY0/KEY1, HDMA/GDMA, OAM DMA, and interrupt routing.

use crate::apu::Apu;
use crate::cart::Cartridge;
use crate::joypad::Joypad;
use crate::ppu::Ppu;
use crate::serial::Serial;
use crate::sgb::SgbState;
use crate::timer::Timer;

pub const CGB_BOOT_ROM_SIZE: usize = 2304;
pub const DMG_BOOT_ROM_SIZE: usize = 256;
pub const MGB_BOOT_ROM_SIZE: usize = 256;
pub const SGB_BOOT_ROM_SIZE: usize = 256;
pub const SGB2_BOOT_ROM_SIZE: usize = 256;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConsoleMode {
    Dmg,
    Mgb,
    Gbl,
    Sgb,
    Sgb2,
    Gbc,
}

impl ConsoleMode {
    #[inline]
    pub fn is_dmg_like(self) -> bool {
        !matches!(self, ConsoleMode::Gbc)
    }

    #[inline]
    pub fn is_sgb(self) -> bool {
        matches!(self, ConsoleMode::Sgb | ConsoleMode::Sgb2)
    }
}

pub const IRQ_VBLANK: u8 = 0x01;
pub const IRQ_STAT: u8 = 0x02;
pub const IRQ_TIMER: u8 = 0x04;
pub const IRQ_SERIAL: u8 = 0x08;
pub const IRQ_JOYPAD: u8 = 0x10;

pub struct Mmu {
    pub cart: Cartridge,
    pub ppu: Ppu,
    pub apu: Apu,
    pub timer: Timer,
    pub joypad: Joypad,
    pub serial: Serial,

    pub console_mode: ConsoleMode,
    pub dmg_boot_rom: Option<Vec<u8>>,
    pub boot_rom: Option<Vec<u8>>,
    pub boot_rom_enabled: bool,
    pub sgb: Option<SgbState>,

    pub wram: [[u8; 0x1000]; 8],
    pub wram_bank: usize,
    pub hram: [u8; 0x7F],

    pub if_reg: u8,
    pub ie_reg: u8,

    // CGB registers
    pub key0: u8, // 0xFF4C - DMG compatibility mode flag (bit 2)
    pub double_speed: bool,
    pub prepare_speed_switch: bool,
    pub rp: u8, // 0xFF56 infrared
    pub undoc_ff72: u8,
    pub undoc_ff73: u8,
    pub undoc_ff74: u8,
    pub undoc_ff75: u8,

    // HDMA / GDMA
    pub hdma_src: u16,
    pub hdma_dst: u16,
    pub hdma_len: u8, // Remaining blocks - 1 (0..=127)
    pub hdma_active: bool,
}

impl Mmu {
    pub fn new(cart: Cartridge, boot_rom: Option<Vec<u8>>) -> Self {
        Self::with_mode(cart, ConsoleMode::Gbc, None, boot_rom)
    }

    pub fn with_mode(
        cart: Cartridge,
        console_mode: ConsoleMode,
        dmg_boot_rom: Option<Vec<u8>>,
        cgb_boot_rom: Option<Vec<u8>>,
    ) -> Self {
        let has_boot = if console_mode.is_dmg_like() {
            dmg_boot_rom.is_some()
        } else {
            cgb_boot_rom.is_some()
        };
        let mut ppu = Ppu::new();
        let sgb = match console_mode {
            ConsoleMode::Sgb => Some(SgbState::new(false)),
            ConsoleMode::Sgb2 => Some(SgbState::new(true)),
            _ => None,
        };
        if console_mode.is_dmg_like() {
            ppu.dmg_mode = true;
            ppu.classic_dmg_palette = true;
            ppu.dmg_palette_id = match console_mode {
                ConsoleMode::Mgb => 1,
                ConsoleMode::Gbl => 2,
                _ => 0,
            };
            ppu.capture_sgb_shades = console_mode.is_sgb();
        }
        Self {
            cart,
            ppu,
            apu: Apu::new(),
            timer: Timer::new(),
            joypad: Joypad::new(),
            serial: Serial::new(),
            console_mode,
            dmg_boot_rom,
            boot_rom: cgb_boot_rom,
            boot_rom_enabled: has_boot,
            sgb,
            wram: [[0; 0x1000]; 8],
            wram_bank: 1,
            hram: [0; 0x7F],
            if_reg: 0x00,
            ie_reg: 0x00,
            key0: 0x00,
            double_speed: false,
            prepare_speed_switch: false,
            rp: 0xFF,
            undoc_ff72: 0,
            undoc_ff73: 0,
            undoc_ff74: 0,
            undoc_ff75: 0,
            hdma_src: 0,
            hdma_dst: 0x8000,
            hdma_len: 0x7F,
            hdma_active: false,
        }
    }

    pub fn reset(&mut self) {
        self.ppu.reset();
        if self.console_mode.is_dmg_like() {
            self.ppu.dmg_mode = true;
            self.ppu.classic_dmg_palette = true;
            self.ppu.dmg_palette_id = match self.console_mode {
                ConsoleMode::Mgb => 1,
                ConsoleMode::Gbl => 2,
                _ => 0,
            };
            self.ppu.capture_sgb_shades = self.console_mode.is_sgb();
        } else {
            self.ppu.dmg_mode = false;
            self.ppu.classic_dmg_palette = false;
            self.ppu.dmg_palette_id = 0;
            self.ppu.capture_sgb_shades = false;
        }
        if let Some(ref mut sgb) = self.sgb {
            sgb.reset();
        }
        self.apu.reset();
        self.timer.reset();
        self.joypad.reset();
        self.serial.reset();
        self.boot_rom_enabled = if self.console_mode.is_dmg_like() {
            self.dmg_boot_rom.is_some()
        } else {
            self.boot_rom.is_some()
        };
        self.wram = [[0; 0x1000]; 8];
        self.wram_bank = 1;
        self.hram = [0; 0x7F];
        self.if_reg = 0;
        self.ie_reg = 0;
        self.key0 = 0;
        self.double_speed = false;
        self.prepare_speed_switch = false;
        self.rp = 0xFF;
        self.hdma_src = 0;
        self.hdma_dst = 0x8000;
        self.hdma_len = 0x7F;
        self.hdma_active = false;
    }

    pub fn read(&self, addr: u16) -> u8 {
        match addr {
            0x0000..=0x00FF => {
                if self.boot_rom_enabled {
                    if self.console_mode.is_dmg_like() {
                        if let Some(ref boot) = self.dmg_boot_rom {
                            return boot[addr as usize];
                        }
                    } else if let Some(ref boot) = self.boot_rom {
                        return boot[addr as usize];
                    }
                }
                self.cart.read_rom(addr)
            }
            0x0100..=0x01FF => {
                // Always mapped to cartridge header even when CGB boot ROM is enabled
                self.cart.read_rom(addr)
            }
            0x0200..=0x08FF => {
                if self.boot_rom_enabled && self.console_mode == ConsoleMode::Gbc {
                    if let Some(ref boot) = self.boot_rom {
                        if (addr as usize) < boot.len() {
                            return boot[addr as usize];
                        }
                    }
                }
                self.cart.read_rom(addr)
            }
            0x0900..=0x7FFF => self.cart.read_rom(addr),
            0x8000..=0x9FFF => self.ppu.read_vram(addr),
            0xA000..=0xBFFF => self.cart.read_ram(addr),
            0xC000..=0xCFFF => self.wram[0][(addr - 0xC000) as usize],
            0xD000..=0xDFFF => self.wram[self.wram_bank][(addr - 0xD000) as usize],
            0xE000..=0xEFFF => self.wram[0][(addr - 0xE000) as usize],
            0xF000..=0xFDFF => self.wram[self.wram_bank][(addr - 0xF000) as usize],
            0xFE00..=0xFE9F => self.ppu.read_oam(addr),
            0xFEA0..=0xFEFF => 0x00,
            0xFF00 => {
                let raw = self.joypad.read();
                if let Some(ref sgb) = self.sgb {
                    if (raw & 0x30) == 0x30 {
                        return 0xF0 | sgb.read_joyp_id();
                    }
                }
                raw
            }
            0xFF01..=0xFF02 => self.serial.read(addr),
            0xFF04..=0xFF07 => self.timer.read(addr),
            0xFF0F => 0xE0 | (self.if_reg & 0x1F),
            0xFF10..=0xFF3F => self.apu.read(addr),
            0xFF40..=0xFF4B | 0xFF4F | 0xFF68..=0xFF6C => self.ppu.read_reg(addr),
            0xFF4C => {
                if self.console_mode.is_dmg_like() { 0xFF } else { self.key0 }
            }
            0xFF4D => {
                if self.console_mode.is_dmg_like() {
                    0xFF
                } else {
                    let speed = if self.double_speed { 0x80 } else { 0x00 };
                    let prep = if self.prepare_speed_switch { 0x01 } else { 0x00 };
                    speed | 0x7E | prep
                }
            }
            0xFF50 => {
                if self.boot_rom_enabled { 0xFE } else { 0xFF }
            }
            0xFF51..=0xFF54 => 0xFF,
            0xFF55 => {
                if self.console_mode == ConsoleMode::Gbc && self.hdma_active {
                    self.hdma_len & 0x7F
                } else {
                    0xFF
                }
            }
            0xFF56 => {
                if self.console_mode.is_dmg_like() { 0xFF } else { self.rp }
            }
            0xFF70 => {
                if self.console_mode.is_dmg_like() {
                    0xFF
                } else {
                    0xF8 | (self.wram_bank as u8 & 0x07)
                }
            }
            0xFF72 => self.undoc_ff72,
            0xFF73 => self.undoc_ff73,
            0xFF74 => self.undoc_ff74,
            0xFF75 => 0x8F | (self.undoc_ff75 & 0x70),
            0xFF80..=0xFFFE => self.hram[(addr - 0xFF80) as usize],
            0xFFFF => self.ie_reg,
            _ => 0xFF,
        }
    }

    pub fn write(&mut self, addr: u16, val: u8) {
        match addr {
            0x0000..=0x7FFF => self.cart.write_rom(addr, val),
            0x8000..=0x9FFF => self.ppu.write_vram(addr, val),
            0xA000..=0xBFFF => self.cart.write_ram(addr, val),
            0xC000..=0xCFFF => self.wram[0][(addr - 0xC000) as usize] = val,
            0xD000..=0xDFFF => self.wram[self.wram_bank][(addr - 0xD000) as usize] = val,
            0xE000..=0xEFFF => self.wram[0][(addr - 0xE000) as usize] = val,
            0xF000..=0xFDFF => self.wram[self.wram_bank][(addr - 0xF000) as usize] = val,
            0xFE00..=0xFE9F => self.ppu.write_oam(addr, val),
            0xFEA0..=0xFEFF => {}
            0xFF00 => {
                self.joypad.write(val);
                if let Some(ref mut sgb) = self.sgb {
                    sgb.on_joyp_write(val, self.boot_rom_enabled, &self.ppu.vram[0], self.ppu.lcdc);
                }
            }
            0xFF01..=0xFF02 => self.serial.write(addr, val),
            0xFF04..=0xFF07 => {
                if self.timer.write(addr, val) {
                    self.if_reg |= IRQ_TIMER;
                }
            }
            0xFF0F => self.if_reg = val & 0x1F,
            0xFF10..=0xFF3F => self.apu.write(addr, val),
            0xFF46 => {
                self.ppu.dma = val;
                let base = (val as u16) << 8;
                for i in 0..0xA0u16 {
                    let b = self.read(base.wrapping_add(i));
                    self.ppu.oam[i as usize] = b;
                }
            }
            0xFF40..=0xFF45 | 0xFF47..=0xFF4B => {
                if self.ppu.write_reg(addr, val) {
                    self.if_reg |= IRQ_STAT;
                }
            }
            0xFF4F | 0xFF68..=0xFF6C => {
                if self.console_mode == ConsoleMode::Gbc && self.ppu.write_reg(addr, val) {
                    self.if_reg |= IRQ_STAT;
                }
            }
            0xFF4C => {
                if self.console_mode == ConsoleMode::Gbc && self.boot_rom_enabled {
                    self.key0 = val;
                }
            }
            0xFF4D => {
                if self.console_mode == ConsoleMode::Gbc {
                    self.prepare_speed_switch = (val & 0x01) != 0;
                }
            }
            0xFF50 => {
                if self.boot_rom_enabled && val != 0 {
                    self.boot_rom_enabled = false;
                    if self.console_mode.is_dmg_like() {
                        self.ppu.dmg_mode = true;
                        self.ppu.classic_dmg_palette = true;
                        self.ppu.dmg_palette_id = match self.console_mode {
                ConsoleMode::Mgb => 1,
                ConsoleMode::Gbl => 2,
                _ => 0,
            };
                    } else {
                        // Apply DMG compatibility mode if cgb_boot.bin requested it via KEY0
                        self.ppu.dmg_mode = (self.key0 & 0x04) != 0;
                    }
                }
            }
            0xFF51 => {
                if self.console_mode == ConsoleMode::Gbc {
                    self.hdma_src = (self.hdma_src & 0x00F0) | ((val as u16) << 8);
                }
            }
            0xFF52 => {
                if self.console_mode == ConsoleMode::Gbc {
                    self.hdma_src = (self.hdma_src & 0xFF00) | ((val & 0xF0) as u16);
                }
            }
            0xFF53 => {
                if self.console_mode == ConsoleMode::Gbc {
                    self.hdma_dst = 0x8000 | (self.hdma_dst & 0x00F0) | (((val & 0x1F) as u16) << 8);
                }
            }
            0xFF54 => {
                if self.console_mode == ConsoleMode::Gbc {
                    self.hdma_dst = 0x8000 | (self.hdma_dst & 0x1F00) | ((val & 0xF0) as u16);
                }
            }
            0xFF55 => {
                if self.console_mode == ConsoleMode::Gbc {
                    let len = val & 0x7F;
                    if (val & 0x80) == 0 {
                        if self.hdma_active {
                            // Cancel active HBlank DMA
                            self.hdma_active = false;
                            self.hdma_len = len;
                        } else {
                            // General Purpose DMA (instant copy)
                            let blocks = (len as usize) + 1;
                            for _ in 0..blocks {
                                self.copy_hdma_block();
                            }
                            self.hdma_len = 0x7F;
                        }
                    } else {
                        // Start HBlank DMA
                        self.hdma_len = len;
                        self.hdma_active = true;
                    }
                }
            }
            0xFF56 => {
                if self.console_mode == ConsoleMode::Gbc {
                    self.rp = val;
                }
            }
            0xFF70 => {
                if self.console_mode == ConsoleMode::Gbc {
                    let bank = (val & 0x07) as usize;
                    self.wram_bank = if bank == 0 { 1 } else { bank };
                }
            }
            0xFF72 => self.undoc_ff72 = val,
            0xFF73 => self.undoc_ff73 = val,
            0xFF74 => self.undoc_ff74 = val,
            0xFF75 => self.undoc_ff75 = val & 0x70,
            0xFF80..=0xFFFE => self.hram[(addr - 0xFF80) as usize] = val,
            0xFFFF => self.ie_reg = val,
            _ => {}
        }
    }

    pub fn copy_hdma_block(&mut self) {
        let mut src = self.hdma_src;
        let mut dst = self.hdma_dst;
        for _ in 0..16 {
            let b = self.read(src);
            if (0x8000..=0x9FFF).contains(&dst) {
                self.ppu.write_vram(dst, b);
            }
            src = src.wrapping_add(1);
            dst = 0x8000 | (dst.wrapping_add(1) & 0x1FFF);
        }
        self.hdma_src = src;
        self.hdma_dst = dst;
    }

    pub fn tick_hdma_hblank(&mut self) {
        if !self.hdma_active {
            return;
        }
        self.copy_hdma_block();
        if self.hdma_len == 0 {
            self.hdma_active = false;
            self.hdma_len = 0x7F;
        } else {
            self.hdma_len -= 1;
        }
    }

    pub fn tick(&mut self, cpu_tcycles: u32) {
        if self.timer.tick(cpu_tcycles) {
            self.if_reg |= IRQ_TIMER;
        }

        let tcycles_1x = if self.double_speed {
            cpu_tcycles / 2
        } else {
            cpu_tcycles
        };

        if tcycles_1x > 0 {
            let ppu_res = self.ppu.tick(tcycles_1x);
            if ppu_res.vblank_irq {
                self.if_reg |= IRQ_VBLANK;
            }
            if ppu_res.stat_irq {
                self.if_reg |= IRQ_STAT;
            }
            if ppu_res.entered_hblank && self.hdma_active {
                self.tick_hdma_hblank();
            }

            if self.serial.tick(tcycles_1x) {
                self.if_reg |= IRQ_SERIAL;
            }

            self.apu.tick(tcycles_1x);
            self.cart.tick_rtc(tcycles_1x);
        }
    }
}
