# Standalone PingPimp Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship one Magisk ZIP containing `system/bin/PingPimp` and `PingPimp.apk`, with all network tuning owned by Rust and only remote controls and Merge VPN in Android.

**Architecture:** `archconfig` owns validated settings and policy data. `archdaemon` owns the schedule, observations, state transitions, privileged actions and restoration. `manager/` talks to the running daemon over authenticated local IPC and `mainfiles/` supplies the module lifecycle.

**Tech Stack:** Rust 2021, libc, Android NDK, Kotlin/Compose, Gradle, Magisk shell, Python zipfile, GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-25-pingpimp-standalone-design.md` (approved on `feat/pingtweakd-daemon`, design commit `2d18d0e`).

## Global Constraints

- ARM64 `arm64-v8a`, Android API 26+, Magisk 27+, ELF LOAD alignment ≥ 16384. Use `PingPimp` exactly for executable, process and display name. Keep module ID `pingtweakd`, package `org.pingpimp`, existing signing configuration, user data and `rust/netmerge/`.
- Proposed patch version `12.15.1` / `12151` for both components. One signed manager APK per ZIP. No new external Rust crate beyond `libc`. Keep CLI verbs local, private filesystem IPC and UID/package/APK checks. No `su`, broad SELinux changes or direct system partition writes.
- Persist under `/data/adb/pingpimp/`; preserve previous backups and bounded log `/data/adb/pingtweakd/daemon.log`. No device installs, publishing, merge or push. Stage only task paths, leave unrelated files intact. Work inline with one fresh branch review at the end.
- Paths below are repo-relative after task 1. `K` = `manager/app/src/main/java/org/pingpimp`, `J` = `manager/app/src/test/java/org/pingpimp`. Run `cargo test --locked --manifest-path archdaemon/Cargo.toml` on Linux. On Windows run the portable test harness with updated paths plus `cargo test --locked --target aarch64-linux-android --manifest-path archdaemon/Cargo.toml --no-run`; report Unix execution separately. Run Gradle from `manager/`.

## Review Focus

1. A signature mismatch or unavailable package manager leaves the existing APK intact and the module bootable without an APK (T6).
2. A migrated daemon already has preferences but only the old app holds original DNS/TCP values. Replay after a lost reply must preserve the originals (T2, T5).
3. With auto-apply off, reconnecting or editing preferences must not activate tweaks. Explicit apply activates all saved settings for this boot (T2, T4, T5).
4. No remote, stalled IPC, a rejected APK or force-stop must not stall scheduled work or trigger restoration (T4).
5. Hotspot-active or partial restore must leave recoverable data and prevent premature removal; module-only removal must leave Merge usable (T3, T5, T6).

---

### Task 1: Move sources and separate the ARM64 executable

**Files:** `rust/pingtweak/` → `archdaemon/`, `module/` → `mainfiles/`, `app/`, `gradle/`, `gradlew`, `gradlew.bat`, `gradle.properties`, `settings.gradle.kts`, `build.gradle.kts` → `manager/`. Edit `.gitignore`, `scripts/build-rust.sh`, `archdaemon/{Cargo.toml,src/main.rs,src/daemon/runtime.rs}`, `manager/app/build.gradle.kts`, `mainfiles/module.prop`, `release/telegram/test_release_offline.py`.

**Interfaces:** Consumes the existing two NDK outputs. Produces `mainfiles/system/bin/PingPimp` and `manager/app/src/main/jniLibs/arm64-v8a/libnetmerge.so` as ignored build outputs.

- [ ] Write `test_native_split`: `assert daemon.name == 'PingPimp'`, `assert daemon.is_file()`, `assert sorted(p.name for p in jni.glob('*.so')) == ['libnetmerge.so']` using the existing fake NDK fixture. Retain alignment and JNI symbol cases.
- [ ] Run `python -B release/telegram/test_release_offline.py -k native`; expect missing split output.
- [ ] Move tracked paths only. Set `[[bin]] name = "PingPimp"`, `PR_SET_NAME`, help/version, module display and versions. Keep existing target checks. Exclude stale `**/libpingtweak.so` even in incremental Gradle builds. Resolve paths from the script location and preserve local SDK/signing paths outside Git.
- [ ] Repeat native tests and run `bash scripts/build-rust.sh` with the NDK; expect split ARM64 artifacts and passing validation. Check the renamed Cargo test target.
- [ ] Commit `Separate PingPimp system executable from manager JNI` by the listed paths.

### Task 2: Define authoritative settings, activation and migration

**Files:** Create `archconfig/{Cargo.toml,src/lib.rs,src/presets.rs,src/migration.rs}`, edit `archdaemon/{Cargo.toml,Cargo.lock,src/daemon.rs,tests/portable.rs}`, add `archdaemon/src/daemon/backup.rs`. Reference `K/tweaks/{Model,PresetTable,SettingsStore,KernelTuner,DnsController}.kt` before removing any Kotlin policy.

**Interfaces:** `archconfig::Settings`, `Settings::from_legacy(&Object) -> io::Result<Self>`, `Settings::patch(&mut self, &Object) -> io::Result<()>`, `presets::row(&str) -> Option<&'static [&'static str]>`, `Activation::boot(&Settings) -> Activation`, `Activation::apply_now(&mut self)`, `backup::import(path: &Path, originals: &Object) -> io::Result<()>`. Move existing JSON value/parser types into the local library and keep the portable harness able to compile it.

- [ ] Add `legacy_and_defaults`, `boot_paused`, `originals_survive_replay`: `assert!(!fresh.has_preferences)`, `assert_eq!(row("browsing"), row("social"))`, `assert!(!paused.active)` after edits, `assert!(paused.active)` after apply, `assert_eq!(twice, once)` after reimporting DNS/TCP/sysctl originals with existing settings. Test all seven preset rows and invalid keys/paths.
- [ ] Run config and daemon tests before implementation; expect missing schema and migration behavior.
- [ ] Port all table values and Wi-Fi flags to Rust. Preserve the eight toggle keys, unset vs false, DNS per network, TCP, IPv6, isolated/boosted packages, Smart Auto and `res`. Ignore APK-supplied preset rows. Persist validated preferences, explicit user-configured marker and schema version atomically. Distinguish default-only legacy files. Treat `res` as next-boot policy; preserve explicit activation across process restarts within the same boot using boot ID. New installs do no writes to network settings before user activation.
- [ ] Import validated pre-migration originals separately from preferences, even with prior daemon settings. Keep first snapshots, source provenance, APN migration and retry journal. Use an established earlier original over a later snapshot of the tweaked value. Preserve ambiguous conflicts, expose them, block destructive cleanup. Confirm import only after fsync. Never convert arbitrary remote strings into paths or commands.
- [ ] Run `cargo test --manifest-path archconfig/Cargo.toml` and daemon tests; expect all cases green. Commit `Own settings and original backups in Rust`.

### Task 3: Run all network decisions in Rust

**Files:** `archdaemon/src/daemon/{runtime,policy,observe,apply}.rs`, `archdaemon/src/daemon.rs`, `archdaemon/tests/portable.rs`. Use `K/tweaks/{AppClassifier,AdaptiveEngine,TweakEngine,NetworkProbe,KernelTuner,DnsController,AppFirewall}.kt` and `J/tweaks/{RootTweakRegressionTest,AppFirewallTest}.kt` as parity references.

**Interfaces:** `observe::sample() -> Observation`, `Policy::step(&mut self, now_ms: u64, settings: &Settings, observation: &Observation) -> Vec<Action>`, `apply::reconcile(path: &Path, actions: &[Action]) -> Report`. `Report` carries applied, skipped and failed feature IDs plus fields from `EngineStatus`.

- [ ] Add deterministic time/observation tests `smart_auto_parity`, `all_toggles_reconcile`, `restore_deferred`: `assert_eq!(confirmed, "download")` at 1_250_000 B/s after 5 s; `assert_ne!(streaming, "download")`; `assert_eq!(removed_uid_rules, old_minus_new)`; `assert!(pending.contains_key("ipv6"))` on `APACTIVE`. Pin partial writes, all off transitions, app rule changes, unavailable probes, screen-off, VPN and hotspot protection.
- [ ] Run daemon tests; expect missing policy or failing transitions.
- [ ] Port classification priority, 90 s throughput window and reset, 625_000 B/s exit, 30 s foreground probe, 60 s calm cap, 300 s idle safety probe and firewall refresh. Use Android package metadata and validated name hints locally. Retain network health, traffic shaping, MTU, TCP selection, Wi-Fi, DNS, IPv6, app rules and per-feature restore via the existing Rust modules. Skip unsafe changes on unknown signals. Diff desired against applied state, undo obsolete rules and retry failures without overwriting originals.
- [ ] Run daemon tests including prior regression coverage; expect green. Commit `Move Smart Auto and network reconciliation to Rust`.

### Task 4: Decouple scheduling from the private IPC session

**Files:** `archdaemon/src/{ipc,daemon}.rs`, `archdaemon/src/daemon/{runtime,protocol}.rs`, `archdaemon/tests/portable.rs`, `J/ipc/DaemonProtocolTest.kt` shared protocol cases implemented in T5.

**Interfaces:** `protocol::dispatch(line: &str, state: &mut State) -> String`. `HELLO 3 <version> <caps-json>` both ways. Keep `REQ`, `RES`, `EVT state`, 65,536-byte frame cap and 5 s event cadence. Allow only `ping`, `status`, `config {"set":{...}}`, `import {"originals":{...}}`, `apply`, `diagnostic`, `restore`, `uninstall`. Status includes preferences, configured/active flags, applied revision, feature failures, migration state, runtime metrics and bounded logs.

- [ ] Test `ticks_without_manager`, `slow_peer_does_not_pause_ticks`, `remote_is_feature_only`, `paused_reconnect`: `assert_eq!(ticks_with_stalled_peer, ticks_without_peer)`, `assert!(hello_v2.is_err())`, `assert_eq!(raw_exit, 127)`, `assert!(!state.active)` after status and config when paused. Test UID/hash mismatch, malformed JSON and dropped sockets with no state changes.
- [ ] Run daemon tests to observe current v2 and tuning handoff failures.
- [ ] Replace the lease and wait-for-app loop with one scheduled state owner plus bounded IPC I/O on a separate thread. Remote authentication gates IPC alone. Time-bound system probes and avoid holding the state lock across slow reads. Serialize mutations, report pending work, preserve CLI verbs locally, remove arbitrary low-level requests. Drain operations and restore before marking complete removal; keep recovery possible on failure.
- [ ] Run portable, Linux socketpair where available and Android compile tests; expect passing results or explicit device-only limits. Commit `Keep daemon scheduling independent of remote IPC`.

### Task 5: Turn Android into a remote and retain Merge

**Files:** `K/{PingPimpApp,MainActivity,MainViewModel}.kt`, `K/ipc/{DaemonClient,RemoteController}.kt`, `K/tweaks/{DaemonConfig,Model,SettingsStore,TweakLog,Ipv6Check}.kt`, `K/merge/MergeVpnService.kt`, `K/ui/{HomeScreen,SettingsScreen,TweaksScreen}.kt`, `manager/app/src/main/{AndroidManifest.xml,res/values*/strings.xml}`, `J/ipc/{DaemonProtocolTest,RemoteControllerTest}.kt`, `J/tweaks/{RootTweakRegressionTest,AppFirewallTest,TweakServiceTest}.kt`.

**Interfaces:** `RemoteController.refresh()`, `update(set: JSONObject)`, `applyNow()` are suspending methods over `DaemonClient.request`; expose state through `StateFlow`. Preserve UI-facing models and Merge JNI contracts.

- [ ] Add `reconnectReadsBeforeWrites`, `migrationWaitsForAck`, `offlineMergeStillStarts`, `pausedEditRequiresApply`, `failedRestoreStopsRemoval`: `assertEquals(listOf("status"), freshRequests)`, `assertFalse(importedBeforeAck)`, `assertFalse(paused.active)`, `assertFalse("uninstall" in failedCommands)`. Check v3 framing, stale events, retries, diagnostic timeout and legacy DNS/TCP imports.
- [ ] Run `./gradlew :app:testDebugUnitTest`; expect failure against current v2 and local tuning.
- [ ] Map remote state to UI. Before enabling remote writes on first authenticated upgrade, import `sysctl_backup.txt` (fallback `sc_done` and per-key values), `tcp_backup.txt` (fallback `tcp_original`), saved `dns_original_*`, `ct_*`, `scan_always`, `wifi_verbose`, `netstats_enabled` and `saver_original_*`. Offer separate preference import only for an unconfigured daemon. Send user edits only, surface failed/pending changes. Keep display settings local. Use bounded diagnostics for `softap`, IPv6 checks and available TCP. Stop Merge and await successful restoration before full removal.
- [ ] Delete `K/root/{NativeTweak,Scripts}.kt`, `K/tweaks/{TweakService,TweakEngine,AdaptiveEngine,AppClassifier,AppFirewall,DnsController,KernelTuner,NetworkProbe,PresetTable}.kt` and tweak-only manifest entries once equivalent tests pass in Rust. Retain Merge receiver, notifications and VPN access. Replace old service controls with “Terapkan tweak saat boot” and “Terapkan sekarang”, localize offline, import and removal messages in all eight locales; keep legacy regression assertions in the owning suite.
- [ ] Run `./gradlew :app:test :app:assembleDebug :app:lintDebug`; require green tests, no lint errors, no tweak service in manifest and no `libpingtweak.so` in APK. Commit `Use the manager for remote controls and Merge VPN`.

### Task 6: Install and release a single ZIP

**Files:** `mainfiles/{build,customize,service,action,post-fs-data,uninstall,restore}.sh`, `mainfiles/{module.prop,README.md,sepolicy.rule}`, `.github/workflows/build.yml`, `release/telegram/{common,config,post}.sh`, `release/telegram/test_release_offline.py`, `README.md`.

**Interfaces:** `sh mainfiles/build.sh <signed-apk> <output-dir>` packages the T1 executable and T5 APK as `PingPimp-12.15.1.zip` directly from final bytes. Run `"$MODDIR/system/bin/PingPimp" daemon` and use a private copy of that same executable for deferred restoration.

- [ ] Add `test_single_zip`, `test_manager_install_failure_is_nonfatal`, `test_boot_without_apk`, `test_module_only_restore`: `assert z.read('PingPimp.apk') == apk.read_bytes()`, `assert 'system/bin/PingPimp' in z.namelist()`, `assert 'uninstall' not in pm_calls`, `assert len(sent_documents) == 1`. Use temporary sandbox paths and stub Android utilities; cover wrong signature, unavailable PM, invalid checksums, wrong ABI, boot retry limit and failed restore retention.
- [ ] Run `python -B release/telegram/test_release_offline.py`; expect failures on paired output and APK-dependent startup.
- [ ] Package `apk.sha256` and `binary.sha256`, verify both hashes and modes. Install APK once via non-destructive `pm install -r`, reporting manual extraction on failure. Keep executable root-owned 0755. Add manager launch action, bounded restart and logging, and update deferred removal with the new path. Retain previous module ID, backup locations and no permissive rules. Update CI paths, signature checks, single ZIP release/Telegram delivery and user migration instructions. Warn upgrading users to open the new APK once before deleting it to transfer application-only backups.
- [ ] Run offline suite, `sh -n` per module script and `bash -n` for build/Telegram scripts. Build debug ZIP; check archive integrity, metadata, 16 KiB alignment, APK signature, exact hash, name, executable and ABI. Commit `Package the standalone Magisk module and manager together`.

## Final verification

- [ ] Re-run all Rust, manager and offline release checks on the final tree. Compare `rust/netmerge/` to `2d18d0e`, check `git diff --check`, inspect actual ZIP and list any unexecuted device checks. Do not report compile-only tests as executed.
- [ ] Request one fresh whole-branch review from `2d18d0e`, address important findings with failing regression cases before fixes, rerun affected suites and packaging. Keep the feature branch local.
- [ ] Record the user-run Magisk matrix in `mainfiles/README.md`: clean install, upgrade, stale signature, boot without manager, singleton, SELinux, pause/apply, force-stop, APK-only removal, Merge during tuning, hotspot-deferred restoration and full removal.
