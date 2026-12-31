/// Timer (DIV, TIMA, TMA, TAC) with falling-edge detection on the internal 16-bit counter.

#[derive(Clone, Debug)]
pub struct Timer {
    pub sys_counter: u16,
    pub tima: u8,
    pub tma: u8,
    pub tac: u8,
    prev_and_result: bool,
    overflow_countdown: u8,
}

impl Timer {
    pub fn new() -> Self {
        Self {
            sys_counter: 0,
            tima: 0,
            tma: 0,
            tac: 0,
            prev_and_result: false,
            overflow_countdown: 0,
        }
    }

    pub fn reset(&mut self) {
        *self = Self::new();
    }

    fn freq_bit(&self) -> u16 {
        match self.tac & 0x03 {
            0 => 1 << 9, // 4096 Hz
            1 => 1 << 3, // 262144 Hz
            2 => 1 << 5, // 65536 Hz
            3 => 1 << 7, // 16384 Hz
            _ => unreachable!(),
        }
    }

    fn current_and_result(&self) -> bool {
        ((self.tac & 0x04) != 0) && ((self.sys_counter & self.freq_bit()) != 0)
    }

    pub fn read(&self, addr: u16) -> u8 {
        match addr {
            0xFF04 => (self.sys_counter >> 8) as u8,
            0xFF05 => self.tima,
            0xFF06 => self.tma,
            0xFF07 => 0xF8 | (self.tac & 0x07),
            _ => 0xFF,
        }
    }

    pub fn write(&mut self, addr: u16, val: u8) -> bool {
        let mut irq = false;
        match addr {
            0xFF04 => {
                self.sys_counter = 0;
                irq = self.check_edge();
            }
            0xFF05 => {
                if self.overflow_countdown > 0 && self.overflow_countdown < 4 {
                    // Writing to TIMA during the reload cycle cancels the reload
                    self.tima = val;
                    self.overflow_countdown = 0;
                } else if self.overflow_countdown == 0 {
                    self.tima = val;
                }
            }
            0xFF06 => {
                self.tma = val;
            }
            0xFF07 => {
                self.tac = val & 0x07;
                irq = self.check_edge();
            }
            _ => {}
        }
        irq
    }

    fn check_edge(&mut self) -> bool {
        let new_result = self.current_and_result();
        let falling = self.prev_and_result && !new_result;
        self.prev_and_result = new_result;
        if falling {
            self.increment_tima();
        }
        false
    }

    fn increment_tima(&mut self) {
        let (next, overflow) = self.tima.overflowing_add(1);
        if overflow {
            self.tima = 0;
            self.overflow_countdown = 4;
        } else {
            self.tima = next;
        }
    }

    /// Tick by `cpu_tcycles` (CPU clock speed). Returns true if timer interrupt fired.
    pub fn tick(&mut self, cpu_tcycles: u32) -> bool {
        let mut irq = false;
        for _ in 0..cpu_tcycles {
            if self.overflow_countdown > 0 {
                self.overflow_countdown -= 1;
                if self.overflow_countdown == 0 {
                    self.tima = self.tma;
                    irq = true;
                }
            }
            self.sys_counter = self.sys_counter.wrapping_add(1);
            let new_result = self.current_and_result();
            if self.prev_and_result && !new_result {
                self.increment_tima();
            }
            self.prev_and_result = new_result;
        }
        irq
    }
}
