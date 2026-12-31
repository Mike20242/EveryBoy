/// Joypad (JOYP / 0xFF00) matrix with active-low buttons and interrupt on press.

#[derive(Clone, Copy, Debug, Default)]
pub struct ButtonState {
    pub right: bool,
    pub left: bool,
    pub up: bool,
    pub down: bool,
    pub a: bool,
    pub b: bool,
    pub select: bool,
    pub start: bool,
}

impl ButtonState {
    /// Bitmask layout:
    /// 0: Right, 1: Left, 2: Up, 3: Down, 4: A, 5: B, 6: Select, 7: Start
    pub fn from_mask(mask: u8) -> Self {
        Self {
            right: (mask & (1 << 0)) != 0,
            left: (mask & (1 << 1)) != 0,
            up: (mask & (1 << 2)) != 0,
            down: (mask & (1 << 3)) != 0,
            a: (mask & (1 << 4)) != 0,
            b: (mask & (1 << 5)) != 0,
            select: (mask & (1 << 6)) != 0,
            start: (mask & (1 << 7)) != 0,
        }
    }
}

#[derive(Clone, Debug)]
pub struct Joypad {
    select: u8, // bits 4 & 5 of 0xFF00
    buttons: ButtonState,
}

impl Joypad {
    pub fn new() -> Self {
        Self {
            select: 0x30,
            buttons: ButtonState::default(),
        }
    }

    pub fn reset(&mut self) {
        *self = Self::new();
    }

    pub fn set_buttons(&mut self, next: ButtonState) -> bool {
        let prev_val = self.read() & 0x0F;
        self.buttons = next;
        let next_val = self.read() & 0x0F;
        // Interrupt fires on any high -> low transition in low nibble
        (prev_val & !next_val) != 0
    }

    pub fn write(&mut self, val: u8) {
        self.select = val & 0x30;
    }

    pub fn read(&self) -> u8 {
        let mut out = 0xCF | self.select;
        if (self.select & 0x10) == 0 {
            if self.buttons.right {
                out &= !0x01;
            }
            if self.buttons.left {
                out &= !0x02;
            }
            if self.buttons.up {
                out &= !0x04;
            }
            if self.buttons.down {
                out &= !0x08;
            }
        }
        if (self.select & 0x20) == 0 {
            if self.buttons.a {
                out &= !0x01;
            }
            if self.buttons.b {
                out &= !0x02;
            }
            if self.buttons.select {
                out &= !0x04;
            }
            if self.buttons.start {
                out &= !0x08;
            }
        }
        out
    }
}
