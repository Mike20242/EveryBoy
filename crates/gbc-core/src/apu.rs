/// 4-channel Game Boy / GBC APU with stereo mixer and 48 kHz PCM16 resampling.

pub const SAMPLE_RATE: u32 = 48_000;
const CPU_CLOCK_1X: f64 = 4_194_304.0;
const FRAME_SEQ_PERIOD: u32 = 8_192; // 512 Hz at 4.194304 MHz
const MAX_BUFFERED_SAMPLES: usize = 16_384; // Interleaved L/R i16 samples

const DUTY_TABLE: [[u8; 8]; 4] = [
    [0, 0, 0, 0, 0, 0, 0, 1], // 12.5%
    [1, 0, 0, 0, 0, 0, 0, 1], // 25%
    [1, 0, 0, 0, 0, 1, 1, 1], // 50%
    [0, 1, 1, 1, 1, 1, 1, 0], // 75%
];

#[derive(Clone, Debug, Default)]
struct Envelope {
    initial_volume: u8,
    add_mode: bool,
    period: u8,
    timer: u8,
    volume: u8,
}

impl Envelope {
    fn write_nrx2(&mut self, val: u8) {
        self.initial_volume = (val >> 4) & 0x0F;
        self.add_mode = (val & 0x08) != 0;
        self.period = val & 0x07;
    }

    fn trigger(&mut self) {
        self.volume = self.initial_volume;
        self.timer = if self.period == 0 { 8 } else { self.period };
    }

    fn step(&mut self) {
        if self.period == 0 {
            return;
        }
        if self.timer > 0 {
            self.timer -= 1;
        }
        if self.timer == 0 {
            self.timer = self.period;
            if self.add_mode {
                if self.volume < 15 {
                    self.volume += 1;
                }
            } else if self.volume > 0 {
                self.volume -= 1;
            }
        }
    }
}

#[derive(Clone, Debug, Default)]
struct SquareChannel {
    enabled: bool,
    dac_enabled: bool,
    duty: u8,
    length_timer: u16,
    length_enable: bool,
    frequency: u16,
    freq_timer: i32,
    duty_pos: u8,
    env: Envelope,

    // Sweep (only used by CH1)
    has_sweep: bool,
    sweep_period: u8,
    sweep_negate: bool,
    sweep_shift: u8,
    sweep_timer: u8,
    sweep_enabled: bool,
    shadow_freq: u16,
}

impl SquareChannel {
    fn new(has_sweep: bool) -> Self {
        Self {
            has_sweep,
            ..Default::default()
        }
    }

    fn calc_sweep_freq(&mut self) -> u16 {
        let delta = self.shadow_freq >> self.sweep_shift;
        let next = if self.sweep_negate {
            self.shadow_freq.wrapping_sub(delta)
        } else {
            self.shadow_freq.wrapping_add(delta)
        };
        if next > 2047 {
            self.enabled = false;
        }
        next
    }

    fn step_sweep(&mut self) {
        if !self.has_sweep {
            return;
        }
        if self.sweep_timer > 0 {
            self.sweep_timer -= 1;
        }
        if self.sweep_timer == 0 {
            self.sweep_timer = if self.sweep_period == 0 { 8 } else { self.sweep_period };
            if self.sweep_enabled && self.sweep_period > 0 {
                let next = self.calc_sweep_freq();
                if next <= 2047 && self.sweep_shift > 0 {
                    self.shadow_freq = next;
                    self.frequency = next;
                    let _ = self.calc_sweep_freq();
                }
            }
        }
    }

    fn step_length(&mut self) {
        if self.length_enable && self.length_timer > 0 {
            self.length_timer -= 1;
            if self.length_timer == 0 {
                self.enabled = false;
            }
        }
    }

    fn trigger(&mut self) {
        self.enabled = self.dac_enabled;
        if self.length_timer == 0 {
            self.length_timer = 64;
        }
        self.freq_timer = ((2048 - self.frequency) * 4) as i32;
        self.env.trigger();
        if self.has_sweep {
            self.shadow_freq = self.frequency;
            self.sweep_timer = if self.sweep_period == 0 { 8 } else { self.sweep_period };
            self.sweep_enabled = self.sweep_period > 0 || self.sweep_shift > 0;
            if self.sweep_shift > 0 {
                let _ = self.calc_sweep_freq();
            }
        }
    }

    fn tick(&mut self, cycles: i32) {
        self.freq_timer -= cycles;
        while self.freq_timer <= 0 {
            self.freq_timer += ((2048 - self.frequency) * 4).max(4) as i32;
            self.duty_pos = (self.duty_pos + 1) & 7;
        }
    }

    fn output(&self) -> f32 {
        if !self.enabled || !self.dac_enabled {
            return 0.0;
        }
        let bit = DUTY_TABLE[self.duty as usize][self.duty_pos as usize];
        let val = if bit != 0 { self.env.volume as f32 } else { 0.0 };
        (val / 7.5) - 1.0
    }
}

#[derive(Clone, Debug)]
struct WaveChannel {
    enabled: bool,
    dac_enabled: bool,
    length_timer: u16,
    length_enable: bool,
    volume_code: u8,
    frequency: u16,
    freq_timer: i32,
    sample_pos: u8,
    wave_ram: [u8; 16],
}

impl WaveChannel {
    fn new() -> Self {
        Self {
            enabled: false,
            dac_enabled: false,
            length_timer: 0,
            length_enable: false,
            volume_code: 0,
            frequency: 0,
            freq_timer: 0,
            sample_pos: 0,
            wave_ram: [0; 16],
        }
    }

    fn step_length(&mut self) {
        if self.length_enable && self.length_timer > 0 {
            self.length_timer -= 1;
            if self.length_timer == 0 {
                self.enabled = false;
            }
        }
    }

    fn trigger(&mut self) {
        self.enabled = self.dac_enabled;
        if self.length_timer == 0 {
            self.length_timer = 256;
        }
        self.freq_timer = ((2048 - self.frequency) * 2) as i32;
        self.sample_pos = 0;
    }

    fn tick(&mut self, cycles: i32) {
        self.freq_timer -= cycles;
        while self.freq_timer <= 0 {
            self.freq_timer += ((2048 - self.frequency) * 2).max(2) as i32;
            self.sample_pos = (self.sample_pos + 1) & 31;
        }
    }

    fn output(&self) -> f32 {
        if !self.enabled || !self.dac_enabled || self.volume_code == 0 {
            return 0.0;
        }
        let byte = self.wave_ram[(self.sample_pos / 2) as usize];
        let sample = if (self.sample_pos & 1) == 0 {
            byte >> 4
        } else {
            byte & 0x0F
        };
        let shift = self.volume_code - 1;
        ((sample >> shift) as f32 / 7.5) - 1.0
    }
}

#[derive(Clone, Debug)]
struct NoiseChannel {
    enabled: bool,
    dac_enabled: bool,
    length_timer: u16,
    length_enable: bool,
    clock_shift: u8,
    width_mode_7: bool,
    divisor_code: u8,
    freq_timer: i32,
    lfsr: u16,
    env: Envelope,
}

impl NoiseChannel {
    fn new() -> Self {
        Self {
            enabled: false,
            dac_enabled: false,
            length_timer: 0,
            length_enable: false,
            clock_shift: 0,
            width_mode_7: false,
            divisor_code: 0,
            freq_timer: 0,
            lfsr: 0x7FFF,
            env: Envelope::default(),
        }
    }

    fn period(&self) -> i32 {
        let base = match self.divisor_code {
            0 => 8,
            d => (d as i32) * 16,
        };
        base << (self.clock_shift.min(13))
    }

    fn step_length(&mut self) {
        if self.length_enable && self.length_timer > 0 {
            self.length_timer -= 1;
            if self.length_timer == 0 {
                self.enabled = false;
            }
        }
    }

    fn trigger(&mut self) {
        self.enabled = self.dac_enabled;
        if self.length_timer == 0 {
            self.length_timer = 64;
        }
        self.lfsr = 0x7FFF;
        self.freq_timer = self.period();
        self.env.trigger();
    }

    fn tick(&mut self, cycles: i32) {
        self.freq_timer -= cycles;
        while self.freq_timer <= 0 {
            self.freq_timer += self.period().max(8);
            let xor_bit = (self.lfsr & 1) ^ ((self.lfsr >> 1) & 1);
            self.lfsr = (self.lfsr >> 1) | (xor_bit << 14);
            if self.width_mode_7 {
                self.lfsr = (self.lfsr & !(1 << 6)) | (xor_bit << 6);
            }
        }
    }

    fn output(&self) -> f32 {
        if !self.enabled || !self.dac_enabled {
            return 0.0;
        }
        let val = if (self.lfsr & 1) == 0 {
            self.env.volume as f32
        } else {
            0.0
        };
        (val / 7.5) - 1.0
    }
}

#[derive(Clone, Debug)]
pub struct Apu {
    power: bool,
    nr50: u8,
    nr51: u8,
    regs: [u8; 0x30], // Raw mirror for reads (0xFF10..=0xFF3F)

    ch1: SquareChannel,
    ch2: SquareChannel,
    ch3: WaveChannel,
    ch4: NoiseChannel,

    frame_seq_clock: u32,
    frame_seq_step: u8,

    sample_accum: f64,
    cap_l: f32,
    cap_r: f32,
    pub buffer: Vec<i16>,
    pub muted: bool,
}

impl Apu {
    pub fn new() -> Self {
        Self {
            power: false,
            nr50: 0,
            nr51: 0,
            regs: [0; 0x30],
            ch1: SquareChannel::new(true),
            ch2: SquareChannel::new(false),
            ch3: WaveChannel::new(),
            ch4: NoiseChannel::new(),
            frame_seq_clock: 0,
            frame_seq_step: 0,
            sample_accum: 0.0,
            cap_l: 0.0,
            cap_r: 0.0,
            buffer: Vec::with_capacity(2048),
            muted: false,
        }
    }

    pub fn reset(&mut self) {
        let muted = self.muted;
        *self = Self::new();
        self.muted = muted;
    }

    pub fn read(&self, addr: u16) -> u8 {
        match addr {
            0xFF10 => self.regs[0] | 0x80,
            0xFF11 => self.regs[1] | 0x3F,
            0xFF12 => self.regs[2],
            0xFF13 => 0xFF,
            0xFF14 => self.regs[4] | 0xBF,
            0xFF16 => self.regs[6] | 0x3F,
            0xFF17 => self.regs[7],
            0xFF18 => 0xFF,
            0xFF19 => self.regs[9] | 0xBF,
            0xFF1A => self.regs[0x0A] | 0x7F,
            0xFF1B => 0xFF,
            0xFF1C => self.regs[0x0C] | 0x9F,
            0xFF1D => 0xFF,
            0xFF1E => self.regs[0x0E] | 0xBF,
            0xFF20 => 0xFF,
            0xFF21 => self.regs[0x11],
            0xFF22 => self.regs[0x12],
            0xFF23 => self.regs[0x13] | 0xBF,
            0xFF24 => self.nr50,
            0xFF25 => self.nr51,
            0xFF26 => {
                let mut status = if self.power { 0x80 } else { 0x00 } | 0x70;
                if self.ch1.enabled { status |= 0x01; }
                if self.ch2.enabled { status |= 0x02; }
                if self.ch3.enabled { status |= 0x04; }
                if self.ch4.enabled { status |= 0x08; }
                status
            }
            0xFF30..=0xFF3F => self.ch3.wave_ram[(addr - 0xFF30) as usize],
            _ => 0xFF,
        }
    }

    pub fn write(&mut self, addr: u16, val: u8) {
        if (0xFF30..=0xFF3F).contains(&addr) {
            self.ch3.wave_ram[(addr - 0xFF30) as usize] = val;
            return;
        }
        if addr == 0xFF26 {
            let new_power = (val & 0x80) != 0;
            if self.power && !new_power {
                let wave = self.ch3.wave_ram;
                let muted = self.muted;
                let buf = std::mem::take(&mut self.buffer);
                *self = Self::new();
                self.ch3.wave_ram = wave;
                self.muted = muted;
                self.buffer = buf;
            }
            self.power = new_power;
            return;
        }
        if !self.power {
            return;
        }

        let idx = (addr - 0xFF10) as usize;
        if idx < self.regs.len() {
            self.regs[idx] = val;
        }

        match addr {
            // CH1
            0xFF10 => {
                self.ch1.sweep_period = (val >> 4) & 0x07;
                self.ch1.sweep_negate = (val & 0x08) != 0;
                self.ch1.sweep_shift = val & 0x07;
            }
            0xFF11 => {
                self.ch1.duty = (val >> 6) & 0x03;
                self.ch1.length_timer = 64 - (val & 0x3F) as u16;
            }
            0xFF12 => {
                self.ch1.env.write_nrx2(val);
                self.ch1.dac_enabled = (val & 0xF8) != 0;
                if !self.ch1.dac_enabled {
                    self.ch1.enabled = false;
                }
            }
            0xFF13 => {
                self.ch1.frequency = (self.ch1.frequency & 0x0700) | val as u16;
            }
            0xFF14 => {
                self.ch1.frequency = (self.ch1.frequency & 0x00FF) | (((val & 0x07) as u16) << 8);
                self.ch1.length_enable = (val & 0x40) != 0;
                if (val & 0x80) != 0 {
                    self.ch1.trigger();
                }
            }
            // CH2
            0xFF16 => {
                self.ch2.duty = (val >> 6) & 0x03;
                self.ch2.length_timer = 64 - (val & 0x3F) as u16;
            }
            0xFF17 => {
                self.ch2.env.write_nrx2(val);
                self.ch2.dac_enabled = (val & 0xF8) != 0;
                if !self.ch2.dac_enabled {
                    self.ch2.enabled = false;
                }
            }
            0xFF18 => {
                self.ch2.frequency = (self.ch2.frequency & 0x0700) | val as u16;
            }
            0xFF19 => {
                self.ch2.frequency = (self.ch2.frequency & 0x00FF) | (((val & 0x07) as u16) << 8);
                self.ch2.length_enable = (val & 0x40) != 0;
                if (val & 0x80) != 0 {
                    self.ch2.trigger();
                }
            }
            // CH3
            0xFF1A => {
                self.ch3.dac_enabled = (val & 0x80) != 0;
                if !self.ch3.dac_enabled {
                    self.ch3.enabled = false;
                }
            }
            0xFF1B => {
                self.ch3.length_timer = 256 - val as u16;
            }
            0xFF1C => {
                self.ch3.volume_code = (val >> 5) & 0x03;
            }
            0xFF1D => {
                self.ch3.frequency = (self.ch3.frequency & 0x0700) | val as u16;
            }
            0xFF1E => {
                self.ch3.frequency = (self.ch3.frequency & 0x00FF) | (((val & 0x07) as u16) << 8);
                self.ch3.length_enable = (val & 0x40) != 0;
                if (val & 0x80) != 0 {
                    self.ch3.trigger();
                }
            }
            // CH4
            0xFF20 => {
                self.ch4.length_timer = 64 - (val & 0x3F) as u16;
            }
            0xFF21 => {
                self.ch4.env.write_nrx2(val);
                self.ch4.dac_enabled = (val & 0xF8) != 0;
                if !self.ch4.dac_enabled {
                    self.ch4.enabled = false;
                }
            }
            0xFF22 => {
                self.ch4.clock_shift = (val >> 4) & 0x0F;
                self.ch4.width_mode_7 = (val & 0x08) != 0;
                self.ch4.divisor_code = val & 0x07;
            }
            0xFF23 => {
                self.ch4.length_enable = (val & 0x40) != 0;
                if (val & 0x80) != 0 {
                    self.ch4.trigger();
                }
            }
            0xFF24 => self.nr50 = val,
            0xFF25 => self.nr51 = val,
            _ => {}
        }
    }

    pub fn tick(&mut self, tcycles_1x: u32) {
        if self.power {
            let cyc = tcycles_1x as i32;
            self.ch1.tick(cyc);
            self.ch2.tick(cyc);
            self.ch3.tick(cyc);
            self.ch4.tick(cyc);

            self.frame_seq_clock += tcycles_1x;
            while self.frame_seq_clock >= FRAME_SEQ_PERIOD {
                self.frame_seq_clock -= FRAME_SEQ_PERIOD;
                match self.frame_seq_step {
                    0 | 4 => {
                        self.ch1.step_length();
                        self.ch2.step_length();
                        self.ch3.step_length();
                        self.ch4.step_length();
                    }
                    2 | 6 => {
                        self.ch1.step_length();
                        self.ch2.step_length();
                        self.ch3.step_length();
                        self.ch4.step_length();
                        self.ch1.step_sweep();
                    }
                    7 => {
                        self.ch1.env.step();
                        self.ch2.env.step();
                        self.ch4.env.step();
                    }
                    _ => {}
                }
                self.frame_seq_step = (self.frame_seq_step + 1) & 7;
            }
        }

        // Downsample to 48 kHz stereo
        let cycles_per_sample = CPU_CLOCK_1X / SAMPLE_RATE as f64;
        self.sample_accum += tcycles_1x as f64;
        while self.sample_accum >= cycles_per_sample {
            self.sample_accum -= cycles_per_sample;
            if self.buffer.len() >= MAX_BUFFERED_SAMPLES {
                continue;
            }
            if !self.power || self.muted {
                self.buffer.push(0);
                self.buffer.push(0);
                continue;
            }

            let c1 = self.ch1.output();
            let c2 = self.ch2.output();
            let c3 = self.ch3.output();
            let c4 = self.ch4.output();

            let mut left = 0.0f32;
            let mut right = 0.0f32;
            if (self.nr51 & 0x10) != 0 { left += c1; }
            if (self.nr51 & 0x20) != 0 { left += c2; }
            if (self.nr51 & 0x40) != 0 { left += c3; }
            if (self.nr51 & 0x80) != 0 { left += c4; }
            if (self.nr51 & 0x01) != 0 { right += c1; }
            if (self.nr51 & 0x02) != 0 { right += c2; }
            if (self.nr51 & 0x04) != 0 { right += c3; }
            if (self.nr51 & 0x08) != 0 { right += c4; }

            let vol_l = (((self.nr50 >> 4) & 0x07) + 1) as f32 / 8.0;
            let vol_r = ((self.nr50 & 0x07) + 1) as f32 / 8.0;

            let in_l = (left * 0.25) * vol_l;
            let in_r = (right * 0.25) * vol_r;

            // High-pass DC blocker
            let out_l = in_l - self.cap_l;
            self.cap_l = in_l - out_l * 0.996;
            let out_r = in_r - self.cap_r;
            self.cap_r = in_r - out_r * 0.996;

            let sl = (out_l.clamp(-1.0, 1.0) * 24000.0) as i16;
            let sr = (out_r.clamp(-1.0, 1.0) * 24000.0) as i16;
            self.buffer.push(sl);
            self.buffer.push(sr);
        }
    }

    pub fn drain_samples(&mut self, out: &mut Vec<i16>) {
        out.append(&mut self.buffer);
    }
}
