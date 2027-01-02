# DeskBoxNT

DeskBoxNT is a rootless Android project that provisions genuine Windows 11 ARM64 files and runs Windows user-space code through a user-mode NT kernel. Android's Linux kernel remains the host kernel. The project does not use KVM, QEMU full-system emulation, root access or a fake Windows desktop.

## Current milestone: Phase 4 desktop preview

The Windows desktop runs on the phone: `libntcore.so` is the session host, `pntshell.exe` the desktop, Start menu and taskbar, and
the programs are the generation's own (details in `docs/phase4.md`).

- **Menu:** the taskbar's ≡ button, or Android's Back, opens a card with Keyboard, PC keys, Mouse, Display,
  Screenshot, Keep the screen on, Get programs, Help and Sleep, and *More* with Graphics, Sound, Log, Restart, Shut down and About.
- **GPU:** Direct3D, Vulkan and OpenGL are drawn by the phone's GPU through `libpntgpu.so`/`libpntvk.so`, once a probe has found
  the driver good enough; the desktop then uses every pixel of the screen. Otherwise WARP draws on the CPU.
- **Sound:** `libpntsound.so` plays and records with AAudio; Windows programs see "Speakers (Android)".
- **x64 and x86 programs:** Windows' own translator runs x64 programs; WoW64 runs 32-bit ones when the generation has `SysWOW64`.
  The drivers are built for ARM64, x64 and x86. *Get programs* copies an installer from the phone to `D:\Downloads` and opens it.
- **Touch** scrolls or drags as the host's hit test says; *Mouse* turns the screen into a trackpad.

Phase 3's console test (`DESKBOXNT_PHASE3_ARM64_OK`) stays in the app.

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
- Android SDK Platform 35
- Android Build Tools 35
- Android NDK `29.0.14206865` for wimlib and `libntcore.so`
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
- The Phase 4 desktop runs any Windows program the user starts; those programs can use all of DeskBoxNT's app-private data (see `SECURITY.md`).
- Users must hold an appropriate Windows license.
- No activation, DRM or anti-cheat bypass is included.
- The Windows process has DeskBoxNT's Android permissions. Windows ACLs cannot create a stronger host boundary than the Android UID.
- Captured native output and diagnostics stay in app-private storage and are strictly bounded.

DeskBoxNT and the derived NT core are GPLv3. wimlib retains its own licensing terms. See `NOTICE.md`, `LICENSE`, `native/ntcore/ADDITIONAL-TERMS.md` and `third_party/wimlib/COPYING`.

## Roadmap

- **Phase 2:** verified Windows-image provisioning, complete.
- **Phase 3:** user-mode NT engine and real ARM64 Windows console test, implemented as an alpha.
- **Phase 4:** desktop session, input, menu, GPU (Vulkan) drivers, sound, x64 and x86 programs: preview. A release waits for the
  basics on the phone: Start, File Explorer into a folder, Notepad typing and saving, Command Prompt, PowerShell, Task Manager,
  Registry Editor, Control Panel and Character Map.

## Independence

DeskBoxNT is an independent changed version based in part on PocketNT. It is not PocketNT and is not made, checked, endorsed or supported by PocketNT's authors. It is also not affiliated with Microsoft, Google, iQOO, vivo or Qualcomm.
