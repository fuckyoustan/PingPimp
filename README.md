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
| Target SDK | Android 17 (API 37) |
| Languages | Kotlin · Rust |
| License | MIT |

## Screenshots

| | | |
|:---:|:---:|:---:|
| ![Home](screenshot/1.png) | ![Tweaks](screenshot/2.png) | ![Merge](screenshot/3.png) |
| ![Apps](screenshot/4.png) | ![Settings](screenshot/5.png) | ![Info](screenshot/6.png) |

## PingPimp vs The Rest

| Feature | PingPimp | Other tweak apps |
| :--- | :--- | :--- |
| **Interface** | Gorgeous Material You | Terminal / cryptic sliders |
| **App Targeting** | Yes (Select specific apps to boost/isolate) | No (Applies globally, causing instability) |
| **Mechanism** | Real `iptables` & kernel-level routing | Placebo `build.prop` edits |
| **Flexibility** | Change tweaks on the fly | Requires rebooting every time |
| **Reversibility** | Vendor values are backed up and restored | Leftovers survive uninstall |

## Features

- Ready-to-use tweak presets and TCP tuning
- DNS control with selectable providers
- IPv6 disable and IPv6 optimize (NDP cache + router discovery)
- NIC / IRQ / ksoftirqd tuning
- Conntrack and traffic control (`tc`)
- Per-app firewall (block/boost)
- Adaptive engine and Smart Auto
- Combines Wi-Fi and mobile data bandwidth into a single connection
- Magisk module daemon in Rust (`/system/bin/PingPimp`): tweaks keep running when the app is closed
- At install, choose the app or a WebUI (Merge is app-only)

## Project Structure

```
├── app/                        # Android app (Kotlin + Compose)
│   └── src/main/java/org/pingpimp/
│       ├── merge/              # VPN service, engine, tracker, stats
│       ├── root/               # Persistent su shell + daemon command line
│       ├── tweaks/             # Remote control of the daemon
│       ├── ui/                 # Compose screens (Home, Tweaks, Merge, Apps, ...)
│       └── theme/              # Material 3 Expressive theme
├── rust/netmerge/              # Rust merge engine (JNI, smoltcp netstack)
├── rust/pingtweak/             # PingPimp daemon and tweak engine
├── mainfiles/                  # Magisk module: installer, boot service, WebUI, packaging
├── scripts/build-rust.sh       # Builds libnetmerge.so and the arm64 daemon
├── screenshot/                 # App screenshots
├── site/                       # Marketing site (Astro, deploys to Pages)
└── .github/workflows/          # build.yml: engine + APK · site.yml: Pages
```

## Community & Support
Got a question, bug report, or just want to hang out with fellow flashaholics? Join our community:

[![Telegram Channel](https://img.shields.io/badge/Telegram-Channel-2CA5E0.svg?style=for-the-badge&logo=telegram)](https://t.me/EverythingAboutArchive)
[![Telegram Group](https://img.shields.io/badge/Telegram-Group-2CA5E0.svg?style=for-the-badge&logo=telegram)](https://t.me/EverythingAboutArchiveGroup)

## Install

Flash `PingPimp-v<version>.zip` in Magisk, KernelSU or APatch (arm64, Android 8+). Press volume
down for the app (default after 60 seconds) or volume up for the WebUI, then reboot. Magisk has no
built-in WebUI: use KsuWebUI or WebUI X.

```sh
su -c PingPimp status
su -c PingPimp set preset game
su -c PingPimp restore
```

## Disclaimer & Credits
PingPimp messes with core Linux networking tables. It is designed to be reversible: tweaks
back up the values they change and restore them when switched off, and removing the module
restores the saved values on the next boot. I am not responsible
for thermonuclear wars, missed alarms, or you getting banned from your favorite game (though
you won't, because we don't touch game files).

---
<div align="center">
  <b>If PingPimp helped you win your matches, don't forget to drop a ⭐ on this repository!</b>
</div>
