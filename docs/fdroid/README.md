# F-Droid packaging

[`app.sovervox.assistant.yml`](app.sovervox.assistant.yml) is a draft `fdroiddata` recipe for 0.9.2 (30). Sovervox is not in the F-Droid catalog. Store descriptions, screenshots and changelogs are in the app's Fastlane directory.

## What still blocks submission

The app uses the arm64 sherpa-onnx JNI and ONNX Runtime libraries from an upstream GitHub release. Their SHA-256 values are checked, but GitHub release binaries are not automatically accepted under the [F-Droid inclusion policy](https://f-droid.org/en/docs/Inclusion_Policy/#build-transparency-and-reproducibility). A scan of the populated source tree using `fdroidserver` 2.4.6 reports seven problems: the two `.so` files and five compiled English phonetic/dictionary files. A clean scan *before* fetching those files does not verify what goes into the APK. The recipe does not suppress these findings.

All 13 bundled English speech-data files [rebuild byte for byte from editable eSpeak NG source](../native-voice-sources.md#rebuilding-the-english-phonetic-data). The current recipe still downloads those files. It also downloads the two native libraries rather than building them.

For submission, use source builds or another dependency path accepted by F-Droid. Scan the populated tree again, then build on the F-Droid toolchain (`platforms;android-37.0`, `build-tools;35.0.0`) and compare with the signed APK at `Binaries`. A successful local lint or signature check is not F-Droid acceptance. Review the policy's minimum development-history requirement and any applicable exception before opening a merge request.

## Checking the recipe

1. In a checkout of `fdroiddata`, copy the recipe to `metadata/app.sovervox.assistant.yml`. Its `commit` is the revision tagged `v0.9.2`.
2. Run `fdroid rewritemeta app.sovervox.assistant` and `fdroid lint -f app.sovervox.assistant`.
3. After the dependency issues are resolved, run the source scanner and build/reproducibility checks before opening a merge request.

The upstream signature pin is documented in [Verifying releases](../verifying-releases.md). See [Native voice sources](../native-voice-sources.md) for the model and library sources.
