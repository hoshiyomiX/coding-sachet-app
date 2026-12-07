# Coding Sachet audit fixes

Binding scope: execute the six-stage repair plan accepted in conversation on
2026-12-07, based on commit 8107fe3. Preserve sandbox defaults, private data,
provider credentials and existing unrelated work. Do not publish a release as
part of these fixes. Device/provider acceptance requires a device and key and
must be reported separately from local tests.

## Task 1: Atomic ZIP import

Files: core Workspace.kt/CoreTest.kt, app Engine.kt/MainActivity.kt.
Write failing regression tests for existing .git/config, normalized duplicate
entries, traversal following valid entries and failing input streams. Extract
into a sibling staging directory, require actual empty destination, validate
every entry, rename only after success, and clean only staging on error.
Move UI import into an Engine-owned busy operation with a captured project.
Run `./gradlew :core:test --console=plain`; expected all regressions pass after
observing their failure on the original implementation. Commit this task.

## Task 2: Task and process ownership

Files: Engine.kt, ProcessTransport (move into core if needed), core tests.
Add regression tests for cancellation during launch, snapshot and turn start;
shutdown from the event collector; stale operations cannot mutate later tasks.
Introduce one operation owner with generation identity and cancellation-safe,
bounded cleanup. Hold busy through shutdown and join the cancelled operation
before allowing another session. Capture session/provider, close late-launched
processes. Separate reader lifetime from shutdown caller.
Run `./gradlew :core:test :app:compileDebugKotlin --console=plain`; expected
green tests and Kotlin compilation (report SDK constraints if unavailable).
Commit this task.

## Task 3: Streaming and persistence

Files: Engine.kt, Stores.kt, core RPC/session serialization helpers and tests.
Add failing tests for byte-size limits (Unicode/escaping), persistence failure
preserving committed data, oversized/malformed frame and EOF. Catch errors at
reader/collector boundaries; serialize with a byte budget below 8 MiB; checkpoint
at a bounded interval and flush at completion/interruption; errors must stop the
task and preserve the last saved session without coroutine crashes.
Run `./gradlew :core:test :app:compileDebugKotlin --console=plain`; expected
green tests and compilation. Commit this task.

## Task 4: Thread recovery and restore

Files: Engine.kt, Workspace.kt, Models.kt and core tests.
Add failing tests for temporary thread IDs, file-to-directory and reverse
transitions, symlink/manual conflicts, and mode-only diff. Persist a thread only
after turn/start succeeds; clear unusable thread IDs without replaying a prompt.
Validate all restore destinations, remove changed paths in dependency order,
preserve external conflicts, display executable mode changes.
Run `./gradlew :core:test :app:compileDebugKotlin --console=plain`; expected
green tests and compilation. Commit this task.

## Task 5: Lifecycle and capacity

Files: RuntimeService.kt, Engine.kt, Stores.kt, MainActivity.kt, Workspace.kt.
Test repeated active/idle task lifecycle and capacity recovery. Wake lock follows
active work, renewed for each task; idle bridge retains foreground notification
without a lock. Add confirmed session deletion and snapshot cleanup which keeps
every snapshot referenced by remaining sessions. Mutations require idle state;
do not remove workspace project files. Test unsafe IDs and shared references.
Run `./gradlew :core:test :app:compileDebugKotlin --console=plain`; expected
green tests and compilation. Commit this task.

## Task 6: CI and acceptance gates

Files: tools/verify_apk.py, Python tests, CI, MainActivity.kt, docs/VALIDATION.md.
Write failing verifier fixtures with manifest/metadata mismatches. Read actual
binary AndroidManifest.xml version code/name, retain metadata checks, wire Python
tests into CI, correct runtime ABI label and historical validation statements.
Run `python -m unittest discover -s tools -p 'test_*.py'` and
`./gradlew :core:test :app:compileDebugKotlin --console=plain`, plus diff checks.
Expected local checks green. Device SAF, process death/background, real provider
and both Android runtime ABIs remain explicitly unverified unless actually run.
Commit this task.

## Review focus

Check ownership across cancellation/EOF/turn completion, lossless failure paths,
symlink and hidden directory behavior, disk-full recovery, referenced snapshots,
and binary XML parsing bounds. Tests must exercise production classes; platform
fakes are permitted only for unavailable Android dependencies. One fresh final
review of the full branch, then fix important findings with regression tests.
