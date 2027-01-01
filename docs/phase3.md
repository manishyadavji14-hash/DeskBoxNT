# Phase 3: native ARM64 NT bootstrap

## Scope

Phase 3 packages a real user-mode NT kernel and exposes one controlled execution path for a bundled ARM64 Windows console test. It does not expose arbitrary executable selection or a graphical desktop.

## Engine

`native/ntcore` is derived from PocketNT commit `bca8a4948c8decd27fad4ef3e7fe2a94b69e658d`.

The NDK builds a static AArch64 executable. The release pipeline strips its debug information and packages it under Android's required native-library path as:

```text
lib/arm64-v8a/libntcore.so
```

Although the file ends in `.so`, its ELF type is `ET_EXEC`. Android extracts it into the app's private native-library directory with executable permissions. The Kotlin application never `System.loadLibrary()`s it; `ProcessBuilder` executes it as a child process.

The build enforces:

- C++20.
- `-ffixed-x18`, because Windows ARM64 uses x18 for the TEB.
- Static host linking.
- Wrapped host `mmap`/`mmap64` allocation.
- Fixed high image base.
- Non-executable stack.
- 16 KiB ELF segment alignment.

## PE and NT bootstrap

For the bundled test, the engine:

1. Opens the active app-private Windows generation.
2. Resolves the host test path into the Windows `Z:` namespace.
3. Maps genuine Windows `ntdll.dll` and the PE32+ ARM64 test.
4. Creates PEB, TEB, process parameters, API-set mappings, NLS state and `KUSER_SHARED_DATA`.
5. Dynamically binds NT service numbers from the installed `ntdll.dll` stubs.
6. Installs the seccomp/SIGSYS trap before entering Windows code.
7. Transfers control through Microsoft's `LdrInitializeThunk`.
8. Translates NT operations to Linux primitives in the app process.
9. Routes console output back to the service pipe.
10. Returns the genuine Windows process exit code.

## Smoke executable

`phase3/guest/phase3_smoke.c` is compiled by Zig 0.17.0 for `aarch64-windows-gnu`. The build verifies that the result is a PE32+ AArch64 console executable.

The program calls ordinary Windows APIs:

- `GetNativeSystemInfo`
- `GlobalMemoryStatusEx`
- `GetStdHandle`
- `WriteFile`

It prints `DESKBOXNT_PHASE3_ARM64_OK` only when Windows reports ARM64 and nonzero physical memory, then exits with code zero.

The signed APK is the only source accepted by the launcher. Phase 3 has no arbitrary path, file picker or command-line input.

## Android lifecycle

`Phase3TestService` is a user-initiated short foreground service. It gives the child 120 seconds, captures at most 128 KiB of standard output and drains at most 1 MiB of native stderr into app-private diagnostics. Both streams are bounded while the process runs.

The service reports pass only when all three conditions hold:

1. The child exits before the timeout.
2. The exit code is zero.
3. Standard output contains the exact pass marker.

## Known limits

- A Windows generation must have been provisioned by Phase 2 first.
- This environment cannot locally execute the Android AArch64 binary because the build sandbox has no ARM64 Android device or emulator.
- Physical-device execution is the Phase 3 acceptance test.
- No arbitrary Windows programs are exposed.
- No Prism or WoW64 path is exposed.
- The desktop host, protocol and broker contracts exist only as an unconnected scaffold; no graphical session is started.
- The full desktop remains Phase 4.
