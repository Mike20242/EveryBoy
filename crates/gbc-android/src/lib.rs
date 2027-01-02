use std::sync::Mutex;

use gba_core::{
    validate_ereader_rom, validate_gba_bios, GbaEmulator,
    FRAMEBUFFER_BYTES as GBA_FB_BYTES, SCREEN_HEIGHT as GBA_H, SCREEN_WIDTH as GBA_W,
};
use gbc_core::{
    CGB_BOOT_ROM_SIZE, DMG_BOOT_ROM_SIZE, Emulator as GbEmulator,
    FRAMEBUFFER_BYTES as GB_FB_BYTES, SCREEN_HEIGHT as GB_H, SCREEN_WIDTH as GB_W,
    SGB_FRAMEBUFFER_BYTES as SGB_FB_BYTES, SGB_SCREEN_HEIGHT as SGB_H, SGB_SCREEN_WIDTH as SGB_W,
};
use jni::objects::{JByteArray, JClass, JIntArray, JShortArray, JString};
use jni::sys::{jboolean, jint, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

/// Active console identifiers shared with Kotlin `ConsoleType`.
/// 0 = GB (DMG), 1 = GBC, 2 = GBA SP, 3 = GBP (MGB), 4 = SGB, 5 = SGB2,
/// 6 = Original GBA (AGB-001), 7 = Game Boy Micro (OXY-001, no GB/GBC compat),
/// 8 = Game Boy Light (MGL-001)
const CONSOLE_DMG: jint = 0;
const CONSOLE_GBC: jint = 1;
const CONSOLE_GBA: jint = 2;
const CONSOLE_MGB: jint = 3;
const CONSOLE_SGB: jint = 4;
const CONSOLE_SGB2: jint = 5;
const CONSOLE_GBA_OG: jint = 6;
const CONSOLE_GBA_MICRO: jint = 7;
const CONSOLE_GBL: jint = 8;

#[inline]
fn is_gba_console(id: jint) -> bool {
    matches!(id, CONSOLE_GBA | CONSOLE_GBA_OG | CONSOLE_GBA_MICRO)
}

/// First 16 bytes of the official Nintendo logo in GB/GBC cartridge headers (`0x0104..0x0114`).
const GB_LOGO_PREFIX: [u8; 16] = [
    0xCE, 0xED, 0x66, 0x66, 0xCC, 0x0D, 0x00, 0x0B,
    0x03, 0x73, 0x00, 0x83, 0x00, 0x0C, 0x00, 0x0D,
];

struct EveryBoyState {
    active_console: jint,
    /// Automatically engaged when a GB or GBC cartridge is inserted into GBA SP hardware.
    gba_compat_mode: bool,
    gb: Option<GbEmulator>,
    gba: Option<GbaEmulator>,
    dmg_bios: Option<Vec<u8>>,
    mgb_bios: Option<Vec<u8>>,
    sgb_bios: Option<Vec<u8>>,
    sgb2_bios: Option<Vec<u8>>,
    cgb_bios: Option<Vec<u8>>,
    gba_bios: Option<Vec<u8>>,
    muted: bool,
    color_correction: bool,
}

impl EveryBoyState {
    const fn new() -> Self {
        Self {
            active_console: CONSOLE_GBC,
            gba_compat_mode: false,
            gb: None,
            gba: None,
            dmg_bios: None,
            mgb_bios: None,
            sgb_bios: None,
            sgb2_bios: None,
            cgb_bios: None,
            gba_bios: None,
            muted: false,
            color_correction: true,
        }
    }

    fn active_gba_bios(&self) -> Option<Vec<u8>> {
        self.gba_bios.clone()
    }

    #[inline]
    fn using_gb_core(&self) -> bool {
        matches!(
            self.active_console,
            CONSOLE_DMG | CONSOLE_MGB | CONSOLE_GBL | CONSOLE_GBC | CONSOLE_SGB | CONSOLE_SGB2
        ) || (is_gba_console(self.active_console) && self.gba_compat_mode)
    }

    #[inline]
    fn using_sgb_frame(&self) -> bool {
        matches!(self.active_console, CONSOLE_SGB | CONSOLE_SGB2)
    }

    fn build_gb_for_console(&self, console_id: jint) -> Result<GbEmulator, String> {
        let mut emu = match console_id {
            CONSOLE_DMG => {
                let Some(bios) = self.dmg_bios.clone() else {
                    return Err("Missing dmg_rom.bin — import it in BIOS Manager first.".to_string());
                };
                GbEmulator::with_dmg_bios(bios)?
            }
            CONSOLE_MGB => {
                let Some(bios) = self.mgb_bios.clone() else {
                    return Err("Missing mgb_boot.bin — import it in BIOS Manager first.".to_string());
                };
                GbEmulator::with_mgb_bios(bios)?
            }
            CONSOLE_GBL => {
                let Some(bios) = self.mgb_bios.clone().or_else(|| self.dmg_bios.clone()) else {
                    return Err("Missing mgb_boot.bin or dmg_rom.bin — import it in BIOS Manager first.".to_string());
                };
                GbEmulator::with_gbl_bios(bios)?
            }
            CONSOLE_SGB => {
                let Some(bios) = self.sgb_bios.clone() else {
                    return Err("Missing sgb_boot.bin — import it in BIOS Manager first.".to_string());
                };
                GbEmulator::with_sgb_bios(bios)?
            }
            CONSOLE_SGB2 => {
                let Some(bios) = self.sgb2_bios.clone() else {
                    return Err("Missing sgb2_boot.bin — import it in BIOS Manager first.".to_string());
                };
                GbEmulator::with_sgb2_bios(bios)?
            }
            CONSOLE_GBC => {
                let Some(bios) = self.cgb_bios.clone() else {
                    return Err("Missing gbc_bios.bin — import it in BIOS Manager first.".to_string());
                };
                GbEmulator::with_bios(bios)?
            }
            _ => return Err("Unknown Game Boy console type".to_string()),
        };
        emu.set_muted(self.muted);
        emu.set_color_correction(self.color_correction);
        Ok(emu)
    }
}

static STATE: Mutex<EveryBoyState> = Mutex::new(EveryBoyState::new());
static AUDIO_SCRATCH: Mutex<Vec<i16>> = Mutex::new(Vec::new());

fn with_state<R, F: FnOnce(&mut EveryBoyState) -> R>(f: F) -> Option<R> {
    let mut guard = STATE.lock().ok()?;
    Some(f(&mut guard))
}

fn validate_non_uniform(bytes: &[u8]) -> bool {
    if bytes.is_empty() {
        return false;
    }
    let first = bytes[0];
    !bytes.iter().all(|&b| b == first)
}

fn validate_256_bios<'local>(env: JNIEnv<'local>, bios_bytes: JByteArray<'local>) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(bios_bytes) else {
        return JNI_FALSE;
    };
    if bytes.len() == DMG_BOOT_ROM_SIZE && validate_non_uniform(&bytes) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

fn init_256_bios<'local>(
    env: JNIEnv<'local>,
    bios_bytes: JByteArray<'local>,
    console_id: jint,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(bios_bytes) else {
        return JNI_FALSE;
    };
    if bytes.len() != DMG_BOOT_ROM_SIZE || !validate_non_uniform(&bytes) {
        return JNI_FALSE;
    }
    with_state(|s| {
        match console_id {
            CONSOLE_DMG => s.dmg_bios = Some(bytes),
            CONSOLE_MGB => s.mgb_bios = Some(bytes),
            CONSOLE_SGB => s.sgb_bios = Some(bytes),
            CONSOLE_SGB2 => s.sgb2_bios = Some(bytes),
            _ => return JNI_FALSE,
        }
        // Never overwrite an already-loaded cartridge (e.g. when Android calls onResume right after OpenDocument!)
        let should_init = s.active_console == console_id
            && !s.gb.as_ref().map(|e| e.rom_loaded).unwrap_or(false);
        if should_init {
            if let Ok(emu) = s.build_gb_for_console(console_id) {
                s.gb = Some(emu);
            }
        }
        JNI_TRUE
    })
    .unwrap_or(JNI_FALSE)
}

/// Hardware cartridge-slot detection: distinguishes GB/GBC cartridges from GBA cartridges.
fn is_gb_or_gbc_cartridge(bytes: &[u8]) -> bool {
    let looks_like_gba = bytes.len() >= 0xC0 && bytes[0xB2] == 0x96;
    let looks_like_gb = bytes.len() >= 0x0150 && bytes[0x0104..0x0114] == GB_LOGO_PREFIX;
    if looks_like_gb && !looks_like_gba {
        return true;
    }
    if !looks_like_gba && bytes.len() >= 0x0150 {
        return true;
    }
    false
}

/// Translates GBA KEYINPUT bits (0:A, 1:B, 2:Sel, 3:Start, 4:R, 5:L, 6:U, 7:D)
/// into GB/GBC joypad bits (0:R, 1:L, 2:U, 3:D, 4:A, 5:B, 6:Sel, 7:Start).
#[inline]
fn gba_mask_to_gb_mask(gba_mask: i32) -> u8 {
    let mut gb = 0u8;
    if (gba_mask & (1 << 4)) != 0 { gb |= 0x01; } // Right
    if (gba_mask & (1 << 5)) != 0 { gb |= 0x02; } // Left
    if (gba_mask & (1 << 6)) != 0 { gb |= 0x04; } // Up
    if (gba_mask & (1 << 7)) != 0 { gb |= 0x08; } // Down
    if (gba_mask & (1 << 0)) != 0 { gb |= 0x10; } // A
    if (gba_mask & (1 << 1)) != 0 { gb |= 0x20; } // B
    if (gba_mask & (1 << 2)) != 0 { gb |= 0x40; } // Select
    if (gba_mask & (1 << 3)) != 0 { gb |= 0x80; } // Start
    gb
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_validateDmgBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    validate_256_bios(env, bios_bytes)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_validateMgbBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    validate_256_bios(env, bios_bytes)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_validateSgbBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    validate_256_bios(env, bios_bytes)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_validateSgb2Bios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    validate_256_bios(env, bios_bytes)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_validateCgbBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(bios_bytes) else {
        return JNI_FALSE;
    };
    if bytes.len() == CGB_BOOT_ROM_SIZE && validate_non_uniform(&bytes) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_validateGbaBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(bios_bytes) else {
        return JNI_FALSE;
    };
    if validate_gba_bios(&bytes).is_ok() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_initDmgBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    init_256_bios(env, bios_bytes, CONSOLE_DMG)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_initMgbBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    init_256_bios(env, bios_bytes, CONSOLE_MGB)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_initSgbBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    init_256_bios(env, bios_bytes, CONSOLE_SGB)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_initSgb2Bios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    init_256_bios(env, bios_bytes, CONSOLE_SGB2)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_initCgbBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(bios_bytes) else {
        return JNI_FALSE;
    };
    if bytes.len() != CGB_BOOT_ROM_SIZE || !validate_non_uniform(&bytes) {
        return JNI_FALSE;
    }
    with_state(|s| {
        s.cgb_bios = Some(bytes);
        let should_init = s.active_console == CONSOLE_GBC
            && !s.gb.as_ref().map(|e| e.rom_loaded).unwrap_or(false);
        if should_init {
            if let Ok(emu) = s.build_gb_for_console(CONSOLE_GBC) {
                s.gb = Some(emu);
            }
        }
        JNI_TRUE
    })
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_initGbaBios<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    bios_bytes: JByteArray<'local>,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(bios_bytes) else {
        return JNI_FALSE;
    };
    if validate_gba_bios(&bytes).is_err() {
        return JNI_FALSE;
    }
    with_state(|s| {
        s.gba_bios = Some(bytes.clone());
        let should_init = !s.gba.as_ref().map(|e| e.rom_loaded).unwrap_or(false)
            && !s.gba_compat_mode;
        if should_init {
            if let Ok(mut emu) = GbaEmulator::with_bios(bytes) {
                emu.set_muted(s.muted);
                emu.set_color_correction(s.color_correction);
                s.gba = Some(emu);
            }
        }
        JNI_TRUE
    })
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_setActiveConsole<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    console_id: jint,
) -> jboolean {
    with_state(|s| {
        s.active_console = console_id;
        s.gba_compat_mode = false;
        match console_id {
            CONSOLE_DMG | CONSOLE_MGB | CONSOLE_GBL | CONSOLE_SGB | CONSOLE_SGB2 | CONSOLE_GBC => {
                if let Ok(emu) = s.build_gb_for_console(console_id) {
                    s.gb = Some(emu);
                    return JNI_TRUE;
                }
                s.gb = None;
                JNI_FALSE
            }
            CONSOLE_GBA | CONSOLE_GBA_OG | CONSOLE_GBA_MICRO => {
                if let Some(bios) = s.active_gba_bios() {
                    if let Ok(mut emu) = GbaEmulator::with_bios(bios) {
                        emu.set_muted(s.muted);
                        emu.set_color_correction(s.color_correction);
                        s.gba = Some(emu);
                        return JNI_TRUE;
                    }
                }
                s.gba = None;
                JNI_FALSE
            }
            _ => JNI_FALSE,
        }
    })
    .unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_loadRomFromPath<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    console_id: jint,
    path_str: JString<'local>,
) -> JString<'local> {
    let Ok(path) = env.get_string(&path_str) else {
        return env.new_string("ERR:Invalid ROM path").unwrap();
    };
    let path_owned: String = path.into();
    let bytes = match std::fs::read(&path_owned) {
        Ok(b) => b,
        Err(err) => return env.new_string(format!("ERR:Could not read ROM file: {err}")).unwrap(),
    };
    load_rom_bytes_internal(&env, console_id, bytes)
}

fn load_rom_bytes_internal<'local>(
    env: &JNIEnv<'local>,
    console_id: jint,
    bytes: Vec<u8>,
) -> JString<'local> {
    let result = with_state(|s| {
        s.active_console = console_id;
        match console_id {
            CONSOLE_DMG | CONSOLE_MGB | CONSOLE_GBL | CONSOLE_SGB | CONSOLE_SGB2 | CONSOLE_GBC => {
                s.gba_compat_mode = false;
                let mut emu = s.build_gb_for_console(console_id)?;
                let title = emu.load_rom(bytes)?;
                s.gb = Some(emu);
                Ok(title)
            }
            CONSOLE_GBA | CONSOLE_GBA_OG | CONSOLE_GBA_MICRO => {
                if is_gb_or_gbc_cartridge(&bytes) {
                    if console_id == CONSOLE_GBA_MICRO {
                        return Err(
                            "Game Boy Micro does not support Game Boy or Game Boy Color cartridges."
                                .to_string(),
                        );
                    }
                    let cgb_flag = bytes.get(0x0143).copied().unwrap_or(0);
                    let is_cgb_only = cgb_flag == 0xC0;

                    let mut emu = if let Some(cgb_bios) = s.cgb_bios.clone() {
                        GbEmulator::with_bios(cgb_bios)?
                    } else if !is_cgb_only {
                        if let Some(dmg_bios) = s.dmg_bios.clone() {
                            GbEmulator::with_dmg_bios(dmg_bios)?
                        } else if let Some(mgb_bios) = s.mgb_bios.clone() {
                            GbEmulator::with_mgb_bios(mgb_bios)?
                        } else {
                            return Err(
                                "Insert GB/GBC BIOS (gbc_bios.bin, dmg_rom.bin, or mgb_boot.bin) in BIOS Manager for GBA SP backward compatibility."
                                    .to_string(),
                            );
                        }
                    } else {
                        return Err(
                            "This GBC-only cartridge requires gbc_bios.bin for GBA SP compatibility mode."
                                .to_string(),
                        );
                    };

                    emu.set_muted(s.muted);
                    emu.set_color_correction(s.color_correction);
                    let title = emu.load_rom(bytes)?;
                    s.gb = Some(emu);
                    s.gba_compat_mode = true;
                    return Ok(title);
                }

                s.gba_compat_mode = false;
                let Some(bios) = s.active_gba_bios() else {
                    return Err("Missing gba_bios.bin — import it in BIOS Manager first.".to_string());
                };
                let mut emu = GbaEmulator::with_bios(bios)?;
                emu.set_muted(s.muted);
                emu.set_color_correction(s.color_correction);
                let title = emu.load_rom(bytes)?;
                s.gba = Some(emu);
                Ok(title)
            }
            _ => Err("Unknown console type".to_string()),
        }
    });

    match result {
        Some(Ok(title)) => env.new_string(title).unwrap(),
        Some(Err(err)) => env.new_string(format!("ERR:{err}")).unwrap(),
        None => env.new_string("ERR:State lock failure").unwrap(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_loadRom<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    console_id: jint,
    rom_bytes: JByteArray<'local>,
) -> JString<'local> {
    let Ok(bytes) = env.convert_byte_array(rom_bytes) else {
        return env.new_string("ERR:Could not read ROM bytes").unwrap();
    };
    load_rom_bytes_internal(&env, console_id, bytes)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_isGbaCompatMode<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    let compat = with_state(|s| is_gba_console(s.active_console) && s.gba_compat_mode)
        .unwrap_or(false);
    if compat { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_isGbaVideoActive<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    let active = with_state(|s| {
        is_gba_console(s.active_console)
            && !s.gba_compat_mode
            && s.gba.as_ref().map(|e| e.is_gba_video_rom()).unwrap_or(false)
    })
    .unwrap_or(false);
    if active { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_isMatrixMapperActive<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    let active = with_state(|s| {
        is_gba_console(s.active_console)
            && !s.gba_compat_mode
            && s.gba.as_ref().map(|e| e.is_matrix_mapper_active()).unwrap_or(false)
    })
    .unwrap_or(false);
    if active { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_validateEReader<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    rom_bytes: JByteArray<'local>,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(rom_bytes) else {
        return JNI_FALSE;
    };
    if validate_ereader_rom(&bytes).is_ok() { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_isEReaderActive<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    let active = with_state(|s| {
        is_gba_console(s.active_console)
            && !s.gba_compat_mode
            && s.gba.as_ref().map(|e| e.is_ereader_rom()).unwrap_or(false)
    })
    .unwrap_or(false);
    if active { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_loadEReaderCard<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    card_bytes: JByteArray<'local>,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(card_bytes) else {
        return JNI_FALSE;
    };
    let ok = with_state(|s| {
        if is_gba_console(s.active_console) && !s.gba_compat_mode {
            if let Some(ref mut gba) = s.gba {
                return gba.load_ereader_card(bytes).is_ok();
            }
        }
        false
    })
    .unwrap_or(false);
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_clearEReaderCard<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    with_state(|s| {
        if let Some(ref mut gba) = s.gba {
            gba.clear_ereader_card();
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_hasEReaderCard<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    let has = with_state(|s| {
        is_gba_console(s.active_console)
            && !s.gba_compat_mode
            && s.gba.as_ref().map(|e| e.has_ereader_card()).unwrap_or(false)
    })
    .unwrap_or(false);
    if has { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_reset<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    with_state(|s| {
        if s.using_gb_core() {
            if let Some(ref mut gb) = s.gb {
                gb.reset();
            }
        } else if let Some(ref mut gba) = s.gba {
            gba.reset();
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_stepFrameAndCopyArgb<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    out_pixels: JIntArray<'local>,
) -> jboolean {
    let ok = with_state(|s| {
        if s.using_sgb_frame() {
            let Some(ref mut gb) = s.gb else {
                return false;
            };
            gb.step_frame();
            let Some(fb) = gb.sgb_framebuffer() else {
                return false;
            };
            if fb.len() != SGB_FB_BYTES {
                return false;
            }
            let mut argb = [0i32; SGB_W * SGB_H];
            for (dst, px) in argb.iter_mut().zip(fb.chunks_exact(4)) {
                *dst = (((px[3] as u32) << 24)
                    | ((px[0] as u32) << 16)
                    | ((px[1] as u32) << 8)
                    | (px[2] as u32)) as i32;
            }
            env.set_int_array_region(&out_pixels, 0, &argb).is_ok()
        } else if s.using_gb_core() {
            let Some(ref mut gb) = s.gb else {
                return false;
            };
            gb.step_frame();
            let fb = gb.framebuffer();
            if fb.len() != GB_FB_BYTES {
                return false;
            }
            let mut argb = [0i32; GB_W * GB_H];
            for (dst, px) in argb.iter_mut().zip(fb.chunks_exact(4)) {
                *dst = (((px[3] as u32) << 24)
                    | ((px[0] as u32) << 16)
                    | ((px[1] as u32) << 8)
                    | (px[2] as u32)) as i32;
            }
            env.set_int_array_region(&out_pixels, 0, &argb).is_ok()
        } else if is_gba_console(s.active_console) {
            let Some(ref mut gba) = s.gba else {
                return false;
            };
            gba.step_frame();
            let fb = gba.framebuffer();
            if fb.len() != GBA_FB_BYTES {
                return false;
            }
            let mut argb = [0i32; GBA_W * GBA_H];
            for (dst, px) in argb.iter_mut().zip(fb.chunks_exact(4)) {
                *dst = (((px[3] as u32) << 24)
                    | ((px[0] as u32) << 16)
                    | ((px[1] as u32) << 8)
                    | (px[2] as u32)) as i32;
            }
            env.set_int_array_region(&out_pixels, 0, &argb).is_ok()
        } else {
            false
        }
    })
    .unwrap_or(false);
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_drainAudio<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    out_samples: JShortArray<'local>,
) -> jint {
    let Ok(max_len) = env.get_array_length(&out_samples) else {
        return 0;
    };
    if max_len <= 0 {
        return 0;
    }
    let Ok(mut scratch) = AUDIO_SCRATCH.lock() else {
        return 0;
    };
    scratch.clear();
    with_state(|s| {
        if s.using_gb_core() {
            if let Some(ref mut gb) = s.gb {
                gb.drain_audio_samples(&mut scratch);
            }
        } else if let Some(ref mut gba) = s.gba {
            gba.drain_audio_samples(&mut scratch);
        }
    });
    let count = scratch.len().min(max_len as usize);
    if count == 0 {
        return 0;
    }
    if env.set_short_array_region(&out_samples, 0, &scratch[..count]).is_ok() {
        count as jint
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_setButtonsMask<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    mask: jint,
) {
    with_state(|s| {
        if is_gba_console(s.active_console) && s.gba_compat_mode {
            if let Some(ref mut gb) = s.gb {
                gb.set_buttons_mask(gba_mask_to_gb_mask(mask));
            }
        } else if s.using_gb_core() {
            if let Some(ref mut gb) = s.gb {
                gb.set_buttons_mask((mask & 0xFF) as u8);
            }
        } else if let Some(ref mut gba) = s.gba {
            gba.set_buttons_mask((mask & 0x03FF) as u16);
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_setMuted<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    muted: jboolean,
) {
    let m = muted != JNI_FALSE;
    with_state(|s| {
        s.muted = m;
        if let Some(ref mut gb) = s.gb {
            gb.set_muted(m);
        }
        if let Some(ref mut gba) = s.gba {
            gba.set_muted(m);
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_setColorCorrection<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    enabled: jboolean,
) {
    let e = enabled != JNI_FALSE;
    with_state(|s| {
        s.color_correction = e;
        if let Some(ref mut gb) = s.gb {
            gb.set_color_correction(e);
        }
        if let Some(ref mut gba) = s.gba {
            gba.set_color_correction(e);
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_hasBattery<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    let has = with_state(|s| {
        if s.using_gb_core() {
            s.gb.as_ref().map(|e| e.has_battery()).unwrap_or(false)
        } else {
            s.gba.as_ref().map(|e| e.has_save()).unwrap_or(false)
        }
    })
    .unwrap_or(false);
    if has { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_isRamDirty<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    let dirty = with_state(|s| {
        if s.using_gb_core() {
            s.gb.as_ref().map(|e| e.is_ram_dirty()).unwrap_or(false)
        } else {
            s.gba.as_ref().map(|e| e.is_save_dirty()).unwrap_or(false)
        }
    })
    .unwrap_or(false);
    if dirty { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_saveRam<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> JByteArray<'local> {
    let data = with_state(|s| {
        if s.using_gb_core() {
            s.gb.as_mut().map(|e| e.save_ram()).unwrap_or_default()
        } else {
            s.gba.as_mut().map(|e| e.save_data()).unwrap_or_default()
        }
    })
    .unwrap_or_default();
    env.byte_array_from_slice(&data).unwrap()
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_sgbBootFrame<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jint {
    with_state(|s| {
        if s.using_sgb_frame() {
            s.gb.as_ref().map(|e| e.sgb_boot_frame() as jint).unwrap_or(0)
        } else {
            0
        }
    })
    .unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_sgbHasCustomBorder<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    let has = with_state(|s| {
        s.using_sgb_frame()
            && s.gb.as_ref().map(|e| e.sgb_has_custom_border()).unwrap_or(false)
    })
    .unwrap_or(false);
    if has { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_setSgbBuiltinPalette<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    palette_idx: jint,
) {
    with_state(|s| {
        if s.using_sgb_frame() {
            if let Some(ref mut gb) = s.gb {
                gb.set_sgb_builtin_palette(palette_idx.max(0) as usize);
            }
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_isPokemonGbaRom<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jboolean {
    let ok = with_state(|s| {
        is_gba_console(s.active_console)
            && !s.gba_compat_mode
            && s.gba.as_ref().map(|e| e.is_pokemon_rom()).unwrap_or(false)
    })
    .unwrap_or(false);
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_wirelessHost<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> JString<'local> {
    let msg = with_state(|s| {
        if let Some(ref mut gba) = s.gba {
            match gba.bus.rfu.start_host() {
                Ok(()) => "OK".to_string(),
                Err(e) => format!("ERR:{e}"),
            }
        } else {
            "ERR:GBA core not active.".to_string()
        }
    })
    .unwrap_or_else(|| "ERR:State lock failure".to_string());
    env.new_string(msg).unwrap()
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_wirelessScan<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> JString<'local> {
    let msg = with_state(|s| {
        if let Some(ref mut gba) = s.gba {
            match gba.bus.rfu.start_scan() {
                Ok(()) => "OK".to_string(),
                Err(e) => format!("ERR:{e}"),
            }
        } else {
            "ERR:GBA core not active.".to_string()
        }
    })
    .unwrap_or_else(|| "ERR:State lock failure".to_string());
    env.new_string(msg).unwrap()
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_wirelessPeersCsv<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> JString<'local> {
    let csv = with_state(|s| {
        s.gba
            .as_ref()
            .map(|e| e.bus.rfu.discovered_peers_csv())
            .unwrap_or_default()
    })
    .unwrap_or_default();
    env.new_string(csv).unwrap()
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_wirelessConnect<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    ip_str: JString<'local>,
) -> JString<'local> {
    let Ok(ip) = env.get_string(&ip_str) else {
        return env.new_string("ERR:Invalid IP").unwrap();
    };
    let ip_owned: String = ip.into();
    let msg = with_state(|s| {
        if let Some(ref mut gba) = s.gba {
            match gba.bus.rfu.connect_to(&ip_owned) {
                Ok(()) => "OK".to_string(),
                Err(e) => format!("ERR:{e}"),
            }
        } else {
            "ERR:GBA core not active.".to_string()
        }
    })
    .unwrap_or_else(|| "ERR:State lock failure".to_string());
    env.new_string(msg).unwrap()
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_wirelessDisconnect<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    with_state(|s| {
        if let Some(ref mut gba) = s.gba {
            gba.bus.rfu.disconnect();
        }
    });
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_wirelessStatus<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> JString<'local> {
    let status = with_state(|s| {
        s.gba
            .as_ref()
            .map(|e| e.bus.rfu.status_summary())
            .unwrap_or_else(|| "OFF".to_string())
    })
    .unwrap_or_else(|| "OFF".to_string());
    env.new_string(status).unwrap()
}

#[no_mangle]
pub extern "system" fn Java_com_everyboy_app_EveryBoyNative_loadRam<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    data: JByteArray<'local>,
) {
    if let Ok(bytes) = env.convert_byte_array(data) {
        with_state(|s| {
            if s.using_gb_core() {
                if let Some(ref mut gb) = s.gb {
                    gb.load_ram(&bytes);
                }
            } else if let Some(ref mut gba) = s.gba {
                gba.load_data(&bytes);
            }
        });
    }
}
