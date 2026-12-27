# PingPimp Module-Test Integration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Integrate the standalone PingPimp Magisk module and approved IPv6 batching change into the GitHub `module-test` branch.

**Architecture:** Start from the existing `module-test` ref in a separate worktree, merge the committed standalone implementation from `sync/framer-motion-standalone`, then apply the source worktree's approved uncommitted `archdaemon/src/ipv6.rs` diff as its own commit. Preserve the manager APK + Merge VPN boundary and the single daemon at `/system/bin/PingPimp`; push the verified result to `origin/module-test`.

**Tech Stack:** Git worktrees and merge, Rust/Cargo, Kotlin/Gradle, Python module and release checks, Android ARM64 build tools.

**Spec:** `docs/superpowers/specs/2026-12-26-pingpimp-magisk-module-design.md`

## Global Constraints

- The installed tweak executable is one ARM64 binary named `PingPimp`, exposed at `/system/bin/PingPimp`.
- Keep the Android APK as remote manager and Merge VPN client, using authenticated local socket IPC; privileged tweak execution stays in the daemon.
- Package the matching manager APK and daemon in one Magisk ZIP, following PingPimp's module and restore behavior.
- Preserve PingPimp-specific protocol, backup, restore, and website behavior; use AZenith only for suitable module packaging and lifecycle conventions.
- Integrate the approved IPv6 APN update batching change and its 4,901-entry regression test.
- Keep the existing `sync/framer-motion-standalone` worktree and unrelated local changes intact.
- Do not claim on-device Magisk, boot, VPN, or restore validation without a device test.

## Review Focus

- APN IDs with mixed protocol and roaming-protocol values must remain grouped by update values; pin with the IPv6 bounded-batch regression test.
- More than 500 APNs must split into bounded provider operations and restore every entry; pin with `large_apn_backup_roundtrips_in_bounded_batches` using 4,901 entries and no more than 32 calls.
- Duplicate IDs in backup input must remain rejected before an update; verify `backup_rows` retains its duplicate-ID guard while reviewing the imported optimization.
- Daemon and manager protocol must stay aligned after integration; pin with `cargo test --locked --manifest-path archdaemon/Cargo.toml` and manager `testDebugUnitTest`.
- The ZIP must contain one executable at `system/bin/PingPimp`, the matching APK and checksums, and no legacy tweak shared library; pin with the module builder's ELF/APK checks and archive inspection.

---

### Task 1: Preserve and integrate standalone implementation

**Files:**
- Create worktree: `C:/Users/muhammad navis/AppData/Local/Temp/opencode/PingPimp-module-test` at `module-test`.
- Merge source: `sync/framer-motion-standalone` into the `module-test` worktree.
- Add: `docs/superpowers/specs/2026-12-26-pingpimp-magisk-module-design.md` and this plan to the target branch.
- Verify changed paths across `.github/workflows/`, `archconfig/`, `archdaemon/`, `manager/`, `mainfiles/`, `rust/netmerge/`, `scripts/`, `site/`, and release scripts.

**Interfaces:**
- Consumes: committed source ref `sync/framer-motion-standalone` at `5ef8c13a92154b9a09953454bf6ad23fd393afca` and base `module-test` at `e1749adec35ee230bb4ad33c45623adb8037ddc4`.
- Produces: local `module-test` with the complete committed standalone tree, including `archdaemon` binary target `PingPimp`, manager IPC, Merge VPN, and `mainfiles` payload. Leave the source worktree's dirty IPv6 file unchanged during this task.

- [ ] **Step 1: Create a separate worktree for `module-test`**

Run: `git worktree add "C:/Users/muhammad navis/AppData/Local/Temp/opencode/PingPimp-module-test" module-test`.
Expected: the new worktree checks out local branch `module-test`; the existing source worktree remains on `sync/framer-motion-standalone` with its IPv6 diff intact.

- [ ] **Step 2: Merge the committed standalone implementation**

Run in the target worktree: `git merge --no-ff sync/framer-motion-standalone`.
Resolve any conflicts by reviewing each affected file's responsibility and preserving both target-branch history and approved standalone behavior. Do not stage or copy the source worktree's uncommitted `ipv6.rs` change during this merge.
Expected: merge commit contains the committed daemon, APK, module, website, and release implementation; `git status --short` contains no unresolved paths.

- [ ] **Step 3: Inspect the integration delta**

Run: `git diff --check module-test^1..HEAD` and inspect `git diff --stat module-test^1..HEAD` plus the `mainfiles/`, `manager/`, `archdaemon/`, and `.github/workflows/` diffs.
Expected: no whitespace errors; package path remains `mainfiles/system/bin/PingPimp`; no second installed tweak executable is introduced; APK retains `lib/arm64-v8a/libnetmerge.so`.

- [ ] **Step 4: Verify portable Rust and manager tests**

Run: `cargo test --manifest-path archconfig/Cargo.toml`; `cargo test --locked --manifest-path archdaemon/Cargo.toml`; `cargo test --locked --manifest-path rust/netmerge/Cargo.toml`; and `./gradlew -p manager --no-daemon testDebugUnitTest` (use `manager/gradlew.bat` on Windows).
Expected: each command exits 0. Record any environment/toolchain limitation precisely and continue with independent checks.

### Task 2: Carry the approved IPv6 batching change

**Files:**
- Modify: `archdaemon/src/ipv6.rs`

**Interfaces:**
- Consumes: integrated `archdaemon` Rust implementation and the approved source-worktree diff.
- Produces: bounded APN update/readback batches of at most 500 IDs, duplicate backup ID detection with `BTreeSet`, and `large_apn_backup_roundtrips_in_bounded_batches` exercising 4,901 APNs and at most 32 simulated provider calls.

- [ ] **Step 1: Capture and verify the approved source diff**

Run from the source worktree: `git diff --binary -- archdaemon/src/ipv6.rs` and save the output outside the target worktree; record its hash and confirm it includes only `archdaemon/src/ipv6.rs`.
Expected: a recoverable patch exists; source worktree status and source file remain unchanged.

- [ ] **Step 2: Apply the diff to the integrated target**

Run in the target worktree: apply the saved patch with `git apply --check`, then `git apply`.
Expected: only target `archdaemon/src/ipv6.rs` is modified; inspect the diff to confirm grouped updates/readbacks, max-500 ID batches, duplicate-ID check, and the 4,901-entry regression test.

- [ ] **Step 3: Run the focused IPv6 regression test**

Run: `cargo test --locked --manifest-path archdaemon/Cargo.toml large_apn_backup_roundtrips_in_bounded_batches`.
Expected: the test passes; it covers every restored entry and at most 32 provider calls. Confirm duplicate backup IDs remain rejected in `backup_rows` during the full daemon test run.

- [ ] **Step 4: Run the full daemon suite and commit IPv6 change**

Run: `cargo test --locked --manifest-path archdaemon/Cargo.toml`; then `git diff --check -- archdaemon/src/ipv6.rs`.
Expected: daemon tests pass and no whitespace errors. Commit only `archdaemon/src/ipv6.rs` with a message describing bounded APN batching and restore coverage.

### Task 3: Verify distributable module and publish branch

**Files:**
- Verify: `mainfiles/build.sh`, `mainfiles/module.prop`, `mainfiles/system/bin/PingPimp`, manager APK, workflow and release scripts.
- No further product edits unless a failing verification identifies a concrete defect.

**Interfaces:**
- Consumes: the two integration commits from Tasks 1 and 2.
- Produces: a locally verified Magisk ZIP and pushed `origin/module-test` ref.

- [ ] **Step 1: Run offline release and module checks**

Run: `python3 release/telegram/test_release_offline.py`; build manager with `./gradlew -p manager --no-daemon test lintDebug assembleDebug assembleRelease`; build Rust with `bash scripts/build-rust.sh` in an Android NDK environment; run `sh mainfiles/build.sh <release-apk> <output-dir>`; and `unzip -t <generated-zip>`.
Expected: checks exit 0; archive contains one `system/bin/PingPimp` with executable mode, `PingPimp.apk`, `apk.sha256`, and `binary.sha256`; APK contains `lib/arm64-v8a/libnetmerge.so` and no `libpingtweak.so`.

- [ ] **Step 2: Review target branch requirements and status**

Run: `git diff --check e1749adec35ee230bb4ad33c45623adb8037ddc4..HEAD`, `git status --short`, and inspect the integration commits plus generated ZIP entries.
Expected: no uncommitted product changes, no whitespace errors, and all specified module contents and tests are accounted for.

- [ ] **Step 3: Push to GitHub `module-test`**

Run: `git push origin module-test` from the target worktree.
Expected: remote `origin/module-test` points to the verified integration commit; do not create a release or install it on-device.
