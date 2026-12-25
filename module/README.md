# PingPimp Daemon 12.15.0

Requires Android 8 or later on arm64-v8a and Magisk 27 or later. 32-bit devices and x86 are unsupported.

1. Install the APK. In Magisk, open **Modules → Install from storage** and select the ZIP from the same build.
2. Reboot and unlock the device. Open PingPimp to connect and sync settings. Repeat both installs and reboot when updating.
3. To undo tweaks and remove the app, use the uninstall action in PingPimp. Reboot to complete module removal. Removing just the module from Magisk also attempts to restore settings. Failed restores retain the backup under `/data/adb/pingpimp`.

For a local build, run `bash scripts/build-rust.sh`, build the APK with Gradle, then run `sh module/build.sh app/build/outputs/apk/release/app-release.apk` with Python 3. The ZIP contains the daemon and SHA-256 of the exact APK. Re-signing or rebuilding the APK requires a new ZIP.

If disconnected, check `/data/adb/pingtweakd/daemon.log` and `/data/adb/pingtweakd/bin/pingtweakd --version` as root. The app creates `files/pingpimp.sock` under its private data directory. Check `files/pingpimp.log` for tweak errors. If the APK was missing during boot, install the matching APK and reboot. No SELinux rules are enabled by this module.
