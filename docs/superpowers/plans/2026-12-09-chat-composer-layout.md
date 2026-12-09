# Chat Composer Layout Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild the Chat composer around the `opencode-mobile` sibling skeleton so prompt, model, and send/stop remain visible and correctly interactive, while separating metadata loading from coding-task state.

**Architecture:** Keep the current `ChatSessionView` and custom Foundation controls. Its transcript remains a weighted `LazyColumn`; its composer becomes a bounded sibling whose prompt field alone scrolls. Add an independent `metadataLoading` state for native model/mode discovery.

**Tech Stack:** Kotlin 2.2.10, Compose UI/Foundation BOM 2025.08.01, kotlinx.coroutines, Kotlin test, existing custom chat color/control tokens.

**Spec:** `docs/superpowers/specs/2026-12-09-chat-composer-layout-design.md`

## Global Constraints

- Preserve current chat, native tool summary, edit, recovery, model picker, and provider behavior.
- Do not add Material 3 or copy the reference app architecture.
- Do not use `weight()` inside a vertically scrollable composer.
- Keep critical interactive controls at a minimum 48 dp target.
- Device UI automation is unavailable; report source/build verification separately from device validation.

## Review Focus

- A vertically scrollable parent must never measure the critical composer panel to zero; cover with composer policy tests and source inspection.
- Metadata discovery must not make the prompt disabled or change send to stop; cover with an engine state regression test.
- A short viewport must preserve a bounded, usable prompt and control budget; cover with boundary tests for `composerBudget`.
- Existing task `busy` behavior must still render stop and disable editing during an active coding task; cover with existing engine tests and app compilation.
- Model discovery errors and cancellation must clear the independent loading state; cover with the engine test fixture and final suite.

---

### Task 1: Lock down composer and metadata policies

**Files:**
- Modify: `core/src/main/kotlin/app/codingsachet/core/ChatPresentation.kt:36-40`
- Modify: `core/src/main/kotlin/app/codingsachet/core/EngineController.kt:10-27`
- Test: `core/src/test/kotlin/app/codingsachet/core/ChatPresentationTest.kt`
- Test: `core/src/test/kotlin/app/codingsachet/core/EngineTest.kt`

**Interfaces:**
- Produces `AppState.metadataLoading: Boolean`, defaulting to `false`.
- Keeps `composerBudget(viewport: Float): ComposerBudget` as the policy API,
  with a bounded composer and a non-collapsing prompt minimum.

- [ ] **Step 1: Write failing policy tests** asserting a normal viewport has a
  bounded composer, a short viewport does not produce a negative/zero prompt
  area, and an engine metadata operation can expose `metadataLoading` without
  setting `busy`.
- [ ] **Step 2: Run the focused core tests and observe the expected failure**
  against the current budget/state implementation.
- [ ] **Step 3: Implement the minimal policy/state changes** with no UI changes:
  add `metadataLoading` to `AppState` and update the budget calculation to
  reserve the prompt plus two control rows without using a weight.
- [ ] **Step 4: Run the focused tests and then `./gradlew :core:test --console=plain`**; both must pass.
- [ ] **Step 5: Commit** as `test: define chat composer state policies`.

### Task 2: Separate native metadata loading from coding tasks

**Files:**
- Modify: `core/src/main/kotlin/app/codingsachet/core/EngineController.kt:121-181, 669-694`
- Test: `core/src/test/kotlin/app/codingsachet/core/EngineTest.kt`

**Interfaces:**
- Consumes `AppState.metadataLoading` from Task 1.
- Produces `discoverNative()` behavior that sets/clears only metadata loading,
  while preserving the existing native model/mode results and connection
  cleanup behavior.

- [ ] **Step 1: Add a blocking metadata regression test** that starts native
  discovery, observes `metadataLoading == true` and `busy == false`, then
  cancels/cleans up and verifies loading is cleared.
- [ ] **Step 2: Run that test and observe failure** because discovery currently
  enters `idleMutation` and sets `busy`.
- [ ] **Step 3: Replace `discoverNative()`'s global task mutation** with an
  independent loading guard/finally block; retain connection checks, native
  model/mode loading, error reporting, and cleanup safety.
- [ ] **Step 4: Run the focused EngineTest and the complete `:core:test` suite**; all must pass.
- [ ] **Step 5: Commit** as `fix: separate native metadata loading state`.

### Task 3: Refactor Chat into transcript plus anchored composer

**Files:**
- Modify: `app/src/main/java/app/codingsachet/ChatScreen.kt:49-213`
- Modify: `app/src/main/java/app/codingsachet/ChatVisuals.kt:31-58` only if
  semantics/target adjustments are needed

**Interfaces:**
- Consumes `state.metadataLoading` and `composerBudget` from Tasks 1-2.
- Preserves existing `Composer` callback signatures and model picker actions.

- [ ] **Step 1: Add/adjust a source-level regression assertion or policy test**
  documenting that the composer surface has no weighted child inside a
  `verticalScroll`, while the prompt field is the only scrollable composer
  content.
- [ ] **Step 2: Run the relevant core test to establish the pre-refactor
  failure/guard.**
- [ ] **Step 3: Refactor `ChatScreen.kt`** so the transcript remains the
  weighted sibling, notices sit outside the surface, the surface has explicit
  bounded height, and only `BasicTextField` uses an internal scroll state.
  Keep model/send in a fixed row, effort/mode in the secondary row, and make
  model dialog copy use `metadataLoading` rather than `busy`.
- [ ] **Step 4: Compile the app with `./gradlew :app:compileDebugKotlin --console=plain`** and rerun `./gradlew :core:test --console=plain`.
- [ ] **Step 5: Commit** as `fix: anchor chat composer outside transcript scroll`.

### Task 4: Whole-branch verification and acceptance record

**Files:**
- Modify: `docs/VALIDATION.md` only if an existing validation record needs the
  new UI limitation documented; otherwise no source file.

- [ ] **Step 1: Run `./gradlew :core:test :app:compileDebugKotlin --console=plain`** and read the complete result.
- [ ] **Step 2: Inspect the diff for accidental dependency, credential, or
  unrelated behavior changes and verify the pre-existing audit file remains
  unmodified.
- [ ] **Step 3: Record device-validation limits**: no `adb`, `screencap`, or
  `uiautomator` is available, so rendered screenshot acceptance remains
  pending a device run.
- [ ] **Step 4: Commit any validation-only documentation change** only if it is
  required; otherwise leave the source tree with the three implementation
  commits plus the pre-existing untracked audit file.

## Self-review

- The spec's layout, state separation, accessibility target, preservation, and
  verification requirements map to Tasks 1-4.
- Task interfaces use the existing `ComposerBudget`, `AppState`, and
  `discoverNative()` names; no later task relies on an undefined API.
- The main uncovered risks are keyboard/font-scale rendering and real-device
  semantics, explicitly retained in Review Focus and Task 4 because the
  environment cannot run them.
