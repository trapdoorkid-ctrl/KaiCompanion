# Kai Companion

Kai is a floating 3D Shiba Inu Android assistant. Download the APK, install it, open it once, and Kai sets himself up and starts floating.

## Download APK

**Direct download:** https://github.com/trapdoorkid-ctrl/KaiCompanion/releases/latest/download/KaiCompanion-debug.apk

## First run (automatic setup)

1. Install the APK and tap **Open**.
2. Tap **Allow** when Android asks for Microphone permission.
3. Android opens the **Display over other apps** screen. Turn on **Allow display over other apps** for Kai, then press **Back**.
4. Kai starts automatically and floats on your screen.

Android does not allow apps to grant Microphone or overlay permission silently, so those are the only two system taps. No API key is required to start.

## Use Kai

### Sidebar dashboard (always docked on the right)

- A slim dashboard panel is always visible on the right edge of the screen, with Kai's current activity, mood bar, and one-tap actions: **Talk**, **Pet**, **Zoomies**, **Wander**, **Sniff**, **Sit**, **Nap**, **Stretch**, **Open Full Dashboard**, and **Send Kai to Sleep**.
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
- "Take a screenshot" / "Read my screen" (needs optional Screen Control)
- "Hello" / "Good boy"

Kai replies with his real bark/whine sounds and a silent text bubble. There is no robot text-to-speech voice.

### Optional: smarter replies with Gemini

Get a free Gemini API key at <https://aistudio.google.com/apikey>, open the **Kai** app, paste the key, and tap **Save Key**. If you skip this, basic voice commands still work. If Gemini is offline, Kai falls back to basic commands.

### Optional: Screen Control

Open the **Kai** app and tap **Optional: Enable Screen Control**, then turn on Kai's accessibility service. This is only used when you ask Kai to read the screen, take a screenshot, or press Home/Back/Recents/Notifications. Screen text stays on the phone except for commands sent to Gemini when you have a key.

## What's inside

- Real-time 3D Kai (`app/src/main/assets/kai.glb`, 8.9 MB, 32-bone rig, original mesh/textures, 22 baked animation clips: `Idle, Sit, LieCurl, Alert, Walk, Trot, SniffWalk, SniffGround, PlayBow, HappyGreeting, TippyTaps, Lie, SitDown, StandUp, LieDown, GetUp, WakeStretch, StretchStand, ShakeOff, HeadTilt, Bark, GivePaw`), driven by the animation graph in `app/src/main/assets/kai.html`.
- Native Android overlay with transparent WebGL (`KaiOverlayService`).
- Voice input through Android SpeechRecognizer; no text-to-speech.
- Gemini 2.5 Flash tool calling for advanced replies.
- Real Kai bark/whine audio clips under `app/src/main/assets/sounds/`. Every audio file in that folder (`.wav`, `.mp3`, `.m4a`, `.ogg`, `.aac`, `.opus`, `.flac`) is auto-detected at runtime; filenames containing `bark`/`excited`/`awoo`, `whine`/`happy`, `huff`/`sass`, or `pant`/`soft` are preferred for the matching mood, and any other filename still gets used as a fallback.
- Bundled Three.js 0.170.0, so the model and animations load without a CDN.
- Android Gradle Plugin 8.6.1, Gradle 8.9, Kotlin 2.0.20, compileSdk 35, minSdk 26.

## Build from source

The GitHub Actions workflow builds `app-debug.apk` on every push to `main` and uploads it as the **Kai-Debug-APK** artifact. Releases keep the newest APK at the direct download link above.
