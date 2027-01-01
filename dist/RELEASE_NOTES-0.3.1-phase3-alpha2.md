# DeskBoxNT 0.3.1-phase3-alpha2 (device-test candidate)

Not a formal release. Physical-phone validation is still pending.

## Fixed

- **Extraction failed with `WIM_ERROR` / wimlib error 35** ("Failed to create a hard or symbolic link") on Android.
  Android's SELinux policy denies `link()` in app-private storage. Windows images contain many hard links
  (for example, `System32` files shared with `WinSxS`). The extractor now detects the denial and writes each
  additional name as a byte-identical copy after the first name is complete. Symbolic links and genuine I/O
  errors are unchanged. Reproduced on a host with `link()` forced to return `EACCES`: the old code exits with
  error 35; the patched code produces a tree identical to the source.
- Review fixes: serialized provisioning actor, cancel/discard/timeout ordering, wimlib abort handling,
  progress throttling and units, JNI callback safety, HTTP range hardening, atomic writes, full PE32+
  validation, SAF grant ownership, and process-group containment with forced termination for the Phase 3 child.

## Upgrading from 0.3.0

Same signing key, so it installs over 0.3.0. Your verified ESD is kept. Tap **Retry or resume**: setup
reuses the verified image, skips the download and hash, and restarts extraction into a clean staging directory.

## Artifact

- `DeskBoxNT-0.3.1-phase3-alpha2-arm64.apk`, 4111015 bytes
- SHA-256 `3002928145beaaa649a8b6d77576e14877b242794ec9a49061d59084635fdbee`
- Signer SHA-256 `ab16a1e5412e1c6aaff06a3f29c452bf8c3a1050f2efbb6221b785506d402517`
