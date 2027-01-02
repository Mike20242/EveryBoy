/// Game Boy Color / DMG scanline PPU producing a 160x144 RGBA8888 framebuffer.

pub const SCREEN_WIDTH: usize = 160;
pub const SCREEN_HEIGHT: usize = 144;
pub const FRAMEBUFFER_BYTES: usize = SCREEN_WIDTH * SCREEN_HEIGHT * 4;

#[derive(Clone, Debug)]
pub struct Ppu {
    pub vram: [[u8; 0x2000]; 2],
    pub oam: [u8; 0xA0],

    pub vram_bank: usize,
    pub lcdc: u8,
    pub stat: u8,
    pub scy: u8,
    pub scx: u8,
    pub ly: u8,
    pub lyc: u8,
    pub dma: u8,
    pub bgp: u8,
    pub obp0: u8,
    pub obp1: u8,
    pub wy: u8,
    pub wx: u8,

    // CGB palette registers & RAM
    pub bcps: u8,
    pub bg_pal_ram: [u8; 64],
    pub ocps: u8,
    pub obj_pal_ram: [u8; 64],
    pub opri: u8, // 0 = CGB priority (OAM index), 1 = DMG priority (X coord)

    // Mode / timing state
    pub mode: u8,
    pub mode_clock: u32,
    pub window_line: u8,
    pub frame_ready: bool,
    pub dmg_mode: bool,
    pub classic_dmg_palette: bool,
    pub dmg_palette_id: u8,
    pub capture_sgb_shades: bool,
    pub color_correction: bool,

    prev_stat_irq: bool,
    pub framebuffer: Vec<u8>,
    pub sgb_shade_indices: Box<[u8; SCREEN_WIDTH * SCREEN_HEIGHT]>,
    // Per-scanline scratch: BG color index (0..3) and BG priority flag (attr bit 7)
    bg_color_idx: [u8; SCREEN_WIDTH],
    bg_priority: [bool; SCREEN_WIDTH],
}

pub struct PpuTickResult {
    pub vblank_irq: bool,
    pub stat_irq: bool,
    pub entered_hblank: bool,
}

impl Ppu {
    pub fn new() -> Self {
        let mut framebuffer = vec![0xFF; FRAMEBUFFER_BYTES];
        // Initialize LCD buffer to crisp off-white screen
        for px in framebuffer.chunks_exact_mut(4) {
            px[0] = 0xE8;
            px[1] = 0xEC;
            px[2] = 0xDC;
            px[3] = 0xFF;
        }
        Self {
            vram: [[0; 0x2000]; 2],
            oam: [0; 0xA0],
            vram_bank: 0,
            lcdc: 0x00,
            stat: 0x80,
            scy: 0,
            scx: 0,
            ly: 0,
            lyc: 0,
            dma: 0xFF,
            bgp: 0xFC,
            obp0: 0xFF,
            obp1: 0xFF,
            wy: 0,
            wx: 0,
            bcps: 0,
            bg_pal_ram: [0xFF; 64],
            ocps: 0,
            obj_pal_ram: [0xFF; 64],
            opri: 0,
            mode: 0,
            mode_clock: 0,
            window_line: 0,
            frame_ready: false,
            dmg_mode: false,
            classic_dmg_palette: false,
            dmg_palette_id: 0,
            capture_sgb_shades: false,
            color_correction: true,
            prev_stat_irq: false,
            framebuffer,
            sgb_shade_indices: Box::new([0; SCREEN_WIDTH * SCREEN_HEIGHT]),
            bg_color_idx: [0; SCREEN_WIDTH],
            bg_priority: [false; SCREEN_WIDTH],
        }
    }

    pub fn reset(&mut self) {
        let cc = self.color_correction;
        let classic = self.classic_dmg_palette;
        let pal_id = self.dmg_palette_id;
        let cap_sgb = self.capture_sgb_shades;
        *self = Self::new();
        self.color_correction = cc;
        self.classic_dmg_palette = classic;
        self.dmg_palette_id = pal_id;
        self.capture_sgb_shades = cap_sgb;
    }

    pub fn read_vram(&self, addr: u16) -> u8 {
        self.vram[self.vram_bank][(addr - 0x8000) as usize]
    }

    pub fn write_vram(&mut self, addr: u16, val: u8) {
        self.vram[self.vram_bank][(addr - 0x8000) as usize] = val;
    }

    pub fn read_oam(&self, addr: u16) -> u8 {
        self.oam[(addr - 0xFE00) as usize]
    }

    pub fn write_oam(&mut self, addr: u16, val: u8) {
        self.oam[(addr - 0xFE00) as usize] = val;
    }

    pub fn read_reg(&self, addr: u16) -> u8 {
        match addr {
            0xFF40 => self.lcdc,
            0xFF41 => {
                let lyc_eq = if self.ly == self.lyc { 0x04 } else { 0x00 };
                0x80 | (self.stat & 0x78) | lyc_eq | (self.mode & 0x03)
            }
            0xFF42 => self.scy,
            0xFF43 => self.scx,
            0xFF44 => self.ly,
            0xFF45 => self.lyc,
            0xFF46 => self.dma,
            0xFF47 => self.bgp,
            0xFF48 => self.obp0,
            0xFF49 => self.obp1,
            0xFF4A => self.wy,
            0xFF4B => self.wx,
            0xFF4F => 0xFE | (self.vram_bank as u8 & 1),
            0xFF68 => 0x40 | self.bcps,
            0xFF69 => self.bg_pal_ram[(self.bcps & 0x3F) as usize],
            0xFF6A => 0x40 | self.ocps,
            0xFF6B => self.obj_pal_ram[(self.ocps & 0x3F) as usize],
            0xFF6C => 0xFE | (self.opri & 1),
            _ => 0xFF,
        }
    }

    pub fn write_reg(&mut self, addr: u16, val: u8) -> bool {
        match addr {
            0xFF40 => {
                let was_on = (self.lcdc & 0x80) != 0;
                self.lcdc = val;
                let now_on = (self.lcdc & 0x80) != 0;
                if was_on && !now_on {
                    self.ly = 0;
                    self.mode = 0;
                    self.mode_clock = 0;
                    self.window_line = 0;
                    self.prev_stat_irq = false;
                    // Blank screen to white when LCD is turned off
                    for px in self.framebuffer.chunks_exact_mut(4) {
                        px[0] = 0xF8;
                        px[1] = 0xF8;
                        px[2] = 0xF8;
                        px[3] = 0xFF;
                    }
                    self.frame_ready = true;
                } else if !was_on && now_on {
                    self.mode = 2;
                    self.mode_clock = 0;
                    self.window_line = 0;
                    return self.update_stat_irq();
                }
            }
            0xFF41 => {
                self.stat = (self.stat & 0x07) | (val & 0x78);
                return self.update_stat_irq();
            }
            0xFF42 => self.scy = val,
            0xFF43 => self.scx = val,
            0xFF44 => {} // LY is read-only
            0xFF45 => {
                self.lyc = val;
                if (self.lcdc & 0x80) != 0 {
                    return self.update_stat_irq();
                }
            }
            0xFF46 => self.dma = val,
            0xFF47 => self.bgp = val,
            0xFF48 => self.obp0 = val,
            0xFF49 => self.obp1 = val,
            0xFF4A => self.wy = val,
            0xFF4B => self.wx = val,
            0xFF4F => self.vram_bank = (val & 1) as usize,
            0xFF68 => self.bcps = val & 0xBF,
            0xFF69 => {
                let idx = (self.bcps & 0x3F) as usize;
                self.bg_pal_ram[idx] = val;
                if (self.bcps & 0x80) != 0 {
                    self.bcps = 0x80 | ((self.bcps + 1) & 0x3F);
                }
            }
            0xFF6A => self.ocps = val & 0xBF,
            0xFF6B => {
                let idx = (self.ocps & 0x3F) as usize;
                self.obj_pal_ram[idx] = val;
                if (self.ocps & 0x80) != 0 {
                    self.ocps = 0x80 | ((self.ocps + 1) & 0x3F);
                }
            }
            0xFF6C => self.opri = val & 1,
            _ => {}
        }
        false
    }

    fn update_stat_irq(&mut self) -> bool {
        if (self.lcdc & 0x80) == 0 {
            self.prev_stat_irq = false;
            return false;
        }
        let line = ((self.mode == 0) && (self.stat & 0x08) != 0)
            || ((self.mode == 1) && (self.stat & 0x10) != 0)
            || ((self.mode == 2) && (self.stat & 0x20) != 0)
            || ((self.ly == self.lyc) && (self.stat & 0x40) != 0);
        let rising = line && !self.prev_stat_irq;
        self.prev_stat_irq = line;
        rising
    }

    /// Tick by `tcycles_1x` (always at 4.194304 MHz normal speed, even in CGB double-speed mode).
    pub fn tick(&mut self, tcycles_1x: u32) -> PpuTickResult {
        let mut res = PpuTickResult {
            vblank_irq: false,
            stat_irq: false,
            entered_hblank: false,
        };

        if (self.lcdc & 0x80) == 0 {
            return res;
        }

        self.mode_clock += tcycles_1x;

        while self.mode_clock > 0 {
            match self.mode {
                2 => {
                    // OAM Scan (80 cycles)
                    if self.mode_clock >= 80 {
                        self.mode_clock -= 80;
                        self.mode = 3;
                        if self.update_stat_irq() {
                            res.stat_irq = true;
                        }
                    } else {
                        break;
                    }
                }
                3 => {
                    // Pixel Transfer / Draw (172 cycles)
                    if self.mode_clock >= 172 {
                        self.mode_clock -= 172;
                        self.render_scanline();
                        self.mode = 0;
                        res.entered_hblank = true;
                        if self.update_stat_irq() {
                            res.stat_irq = true;
                        }
                    } else {
                        break;
                    }
                }
                0 => {
                    // HBlank (204 cycles)
                    if self.mode_clock >= 204 {
                        self.mode_clock -= 204;
                        self.ly += 1;
                        if self.ly == 144 {
                            self.mode = 1;
                            self.frame_ready = true;
                            res.vblank_irq = true;
                        } else {
                            self.mode = 2;
                        }
                        if self.update_stat_irq() {
                            res.stat_irq = true;
                        }
                    } else {
                        break;
                    }
                }
                1 => {
                    // VBlank (10 lines * 456 cycles)
                    if self.mode_clock >= 456 {
                        self.mode_clock -= 456;
                        self.ly += 1;
                        if self.ly > 153 {
                            self.ly = 0;
                            self.window_line = 0;
                            self.mode = 2;
                        }
                        if self.update_stat_irq() {
                            res.stat_irq = true;
                        }
                    } else {
                        break;
                    }
                }
                _ => {
                    self.mode = 2;
                    break;
                }
            }
        }

        res
    }

    #[inline]
    fn rgb555_to_rgba(&self, lo: u8, hi: u8) -> [u8; 4] {
        let color = (lo as u16) | (((hi & 0x7F) as u16) << 8);
        let r5 = (color & 0x1F) as u32;
        let g5 = ((color >> 5) & 0x1F) as u32;
        let b5 = ((color >> 10) & 0x1F) as u32;

        if self.color_correction {
            // Subtle authentic GBC LCD matrix (sameboy/gambatte-inspired balanced curve)
            let r = (r5 * 26 + g5 * 4 + b5 * 2).min(960);
            let g = (g5 * 24 + b5 * 8).min(960);
            let b = (r5 * 6 + g5 * 4 + b5 * 22).min(960);
            [
                ((r * 255) / 960) as u8,
                ((g * 255) / 960) as u8,
                ((b * 255) / 960) as u8,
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
    fn dmg_shade_rgba(&self, shade: u8) -> [u8; 4] {
        let s = (shade & 0x03) as usize;
        if self.color_correction {
            // Classic DMG olive-green dot matrix palette matching gb-reference.jpeg
            const PEA_GREEN: [[u8; 4]; 4] = [
                [0x9B, 0xBC, 0x0F, 0xFF],
                [0x8B, 0xAC, 0x0F, 0xFF],
                [0x30, 0x62, 0x30, 0xFF],
                [0x0F, 0x38, 0x0F, 0xFF],
            ];
            const POCKET_OLIVE: [[u8; 4]; 4] = [
                [0xC4, 0xCF, 0xA1, 0xFF],
                [0x8B, 0x95, 0x6D, 0xFF],
                [0x4D, 0x53, 0x3C, 0xFF],
                [0x1F, 0x1F, 0x1F, 0xFF],
            ];
            // Iconic Game Boy Light (MGL-001) glowing mint-emerald EL backlight
            const LIGHT_EL: [[u8; 4]; 4] = [
                [0x4A, 0xFF, 0xB4, 0xFF],
                [0x28, 0xCC, 0x8A, 0xFF],
                [0x12, 0x84, 0x5C, 0xFF],
                [0x08, 0x3A, 0x2A, 0xFF],
            ];
            match self.dmg_palette_id {
                1 => POCKET_OLIVE[s],
                2 => LIGHT_EL[s],
                _ => PEA_GREEN[s],
            }
        } else {
            // Crisp Game Boy Pocket grayscale
            const GRAYSCALE: [[u8; 4]; 4] = [
                [0xF2, 0xF2, 0xF2, 0xFF],
                [0xA8, 0xA8, 0xA8, 0xFF],
                [0x55, 0x55, 0x55, 0xFF],
                [0x11, 0x11, 0x11, 0xFF],
            ];
            GRAYSCALE[s]
        }
    }

    #[inline]
    fn bg_color(&self, palette: usize, color_idx: u8) -> [u8; 4] {
        if self.classic_dmg_palette {
            return self.dmg_shade_rgba(color_idx);
        }
        let idx = (palette * 8 + (color_idx as usize) * 2) & 0x3E;
        self.rgb555_to_rgba(self.bg_pal_ram[idx], self.bg_pal_ram[idx + 1])
    }

    #[inline]
    fn obj_color(&self, palette: usize, color_idx: u8) -> [u8; 4] {
        if self.classic_dmg_palette {
            return self.dmg_shade_rgba(color_idx);
        }
        let idx = (palette * 8 + (color_idx as usize) * 2) & 0x3E;
        self.rgb555_to_rgba(self.obj_pal_ram[idx], self.obj_pal_ram[idx + 1])
    }

    fn render_scanline(&mut self) {
        let ly = self.ly as usize;
        if ly >= SCREEN_HEIGHT {
            return;
        }
        let row_offset = ly * SCREEN_WIDTH * 4;
        let bg_enable = (self.lcdc & 0x01) != 0;
        let win_enable = (self.lcdc & 0x20) != 0 && self.ly >= self.wy && self.wx <= 166;
        let bg_tilemap_base: usize = if (self.lcdc & 0x08) != 0 { 0x1C00 } else { 0x1800 };
        let win_tilemap_base: usize = if (self.lcdc & 0x40) != 0 { 0x1C00 } else { 0x1800 };
        let unsigned_tiles = (self.lcdc & 0x10) != 0;

        let mut window_drawn = false;

        // 1. Background & Window pass
        for x in 0..SCREEN_WIDTH {
            let in_window = win_enable && (x as i32) >= (self.wx as i32 - 7);
            if self.dmg_mode && !bg_enable && !in_window {
                self.bg_color_idx[x] = 0;
                self.bg_priority[x] = false;
                let mapped = (self.bgp & 0x03) as u8;
                if self.capture_sgb_shades {
                    self.sgb_shade_indices[ly * SCREEN_WIDTH + x] = mapped;
                }
                let rgba = self.bg_color(0, mapped);
                let px = row_offset + x * 4;
                self.framebuffer[px..px + 4].copy_from_slice(&rgba);
                continue;
            }

            let (map_base, px_x, px_y) = if in_window {
                window_drawn = true;
                (
                    win_tilemap_base,
                    ((x as i32) - (self.wx as i32 - 7)) as usize,
                    self.window_line as usize,
                )
            } else {
                (
                    bg_tilemap_base,
                    (x + self.scx as usize) & 0xFF,
                    (ly + self.scy as usize) & 0xFF,
                )
            };

            let tile_col = (px_x / 8) & 31;
            let tile_row = (px_y / 8) & 31;
            let map_idx = map_base + tile_row * 32 + tile_col;

            let tile_id = self.vram[0][map_idx];
            let attr = if self.dmg_mode { 0 } else { self.vram[1][map_idx] };

            let tile_bank = if self.dmg_mode { 0 } else { ((attr >> 3) & 1) as usize };
            let x_flip = (attr & 0x20) != 0;
            let y_flip = (attr & 0x40) != 0;
            let bg_prio = (attr & 0x80) != 0;

            let mut line_in_tile = px_y & 7;
            if y_flip {
                line_in_tile = 7 - line_in_tile;
            }
            let mut bit_in_tile = px_x & 7;
            if !x_flip {
                bit_in_tile = 7 - bit_in_tile;
            }

            let tile_addr = if unsigned_tiles {
                (tile_id as usize) * 16
            } else {
                (0x1000i32 + (tile_id as i8 as i32) * 16) as usize
            };

            let lo = self.vram[tile_bank][tile_addr + line_in_tile * 2];
            let hi = self.vram[tile_bank][tile_addr + line_in_tile * 2 + 1];
            let color_num = (((hi >> bit_in_tile) & 1) << 1) | ((lo >> bit_in_tile) & 1);

            self.bg_color_idx[x] = color_num;
            self.bg_priority[x] = bg_prio;

            let rgba = if self.dmg_mode {
                let mapped = (self.bgp >> (color_num * 2)) & 0x03;
                if self.capture_sgb_shades {
                    self.sgb_shade_indices[ly * SCREEN_WIDTH + x] = mapped;
                }
                self.bg_color(0, mapped)
            } else {
                let pal_idx = (attr & 0x07) as usize;
                self.bg_color(pal_idx, color_num)
            };

            let px = row_offset + x * 4;
            self.framebuffer[px..px + 4].copy_from_slice(&rgba);
        }

        if window_drawn {
            self.window_line = self.window_line.wrapping_add(1);
        }

        // 2. Sprites (OBJ) pass
        if (self.lcdc & 0x02) == 0 {
            return;
        }

        let sprite_h: i32 = if (self.lcdc & 0x04) != 0 { 16 } else { 8 };
        let ly_i = self.ly as i32;

        // Collect up to 10 sprites overlapping this scanline
        let mut sprites: [(u8, i32, i32, u8, u8); 10] = [(0, 0, 0, 0, 0); 10];
        let mut count = 0usize;
        for i in 0..40usize {
            let base = i * 4;
            let sy = self.oam[base] as i32 - 16;
            if ly_i >= sy && ly_i < sy + sprite_h {
                let sx = self.oam[base + 1] as i32 - 8;
                let tile = self.oam[base + 2];
                let attr = self.oam[base + 3];
                sprites[count] = (i as u8, sy, sx, tile, attr);
                count += 1;
                if count == 10 {
                    break;
                }
            }
        }

        if count == 0 {
            return;
        }

        // Sort so highest-priority sprite draws LAST (overwriting lower priority)
        let use_x_priority = self.dmg_mode || (self.opri & 1) != 0;
        if use_x_priority {
            sprites[..count].sort_by(|a, b| b.2.cmp(&a.2).then_with(|| b.0.cmp(&a.0)));
        } else {
            // CGB priority: lower OAM index wins -> reverse order draw
            sprites[..count].reverse();
        }

        // In CGB mode, LCDC bit 0 == 0 forces ALL sprites above BG/Window
        let bg_master_priority = self.dmg_mode || bg_enable;

        for s in &sprites[..count] {
            let (_oam_idx, sy, sx, mut tile, attr) = *s;
            let behind_bg = (attr & 0x80) != 0;
            let y_flip = (attr & 0x40) != 0;
            let x_flip = (attr & 0x20) != 0;
            let tile_bank = if self.dmg_mode { 0 } else { ((attr >> 3) & 1) as usize };

            let mut line = ly_i - sy;
            if y_flip {
                line = sprite_h - 1 - line;
            }
            if sprite_h == 16 {
                tile &= 0xFE;
            }

            let tile_addr = (tile as usize) * 16 + (line as usize) * 2;
            let lo = self.vram[tile_bank][tile_addr];
            let hi = self.vram[tile_bank][tile_addr + 1];

            for col in 0..8i32 {
                let x = sx + col;
                if x < 0 || x >= SCREEN_WIDTH as i32 {
                    continue;
                }
                let xu = x as usize;
                let bit = if x_flip { col } else { 7 - col };
                let color_num = (((hi >> bit) & 1) << 1) | ((lo >> bit) & 1);
                if color_num == 0 {
                    continue; // Transparent
                }

                // Priority resolution
                if bg_master_priority && self.bg_color_idx[xu] != 0 {
                    if behind_bg || (!self.dmg_mode && self.bg_priority[xu]) {
                        continue;
                    }
                }

                let rgba = if self.dmg_mode {
                    let dmg_pal = if (attr & 0x10) != 0 { self.obp1 } else { self.obp0 };
                    let mapped = (dmg_pal >> (color_num * 2)) & 0x03;
                    if self.capture_sgb_shades {
                        self.sgb_shade_indices[ly * SCREEN_WIDTH + xu] = mapped;
                    }
                    let pal_idx = if (attr & 0x10) != 0 { 1 } else { 0 };
                    self.obj_color(pal_idx, mapped)
                } else {
                    let pal_idx = (attr & 0x07) as usize;
                    self.obj_color(pal_idx, color_num)
                };

                let px = row_offset + xu * 4;
                self.framebuffer[px..px + 4].copy_from_slice(&rgba);
            }
        }
    }
}
