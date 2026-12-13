# Build status

The current source includes the AndroidHarness-inspired model lifecycle manager, resource preflight, approval gate, secret redaction and APK verification receipt.

The latest CI run must complete debug compilation, JVM tests, signed release compilation and APK signature verification before this milestone is considered build-verified. A green CI run does not validate inference on a physical device.

The APK model weights are not bundled. Qwen3 GGUF is imported by the user after installation.
