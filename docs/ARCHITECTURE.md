# Architecture

EveryBoy (`com.everyboy.app`) is a multi-console Android emulator combining **pure-Rust emulation cores**, a **C++17 startup intro renderer**, and a **Kotlin + Canvas Android host app**.

## High-Level Flow

```mermaid
flowchart TD
    A["SplashActivity (C++17 libeveryboy_intro.so)"] --> B{"Any core BIOS imported?"}
    B -- No --> C["BiosImportActivity (BIOS & Optional eReader.bin)"]
    B -- Yes --> D["LibraryActivity (3-Box Oak Bookshelf: GB / SNES / GBA)"]
    C <--> D
    D -- "Gear icon" --> S["SettingsActivity (Placeholder)"]
    D -- "Hamburger icon" --> C
    D -- "Hold console" --> E["ConsoleWikiSheet (9 Entries, Wikipedia Specs)"]
    D -- "Tap console" --> F["MainActivity + EveryBoyView (Portrait / Landscape, Slide-Right Exit)"]
    F -- "JNI (EveryBoyNative)" --> G["libeveryboy_android.so (everyboy-android)"]
    G --> H["gbc-core (DMG / MGB / GBL / GBC / SGB / SGB2)"]
    G --> I["gba-core (ARM7TDMI / PPU+MOSAIC / 10-bit APU / Flash128K / GBA Video / RFU / e-Reader)"]
```

## Components

### 1. Android Host (`android/app/src/main/`)
- **`SplashActivity.kt` + `cpp/everyboy_intro.cpp`:** Compiles to `libeveryboy_intro.so` via CMake (`3.22.1`) and NDK (`27.2.12479018`). Renders a `168`-frame (`360×640`) startup intro and synthesizes a `48 kHz` stereo FM chime played via `AudioTrack` (`MODE_STATIC`). Tap anywhere to skip.
- **`LibraryActivity.kt`:** Skeuomorphic oak bookshelf grouping all 9 live handhelds into **3 collector boxes** (`GB`, `SNES`, `GBA`). Tapping a box opens its display shelves (miniature Canvas artwork, BIOS readiness dots, and `NO GB/GBC` pill for Game Boy Micro). Top-right beveled **`⚙`** opens **`SettingsActivity`**, and beveled **`☰`** opens **BIOS Manager** directly.
- **`SettingsActivity.kt`:** Placeholder oak-and-parchment settings screen linked from the bookshelf gear button.
- **`ConsoleWikiSheet.kt`:** Wikipedia-verified editorial modal sheet shown on long-press for all 9 console entries (`DMG`, `MGB`, `GBL`, `GBC`, `SGB`, `SGB2`, `GBA_OG`, `GBA_SP`, `GBA_MICRO`) with model codes, regional release/discontinuation dates, specs, lifetime sales, and source links.
- **`MainActivity.kt` & `EveryBoyView.kt`:** Runs the `59.7275 Hz` emulation loop on a high-priority background thread, dynamically switches orientation (`SENSOR_LANDSCAPE` for **Original GBA** & **Game Boy Micro**, `PORTRAIT` for all other consoles) with display cutout insets, caches shell gradients and `Path` geometry to avoid per-frame allocations, and renders all 9 shells (`DMG`, `MGB`, metallic-gold `GBL` with mint-emerald EL LCD & `logo_gbl.png`, Atomic Purple `GBC`, Pocketvision TV `SGB`/`SGB2`, Indigo landscape `AGB-001` with `logo_gba.png`, brushed-silver landscape `OXY-001`, and Unhinged blue `GBA SP` with `logo_gba_sp.png`). Exiting back to the bookshelf plays a slide-right transition (`slide_in_left` / `slide_out_right`). The GBA SP secondary edge slit LED lights amber (`#F5A623`) for **GBA Video** and teal (`#38D9B8`) for **Card e-Reader**.
- **`AudioPlayer.kt`:** `48 kHz` stereo 16-bit `AudioTrack` stream (`minBuf * 4`) with partial-write retry logic to prevent dropped audio frames.
- **`ModernMenuSheet.kt`:** Dark-glass bottom sheet for cartridge loading, save import, SGB palettes/border toggle, **GBA-only Card e-Reader** launch & `.raw`/`.bin` e-Card staging, Pokémon wireless link, reset/eject, audio mute, fast forward (2×), LCD color correction, pixel grid, and BIOS Manager.
- **`BiosManager.kt` & `BiosImportActivity.kt`:** Manages app-private BIOS storage (`context.filesDir`), optional GBA-only `eReader.bin` (excluded from the core BIOS launch gate), validation, SHA-256 fingerprints, and native syncing.

### 2. Rust Workspace (`crates/`)
- **`crates/gbc-core`:**
  - Implements **DMG**, **MGB (Pocket)**, **GBL (Light, `LIGHT_EL` mint-emerald palette)**, **GBC**, **SGB**, and **SGB2**.
  - `sgb.rs` decodes ICD2 `JOYP` serial packets (`PAL01/23/03/12`, `ATTR_*`, `PAL_SET/TRN`, `ATTR_SET/TRN`, `CHR_TRN`, `PCT_TRN`, `MLT_REQ`, `MASK_EN`, `PAL_PRI`), handles 8 built-in BGR555 palettes, leaves `ci == 0` border pixels transparent so `composite_gb_frame()` resolves them dynamically from the shared SNES `CGRAM[0]` backdrop (`palettes[0][0]`), clears stale default border tiles on the first custom `CHR_TRN`/`PCT_TRN`, and holds the 2-stage border transition until the SameBoy intro completes.
  - `sgb_logo.rs` & `sgb_border.rs` port SameBoy's Expat/MIT-licensed SGB intro animation logo (`160×56`) and default `Super SAMEBOY` / `Super SAMEBOY 2` border (`256×224` SNES 4bpp).
- **`crates/gba-core`:**
  - `arm7.rs`: ARM7TDMI core (ARM + Thumb) with `WAITCNT`-aware ROM fetch waitstates and prefetch handling.
  - `ppu.rs`: 240×160 renderer with `write_io_byte` (preserving untouched halves of write-only regs), `MOSAIC` (`0x04C`), `allow_fx`-gated semi-transparent OBJs, Mode 3 fast path, hoisted regular-BG scanline math, and division-free LCD color correction.
  - `apu.rs`: Hardware-accurate 10-bit AGB-001 mixer (`GBATEK` / `mGBA` scaling): Direct Sound FIFO A/B (`<< 1` / `<< 2`), PSG channels 1–4 (incl. 64-step Channel 3 wave mode, `4×` anti-aliased square waves, boxcar-averaged noise LFSR), `SOUNDBIAS` clamping (`0..=1023`), DC blocker, and `~14.5 kHz` RC low-pass filter.
  - `bios.rs`: Retail `gba_bios.bin` validation plus optional `eReader.bin` validation (`validate_ereader_rom`, `PSAE`/`PEAJ`/`PSAJ`/`PEAP`/`PSAP`).
  - `matrix.rs`: Experimental 64 MiB Matrix Memory mapper for large GBA Video movie cartridges.
  - `rfu.rs`: Nintendo AGB-015 Wireless Adapter state machine over LAN UDP (`55110`).
  - `save.rs`: SRAM, Flash (64K / 128K `FLASH1M_V` with full 6-cycle `EraseCmd0 → EraseCmd1 → EraseCmd2` sector/chip erase state machine and `0xF0` reset), and EEPROM detection and persistence (disabled automatically for GBA Video paks).
  - `bus.rs`: Memory bus hosting ROM, WRAM/IRAM, I/O, Matrix mapper, RFU adapter, and staged optional e-Reader card buffer (`ereader_card`).
- **`crates/gbc-android` (`everyboy-android`):** JNI bridge exporting `libeveryboy_android.so` (`arm64-v8a` & `armeabi-v7a`). Maps console IDs `0` (`DMG`), `1` (`GBC`), `2` (`GBA SP`), `3` (`MGB`), `4` (`SGB`), `5` (`SGB2`), `6` (`GBA_OG`), `7` (`GBA_MICRO`), and `8` (`GBL`); enables automatic GB/GBC compatibility mode on `GBA SP` and `GBA_OG`; rejects `.gb`/`.gbc` cartridges on `GBA_MICRO`; and exports Card e-Reader JNI entry points (`validateEReader`, `isEReaderActive`, `loadEReaderCard`, `clearEReaderCard`, `hasEReaderCard`).

## Large ROM Streaming
To avoid JVM heap spikes on 32–64 MiB GBA Video or e-Reader cartridges, `MainActivity` streams picked ROM URIs directly to a temporary private file and calls `EveryBoyNative.loadRomFromPath()`, reading the ROM directly inside Rust.
