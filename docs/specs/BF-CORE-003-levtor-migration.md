# BF-CORE-003 — Levtor migration foundation

Status: LOCKED
Owner: Levtor development
Date: 2026-12-26

## Problem and goal
The recovered BookFlow application compiles but includes large ONNX neural models, automatic scene direction and an outdated UI. Levtor is a simple, reliable offline reader with optional Android system TTS and manually selected relaxing background music.

## Scope
- Retain package app.bookflow.reader and persistent signing certificate.
- Migrate speech service from generated ONNX audio to Android TextToSpeech, maintaining pause/stop/progress and background behavior where supported.
- Remove ONNX model fetching, native library, voice assets and rule-based scene direction only after the new playback path is operational.
- Introduce charcoal/graphite and restrained gold UI palette, replace BookFlow-facing product copy.
- Preserve PDF/DOCX/TXT loading, book permissions and persisted offsets.

## Non-goals
- No neural inference, tokens, dynamic emotional soundtrack, voice casting, cloud API or new document formats.
- No package rename or signing-key rotation.

## Acceptance criteria
1. Existing CI tests and signed APK validation PASS.
2. No neural-model download or ONNX assets in final Levtor build; APK size recorded.
3. Speech can start, pause/resume, stop, and survive navigation as appropriate; device evidence required.
4. Reading and saved position work across process restart; device evidence required.
5. New UI uses charcoal/graphite/gold and does not claim AI features.
6. APK installs as an update over matching prior signing/package installation; physical verification required.

## Regression and privacy
- Verify PDF, DOCX, TXT import, URI permissions, background audio controls, headset interactions and audio focus.
- Keep book text, file URIs and titles out of telemetry.

## Verification
- CI: unit tests, assembleDebug, apksigner, aapt, artifact upload.
- Android physical smoke test: import, narrate, pause, resume, relaunch, upgrade and check saved position.
- Mark physical-only criteria BLOCKED until measured; never infer from successful build.
