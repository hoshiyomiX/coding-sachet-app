# APK navigation, Provider and diagnostics

The user approved the conversational redesign after auditing the installed APK at d036c6f. Implement it in native Compose without changing Codex transcript/workspace safety or introducing command emulation.

## Accepted behavior

- An idle app shows green Ready, including initial open, completion, Stop and intentional disconnect. Connecting/Processing/Streaming describe current work; real errors are red. Ready does not certify provider compatibility.
- Remove the global persistent information line beneath the top bar. Show errors beside the operation with expandable sanitized method/code/stage details; installation and tool progress belongs in Runtime settings.
- Native actions run without a manual capability discovery control or an empty capability-cache gate. Load model/effort/mode metadata automatically for selection or sends that need it; metadata errors cannot block unrelated lifecycle actions. Unsupported native RPCs produce errors; no silent emulation or automatic retries. Preserve idle, archive, verified turn identity, confirmation and recovery gates.
- Drawer: project selector, New chat, Search, pinned/recent scrolling history; Archive and Settings remain reachable in a fixed footer. Project selection opens existing project context without creating a new chat on every tap. Project creation/ZIP import lives in its selector. Exclude the legacy connection-check project from navigation without deleting files or histories. Remove cleanup and Close from the drawer.
- Separate Chat/Files/Changes destinations from the chat lifecycle menu. Lifecycle actions are Rename, Pin, Archive/Restore, Compact and a separated red Delete. Back dismisses overlays first, then returns from settings/subpages or Files/Changes to chat.
- Settings contains Provider, Runtime & coding tools, Appearance, Storage and Diagnostics. Persist system/light/dark appearance. Storage owns confirmed unused-snapshot cleanup.
- Provider contains Base URL, masked API key, Test connection, Save and a passive, unfiltered list of available model names. No selected-model field, model search, model row action or selection. Load the catalogue automatically for valid credentials; distinguish loading, empty and failure. Model selection remains per chat in the composer. Saving does not require a model; retain legacy model configuration only for compatibility until a chat explicitly selects a model.
- Testing unsaved provider values must not save credentials, reset thread identity, add diagnostic chat messages, install runtime or create connection-check. Catalogue verification and Responses compatibility are separate. Probe Responses only with a model already known from the active chat/legacy configuration; otherwise explicitly report untested. Never silently select a catalogue entry.
- Persist composer drafts while typing, retaining them across navigation, session changes and recreation. Save versioned snapshots without replacing live input; newer input arriving during a suspended write must be committed before dirty state clears. Do not replace a newer draft with a delayed write for a previous chat. Keep existing same-thread revert and durable uncertain-resend recovery.
- Keep controls usable on narrow screens, with IME and large fonts; truncate long header labels, wrap composer controls, use 48dp touch targets, adequate contrast and selected-state semantics.

## App-only Logcat

Start one recorder from Application startup before creating the engine. Read actual Android Logcat main/crash buffers continuously, filtered to Coding Sachet UID/PID and session start. Navigation and rotation share a session; a restarted process begins a new file and retains previous sessions. No READ_LOGS permission and no unrelated app/system dump.

Store at most 2 MiB per session and three sessions (6 MiB total), preserving startup metadata and recent records, with explicit truncation/repetition markers. Header contains APK version/build revision, Android/ABI, Codex version, time and session ID. Emit safe structured lifecycle/navigation/provider/runtime/RPC/error/duration events through Android Log into the same stream, never per-delta payloads. Do not write keys, authorization values, prompts/responses or raw tool output. Redact before persistence; preserve useful exception types/stack frames. If Logcat is denied, exits or produces no readable startup evidence, report red failure instead of claiming recording. Diagnostics can inspect current/previous files and explicitly save/share .log; never upload automatically.

## Implementation choices

Keep existing Foundation Compose dependencies and introduce focused navigation/settings/diagnostics components. A direct HTTP provider probe checks endpoint compatibility without touching the Codex conversation; native chat remains the separate end-to-end check. The recorder accepts only safe structured app events and runtime/exception metadata from the app UID, suppressing arbitrary message bodies so third-party logging cannot disclose conversation content.

Model-less Provider saves preserve the legacy model; only a changed normalized endpoint/model invalidates the active native thread. After active-chat deletion, prefer another unarchived chat in the selected project, then another visible chat; never select connection-check or leave project/session mismatched. Recorder startup removes orphan atomic-write files; temporary replacements share the 6 MiB budget, evicting the oldest prior session when needed while retaining the current startup/tail.

## Acceptance

JVM regressions cover idle/error status, model-optional configuration, automatic native requests, provider-test isolation, durable drafts, project selection, safe Logcat parsing/redaction/rotation and recovery preservation. Compile debug and assemble the minified release fixture; run existing Python and native protocol probes. Record limitations honestly: actual APK Logcat permissions, rendered layouts, Back/IME/TalkBack and production-provider compatibility require device acceptance when no device automation is available. Do not claim those checks from a source/build audit.
