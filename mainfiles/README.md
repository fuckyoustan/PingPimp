# PingPimp 12.15.1

Android 8 or later, ARM64 (`arm64-v8a`) or ARM32 (`armeabi-v7a`). The module
works with Magisk, APatch, KernelSU, and KernelSU Next. The internal ID
`pingtweakd` allows an existing module to update in place. x86 and x86_64 are
not supported.

## Install or update

1. Select `PingPimp-12.15.1.zip` in your root manager's module installer. The ZIP contains both ARM payloads; `customize.sh` selects the matching one and exposes it as `/system/bin/PingPimp`. It also asks Android to install or update the manager once.
2. Reboot. If Android could not install the manager, extract `PingPimp.apk` from that ZIP and install it manually. If the signing keys differ, obtain a compatible build. Uninstalling the old app or clearing its data can destroy the only copy of your original settings.
3. **On upgrade, open the updated app once before deleting it.** Wait for the daemon to connect and check the Tweaks tab for errors. The app transfers old backups before it enables writes. Preferences already in the daemon take priority. If you see **Import previous settings**, choose it to copy your previous app preferences.
4. A new installation starts paused. Edit settings and select **Apply now**. Enable **Apply tweaks at boot** to resume automatically after reboot. Turning that option off leaves the current session running.

The root manager exposes `/system/bin/PingPimp` systemlessly. APatch and
KernelSU-compatible installations also receive a symlink when the manager's
binary directory exists. The boot service runs the selected executable and
retries a failed launch up to three times. The manager uses a private
filesystem socket. Its installed APK must match `apk.sha256` from the same
ZIP. Rebuilding or signing it again requires a new module. The module adds no
SELinux permissions.

## Diagnostics

- If the manager is offline, check the supervisor startup log at `/data/adb/pingtweakd/daemon.log` and run `/system/bin/PingPimp --version`.
- The daemon writes tuning activity to `/data/adb/pingpimp/pingpimp.log` even while the app is stopped. Entries use `[yyyy-MM-dd HH:mm:ss] message | STATUS` with `SUCCESS`, `FAILED`, `SKIP` or `INFO`. Once the file exceeds 128 KiB, the next entry starts a new log.
- Save and Share in Settings fetch a snapshot over the authenticated connection in UTF-8 pages of at most 4 KiB. A failed transfer cancels the export. Reconnect and retry to get a new snapshot.

## Restore or remove

- Removing just the Android app stops Merge. The daemon retains its configuration in `/data/adb/pingpimp/config.json`.
- To remove both components, turn off the hotspot, then use **Settings > Uninstall** in PingPimp. Merge must stop and restoration must succeed before removal. Reboot to finish.
- Removing just the module in Magisk leaves the manager installed. A private copy of the executable restores settings when Android services are ready. If restoration fails, check `/data/adb/pingpimp/restore.log`, resolve the reported condition and reboot. Preserve the state directory and restore hook until success. Disabling the module only prevents startup on the next boot; persistent settings can remain.

## Build from the repository root

Use Linux, Python 3, the Android SDK and NDK, JDK 17 or later and the Rust
`aarch64-linux-android` and `armv7-linux-androideabi` targets. Set
`ANDROID_NDK_HOME` and configure signing as in `.github/workflows/build.yml`
for a release. A debug key cannot update an app signed with a release key.

```sh
bash scripts/build-rust.sh
./manager/gradlew -p manager test lintDebug assembleDebug
dir=manager/app/build/outputs/apk/debug
apksigner verify "$dir/app-debug.apk"
sh mainfiles/build.sh "$dir/app-debug.apk" "$dir"
```

## Device checks before release

| Scenario | Expected result |
| --- | --- |
| Clean install and reboot | One `PingPimp daemon` process, no changes before activation. Check the PID against `/data/adb/pingpimp/daemon.pid`. |
| Upgrade with existing settings | Previous choices survive. Original DNS, TCP, APN and sysctl values survive a reconnect and restore. |
| Wrong signing key or unavailable package manager | Installer gives manual instructions. Existing data remains. Daemon still starts. |
| No APK at boot, force-stop or APK-only removal | Configured tweaks continue. Reinstalling the matching APK restores remote access. |
| SELinux enforcing | Check the private socket connection, rejected mismatched APK, diagnostics and device logs for denials. |
| Pause, edit, reconnect and apply | With automatic activation off, reboot pauses tuning. Only Apply now resumes it. |
| Smart Auto and Merge | Exercise foreground changes, screen off, Wi-Fi and cellular transitions. Merge can start with the daemon offline and VPN consent granted. |
| Hotspot active during restore | Deferred APN work retains backups. Turn off hotspot and retry. |
| Module-only removal | After reboot, check restoration and verify Merge still works. Failed restores retry on a later boot. |
| Full removal | Compare original values after reboot. Check that the app, module, daemon and successful restore hook are gone. |
