# AndroidHarness technical review and Jarvis 2.0 adaptation

Review target: https://github.com/Sanuu7/AndroidHarness
Reviewed branch: main (public source tree at review time; README identifies the 4.1 line).
License: repository root MIT; copied source files must retain applicable notices and any third-party license boundaries.

## Scope

The repository tree was enumerated (2,677 tracked blob paths). The review concentrated on the implementation paths that directly affect Jarvis 2.0: local GGUF inference, model lifecycle and import, JNI/CMake integration, agent execution and recovery, verification receipts, tool permissions, workspace edits, persistence, and CI/testing. This is a targeted source audit of the relevant subsystems, not a claim that every line of all 2,677 files was manually reviewed.

Primary source files inspected:
- `repowiki/14-agent-execution-engine.md`
- `repowiki/15-run-lifecycle-recovery-and-verification.md`
- `repowiki/32-local-models-and-9router.md`
- `repowiki/33-tool-framework-and-permissions.md`
- `repowiki/35-shell-policy-and-secret-redaction.md`
- `repowiki/50-checkpoints-undo-and-file-history.md`
- `repowiki/68-database-and-persistence.md`
- `repowiki/70-security-model-and-approvals.md`
- `repowiki/74-build-ci-and-testing.md`
- Local model code: `LocalModelManager.kt`, `LocalModelStore.kt`, `LocalModelProvider.kt`, `LocalNative.kt`, `local_model.cpp`, `local_chat.cpp`, and the Android CMake configuration.
- Agent/runtime code: `AgentEngine.kt`, `RunManager.kt`, `TaskControl.kt`, `VerificationEvidence.kt`, `ShellPolicy.kt`, `SecretRedactor.kt`, `PatchTools.kt`, `SessionRepository.kt`, and Room database definitions.
- Tests: local GGUF import, GPU fallback, model locking/unload, model consent, verification evidence, and file patch/import tests.

## Findings worth adopting

### 1. Local model runtime

AndroidHarness keeps model concerns separate:
- `LocalModelManager` owns installation, lifecycle, resource policy, inference serialization, cancellation and status.
- `LocalModelStore` owns files, partial transfers, integrity checks and recovery.
- `LocalModelProvider` adapts local inference to the same `LlmProvider` contract as cloud providers.
- `LocalNative` is a narrow JNI boundary. C++ owns llama.cpp state and returns structured output/events.
- The model catalog pins model metadata (revision, exact byte count, SHA-256, RAM requirements, context limits) rather than treating an arbitrary filename as a valid model.

The most important runtime protections are a single inference mutex, explicit stop/unload, device profiling before load, bounded context and thread counts, user consent for high resource use, and one controlled CPU fallback if GPU inference fails before emitting output.

**Jarvis decision:** keep the present pinned llama.cpp integration as the first compile target until CI tells us whether the upstream Android library route is buildable. Do not mix two JNI engines. If the library integration remains brittle, replace it with a single Jarvis JNI facade modeled on AndroidHarness' `LocalNative` boundary and CMake FetchContent pinning. That migration must be a single atomic change, not a second engine layered on top.

### 2. Model file integrity and recovery

AndroidHarness verifies model metadata and content before publishing a model as installed. Its store:
- streams large files rather than reading them into memory;
- checks expected size and SHA-256;
- validates GGUF magic and metadata bounds;
- uses a partial/staging file;
- resumes only when HTTP Range and Content-Range agree;
- does not overwrite an installed model implicitly;
- removes invalid or stale staging files while preserving resumable partials.

**Jarvis change applied:** model import now writes to a staging file in private app storage, enforces a 12 GiB upper bound and storage headroom, checks file size, GGUF magic and version 2/3, computes SHA-256, syncs the output, and only then replaces the target using a backup/rename recovery path. Interrupted staging is cleaned up and a previous model is restored if the target is missing. The checksum is stored beside the model.

Current limitation: because Jarvis imports a user-selected file rather than a catalog download, it cannot authenticate that model against a trusted upstream SHA-256 unless a trusted checksum is supplied. The calculated hash is an integrity identifier, not proof of provenance.

### 3. Resource policy

AndroidHarness estimates memory from model weights, context/KV cache and runtime overhead; it compares that estimate to device RAM and warns before expensive operations. It also checks ABI and low-memory state. Context, input, output and thread limits are validated and persisted atomically.

**Jarvis decision:** before marking Qwen3 ready for ordinary use, add a device profile and explicit model-fit gate. Do not assume that a 12 GB phone can safely load every 8B quantization. The current import path validates the file, but does not yet certify that the selected model fits available RAM.

### 4. Agent execution and verification

AndroidHarness does not equate an assistant statement with successful work:
- run state is persisted outside the Activity/ViewModel;
- tool results are committed durably;
- interrupted actions are marked as unknown and are not blindly repeated;
- each run has token/cost/time budgets and resumable state;
- verification receipts are derived from actual command/tool output and exit codes;
- a later source mutation makes an earlier passing check stale;
- the agent's final response can distinguish passed, failed, stale and unknown checks.

**Jarvis decision:** add a durable run record and verification receipt after the local model milestone. The current app's seven-step tool loop and a string `BUILD_EXIT_CODE=0` check are not yet equivalent to independent verification. Build success should be represented by an actual process exit code plus APK existence and, for release, signature verification.

### 5. Permissions, tools and workspace safety

AndroidHarness separates tool implementations from the permission gate. Tools declare read-only status and schemas; the engine filters advertised tools in Plan mode, checks policy again at execution time, and gates mutations through approvals. It snapshots affected files before writes and produces diffs/undo history. Secrets are redacted from tool output before the result re-enters model context.

**Jarvis decision:** retain path confinement and fixed build-task allowlists, but add an approval boundary for builds and all destructive writes. A fixed Gradle task allowlist alone does not make an untrusted `gradlew` safe: the wrapper and Gradle build scripts can execute arbitrary code. Never allow the model to silently replace the wrapper and then run it. Add diff/backup review and secret redaction before expanding tool permissions.

### 6. Persistence and background reliability

AndroidHarness uses Room transactions, bounded history windows, FTS indexing, and durable run/task records. A foreground execution service owns long work; Activity lifecycle is not the owner of inference or agent runs. It persists a run's status, queue, budget and resume information, then recovers after process death.

**Jarvis decision:** the current SQLite helper and Activity-owned runtime are prototype-level. After the local inference path is stable, move long-running inference and agent runs to an application-scoped manager/service, persist chat/run state transactionally, and provide cancellation/resume semantics. Do not introduce always-on microphone or Accessibility behavior as part of this model-integration change.

### 7. CI and testing

AndroidHarness uses a Gradle wrapper, pinned toolchain and native revision, unit tests plus instrumentation/device tests, and explicit release packaging/signature checks. Its local-model tests exercise import, persistence, real inference, model locks, stop/unload and GPU fallback. Tiny untrained model fixtures test the pipeline, not answer quality.

**Jarvis decision:** CI must verify debug compilation, unit tests, APK presence and release signature. Add native smoke/instrumentation tests with a tiny GGUF fixture before describing local inference as runtime-verified. A green Kotlin/C++ compile alone does not prove that Qwen3 loads or generates on the OnePlus device.

## Direct code reuse vs. adaptation

AndroidHarness is MIT-licensed at the repository root, but it contains third-party components (notably llama.cpp, Shizuku and other libraries) with their own licenses. Reuse must preserve the relevant license notices. We should reuse small, well-bounded implementation patterns and only copy source files after checking their individual dependencies and license headers. Importing the whole app or its large agent engine into Jarvis would introduce unnecessary dependencies and architecture.

## Jarvis status after this review

Applied:
- safer GGUF staging/import;
- file size and GGUF version checks;
- SHA-256 calculation and sidecar record;
- output fsync before activation;
- previous-model backup and recovery path;
- interrupted-import cleanup.

Not yet implemented:
- model RAM-fit policy and explicit resource consent;
- resumable catalog downloads with trusted SHA-256;
- serialized/cancellable native inference lifecycle and GPU-to-CPU fallback;
- provider abstraction shared by local and cloud models;
- independent build/test evidence and stale-check invalidation;
- permission-gated tool execution, diff/undo and secret redaction;
- durable run manager/service, Room migrations and process-death recovery.

## Verification rule

A CI green result proves the tested build and test tasks completed. It does not prove model load, model output quality, memory stability, GPU compatibility or sustained inference on a physical OnePlus Nord 6. Those require an instrumented/device run with a known GGUF fixture and recorded memory/performance results.
