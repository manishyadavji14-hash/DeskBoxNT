# Third-party source

## wimlib 1.14.5

- Official project: https://wimlib.net/
- Git mirror: https://github.com/ebiggers/wimlib
- Vendored version: 1.14.5
- Official source archive SHA-256: `84221a3abd5b91228f15f8e6065c335a336237b5738197b75bf419eea561a194`
- Local license: `wimlib/COPYING`

DeskBoxNT compiles an extraction-only source closure. It does not enable FUSE or NTFS-3G and does not compile the wimlib command-line frontend.

The vendored directory is kept unmodified. Android build configuration and source selection live outside it under `native/config` and `app/src/main/cpp/CMakeLists.txt`.
