# Chat Composer Layout Design

## Intent

Make the Coding Sachet chat screen behave like a dependable mobile coding-chat
surface, using `beppe2880/opencode-mobile` as the skeleton reference. The
prompt editor, model selector, and send/stop action must have a measured,
visible layout and reliable 48 dp interaction targets while preserving the
existing chat, native tools, model picker, edit, and recovery behavior.

## Goals

- Keep the transcript in a weighted `LazyColumn` and keep the composer as its
  sibling, outside the transcript scroll container.
- Allow only prompt text to scroll/grow inside a bounded composer surface.
- Keep model selection and send/stop controls visible in a fixed row.
- Keep effort and mode controls available without letting them collapse the
  critical prompt/model/send controls.
- Separate native metadata loading from the coding-task `busy` state.
- Add regression coverage for composer sizing policy and metadata state.

## Non-goals and anti-goals

- Do not copy the reference app's KMP/MVI architecture or add Material 3 just
  for this repair.
- Do not change provider credentials, persistence, tool summaries, or native
  protocol behavior beyond the loading-state separation.
- Do not make a control visually transparent while leaving its hit target in
  the layout.

## Constraints

- Keep the current Foundation/Compose dependencies and visual token system.
- Preserve existing Indonesian labels and current chat actions.
- The reference app is a skeleton/layout reference, not a source to copy.
- Device screenshot and accessibility automation are unavailable in this
  environment; source tests and APK compilation are required, with device
  validation reported separately.

## Approaches considered

1. **Structural hybrid (chosen):** keep the current app architecture and
   custom controls, but adopt the reference's transcript/composer sibling
   structure, bounded multiline input, stable rows, and explicit loading state.
   This fixes the measured-zero weighted child with the smallest risk.
2. **Material 3 migration:** use `Scaffold`, Material text fields, buttons, and
   bottom sheets. This would be more standard but introduces a broader visual
   and dependency migration unrelated to the root measurement bug.
3. **Custom adaptive measurement layout:** use a bespoke measuring layout for
   every keyboard/font/viewport case. This adds complexity before the simpler
   sibling structure has been verified.

The structural hybrid is selected because it matches the reference skeleton,
does not add dependencies, and preserves the project's existing behavior.

## Design

The chat body is a column containing a weighted transcript region followed by
an anchored composer. The composer surface has explicit bounded height; its
prompt field has its own vertical scroll and bounded input height. The model
selector and send/stop icon remain in a non-weighted row, with effort/mode in a
secondary row. Notice text is outside the weighted prompt panel so it cannot
make the critical controls measure to zero.

Native discovery sets `metadataLoading` only. It must not set `busy`, disable
the prompt, or change send into stop. Coding operations continue to own
`busy`; model/effort/mode controls may disable only while metadata is loading,
while send remains governed by the existing task and prompt guards.

## Acceptance

- No `weight()` is used inside a vertically scrollable composer.
- Prompt, model, and send/stop have real measured bounds and 48 dp targets.
- Metadata discovery reports independently from coding-task activity.
- Existing core tests and app Kotlin compilation pass.
