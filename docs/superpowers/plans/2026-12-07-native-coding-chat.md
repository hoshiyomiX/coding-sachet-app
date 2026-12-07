# Native Coding Chat Implementation Plan

**Goal:** Expose Codex 0.174.0 model/effort, native collaboration modes and compact tool events in Android chat.
**Architecture:** Typed core protocol adapters and capability discovery feed the existing Compose screen. Unsupported capabilities stay unavailable; no prompt-based emulation or implicit file injection.
**Tech Stack:** Kotlin, kotlinx.serialization/coroutines, Compose, Codex app-server JSON-RPC.
**Spec:** Approved conversation design: native features only; Plan maps to plan, Build to default; ask before bridge workarounds.

## Constraints
- No downloads above 10 MB without user approval; tests/builds offline.
- Keep prior audit repairs postponed. Preserve existing session data and sandbox policies.
- Do not push, merge, or publish without a new integration request.

## Review Focus
- Missing/unsupported discovery must not invent capabilities or prevent ordinary chat.
- Model changes must invalidate unsupported effort values.
- Collaboration payload must use native settings and built-in instructions.
- Tool deltas/completions merge by item identity, bounded and secret-redacted.
- Unsupported slash/mention inputs must never masquerade as executed commands.

## Tasks
1. [x] Add protocol models/adapters and regression tests: native metadata, effort validation, mode payload, bounded tool merging and request-input answers. Run tests RED then GREEN.
2. [x] Integrate discovery and per-session selection with EngineController; enable experimental negotiation, handle native clarification requests and compact RPC. Test and compile offline.
3. [x] Add composer selectors, expandable tool cards, clarification UI and a capability-honest command menu. Generic @ file mentions and CLI-only slash commands remain unavailable pending bridge approval.
4. [x] Run complete core/Python tests and Android compilation offline, independent final review and any necessary regression fixes. Record limits and deliver local changes.
