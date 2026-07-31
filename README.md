# Music Video Recorder (Android)

A native Android app for shooting a music video in multiple takes against a
backing track: it plays your chosen audio file while you record, pauses the
audio whenever you stop a take, and — when you're done — stitches every clip
together and lays the full audio track on top of the final video.

- **Recording:** CameraX `Recorder` (hardware encoder), up to **4K @30fps**,
  hardware-accelerated, with Camera2 video stabilization enabled.
- **Audio sync:** `MediaPlayer` starts/resumes when you hit Record and pauses
  the instant you hit Stop, so each take picks up the song where the last one
  left off.
- **Stitching:** Pure Android `MediaExtractor` / `MediaCodec` / `MediaMuxer` —
  no ffmpeg binary, no NDK — so it builds with plain Gradle on GitHub Actions.
  Clips are concatenated at the container level (fast, no re-encode); the
  chosen audio file is transcoded to AAC if needed and muxed onto the result.

## 1. Push this project to GitHub from Termux

```bash
pkg update -y
pkg install git -y

# Unzip the project you downloaded (adjust path as needed)
cd ~/storage/downloads
unzip MusicVideoRecorder.zip
cd MusicVideoRecorder

git init
git add .
git commit -m "Initial commit: Music Video Recorder Android app"
git branch -M main

# Create an empty repo on github.com first, then:
git remote add origin https://github.com/<your-username>/<your-repo>.git
git push -u origin main
```

You'll be prompted for GitHub credentials — use a
[Personal Access Token](https://github.com/settings/tokens) as the password
(GitHub no longer accepts account passwords over git).

## 2. Automatic build via GitHub Actions

Pushing to `main` automatically triggers `.github/workflows/android-build.yml`,
which:

1. Installs JDK 17 + Android SDK + Gradle
2. Generates the Gradle wrapper (`gradle wrapper --gradle-version 8.7`)
3. Runs `./gradlew assembleDebug`
4. Uploads the resulting APK as a build artifact

To get the APK: go to your repo → **Actions** tab → open the latest
"Android CI" run → download the `app-debug-apk` artifact at the bottom of the
page, then install it on your phone (allow "install unknown apps" for your
browser/file manager).

## 3. Using the app

1. **Setup screen** — pick a resolution (4K/1080p/720p @30fps), toggle
   stabilization, and choose an audio file (any format your device can
   decode: mp3, wav, m4a/aac, ogg, flac, etc.) from your phone storage.
2. Tap **Start Recording Session** and grant camera/microphone permissions.
3. You're now in the **fullscreen camera view**.
   - Tap **● Record** to start a take — the audio track starts (or resumes)
     playing so you can perform/lip-sync to it.
   - Tap **■ Stop** to end the take — the audio pauses exactly where it was.
   - Repeat as many times as you like (different angles, retakes, etc.) —
     each take is saved as its own clip.
4. When you're happy with all your takes, tap **Finish & Stitch**. The app
   will:
   - Concatenate all recorded clips into one continuous video (in the order
     you recorded them)
   - Mux your original audio file on top, synced from the start
   - Save the final MP4 into **Movies/MusicVideoRecorder** (visible in your
     gallery / video apps)

## Notes & limitations

- Don't change resolution mid-session — record all takes in one session at
  the resolution you picked at setup.
- If your audio file is shorter than the total video length, the video will
  continue with no audio after the track ends. If it's longer, it's trimmed
  to match the video length.
- Video stabilization uses `CONTROL_VIDEO_STABILIZATION_MODE_ON`, which is
  broadly supported; on devices/cameras that don't support it, the request is
  simply ignored by the camera HAL (no crash).
- `minSdk` is 24 (Android 7.0+).

## Project structure

```
MusicVideoRecorder/
├── app/
│   ├── build.gradle                # CameraX + app dependencies
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/musicvideo/recorder/
│       │   ├── SetupActivity.kt      # resolution/audio/stabilization picker
│       │   ├── RecordActivity.kt     # fullscreen CameraX recording + audio sync
│       │   ├── VideoStitcher.kt      # clip concatenation + audio mux
│       │   ├── AudioTranscoder.kt    # decode-any → AAC transcode
│       │   ├── MediaStoreHelper.kt   # publish final video to gallery
│       │   └── Prefs.kt
│       └── res/                      # layouts, strings, icons
├── build.gradle / settings.gradle / gradle.properties
└── .github/workflows/android-build.yml   # auto CI build
```
