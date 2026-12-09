# Long chat context Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Keep long native chats usable with safe compaction, paged local history, durable compact tool activity and broad reply formatting.
**Architecture:** Native Codex remains the context authority. Add core lifecycle/storage/presentation policies, a transactional SQLite repository with an Android driver, and bounded Compose transcript/tool/Markdown views.
**Tech Stack:** Kotlin/JVM, coroutines, Android SQLiteDatabase, Compose Foundation, CommonMark Java/GFM, existing JSON-RPC.
**Spec:** docs/superpowers/specs/2026-12-09-long-chat-context.md

## Global Constraints

- Preserve verified native identities, same-thread revert/resend markers and workspace safety; no automatic prompt replay or fork.
- Observe native auto-compaction, never add a competing APK percentage trigger.
- Transcript windows: at most 50 messages/4 MiB, except a single bounded large message or the active user/assistant pair until verified completion; 100 sessions and 256 MiB serialized records/session with explicit failure.
- Copy only displayed sanitized received data, at most 128 KiB; no HTML execution or automatic image loading.
- Preserve legacy files and unrelated worktrees. No merge, push, installation or publication.

## Review Focus

- Delayed compact acknowledgement or removed-turn events cannot release ownership or alter the wrong transcript.
- Interrupted storage migration and failed writes preserve native-operation markers and all previously committed messages.
- Scrolling old pages, then typing/sending/editing cannot truncate newer unseen messages or use a viewport index as a native target.
- Tool output and cumulative usage cannot leak secrets or masquerade as a precise model-context percentage.
- Malformed/incomplete Markdown and very large tables/streams remain bounded, readable and safe to copy or open links from.

---

### Task 1: Native compaction lifecycle and usage

**Files:** core Models.kt, EngineController.kt, ChatHistory.kt; new ContextState.kt; new ContextStateTest.kt/CompactionTest.kt; ChatScreen.kt context/recovery controls.
**Interfaces:** `PendingCompaction(threadId,originalTurnIds,turnId?,itemId?)`, `ContextUsage(threadId,turnId,lastTokens,totalTokens,modelWindow?,updatedAt)`, `CompactionState`; `compactNative()` and `recoverCompaction()`; `requiresHistoryRecovery` includes uncertain manual compaction.

- [x] Write failing regressions: acknowledgement keeps busy and send blocked, matching context/turn completion releases, foreign/stale events ignored, disconnect keeps durable marker, reconciliation never replays, native usage keeps totals distinct.
- [x] Run targeted core tests; expect failure for missing behavior.
- [x] Implement persisted manual ownership and native event observation, scope auto compaction to verified active turns; expose safe contextual status/errors.
- [x] Run full core tests and commit. Expected: zero failures, existing revert/resend tests retained.

### Task 2: Transactional paged transcripts

**Files:** new core SqlDriver.kt, SqlSessionRepository.kt and tests; Models.kt/EngineController.kt/EngineHost APIs; new app data AndroidSqlDriver.kt; Stores.kt and Engine.kt; ChatScreen.kt paging/stable keys.
**Interfaces:** `SqlDriver.execute/query/transaction`, `SqlSessionRepository.save/history/load/delete/migrate`; `ChatSession.messageOffset/totalMessages/storageRevision`, `Message.localId`; host `loadSession(id,before?)` and `messageAt(id,index)` defaults for existing hosts. Save uses revision checking and updates only supplied rows; explicit truncation must be a repository transaction.

- [x] Write failing real-SQLite tests for >8 MiB transcripts in windows, metadata history, incremental updates, stale revision rejection, rollback, migration replay, disk/record quotas and stable IDs. Add engine tests for paged send/edit/recovery.
- [x] Run regressions against absent behavior; expect failure.
- [x] Implement Android SQLite driver and a persistent Python sqlite3 external test driver; migrate old SessionStore JSON without deleting source files; integrate bounded windows and absolute target positions.
- [x] Run core/app tests and debug compile, commit with zero failures.

### Task 3: Durable compact tool activity

**Files:** NativeChat.kt, Models.kt/EngineController.kt/repository; new ToolPresentation.kt/tests; new app ToolActivity.kt; ChatScreen.kt.
**Interfaces:** NativeTool carries native thread/turn/item identity and truncation metadata; repository persists/loads bounded tool pages; `toolSummary(tools)` returns aggregate status counts.

- [x] Write failing tests for per-turn persistence, mixed status aggregation, MCP/dynamic visible output parsing, truncation and secret splits; approval/questions remain independently accessible.
- [x] Implement stable persisted item updates and bounded paged tool UI with single group expansion and direct item details.
- [x] Run full core/app tests and debug compilation, commit.

### Task 4: CommonMark/GFM replies

**Files:** core build.gradle.kts; new RichMarkdown.kt/tests; ChatHistory.kt visible-copy conversion; new app RichMarkdownMessage.kt; ChatScreen.kt.
**Interfaces:** `richMarkdown(text)` returns safe render blocks/inline spans; `markdownVisibleText(text)` shares parsed text with renderer; `safeMarkdownLink(url)` accepts only http/https.

- [x] Write failing literal fixtures for tables, quotes, nested emphasis/lists/tasks, links, fenced code and incomplete streaming constructs; copy includes visible cells/text and rejects executable links.
- [x] Add pinned CommonMark/GFM dependencies and bounded parse caching; implement Compose blocks, horizontal table/code scrolling, semantic headings and user-activated links.
- [x] Run full core/app tests/debug compile, commit.

### Task 5: Acceptance and independent review

**Files:** tools/chat_management_probe.py, new compaction acceptance probe if needed, docs/VALIDATION.md, this plan.
**Interfaces:** Consume final branch and isolated native/SQLite fixtures; produce concrete build/runtime evidence and device checklist.

- [x] Run full core/app tests, existing 14 Python tooling tests, debug compilation and minified release assembly.
- [x] Force actual native auto/manual compaction with test-only configuration; verify same thread, visible history and workspace safety, event ownership and no APK prompt replay.
- [x] Obtain one independent whole-branch review with the Review Focus above; fix confirmed Critical/Important findings RED→GREEN in one pass and rerun required checks.
- [x] Record honest counts/limits and commit final evidence. Keep branch/worktree; no automatic integration.
