# BF-NARRATION-004 — Levtor offline playback

Status: LOCKED
Owner: Levtor development
Date: 2026-12-28

## Problem and outcome
The existing adapter is not connected to the player. Use an installed local Spanish Android voice for bounded WAV segments while Media3 retains the session, speed, volume, focus and system controls. Keep visual reading usable without a voice.

## Scope and limits
Change the speech adapter, playback service, progress logic, reader status, manifest, tests, build and CI. No music, new formats, cloud narration, key or package changes. Keep reading permissions and bookflow_session offsets, including during loading and explicit PDF seeks. Use only app-private temporary audio. Keep diagnostics free of book data. No migration of visual scroll state.

## Acceptance and regression plan
1. Initialize only on request. Reject network-only, uninstalled or non-Spanish voices. Time out and clean up cancellation, errors and obsolete audio. Show actionable Spanish feedback.
2. Play via the existing MediaSessionService with at most three segments ahead. Verify Android synthesis to file and playback, pause/resume, switching and stop with a test-only offline engine in a disposable emulator. This test checks transport, not voice quality.
3. Preserve per-book progress across pause, switch, seek, stop, rewind, completion, unknown length and teardown. Check chunking, offsets and file lifecycle with JVM tests. Retain loaders, permissions, speed/volume and privacy protections.
4. After the replacement compiles and playback smoke passes, remove neural runtime, fetching, scene director and model assets from the build. Check stale asset exclusion and inspect packaged entries. Rollback remains in Git at d652204.
5. Actions runs unit tests and verifies signed debug package app.bookflow.reader, version 0.3.0-alpha01 (23), existing certificate, bytes, checksum and upload. Rename launcher and session to Levtor.
6. Physical checks include upgrading from matching alpha18 without uninstalling, opening PDF/DOCX/TXT, reloading after process death, Spanish pronunciation in airplane mode, headset, focus, lock screen and navigation. Mark BLOCKED until device evidence.

Record PASS or BLOCKED for each item with evidence. BF-CORE-003 remains the parent migration spec.
