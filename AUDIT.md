# PingPimp audit

The audit below describes earlier builds. For the standalone layout, see the [module guide](mainfiles/README.md). The manager under `manager/app/` controls the daemon and runs Merge VPN. `archdaemon/` owns tuning, restoration and the activity log.

## Scope and checklist

- [x] Establish repository baseline, architecture, and available toolchains.
- [x] Audit Android services, lifecycle, permissions, UI, and persisted state.
- [x] Audit privileged tweaks, command execution, backup and restoration.
- [x] Audit native VPN engine, JNI, socket ownership, and packet handling.
- [x] Audit build, dependencies, release scripts, resources, and companion site.
- [x] Reproduce actionable findings before fixing root causes.
- [x] Add and run targeted regression checks for verified defects.
- [x] Review combined changes and document verification limits.

## Baseline

Repository starts on `main`, commit `926194b`, with a clean working tree.
The user authorized synchronization with GitHub branch `security/audit-fixes`
on 2026-12-12, after checking local and remote changes. Release publication,
deployment, Telegram delivery, and privileged changes to the audit host remain
outside scope. Remote branch `048024a` adds root backup/file protections,
release signing checks, and upstream flow limits; the combined patch preserves them.
Audit commit `59cdf5f` was integrated through ordinary merge `18e3614`.
`048024a` is an ancestor; the merge's tree equals the verified audit tree.

Host: Windows. Initially only Git, Node.js/npm, and Python were available;
Java, Android SDK, Cargo, Rust, an Android device/emulator, and WSL were not
available in the standard environment. Portable Temurin JDK 17, Android SDK
platform 37.0, build tools 36.0.0, platform tools, NDK 29.0.14206865 and Rust
1.100.1 were installed in the approved OpenCode temporary directory. JDK 21
is also available; the Android SDK 28/35 regression suite runs on JDK 17.
Generated toolchains and build outputs are not part of the patch.

Earlier USB inspection reached an authorized Android 16 / API 36 device with
arm64 and 32-bit ARM support, root, and PingPimp 12.14.0 installed. UI/status/log
inspection succeeded. Baseline values: Private DNS opportunistic, no explicit
specifier, Data Saver disabled, conntrack max 65536, TCP cubic, and IPv6 enabled
for all/default/lo. Device logs showed unavailable traffic-control qdiscs being
reported as failures. These observations concern the installed version, not the
new audit APK. On the 2026-12-13 continuation `adb devices -l` has no devices;
no new APK installation or VPN/root mutation tests had run at that point. The
device subsequently reconnected: the newly built ARM64 pingtweak executable
passed selftest, read live sysctls/properties, and rejected both an external path
and a nonexistent sysctl with exit 1, without creating either file. The current
conntrack max reads 262144; it was not changed by these checks. Both all/default
router_solicitations read -1, independently confirming the valid signed-value
case addressed by the final review fix.

## Findings and verification

### Verified local fixes

| Component | Reproduced defect and fix | Verification |
| --- | --- | --- |
| Release signing | Release/tag jobs accepted incomplete secrets and could publish an ephemeral debug signature; release jobs now reject that state. APK verification failures now stop the job. | Offline fixtures, 9 tests total; independent review. |
| Release metadata | Tag shell interpolation allowed a fixture tag to execute a marker command; tags now enter via environment and filename slashes are normalized. Large certificate output no longer corrupts metadata under pipefail. | Offline regression and baseline marker reproduction. |
| Native validation | Valid large symbol tables failed with SIGPIPE; undefined/prefix symbols and empty/failed ELF inspection could pass. Require exact defined JNI symbols, successful complete inspection, and valid LOAD alignment for both 64-bit artifacts. | Offline tool fixtures; six real NDK artifacts built, exact JNI exports and ELF alignment checked. |
| Telegram formatting | Quotes/angle brackets in a release URL could alter caption HTML. Escape attribute delimiters. | Offline payload regression; no Telegram request sent. |
| UDP forwarding | Replies had reversed addresses; unrelated peers could inject replies; empty replies were lost. Validate peers and serialize server-to-app UDP packets through a bounded channel. | Windows adapted production harness packet/socket regressions. |
| TCP lifecycle | Cancelled dials leaked scheduler reservations; read/shutdown errors did not reliably cancel the other pump. RAII reservations and cancellation-aware relay propagate failures. | Windows adapted production harness. |
| JNI/startup | Attached-thread owner lookups leaked local strings; startup did not own the detached descriptor throughout initialization. Local JNI frames and immediate native descriptor ownership cover recoverable failures. | JNI table fixture reproduced 200 leaked strings/100 lookups; Android target checks. Descriptor runtime checks require Linux/Android. |
| Scheduler/limits | Removed/replaced slots retained sockets or stale probes; rate reservations discarded debt and truncated long waits. Cancel removed/replaced slots, preserve family-gain flows, retain reservation debt, and reject non-finite limits. | Red/green scheduler and limiter regressions; family-gain fix re-reviewed 2026-12-12. |
| Root helper | Non-NUL property keys, unsafe path/value inputs, missing-node creation, malformed APN parsing/binds, failed backup gates, and loopback IPv6 propagation. Preserve remote no-follow, file ownership/mode and link checks. | 59 portable production-module Rust regressions plus Android target checks. |
| APN provider | AOSP rejects row-URI updates with a selection; the content CLI may still exit zero. Update the collection with a validated ID and data-only predicate, reject stderr failures, and verify the stored protocols before reporting success or reconnecting. | Provider boundary fixtures reproduced the refusal and silent no-op, then passed for disable and NULL-preserving restore. No live APN changes. |
| IPv6 optimization | Valid Linux router_solicitations=-1 originals were rejected. Accept -1 for router solicitation keys, validate signed 32-bit bounds and per-key ranges, and preserve durable originals. | Failing apply/restore/range regressions now pass. |
| Backup/restore | Conntrack snapshots used bare paths; signed defaults and backup-write failures were mishandled; DNS restoration omitted absent/off settings and production callers. Skip preset keys without originals, preserve durable IPv6 originals, validate stored ingress values, and surface native failures. | Production Kotlin fixtures, persisted RootTweakRegressionTest cases, and portable native regressions. |
| Traffic control | Enabling the toggle replaced the driver's multiqueue (`mq`) or `noqueue` root qdisc with one classless shaper, leaving Wi-Fi and mobile data without a transmit path until the toggle was turned off or the phone restarted. The root probe also asked `tc qdisc show ... root`, which the affected ROM's 2017 iproute2 rejects. Roots are now read from the full dump; a single-queue root may still be replaced by the verified CAKE/fq_codel/fq chain, while a driver-owned root receives **no write at all** - no replacement and no temporary probe leaf. A field report showed the link stalling after a probe that the log still described as a skip, so probing was removed and those interfaces keep the kernel default (`MQROOT`, INFO). | Portable Rust **69/69** including the zero-write mq plan regression; `MQROOT` Kotlin regression and Android suite **38/38**; lint 0 errors/70 warnings; three ABIs rebuilt with verified LOAD alignment; APK natives verified (`4183b29f42aff8ae5394d8f595e78bf85312fbb9ad904a53a0ffbf235391e428`). |
| Android services/networks | API 26–28 foreground startup called newer overloads; stop could schedule another restart; an older queued stop could discard an explicit start; removing a network reassigned the surviving network's name/cap. Guard API calls, clear the stop latch on explicit start delivery, stop by start ID, and assign stable names. | Robolectric service/network regressions and lint. |
| Shell/firewall/banner | Split shell markers produced false exit 127; firewall verification accepted missing family/profile rules; banner replacement could destroy the old image before validation. | Production Kotlin fixtures and persisted Android regressions. |
| UI | Invalid speed limits became unlimited; system filter included user apps; icon cache ignored resolution; enumeration/root retry/diagnostic state transitions were incorrect. | Kotlin extraction checks and persisted Android regressions. |
| Website | Root routing, missing icons, inaccessible carousel/mobile controls, no-JS navigation, 404 recovery, and vulnerable selector parser dependency. | 6 regression tests, 3 Chromium browser tests, production build; npm audit reports 0 vulnerabilities. |

### Latest executed checks

- Release suite rerun 2026-12-13 with MinGit Bash: **9 passed, 0 skipped**.
- Website `npm test`: **6 passed**; production build succeeded; `npm audit
  --audit-level=moderate`: **0 vulnerabilities**.
- Website Chromium browser suite: **3 passed, 0 skipped**.
- Native VPN adapted Windows harness: **32 passed** in the latest run.
  This excludes Unix TUN I/O and native startup; it is not the full Linux suite.
- Root helper portable suite after final review fixes: **59 passed, 0 ignored**. This covers selected
  production modules; it is not the complete Linux crate suite or device execution.
- The same host harness with the Android property branch selected against a C ABI
  fixture: **60 passed**, including the property-key termination regression.
- Both native crates' production sources/tests passed `cargo check --locked
  --offline --tests` for Android ARM64, ARM32 and x86_64.
- Six native artifacts were built for the debug APK. Both 64-bit ABIs have
  16 KiB PT_LOAD alignment; ARM32 has 4 KiB alignment. Each netmerge library exports
  the exact JNI start symbol once. APK entries match the rebuilt files by SHA256;
  debug APK signature verification passed.
- Android `testDebugUnitTest lintDebug assembleDebug`: **BUILD SUCCESSFUL** on
  Java 17. XML reports confirm **38 tests across 9 classes, 0 failures/errors/skips**,
  covering SDK 28 and 35 without SDK filtering. Robolectric 4.18.1 mishandles URL
  encoding of spaces in its Android archive path; the host-only workaround sets
  `JAVA_TOOL_OPTIONS=-Dmaven.repo.local=C:\Users\MUHAMM~1\.m2\repository`, the
  existing cache's Windows short path. No product or CI workaround was required.
- Lint reports **0 errors and 70 warnings**; successful lint does not mean a
  warning-free codebase.
- Traffic-control portable suite after the mq-safe port: **70 passed, 0 ignored**,
  including root-line selection, driver-root protection, mq class targeting,
  restore ownership and shaper ranking/argument regressions.
- 54 resource/manifest XML files parse; no duplicate string keys.

### Outstanding verification and limitations

- Independent integrated review found three Important defects (APN provider
  update, valid signed IPv6 original, queued service restart). Each was reproduced
  with a failing regression before its fix. No additional Minor findings were
  reported. Remote `048024a` protections are included; synchronization preserves
  that commit as an ancestor through an ordinary merge.
- The remote TCP handler limit does not bound netstack-smoltcp allocations before
  stream delivery. The dependency has no public preallocation admission/abort
  API. A hard memory bound remains unresolved; no exhaustion workload has been
  run on the user's phone.
- Family loss still replaces a scheduler slot and cancels both families because
  its cancellation token is shared; family gain preserves healthy flows.
- Some existing offload/scheduling restore operations select fixed values;
  exact recovery of every original kernel setting is not established. Uninstall
  restoration currently covers captured Private DNS, not all tweaks.
- User authorized status/logs, install/UI, VPN/handover and root tests with backup.
  The device reconnected and new native helper checks passed. Installed release
  certificate SHA256 is `7da6f80b9b51a091704c616302691f91d684f051649a8a6ec940a80d406e9f74`;
  local debug certificate is `9e5384383fa6ea07eb04ad21efdce71494ced5daab3635ad87f41b304d157d8a`.
  An in-place update requires the matching signing key. No uninstall/data wipe
  is authorized or attempted. Full audit-APK UI/VPN/handover tests remain blocked.
- Carrier provider permissions, SELinux, root-manager handling, TUN teardown,
  Wi-Fi/mobile handover, and physical UI behavior remain unverified on device.
- No release, deployment, Telegram delivery, or force push has been performed.
- Synchronization completed with an ordinary (non-force) push of
  `security/audit-fixes` from `048024a` to `9bd25bc` after GitHub sign-in.
  Remote-tracking ref, local `HEAD`, and the remote ref all resolved to the same
  commit; `048024a` remained an ancestor and the branch had no diverging commits.

### Integration decisions

- Continue in the existing checkout on a dedicated security branch to preserve
  the accumulated audit work. This provides branch separation, but no isolation
  against another process editing the same checkout.
- Track the legacy unnumbered audit plan with a manual ledger. This preserves
  evidence, with less automated task bookkeeping.
- Retain and disclose the dependency's TCP preallocation limitation; memory can
  grow before accepted handlers reach the cap.
- Retain shared-token cancellation on family loss; healthy-family flows can
  also be cancelled. Family gain preserves existing flows.
- The Traffic-control feature was landed on `main` by porting it onto the
  existing implementation from a branch cut at `origin/main`, not by merging the
  audit branch wholesale. Main's `shapable_iface`, `link_alive`/
  `verify_or_rollback` and re-apply guard remain in force for single-queue
  roots; dump-based root detection, mq-safe per-queue probing and the
  ownership-based restore were added on top. This avoids replaying audit commits
  already landed by `c3cdb08` and keeps the safety machinery that arrived after
  that merge.
- Exact recovery of legacy offload/scheduling originals remains unestablished;
  some existing restore operations select fixed defaults.
- Preserve current uninstall restoration scope (captured Private DNS); other
  active tweaks can remain after uninstall.
