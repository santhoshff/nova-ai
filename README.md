# Nova — Gemini-powered Android voice agent

Floating orb -> tap (or say the wake name) -> bar with camera / share screen / voice pill / mic / close.
Voice + vision via the Gemini Live API. Phone control via an AccessibilityService.

## New in 0.2 (ideas inspired by EricTechPro/jarvis, rewritten from scratch for Android)
- **Safety rules**: risky taps (delete, pay, send, sign out...) need your yes; banking, payment and password
  apps are hands-off; password fields are never typed into; switch "Allow phone actions" off to make Nova read-only.
- **Second brain**: a notes folder is Nova's memory (`AGENTS.md`, `_context/`, `_raw/` read-only, `_research/`).
  Tools: notes_search / notes_list / notes_read / notes_write / remember.
- **Point and draw**: Nova can circle, point an arrow or draw a path on your screen (`point_at`, `draw_path`).
- **Wake name**: hands-free "Nova" using Android's on-device speech recognizer (some phones beep on restart).
- Loop guard: repeated identical tool calls are cut off.

## Build
1. Open in Android Studio (Koala+), sync, run on a physical Android 8+ phone.
   Or push to GitHub: the workflow in `.github/workflows/build.yml` builds `Nova-debug.apk`.
2. In the app: paste your Gemini API key, grant each row, pick a notes folder (optional), tap Start Nova.

## Notes
- Sideloaded + Android 13+: Accessibility may be greyed out. App info > ⋮ > Allow restricted settings.
- Grant mic/camera BEFORE starting Nova (foreground-service types are tied to permissions at start).
- Model name is editable in-app; Google renames preview models often.
- API key is stored on-device for personal use. For distribution, use a backend + ephemeral tokens.
- Coordinates between Nova and Gemini are normalized 0-1000.
- Jarvis is AGPL-3.0; no Jarvis code is copied here, only ideas.
