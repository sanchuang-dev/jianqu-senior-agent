# DEVICE-AUTH-03 verification — 2026-12-14

Issue #100, parent BCM #61. Same cross-repository feature branch feat/device-auth-01. BCM signing contract at a4e4fc30981529ed13797707220eb0211fd5c60e. No promotion or production deployment.

## Windows build and tests

- JDK 17.0.20.1, Gradle 9.3.1, Android SDK 35. First build of the final key configuration failed because the Gradle Java extension shadowed qualified package names. Fixed via explicit Kotlin imports.
- Standard application ID build: :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleLocalDevelopment :app:assembleLocalDevelopmentAndroidTest, exit 0. Debug lint 0 errors, 12 warnings; no lint suppression added.
- After additional short-lease/cache tests and process-restoration instrumentation, Debug JVM tests and isolated DEV build + instrumentation APK succeeded. Total Debug JVM tests: 84, zero failures/errors (see locally generated XML).
- Python build-contract suite 7/7. Full Python discovery on Windows cannot load the pre-existing Linux-only fcntl dependency in test_proto_channel.py; Linux CI remains required. No tests disabled.
- TEST/PROD candidates require matching environment origin and P-256 public keys; PR build remains quality-only. No real keys configured.

## Actual Android emulator behavior

Windows ADB emulator-5558, API 30 x86_64. Built with temporary localDevelopment suffix .auth03check solely to avoid overwriting existing packages; the source Gradle file was restored. No production app or physical device modified.

- ADMISSION_DEVICE_PASS: instrumented real provider/Handler, test-only ES256 fixture, real Keystore/AtomicFile; single-flight, no grant before response, resume restores grant, stale response ignored, NOT_RENTED, short expiry, credential replacement, disabled/revoked, 429 persistence, actual 60s poll and unanswered request past 75s preserves valid grant, real reserved-domain HTTPS failure. Exit 0.
- ADMISSION_NETWORK_PASS: real emulator network toggles and callbacks, signed isolated fixture; loss preserves HOME eligibility, stale response ignored, restore automatically refreshes, timeout retains grant, credible non-rental result blocks HOME. Initial network switches restored. Exit 0.
- LEASE_PERSISTENCE_PASS phase=leaseWrite pid=17626; force-stop only test package; LEASE_PERSISTENCE_PASS phase=leaseRead pid=17676. Real encrypted persisted signed record and unchanged original elapsedRealtime deadline restored in new process, failed transport retains HOME, simulated different boot denied, invalidation removes record. Both test packages uninstalled. Exit 0.
- These are actual Android lifecycle/transport tests with a test-only signer and isolated random identities, not a visual HOME acceptance or a live end-to-end BCM test.

## Remaining for joint acceptance

Live BCM HTTP/HTTPS -> Android signed grant, actual paid TEST device lifecycle and APP-OPS behavior, real key provisioning/rotation and production ingress/promotion are not yet verified by AUTH-03. BCM #65 has independent HTTP/SQLite signing tests; AUTH-01 has ARM64 JWS and Keystore evidence. AUTH-04 must verify the combined product flow, 429/5xx and credible revocation on the target device without modifying production payment/identity. Maintainer declined power-cut testing; unknown/different boot requires online validation, not an offline guarantee. No reboot, physical network interruption or production APK replacement was performed here.

Reproduce with standard local build (isolated development application ID if existing app present). Run IdentityInstrumentation with random 32 lowercase hex runId, phase admission and admissionNetwork on an isolated emulator; for leaseWrite and leaseRead use the same runId with force-stop of the isolated app between phases. Require explicit PASS marker and instrumentation success, not adb exit status alone. Never run network switching against a physical remote-only device.
