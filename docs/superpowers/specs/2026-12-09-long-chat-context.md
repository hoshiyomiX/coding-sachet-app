# Long chat sessions, native compaction and rich replies

Approved conversational design: implement native compaction lifecycle first, transactional paged session storage, persisted tool activity per turn, and CommonMark/GFM rendering. Native Codex owns model context and automatic compaction. The APK owns its visible transcript. These are separate resources.

## Behavior and boundaries

- Manual compact acknowledgement is not completion. Persist a marker before `thread/compact/start`; retain ownership until a verified terminal event or reconciliation. Timeout/disconnect/restart blocks conflicting actions without replaying the request. Automatic compaction is observed in the active native turn; do not add a competing percentage trigger.
- Display native last-request and cumulative token usage separately. Only display a context window when native reports one; invalidate stale usage after thread/model/revert changes. Never equate a cumulative token total or local byte count with current model occupancy.
- Preserve the same native thread, verified native turn identities, durable pending revert/resend, exact prompt recovery, and workspace snapshots. Compaction does not remove visible messages or restore workspace files. No fork, prompt-based compact emulation, blind retry, slash dispatcher or generic @file support.
- Use a SQLite repository with per-message rows, metadata-only history and bounded transcript windows. Read at most 50 messages/4 MiB per window (a single bounded large message may exceed the window budget). Keep an active user/assistant pair together until both have durable verified completion metadata, then return to the browsing window. Persist only changed rows in one transaction. Preserve a 100-session count limit and an explicit 256 MiB serialized-record budget per session; never silently delete transcript to meet a quota.
- Stable local message IDs and absolute stored positions survive pagination. Editing a visible message uses its stable identity and verified native turn, never a viewport index. Truncation and pending recovery metadata commit atomically. Legacy JSON migration is transactional/idempotent; keep original files until committed and preserve corrupt/unreadable records as errors rather than silently discarding them.
- Persist received sanitized tool activity with thread/turn/item identity, statuses, duration and exit code. Group by turn, show aggregate progress/failure, and load more details explicitly. Mark bounded output truncation. Approval and questions remain outside collapsed activity. Copy only received displayed sanitized data within the existing 128 KiB clipboard bound.
- Use a pinned CommonMark parser with GFM tables/strikethrough/task lists and Compose rendering: headings, emphasis, nested lists, quotes, links, rules and code. No WebView/HTML execution or automatic remote-image loading. Links open only on user action with http/https schemes. Partial streaming Markdown remains readable. Copy uses the same parsed visible-text representation.
- Bound formatting to 128 Ki characters, 4,096 converted nodes, depth 24 and tables of 128 rows/32 columns; retain oversized content as complete plain text. Display 24 rich blocks or 16,000 plain/code characters per page, preserving Unicode pairs. Cache at most eight documents within a 1 MiB weighted source budget; render parsing runs away from the UI dispatcher. Copy applies to the displayed section, with separate code copy for code sections.

## Approach

Raising the monolithic JSON limit would retain full-history serialization and memory growth, so the approved approach uses paged SQLite storage. Extending the small handwritten Markdown parser for each new syntax would duplicate a grammar; use CommonMark/GFM and a focused rendering model instead. Keep existing Compose, coroutine and native RPC patterns.

## Acceptance

Regressions cover early/stale native events, compact request versus completion, timeout/restart, independent cumulative/last usage, paged sessions beyond 8 MiB, interrupted migration, transactional rollback, stale windows, stable edit targets, persisted tool groups and truncation, incomplete Markdown and safe copy/links. Use a real SQLite test driver, deterministic native transport tests and a real Codex isolated fixture with a low test-only compact threshold. Run core/app tests, tooling tests, debug compile and minified release assembly. Device layout/IME/TalkBack and production-provider compaction require explicit device acceptance; no unsupported success claims.

No merge, push, APK installation or publication is part of this implementation request.
