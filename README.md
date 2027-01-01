# DeskBoxNT

DeskBoxNT is a rootless Android project for provisioning and, in later phases, running genuine Windows 11 ARM64 user-space components through a user-mode NT kernel. Android's Linux kernel remains the host kernel. The project does not use KVM, QEMU full-system emulation, root access or a fake Windows desktop.

## Current milestone: Phase 2

This repository currently contains a real, compilable provisioning application:

- Kotlin and Jetpack Compose onboarding without Material3.
- Microsoft licensing acknowledgement and storage guidance.
- A resumable foreground-service download with HTTP Range, durable checkpoints, ETag/Last-Modified validation and Android 15 timeout handling.
- Local ESD import through Android's Storage Access Framework.
- Exact image-size and pinned SHA-256 verification.
- A real Android NDK build of wimlib 1.14.5 with XPRESS, LZX and LZMS extraction support.
- Native WIM metadata inspection, Professional-edition selection, extraction progress and cooperative cancellation.
- Extraction into a disposable staging generation and atomic generation activation.
- A first-boot plan that explicitly waits for the Phase 3 NT engine.
- A release APK size gate of 15 MiB.

The Phase 2 application does **not** show or simulate a Windows desktop. It prepares a verified Windows root and reports that the Phase 3 engine is required.

## Supported image

The embedded catalog currently identifies:

- Windows 11 26H2 ARM64, English
- Build 26300.10251
- Edition: Professional
- Exact size: 6,439,436,127 bytes
- SHA-256: `72a1aa95966f4b077f97a048dcdbdc09166a9bb0b8a43effd384f3976783c77a`

Microsoft's catalogued delivery endpoint currently serves this ESD over HTTP. DeskBoxNT permits cleartext traffic only to that exact Microsoft hostname and accepts the file only after its exact size and SHA-256 match. It never disables TLS certificate checks or accepts an unknown image.

Download URLs and Windows builds change. Catalog updates must be reviewed and shipped in a newly signed APK until remote catalog signatures are implemented.

## Storage

DeskBoxNT stores downloads and extracted files in app-private internal storage:

```text
noBackupFilesDir/images/windows.esd.part
noBackupFilesDir/images/windows.verified.esd
filesDir/windows/staging/<generation>/
filesDir/windows/generations/<generation>/
```

Plan for approximately **35 GiB** of free storage for this catalogued image: 5.997 GiB for the ESD, 27.461 GiB reported by the Professional image's `TOTALBYTES`, and a 1.5 GiB safety margin. The application verifies this before downloading and checks the selected image metadata again before extraction.

## Build

Requirements:

- JDK 17
- Android SDK Platform 35
- Android Build Tools 35
- Android NDK `28.0.13004108`
- CMake 3.22.1

```bash
printf 'sdk.dir=/absolute/path/to/android-sdk\n' > local.properties
./gradlew testDebugUnitTest lintDebug verifyReleaseApkSize
```

The release is ARM64-only and targets Android 12/API 31 or newer. CI validates the unsigned reproducible build. Public APKs are signed separately with `tools/sign_release.sh`; signing keys and passwords are never stored in the repository. The signing script rechecks APK signatures, 16 KiB alignment and the 15 MiB limit.

To regenerate the checked-in Android wimlib configuration:

```bash
./tools/generate_wimlib_config.sh "$ANDROID_NDK_HOME"
```

## Native extractor

The APK builds a minimal `libwimextract.so` from vendored wimlib 1.14.5 source. Capture, modification, FUSE, NTFS-3G and command-line features are omitted. The native bridge exports only JNI operations for:

- Version reporting.
- Image inspection.
- Full WIM verification.
- Image extraction.
- Progress and cancellation.

The official wimlib 1.14.5 source archive SHA-256 is:

```text
84221a3abd5b91228f15f8e6065c335a336237b5738197b75bf419eea561a194
```

## Security and licensing

- DeskBoxNT does not contain or redistribute Windows, Prism, WoW64, product keys or Microsoft DLLs.
- Users must hold an appropriate Windows license.
- The project does not bypass Windows activation, DRM or anti-cheat.
- Only app-private storage is used for the Windows root.
- Local images are copied from SAF into private storage before native parsing.
- WIM extraction is cancelled into a disposable staging root, never the active generation.
- A future Windows process will have the same Android permissions as DeskBoxNT. Windows security descriptors cannot create a stronger boundary than the Android app UID.

DeskBoxNT is GPLv3. wimlib retains its LGPL-2.1-or-later/GPL licensing options and copyright. See `NOTICE.md`, `LICENSE` and `third_party/wimlib/COPYING`.

## Roadmap

- **Phase 2:** Android shell and verified Windows-image provisioning, implemented here.
- **Phase 3:** `libntcore.so`, ARM64 PE bootstrap, seccomp NT syscall dispatch and a real ARM64 Windows console test.
- **Phase 4:** win32k, Vulkan/WDDM user-mode driver bridge, input, desktop composition, Prism and WoW64.

## Independence

DeskBoxNT is an independent open-source project. It is not affiliated with Microsoft, Google, PocketNT, iQOO, vivo or Qualcomm. Windows and related marks belong to Microsoft.
