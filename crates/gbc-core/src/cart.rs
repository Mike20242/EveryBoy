/// Cartridge header parser and Memory Bank Controllers (MBC0, MBC1, MBC2, MBC3+RTC, MBC5).

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MbcType {
    None,
    Mbc1,
    Mbc2,
    Mbc3,
    Mbc5,
}

#[derive(Clone, Debug)]
pub struct Cartridge {
    rom: Vec<u8>,
    ram: Vec<u8>,
    mbc: MbcType,
    has_battery: bool,
    has_rtc: bool,

    // Banking state
    ram_enabled: bool,
    rom_bank: usize,
    ram_bank: usize,
    mbc1_mode: u8,
    mbc1_high_bits: usize,

    // MBC3 RTC state (seconds, minutes, hours, day_low, day_high)
    rtc_regs: [u8; 5],
    rtc_latched: [u8; 5],
    rtc_latch_state: u8,
    rtc_cycles: u64,

    // Metadata
    pub title: String,
    pub cgb_flag: u8,
    pub ram_dirty: bool,
}

impl Cartridge {
    pub fn empty() -> Self {
        Self {
            rom: vec![0xFF; 0x8000],
            ram: Vec::new(),
            mbc: MbcType::None,
            has_battery: false,
            has_rtc: false,
            ram_enabled: false,
            rom_bank: 1,
            ram_bank: 0,
            mbc1_mode: 0,
            mbc1_high_bits: 0,
            rtc_regs: [0; 5],
            rtc_latched: [0; 5],
            rtc_latch_state: 0xFF,
            rtc_cycles: 0,
            title: String::new(),
            cgb_flag: 0,
            ram_dirty: false,
        }
    }

    pub fn from_bytes(mut rom: Vec<u8>) -> Result<Self, String> {
        if rom.len() < 0x0150 {
            return Err("ROM file is too small (must be at least 336 bytes)".to_string());
        }
        // Pad to at least 32 KiB
        if rom.len() < 0x8000 {
            rom.resize(0x8000, 0xFF);
        }

        let cart_type = rom[0x0147];
        let (mbc, has_battery, has_rtc) = match cart_type {
            0x00 => (MbcType::None, false, false),
            0x08 => (MbcType::None, false, false),
            0x09 => (MbcType::None, true, false),
            0x01..=0x02 => (MbcType::Mbc1, false, false),
            0x03 => (MbcType::Mbc1, true, false),
            0x05 => (MbcType::Mbc2, false, false),
            0x06 => (MbcType::Mbc2, true, false),
            0x0F => (MbcType::Mbc3, true, true),
            0x10 => (MbcType::Mbc3, true, true),
            0x11..=0x12 => (MbcType::Mbc3, false, false),
            0x13 => (MbcType::Mbc3, true, false),
            0x19..=0x1A | 0x1C..=0x1D => (MbcType::Mbc5, false, false),
            0x1B | 0x1E => (MbcType::Mbc5, true, false),
            other => {
                return Err(format!("Unsupported cartridge mapper type: 0x{other:02X}"));
            }
        };

        let ram_size_code = rom[0x0149];
        let ram_size = if mbc == MbcType::Mbc2 {
            512
        } else {
            match ram_size_code {
                0x00 => 0,
                0x01 => 0x800,   // 2 KiB
                0x02 => 0x2000,  // 8 KiB
                0x03 => 0x8000,  // 32 KiB
                0x04 => 0x20000, // 128 KiB
                0x05 => 0x10000, // 64 KiB
                _ => {
                    if mbc == MbcType::Mbc5 {
                        0x20000
                    } else if has_battery {
                        0x8000
                    } else {
                        0
                    }
                }
            }
        };

        let cgb_flag = rom[0x0143];
        let title_end = if cgb_flag & 0x80 != 0 { 0x0143 } else { 0x0144 };
        let title_bytes = &rom[0x0134..title_end];
        let title = title_bytes
            .iter()
            .take_while(|&&b| b != 0)
            .map(|&b| if b.is_ascii_graphic() || b == b' ' { b as char } else { ' ' })
            .collect::<String>()
            .trim()
            .to_string();

        Ok(Self {
            rom,
            ram: vec![0; ram_size],
            mbc,
            has_battery,
            has_rtc,
            ram_enabled: false,
            rom_bank: 1,
            ram_bank: 0,
            mbc1_mode: 0,
            mbc1_high_bits: 0,
            rtc_regs: [0; 5],
            rtc_latched: [0; 5],
            rtc_latch_state: 0xFF,
            rtc_cycles: 0,
            title,
            cgb_flag,
            ram_dirty: false,
        })
    }

    pub fn is_cgb_compatible(&self) -> bool {
        (self.cgb_flag & 0x80) != 0
    }

    pub fn has_battery(&self) -> bool {
        self.has_battery
    }

    pub fn rom_bank_count(&self) -> usize {
        (self.rom.len() / 0x4000).max(1)
    }

    pub fn tick_rtc(&mut self, tcycles_1x: u32) {
        if !self.has_rtc || (self.rtc_regs[4] & 0x40) != 0 {
            return;
        }
        self.rtc_cycles += tcycles_1x as u64;
        const CYCLES_PER_SEC: u64 = 4_194_304;
        while self.rtc_cycles >= CYCLES_PER_SEC {
            self.rtc_cycles -= CYCLES_PER_SEC;
            self.rtc_regs[0] = (self.rtc_regs[0] + 1) & 0x3F;
            if self.rtc_regs[0] >= 60 {
                self.rtc_regs[0] = 0;
                self.rtc_regs[1] = (self.rtc_regs[1] + 1) & 0x3F;
                if self.rtc_regs[1] >= 60 {
                    self.rtc_regs[1] = 0;
                    self.rtc_regs[2] = (self.rtc_regs[2] + 1) & 0x1F;
                    if self.rtc_regs[2] >= 24 {
                        self.rtc_regs[2] = 0;
                        let mut days = self.rtc_regs[3] as u16 | (((self.rtc_regs[4] & 1) as u16) << 8);
                        days += 1;
                        if days >= 512 {
                            days = 0;
                            self.rtc_regs[4] |= 0x80; // Day carry
                        }
                        self.rtc_regs[3] = (days & 0xFF) as u8;
                        self.rtc_regs[4] = (self.rtc_regs[4] & 0xFE) | (((days >> 8) & 1) as u8);
                    }
                }
            }
        }
    }

    pub fn read_rom(&self, addr: u16) -> u8 {
        let bank_count = self.rom_bank_count();
        let offset = match self.mbc {
            MbcType::None => addr as usize,
            MbcType::Mbc1 => {
                if addr < 0x4000 {
                    let bank = if self.mbc1_mode == 1 {
                        (self.mbc1_high_bits << 5) % bank_count
                    } else {
                        0
                    };
                    bank * 0x4000 + addr as usize
                } else {
                    let mut bank = (self.mbc1_high_bits << 5) | (self.rom_bank & 0x1F);
                    if (bank & 0x1F) == 0 {
                        bank += 1;
                    }
                    bank %= bank_count;
                    bank * 0x4000 + (addr as usize - 0x4000)
                }
            }
            MbcType::Mbc2 => {
                if addr < 0x4000 {
                    addr as usize
                } else {
                    let bank = self.rom_bank.max(1) % bank_count;
                    bank * 0x4000 + (addr as usize - 0x4000)
                }
            }
            MbcType::Mbc3 => {
                if addr < 0x4000 {
                    addr as usize
                } else {
                    let bank = self.rom_bank.max(1) % bank_count;
                    bank * 0x4000 + (addr as usize - 0x4000)
                }
            }
            MbcType::Mbc5 => {
                if addr < 0x4000 {
                    addr as usize
                } else {
                    let bank = self.rom_bank % bank_count;
                    bank * 0x4000 + (addr as usize - 0x4000)
                }
            }
        };
        self.rom.get(offset).copied().unwrap_or(0xFF)
    }

    pub fn write_rom(&mut self, addr: u16, val: u8) {
        match self.mbc {
            MbcType::None => {}
            MbcType::Mbc1 => match addr {
                0x0000..=0x1FFF => self.ram_enabled = (val & 0x0F) == 0x0A,
                0x2000..=0x3FFF => {
                    let mut bank = (val & 0x1F) as usize;
                    if bank == 0 {
                        bank = 1;
                    }
                    self.rom_bank = bank;
                }
                0x4000..=0x5FFF => self.mbc1_high_bits = (val & 0x03) as usize,
                0x6000..=0x7FFF => self.mbc1_mode = val & 0x01,
                _ => {}
            },
            MbcType::Mbc2 => {
                if addr < 0x4000 {
                    if (addr & 0x0100) == 0 {
                        self.ram_enabled = (val & 0x0F) == 0x0A;
                    } else {
                        let bank = (val & 0x0F) as usize;
                        self.rom_bank = if bank == 0 { 1 } else { bank };
                    }
                }
            }
            MbcType::Mbc3 => match addr {
                0x0000..=0x1FFF => self.ram_enabled = (val & 0x0F) == 0x0A,
                0x2000..=0x3FFF => {
                    let bank = (val & 0x7F) as usize;
                    self.rom_bank = if bank == 0 { 1 } else { bank };
                }
                0x4000..=0x5FFF => self.ram_bank = val as usize,
                0x6000..=0x7FFF => {
                    if self.rtc_latch_state == 0x00 && val == 0x01 {
                        self.rtc_latched = self.rtc_regs;
                    }
                    self.rtc_latch_state = val;
                }
                _ => {}
            },
            MbcType::Mbc5 => match addr {
                0x0000..=0x1FFF => self.ram_enabled = (val & 0x0F) == 0x0A,
                0x2000..=0x2FFF => {
                    self.rom_bank = (self.rom_bank & 0x100) | (val as usize);
                }
                0x3000..=0x3FFF => {
                    self.rom_bank = (self.rom_bank & 0x0FF) | (((val & 0x01) as usize) << 8);
                }
                0x4000..=0x5FFF => {
                    self.ram_bank = (val & 0x0F) as usize;
                }
                _ => {}
            },
        }
    }

    pub fn read_ram(&self, addr: u16) -> u8 {
        if !self.ram_enabled {
            return 0xFF;
        }
        let local = (addr - 0xA000) as usize;
        match self.mbc {
            MbcType::None => self.ram.get(local).copied().unwrap_or(0xFF),
            MbcType::Mbc1 => {
                if self.ram.is_empty() {
                    return 0xFF;
                }
                let bank = if self.mbc1_mode == 1 {
                    self.mbc1_high_bits
                } else {
                    0
                };
                let idx = (bank * 0x2000 + local) % self.ram.len();
                self.ram[idx]
            }
            MbcType::Mbc2 => {
                if self.ram.is_empty() {
                    return 0xFF;
                }
                0xF0 | (self.ram[local & 0x01FF] & 0x0F)
            }
            MbcType::Mbc3 => {
                if (0x08..=0x0C).contains(&self.ram_bank) {
                    if self.has_rtc {
                        self.rtc_latched[self.ram_bank - 0x08]
                    } else {
                        0xFF
                    }
                } else if !self.ram.is_empty() {
                    let idx = ((self.ram_bank & 0x03) * 0x2000 + local) % self.ram.len();
                    self.ram[idx]
                } else {
                    0xFF
                }
            }
            MbcType::Mbc5 => {
                if self.ram.is_empty() {
                    return 0xFF;
                }
                let idx = (self.ram_bank * 0x2000 + local) % self.ram.len();
                self.ram[idx]
            }
        }
    }

    pub fn write_ram(&mut self, addr: u16, val: u8) {
        if !self.ram_enabled {
            return;
        }
        let local = (addr - 0xA000) as usize;
        match self.mbc {
            MbcType::None => {
                if let Some(cell) = self.ram.get_mut(local) {
                    *cell = val;
                    self.ram_dirty = true;
                }
            }
            MbcType::Mbc1 => {
                if self.ram.is_empty() {
                    return;
                }
                let bank = if self.mbc1_mode == 1 {
                    self.mbc1_high_bits
                } else {
                    0
                };
                let idx = (bank * 0x2000 + local) % self.ram.len();
                self.ram[idx] = val;
                self.ram_dirty = true;
            }
            MbcType::Mbc2 => {
                if self.ram.is_empty() {
                    return;
                }
                self.ram[local & 0x01FF] = val & 0x0F;
                self.ram_dirty = true;
            }
            MbcType::Mbc3 => {
                if (0x08..=0x0C).contains(&self.ram_bank) {
                    if self.has_rtc {
                        let reg = self.ram_bank - 0x08;
                        self.rtc_regs[reg] = match reg {
                            0 | 1 => val & 0x3F,
                            2 => val & 0x1F,
                            3 => val,
                            4 => val & 0xC1,
                            _ => val,
                        };
                        self.ram_dirty = true;
                    }
                } else if !self.ram.is_empty() {
                    let idx = ((self.ram_bank & 0x03) * 0x2000 + local) % self.ram.len();
                    self.ram[idx] = val;
                    self.ram_dirty = true;
                }
            }
            MbcType::Mbc5 => {
                if self.ram.is_empty() {
                    return;
                }
                let idx = (self.ram_bank * 0x2000 + local) % self.ram.len();
                self.ram[idx] = val;
                self.ram_dirty = true;
            }
        }
    }

    pub fn save_ram(&mut self) -> Vec<u8> {
        self.ram_dirty = false;
        self.ram.clone()
    }

    pub fn load_ram(&mut self, data: &[u8]) {
        let len = data.len().min(self.ram.len());
        self.ram[..len].copy_from_slice(&data[..len]);
        self.ram_dirty = false;
    }
}
