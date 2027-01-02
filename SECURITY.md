# Security model

## Phase 2

Phase 2 downloads or imports a Windows ESD, verifies it and extracts it. It does not execute Windows code.

Security controls:

- Direct downloads are restricted to the catalogued Microsoft delivery hostname.
- The current HTTP-hosted ESD is accepted only after exact length and pinned SHA-256 verification.
- Redirects to other hosts are rejected.
- Compressed or unexpectedly encoded range responses are rejected.
- When Microsoft supplies ETag or Last-Modified, resume binds to that validator; every resume still requires an exact `Content-Range` and final SHA-256.
- SAF imports require a persistable read grant and are copied into app-private storage.
- wimlib extracts only into a newly created app-owned staging directory.
- The active generation changes only after atomic directory promotion.
- Android backups and device transfer are disabled for Windows data.
- Diagnostics must not contain product keys, account credentials or document URIs.

## Phase 3 execution boundary

Phase 3 executes Windows code under DeskBoxNT's Android UID. Windows tokens, ACLs and app containers cannot enforce a stronger host boundary than that UID.

The Phase 3 launcher is deliberately closed:

- It starts only `libntcore.so` extracted from the signed APK's native-library directory.
- It copies and runs only `phase3-arm64.exe` embedded in the signed APK.
- It exposes no arbitrary executable path, shell command, intent extra or shared-storage argument.
- It forces the GPU path off and runs under a 120-second short foreground service.
- Captured standard output is bounded. Kernel and host-error logs remain app-private, the process is limited to 120 seconds, and files are trimmed to 1 MiB after the child ends.

The Phase 4 desktop runs any Windows program the user starts. Any Windows program may be able to access every file or network resource granted to DeskBoxNT. Do not install untrusted Windows programs or expose sensitive shared folders.

- *Get programs* copies only the file the user picks in Android's document picker into the app-private `D:\Downloads`; it gets no broader storage access.
- The GPU, Vulkan, video and sound helpers (`libpntgpu.so`, `libpntvk.so`, `libpntvideo.so`, `libpntsound.so`) are processes of the same UID. Windows programs reach them only through the NT core's validated rings; a driver crash ends the helper, not the app.
- The microphone (`RECORD_AUDIO`) is asked for only when a Windows program records, and only while the desktop is in front.
- Screenshots go to the phone's `Pictures/DeskBoxNT` only when the user chooses *Screenshot*.

DeskBoxNT will not support kernel anti-cheat, Windows kernel drivers, activation bypasses or DRM bypasses.

## Reporting

Report security issues privately to the repository owner before opening a public issue. Include the DeskBoxNT version, Android version and a minimal reproduction. Remove personal file names and credentials from logs.
