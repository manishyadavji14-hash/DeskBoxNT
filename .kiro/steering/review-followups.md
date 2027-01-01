# DeskBoxNT review requirements

Apply these project-specific requirements to future work:

- Serialize provisioning worker ownership and all pause, resume, cancel, discard and commit transitions. Never clear the worker reference before cancellation cleanup completes.
- A wimlib abort without an explicit stop request is an error, never a no-op.
- Native child cancellation must escalate from graceful termination to forced termination and must be scoped to one run token.
- Throttle high-frequency transfer, import, hash and notification progress while preserving terminal and 100% updates.
- Keep blocking filesystem, AtomicFile and StatFs work off the Android main thread.
- Defensively validate JNI callback references, method IDs and pending exceptions.
- Harden HTTP range parsing, redirects, numeric overflow and cancellation latency.
- Track progress units so file counts are not displayed as bytes.
- Use temp-file, fsync and atomic rename for generated manifests, test executables and result JSON.
- Validate full PE32+ headers and use reliable full reads.
- Release persisted SAF grants on configuration failure.
- Use Locale.ROOT or Locale.US for protocol and stable formatting.
- Keep UI controls accessible with semantic roles.
- Clear stale staging IDs and prune old generations deliberately.
- Alignment checks accept any power-of-two alignment of at least 16 KiB.
- Keep build versions and artifact filenames derived from one project version source.
- Physical Android testing must use a connected real phone, never an emulator.
