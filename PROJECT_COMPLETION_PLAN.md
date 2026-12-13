# Jarvis 2.0 — completion programme

This file is an implementation tracker, not a replacement for the existing project passport. The passport remains the source of product intent and decisions. This document translates the currently visible repository state into engineering gates.

## Product acceptance target

Jarvis 2.0 is a private Android agent that accepts text commands, uses a selected local Qwen-family model and optional configured cloud provider, researches and plans work, creates bounded change packages, verifies them, and only applies approved changes after the user presses **Внести изменения**. Android package installation/update remains an explicit Android user action. No silent self-replacement of the installed APK.

## Hard boundaries

- Repository: `Pruna98/Jarvis-2.0`, branch `main` is the release line.
- Do not merge code or requirements from Jarvis 0.5, Android Harness, or Rokid Bridge.
- No arbitrary shell access for the model.
- Workspace paths must remain canonical-path confined.
- File changes require snapshots, reviewable diffs, explicit approval, and rollback.
- Cloud requests require HTTPS, configured credentials, minimal necessary context, and secret redaction.
- Do not upload personal archive or recordings without explicit user permission.
- A green GitHub Actions run is not proof of on-device model inference or Android lifecycle behavior.

## Completion gates

### G0 — baseline and reproducibility
- [x] Existing Android app compiles in CI and has a signed-release workflow.
- [x] Existing model import pipeline and local llama.cpp runtime scaffold.
- [ ] Record exact passport location and reconcile this tracker with its acceptance criteria.
- [ ] Add dependency/license/security audit and reproducible build metadata.
- [ ] Keep release signing material out of repository and verify secret rotation/handling.

### G1 — durable agent runtime
- [ ] Persist run IDs, goals, plans, current step, checkpoints, tool calls, outcomes, and cancellation state.
- [ ] Resume interrupted runs without replaying completed destructive actions.
- [ ] Enforce time, token, tool-call, output-size, and storage budgets.
- [ ] Add deterministic state transitions and tests.

### G2 — coordinator and planning
- [ ] Separate simple deterministic commands from model-routed tasks.
- [ ] Plan complex tasks into typed steps with preconditions and success criteria.
- [ ] Route to local Qwen or configured cloud model using explicit capability/resource policy.
- [ ] Require approval for external side effects and privileged actions.

### G3 — research and code engine
- [ ] Source-backed research with URL, retrieval time, claim/source mapping, and license awareness.
- [ ] Read/search project files within an allowlisted workspace.
- [ ] Generate structured multi-file patches; reject paths outside workspace and unsafe file types.
- [ ] Produce a human-readable diff and immutable pre-change snapshot.
- [ ] Apply only after the user selects **Внести изменения**; support rollback.

### G4 — verification and repair
- [ ] Run formatting/static checks, unit tests, compilation, and artifact validation.
- [ ] Independently inspect changed files and compare expected vs actual diff.
- [ ] Detect stale verification evidence when source revision changes.
- [ ] Repair only within bounded retries; otherwise stop with exact diagnostics.
- [ ] Never report success without machine-verifiable evidence.

### G5 — build and update
- [ ] GitHub Actions remains the supported Android build host until an Android-compatible on-device toolchain is separately designed and validated.
- [ ] Build debug and signed release from an immutable source revision.
- [ ] Verify package ID, version, signing certificate continuity, APK hash, and artifact provenance.
- [ ] Present update package and let Android Package Installer perform installation after user confirmation.
- [ ] Verify installed version after user returns to the app.

### G6 — on-device validation
- [ ] Install on OnePlus Nord 6 / Android 16.
- [ ] Import a user-selected Qwen3-8B Instruct GGUF; record exact model filename, quantization, source and hash.
- [ ] Verify first token, streaming, cancellation, context handling, repeated inference, memory, thermals, and recovery after process death.
- [ ] Verify chat, encrypted API settings, SQLite migration plan, file approval, build receipts, and failure handling.
- [ ] Test voice, accessibility, and background execution only after their separate permissions and safety design are implemented.

### G7 — optional user-facing capabilities
- [ ] Voice wake-word and foreground listening service.
- [ ] Owner voice recognition, with a privacy-preserving enrollment and fallback.
- [ ] TTS provider integration (ElevenLabs only if explicitly configured).
- [ ] Accessibility actions behind capability allowlists and per-action approvals.
- [ ] Room migration with tested SQLite data migration.
- [ ] Day/night archive, encryption and coordinator-held key policy.
- [ ] News Intelligence as an isolated subsystem, only if retained in the passport scope.

## Current known blockers from repository inspection

- The current tree is a small single-app skeleton, not a complete autonomous development environment.
- `BuildProcessRunner` expects a Gradle wrapper in the workspace; the APK does not bundle Android JDK, Gradle, SDK/build-tools or aapt2. GitHub Actions is therefore the actual build path today.
- The model weights are not bundled or auto-downloaded. The Qwen3 runtime is not validated on a physical OnePlus Nord 6.
- Persistence is SQLite, not Room.
- There is no durable resumable run manager, generalized tool registry, plan mode, patch review/undo UI, or end-to-end instrumentation suite.
- Voice wake-word, always-on microphone, Accessibility service, TTS, archive pipeline and self-update handoff are not present in the current manifest/source tree.

## Working protocol for every implementation batch

1. Read the current source and the relevant passport requirement.
2. Inspect official documentation and at least one independent implementation where applicable.
3. Make the smallest coherent change on a feature branch.
4. Add tests for normal, boundary, failure, cancellation, and security cases.
5. Review the diff independently for path escapes, secret leakage, race conditions, unbounded work, and false success.
6. Run CI. Fix failures before merging.
7. Update this tracker with evidence, not assumptions.
8. Do not mark device-only gates complete without a real device test.
