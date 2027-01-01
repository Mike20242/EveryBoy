/// Super Game Boy (SGB) and Super Game Boy 2 (SGB2) ICD2 / SNES-side
/// packet receiver, palette/attribute engine, 256x224 border renderer, and
/// SameBoy-ported SGB boot animation & FM jingle.
///
/// Boot animation logo data, `render_boot_animation()`, `render_jingle()`, and
/// border transition timing adapted from SameBoy (https://github.com/LIJI32/SameBoy),
/// Expat (MIT) License — Copyright (c) 2015-2026 Lior Halphon.

use crate::ppu::{SCREEN_HEIGHT as GB_H, SCREEN_WIDTH as GB_W};
use crate::sgb_border::{
    SGB_DEFAULT_BORDER_PALETTE, SGB_DEFAULT_BORDER_TILEMAP, SGB_DEFAULT_BORDER_TILES,
};
use crate::sgb_logo::{SGB_ANIM_LOGO, SGB_ANIM_LOGO_HEIGHT};

pub const SGB_SCREEN_WIDTH: usize = 256;
pub const SGB_SCREEN_HEIGHT: usize = 224;
pub const SGB_FRAMEBUFFER_BYTES: usize = SGB_SCREEN_WIDTH * SGB_SCREEN_HEIGHT * 4;
pub const SGB_INTRO_ANIMATION_LENGTH: u32 = 200;

const GB_OFFSET_X: usize = (SGB_SCREEN_WIDTH - GB_W) / 2; // 48
const GB_OFFSET_Y: usize = (SGB_SCREEN_HEIGHT - GB_H) / 2; // 40

/// Classic Super Game Boy selectable preset palettes (BGR555, 4 shades each).
pub const SGB_BUILTIN_PALETTES: [([u16; 4], &str); 8] = [
    ([0x67BF, 0x265B, 0x10B5, 0x2866], "SGB 1A (Classic)"),
    ([0x53FF, 0x369D, 0x252E, 0x1043], "SGB 1B (Warm)"),
    ([0x7FDD, 0x6AD3, 0x4589, 0x1C83], "SGB2 (Cool Slate)"),
    ([0x2FFC, 0x1F56, 0x0DA8, 0x0482], "Game Boy Green"),
    ([0x7F57, 0x5210, 0x2948, 0x0822], "Ocean Blue"),
    ([0x5FBF, 0x3E7B, 0x1D11, 0x0846], "Sunset Peach"),
    ([0x779B, 0x5632, 0x34CA, 0x1443], "Soft Lavender"),
    ([0x739C, 0x5294, 0x294A, 0x0421], "Monochrome"),
];

#[derive(Clone, Debug)]
pub struct SgbState {
    pub is_sgb2: bool,

    // JOYP serial packet receiver
    prev_p1: u8,
    receiving: bool,
    bit_index: usize,
    packet_buf: [u8; 16],
    packets: [[u8; 16]; 7],
    packet_idx: usize,
    packets_expected: usize,
    pub packets_received: u64,
    pub commands_received: u64,

    // Cartridge SGB support flag (header 0x0146 == 0x03 && 0x014B == 0x33)
    pub sgb_enhanced: bool,

    // Multiplayer controller ID polling (MLT_REQ)
    mlt_count: u8,   // 0 = 1P, 1 = 2P, 3 = 4P
    mlt_current: u8, // 0..=mlt_count

    // Palette priority (`PAL_PRI`, command 0x19)
    pub palette_priority: bool,
    pub builtin_palette_idx: usize,

    // 4 active 4-color RGB555 palettes + 512 system palettes from PAL_TRN
    pub palettes: [[u16; 4]; 4],
    system_palettes: Box<[[u16; 4]; 512]>,

    // 20x18 tile attribute grid (values 0..=3) + 45 stored attribute files
    pub attr_map: [[u8; 20]; 18],
    attr_files: Box<[[[u8; 20]; 18]; 45]>,

    // 256 SNES 4bpp border tiles (32 bytes each) + 32x28 tilemap + 4x16-color palettes
    border_tiles: Box<[[u8; 32]; 256]>,
    border_map: Box<[u16; 32 * 28]>,
    border_pals: [[u16; 16]; 4],
    border_rgba: Box<[u8; SGB_FRAMEBUFFER_BYTES]>,
    pending_border_rgba: Box<[u8; SGB_FRAMEBUFFER_BYTES]>,
    border_animation: u8, // SameBoy 105 -> 64 (hold) -> 32 (fade out & swap) -> 0 (fade in)
    pub has_border: bool,
    custom_border_started: bool,
    has_chr_lo: bool,
    has_pct: bool,

    // Display mask (0=normal, 1=freeze, 2=black, 3=color 0) + dedicated frozen buffer
    pub mask_mode: u8,
    frozen_screen: Box<[u8; GB_W * GB_H * 4]>,

    // SameBoy intro animation & FM jingle state
    pub boot_frame: u32,
    pub rom_loaded: bool,
    jingle_phases: [f64; 7],
    sweep_phase: f64,
    sweep_prev_sample: f64,
    rng_state: u32,

    pub framebuffer: Vec<u8>,
}

impl SgbState {
    pub fn new(is_sgb2: bool) -> Self {
        let default_idx = 0;
        let pal = SGB_BUILTIN_PALETTES[default_idx].0;
        let mut s = Self {
            is_sgb2,
            prev_p1: 0x30,
            receiving: false,
            bit_index: 0,
            packet_buf: [0; 16],
            packets: [[0; 16]; 7],
            packet_idx: 0,
            packets_expected: 0,
            packets_received: 0,
            commands_received: 0,
            sgb_enhanced: true,
            mlt_count: 0,
            mlt_current: 0,
            palette_priority: false,
            builtin_palette_idx: default_idx,
            palettes: [pal; 4],
            system_palettes: Box::new([[0; 4]; 512]),
            attr_map: [[0; 20]; 18],
            attr_files: Box::new([[[0; 20]; 18]; 45]),
            border_tiles: Box::new([[0; 32]; 256]),
            border_map: Box::new([0; 32 * 28]),
            border_pals: [[0; 16]; 4],
            border_rgba: Box::new([0; SGB_FRAMEBUFFER_BYTES]),
            pending_border_rgba: Box::new([0; SGB_FRAMEBUFFER_BYTES]),
            border_animation: 0,
            has_border: false,
            custom_border_started: false,
            has_chr_lo: false,
            has_pct: false,
            mask_mode: 0,
            frozen_screen: Box::new([0; GB_W * GB_H * 4]),
            boot_frame: 0,
            rom_loaded: false,
            jingle_phases: [0.0; 7],
            sweep_phase: 0.0,
            sweep_prev_sample: 0.0,
            rng_state: 0xACE1_u32,
            framebuffer: vec![0; SGB_FRAMEBUFFER_BYTES],
        };
        s.fill_alpha();
        s.load_default_border();
        s
    }

    /// Loads SameBoy's default DMG-style SGB/SGB2 border (`sgb_border.rs`):
    /// - SGB1: deletes the "2" tiles and re-centers the bottom "Super SAMEBOY" row.
    /// - SGB2: keeps the full "Super SAMEBOY 2" row.
    fn load_default_border(&mut self) {
        self.border_pals = [[0; 16]; 4];
        self.border_pals[0].copy_from_slice(&SGB_DEFAULT_BORDER_PALETTE);
        self.border_map.copy_from_slice(&SGB_DEFAULT_BORDER_TILEMAP);
        for (t, chunk) in SGB_DEFAULT_BORDER_TILES.chunks_exact(32).enumerate() {
            self.border_tiles[t].copy_from_slice(chunk);
        }

        if !self.is_sgb2 {
            // Delete the "2" tiles (cols 25..=26, rows 25..=27) and shift rows 25..=27 right by 1
            let blank = self.border_map[0];
            for row in 25..=27 {
                self.border_map[row * 32 + 25] = blank;
                self.border_map[row * 32 + 26] = blank;
            }
            let start = 25 * 32;
            let len = 32 * 3 - 1;
            self.border_map.copy_within(start..start + len, start + 1);
        }

        let mut rendered = Box::new([0u8; SGB_FRAMEBUFFER_BYTES]);
        self.render_border_into(&mut rendered);
        self.border_rgba = rendered;
        self.has_border = true;
    }

    fn fill_alpha(&mut self) {
        for px in self.framebuffer.chunks_exact_mut(4) {
            px[0] = 0;
            px[1] = 0;
            px[2] = 0;
            px[3] = 0xFF;
        }
    }

    pub fn reset(&mut self) {
        let is_sgb2 = self.is_sgb2;
        let rom_loaded = self.rom_loaded;
        let sgb_enhanced = self.sgb_enhanced;
        let builtin_idx = self.builtin_palette_idx;
        *self = Self::new(is_sgb2);
        self.rom_loaded = rom_loaded;
        self.sgb_enhanced = sgb_enhanced;
        self.set_builtin_palette(builtin_idx);
    }

    /// Cycles or selects one of the built-in SGB color palettes.
    pub fn set_builtin_palette(&mut self, index: usize) {
        let idx = index % SGB_BUILTIN_PALETTES.len();
        self.builtin_palette_idx = idx;
        let p = SGB_BUILTIN_PALETTES[idx].0;
        self.palettes = [p; 4];
    }

    /// Exact port of SameBoy's `render_jingle()` (7-note FM chord arpeggio + FM noise sweep).
    pub fn mix_boot_audio(&mut self, samples: &mut [i16], muted: bool) {
        const SR: f64 = 48_000.0;
        const FREQS: [f64; 7] = [
            466.16,  // Bb4
            587.33,  // D5
            698.46,  // F5
            830.61,  // Ab5
            1046.50, // C6
            1244.51, // Eb6
            1567.98, // G6
        ];

        if muted || samples.is_empty() || self.boot_frame >= SGB_INTRO_ANIMATION_LENGTH {
            return;
        }

        let intro = self.boot_frame as i32;
        let jingle_stage = (intro - 64) / 3;
        let mut sweep_cutoff_ratio = (2000.0 * 2.0_f64.powf(intro as f64 / 20.0)) / SR;
        let sweep_phase_shift = (1000.0 * 2.0_f64.powf(intro as f64 / 40.0)) / SR;
        if sweep_cutoff_ratio > 1.0 {
            sweep_cutoff_ratio = 1.0;
        }

        let fade_out = if intro > 100 {
            ((SGB_INTRO_ANIMATION_LENGTH as i32 - intro) as f64
                / (SGB_INTRO_ANIMATION_LENGTH as f64 - 100.0))
                .powi(3)
        } else {
            1.0
        };
        let sweep_env = if intro < 120 {
            ((120 - intro) as f64 / 120.0).powi(2) * 0.8
        } else {
            0.0
        };

        for frame in samples.chunks_exact_mut(2) {
            let mut sample = 0.0_f64;
            let active_notes = jingle_stage.clamp(0, 7) as usize;
            for f in 0..active_notes {
                let amp = (0.75 * 0.5_f64.powi(jingle_stage - f as i32) + 0.25) / 5.0;
                sample += fm_synth(self.jingle_phases[f]) * amp;
                self.jingle_phases[f] += FREQS[f] / SR;
            }
            sample *= fade_out;

            if sweep_env > 0.0 {
                let next = fm_sweep(self.sweep_phase) * 0.3 + self.next_rand_signed() * 0.7;
                self.sweep_phase += sweep_phase_shift;
                self.sweep_prev_sample =
                    next * sweep_cutoff_ratio + self.sweep_prev_sample * (1.0 - sweep_cutoff_ratio);
                sample += self.sweep_prev_sample * sweep_env;
            }

            let pcm = (sample * 18_432.0) as i32;
            frame[0] = (frame[0] as i32 + pcm).clamp(-32767, 32767) as i16;
            frame[1] = (frame[1] as i32 + pcm).clamp(-32767, 32767) as i16;
        }
    }

    #[inline]
    fn next_rand_signed(&mut self) -> f64 {
        let mut x = self.rng_state;
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        self.rng_state = x;
        (((x % 0x10001) as i32) - 0x8000) as f64 / 32768.0
    }

    /// Returns the active controller ID bits (0x0F..0x0C) when `JOYP` has both lines deselected.
    #[inline]
    pub fn read_joyp_id(&self) -> u8 {
        0x0F - (self.mlt_current & 0x03)
    }

    /// Feeds a `JOYP` (`0xFF00`) write into the SGB ICD2 packet state machine.
    pub fn on_joyp_write(
        &mut self,
        val: u8,
        ignore_commands: bool,
        vram0: &[u8; 0x2000],
        lcdc: u8,
    ) {
        let p1 = val & 0x30;
        let prev = self.prev_p1;
        self.prev_p1 = p1;

        // Advance MLT_REQ player ID on P14 rising edge while P15 is high (Pan Docs / SameBoy)
        if self.mlt_count > 0 && (prev & 0x10) == 0 && (p1 & 0x10) != 0 && (p1 & 0x20) != 0 {
            self.mlt_current = (self.mlt_current + 1) & self.mlt_count;
        }

        // RESET pulse: both P14 and P15 pulled low (0x00)
        if p1 == 0x00 {
            self.receiving = true;
            self.bit_index = 0;
            self.packet_buf = [0; 16];
            return;
        }

        if !self.receiving {
            return;
        }

        // Data pulse: P14=0,P15=1 (0x20) -> bit 0; P14=1,P15=0 (0x10) -> bit 1
        if prev == 0x30 && (p1 == 0x20 || p1 == 0x10) {
            let bit = if p1 == 0x10 { 1u8 } else { 0u8 };
            if self.bit_index < 128 {
                let byte_i = self.bit_index >> 3;
                let bit_i = self.bit_index & 7;
                if bit != 0 {
                    self.packet_buf[byte_i] |= 1 << bit_i;
                }
                self.bit_index += 1;
            } else {
                // 129th pulse is the stop bit -> packet complete
                self.receiving = false;
                self.packets_received += 1;
                if !ignore_commands && self.sgb_enhanced {
                    self.accept_packet(vram0, lcdc);
                }
            }
        }
    }

    fn accept_packet(&mut self, vram0: &[u8; 0x2000], lcdc: u8) {
        if self.packet_idx == 0 {
            let len = (self.packet_buf[0] & 0x07) as usize;
            if len == 0 || len > 7 {
                return;
            }
            self.packets_expected = len;
        }
        self.packets[self.packet_idx] = self.packet_buf;
        self.packet_idx += 1;
        if self.packet_idx >= self.packets_expected {
            let cmd = self.packets[0][0] >> 3;
            let count = self.packets_expected;
            self.packet_idx = 0;
            self.packets_expected = 0;
            self.execute_command(cmd, count, vram0, lcdc);
        }
    }

    fn execute_command(&mut self, cmd: u8, count: usize, vram0: &[u8; 0x2000], lcdc: u8) {
        self.commands_received += 1;
        match cmd {
            0x00 => self.load_pal_pair(0, 1), // PAL01
            0x01 => self.load_pal_pair(2, 3), // PAL23
            0x02 => self.load_pal_pair(0, 3), // PAL03
            0x03 => self.load_pal_pair(1, 2), // PAL12
            0x04 => self.cmd_attr_blk(count), // ATTR_BLK
            0x05 => self.cmd_attr_lin(count), // ATTR_LIN
            0x06 => self.cmd_attr_div(),      // ATTR_DIV
            0x07 => self.cmd_attr_chr(count), // ATTR_CHR
            0x0A => self.cmd_pal_set(),       // PAL_SET
            0x0B => self.cmd_pal_trn(vram0, lcdc), // PAL_TRN
            0x0C | 0x0E | 0x0F | 0x10 => {}   // ATRC_EN / ICON_EN / DATA_SND / DATA_TRN
            0x11 => {
                // MLT_REQ
                let req = self.packets[0][1] & 0x03;
                self.mlt_count = req;
                self.mlt_current = 0;
            }
            0x13 => self.cmd_chr_trn(vram0, lcdc),  // CHR_TRN
            0x14 => self.cmd_pct_trn(vram0, lcdc),  // PCT_TRN
            0x15 => self.cmd_attr_trn(vram0, lcdc), // ATTR_TRN
            0x16 => self.cmd_attr_set(),            // ATTR_SET
            0x17 => {
                // MASK_EN (0=normal, 1=freeze, 2=black, 3=color 0)
                let next_mask = self.packets[0][1] & 0x03;
                if next_mask == 1 && self.mask_mode != 1 {
                    self.capture_frozen_screen();
                }
                self.mask_mode = next_mask;
            }
            0x19 => {
                // PAL_PRI (palette priority)
                self.palette_priority = (self.packets[0][1] & 0x01) != 0;
            }
            _ => {}
        }
    }

    fn capture_frozen_screen(&mut self) {
        for y in 0..GB_H {
            let src = ((y + GB_OFFSET_Y) * SGB_SCREEN_WIDTH + GB_OFFSET_X) * 4;
            let dst = y * GB_W * 4;
            self.frozen_screen[dst..dst + GB_W * 4]
                .copy_from_slice(&self.framebuffer[src..src + GB_W * 4]);
        }
    }

    fn load_pal_pair(&mut self, a: usize, b: usize) {
        let p = &self.packets[0];
        let c0 = u16::from_le_bytes([p[1], p[2]]) & 0x7FFF;
        for pal in 0..4 {
            self.palettes[pal][0] = c0;
        }
        for i in 1..4 {
            self.palettes[a][i] = u16::from_le_bytes([p[1 + i * 2], p[2 + i * 2]]) & 0x7FFF;
            self.palettes[b][i] = u16::from_le_bytes([p[7 + i * 2], p[8 + i * 2]]) & 0x7FFF;
        }
    }

    fn cmd_pal_set(&mut self) {
        let p = &self.packets[0];
        for i in 0..4 {
            let idx = (u16::from_le_bytes([p[1 + i * 2], p[2 + i * 2]]) & 0x01FF) as usize;
            self.palettes[i] = self.system_palettes[idx];
        }
        let shared = self.palettes[0][0];
        for i in 1..4 {
            self.palettes[i][0] = shared;
        }
        let flags = p[9];
        if (flags & 0x80) != 0 {
            let file_idx = (flags & 0x3F).min(44) as usize;
            self.attr_map = self.attr_files[file_idx];
        }
        if (flags & 0x40) != 0 {
            self.mask_mode = 0;
        }
    }

    fn cmd_attr_blk(&mut self, count: usize) {
        let total_bytes = count * 16;
        let get = |idx: usize| -> u8 {
            if idx < total_bytes {
                self.packets[idx >> 4][idx & 15]
            } else {
                0
            }
        };
        let n = get(1) as usize;
        for i in 0..n {
            let base = 2 + i * 6;
            let ctrl = get(base);
            let pals = get(base + 1);
            let x1 = (get(base + 2) & 0x1F).min(19) as usize;
            let y1 = (get(base + 3) & 0x1F).min(17) as usize;
            let x2 = (get(base + 4) & 0x1F).min(19) as usize;
            let y2 = (get(base + 5) & 0x1F).min(17) as usize;

            let (lx, rx) = (x1.min(x2), x1.max(x2));
            let (ty, by) = (y1.min(y2), y1.max(y2));
            let inside = (ctrl & 0x01) != 0;
            let border = (ctrl & 0x02) != 0;
            let outside = (ctrl & 0x04) != 0;
            let pal_in = pals & 0x03;
            let pal_bd = (pals >> 2) & 0x03;
            let pal_out = (pals >> 4) & 0x03;

            for y in 0..18 {
                for x in 0..20 {
                    let is_in = x > lx && x < rx && y > ty && y < by;
                    let is_out = x < lx || x > rx || y < ty || y > by;
                    if is_in {
                        if inside { self.attr_map[y][x] = pal_in; }
                    } else if is_out {
                        if outside { self.attr_map[y][x] = pal_out; }
                    } else if border {
                        self.attr_map[y][x] = pal_bd;
                    } else if inside {
                        self.attr_map[y][x] = pal_in;
                    } else if outside {
                        self.attr_map[y][x] = pal_out;
                    }
                }
            }
        }
    }

    fn cmd_attr_lin(&mut self, count: usize) {
        let total = count * 16;
        let get = |idx: usize| -> u8 {
            if idx < total { self.packets[idx >> 4][idx & 15] } else { 0 }
        };
        let n = get(1) as usize;
        for i in 0..n {
            let b = get(2 + i);
            let line = (b & 0x1F) as usize;
            let pal = (b >> 5) & 0x03;
            if (b & 0x80) != 0 {
                if line < 18 {
                    for x in 0..20 { self.attr_map[line][x] = pal; }
                }
            } else if line < 20 {
                for y in 0..18 { self.attr_map[y][line] = pal; }
            }
        }
    }

    fn cmd_attr_div(&mut self) {
        let p = &self.packets[0];
        let pal_hi = p[1] & 0x03;
        let pal_lo = (p[1] >> 2) & 0x03;
        let pal_line = (p[1] >> 4) & 0x03;
        let horiz = (p[1] & 0x40) != 0;
        let div = (p[2] & 0x1F) as usize;
        for y in 0..18 {
            for x in 0..20 {
                let c = if horiz { y } else { x };
                self.attr_map[y][x] = if c < div {
                    pal_lo
                } else if c > div {
                    pal_hi
                } else {
                    pal_line
                };
            }
        }
    }

    fn cmd_attr_chr(&mut self, count: usize) {
        let total = count * 16;
        let get = |idx: usize| -> u8 {
            if idx < total { self.packets[idx >> 4][idx & 15] } else { 0 }
        };
        let mut x = (get(1) & 0x1F).min(19) as usize;
        let mut y = (get(2) & 0x1F).min(17) as usize;
        let n = u16::from_le_bytes([get(3), get(4)]) as usize;
        let vert = get(5) != 0;
        for i in 0..n {
            let byte = get(6 + (i >> 2));
            let shift = 6 - (i & 3) * 2;
            let pal = (byte >> shift) & 0x03;
            self.attr_map[y][x] = pal;
            if vert {
                y += 1;
                if y >= 18 {
                    y = 0;
                    x = (x + 1) % 20;
                }
            } else {
                x += 1;
                if x >= 20 {
                    x = 0;
                    y = (y + 1) % 18;
                }
            }
        }
    }

    fn read_vram_transfer(vram0: &[u8; 0x2000], lcdc: u8) -> [u8; 4096] {
        let mut out = [0u8; 4096];
        let map_base: usize = if (lcdc & 0x08) != 0 { 0x1C00 } else { 0x1800 };
        let unsigned_tiles = (lcdc & 0x10) != 0;
        let mut dst = 0usize;
        for ty in 0..18usize {
            for tx in 0..20usize {
                if dst >= 4096 {
                    return out;
                }
                let tile_id = vram0[map_base + ty * 32 + tx];
                let tile_addr = if unsigned_tiles {
                    (tile_id as usize) * 16
                } else {
                    (0x1000i32 + (tile_id as i8 as i32) * 16) as usize
                };
                if tile_addr + 16 <= vram0.len() {
                    let take = (4096 - dst).min(16);
                    out[dst..dst + take].copy_from_slice(&vram0[tile_addr..tile_addr + take]);
                }
                dst += 16;
            }
        }
        out
    }

    fn cmd_pal_trn(&mut self, vram0: &[u8; 0x2000], lcdc: u8) {
        let buf = Self::read_vram_transfer(vram0, lcdc);
        for p in 0..512 {
            for c in 0..4 {
                let off = p * 8 + c * 2;
                self.system_palettes[p][c] = u16::from_le_bytes([buf[off], buf[off + 1]]) & 0x7FFF;
            }
        }
    }

    fn cmd_attr_trn(&mut self, vram0: &[u8; 0x2000], lcdc: u8) {
        let buf = Self::read_vram_transfer(vram0, lcdc);
        for f in 0..45 {
            let base = f * 90;
            for y in 0..18 {
                for g in 0..5 {
                    let byte = buf[base + y * 5 + g];
                    for k in 0..4 {
                        self.attr_files[f][y][g * 4 + k] = (byte >> (6 - k * 2)) & 0x03;
                    }
                }
            }
        }
    }

    fn cmd_attr_set(&mut self) {
        let flags = self.packets[0][1];
        let idx = (flags & 0x3F).min(44) as usize;
        self.attr_map = self.attr_files[idx];
        if (flags & 0x40) != 0 {
            self.mask_mode = 0;
        }
    }

    fn ensure_custom_border_buffers_cleared(&mut self) {
        if !self.custom_border_started {
            self.border_tiles.fill([0; 32]);
            self.border_map.fill(0);
            self.border_pals = [[0; 16]; 4];
            self.custom_border_started = true;
        }
    }

    fn cmd_chr_trn(&mut self, vram0: &[u8; 0x2000], lcdc: u8) {
        self.ensure_custom_border_buffers_cleared();
        let buf = Self::read_vram_transfer(vram0, lcdc);
        let hi = (self.packets[0][1] & 0x01) != 0;
        let base_tile = if hi { 128 } else { 0 };
        for t in 0..128 {
            self.border_tiles[base_tile + t].copy_from_slice(&buf[t * 32..t * 32 + 32]);
        }
        if !hi {
            self.has_chr_lo = true;
        }
        if self.has_chr_lo && self.has_pct {
            self.render_border_to_pending();
            self.border_animation = 105;
        }
    }

    fn cmd_pct_trn(&mut self, vram0: &[u8; 0x2000], lcdc: u8) {
        self.ensure_custom_border_buffers_cleared();
        let buf = Self::read_vram_transfer(vram0, lcdc);
        for i in 0..(32 * 28) {
            self.border_map[i] = u16::from_le_bytes([buf[i * 2], buf[i * 2 + 1]]);
        }
        let pal_base = 0x0800;
        for p in 0..4 {
            for c in 0..16 {
                let off = pal_base + p * 32 + c * 2;
                self.border_pals[p][c] = u16::from_le_bytes([buf[off], buf[off + 1]]) & 0x7FFF;
            }
        }
        self.has_pct = true;
        if self.has_chr_lo && self.has_pct {
            self.render_border_to_pending();
            self.border_animation = 105;
        }
    }

    /// Renders a custom 32x28 SNES 4bpp border transferred via `CHR_TRN` + `PCT_TRN`.
    fn render_border_to_pending(&mut self) {
        let mut rendered = Box::new([0u8; SGB_FRAMEBUFFER_BYTES]);
        self.render_border_into(&mut rendered);
        self.pending_border_rgba = rendered;
    }

    /// Rasterizes the active 32x28 SNES 4bpp border into a 256x224 RGBA buffer.
    ///
    /// Color index 0 and unused tile entries are left transparent (`alpha = 0`) so
    /// `composite_gb_frame()` dynamically fills them with the shared SNES CGRAM[0]
    /// backdrop color (`palettes[0][0]`), matching real SGB hardware.
    fn render_border_into(&self, dst: &mut [u8; SGB_FRAMEBUFFER_BYTES]) {
        dst.fill(0);
        for ty in 0..28usize {
            for tx in 0..32usize {
                let entry = self.border_map[ty * 32 + tx];
                if (entry & 0x0300) != 0 {
                    continue; // Unused tile
                }
                let tile_idx = (entry & 0x00FF) as usize;
                let pal_idx = ((entry >> 10) & 0x03) as usize;
                let hflip = (entry & 0x4000) != 0;
                let vflip = (entry & 0x8000) != 0;
                let tile = &self.border_tiles[tile_idx];

                for py in 0..8usize {
                    let sy = if vflip { 7 - py } else { py };
                    let p0 = tile[sy * 2];
                    let p1 = tile[sy * 2 + 1];
                    let p2 = tile[16 + sy * 2];
                    let p3 = tile[16 + sy * 2 + 1];
                    let y = ty * 8 + py;
                    for px in 0..8usize {
                        let sx = if hflip { px } else { 7 - px };
                        let ci = (((p3 >> sx) & 1) << 3)
                            | (((p2 >> sx) & 1) << 2)
                            | (((p1 >> sx) & 1) << 1)
                            | ((p0 >> sx) & 1);
                        if ci == 0 {
                            continue;
                        }
                        let color = self.border_pals[pal_idx][ci as usize];
                        let x = tx * 8 + px;
                        let rgba = rgb555_to_rgba(color);
                        let off = (y * SGB_SCREEN_WIDTH + x) * 4;
                        dst[off..off + 4].copy_from_slice(&rgba);
                    }
                }
            }
        }
    }

    /// Exact port of SameBoy's `render_boot_animation()` using `sgb_logo::SGB_ANIM_LOGO`.
    fn render_sameboy_boot_animation(&mut self) {
        let intro = self.boot_frame;
        let fade_blue: u8 = if intro < 48 {
            32
        } else if intro < 80 {
            (80 - intro) as u8
        } else if intro > SGB_INTRO_ANIMATION_LENGTH - 32 {
            (intro - (SGB_INTRO_ANIMATION_LENGTH - 32)) as u8
        } else {
            0
        };
        let fade_red: u8 = if intro > SGB_INTRO_ANIMATION_LENGTH - 32 {
            (intro - (SGB_INTRO_ANIMATION_LENGTH - 32)) as u8
        } else {
            0
        };

        let colors = [
            rgb555_to_rgba(0x0000),
            rgb555_with_fade(0x14A5, fade_blue),
            rgb555_with_fade(0x54E0, fade_blue),
            rgb555_with_fade(0x0019, fade_red),
            rgb555_to_rgba(0x0011),
            rgb555_to_rgba(0x0009),
        ];

        let y_min = (GB_H - SGB_ANIM_LOGO_HEIGHT) / 2;
        let y_max = y_min + SGB_ANIM_LOGO_HEIGHT;
        let sweep_edge = (intro as i32) / 2;

        for y in 0..GB_H {
            let dst_row = (y + GB_OFFSET_Y) * SGB_SCREEN_WIDTH + GB_OFFSET_X;
            if y < y_min || y >= y_max {
                for x in 0..GB_W {
                    let off = (dst_row + x) * 4;
                    self.framebuffer[off..off + 4].copy_from_slice(&colors[0]);
                }
            } else {
                let src_row = (y - y_min) * GB_W;
                for x in 0..GB_W {
                    let raw = SGB_ANIM_LOGO[src_row + x];
                    let ci = if raw >= 3 {
                        let c = raw as i32;
                        if c == sweep_edge - 3 {
                            5
                        } else if c == sweep_edge - 4 {
                            4
                        } else if c < sweep_edge - 4 {
                            3
                        } else {
                            0
                        }
                    } else {
                        raw as usize
                    };
                    let off = (dst_row + x) * 4;
                    self.framebuffer[off..off + 4].copy_from_slice(&colors[ci]);
                }
            }
        }
    }

    /// Composites the 256x224 border (clean matte black if no custom border is uploaded)
    /// and the centered 160x144 window (SameBoy intro animation for frames 0..200, then GB video).
    pub fn composite_gb_frame(&mut self, shade_indices: &[u8; GB_W * GB_H]) {
        // Advance SameBoy 2-stage border transition (hold -> fade out -> swap -> fade in)
        // Wait until the SameBoy intro finishes before counting down or swapping borders.
        let border_fade_sub: u8 = if self.boot_frame < SGB_INTRO_ANIMATION_LENGTH {
            0
        } else if self.border_animation == 0 || self.border_animation > 64 {
            if self.border_animation != 0 {
                self.border_animation -= 1;
            }
            0
        } else if self.border_animation > 32 {
            self.border_animation -= 1;
            64 - self.border_animation
        } else {
            self.border_animation -= 1;
            self.border_animation
        };

        if self.boot_frame >= SGB_INTRO_ANIMATION_LENGTH && self.border_animation == 32 {
            self.border_rgba.copy_from_slice(&self.pending_border_rgba[..]);
            self.has_border = true;
        }

        if self.has_border {
            let backdrop = rgb555_to_rgba(self.palettes[0][0]);
            if border_fade_sub == 0 {
                for (dst, src) in self
                    .framebuffer
                    .chunks_exact_mut(4)
                    .zip(self.border_rgba.chunks_exact(4))
                {
                    let col = if src[3] == 0 { backdrop } else { [src[0], src[1], src[2], 0xFF] };
                    dst.copy_from_slice(&col);
                }
            } else {
                let sub = border_fade_sub as u16;
                let dec = (sub << 3) | (sub >> 2);
                for (dst, src) in self
                    .framebuffer
                    .chunks_exact_mut(4)
                    .zip(self.border_rgba.chunks_exact(4))
                {
                    let col = if src[3] == 0 { backdrop } else { [src[0], src[1], src[2], 0xFF] };
                    dst[0] = (col[0] as u16).saturating_sub(dec) as u8;
                    dst[1] = (col[1] as u16).saturating_sub(dec) as u8;
                    dst[2] = (col[2] as u16).saturating_sub(dec) as u8;
                    dst[3] = 0xFF;
                }
            }
        } else {
            // Clean solid matte black frame (zero fake procedural stripes)
            for px in self.framebuffer.chunks_exact_mut(4) {
                px[0] = 0;
                px[1] = 0;
                px[2] = 0;
                px[3] = 0xFF;
            }
        }

        if self.boot_frame < SGB_INTRO_ANIMATION_LENGTH {
            self.render_sameboy_boot_animation();
            return;
        }

        match self.mask_mode {
            1 => {
                // Frozen framebuffer preserved across VRAM transfers
                for y in 0..GB_H {
                    let src = y * GB_W * 4;
                    let dst = ((y + GB_OFFSET_Y) * SGB_SCREEN_WIDTH + GB_OFFSET_X) * 4;
                    self.framebuffer[dst..dst + GB_W * 4]
                        .copy_from_slice(&self.frozen_screen[src..src + GB_W * 4]);
                }
            }
            2 | 3 => {
                let rgba = if self.mask_mode == 2 {
                    [0x00, 0x00, 0x00, 0xFF]
                } else {
                    rgb555_to_rgba(self.palettes[0][0])
                };
                for y in 0..GB_H {
                    let row = (y + GB_OFFSET_Y) * SGB_SCREEN_WIDTH + GB_OFFSET_X;
                    for x in 0..GB_W {
                        let off = (row + x) * 4;
                        self.framebuffer[off..off + 4].copy_from_slice(&rgba);
                    }
                }
            }
            _ => {
                for y in 0..GB_H {
                    let ty = y >> 3;
                    let dst_row = (y + GB_OFFSET_Y) * SGB_SCREEN_WIDTH + GB_OFFSET_X;
                    let src_row = y * GB_W;
                    for x in 0..GB_W {
                        let tx = x >> 3;
                        let pal = (self.attr_map[ty][tx] & 0x03) as usize;
                        let shade = (shade_indices[src_row + x] & 0x03) as usize;
                        let rgba = rgb555_to_rgba(self.palettes[pal][shade]);
                        let off = (dst_row + x) * 4;
                        self.framebuffer[off..off + 4].copy_from_slice(&rgba);
                    }
                }
            }
        }
    }
}

#[inline]
fn rgb555_to_rgba(color: u16) -> [u8; 4] {
    let r5 = (color & 0x1F) as u8;
    let g5 = ((color >> 5) & 0x1F) as u8;
    let b5 = ((color >> 10) & 0x1F) as u8;
    [
        (r5 << 3) | (r5 >> 2),
        (g5 << 3) | (g5 >> 2),
        (b5 << 3) | (b5 >> 2),
        0xFF,
    ]
}

#[inline]
fn rgb555_with_fade(color: u16, fade: u8) -> [u8; 4] {
    let r5 = ((color & 0x1F) as u8).saturating_sub(fade);
    let g5 = (((color >> 5) & 0x1F) as u8).saturating_sub(fade);
    let b5 = (((color >> 10) & 0x1F) as u8).saturating_sub(fade);
    [
        (r5 << 3) | (r5 >> 2),
        (g5 << 3) | (g5 >> 2),
        (b5 << 3) | (b5 >> 2),
        0xFF,
    ]
}

#[inline]
fn fm_synth(phase: f64) -> f64 {
    let tau = std::f64::consts::TAU;
    let p = phase * tau;
    (p.sin() + (p + p.sin()).sin() + (p + (phase * tau * 1.5).sin()).sin() + (p + (phase * tau * 2.0).sin()).sin())
        * 0.25
}

#[inline]
fn fm_sweep(phase: f64) -> f64 {
    let tau = std::f64::consts::TAU;
    let mod_term = (phase * 8.0 * std::f64::consts::PI).sin() * 0.25;
    let base = phase * tau + mod_term;
    let mut ret = 0.0_f64;
    let mut mul = 1.0_f64;
    for i in 0..8 {
        ret += (base * mul).sin() * ((8 - i) as f64 / 36.0);
        mul *= 1.25;
    }
    ret
}
