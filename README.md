# Джарвис 2.0

Private Android assistant and autonomous-development foundation. Kotlin, Android Keystore, SQLite, workspace-confined file tools and OpenAI-compatible tool calling.

## Implemented in this milestone
- Russian native chat interface and configurable OpenAI-compatible provider.
- AES-GCM API-key encryption backed by Android Keystore.
- Local SQLite conversation and durable-note storage.
- Bounded agent tool loop with explicit JSON tool schemas.
- Workspace list/read/search/write tools; canonical path containment and automatic backups on overwrite.
- Allowlisted Gradle task runner with output redirection, bounded log capture, timeout enforcement and JVM unit tests.
- CI debug compilation, test stage, signed release build and APK signature verification.

## Important build limitation
The Gradle runner is orchestration code, not a bundled on-device Android build environment. This APK does **not** yet contain an Android-compatible JDK, Gradle runtime, Android SDK platform/build-tools or aapt2. A normal desktop Gradle distribution cannot simply be downloaded into app-private storage and executed: Android 10+ applies executable-memory / writable-home restrictions. The on-device toolchain must be integrated using Android-compatible binaries and packaging, following a maintained implementation rather than pretending that checking for `gradlew` is sufficient.

## Target architecture
1. Research and project inspection: retrieve source, docs and comparable implementations; record provenance.
2. Code engine: plan changes, apply bounded patches, preserve snapshots and rollback.
3. Verification engine: compile, static analysis, unit/instrumentation tests and independent checks.
4. On-device build engine: Android-compatible JDK + Gradle + SDK/build-tools + aapt2, installed and verified on-device.
5. Upgrade engine: build a new signed APK, verify package/signature/version, preserve app data and request Android's package installer to install; never claim an app can silently replace its own APK.
6. Coordinator: checkpoints, approvals for destructive/security-sensitive actions, resource limits and recoverable task state.

## Safety
No arbitrary shell tool is exposed to the model. File tools are confined to app-private workspace. Existing files are backed up before replacement. Cloud requests are sent only after the user configures a provider.
