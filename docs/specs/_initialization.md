# Levtor initialization — 2026-12-28

- LoloscarPrr/Bookflow, feature/levtor-simplification, d65220454584e71442b8f5684c447d2498950b3e. Base for rollback is this commit.
- app.bookflow.reader, 0.2.0-alpha18 (22), minSdk 26, target/compile 35, Media3 1.9.0. Preserve the canonical certificate documented in docs/SIGNING_PERSISTENTE.md.
- Read AGENTS.md, TLC, docs/BOOKFLOW_BLUEPRINT.md, BF-CORE-003 and BF-NARRATION-001 through 003. The Levtor decision supersedes the original neural/scene requirements. Music remains out of scope.
- GitHub Actions #80 (52019652170) PASS for unit tests, assembly, package, certificate and upload. The Android adapter was disconnected. NarrationPlaybackService still generated audio through RuleBasedSceneDirector and OfflineNeuralVoiceRenderer. Local Gradle/SDK UNAVAILABLE. Physical checks NOT RUN.
- Inspect MainActivity, DocumentTextLoader, BookSessionStore, playback service/state, adapter, manifest, Gradle, workflow and tests. Preserve PDF/DOCX/TXT, URI permission, private per-URI offsets, audio preferences and sanitized diagnostics.
- Risks include stop while loading (unknown length resets progress), stale callbacks, book switches, delayed prefetch, missing local voices and stale downloaded assets. Proposed spec BF-NARRATION-004 under BF-CORE-003.
