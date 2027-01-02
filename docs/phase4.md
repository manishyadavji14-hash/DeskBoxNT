# Phase 4: the Windows desktop (preview)

## What runs

`libntcore.so` starts as the session host (`--session <name>`). It composes every Windows window into shared memory and serves
it on an abstract Unix socket that only DeskBoxNT's Android UID can connect to. `pntshell.exe`, the desktop, Start menu and
taskbar, runs on it like any Windows program. Start, File Explorer, Notepad and other programs are genuine Windows ARM64
binaries from the prepared generation.

| Part | Where | What it does |
| --- | --- | --- |
| `SessionProcess` | Kotlin | Starts and contains the NT core; stops the whole process group, verified by PID and start time |
| `SessionLink` | Kotlin, port of PocketNT's `Link.java` | Reads frames from shared memory, sends input lines |
| `DesktopView` / `DesktopActivity` | Kotlin | Full-screen desktop, touch/mouse/keyboard/IME input, key bar |
| `DesktopService` | Kotlin, `specialUse` foreground service | Keeps Windows running while the user is in another app |
| `SessionRootPreparer` | Kotlin | Migrates the generation for the desktop (below) |
| `pntshell.exe`, `pntui.dll` | C++, vendored from PocketNT `shell/` and `driver/ui/`, built with the pinned Zig | Shell and scroll tracker |

## Preparing the generation

Before every session, `SessionRootPreparer` makes the extracted generation bootable, the way PocketNT's `pntsetup` lays out a root.
Each step is idempotent, so a phone that already finished Phase 2 is migrated in place:

1. Removes the host symbolic links that wimlib made for the image's junctions (`Documents and Settings`, `All Users`, the legacy
   profile links). Their targets are Android paths, so the NT core would follow them out of the root. PocketNT's root omits them too.
2. Seeds `Users\user` from `Users\Default`: `NTUSER.DAT`, `AppData\Roaming\Microsoft`, and the standard folders.
3. Installs version 6 of the common controls (`comctl32.dll` and its en-US `.mui`) from the newest ARM64 WinSxS assembly into
   System32. Originals are kept under `.deskbox/original`.
4. Installs `pntshell.exe` and `pntui.dll` when their bytes differ.

## Input

Touch follows PocketNT's model. When a finger goes down, the session host hit-tests the point and answers whether a moving
finger should scroll the content there or take hold of it (`g` lines from `host.cpp`).

| Android | Windows |
| --- | --- |
| Tap | Left click (a quick second tap at the same place is a double click) |
| Swipe | Scrolls the content under the finger, and keeps going after a flick |
| Swipe on a title bar, slider, scroll bar, tab strip or desktop icon | Drags it |
| Touch and hold | Right click |
| Touch, hold, then move | Always drags (select text, move files) |
| Two-finger swipe | Scrolls |
| Two-finger tap | Right click |
| Mouse, touchpad | Pointer, buttons, wheel |
| Hardware keyboard | Virtual keys (PocketNT's mapping) |
| On-screen keyboard | Unicode text; Backspace and Delete as keys |
| Back | Shows or hides the key bar |

The key bar has Keyboard, Start, Esc, Tab, Alt+Tab, Leave (Windows keeps running) and Shut down.

## Display

The desktop is sized from the view. Until the GPU broker exists, the CPU draws everything, so the desktop uses 96 DPI with larger
pixels (`density / 1.4`, at least a 50% render scale), as PocketNT does without a GPU. The refresh rate follows the display.

## Known limits

- **No GPU acceleration:** `POCKETNT_GPU=0`. Direct3D is drawn by WARP on the CPU. The Android Vulkan broker (`pntgpu`) and the
  guest display driver (`pntd3d.dll`) are not packaged yet.
- **No sound:** the AAudio sound process and `pntaudio.dll` are not packaged.
- **x64 and x86:** only native ARM64 programs are in scope. Prism and WoW64 are not exposed.
- **Files:** drive `D:` is the app-private folder `files/shared`. Adding it hides `Z:` from listings, but Windows programs can still
  reach all DeskBoxNT app-private data through `Z:` by path. They cannot reach other apps' data or shared storage.
- **Android limits:** each Windows process is a Linux process. Android 12+ may kill app child processes beyond the device's
  phantom-process limit or when memory runs low; the app reports this when it happens.
- **No formal release:** a desktop release needs, on a connected phone, `Start`, File Explorer into a folder, Command Prompt,
  PowerShell, Task Manager, Registry Editor, Control Panel, Character Map, and Notepad typing and saving.
