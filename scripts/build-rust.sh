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
    local lib="$OUT/$abi/libnetmerge.so"
    cp "$ROOT/rust/netmerge/target/$triple/release/libnetmerge.so" "$lib"
    # Gradle's strip cannot handle the Rust output, so strip here. Only
    # unreferenced sections go: JNI entry points stay in the dynamic table.
    if [ -x "$TOOLCHAIN/llvm-strip" ]; then
        "$TOOLCHAIN/llvm-strip" --strip-unneeded "$lib"
    fi
    if [ -x "$TOOLCHAIN/llvm-nm" ]; then
        if ! "$TOOLCHAIN/llvm-nm" -D "$lib" 2>/dev/null | grep -q Java_netmerge_Native_start; then
            echo "JNI entry points missing from $lib" >&2
            exit 1
        fi
    else
        echo "llvm-nm not found, skipping JNI symbol check" >&2
    fi
}

rm -rf "$OUT"
build aarch64-linux-android aarch64-linux-android arm64-v8a CC
build armv7-linux-androideabi armv7a-linux-androideabi armeabi-v7a CC
build x86_64-linux-android x86_64-linux-android x86_64 CC

ls -l "$OUT"/*/libnetmerge.so
