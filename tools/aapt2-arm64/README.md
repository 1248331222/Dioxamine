# Bundled ARM64 aapt2 (local, not committed)

Google's Linux aapt2 binaries (both SDK build-tools and Maven) are x86_64
executables. On an ARM64 Linux host (e.g. Termux proot Ubuntu) AGP cannot run
them; Gradle falls back to qemu or fails. This directory holds an optional
**native ARM64 aapt2** built by Termux, its shared libraries, and a wrapper.

`gradlew` detects this directory on ARM64 hosts and appends
`-Pandroid.aapt2FromMavenOverride=<this dir>/aapt2` automatically when the user
has not passed an explicit override. On x86_64 hosts nothing changes.

## Reproduce

```bash
bash scripts/fetch-aapt2-arm64.sh
```

The script downloads the current Termux `aapt2` and its runtime libraries from
`packages.termux.dev` and writes `aapt2-bin`, `runtime/lib/`, and the wrapper
`aapt2`. Binary files are git-ignored; only the wrapper placeholder and this
README are tracked. Re-run the script after moving to a fresh checkout.

## Override

Explicit Gradle properties always win:

```bash
./gradlew :app:assembleDebug \
  -Pandroid.aapt2FromMavenOverride=/path/to/aapt2
```

The `AAPT2_OVERRIDE` (or `ANDROID_AAPT2_OVERRIDE`) environment variable is also
honored by `gradlew`; command-line `-Pandroid.aapt2FromMavenOverride=...` wins
over both.

## Compatibility note

Termux's aapt2 is currently 16.0.0; AGP 9.2 expects build-tools 37. It works for
this project (clean build and tests pass, output APK is byte-identical to the
x86_64/qemu build), and prints non-fatal `No package ID 7f found` diagnostics
for some linked resources. If a future AGP upgrade starts failing resource
linking, remove this directory or override the path.
