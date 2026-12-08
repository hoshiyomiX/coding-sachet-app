# Chat Management Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implement the approved native chat lifecycle and same-thread revert flow.

**Architecture:** Keep atomic per-chat persistence and serialize native mutations in EngineController. Put history, clipboard and edit eligibility policies in focused core helpers; Compose consumes the same state. Persist recovery markers before destructive native RPCs and reconcile uncertain outcomes without retrying writes.

**Tech Stack:** Kotlin, coroutines, kotlinx.serialization, Compose, Codex JSON-RPC, JVM tests and local PRoot runtime.

**Spec:** `docs/superpowers/specs/2026-12-08-chat-management.md`

## Global Constraints

- Native actions require runtime support; no bridge or prompt emulation.
- Pin is local APK metadata. Rename requires a native thread.
- Revert edits the same thread; no fork and no workspace restore.
- Edit requires completed user messages with verified native IDs.
- Delete requires confirmation and preserves project files.
- Legacy JSON remains readable; session cap 100, serialized cap 8 MiB.
- Copy only received, displayed, sanitized text, bounded to 128 KiB UTF-8.
- Provider settings save/test remains outside scope.

## Review Focus

- A late event from a removed turn cannot mutate the new transcript.
- Timeout after native acceptance blocks sending until reconciliation.
- A provider/thread reset invalidates previous turn associations.
- Metadata writes cannot reorder activity or hide pinned archived chats.
- Repeated search pages and session switches cannot import unrelated projects.

### Task 1: Durable chat policies

**Files:** Models.kt, SessionStore.kt, new ChatHistory.kt and ChatHistoryTest.kt under core.

**Interfaces:** Produces ChatSession title/pinned/archived/lastActivityAt/draft/pendingRevert/pendingResend metadata; Message nativeTurnId/nativeThreadId/turnCompleted; chatTitle, orderedHistory, editUnavailableReason and clipboardText policies. Consumed by tasks 2–3.

- [x] Write tests for legacy JSON, stable pin/activity ordering, archive groups, verified edit eligibility and bounded UTF-8 copy without splitting Unicode.
- [x] Run `./gradlew :core:test --offline --console=plain`; expected FAIL for absent interfaces.
- [x] Implement metadata defaults and history/copy policies; preserve old storage limits.
- [x] Run the same command; expected PASS.
- [x] Commit `feat: persist chat metadata and verified turn identities`.

### Task 2: Native lifecycle and revert transaction

**Files:** EngineController.kt, RpcClient.kt, new NativeThreads.kt, EngineTest.kt and new ChatManagementTest.kt under core.

**Interfaces:** Consumes task 1 metadata. Produces native method support state; renameSession(id,title), pinSession(id,pinned), archiveSession(id,archived), searchThreads(term,archived,more), editAndResend(messageIndex,text,confirmed), recoverRevert(), saveDraft(text). Existing deleteSession gains native-first semantics. UI consumes these suspend methods.

- [x] Write real-engine tests against ScriptedProcess for missing capability, native failure, lifecycle cache updates, confirmed native-first delete, search pagination and turn identity persistence including completion-before-response.
- [x] Write revert tests for same-thread prefix, invalid/legacy/busy rejection, failed revert, failed local commit, failed resend, restart and ambiguous RPC outcome; assert workspace unchanged and no duplicate turn/start.
- [x] Run `./gradlew :core:test --offline --console=plain`; expected FAIL for missing APIs.
- [x] Implement nonmutating native capability checks, serialized lifecycle mutations, verified turn association and durable revert recovery.
- [x] Run the same command; expected PASS.
- [x] Commit `feat: add native thread lifecycle and recoverable revert resend`.

### Task 3: Sidebar and message controls

**Files:** MainActivity.kt, ChatScreen.kt, new ChatManagementUi.kt and ClipboardAction.kt under app; core policy regressions as needed.

**Interfaces:** Consumes tasks 1–2; no native protocol logic in Compose.

- [x] Add policy regressions for archive sending/recovery blocking and displayed text conversion.
- [x] Run `./gradlew :core:test --offline --console=plain`; expected FAIL for newly specified behavior.
- [x] Wire sidebar groups/search/actions and active-chat menu; title/project/time rows; composer edit/cancel/confirmation/draft/recovery; visible copy with feedback and bound; compact menu and busy Stop.
- [x] Run `./gradlew :core:test :app:compileDebugKotlin --offline --console=plain -Pandroid.aapt2FromMavenOverride=$PWD/.runtime/audit-build-tools/aapt2`; expected PASS.
- [x] Commit `feat: expose chat history actions and edit resend controls`.

### Task 4: Runtime evidence and final review

**Files:** new tools/chat_management_probe.py; docs/VALIDATION.md.

**Interfaces:** Consumes production RPC contracts and existing isolated PRoot fixture.

- [x] Exercise actual native rename/search/archive/unarchive/delete/revert and same-thread resend with local Responses fixture; no user credentials. Document unavailable native operations precisely.
- [x] Run `python3 -m unittest discover -s tools -p 'test_*.py'` with local SDK/AAPT2; expected PASS.
- [x] Run `./gradlew :core:test :app:assembleRelease --offline --console=plain -Pandroid.aapt2FromMavenOverride=$PWD/.runtime/audit-build-tools/aapt2`; expected PASS.
- [x] Review whole change with a fresh reviewer, resolve important findings with failing regressions then green suite, document actual evidence and remaining device limitations.
- [x] Commit `test: verify native chat management and document validation`.
