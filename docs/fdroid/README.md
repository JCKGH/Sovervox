# F-Droid submission

`app.sovervox.assistant.yml` is a ready-to-edit recipe for [fdroiddata](https://gitlab.com/fdroid/fdroiddata). F-Droid builds and signs the app itself, so the recipe has to build from a **tagged** commit with no manual steps — hence the `prebuild` fetch of the pinned sherpa-onnx libs and the assistant models (all SHA-256 verified by `tools/fetch_voice_assets.sh`).

## Order of operations

1. The repository must be **public** before the merge request — reviewers read the source.
2. Tag the release and publish the signed APK (`v0.9.1` → `Sovervox-0.9.1-arm64-v8a.apk` plus its SHA-256).
3. In the recipe: uncomment `Binaries`, so F-Droid compares its own rebuild against the published APK and the listing can later be served from upstream.
4. Fork `fdroiddata`, drop the file in `metadata/`, run `fdroid lint app.sovervox.assistant` and `fdroid rewritemeta app.sovervox.assistant`, then open the merge request with the template filled in.

## What reviewers will ask about

- **Prebuilt native libraries.** `libsherpa-onnx-jni.so` and `libonnxruntime.so` come from the upstream `sherpa-onnx` release tarball, pinned by version + SHA-256. They are FOSS (Apache-2.0) and built by the upstream project, which F-Droid accepts; the recipe notes it in `MaintainerNotes` if asked.
- **Network at build time.** `prebuild` downloads roughly 50 MB from GitHub releases; `sudo` installs `bzip2` for the tarball. Nothing is fetched during `gradle`, so the build itself stays offline.
- **compileSdk 37.** Needs an SDK platform newer than older buildserver images carry; if the build fails on `platforms;android-37`, the reviewer bumps the buildserver image rather than the recipe.
- **Model weights.** None are shipped in the APK — Parakeet/Kokoro/TitaNet are downloaded by the user at first run, so the APK stays ~45 MB.
- **No anti-features.** No ads, tracking, or non-free dependencies; the LLM endpoint is user-supplied.

## After acceptance

Keep `AllowedAPKSigningKeys` in sync with the release key. If the signing key is ever rotated, publish the new fingerprint in `docs/verifying-releases.md` and update the recipe, or installed users stop receiving updates.
