# App Logcat Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Export detailed Coding Sachet diagnostics with credentials redacted.
**Architecture:** Expand the core Logcat policy to UID scope and preserve record metadata. Share a credential redactor between Android capture and runtime stderr, retaining bounded storage.
**Tech Stack:** Kotlin, Android Logcat, JUnit, Gradle.
**Spec:** docs/superpowers/specs/2026-12-10-app-logcat-design.md

## Global Constraints

- Preserve unrelated changes and the audit document; no commit/push.
- Keep 2 MiB per session and existing rotation.
- Do not log protocol bodies or intentionally record conversation content.

## Review Focus

- Other UID and pre-session records must be rejected.
- Same-UID child PID and all log priorities must be accepted.
- Registered credentials, authorization headers and token assignments must be redacted.
- Exception causes and frames must retain diagnostic detail.
- Oversized stderr records and failed capture must remain bounded and visible.

### Task 1: Core capture policy and redaction

Files: core/src/main/kotlin/app/codingsachet/core/DiagnosticLog.kt; new DiagnosticRedactor.kt; core/src/test/kotlin/app/codingsachet/core/DiagnosticLogTest.kt.
Interfaces: DiagnosticRedactor.register(secret: String), redact(text: String): String; LogcatPolicy accepts a shared redactor, preserves UID/PID/TID.

- [x] Add tests for UID scope, priorities, metadata, exception details and redaction; run and observe failure.
- [x] Implement credential redaction and expanded Logcat policy; preserve structured-event allowlisting.
- [x] Run DiagnosticLogTest and TurnDiagnosticsTest.

### Task 2: Android capture and runtime integration

Files: AppDiagnostics.kt, DiagnosticsScreen.kt, Engine.kt, EngineController.kt and EngineTest.kt.
Interfaces: EngineHost.diagnosticStderr(line: String); AppDiagnostics.registerSecret(secret: String), runtimeLine(line: String).

- [x] Register provider keys before use; capture UID-wide main/system/crash buffers with all priorities, no PID filter.
- [x] Log bounded stderr through the host, preserve exception chains, redact before Android Log and before disk.
- [x] Update export description to match actual scope and redaction limits.
- [x] Verify core tests, Android compilation/unit tests and git diff --check; record environmental blockers honestly.
