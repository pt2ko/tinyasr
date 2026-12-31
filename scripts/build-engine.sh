#!/usr/bin/env bash
# Builds upstream tinyasr (https://github.com/dkaraush/tinyasr, GPL-3.0-or-later)
# for Android arm64-v8a and stages both libtinyasr.a and the matching tinyasr.h
# for Gradle/CMake.
#
# Using latest upstream main ensures full support for ALL TelegramMessenger/TinyASR
# models including Zapformer (arch=1), TZF1-TZF7+ packs such as
# gu-bn-pa-si-or-as.tzf (Bengali/Gujarati/Punjabi/Sinhala/Odia/Assamese), and
# Silero VAD v5/v6.
#
# Needs: git, rustup, cargo.
set -euo pipefail

REPO_URL="${TINYASR_REPO_URL:-https://github.com/dkaraush/tinyasr.git}"
REF="${TINYASR_REF:-main}"

root="$(cd "$(dirname "$0")/.." && pwd)"
src="$root/build/tinyasr-upstream"
out="$root/app/src/main/cpp/prebuilt/arm64-v8a"

mkdir -p "$root/build"

if [ ! -d "$src/.git" ]; then
    rm -rf "$src"
    git clone --depth 1 --branch "$REF" "$REPO_URL" "$src"
else
    git -C "$src" fetch --depth 1 origin "$REF"
    git -C "$src" checkout -fq FETCH_HEAD
fi

rustup target add aarch64-linux-android
cargo build --manifest-path "$src/Cargo.toml" --release --features c-api --target aarch64-linux-android

mkdir -p "$out"
cp "$src/target/aarch64-linux-android/release/libtinyasr.a" "$out/libtinyasr.a"
cp "$src/include/tinyasr.h" "$out/tinyasr.h"

echo "tinyasr ready: $out/libtinyasr.a + $out/tinyasr.h (commit $(git -C "$src" rev-parse --short HEAD))"
