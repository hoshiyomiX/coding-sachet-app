# Coding Sachet — Option A

Approved in conversation: strict visual similarity to chat.z.ai, implemented in native Compose with Coding Sachet identity and existing Codex capabilities.

## Reference and limits
Public frontend prod-fe-1.2.82 CSS/JS was inspected, not a rendered browser. Reference: chat.z.ai; assets index-DWgxBC0m.css, ComposerDock-D818ad5C.js, InputModelSelector-j8HpboZW.js. Palette, 24 px composer corners, 712 px maximum content width, 12–16 px mobile gutters and compact footer are source-derived. Android dimensions use dp/sp; screenshot equivalence remains unverified without browser/device rendering.

## Approaches
User selected A: close visual reconstruction in Compose. A looser native adaptation would be cheaper but diverge more. A WebView would change the runtime architecture and is excluded.

## Design
Dark-first semantic palette with light counterpart. Thin header, navigation drawer, quiet project/status text; Files and Changes remain accessible in the overflow. Drawer contains new chat, project actions, history, settings and contextual delete. Composer has input above compact model/effort/mode controls, circular monochrome send/stop; model/effort menus open separately. Empty chat centers greeting and composer; active chat anchors composer above the keyboard. Content caps at 712 dp.

User messages are right-aligned bubbles; assistant prose is open on canvas. Render fenced code independently with horizontal scroll and copy, plus paragraphs, headings, lists and inline code/emphasis. Current tool cards belong inline before the latest assistant response, not in a separate activity panel. Do not fabricate historical tool records. Clarification and approval remain reachable within the scrollable conversation. Follow streaming only while already at the bottom; provide jump-to-latest after user scrolls away.

## Constraints
Keep RPC, approvals, sandbox and native capability semantics unchanged. No emulation of unsupported slash commands or file mentions. No downloads above 10 MB without approval; cached offline build only. No merge/push requested. Preserve existing audit document and defer old audit fixes. Controls retain at least 48 dp touch areas, narrow screens wrap, and IME/safe-area insets are respected. Validate 360/390/412 dp and tablet/landscape/large font on a device when available; do not claim unperformed visual checks.
