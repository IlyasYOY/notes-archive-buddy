# Notes Archive Buddy

We develop the Android and native Mac apps. Read README.md, docs/PRODUCT.md, docs/STATUS.md and the relevant client guide first. For sync, read docs/SYNC.md. For publishing, read docs/RELEASE.md.

- Work in a separate worktree using Make and uv. For shared code, run make check and verify both clients. Report any checks you skipped. Update docs/STATUS.md when checks change.
- Before merging, wait for both required checks on the latest PR revision. After a Mac-only merge, follow the macOS push run and skip Android builds. After an Android-only merge, track the Android push run for that exact main SHA through publication and verify the release. Do not wait for macOS signing or rerun Mac jobs for an Android release. Report any independent CI failure separately.
- Never open the personal archive. Do not send frames, recognized text, keys or logs to external services or chat. Do not activate a physical camera without the owner's specific consent. Use fictional pages and a dedicated test emulator.
- Only the owner may initiate paid recognition. Use make test-model with a mock API and mock keys. Automatic capture, import and sync must never call the API.
- Preserve originals and history. Leave unknown fields blank. Never fill them with guesses or test expectations. Never use the capture year as the year of an entry.
- Keep data under var/ and weights under var/models/, outside Git. Documentation may include verified screenshots of fictional data and anonymized statistics.
- Do not change keys, GitHub settings, repository visibility, history or remotes. Commits, merges, pushes, PRs, cloud environments and releases each require explicit instructions. Before publishing, check author email addresses, history, attachments, artifacts and CI logs.
