/// Game Boy Advance 240x160 scanline PPU.
/// Supports video modes 0-5 (tiled, affine, bitmap), sprites (regular & affine, 1D/2D, 4/8bpp),
/// windows (WIN0, WIN1, OBJWIN), color special effects (alpha blend, brighten, darken),
/// exact scanline timing (1232 cycles/line, 228 lines/frame), and optional LCD color correction.

pub const SCREEN_WIDTH: usize = 240;
pub const SCREEN_HEIGHT: usize = 160;
pub const FRAMEBUFFER_BYTES: usize = SCREEN_WIDTH * SCREEN_HEIGHT * 4;

const H_DRAW_CYCLES: u32 = 960;
const H_BLANK_CYCLES: u32 = 272;
const VISIBLE_LINES: u16 = 160;
const TOTAL_LINES: u16 = 228;

pub const IRQ_VBLANK: u16 = 1 << 0;
pub const IRQ_HBLANK: u16 = 1 << 1;
pub const IRQ_VCOUNT: u16 = 1 << 2;

#[derive(Clone, Copy)]
struct LayerPixel {
    color: u16, // BGR555
    prio: u8,   // 0..3 (lower is higher priority)
    kind: u8,   // 0=BG0, 1=BG1, 2=BG2, 3=BG3, 4=OBJ, 5=BD
    semi_transparent: bool,
}

impl LayerPixel {
    const fn backdrop(color: u16) -> Self {
        Self {
            color,
            prio: 4,
            kind: 5,
            semi_transparent: false,
        }
    }
}

pub struct PpuTickResult {
    pub irq_mask: u16,
    pub entered_hblank: bool,
    pub entered_vblank: bool,
}

pub struct GbaPpu {
    pub palette: [u8; 0x400],
    pub vram: [u8; 0x18000],
    pub oam: [u8; 0x400],

    pub dispcnt: u16,
    pub dispstat: u16,
    pub vcount: u16,
    pub bgcnt: [u16; 4],
    pub bghofs: [u16; 4],
    pub bgvofs: [u16; 4],

    // Affine BG2/BG3 parameters (8.8 fixed point matrix, 28-bit signed reference points)
    pub bg_pa: [i16; 2],
    pub bg_pb: [i16; 2],
    pub bg_pc: [i16; 2],
    pub bg_pd: [i16; 2],
    pub bg_x_latch: [i32; 2],
    pub bg_y_latch: [i32; 2],
    pub bg_x_int: [i32; 2],
    pub bg_y_int: [i32; 2],

    pub win0h: u16,
    pub win1h: u16,
    pub win0v: u16,
    pub win1v: u16,
    pub winin: u16,
    pub winout: u16,
    pub mosaic: u16,
    pub bldcnt: u16,
    pub bldalpha: u16,
    pub bldy: u16,

    pub cycle_acc: u32,
    pub in_hblank: bool,
    pub frame_ready: bool,
    pub color_correction: bool,

    pub framebuffer: Vec<u8>,

    // Per-scanline scratch buffers
    top: [LayerPixel; SCREEN_WIDTH],
    bot: [LayerPixel; SCREEN_WIDTH],
    obj_color: [u16; SCREEN_WIDTH],
    obj_prio: [u8; SCREEN_WIDTH],
    obj_semi: [bool; SCREEN_WIDTH],
    obj_win: [bool; SCREEN_WIDTH],
}

impl GbaPpu {
    pub fn new() -> Self {
        let mut framebuffer = vec![0xFF; FRAMEBUFFER_BYTES];
        for px in framebuffer.chunks_exact_mut(4) {
            px[0] = 0x10;
            px[1] = 0x10;
            px[2] = 0x12;
            px[3] = 0xFF;
        }
        Self {
            palette: [0; 0x400],
            vram: [0; 0x18000],
            oam: [0; 0x400],
            dispcnt: 0,
            dispstat: 0,
            vcount: 0,
            bgcnt: [0; 4],
            bghofs: [0; 4],
            bgvofs: [0; 4],
            bg_pa: [0x0100; 2],
            bg_pb: [0; 2],
            bg_pc: [0; 2],
            bg_pd: [0x0100; 2],
            bg_x_latch: [0; 2],
            bg_y_latch: [0; 2],
            bg_x_int: [0; 2],
            bg_y_int: [0; 2],
            win0h: 0,
            win1h: 0,
            win0v: 0,
            win1v: 0,
            winin: 0,
            winout: 0,
            mosaic: 0,
            bldcnt: 0,
            bldalpha: 0,
            bldy: 0,
            cycle_acc: 0,
            in_hblank: false,
            frame_ready: false,
            color_correction: true,
            framebuffer,
            top: [LayerPixel::backdrop(0); SCREEN_WIDTH],
            bot: [LayerPixel::backdrop(0); SCREEN_WIDTH],
            obj_color: [0; SCREEN_WIDTH],
            obj_prio: [4; SCREEN_WIDTH],
            obj_semi: [false; SCREEN_WIDTH],
            obj_win: [false; SCREEN_WIDTH],
        }
    }

    pub fn reset(&mut self) {
        let cc = self.color_correction;
        *self = Self::new();
        self.color_correction = cc;
    }

    #[inline]
    pub fn vram_mirror(offset: usize) -> usize {
        let o = offset & 0x1FFFF;
        if o >= 0x18000 { o - 0x8000 } else { o }
    }

    pub fn read_io_halfword(&self, offset: u32) -> u16 {
        match offset {
            0x000 => self.dispcnt,
            0x004 => {
                let mut st = self.dispstat & 0xFF38;
                if self.vcount >= VISIBLE_LINES && self.vcount < 227 {
                    st |= 1; // VBlank flag
                }
                if self.in_hblank {
                    st |= 2; // HBlank flag
                }
                if self.vcount == (self.dispstat >> 8) {
                    st |= 4; // VCounter flag
                }
                st
            }
            0x006 => self.vcount,
            0x008 => self.bgcnt[0],
            0x00A => self.bgcnt[1],
            0x00C => self.bgcnt[2],
            0x00E => self.bgcnt[3],
            0x048 => self.winin,
            0x04A => self.winout,
            0x050 => self.bldcnt,
            0x052 => self.bldalpha,
            _ => 0,
        }
    }

    pub fn write_io_halfword(&mut self, offset: u32, val: u16) {
        match offset {
            0x000 => self.dispcnt = val,
            0x004 => self.dispstat = (self.dispstat & 0x0007) | (val & 0xFF38),
            0x008 => self.bgcnt[0] = val,
            0x00A => self.bgcnt[1] = val,
            0x00C => self.bgcnt[2] = val,
            0x00E => self.bgcnt[3] = val,
            0x010 => self.bghofs[0] = val & 0x01FF,
            0x012 => self.bgvofs[0] = val & 0x01FF,
            0x014 => self.bghofs[1] = val & 0x01FF,
            0x016 => self.bgvofs[1] = val & 0x01FF,
            0x018 => self.bghofs[2] = val & 0x01FF,
            0x01A => self.bgvofs[2] = val & 0x01FF,
            0x01C => self.bghofs[3] = val & 0x01FF,
            0x01E => self.bgvofs[3] = val & 0x01FF,
            0x020 => self.bg_pa[0] = val as i16,
            0x022 => self.bg_pb[0] = val as i16,
            0x024 => self.bg_pc[0] = val as i16,
            0x026 => self.bg_pd[0] = val as i16,
            0x028 => {
                self.bg_x_latch[0] = (self.bg_x_latch[0] & !0xFFFF) | val as i32;
                self.bg_x_int[0] = sign_extend_28(self.bg_x_latch[0]);
            }
            0x02A => {
                self.bg_x_latch[0] = (self.bg_x_latch[0] & 0xFFFF) | ((val as i32) << 16);
                self.bg_x_int[0] = sign_extend_28(self.bg_x_latch[0]);
            }
            0x02C => {
                self.bg_y_latch[0] = (self.bg_y_latch[0] & !0xFFFF) | val as i32;
                self.bg_y_int[0] = sign_extend_28(self.bg_y_latch[0]);
            }
            0x02E => {
                self.bg_y_latch[0] = (self.bg_y_latch[0] & 0xFFFF) | ((val as i32) << 16);
                self.bg_y_int[0] = sign_extend_28(self.bg_y_latch[0]);
            }
            0x030 => self.bg_pa[1] = val as i16,
            0x032 => self.bg_pb[1] = val as i16,
            0x034 => self.bg_pc[1] = val as i16,
            0x036 => self.bg_pd[1] = val as i16,
            0x038 => {
                self.bg_x_latch[1] = (self.bg_x_latch[1] & !0xFFFF) | val as i32;
                self.bg_x_int[1] = sign_extend_28(self.bg_x_latch[1]);
            }
            0x03A => {
                self.bg_x_latch[1] = (self.bg_x_latch[1] & 0xFFFF) | ((val as i32) << 16);
                self.bg_x_int[1] = sign_extend_28(self.bg_x_latch[1]);
            }
            0x03C => {
                self.bg_y_latch[1] = (self.bg_y_latch[1] & !0xFFFF) | val as i32;
                self.bg_y_int[1] = sign_extend_28(self.bg_y_latch[1]);
            }
            0x03E => {
                self.bg_y_latch[1] = (self.bg_y_latch[1] & 0xFFFF) | ((val as i32) << 16);
                self.bg_y_int[1] = sign_extend_28(self.bg_y_latch[1]);
            }
            0x040 => self.win0h = val,
            0x042 => self.win1h = val,
            0x044 => self.win0v = val,
            0x046 => self.win1v = val,
            0x048 => self.winin = val & 0x3F3F,
            0x04A => self.winout = val & 0x3F3F,
            0x04C => self.mosaic = val,
            0x050 => self.bldcnt = val & 0x3FFF,
            0x052 => self.bldalpha = val & 0x1F1F,
            0x054 => self.bldy = val & 0x001F,
            _ => {}
        }
    }

    /// Byte-granular write to PPU I/O registers (`0x000..=0x05F`).
    /// Preserves the untouched byte of write-only registers (`WIN0H/V`, `WIN1H/V`,
    /// `BGxHOFS/VOFS`, `BGxPA..PD`, `BGxX/Y`, `MOSAIC`, `BLDY`) instead of reading back 0.
    pub fn write_io_byte(&mut self, offset: u32, val: u8) {
        let hi = (offset & 1) != 0;
        let merge = |cur: u16| -> u16 {
            if hi { (cur & 0x00FF) | ((val as u16) << 8) } else { (cur & 0xFF00) | (val as u16) }
        };
        match offset & !1 {
            0x000 => self.dispcnt = merge(self.dispcnt),
            0x004 => {
                let next = merge(self.dispstat);
                self.dispstat = (self.dispstat & 0x0007) | (next & 0xFF38);
            }
            0x008 => self.bgcnt[0] = merge(self.bgcnt[0]),
            0x00A => self.bgcnt[1] = merge(self.bgcnt[1]),
            0x00C => self.bgcnt[2] = merge(self.bgcnt[2]),
            0x00E => self.bgcnt[3] = merge(self.bgcnt[3]),
            0x010 => self.bghofs[0] = merge(self.bghofs[0]) & 0x01FF,
            0x012 => self.bgvofs[0] = merge(self.bgvofs[0]) & 0x01FF,
            0x014 => self.bghofs[1] = merge(self.bghofs[1]) & 0x01FF,
            0x016 => self.bgvofs[1] = merge(self.bgvofs[1]) & 0x01FF,
            0x018 => self.bghofs[2] = merge(self.bghofs[2]) & 0x01FF,
            0x01A => self.bgvofs[2] = merge(self.bgvofs[2]) & 0x01FF,
            0x01C => self.bghofs[3] = merge(self.bghofs[3]) & 0x01FF,
            0x01E => self.bgvofs[3] = merge(self.bgvofs[3]) & 0x01FF,
            0x020 => self.bg_pa[0] = merge(self.bg_pa[0] as u16) as i16,
            0x022 => self.bg_pb[0] = merge(self.bg_pb[0] as u16) as i16,
            0x024 => self.bg_pc[0] = merge(self.bg_pc[0] as u16) as i16,
            0x026 => self.bg_pd[0] = merge(self.bg_pd[0] as u16) as i16,
            0x028 => {
                let lo = merge(self.bg_x_latch[0] as u16);
                self.bg_x_latch[0] = (self.bg_x_latch[0] & !0xFFFF) | lo as i32;
                self.bg_x_int[0] = sign_extend_28(self.bg_x_latch[0]);
            }
            0x02A => {
                let h = merge((self.bg_x_latch[0] >> 16) as u16);
                self.bg_x_latch[0] = (self.bg_x_latch[0] & 0xFFFF) | ((h as i32) << 16);
                self.bg_x_int[0] = sign_extend_28(self.bg_x_latch[0]);
            }
            0x02C => {
                let lo = merge(self.bg_y_latch[0] as u16);
                self.bg_y_latch[0] = (self.bg_y_latch[0] & !0xFFFF) | lo as i32;
                self.bg_y_int[0] = sign_extend_28(self.bg_y_latch[0]);
            }
            0x02E => {
                let h = merge((self.bg_y_latch[0] >> 16) as u16);
                self.bg_y_latch[0] = (self.bg_y_latch[0] & 0xFFFF) | ((h as i32) << 16);
                self.bg_y_int[0] = sign_extend_28(self.bg_y_latch[0]);
            }
            0x030 => self.bg_pa[1] = merge(self.bg_pa[1] as u16) as i16,
            0x032 => self.bg_pb[1] = merge(self.bg_pb[1] as u16) as i16,
            0x034 => self.bg_pc[1] = merge(self.bg_pc[1] as u16) as i16,
            0x036 => self.bg_pd[1] = merge(self.bg_pd[1] as u16) as i16,
            0x038 => {
                let lo = merge(self.bg_x_latch[1] as u16);
                self.bg_x_latch[1] = (self.bg_x_latch[1] & !0xFFFF) | lo as i32;
                self.bg_x_int[1] = sign_extend_28(self.bg_x_latch[1]);
            }
            0x03A => {
                let h = merge((self.bg_x_latch[1] >> 16) as u16);
                self.bg_x_latch[1] = (self.bg_x_latch[1] & 0xFFFF) | ((h as i32) << 16);
                self.bg_x_int[1] = sign_extend_28(self.bg_x_latch[1]);
            }
            0x03C => {
                let lo = merge(self.bg_y_latch[1] as u16);
                self.bg_y_latch[1] = (self.bg_y_latch[1] & !0xFFFF) | lo as i32;
                self.bg_y_int[1] = sign_extend_28(self.bg_y_latch[1]);
            }
            0x03E => {
                let h = merge((self.bg_y_latch[1] >> 16) as u16);
                self.bg_y_latch[1] = (self.bg_y_latch[1] & 0xFFFF) | ((h as i32) << 16);
                self.bg_y_int[1] = sign_extend_28(self.bg_y_latch[1]);
            }
            0x040 => self.win0h = merge(self.win0h),
            0x042 => self.win1h = merge(self.win1h),
            0x044 => self.win0v = merge(self.win0v),
            0x046 => self.win1v = merge(self.win1v),
            0x048 => self.winin = merge(self.winin) & 0x3F3F,
            0x04A => self.winout = merge(self.winout) & 0x3F3F,
            0x04C => self.mosaic = merge(self.mosaic),
            0x050 => self.bldcnt = merge(self.bldcnt) & 0x3FFF,
            0x052 => self.bldalpha = merge(self.bldalpha) & 0x1F1F,
            0x054 => self.bldy = merge(self.bldy) & 0x001F,
            _ => {}
        }
    }

    #[inline]
    pub fn tick(&mut self, cycles: u32) -> PpuTickResult {
        self.cycle_acc += cycles;
        let limit = if self.in_hblank { H_BLANK_CYCLES } else { H_DRAW_CYCLES };
        if self.cycle_acc < limit {
            return PpuTickResult {
                irq_mask: 0,
                entered_hblank: false,
                entered_vblank: false,
            };
        }

        let mut res = PpuTickResult {
            irq_mask: 0,
            entered_hblank: false,
            entered_vblank: false,
        };

        while self.cycle_acc > 0 {
            if !self.in_hblank {
                if self.cycle_acc >= H_DRAW_CYCLES {
                    self.cycle_acc -= H_DRAW_CYCLES;
                    self.in_hblank = true;
                    if self.vcount < VISIBLE_LINES {
                        self.render_scanline(self.vcount as usize);
                        // Increment affine BG internal reference points at end of visible scanline
                        self.bg_x_int[0] = self.bg_x_int[0].wrapping_add(self.bg_pb[0] as i32);
                        self.bg_y_int[0] = self.bg_y_int[0].wrapping_add(self.bg_pd[0] as i32);
                        self.bg_x_int[1] = self.bg_x_int[1].wrapping_add(self.bg_pb[1] as i32);
                        self.bg_y_int[1] = self.bg_y_int[1].wrapping_add(self.bg_pd[1] as i32);
                        res.entered_hblank = true;
                    }
                    if (self.dispstat & 0x10) != 0 {
                        res.irq_mask |= IRQ_HBLANK;
                    }
                } else {
                    break;
                }
            } else if self.cycle_acc >= H_BLANK_CYCLES {
                self.cycle_acc -= H_BLANK_CYCLES;
                self.in_hblank = false;
                self.vcount += 1;
                if self.vcount == VISIBLE_LINES {
                    self.frame_ready = true;
                    res.entered_vblank = true;
                    if (self.dispstat & 0x08) != 0 {
                        res.irq_mask |= IRQ_VBLANK;
                    }
                    // Reload affine BG reference points on VBlank
                    self.bg_x_int[0] = sign_extend_28(self.bg_x_latch[0]);
                    self.bg_y_int[0] = sign_extend_28(self.bg_y_latch[0]);
                    self.bg_x_int[1] = sign_extend_28(self.bg_x_latch[1]);
                    self.bg_y_int[1] = sign_extend_28(self.bg_y_latch[1]);
                } else if self.vcount >= TOTAL_LINES {
                    self.vcount = 0;
                    self.bg_x_int[0] = sign_extend_28(self.bg_x_latch[0]);
                    self.bg_y_int[0] = sign_extend_28(self.bg_y_latch[0]);
                    self.bg_x_int[1] = sign_extend_28(self.bg_x_latch[1]);
                    self.bg_y_int[1] = sign_extend_28(self.bg_y_latch[1]);
                }
                if (self.dispstat & 0x20) != 0 && self.vcount == (self.dispstat >> 8) {
                    res.irq_mask |= IRQ_VCOUNT;
                }
            } else {
                break;
            }
        }
        res
    }

    #[inline]
    fn read_pal_color(&self, index: usize) -> u16 {
        let off = (index * 2) & 0x3FE;
        u16::from_le_bytes([self.palette[off], self.palette[off + 1]]) & 0x7FFF
    }

    fn render_scanline(&mut self, y: usize) {
        let row_off = y * SCREEN_WIDTH * 4;

        // Forced blank bit
        if (self.dispcnt & 0x0080) != 0 {
            self.framebuffer[row_off..row_off + SCREEN_WIDTH * 4]
                .chunks_exact_mut(4)
                .for_each(|p| p.copy_from_slice(&[0xF8, 0xF8, 0xF8, 0xFF]));
            return;
        }

        let mode = self.dispcnt & 0x07;
        let win0_en = (self.dispcnt & 0x2000) != 0;
        let win1_en = (self.dispcnt & 0x4000) != 0;
        let objwin_en = (self.dispcnt & 0x8000) != 0;
        let any_win = win0_en || win1_en || objwin_en;
        let effect = (self.bldcnt >> 6) & 0x03;

        // Fast path for Mode 3 bitmap video (used heavily by GBA Video movie playback):
        // bypasses top/bot LayerPixel stacks when windows & blending are inactive.
        if mode == 3 && !any_win && effect == 0 && (self.dispcnt & 0x0400) != 0 {
            let obj_en = (self.dispcnt & 0x1000) != 0;
            let bg2_prio = (self.bgcnt[2] & 0x03) as u8;
            let mut any_obj = false;
            if obj_en {
                self.obj_prio.fill(4);
                self.obj_semi.fill(false);
                self.obj_win.fill(false);
                self.render_sprites(y);
                any_obj = self.obj_prio.iter().any(|&p| p < 4);
            }
            let base = y * SCREEN_WIDTH * 2;
            let cc = self.color_correction;
            let dst_row = &mut self.framebuffer[row_off..row_off + SCREEN_WIDTH * 4];
            if !any_obj {
                for x in 0..SCREEN_WIDTH {
                    let off = base + x * 2;
                    let color = u16::from_le_bytes([self.vram[off], self.vram[off + 1]]) & 0x7FFF;
                    let rgba = bgr555_to_rgba_cc(color, cc);
                    let px = x * 4;
                    dst_row[px..px + 4].copy_from_slice(&rgba);
                }
            } else {
                let b_second = (self.bldcnt & (1 << (8 + 2))) != 0;
                let eva = (self.bldalpha & 0x1F).min(16) as u32;
                let evb = ((self.bldalpha >> 8) & 0x1F).min(16) as u32;
                for x in 0..SCREEN_WIDTH {
                    let off = base + x * 2;
                    let bg_color = u16::from_le_bytes([self.vram[off], self.vram[off + 1]]) & 0x7FFF;
                    let op = self.obj_prio[x];
                    let final_color = if op <= bg2_prio {
                        if self.obj_semi[x] && b_second {
                            blend_alpha(self.obj_color[x], bg_color, eva, evb)
                        } else {
                            self.obj_color[x]
                        }
                    } else {
                        bg_color
                    };
                    let rgba = bgr555_to_rgba_cc(final_color, cc);
                    let px = x * 4;
                    dst_row[px..px + 4].copy_from_slice(&rgba);
                }
            }
            return;
        }

        let backdrop = self.read_pal_color(0);
        for x in 0..SCREEN_WIDTH {
            self.top[x] = LayerPixel::backdrop(backdrop);
            self.bot[x] = LayerPixel::backdrop(backdrop);
            self.obj_color[x] = 0;
            self.obj_prio[x] = 4;
            self.obj_semi[x] = false;
            self.obj_win[x] = false;
        }

        // Precompute window flags if active
        let win0_y_in = win0_en && in_window_range(y as u8, (self.win0v >> 8) as u8, self.win0v as u8);
        let win1_y_in = win1_en && in_window_range(y as u8, (self.win1v >> 8) as u8, self.win1v as u8);
        let w0x1 = (self.win0h >> 8) as u8;
        let w0x2 = self.win0h as u8;
        let w1x1 = (self.win1h >> 8) as u8;
        let w1x2 = self.win1h as u8;

        // Render OBJ layer first if enabled (needed both for pixels & OBJ window mask)
        if (self.dispcnt & 0x1000) != 0 {
            self.render_sprites(y);
        }

        let mut win_masks = [0x3Fu8; SCREEN_WIDTH];
        if any_win {
            for x in 0..SCREEN_WIDTH {
                let xu = x as u8;
                let mask = if win0_y_in && in_window_range(xu, w0x1, w0x2) {
                    (self.winin & 0x3F) as u8
                } else if win1_y_in && in_window_range(xu, w1x1, w1x2) {
                    ((self.winin >> 8) & 0x3F) as u8
                } else if objwin_en && self.obj_win[x] {
                    ((self.winout >> 8) & 0x3F) as u8
                } else {
                    (self.winout & 0x3F) as u8
                };
                win_masks[x] = mask;
            }
        }

        // Render backgrounds based on video mode
        match mode {
            0 => {
                for bg in 0..4usize {
                    if (self.dispcnt & (1 << (8 + bg))) != 0 {
                        self.render_regular_bg(bg, y, &win_masks);
                    }
                }
            }
            1 => {
                for bg in 0..2usize {
                    if (self.dispcnt & (1 << (8 + bg))) != 0 {
                        self.render_regular_bg(bg, y, &win_masks);
                    }
                }
                if (self.dispcnt & (1 << 10)) != 0 {
                    self.render_affine_bg(2, &win_masks);
                }
            }
            2 => {
                if (self.dispcnt & (1 << 10)) != 0 {
                    self.render_affine_bg(2, &win_masks);
                }
                if (self.dispcnt & (1 << 11)) != 0 {
                    self.render_affine_bg(3, &win_masks);
                }
            }
            3 => {
                if (self.dispcnt & (1 << 10)) != 0 {
                    self.render_mode3(y, &win_masks);
                }
            }
            4 => {
                if (self.dispcnt & (1 << 10)) != 0 {
                    self.render_mode4(y, &win_masks);
                }
            }
            5 => {
                if (self.dispcnt & (1 << 10)) != 0 {
                    self.render_mode5(y, &win_masks);
                }
            }
            _ => {}
        }

        // Composite OBJ into top/bot stacks
        if (self.dispcnt & 0x1000) != 0 {
            for x in 0..SCREEN_WIDTH {
                if (win_masks[x] & (1 << 4)) == 0 {
                    continue;
                }
                if self.obj_prio[x] < 4 {
                    let p = LayerPixel {
                        color: self.obj_color[x],
                        prio: self.obj_prio[x],
                        kind: 4,
                        semi_transparent: self.obj_semi[x],
                    };
                    self.insert_pixel(x, p);
                }
            }
        }

        // Special color effects (blend / brighten / darken)
        let eva = (self.bldalpha & 0x1F).min(16) as u32;
        let evb = ((self.bldalpha >> 8) & 0x1F).min(16) as u32;
        let evy = (self.bldy & 0x1F).min(16) as u32;
        let cc = self.color_correction;
        let dst_row = &mut self.framebuffer[row_off..row_off + SCREEN_WIDTH * 4];

        for x in 0..SCREEN_WIDTH {
            let t = self.top[x];
            let b = self.bot[x];
            let allow_fx = !any_win || (win_masks[x] & (1 << 5)) != 0;
            let t_first = (self.bldcnt & (1 << t.kind)) != 0;
            let b_second = (self.bldcnt & (1 << (8 + b.kind))) != 0;

            let final_color = if allow_fx && t.semi_transparent && b_second {
                blend_alpha(t.color, b.color, eva, evb)
            } else if allow_fx && t_first {
                match effect {
                    1 if b_second => blend_alpha(t.color, b.color, eva, evb),
                    2 => blend_white(t.color, evy),
                    3 => blend_black(t.color, evy),
                    _ => t.color,
                }
            } else {
                t.color
            };

            let rgba = bgr555_to_rgba_cc(final_color, cc);
            let px = x * 4;
            dst_row[px..px + 4].copy_from_slice(&rgba);
        }
    }

    #[inline]
    fn layer_rank(kind: u8) -> u8 {
        // Real GBA tie-breaking priority order (when BGxCNT/OAM priority values are equal):
        // OBJ (4) > BG0 (0) > BG1 (1) > BG2 (2) > BG3 (3) > Backdrop (5)
        match kind {
            4 => 0,
            0 => 1,
            1 => 2,
            2 => 3,
            3 => 4,
            _ => 5,
        }
    }

    #[inline]
    fn insert_pixel(&mut self, x: usize, p: LayerPixel) {
        let t = self.top[x];
        let p_rank = Self::layer_rank(p.kind);
        let t_rank = Self::layer_rank(t.kind);
        if p.prio < t.prio || (p.prio == t.prio && p_rank < t_rank) {
            self.bot[x] = t;
            self.top[x] = p;
        } else {
            let b = self.bot[x];
            let b_rank = Self::layer_rank(b.kind);
            if p.prio < b.prio || (p.prio == b.prio && p_rank < b_rank) {
                self.bot[x] = p;
            }
        }
    }

    fn render_regular_bg(&mut self, bg: usize, y: usize, win_masks: &[u8; SCREEN_WIDTH]) {
        let cnt = self.bgcnt[bg];
        let prio = (cnt & 0x03) as u8;
        let char_base = (((cnt >> 2) & 0x03) as usize) * 0x4000;
        let mosaic_on = (cnt & 0x0040) != 0 && self.mosaic != 0;
        let is_8bpp = (cnt & 0x0080) != 0;
        let screen_base = (((cnt >> 8) & 0x1F) as usize) * 0x0800;
        let size = (cnt >> 14) & 0x03;

        let map_w = if (size & 1) != 0 { 512 } else { 256 };
        let map_h = if (size & 2) != 0 { 512 } else { 256 };
        let map_w_mask = map_w - 1;
        let map_h_mask = map_h - 1;

        let (mos_h, mos_v) = if mosaic_on {
            ((self.mosaic & 0x0F) as usize + 1, ((self.mosaic >> 4) & 0x0F) as usize + 1)
        } else {
            (1, 1)
        };
        let eff_y = if mos_v > 1 { y - (y % mos_v) } else { y };

        let hofs = self.bghofs[bg] as usize;
        let vofs = self.bgvofs[bg] as usize;
        let py = (eff_y + vofs) & map_h_mask;
        let tile_row = py >> 3;
        let ty = py & 7;
        let sb_row_base = screen_base + if tile_row >= 32 {
            if (size & 1) != 0 { 0x1000 } else { 0x0800 }
        } else {
            0
        };
        let row_map_off = sb_row_base + (tile_row & 31) * 64;
        let win_bit = 1u8 << bg;
        let any_win = (self.dispcnt & 0xE000) != 0;
        let kind = bg as u8;

        for x in 0..SCREEN_WIDTH {
            if any_win && (win_masks[x] & win_bit) == 0 {
                continue;
            }
            let eff_x = if mos_h > 1 { x - (x % mos_h) } else { x };
            let px = (eff_x + hofs) & map_w_mask;
            let tile_col = px >> 3;
            let tx = px & 7;

            let sb_off = if tile_col >= 32 { row_map_off + 0x0800 } else { row_map_off };
            let entry_off = sb_off + (tile_col & 31) * 2;
            if entry_off + 1 >= 0x10000 {
                continue;
            }
            let entry = u16::from_le_bytes([self.vram[entry_off], self.vram[entry_off + 1]]);
            let tile_num = (entry & 0x03FF) as usize;
            let hflip = (entry & 0x0400) != 0;
            let vflip = (entry & 0x0800) != 0;
            let pal_bank = ((entry >> 12) & 0x0F) as usize;

            let fy = if vflip { 7 - ty } else { ty };
            let fx = if hflip { 7 - tx } else { tx };

            let color_idx = if is_8bpp {
                let addr = char_base + tile_num * 64 + fy * 8 + fx;
                if addr >= 0x10000 { continue; }
                self.vram[addr] as usize
            } else {
                let addr = char_base + tile_num * 32 + fy * 4 + (fx >> 1);
                if addr >= 0x10000 { continue; }
                let b = self.vram[addr];
                let nib = if (fx & 1) == 0 { b & 0x0F } else { b >> 4 };
                if nib == 0 { continue; }
                pal_bank * 16 + nib as usize
            };

            if color_idx == 0 {
                continue;
            }
            let color = self.read_pal_color(color_idx);
            self.insert_pixel(
                x,
                LayerPixel {
                    color,
                    prio,
                    kind,
                    semi_transparent: false,
                },
            );
        }
    }

    fn render_affine_bg(&mut self, bg: usize, win_masks: &[u8; SCREEN_WIDTH]) {
        let idx = bg - 2;
        let cnt = self.bgcnt[bg];
        let prio = (cnt & 0x03) as u8;
        let char_base = (((cnt >> 2) & 0x03) as usize) * 0x4000;
        let screen_base = (((cnt >> 8) & 0x1F) as usize) * 0x0800;
        let wrap = (cnt & 0x2000) != 0;
        let size_tiles: i32 = match (cnt >> 14) & 0x03 {
            0 => 16,
            1 => 32,
            2 => 64,
            _ => 128,
        };
        let size_px = size_tiles * 8;

        let pa = self.bg_pa[idx] as i32;
        let pc = self.bg_pc[idx] as i32;
        let mut rx = self.bg_x_int[idx];
        let mut ry = self.bg_y_int[idx];

        for x in 0..SCREEN_WIDTH {
            let mut sx = rx >> 8;
            let mut sy = ry >> 8;
            rx = rx.wrapping_add(pa);
            ry = ry.wrapping_add(pc);

            if (win_masks[x] & (1 << bg)) == 0 {
                continue;
            }
            if wrap {
                sx = sx.rem_euclid(size_px);
                sy = sy.rem_euclid(size_px);
            } else if sx < 0 || sy < 0 || sx >= size_px || sy >= size_px {
                continue;
            }
            let map_off = screen_base + ((sy / 8) * size_tiles + (sx / 8)) as usize;
            if map_off >= 0x10000 {
                continue;
            }
            let tile_num = self.vram[map_off] as usize;
            let tile_off = char_base + tile_num * 64 + ((sy & 7) * 8 + (sx & 7)) as usize;
            if tile_off >= 0x10000 {
                continue;
            }
            let color_idx = self.vram[tile_off] as usize;
            if color_idx == 0 {
                continue;
            }
            let color = self.read_pal_color(color_idx);
            self.insert_pixel(
                x,
                LayerPixel {
                    color,
                    prio,
                    kind: bg as u8,
                    semi_transparent: false,
                },
            );
        }
    }

    fn render_mode3(&mut self, y: usize, win_masks: &[u8; SCREEN_WIDTH]) {
        let prio = (self.bgcnt[2] & 0x03) as u8;
        let base = y * SCREEN_WIDTH * 2;
        for x in 0..SCREEN_WIDTH {
            if (win_masks[x] & (1 << 2)) == 0 {
                continue;
            }
            let off = base + x * 2;
            let color = u16::from_le_bytes([self.vram[off], self.vram[off + 1]]) & 0x7FFF;
            self.insert_pixel(
                x,
                LayerPixel {
                    color,
                    prio,
                    kind: 2,
                    semi_transparent: false,
                },
            );
        }
    }

    fn render_mode4(&mut self, y: usize, win_masks: &[u8; SCREEN_WIDTH]) {
        let prio = (self.bgcnt[2] & 0x03) as u8;
        let page = if (self.dispcnt & 0x0010) != 0 { 0xA000 } else { 0 };
        let base = page + y * SCREEN_WIDTH;
        for x in 0..SCREEN_WIDTH {
            if (win_masks[x] & (1 << 2)) == 0 {
                continue;
            }
            let idx = self.vram[base + x] as usize;
            if idx == 0 {
                continue;
            }
            let color = self.read_pal_color(idx);
            self.insert_pixel(
                x,
                LayerPixel {
                    color,
                    prio,
                    kind: 2,
                    semi_transparent: false,
                },
            );
        }
    }

    fn render_mode5(&mut self, y: usize, win_masks: &[u8; SCREEN_WIDTH]) {
        if y >= 128 {
            return;
        }
        let prio = (self.bgcnt[2] & 0x03) as u8;
        let page = if (self.dispcnt & 0x0010) != 0 { 0xA000 } else { 0 };
        let base = page + y * 160 * 2;
        for x in 0..160usize {
            if (win_masks[x] & (1 << 2)) == 0 {
                continue;
            }
            let off = base + x * 2;
            let color = u16::from_le_bytes([self.vram[off], self.vram[off + 1]]) & 0x7FFF;
            self.insert_pixel(
                x,
                LayerPixel {
                    color,
                    prio,
                    kind: 2,
                    semi_transparent: false,
                },
            );
        }
    }

    fn render_sprites(&mut self, y: usize) {
        let map_1d = (self.dispcnt & 0x0040) != 0;
        let mode = self.dispcnt & 0x07;
        let obj_vram_base = 0x10000usize;
        let ly = y as i32;

        // Iterate OAM entries 0..127 (lower index has higher priority)
        for i in 0..128usize {
            let off = i * 8;
            let attr0 = u16::from_le_bytes([self.oam[off], self.oam[off + 1]]);
            let attr1 = u16::from_le_bytes([self.oam[off + 2], self.oam[off + 3]]);
            let attr2 = u16::from_le_bytes([self.oam[off + 4], self.oam[off + 5]]);

            let is_affine = (attr0 & 0x0100) != 0;
            let double_size = (attr0 & 0x0200) != 0;
            // Disabled non-affine sprite
            if !is_affine && double_size {
                continue;
            }

            let obj_mode = (attr0 >> 10) & 0x03;
            if obj_mode == 3 {
                continue;
            }
            let semi = obj_mode == 1;
            let is_win = obj_mode == 2;
            let mosaic_on = (attr0 & 0x1000) != 0 && self.mosaic != 0;
            let is_8bpp = (attr0 & 0x2000) != 0;
            let shape = (attr0 >> 14) & 0x03;
            let size = (attr1 >> 14) & 0x03;

            let (w, h) = sprite_dimensions(shape, size);
            let box_w = if is_affine && double_size { w * 2 } else { w };
            let box_h = if is_affine && double_size { h * 2 } else { h };

            let mut sy = (attr0 & 0xFF) as i32;
            if sy >= 160 {
                sy -= 256;
            }
            if ly < sy || ly >= sy + box_h {
                continue;
            }

            let obj_mos_h = if mosaic_on { ((self.mosaic >> 8) & 0x0F) as i32 + 1 } else { 1 };
            let obj_mos_v = if mosaic_on { ((self.mosaic >> 12) & 0x0F) as i32 + 1 } else { 1 };
            let eff_ly = if obj_mos_v > 1 {
                (ly - (ly % obj_mos_v)).clamp(sy, sy + box_h - 1)
            } else {
                ly
            };

            let mut sx = (attr1 & 0x1FF) as i32;
            if sx >= 240 {
                sx -= 512;
            }

            let mut tile_num = (attr2 & 0x03FF) as usize;
            // Bitmap modes (3-5) only allow tile indices >= 512
            if mode >= 3 && tile_num < 512 {
                continue;
            }

            let prio = ((attr2 >> 10) & 0x03) as u8;
            let pal_bank = ((attr2 >> 12) & 0x0F) as usize;

            let (pa, pb, pc, pd) = if is_affine {
                let p_idx = ((attr1 >> 9) & 0x1F) as usize;
                let base = p_idx * 32;
                let a = i16::from_le_bytes([self.oam[base + 6], self.oam[base + 7]]) as i32;
                let b = i16::from_le_bytes([self.oam[base + 14], self.oam[base + 15]]) as i32;
                let c = i16::from_le_bytes([self.oam[base + 22], self.oam[base + 23]]) as i32;
                let d = i16::from_le_bytes([self.oam[base + 30], self.oam[base + 31]]) as i32;
                (a, b, c, d)
            } else {
                (0x100, 0, 0, 0x100)
            };

            let hflip = !is_affine && (attr1 & 0x1000) != 0;
            let vflip = !is_affine && (attr1 & 0x2000) != 0;

            let row_tiles: usize = if map_1d {
                ((w / 8) * if is_8bpp { 2 } else { 1 }) as usize
            } else {
                32
            };
            if is_8bpp && !map_1d {
                tile_num &= !1;
            }

            let dy = eff_ly - sy - box_h / 2;
            for col in 0..box_w {
                let x = sx + col;
                if x < 0 || x >= SCREEN_WIDTH as i32 {
                    continue;
                }
                let xu = x as usize;
                if !is_win && prio >= self.obj_prio[xu] {
                    continue;
                }
                let eff_col = if obj_mos_h > 1 {
                    let snapped_x = x - (x % obj_mos_h);
                    (snapped_x - sx).clamp(0, box_w - 1)
                } else {
                    col
                };

                let (tx, ty) = if is_affine {
                    let dx = eff_col - box_w / 2;
                    let rx = ((pa * dx + pb * dy) >> 8) + w / 2;
                    let ry = ((pc * dx + pd * dy) >> 8) + h / 2;
                    if rx < 0 || ry < 0 || rx >= w || ry >= h {
                        continue;
                    }
                    (rx as usize, ry as usize)
                } else {
                    let rx = if hflip { w - 1 - eff_col } else { eff_col };
                    let ry = if vflip { h - 1 - (eff_ly - sy) } else { eff_ly - sy };
                    (rx as usize, ry as usize)
                };

                let tile_x = tx / 8;
                let tile_y = ty / 8;
                let px_x = tx & 7;
                let px_y = ty & 7;

                let color_idx = if is_8bpp {
                    let t_idx = if map_1d {
                        (tile_num + tile_y * row_tiles + tile_x * 2) & 0x3FF
                    } else {
                        // In 2D mapping, X wraps within the 32-tile row
                        let row = (tile_num >> 5) + tile_y;
                        let col = ((tile_num & 0x1F) + tile_x * 2) & 0x1F;
                        ((row << 5) | col) & 0x3FF
                    };
                    let addr = obj_vram_base + ((t_idx * 32 + px_y * 8 + px_x) & 0x7FFF);
                    let idx = self.vram[addr] as usize;
                    if idx == 0 { continue; }
                    256 + idx
                } else {
                    let t_idx = if map_1d {
                        (tile_num + tile_y * row_tiles + tile_x) & 0x3FF
                    } else {
                        let row = (tile_num >> 5) + tile_y;
                        let col = ((tile_num & 0x1F) + tile_x) & 0x1F;
                        ((row << 5) | col) & 0x3FF
                    };
                    let addr = obj_vram_base + ((t_idx * 32 + px_y * 4 + (px_x >> 1)) & 0x7FFF);
                    let b = self.vram[addr];
                    let nib = if (px_x & 1) == 0 { b & 0x0F } else { b >> 4 };
                    if nib == 0 { continue; }
                    256 + pal_bank * 16 + nib as usize
                };

                if is_win {
                    self.obj_win[xu] = true;
                } else {
                    self.obj_color[xu] = self.read_pal_color(color_idx);
                    self.obj_prio[xu] = prio;
                    self.obj_semi[xu] = semi;
                }
            }
        }
    }
}

#[inline]
fn bgr555_to_rgba_cc(color: u16, color_correction: bool) -> [u8; 4] {
    let r5 = (color & 0x1F) as u32;
    let g5 = ((color >> 5) & 0x1F) as u32;
    let b5 = ((color >> 10) & 0x1F) as u32;

    if color_correction {
        // Exact division-free GBA SP-style LCD matrix: 255 / 960 == 17 / 64 exactly.
        let r = (r5 * 26 + g5 * 4 + b5 * 2).min(960);
        let g = (g5 * 24 + b5 * 6 + r5 * 2).min(960);
        let b = (r5 * 3 + g5 * 5 + b5 * 24).min(960);
        [
            ((r * 17) >> 6) as u8,
            ((g * 17) >> 6) as u8,
            ((b * 17) >> 6) as u8,
            0xFF,
        ]
    } else {
        [
            ((r5 << 3) | (r5 >> 2)) as u8,
            ((g5 << 3) | (g5 >> 2)) as u8,
            ((b5 << 3) | (b5 >> 2)) as u8,
            0xFF,
        ]
    }
}

#[inline]
fn sign_extend_28(v: i32) -> i32 {
    (v << 4) >> 4
}

#[inline]
fn in_window_range(val: u8, start: u8, end: u8) -> bool {
    if start <= end {
        val >= start && val < end
    } else {
        val >= start || val < end
    }
}

#[inline]
fn sprite_dimensions(shape: u16, size: u16) -> (i32, i32) {
    match (shape, size) {
        (0, 0) => (8, 8),
        (0, 1) => (16, 16),
        (0, 2) => (32, 32),
        (0, 3) => (64, 64),
        (1, 0) => (16, 8),
        (1, 1) => (32, 8),
        (1, 2) => (32, 16),
        (1, 3) => (64, 32),
        (2, 0) => (8, 16),
        (2, 1) => (8, 32),
        (2, 2) => (16, 32),
        (2, 3) => (32, 64),
        _ => (8, 8),
    }
}

#[inline]
fn blend_alpha(top: u16, bot: u16, eva: u32, evb: u32) -> u16 {
    let tr = (top & 0x1F) as u32;
    let tg = ((top >> 5) & 0x1F) as u32;
    let tb = ((top >> 10) & 0x1F) as u32;
    let br = (bot & 0x1F) as u32;
    let bg = ((bot >> 5) & 0x1F) as u32;
    let bb = ((bot >> 10) & 0x1F) as u32;

    let r = ((tr * eva + br * evb) >> 4).min(31);
    let g = ((tg * eva + bg * evb) >> 4).min(31);
    let b = ((tb * eva + bb * evb) >> 4).min(31);
    (r | (g << 5) | (b << 10)) as u16
}

#[inline]
fn blend_white(top: u16, evy: u32) -> u16 {
    let tr = (top & 0x1F) as u32;
    let tg = ((top >> 5) & 0x1F) as u32;
    let tb = ((top >> 10) & 0x1F) as u32;

    let r = (tr + (((31 - tr) * evy) >> 4)).min(31);
    let g = (tg + (((31 - tg) * evy) >> 4)).min(31);
    let b = (tb + (((31 - tb) * evy) >> 4)).min(31);
    (r | (g << 5) | (b << 10)) as u16
}

#[inline]
fn blend_black(top: u16, evy: u32) -> u16 {
    let tr = (top & 0x1F) as u32;
    let tg = ((top >> 5) & 0x1F) as u32;
    let tb = ((top >> 10) & 0x1F) as u32;

    let r = tr.saturating_sub((tr * evy) >> 4);
    let g = tg.saturating_sub((tg * evy) >> 4);
    let b = tb.saturating_sub((tb * evy) >> 4);
    (r | (g << 5) | (b << 10)) as u16
}
