# tinyasr

Offline, on-device speech recognition for **Android 15 (API 35)**, **One UI 7**, **ARM64 (`arm64-v8a`)**, tuned for **480 DPI** with a single forced **AMOLED pitch-black** theme.

No `INTERNET` permission. No accounts. Audio and transcripts never leave the device.

## Features

- **Model import (`.tzf` / `.tzf.gz`)** — import packs and `silero_vad.onnx` via the picker or Share / Open with from Files or Telegram. Handles duplicate download suffixes (`(1)`), multi-layer gzip, opaque Android 15 URIs via `TZF1`–`TZF6` magic-byte sniffing, and pure-Java language extraction for `TZF3`–`TZF6`.
- **File transcription** — transcribe audio files decoded by the platform (`m4a`, `mp3`, `ogg`, `wav`, `flac`, etc.).
- **Record & transcribe** — record a voice note and run full-context recognition.
- **Live captions** — real-time streaming transcription with committed text and live partial tail.
- **System speech engine** — registers an `android.speech.RecognitionService` for offline dictation across the phone.
- **Smooth in-place updates** — every GitHub Actions build uses the same signing keystore and an auto-incrementing `versionCode`, so updates install cleanly without uninstalling and keep imported models intact.

## Repository layout

- `app/` — Android 15 Java app (AMOLED pitch-black One UI 7 UI, JNI bridge, model store, recognition service)
- `third_party/tinyasr/` — upstream Rust speech engine source (`GPL-3.0-or-later`, see `NOTICE`)
- `scripts/build-engine.sh` — builds `libtinyasr.a` for `arm64-v8a`
- `scripts/check-layout.sh` — verifies every layout view declares explicit size attributes
- `.github/workflows/build.yml` — builds the signed Android 15 ARM64 debug APK automatically on every push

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
