# Jarvis 2.0 — local model profile

- Target family: Qwen3
- Target model: Qwen3-8B Instruct GGUF
- Initial quantization target: Q4_K_M
- Runtime: pinned llama.cpp Android JNI, upstream commit `1e9833634c24256df310081363d95835989b54fe`
- ABI: arm64-v8a
- Context target: 4096 tokens
- Model location: app-private `filesDir/models/qwen3-8b-q4_k_m.gguf`

The user selects the GGUF file through Android's document picker. The import pipeline stages the file, bounds its size, checks available storage, validates GGUF magic/version, calculates SHA-256, syncs data, and preserves the previous model until the new one is loaded. A locally calculated hash is not a trusted provenance signature.

Before loading, Jarvis checks ABI, available RAM, total RAM, model size and a conservative context/runtime allowance. This is a preflight estimate, not a guarantee of inference success.

Model weights are not included in the APK and are not downloaded automatically. The local runtime is not device-validated until an actual Qwen3 GGUF model is loaded and inference is tested on the OnePlus Nord 6.
