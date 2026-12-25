# Kai Companion

Kai is a floating 3D Shiba Inu Android assistant. Tap Kai to talk, double-tap for zoomies, or drag him anywhere on your screen.

## What's inside

- Real-time 3D Kai (`Kai_V2_Rigged Walking.glb`, 30-bone rig, baked Walking animation).
- Native Android overlay with transparent WebGL (`KaiOverlayService`).
- Voice input through Android SpeechRecognizer; no text-to-speech voice.
- Gemini 2.5 Flash tool calling for opening apps, timers, alarms, flashlight, media controls, screen reading, navigation and SMS.
- Real Kai bark/whine audio clips (`assets/sounds`) plus silent text bubbles.
- Bundled Three.js 0.170.0, so the model and animations load without a CDN.

## 1. Get a Gemini API key (Google AI Studio)

1. Open <https://aistudio.google.com/apikey>.
2. Sign in with a Google account and click **Create API key**.
3. Copy the key (`AIza...`). It is stored only on the phone in the app's private preferences.

## 2. Install the APK

The GitHub Actions workflow builds `app-debug.apk` on every push to `main`.

1. Open the [GitHub repository](https://github.com/trapdoorkid-ctrl/KaiCompanion).
2. Go to **Actions** -> latest **Build Kai APK** run -> **Artifacts** -> download **Kai-Debug-APK**.
3. Unzip it and install `app-debug.apk` on the Android phone (allow "Install unknown apps" for the browser/file manager).

A built copy is also saved on the computer at `Desktop\KaiCompanion-APK\KaiCompanion-debug.apk`.

## 3. Set up Kai on the phone

1. Open **Kai** and paste the Gemini API key.
2. Tap **1. Grant Microphone Permission**.
3. Tap **2. Allow Floating Over Apps** and enable it for Kai.
4. Tap **3. Enable Screen Control (Accessibility)** and enable Kai's accessibility service (used only when you ask Kai to read the screen or press Back/Home/Recents).
5. Tap **4. Summon Kai**.

### Controls

- **Single tap Kai** -> speaks a command such as "Open Spotify", "Set a 5-minute timer", "Turn on flashlight", "Read my screen".
- **Double tap Kai** -> zoomies across the whole screen using the baked Walking animation at 1.75x.
- **Drag Kai** -> move him. **Send Kai to Sleep** in the app stops the overlay.

## Build locally / CI

- Android Gradle Plugin 8.6.1, Gradle 8.9, Kotlin 2.0.20, compileSdk 35, minSdk 26.
- AndroidX is enabled in `gradle.properties`.
- CI uses the Android SDK preinstalled on `ubuntu-latest` and builds with `gradle assembleDebug`.
