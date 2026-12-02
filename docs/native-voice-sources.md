# Native voice sources for 0.9.2

The Android app source is tagged [`v0.9.2`](https://github.com/JCKGH/Sovervox-Android/tree/v0.9.2). Its [voice asset script](../tools/fetch_voice_assets.sh) pins the inputs used to build the APK. The APK's `assets/licenses/` directory contains the license texts and notices. The optional transcription, synthesis and speaker-verification models are not in the APK.

| Bundled component | Where to get its source and build instructions |
|---|---|
| `libsherpa-onnx-jni.so` | [sherpa-onnx v1.13.8 source](https://github.com/k2-fsa/sherpa-onnx/tree/11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf), [Android arm64 build script](https://github.com/k2-fsa/sherpa-onnx/blob/11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf/build-android-arm64-v8a.sh) and [pinned CMake dependencies](https://github.com/k2-fsa/sherpa-onnx/tree/11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf/cmake). Sovervox uses the JNI library, not the separate C/C++ API shared libraries from that distribution. |
| eSpeak NG inside the JNI library | [GPL source for the linked eSpeak NG fork](https://github.com/csukuangfj/espeak-ng/tree/ed530aa113046142eb5115cf2fc9157854d0ffe1), pinned in [sherpa-onnx's build](https://github.com/k2-fsa/sherpa-onnx/blob/11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf/cmake/espeak-ng-for-piper.cmake). |
| `libonnxruntime.so` | [ONNX Runtime 1.28.2 source](https://github.com/csukuangfj/onnxruntime/tree/33ca9628233dc8f002435e868d4c2e9f82766ca1) and the [Android build recipe and its two CMake edits](https://github.com/csukuangfj/onnxruntime-libs/blob/5cc3d2e84d9eade2562cf29a93fa3a520a75ca57/.github/workflows/android-shared.yaml). The library records `git-commit-id=33ca962` and is byte-identical to the arm64 member of the upstream [1.28.2 archive](https://github.com/csukuangfj/onnxruntime-libs/releases/tag/v1.28.2). |
| English keyword-spotting model | [GigaSpeech 3.3M model card and weights](https://modelscope.cn/models/pkufool/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01), Apache-2.0. The archive and per-file hashes are in the asset script. |
| Voice-activity model | [Silero VAD](https://github.com/snakers4/silero-vad), MIT. The bundled file is `silero_vad.onnx`, SHA-256 `9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6`. |

## Rebuilding the English phonetic data

`tools/build_espeak_data.sh` automates the following. Pass `--download` to fetch and hash-check the source archive yourself, `--source DIR` to build from an existing checkout, or no argument to use the `vendor/espeak-ng` submodule the F-Droid recipe builds. The script verifies all 13 outputs against the hashes in `tools/fetch_voice_assets.sh` and fails on any difference.

The APK contains five compiled eSpeak NG files (`en_dict`, `intonations`, `phondata`, `phonindex`, `phontab`) and eight `lang/gmw/en*` voice definitions. The original data archive does not record its source revision. All 13 packaged files can be reproduced byte for byte from the same [editable source archive](https://github.com/csukuangfj/espeak-ng/archive/ed530aa113046142eb5115cf2fc9157854d0ffe1.zip) used for the native voice engine. The source ZIP's SHA-256 is `e4e262cbe34f7fe21f91f1ba3397f2728e1f30eafbae7853f2b753a9ed13f0dd`.

On a Linux host with CMake, Make and a C/C++ compiler, extract the verified ZIP into an empty directory, then run:

```sh
cmake -S espeak-ng-ed530aa113046142eb5115cf2fc9157854d0ffe1 -B build \
  -G 'Unix Makefiles' -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PWD/install" \
  -DBUILD_SHARED_LIBS=OFF -DBUILD_ESPEAK_NG_EXE=ON -DBUILD_ESPEAK_NG_TESTS=OFF \
  -DUSE_ASYNC=OFF -DUSE_MBROLA=OFF -DUSE_LIBSONIC=OFF -DUSE_LIBPCAUDIO=OFF \
  -DUSE_KLATT=OFF -DUSE_SPEECHPLAYER=OFF
cmake --build build --target espeak-ng-bin -j2
cmake --build build --target data -j2
cmake --install build
```

Compare the 13 named files in `install/share/espeak-ng-data/` with the English-file SHA-256 list in [`tools/fetch_voice_assets.sh`](../tools/fetch_voice_assets.sh). Other languages and voices are not packaged.

Native libraries for the app build are downloaded from [sherpa-onnx v1.13.8](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.13.8). Their SHA-256 digests are `3c6492ea91ea68fd3b72b9495efdde6dd913f6b58c387e3b07389cf335f4d26f` (JNI) and `33847ad43bffe204699fd4a27f7f3603452a8cdaf2f9a44983a0bc31ffcf2da1` (ONNX Runtime). Matching these hashes identifies the binaries; it is not a claim that F-Droid has rebuilt or approved them.
