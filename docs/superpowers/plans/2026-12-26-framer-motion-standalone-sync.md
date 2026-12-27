# Framer Motion Standalone Sync Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build `sync/framer-motion-standalone` from `site/framer-motion`, retaining its full website while using the standalone Magisk manager and daemon architecture with current `main` tweak and logging behavior.

**Architecture:** Overlay the standalone project layout onto the website branch, then port only tweak operations into `archdaemon/` while preserving standalone IPC, scheduling, backup, restoration, and authentication. Persist the user-facing activity log in the daemon and expose bounded pages over the existing authenticated protocol; the APK remains a remote controller and Merge VPN client.

**Tech Stack:** Rust 2021, libc, Kotlin/Compose, Android Gradle, Android NDK, Magisk shell, Python release tests, Astro, React, Framer Motion, Node test runner, GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-26-framer-motion-standalone-sync-design.md`; preserve the standalone contract in `docs/superpowers/specs/2026-12-25-pingpimp-standalone-design.md`.

## Global Constraints

- Base the integration on `site/framer-motion`; work only on `sync/framer-motion-standalone` and leave all source branches unchanged.
- Keep the complete `site/` tree and its Framer Motion dependencies, tests, browser tests, and assets from `site/framer-motion`.
- Keep the Android project under `manager/`; it provides remote controls and Merge VPN, with no APK-owned network tuning engine or root shell.
- Keep settings, authenticated IPC, scheduling, backup, restoration, and Magisk lifecycle behavior from `feat/pingtweakd-daemon`.
- Port `main` tweak behavior only inside the corresponding daemon operations; retain standalone safety checks, including hotspot protection and restricted IPC.
- Store daemon activity at `/data/adb/pingpimp/pingpimp.log` using `[yyyy-MM-dd HH:mm:ss] message | STATUS`, statuses `SUCCESS`, `FAILED`, `SKIP`, and `INFO`, and the existing 128 KiB truncate-before-append behavior.
- Keep log export on authenticated daemon IPC. Do not return an APK-local stale log when the daemon is unavailable. Keep the Magisk supervisor startup log separate.
- Keep one ARM64 Magisk ZIP with `system/bin/PingPimp` and the matching `PingPimp.apk`; preserve executable mode 0755 and 16 KiB ELF LOAD alignment.
- Do not install on a device, publish, push, or change the approved activation, IPC authentication, backup, or restoration contract.

## Review Focus

1. Daemon unavailable during Save or Share: the manager reports failure and does not export an APK-local stale log (Task 4 test `activityLogFailsClosedWhenDaemonIsUnavailable`).
2. A 128 KiB activity log containing Unicode and JSON-special characters: all pages reconstruct the same UTF-8 text without exceeding the 65,536-byte frame limit (Tasks 3 and 4 tests `activity_log_pages_reconstruct_utf8_at_the_limit` and `activityLogUsesPinnedPages`).
3. Activity file already larger than 128 KiB: the next append truncates before writing the new formatted line, preserving the established lifecycle (Task 3 test `activity_log_truncates_before_append`).
4. Live IPv6 APN refresh with an AP active or AP state unknown: airplane mode is never cycled; with a successful `iw` probe confirming no AP, the main-compatible cycle runs only after successful changes (Task 2 tests `ipv6_active_or_unknown_ap_never_cycles` and `ipv6_known_no_ap_reattaches_after_success`).
5. Integration accidentally changes the Framer Motion site or drops one of its build/browser checks (Task 1 source comparison and Task 5 site test commands).

---

### Task 1: Compose the standalone tree on the website branch

**Files:**
- Copy from `feat/pingtweakd-daemon`: `archconfig/`, `archdaemon/`, `mainfiles/`, `manager/`, `release/telegram/`, and the standalone design spec.
- Retain from `site/framer-motion`: the entire `site/` tree, `site/package.json`, `site/package-lock.json`, and `.github/workflows/site.yml`.
- Reconcile: `.gitignore`, `scripts/build-rust.sh`, and root project paths. Retain `rust/netmerge/` from the base unless a file-level comparison proves the standalone copy identical.
- Remove obsolete root `app/`, root Gradle project files, and `rust/pingtweak/` after their standalone replacements are present under `manager/` and `archdaemon/`.
- Test: `release/telegram/test_release_offline.py` and `site/tests/`.

**Interfaces:**
- Produces one Gradle project at `manager/`, one daemon crate at `archdaemon/`, one Magisk payload at `mainfiles/`, and the unchanged Astro project at `site/`.
- The website workflow remains responsible for `site/`; Task 5 reconciles the Android/Magisk workflow and documentation.

- [ ] **Step 1: Add a failing repository-layout regression test** in `release/telegram/test_release_offline.py` named `test_standalone_layout_preserves_site_and_remote_manager`. Assert that `manager/app/build.gradle.kts`, `archdaemon/Cargo.toml`, and `mainfiles/module.prop` exist; root `app/` and `rust/pingtweak/` do not; `manager/app/src/main/java/org/pingpimp/root/` does not exist; the manager manifest still declares Merge components and no tuning service; and `site/package.json` still lists `framer-motion` and the site test scripts.
- [ ] **Step 2: Run the focused test** with `python -B release/telegram/test_release_offline.py -k standalone_layout`. Expected: FAIL because the current branch still has the old root Android/Rust layout.
- [ ] **Step 3: Overlay the standalone paths and reconcile project paths.** Copy the complete standalone manager, daemon, config, module, release, and Rust build sources from `feat/pingtweakd-daemon`; relocate only obsolete root project paths; update `.gitignore`; keep the target website tree byte-for-byte. Do not copy generated output, local SDK files, or signing material.
- [ ] **Step 4: Run the focused layout test and standalone offline release suite.** Run `python -B release/telegram/test_release_offline.py`; expected: all tests pass, including the new layout test.
- [ ] **Step 5: Verify source preservation.** Run `git diff --exit-code site/framer-motion -- site/` and `git diff --exit-code feat/pingtweakd-daemon -- rust/netmerge/`; expected: no website changes and no unreviewed Merge JNI changes.
- [ ] **Step 6: Commit** `Compose standalone manager and daemon with Framer Motion site`.

### Task 2: Port main tweak behavior into the standalone daemon

**Files:**
- Modify: `archdaemon/src/ipv6.rs`, `archdaemon/src/ipv6opt.rs`, `archdaemon/src/snap.rs`, `archdaemon/src/sys.rs`, `archdaemon/src/tweaks.rs`, and `archdaemon/src/util.rs` only where the reviewed source diff shows relevant behavior.
- Add source-module regression tests and update `archdaemon/tests/README.md` if paths or commands need adjustment; `archdaemon/tests/portable.rs` imports the same modules for the Windows-safe harness.
- Reference only: corresponding files under `main:rust/pingtweak/src/` and `main:rust/pingtweak/tests/portable.rs`.

**Interfaces:**
- Keep the daemon's current module entry points and `archconfig` settings API; do not transplant the old CLI or manager-owned execution path.
- Keep all privileged network operations inside `archdaemon`; `manager/app/` sends only feature-level configuration, apply, diagnostic, restore, and uninstall requests.

- [ ] **Step 1: Add parity and safety tests** named `ipv6_known_no_ap_reattaches_after_success`, `ipv6_active_or_unknown_ap_never_cycles`, and `airplane_restore_failure_is_reported`. Assert the successful known-no-AP sequence is `enable`, one-second pause, `disable`; an active AP or missing/failed `iw` causes no airplane-mode calls; and a failed disable is reported as a failed tweak. Retain tests for the AP-name fallback, IPv6 parsing, CPU lists, sysctls, and interface parsing already covered by `main` portable tests.
- [ ] **Step 2: Run the tests in the harness that owns them.** On Linux, run `cargo test --locked --manifest-path archdaemon/Cargo.toml`; on Windows, run the documented `rustc --test archdaemon/tests/portable.rs` harness (including the local `archconfig` rlib build). Expected before the port: the IPv6 reattach tests fail because the standalone daemon currently omits the cycle; AP-safety and existing regressions remain green.
- [ ] **Step 3: Port the reviewed `main` behavior into the existing daemon modules.** Restore the main-compatible live APN reattach only after successful APN/sysctl changes and only when `iw` positively confirms no AP. Preserve standalone API changes and safer AP handling; retain its bounded subprocess execution, unknown-AP failure, verified qdisc cleanup, and `/data/adb/pingpimp/` backup paths. Do not replace standalone policy, apply, backup, restore, protocol, or runtime code with the old CLI implementation.
- [ ] **Step 4: Run the host and ARM64 compile checks.** On Linux, run `cargo test --locked --manifest-path archdaemon/Cargo.toml`; on Windows, rerun the documented portable harness. Then run `cargo check --locked --target aarch64-linux-android --manifest-path archdaemon/Cargo.toml` with the configured NDK linker; expected: reattach and safety tests pass and the Android daemon target compiles.
- [ ] **Step 5: Commit** `Port main tweak behavior into standalone daemon`.

### Task 3: Persist daemon activity and add bounded log pages

**Files:**
- Create: `archdaemon/src/daemon/log.rs`.
- Modify: `archdaemon/src/daemon.rs`, `archdaemon/src/daemon/protocol.rs`, `archdaemon/src/daemon/runtime.rs`, and `archdaemon/tests/portable.rs`.
- Test: logger and protocol unit tests in `archdaemon/src/daemon/log.rs` and `archdaemon/src/daemon/protocol.rs`; the Windows portable harness compiles these modules through `archdaemon/src/daemon.rs`.

**Interfaces:**
- Add `ActivityStatus::{Success, Failed, Skip, Info}` with wire strings `SUCCESS`, `FAILED`, `SKIP`, and `INFO`.
- Add `ActivityLog::append(&self, message: &str, status: ActivityStatus) -> io::Result<()>` and `ActivityLog::page(&self, offset: usize, total: Option<usize>) -> io::Result<LogPage>`; `LogPage` carries `offset`, pinned `total`, `next`, and UTF-8 `text`.
- Extend the authenticated v3 protocol with `REQ <id> log {"offset":N}` for the first page and `REQ <id> log {"offset":N,"total":T}` for subsequent pages. Return `RES <id> 0 {"offset":N,"total":T,"next":M,"text":"..."}`. Limit text payload to 4 KiB before JSON escaping, align page boundaries to UTF-8 characters, and reject invalid offsets/totals.
- Derive the production file as `/data/adb/pingpimp/pingpimp.log`, adjacent to `config.json`; do not use or rename the separate Magisk supervisor log.

- [ ] **Step 1: Add failing logger and page tests.** `activity_log_uses_main_format_statuses_and_cap` asserts all four exact status names and the timestamp/message/status line shape. `activity_log_truncates_before_append` seeds a file larger than 128 KiB and asserts the next append leaves only the new line. `activity_log_pages_reconstruct_utf8_at_the_limit` writes a full-cap UTF-8 fixture containing quotes, backslashes, and multibyte characters; concatenated pages must equal the source, each response frame must remain below 65,536 bytes, and continuation must use the first page's `total`.
- [ ] **Step 2: Run the focused Rust tests** and confirm they fail because `ActivityLog` and `log` IPC do not yet exist.
- [ ] **Step 3: Implement the file-backed logger and read-only `log` protocol command.** Preserve the existing in-memory status ring for live status if still consumed, but make the file the durable export source. Record daemon apply outcomes and request outcomes with the matching status; do not let a log-write failure undo an already-applied network operation.
- [ ] **Step 4: Run Cargo tests on Linux or the documented portable harness on Windows.** Verify complete multi-page reconstruction at the cap, UTF-8 boundaries, invalid range rejection, file truncation behavior, and the unchanged authenticated handshake and status protocol.
- [ ] **Step 5: Commit** `Persist bounded daemon activity log`.

### Task 4: Export the daemon log from the Android manager

**Files:**
- Modify: `manager/app/src/main/java/org/pingpimp/ipc/RemoteController.kt`, `manager/app/src/main/java/org/pingpimp/MainViewModel.kt`, and `manager/app/src/main/java/org/pingpimp/tweaks/SettingsStore.kt` as needed to remove the local activity-log authority.
- Modify or delete: `manager/app/src/main/java/org/pingpimp/tweaks/TweakLog.kt`.
- Modify: `manager/app/src/test/java/org/pingpimp/ipc/RemoteControllerTest.kt` and `DaemonProtocolTest.kt`.

**Interfaces:**
- Add `suspend fun RemoteController.activityLog(): String`, which requests and validates every `log` page until `next == total`; reject mismatched totals, non-advancing offsets, malformed fields, or daemon errors.
- Save and Share keep their existing UI affordances but obtain text from `activityLog()`. Any IPC failure is surfaced to the caller; no APK-private log is used as a fallback.
- Remove manager-side duplication of daemon `logs`, `failed`, and `skipped` events into an exported local log. Keep remote status and failure UI behavior.

- [ ] **Step 1: Add failing manager tests.** `activityLogUsesPinnedPages` returns two fake pages and asserts exact concatenated text and offsets; also assert mismatched total and non-advancing `next` fail. `activityLogFailsClosedWhenDaemonIsUnavailable` asserts the export throws/returns failure and never reads a pre-seeded legacy `filesDir/pingpimp.log`.
- [ ] **Step 2: Run** `manager/gradlew -p manager testDebugUnitTest --tests org.pingpimp.ipc.RemoteControllerTest`; expected: the new API is missing and the legacy export path is still local.
- [ ] **Step 3: Implement paged retrieval and connect Save/Share to it.** Keep request sizes and page validation aligned with Task 3. Remove or retire `TweakLog` and its local event writes once every export path uses the daemon response; do not change Merge behavior or preference persistence.
- [ ] **Step 4: Run** `manager/gradlew -p manager testDebugUnitTest`; expected: all manager tests pass, including remote reconnect, paused edit, Merge offline, failed restore, and the new log export cases.
- [ ] **Step 5: Commit** `Export daemon activity log through authenticated IPC`.

### Task 5: Reconcile build, release, and final verification

**Files:**
- Modify as needed: `.github/workflows/build.yml`, `.github/workflows/site.yml`, `mainfiles/build.sh`, `release/telegram/test_release_offline.py`, `README.md`, `AUDIT.md`, and `mainfiles/README.md`.
- Verify: `site/`, `manager/`, `archconfig/`, `archdaemon/`, `mainfiles/`, and `rust/netmerge/`.

**Interfaces:**
- `scripts/build-rust.sh` builds `libnetmerge.so` for the manager and `PingPimp` for `mainfiles/system/bin/`; it must not place a tweak binary in APK `jniLibs`.
- `mainfiles/build.sh <signed-apk> <output-dir>` creates one version-matched ZIP with the manager APK, daemon binary, and checksums.

- [ ] **Step 1: Extend offline release tests** to assert APK-native contents contain `libnetmerge.so` but no `libpingtweak.so`, the ZIP carries `system/bin/PingPimp` at mode 0755 and the exact APK/binary checksums, and module, manager, and daemon versions match. Keep existing installer-failure, boot-without-APK, and module-only restoration cases.
- [ ] **Step 2: Run** `python -B release/telegram/test_release_offline.py`; expected: all offline packaging and lifecycle tests pass.
- [ ] **Step 3: Reconcile workflows and docs.** Build workflow tests Rust, manager, release scripts, and packages standalone paths; site workflow retains target site build/browser checks. Remove old-root path assumptions and describe the daemon-owned log/export and remote-only APK. Keep release publishing and device actions untriggered by this task.
- [ ] **Step 4: Run full verification.** On Linux, run `cargo test --locked --manifest-path rust/netmerge/Cargo.toml` and `cargo test --locked --manifest-path archdaemon/Cargo.toml`; on Windows, run the documented `archdaemon/tests/portable.rs` harness and the Android-target compile check with NDK linker configuration. Run `manager/gradlew -p manager test lintDebug assembleDebug`, then `npm ci`, `npm test`, and `npm run test:browser` from `site/`, and `python -B release/telegram/test_release_offline.py`. Build the ARM64 daemon and JNI library with the configured NDK, assemble a debug ZIP, and inspect ZIP contents, APK signature, checksums, executable mode, and 16 KiB ELF alignment.
- [ ] **Step 5: Run structural checks.** Confirm the manifest retains Merge components and contains no removed tuning service; there is no `manager/app/src/main/java/org/pingpimp/root/`; `manager/app/src/main/jniLibs/` contains only `libnetmerge.so`; the daemon log is written when the manager is disconnected; all pages export the complete capped log; `git diff --check` passes; and `site/` remains identical to `site/framer-motion`.
- [ ] **Step 6: Commit** `Verify synchronized website and standalone release layout`.

## Final Verification

- [ ] Re-run affected Rust, manager, site, and offline release tests after any review fix; report host-only, compile-only, and browser/device results separately.
- [ ] Inspect the final diff for source ownership violations, obsolete old-layout references, accidental `rust/netmerge/` changes, and any generated artifacts or local signing/SDK files.
- [ ] Keep the branch local. Do not install the APK/module on a device, publish a release, or push the branch.
