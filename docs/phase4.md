# Phase 4: the Windows desktop (preview)

## What runs

`libntcore.so` starts as the session host (`--session <name>`). It composes every Windows window into shared memory and serves
it on an abstract Unix socket that only DeskBoxNT's Android UID can connect to. `pntshell.exe`, the desktop, Start menu and
taskbar, runs on it like any Windows program. Start, File Explorer, Notepad and other programs are genuine Windows ARM64
binaries from the prepared generation; x64 programs run with the translator that Windows 11 for Arm brings (Prism), and 32-bit
x86 programs run with WoW64 when the generation has `SysWOW64`.

| Part | Where | What it does |
| --- | --- | --- |
| `SessionProcess` | Kotlin | Starts and contains the NT core; stops the whole process group, verified by PID and start time |
| `SessionLink` | Kotlin, port of PocketNT's `Link.java` | Reads frames from shared memory and the GPU's direct frames, sends input lines |
| `DesktopView` / `DesktopActivity` | Kotlin | Full-screen desktop, touch, trackpad, mouse, keyboard and IME input, the menu |
| `DesktopMenu`, `DesktopKeyRow` | Kotlin | PocketNT-style menu card; the row of PC keys above the keyboard |
| `GpuProbe` | Kotlin, port of PocketNT's `Gpu.java` | Runs `libpntgpu.so --probe` once per app and Android version |
| `DesktopService` | Kotlin, `specialUse` foreground service | Keeps Windows running while the user is in another app |
| `SessionRootPreparer` | Kotlin | Migrates the generation for the desktop (below) |
| `libpntgpu.so`, `libpntvk.so`, `libpntvideo.so`, `libpntsound.so` | C++, vendored from PocketNT `driver/`, built with NDK 29 | Direct3D on the phone's Vulkan driver, Vulkan for programs, MediaCodec video, AAudio sound |
| `pntshell.exe`, `pnt{d3d,audio,video,vk,gl,sxs,ui}.dll` | C++, vendored from PocketNT `shell/` and `driver/`, built with the pinned Zig | Shell and the Windows halves of the drivers, for ARM64, x64 (`64`) and x86 (`32`) |
| `libdeskboxframe.so` | C++, port of PocketNT's `ahb_jni.cpp` | Receives the GPU's AHardwareBuffers for zero-copy frames |

## Preparing the generation

Before every session, `SessionRootPreparer` makes the extracted generation bootable, the way PocketNT's `pntsetup` lays out a root.
Each step is idempotent, so a phone that already finished Phase 2 is migrated in place:

1. Removes the host symbolic links that wimlib made for the image's junctions (`Documents and Settings`, `All Users`, the legacy
   profile links). Their targets are Android paths, so the NT core would follow them out of the root. PocketNT's root omits them too.
2. Seeds `Users\user` from `Users\Default`: `NTUSER.DAT`, `AppData\Roaming\Microsoft`, and the standard folders.
3. Installs version 6 of the common controls (`comctl32.dll` and its en-US `.mui`) from the newest ARM64 WinSxS assembly into
   System32. Originals are kept under `.deskbox/original`.
4. Installs the shell and the drivers when their bytes differ, where PocketNT's `Kernel.updatePrograms` puts them: the ARM64 and
   x64 builds in `System32` (the NT core gives an x64 program the DLL with `64` in its name), the x86 builds under the plain names
   in `SysWOW64`, and `pntvk.json` in both.

## The menu

The taskbar's ≡ button, next to Start and Task View, opens DeskBoxNT's menu; so does Android's Back. While the taskbar cannot be
reached (a program with the whole screen), a handle at the left edge opens it. A touch beside the menu closes it.

| Tile | What it does |
| --- | --- |
| Keyboard | Shows or hides Android's keyboard |
| PC keys | A row of Esc, Tab, Ctrl, Alt, Shift, Win, Ctrl+C, Ctrl+V, the arrows, Home, End, Page Up/Down and F1–F12 |
| Mouse | The screen becomes a trackpad for a pointer |
| Display | Pixels (sharp, balanced, fast), size of text and icons, landscape, upright or rotating |
| Screenshot | Saves the Windows screen in `Pictures/DeskBoxNT` |
| Keep the screen on | While the desktop is in front (a program that plays video keeps it on too) |
| Get programs | Copies an installer chosen on the phone to `D:\Downloads` and opens it in Windows |
| Help | Touch, mouse, keyboard and files in short |
| Sleep | Pauses Windows (SIGSTOP of its process group) after leaving the desktop, or at once |

*More* has Graphics (GPU or CPU, and a switch), Sound and microphone, the log (copy or share), Restart Windows, Shut down Windows
(both ask programs first, as Start does, with Force stop beside them), Leave Windows running, and About.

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
| On-screen keyboard | Unicode text; Backspace and Delete as keys; with Ctrl or Alt held on the PC keys, a letter is its key |
| Back | Opens or closes the menu (closes the keyboard first) |

With *Mouse* on: a finger moves the pointer (faster fingers go further), a tap clicks where it points, a long press holds the
left button, two fingers scroll and a two-finger tap is a right click.

The keyboard opens by itself when a tap lands where text goes (the host's `i` caret lines), and goes with the caret. While it is
up, the desktop slides up so that the caret stays in sight.

## Display and graphics

`GpuProbe` runs `libpntgpu.so --probe`: it makes a Vulkan 1.3 device, shares memory with another process, renders and reads the
picture back, in a process of its own because a driver may crash or hang. A yes is kept until the app or Android changes.

With the GPU, a pixel of Windows is one of the screen, at one of Windows' scale steps (`24 × ⌊4 × density/1.4 + 0.25⌋` DPI, at
most 480), as PocketNT's `autoDpi` decides; *Display* can use three quarters or half of the pixels instead. Without the GPU
(`POCKETNT_GPU=0`), WARP draws Direct3D on the CPU, and the desktop uses 96 DPI with larger pixels. A Direct3D program that
presents with the GPU hands its pictures over as AHardwareBuffers (`H`/`D` lines and the `<session>.ahb` socket), which the view
draws without a copy. The refresh rate is the display's fastest at its present size.

## Sound

The session host starts `libpntsound.so` when a program plays or records. It mixes every stream into one AAudio stream at the
media volume. A program that records makes the host send `a 1`; the app then asks for the microphone once.

## Known limits

- **x64 drivers are x64 code:** without llvm-mingw's ARM64EC compiler, the `64` drivers are plain x64 builds that the translator
  runs, as PocketNT's build falls back to. They work, a little slower than ARM64EC builds would.
- **Opening Windows files in Android apps** (the shell's `open` and `share` handovers for files) is not supported yet; web
  addresses open in Android's browser.
- **Recording in the background:** the foreground service is `specialUse`, so Android gives the microphone only while the desktop
  is in front.
- **Files:** drive `D:` is the app-private folder `files/shared`. Adding it hides `Z:` from listings, but Windows programs can still
  reach all DeskBoxNT app-private data through `Z:` by path. They cannot reach other apps' data or shared storage.
- **Android limits:** each Windows process is a Linux process. Android 12+ may kill app child processes beyond the device's
  phantom-process limit or when memory runs low; the app reports this when it happens. Services that nobody needs on a phone
  (nearby devices, error reports, location, fingerprints) are disabled, as PocketNT does, to keep the count down.
- **No formal release:** a desktop release needs, on a connected phone, `Start`, File Explorer into a folder, Command Prompt,
  PowerShell, Task Manager, Registry Editor, Control Panel, Character Map, and Notepad typing and saving.
