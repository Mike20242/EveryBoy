/// GBA Timers 0-3 with prescalers (1, 64, 256, 1024), cascade mode, reload, and IRQ.

pub struct TimerChannel {
    pub reload: u16,
    pub control: u16,
    pub counter: u16,
    prescaler_acc: u32,
}

impl TimerChannel {
    pub const fn new() -> Self {
        Self {
            reload: 0,
            control: 0,
            counter: 0,
            prescaler_acc: 0,
        }
    }

    #[inline]
    pub fn enabled(&self) -> bool {
        (self.control & 0x0080) != 0
    }

    #[inline]
    pub fn cascade(&self) -> bool {
        (self.control & 0x0004) != 0
    }

    #[inline]
    pub fn irq_enabled(&self) -> bool {
        (self.control & 0x0040) != 0
    }

    #[inline]
    fn prescaler_shift(&self) -> u32 {
        match self.control & 0x0003 {
            0 => 0,  // /1
            1 => 6,  // /64
            2 => 8,  // /256
            _ => 10, // /1024
        }
    }

    pub fn write_control(&mut self, val: u16) {
        let was_enabled = self.enabled();
        self.control = val & 0x00C7;
        if !was_enabled && self.enabled() {
            self.counter = self.reload;
            self.prescaler_acc = 0;
        }
    }
}

pub struct Timers {
    pub channels: [TimerChannel; 4],
    enabled_mask: u8,
}

pub struct TimerTickResult {
    pub irq_mask: u16,
    pub overflow: [bool; 4],
    pub overflow_count: [u32; 2], // For Direct Sound FIFO A/B on timers 0 and 1
}

impl Timers {
    pub fn new() -> Self {
        Self {
            channels: [
                TimerChannel::new(),
                TimerChannel::new(),
                TimerChannel::new(),
                TimerChannel::new(),
            ],
            enabled_mask: 0,
        }
    }

    pub fn reset(&mut self) {
        *self = Self::new();
    }

    #[inline]
    pub fn any_enabled(&self) -> bool {
        self.enabled_mask != 0
    }

    pub fn read_halfword(&self, offset: u32) -> u16 {
        let ch = ((offset - 0x100) / 4) as usize;
        if ch >= 4 {
            return 0;
        }
        if (offset & 2) == 0 {
            self.channels[ch].counter
        } else {
            self.channels[ch].control
        }
    }

    pub fn write_halfword(&mut self, offset: u32, val: u16) {
        let ch = ((offset - 0x100) / 4) as usize;
        if ch >= 4 {
            return;
        }
        if (offset & 2) == 0 {
            self.channels[ch].reload = val;
        } else {
            self.channels[ch].write_control(val);
            if self.channels[ch].enabled() {
                self.enabled_mask |= 1 << ch;
            } else {
                self.enabled_mask &= !(1 << ch);
            }
        }
    }

    #[inline]
    pub fn tick(&mut self, cycles: u32) -> TimerTickResult {
        if self.enabled_mask == 0 {
            return TimerTickResult {
                irq_mask: 0,
                overflow: [false; 4],
                overflow_count: [0; 2],
            };
        }
        let mut irq_mask = 0u16;
        let mut overflow = [false; 4];
        let mut overflow_count = [0u32; 2];

        let mut prev_overflows = 0u32;
        for i in 0..4 {
            let ch = &mut self.channels[i];
            if !ch.enabled() {
                prev_overflows = 0;
                continue;
            }
            let inc_ticks = if ch.cascade() && i > 0 {
                prev_overflows
            } else {
                let shift = ch.prescaler_shift();
                ch.prescaler_acc += cycles;
                let ticks = ch.prescaler_acc >> shift;
                ch.prescaler_acc &= (1u32 << shift) - 1;
                ticks
            };

            let mut ovf = 0u32;
            if inc_ticks > 0 {
                let sum = ch.counter as u32 + inc_ticks;
                if sum > 0xFFFF {
                    let span = (0x10000u32 - ch.reload as u32).max(1);
                    let excess = sum - 0x10000;
                    ovf = 1 + excess / span;
                    ch.counter = ch.reload.wrapping_add((excess % span) as u16);
                    overflow[i] = true;
                    if ch.irq_enabled() {
                        irq_mask |= 1 << (3 + i);
                    }
                } else {
                    ch.counter = sum as u16;
                }
            }
            if i < 2 {
                overflow_count[i] = ovf;
            }
            prev_overflows = ovf;
        }

        TimerTickResult {
            irq_mask,
            overflow,
            overflow_count,
        }
    }
}
