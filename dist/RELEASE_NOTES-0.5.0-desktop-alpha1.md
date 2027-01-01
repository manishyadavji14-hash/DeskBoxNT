# DeskBoxNT 0.5.0-desktop-alpha1 (device-test candidate)

Not a formal release. The desktop has not been run on a phone yet.

## New: the Windows desktop (preview)

- **Open Windows desktop** on the ready screen starts the NT kernel as a session host and shows the real Windows desktop full screen.
  `pntshell.exe` (vendored from PocketNT, built with the pinned Zig) provides Start and the taskbar. Programs are the genuine Windows
  ARM64 binaries from your prepared image.
- Input: tap = click, hold = right click, drag = drag, two fingers = scroll; mouse, touchpad, hardware keyboard and the on-screen
  keyboard. Back shows or hides the key bar (Keyboard, Start, Esc, Tab, Alt+Tab, Leave, Shut down).
- Windows keeps running in a foreground service while you use other apps; the notification returns to it or shuts it down.
- The first start migrates your existing Windows files in place (no re-download): removes broken junction links, seeds the
  `user` profile, installs common controls v6 and the shell. This takes a minute or so once.

## Limits of this preview

- No GPU acceleration yet: the CPU draws everything (WARP), so the desktop uses larger pixels at 96 DPI.
- No sound. Only ARM64 Windows programs (no x64/x86).
- Drive D: is DeskBoxNT's private exchange folder. Windows programs can reach all of DeskBoxNT's private data, but not other apps.

## Phase 1–3 review fixes

- Full disk during extraction no longer crash-loops; the partial extraction is deleted so the failure can be recorded.
- A SHA-256 mismatch now deletes the bad image, so Retry downloads it again instead of failing forever.
- Extracted files are flushed (`syncfs`) and the generation rename is synced before COMPLETE is recorded.
- Junction links are extracted without staging-path fixups and removed before the desktop boots.
- Phase 3 test and desktop cannot run on the same Windows files at once.
- User-visible names (computer name, display and network adapters, shell texts) say DeskBoxNT, per PocketNT's additional terms.

## Artifact

- `DeskBoxNT-0.5.0-desktop-alpha1-arm64.apk`, 4442934 bytes
- SHA-256 `d3aa1894b96f6104a6a32180758330584c552c5af4c9661f59f53e9cd6181eeb`
- Signer SHA-256 `ab16a1e5412e1c6aaff06a3f29c452bf8c3a1050f2efbb6221b785506d402517` (same key: installs over 0.3.x)
