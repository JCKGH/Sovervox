# F-Droid packaging

[`app.sovervox.assistant.yml`](app.sovervox.assistant.yml) is the `fdroiddata` recipe for 0.9.3 (32). Store descriptions, screenshots and changelogs are in the app's Fastlane directory. The recipe is submitted upstream; Sovervox is not in the F-Droid catalog until a merge request is accepted.

## Scanner findings and how they are handled

A scan of the populated source tree with `fdroidserver` 2.4.6 used to report seven problems. Both categories are now addressed:

- **Five compiled English eSpeak files** (`en_dict`, `intonations`, `phondata`, `phonindex`, `phontab`). These are no longer downloaded: `tools/build_espeak_data.sh` compiles them from the pinned eSpeak NG source in the recipe's `srclibs` during `prebuild`, and aborts unless every output matches the upstream SHA-256. They are build products now, and the scanner does not see them.
- **Two native libraries** (`libsherpa-onnx-jni.so`, `libonnxruntime.so`). These are still prebuilt and are the only two `scanignore` entries. Both are Apache-2.0, both come from the hash-verified sherpa-onnx v1.13.8 Android archive that `tools/fetch_voice_assets.sh` fetches, and both can be rebuilt from the pinned sources and recipe documented in [Native voice sources](../native-voice-sources.md).

The native libraries are the one remaining gap against a pure source build. Building ONNX Runtime for arm64 inside the recipe is possible with the documented CMake edits but was not part of this submission; the maintainer notes state the provenance and the build route plainly rather than claiming a source build.

## Checking the recipe

1. In a checkout of `fdroiddata`, copy the recipe to `metadata/app.sovervox.assistant.yml` and `srclibs/espeak-ng.yml` to `srclibs/`. Its `commit` is the revision tagged `v0.9.3`.
2. Run `fdroid rewritemeta app.sovervox.assistant` and `fdroid lint -f app.sovervox.assistant`.
3. Populate a source tree (`SKIP_ESPEAK=1 tools/fetch_voice_assets.sh`, then `tools/build_espeak_data.sh --source <srclib>`) and run `fdroid scanner -e app.sovervox.assistant`; only the two `scanignore`d libraries should be reported.
4. Build on the F-Droid toolchain (`platforms;android-37.0`, `build-tools;35.0.0`) and compare with the signed APK at `Binaries`. A successful local lint or signature check is not F-Droid acceptance.

The upstream signature pin is documented in [Verifying releases](../verifying-releases.md). See [Native voice sources](../native-voice-sources.md) for the model and library sources.
