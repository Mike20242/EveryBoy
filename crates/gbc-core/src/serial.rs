/// Basic Serial I/O register stub (SB 0xFF01 / SC 0xFF02).
/// Supports internal-clock transfer completion and optional byte capture for test ROMs.

#[derive(Clone, Debug)]
pub struct Serial {
    pub sb: u8,
    pub sc: u8,
    cycles_remaining: u32,
    pub output_log: Vec<u8>,
    pub capture_output: bool,
}

impl Serial {
    pub fn new() -> Self {
        Self {
            sb: 0,
            sc: 0x7E,
            cycles_remaining: 0,
            output_log: Vec::new(),
            capture_output: false,
        }
    }

    pub fn reset(&mut self) {
        let capture = self.capture_output;
        *self = Self::new();
        self.capture_output = capture;
    }

    pub fn read(&self, addr: u16) -> u8 {
        match addr {
            0xFF01 => self.sb,
            0xFF02 => self.sc | 0x7C,
            _ => 0xFF,
        }
    }

    pub fn write(&mut self, addr: u16, val: u8) {
        match addr {
            0xFF01 => self.sb = val,
            0xFF02 => {
                self.sc = val & 0x83;
                if (val & 0x81) == 0x81 {
                    if self.capture_output {
                        self.output_log.push(self.sb);
                    }
                    // 8 bits at ~8192 Hz (512 T-cycles/bit in normal speed)
                    self.cycles_remaining = 4096;
                }
            }
            _ => {}
        }
    }

    pub fn tick(&mut self, tcycles: u32) -> bool {
        if self.cycles_remaining > 0 {
            if tcycles >= self.cycles_remaining {
                self.cycles_remaining = 0;
                self.sc &= 0x7F;
                self.sb = 0xFF; // No link cable partner connected
                return true;
            } else {
                self.cycles_remaining -= tcycles;
            }
        }
        false
    }
}
