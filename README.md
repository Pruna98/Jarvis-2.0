# Джарвис 2.0

Private Android assistant and coding-agent foundation. Kotlin, Android Keystore, SQLite, workspace-confined file tools and OpenAI-compatible tool calling.

## Included
- Russian native chat interface and configurable OpenAI-compatible provider.
- AES-GCM API-key encryption backed by Android Keystore.
- Local SQLite conversation and durable-note storage.
- Agent loop with bounded tool rounds and explicit JSON tool schemas.
- Workspace list/read/search/write tools; canonical path containment and automatic backups on overwrite.
- Build Manager with an allowlist of Gradle tasks and environment diagnostics.
- CI debug compilation, unit-test stage, signed release build and APK signature verification.

## Security
No arbitrary shell tool is exposed to the model. File tools are confined to app-private workspace. Existing files are backed up before replacement. Cloud requests are sent only after the user configures a provider.

## Current limitation
The app contains a build orchestration entry point, not a bundled Android SDK/JDK distribution. It reports missing build tools instead of pretending that the app can compile APKs without a runtime. Installing and validating a complete on-device toolchain is a subsequent milestone.
