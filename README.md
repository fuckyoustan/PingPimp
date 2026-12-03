<div align="center">

# PingPimp
**The Ultimate Android Network Alchemist for Gamers & Power Users.**

<a href="https://github.com/fuckyoustan/PingPimp/blob/main/LICENSE"><img src="https://img.shields.io/badge/MIT-white?style=for-the-badge&logo=andela&logoColor=white&label=License&labelColor=222" alt="License"></a>

*Stop blaming lag. It's time to take absolute control of your connection.*

---

</div>

| | |
|---|---|
| Min SDK | Android 8.0 (API 26) |
| Target SDK | Android 16 (API 36) |
| Languages | Kotlin · Go |
| License | MIT |

## Screenshots

| | | |
|:---:|:---:|:---:|
| ![Home](screenshot/1.png) | ![Tweaks](screenshot/2.png) | ![Merge](screenshot/3.png) |
| ![Apps](screenshot/4.png) | ![Settings](screenshot/5.png) | ![Info](screenshot/6.png) |

## PingPimp vs The Rest

| Feature | PingPimp | Other Modules |
| :--- | :--- | :--- |
| **Interface** | Gorgeous Material You | Terminal / Volume Keys only |
| **App Targeting** | Yes (Select specific apps to boost/isolate) | No (Applies globally, causing instability) |
| **Mechanism** | Real `iptables` & Kernel-level routing | Placebo `build.prop` edits |
| **Flexibility** | Change tweaks on the fly | Requires rebooting every time |

## Features

- Ready-to-use tweak presets and TCP tuning
- DNS control with selectable providers
- NIC / IRQ / ksoftirqd tuning
- Conntrack and traffic control (`tc`)
- Per-app firewall (block/boost)
- Adaptive engine and Smart Auto
- Combines Wi-Fi and mobile data bandwidth into a single connection

## Project Structure

```
├── app/                        # Android app (Kotlin + Compose)
│   └── src/main/java/org/pingpimp/
│       ├── merge/              # VPN service, engine, tracker, stats
│       ├── root/               # Persistent su shell & tweak scripts
│       ├── tweaks/             # Presets, DNS, kernel tuner, firewall, etc.
│       ├── ui/                 # Compose screens (Home, Tweaks, Merge, Apps, ...)
│       └── theme/              # Material 3 Expressive theme
├── golib/                      # Go engine (netmerge) → bundled via gomobile
├── scripts/build-go.sh         # Builds the AAR from golib
├── screenshot/                 # App screenshots
└── .github/workflows/build.yml # CI: builds engine + APK
```

## Community & Support
Got a question, bug report, or just want to hang out with fellow flashaholics? Join our community:

[![Telegram Channel](https://img.shields.io/badge/Telegram-Channel-2CA5E0.svg?style=for-the-badge&logo=telegram)](https://t.me/EverythingAboutArchive)
[![Telegram Group](https://img.shields.io/badge/Telegram-Group-2CA5E0.svg?style=for-the-badge&logo=telegram)](https://t.me/EverythingAboutArchiveGroup)

## Disclaimer & Credits
PingPimp messes with core Linux networking tables. While it is designed to be completely safe and reversible (just uncheck a toggle or uninstall the module), I am not responsible for thermonuclear wars, missed alarms, or you getting banned from your favorite game (though you won't, because we don't touch game files).

---
<div align="center">
  <b>If PingPimp helped you win your matches, don't forget to drop a ⭐ on this repository!</b>
</div>
