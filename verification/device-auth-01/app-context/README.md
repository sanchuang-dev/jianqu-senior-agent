# AUTH-01 physical app-context probe

2026-12-14: Android 12/API31, arm64-v8a, ALPS k69v1_64_k419. Wireless ADB attached to Windows. Shell boot_count=80, auto_time=1. Existing AuthProbe (Node jose 6.3.1 -> Nimbus 10.11.1) ran on actual board ART, all 25 checks passed, exit 0, fixtures removed.

A separately signed, self-targeting instrumentation APK cn.sanchuang.jianqu.authprobe (no HOME activity, no network permission) ran in ordinary app context. No change to installed Launcher. Actual results:
- PASS write boot=80 elapsed=2044609 pid=6266 AES-GCM AtomicFile
- force-stop only the probe package
- PASS read boot=80 elapsed=2046083 delta_ms=1474 old_pid=6266 new_pid=6309 tamper_rejected=true
- Both instrumentation codes -1; uninstall Success; Windows command exit 0.

Therefore Settings.Global.BOOT_COUNT is readable through app Context on this ROM, elapsedRealtime continued across process restart, AES-256 AndroidKeyStore and atomic authenticated persistence survived process restart; ciphertext tampering was rejected. This does not establish hardware-backed keys, rollback-resistant storage or trusted wall time across reboot. No power cycle, actual device reboot, clock change, Wi-Fi disconnection, production license, or payment performed. Unknown/different boot remains online-verification-only unless independent trusted time is proved.

## Reproduce (Windows, explicit isolated authorized device)

The sibling Java probe and manifest are test-only. Compile with javac --release 8 -cp android-35/android.jar -d out Probe.java; d8 --min-api 30 --lib android-35/android.jar --output dex out/cn/sanchuang/jianqu/authprobe/Probe.class; aapt2 link -I android-35/android.jar --manifest AndroidManifest.xml -o unsigned.apk; jar uf unsigned.apk -C dex classes.dex; zipalign -f 4 unsigned.apk aligned.apk; apksigner sign with freshly generated local test signing key (never commit it); apksigner verify. Check package is absent before installation, then adb -s explicitly-selected-device install probe.apk; adb shell am instrument -w -e phase write cn.sanchuang.jianqu.authprobe/.Probe; adb shell am force-stop cn.sanchuang.jianqu.authprobe; adb shell am instrument -w -e phase read cn.sanchuang.jianqu.authprobe/.Probe; uninstall only this test package after results. Require PASS in both instrumentation results, not merely adb exit code. Do not overwrite an existing package or install on unapproved device. For physical ART JWS test use the already documented AuthProbe fixtures, pushed to an isolated /data/local/tmp directory; remove them after invocation.

The original probe README is a historical first-round snapshot; this follow-up supersedes its missing-physical-device limitation only. Actual reboot, power loss and network recovery remain unverified.

