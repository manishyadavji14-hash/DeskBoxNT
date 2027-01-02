# DeskBoxNT 0.5.2-desktop-alpha3 (device-test candidate)

## New: the menu

The buttons at the top right are gone. The taskbar's ≡ button (next to Start and Task View) opens DeskBoxNT's menu, and so
does Android's Back. A touch beside the menu closes it. When a program covers the taskbar, a small handle at the left edge opens it.

- Tiles: Keyboard, PC keys, Mouse, Display, Screenshot, Keep the screen on, Get programs, Help, Sleep.
- More: Graphics, Sound and microphone, Log (copy or share it), Restart Windows, Shut down Windows, Leave Windows running, About.

## New: screenshots

*Screenshot* in the menu saves the Windows screen as a PNG in `Pictures/DeskBoxNT` and offers to share it. If the phone's own
screenshot gesture does nothing in DeskBoxNT, check whether the game mode or game assistant blocks screenshots for the app.

## New: GPU, sound, x64 programs

- **GPU:** Direct3D, Vulkan and OpenGL are drawn by the phone's GPU (Adreno) through `libpntgpu.so` and `libpntvk.so`. The first
  start checks the GPU for up to 10 seconds. With the GPU, Windows uses every pixel of the screen, so text is sharp.
  *More → Graphics* shows what is used and can turn the GPU off.
- **Speed:** if the desktop is slow, *Display → Pixels → Balanced* or *Fast* draws fewer pixels.
- **Sound:** Windows programs play through the phone's speaker, headphones or Bluetooth at media volume. The microphone is asked
  for when a program records.
- **x64 programs** run with Windows' own translator; their Direct3D, sound and OpenGL drivers are native ARM64EC code. 32-bit
  programs run too when this Windows has its 32-bit part.
- **Get programs:** pick an `.exe`, `.msi` or `.zip` you downloaded on the phone. It is copied to `D:\Downloads` and opened.

## Also

- The keyboard opens by itself when you tap a text field, and the desktop slides up so the text stays visible.
- *PC keys*: Esc, Tab, Ctrl, Alt, Shift, Win, Ctrl+C, Ctrl+V, arrows, Home, End, Page Up/Down, F1–F12. Ctrl and the others
  wait for the next key.
- *Mouse*: the screen becomes a touchpad with a pointer.
- *Display*: upright or landscape or rotating, and the size of text and icons.
- *Sleep*: pauses Windows after you leave the desktop, or at once.
- Restart and Shut down ask programs first, as Start does; *Force stop* is beside them.

## Please try on the phone

Start, File Explorer into a folder, Notepad typing and saving, Command Prompt, PowerShell, Task Manager, Registry Editor,
Control Panel, Character Map. Then: a screenshot from the menu, sound (for example a video in Edge), and
an x64 program with *Get programs*. If something fails, *More → Log → Share* sends the log.

## Artifact

- `DeskBoxNT-0.5.2-desktop-alpha3-arm64.apk`, 9656002 bytes
- SHA-256 `4b52f8ed76a6c5af4f9d1db1149fb9b9787c84364ed99f8b2f414116743be9e7`
- Same signing key: installs over 0.5.1
