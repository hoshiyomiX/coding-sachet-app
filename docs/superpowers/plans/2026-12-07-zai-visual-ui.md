# Z.ai Visual UI Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use executing-plans to implement inline.

**Goal:** Apply approved Option A to the existing Android chat.
**Architecture:** Keep Engine APIs; separate presentation helpers, theme/icons and chat composables. Core contains platform-independent Markdown parsing and scroll policy for JVM verification.
**Tech Stack:** Kotlin, native Compose Foundation, existing offline Gradle dependencies.
**Spec:** docs/superpowers/specs/2026-12-07-zai-visual-ui-design.md

## Global Constraints
No downloads above 10 MB without approval. No new dependency or WebView. Native Codex semantics unchanged. No push/merge. No claim of screenshot parity without rendered evidence.

## Review Focus
- Long model names and large fonts must wrap instead of squeezing send/stop off screen.
- Streaming must not drag readers back after they scroll away.
- Unclosed code fences must render during streaming without losing source text.
- Chat switches must not show another chat's draft/tool expansion state.
- Approval and clarification must remain scrollable above the IME.

## Tasks
### Task 1: Presentation policy
Files: core/.../ChatPresentation.kt and test/.../ChatPresentationTest.kt.
Interfaces: MarkdownBlock(kind,text,language), markdownBlocks(text), shouldFollowLatest(atBottom,scrolling).
- [x] Write tests for mixed prose/fences, streaming fence, list/heading and scroll-away behavior; run core tests RED.
- [x] Implement parser/policy and run core suite GREEN.

### Task 2: Native visual shell and conversation
Files: app/.../ChatVisuals.kt, ChatScreen.kt, MainActivity.kt.
Consumes Task 1 presentation helpers; produces Chat(engine,state,modifier), semantic theme tokens, accessible vector controls.
- [x] Apply theme, header/drawer, composer menus, conversation/code/tool rendering and follow policy.
- [x] Compile debug offline and run core/Python suites; inspect structure against source reference. Record unavailable device/screenshot checks.

### Task 3: Review and delivery
Files: docs/VALIDATION.md and this plan.
- [x] Run independent read-only whole-branch review; reproduce/fix important findings, run suite and release R8 offline.
- [x] Record evidence and limits; commit local branch. User authorized local main merge and remote push.
