#!/usr/bin/env bash
# Builds the Rust crates for every ABI the APK ships, and copies the
# artifacts where Gradle picks them up (jniLibs):
#   - rust/netmerge  -> libnetmerge.so   (JNI merge engine, dlopen'ed)
#   - rust/pingtweak -> libpingtweak.so  (native tweak binary, exec'ed via
#                        the root shell; Android only extracts jniLibs
#                        entries named lib*.so into nativeLibraryDir)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MANIFEST="$ROOT/rust/netmerge/Cargo.toml"
TWEAK_MANIFEST="$ROOT/rust/pingtweak/Cargo.toml"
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
for tool in llvm-nm llvm-readelf; do
    if [ ! -x "$TOOLCHAIN/$tool" ]; then
        echo "Required NDK inspection tool missing: $TOOLCHAIN/$tool" >&2
        exit 1
    fi
done

check_alignment() {
    local file="$1" headers aligns align v min_align=999999999
    # Capture the tool's status directly: a failed command substitution in a
    # for-loop would otherwise look like an ELF with no LOAD segments.
    if ! headers="$("$TOOLCHAIN/llvm-readelf" -lW "$file")"; then
        echo "Cannot inspect ELF program headers in $file" >&2
        exit 1
    fi
    aligns="$(awk '$1 == "LOAD" { print $NF }' <<< "$headers")"
    if [ -z "$aligns" ]; then
        echo "No PT_LOAD segments found in $file" >&2
        exit 1
    fi
    for align in $aligns; do
        if [[ ! "$align" =~ ^0x[0-9a-fA-F]+$ && ! "$align" =~ ^[0-9]+$ ]]; then
            echo "Invalid PT_LOAD alignment in $file: $align" >&2
            exit 1
        fi
        v=$((align))
        if [ "$v" -lt "$min_align" ]; then
            min_align=$v
        fi
    done
    if [ "$min_align" -lt 16384 ]; then
        echo "16 KB page alignment check failed for $file (min PT_LOAD align: $min_align)" >&2
        exit 1
    fi
    echo "    16 KB alignment OK ($file, min PT_LOAD align: $min_align)"
}

build() {
    local triple="$1" clang="$2" abi="$3" cc_env="$4"
    local linker="$TOOLCHAIN/${clang}${API}-clang"
    if [ ! -x "$linker" ]; then
        echo "missing linker $linker" >&2
        exit 1
    fi
    # 64-bit ABIs must load on 16 KB-page kernels (Android 15+ devices; 16 KB
    # is also a Play requirement for apps targeting API 35+). lld in NDK r28+
    # aligns to 16 KB by default, but pass the flag explicitly so the guarantee
    # never depends on which NDK version the runner happens to have: a 4
    # KB-aligned .so fails dlopen with an UnsatisfiedLinkError, which crashed
    # the app the moment merging was enabled.
    local rustflags=""
    case "$triple" in
        aarch64-linux-android|x86_64-linux-android)
            rustflags="-C link-arg=-Wl,-z,max-page-size=16384"
            ;;
    esac
    echo "==> $triple -> $abi"
    env \
        "CARGO_TARGET_$(echo "$triple" | tr 'a-z-' 'A-Z_')_LINKER=$linker" \
        "${cc_env}_${triple//-/_}=$linker" \
        "AR_${triple//-/_}=$LLVM_AR" \
        RUSTFLAGS="$rustflags" \
        cargo build --locked --manifest-path "$MANIFEST" --release --target "$triple"

    # The native tweak binary: same toolchain, one executable per ABI.
    env \
        "CARGO_TARGET_$(echo "$triple" | tr 'a-z-' 'A-Z_')_LINKER=$linker" \
        "${cc_env}_${triple//-/_}=$linker" \
        "AR_${triple//-/_}=$LLVM_AR" \
        RUSTFLAGS="$rustflags" \
        cargo build --locked --manifest-path "$TWEAK_MANIFEST" --release --target "$triple"

    mkdir -p "$OUT/$abi"
    local lib="$OUT/$abi/libnetmerge.so"
    cp "$ROOT/rust/netmerge/target/$triple/release/libnetmerge.so" "$lib"
    # Gradle's strip cannot handle the Rust output, so strip here. Only
    # unreferenced sections go: JNI entry points stay in the dynamic table.
    if [ -x "$TOOLCHAIN/llvm-strip" ]; then
        "$TOOLCHAIN/llvm-strip" --strip-unneeded "$lib"
    fi
    # Consume the whole symbol table: grep -q can close the pipe early,
    # causing llvm-nm to fail with SIGPIPE under pipefail. Require a defined
    # function, not an unresolved reference or the startMonitor prefix.
    if ! "$TOOLCHAIN/llvm-nm" -D "$lib" 2>/dev/null | grep -E '[[:space:]][TW][[:space:]]+Java_netmerge_Native_start$' > /dev/null; then
        echo "JNI entry points missing from $lib" >&2
        exit 1
    fi
    if [ -n "$rustflags" ]; then
        # The loader maps both shared libraries and PIE executables.
        check_alignment "$lib"
    fi

    # The tweak executable masquerades as libpingtweak.so so the APK
    # packaging + nativeLibraryDir extraction picks it up. Strip, then prove
    # it is a real ELF executable (PIE binaries report Type: DYN).
    local tbin="$OUT/$abi/libpingtweak.so"
    cp "$ROOT/rust/pingtweak/target/$triple/release/pingtweak" "$tbin"
    if [ -x "$TOOLCHAIN/llvm-strip" ]; then
        "$TOOLCHAIN/llvm-strip" --strip-unneeded "$tbin"
    fi
    if ! "$TOOLCHAIN/llvm-readelf" -h "$tbin" | grep -E 'Type:[[:space:]]+(EXEC|DYN)' > /dev/null; then
        echo "$tbin is not an ELF executable" >&2
        exit 1
    fi
    if [ -n "$rustflags" ]; then
        check_alignment "$tbin"
    fi
    if "$TOOLCHAIN/llvm-nm" "$tbin" 2>/dev/null | grep ' T main$' > /dev/null; then
        echo "    pingtweak entry point OK"
    fi
}

rm -rf "$OUT"
build aarch64-linux-android aarch64-linux-android arm64-v8a CC
build armv7-linux-androideabi armv7a-linux-androideabi armeabi-v7a CC
build x86_64-linux-android x86_64-linux-android x86_64 CC

ls -l "$OUT"/*/libnetmerge.so "$OUT"/*/libpingtweak.so
