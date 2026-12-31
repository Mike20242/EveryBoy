/// Sharp SM83 CPU emulator (all 256 base + 256 CB-prefixed opcodes,
/// accurate flags, EI delay, HALT bug, CGB STOP speed switch, interrupts).

use crate::mmu::Mmu;

const FLAG_Z: u8 = 0x80;
const FLAG_N: u8 = 0x40;
const FLAG_H: u8 = 0x20;
const FLAG_C: u8 = 0x10;

#[derive(Clone, Debug)]
pub struct Cpu {
    pub a: u8,
    pub f: u8,
    pub b: u8,
    pub c: u8,
    pub d: u8,
    pub e: u8,
    pub h: u8,
    pub l: u8,
    pub sp: u16,
    pub pc: u16,
    pub ime: bool,
    pub ime_delay: u8,
    pub halted: bool,
    pub halt_bug: bool,
}

impl Cpu {
    pub fn new() -> Self {
        Self {
            a: 0,
            f: 0,
            b: 0,
            c: 0,
            d: 0,
            e: 0,
            h: 0,
            l: 0,
            sp: 0,
            pc: 0,
            ime: false,
            ime_delay: 0,
            halted: false,
            halt_bug: false,
        }
    }

    pub fn reset_for_boot_rom(&mut self) {
        *self = Self::new();
    }

    #[inline] fn af(&self) -> u16 { ((self.a as u16) << 8) | (self.f as u16 & 0xF0) }
    #[inline] fn set_af(&mut self, v: u16) { self.a = (v >> 8) as u8; self.f = (v & 0xF0) as u8; }
    #[inline] fn bc(&self) -> u16 { ((self.b as u16) << 8) | self.c as u16 }
    #[inline] fn set_bc(&mut self, v: u16) { self.b = (v >> 8) as u8; self.c = v as u8; }
    #[inline] fn de(&self) -> u16 { ((self.d as u16) << 8) | self.e as u16 }
    #[inline] fn set_de(&mut self, v: u16) { self.d = (v >> 8) as u8; self.e = v as u8; }
    #[inline] fn hl(&self) -> u16 { ((self.h as u16) << 8) | self.l as u16 }
    #[inline] fn set_hl(&mut self, v: u16) { self.h = (v >> 8) as u8; self.l = v as u8; }

    #[inline] fn flag(&self, mask: u8) -> bool { (self.f & mask) != 0 }
    #[inline] fn set_flag(&mut self, mask: u8, on: bool) {
        if on { self.f |= mask; } else { self.f &= !mask; }
        self.f &= 0xF0;
    }

    #[inline]
    fn fetch_u8(&mut self, mmu: &Mmu) -> u8 {
        let v = mmu.read(self.pc);
        if self.halt_bug {
            self.halt_bug = false;
        } else {
            self.pc = self.pc.wrapping_add(1);
        }
        v
    }

    #[inline]
    fn fetch_u16(&mut self, mmu: &Mmu) -> u16 {
        let lo = self.fetch_u8(mmu) as u16;
        let hi = self.fetch_u8(mmu) as u16;
        lo | (hi << 8)
    }

    #[inline]
    fn push_u16(&mut self, mmu: &mut Mmu, v: u16) {
        self.sp = self.sp.wrapping_sub(1);
        mmu.write(self.sp, (v >> 8) as u8);
        self.sp = self.sp.wrapping_sub(1);
        mmu.write(self.sp, (v & 0xFF) as u8);
    }

    #[inline]
    fn pop_u16(&mut self, mmu: &Mmu) -> u16 {
        let lo = mmu.read(self.sp) as u16;
        self.sp = self.sp.wrapping_add(1);
        let hi = mmu.read(self.sp) as u16;
        self.sp = self.sp.wrapping_add(1);
        lo | (hi << 8)
    }

    fn read_r8(&self, mmu: &Mmu, idx: u8) -> u8 {
        match idx & 7 {
            0 => self.b,
            1 => self.c,
            2 => self.d,
            3 => self.e,
            4 => self.h,
            5 => self.l,
            6 => mmu.read(self.hl()),
            7 => self.a,
            _ => unreachable!(),
        }
    }

    fn write_r8(&mut self, mmu: &mut Mmu, idx: u8, val: u8) {
        match idx & 7 {
            0 => self.b = val,
            1 => self.c = val,
            2 => self.d = val,
            3 => self.e = val,
            4 => self.h = val,
            5 => self.l = val,
            6 => mmu.write(self.hl(), val),
            7 => self.a = val,
            _ => unreachable!(),
        }
    }

    fn alu_add(&mut self, val: u8, carry: bool) {
        let c = if carry && self.flag(FLAG_C) { 1u8 } else { 0u8 };
        let res = self.a as u16 + val as u16 + c as u16;
        let h = ((self.a & 0x0F) + (val & 0x0F) + c) > 0x0F;
        self.a = res as u8;
        self.f = 0;
        self.set_flag(FLAG_Z, self.a == 0);
        self.set_flag(FLAG_H, h);
        self.set_flag(FLAG_C, res > 0xFF);
    }

    fn alu_sub(&mut self, val: u8, carry: bool) -> u8 {
        let c = if carry && self.flag(FLAG_C) { 1u8 } else { 0u8 };
        let res = (self.a as i16) - (val as i16) - (c as i16);
        let h = ((self.a & 0x0F) as i8 - (val & 0x0F) as i8 - c as i8) < 0;
        let out = res as u8;
        self.f = FLAG_N;
        self.set_flag(FLAG_Z, out == 0);
        self.set_flag(FLAG_H, h);
        self.set_flag(FLAG_C, res < 0);
        out
    }

    fn alu_and(&mut self, val: u8) {
        self.a &= val;
        self.f = FLAG_H;
        self.set_flag(FLAG_Z, self.a == 0);
    }

    fn alu_xor(&mut self, val: u8) {
        self.a ^= val;
        self.f = 0;
        self.set_flag(FLAG_Z, self.a == 0);
    }

    fn alu_or(&mut self, val: u8) {
        self.a |= val;
        self.f = 0;
        self.set_flag(FLAG_Z, self.a == 0);
    }

    fn inc_u8(&mut self, val: u8) -> u8 {
        let res = val.wrapping_add(1);
        let c = self.flag(FLAG_C);
        self.f = 0;
        self.set_flag(FLAG_Z, res == 0);
        self.set_flag(FLAG_H, (val & 0x0F) == 0x0F);
        self.set_flag(FLAG_C, c);
        res
    }

    fn dec_u8(&mut self, val: u8) -> u8 {
        let res = val.wrapping_sub(1);
        let c = self.flag(FLAG_C);
        self.f = FLAG_N;
        self.set_flag(FLAG_Z, res == 0);
        self.set_flag(FLAG_H, (val & 0x0F) == 0x00);
        self.set_flag(FLAG_C, c);
        res
    }

    fn add_hl(&mut self, val: u16) {
        let hl = self.hl();
        let res = hl as u32 + val as u32;
        let z = self.flag(FLAG_Z);
        self.f = 0;
        self.set_flag(FLAG_Z, z);
        self.set_flag(FLAG_H, ((hl & 0x0FFF) + (val & 0x0FFF)) > 0x0FFF);
        self.set_flag(FLAG_C, res > 0xFFFF);
        self.set_hl(res as u16);
    }

    fn add_sp_signed(&mut self, imm: i8) -> u16 {
        let sp = self.sp;
        let u = imm as u8;
        let h = ((sp & 0x0F) + (u as u16 & 0x0F)) > 0x0F;
        let c = ((sp & 0xFF) + (u as u16)) > 0xFF;
        self.f = 0;
        self.set_flag(FLAG_H, h);
        self.set_flag(FLAG_C, c);
        sp.wrapping_add(imm as i16 as u16)
    }

    fn daa(&mut self) {
        let mut adj = 0u8;
        let mut c = self.flag(FLAG_C);
        if !self.flag(FLAG_N) {
            if self.flag(FLAG_H) || (self.a & 0x0F) > 0x09 {
                adj |= 0x06;
            }
            if c || self.a > 0x99 {
                adj |= 0x60;
                c = true;
            }
            self.a = self.a.wrapping_add(adj);
        } else {
            if self.flag(FLAG_H) {
                adj |= 0x06;
            }
            if c {
                adj |= 0x60;
            }
            self.a = self.a.wrapping_sub(adj);
        }
        self.set_flag(FLAG_Z, self.a == 0);
        self.set_flag(FLAG_H, false);
        self.set_flag(FLAG_C, c);
    }

    fn cond(&self, code: u8) -> bool {
        match code & 3 {
            0 => !self.flag(FLAG_Z),
            1 => self.flag(FLAG_Z),
            2 => !self.flag(FLAG_C),
            3 => self.flag(FLAG_C),
            _ => unreachable!(),
        }
    }

    fn service_interrupts(&mut self, mmu: &mut Mmu) -> u32 {
        let pending = mmu.if_reg & mmu.ie_reg & 0x1F;
        if pending == 0 {
            return 0;
        }
        if self.halted {
            self.halted = false;
        }
        if !self.ime {
            return 0;
        }

        let bit = pending.trailing_zeros() as u8;
        mmu.if_reg &= !(1 << bit);
        self.ime = false;
        self.ime_delay = 0;

        let pc = self.pc;
        self.push_u16(mmu, pc);
        self.pc = 0x0040 + (bit as u16) * 8;
        20
    }

    pub fn step(&mut self, mmu: &mut Mmu) -> u32 {
        let irq_cycles = self.service_interrupts(mmu);
        if irq_cycles > 0 {
            return irq_cycles;
        }

        if self.halted {
            return 4;
        }

        if self.ime_delay > 0 {
            self.ime_delay -= 1;
            if self.ime_delay == 0 {
                self.ime = true;
            }
        }

        let op = self.fetch_u8(mmu);
        self.exec_opcode(op, mmu)
    }

    fn exec_opcode(&mut self, op: u8, mmu: &mut Mmu) -> u32 {
        match op {
            0x00 => 4, // NOP
            0x01 => { let v = self.fetch_u16(mmu); self.set_bc(v); 12 }
            0x02 => { mmu.write(self.bc(), self.a); 8 }
            0x03 => { self.set_bc(self.bc().wrapping_add(1)); 8 }
            0x04 => { self.b = self.inc_u8(self.b); 4 }
            0x05 => { self.b = self.dec_u8(self.b); 4 }
            0x06 => { self.b = self.fetch_u8(mmu); 8 }
            0x07 => { // RLCA
                let c = (self.a >> 7) & 1;
                self.a = (self.a << 1) | c;
                self.f = if c != 0 { FLAG_C } else { 0 };
                4
            }
            0x08 => {
                let addr = self.fetch_u16(mmu);
                mmu.write(addr, (self.sp & 0xFF) as u8);
                mmu.write(addr.wrapping_add(1), (self.sp >> 8) as u8);
                20
            }
            0x09 => { self.add_hl(self.bc()); 8 }
            0x0A => { self.a = mmu.read(self.bc()); 8 }
            0x0B => { self.set_bc(self.bc().wrapping_sub(1)); 8 }
            0x0C => { self.c = self.inc_u8(self.c); 4 }
            0x0D => { self.c = self.dec_u8(self.c); 4 }
            0x0E => { self.c = self.fetch_u8(mmu); 8 }
            0x0F => { // RRCA
                let c = self.a & 1;
                self.a = (self.a >> 1) | (c << 7);
                self.f = if c != 0 { FLAG_C } else { 0 };
                4
            }
            0x10 => { // STOP (CGB double-speed switch!)
                let _ = self.fetch_u8(mmu);
                if mmu.prepare_speed_switch {
                    mmu.prepare_speed_switch = false;
                    mmu.double_speed = !mmu.double_speed;
                    mmu.timer.sys_counter = 0;
                    4
                } else {
                    self.halted = true;
                    4
                }
            }
            0x11 => { let v = self.fetch_u16(mmu); self.set_de(v); 12 }
            0x12 => { mmu.write(self.de(), self.a); 8 }
            0x13 => { self.set_de(self.de().wrapping_add(1)); 8 }
            0x14 => { self.d = self.inc_u8(self.d); 4 }
            0x15 => { self.d = self.dec_u8(self.d); 4 }
            0x16 => { self.d = self.fetch_u8(mmu); 8 }
            0x17 => { // RLA
                let old_c = if self.flag(FLAG_C) { 1 } else { 0 };
                let new_c = (self.a >> 7) & 1;
                self.a = (self.a << 1) | old_c;
                self.f = if new_c != 0 { FLAG_C } else { 0 };
                4
            }
            0x18 => {
                let off = self.fetch_u8(mmu) as i8;
                self.pc = self.pc.wrapping_add(off as i16 as u16);
                12
            }
            0x19 => { self.add_hl(self.de()); 8 }
            0x1A => { self.a = mmu.read(self.de()); 8 }
            0x1B => { self.set_de(self.de().wrapping_sub(1)); 8 }
            0x1C => { self.e = self.inc_u8(self.e); 4 }
            0x1D => { self.e = self.dec_u8(self.e); 4 }
            0x1E => { self.e = self.fetch_u8(mmu); 8 }
            0x1F => { // RRA
                let old_c = if self.flag(FLAG_C) { 0x80 } else { 0 };
                let new_c = self.a & 1;
                self.a = (self.a >> 1) | old_c;
                self.f = if new_c != 0 { FLAG_C } else { 0 };
                4
            }
            0x20 | 0x28 | 0x30 | 0x38 => {
                let off = self.fetch_u8(mmu) as i8;
                if self.cond((op >> 3) & 3) {
                    self.pc = self.pc.wrapping_add(off as i16 as u16);
                    12
                } else {
                    8
                }
            }
            0x21 => { let v = self.fetch_u16(mmu); self.set_hl(v); 12 }
            0x22 => {
                let hl = self.hl();
                mmu.write(hl, self.a);
                self.set_hl(hl.wrapping_add(1));
                8
            }
            0x23 => { self.set_hl(self.hl().wrapping_add(1)); 8 }
            0x24 => { self.h = self.inc_u8(self.h); 4 }
            0x25 => { self.h = self.dec_u8(self.h); 4 }
            0x26 => { self.h = self.fetch_u8(mmu); 8 }
            0x27 => { self.daa(); 4 }
            0x29 => { self.add_hl(self.hl()); 8 }
            0x2A => {
                let hl = self.hl();
                self.a = mmu.read(hl);
                self.set_hl(hl.wrapping_add(1));
                8
            }
            0x2B => { self.set_hl(self.hl().wrapping_sub(1)); 8 }
            0x2C => { self.l = self.inc_u8(self.l); 4 }
            0x2D => { self.l = self.dec_u8(self.l); 4 }
            0x2E => { self.l = self.fetch_u8(mmu); 8 }
            0x2F => { // CPL
                self.a = !self.a;
                self.set_flag(FLAG_N, true);
                self.set_flag(FLAG_H, true);
                4
            }
            0x31 => { self.sp = self.fetch_u16(mmu); 12 }
            0x32 => {
                let hl = self.hl();
                mmu.write(hl, self.a);
                self.set_hl(hl.wrapping_sub(1));
                8
            }
            0x33 => { self.sp = self.sp.wrapping_add(1); 8 }
            0x34 => {
                let hl = self.hl();
                let v = self.inc_u8(mmu.read(hl));
                mmu.write(hl, v);
                12
            }
            0x35 => {
                let hl = self.hl();
                let v = self.dec_u8(mmu.read(hl));
                mmu.write(hl, v);
                12
            }
            0x36 => {
                let v = self.fetch_u8(mmu);
                mmu.write(self.hl(), v);
                12
            }
            0x37 => { // SCF
                self.set_flag(FLAG_N, false);
                self.set_flag(FLAG_H, false);
                self.set_flag(FLAG_C, true);
                4
            }
            0x39 => { self.add_hl(self.sp); 8 }
            0x3A => {
                let hl = self.hl();
                self.a = mmu.read(hl);
                self.set_hl(hl.wrapping_sub(1));
                8
            }
            0x3B => { self.sp = self.sp.wrapping_sub(1); 8 }
            0x3C => { self.a = self.inc_u8(self.a); 4 }
            0x3D => { self.a = self.dec_u8(self.a); 4 }
            0x3E => { self.a = self.fetch_u8(mmu); 8 }
            0x3F => { // CCF
                let c = !self.flag(FLAG_C);
                self.set_flag(FLAG_N, false);
                self.set_flag(FLAG_H, false);
                self.set_flag(FLAG_C, c);
                4
            }
            0x76 => { // HALT
                let pending = mmu.if_reg & mmu.ie_reg & 0x1F;
                if !self.ime && pending != 0 {
                    self.halt_bug = true;
                } else {
                    self.halted = true;
                }
                4
            }
            0x40..=0x7F => {
                let dst = (op >> 3) & 7;
                let src = op & 7;
                let v = self.read_r8(mmu, src);
                self.write_r8(mmu, dst, v);
                if dst == 6 || src == 6 { 8 } else { 4 }
            }
            0x80..=0xBF => {
                let src = op & 7;
                let v = self.read_r8(mmu, src);
                match (op >> 3) & 7 {
                    0 => self.alu_add(v, false),
                    1 => self.alu_add(v, true),
                    2 => self.a = self.alu_sub(v, false),
                    3 => self.a = self.alu_sub(v, true),
                    4 => self.alu_and(v),
                    5 => self.alu_xor(v),
                    6 => self.alu_or(v),
                    7 => { let _ = self.alu_sub(v, false); }
                    _ => unreachable!(),
                }
                if src == 6 { 8 } else { 4 }
            }
            0xC0 | 0xC8 | 0xD0 | 0xD8 => {
                if self.cond((op >> 3) & 3) {
                    self.pc = self.pop_u16(mmu);
                    20
                } else {
                    8
                }
            }
            0xC1 => { let v = self.pop_u16(mmu); self.set_bc(v); 12 }
            0xD1 => { let v = self.pop_u16(mmu); self.set_de(v); 12 }
            0xE1 => { let v = self.pop_u16(mmu); self.set_hl(v); 12 }
            0xF1 => { let v = self.pop_u16(mmu); self.set_af(v); 12 }
            0xC2 | 0xCA | 0xD2 | 0xDA => {
                let addr = self.fetch_u16(mmu);
                if self.cond((op >> 3) & 3) {
                    self.pc = addr;
                    16
                } else {
                    12
                }
            }
            0xC3 => { self.pc = self.fetch_u16(mmu); 16 }
            0xC4 | 0xCC | 0xD4 | 0xDC => {
                let addr = self.fetch_u16(mmu);
                if self.cond((op >> 3) & 3) {
                    let pc = self.pc;
                    self.push_u16(mmu, pc);
                    self.pc = addr;
                    24
                } else {
                    12
                }
            }
            0xC5 => { let v = self.bc(); self.push_u16(mmu, v); 16 }
            0xD5 => { let v = self.de(); self.push_u16(mmu, v); 16 }
            0xE5 => { let v = self.hl(); self.push_u16(mmu, v); 16 }
            0xF5 => { let v = self.af(); self.push_u16(mmu, v); 16 }
            0xC6 => { let v = self.fetch_u8(mmu); self.alu_add(v, false); 8 }
            0xCE => { let v = self.fetch_u8(mmu); self.alu_add(v, true); 8 }
            0xD6 => { let v = self.fetch_u8(mmu); self.a = self.alu_sub(v, false); 8 }
            0xDE => { let v = self.fetch_u8(mmu); self.a = self.alu_sub(v, true); 8 }
            0xE6 => { let v = self.fetch_u8(mmu); self.alu_and(v); 8 }
            0xEE => { let v = self.fetch_u8(mmu); self.alu_xor(v); 8 }
            0xF6 => { let v = self.fetch_u8(mmu); self.alu_or(v); 8 }
            0xFE => { let v = self.fetch_u8(mmu); let _ = self.alu_sub(v, false); 8 }
            0xC7 | 0xCF | 0xD7 | 0xDF | 0xE7 | 0xEF | 0xF7 | 0xFF => {
                let pc = self.pc;
                self.push_u16(mmu, pc);
                self.pc = (op & 0x38) as u16;
                16
            }
            0xC9 => { self.pc = self.pop_u16(mmu); 16 }
            0xD9 => { self.pc = self.pop_u16(mmu); self.ime = true; 16 } // RETI
            0xCB => {
                let cb = self.fetch_u8(mmu);
                self.exec_cb(cb, mmu)
            }
            0xCD => {
                let addr = self.fetch_u16(mmu);
                let pc = self.pc;
                self.push_u16(mmu, pc);
                self.pc = addr;
                24
            }
            0xE0 => {
                let off = self.fetch_u8(mmu) as u16;
                mmu.write(0xFF00 | off, self.a);
                12
            }
            0xF0 => {
                let off = self.fetch_u8(mmu) as u16;
                self.a = mmu.read(0xFF00 | off);
                12
            }
            0xE2 => { mmu.write(0xFF00 | (self.c as u16), self.a); 8 }
            0xF2 => { self.a = mmu.read(0xFF00 | (self.c as u16)); 8 }
            0xE8 => {
                let imm = self.fetch_u8(mmu) as i8;
                self.sp = self.add_sp_signed(imm);
                16
            }
            0xF8 => {
                let imm = self.fetch_u8(mmu) as i8;
                let res = self.add_sp_signed(imm);
                self.set_hl(res);
                12
            }
            0xE9 => { self.pc = self.hl(); 4 }
            0xF9 => { self.sp = self.hl(); 8 }
            0xEA => {
                let addr = self.fetch_u16(mmu);
                mmu.write(addr, self.a);
                16
            }
            0xFA => {
                let addr = self.fetch_u16(mmu);
                self.a = mmu.read(addr);
                16
            }
            0xF3 => { self.ime = false; self.ime_delay = 0; 4 } // DI
            0xFB => { self.ime_delay = 2; 4 } // EI (takes effect after next instruction)
            // Illegal opcodes behave as NOP/halt
            0xD3 | 0xDB | 0xDD | 0xE3 | 0xE4 | 0xEB | 0xEC | 0xED | 0xF4 | 0xFC | 0xFD => 4,
        }
    }

    fn exec_cb(&mut self, op: u8, mmu: &mut Mmu) -> u32 {
        let reg = op & 7;
        let val = self.read_r8(mmu, reg);
        let group = op >> 6;
        let bit = (op >> 3) & 7;

        match group {
            0 => {
                let res = match bit {
                    0 => { // RLC
                        let c = (val >> 7) & 1;
                        let r = (val << 1) | c;
                        self.f = if c != 0 { FLAG_C } else { 0 };
                        self.set_flag(FLAG_Z, r == 0);
                        r
                    }
                    1 => { // RRC
                        let c = val & 1;
                        let r = (val >> 1) | (c << 7);
                        self.f = if c != 0 { FLAG_C } else { 0 };
                        self.set_flag(FLAG_Z, r == 0);
                        r
                    }
                    2 => { // RL
                        let old_c = if self.flag(FLAG_C) { 1 } else { 0 };
                        let new_c = (val >> 7) & 1;
                        let r = (val << 1) | old_c;
                        self.f = if new_c != 0 { FLAG_C } else { 0 };
                        self.set_flag(FLAG_Z, r == 0);
                        r
                    }
                    3 => { // RR
                        let old_c = if self.flag(FLAG_C) { 0x80 } else { 0 };
                        let new_c = val & 1;
                        let r = (val >> 1) | old_c;
                        self.f = if new_c != 0 { FLAG_C } else { 0 };
                        self.set_flag(FLAG_Z, r == 0);
                        r
                    }
                    4 => { // SLA
                        let c = (val >> 7) & 1;
                        let r = val << 1;
                        self.f = if c != 0 { FLAG_C } else { 0 };
                        self.set_flag(FLAG_Z, r == 0);
                        r
                    }
                    5 => { // SRA
                        let c = val & 1;
                        let r = (val >> 1) | (val & 0x80);
                        self.f = if c != 0 { FLAG_C } else { 0 };
                        self.set_flag(FLAG_Z, r == 0);
                        r
                    }
                    6 => { // SWAP
                        let r = val.rotate_left(4);
                        self.f = 0;
                        self.set_flag(FLAG_Z, r == 0);
                        r
                    }
                    7 => { // SRL
                        let c = val & 1;
                        let r = val >> 1;
                        self.f = if c != 0 { FLAG_C } else { 0 };
                        self.set_flag(FLAG_Z, r == 0);
                        r
                    }
                    _ => unreachable!(),
                };
                self.write_r8(mmu, reg, res);
                if reg == 6 { 16 } else { 8 }
            }
            1 => { // BIT
                let c = self.flag(FLAG_C);
                self.f = FLAG_H;
                self.set_flag(FLAG_Z, (val & (1 << bit)) == 0);
                self.set_flag(FLAG_C, c);
                if reg == 6 { 12 } else { 8 }
            }
            2 => { // RES
                self.write_r8(mmu, reg, val & !(1 << bit));
                if reg == 6 { 16 } else { 8 }
            }
            3 => { // SET
                self.write_r8(mmu, reg, val | (1 << bit));
                if reg == 6 { 16 } else { 8 }
            }
            _ => unreachable!(),
        }
    }
}
