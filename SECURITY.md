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

## Future execution boundary

Windows programs in later phases will run under DeskBoxNT's Android UID. Windows tokens, ACLs and app containers cannot enforce a stronger host boundary than that UID. Any Windows program may be able to access every file or network resource granted to DeskBoxNT.

Do not install untrusted Windows programs. Do not grant shared-folder access to data that Windows applications should not read.

DeskBoxNT will not support kernel anti-cheat, Windows kernel drivers, activation bypasses or DRM bypasses.

## Reporting

Report security issues privately to the repository owner before opening a public issue. Include the DeskBoxNT version, Android version and a minimal reproduction. Remove personal file names and credentials from logs.
