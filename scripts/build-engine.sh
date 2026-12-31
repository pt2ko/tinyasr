#!/usr/bin/env bash
# Builds upstream tinyasr (https://github.com/dkaraush/tinyasr, GPL-3.0-or-later)
# for Android arm64-v8a and stages both libtinyasr.a and the matching tinyasr.h
# for Gradle/CMake.
#
# Needs: git, rustup, cargo (and Android NDK if any dependency compiles C code).
set -euo pipefail

REPO_URL="${TINYASR_REPO_URL:-https://github.com/dkaraush/tinyasr.git}"
REF="${TINYASR_REF:-main}"

root="$(cd "$(dirname "$0")/.." && pwd)"
src="$root/build/tinyasr-upstream"
out="$root/app/src/main/cpp/prebuilt/arm64-v8a"

mkdir -p "$root/build"

# Automatically wire Android NDK clang/ar toolchain for aarch64-linux-android if present.
ndk_dir="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$ndk_dir" ] && [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -d "$ANDROID_SDK_ROOT/ndk/27.0.12077973" ]; then
    ndk_dir="$ANDROID_SDK_ROOT/ndk/27.0.12077973"
elif [ -z "$ndk_dir" ] && [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk/27.0.12077973" ]; then
    ndk_dir="$ANDROID_HOME/ndk/27.0.12077973"
fi
if [ -n "$ndk_dir" ]; then
    host_tag=""
    for candidate in linux-x86_64 darwin-arm64 darwin-x86_64; do
        if [ -d "$ndk_dir/toolchains/llvm/prebuilt/$candidate/bin" ]; then
            host_tag="$candidate"
            break
        fi
    done
    if [ -n "$host_tag" ]; then
        bin="$ndk_dir/toolchains/llvm/prebuilt/$host_tag/bin"
        if [ -x "$bin/aarch64-linux-android35-clang" ]; then
            export CC_aarch64_linux_android="$bin/aarch64-linux-android35-clang"
            export CXX_aarch64_linux_android="$bin/aarch64-linux-android35-clang++"
            export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android35-clang"
        elif [ -x "$bin/aarch64-linux-android24-clang" ]; then
            export CC_aarch64_linux_android="$bin/aarch64-linux-android24-clang"
            export CXX_aarch64_linux_android="$bin/aarch64-linux-android24-clang++"
            export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android24-clang"
        fi
        if [ -x "$bin/llvm-ar" ]; then
            export AR_aarch64_linux_android="$bin/llvm-ar"
        fi
        echo "Using NDK toolchain: $bin"
    fi
fi

if [ ! -d "$src/.git" ]; then
    rm -rf "$src"
    git clone --depth 1 --branch "$REF" "$REPO_URL" "$src"
else
    git -C "$src" fetch --depth 1 origin "$REF"
    git -C "$src" checkout -fq FETCH_HEAD
fi

rustup target add aarch64-linux-android

cargo build \
    --manifest-path "$src/Cargo.toml" \
    --release \
    --features c-api \
    --target aarch64-linux-android

hdr="$src/include/tinyasr.h"
if [ ! -f "$hdr" ]; then
    echo "::error::Upstream tinyasr.h not found at $hdr" >&2
    exit 1
fi
for sym in tinyasr_version tinyasr_load_file tinyasr_set_threads tinyasr_session_new tinyasr_file_new; do
    if ! grep -q "$sym" "$hdr"; then
        echo "::error::Upstream tinyasr.h is missing required symbol '$sym'" >&2
        exit 1
    fi
done

mkdir -p "$out"
cp "$src/target/aarch64-linux-android/release/libtinyasr.a" "$out/libtinyasr.a"
cp "$hdr" "$out/tinyasr.h"

commit="$(git -C "$src" rev-parse --short HEAD)"
size="$(du -h "$out/libtinyasr.a" | cut -f1)"
echo "tinyasr ready: $out/libtinyasr.a ($size) + tinyasr.h (upstream commit $commit)"
