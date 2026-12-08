# Chat management

Implement the approved conversation design: native rename, archive/unarchive,
delete, title search and same-thread edit/resend; local persistent pin; visible
prompt/response/code/expanded-tool copy. Existing settings save/test is outside scope.

Native actions must be gated by runtime support. Unsupported actions remain
disabled with reasons, with no prompt or bridge emulation. Rename requires a
native thread. Delete requires confirmation and preserves project files. Local
chats without a native thread may be deleted locally.

Persist backward-compatible title, pin, archive and activity metadata, plus
verified native turn IDs and completion state. Never infer IDs from position.
Legacy messages without IDs cannot be edited. Sort by activity, not metadata
file modification time; pinned and archived groups must survive restart.

Edit/resend requires an idle, unarchived thread and a completed user turn with
a verified ID. The user edits in the composer and confirms removal of the
selected turn and every later turn. Persist an operation marker before native
`thread/revert(threadId,beforeTurnId)`, then persist the local prefix before
sending the edited prompt on the same thread. No fork. Workspace files and
snapshots are never automatically restored by revert.

Native revert failure leaves local transcript untouched. Uncertain outcomes
(timeout/disconnect/process death) require native reconciliation before sending.
After native success a local write failure blocks sending until recovered.
Failed resend retains the prefix and recoverable edited draft. No automatic
retry. Copy uses only received, displayed, sanitized text and a bounded clipboard
payload; hidden data and secrets are excluded. No model request for copy.

Keep a separate durable resend marker until a verified terminal turn or a
definitive rejection is committed. After timeout/restart, compare the native
prefix and at most one replacement turn, verifying its ID and exact prompt;
recover only user/assistant text. Active, mismatched or additional native turns
keep sending blocked. Recovery never repeats revert or sends another prompt.

Sidebar: new chat, native title search, pinned, recent, archive, projects,
settings. Rows show title/project/activity and expose lifecycle actions. Active
chat exposes the same actions plus native compact, files, changes and status.
Busy connection UI offers Stop. Model/effort/mode, approvals and questions stay
native. Generic slash and @file dispatch remain unsupported.

Validate migration, persistence limits, sorting, native gating, ID association,
revert ordering/failures/restart, visible-copy bounds, Android compilation and
actual Codex runtime where available. Document device/provider limits honestly.
