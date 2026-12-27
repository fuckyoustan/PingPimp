# Framer Motion Standalone Sync Design

## Intent

Produce a branch that keeps the `site/framer-motion` website work while using
the standalone Magisk architecture from `feat/pingtweakd-daemon`. The Android
APK remains a remote controller and Merge VPN client. Network tuning continues
inside the system daemon.

The requested source ownership is explicit:

- Website presentation comes from `site/framer-motion`.
- Magisk packaging and remote-only Android control come from
  `feat/pingtweakd-daemon`.
- Tweak behavior, daemon tuning behavior, log writing, and tweak build or
  runtime scripts follow `main` wherever the standalone layout has an
  equivalent.

## Goals

- Preserve the Framer Motion site components, dependencies, tests, and assets.
- Keep `manager/app/` free of the removed Kotlin tuning engine and root shell.
- Keep `archconfig/`, `archdaemon/`, `mainfiles/`, and the private manager IPC.
- Carry the current `main` traffic-control, network tweak, logging, and script
  behavior into the standalone daemon layout.
- Preserve the existing log export workflow, with the daemon as the durable
  source of tuning activity while the APK is stopped.
- Keep Merge VPN and `libnetmerge` working in the manager.
- Produce a branch that can build the website, APK, daemon, and one Magisk ZIP.

## Non-goals

- Restore the old `app/` root layout or the APK-owned tuning service.
- Merge the two branches with a blanket recursive merge.
- Redesign the website beyond preserving the Framer Motion branch.
- Change the approved standalone protocol, activation, backup, or restoration
  contract without a separate design decision.
- Install on a device, publish a release, or push during implementation unless
  separately requested.

## Source boundaries

| Area | Source of truth | Integration rule |
| --- | --- | --- |
| `site/` and site tests | `site/framer-motion` | Copy the complete target tree and retain its Framer Motion dependencies. |
| Android remote controller, Merge VPN, resources, Gradle manager layout | `feat/pingtweakd-daemon` | Use `manager/app/`; do not restore removed tuning/root files from `main`. |
| Magisk module files | `feat/pingtweakd-daemon` | Use `mainfiles/` and the system executable packaging contract. |
| Settings, IPC, scheduling, backup, restore orchestration | `feat/pingtweakd-daemon` | Keep the standalone daemon interfaces and authenticated manager protocol. |
| Tweak implementations and network helpers | `main` | Port behavior from `rust/pingtweak/src/` into the corresponding `archdaemon/src/` modules, preserving standalone entry points and tests. |
| Log formatting, status logging, and log lifecycle | `main` | The daemon owns `/data/adb/pingpimp/pingpimp.log`. Keep `main`'s `[yyyy-MM-dd HH:mm:ss] message | STATUS` format, `SUCCESS`/`FAILED`/`SKIP`/`INFO` statuses, and 128 KiB truncate-before-append cap. The manager fetches the daemon log over authenticated IPC when saving or sharing it. Do not silently export a stale APK-local copy when the daemon is unavailable. |
| Rust and shell build/runtime scripts | `main`, adapted to standalone paths | Keep main's behavior while making paths resolve to `archdaemon/`, `manager/`, and `mainfiles/`. |
| CI and release tests | union with explicit review | Retain checks required by both site and standalone package builds; remove obsolete old-layout assumptions. |

## Integration shape

The result will be assembled from `site/framer-motion` as the base. Standalone
manager and Magisk files will be added from `feat/pingtweakd-daemon`. Main's
tweak and script behavior will be ported by responsibility, because the old
`rust/pingtweak` crate and the new `archdaemon` crate do not have identical
entry points. The daemon's scheduling, IPC, migration, and restore layers stay
standalone-owned; only the underlying tweak operations and logging behavior
cross the boundary.

The old `TweakLog` is stored in APK-private storage, which cannot remain the
authoritative activity log when tuning continues without the APK. Its line
format, statuses, size limit, and Save/Share behavior will remain recognizable,
but the daemon will persist activity and the manager will retrieve it through a
bounded read operation on the authenticated protocol. The existing Magisk
supervisor startup log remains separate from the user-facing tweak activity
log. Automatic clearing of Android diagnostics or device logs remains out of
scope.

Shared configuration and release files will be reconciled manually. The final
tree must have one Android Gradle project under `manager/`, one daemon crate
under `archdaemon/`, one Magisk payload under `mainfiles/`, and the existing
Astro site under `site/`.

## Verification

- Rust host tests and ARM64 daemon compilation pass.
- Android manager unit tests, debug assembly, and lint pass.
- Website dependency, build, and browser tests pass for the Framer Motion tree.
- Offline release tests pass.
- The packaged ZIP contains the matching APK, `system/bin/PingPimp`, checksums,
  executable mode 0755, and 16 KiB aligned ARM64 binaries.
- The APK manifest contains Merge components and no removed tuning service.
- The daemon writes the main-compatible activity log while no APK is connected;
  authenticated manager export retrieves the complete bounded log.

## Open implementation calls

- Work will happen on an isolated synchronization branch based on
  `site/framer-motion`; the existing branches remain unchanged.
- The branch will be named `sync/framer-motion-standalone`, with the original
  branch names preserved as source references.
- When main and standalone behavior differ, the main tweak behavior wins only
  inside the tweak operation boundary. Standalone safety guards, IPC, backup,
  and restore obligations remain in force.
- The new branch will be created from `site/framer-motion` in an isolated
  worktree. Neither source branch is modified by the overlay.
