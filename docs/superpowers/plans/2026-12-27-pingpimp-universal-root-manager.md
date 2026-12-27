# PingPimp Universal Root Manager Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the PingPimp module installable through Magisk, APatch, KernelSU, and KernelSU Next on ARM64 and ARM32 Android devices, while retaining one selected Rust daemon name and the approved v11.1 properties.

**Architecture:** Build two Rust daemon payloads and two Merge JNI libraries from the existing projects. Package both payloads in one ZIP, then let `customize.sh` select the matching payload from `ARCH`, normalize it to `system/bin/PingPimp`, and preserve the existing lifecycle checksum contract. Root-manager detection and APatch/KernelSU symlink behavior follow the supplied PingPimp v11.1 installer with `$MODPATH`-based targets.

**Tech Stack:** Rust/Cargo, Android NDK, Kotlin/Gradle Android packaging, POSIX shell, Python `unittest` release fixtures, Magisk-style module scripts.

**Spec:** `docs/superpowers/specs/2026-12-27-pingpimp-universal-root-manager-design.md`

## Global Constraints

- Supported root managers: Magisk, APatch, KernelSU, and KernelSU Next.
- Supported Android ABIs: `arm64-v8a` and `armeabi-v7a`; x86 and x86_64 remain unsupported.
- Android minimum remains API 26.
- The Rust daemon remains named `PingPimp`; the selected runtime path remains `$MODPATH/system/bin/PingPimp`.
- The module ID remains `pingtweakd`; remove the Magisk-only `minMagisk=27000` metadata floor.
- Keep the exact properties `persist.sys.radio.force_lte_ca=true` and `persist.sys.fflag.override.settings_network_and_internet_v2=true`.
- Keep existing APK checksum, lifecycle-script, restore, and package-manager installation behavior.
- APatch/KernelSU symlink destinations are `/data/adb/ap/bin/PingPimp` and `/data/adb/ksu/bin/PingPimp`, only when those directories already exist.

## Review Focus

- A module installed on `arm` must select and verify the ARM32 daemon, and the service must verify the normalized `binary.sha256`; tests: `test_customize_selects_arm_payload` and `test_customize_normalizes_selected_binary_checksum` in `release/telegram/test_release_offline.py`.
- A KernelSU Next environment must report KernelSU Next and use the KernelSU symlink directory; test: `test_customize_detects_root_manager_precedence` in `release/telegram/test_release_offline.py`.
- A ZIP must contain both native ABI libraries and both daemon payloads with no legacy tweak JNI; test: `test_dual_abi_zip` in `release/telegram/test_release_offline.py`.
- A missing or unsupported root manager/ABI must abort before payload installation; tests: `test_customize_rejects_unknown_root_manager` and `test_customize_rejects_unsupported_architecture` in `release/telegram/test_release_offline.py`.
- A stale binary from a previous architecture must not remain selected after reinstall; test: `test_customize_removes_unselected_payloads` in `release/telegram/test_release_offline.py`.

---

### Task 1: Universal Installer Selection And Properties

**Files:**
- Modify: `mainfiles/customize.sh`
- Modify: `mainfiles/module.prop`
- Create: `mainfiles/system.prop`
- Modify: `release/telegram/test_release_offline.py`

**Interfaces:**
- Consumes: Installer variables `APATCH`, `APATCH_VER`, `APATCH_VER_CODE`, `KSU`, `KSU_NEXT`, `KSU_KERNEL_VER_CODE`, `KSU_VER_CODE`, `MAGISK_VER`, `MAGISK_VER_CODE`, `ARCH`, `API`, and `$MODPATH`.
- Produces: `$MODPATH/system/bin/PingPimp` and `$MODPATH/binary.sha256` selected from `PingPimp-arm64`/`PingPimp-arm` and their matching `binary-*.sha256` files. Existing lifecycle scripts continue to read `binary.sha256`.

- [ ] **Step 1: Add failing installer fixture tests**

  Extend the existing Bash-backed `ReleaseTests` fixture so it creates both architecture payloads and matching checksums, stubs `ln`, and records `ui_print`. Add tests named `test_customize_detects_root_manager_precedence`, `test_customize_selects_arm_payload`, `test_customize_normalizes_selected_binary_checksum`, `test_customize_rejects_unknown_root_manager`, `test_customize_rejects_unsupported_architecture`, and `test_customize_removes_unselected_payloads`.

  The assertions must cover APatch precedence over KSU/Magisk, KernelSU Next reporting when `KSU_NEXT` is set, KernelSU fallback, Magisk fallback, unknown-manager abort, `arm64`/`arm` selection, stable `PingPimp` output, matching `binary.sha256`, removal of the unused payload, and rejection of `x86`.

- [ ] **Step 2: Run the installer tests and observe the expected failures**

  Run: `python -m unittest release.telegram.test_release_offline.ReleaseTests.test_customize_detects_root_manager_precedence release.telegram.test_release_offline.ReleaseTests.test_customize_selects_arm_payload release.telegram.test_release_offline.ReleaseTests.test_customize_normalizes_selected_binary_checksum release.telegram.test_release_offline.ReleaseTests.test_customize_rejects_unknown_root_manager release.telegram.test_release_offline.ReleaseTests.test_customize_rejects_unsupported_architecture release.telegram.test_release_offline.ReleaseTests.test_customize_removes_unselected_payloads`

  Expected: failures because `customize.sh` still requires Magisk 27, accepts only `arm64`, and has no architecture-specific payload selection.

- [ ] **Step 3: Implement manager and architecture selection in `mainfiles/customize.sh`**

  Detect managers in v11.1 order: non-empty `APATCH`, then non-empty `KSU` with `KSU_NEXT` deciding the display name, then non-empty `MAGISK_VER_CODE`; abort when none is set. Map `ARCH=arm64` to `PingPimp-arm64` and `ARCH=arm` to `PingPimp-arm`; abort other values. Verify the selected payload against its architecture-specific checksum, copy it to `system/bin/PingPimp`, copy that checksum to `binary.sha256`, remove both alternate payload/checksum files, and keep the existing APK/lifecycle checks and permissions. Create `/data/adb/ap/bin/PingPimp` and `/data/adb/ksu/bin/PingPimp` symlinks only for APatch or KernelSU when the destination directories already exist, targeting `$MODPATH/system/bin/PingPimp`.

- [ ] **Step 4: Add the approved system properties and remove the Magisk-only metadata floor**

  Create `mainfiles/system.prop` with exactly the two v11.1 properties. Remove `minMagisk=27000` from `mainfiles/module.prop`; retain `id=pingtweakd` and all other metadata.

- [ ] **Step 5: Run the installer tests and the existing release fixture suite**

  Run the focused tests from Step 2, then `python release/telegram/test_release_offline.py`.

  Expected: the focused installer tests pass. On an environment with Bash, the complete release fixture suite passes; on this Windows environment, Bash-dependent tests may be skipped and must be reported as skipped.

- [ ] **Step 6: Commit the installer change**

  ```bash
  git add mainfiles/customize.sh mainfiles/module.prop mainfiles/system.prop release/telegram/test_release_offline.py
  git commit -m "Support universal root manager installation"
  ```

### Task 2: Build Rust And Merge JNI For Both ARM ABIs

**Files:**
- Modify: `scripts/build-rust.sh`
- Modify: `manager/app/build.gradle.kts`
- Modify: `.github/workflows/build.yml`
- Modify: `release/telegram/test_release_offline.py`

**Interfaces:**
- Consumes: Rust manifests `archdaemon/Cargo.toml` and `rust/netmerge/Cargo.toml`, Android NDK clang targets, and Gradle `jniLibs` discovery.
- Produces: `mainfiles/system/bin/PingPimp-arm64`, `mainfiles/system/bin/PingPimp-arm`, `manager/app/src/main/jniLibs/arm64-v8a/libnetmerge.so`, and `manager/app/src/main/jniLibs/armeabi-v7a/libnetmerge.so`.

- [ ] **Step 1: Extend native build fixture expectations before changing the build script**

  Update `native_fixture` and `test_native_split` so the fixture exposes both target outputs and expects both JNI directories and both daemon payload names. Add a test named `test_native_uses_arm32_toolchain` that asserts the generated command path includes `armv7-linux-androideabi` and `armv7a-linux-androideabi26-clang`.

- [ ] **Step 2: Run the native fixture tests and observe the expected failures**

  Run: `python -m unittest release.telegram.test_release_offline.ReleaseTests.test_native_split release.telegram.test_release_offline.ReleaseTests.test_native_uses_arm32_toolchain`

  Expected: failure because the current script builds only `aarch64-linux-android` and writes only `arm64-v8a/libnetmerge.so` and `system/bin/PingPimp`.

- [ ] **Step 3: Add the ARM32 target to `scripts/build-rust.sh`**

  Build both triples with the existing `build()` function: `aarch64-linux-android` using `aarch64-linux-android26-clang` and output ABI `arm64-v8a`; `armv7-linux-androideabi` using `armv7a-linux-androideabi26-clang` and output ABI `armeabi-v7a`. Preserve the 16 KiB alignment flags/checks for the 64-bit target and keep the existing ELF/JNI inspection for both targets. Write daemon outputs to the exact architecture payload names and do not overwrite a stable `PingPimp` file during the build.

- [ ] **Step 4: Configure both Android JNI ABIs**

  Change `abiFilters` in `manager/app/build.gradle.kts` to include exactly `arm64-v8a` and `armeabi-v7a`. Add both Android targets to the Rust toolchain setup in `.github/workflows/build.yml`.

- [ ] **Step 5: Run native fixture tests and the full release fixture suite**

  Run the focused native tests, then `python release/telegram/test_release_offline.py`.

  Expected: native fixture tests pass with both ABI outputs. Existing symbol, alignment, inspection-tool, and release fixture checks remain green where Bash is available.

- [ ] **Step 6: Commit the multi-ABI build change**

  ```bash
  git add scripts/build-rust.sh manager/app/build.gradle.kts .github/workflows/build.yml release/telegram/test_release_offline.py
  git commit -m "Build PingPimp for ARM64 and ARM32"
  ```

### Task 3: Package Dual ABI Payloads And Update Documentation

**Files:**
- Modify: `mainfiles/build.sh`
- Modify: `release/telegram/test_release_offline.py`
- Modify: `README.md`
- Modify: `mainfiles/README.md`

**Interfaces:**
- Consumes: The two daemon payloads and two JNI libraries produced by Task 2, plus `mainfiles/customize.sh` selection contract from Task 1.
- Produces: A ZIP containing both architecture-specific payloads/checksums, `PingPimp.apk`, `apk.sha256`, `system.prop`, lifecycle scripts, and no legacy `libpingtweak.so` tweak engine.

- [ ] **Step 1: Add the failing dual-ABI packaging test**

  Replace the single-ABI fixture in `test_single_zip` with a test named `test_dual_abi_zip`. Generate valid synthetic ELF headers for AArch64 and ARM32, create an APK containing exactly `lib/arm64-v8a/libnetmerge.so` and `lib/armeabi-v7a/libnetmerge.so`, and assert the output archive contains both payloads, both `binary-*.sha256` files, `PingPimp.apk`, `apk.sha256`, and `system.prop`. Add rejection cases for missing ABI JNI, extra x86 JNI, and `libpingtweak.so`.

- [ ] **Step 2: Run the packaging test and observe the expected failure**

  Run: `python -m unittest release.telegram.test_release_offline.ReleaseTests.test_dual_abi_zip`

  Expected: failure because `mainfiles/build.sh` currently validates one AArch64 binary and one ARM64 JNI library.

- [ ] **Step 3: Update `mainfiles/build.sh` for both payloads and both JNI ABIs**

  Validate `PingPimp-arm64` as ELF64 AArch64 and `PingPimp-arm` as ELF32 ARM, validate the APK contains exactly the two allowed `libnetmerge.so` ABI paths and no `libpingtweak.so`, and package both payloads with their individual SHA-256 files. Include `system.prop` in the module entry list and retain executable mode `0755` for shell scripts and daemon payloads. Keep `PingPimp.apk` and `apk.sha256` unchanged.

- [ ] **Step 4: Update user-facing module documentation**

  Document Magisk/APatch/KernelSU/KernelSU Next compatibility, ARM64/ARM32 support, API 26 minimum, root-manager selection behavior, and the fact that x86/x86_64 are unsupported. Describe the two architecture payloads and the stable installed path `/system/bin/PingPimp`.

- [ ] **Step 5: Run the packaging, website, and release checks**

  Run the focused packaging test, `python release/telegram/test_release_offline.py`, `npm test` from `site/`, and `git diff --check`.

  Expected: dual-ABI packaging and website tests pass. Bash/Java/Rust checks unavailable on Windows must remain explicitly reported as environment limitations.

- [ ] **Step 6: Commit packaging and documentation**

  ```bash
  git add mainfiles/build.sh release/telegram/test_release_offline.py README.md mainfiles/README.md
  git commit -m "Package universal ARM PingPimp module"
  ```

### Task 4: Final Verification And Review

**Files:**
- Modify: none unless a verification finding requires a targeted fix.

**Interfaces:**
- Consumes: Commits from Tasks 1–3 and the approved design.
- Produces: Verified branch state and a review record that distinguishes passing checks from environment-limited checks.

- [ ] **Step 1: Inspect the complete module layout and static invariants**

  Verify `mainfiles/system.prop` has both exact properties, `module.prop` has no `minMagisk` line, `customize.sh` contains all four manager branches and both ABI branches, and no hardcoded `/data/adb/modules/PingPimp` path remains.

- [ ] **Step 2: Run the full available verification**

  Run `python release/telegram/test_release_offline.py`, `npm test` from `site/`, `git diff --check`, and the available Rust/manager checks. Run the actual ARM64/ARM32 build and Gradle packaging on CI or any environment with Android NDK, Java, Bash, and Rust Android targets.

  Expected: available tests pass; unavailable commands are documented with their exact environmental error. Do not claim an on-device install or real release ZIP without that evidence.

- [ ] **Step 3: Review the diff against the pre-feature branch**

  Review all changed files for preserved daemon protocol, lifecycle/restore behavior, checksum normalization, ABI names, symlink target safety, and absence of legacy tweak engine artifacts.

- [ ] **Step 4: Commit any targeted review fixes and re-run the affected tests**

  Each fix must have a focused regression test run before the fix and a green affected suite after the fix.

- [ ] **Step 5: Record final status**

  Report the branch/commit, tests that passed, tests skipped or blocked by the environment, the exact generated artifact checks performed, and the absence or presence of device-level validation.
