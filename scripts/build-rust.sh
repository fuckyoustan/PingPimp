#!/usr/bin/env bash
# Builds the Rust merge engine for every ABI the APK ships, and copies the
# shared libraries where Gradle picks them up (jniLibs).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MANIFEST="$ROOT/rust/netmerge/Cargo.toml"
OUT="$ROOT/app/src/main/jniLibs"
API=26

: "${ANDROID_NDK_HOME:=${ANDROID_NDK_LATEST_HOME:-}}"
if [ -z "$ANDROID_NDK_HOME" ]; then
    echo "ANDROID_NDK_HOME (or ANDROID_NDK_LATEST_HOME) must point at the NDK" >&2
    exit 1
fi
TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
LLVM_AR="$TOOLCHAIN/llvm-ar"
if [ ! -x "$LLVM_AR" ]; then
    echo "NDK toolchain not found at $TOOLCHAIN" >&2
    exit 1
fi

build() {
    local triple="$1" clang="$2" abi="$3" cc_env="$4"
    local linker="$TOOLCHAIN/${clang}${API}-clang"
    if [ ! -x "$linker" ]; then
        echo "missing linker $linker" >&2
        exit 1
    fi
    echo "==> $triple -> $abi"
    env \
        "CARGO_TARGET_$(echo "$triple" | tr 'a-z-' 'A-Z_')_LINKER=$linker" \
        "${cc_env}_${triple//-/_}=$linker" \
        "AR_${triple//-/_}=$LLVM_AR" \
        cargo build --locked --manifest-path "$MANIFEST" --release --target "$triple"
    mkdir -p "$OUT/$abi"
    cp "$ROOT/rust/netmerge/target/$triple/release/libnetmerge.so" "$OUT/$abi/libnetmerge.so"
}

rm -rf "$OUT"
build aarch64-linux-android aarch64-linux-android arm64-v8a CC
build armv7-linux-androideabi armv7a-linux-androideabi armeabi-v7a CC
build x86_64-linux-android x86_64-linux-android x86_64 CC

ls -l "$OUT"/*/libnetmerge.so
