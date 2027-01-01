# DeskBoxNT 0.2.0 Phase 2

This is the Android shell and Windows-image provisioning milestone. It does not contain `libntcore.so` and cannot run or display Windows yet.

## Implemented

- Rootless Android 12+ ARM64 application.
- Kotlin and Jetpack Compose onboarding without Material3.
- Microsoft ESD direct download with HTTP Range resume, durable checkpoints, remote validators and foreground notification controls.
- Local ESD import through Android SAF.
- Exact 6,439,436,127-byte image length and pinned SHA-256 verification.
- Real wimlib 1.14.5 NDK integration for WIM inspection, full resource verification, Professional-edition selection and extraction.
- Atomic staging-generation activation and process-death recovery.
- Cancellation, timeout and metered-network handling.
- GPL, wimlib, Apache and Android NDK notices inside the APK.
- Dependency locks, dependency checksums, pinned Gradle distribution and commit-pinned GitHub Actions.

## Important requirements

- Approximately 35 GiB free storage for this catalogued image.
- The Windows download is 6,439,436,127 bytes.
- Microsoft Windows licensing terms apply. No activation or licensing bypass is included.
- The current Microsoft ESD endpoint is HTTP. DeskBoxNT allows cleartext only for that Microsoft hostname and requires the exact pinned SHA-256 before extraction.

## Verification

- Signed APK size: 1,964,319 bytes (1.87 MiB)
- APK SHA-256: `23e07cc3ca5d1bae10a2662bf6da84e301a663fcd8fee99bd30df0892367f945`
- Signing-certificate SHA-256: `ab16a1e5412e1c6aaff06a3f29c452bf8c3a1050f2efbb6221b785506d402517`
- Package: `io.deskboxnt`
- Version: `0.2.0-phase2` (`versionCode 2`)
- Minimum Android: API 31 / Android 12
- ABI: `arm64-v8a`
- APK Signature Scheme v3: verified
- Native ELF load alignment: 16 KiB
- Unit tests: 16 passed
- Android lint: passed
- Release size gate: passed, limit 15 MiB
- Source revision embedded in APK: `015aa3d2bf4fb68341c9a30230c9e368e9c2cc67`

Android instrumentation tests for native WIM inspection/verification/extraction and state recovery are included and compiled. The GitHub workflow runs them on an API 35 x86_64 emulator after the repository and pull request are published. They could not be executed in the local sandbox because it has no Android emulator or KVM device.

The complete 6.44 GB ESD was not downloaded or extracted in the build sandbox. Its endpoint, exact range length and catalog metadata were checked without downloading the full proprietary image.
