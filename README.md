# tinyasr

Offline, on-device speech recognition rewritten in **Kotlin** for **Android 15 (API 35)**, **One UI 7**, **ARM64 (`arm64-v8a`)**, tuned for **480 DPI** with a single forced **AMOLED pitch-black** theme.

No `INTERNET` permission. No accounts. Audio and transcripts never leave the device.

## Features

- **Kotlin codebase on Gradle 9.3.1 + AGP 9.1.1** — clean built-in Kotlin build targeting Android 15 (API 35), ARM64, and 16 KB page sizes.
- **HuggingFace `TelegramMessenger/TinyASR` model import** — imports `*.tzf` / `*.tzf.gz` (`TZF1`–`TZF9`), `silero_vad.onnx` / `.gz` (required), `tinylid.bin` / `.gz` (`TLID`), and `tinypar.tpar` / `.gz` (`TPAR`) via the picker or Share / Open with from Files or Telegram. Handles duplicate suffixes (`(1)`), multi-layer gzip, opaque Android 15 URIs, and pure-Kotlin language header parsing for `TZF3`–`TZF9`.
- **Engine compatibility diagnostics** — the vendored Rust engine (`third_party/tinyasr`, v6) decodes `TZF1`–`TZF6` packs natively. Newer `TZF7+` packs import cleanly and display an explicit version notice when mismatched.
- **File transcription** — decodes `m4a`, `mp3`, `ogg`, `wav`, `flac`, and other platform formats on device.
- **Record & transcribe** — records 16 kHz mono WAV and runs full-context recognition.
- **Live captions** — real-time streaming transcription with live audio level meter, committed text, and partial tail.
- **System speech engine** — registers an `android.speech.RecognitionService` for offline dictation across the phone.
- **Smooth in-place updates** — every GitHub Actions build uses the shared signing keystore and an auto-incrementing `versionCode`, so updates install cleanly without uninstalling and keep imported models intact.

## Repository layout

- `app/` — Android 15 Kotlin app (AMOLED pitch-black One UI 7 UI, JNI bridge, model store, recognition service)
- `third_party/tinyasr/` — vendored upstream Rust speech engine source (`GPL-3.0-or-later`, see `NOTICE`)
- `scripts/build-engine.sh` — builds `libtinyasr.a` for `arm64-v8a`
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
