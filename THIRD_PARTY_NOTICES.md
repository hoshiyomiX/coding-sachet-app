# Runtime components

Runtime binaries are fetched only from the pinned locations and SHA256 values in `runtime-lock.json`, not committed to this repository.

- Codex CLI: OpenAI Codex, Apache-2.0. Preserve upstream LICENSE and NOTICE when packaging a release; source tag `rust-v0.174.0` in `openai/codex`.
- PRoot / Termux PRoot: GPL-2.0-or-later. The pinned Termux package copyright notices are copied into generated runtime assets when available. A redistributable release must also provide the corresponding source and build changes as required by its license.
- talloc: LGPL; retain package copyright and applicable corresponding source/relinking materials.
- libandroid-shmem: retain the exact package copyright/license notice from the pinned package.
- Ubuntu base: contains components under multiple licenses. Guest `/usr/share/doc/*/copyright` and applicable license texts remain in the root filesystem. Distribution requires review of source availability obligations for the exact included packages.
- Gradle wrapper and app dependencies retain their respective upstream licenses. Gradle wrapper jar is unmodified.

`tools/prepare_runtime.py` extracts available Termux copyright/license files into `assets/runtime/notices`. This index is not a complete license audit. Before phase F distribution, package the Codex LICENSE/NOTICE and satisfy source-offer/corresponding-source obligations for the exact runtime binaries. No claim of completed release compliance is made here.
