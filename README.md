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

## Website
The landing page lives in [`site/`](site/), built with [Astro](https://astro.build) from the v2 design
(Material 3 Expressive, light/dark, zero client framework, fully static output). It deploys
automatically to GitHub Pages whenever `site/**` or `screenshot/**` changes
([workflow](.github/workflows/site.yml)).

**Live:** <https://fuckyoustan.github.io/PingPimp/>

Preview locally: `cd site && npm install && npm run dev`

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
├── rust/netmerge/              # Rust merge engine (JNI, smoltcp netstack)
├── scripts/build-rust.sh       # Builds the .so files for every ABI
├── screenshot/                 # App screenshots
├── site/                       # Marketing site (Astro, deploys to Pages)
└── .github/workflows/          # build.yml: engine + APK · site.yml: Pages
```

## Community & Support
Got a question, bug report, or just want to hang out with fellow flashaholics? Join our community:

[![Telegram Channel](https://img.shields.io/badge/Telegram-Channel-2CA5E0.svg?style=for-the-badge&logo=telegram)](https://t.me/EverythingAboutArchive)
[![Telegram Group](https://img.shields.io/badge/Telegram-Group-2CA5E0.svg?style=for-the-badge&logo=telegram)](https://t.me/EverythingAboutArchiveGroup)

## Disclaimer & Credits
PingPimp messes with core Linux networking tables. It is designed to be reversible: tweaks
back up the values they change and restore them when switched off, and uninstalling the app
removes everything except sysctl values already restored on the way out. I am not responsible
for thermonuclear wars, missed alarms, or you getting banned from your favorite game (though
you won't, because we don't touch game files).

---
<div align="center">
  <b>If PingPimp helped you win your matches, don't forget to drop a ⭐ on this repository!</b>
</div>
