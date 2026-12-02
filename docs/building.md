# Building from source

## Prerequisites

- JDK 21
- Android SDK with `compileSdk 37`, `buildToolsVersion 35.0.0`, `minSdk 34` (Android 14+)
- `curl`, `tar`, `bzip2`, `sha256sum`

## 1. Fetch the pinned native pieces

The `sherpa-onnx` `arm64-v8a` libraries, the open-vocabulary KWS model, Silero VAD and the English `espeak-ng-data` tables are kept out of Git — they bloat the repo and are reproducible from pinned, SHA-256-verified upstream URLs:

```bash
./tools/fetch_voice_assets.sh
```

## 2. Test and build

```bash
./gradlew --no-daemon testDebugUnitTest assembleDebug
```

The APK lands at `app/build/outputs/apk/debug/app-debug.apk`.

## Release builds

`assembleRelease` enables R8 and resource shrinking. Signing is read from a git-ignored `keystore.properties` in the repo root:

```properties
storeFile=/absolute/path/to/release.jks
storePassword=…
keyAlias=sovervox
keyPassword=…
```

Then `./gradlew --no-daemon assembleRelease` writes a signed APK to `app/build/outputs/apk/release/`. Without the file the build still succeeds unsigned, which is what a rebuild without the key produces.

## Native dependency source

[Native voice sources](native-voice-sources.md) lists the upstream source revisions and build recipes for the packaged voice libraries and models. The Sovervox release APK targets `arm64-v8a`. Its own source archive contains the same files as its public release tag, without the Git history.

## Linux `aarch64` hosts

Google's Maven-distributed `aapt2` is `x86_64`. On native ARM64 Linux (Fedora Asahi, Asahi Ubuntu) put an `aarch64` `aapt2` in `~/.gradle/gradle.properties`:

```properties
android.aapt2FromMavenOverride=/path/to/native/aapt2
```
