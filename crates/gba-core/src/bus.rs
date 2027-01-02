/// GBA 32-bit Memory Bus, I/O register dispatch, BIOS read protection, DMA execution,
/// and peripheral ticking.

use crate::apu::GbaApu;
use crate::bios::GbaRomHeader;
use crate::dma::DmaController;
use crate::matrix::MatrixMapper;
use crate::ppu::GbaPpu;
use crate::rfu::RfuAdapter;
use crate::save::SaveMemory;
use crate::timer::Timers;

pub const IRQ_GAMEPAK: u16 = 1 << 13;

pub struct GbaBus {
    pub bios: Vec<u8>,
    pub last_bios_fetch: u32,
    pub ewram: Vec<u8>,   // 256 KiB
    pub iwram: Vec<u8>,   // 32 KiB
    pub rom: Vec<u8>,     // Up to 32 MiB
    pub rom_header: Option<GbaRomHeader>,
    pub save: SaveMemory,
    pub ppu: GbaPpu,
    pub apu: GbaApu,
    pub dma: DmaController,
    pub timers: Timers,

    // Keypad: active-low (0 = pressed, 1 = released), bits 0..9:
    // 0:A, 1:B, 2:Select, 3:Start, 4:Right, 5:Left, 6:Up, 7:Down, 8:R, 9:L
    pub keyinput: u16,
    pub keycnt: u16,

    // Interrupts & system control
    pub ie: u16,
    pub if_reg: u16,
    pub ime: u16,
    pub waitcnt: u16,
    pub postflg: u8,
    pub halted: bool,
    pub memcnt: u32, // 0x04000800 (internal memory control)

    // Serial / SIO + AGB-015 RFU Wireless Adapter (Pokémon LAN battle & trade)
    pub siocnt: u16,
    pub rcnt: u16,
    pub siomlt_send: u16,
    pub siomult: [u16; 4],
    pub rfu: RfuAdapter,

    // Matrix Memory 64 MiB mapper (experimental GBA Video support)
    pub matrix: MatrixMapper,

    // Optional staged Nintendo Card e-Reader dotcode strip (`.raw` / `.bin`, GBA only)
    pub ereader_card: Option<Vec<u8>>,

    // Tracks whether CPU PC is currently inside BIOS (< 0x4000) for read protection
    pub pc_in_bios: bool,
    // Tracks whether CPU is executing in ROM (>= 0x08000000)
    pub bios_finished: bool,
    // Accumulated DMA stall cycles charged back to CPU/PPU scheduler
    pub dma_cycles: u32,
}

impl GbaBus {
    pub fn new(bios: Vec<u8>) -> Self {
        Self {
            bios,
            last_bios_fetch: 0xE129_F000, // Known post-boot opcode default
            ewram: vec![0; 0x40000],
            iwram: vec![0; 0x8000],
            rom: Vec::new(),
            rom_header: None,
            save: SaveMemory::new(crate::save::SaveType::None),
            ppu: GbaPpu::new(),
            apu: GbaApu::new(),
            dma: DmaController::new(),
            timers: Timers::new(),
            keyinput: 0x03FF,
            keycnt: 0,
            ie: 0,
            if_reg: 0,
            ime: 0,
            waitcnt: 0,
            postflg: 0,
            halted: false,
            memcnt: 0x0D00_0020,
            siocnt: 0,
            rcnt: 0x8000,
            siomlt_send: 0,
            siomult: [0xFFFF; 4],
            rfu: RfuAdapter::new(),
            matrix: MatrixMapper::new(),
            ereader_card: None,
            pc_in_bios: true,
            bios_finished: false,
            dma_cycles: 0,
        }
    }

    pub fn load_rom(&mut self, rom: Vec<u8>) -> Result<GbaRomHeader, String> {
        let header = GbaRomHeader::parse(&rom)?;
        self.save = if header.is_gba_video {
            SaveMemory::new(crate::save::SaveType::None)
        } else {
            SaveMemory::detect(&rom)
        };
        self.matrix.configure(rom.len(), header.uses_matrix_mapper);
        if !header.is_ereader {
            self.ereader_card = None;
        }
        self.rom = rom;
        self.rom_header = Some(header.clone());
        Ok(header)
    }

    pub fn reset(&mut self) {
        self.ewram.fill(0);
        self.iwram.fill(0);
        self.ppu.reset();
        self.apu.reset();
        self.dma.reset();
        self.timers.reset();
        self.matrix.reset();
        self.ie = 0;
        self.if_reg = 0;
        self.ime = 0;
        self.waitcnt = 0;
        self.postflg = 0;
        self.halted = false;
        self.siocnt = 0;
        self.rcnt = 0x8000;
        self.siomlt_send = 0;
        self.siomult = [0xFFFF; 4];
        self.rfu.reset_sio();
        self.pc_in_bios = true;
        self.bios_finished = false;
        self.dma_cycles = 0;
        self.last_bios_fetch = 0xE129_F000;
    }

    pub fn set_buttons_mask(&mut self, pressed_mask: u16) {
        // pressed_mask: 1 = pressed; KEYINPUT is active-low (0 = pressed)
        let prev = self.keyinput;
        self.keyinput = (!pressed_mask) & 0x03FF;
        if self.keyinput != prev && (self.keycnt & 0x4000) != 0 {
            let wanted = self.keycnt & 0x03FF;
            let pressed = !self.keyinput & 0x03FF;
            let hit = if (self.keycnt & 0x8000) != 0 {
                (pressed & wanted) == wanted
            } else {
                (pressed & wanted) != 0
            };
            if hit {
                self.if_reg |= 1 << 12; // Keypad IRQ
                self.halted = false;
            }
        }
    }

    #[inline]
    pub fn irq_pending(&self) -> bool {
        (self.ime & 1) != 0 && (self.ie & self.if_reg) != 0
    }

    #[inline]
    pub fn tick(&mut self, cycles: u32) {
        let ppu_res = self.ppu.tick(cycles);
        if ppu_res.irq_mask != 0 {
            self.if_reg |= ppu_res.irq_mask;
        }
        if ppu_res.entered_vblank {
            self.run_dma_timing(1);
        }
        if ppu_res.entered_hblank {
            self.run_dma_timing(2);
        }

        let tmr_res = self.timers.tick(cycles);
        if tmr_res.irq_mask != 0 {
            self.if_reg |= tmr_res.irq_mask;
        }

        if tmr_res.overflow_count[0] > 0 || tmr_res.overflow_count[1] > 0 {
            let (req_a, req_b) = self.apu.on_timer_overflows(tmr_res.overflow_count);
            if req_a {
                self.run_sound_fifo_dma(1, 0x0400_00A0);
            }
            if req_b {
                self.run_sound_fifo_dma(2, 0x0400_00A4);
            }
        }

        self.apu.tick(cycles);

        if (self.ie & self.if_reg) != 0 {
            self.halted = false;
        }
    }

    #[inline]
    pub fn read8(&mut self, addr: u32) -> u8 {
        let region = addr >> 24;
        match region {
            0x00 => {
                if addr < 0x4000 {
                    if self.pc_in_bios {
                        self.bios[addr as usize]
                    } else {
                        ((self.last_bios_fetch >> ((addr & 3) * 8)) & 0xFF) as u8
                    }
                } else {
                    0
                }
            }
            0x02 => self.ewram[(addr & 0x3FFFF) as usize],
            0x03 => self.iwram[(addr & 0x7FFF) as usize],
            0x04 => self.read_io8(addr & 0xFFFFFF),
            0x05 => self.ppu.palette[(addr & 0x3FF) as usize],
            0x06 => self.ppu.vram[crate::ppu::GbaPpu::vram_mirror(addr as usize)],
            0x07 => self.ppu.oam[(addr & 0x3FF) as usize],
            0x08..=0x0C => {
                if self.matrix.is_status_addr(addr) {
                    return ((self.matrix.read_status() >> ((addr & 3) * 8)) & 0xFF) as u8;
                }
                let off = self.matrix.translate((addr & 0x01FF_FFFF) as usize);
                if off < self.rom.len() { self.rom[off] } else { ((addr >> 1) & 0xFF) as u8 }
            }
            0x0D => {
                if self.save.save_type == crate::save::SaveType::Eeprom {
                    self.save.eeprom_read_bit() as u8
                } else {
                    let off = self.matrix.translate((addr & 0x01FF_FFFF) as usize);
                    if off < self.rom.len() { self.rom[off] } else { 0 }
                }
            }
            0x0E..=0x0F => self.save.read_byte(addr),
            _ => 0,
        }
    }

    #[inline]
    pub fn read16(&mut self, addr: u32) -> u16 {
        let aligned = addr & !1;
        let region = aligned >> 24;
        match region {
            0x00 => {
                if aligned < 0x4000 {
                    if self.pc_in_bios {
                        let a = aligned as usize;
                        u16::from_le_bytes([self.bios[a], self.bios[a + 1]])
                    } else {
                        ((self.last_bios_fetch >> ((aligned & 2) * 8)) & 0xFFFF) as u16
                    }
                } else {
                    0
                }
            }
            0x02 => {
                let a = (aligned & 0x3FFFF) as usize;
                u16::from_le_bytes([self.ewram[a], self.ewram[a + 1]])
            }
            0x03 => {
                let a = (aligned & 0x7FFF) as usize;
                u16::from_le_bytes([self.iwram[a], self.iwram[a + 1]])
            }
            0x04 => self.read_io16(aligned & 0xFFFFFF),
            0x05 => {
                let a = (aligned & 0x3FF) as usize;
                u16::from_le_bytes([self.ppu.palette[a], self.ppu.palette[a + 1]])
            }
            0x06 => {
                let a = crate::ppu::GbaPpu::vram_mirror(aligned as usize);
                u16::from_le_bytes([self.ppu.vram[a], self.ppu.vram[a + 1]])
            }
            0x07 => {
                let a = (aligned & 0x3FF) as usize;
                u16::from_le_bytes([self.ppu.oam[a], self.ppu.oam[a + 1]])
            }
            0x08..=0x0C => {
                if self.matrix.is_status_addr(aligned) {
                    return ((self.matrix.read_status() >> ((aligned & 2) * 8)) & 0xFFFF) as u16;
                }
                let off = self.matrix.translate((aligned & 0x01FF_FFFF) as usize);
                if off + 1 < self.rom.len() {
                    u16::from_le_bytes([self.rom[off], self.rom[off + 1]])
                } else {
                    ((aligned >> 1) & 0xFFFF) as u16
                }
            }
            0x0D => {
                if self.save.save_type == crate::save::SaveType::Eeprom
                    && (self.rom.len() <= 0x0100_0000 || aligned >= 0x0DFF_FF00)
                {
                    self.save.eeprom_read_bit()
                } else {
                    let off = self.matrix.translate((aligned & 0x01FF_FFFF) as usize);
                    if off + 1 < self.rom.len() {
                        u16::from_le_bytes([self.rom[off], self.rom[off + 1]])
                    } else {
                        ((aligned >> 1) & 0xFFFF) as u16
                    }
                }
            }
            0x0E..=0x0F => {
                let b = self.save.read_byte(addr) as u16;
                b | (b << 8)
            }
            _ => 0,
        }
    }

    #[inline]
    pub fn read32(&mut self, addr: u32) -> u32 {
        let aligned = addr & !3;
        let region = aligned >> 24;
        match region {
            0x00 => {
                if aligned < 0x4000 {
                    if self.pc_in_bios {
                        let a = aligned as usize;
                        u32::from_le_bytes([
                            self.bios[a],
                            self.bios[a + 1],
                            self.bios[a + 2],
                            self.bios[a + 3],
                        ])
                    } else {
                        self.last_bios_fetch
                    }
                } else {
                    0
                }
            }
            0x02 => {
                let a = (aligned & 0x3FFFF) as usize;
                u32::from_le_bytes([
                    self.ewram[a], self.ewram[a + 1], self.ewram[a + 2], self.ewram[a + 3],
                ])
            }
            0x03 => {
                let a = (aligned & 0x7FFF) as usize;
                u32::from_le_bytes([
                    self.iwram[a], self.iwram[a + 1], self.iwram[a + 2], self.iwram[a + 3],
                ])
            }
            0x04 => {
                let off = aligned & 0xFFFFFF;
                let lo = self.read_io16(off) as u32;
                let hi = self.read_io16(off + 2) as u32;
                lo | (hi << 16)
            }
            0x05 => {
                let a = (aligned & 0x3FF) as usize;
                u32::from_le_bytes([
                    self.ppu.palette[a],
                    self.ppu.palette[a + 1],
                    self.ppu.palette[a + 2],
                    self.ppu.palette[a + 3],
                ])
            }
            0x06 => {
                let a = crate::ppu::GbaPpu::vram_mirror(aligned as usize);
                u32::from_le_bytes([
                    self.ppu.vram[a],
                    self.ppu.vram[a + 1],
                    self.ppu.vram[a + 2],
                    self.ppu.vram[a + 3],
                ])
            }
            0x07 => {
                let a = (aligned & 0x3FF) as usize;
                u32::from_le_bytes([
                    self.ppu.oam[a],
                    self.ppu.oam[a + 1],
                    self.ppu.oam[a + 2],
                    self.ppu.oam[a + 3],
                ])
            }
            0x08..=0x0D => {
                if self.matrix.is_status_addr(aligned) {
                    return self.matrix.read_status();
                }
                let off = self.matrix.translate((aligned & 0x01FF_FFFF) as usize);
                if off + 3 < self.rom.len() {
                    u32::from_le_bytes([
                        self.rom[off], self.rom[off + 1], self.rom[off + 2], self.rom[off + 3],
                    ])
                } else {
                    let lo = ((aligned >> 1) & 0xFFFF) as u32;
                    let hi = (((aligned + 2) >> 1) & 0xFFFF) as u32;
                    lo | (hi << 16)
                }
            }
            0x0E..=0x0F => {
                let b = self.save.read_byte(addr) as u32;
                b * 0x0101_0101
            }
            _ => 0,
        }
    }

    #[inline]
    pub fn write8(&mut self, addr: u32, val: u8) {
        let region = addr >> 24;
        match region {
            0x02 => self.ewram[(addr & 0x3FFFF) as usize] = val,
            0x03 => self.iwram[(addr & 0x7FFF) as usize] = val,
            0x04 => self.write_io8(addr & 0xFFFFFF, val),
            0x05 => {
                // 8-bit writes to Palette RAM mirror byte to both halves of halfword
                let a = (addr & 0x3FE) as usize;
                self.ppu.palette[a] = val;
                self.ppu.palette[a + 1] = val;
            }
            0x06 => {
                // 8-bit writes to BG VRAM mirror to both halves (OBJ VRAM ignores 8-bit writes)
                let a = crate::ppu::GbaPpu::vram_mirror(addr as usize) & !1;
                let obj_limit = if (self.ppu.dispcnt & 7) >= 3 { 0x14000 } else { 0x10000 };
                if a < obj_limit {
                    self.ppu.vram[a] = val;
                    self.ppu.vram[a + 1] = val;
                }
            }
            0x07 => {} // OAM ignores 8-bit writes
            0x0E..=0x0F => self.save.write_byte(addr, val),
            _ => {}
        }
    }

    #[inline]
    pub fn write16(&mut self, addr: u32, val: u16) {
        let aligned = addr & !1;
        let region = aligned >> 24;
        let bytes = val.to_le_bytes();
        match region {
            0x02 => {
                let a = (aligned & 0x3FFFF) as usize;
                self.ewram[a] = bytes[0];
                self.ewram[a + 1] = bytes[1];
            }
            0x03 => {
                let a = (aligned & 0x7FFF) as usize;
                self.iwram[a] = bytes[0];
                self.iwram[a + 1] = bytes[1];
            }
            0x04 => self.write_io16(aligned & 0xFFFFFF, val),
            0x05 => {
                let a = (aligned & 0x3FF) as usize;
                self.ppu.palette[a] = bytes[0];
                self.ppu.palette[a + 1] = bytes[1];
            }
            0x06 => {
                let a = crate::ppu::GbaPpu::vram_mirror(aligned as usize);
                self.ppu.vram[a] = bytes[0];
                self.ppu.vram[a + 1] = bytes[1];
            }
            0x07 => {
                let a = (aligned & 0x3FF) as usize;
                self.ppu.oam[a] = bytes[0];
                self.ppu.oam[a + 1] = bytes[1];
            }
            0x08..=0x09 => {
                if self.matrix.active && MatrixMapper::is_cmd_addr(aligned) {
                    self.matrix.write16(aligned, val);
                }
            }
            0x0D => {
                if self.save.save_type == crate::save::SaveType::Eeprom {
                    self.save.eeprom_write_bit(val, 0);
                }
            }
            0x0E..=0x0F => self.save.write_byte(addr, val as u8),
            _ => {}
        }
    }

    #[inline]
    pub fn write32(&mut self, addr: u32, val: u32) {
        let aligned = addr & !3;
        let region = aligned >> 24;
        let bytes = val.to_le_bytes();
        match region {
            0x02 => {
                let a = (aligned & 0x3FFFF) as usize;
                self.ewram[a..a + 4].copy_from_slice(&bytes);
            }
            0x03 => {
                let a = (aligned & 0x7FFF) as usize;
                self.iwram[a..a + 4].copy_from_slice(&bytes);
            }
            0x04 => {
                let off = aligned & 0xFFFFFF;
                if off == 0x0A0 {
                    for b in bytes { self.apu.fifo_a.push_byte(b); }
                    return;
                }
                if off == 0x0A4 {
                    for b in bytes { self.apu.fifo_b.push_byte(b); }
                    return;
                }
                self.write_io16(off, val as u16);
                self.write_io16(off + 2, (val >> 16) as u16);
            }
            0x05 => {
                let a = (aligned & 0x3FF) as usize;
                self.ppu.palette[a..a + 4].copy_from_slice(&bytes);
            }
            0x06 => {
                let a = crate::ppu::GbaPpu::vram_mirror(aligned as usize);
                self.ppu.vram[a..a + 4].copy_from_slice(&bytes);
            }
            0x07 => {
                let a = (aligned & 0x3FF) as usize;
                self.ppu.oam[a..a + 4].copy_from_slice(&bytes);
            }
            0x08..=0x09 => {
                if self.matrix.active && MatrixMapper::is_cmd_addr(aligned) {
                    self.matrix.write32(aligned, val);
                }
            }
            0x0E..=0x0F => self.save.write_byte(addr, val as u8),
            _ => {}
        }
    }

    fn read_io8(&self, offset: u32) -> u8 {
        if offset == 0x300 {
            return self.postflg;
        }
        if offset == 0x301 {
            return 0;
        }
        if (0x060..=0x0A7).contains(&offset) {
            return self.apu.read_byte(offset);
        }
        let hw = self.read_io16(offset & !1);
        if (offset & 1) == 0 { hw as u8 } else { (hw >> 8) as u8 }
    }

    fn read_io16(&self, offset: u32) -> u16 {
        match offset {
            0x000..=0x05F => self.ppu.read_io_halfword(offset),
            0x060..=0x0A7 => {
                let lo = self.apu.read_byte(offset) as u16;
                let hi = self.apu.read_byte(offset + 1) as u16;
                lo | (hi << 8)
            }
            0x0B0..=0x0DF => self.dma.read_halfword(offset),
            0x100..=0x10F => self.timers.read_halfword(offset),
            0x120 => {
                if self.rfu.is_enabled() { self.rfu.sio_rx as u16 } else { self.siomult[0] }
            }
            0x122 => {
                if self.rfu.is_enabled() { (self.rfu.sio_rx >> 16) as u16 } else { self.siomult[1] }
            }
            0x124 => self.siomult[2],
            0x126 => self.siomult[3],
            0x128 => self.siocnt,
            0x12A => self.siomlt_send,
            0x130 => self.keyinput,
            0x132 => self.keycnt,
            0x134 => self.rcnt,
            0x200 => self.ie,
            0x202 => self.if_reg,
            0x204 => self.waitcnt,
            0x208 => self.ime,
            0x300 => self.postflg as u16,
            0x800 => self.memcnt as u16,
            0x802 => (self.memcnt >> 16) as u16,
            _ => 0,
        }
    }

    fn write_io8(&mut self, offset: u32, val: u8) {
        if offset == 0x300 {
            self.postflg = val & 1;
            return;
        }
        if offset == 0x301 {
            // HALTCNT: bit 7 == 0 -> Halt, bit 7 == 1 -> Stop
            self.halted = true;
            return;
        }
        if (0x060..=0x0A7).contains(&offset) {
            self.apu.write_byte(offset, val);
            return;
        }
        if offset <= 0x05F {
            self.ppu.write_io_byte(offset, val);
            return;
        }
        let aligned = offset & !1;
        let cur = self.read_io16(aligned);
        let next = if (offset & 1) == 0 {
            (cur & 0xFF00) | val as u16
        } else {
            (cur & 0x00FF) | ((val as u16) << 8)
        };
        if offset == 0x202 {
            self.if_reg &= !(val as u16);
        } else if offset == 0x203 {
            self.if_reg &= !((val as u16) << 8);
        } else {
            self.write_io16(aligned, next);
        }
    }

    fn write_io16(&mut self, offset: u32, val: u16) {
        match offset {
            0x000..=0x05F => self.ppu.write_io_halfword(offset, val),
            0x060..=0x0A7 => {
                self.apu.write_byte(offset, val as u8);
                self.apu.write_byte(offset + 1, (val >> 8) as u8);
            }
            0x0B0..=0x0DF => {
                if let Some(ch_idx) = self.dma.write_halfword(offset, val) {
                    self.execute_dma(ch_idx);
                }
            }
            0x100..=0x10F => self.timers.write_halfword(offset, val),
            0x120 => self.siomult[0] = val,
            0x122 => self.siomult[1] = val,
            0x128 => {
                let normal_32bit = (self.rcnt & 0x8000) == 0 && (val & 0x1000) != 0 && (val & 0x2000) == 0;
                if self.rfu.is_enabled() && normal_32bit && (val & 0x0080) != 0 {
                    let tx = (self.siomult[0] as u32) | ((self.siomult[1] as u32) << 16);
                    let rx = self.rfu.transfer32(tx);
                    self.siomult[0] = rx as u16;
                    self.siomult[1] = (rx >> 16) as u16;
                    self.siocnt = val & !0x0080;
                    if (val & 0x4000) != 0 {
                        self.if_reg |= 1 << 7; // Serial IRQ
                    }
                } else {
                    // Keep bit 7 (start) cleared so SIO transfers don't hang when no link cable is attached
                    self.siocnt = val & !0x0080;
                    if (val & 0x0080) != 0 && (val & 0x4000) != 0 {
                        self.if_reg |= 1 << 7; // Serial IRQ
                    }
                }
            }
            0x12A => self.siomlt_send = val,
            0x132 => self.keycnt = val,
            0x134 => {
                self.rcnt = val;
                if self.rfu.is_enabled() && (val & 0x8000) != 0 {
                    self.rfu.reset_sio();
                }
            }
            0x200 => self.ie = val & 0x3FFF,
            0x202 => self.if_reg &= !val, // Write 1 to clear
            0x204 => self.waitcnt = val,
            0x208 => self.ime = val & 1,
            0x300 => {
                self.postflg = (val & 1) as u8;
            }
            0x800 => self.memcnt = (self.memcnt & 0xFFFF_0000) | val as u32,
            0x802 => self.memcnt = (self.memcnt & 0x0000_FFFF) | ((val as u32) << 16),
            _ => {}
        }
    }

    fn run_dma_timing(&mut self, timing: u16) {
        for ch_idx in 0..4 {
            let ch = self.dma.channels[ch_idx];
            if ch.enabled() && ch.timing() == timing {
                self.execute_dma(ch_idx);
            }
        }
    }

    fn run_sound_fifo_dma(&mut self, ch_idx: usize, fifo_addr: u32) {
        let ch = self.dma.channels[ch_idx];
        if !ch.enabled() || ch.timing() != 3 || (ch.dad & !3) != fifo_addr {
            return;
        }
        let mut src = ch.int_sad & !3;
        for _ in 0..4 {
            let word = self.read32(src);
            self.write32(fifo_addr, word);
            src = match ch.src_adj() {
                0 => src.wrapping_add(4),
                1 => src.wrapping_sub(4),
                _ => src,
            };
        }
        self.dma.channels[ch_idx].int_sad = src;
        if ch.irq_enabled() {
            self.if_reg |= 1 << (8 + ch_idx);
        }
    }

    fn execute_dma(&mut self, ch_idx: usize) {
        let ch = self.dma.channels[ch_idx];
        let is_32 = ch.is_32bit();
        let step: i32 = if is_32 { 4 } else { 2 };
        let align = if is_32 { !3u32 } else { !1u32 };

        let mut src = ch.int_sad & align;
        let mut dst = ch.int_dad & align;
        let count = ch.int_count;

        let src_delta: i32 = match ch.src_adj() {
            0 => step,
            1 => -step,
            _ => 0,
        };
        let dst_delta: i32 = match ch.dst_adj() {
            0 | 3 => step,
            1 => -step,
            _ => 0,
        };

        // EEPROM write detection on DMA3 targeting 0x0Dxxxxxx
        if ch_idx == 3 && !is_32 && (dst >> 24) == 0x0D
            && self.save.save_type == crate::save::SaveType::Eeprom
        {
            for _ in 0..count {
                let v = self.read16(src);
                self.save.eeprom_write_bit(v, count);
                src = src.wrapping_add(src_delta as u32);
            }
        } else if src_delta == step && dst_delta == step && self.try_bulk_dma(src, dst, count, is_32) {
            let total_bytes = count.wrapping_mul(step as u32);
            src = src.wrapping_add(total_bytes);
            dst = dst.wrapping_add(total_bytes);
        } else if is_32 {
            for _ in 0..count {
                let v = self.read32(src);
                self.write32(dst, v);
                src = src.wrapping_add(src_delta as u32);
                dst = dst.wrapping_add(dst_delta as u32);
            }
        } else {
            for _ in 0..count {
                let v = self.read16(src);
                self.write16(dst, v);
                src = src.wrapping_add(src_delta as u32);
                dst = dst.wrapping_add(dst_delta as u32);
            }
        }
        // Approximate real GBA DMA bus cycles (2 + N * (src_ws + dst_ws), clamped for safety)
        let per_unit = if is_32 { 4u32 } else { 2u32 };
        let stall = (2 + count.saturating_mul(per_unit)).min(180_000);
        self.dma_cycles = self.dma_cycles.saturating_add(stall);

        let ch_mut = &mut self.dma.channels[ch_idx];
        ch_mut.int_sad = src;
        if ch.dst_adj() == 3 {
            ch_mut.int_dad = ch.dad;
        } else {
            ch_mut.int_dad = dst;
        }

        if ch.repeat() && ch.timing() != 0 {
            let max_cnt = if ch_idx == 3 { 0x10000u32 } else { 0x4000u32 };
            ch_mut.int_count = if ch.count == 0 { max_cnt } else { ch.count as u32 };
        } else {
            ch_mut.control &= !0x8000;
        }

        if ch.irq_enabled() {
            self.if_reg |= 1 << (8 + ch_idx);
        }
    }

    /// Fast contiguous bulk DMA copy for common EWRAM/IWRAM/ROM -> EWRAM/IWRAM/VRAM transfers
    /// (avoids tens of thousands of per-word bus match dispatches per GBA Video frame).
    fn try_bulk_dma(&mut self, src: u32, dst: u32, count: u32, is_32: bool) -> bool {
        let len = (count as usize) * if is_32 { 4 } else { 2 };
        if len == 0 {
            return true;
        }
        let sreg = src >> 24;
        let dreg = dst >> 24;
        // Skip fast path if source is inside an active Matrix Memory remapped window
        // or destination is anything outside contiguous RAM/VRAM.
        let src_slice_bounds: Option<(u8, usize)> = match sreg {
            0x02 => {
                let off = (src & 0x3FFFF) as usize;
                if off + len <= self.ewram.len() { Some((2, off)) } else { None }
            }
            0x03 => {
                let off = (src & 0x7FFF) as usize;
                if off + len <= self.iwram.len() { Some((3, off)) } else { None }
            }
            0x08..=0x0C => {
                let off = (src & 0x01FF_FFFF) as usize;
                if !self.matrix.overlaps(off, len) && off + len <= self.rom.len() {
                    Some((8, off))
                } else {
                    None
                }
            }
            _ => None,
        };
        let Some((sk, soff)) = src_slice_bounds else {
            return false;
        };
        match dreg {
            0x02 => {
                let doff = (dst & 0x3FFFF) as usize;
                if doff + len > self.ewram.len() || sk == 2 { return false; }
                let s = match sk {
                    3 => &self.iwram[soff..soff + len],
                    _ => &self.rom[soff..soff + len],
                };
                self.ewram[doff..doff + len].copy_from_slice(s);
                true
            }
            0x03 => {
                let doff = (dst & 0x7FFF) as usize;
                if doff + len > self.iwram.len() || sk == 3 { return false; }
                let s = match sk {
                    2 => &self.ewram[soff..soff + len],
                    _ => &self.rom[soff..soff + len],
                };
                self.iwram[doff..doff + len].copy_from_slice(s);
                true
            }
            0x06 => {
                let doff = crate::ppu::GbaPpu::vram_mirror(dst as usize);
                if doff + len > self.ppu.vram.len() { return false; }
                let s = match sk {
                    2 => &self.ewram[soff..soff + len],
                    3 => &self.iwram[soff..soff + len],
                    _ => &self.rom[soff..soff + len],
                };
                self.ppu.vram[doff..doff + len].copy_from_slice(s);
                true
            }
            _ => false,
        }
    }
}
