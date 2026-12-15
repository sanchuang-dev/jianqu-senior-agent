# DEVICE-AUTH-01 evidence (2026-12-14)

Issue #99 / BCM #61. Test only. No production app or server changes. This is an evidence snapshot, not the wire specification. The authoritative device contract remains BCM docs/DEVICE-API-V1.md and will be revised by BCM #65.

## Observed

- Windows PC-20260104NIFC, Node v22.23.3, JDK 17.0.20.1-lite, Android SDK build-tools 35.0.0.
- Remote dev b70edfc3353b8b9e5e86feb15d0d5266bd864c49. Local Git fetch timed out, so the isolated probe does not rely on the stale local checkout or change production source.
- ADB listed only emulator-5556 and emulator-5558, both API 30 x86_64. Shell boot_count 7 and 1 respectively; auto_time 1; /proc/uptime returned positive monotonic readings. This is shell observation, not proof of ordinary app access or OEM persistence.
- Node jose 6.3.1 generated 17 ephemeral ES256/negative vectors. Nimbus JOSE+JWT 10.11.1 verified 17 signature/claims cases and 8 synthetic time cases on Windows JVM, exit 0. Same 25 checks on emulator-5558 API 30 ART using d8 and app_process, exit 0; temporary device files removed. DEX 672008 bytes for probe+library (not production APK delta).
- Positive verification, tampered payload, wrong key/kid/type/algorithm/issuer/audience/device/installation/environment, expired/overlong/beyond lease/future-issued/stale revision and embedded key rejected as expected. Synthetic checks: valid after 75s, near expiry, exact expiry, short lease limit, different/unknown boot, elapsed regression and >24h.
- No app install, no real payment/lease, no production clock change or reboot, no Device Owner mutation.

## Recommendation for #65

Use standard compact ES256 JWS with pinned issuer/audience/type/algorithm and trusted public keys selected by kid. No untrusted embedded JWK or remote key URL. Keep private signing keys in BCM only. Node jose and Android Nimbus are tested candidates; pin versions and confirm dependency/security/size review before introducing runtime dependencies. Probe claims are deliberately synthetic, not a new protocol.

Use one verified fresh response to anchor server-issued validity to request-start elapsedRealtime; conservatively deduct request duration. Persist authenticated grant + boot identity + original monotonic anchor + revision/freshness atomically and bind to credential generation, device, installation and environment/origin. Never re-anchor a cached grant or accept a late/older response as a new time source. A signature alone does not prevent replay. For a fresh anchor require an authenticated live request and response correlation, nonregressing server time and monotonic revision; define key rotation and denial/revocation persistence in BCM contract. Do not accept token-provided trust roots. Effective deadline is no later than min(24h from issue, lease end). NumericDate seconds vs existing milliseconds must be explicit and conservative; production must reject malformed/overflow/fractional or inconsistent values.

Same boot: elapsedRealtime includes sleep, persists across process death, ignores wall clock adjustment. Different/unknown boot or regressed monotonic clock: require online verification unless actual reliable cross-boot time proven. BOOT_COUNT is available since API 24 but target app readability, OEM persistence and tamper boundaries remain unverified. SystemClock.currentNetworkTimeClock is API 33+, not a solution for API 30/31 and not guaranteed available offline. Keystore protects keys, not a trusted cross-boot clock. Don't claim offline reboot always works. Network failure does not itself invalidate a still-valid grant. Existing APP-OPS short-lived commit permits remain independent.

References: https://developer.android.com/reference/android/os/SystemClock ; https://developer.android.com/reference/android/provider/Settings.Global#BOOT_COUNT ; https://www.rfc-editor.org/rfc/rfc7515 ; https://www.rfc-editor.org/rfc/rfc8725 ; https://github.com/panva/jose ; https://connect2id.com/products/nimbus-jose-jwt/download .

## Reproduce

Run from this directory in Windows PowerShell: `./run.ps1` (JVM only), or `./run.ps1 -Emulator emulator-5558` after confirming emulator is an isolated test target. Script fetches exact dependencies into a temporary directory, checks Maven jar hash, uses npm lock, generates test keys in memory, then cleans temporary artifacts. No physical device is selected automatically. Test scope is JOSE and synthetic time rules, not a production implementation.

## Outstanding

Physical ARM OEM board not visible to Windows ADB. Real app process restart, atomic persistence, actual elapsedRealtime/BOOT_COUNT app-context access, Keystore operation and isolated reboot/power-loss/clock-change/network recovery have NOT been verified by this probe. No Gradle app build or product acceptance. Run target-device validation before accepting #99. The probe's test policy is not production-ready; no product authorization code was changed.

## Physical board connection follow-up (2026-12-14)

Maintainer enabled Android DC. Read-only Termux session on ALPS k69v1_64_k419, Android 12/API 31, arm64-v8a, kernel 4.19.191, security patch 2025-03-05, user/release-keys build. DC is a normal untrusted app, not adb shell/root. Android settings shell commands for boot_count and auto_time failed with user-management permission denial (including explicit user 0), and /proc/uptime was denied. These failures do not establish whether Settings.Global.getInt through a regular app Context works. Windows ADB and local Termux ADB have no connected physical target; Windows sees only the two emulators. An isolated LAN transfer of the test-only dex and public fixtures could not connect; no target signature result is claimed. Actual app-context time/Keystore/persistence/restart verification remains pending an authorized ADB connection or installation of an isolated probe. No production data, application, clock, boot or permission changes were performed.
