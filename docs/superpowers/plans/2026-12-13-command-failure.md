# Command Failure Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans. Execute immediately as requested.

**Goal:** Replace unsupported sandbox errors with evidence-based failure reporting and safe diagnostic evidence.
**Architecture:** Classify sanitized NativeTool output into fixed categories. Engine uses the result for UI and metadata; LogcatPolicy allowlists the metadata. Verify unchanged official runtime execution using the local fixture.
**Tech Stack:** Kotlin/JVM, kotlinx.serialization, Gradle, Python local provider, Android ARM64.
**Spec:** `docs/superpowers/specs/2026-12-13-command-failure-design.md`

## Global Constraints

Preserve unrelated changes and detached workspace. No raw command/output/native IDs in logs, no automatic retries, no changes to execution policy/privilege or runtime payload. Device acceptance must be reported separately.

## Review Focus

- Ordinary nonzero exits must not be diagnosed as a sandbox fault.
- Missing output must remain explicitly unknown.
- Inferred completion failure (error object without status) must be reported.
- Log metadata must drop command/output/IDs and unrecognized values.
- Declines and stale events must not silently launch/retry commands.

### Task 1: Failure classification and engine integration

**Files:** create `core/src/main/kotlin/app/codingsachet/core/ToolFailure.kt`; tests `ToolFailureTest.kt`; modify `EngineController.kt`, `DiagnosticLog.kt`, `EngineTest.kt`, `DiagnosticLogTest.kt`.
**Interfaces:** `toolFailureCategory(tool: NativeTool): String`; `toolFailureMessage(tool: NativeTool): String`; fixed categories `sandbox`, `permission`, `missingExecutable`, `runtime`, `command`, `unknown`, `declined`.

- [x] Write classifier tests (ordinary exit1, bubblewrap, proot, permission denied, missing executable, empty output, declined). Write engine tests for failed item, inferred failure, redaction, event metadata.
- [x] Run focused core tests and observe expected missing functionality failure.
- [x] Implement classification, generic actionable UI with actual exit code and terminal-details reference, and tool_failure metadata (kind/status/category/exit code only). Extend LogcatPolicy allowlist.
- [x] Run full core tests; expected zero failures.

### Task 2: Runtime reproduction and ARM64 verification

**Files:** existing `tools/execution_policy_probe.py`; update `docs/VALIDATION.md` and execution ledger.
**Interfaces:** reuse existing local-provider protocol probe, no secrets required.

- [x] Run probe with `.runtime/probe/rootfs/usr/local/bin/codex` and `.runtime/probe/rootfs`; expect command output and workspace write success on new and resumed threads, record host scope.
- [x] Run Minimal/Standalone Android unit tests and assemble ARM64 debug APKs using configured SDK/aapt2. Expected BUILD SUCCESSFUL.
- [x] Review whole change with fresh reviewer, fix important findings with regressions, record limitations. Preserve uncommitted mixed baseline rather than committing unrelated work.
- [x] Report concrete findings, plan path, tests and device limitations. Do not label command execution repaired on the APK solely from a Termux probe.
