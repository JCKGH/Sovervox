# Credits

Sovervox is mostly other people's excellent work glued together.

**On-device inference:** [`sherpa-onnx`](https://github.com/k2-fsa/sherpa-onnx) and [ONNX Runtime](https://onnxruntime.ai/).

**Models:** NVIDIA NeMo [Parakeet](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) (STT), [Kokoro](https://huggingface.co/hexgrad/Kokoro-82M) and Kitten TTS (speech), [TitaNet](https://huggingface.co/nvidia/speakerverification_en_titanet_large) (voiceprint), [Silero VAD](https://github.com/snakers4/silero-vad).

**Data and services:** [`espeak-ng`](https://github.com/espeak-ng/espeak-ng) phonetic tables, [Open-Meteo](https://open-meteo.com/), [OpenStreetMap Nominatim](https://nominatim.org/), [HERE WeGo](https://wego.here.com/).

**Protocols:** the Joplin E2EE (JED01/StringV1) notes format, CalDAV/CardDAV, and the OpenAI chat-completions shape that every compatible server implements.

**Plumbing:** AndroidX, Jetpack Compose, CameraX, Media3, OkHttp, Kotlin and Coroutines.

Model weights are fetched from their upstream releases at first run and are never redistributed in this repository.

## License details

Sovervox itself is **GPL-3.0-only** — see [`LICENSE`](../LICENSE). `espeak-ng-data` phonetic tables extracted at build time are GPL-3.0; the `sherpa-onnx` Kotlin/JNI bindings are Apache-2.0.
