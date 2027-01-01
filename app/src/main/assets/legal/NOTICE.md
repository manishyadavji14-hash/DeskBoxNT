# Notices

## DeskBoxNT

DeskBoxNT is licensed under GNU GPL version 3. The project contains an Android provisioning shell, a wimlib extraction bridge and a user-mode NT kernel derived from PocketNT.

No Microsoft Windows, Prism or WoW64 files are stored in this repository or distributed in the APK.

## PocketNT-derived NT core

The source under `native/ntcore`, plus the protocol and text headers under `native/driver` and `native/shell`, is derived from:

- Project: https://github.com/everettjf/PocketNT
- Commit: `bca8a4948c8decd27fad4ef3e7fe2a94b69e658d`
- Pinned source archive SHA-256: `76fe2da35049ccecd81fad7aa1140522614aca3986a29325a1b4d03c37ae5f9e`
- License: GNU GPL version 3

PocketNT's copyright and authorship notices are retained. Its additional terms are preserved at `native/ntcore/ADDITIONAL-TERMS.md`.

DeskBoxNT is a distinctly named changed version. It does not use the PocketNT name, icon or application ID as its own. References to PocketNT state provenance only and do not imply that PocketNT's authors made, checked, endorsed or support DeskBoxNT.

## wimlib

DeskBoxNT vendors wimlib 1.14.5 from the official source release:

- Website: https://wimlib.net/
- Source mirror: https://github.com/ebiggers/wimlib
- Source archive SHA-256: `84221a3abd5b91228f15f8e6065c335a336237b5738197b75bf419eea561a194`

wimlib copyright belongs to Eric Biggers and other wimlib contributors. Its license terms are preserved in `third_party/wimlib/COPYING`. DeskBoxNT builds without NTFS-3G and uses wimlib as an extraction library.

## Android and toolchain libraries

The application uses AndroidX Activity, Core, Lifecycle and Jetpack Compose components under Apache License 2.0. Kotlin and kotlinx.coroutines retain their Apache License 2.0 notices. Android NDK and LLVM notices are bundled in the APK under `assets/legal`.

## Windows test program

`phase3/guest/phase3_smoke.c` is DeskBoxNT source. Zig 0.17.0 compiles it into a PE32+ ARM64 Windows console executable during the build. The executable includes MinGW-w64 runtime support code under the terms reproduced in `third_party/licenses/MINGW-W64-COPYING` and the APK's `assets/legal/MINGW-W64-COPYING.txt`. It contains no Microsoft binary code. At runtime it links to ordinary Windows APIs from the user's separately provisioned Windows image.

## Windows image catalog

The current English ARM64 ESD metadata was derived from Microsoft's delivery catalog and cross-checked against public PocketNT image metadata. The ESD remains Microsoft software. Microsoft's license terms apply to every downloaded or locally imported image.

## Trademarks

Windows and Microsoft are trademarks of Microsoft. Android is a trademark of Google. PocketNT is the name of its upstream project and is not a DeskBoxNT product name. Other product names belong to their respective owners.
