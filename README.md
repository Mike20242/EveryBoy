# EveryBoy

A pure-Rust + C++17, multi-console Android emulator (`com.everyboy.app`) featuring a skeuomorphic Newsstand-style wooden bookshelf library, editorial console wiki, transparent hardware logos, cross-console battery saves, and Pokémon GBA Wireless Link support.

## Supported Consoles

The Newsstand-style wooden bookshelf groups every console into **3 collector boxes** (**GB**, **SNES**, and **GBA**):

### GB Box
- **Game Boy (DMG)** — classic olive-green 4-shade LCD, transparent `Nintendo GAME BOY™` logo, and grayscale rendering
- **Game Boy Pocket (GBP / MGB)** — metallic silver MGB-001 shell, transparent `GAME BOY pocket` logo, and `mgb_boot.bin` olive-silver LCD
- **Game Boy Light (MGL-001)** — Japan-exclusive metallic gold shell with jet-black bezel, left-side `POWER` LED, transparent `GAME BOY LIGHT` logo (`logo_gbl.png`), and glowing mint-emerald EL backlit LCD (shares `mgb_boot.bin` / `dmg_rom.bin`)
- **Game Boy Color (GBC)** — Atomic Purple translucent shell, transparent horizontal `GAME BOY COLOR` logo, and dual-mode `.gb`/`.gbc` support (`gbc_bios.bin`)

### SNES Box
- **Super Game Boy (SGB)** — Pocketvision-style portable TV shell (`POCKETVISION 25`), `JOYP` packet receiver, `4×4` RGB555 palettes, `MASK_EN` freeze buffer, `256×224` custom & SameBoy `Super SAMEBOY` borders (with dynamic `CGRAM[0]` backdrop transparency), and 8 selectable built-in color palettes
- **Super Game Boy 2 (SGB2)** — midnight-slate Pocketvision-style portable TV shell (`POCKETVISION 25S`) with dedicated `sgb2_boot.bin` support and the SameBoy `Super SAMEBOY 2` default border

### GBA Box
All three GBA models share `gba_bios.bin`, ARM7TDMI core, 10-bit AGB-001 audio mixer, **Pokémon Wireless Communication (AGB-015 RFU)** over Wi-Fi/hotspot, optional **Card e-Reader** support (`eReader.bin`, GBA only, with `.raw`/`.bin` e-Card staging), and **experimental GBA Video** (32/64 MiB Matrix Memory) playback:
- **Game Boy Advance (AGB-001)** — automatic **landscape** Indigo ergonomic shell with light-gray bumper grips & `L`/`R` triggers, official transparent `logo_gba.png`, and automatic hardware GB/GBC backward compatibility
- **Game Boy Advance SP (GBA SP)** — portrait anodized royal blue "Unhinged" CNC aluminum unibody shell, official transparent silver/gold `logo_gba_sp.png`, and automatic hardware GB/GBC backward compatibility
- **Game Boy Micro (OXY-001)** — automatic **landscape** brushed-silver faceplate shell with glossy black controls, lowercase `a`/`b` buttons, backlit chrome `SELECT`/`START` pills, and **GBA-only** cartridge support (no GB/GBC hardware backward compatibility)

No proprietary BIOS images or ROM files are bundled in this repository or the built APKs.

## Documentation

Detailed guides are available in `docs/`:

- **[Architecture](docs/ARCHITECTURE.md)** — How the Android UI, C++17 intro, JNI bridge, and Rust cores work together.
- **[BIOS Setup Guide](docs/BIOS_SETUP.md)** — Required/optional BIOS files, validation rules, and `gbc_bios.bin` migration.
- **[Saves & Pokémon Wireless Link](docs/SAVES_AND_WIRELESS.md)** — Cross-console saves, **Import Battery (`.sav`)**, and two-phone AGB-015 RFU wireless setup.
- **[Building & Exporting](docs/BUILDING.md)** — Full Rust, C++ CMake, Debug/Release APK, signing, and ADB install instructions.

## Features

- **C++17 First-Startup Intro:** Animated `360×640` software-rendered splash (`libeveryboy_intro.so`) with 48 kHz stereo synthesized FM bell arpeggio & shimmer chime (tap anywhere to skip).
- **3-Box Newsstand Bookshelf Library:** Skeuomorphic oak bookshelf home screen (`LibraryActivity`) with **GB**, **SNES**, and **GBA** collector boxes showing miniature previews and BIOS readiness counts; tapping a box opens its shelf, the top-right beveled **⚙** button opens the placeholder **Settings** screen, and the beveled **`☰`** button opens **BIOS Manager** directly.
- **Console Wiki (Long-Press):** Hold any handheld inside a box (including placeholders) to open a Wikipedia-verified wiki sheet detailing model codes, release dates, CPU/display/audio specs, hardware overview, and milestones.
- **Dynamic Portrait & Landscape Layouts:** Automatic `SENSOR_LANDSCAPE` orientation (with cutout inset handling) for **Original GBA** and **Game Boy Micro**, and portrait shells for all other consoles.
- **Accurate SGB / SGB2 Borders:** Custom 4bpp borders resolve transparent color index `0` dynamically from the shared SNES backdrop (`CGRAM[0]` / `palettes[0][0]`), clear stale default border tiles on first custom upload, and hold border transitions cleanly until the SameBoy intro animation finishes.
- **Clean Handheld Fronts & Top Bar:** Relocated all in-shell `MENU` buttons into a sleek floating top bar (`‹` back to library, console badge, and `☰` menu icon).
- **Improved GBA Audio:** Hardware-accurate 10-bit AGB-001 mixer (`GBATEK` / `mGBA` scaling) with Channel 3 64-step dual-bank wave mode (`NR30` bit 5), live `NR12`/`NR22`/`NR42` volume updates, phase resets on trigger, `4×` anti-aliased square waves, boxcar-averaged noise LFSR, `SOUNDBIAS` clamping, DC blocker, and `~14.5 kHz` RC low-pass filter.
- **Pokémon GBA Wireless Link (AGB-015 RFU):** Two devices on the same Wi-Fi network or mobile hotspot running the same Pokémon GBA ROM (FireRed/LeafGreen/Emerald) can host, discover (`UDP 55110` broadcast), join by IP, and exchange RFU packets for Union Room / Direct Corner trading and battling.
- **Import Battery (`.sav`) & Cross-Console Saves:** Override the active ROM's save directly from **Menu → Import Battery (.sav)**. All GB-family consoles (`DMG`, `GBP`, `GBC`, `SGB`, `SGB2`, and `GBA`/`GBA SP` GB/GBC compat mode) share unified `gb_<sha256>.sav` saves (with automatic legacy migration); native `.gba` cartridges share `gba_<sha256>.sav` across `GBA`, `GBA SP`, and `Game Boy Micro`.
- **Smooth Slide-Right Exit Transition:** Returning from any console to the bookshelf plays a crisp slide-right animation.
- **Debug-only FPS Counter:** Live FPS pill shown in **Debug** builds only (`BuildConfig.DEBUG`) and disabled in **Release** builds.

## Required BIOS Files

Import your own legally dumped BIOS files on first launch (or later from the bookshelf **`☰`** button / in-emulator **Menu → BIOS Manager**):

| Console | Filename | Expected Size |
|---|---|---|
| Game Boy (DMG) | `dmg_rom.bin` | 256 bytes |
| Game Boy Pocket (GBP / MGB) | `mgb_boot.bin` | 256 bytes |
| Game Boy Color (GBC) | `gbc_bios.bin` | 2,304 bytes |
| Super Game Boy (SGB) | `sgb_boot.bin` | 256 bytes |
| Super Game Boy 2 (SGB2) | `sgb2_boot.bin` | 256 bytes |
| GBA / GBA SP / Game Boy Micro | `gba_bios.bin` | 16,384 bytes |
| Card e-Reader (Optional, GBA Only) | `eReader.bin` | 256 KB – 32 MB |

At least one core console BIOS (excluding optional `eReader.bin`) is required to enter the library. Existing `cgb_boot.bin` imports on device are automatically migrated to `gbc_bios.bin`.

## Project Structure

```text
EveryBoy/
├── Cargo.toml                  # Rust workspace (fat LTO, panic=abort release profile)
├── Cargo.lock
├── crates/
│   ├── gbc-core/               # Pure-Rust DMG, MGB, GBC, SGB & SGB2 core
│   │   └── src/
│   │       ├── sgb.rs          # ICD2 packet receiver, palettes, FM jingle, border fade
│   │       ├── sgb_logo.rs     # SameBoy SGB intro animation logo (160×56)
│   │       └── sgb_border.rs   # SameBoy default SGB/SGB2 border (256×224 SNES 4bpp)
│   ├── gba-core/               # Pure-Rust GBA core (ARM7TDMI, PPU, APU, DMA, timers, saves, Matrix 64 MiB, RFU)
│   │   └── src/rfu.rs          # AGB-015 Wireless Adapter over LAN UDP (port 55110)
│   └── gbc-android/            # everyboy-android JNI bridge -> libeveryboy_android.so
└── android/                    # Gradle + Kotlin + C++17 Android host app (com.everyboy.app)
    └── app/src/main/
        ├── AndroidManifest.xml
        ├── cpp/                # CMakeLists.txt + everyboy_intro.cpp -> libeveryboy_intro.so
        ├── java/com/everyboy/app/
        │   ├── SplashActivity.kt
        │   ├── LibraryActivity.kt
        │   ├── ConsoleWikiSheet.kt
        │   ├── MainActivity.kt
        │   ├── EveryBoyView.kt
        │   ├── BiosManager.kt
        │   └── BiosImportActivity.kt
        └── res/
            ├── drawable-nodpi/ # Transparent RGBA logos (logo_dmg, logo_mgb, logo_gbl, logo_gbc, logo_gba, logo_gba_sp)
            └── font/           # OFL fonts: lato_black_italic.ttf, lato_bold.ttf, jost.ttf
```

## Building From Source

### Prerequisites

- **Rust** (`rustup`) with Android targets installed:
  ```bash
  rustup target add aarch64-linux-android armv7-linux-androideabi
  ```
- **`cargo-ndk`**:
  ```bash
  cargo install cargo-ndk
  ```
- **Android SDK** (`compileSdk 35`, `minSdk 24`), **Android NDK** (`27.2.12479018`), and **CMake** `3.22.1`
- **JDK 17 or JDK 21** (Gradle 8.11.1 is incompatible with newer JDKs such as JDK 25)

### 1. Configure Android SDK path

Create `android/local.properties`:

```properties
sdk.dir=/path/to/Android/Sdk
```

### 2. Build the Rust native libraries

```bash
export ANDROID_NDK_HOME=/path/to/Android/Sdk/ndk/27.2.12479018

cargo ndk \
  -t arm64-v8a \
  -t armeabi-v7a \
  -o android/app/src/main/jniLibs \
  build -p everyboy-android --release
```

### 3. Build Debug & Release APKs (also compiles C++ `libeveryboy_intro.so`)

```bash
cd android
export JAVA_HOME=/path/to/jdk-21   # or jdk-17

./gradlew assembleDebug assembleRelease --no-daemon
```

Generated APKs:
- **Debug (debug features ON):** `android/app/build/outputs/apk/debug/app-debug.apk`
- **Release (debug features OFF):** `android/app/build/outputs/apk/release/app-release-unsigned.apk` (sign with your own keystore before installing)

### 4. Install via ADB

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

## Credits & Third-Party Notices

- **SameBoy** ([github.com/LIJI32/SameBoy](https://github.com/LIJI32/SameBoy)) — Expat (MIT) License, Copyright © 2015–2026 Lior Halphon. Used for the SGB intro animation logo (`sgb_logo.rs`), default SGB/SGB2 border (`sgb_border.rs`), `render_boot_animation()`, `render_jingle()`, and 2-stage border transition timing.
- **Lato** (SIL Open Font License 1.1, Copyright © tyPoland Lukasz Dziedzic) and **Jost** (SIL Open Font License 1.1, Copyright © Owen Earl / indestructible type*).
