# APK UX and diagnostics Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the approved navigation, Provider, automatic native actions and private app-only Logcat recorder.
**Architecture:** Preserve the existing engine/session model and Foundation Compose UI. Put testable status, diagnostics and navigation policies in core; keep Android capture, persistence preferences and sharing in focused app files.
**Tech Stack:** Kotlin/JVM, coroutines, Compose Foundation, Android Logcat, existing OkHttp and DataStore.
**Spec:** docs/superpowers/specs/2026-12-08-apk-ux-diagnostics.md

## Global Constraints

- Native Codex only for chat actions; no manual capability toggle, prompt emulation, fork or automatic workspace restore.
- Provider model list is passive: no search, selection or per-model action.
- Provider testing never mutates saved configuration, thread/transcript or workspace.
- App-only actual Logcat, 2 MiB/session and three sessions, no secrets or conversation/tool payloads.
- Preserve legacy sessions and uncertain-revert/resend blocking; preserve unrelated worktrees and audit files.
- No merge, push, installation or publication in this implementation task.

## Review Focus

- Delayed draft/catalogue results after session or credential changes must not overwrite newer input.
- Failed metadata/native calls must surface errors without blocking valid actions behind a stale cache.
- Logcat permission loss, unexpected exit and malicious third-party log bodies cannot yield false recording or leaked content.
- Rotation/background capture and session retention must stay bounded and preserve startup/error evidence.
- Provider saves/tests without a selected model must not reset unrelated history or silently choose a catalogue entry.

---

### Task 1: Engine and provider behavior

**Files:** core Models.kt, EngineController.kt, new UiPolicy.kt; app ProviderApi.kt, Stores.kt; core tests.
**Interfaces:** Produce model-optional `Provider.config()`, `appStatus(AppState)`, automatic `discoverNative()`/native action requests, safe `updateDraft(sessionId,text)`, `selectProject(project)`, `ProviderCheck` and host `checkProvider`.

- [x] Write regressions for optional model, idle/error/working status, native action with empty metadata cache, isolated provider checking, delayed draft writes and project context selection.
- [x] Run targeted regressions; expect FAIL for the missing behavior before implementation.
- [x] Implement the interfaces, preserving native turn/recovery gates; expose method/code/stage errors safely.
- [x] Run the complete core suite with `./gradlew -PcoreOnly :core:test --offline --console=plain`; expect zero failures.
- [x] Commit engine/provider changes and record task evidence.

### Task 2: Bounded app-only Logcat

**Files:** new core DiagnosticLog.kt and tests; new app diagnostics AppDiagnostics.kt; Application/Manifest/build revision metadata; engine/RPC event hooks.
**Interfaces:** Consume safe structured event sink; produce `DiagnosticLog` bounded redacted records and Android `AppDiagnostics` session state/list/read/export.

- [x] Write failing tests for own-UID/PID filtering, timestamp boundary, payload suppression, redaction, stack preservation, repeated-event summary, startup/tail retention and three-file rotation.
- [x] Run targeted diagnostics tests; expect FAIL until policy exists.
- [x] Implement recorder with startup handshake, main/crash Logcat process, real exit/error state and explicit file export; emit only metadata events from application/engine.
- [x] Run full core suite and debug Kotlin compilation; expect all tests and compilation pass.
- [x] Commit diagnostics changes and record evidence.

### Task 3: Navigation and Settings

**Files:** MainActivity.kt, new AppNavigation.kt, SettingsScreen.kt, ProviderScreen.kt, DiagnosticsScreen.kt; ChatManagementUi.kt, ChatVisuals.kt, ChatScreen.kt, Stores.kt; focused policy tests.
**Interfaces:** Consume task 1/2 engine and diagnostics APIs; persist theme and drafts; implement overlay-first Back and fixed drawer footer.

- [ ] Write failing behavior regressions for Back precedence, stale draft/session protection and passive provider catalogue state where logic is nontrivial.
- [ ] Run targeted regressions; expect FAIL before policy implementation.
- [ ] Implement approved drawer, project picker, five settings pages, passive auto-loaded catalogue, isolated Test, grouped lifecycle menu and contextual errors. Remove manual native discovery and topbar information line; wrap composer controls and improve contrast/semantics.
- [ ] Run full core suite and debug Kotlin compilation; expect zero failures and successful compile.
- [ ] Commit UI changes and record evidence.

### Task 4: Acceptance and whole-branch review

**Files:** tools native probe where needed, docs/VALIDATION.md and this checklist.
**Interfaces:** Consume final branch and evidence; produce concrete review package and honest device acceptance checklist.

- [ ] Run core tests, 14 existing Python tooling tests, debug compilation and minified release assembly.
- [ ] Probe actual Codex with model-optional config and same-thread revert/recovery; verify no new native regression.
- [ ] Obtain one independent whole-branch review, including Review Focus above; address Critical/Important findings RED→GREEN and rerun the affected suite.
- [ ] Record counts, native/build evidence and physical-device limitations; commit final fixes. Keep branch/worktree for the user; no automatic merge/push.
