/// GBA DMA Channels 0-3 (Immediate, VBlank, HBlank, Special/Sound FIFO, EEPROM).

#[derive(Clone, Copy, Debug)]
pub struct DmaChannel {
    pub sad: u32,
    pub dad: u32,
    pub count: u16,
    pub control: u16,

    // Internal latched registers
    pub int_sad: u32,
    pub int_dad: u32,
    pub int_count: u32,
}

impl DmaChannel {
    pub const fn new() -> Self {
        Self {
            sad: 0,
            dad: 0,
            count: 0,
            control: 0,
            int_sad: 0,
            int_dad: 0,
            int_count: 0,
        }
    }

    #[inline]
    pub fn enabled(&self) -> bool {
        (self.control & 0x8000) != 0
    }

    #[inline]
    pub fn timing(&self) -> u16 {
        (self.control >> 12) & 0x03
    }

    #[inline]
    pub fn is_32bit(&self) -> bool {
        (self.control & 0x0400) != 0
    }

    #[inline]
    pub fn repeat(&self) -> bool {
        (self.control & 0x0200) != 0
    }

    #[inline]
    pub fn irq_enabled(&self) -> bool {
        (self.control & 0x4000) != 0
    }

    #[inline]
    pub fn dst_adj(&self) -> u16 {
        (self.control >> 5) & 0x03
    }

    #[inline]
    pub fn src_adj(&self) -> u16 {
        (self.control >> 7) & 0x03
    }
}

pub struct DmaController {
    pub channels: [DmaChannel; 4],
}

impl DmaController {
    pub fn new() -> Self {
        Self {
            channels: [
                DmaChannel::new(),
                DmaChannel::new(),
                DmaChannel::new(),
                DmaChannel::new(),
            ],
        }
    }

    pub fn reset(&mut self) {
        *self = Self::new();
    }

    pub fn read_halfword(&self, offset: u32) -> u16 {
        let rel = offset - 0x0B0;
        let ch = (rel / 12) as usize;
        if ch >= 4 {
            return 0;
        }
        let reg = rel % 12;
        if reg == 10 {
            self.channels[ch].control
        } else {
            0
        }
    }

    /// Writes a halfword to DMA registers. Returns `Some(channel_idx)` if an immediate DMA should run.
    pub fn write_halfword(&mut self, offset: u32, val: u16) -> Option<usize> {
        let rel = offset - 0x0B0;
        let ch_idx = (rel / 12) as usize;
        if ch_idx >= 4 {
            return None;
        }
        let reg = rel % 12;
        let ch = &mut self.channels[ch_idx];
        match reg {
            0 => ch.sad = (ch.sad & 0xFFFF_0000) | val as u32,
            2 => {
                let mask = if ch_idx == 0 { 0x07FF } else { 0x0FFF };
                ch.sad = (ch.sad & 0x0000_FFFF) | (((val & mask) as u32) << 16);
            }
            4 => ch.dad = (ch.dad & 0xFFFF_0000) | val as u32,
            6 => {
                let mask = if ch_idx == 3 { 0x0FFF } else { 0x07FF };
                ch.dad = (ch.dad & 0x0000_FFFF) | (((val & mask) as u32) << 16);
            }
            8 => {
                let mask = if ch_idx == 3 { 0xFFFF } else { 0x3FFF };
                ch.count = val & mask;
            }
            10 => {
                let was_enabled = ch.enabled();
                ch.control = val & 0xFFE0;
                if !was_enabled && ch.enabled() {
                    ch.int_sad = ch.sad;
                    ch.int_dad = ch.dad;
                    let max_cnt = if ch_idx == 3 { 0x10000u32 } else { 0x4000u32 };
                    ch.int_count = if ch.count == 0 { max_cnt } else { ch.count as u32 };
                    if ch.timing() == 0 {
                        return Some(ch_idx);
                    }
                }
            }
            _ => {}
        }
        None
    }
}
