# Android Harness port audit — Jarvis 2.0

This is a source-selection record for the current review. It does not replace the existing Jarvis project passport.

## Sources inspected

- Android Harness repository: `Sanuu7/AndroidHarness`, branch `main`, MIT repository license.
- Current tree inventory: 2,945 Git tree entries; 785 implementation/configuration files selected for code-level review (764 Kotlin/Java app files, native C/C++, manifests and Gradle configuration).
- Deep source review in this pass: AgentEngine, RunManager, RunCompletionStore, TaskControl, VerificationEvidence, CheckpointStore, PatchTools, Tool/ToolRegistry, WorkspaceFs, WorkspaceFileHistory, BackupEncryption, LocalModelManager/Store/Provider, AndroidBuildToolchain, UpdateManager/UpdateInstallPolicy, provider contracts and selected tests.
- This is not yet a claim that every one of the 785 files has been individually read. Remaining UI, peripheral integrations, device-specific layers and test files require subsequent review batches.

## Jarvis requirements used as the filter

- Local coordinator has final authority and checks its own actions.
- Exactness before response; deterministic code for simple operations; no invented success.
- Local personal archive, memory, history and recordings remain on device.
- A model receives only a minimum task-specific excerpt through the coordinator; no direct archive/database access.
- Cloud models Gemini, Groq and GPT have equal authority when enabled; GPT is normally disabled and enabled manually. No model is trusted more than another.
- Cloud transmission of personal archive fragments requires separate explicit approval and a preview of the exact data.
- Every consequential action requires user confirmation; a model cannot expand its own permissions.
- Monitor available phone resource signals. Thermal warning is informational only: Jarvis reports heat/throttling but does not automatically cool or stop the user's task.
- Separate UI responsibilities: first screen **Статистика** is current device/component state; second screen **Аналитика** is task quality, improvement proposals, proposed new skills and unresolved problems.
- Current implementation branch uses Qwen3-8B/llama.cpp as the latest model-runtime direction; earlier Gemma/LiteRT discussions are historical and must not be reintroduced unless the passport/current decision explicitly says so.

## Port decision matrix

| Android Harness subsystem | Decision | Reason |
|---|---|---|
| RunManager lifecycle, persisted run identity, checkpoint/recovery patterns | PORT SELECTIVELY | Needed for long tasks, cancellation, app navigation and recoverable work. Do not copy Harness-specific Telegram, notification, provider-account, or multi-workspace coupling. |
| TaskControl budgets, stop/pause, bounded retries | PORT SELECTIVELY | Enforce time/token/tool/output budgets and explicit stop. |
| AgentEngine plan/act split and tool-call loop | PORT SELECTIVELY | Fits coordinator-driven research → plan → execute → verify, but must remove Full Access bypass and any tool that can evade the Jarvis permission boundary. |
| Tool interface and typed schemas | PORT SELECTIVELY | Typed, allowlisted tool registry is appropriate; no arbitrary shell, root, Shizuku, device-owner or generic remote control. |
| ApplyPatchTool dry-run and whole-patch validation | PORT | Strong foundation for multi-file patch review; augment with immutable snapshot, explicit approval, atomic commit/rollback and independent post-write verification. |
| CheckpointStore / WorkspaceFileHistory | PORT SELECTIVELY | Preserve pre-change state, hashes and restore evidence. Use Jarvis-specific private workspace and storage policy; reject binary edits unless explicitly supported. |
| WorkspaceFs path confinement and strict UTF-8 edit handling | PORT | Relevant to safe file inspection/editing. Keep canonical path/symlink containment and size bounds. |
| VerificationEvidence | PORT SELECTIVELY | Evidence must bind to source revision, exact task, exit status, APK bytes/hash and signature; stale evidence must not imply success. |
| LocalModelStore resumable downloads, integrity checks, model lifecycle serialization | PORT SELECTIVELY | Useful patterns for Qwen GGUF staging and rollback. Do not import Harness model catalog, GPU packages or model choices without validating against Jarvis target/device. |
| LocalModelProvider common LLM contract | PORT SELECTIVELY | Keep a common interface for local and cloud providers, but local coordinator must own routing and data minimization. |
| AndroidBuildToolchain | PORT SELECTIVELY | Investigate for a future Android-on-device toolchain. Do not claim on-device build is available until Android 16 compatibility, storage, SDK/NDK licensing and a real device build are verified. GitHub Actions remains the proven build host for now. |
| UpdateManager | PORT SELECTIVELY | Reuse package/version/signature/hash validation and Android installer handoff. Do not import root/Shizuku silent install paths; installed APK cannot silently replace itself. |
| BackupEncryption | PORT SELECTIVELY | Study authenticated encryption and key derivation only for the explicitly protected Jarvis archive; never upload the key or personal archive. |
| Room database, migration strategy | PORT | Jarvis memory/run/checkpoint persistence needs a migration from current SQLite; preserve user data and test migrations. |
| Provider catalogue, pricing UI, account login, model marketplace | EXCLUDE | Not part of Jarvis's approved product scope; keep only provider adapters needed for configured Gemini/Groq/GPT endpoints. |
| Telegram, Discord, FTP/SFTP, SSH, browser automation, generic plugins/MCP marketplace | EXCLUDE | Unrequested remote surfaces and expanded attack surface. |
| Root, Shizuku, Dhizuku, unrestricted phone shell, FULL_ACCESS mode | EXCLUDE | Violates least privilege and the explicit approval boundary. |
| Harness branding, themes, Canvas, broad chat UI, localization catalog | EXCLUDE | Not required for Jarvis product identity or the approved two-screen information architecture. |
| Subagents / autonomous parallel agents | DEFER | Only consider bounded model review after coordinator permissions, budget and privacy gates are implemented; never let subagents access the archive directly. |
| Always-on wake-word voice, owner recognition, TTS, accessibility | DEFER TO JARVIS PASSPORT | Implement only to the exact approved Jarvis requirements, not by copying Harness features wholesale. |

## Already applied to the Jarvis working branch

- Deterministic task state machine with explicit approval state, bounded plan/events/results and unit tests.
- DurableRunStore binary snapshot persistence with bounds, ID/path validation, integrity of structure, fsync and atomic replacement.
- These are foundational components only; they are not yet wired into MainActivity/Agent runtime or a Room database.

## Mandatory rejection checks before each port

1. Does it give a model unrestricted access to the archive, database, external storage or network?
2. Can it execute a side effect without a fresh user approval?
3. Can it expand permissions, install packages, run shell/root/Shizuku, or persist grants beyond the passport?
4. Does it make an unverified claim about task/build success?
5. Does it send personal data to a cloud provider without preview and explicit approval?
6. Does it mix Statistics with Analytics?
7. Does it create background work that can overheat the device or ignore the user's stop decision?
8. Does it add provider, account, marketplace or remote-control complexity outside Jarvis scope?

## Remaining audit work

- Read all remaining Android Harness implementation files and tests by subsystem, not by copying the full app.
- Compare each candidate port against the exact project passport, including any more recent amendments.
- Add source provenance/license notices for any copied or adapted implementation.
- Implement only approved features on a feature branch; run unit tests, static checks, CI, and a second independent diff/security review before merge.
