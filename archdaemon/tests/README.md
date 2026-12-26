# Safe host verification

The complete binary targets Android/Linux and imports Linux-specific libc APIs,
so `cargo test` cannot compile it for a Windows host. `portable.rs` imports the
actual filesystem, APN, IPv6 optimization, sysctl, and interface-tweak modules;
its route fixture supplies no interface. The tests do not invoke root tweaks,
raw sockets, Android services, or firewall mutations.

From `archdaemon`, with Rust GNU for Windows on PATH:

```powershell
$env:CARGO_PKG_VERSION = (Get-Content Cargo.toml | Select-String '^version\s*=').Line.Split('"')[1]
rustc --edition 2021 --crate-name archconfig --crate-type lib ../archconfig/src/lib.rs -o "$env:TEMP/libarchconfig.rlib"
rustc --edition 2021 --test tests/portable.rs --extern "archconfig=$env:TEMP/libarchconfig.rlib" -o "$env:TEMP/pingtweak-tests.exe"
& "$env:TEMP/pingtweak-tests.exe" --test-threads=1
```

To additionally compile and exercise the real Bionic property-read branch against
the harness's C ABI fixture, Windows PowerShell 5 requires escaped inner quotes:

```powershell
rustc --edition 2021 --test tests/portable.rs --extern "archconfig=$env:TEMP/libarchconfig.rlib" --cfg 'target_os=\"android\"' -Aexplicit_builtin_cfgs_in_flags -o "$env:TEMP/pingtweak-property-tests.exe"
& "$env:TEMP/pingtweak-property-tests.exe" --test-threads=1
```

This flag only selects the property code in the host harness. It is not an
Android emulator. Actual Android compilation can be checked without an NDK
linker:

```powershell
rustup target add aarch64-linux-android
cargo check --locked --target aarch64-linux-android
```

The Android regression tests are under `manager/app/src/test/java/org/pingpimp`
and run from `manager/` with `gradlew.bat testDebugUnitTest` once the Android SDK and build dependencies are
available. Host fixtures do not prove device carrier-provider permissions,
SELinux behavior, root-manager behavior, or successful kernel writes.
