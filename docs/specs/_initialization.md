# Levtor initialization — 2026-12-26

- Repository: LoloscarPrr/Bookflow
- Working branch: feature/levtor-simplification
- Base: audit/phase-1-1-safe-foundation at 22a07030882efcdb0888ab3fcbbacbbe65a23b48
- Android applicationId: app.bookflow.reader; versionCode: 22; versionName: 0.2.0-alpha18; minSdk 26; targetSdk 35.
- Blueprint: docs/BOOKFLOW_BLUEPRINT.md is historical BookFlow intent. Current explicit user decision supersedes its neural-AI and adaptive soundtrack requirements for Levtor.
- Relevant modules: MainActivity.kt, NarrationPlaybackService.kt, OfflineNeuralVoiceRenderer.kt, RuleBasedSceneDirector.kt, app/build.gradle.kts, .github/workflows/android-debug.yml.
- Baseline: GitHub Actions run 52018502487 PASS, including unit tests, APK assembly, package/signature verification and artifact upload. Physical device testing NOT RUN.
- Persistence constraints: preserve package ID, signing certificate, saved book URI and narration offset, existing user data.
- Scope: gradual migration to system TTS and user-controlled relaxing background audio; charcoal/graphite/gold theme. Avoid removing neural pipeline until replacement compiles and playback is tested.
- Active spec: BF-CORE-003.
