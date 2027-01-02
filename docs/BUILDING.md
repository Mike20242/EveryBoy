# Building & Exporting EveryBoy

## Prerequisites

- **Rust** (`rustup`) with Android targets:
  ```bash
  rustup target add aarch64-linux-android armv7-linux-androideabi
  ```
- **`cargo-ndk`**:
  ```bash
  cargo install cargo-ndk
  ```
- **Android SDK** (`compileSdk 35`, `minSdk 24`)
- **Android NDK** (`27.2.12479018`)
- **CMake** `3.22.1` (for the C++17 `libeveryboy_intro.so` startup splash)
- **JDK 17 or JDK 21** *(Gradle 8.11.1 does not support JDK 25)*

## 1. Configure `android/local.properties`

Create `android/local.properties` (gitignored) pointing to your Android SDK:

```properties
sdk.dir=/path/to/Android/Sdk
```

## 2. Build the Rust Native Libraries

From the repository root:

```bash
export ANDROID_NDK_HOME=/path/to/Android/Sdk/ndk/27.2.12479018

cargo ndk \
  -t arm64-v8a \
  -t armeabi-v7a \
  -o android/app/src/main/jniLibs \
  build -p everyboy-android --release
```

Outputs:
- `android/app/src/main/jniLibs/arm64-v8a/libeveryboy_android.so`
- `android/app/src/main/jniLibs/armeabi-v7a/libeveryboy_android.so`

## 3. Build Debug & Release APKs

Gradle automatically compiles the C++17 startup intro (`android/app/src/main/cpp/everyboy_intro.cpp` → `libeveryboy_intro.so`) for both ABIs:

```bash
cd android
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64   # or JDK 17

./gradlew assembleDebug assembleRelease --no-daemon
```

| Variant | Gradle Output | Debug Features (FPS Counter) |
|---|---|---|
| **Debug** | `android/app/build/outputs/apk/debug/app-debug.apk` | Enabled (`BuildConfig.DEBUG = true`) |
| **Release** | `android/app/build/outputs/apk/release/app-release-unsigned.apk` | Disabled (`BuildConfig.DEBUG = false`) |

## 4. Signing the Release APK *(optional)*

The repository intentionally omits signing keys. To sign `app-release-unsigned.apk` for installation:

```bash
apksigner sign \
  --ks /path/to/your-release.jks \
  --out app-release.apk \
  android/app/build/outputs/apk/release/app-release-unsigned.apk
```

## 5. Install via ADB

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

## Repository Hygiene

The root [.gitignore](../.gitignore) excludes:
- Rust build outputs (`/target/`, generated `jniLibs/**/*.so`)
- C++ / CMake outputs (`**/.cxx/`, `**/.externalNativeBuild/`, `**/CMakeFiles/`, `*.o`, `*.a`, `build.ninja`)
- Android / Gradle caches (`android/.gradle/`, `android/app/build/`, `dist/`, `*.apk`)
- Keystores, BIOS files (`BIOS/`, `*.bin`), ROMs (`*.gb`, `*.gbc`, `*.gba`), and saves (`*.sav`)
