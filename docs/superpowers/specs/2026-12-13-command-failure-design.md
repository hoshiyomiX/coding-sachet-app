# Command execution failure diagnosis

User request: read the device log, write a plan, execute immediately.

The actual file is `/sdcard/20261213-053131-469-b150d40a.log.txt` (zero in `40a`). It shows Android 36, app UID 10406, Codex 0.174.0. The optional bubblewrap probe fails reading overflowuid; both user turns nevertheless reach completed. Command protocol bodies are deliberately excluded, so this log cannot establish why a specific command failed. The engine currently labels every failed/declined tool as a sandbox failure. Existing policy explicitly selects never/full-access for config, new/resumed threads and turns.

Goal: remove the unsupported sandbox diagnosis, retain actionable sanitized details in the existing terminal, and export bounded metadata that distinguishes runtime signatures from ordinary command failures. Reproduce official command execution with the existing credential-free local provider fixture. Do not claim device execution repaired without evidence.

Approaches: changing sandbox policy again has no evidence and duplicates existing overrides; logging raw output would disclose user data. Selected approach is evidence-based tool failure classification plus safe diagnostic metadata and a real runtime probe. If the probe exposes a runtime fault, extend this plan using its concrete reproduction.

Constraints: preserve all existing root and Chat UI work; no raw command/output/IDs in diagnostic events; no automatic retry of commands; no privilege escalation or payload replacement; ARM64 build scope. Existing terminal details remain bounded/redacted. Device acceptance remains pending without an APK test target.
