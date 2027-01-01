/// GBA Audio Processing Unit (APU) at 48 kHz stereo i16.
/// Implements Direct Sound FIFO A/B plus GB-compatible PSG channels 1-4 (needed for
/// the iconic Game Boy Advance BIOS boot chime!).

use std::collections::VecDeque;

pub const SAMPLE_RATE: u32 = 48_000;
const SAMPLE_NUM: u64 = 375; // 48_000 / 128
const SAMPLE_DEN: u64 = 131_072; // 16_777_216 / 128 (exact 48,000 Hz!)
const MAX_BUFFER_SAMPLES: usize = 8192;

pub struct SoundFifo {
    buf: VecDeque<i8>,
    pub current_sample: i8,
}

impl SoundFifo {
    pub fn new() -> Self {
        Self {
            buf: VecDeque::with_capacity(64),
            current_sample: 0,
        }
    }

    pub fn clear(&mut self) {
        self.buf.clear();
        self.current_sample = 0;
    }

    pub fn push_byte(&mut self, val: u8) {
        if self.buf.len() >= 32 {
            self.buf.pop_front();
        }
        self.buf.push_back(val as i8);
    }

    pub fn pop(&mut self) -> i8 {
        if let Some(s) = self.buf.pop_front() {
            self.current_sample = s;
        }
        self.current_sample
    }

    pub fn needs_dma(&self) -> bool {
        self.buf.len() <= 16
    }

    pub fn len(&self) -> usize {
        self.buf.len()
    }
}

pub struct GbaApu {
    pub fifo_a: SoundFifo,
    pub fifo_b: SoundFifo,

    pub soundcnt_l: u16,
    pub soundcnt_h: u16,
    pub soundcnt_x: u16,
    pub soundbias: u16,

    // PSG registers (GB compatible)
    pub nr10: u8,
    pub nr11: u8,
    pub nr12: u8,
    pub nr13: u8,
    pub nr14: u8,
    pub nr21: u8,
    pub nr22: u8,
    pub nr23: u8,
    pub nr24: u8,
    pub nr30: u8,
    pub nr31: u8,
    pub nr32: u8,
    pub nr33: u8,
    pub nr34: u8,
    pub nr41: u8,
    pub nr42: u8,
    pub nr43: u8,
    pub nr44: u8,
    pub wave_ram: [u8; 32],

    // PSG synthesis state
    ch1_enabled: bool,
    ch1_phase: f64,
    ch1_vol: u8,
    ch1_env_timer: u32,
    ch1_len: u32,
    ch1_freq: u16,
    ch1_sweep_timer: u32,

    ch2_enabled: bool,
    ch2_phase: f64,
    ch2_vol: u8,
    ch2_env_timer: u32,
    ch2_len: u32,

    ch3_enabled: bool,
    ch3_phase: f64,
    ch3_len: u32,

    ch4_enabled: bool,
    ch4_lfsr: u16,
    ch4_phase: f64,
    ch4_vol: u8,
    ch4_env_timer: u32,
    ch4_len: u32,

    psg_seq_acc: u32,
    psg_seq_step: u8,

    // Hardware-faithful analog output filters (DC blocker + ~14.5 kHz RC low-pass)
    dc_prev_in_l: f32,
    dc_prev_out_l: f32,
    dc_prev_in_r: f32,
    dc_prev_out_r: f32,
    lp_l: f32,
    lp_r: f32,

    sample_acc: u64,
    pub muted: bool,
    samples: VecDeque<i16>,
}

impl GbaApu {
    pub fn new() -> Self {
        Self {
            fifo_a: SoundFifo::new(),
            fifo_b: SoundFifo::new(),
            soundcnt_l: 0,
            soundcnt_h: 0,
            soundcnt_x: 0,
            soundbias: 0x0200,
            nr10: 0,
            nr11: 0,
            nr12: 0,
            nr13: 0,
            nr14: 0,
            nr21: 0,
            nr22: 0,
            nr23: 0,
            nr24: 0,
            nr30: 0,
            nr31: 0,
            nr32: 0,
            nr33: 0,
            nr34: 0,
            nr41: 0,
            nr42: 0,
            nr43: 0,
            nr44: 0,
            wave_ram: [0; 32],
            ch1_enabled: false,
            ch1_phase: 0.0,
            ch1_vol: 0,
            ch1_env_timer: 0,
            ch1_len: 0,
            ch1_freq: 0,
            ch1_sweep_timer: 0,
            ch2_enabled: false,
            ch2_phase: 0.0,
            ch2_vol: 0,
            ch2_env_timer: 0,
            ch2_len: 0,
            ch3_enabled: false,
            ch3_phase: 0.0,
            ch3_len: 0,
            ch4_enabled: false,
            ch4_lfsr: 0x7FFF,
            ch4_phase: 0.0,
            ch4_vol: 0,
            ch4_env_timer: 0,
            ch4_len: 0,
            psg_seq_acc: 0,
            psg_seq_step: 0,
            dc_prev_in_l: 0.0,
            dc_prev_out_l: 0.0,
            dc_prev_in_r: 0.0,
            dc_prev_out_r: 0.0,
            lp_l: 0.0,
            lp_r: 0.0,
            sample_acc: 0,
            muted: false,
            samples: VecDeque::with_capacity(MAX_BUFFER_SAMPLES),
        }
    }

    pub fn reset(&mut self) {
        let muted = self.muted;
        *self = Self::new();
        self.muted = muted;
    }

    pub fn read_byte(&self, offset: u32) -> u8 {
        match offset {
            0x060 => self.nr10,
            0x062 => self.nr11 & 0xC0,
            0x063 => self.nr12,
            0x064 => 0,
            0x065 => self.nr14 & 0x40,
            0x068 => self.nr21 & 0xC0,
            0x069 => self.nr22,
            0x06C => 0,
            0x06D => self.nr24 & 0x40,
            0x070 => self.nr30 & 0xE0,
            0x072 => 0,
            0x073 => self.nr32 & 0x60,
            0x074 => 0,
            0x075 => self.nr34 & 0x40,
            0x078 => 0,
            0x079 => self.nr42,
            0x07C => self.nr43,
            0x07D => self.nr44 & 0x40,
            0x080 => self.soundcnt_l as u8,
            0x081 => (self.soundcnt_l >> 8) as u8,
            0x082 => self.soundcnt_h as u8,
            0x083 => (self.soundcnt_h >> 8) as u8,
            0x084 => {
                let mut v = (self.soundcnt_x & 0x80) as u8;
                if self.ch1_enabled { v |= 0x01; }
                if self.ch2_enabled { v |= 0x02; }
                if self.ch3_enabled { v |= 0x04; }
                if self.ch4_enabled { v |= 0x08; }
                v
            }
            0x088 => self.soundbias as u8,
            0x089 => (self.soundbias >> 8) as u8,
            0x090..=0x09F => {
                let bank = if (self.nr30 & 0x40) != 0 { 0 } else { 16 };
                self.wave_ram[bank + (offset - 0x090) as usize]
            }
            _ => 0,
        }
    }

    pub fn write_byte(&mut self, offset: u32, val: u8) {
        if offset == 0x084 {
            let was_on = (self.soundcnt_x & 0x80) != 0;
            self.soundcnt_x = (val as u16) & 0x80;
            if was_on && (val & 0x80) == 0 {
                self.ch1_enabled = false;
                self.ch2_enabled = false;
                self.ch3_enabled = false;
                self.ch4_enabled = false;
            }
            return;
        }
        if offset == 0x088 {
            self.soundbias = (self.soundbias & 0xFF00) | val as u16;
            return;
        }
        if offset == 0x089 {
            self.soundbias = (self.soundbias & 0x00FF) | ((val as u16) << 8);
            return;
        }
        if offset == 0x082 {
            self.soundcnt_h = (self.soundcnt_h & 0xFF00) | val as u16;
            return;
        }
        if offset == 0x083 {
            self.soundcnt_h = (self.soundcnt_h & 0x00FF) | ((val as u16) << 8);
            if (val & 0x08) != 0 {
                self.fifo_a.clear();
            }
            if (val & 0x80) != 0 {
                self.fifo_b.clear();
            }
            return;
        }
        if (0x0A0..=0x0A3).contains(&offset) {
            self.fifo_a.push_byte(val);
            return;
        }
        if (0x0A4..=0x0A7).contains(&offset) {
            self.fifo_b.push_byte(val);
            return;
        }
        if (0x090..=0x09F).contains(&offset) {
            let bank = if (self.nr30 & 0x40) != 0 { 0 } else { 16 };
            self.wave_ram[bank + (offset - 0x090) as usize] = val;
            return;
        }
        if (0x060..=0x081).contains(&offset) && (self.soundcnt_x & 0x80) == 0 {
            return;
        }
        match offset {
            0x060 => self.nr10 = val & 0x7F,
            0x062 => {
                self.nr11 = val;
                self.ch1_len = 64 - (val & 0x3F) as u32;
            }
            0x063 => {
                self.nr12 = val;
                self.ch1_vol = val >> 4;
                if (val & 0xF8) == 0 {
                    self.ch1_enabled = false;
                }
            }
            0x064 => {
                self.nr13 = val;
                self.ch1_freq = (self.ch1_freq & 0x700) | val as u16;
            }
            0x065 => {
                self.nr14 = val;
                self.ch1_freq = (self.ch1_freq & 0xFF) | (((val & 0x07) as u16) << 8);
                if (val & 0x80) != 0 {
                    self.ch1_enabled = (self.nr12 & 0xF8) != 0;
                    self.ch1_vol = self.nr12 >> 4;
                    self.ch1_phase = 0.0;
                    self.ch1_env_timer = (self.nr12 & 0x07) as u32;
                    self.ch1_sweep_timer = ((self.nr10 >> 4) & 0x07) as u32;
                    if self.ch1_len == 0 {
                        self.ch1_len = 64;
                    }
                }
            }
            0x068 => {
                self.nr21 = val;
                self.ch2_len = 64 - (val & 0x3F) as u32;
            }
            0x069 => {
                self.nr22 = val;
                self.ch2_vol = val >> 4;
                if (val & 0xF8) == 0 {
                    self.ch2_enabled = false;
                }
            }
            0x06C => self.nr23 = val,
            0x06D => {
                self.nr24 = val;
                if (val & 0x80) != 0 {
                    self.ch2_enabled = (self.nr22 & 0xF8) != 0;
                    self.ch2_vol = self.nr22 >> 4;
                    self.ch2_phase = 0.0;
                    self.ch2_env_timer = (self.nr22 & 0x07) as u32;
                    if self.ch2_len == 0 {
                        self.ch2_len = 64;
                    }
                }
            }
            0x070 => {
                self.nr30 = val;
                if (val & 0x80) == 0 {
                    self.ch3_enabled = false;
                }
            }
            0x072 => {
                self.nr31 = val;
                self.ch3_len = 256 - val as u32;
            }
            0x073 => self.nr32 = val,
            0x074 => self.nr33 = val,
            0x075 => {
                self.nr34 = val;
                if (val & 0x80) != 0 {
                    self.ch3_enabled = (self.nr30 & 0x80) != 0;
                    self.ch3_phase = 0.0;
                    if self.ch3_len == 0 {
                        self.ch3_len = 256;
                    }
                }
            }
            0x078 => {
                self.nr41 = val;
                self.ch4_len = 64 - (val & 0x3F) as u32;
            }
            0x079 => {
                self.nr42 = val;
                self.ch4_vol = val >> 4;
                if (val & 0xF8) == 0 {
                    self.ch4_enabled = false;
                }
            }
            0x07C => self.nr43 = val,
            0x07D => {
                self.nr44 = val;
                if (val & 0x80) != 0 {
                    self.ch4_enabled = (self.nr42 & 0xF8) != 0;
                    self.ch4_vol = self.nr42 >> 4;
                    self.ch4_phase = 0.0;
                    self.ch4_env_timer = (self.nr42 & 0x07) as u32;
                    self.ch4_lfsr = 0x7FFF;
                    if self.ch4_len == 0 {
                        self.ch4_len = 64;
                    }
                }
            }
            0x080 => self.soundcnt_l = (self.soundcnt_l & 0xFF00) | val as u16,
            0x081 => self.soundcnt_l = (self.soundcnt_l & 0x00FF) | ((val as u16) << 8),
            _ => {}
        }
    }

    /// Returns `(dma_a_req, dma_b_req)` when timer overflows trigger FIFO pops.
    pub fn on_timer_overflows(&mut self, overflows: [u32; 2]) -> (bool, bool) {
        let mut req_a = false;
        let mut req_b = false;

        let timer_a = ((self.soundcnt_h >> 10) & 1) as usize;
        if overflows[timer_a] > 0 {
            for _ in 0..overflows[timer_a] {
                self.fifo_a.pop();
            }
            if self.fifo_a.needs_dma() {
                req_a = true;
            }
        }

        let timer_b = ((self.soundcnt_h >> 14) & 1) as usize;
        if overflows[timer_b] > 0 {
            for _ in 0..overflows[timer_b] {
                self.fifo_b.pop();
            }
            if self.fifo_b.needs_dma() {
                req_b = true;
            }
        }

        (req_a, req_b)
    }

    #[inline]
    pub fn tick(&mut self, cycles: u32) {
        // Frame sequencer at 512 Hz (every 32,768 cycles at 16.78 MHz)
        self.psg_seq_acc += cycles;
        if self.psg_seq_acc >= 32_768 {
            while self.psg_seq_acc >= 32_768 {
                self.psg_seq_acc -= 32_768;
                self.step_frame_sequencer();
            }
        }

        // Exact integer fixed-point sample pacing (zero floating-point overhead per instruction)
        self.sample_acc += cycles as u64 * SAMPLE_NUM;
        if self.sample_acc >= SAMPLE_DEN {
            while self.sample_acc >= SAMPLE_DEN {
                self.sample_acc -= SAMPLE_DEN;
                let (l, r) = self.mix_sample();
                if self.samples.len() + 2 <= MAX_BUFFER_SAMPLES {
                    self.samples.push_back(l);
                    self.samples.push_back(r);
                }
            }
        }
    }

    fn step_frame_sequencer(&mut self) {
        let step = self.psg_seq_step;
        self.psg_seq_step = (self.psg_seq_step + 1) & 7;

        // Length counters (even steps)
        if (step & 1) == 0 {
            if (self.nr14 & 0x40) != 0 && self.ch1_len > 0 {
                self.ch1_len -= 1;
                if self.ch1_len == 0 { self.ch1_enabled = false; }
            }
            if (self.nr24 & 0x40) != 0 && self.ch2_len > 0 {
                self.ch2_len -= 1;
                if self.ch2_len == 0 { self.ch2_enabled = false; }
            }
            if (self.nr34 & 0x40) != 0 && self.ch3_len > 0 {
                self.ch3_len -= 1;
                if self.ch3_len == 0 { self.ch3_enabled = false; }
            }
            if (self.nr44 & 0x40) != 0 && self.ch4_len > 0 {
                self.ch4_len -= 1;
                if self.ch4_len == 0 { self.ch4_enabled = false; }
            }
        }

        // Sweep (steps 2, 6)
        if step == 2 || step == 6 {
            let period = (self.nr10 >> 4) & 0x07;
            let shift = self.nr10 & 0x07;
            if period > 0 && shift > 0 && self.ch1_enabled {
                if self.ch1_sweep_timer > 0 {
                    self.ch1_sweep_timer -= 1;
                }
                if self.ch1_sweep_timer == 0 {
                    self.ch1_sweep_timer = period as u32;
                    let delta = self.ch1_freq >> shift;
                    let next = if (self.nr10 & 0x08) != 0 {
                        self.ch1_freq.saturating_sub(delta)
                    } else {
                        self.ch1_freq + delta
                    };
                    if next > 2047 {
                        self.ch1_enabled = false;
                    } else {
                        self.ch1_freq = next;
                    }
                }
            }
        }

        // Envelopes (step 7)
        if step == 7 {
            step_env(&mut self.ch1_vol, &mut self.ch1_env_timer, self.nr12);
            step_env(&mut self.ch2_vol, &mut self.ch2_env_timer, self.nr22);
            step_env(&mut self.ch4_vol, &mut self.ch4_env_timer, self.nr42);
        }
    }

    /// Hardware-accurate AGB-001 10-bit mixer matching GBATEK / mGBA:
    /// - Each Direct Sound FIFO (signed 8-bit `-128..=127`) shifts left by 1 (50%) or 2 (100%)
    ///   to signed 10-bit scale (`-512..=508`).
    /// - PSG channels 1–4 (`-15..=+15` each) are summed, scaled by `(SOUNDCNT_L vol + 1) / 8`
    ///   and `SOUNDCNT_H` PSG ratio (`25% / 50% / 100%`) so 1 max PSG channel ≈ 1/4 full scale
    ///   and all 4 max PSG channels ≈ full 10-bit range (`±480`).
    /// - Summed with `SOUNDBIAS`, clamped to `0..=1023`, DC-blocked, RC low-passed (~14.5 kHz),
    ///   and scaled to 16-bit PCM with generous headroom to prevent harsh clipping.
    fn mix_sample(&mut self) -> (i16, i16) {
        if self.muted || (self.soundcnt_x & 0x80) == 0 {
            return (0, 0);
        }

        let mut psg_l = 0i32;
        let mut psg_r = 0i32;
        let panning = (self.soundcnt_l >> 8) as u8;

        // Channel 1 (square + sweep, 4× sub-sample anti-aliased)
        if self.ch1_enabled && self.ch1_vol > 0 {
            let freq = 131_072.0 / (2048.0 - self.ch1_freq as f64).max(1.0);
            let duty = duty_ratio(self.nr11 >> 6);
            let dp = freq / (SAMPLE_RATE as f64 * 4.0);
            let mut acc = 0i32;
            for _ in 0..4 {
                self.ch1_phase = (self.ch1_phase + dp) % 1.0;
                acc += if self.ch1_phase < duty { self.ch1_vol as i32 } else { -(self.ch1_vol as i32) };
            }
            let s = acc / 4;
            if (panning & 0x10) != 0 { psg_l += s; }
            if (panning & 0x01) != 0 { psg_r += s; }
        }

        // Channel 2 (square, 4× sub-sample anti-aliased)
        if self.ch2_enabled && self.ch2_vol > 0 {
            let raw = (self.nr23 as u16) | (((self.nr24 & 0x07) as u16) << 8);
            let freq = 131_072.0 / (2048.0 - raw as f64).max(1.0);
            let duty = duty_ratio(self.nr21 >> 6);
            let dp = freq / (SAMPLE_RATE as f64 * 4.0);
            let mut acc = 0i32;
            for _ in 0..4 {
                self.ch2_phase = (self.ch2_phase + dp) % 1.0;
                acc += if self.ch2_phase < duty { self.ch2_vol as i32 } else { -(self.ch2_vol as i32) };
            }
            let s = acc / 4;
            if (panning & 0x20) != 0 { psg_l += s; }
            if (panning & 0x02) != 0 { psg_r += s; }
        }

        // Channel 3 (wave — 32-step single bank or 64-step dual bank, centered -15..=+15)
        if self.ch3_enabled && (self.nr30 & 0x80) != 0 {
            let raw = (self.nr33 as u16) | (((self.nr34 & 0x07) as u16) << 8);
            let freq = 65_536.0 / (2048.0 - raw as f64).max(1.0);
            let dual_bank = (self.nr30 & 0x20) != 0;
            let total_steps = if dual_bank { 64.0 } else { 32.0 };
            self.ch3_phase = (self.ch3_phase + freq * 32.0 / SAMPLE_RATE as f64) % total_steps;
            let step_idx = self.ch3_phase as usize;
            let (bank, idx) = if dual_bank {
                (if step_idx >= 32 { 16 } else { 0 }, step_idx & 31)
            } else {
                (if (self.nr30 & 0x40) != 0 { 16 } else { 0 }, step_idx & 31)
            };
            let byte = self.wave_ram[bank + idx / 2];
            let nib = if (idx & 1) == 0 { byte >> 4 } else { byte & 0x0F };
            let centered = (nib as i32) * 2 - 15; // exact bipolar -15..=+15 matching ch1/ch2/ch4
            let vol_code = (self.nr32 >> 5) & 0x03;
            let scaled = if (self.nr32 & 0x80) != 0 {
                (centered * 3) / 4 // Force 75%
            } else {
                match vol_code {
                    1 => centered,      // 100%
                    2 => centered >> 1, // 50%
                    3 => centered >> 2, // 25%
                    _ => 0,             // Mute
                }
            };
            if (panning & 0x40) != 0 { psg_l += scaled; }
            if (panning & 0x04) != 0 { psg_r += scaled; }
        }

        // Channel 4 (noise — boxcar-averaged across all LFSR ticks in this sample period)
        if self.ch4_enabled && self.ch4_vol > 0 {
            let div = match self.nr43 & 0x07 {
                0 => 0.5,
                n => n as f64,
            };
            let shift = (self.nr43 >> 4) as u32;
            let freq = 524_288.0 / div / (1u32 << (shift + 1)) as f64;
            self.ch4_phase += freq / SAMPLE_RATE as f64;
            let mut acc = 0i32;
            let mut ticks = 0i32;
            while self.ch4_phase >= 1.0 && ticks < 32 {
                self.ch4_phase -= 1.0;
                let xor = (self.ch4_lfsr & 1) ^ ((self.ch4_lfsr >> 1) & 1);
                self.ch4_lfsr = (self.ch4_lfsr >> 1) | (xor << 14);
                if (self.nr43 & 0x08) != 0 {
                    self.ch4_lfsr = (self.ch4_lfsr & !(1 << 6)) | (xor << 6);
                }
                acc += if (self.ch4_lfsr & 1) == 0 { self.ch4_vol as i32 } else { -(self.ch4_vol as i32) };
                ticks += 1;
            }
            if self.ch4_phase >= 1.0 {
                self.ch4_phase = self.ch4_phase.fract();
            }
            let s = if ticks > 0 {
                acc / ticks
            } else if (self.ch4_lfsr & 1) == 0 {
                self.ch4_vol as i32
            } else {
                -(self.ch4_vol as i32)
            };
            if (panning & 0x80) != 0 { psg_l += s; }
            if (panning & 0x08) != 0 { psg_r += s; }
        }

        // Exact GBATEK / mGBA PSG -> 10-bit DAC scaling:
        // 1 ch max (15) * master (8) * ratio (4) >> 2 = 120 (~1/4 of ±512 full scale)
        // 4 ch max = ±480 (just under ±512)
        let master_r = (self.soundcnt_l & 0x07) as i32 + 1;
        let master_l = ((self.soundcnt_l >> 4) & 0x07) as i32 + 1;
        let psg_ratio = match self.soundcnt_h & 0x03 {
            0 => 1, // 25%
            1 => 2, // 50%
            2 => 4, // 100%
            _ => 0, // prohibited / mute
        };
        let psg_dac_l = (psg_l * master_l * psg_ratio) >> 2;
        let psg_dac_r = (psg_r * master_r * psg_ratio) >> 2;

        // Exact GBATEK Direct Sound FIFO A/B -> 10-bit DAC scaling:
        // signed 8-bit (-128..127) << 2 at 100% (-512..508), << 1 at 50% (-256..254)
        let mut fifo_dac_l = 0i32;
        let mut fifo_dac_r = 0i32;

        let shift_a = if (self.soundcnt_h & 0x04) != 0 { 2 } else { 1 };
        let sa = (self.fifo_a.current_sample as i32) << shift_a;
        if (self.soundcnt_h & 0x0200) != 0 { fifo_dac_l += sa; }
        if (self.soundcnt_h & 0x0100) != 0 { fifo_dac_r += sa; }

        let shift_b = if (self.soundcnt_h & 0x08) != 0 { 2 } else { 1 };
        let sb = (self.fifo_b.current_sample as i32) << shift_b;
        if (self.soundcnt_h & 0x2000) != 0 { fifo_dac_l += sb; }
        if (self.soundcnt_h & 0x1000) != 0 { fifo_dac_r += sb; }

        // Sum + clamp to real 10-bit unsigned DAC range (0..=1023) around SOUNDBIAS
        let bias = (self.soundbias & 0x03FE) as i32;
        let dac_l = (psg_dac_l + fifo_dac_l + bias).clamp(0, 1023) - bias;
        let dac_r = (psg_dac_r + fifo_dac_r + bias).clamp(0, 1023) - bias;

        // Analog output chain: 1-pole DC blocker + ~14.5 kHz RC low-pass (removes PWM/FIFO stair-step aliasing)
        let in_l = dac_l as f32 * 48.0; // ±512 -> ±24,576 PCM headroom
        let in_r = dac_r as f32 * 48.0;

        let hp_l = in_l - self.dc_prev_in_l + 0.996 * self.dc_prev_out_l;
        self.dc_prev_in_l = in_l;
        self.dc_prev_out_l = hp_l;

        let hp_r = in_r - self.dc_prev_in_r + 0.996 * self.dc_prev_out_r;
        self.dc_prev_in_r = in_r;
        self.dc_prev_out_r = hp_r;

        self.lp_l += (hp_l - self.lp_l) * 0.62;
        self.lp_r += (hp_r - self.lp_r) * 0.62;

        (
            self.lp_l.clamp(-32767.0, 32767.0) as i16,
            self.lp_r.clamp(-32767.0, 32767.0) as i16,
        )
    }

    pub fn drain_samples(&mut self, out: &mut Vec<i16>) {
        out.extend(self.samples.drain(..));
    }
}

fn duty_ratio(code: u8) -> f64 {
    match code & 3 {
        0 => 0.125,
        1 => 0.25,
        2 => 0.5,
        _ => 0.75,
    }
}

fn step_env(vol: &mut u8, timer: &mut u32, nr_env: u8) {
    let period = (nr_env & 0x07) as u32;
    if period == 0 {
        return;
    }
    if *timer > 0 {
        *timer -= 1;
    }
    if *timer == 0 {
        *timer = period;
        if (nr_env & 0x08) != 0 {
            if *vol < 15 { *vol += 1; }
        } else if *vol > 0 {
            *vol -= 1;
        }
    }
}
