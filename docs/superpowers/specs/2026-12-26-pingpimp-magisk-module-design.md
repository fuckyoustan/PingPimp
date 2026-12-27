# PingPimp Magisk Module Design

## Intent

Make `module-test` the integration branch for PingPimp's standalone Magisk
architecture. The installed module owns tweak execution through one Rust
executable. The Android APK remains the remote manager and Merge VPN client.
Use AZenith as a reference for module packaging and lifecycle organization.

## Goals

- Integrate the existing standalone implementation into `module-test`.
- Ship one ARM64 executable named `PingPimp`, exposed systemlessly at
  `/system/bin/PingPimp`.
- Keep network tweak execution, persistence, boot startup, and restoration in
  the native daemon/module side.
- Keep the Android app as the authenticated remote for daemon preferences,
  status, logs, and actions, while retaining Merge VPN and its required JNI
  library in the APK.
- Package the daemon and matching manager APK together in one installable
  Magisk ZIP.
- Follow AZenith's clear module payload, lifecycle scripts, and release package
  conventions where they fit PingPimp's existing safety requirements.
- Preserve the existing PingPimp website and standalone migration behavior
  carried by the source implementation.

## Non-goals

- Copy AZenith daemon code, product features, branding, or licensing into
  PingPimp.
- Split tweak execution into multiple installed native executables.
- Move Merge VPN packet processing into the privileged daemon.
- Broaden current device compatibility beyond the existing ARM64 and Magisk
  requirements without a separate decision.
- Install the module on a device or publish a release as part of this change.
- Overwrite unrelated local modifications in the existing source worktree.

## Approaches

1. **Integrate the existing standalone implementation (recommended).** Use
   `sync/framer-motion-standalone` as the source of the remote-manager, daemon,
   module, and website implementation, and integrate it onto the `module-test`
   branch. Reconcile module packaging and scripts against AZenith's conventions
   while retaining PingPimp's own daemon protocol, restore flow, and release
   checks. This preserves the working one-binary boundary and avoids rebuilding
   the migration from the legacy app.
2. **Rebuild the module migration from `main`.** Rework the legacy application
   and root tweak implementation into a new daemon and module layout. This
   starts closer to the default branch but duplicates the standalone migration
   and creates a larger safety-sensitive port.

The first approach was selected because the current standalone source already
has a systemless module, one executable, a root-authenticated manager socket,
and a separate Merge VPN implementation.

## Existing behavior and constraints

- The current standalone tree builds `archdaemon` as the `PingPimp` executable
  and packages it under `mainfiles/system/bin/PingPimp`.
- `mainfiles/service.sh` starts the daemon after module activation and records
  supervisor startup and exit information. Other module scripts coordinate
  disable, removal, and settings restoration.
- `mainfiles/build.sh` verifies an ARM64 PIE binary, checks APK native library
  contents, and packages the binary and matching manager APK with checksums.
- The APK uses the filesystem local socket protocol to remotely control the
  root daemon. Its Merge VPN uses `libnetmerge.so` and Android VPN consent.
- The existing source worktree is on `sync/framer-motion-standalone` and has an
  uncommitted change in `archdaemon/src/ipv6.rs`. The user explicitly approved
  integrating this change. Preserve the source worktree and carry the reviewed
  diff onto `module-test` as a distinct change after integrating the committed
  standalone implementation.
- GitHub's `module-test` branch currently points to the prior `main` commit;
  integration must explicitly bring in the standalone architecture.

## Module and application shape

```text
module ZIP
├── module metadata and lifecycle scripts
├── system/bin/PingPimp       # sole tweak daemon executable
├── PingPimp.apk              # remote manager + Merge VPN
└── checksums for APK and daemon
```

The module will keep PingPimp's `mainfiles/` payload layout. Adopt AZenith's
organization principles for install metadata, boot and service lifecycle,
packaging, integrity checks, and CI artifact creation. Keep PingPimp's own
module scripts and commands wherever they implement PingPimp-specific
activation, authenticated IPC, configuration migration, backup, or restore
behavior. The executable path remains `/system/bin/PingPimp`, matching Android
systemless module conventions and current manager/daemon assumptions.

The manager may expose remote settings and tweak actions, but it will not own
or execute the privileged tweak engine. The daemon remains responsible when
the APK is stopped. Merge VPN stays in the APK and remains user-consented.

## Integration and verification

- Integrate the standalone tree onto `module-test`, reviewing conflicts by
  responsibility rather than accepting an unreviewed blanket merge.
- Preserve the source worktree's uncommitted IPv6 change and integrate it as a
  distinct commit on `module-test`; the change batches APN updates in groups of
  at most 500 IDs and verifies the 4,901-entry backup/restore regression case.
- Run Rust unit tests and ARM64 daemon build; Android manager tests, lint, and
  APK builds; module packaging tests; and relevant release workflow checks.
- Inspect the resulting ZIP to confirm exactly one `system/bin/PingPimp`, the
  matching APK and checksums, executable permissions, and expected ABI.
- Verify the APK retains Merge VPN and remote IPC while containing no legacy
  tweak engine or privileged shell fallback.
- Do not claim device boot, VPN, restore, or Magisk compatibility has been
  verified without on-device testing.
