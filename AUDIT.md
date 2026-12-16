# PingPimp audit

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
| Android services/networks | API 26–28 foreground startup called newer overloads; stop could schedule another restart; an older queued stop could discard an explicit start; removing a network reassigned the surviving network's name/cap. Guard API calls, clear the stop latch on explicit start delivery, stop by start ID, and assign stable names. | Robolectric service/network regressions and lint. |
| Shell/firewall/banner | Split shell markers produced false exit 127; firewall verification accepted missing family/profile rules; banner replacement could destroy the old image before validation. | Production Kotlin fixtures and persisted Android regressions. |
| UI | Invalid speed limits became unlimited; system filter included user apps; icon cache ignored resolution; enumeration/root retry/diagnostic state transitions were incorrect. | Kotlin extraction checks and persisted Android regressions. |
| Website | Root routing, missing icons, inaccessible carousel/mobile controls, no-JS navigation, 404 recovery, and vulnerable selector parser dependency. | 6 regression tests, 3 Chromium browser tests, production build; npm audit reports 0 vulnerabilities. |
| Traffic control | Enabling Traffic control replaced the driver's multiqueue (`mq`) or `noqueue` root qdisc on the live default interface with a single classless shaper, leaving Wi-Fi and mobile data unable to pass traffic until the toggle was turned off or the phone restarted. Driver-owned roots are now never replaced (`MQROOT`) and mark filters are attached only to the classful `prio` tree. On `mq` devices the native side probes which scheduler qdiscs the device accepts and grafts the best-ranked of at least two of them onto each hardware queue; with none or only one accepted it leaves the system default and logs an INFO skip. The root kind is read from the whole `tc qdisc show` dump, because the 2017-era iproute2 shipped on the affected ROM rejects a `root` argument. | Five Rust regressions RED then GREEN, portable suite 68/68; Kotlin `MQROOT`/`SHAPER` regressions and Android suite 39/39; lint 0 errors/69 warnings; three ABIs rebuilt, APK natives verified. |

### Traffic control connectivity regression (CI #138)

Reported symptom: with Traffic control enabled, the phone could not use Wi-Fi or
mobile data; turning the toggle off or rebooting restored both. Merge/VPN was off.

Device evidence (H854X69501234567, log pulled 2026-12-13, UTF-16LE): two
`Traffic control: kernel rejected every shaper on ccmni0` FAILED lines at
12:05:06/07, each followed by `Traffic control cleared on 0 interfaces`, then
`Network State restored`. That kernel ships no cake/fq_codel/fq/prio, so nothing
of ours was installed and the phone stayed online. The outage therefore belongs
to devices whose kernel accepts a shaper; those normally provide `sch_fq_codel`
while cake is absent, so the fallback chain reaches `tc qdisc replace ... root
handle 1: fq_codel`.

Root cause: `tc qdisc show dev wlan0 root` and `... ccmni0 root` on this Android
device return `qdisc mq 0: ...` - the driver's multiqueue root. `cmd_tc` replaced
that root with a single classless qdisc, collapsing the per-queue transmit
structure of the live default interface on vendor drivers. Because the daemon
reshapes whichever interface becomes the default route, both Wi-Fi and cellular
traffic could stall; deleting the qdisc (toggle off) or rebooting restored the
link.

Fix:

- `cmd_tc` reads the current root kind first and never replaces `mq`, `multiq`
  or `noqueue`; single-queue roots (`pfifo_fast` and the like) keep their shaper.
- On `mq` devices shaping moves one level down: every per-queue class taken from
  the dump (`parent :N` on an `mq 0:` root is addressed as `parent 0:N`) gets a
  leaf, and the `mq` root is never modified, so a refused or partial install
  cannot collapse the transmit path. The leaf scheduler is not hardcoded: the
  native side probes which of `cake`, `fq_codel`, `fq` and `sfq` the device
  accepts (one temporary leaf on the last queue, deleted immediately) and
  installs the best-ranked one that is supported when at least two options work.
  Fewer than two supported qdiscs - including none - install nothing, keep the
  kernel default, and print `MQROOT <iface>`, which Kotlin logs as INFO ("keeps
  the driver's multiqueue qdisc; shaping skipped to protect the connection").
  When a choice is installed the command prints `SHAPER <iface> <kind>` and the
  log names the selected scheduler.
- Mark filters are attached only to the classful `prio` tree; under classless
  cake/fq_codel a `flowid 1:1` filter could never classify anything.
- The root kind is read from the whole `tc qdisc show dev X` dump (`root_line`:
  the line carrying the `root` token, child queues first). `root_is_ours` and
  `cmd_tclear` use the same helper, so cleanup also works on ROMs whose `tc`
  rejects the `root` argument. `cmd_tclear` removes exactly the leaves this app
  installed (matching `fq_codel`/`fq` handles) and applies the AP name skip only
  when a root qdisc of ours has to be deleted.

Follow-up (2026-12-16): the ROM in the report ships iproute2-ss171113, which
answers `tc qdisc show dev wlan0 root` with `What is "root"?` and exit code 1.
The first version of the guard asked exactly that, so on that ROM it saw no root
and skipped nothing; `root_is_ours`/`cmd_tclear` were blind for the same reason.
The device dump confirms `qdisc mq 0: root` on `wlan0`, so the guard's decision
was right and only its query was unsupported. Both call sites now parse
`tc qdisc show dev X` and locate the root line themselves.

Follow-up (2026-12-16, mq leaves): the leaf install uses only `qdisc show`,
`qdisc replace ... parent ...` and `qdisc del ... parent ...`, none of which take
the `root` keyword that ROM's `tc` rejects. On a kernel that still refuses both
`fq_codel` and `fq`, `MQROOT` stays the logged result and nothing is changed.

Follow-up (2026-12-16, universal shaper probe): hardcoding a single leaf
scheduler made the feature useless on devices whose kernel rejects it, so the
choice is now made at runtime. `cmd_tc` probes `cake`, `fq_codel`, `fq` and
`sfq` on the last `mq` queue (add then delete one leaf, and only when the add
succeeded, so a driver's own child is never removed), ranks them in that order,
and installs the best one on every hardware queue only when at least two are
accepted. With one or zero accepted the root and its default children stay
exactly as the kernel set them. Install is a `replace`, so a toggle refresh is
idempotent, and `cmd_tclear` recognises every candidate kind when removing the
app's own leaves by handle.

Verification: root-kind parsing, root-line selection, driver-root, mq-leaf
targeting, clear-ownership, shaper ranking (>=2 threshold), argument building
and candidate leaf ownership regressions went RED (`E0425` missing helpers) then
GREEN, portable suite **68/68**; `MQROOT` and `SHAPER` Kotlin regressions plus
the full Android suite **39/39**, lint **0 errors/69 warnings**; three ABIs
rebuilt with verified LOAD alignment, all six APK native entries match the
current artifacts
(`548491c852c5f0eaa721615cfeaf771d8dbcfefa3d8785752f5ffb6f9b8806ad`), and
apksigner passes.

Limitation: no live reproduction - the only reachable device denies rtnetlink
qdisc writes even through `su` (`Cannot talk to rtnetlink: Permission denied`,
SELinux) and ships no `iw`, so the shaper cannot be installed or observed there.
The root replacement is the single invasive write the toggle performs on the live
interface, and skipping it matches the reported recovery behaviour. The mq-leaf
install could not be exercised on a device either: the leaves are standard
per-queue child qdiscs, but their acceptance on the affected vendor kernel
remains unverified, which is why a refusal falls back to the same `MQROOT` INFO
line instead of failing the toggle.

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
  Java 17. XML reports confirm **37 tests across 9 classes, 0 failures/errors/skips**,
  covering SDK 28 and 35 without SDK filtering. Robolectric 4.18.1 mishandles URL
  encoding of spaces in its Android archive path; the host-only workaround sets
  `JAVA_TOOL_OPTIONS=-Dmaven.repo.local=C:\Users\MUHAMM~1\.m2\repository`, the
  existing cache's Windows short path. No product or CI workaround was required.
- Lint reports **0 errors and 69 warnings**; successful lint does not mean a
  warning-free codebase.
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
- Exact recovery of legacy offload/scheduling originals remains unestablished;
  some existing restore operations select fixed defaults.
- Preserve current uninstall restoration scope (captured Private DNS); other
  active tweaks can remain after uninstall.
