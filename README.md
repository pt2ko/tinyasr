# tinyasr

Offline, on-device speech recognition rewritten in **Kotlin** for **Android 15 (API 35)**, **One UI 7**, **ARM64 (`arm64-v8a`)**, tuned for **480 DPI** with a single forced **AMOLED pitch-black** theme.

No `INTERNET` permission. No accounts. Audio and transcripts never leave the device.

## What's new in v3.7

- **Seamless portrait, landscape & auto-rotate** — `MainActivity` now adapts live inside `onConfigurationChanged()` with zero Activity restart (so active recording, Live captions, and file transcription never interrupt when rotating). In landscape/wide mode, **Studio** + **Transcript** and **Engine & models** + **More** sit cleanly side-by-side with refreshed cutout/navigation-bar insets; both `SpeechRecognizeActivity` and the Voice Input dialog scroll smoothly on short screens.
- **Fluid 120 Hz OLED animations & graphics** — added `AmbientAuroraView` (3 drifting radial glow orbs over pure `#000000` black that shift palette by mode and auto-pause when hidden), upgraded `PulseRingsView` to 3 staggered concentric rings with an inner glow core, enhanced `WaveformView` with 30 gradient bars and a hairline baseline, and added smooth show/hide transitions, gliding progress bar interpolation, staggered card entrances, and micro-bounce feedback on Copy / Save / Share / tuning pills.
- **Hardened GitHub Actions CI & keystore continuity** — added `DEBUG_KEYSTORE_BASE64` secret support + CRLF-safe `debug.keystore.base64` decoding, auto-wired Android NDK `clang`/`llvm-ar` toolchain variables in `scripts/build-engine.sh`, explicit `::error::` step annotations, `./gradlew ... --stacktrace`, and CI `versionCode = 1100 + run_number` (`3.7.<run_number>`).
- **Voice input & proven engine tuning** — retains v3.6's standard `RECOGNIZE_SPEECH` popup chooser, live `voice_recognition_service` status dialog with One UI 7 path instructions, unaltered linear audio default (optional DC filter), verified Blackman windowed-sinc anti-aliasing resampler, greedy zero-lag Live & dictation decoding, `10 s` streaming file chunks, and smart punctuation spacing (including Bengali `।`).

## Repository layout

- `app/` — Android 15 Kotlin app (AMOLED studio UI, v10+ JNI bridge, streaming decoder, model store, recognition service)
- `scripts/build-engine.sh` — clones and builds upstream `dkaraush/tinyasr` (`main`) for `arm64-v8a`, verifies C API symbols, and stages `libtinyasr.a` + `tinyasr.h`
- `third_party/tinyasr/LICENSE` — retained GPL-3.0-or-later license text (see `NOTICE`)
- `scripts/check-layout.sh` — verifies every layout view declares explicit size attributes
- `.github/workflows/build.yml` — Node 24 native GitHub Actions workflow (`checkout@v7`, `setup-java@v6` JDK 21, `setup-gradle@v6` Gradle 9.3.1, `upload-artifact@v7`)

## Build with GitHub Actions

Push to GitHub to run the `build` workflow automatically. It restores the shared signing keystore, builds the native Rust engine (`arm64-v8a`), runs layout checks, bumps `versionCode`, compiles the APK, and uploads `tinyasr-android15-oneui7-arm64-apk` as a workflow artifact.

## Build locally

```bash
# 1. Build the native Rust engine for arm64-v8a
scripts/build-engine.sh

# 2. Verify layouts and build the Android 15 ARM64 APK
scripts/check-layout.sh
./gradlew assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`
