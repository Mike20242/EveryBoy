/// GBA cartridge save memory: SRAM (32/64 KiB), Flash (64/128 KiB), and EEPROM stub.
///
/// Automatically detects save type from ROM signature strings (`SRAM_V`, `FLASH_V`,
/// `FLASH512_V`, `FLASH1M_V`, `EEPROM_V`). GBA Video cartridges (including 64 MiB
/// Matrix Memory movie paks) do not carry save memory.

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SaveType {
    None,
    Sram,
    Flash64K,
    Flash128K,
    Eeprom,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum FlashState {
    Ready,
    Cmd1,
    Cmd2,
    EraseCmd0,
    EraseCmd1,
    EraseCmd2,
    WriteByte,
    SetBank,
}

pub struct SaveMemory {
    pub save_type: SaveType,
    pub data: Vec<u8>,
    pub dirty: bool,

    // Flash state machine
    flash_state: FlashState,
    flash_id_mode: bool,
    flash_bank: usize,
    // Sanyo LE26FV10N1TS (128K) / Macronix MX29L512 (64K) IDs
    flash_manufacturer: u8,
    flash_device: u8,

    // EEPROM serial bitstream state
    eeprom_buf: Vec<u8>,
    eeprom_bits: Vec<u8>,
    eeprom_reading: bool,
    eeprom_read_bits: u64,
    eeprom_read_idx: usize,
}

impl SaveMemory {
    pub fn detect(rom: &[u8]) -> Self {
        let save_type = detect_save_type(rom);
        Self::new(save_type)
    }

    pub fn new(save_type: SaveType) -> Self {
        let (size, mfg, dev) = match save_type {
            SaveType::None => (0, 0, 0),
            SaveType::Sram => (0x10000, 0, 0),
            SaveType::Flash64K => (0x10000, 0xC2, 0x1C), // Macronix MX29L512
            SaveType::Flash128K => (0x20000, 0x62, 0x13), // Sanyo LE26FV10N1TS
            SaveType::Eeprom => (0x2000, 0, 0),
        };
        let fill = match save_type {
            SaveType::Flash64K | SaveType::Flash128K | SaveType::Eeprom => 0xFF,
            _ => 0x00,
        };
        Self {
            save_type,
            data: vec![fill; size],
            dirty: false,
            flash_state: FlashState::Ready,
            flash_id_mode: false,
            flash_bank: 0,
            flash_manufacturer: mfg,
            flash_device: dev,
            eeprom_buf: Vec::new(),
            eeprom_bits: Vec::new(),
            eeprom_reading: false,
            eeprom_read_bits: 0,
            eeprom_read_idx: 0,
        }
    }

    pub fn has_save(&self) -> bool {
        self.save_type != SaveType::None && !self.data.is_empty()
    }

    pub fn read_byte(&self, addr: u32) -> u8 {
        let offset = (addr & 0xFFFF) as usize;
        match self.save_type {
            SaveType::Sram => self.data[offset % self.data.len()],
            SaveType::Flash64K | SaveType::Flash128K => {
                if self.flash_id_mode {
                    match offset {
                        0 => self.flash_manufacturer,
                        1 => self.flash_device,
                        _ => 0xFF,
                    }
                } else {
                    let bank_base = if self.save_type == SaveType::Flash128K {
                        self.flash_bank * 0x10000
                    } else {
                        0
                    };
                    self.data[(bank_base + offset) % self.data.len()]
                }
            }
            _ => 0xFF,
        }
    }

    pub fn write_byte(&mut self, addr: u32, val: u8) {
        let offset = (addr & 0xFFFF) as usize;
        match self.save_type {
            SaveType::Sram => {
                let idx = offset % self.data.len();
                self.data[idx] = val;
                self.dirty = true;
            }
            SaveType::None => {
                // Fallback: if a homebrew game writes SRAM without a signature string, upgrade to SRAM.
                self.save_type = SaveType::Sram;
                self.data = vec![0; 0x10000];
                self.data[offset] = val;
                self.dirty = true;
            }
            SaveType::Flash64K | SaveType::Flash128K => self.write_flash(offset, val),
            SaveType::Eeprom => {}
        }
    }

    fn write_flash(&mut self, offset: usize, val: u8) {
        match self.flash_state {
            FlashState::WriteByte => {
                let bank_base = if self.save_type == SaveType::Flash128K {
                    self.flash_bank * 0x10000
                } else {
                    0
                };
                let idx = (bank_base + offset) % self.data.len();
                self.data[idx] &= val; // Flash bits can only be cleared until erased
                self.dirty = true;
                self.flash_state = FlashState::Ready;
            }
            FlashState::SetBank => {
                if offset == 0x0000 && self.save_type == SaveType::Flash128K {
                    self.flash_bank = (val & 1) as usize;
                }
                self.flash_state = FlashState::Ready;
            }
            FlashState::Ready => {
                if offset == 0x5555 && val == 0xAA {
                    self.flash_state = FlashState::Cmd1;
                } else if val == 0xF0 {
                    self.flash_id_mode = false;
                }
            }
            FlashState::Cmd1 => {
                if offset == 0x2AAA && val == 0x55 {
                    self.flash_state = FlashState::Cmd2;
                } else if val == 0xF0 {
                    self.flash_id_mode = false;
                    self.flash_state = FlashState::Ready;
                } else {
                    self.flash_state = FlashState::Ready;
                }
            }
            FlashState::Cmd2 => {
                if offset == 0x5555 {
                    match val {
                        0x90 => {
                            self.flash_id_mode = true;
                            self.flash_state = FlashState::Ready;
                        }
                        0xF0 => {
                            self.flash_id_mode = false;
                            self.flash_state = FlashState::Ready;
                        }
                        0x80 => {
                            self.flash_state = FlashState::EraseCmd0;
                        }
                        0xA0 => {
                            self.flash_state = FlashState::WriteByte;
                        }
                        0xB0 if self.save_type == SaveType::Flash128K => {
                            self.flash_state = FlashState::SetBank;
                        }
                        _ => {
                            self.flash_state = FlashState::Ready;
                        }
                    }
                } else {
                    self.flash_state = FlashState::Ready;
                }
            }
            FlashState::EraseCmd0 => {
                if offset == 0x5555 && val == 0xAA {
                    self.flash_state = FlashState::EraseCmd1;
                } else if val == 0xF0 {
                    self.flash_id_mode = false;
                    self.flash_state = FlashState::Ready;
                } else {
                    self.flash_state = FlashState::Ready;
                }
            }
            FlashState::EraseCmd1 => {
                if offset == 0x2AAA && val == 0x55 {
                    self.flash_state = FlashState::EraseCmd2;
                } else if val == 0xF0 {
                    self.flash_id_mode = false;
                    self.flash_state = FlashState::Ready;
                } else {
                    self.flash_state = FlashState::Ready;
                }
            }
            FlashState::EraseCmd2 => {
                if offset == 0x5555 && val == 0x10 {
                    // Chip erase
                    self.data.fill(0xFF);
                    self.dirty = true;
                } else if val == 0x30 {
                    // 4 KiB sector erase
                    let bank_base = if self.save_type == SaveType::Flash128K {
                        self.flash_bank * 0x10000
                    } else {
                        0
                    };
                    let sector = bank_base + (offset & 0xF000);
                    let end = (sector + 0x1000).min(self.data.len());
                    self.data[sector..end].fill(0xFF);
                    self.dirty = true;
                } else if val == 0xF0 {
                    self.flash_id_mode = false;
                }
                self.flash_state = FlashState::Ready;
            }
        }
    }

    pub fn eeprom_read_bit(&mut self) -> u16 {
        if !self.eeprom_reading {
            return 1; // Ready
        }
        if self.eeprom_read_idx < 4 {
            self.eeprom_read_idx += 1;
            return 0;
        }
        let bit_pos = self.eeprom_read_idx - 4;
        self.eeprom_read_idx += 1;
        if bit_pos >= 64 {
            self.eeprom_reading = false;
            return 1;
        }
        ((self.eeprom_read_bits >> (63 - bit_pos)) & 1) as u16
    }

    pub fn eeprom_write_bit(&mut self, bit: u16, dma_count: u32) {
        self.eeprom_bits.push((bit & 1) as u8);
        if dma_count == 0 || self.eeprom_bits.len() as u32 >= dma_count {
            self.finish_eeprom_cmd();
            self.eeprom_bits.clear();
        }
    }

    fn finish_eeprom_cmd(&mut self) {
        if self.eeprom_bits.len() < 9 {
            return;
        }
        let cmd = (self.eeprom_bits[0] << 1) | self.eeprom_bits[1];
        let is_6bit = self.eeprom_bits.len() == 9 || self.eeprom_bits.len() == 73;
        let addr_bits = if is_6bit { 6 } else { 14 };
        if self.eeprom_bits.len() < 2 + addr_bits {
            return;
        }
        let mut block = 0usize;
        for i in 0..addr_bits {
            block = (block << 1) | (self.eeprom_bits[2 + i] as usize);
        }
        let byte_off = (block * 8) % self.data.len();

        if cmd == 0b11 {
            // Read request
            let mut word = 0u64;
            for i in 0..8 {
                word = (word << 8) | (self.data[byte_off + i] as u64);
            }
            self.eeprom_read_bits = word;
            self.eeprom_read_idx = 0;
            self.eeprom_reading = true;
        } else if cmd == 0b10 && self.eeprom_bits.len() >= 2 + addr_bits + 64 {
            // Write request
            let data_start = 2 + addr_bits;
            for i in 0..8 {
                let mut b = 0u8;
                for j in 0..8 {
                    b = (b << 1) | self.eeprom_bits[data_start + i * 8 + j];
                }
                self.data[byte_off + i] = b;
            }
            self.dirty = true;
        }
        self.eeprom_buf.clear();
    }

    pub fn load_bytes(&mut self, bytes: &[u8]) {
        if self.data.is_empty() || bytes.is_empty() {
            return;
        }
        let len = bytes.len().min(self.data.len());
        self.data[..len].copy_from_slice(&bytes[..len]);
        self.dirty = false;
    }

    pub fn save_bytes(&mut self) -> Vec<u8> {
        self.dirty = false;
        self.data.clone()
    }
}

fn detect_save_type(rom: &[u8]) -> SaveType {
    if rom.len() > 32 * 1024 * 1024 {
        return SaveType::None;
    }
    if contains_bytes(rom, b"FLASH1M_V") {
        SaveType::Flash128K
    } else if contains_bytes(rom, b"FLASH512_V") || contains_bytes(rom, b"FLASH_V") {
        SaveType::Flash64K
    } else if contains_bytes(rom, b"SRAM_V") || contains_bytes(rom, b"SRAM_F_V") {
        SaveType::Sram
    } else if contains_bytes(rom, b"EEPROM_V") {
        SaveType::Eeprom
    } else {
        SaveType::Sram // Safe default for homebrew
    }
}

fn contains_bytes(haystack: &[u8], needle: &[u8]) -> bool {
    if needle.is_empty() || haystack.len() < needle.len() {
        return false;
    }
    haystack.windows(needle.len()).any(|w| w == needle)
}
