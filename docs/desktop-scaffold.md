# Desktop session scaffold

This milestone establishes the host contracts for the graphical Windows session. It does not launch Explorer, expose arbitrary executables, or claim that the desktop is usable yet.

## Android surface host

`DesktopSessionHostView` owns a real Android `SurfaceView`. `DesktopSurfaceView` reports surface creation, destruction, rotation, density, refresh rate and size changes to a `DesktopSessionBridge`. It never draws a simulated Windows shell.

`DesktopDisplayPolicy` derives an aligned guest mode from the current Android surface. The policy supports:

- dynamic resolution after window, fold, orientation or display changes;
- render scales from 50% through 100%;
- logical DPI from 96 through 480;
- refresh rates from 30 Hz through 165 Hz;
- an 8.8-megapixel safety ceiling;
- monotonically increasing display generations so stale resize acknowledgements can be rejected.

## Versioned transport

The Kotlin codec and `native/desktop/protocol.hpp` define the same pointer-free, little-endian envelope:

- magic `DBNT`;
- protocol major 1, minor 0;
- a 24-byte header;
- payloads capped at 1 MiB;
- explicit message types and monotonically increasing sequences;
- fixed-size display and input records;
- strict length, version, flag and reserved-field validation.

No native session transport is enabled in the app yet. A later service must authenticate the per-run endpoint, validate every packet before dispatch, and keep the Android UI process outside the Windows process group.

## Input routing

The surface host has routes for:

- touchscreen contacts with stable pointer IDs and pressure;
- trackpad-style relative motion and tap-to-click;
- absolute mouse motion, buttons and wheel axes;
- captured relative mouse motion;
- physical key code, scan code, repeat and Unicode data;
- IME text committed as Unicode code points.

Events use signed 16.16 fixed-point coordinates. The bridge drops events while no authenticated transport is open.

## Broker boundaries

`DesktopGpuBroker` and `DesktopAudioBroker` are lifecycle contracts only. The GPU implementation must live behind the validated shared-ring protocol and own the Android Vulkan objects. The audio implementation must own the Android stream and consume the existing 48 kHz shared sound rings.

`WindowsTranslationHooks` exposes explicit routing points for native ARM64, x64 Prism and x86 WoW64. The default is closed: ARM64 routes natively, while x64 and x86 remain unavailable until genuine signed Windows components are discovered and validated from the active generation.

## Acceptance boundary

The scaffold can be compiled and unit-tested without a device. It is not a desktop release. Before enabling a user-facing launch path, a physical phone must verify:

1. surface attach, resize, rotation and teardown;
2. pointer capture, touchscreen, keyboard and IME routing;
3. Start, File Explorer, Command Prompt, PowerShell, Task Manager, Registry Editor, Control Panel and Character Map;
4. Notepad typing and saving plus File Explorer navigation;
5. GPU broker loss/recovery and audio underrun behavior;
6. Prism and WoW64 discovery without bundling or substituting Microsoft binaries.
