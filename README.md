# Джарвис 2.0

Private Android assistant and autonomous-development foundation. Kotlin, Android Keystore, SQLite, workspace-confined file tools and OpenAI-compatible tool calling.

## Implemented in this milestone
- Russian native chat interface and configurable OpenAI-compatible provider (HTTPS only).
- AES-GCM API-key encryption backed by Android Keystore.
- Local SQLite conversation and durable-note storage.
- Bounded agent tool loop with explicit JSON tool schemas.
- Workspace list/read/search/write tools with canonical path containment, backups and atomic replacement.
- One-shot user approval before workspace file writes and Gradle execution; approval fails closed and is not remembered.
- Secret redaction on tool output before it returns to model context.
- Local GGUF import into private storage with staging, 12 GiB cap, storage headroom, GGUF magic/version validation, SHA-256, sync and rollback.
- Application-scoped local model manager with serialized lifecycle/inference and a conservative device RAM/ABI preflight.
- Pinned llama.cpp Android JNI runtime; Qwen3-8B Instruct Q4_K_M is the current import target.
- Allowlisted Gradle task runner with bounded logs and timeout; build evidence includes actual APK existence and SHA-256.
- CI debug compilation, JVM tests, signed release build and release APK signature verification.

## Important limits
- Model weights are not bundled or auto-downloaded; user selects a GGUF file. A calculated SHA-256 identifies the imported bytes but does not prove model provenance.
- Resource preflight is conservative and does not guarantee that vendor firmware, memory fragmentation or thermal conditions will permit sustained inference.
- The current app still uses SQLite, not Room. There is no durable resumable run manager, general tool registry, plan mode, unified cloud/local provider contract, GPU fallback, model download catalog, multi-file patch/undo UI or instrumentation test on the target phone.
- The Gradle runner is orchestration code, not a bundled on-device Android build environment. This APK does not contain Android JDK, Gradle runtime, Android SDK/build-tools or aapt2.
- A green CI build does not prove Qwen3 inference or sustained stability on the OnePlus Nord 6.

## Architecture direction
Adapted from the public MIT-licensed AndroidHarness implementation patterns: explicit model lifecycle ownership, resource admission, staged model installation, permission gates, secret redaction and evidence-based verification. Jarvis does not copy AndroidHarness' coupled app wholesale; third-party components keep their own licenses.

1. Research and project inspection with source provenance.
2. Code engine with bounded patches, snapshots and rollback.
3. Verification engine with compile, static analysis, tests and independent artifact checks.
4. Android-compatible on-device build engine (not yet implemented).
5. Upgrade engine with package/signature/version verification and Android installer handoff.
6. Coordinator with checkpoints, approvals, resource limits and recoverable task state.

## Safety
No arbitrary shell tool is exposed to the model. File tools are confined to app-private workspace. Existing files are backed up before replacement. Cloud requests require a configured provider and HTTPS endpoint.


## Autonomous GitHub development (experimental milestone)
- GitHub connection settings are stored in the app's encrypted preferences using Android Keystore.
- Configure a fine-grained GitHub token with repository Contents read/write and Actions read permissions.
- Jarvis can inspect the repository tree, read source files, and publish an atomic multi-file commit to a dedicated working branch. It never writes to the default branch.
- Pushes to `jarvis-agent` and `jarvis-2.0/**` start the Android CI workflow. Jarvis can inspect the latest workflow run and artifact names.
- The model receives no GitHub token. Source changes require a one-shot approval in the app.
- Jarvis can download the successful CI Release artifact, validate package ID/version/signing certificate, and hand it to Android PackageInstaller with explicit user confirmation. Unknown-app install permission may need to be granted in Android settings.
- Physical-device installation and runtime validation remain mandatory; a green CI build is not a physical-device test.
