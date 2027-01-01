# tinyasr

Offline, on-device speech recognition rewritten in **Kotlin** for **Android 15 (API 35)**, **One UI 7**, **ARM64 (`arm64-v8a`)**, tuned for **480 DPI** with a single forced **AMOLED pitch-black** theme.

No `INTERNET` permission. No accounts. Audio and transcripts never leave the device.

## What's new in v4.1

- **Hardened system voice recognition (`TinyAsrRecognitionService`)** — serializes sessions cleanly to eliminate `AudioRecord` / native handle races on rapid restarts, moves float conversion and native decoding off the urgent mic thread onto a bounded queue, emits full combined `committed + partial` streaming updates, falls back to trailing partial speech on stop, and guards callbacks against disconnected clients.
- **Cleaner live & transcript state** — active Live sessions no longer show the idle record hint while listening, empty results never overwrite preferences with placeholder text, placeholder ink stays subtly muted while transcripts pop in crisp chalk-white, and word count now displays in a matching sapphire telemetry badge.
- **Polished animations & battery discipline** — `SpectralBarView`, `TapeDeckMeterView`, and `ShutterButtonView` now pause immediately on `onWindowVisibilityChanged` when backgrounded or locked; `UiMotion.flashButtonCheck` safely cancels on destroy and skips detached views; and `SpeechRecognizeActivity` resets its timer cleanly on error and restores partial view visibility on retry.
- **Final OLED studio finish** — builds on v4.0's pure `#000000` anodized surfaces, luminous spectral gradients, calibrated acoustic waveform meter, gradient shutter dome, tactile drag-scrubbing segmented switches, zero `INTERNET` permission, one-by-one model removal, and persistent signing keystore caching.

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
