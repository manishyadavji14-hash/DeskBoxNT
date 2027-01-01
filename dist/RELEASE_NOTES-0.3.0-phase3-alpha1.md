# DeskBoxNT 0.3.0 Phase 3 alpha 1

This alpha adds the native ARM64 user-mode NT bootstrap. It is not a Windows desktop release.

## Implemented

- Deterministic `libntcore.so` derived from PocketNT's GPLv3 user-mode NT kernel.
- Static AArch64 `ET_EXEC` packaging under Android's extracted native-library directory.
- 16 KiB ELF segment alignment.
- Genuine Windows PE32+ ARM64 loading through the provisioned Windows `ntdll.dll` and loader.
- Dynamic NT syscall binding and seccomp/SIGSYS dispatch.
- Bundled PE32+ ARM64 Windows console test compiled with Zig 0.17.0.
- Closed launcher with no arbitrary executable, root or command arguments.
- Windows API checks for ARM64 architecture and physical memory.
- Exact pass marker plus zero process exit code requirement.
- User-initiated short foreground service, 120-second process limit and app-private diagnostics.
- Persistent Phase 3 result state.
- Phase 2 download, SHA-256, full WIM verification and atomic provisioning remain included.

## Limits

- The graphical Windows desktop is not implemented in this build.
- Arbitrary Windows applications are not exposed.
- Prism, WoW64, GPU, audio and input integration remain Phase 4 work.
- A complete 35 GiB Phase 2 Windows provisioning must finish before the Phase 3 button appears.
- The build sandbox has no ARM64 Android phone or emulator. The packaged execution path therefore requires acceptance testing on the user's iQOO 15 before Phase 3 can be declared complete.

## Verification

- Signed APK: `DeskBoxNT-0.3.0-phase3-alpha1-arm64.apk`
- Size: 4,057,767 bytes (3.87 MiB)
- APK SHA-256: `4dc36f02536928c16b00b7e9b21b8019acb14bb9f38291539b184a56c0495485`
- Signing-certificate SHA-256: `ab16a1e5412e1c6aaff06a3f29c452bf8c3a1050f2efbb6221b785506d402517`
- Package: `io.deskboxnt`
- Version: `0.3.0-phase3-alpha1` (`versionCode 3`)
- Minimum Android: API 31 / Android 12
- Production ABI: `arm64-v8a`
- APK Signature Scheme v3: verified
- APK and native ELF 16 KiB alignment: verified
- NT engine SHA-256: `3491e8cb29596779dc718d9821de4379393c09baaf0d7394b790ac52ac9f2f63`
- Windows ARM64 test SHA-256: `cc1e3bc6c2e7701910fc9d992f1975030e86b6df9591995bc65f1ac7deec9f80`
- JVM tests: 19 passed
- Android lint: passed
- Release size gate: passed, limit 15 MiB
- Source revision embedded in APK: `8a22cc8ecd2f4289840949041911ebab71bc5961`

The source revision above contains all code and build inputs. The following artifact commit adds only the signed APK, checksum and these release notes.
