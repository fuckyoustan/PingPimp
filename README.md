<div align="center">

# PingPimp
**A Magisk network tuning module with an Android remote and Merge VPN.**

<a href="https://github.com/fuckyoustan/PingPimp/blob/main/LICENSE"><img src="https://img.shields.io/badge/MIT-white?style=for-the-badge&logo=andela&logoColor=white&label=License&labelColor=222" alt="License"></a>

---

</div>

| | |
|---|---|
| Min SDK | Android 8.0 (API 26) |
| Module | Magisk, APatch, KernelSU, KernelSU Next; arm64-v8a and armeabi-v7a |
| Target SDK | Android 17 (API 37) |
| Languages | Kotlin · Rust |
| License | MIT |

## Screenshots

| | | |
|:---:|:---:|:---:|
| ![Home](screenshot/1.png) | ![Tweaks](screenshot/2.png) | ![Merge](screenshot/3.png) |
| ![Apps](screenshot/4.png) | ![Settings](screenshot/5.png) | ![Info](screenshot/6.png) |

## Installation and upgrades

Install `PingPimp-12.15.1.zip` in Magisk, APatch, KernelSU, or KernelSU Next and reboot. The installer selects the ARM64 or ARM32 Rust daemon for the device and exposes it as `/system/bin/PingPimp`. The ZIP includes a normal Android app, `PingPimp.apk`. If the installer could not update the app, extract it from the same ZIP and install it manually. Keep your existing data and use a build signed by the same key.

**Upgrading? Open the new app once and let it connect before removing it.** This transfers original network settings that may exist only in the old app's private storage. A fresh install starts paused. Choose **Apply now** for this boot and **Apply tweaks at boot** to start automatically on future boots.

The Rust daemon runs independently of the app. Merge requires the app and Android VPN consent. See the [module guide](mainfiles/README.md) for builds, diagnostics, removal and device checks.

To export tuning activity, connect the manager and use **Settings > Save log** or **Share log**. The daemon keeps recording while the manager is closed. If the connection fails, reconnect and retry the export.

## Features

- Ready-to-use tweak presets and TCP tuning
- DNS control with selectable providers
- IPv6 disable and IPv6 optimize (NDP cache + router discovery)
- NIC / IRQ / ksoftirqd tuning
- Conntrack and traffic control (`tc`)
- Per-app firewall (block/boost)
- Adaptive engine and Smart Auto
- Combines Wi-Fi and mobile data bandwidth into a single connection
- Full Rust tweak engine - no shell-script fallback, one native binary

## Project Structure

```
├── manager/app/                # Android app (Kotlin + Compose)
│   └── src/main/java/org/pingpimp/
│       ├── merge/              # VPN service, engine, tracker, stats
│       ├── ipc/                # Authenticated remote, protocol v3
│       ├── tweaks/             # Display models and legacy preferences
│       ├── ui/                 # Compose screens (Home, Tweaks, Merge, Apps, ...)
│       └── theme/              # Material 3 Expressive theme
├── rust/netmerge/              # Rust merge engine (JNI, smoltcp netstack)
├── archconfig/                 # Settings, migrations and presets
├── archdaemon/                 # Rust policy, probes, tweak execution and restore
├── mainfiles/                  # Root-manager lifecycle and system/bin/PingPimp
├── scripts/build-rust.sh       # ARM64/ARM32 executables and Merge JNI libraries
├── screenshot/                 # App screenshots
├── site/                       # Astro, React and Framer Motion website
└── .github/workflows/          # build.yml: Magisk ZIP · site.yml: Pages
```

## Community & Support
Got a question, bug report, or just want to hang out with fellow flashaholics? Join our community:

[![Telegram Channel](https://img.shields.io/badge/Telegram-Channel-2CA5E0.svg?style=for-the-badge&logo=telegram)](https://t.me/EverythingAboutArchive)
[![Telegram Group](https://img.shields.io/badge/Telegram-Group-2CA5E0.svg?style=for-the-badge&logo=telegram)](https://t.me/EverythingAboutArchiveGroup)

## Removal

Removing the app through Android leaves the module and its settings in place. To restore settings and remove both components, use **Settings > Uninstall** inside PingPimp and reboot. Removing the module in Magisk keeps Merge available and schedules restoration after Android starts. If restoration fails, keep `/data/adb/pingpimp` intact for the next boot.

---
<div align="center">
  <b>If PingPimp helped you win your matches, don't forget to drop a ⭐ on this repository!</b>
</div>
