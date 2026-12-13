# Jarvis 2.0 — local model integration

- Target family: Qwen3
- Target model: Qwen3-8B Instruct GGUF
- Initial quantization target: Q4_K_M
- Runtime: llama.cpp Android JNI, pinned upstream commit `1e9833634c24256df310081363d95835989b54fe`
- ABI: arm64-v8a
- Context: 4096 tokens
- Expected model placement: app-private `filesDir/models/qwen3-8b-q4_k_m.gguf`

The app imports a user-selected GGUF file using Android's document picker. Model weights are not currently bundled in the APK and are not downloaded automatically. The native runtime integration is not considered device-validated until an actual Qwen3 GGUF model is loaded and inference is tested on the target phone.

The JNI wrapper and Android Kotlin interface are adapted from the official llama.cpp Android example at the pinned commit. The upstream project license is MIT; preserve the upstream license and notices with the vendored submodule.
