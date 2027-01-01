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

Android's SELinux policy denies `link()` inside app-private storage, so the Windows image's hard links (for example, `System32` files shared with `WinSxS`) cannot be created there. The vendored wimlib Unix extractor is patched to detect `EACCES`, `EPERM`, `EXDEV`, `EMLINK`, `ENOTSUP` or `ENOSYS` from `link()` and extract each additional name as a byte-identical copy after the first name is fully written. The copies are not sparse, and `TOTALBYTES` already counts every name, so the storage budget covers them. Genuine I/O errors are unchanged.

Extraction uses `WIMLIB_EXTRACT_FLAG_NORPFIX`, so junction targets are not rewritten to staging paths. Those host links are removed before the first desktop session (see `phase4.md`). Before activation, `syncfs` flushes the staged tree, and both parent directories are synced after the atomic rename.

A SHA-256 mismatch deletes the image and its download checkpoint, so Retry downloads or imports it again. If the disk fills, the failure record is written after the partial extraction is deleted, so setup never crash-loops.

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


## Generations hold user data

The NT core writes the user's profile, registry journal and files into the active generation. It is not immutable once Windows has run. Provisioning a new generation prunes the others, so re-provisioning would discard that data; there is no user-facing path to re-provision today.
