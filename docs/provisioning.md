# Provisioning invariants

## Trusted artifact

A direct or imported image is accepted only when all of these match the embedded catalog:

- Artifact identifier.
- Exact byte count.
- SHA-256 digest.
- ARM64 architecture.
- Professional edition metadata.
- Compatible Windows build metadata.

The current Microsoft endpoint is HTTP-only. Cleartext is allowed only for `dl.delivery.mp.microsoft.com`; the exact SHA-256 remains the security boundary.

## Durable transfer

Every durable checkpoint follows this order:

1. Write bytes.
2. Synchronize the destination file descriptor.
3. Atomically persist the durable byte count.
4. Publish UI progress.

After process death, bytes beyond the durable count are truncated. A file shorter than its durable checkpoint is rejected.

A resumed HTTP response must be `206`, begin at the exact checkpoint and report the catalogued total. A `200` response to a resumed request is never appended.

## Verification and extraction

SHA-256 verification starts from byte zero. A normal Java `MessageDigest` state is not serialized.

wimlib opens the ESD with WIM integrity checking. Extraction uses the image metadata to choose Professional edition and reports native progress through JNI. Cancellation returns `WIMLIB_PROGRESS_STATUS_ABORT` and leaves only a disposable staging directory.

Android's SELinux policy denies `link()` inside app-private storage, so the Windows image's hard links (for example, `System32` files shared with `WinSxS`) cannot be created there. The vendored wimlib Unix extractor is patched to detect `EACCES`, `EPERM`, `EXDEV`, `EMLINK`, `ENOTSUP` or `ENOSYS` from `link()` and extract each additional name as a byte-identical copy after the first name is fully written. Symbolic links and genuine I/O errors are unchanged. The copies match the WIM's `TOTALBYTES`, which already counts every hard-link name, so the existing storage budget is unchanged. The NT core treats later hard-link requests the same way.

## Atomic activation

The active root is identified by a generation ID in the atomic state file. Extraction writes to `windows/staging/<id>`. After preparation, the entire directory moves atomically to `windows/generations/<id>`, then the active generation ID is updated.

If atomic directory movement is unsupported, setup fails instead of silently copying a partially visible root.

## Phase 3 handoff

The prepared tree contains:

```text
.deskbox/provisioning.json
.deskbox/first-boot-plan.json
.deskbox/overlay/System32/
```

`libntcore.so` is packaged by Phase 3 and can run the bundled console smoke test as the Windows system account. `guestDriversInjected` remains false. LSASS-backed user creation, guest display/audio drivers and the interactive shell remain Phase 4 work; the provisioning manifest does not claim they occurred.
