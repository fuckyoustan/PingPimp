# PingPimp Universal Root Manager Design

## Intent

Make the current PingPimp Magisk-style module installable through Magisk,
APatch, KernelSU, and KernelSU Next. The KernelSU Next installation currently
stops before payload validation because `customize.sh` requires
`MAGISK_VER_CODE >= 27000`.

## Goals

- Detect and report the active root manager using the installer variables used
  by the supplied PingPimp v11.1 ZIP.
- Remove the Magisk-only version gate while preserving the actual platform
  requirements: ARM64 or ARM32 and Android API 26 or later.
- Ship both Android ARM payloads in one ZIP. Select the matching daemon during
  installation and expose it at `$MODPATH/system/bin/PingPimp`. The ZIP
  payload names are `system/bin/PingPimp-arm64` and `system/bin/PingPimp-arm`,
  with `binary-arm64.sha256` and `binary-arm.sha256` checksums.
- Build the manager APK with both `arm64-v8a` and `armeabi-v7a` Merge JNI
  libraries.
- Keep the existing binary/APK SHA-256 checks, lifecycle-script checks,
  permissions, and APK installation behavior.
- Configure APatch and KernelSU-compatible binary paths using the current
  module path instead of assuming a module directory named `PingPimp`.
- Add the two properties from v11.1 to `mainfiles/system.prop`:

  ```properties
  persist.sys.radio.force_lte_ca=true
  persist.sys.fflag.override.settings_network_and_internet_v2=true
  ```

- Keep one selected daemon at `system/bin/PingPimp` at runtime and the module
  ID `pingtweakd`.
- Keep the Rust implementation and daemon protocol for both Android ARM
  targets.

## Non-goals

- Supporting x86/x86_64 devices or Android versions below API 26.
- Replacing the current daemon, APK, checksum, restore, or lifecycle design.
- Copying the v11.1 webroot, legacy service, or hardcoded module path.
- Claiming that all device-specific APatch/KernelSU mount behavior has been
  validated without installation on those devices.

## Approach

The installer will use the v11.1 information and root-manager detection style,
with compatibility decisions adapted to the current module:

1. Identify APatch, KernelSU/KernelSU Next, or Magisk from installer variables
   and print a readable manager/version summary. Match the supplied v11.1
   precedence: non-empty `APATCH` first; then non-empty `KSU`, with non-empty
   `KSU_NEXT` reported as KernelSU Next; then non-empty `MAGISK_VER_CODE`.
   KernelSU Next uses the KernelSU manager paths.
2. Accept a recognized manager without requiring `MAGISK_VER_CODE` for APatch
   or KernelSU. If manager variables are missing, abort with a clear
   unsupported-root-manager message. If multiple variables are set, use the
   v11.1 precedence and print the selected manager rather than guessing from
   device properties.
3. Continue to reject unsupported architecture/API values and missing or
   mismatched payloads. `arm64` selects the AArch64 payload and `arm` selects
   the ARM32 payload; x86 variants abort with a clear message.
4. Copy the selected payload to `$MODPATH/system/bin/PingPimp`, verify its
   architecture-specific checksum, and normalize the selected checksum to
   `binary.sha256`. Existing `service.sh`, `restore.sh`, and uninstall paths
   therefore keep their current checksum contract.
5. For APatch and KernelSU, create the manager-specific symlink only when its
   destination directory exists. Following the supplied v11.1 ZIP, use
   `/data/adb/ap/bin/PingPimp` and `/data/adb/ksu/bin/PingPimp`; both point to
   `$MODPATH/system/bin/PingPimp`, so the target follows the installed module
   ID. KernelSU Next shares `/data/adb/ksu/bin`.
6. Preserve the existing module lifecycle scripts and package-manager APK
   installation path.

## Files

- Modify `mainfiles/customize.sh` for root-manager detection, installer
  output, architecture-specific payload selection, portable symlink setup, and
  compatible validation.
- Modify `mainfiles/module.prop` to remove the Magisk-only `minMagisk` floor.
- Modify `scripts/build-rust.sh` to build the Rust daemon and Merge JNI for
  `aarch64-linux-android`/`arm64-v8a` and `armv7-linux-androideabi`/
  `armeabi-v7a`.
- Modify `manager/app/build.gradle.kts` to package both ARM JNI ABIs.
- Modify `mainfiles/build.sh` and release tests to validate both APK JNI
  libraries and both architecture-specific daemon payloads.
- Update CI and module documentation for the two supported ARM ABIs.
- Create `mainfiles/system.prop` with the two approved v11.1 properties.
- Add shell/static packaging checks that exercise all four manager branches,
  both architecture branches, unsupported platform rejection, portable
  `$MODPATH` usage, architecture-specific checksums, and the exact system
  property values.

The authoritative installer reference is the user-supplied `PingPimp v11.1.zip`.
Its root-manager variables, precedence, and APatch/KernelSU destination paths
are adapted above; its hardcoded `/data/adb/modules/PingPimp` target, legacy
service, and webroot are deliberately excluded.

## Verification

- Run the new installer/static tests for all four manager branches, ARM64 and
  ARM32 selection, unsupported ABI rejection, and the API guard.
- Run the existing website test suite.
- Run `git diff --check`.
- Inspect the generated module layout and confirm both daemon payloads,
  `system.prop`, and both APK JNI libraries are packaged.
- Confirm the selected runtime binary is always exposed as
  `system/bin/PingPimp` with executable permissions and a matching checksum.
- Report device-level installation validation separately; the available
  Windows environment cannot perform it.
