# Notices

## DeskBoxNT

DeskBoxNT Phase 2 is licensed under GNU GPL version 3. The project currently contains the Android provisioning shell and wimlib integration. It does not yet contain a user-mode NT execution engine.

The planned NT execution architecture is informed by the GPLv3 PocketNT project:

- https://github.com/everettjf/PocketNT
- Architecture documentation: https://github.com/everettjf/PocketNT/blob/main/docs/architecture.md

No Microsoft Windows files are stored in this repository or distributed in the APK.

## wimlib

DeskBoxNT vendors wimlib 1.14.5 from the official source release:

- Website: https://wimlib.net/
- Source mirror: https://github.com/ebiggers/wimlib
- Source archive SHA-256: `84221a3abd5b91228f15f8e6065c335a336237b5738197b75bf419eea561a194`

wimlib copyright belongs to Eric Biggers and other wimlib contributors. Its license terms are preserved in `third_party/wimlib/COPYING`. DeskBoxNT builds without NTFS-3G and uses wimlib as an extraction library.

## Android libraries

The application uses AndroidX Activity, Core, Lifecycle and Jetpack Compose components distributed under the Apache License 2.0. Kotlin and kotlinx.coroutines retain their respective Apache License 2.0 notices.

## Windows image catalog

The current English ARM64 ESD metadata was derived from Microsoft's delivery catalog and cross-checked against PocketNT's public Windows image metadata. The ESD remains Microsoft software. Microsoft's license terms apply to every downloaded or locally imported image.

## Trademarks

Windows and Microsoft are trademarks of Microsoft. Android is a trademark of Google. Other product names belong to their respective owners. Compatibility references do not imply endorsement.
