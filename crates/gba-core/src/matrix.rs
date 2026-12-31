/// Matrix Memory (3D Memory) 64 MiB cartridge mapper used by Majesco
/// Game Boy Advance Video feature-length movie cartridges (e.g., Shrek,
/// Shrek 2, Shark Tale, Shrek + Shark Tale).
///
/// Standard GBA cartridges only address 32 MiB (`0x0800_0000..=0x09FF_FFFF`).
/// Matrix Memory cartridges expose a command register block at ROM offset
/// `0x0080_0180` (`0x0880_0180..=0x0880_018F`) that dynamically remaps
/// 512-byte (`0x200`) sectors from the 64 MiB ROM into the visible window,
/// and a status word at offset `0x0000_0180` (`0x0800_0180`) where bit 12
/// (`0x1000`) indicates busy.

const SECTOR_SIZE: usize = 0x200; // 512 bytes
const ROM_WINDOW_MASK: usize = 0x01FF_FFFF; // 32 MiB GamePak window
const MATRIX_PHYS_MASK: usize = 0x03FF_FFFF; // 64 MiB backing ROM

pub const MATRIX_CMD_OFFSET: u32 = 0x0080_0180;
pub const MATRIX_STATUS_OFFSET: u32 = 0x0000_0180;

#[derive(Clone, Copy, Debug)]
struct MatrixRemap {
    vstart: usize,
    vend: usize,
    pstart: usize,
}

#[derive(Clone, Debug)]
pub struct MatrixMapper {
    pub active: bool,
    cmd: u32,
    paddr: u32,
    vaddr: u32,
    size: u32,
    remaps: Vec<MatrixRemap>,
    min_vaddr: usize,
    max_vaddr: usize,
    rom_len: usize,
    pub remap_count: u64,
}

impl MatrixMapper {
    pub fn new() -> Self {
        Self {
            active: false,
            cmd: 0,
            paddr: 0,
            vaddr: 0,
            size: 0,
            remaps: Vec::new(),
            min_vaddr: usize::MAX,
            max_vaddr: 0,
            rom_len: 0,
            remap_count: 0,
        }
    }

    pub fn configure(&mut self, rom_len: usize, enabled: bool) {
        self.rom_len = rom_len;
        self.active = enabled;
        self.reset();
    }

    pub fn reset(&mut self) {
        self.cmd = 0;
        self.paddr = 0;
        self.vaddr = 0;
        self.size = 0;
        self.remaps.clear();
        self.min_vaddr = usize::MAX;
        self.max_vaddr = 0;
        self.remap_count = 0;
        // On Matrix Memory 64 MiB cartridges, power-on maps the first 0x800-byte boot
        // loader block from physical offset 0x0000_0200 to 0x0800_1000 (header @ 0x0800_0100).
        if self.active && self.rom_len >= 0x0A00 {
            self.apply_remap(MatrixRemap {
                vstart: 0x0000_1000,
                vend: 0x0000_1800,
                pstart: 0x0000_0200,
            });
        }
    }

    #[inline]
    pub fn is_cmd_addr(addr: u32) -> bool {
        (addr & 0x01FF_FFF0) == MATRIX_CMD_OFFSET
    }

    #[inline]
    pub fn is_status_addr(&self, addr: u32) -> bool {
        self.active && (addr & 0x01FF_FFFC) == MATRIX_STATUS_OFFSET
    }

    /// Reads the Matrix status word at `0x0800_0180` (bit 12 = busy; 0 = ready).
    #[inline]
    pub fn read_status(&self) -> u32 {
        0
    }

    #[inline]
    pub fn overlaps(&self, off: usize, len: usize) -> bool {
        self.active && off < self.max_vaddr && off.saturating_add(len) > self.min_vaddr
    }

    /// Translates a 32 MiB GamePak offset into a backing ROM byte offset.
    #[inline]
    pub fn translate(&self, off: usize) -> usize {
        if !self.active || off < self.min_vaddr || off >= self.max_vaddr {
            return off;
        }
        // Search newest mappings first so later remaps override earlier ones.
        for m in self.remaps.iter().rev() {
            if off >= m.vstart && off < m.vend {
                return (m.pstart + (off - m.vstart)) & MATRIX_PHYS_MASK;
            }
        }
        off
    }

    pub fn write16(&mut self, addr: u32, val: u16) {
        if !self.active {
            return;
        }
        let reg = addr & 0x0F;
        let is_hi = (reg & 2) != 0;
        match reg & !3 {
            0x00 => {
                self.cmd = set_half(self.cmd, is_hi, val);
                if !is_hi {
                    self.execute_cmd();
                }
            }
            0x04 => self.paddr = set_half(self.paddr, is_hi, val),
            0x08 => self.vaddr = set_half(self.vaddr, is_hi, val),
            0x0C => self.size = set_half(self.size, is_hi, val),
            _ => {}
        }
    }

    pub fn write32(&mut self, addr: u32, val: u32) {
        if !self.active {
            return;
        }
        match addr & 0x0C {
            0x00 => {
                self.cmd = val;
                self.execute_cmd();
            }
            0x04 => self.paddr = val,
            0x08 => self.vaddr = val,
            0x0C => self.size = val,
            _ => {}
        }
    }

    fn execute_cmd(&mut self) {
        let op = self.cmd & 0xFF;
        // Command 0x01 / 0x11: remap `size` 512-byte sectors from `paddr` to `vaddr`.
        if op == 0x01 || op == 0x11 {
            let sectors = (self.size & 0xFFFF) as usize;
            let len = sectors.saturating_mul(SECTOR_SIZE);
            if len > 0 && self.rom_len > 0 {
                let vstart = (self.vaddr as usize) & ROM_WINDOW_MASK;
                let vend = vstart.saturating_add(len).min(ROM_WINDOW_MASK + 1);
                let pstart = (self.paddr as usize) & MATRIX_PHYS_MASK;
                if vend > vstart {
                    self.apply_remap(MatrixRemap {
                        vstart,
                        vend,
                        pstart,
                    });
                    self.remap_count += 1;
                }
            }
        }
        // Execution completes synchronously in emulation, so busy bit (12) is always clear.
        self.cmd = 0;
    }

    fn apply_remap(&mut self, next: MatrixRemap) {
        // Keep the mapping list compact by pruning or splitting any overlapped entries.
        let mut updated = Vec::with_capacity(self.remaps.len() + 1);
        for m in self.remaps.drain(..) {
            if m.vend <= next.vstart || m.vstart >= next.vend {
                updated.push(m);
            } else {
                if m.vstart < next.vstart {
                    updated.push(MatrixRemap {
                        vstart: m.vstart,
                        vend: next.vstart,
                        pstart: m.pstart,
                    });
                }
                if m.vend > next.vend {
                    let delta = next.vend - m.vstart;
                    updated.push(MatrixRemap {
                        vstart: next.vend,
                        vend: m.vend,
                        pstart: (m.pstart + delta) & MATRIX_PHYS_MASK,
                    });
                }
            }
        }
        updated.push(next);
        // Bound worst-case growth for long playback sessions.
        if updated.len() > 64 {
            let drain = updated.len() - 64;
            updated.drain(0..drain);
        }
        let mut min_v = usize::MAX;
        let mut max_v = 0usize;
        for m in &updated {
            if m.vstart < min_v { min_v = m.vstart; }
            if m.vend > max_v { max_v = m.vend; }
        }
        self.min_vaddr = min_v;
        self.max_vaddr = max_v;
        self.remaps = updated;
    }
}

#[inline]
fn set_half(orig: u32, is_hi: bool, val: u16) -> u32 {
    if is_hi {
        (orig & 0x0000_FFFF) | ((val as u32) << 16)
    } else {
        (orig & 0xFFFF_0000) | (val as u32)
    }
}
