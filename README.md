# EveryBoy

A pure-Rust, multi-console Android emulator (`com.everyboy.app`) supporting:

- **Game Boy (DMG)** — classic olive-green 4-shade LCD, `Nintendo GAME BOY™` wordmark, and grayscale rendering
- **Game Boy Pocket (GBP / MGB)** — metallic silver MGB-001 shell with `mgb_boot.bin` olive-silver LCD
- **Game Boy Color (GBC)** — Atomic Purple translucent shell with dual-mode `.gb`/`.gbc` support
- **Super Game Boy (SGB, experimental)** — `JOYP` packet receiver, `4×4` RGB555 palettes, `MASK_EN` freeze buffer, `256×224` border renderer, SameBoy `Super SAMEBOY` default border, and 8 selectable built-in color palettes
- **Super Game Boy 2 (SGB2, experimental)** — dedicated `sgb2_boot.bin` support with the SameBoy `Super SAMEBOY 2` default border
- **Game Boy Advance SP (GBA)** — Flame Red clamshell, ARM7TDMI core, automatic hardware GB/GBC backward compatibility, and **experimental GBA Video** (32/64 MiB Matrix Memory) playback

No proprietary BIOS images or ROM files are bundled in this repository or the built APKs.

## Features

- **Authentic BIOS startup:** Switching consoles immediately boots the real imported BIOS startup screen until a cartridge is inserted.
- **Super Game Boy / SGB2 (experimental):**
  - Full `JOYP` serial packet decoder (`PAL01/23/03/12`, `ATTR_BLK/LIN/DIV/CHR`, `PAL_SET/TRN`, `ATTR_SET/TRN`, `CHR_TRN`, `PCT_TRN`, `MLT_REQ`, `MASK_EN`, `PAL_PRI`).
  - Default `Super SAMEBOY` / `Super SAMEBOY 2` border (`256×224`), SameBoy-ported 200-frame intro animation & 7-note FM chord jingle, and 2-stage border fade transitions on custom game-uploaded borders.
  - Built-in **SGB Color Palette** cycler (8 classic BGR555 presets) and **Border Mode** toggle (`256×224` full border / `160×144` cropped), persisted in `SharedPreferences`.
  - Sleek matte-black bezel framing the `256×224` display.
- **Automatic GBA SP backward compatibility:** Inserting a `.gb` or `.gbc` ROM on GBA SP automatically switches into embedded GB/GBC mode (no manual toggle); press `L` or `R` to toggle `10:9` pillarbox vs `3:2` wide aspect.
- **Experimental GBA Video support:** Handles 32 MiB and 64 MiB Matrix Memory bank-switched movie cartridges, streams large ROMs directly to native Rust via file path to avoid JVM heap spikes, and skips battery save creation for video paks.
- **Authentic console typography:** Bundles OFL fonts inspired by the original Game Boy console & packaging ([Fonts In Use #60930](https://fontsinuse.com/uses/60930/game-boy-logo-console-and-packaging)): `Lato Black Italic` (Gill-Sans-style tight italic wordmarks), `Lato Bold` (`Nintendo`, `COLOR`, UI labels), and `Jost` (Futura-style geometric sans for bezel technical text).
- **Manual BIOS Manager:** Import, verify (size, header, ARM vectors, SHA-256 fingerprint), replace, or remove console BIOS files privately on-device.
- **Load Last ROM:** Reopen your most recently played cartridge from the menu sheet without duplicating large files in app storage.
- **Immersive UI & Audio:** Edge-to-edge fullscreen with hidden system bars, dark-glass bottom-sheet menu, optional LCD color correction and pixel grid overlay, 2× fast forward, persistent battery saves, and 48 kHz stereo audio.
- **Debug-only FPS counter:** Live FPS pill shown in **Debug** builds only (`BuildConfig.DEBUG`) and completely excluded from **Release** builds.

## Required BIOS Files

Import your own legally dumped BIOS files on first launch (or later from **Menu → BIOS Manager**):

| Console | Filename | Exact Size |
|---|---|---|
| Game Boy (DMG) | `dmg_rom.bin` | 256 bytes |
| Game Boy Pocket (GBP / MGB) | `mgb_boot.bin` | 256 bytes |
| Game Boy Color (GBC) | `cgb_boot.bin` | 2,304 bytes |
| Super Game Boy (SGB) | `sgb_boot.bin` | 256 bytes |
| Super Game Boy 2 (SGB2) | `sgb2_boot.bin` | 256 bytes |
| Game Boy Advance (GBA) | `gba_bios.bin` | 16,384 bytes |

At least one console BIOS is required to enter the emulator.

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
│   ├── gba-core/               # Pure-Rust GBA core (ARM7TDMI, PPU, APU, DMA, timers, saves, Matrix 64 MiB mapper)
│   └── gbc-android/            # everyboy-android JNI bridge -> libeveryboy_android.so
└── android/                    # Gradle + Kotlin Android host app (com.everyboy.app)
    ├── build.gradle.kts        # AGP 8.10.1, Kotlin 2.0.21
    ├── settings.gradle.kts
    ├── gradle/wrapper/         # Gradle 8.11.1
    └── app/src/main/
        ├── AndroidManifest.xml
        ├── java/com/everyboy/app/
        └── res/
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
- **Android SDK** (`compileSdk 35`, `minSdk 24`) and **Android NDK** (tested with NDK `27.2.12479018`)
- **JDK 17 or JDK 21** (Gradle 8.11.1 is incompatible with newer JDKs such as JDK 25)

### 1. Configure Android SDK path

Create `android/local.properties` pointing to your local Android SDK:

```properties
sdk.dir=/path/to/Android/Sdk
```

### 2. Build the Rust native libraries

From the repository root:

```bash
export ANDROID_NDK_HOME=/path/to/Android/Sdk/ndk/27.2.12479018

cargo ndk \
  -t arm64-v8a \
  -t armeabi-v7a \
  -o android/app/src/main/jniLibs \
  build -p everyboy-android --release
```

This generates:
- `android/app/src/main/jniLibs/arm64-v8a/libeveryboy_android.so`
- `android/app/src/main/jniLibs/armeabi-v7a/libeveryboy_android.so`

### 3. Build Debug & Release APKs

From `android/`:

```bash
cd android
export JAVA_HOME=/path/to/jdk-21   # or jdk-17

./gradlew assembleDebug assembleRelease --no-daemon
```

Generated APKs:
- **Debug (FPS counter enabled):** `android/app/build/outputs/apk/debug/app-debug.apk`
- **Release (FPS counter disabled):** `android/app/build/outputs/apk/release/app-release-unsigned.apk` (configure your own signing key in `android/app/build.gradle.kts` or sign with `apksigner` before installing)

### 4. Install via ADB

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

## Credits & Third-Party Notices

- **SameBoy** ([github.com/LIJI32/SameBoy](https://github.com/LIJI32/SameBoy)) — Expat (MIT) License, Copyright © 2015–2026 Lior Halphon. Used for the SGB intro animation logo (`sgb_logo.rs`), default SGB/SGB2 border (`sgb_border.rs`), `render_boot_animation()`, `render_jingle()`, and 2-stage border transition timing.
- **Lato** (SIL Open Font License 1.1, Copyright © tyPoland Lukasz Dziedzic) and **Jost** (SIL Open Font License 1.1, Copyright © Owen Earl / indestructible type*).
