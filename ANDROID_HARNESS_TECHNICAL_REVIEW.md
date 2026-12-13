# AndroidHarness technical review and Jarvis 2.0 adaptation

Review target: https://github.com/Sanuu7/AndroidHarness (main; README identifies the 4.1 line).
The root repository is MIT-licensed. Third-party components retain their own licenses. This is a targeted source audit of relevant systems, not a claim that every line of the full repository was manually reviewed.

## Inspected implementation areas
- Agent execution and recovery: \`repowiki/14-agent-execution-engine.md\`, \`15-run-lifecycle-recovery-and-verification.md\`.
- Local models: \`32-local-models-and-9router.md\`, \`LocalModelManager.kt\`, \`LocalModelStore.kt\`, \`LocalModelProvider.kt\`, \`LocalNative.kt\`, \`local_model.cpp\`, \`local_chat.cpp\`.
- Permissions and tools: \`33-tool-framework-and-permissions.md\`, \`35-shell-policy-and-secret-redaction.md\`, \`ShellPolicy.kt\`, \`SecretRedactor.kt\`, \`PatchTools.kt\`.
- Persistence and safety: \`50-checkpoints-undo-and-file-history.md\`, \`68-database-and-persistence.md\`, \`70-security-model-and-approvals.md\`.
- CI: \`74-build-ci-and-testing.md\`; model, patch, approval and verification tests.

## Adapted in this change
1. Single owner for local engine lifecycle; lifecycle and inference use separate mutexes.
2. Explicit model state and serialized inference.
3. Resource preflight checks ABI, available/total RAM, model size and context allowance.
4. Build receipt requires zero exit code and a real non-empty APK; stores SHA-256 and source revision.
5. Common secret forms are redacted before tool results return to model context.
6. File writes and build tasks require one-shot, fail-closed approval; no remembered grants.
7. Existing GGUF store retains staging, size bound, SHA-256, GGUF magic/version and rollback.

## Deliberate non-porting
- No wholesale app copy: AndroidHarness' agent engine is coupled to provider, workspace, events, UI, database and plugin types.
- No second JNI implementation: Jarvis retains its pinned llama.cpp Android module.
- Jarvis still uses SQLite, not Room. Room migration requires a data migration and is not faked by adding dependencies.
- No generic shell execution, background service, always-on microphone or Accessibility service was added.
- Build receipts are a data contract; CI will be updated to validate real artifact hashes and signatures.

## Verification boundary
Green CI proves configured compile/test/package tasks only. It does not prove Qwen3 inference, memory stability, thermal behavior or sustained performance on a physical OnePlus Nord 6.
