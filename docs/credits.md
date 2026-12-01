# Credits

**Robot:** In November 2026, Sovervox adapted parts of Robot v1.4.2's [wake-phrase encoder](https://github.com/picocryptfan/robot-assistant/blob/bf6aad757b212d9935d593daf73a2385053f6b2f/robot/core/src/main/java/app/heyrobot/core/SentencePiece.kt), [recent-audio buffer](https://github.com/picocryptfan/robot-assistant/blob/bf6aad757b212d9935d593daf73a2385053f6b2f/robot/voice/src/main/java/app/heyrobot/voice/WakeWord.kt#L340-L372), [streaming speech callback](https://github.com/picocryptfan/robot-assistant/blob/bf6aad757b212d9935d593daf73a2385053f6b2f/robot/voice/src/main/java/app/heyrobot/voice/TtsCallback.java) and [Kokoro/Kitten voice configuration](https://github.com/picocryptfan/robot-assistant/blob/bf6aad757b212d9935d593daf73a2385053f6b2f/robot/voice/src/main/java/app/heyrobot/voice/SherpaTextToSpeech.kt#L397-L418). Robot was also a reference for the assistant popup and wake listener. Original code: Copyright (C) 2026 the Robot authors, [GPL-3.0-only](https://github.com/picocryptfan/robot-assistant/blob/bf6aad757b212d9935d593daf73a2385053f6b2f/LICENSE).

**On-device inference:** [`sherpa-onnx`](https://github.com/k2-fsa/sherpa-onnx) and [ONNX Runtime](https://onnxruntime.ai/).

**Models:** NVIDIA NeMo [Parakeet](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) (STT), [Kokoro](https://huggingface.co/hexgrad/Kokoro-82M) and Kitten TTS (speech), [TitaNet](https://huggingface.co/nvidia/speakerverification_en_titanet_large) (voiceprint), [Silero VAD](https://github.com/snakers4/silero-vad).

**Data and services:** [`espeak-ng`](https://github.com/espeak-ng/espeak-ng) phonetic tables, [Open-Meteo](https://open-meteo.com/), [OpenStreetMap Nominatim](https://nominatim.org/), [HERE WeGo](https://wego.here.com/).

**Protocols:** the Joplin E2EE (JED01/StringV1) notes format, CalDAV/CardDAV, and the OpenAI chat-completions shape that every compatible server implements.

**Plumbing:** AndroidX, Jetpack Compose, CameraX, Media3, OkHttp, Kotlin and Coroutines.

The build fetches the wake-word and voice-activity models for the APK. The app downloads the optional transcription, speech synthesis and voiceprint models separately. Each model keeps its upstream license.

## License details

Sovervox itself is **GPL-3.0-only** — see [`LICENSE`](../LICENSE). Bundled notices are in [`app/src/main/assets/licenses/`](../app/src/main/assets/licenses/) and are included in the APK. The English wake-word model is published under [Apache-2.0](https://modelscope.cn/models/pkufool/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01); the [Silero VAD model](https://github.com/snakers4/silero-vad/blob/master/LICENSE) is MIT-licensed. The `espeak-ng-data` phonetic tables are GPL-3.0; the `sherpa-onnx` Kotlin/JNI bindings are Apache-2.0.
