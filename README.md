# DeskBoxNT

DeskBoxNT is a rootless Android project that provisions genuine Windows 11 ARM64 files and runs Windows user-space code through a user-mode NT kernel. Android's Linux kernel remains the host kernel. The project does not use KVM, QEMU full-system emulation, root access or a fake Windows desktop.

## Current milestone: Phase 3 alpha

Phase 3 adds a real native execution path to the Phase 2 provisioner:

- `libntcore.so`, a statically linked Android ARM64 user-mode NT kernel derived from PocketNT.
- PE32+ ARM64 loading through genuine Windows `ntdll.dll` and Microsoft loader initialization.
- Dynamic NT syscall binding from the installed Windows build.
- Seccomp/SIGSYS interception of Windows ARM64 `svc` calls.
- Windows virtual memory, objects, synchronization, files, registry and process support from the open-source NT core.
- A real PE32+ ARM64 Windows console executable built with Zig's Windows GNU toolchain.
- A user-initiated Android short foreground service that launches only the smoke test bundled in the signed APK.
- Verification that Windows reports ARM64 hardware and physical memory before printing `DESKBOXNT_PHASE3_ARM64_OK`.

The application still does **not** display a Windows desktop. The Phase 3 button executes one bundled console test against the user-provisioned Windows root. Arbitrary program launch, Prism, WoW64 and the graphical desktop remain disabled until Phase 4 integration and security review.

## Phase 2 provisioning retained

- Kotlin and Jetpack Compose onboarding without Material3.
- Microsoft licensing acknowledgement and storage guidance.
- Resumable foreground-service download with HTTP Range, durable checkpoints and remote validators.
- Local ESD import through Android's Storage Access Framework.
- Exact image-size and pinned SHA-256 verification.
- Android NDK build of wimlib 1.14.5 with XPRESS, LZX and LZMS support.
- Full WIM resource verification, Professional-edition selection and native extraction.
- Disposable staging generations and atomic generation activation.

## Supported image

The embedded catalog currently identifies:

- Windows 11 26H2 ARM64, English
- Build 26300.10251
- Edition: Professional
- ESD size: 6,439,436,127 bytes
- Extracted `TOTALBYTES`: 29,485,909,784 bytes
- SHA-256: `72a1aa95966f4b077f97a048dcdbdc09166a9bb0b8a43effd384f3976783c77a`

Microsoft's catalogued delivery endpoint currently serves this ESD over HTTP. DeskBoxNT permits cleartext traffic only to that Microsoft hostname and accepts the file only after its exact size and SHA-256 match. It never disables certificate checks or accepts an unknown image.

## Storage

Plan for at least **35 GiB** free. DeskBoxNT stores the source and active generations under app-private internal storage:

```text
noBackupFilesDir/images/windows.esd.part
noBackupFilesDir/images/windows.verified.esd
filesDir/windows/staging/<generation>/
filesDir/windows/generations/<generation>/
```

## Build

Requirements:

- JDK 17
- Android SDK Platforms 35 and 36
- Android Build Tools 35 and 36
- Android NDK `28.0.13004108` for wimlib
- Android NDK `29.0.14206865` for `libntcore.so`
- CMake 3.22.1 and Ninja
- Zig 0.17.0 for the ARM64 Windows test executable

```bash
printf 'sdk.dir=/absolute/path/to/android-sdk\n' > local.properties
export ANDROID_SDK_ROOT=/absolute/path/to/android-sdk
export ANDROID_NDK_HOME="$ANDROID_SDK_ROOT/ndk/29.0.14206865"
./tools/release_gate.sh
```

`release_gate.sh` builds the NT engine, compiles the Windows ARM64 test, runs JVM tests and lint, builds the instrumentation-test APK and enforces the signed-base target of less than 15 MiB. Public APKs are signed separately with `tools/sign_release.sh`; keys and passwords never enter the repository.

## NT core provenance

The engine is derived from PocketNT `kernel/src` at commit:

```text
bca8a4948c8decd27fad4ef3e7fe2a94b69e658d
```

The pinned upstream source archive SHA-256 is:

```text
76fe2da35049ccecd81fad7aa1140522614aca3986a29325a1b4d03c37ae5f9e
```

DeskBoxNT uses its own name, icon and application ID as required by PocketNT's additional terms. See `native/ntcore/UPSTREAM.md`, `native/ntcore/LICENSE` and `native/ntcore/ADDITIONAL-TERMS.md`.

## Native WIM extractor

The APK builds a minimal `libwimextract.so` from wimlib 1.14.5. Capture, modification, FUSE, NTFS-3G and command-line features are omitted. The official source archive SHA-256 is:

```text
84221a3abd5b91228f15f8e6065c335a336237b5738197b75bf419eea561a194
```

## Security and licensing

- DeskBoxNT does not redistribute Windows, Prism, WoW64, product keys or Microsoft DLLs.
- The Phase 3 launcher accepts only the test executable embedded in the signed APK.
- Arbitrary file paths and arbitrary Windows programs are not exposed in this milestone.
- Users must hold an appropriate Windows license.
- No activation, DRM or anti-cheat bypass is included.
- The Windows process has DeskBoxNT's Android permissions. Windows ACLs cannot create a stronger host boundary than the Android UID.
- Captured native output and diagnostics stay in app-private storage and are strictly bounded.

DeskBoxNT and the derived NT core are GPLv3. wimlib retains its own licensing terms. See `NOTICE.md`, `LICENSE`, `native/ntcore/ADDITIONAL-TERMS.md` and `third_party/wimlib/COPYING`.

## Roadmap

- **Phase 2:** verified Windows-image provisioning, complete.
- **Phase 3:** user-mode NT engine and real ARM64 Windows console test, implemented as an alpha.
- **Phase 4:** Android SurfaceView session, input, win32k desktop composition, Vulkan/WDDM broker, Prism and WoW64 hooks.

## Independence

DeskBoxNT is an independent changed version based in part on PocketNT. It is not PocketNT and is not made, checked, endorsed or supported by PocketNT's authors. It is also not affiliated with Microsoft, Google, iQOO, vivo or Qualcomm.
