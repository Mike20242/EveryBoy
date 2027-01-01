# Architecture

EveryBoy (`com.everyboy.app`) is a multi-console Android emulator combining **pure-Rust emulation cores**, a **C++17 startup intro renderer**, and a **Kotlin + Canvas Android host app**.

## High-Level Flow

```mermaid
flowchart TD
    A["SplashActivity (C++17 libeveryboy_intro.so)"] --> B{"Any BIOS imported?"}
    B -- No --> C["BiosImportActivity"]
    C --> D["LibraryActivity (Newsstand Bookshelf)"]
    B -- Yes --> D
    D -- "Hold console" --> E["ConsoleWikiSheet (Wikipedia Specs & History)"]
    D -- "Tap console" --> F["MainActivity + EveryBoyView"]
    F -- "JNI (EveryBoyNative)" --> G["libeveryboy_android.so (everyboy-android)"]
    G --> H["gbc-core (DMG / MGB / GBC / SGB / SGB2)"]
    G --> I["gba-core (ARM7TDMI / GBA / GBA Video / RFU)"]
```

## Components

### 1. Android Host (`android/app/src/main/`)
- **`SplashActivity.kt` + `cpp/everyboy_intro.cpp`:** Compiles to `libeveryboy_intro.so` via CMake (`3.22.1`) and NDK (`27.2.12479018`). Renders a `168`-frame (`360×640`) startup intro and synthesizes a `48 kHz` stereo FM chime played via `AudioTrack` (`MODE_STATIC`). Tap anywhere to skip.
- **`LibraryActivity.kt`:** Skeuomorphic oak bookshelf grouping all handhelds into **3 collector boxes** (`GB`, `SNES`, `GBA`). Tapping a box opens its display shelves (with miniature Canvas artwork, BIOS status dots, and `NO GB/GBC` / `JP • SOON` pills). The top-right beveled **`☰`** button opens **BIOS Manager** directly.
- **`ConsoleWikiSheet.kt`:** Wikipedia-verified editorial modal sheet shown on long-press for all 9 console entries (`DMG`, `MGB`, `GBL`, `GBC`, `SGB`, `SGB2`, `GBA_OG`, `GBA_SP`, `GBA_MICRO`) with model codes, regional release/discontinuation dates, specs, lifetime sales, and source links.
- **`MainActivity.kt` & `EveryBoyView.kt`:** Runs the `59.7275 Hz` emulation loop on a high-priority background thread, dynamically switches orientation (`SENSOR_LANDSCAPE` for **Original GBA** & **Game Boy Micro**, `PORTRAIT` for all other consoles) with display cutout insets, renders all handheld shells (`DMG`, `MGB`, Atomic Purple `GBC`, Pocketvision TV `SGB`/`SGB2`, Indigo landscape `AGB-001` with `logo_gba.png`, brushed-silver landscape `OXY-001`, and Unhinged blue `GBA SP` with `logo_gba_sp.png`), and routes navigation to the floating top bar (`‹` Library, console badge, `☰` Menu).
- **`AudioPlayer.kt`:** `48 kHz` stereo 16-bit `AudioTrack` stream (`minBuf * 4`) with partial-write retry logic to prevent dropped audio frames.
- **`ModernMenuSheet.kt`:** Dark-glass bottom sheet for cartridge loading, save import, SGB palettes/border toggle, GBA prototype BIOS selection, Pokémon wireless link, reset/eject, audio mute, fast forward (2×), LCD color correction, pixel grid, and BIOS Manager.
- **`BiosManager.kt` & `BiosImportActivity.kt`:** Manages app-private BIOS storage (`context.filesDir`), validation, SHA-256 fingerprints, and native syncing.

### 2. Rust Workspace (`crates/`)
- **`crates/gbc-core`:**
  - Implements **DMG**, **MGB (Pocket)**, **GBC**, **SGB**, and **SGB2**.
  - `sgb.rs` decodes ICD2 `JOYP` serial packets (`PAL01/23/03/12`, `ATTR_*`, `PAL_SET/TRN`, `ATTR_SET/TRN`, `CHR_TRN`, `PCT_TRN`, `MLT_REQ`, `MASK_EN`, `PAL_PRI`), handles 8 built-in BGR555 palettes, leaves `ci == 0` border pixels transparent so `composite_gb_frame()` resolves them dynamically from the shared SNES `CGRAM[0]` backdrop (`palettes[0][0]`), clears stale default border tiles on the first custom `CHR_TRN`/`PCT_TRN`, and holds the 2-stage border transition until the SameBoy intro completes.
  - `sgb_logo.rs` & `sgb_border.rs` port SameBoy's Expat/MIT-licensed SGB intro animation logo (`160×56`) and default `Super SAMEBOY` / `Super SAMEBOY 2` border (`256×224` SNES 4bpp).
- **`crates/gba-core`:**
  - `arm7.rs`: ARM7TDMI core (ARM + Thumb) with `WAITCNT`-aware ROM fetch waitstates.
  - `ppu.rs`: 240×160 renderer with Mode 3 fast path and division-free LCD color correction.
  - `apu.rs`: Hardware-accurate 10-bit AGB-001 mixer (`GBATEK` / `mGBA` scaling): Direct Sound FIFO A/B (`<< 1` / `<< 2`), PSG channels 1–4 (incl. 64-step Channel 3 wave mode, `4×` anti-aliased square waves, boxcar-averaged noise LFSR), `SOUNDBIAS` clamping (`0..=1023`), DC blocker, and `~14.5 kHz` RC low-pass filter.
  - `matrix.rs`: Experimental 64 MiB Matrix Memory mapper for large GBA Video movie cartridges.
  - `rfu.rs`: Nintendo AGB-015 Wireless Adapter state machine over LAN UDP (`55110`).
  - `save.rs`: SRAM, Flash, and EEPROM detection and persistence (disabled automatically for GBA Video paks).
- **`crates/gbc-android` (`everyboy-android`):** JNI bridge exporting `libeveryboy_android.so` (`arm64-v8a` & `armeabi-v7a`). Maps console IDs `2` (`GBA SP`), `6` (`GBA_OG`), and `7` (`GBA_MICRO`) to the shared GBA core, enables automatic GB/GBC compatibility mode on `GBA SP` and `GBA_OG`, and rejects `.gb`/`.gbc` cartridges on `GBA_MICRO`.

## Large ROM Streaming
To avoid JVM heap spikes on 32–64 MiB GBA Video cartridges, `MainActivity` streams picked ROM URIs directly to a temporary private file and calls `EveryBoyNative.loadRomFromPath()`, reading the ROM directly inside Rust.
