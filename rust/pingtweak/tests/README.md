# Safe host verification

The complete binary targets Android/Linux and imports Linux-specific libc APIs,
so `cargo test` cannot compile it for a Windows host. `portable.rs` imports the
actual filesystem, APN, IPv6 optimization, sysctl, and interface-tweak modules;
its route fixture supplies no interface. The tests do not invoke root tweaks,
raw sockets, Android services, or firewall mutations.

From `rust/pingtweak`, with Rust GNU for Windows on PATH:

```powershell
rustc --edition 2021 --test tests/portable.rs -o "$env:TEMP/pingtweak-tests.exe"
& "$env:TEMP/pingtweak-tests.exe" --test-threads=1
```

To additionally compile and exercise the real Bionic property-read branch against
the harness's C ABI fixture, Windows PowerShell 5 requires escaped inner quotes:

```powershell
rustc --edition 2021 --test tests/portable.rs --cfg 'target_os=\"android\"' -Aexplicit_builtin_cfgs_in_flags -o "$env:TEMP/pingtweak-property-tests.exe"
& "$env:TEMP/pingtweak-property-tests.exe" --test-threads=1
```

This flag only selects the property code in the host harness. It is not an
Android emulator. Actual Android compilation can be checked without an NDK
linker:

```powershell
rustup target add aarch64-linux-android armv7-linux-androideabi
cargo check --target aarch64-linux-android
cargo check --target armv7-linux-androideabi
```

The Android regression tests are under `app/src/test/java/org/pingpimp/root`
and `app/src/test/java/org/pingpimp/tweaks`, and run with
`gradlew.bat testDebugUnitTest` once the Android SDK and build dependencies are
available. Host fixtures do not prove device carrier-provider permissions,
SELinux behavior, root-manager behavior, or successful kernel writes.
