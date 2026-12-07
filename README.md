# 4-Track

A native Android cassette-style four-track demo DAW. The first launch opens **My Song**, a four-part instrumental generated on the device. Android 8.0 (API 26) or later is required.

## Pages

- **Deck**: cassette transport, counter, and four channel strips (VU, pan, fader, R/S/M), plus the master. Tap a track's coloured name to rename it or switch it between **Mic** and **Synth**.
- **Edit**: waveform lanes. Tap to seek, set IN/OUT, loop, trim, cut. Undo and redo cover the last 10 recordings, imports and edits.
- **Keys**: a two-octave multi-touch keyboard with octave shift and an 8-voice synth (2 oscillators, low-pass filter with envelope, ADSR, 6 presets). The arpeggiator has Up, Down, Up/Down, Random and As-played modes; 1/4, 1/8, 1/8T and 1/16 rates; 1–3 octaves; gate; and latch, all synced to the BPM. Arm a track here to record the synth straight onto it, sample-accurately.
- **Tune**: a chromatic tuner on the phone mic. A4 reference is adjustable from 430 to 450 Hz.
- **Tempo**: BPM, tap tempo, 2/4 to 7/4, count-in (off, 1 or 2 bars), and click on playback/recording. The downbeat is accented.
- **Files**: create, open, rename, duplicate and delete projects.
- **I/O**: import WAV/MP3 onto a track, or export a stereo 44.1 kHz 16-bit WAV mix.
- **Settings** (⚙ on the Deck): recording latency offset with auto-calibration.

## Recording

1. Arm a track with **R** (or on the Keys page for the synth).
2. Press ● to start. The count-in clicks first, then recording starts at the position you were on.
3. Press ■ to commit the take. It replaces that track's audio across the recorded range and can be undone.

Mic takes are shifted by the latency offset so overdubs line up with what you heard. Run **Auto-calibrate** once with headphones unplugged and the volume up. Wired headphones usually match the speaker's latency. Bluetooth doesn't, so avoid it for overdubs.

Tracks hold up to 5 minutes each.

## Build

Use a JDK (17 or later) and Android SDK Platform 35 with Android Studio or Gradle.

```sh
./gradlew assembleDebug
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

Projects saved by the first version still open; they're converted to the new format on the next save.
