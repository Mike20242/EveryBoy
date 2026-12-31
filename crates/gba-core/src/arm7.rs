/// Pure Rust ARM7TDMI CPU core implementing full ARM (32-bit) and Thumb (16-bit)
/// instruction sets, banked registers, CPSR/SPSR, SWI/IRQ exception handling, and
/// accurate pipeline PC offsets (+8 ARM, +4 Thumb) required by real `gba_bios.bin`.

use crate::bus::GbaBus;

const MODE_USR: u32 = 0x10;
const MODE_FIQ: u32 = 0x11;
const MODE_IRQ: u32 = 0x12;
const MODE_SVC: u32 = 0x13;
const MODE_ABT: u32 = 0x17;
const MODE_UND: u32 = 0x1B;

const FLAG_N: u32 = 1 << 31;
const FLAG_Z: u32 = 1 << 30;
const FLAG_C: u32 = 1 << 29;
const FLAG_V: u32 = 1 << 28;
const FLAG_I: u32 = 1 << 7;
const FLAG_F: u32 = 1 << 6;
const FLAG_T: u32 = 1 << 5;

pub struct Arm7 {
    pub r: [u32; 16],
    pub cpsr: u32,

    // Banked registers
    r_usr: [u32; 7], // R8..R14
    r_fiq: [u32; 7], // R8..R14
    r_irq: [u32; 2], // R13, R14
    r_svc: [u32; 2], // R13, R14
    r_abt: [u32; 2], // R13, R14
    r_und: [u32; 2], // R13, R14

    spsr_fiq: u32,
    spsr_irq: u32,
    spsr_svc: u32,
    spsr_abt: u32,
    spsr_und: u32,

    next_seq_pc: u32,
}

impl Arm7 {
    pub fn new() -> Self {
        Self {
            r: [0; 16],
            cpsr: MODE_SVC | FLAG_I | FLAG_F,
            r_usr: [0; 7],
            r_fiq: [0; 7],
            r_irq: [0; 2],
            r_svc: [0; 2],
            r_abt: [0; 2],
            r_und: [0; 2],
            spsr_fiq: 0,
            spsr_irq: 0,
            spsr_svc: 0,
            spsr_abt: 0,
            spsr_und: 0,
            next_seq_pc: 0xFFFF_FFFF,
        }
    }

    /// Resets CPU to start executing real `gba_bios.bin` at `0x00000000`.
    pub fn reset_for_bios(&mut self) {
        *self = Self::new();
        self.r[15] = 0x0000_0000;
        self.cpsr = MODE_SVC | FLAG_I | FLAG_F;
    }

    #[inline]
    pub fn is_thumb(&self) -> bool {
        (self.cpsr & FLAG_T) != 0
    }

    #[inline]
    pub fn mode(&self) -> u32 {
        self.cpsr & 0x1F
    }

    #[inline]
    fn get_spsr(&self) -> u32 {
        match self.mode() {
            MODE_FIQ => self.spsr_fiq,
            MODE_IRQ => self.spsr_irq,
            MODE_SVC => self.spsr_svc,
            MODE_ABT => self.spsr_abt,
            MODE_UND => self.spsr_und,
            _ => self.cpsr,
        }
    }

    #[inline]
    fn set_spsr(&mut self, val: u32) {
        match self.mode() {
            MODE_FIQ => self.spsr_fiq = val,
            MODE_IRQ => self.spsr_irq = val,
            MODE_SVC => self.spsr_svc = val,
            MODE_ABT => self.spsr_abt = val,
            MODE_UND => self.spsr_und = val,
            _ => {}
        }
    }

    fn switch_mode(&mut self, new_mode: u32) {
        let old_mode = self.mode();
        if old_mode == new_mode {
            return;
        }
        // Save current bank
        match old_mode {
            MODE_FIQ => self.r_fiq.copy_from_slice(&self.r[8..15]),
            MODE_IRQ => {
                self.r_usr[..5].copy_from_slice(&self.r[8..13]);
                self.r_irq = [self.r[13], self.r[14]];
            }
            MODE_SVC => {
                self.r_usr[..5].copy_from_slice(&self.r[8..13]);
                self.r_svc = [self.r[13], self.r[14]];
            }
            MODE_ABT => {
                self.r_usr[..5].copy_from_slice(&self.r[8..13]);
                self.r_abt = [self.r[13], self.r[14]];
            }
            MODE_UND => {
                self.r_usr[..5].copy_from_slice(&self.r[8..13]);
                self.r_und = [self.r[13], self.r[14]];
            }
            _ => self.r_usr.copy_from_slice(&self.r[8..15]),
        }

        // Load new bank
        match new_mode {
            MODE_FIQ => self.r[8..15].copy_from_slice(&self.r_fiq),
            MODE_IRQ => {
                self.r[8..13].copy_from_slice(&self.r_usr[..5]);
                self.r[13] = self.r_irq[0];
                self.r[14] = self.r_irq[1];
            }
            MODE_SVC => {
                self.r[8..13].copy_from_slice(&self.r_usr[..5]);
                self.r[13] = self.r_svc[0];
                self.r[14] = self.r_svc[1];
            }
            MODE_ABT => {
                self.r[8..13].copy_from_slice(&self.r_usr[..5]);
                self.r[13] = self.r_abt[0];
                self.r[14] = self.r_abt[1];
            }
            MODE_UND => {
                self.r[8..13].copy_from_slice(&self.r_usr[..5]);
                self.r[13] = self.r_und[0];
                self.r[14] = self.r_und[1];
            }
            _ => self.r[8..15].copy_from_slice(&self.r_usr),
        }

        self.cpsr = (self.cpsr & !0x1F) | new_mode;
    }

    fn set_cpsr(&mut self, val: u32) {
        let new_mode = val & 0x1F;
        self.switch_mode(new_mode);
        self.cpsr = val;
    }

    fn trigger_exception(&mut self, new_mode: u32, vector: u32, lr_val: u32) {
        let saved_cpsr = self.cpsr;
        self.switch_mode(new_mode);
        self.set_spsr(saved_cpsr);
        self.r[14] = lr_val;
        self.cpsr = (self.cpsr & !FLAG_T) | FLAG_I;
        self.r[15] = vector;
    }

    #[inline]
    fn check_cond(&self, cond: u32) -> bool {
        let n = (self.cpsr & FLAG_N) != 0;
        let z = (self.cpsr & FLAG_Z) != 0;
        let c = (self.cpsr & FLAG_C) != 0;
        let v = (self.cpsr & FLAG_V) != 0;
        match cond {
            0x0 => z,
            0x1 => !z,
            0x2 => c,
            0x3 => !c,
            0x4 => n,
            0x5 => !n,
            0x6 => v,
            0x7 => !v,
            0x8 => c && !z,
            0x9 => !c || z,
            0xA => n == v,
            0xB => n != v,
            0xC => !z && (n == v),
            0xD => z || (n != v),
            0xE => true,
            _ => false,
        }
    }

    #[inline]
    fn set_nz(&mut self, res: u32) {
        self.cpsr &= !(FLAG_N | FLAG_Z);
        if (res & 0x8000_0000) != 0 {
            self.cpsr |= FLAG_N;
        }
        if res == 0 {
            self.cpsr |= FLAG_Z;
        }
    }

    #[inline]
    fn set_nzc(&mut self, res: u32, carry: bool) {
        self.cpsr &= !(FLAG_N | FLAG_Z | FLAG_C);
        if (res & 0x8000_0000) != 0 {
            self.cpsr |= FLAG_N;
        }
        if res == 0 {
            self.cpsr |= FLAG_Z;
        }
        if carry {
            self.cpsr |= FLAG_C;
        }
    }

    #[inline]
    fn set_nzcv(&mut self, res: u32, carry: bool, overflow: bool) {
        self.cpsr &= !(FLAG_N | FLAG_Z | FLAG_C | FLAG_V);
        if (res & 0x8000_0000) != 0 {
            self.cpsr |= FLAG_N;
        }
        if res == 0 {
            self.cpsr |= FLAG_Z;
        }
        if carry {
            self.cpsr |= FLAG_C;
        }
        if overflow {
            self.cpsr |= FLAG_V;
        }
    }

    #[inline]
    fn add_flags(&mut self, a: u32, b: u32) -> u32 {
        let sum64 = a as u64 + b as u64;
        let res = sum64 as u32;
        let carry = sum64 > 0xFFFF_FFFF;
        let overflow = ((!(a ^ b)) & (a ^ res) & 0x8000_0000) != 0;
        self.set_nzcv(res, carry, overflow);
        res
    }

    #[inline]
    fn adc_flags(&mut self, a: u32, b: u32, c_in: u32) -> u32 {
        let sum64 = a as u64 + b as u64 + c_in as u64;
        let res = sum64 as u32;
        let carry = sum64 > 0xFFFF_FFFF;
        let overflow = ((!(a ^ b)) & (a ^ res) & 0x8000_0000) != 0;
        self.set_nzcv(res, carry, overflow);
        res
    }

    #[inline]
    fn sub_flags(&mut self, a: u32, b: u32) -> u32 {
        let res = a.wrapping_sub(b);
        let carry = a >= b;
        let overflow = ((a ^ b) & (a ^ res) & 0x8000_0000) != 0;
        self.set_nzcv(res, carry, overflow);
        res
    }

    #[inline]
    fn sbc_flags(&mut self, a: u32, b: u32, c_in: u32) -> u32 {
        let sub64 = (a as i64) - (b as i64) - (1 - c_in as i64);
        let res = sub64 as u32;
        let carry = sub64 >= 0;
        let overflow = ((a ^ b) & (a ^ res) & 0x8000_0000) != 0;
        self.set_nzcv(res, carry, overflow);
        res
    }

    /// Barrel shifter for ARM/Thumb immediate & register shifts.
    fn shift_imm(&self, val: u32, shift_type: u32, amount: u32) -> (u32, bool) {
        let c_in = (self.cpsr & FLAG_C) != 0;
        match shift_type {
            0 => {
                // LSL
                if amount == 0 {
                    (val, c_in)
                } else if amount < 32 {
                    (val << amount, ((val >> (32 - amount)) & 1) != 0)
                } else if amount == 32 {
                    (0, (val & 1) != 0)
                } else {
                    (0, false)
                }
            }
            1 => {
                // LSR
                if amount == 0 || amount == 32 {
                    (0, (val >> 31) != 0)
                } else if amount < 32 {
                    (val >> amount, ((val >> (amount - 1)) & 1) != 0)
                } else {
                    (0, false)
                }
            }
            2 => {
                // ASR
                if amount == 0 || amount >= 32 {
                    let sign = (val >> 31) != 0;
                    (if sign { 0xFFFF_FFFF } else { 0 }, sign)
                } else {
                    let res = ((val as i32) >> amount) as u32;
                    (res, ((val >> (amount - 1)) & 1) != 0)
                }
            }
            _ => {
                // ROR / RRX
                if amount == 0 {
                    // RRX
                    let carry = (val & 1) != 0;
                    let res = (val >> 1) | if c_in { 0x8000_0000 } else { 0 };
                    (res, carry)
                } else {
                    let amt = amount & 31;
                    if amt == 0 {
                        (val, (val >> 31) != 0)
                    } else {
                        let res = val.rotate_right(amt);
                        (res, (res >> 31) != 0)
                    }
                }
            }
        }
    }

    fn shift_reg(&self, val: u32, shift_type: u32, amount: u32) -> (u32, bool) {
        let c_in = (self.cpsr & FLAG_C) != 0;
        let amt = amount & 0xFF;
        if amt == 0 {
            return (val, c_in);
        }
        match shift_type {
            0 => {
                if amt < 32 {
                    (val << amt, ((val >> (32 - amt)) & 1) != 0)
                } else if amt == 32 {
                    (0, (val & 1) != 0)
                } else {
                    (0, false)
                }
            }
            1 => {
                if amt < 32 {
                    (val >> amt, ((val >> (amt - 1)) & 1) != 0)
                } else if amt == 32 {
                    (0, (val >> 31) != 0)
                } else {
                    (0, false)
                }
            }
            2 => {
                if amt < 32 {
                    (((val as i32) >> amt) as u32, ((val >> (amt - 1)) & 1) != 0)
                } else {
                    let sign = (val >> 31) != 0;
                    (if sign { 0xFFFF_FFFF } else { 0 }, sign)
                }
            }
            _ => {
                let r = amt & 31;
                if r == 0 {
                    (val, (val >> 31) != 0)
                } else {
                    let res = val.rotate_right(r);
                    (res, (res >> 31) != 0)
                }
            }
        }
    }

    #[inline]
    fn arm_read_word(&mut self, bus: &mut GbaBus, addr: u32) -> u32 {
        let word = bus.read32(addr);
        let rot = (addr & 3) * 8;
        if rot == 0 { word } else { word.rotate_right(rot) }
    }

    #[inline]
    fn arm_read_half(&mut self, bus: &mut GbaBus, addr: u32) -> u32 {
        let hw = bus.read16(addr) as u32;
        if (addr & 1) == 0 { hw } else { hw.rotate_right(8) }
    }

    #[inline]
    fn arm_read_shalf(&mut self, bus: &mut GbaBus, addr: u32) -> u32 {
        if (addr & 1) == 0 {
            bus.read16(addr) as i16 as i32 as u32
        } else {
            bus.read8(addr) as i8 as i32 as u32
        }
    }

    #[inline]
    fn reg_with_pc(&self, reg: usize, pc_off: u32) -> u32 {
        if reg == 15 {
            self.r[15].wrapping_add(pc_off)
        } else {
            self.r[reg]
        }
    }

    #[inline]
    fn rom_fetch_ws(waitcnt: u16, addr: u32, is_arm: bool, is_seq: bool) -> u32 {
        let (first_bits, second_bit, default_s) = match addr >> 24 {
            0x08..=0x09 => ((waitcnt >> 2) & 3, (waitcnt >> 4) & 1, 2u32),
            0x0A..=0x0B => ((waitcnt >> 5) & 3, (waitcnt >> 7) & 1, 4u32),
            0x0C..=0x0D => ((waitcnt >> 8) & 3, (waitcnt >> 10) & 1, 8u32),
            _ => return 0,
        };
        let n_cycles = match first_bits {
            0 => 4u32,
            1 => 3,
            2 => 2,
            _ => 8,
        };
        let s_cycles = if second_bit != 0 { 1u32 } else { default_s };
        let prefetch = (waitcnt & 0x4000) != 0;

        if !is_arm {
            if is_seq {
                if prefetch { 0 } else { s_cycles.saturating_sub(1) }
            } else {
                n_cycles.saturating_sub(1)
            }
        } else if is_seq {
            if prefetch {
                s_cycles.saturating_sub(1)
            } else {
                (s_cycles * 2).saturating_sub(1)
            }
        } else {
            (n_cycles + s_cycles).saturating_sub(1)
        }
    }

    /// Executes one instruction (or ticks while halted) and returns approximate cycle count.
    pub fn step(&mut self, bus: &mut GbaBus) -> u32 {
        if bus.halted {
            return 4;
        }

        // Check pending IRQ
        if (self.cpsr & FLAG_I) == 0 && bus.irq_pending() {
            let lr = self.r[15].wrapping_add(4);
            self.trigger_exception(MODE_IRQ, 0x0000_0018, lr);
            bus.pc_in_bios = true;
            self.next_seq_pc = 0xFFFF_FFFF;
            return 3;
        }

        let pc = self.r[15];
        bus.pc_in_bios = pc < 0x4000;
        if pc >= 0x0800_0000 {
            bus.bios_finished = true;
        }

        let base_cycles = if self.is_thumb() {
            let aligned_pc = pc & !1;
            let is_seq = aligned_pc == self.next_seq_pc;
            let instr = bus.read16(aligned_pc);
            if bus.pc_in_bios {
                bus.last_bios_fetch = (instr as u32) | ((instr as u32) << 16);
            }
            self.r[15] = aligned_pc.wrapping_add(2);
            self.next_seq_pc = aligned_pc.wrapping_add(2);
            let fetch_ws = match aligned_pc >> 24 {
                0x02 => 2,
                0x08..=0x0D => Self::rom_fetch_ws(bus.waitcnt, aligned_pc, false, is_seq),
                _ => 0,
            };
            self.exec_thumb(instr, aligned_pc, bus) + fetch_ws
        } else {
            let aligned_pc = pc & !3;
            let is_seq = aligned_pc == self.next_seq_pc;
            let instr = bus.read32(aligned_pc);
            if bus.pc_in_bios {
                bus.last_bios_fetch = instr;
            }
            self.r[15] = aligned_pc.wrapping_add(4);
            self.next_seq_pc = aligned_pc.wrapping_add(4);
            let fetch_ws = match aligned_pc >> 24 {
                0x02 => 5,
                0x08..=0x0D => Self::rom_fetch_ws(bus.waitcnt, aligned_pc, true, is_seq),
                _ => 0,
            };
            if self.check_cond(instr >> 28) {
                self.exec_arm(instr, aligned_pc, bus) + fetch_ws
            } else {
                1 + fetch_ws
            }
        };
        let dma = bus.dma_cycles;
        bus.dma_cycles = 0;
        base_cycles + dma
    }

    // ==================== ARM (32-bit) ====================

    fn exec_arm(&mut self, instr: u32, pc: u32, bus: &mut GbaBus) -> u32 {
        let bits_27_25 = (instr >> 25) & 0x07;
        match bits_27_25 {
            0b000 => {
                // Branch & Exchange (BX)
                if (instr & 0x0FFF_FFF0) == 0x012F_FF10 {
                    let rn = (instr & 0x0F) as usize;
                    let target = self.reg_with_pc(rn, 4);
                    if (target & 1) != 0 {
                        self.cpsr |= FLAG_T;
                        self.r[15] = target & !1;
                    } else {
                        self.cpsr &= !FLAG_T;
                        self.r[15] = target & !3;
                    }
                    return 3;
                }
                // Multiply / Multiply Long / Swap / Halfword transfer
                if (instr & 0x0000_0090) == 0x0000_0090 {
                    let op_hi = (instr >> 4) & 0x0F;
                    if op_hi == 0b1001 {
                        if (instr & 0x0FB0_0FF0) == 0x0100_0090 {
                            return self.arm_swap(instr, bus);
                        }
                        if (instr & 0x0FC0_00F0) == 0x0000_0090 {
                            return self.arm_mul(instr);
                        }
                        if (instr & 0x0F80_00F0) == 0x0080_0090 {
                            return self.arm_mull(instr);
                        }
                    }
                    return self.arm_halfword_transfer(instr, pc, bus);
                }
                // MRS / MSR
                if (instr & 0x0FBF_0FFF) == 0x010F_0000 {
                    let rd = ((instr >> 12) & 0x0F) as usize;
                    let use_spsr = (instr & (1 << 22)) != 0;
                    self.r[rd] = if use_spsr { self.get_spsr() } else { self.cpsr };
                    return 1;
                }
                if (instr & 0x0FB0_FFF0) == 0x0120_F000 {
                    let rm = (instr & 0x0F) as usize;
                    let val = self.r[rm];
                    return self.arm_msr(instr, val);
                }
                self.arm_data_proc(instr, pc)
            }
            0b001 => {
                // MSR immediate
                if (instr & 0x0FB0_F000) == 0x0320_F000 {
                    let imm = instr & 0xFF;
                    let rot = ((instr >> 8) & 0x0F) * 2;
                    let val = imm.rotate_right(rot);
                    return self.arm_msr(instr, val);
                }
                self.arm_data_proc(instr, pc)
            }
            0b010 | 0b011 => {
                // Undefined instruction space
                if bits_27_25 == 0b011 && (instr & 0x10) != 0 {
                    self.trigger_exception(MODE_UND, 0x0000_0004, pc.wrapping_add(4));
                    return 3;
                }
                self.arm_single_transfer(instr, pc, bus)
            }
            0b100 => self.arm_block_transfer(instr, pc, bus),
            0b101 => {
                // B / BL
                let link = (instr & (1 << 24)) != 0;
                if link {
                    self.r[14] = pc.wrapping_add(4);
                }
                let mut offset = (instr & 0x00FF_FFFF) as i32;
                offset = (offset << 8) >> 6; // sign-extend 24-bit and shift left 2
                self.r[15] = pc.wrapping_add(8).wrapping_add(offset as u32);
                3
            }
            0b111 => {
                if (instr & 0x0F00_0000) == 0x0F00_0000 {
                    // SWI
                    self.trigger_exception(MODE_SVC, 0x0000_0008, pc.wrapping_add(4));
                    bus.pc_in_bios = true;
                    3
                } else {
                    1
                }
            }
            _ => 1,
        }
    }

    fn arm_msr(&mut self, instr: u32, val: u32) -> u32 {
        let use_spsr = (instr & (1 << 22)) != 0;
        let mut mask = 0u32;
        if (instr & (1 << 19)) != 0 { mask |= 0xFF00_0000; }
        if (instr & (1 << 18)) != 0 { mask |= 0x00FF_0000; }
        if (instr & (1 << 17)) != 0 { mask |= 0x0000_FF00; }
        if (instr & (1 << 16)) != 0 { mask |= 0x0000_00FF; }

        if self.mode() == MODE_USR {
            mask &= 0xF000_0000;
        }
        if use_spsr {
            let cur = self.get_spsr();
            self.set_spsr((cur & !mask) | (val & mask));
        } else {
            let next = (self.cpsr & !mask) | (val & mask);
            self.set_cpsr(next);
        }
        1
    }

    fn arm_data_proc(&mut self, instr: u32, pc: u32) -> u32 {
        let imm = (instr & (1 << 25)) != 0;
        let opcode = (instr >> 21) & 0x0F;
        let s = (instr & (1 << 20)) != 0;
        let rn = ((instr >> 16) & 0x0F) as usize;
        let rd = ((instr >> 12) & 0x0F) as usize;

        let mut pc_extra = 8u32;
        let (op2, shift_carry) = if imm {
            let imm8 = instr & 0xFF;
            let rot = ((instr >> 8) & 0x0F) * 2;
            if rot == 0 {
                (imm8, (self.cpsr & FLAG_C) != 0)
            } else {
                let v = imm8.rotate_right(rot);
                (v, (v >> 31) != 0)
            }
        } else {
            let rm = (instr & 0x0F) as usize;
            let shift_type = (instr >> 5) & 0x03;
            let reg_shift = (instr & (1 << 4)) != 0;
            if reg_shift {
                pc_extra = 12;
                let rs = ((instr >> 8) & 0x0F) as usize;
                let rm_val = if rm == 15 { pc.wrapping_add(12) } else { self.r[rm] };
                let rs_val = self.r[rs] & 0xFF;
                self.shift_reg(rm_val, shift_type, rs_val)
            } else {
                let amt = (instr >> 7) & 0x1F;
                let rm_val = if rm == 15 { pc.wrapping_add(8) } else { self.r[rm] };
                self.shift_imm(rm_val, shift_type, amt)
            }
        };

        let op1 = if rn == 15 { pc.wrapping_add(pc_extra) } else { self.r[rn] };
        let c_in = if (self.cpsr & FLAG_C) != 0 { 1 } else { 0 };

        let write_rd = !matches!(opcode, 0x8 | 0x9 | 0xA | 0xB);
        let old_cpsr = self.cpsr;

        let result = match opcode {
            0x0 => {
                // AND
                let r = op1 & op2;
                if s && rd != 15 { self.set_nzc(r, shift_carry); }
                r
            }
            0x1 => {
                // EOR
                let r = op1 ^ op2;
                if s && rd != 15 { self.set_nzc(r, shift_carry); }
                r
            }
            0x2 => {
                // SUB
                if s && rd != 15 { self.sub_flags(op1, op2) } else { op1.wrapping_sub(op2) }
            }
            0x3 => {
                // RSB
                if s && rd != 15 { self.sub_flags(op2, op1) } else { op2.wrapping_sub(op1) }
            }
            0x4 => {
                // ADD
                if s && rd != 15 { self.add_flags(op1, op2) } else { op1.wrapping_add(op2) }
            }
            0x5 => {
                // ADC
                if s && rd != 15 {
                    self.adc_flags(op1, op2, c_in)
                } else {
                    op1.wrapping_add(op2).wrapping_add(c_in)
                }
            }
            0x6 => {
                // SBC
                if s && rd != 15 {
                    self.sbc_flags(op1, op2, c_in)
                } else {
                    op1.wrapping_sub(op2).wrapping_sub(1 - c_in)
                }
            }
            0x7 => {
                // RSC
                if s && rd != 15 {
                    self.sbc_flags(op2, op1, c_in)
                } else {
                    op2.wrapping_sub(op1).wrapping_sub(1 - c_in)
                }
            }
            0x8 => {
                // TST
                let r = op1 & op2;
                self.set_nzc(r, shift_carry);
                r
            }
            0x9 => {
                // TEQ
                let r = op1 ^ op2;
                self.set_nzc(r, shift_carry);
                r
            }
            0xA => {
                // CMP
                self.sub_flags(op1, op2)
            }
            0xB => {
                // CMN
                self.add_flags(op1, op2)
            }
            0xC => {
                // ORR
                let r = op1 | op2;
                if s && rd != 15 { self.set_nzc(r, shift_carry); }
                r
            }
            0xD => {
                // MOV
                if s && rd != 15 { self.set_nzc(op2, shift_carry); }
                op2
            }
            0xE => {
                // BIC
                let r = op1 & !op2;
                if s && rd != 15 { self.set_nzc(r, shift_carry); }
                r
            }
            _ => {
                // MVN
                let r = !op2;
                if s && rd != 15 { self.set_nzc(r, shift_carry); }
                r
            }
        };

        if write_rd {
            if rd == 15 {
                if s {
                    let spsr = self.get_spsr();
                    self.set_cpsr(spsr);
                    self.r[15] = if self.is_thumb() { result & !1 } else { result & !3 };
                } else {
                    self.cpsr = old_cpsr;
                    self.r[15] = result & !3;
                }
                return 3;
            } else {
                self.r[rd] = result;
            }
        }
        1
    }

    fn arm_mul(&mut self, instr: u32) -> u32 {
        let acc = (instr & (1 << 21)) != 0;
        let s = (instr & (1 << 20)) != 0;
        let rd = ((instr >> 16) & 0x0F) as usize;
        let rn = ((instr >> 12) & 0x0F) as usize;
        let rs = ((instr >> 8) & 0x0F) as usize;
        let rm = (instr & 0x0F) as usize;

        let mut res = self.r[rm].wrapping_mul(self.r[rs]);
        if acc {
            res = res.wrapping_add(self.r[rn]);
        }
        self.r[rd] = res;
        if s {
            self.set_nz(res);
        }
        2
    }

    fn arm_mull(&mut self, instr: u32) -> u32 {
        let signed = (instr & (1 << 22)) != 0;
        let acc = (instr & (1 << 21)) != 0;
        let s = (instr & (1 << 20)) != 0;
        let rd_hi = ((instr >> 16) & 0x0F) as usize;
        let rd_lo = ((instr >> 12) & 0x0F) as usize;
        let rs = ((instr >> 8) & 0x0F) as usize;
        let rm = (instr & 0x0F) as usize;

        let mut res: u64 = if signed {
            ((self.r[rm] as i32 as i64).wrapping_mul(self.r[rs] as i32 as i64)) as u64
        } else {
            (self.r[rm] as u64).wrapping_mul(self.r[rs] as u64)
        };
        if acc {
            let addend = (self.r[rd_lo] as u64) | ((self.r[rd_hi] as u64) << 32);
            res = res.wrapping_add(addend);
        }
        self.r[rd_lo] = res as u32;
        self.r[rd_hi] = (res >> 32) as u32;
        if s {
            self.cpsr &= !(FLAG_N | FLAG_Z);
            if (res >> 63) != 0 { self.cpsr |= FLAG_N; }
            if res == 0 { self.cpsr |= FLAG_Z; }
        }
        3
    }

    fn arm_swap(&mut self, instr: u32, bus: &mut GbaBus) -> u32 {
        let byte = (instr & (1 << 22)) != 0;
        let rn = ((instr >> 16) & 0x0F) as usize;
        let rd = ((instr >> 12) & 0x0F) as usize;
        let rm = (instr & 0x0F) as usize;
        let addr = self.r[rn];
        if byte {
            let old = bus.read8(addr) as u32;
            bus.write8(addr, self.r[rm] as u8);
            self.r[rd] = old;
        } else {
            let old = self.arm_read_word(bus, addr);
            bus.write32(addr, self.r[rm]);
            self.r[rd] = old;
        }
        4
    }

    fn arm_single_transfer(&mut self, instr: u32, pc: u32, bus: &mut GbaBus) -> u32 {
        let reg_off = (instr & (1 << 25)) != 0;
        let pre = (instr & (1 << 24)) != 0;
        let up = (instr & (1 << 23)) != 0;
        let byte = (instr & (1 << 22)) != 0;
        let wb = (instr & (1 << 21)) != 0;
        let load = (instr & (1 << 20)) != 0;
        let rn = ((instr >> 16) & 0x0F) as usize;
        let rd = ((instr >> 12) & 0x0F) as usize;

        let offset = if reg_off {
            let rm = (instr & 0x0F) as usize;
            let shift_type = (instr >> 5) & 0x03;
            let amt = (instr >> 7) & 0x1F;
            self.shift_imm(self.r[rm], shift_type, amt).0
        } else {
            instr & 0x0FFF
        };

        let base = if rn == 15 { pc.wrapping_add(8) } else { self.r[rn] };
        let addr_after = if up { base.wrapping_add(offset) } else { base.wrapping_sub(offset) };
        let addr = if pre { addr_after } else { base };

        if load {
            let val = if byte {
                bus.read8(addr) as u32
            } else {
                self.arm_read_word(bus, addr)
            };
            if (!pre || wb) && rn != rd {
                self.r[rn] = addr_after;
            }
            if rd == 15 {
                self.r[15] = val & !3;
                return 5;
            } else {
                self.r[rd] = val;
            }
            3
        } else {
            let val = if rd == 15 { pc.wrapping_add(12) } else { self.r[rd] };
            if byte {
                bus.write8(addr, val as u8);
            } else {
                bus.write32(addr, val);
            }
            if !pre || wb {
                self.r[rn] = addr_after;
            }
            2
        }
    }

    fn arm_halfword_transfer(&mut self, instr: u32, pc: u32, bus: &mut GbaBus) -> u32 {
        let pre = (instr & (1 << 24)) != 0;
        let up = (instr & (1 << 23)) != 0;
        let imm = (instr & (1 << 22)) != 0;
        let wb = (instr & (1 << 21)) != 0;
        let load = (instr & (1 << 20)) != 0;
        let rn = ((instr >> 16) & 0x0F) as usize;
        let rd = ((instr >> 12) & 0x0F) as usize;
        let sh = (instr >> 5) & 0x03;

        let offset = if imm {
            ((instr >> 4) & 0xF0) | (instr & 0x0F)
        } else {
            let rm = (instr & 0x0F) as usize;
            self.r[rm]
        };

        let base = if rn == 15 { pc.wrapping_add(8) } else { self.r[rn] };
        let addr_after = if up { base.wrapping_add(offset) } else { base.wrapping_sub(offset) };
        let addr = if pre { addr_after } else { base };

        if load {
            let val = match sh {
                1 => self.arm_read_half(bus, addr),
                2 => bus.read8(addr) as i8 as i32 as u32,
                3 => self.arm_read_shalf(bus, addr),
                _ => 0,
            };
            if (!pre || wb) && rn != rd {
                self.r[rn] = addr_after;
            }
            if rd == 15 {
                self.r[15] = val & !3;
                return 5;
            } else {
                self.r[rd] = val;
            }
            3
        } else {
            let val = if rd == 15 { pc.wrapping_add(12) } else { self.r[rd] };
            bus.write16(addr, val as u16);
            if !pre || wb {
                self.r[rn] = addr_after;
            }
            2
        }
    }

    fn arm_block_transfer(&mut self, instr: u32, pc: u32, bus: &mut GbaBus) -> u32 {
        let pre = (instr & (1 << 24)) != 0;
        let up = (instr & (1 << 23)) != 0;
        let psr_user = (instr & (1 << 22)) != 0;
        let wb = (instr & (1 << 21)) != 0;
        let load = (instr & (1 << 20)) != 0;
        let rn = ((instr >> 16) & 0x0F) as usize;
        let list = instr & 0xFFFF;

        let base = self.r[rn];
        let count = list.count_ones();
        if count == 0 {
            let next_base = if up { base.wrapping_add(0x40) } else { base.wrapping_sub(0x40) };
            let addr = if up { base } else { next_base };
            if load {
                self.r[15] = bus.read32(addr) & !3;
            } else {
                bus.write32(addr, pc.wrapping_add(12));
            }
            if wb {
                self.r[rn] = next_base;
            }
            return 4;
        }

        let bytes = count * 4;
        let mut addr = match (up, pre) {
            (true, false) => base,
            (true, true) => base.wrapping_add(4),
            (false, false) => base.wrapping_sub(bytes).wrapping_add(4),
            (false, true) => base.wrapping_sub(bytes),
        };
        let final_base = if up { base.wrapping_add(bytes) } else { base.wrapping_sub(bytes) };

        let load_pc = load && (list & (1 << 15)) != 0;
        let swap_user = psr_user && !load_pc;
        let saved_mode = self.mode();
        if swap_user {
            self.switch_mode(MODE_USR);
        }

        if load {
            if wb && ((list & (1 << rn)) == 0) {
                self.r[rn] = final_base;
            }
            for reg in 0..16usize {
                if (list & (1 << reg)) != 0 {
                    let v = bus.read32(addr);
                    addr = addr.wrapping_add(4);
                    if reg == 15 {
                        if psr_user {
                            let spsr = self.get_spsr();
                            self.set_cpsr(spsr);
                            self.r[15] = if self.is_thumb() { v & !1 } else { v & !3 };
                        } else {
                            self.r[15] = v & !3;
                        }
                    } else {
                        self.r[reg] = v;
                    }
                }
            }
        } else {
            let mut first = true;
            for reg in 0..16usize {
                if (list & (1 << reg)) != 0 {
                    let v = if reg == 15 {
                        pc.wrapping_add(12)
                    } else if reg == rn && wb && !first {
                        final_base
                    } else {
                        self.r[reg]
                    };
                    bus.write32(addr, v);
                    addr = addr.wrapping_add(4);
                    first = false;
                }
            }
            if wb {
                self.r[rn] = final_base;
            }
        }

        if swap_user {
            self.switch_mode(saved_mode);
        }
        (count + 2).min(16)
    }

    // ==================== Thumb (16-bit) ====================

    fn exec_thumb(&mut self, instr: u16, pc: u32, bus: &mut GbaBus) -> u32 {
        let top = instr >> 13;
        match top {
            0b000 => {
                if (instr & 0xF800) == 0x1800 {
                    // Format 2: Add / Subtract
                    let is_imm = (instr & (1 << 10)) != 0;
                    let is_sub = (instr & (1 << 9)) != 0;
                    let rn_imm = ((instr >> 6) & 0x07) as u32;
                    let rs = ((instr >> 3) & 0x07) as usize;
                    let rd = (instr & 0x07) as usize;
                    let op2 = if is_imm { rn_imm } else { self.r[rn_imm as usize] };
                    let a = self.r[rs];
                    self.r[rd] = if is_sub {
                        self.sub_flags(a, op2)
                    } else {
                        self.add_flags(a, op2)
                    };
                    1
                } else {
                    // Format 1: Move shifted register
                    let op = ((instr >> 11) & 0x03) as u32;
                    let offset = ((instr >> 6) & 0x1F) as u32;
                    let rs = ((instr >> 3) & 0x07) as usize;
                    let rd = (instr & 0x07) as usize;
                    let (res, carry) = self.shift_imm(self.r[rs], op, offset);
                    self.r[rd] = res;
                    self.set_nzc(res, carry);
                    1
                }
            }
            0b001 => {
                // Format 3: Move/Compare/Add/Subtract immediate
                let op = (instr >> 11) & 0x03;
                let rd = ((instr >> 8) & 0x07) as usize;
                let imm = (instr & 0xFF) as u32;
                match op {
                    0 => {
                        self.r[rd] = imm;
                        self.set_nz(imm);
                    }
                    1 => {
                        let a = self.r[rd];
                        self.sub_flags(a, imm);
                    }
                    2 => {
                        let a = self.r[rd];
                        self.r[rd] = self.add_flags(a, imm);
                    }
                    _ => {
                        let a = self.r[rd];
                        self.r[rd] = self.sub_flags(a, imm);
                    }
                }
                1
            }
            0b010 => {
                if (instr & 0xFC00) == 0x4000 {
                    // Format 4: ALU operations
                    self.thumb_alu(instr)
                } else if (instr & 0xFC00) == 0x4400 {
                    // Format 5: Hi register operations / BX
                    self.thumb_hi_reg(instr, pc)
                } else if (instr & 0xF800) == 0x4800 {
                    // Format 6: PC-relative load
                    let rd = ((instr >> 8) & 0x07) as usize;
                    let imm = ((instr & 0xFF) as u32) << 2;
                    let addr = (pc.wrapping_add(4) & !3).wrapping_add(imm);
                    self.r[rd] = bus.read32(addr);
                    3
                } else {
                    // Format 7 & 8: Load/Store with register offset
                    let ro = ((instr >> 6) & 0x07) as usize;
                    let rb = ((instr >> 3) & 0x07) as usize;
                    let rd = (instr & 0x07) as usize;
                    let addr = self.r[rb].wrapping_add(self.r[ro]);
                    if (instr & (1 << 9)) == 0 {
                        // Format 7
                        let byte = (instr & (1 << 10)) != 0;
                        let load = (instr & (1 << 11)) != 0;
                        if load {
                            self.r[rd] = if byte {
                                bus.read8(addr) as u32
                            } else {
                                self.arm_read_word(bus, addr)
                            };
                            3
                        } else {
                            if byte {
                                bus.write8(addr, self.r[rd] as u8);
                            } else {
                                bus.write32(addr, self.r[rd]);
                            }
                            2
                        }
                    } else {
                        // Format 8: Sign-extended byte / halfword
                        let h = (instr & (1 << 11)) != 0;
                        let s = (instr & (1 << 10)) != 0;
                        match (s, h) {
                            (false, false) => { bus.write16(addr, self.r[rd] as u16); 2 }
                            (false, true) => { self.r[rd] = self.arm_read_half(bus, addr); 3 }
                            (true, false) => { self.r[rd] = bus.read8(addr) as i8 as i32 as u32; 3 }
                            (true, true) => { self.r[rd] = self.arm_read_shalf(bus, addr); 3 }
                        }
                    }
                }
            }
            0b011 => {
                // Format 9: Load/store with immediate offset
                let byte = (instr & (1 << 12)) != 0;
                let load = (instr & (1 << 11)) != 0;
                let imm = ((instr >> 6) & 0x1F) as u32;
                let rb = ((instr >> 3) & 0x07) as usize;
                let rd = (instr & 0x07) as usize;
                let addr = self.r[rb].wrapping_add(if byte { imm } else { imm << 2 });
                if load {
                    self.r[rd] = if byte {
                        bus.read8(addr) as u32
                    } else {
                        self.arm_read_word(bus, addr)
                    };
                    3
                } else {
                    if byte {
                        bus.write8(addr, self.r[rd] as u8);
                    } else {
                        bus.write32(addr, self.r[rd]);
                    }
                    2
                }
            }
            0b100 => {
                if (instr & 0xF000) == 0x8000 {
                    // Format 10: Load/store halfword
                    let load = (instr & (1 << 11)) != 0;
                    let imm = (((instr >> 6) & 0x1F) as u32) << 1;
                    let rb = ((instr >> 3) & 0x07) as usize;
                    let rd = (instr & 0x07) as usize;
                    let addr = self.r[rb].wrapping_add(imm);
                    if load {
                        self.r[rd] = self.arm_read_half(bus, addr);
                        3
                    } else {
                        bus.write16(addr, self.r[rd] as u16);
                        2
                    }
                } else {
                    // Format 11: SP-relative load/store
                    let load = (instr & (1 << 11)) != 0;
                    let rd = ((instr >> 8) & 0x07) as usize;
                    let imm = ((instr & 0xFF) as u32) << 2;
                    let addr = self.r[13].wrapping_add(imm);
                    if load {
                        self.r[rd] = self.arm_read_word(bus, addr);
                        3
                    } else {
                        bus.write32(addr, self.r[rd]);
                        2
                    }
                }
            }
            0b101 => {
                if (instr & 0xF000) == 0xA000 {
                    // Format 12: Load address (ADD Rd, PC/SP, #imm)
                    let use_sp = (instr & (1 << 11)) != 0;
                    let rd = ((instr >> 8) & 0x07) as usize;
                    let imm = ((instr & 0xFF) as u32) << 2;
                    let base = if use_sp { self.r[13] } else { pc.wrapping_add(4) & !2 };
                    self.r[rd] = base.wrapping_add(imm);
                    1
                } else if (instr & 0xFF00) == 0xB000 {
                    // Format 13: Add offset to SP
                    let sub = (instr & (1 << 7)) != 0;
                    let imm = ((instr & 0x7F) as u32) << 2;
                    self.r[13] = if sub {
                        self.r[13].wrapping_sub(imm)
                    } else {
                        self.r[13].wrapping_add(imm)
                    };
                    1
                } else {
                    // Format 14: Push / Pop registers
                    let pop = (instr & (1 << 11)) != 0;
                    let pc_lr = (instr & (1 << 8)) != 0;
                    let list = (instr & 0xFF) as u32;
                    let count = list.count_ones() + if pc_lr { 1 } else { 0 };
                    if pop {
                        let mut addr = self.r[13];
                        for reg in 0..8usize {
                            if (list & (1 << reg)) != 0 {
                                self.r[reg] = bus.read32(addr);
                                addr = addr.wrapping_add(4);
                            }
                        }
                        if pc_lr {
                            self.r[15] = bus.read32(addr) & !1;
                            addr = addr.wrapping_add(4);
                        }
                        self.r[13] = addr;
                    } else {
                        let mut addr = self.r[13].wrapping_sub(count * 4);
                        self.r[13] = addr;
                        for reg in 0..8usize {
                            if (list & (1 << reg)) != 0 {
                                bus.write32(addr, self.r[reg]);
                                addr = addr.wrapping_add(4);
                            }
                        }
                        if pc_lr {
                            bus.write32(addr, self.r[14]);
                        }
                    }
                    count + 2
                }
            }
            0b110 => {
                if (instr & 0xF000) == 0xC000 {
                    // Format 15: Multiple load/store (LDMIA/STMIA)
                    let load = (instr & (1 << 11)) != 0;
                    let rb = ((instr >> 8) & 0x07) as usize;
                    let list = (instr & 0xFF) as u32;
                    let mut addr = self.r[rb];
                    let count = list.count_ones();
                    if count == 0 {
                        if load {
                            self.r[15] = bus.read32(addr) & !1;
                        } else {
                            bus.write32(addr, pc.wrapping_add(6));
                        }
                        self.r[rb] = addr.wrapping_add(0x40);
                        return 4;
                    }
                    if load {
                        for reg in 0..8usize {
                            if (list & (1 << reg)) != 0 {
                                self.r[reg] = bus.read32(addr);
                                addr = addr.wrapping_add(4);
                            }
                        }
                        if (list & (1 << rb)) == 0 {
                            self.r[rb] = addr;
                        }
                    } else {
                        for reg in 0..8usize {
                            if (list & (1 << reg)) != 0 {
                                bus.write32(addr, self.r[reg]);
                                addr = addr.wrapping_add(4);
                            }
                        }
                        self.r[rb] = addr;
                    }
                    count + 2
                } else if (instr & 0xFF00) == 0xDF00 {
                    // Format 17: SWI
                    self.trigger_exception(MODE_SVC, 0x0000_0008, pc.wrapping_add(2));
                    bus.pc_in_bios = true;
                    3
                } else {
                    // Format 16: Conditional branch
                    let cond = ((instr >> 8) & 0x0F) as u32;
                    if self.check_cond(cond) {
                        let off = ((instr & 0xFF) as i8 as i32) << 1;
                        self.r[15] = pc.wrapping_add(4).wrapping_add(off as u32);
                        3
                    } else {
                        1
                    }
                }
            }
            _ => {
                if (instr & 0xF800) == 0xE000 {
                    // Format 18: Unconditional branch
                    let mut off = (instr & 0x07FF) as i32;
                    off = (off << 21) >> 20;
                    self.r[15] = pc.wrapping_add(4).wrapping_add(off as u32);
                    3
                } else {
                    // Format 19: Long branch with link (BL)
                    let h = (instr & (1 << 11)) != 0;
                    let imm = (instr & 0x07FF) as u32;
                    if !h {
                        let off = ((imm << 21) as i32) >> 9;
                        self.r[14] = pc.wrapping_add(4).wrapping_add(off as u32);
                        1
                    } else {
                        let next_instr = pc.wrapping_add(2) | 1;
                        self.r[15] = self.r[14].wrapping_add(imm << 1) & !1;
                        self.r[14] = next_instr;
                        3
                    }
                }
            }
        }
    }

    fn thumb_alu(&mut self, instr: u16) -> u32 {
        let op = (instr >> 6) & 0x0F;
        let rs = ((instr >> 3) & 0x07) as usize;
        let rd = (instr & 0x07) as usize;
        let a = self.r[rd];
        let b = self.r[rs];
        let c_in = if (self.cpsr & FLAG_C) != 0 { 1 } else { 0 };

        match op {
            0x0 => { let r = a & b; self.r[rd] = r; self.set_nz(r); }
            0x1 => { let r = a ^ b; self.r[rd] = r; self.set_nz(r); }
            0x2 => { let (r, c) = self.shift_reg(a, 0, b); self.r[rd] = r; self.set_nzc(r, c); }
            0x3 => { let (r, c) = self.shift_reg(a, 1, b); self.r[rd] = r; self.set_nzc(r, c); }
            0x4 => { let (r, c) = self.shift_reg(a, 2, b); self.r[rd] = r; self.set_nzc(r, c); }
            0x5 => { self.r[rd] = self.adc_flags(a, b, c_in); }
            0x6 => { self.r[rd] = self.sbc_flags(a, b, c_in); }
            0x7 => { let (r, c) = self.shift_reg(a, 3, b); self.r[rd] = r; self.set_nzc(r, c); }
            0x8 => { self.set_nz(a & b); }
            0x9 => { self.r[rd] = self.sub_flags(0, b); }
            0xA => { self.sub_flags(a, b); }
            0xB => { self.add_flags(a, b); }
            0xC => { let r = a | b; self.r[rd] = r; self.set_nz(r); }
            0xD => { let r = a.wrapping_mul(b); self.r[rd] = r; self.set_nz(r); }
            0xE => { let r = a & !b; self.r[rd] = r; self.set_nz(r); }
            _ => { let r = !b; self.r[rd] = r; self.set_nz(r); }
        }
        1
    }

    fn thumb_hi_reg(&mut self, instr: u16, pc: u32) -> u32 {
        let op = (instr >> 8) & 0x03;
        let h1 = ((instr >> 7) & 1) as usize;
        let h2 = ((instr >> 6) & 1) as usize;
        let rs = ((instr >> 3) & 0x07) as usize + h2 * 8;
        let rd = (instr & 0x07) as usize + h1 * 8;
        let b = if rs == 15 { pc.wrapping_add(4) } else { self.r[rs] };

        match op {
            0 => {
                // ADD
                let a = if rd == 15 { pc.wrapping_add(4) } else { self.r[rd] };
                let res = a.wrapping_add(b);
                if rd == 15 { self.r[15] = res & !1; return 3; }
                self.r[rd] = res;
            }
            1 => {
                // CMP
                let a = if rd == 15 { pc.wrapping_add(4) } else { self.r[rd] };
                self.sub_flags(a, b);
            }
            2 => {
                // MOV
                if rd == 15 { self.r[15] = b & !1; return 3; }
                self.r[rd] = b;
            }
            _ => {
                // BX
                if (b & 1) != 0 {
                    self.cpsr |= FLAG_T;
                    self.r[15] = b & !1;
                } else {
                    self.cpsr &= !FLAG_T;
                    self.r[15] = b & !3;
                }
                return 3;
            }
        }
        1
    }
}
