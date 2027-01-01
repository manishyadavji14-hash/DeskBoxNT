# DeskBoxNT architecture

DeskBoxNT runs in four deliberately separated layers.

1. The Android UI and provisioning service are Kotlin/Compose code.
2. `libwimextract.so` verifies and extracts Windows images but never executes them.
3. Phase 3 adds `libntcore.so`, a user-mode NT kernel launched as a normal Android native process.
4. Phase 4 adds guest display/audio drivers and Android GPU/audio brokers.

Phase 2 ends at a prepared generation containing genuine Windows files and `.deskbox/first-boot-plan.json`. It cannot start Windows until the Phase 3 engine exists.

## Provisioning processes

The activity and `ProvisioningService` currently share one Android process. The service becomes a `dataSync` foreground service before network, hash or native work starts. Persistent state uses `AtomicFile`, while high-frequency progress remains in memory.

The source ESD, staging tree and active generations are all app-private. No broad storage permission is requested.

## Future native process model

Phase 3 will package `libntcore.so` as an executable Android native library. `SessionService` executes a clean native zygote from the app's native library directory. That zygote forks one Linux process for each Windows process. Seccomp traps Windows ARM64 `svc` calls and dispatches them to NT handlers while host syscalls from trusted native code continue normally.

Each process receives its own PEB, TEBs, handle table and guest address-space map. Session objects, registry changes and win32k state live in shared memory mapped at fixed addresses.

## Graphics boundary

Windows Direct3D loads a project user-mode display driver. It writes validated commands and resources into shared rings consumed by a separate Android Vulkan broker. The Windows process never loads the phone's Bionic Vulkan driver directly.

The Phase 4 Android UI hosts a real `SurfaceView`. Until that graphics path exists, Phase 2 must not present a fake desktop.

## Security boundary

All future Windows processes share the DeskBoxNT Android UID. Windows security descriptors are compatibility metadata, not an Android isolation mechanism. Shared storage is exposed only through explicit SAF grants and a broker.
