# 4-Track

A native Android cassette-style four-track demo DAW. The first launch opens **My Song**, a four-part instrumental generated on the device. Android 8.0 (API 26) or later is required.

## Try the deck

- Press play, then use the four faders, pan sliders, and solo/mute buttons to mix the demo.
- To record, arm a track with **R**, seek to the desired start, and press the red transport button. Allow microphone access. Press stop to commit the take. Recording replaces the audio on that track across the recorded range.
- In **Edit**, tap the waveform to seek, select a track by number, and set IN and OUT. Loop plays the range. Trim keeps the range, and Cut removes it and closes the gap. Undo and redo cover edits and imports during the current session.
- Play the two-octave synth in **Keys**. Adjust BPM and click settings in **Tempo**. BPM changes affect the click, counter, and grid.
- Use **Projects** to create, open, rename, duplicate, and delete local projects. Use **I/O** to import Android-decodable audio (including common WAV and MP3 files) or export a stereo, 44.1 kHz, 16-bit WAV mix.
- Projects hold up to 60 seconds per track. The demo uses a single armed input and four mono tracks. The synth keyboard is for live monitoring.

## Build

Use a JDK (17 or later) and Android SDK Platform 35 with Android Studio or Gradle.

```sh
./gradlew assembleDebug
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.
