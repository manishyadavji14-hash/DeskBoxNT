# DeskBoxNT 0.5.1-desktop-alpha2 (device-test candidate)

## Fixed: touch

A swipe pressed the left mouse button, so it selected or clicked instead of scrolling. Touch now follows PocketNT's model:

- Swipe scrolls the content under your finger, in small steps, and a flick keeps scrolling.
- The Windows session decides per spot: on a title bar, slider, scroll bar, tab strip or desktop icon a swipe drags instead.
- Tap clicks; two quick taps at the same place double-click.
- Touch and hold right-clicks; touch, hold, then move always drags (for selecting text or moving files).
- Two-finger swipe scrolls; two-finger tap right-clicks.

## Artifact

- `DeskBoxNT-0.5.1-desktop-alpha2-arm64.apk`, 4447030 bytes
- SHA-256 `25778d9d480083a1614b78c2563e7836bf6c0e3e3d5eff619862cd8c0e6092e8`
- Same signing key: installs over 0.5.0
