#!/usr/bin/env bash
# Builds tinyasr (https://github.com/dkaraush/tinyasr, GPL-3.0-or-later) for
# Android arm64-v8a and stages libtinyasr.a for Gradle/CMake.
#
# Needs: rustup (and git only if third_party/tinyasr is missing).
set -euo pipefail

REV="e034289132667fa8e87dd8d474a4dc59d447b2dc"

root="$(cd "$(dirname "$0")/.." && pwd)"
src="$root/third_party/tinyasr"
out="$root/app/src/main/cpp/prebuilt/arm64-v8a"

# Build the vendored sources directly when present; only fetch from upstream
# if third_party/tinyasr/Cargo.toml is missing.
if [ ! -f "$src/Cargo.toml" ]; then
    mkdir -p "$src"
    if [ ! -d "$src/.git" ]; then
        git -C "$src" init -q
        git -C "$src" remote add origin https://github.com/dkaraush/tinyasr.git
    fi
    git -C "$src" fetch -q --depth 1 origin "$REV"
    git -C "$src" checkout -fq --detach FETCH_HEAD
fi

rustup target add aarch64-linux-android
cargo build --manifest-path "$src/Cargo.toml" --release --features c-api --target aarch64-linux-android

mkdir -p "$out"
cp "$src/target/aarch64-linux-android/release/libtinyasr.a" "$out/libtinyasr.a"

echo "tinyasr ready: $out/libtinyasr.a"
