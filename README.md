# Kai Companion

Kai is a floating 3D Shiba Inu Android assistant. Download the APK, install it, open it once, and Kai sets himself up and starts floating.

## Download APK

**Direct download:** https://github.com/trapdoorkid-ctrl/KaiCompanion/releases/latest/download/KaiCompanion-debug.apk

## First run (automatic setup)

1. Install the APK and tap **Open**.
2. Tap **Allow** when Android asks for Microphone permission.
3. Android opens the **Display over other apps** screen. Turn on **Allow display over other apps** for Kai, then press **Back**.
4. *(Recommended)* Kai invites you to enable **Full Device Control**: switch on **Kai** in Accessibility settings, then press **Back**. He wakes up automatically when you return.
5. Kai starts floating. No API key is required.

Android does not allow apps to grant Microphone, overlay or Accessibility permission silently, so those are the only system taps.

## Use Kai

### Sidebar dashboard (always docked on the right)

- A slim dashboard panel is always visible on the right edge of the screen, with Kai's current activity, mood bar, one-tap actions (**Talk**, **Pet**, **Zoomies**, **Wander**, **Sniff**, **Sit**, **Nap**, **Stretch**, **Open Full Dashboard**, **Send Kai to Sleep**) and a **Device Control** card (**Read Screen**, **Screenshot**, **Scroll Up/Down**, **Back**, **Home**, **Enable Full Control** with a live ON/OFF status line).
- Tap the orange **paw tab** on the panel's left edge to collapse it into a small edge handle; tap the handle again to slide it back out.
- **Open Full Dashboard** launches the full-screen dashboard (`dashboard.html`).
- Kai keeps himself in the area to the left of the sidebar while he wanders.

### Natural Shiba behaviors

- **Tap Kai** -> speak a command.
- **Double-tap Kai** -> zoomies: trots across the screen fast, with the gait speeding up to match his travel speed.
- **Drag Kai** -> move him anywhere.
- **Leave him alone** -> he acts like a real Shiba with full-body animation: he stands and breathes, wags and looks around, trots off on a wander (the walk cycle speeds up or slows down with his travel speed), sniff-walks, sniffs the ground, play-bows, sits, lies down, curls up tight for a nap (breathing, ear flicks, tail wag), and wakes with a big stretch. Sitting down, standing up, lying down and getting up are animated transitions, not cut frames. Touching him interrupts whatever he is doing and wakes him up.

### Basic voice commands (work offline, no API key)

- "Open Spotify"
- "Set a timer for 5 minutes"
- "Set an alarm for 7:30 am"
- "Turn on flashlight" / "Turn off flashlight"
- "Play music" / "Pause music" / "Next song" / "Previous song"
- "Go home" / "Go back" / "Show recents" / "Open notifications"
- "Take a screenshot" / "Read my screen" / "Read my notifications" (needs Full Device Control)
- "Tap Downloads", "Long press Photos", "Scroll down", "Type hello into the field" (needs Full Device Control)
- "Hello" / "Good boy"

Kai replies with his real bark/whine sounds and a silent text bubble. There is no robot text-to-speech voice.

### Optional: smarter replies with Gemini

Get a free Gemini API key at <https://aistudio.google.com/apikey>, open the **Kai** app, paste the key, and tap **Save Key**. Kai then runs as a multi-step agent: he reads the screen, taps/types/swipes, takes screenshots he can see, verifies results, and adapts - up to 7 tool steps per request. Without a key (or if Gemini is unreachable) the offline commands still work.

### Optional: Full Device Control (Accessibility)

Open the **Kai** app and tap **Enable Full Device Control** (or use the sidebar button), then switch on **Kai** in Accessibility settings. Through Android's Accessibility framework Kai can:

- **See** the current app: labels, buttons, text fields, scrollable areas, with pixel coordinates; read notifications; take a screenshot (saved to `Pictures/Kai`).
- **Tap** by label ("tap Sign in") or by coordinates, long-press, **swipe**, **drag**, pinch-zoom, **scroll** any direction.
- **Type** into the focused field, clear it, press Enter; copy/paste via the clipboard.
- System navigation: Home, Back, Recents, Notifications, Quick Settings, split-screen, lock screen, power menu.

Safety: destructive buttons (Delete, Remove, Uninstall, Pay, Buy, Purchase, Checkout, Transfer, Send money, Erase, Wipe, Format...) pop up a *"Kai is about to tap ... - Do it / Cancel"* prompt at the bottom of the screen; nothing happens until you tap **Do it** (auto-denied after 30 s). Kai cannot read password fields or secure banking screens, and never types passwords or payment details. Screen text stays on the phone except for commands sent to Gemini when you have a key. Wi-Fi/Bluetooth toggles are not possible for apps on modern Android; Kai opens the right settings panel for you.

## What's inside

- Real-time 3D Kai (`app/src/main/assets/kai.glb`, 8.9 MB, 32-bone rig, original mesh/textures, 22 baked animation clips: `Idle, Sit, LieCurl, Alert, Walk, Trot, SniffWalk, SniffGround, PlayBow, HappyGreeting, TippyTaps, Lie, SitDown, StandUp, LieDown, GetUp, WakeStretch, StretchStand, ShakeOff, HeadTilt, Bark, GivePaw`), driven by the animation graph in `app/src/main/assets/kai.html`.
- Native Android overlay with transparent WebGL (`KaiOverlayService`), curved bezier wander paths, gait cadence streamed to `kai.html` via `window.setSpeed(dp/s)` so paws match real travel speed, facing from travel direction.
- `KaiAccessibilityService`: Full Device Control (gestures, tap-by-text, scroll, typing, clipboard, structured screen read, screenshots, notification capture, destructive-action confirmation gate).
- `DeviceTools`: offline command parser + Gemini 2.5 Flash tool-calling agent (35 tools, multi-step turns, screenshot vision).
- Voice input through Android SpeechRecognizer; no text-to-speech.
- Real Kai bark/whine audio clips under `app/src/main/assets/sounds/`. Every audio file in that folder (`.wav`, `.mp3`, `.m4a`, `.ogg`, `.aac`, `.opus`, `.flac`) is auto-detected at runtime; filenames containing `bark`/`excited`/`awoo`, `whine`/`happy`, `huff`/`sass`, or `pant`/`soft` are preferred for the matching mood, and any other filename still gets used as a fallback.
- Bundled Three.js 0.170.0, so the model and animations load without a CDN.
- Android Gradle Plugin 8.6.1, Gradle 8.9, Kotlin 2.0.20, compileSdk 35, minSdk 26.

## Build from source

The GitHub Actions workflow builds `app-debug.apk` on every push to `main` and uploads it as the **Kai-Debug-APK** artifact. Releases keep the newest APK at the direct download link above.
