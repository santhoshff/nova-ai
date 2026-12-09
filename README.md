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

## 0.3 security & behaviour
- API key: encrypted (AES-256, Android Keystore). No backups. HTTPS only, system CAs only. Not debuggable.
- Risky taps, calls and SMS: an on-screen Allow/Deny prompt that only your tap can approve (the model cannot approve itself).
- No SEND_SMS / CALL_PHONE / QUERY_ALL_PACKAGES permissions: calls and SMS open the dialer / messages app.
- Hands-off apps: banking, payments, passwords, Settings, package installers. Password fields are never read or typed into.
- Card numbers, OTPs and PINs are masked in screen text and notifications before they go to Gemini.
- Untrusted-content rule in the prompt (screen / notification text is data, not commands); mic closes after 2 quiet minutes.
- Wake name: offline Vosk keyword spotting (no beeps, audio stays on the phone until the name is heard).
  The build downloads vosk-model-small-en-us-0.15 into the APK (see .github/workflows/build.yml).
- Faster: shorter prompt, notes cache, 50 ms mic chunks, quicker end-of-speech detection, new screen returned with each action.
- Orb: drag it anywhere (snaps to the edge); tap for the bar; drag the bar and it turns into a ball.
