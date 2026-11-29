# PingPimp (app)

Root network tuner with Wi-Fi + mobile data merging. Kotlin, Jetpack Compose, Material 3 Expressive.

- Tweaks run through a persistent `su` shell (`root/SuShell`). No Magisk module needed.
- Presets, TCP, DNS, NIC/IRQ/ksoftirqd, conntrack, traffic control, per-app block/boost, adaptive engine, Smart Auto.
- Merging comes from net-merge (VPN + Go engine, MIT). It replaces the old root-based Dual Network.

## Build

1. `./scripts/build-go.sh` (needs Go, gomobile, Android NDK) writes `app/libs/netmerge.aar`.
2. `./gradlew assembleDebug`

Or push to GitHub and let `.github/workflows/build.yml` do both.

See `LICENSE-net-merge` for the net-merge license.
