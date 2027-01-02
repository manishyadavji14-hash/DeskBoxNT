# DeskBoxNT architecture

DeskBoxNT has four deliberately separated layers.

1. The Android UI and provisioning service are Kotlin/Compose code.
2. `libwimextract.so` verifies and extracts Windows images but never executes them.
3. `libntcore.so` is a user-mode NT kernel executed as a normal Android child process.
4. Phase 4 runs the NT core as a desktop session host; `DesktopActivity` shows it, and `pntshell.exe` is the Windows shell.

Phase 2 creates an app-private generation containing genuine Windows files. Phase 3 can execute one bundled PE32+ ARM64 Windows console test from the signed APK. It does not expose arbitrary applications or a fake desktop.

## Provisioning processes

The activity and `ProvisioningService` share one Android process. The service becomes a `dataSync` foreground service before network, hash or native work starts. Persistent state uses `AtomicFile`, while high-frequency progress remains in memory.

The source ESD, staging tree and active generations are app-private. No broad storage permission is requested.

## Native process model

The package installer extracts `libntcore.so` into the app's native-library directory. The file is a static AArch64 `ET_EXEC` binary with a `.so` package name. `Phase3TestService` starts it through `ProcessBuilder`; the Android runtime does not load it into the Kotlin process.

For the test, the engine creates a clean native zygote before installing seccomp or making threads. It can fork one Linux process for each Windows process. Seccomp traps Windows ARM64 `svc` calls and dispatches them to NT handlers while host syscalls from trusted static native code continue normally.

Each Windows process receives its own PEB, TEBs, handle table and guest address-space map. Session objects, registry changes and win32k state can live in fixed-address shared memory.

## Graphics boundary

The NT core contains win32k and DXGK-side code, but Phase 3 does not package or start a Windows display driver or Android Vulkan broker. It forces `POCKETNT_GPU=0` for the console test.

Phase 4 runs the NT core as the session host and shows its frames in a full-screen Android view (`phase4.md`). When `libpntgpu.so --probe` passes, the Windows user-mode display driver (`pntd3d.dll`) talks to `libpntgpu.so`, a separate Android process with the phone's Vulkan driver, through the shared rings in `native/driver/common/protocol.hpp`; `libpntvk.so` does the same for programs that use Vulkan themselves. The NT core's zygote starts these helpers before any seccomp filter, as ordinary processes of the app's UID. Without a GPU that passes the probe, `POCKETNT_GPU=0` is set and WARP draws Direct3D on the CPU.

## Security boundary

Windows child processes share the DeskBoxNT Android UID. Windows security descriptors are compatibility metadata, not an Android isolation mechanism. Phase 3 limits execution to one test embedded in the signed APK. The Phase 4 desktop lets the user run any Windows program in the generation. Those programs can read and write all of DeskBoxNT's app-private data (through `Z:` by path), but not other apps' data or shared storage. Drive `D:` is the app-private exchange folder. Shared storage stays opt-in and is not exposed.
