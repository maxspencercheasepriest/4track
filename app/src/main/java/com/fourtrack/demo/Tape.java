package com.fourtrack.demo;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.*;
import java.io.*;
import java.util.Arrays;

final class Tape {
    static final int RATE = 44100;
    static final int LIMIT = RATE * 60 * 5;
    static final String[] DEMO_NAMES = {"DRUMS", "BASS", "KEYS", "HATS"};
    final Track[] tracks = new Track[4];
    final Synth synth = new Synth(RATE);
    volatile int bpm = 120, beatsPerBar = 4, countIn = 1, latency, position, loopIn, loopOut;
    volatile boolean playing, loop, click, recordClick = true;
    volatile float master = .85f;
    private volatile boolean closed, calibrating;
    private volatile AudioRecord microphone;
    private Thread capture;
    private volatile int recLane = -1, recStart, takeLength;
    private volatile short[] take;
    private volatile boolean synthTake;
    private final Thread output;

    static final class Track {
        volatile short[] samples = new short[0];
        volatile float gain = .8f, pan, meter, input;
        volatile boolean mute, solo, arm, synth;
        volatile String name;
        Track(String name) { this.name = name; }
    }

    /** A committed recording: the track's audio before and after, for undo. */
    static final class Take {
        final int lane;
        final short[] before, after;
        Take(int lane, short[] before, short[] after) { this.lane = lane; this.before = before; this.after = after; }
    }

    Tape() {
        for (int i = 0; i < tracks.length; i++) tracks[i] = new Track("TRACK " + (i + 1));
        output = new Thread(this::outputAudio, "4-Track playback");
        output.start();
    }

    int beat() { return RATE * 60 / bpm; }

    int end() {
        int frames = 0;
        for (Track track : tracks) frames = Math.max(frames, track.samples.length);
        return frames;
    }

    void demo() {
        int beat = RATE / 2;
        double[] chords = {110, 130.81, 146.83, 98};
        double[] melody = {2, 3, 4, 4.5};
        for (int lane = 0; lane < tracks.length; lane++) {
            short[] samples = new short[beat * 16];
            for (int i = 0; i < samples.length; i++) {
                int step = i / beat;
                double t = (i % beat) / (double) RATE;
                double half = (i % (beat / 2)) / (double) RATE;
                double bass = chords[step / 4];
                double value;
                switch (lane) {
                    case 0: value = Math.sin(2 * Math.PI * (52 * t + 3 * (1 - Math.exp(-32 * t)))) * Math.exp(-16 * t) * .65;
                        if (step % 2 == 1) value += Math.sin((double) i * i * .031) * Math.exp(-23 * t) * .3;
                        break;
                    case 1: value = (Math.sin(2 * Math.PI * bass * t) + .22 * Math.sin(4 * Math.PI * bass * t)) *
                        Math.min(1, t * 180) * Math.exp(-5 * t) * .40;
                        break;
                    case 2: double pitch = bass * melody[(i / (beat / 2)) % 4];
                        value = Math.sin(2 * Math.PI * pitch * half) * Math.min(1, half * 100) * Math.exp(-11 * half) * .27;
                        break;
                    default: value = Math.sin((double) i * i * .071) * Math.exp(-48 * half) * .19;
                }
                samples[i] = sample(value);
            }
            tracks[lane].samples = samples;
            tracks[lane].name = DEMO_NAMES[lane];
        }
    }

    private boolean hasSolo() {
        for (Track track : tracks) if (track.solo) return true;
        return false;
    }

    private void render(short[] buffer, int start, boolean active, boolean monitor) {
        boolean solo = hasSolo();
        float[] peaks = new float[4];
        int frames = buffer.length / 2, beat = beat(), bar = beat * beatsPerBar;
        boolean test = calibrating, recording = recLane >= 0, wantClick = recording ? recordClick : click;
        int countEnd = recStart;
        short[] synthBuffer = recording && synthTake ? take : null;
        if (monitor) synth.block(beat);
        for (int i = 0; i < frames; i++) {
            int frame = start + i;
            float left = 0, right = 0;
            if (active && frame >= 0 && !test) {
                for (int lane = 0; lane < tracks.length; lane++) {
                    Track track = tracks[lane];
                    short[] samples = track.samples;
                    if (track.mute || (solo && !track.solo) || frame >= samples.length) continue;
                    float value = samples[frame] / 32768f * track.gain;
                    peaks[lane] = Math.max(peaks[lane], Math.abs(value));
                    left += value * (1 - Math.max(0, track.pan));
                    right += value * (1 + Math.min(0, track.pan));
                }
            }
            if (monitor && active && (test || wantClick || (recording && frame < countEnd))) {
                int unit = test ? RATE / 2 : beat;
                int pulse = Math.floorMod(frame, unit);
                if (pulse < 1050) {
                    boolean accent = !test && Math.floorMod(frame, bar) < unit;
                    double tick = Math.sin(pulse * (accent ? .27 : .19)) * (1 - pulse / 1050.0) * (test ? .9 : accent ? .3 : .22);
                    left += tick;
                    right += tick;
                }
            }
            if (monitor) {
                float voice = synth.next();
                left += voice;
                right += voice;
                if (synthBuffer != null && active && frame >= countEnd) {
                    int index = frame - countEnd;
                    if (index < synthBuffer.length) {
                        synthBuffer[index] = sample(voice);
                        if (index >= takeLength) takeLength = index + 1;
                    }
                }
            }
            buffer[i * 2] = sample(left * master);
            buffer[i * 2 + 1] = sample(right * master);
        }
        if (monitor) for (int i = 0; i < 4; i++) tracks[i].meter = Math.max(peaks[i], tracks[i].meter * .9f);
    }

    private void outputAudio() {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack out = null;
        try {
            out = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(Math.max(min, 4096)).build();
            out.play();
            short[] block = new short[512];
            while (!closed) {
                int start = position;
                boolean active = playing;
                boolean holding = recLane >= 0 || calibrating;
                int end = holding ? LIMIT : end();
                if (loop && loopOut > loopIn && !holding) end = Math.min(end, loopOut);
                if (active && start >= end) {
                    if (loop && loopIn < end && !holding) position = start = loopIn;
                    else playing = active = false;
                }
                int frames = active ? Math.min(block.length / 2, end - start) : block.length / 2;
                short[] chunk = frames == block.length / 2 ? block : new short[frames * 2];
                render(chunk, start, active, true);
                int written = out.write(chunk, 0, chunk.length);
                if (written < 0) break;
                if (active && playing && position == start) position = start + written / 2;
            }
        } catch (RuntimeException ignored) {
            playing = false;
        } finally {
            if (out != null) out.release();
        }
    }

    private static AudioRecord openMicrophone(Context context) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Microphone permission required");
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, Math.max(8192, min * 2));
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
            recorder.release();
            throw new IllegalStateException("Microphone unavailable");
        }
        try {
            recorder.startRecording();
        } catch (RuntimeException failure) {
            recorder.release();
            throw failure;
        }
        if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            recorder.release();
            throw new IllegalStateException("Microphone unavailable");
        }
        return recorder;
    }

    /**
     * Starts recording onto a lane from the current position, after the count-in.
     * Mic takes skip the count-in plus the latency offset so they line up with what was heard.
     * Synth lanes record the synth's output directly, sample-accurate.
     */
    synchronized void record(Context context, int lane) {
        if (recLane >= 0 || calibrating || position >= LIMIT) return;
        Track track = tracks[lane];
        int start = Math.max(0, position);
        int lead = countIn * beatsPerBar * beat();
        short[] buffer = new short[LIMIT - start];
        if (track.synth) {
            take = buffer;
            takeLength = 0;
            synthTake = true;
            recStart = start;
            recLane = lane;
            position = start - lead;
            playing = true;
            return;
        }
        AudioRecord recorder = openMicrophone(context);
        int skip = lead + latency;
        take = buffer;
        takeLength = 0;
        synthTake = false;
        recStart = start;
        recLane = lane;
        microphone = recorder;
        position = start - lead;
        playing = true;
        capture = new Thread(() -> capture(recorder, buffer, skip, track), "4-Track microphone");
        capture.start();
    }

    private void capture(AudioRecord recorder, short[] buffer, int skip, Track track) {
        short[] chunk = new short[1024];
        int skipped = 0, length = 0;
        while (length < buffer.length) {
            int read = recorder.read(chunk, 0, chunk.length);
            if (read <= 0) break;
            float peak = 0;
            for (int i = 0; i < read; i++) {
                peak = Math.max(peak, Math.abs(chunk[i]) / 32768f);
                if (skipped < skip) skipped++;
                else if (length < buffer.length) buffer[length++] = chunk[i];
            }
            track.input = Math.max(peak, track.input * .8f);
            takeLength = length;
        }
        track.input = 0;
    }

    synchronized boolean recording() { return recLane >= 0; }

    int recordStart() { return recStart; }

    /** Stops the transport. If a take was running, commits it and returns it for undo. */
    synchronized Take stop() {
        playing = false;
        int lane = recLane;
        if (lane < 0) return null;
        if (microphone != null) {
            microphone.stop();
            try { capture.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            microphone.release();
            microphone = null;
        }
        recLane = -1;
        short[] recorded = take;
        int length = takeLength, start = recStart;
        take = null;
        if (position < start) position = start;
        if (recorded == null || length <= 0) return null;
        Track track = tracks[lane];
        short[] before = track.samples;
        short[] after = Arrays.copyOf(before, Math.max(before.length, start + length));
        System.arraycopy(recorded, 0, after, start, length);
        track.samples = after;
        return new Take(lane, before, after);
    }

    /**
     * Plays a click every half second through the normal output path and records it through the
     * same mic path that takes use. Returns the measured round-trip offset in frames, or -1.
     */
    int calibrate(Context context) {
        short[] buffer = new short[RATE * 3];
        AudioRecord recorder;
        int saved;
        synchronized (this) {
            if (recLane >= 0 || calibrating) return -1;
            playing = false;
            recorder = openMicrophone(context);
            saved = position;
            calibrating = true;
            position = 0;
            playing = true;
        }
        int length = 0;
        try {
            while (length < buffer.length) {
                int read = recorder.read(buffer, length, Math.min(1024, buffer.length - length));
                if (read <= 0) break;
                length += read;
            }
        } finally {
            playing = false;
            calibrating = false;
            recorder.stop();
            recorder.release();
            position = saved;
        }
        return length < buffer.length ? -1 : measure(buffer);
    }

    static int measure(short[] audio) {
        int spacing = RATE / 2, window = RATE * 45 / 100;
        int[] offsets = new int[4];
        int count = 0;
        for (int k = 1; k <= 4; k++) {
            int from = k * spacing, to = Math.min(audio.length, from + window), peak = 0;
            for (int i = from; i < to; i++) peak = Math.max(peak, Math.abs((int) audio[i]));
            if (peak < 1500) continue;
            for (int i = from; i < to; i++) if (Math.abs((int) audio[i]) >= peak / 2) { offsets[count++] = i - from; break; }
        }
        if (count < 3) return -1;
        Arrays.sort(offsets, 0, count);
        if (offsets[count - 1] - offsets[0] > RATE / 100) return -1;
        return offsets[count / 2];
    }

    void close() { stop(); closed = true; }

    static short sample(double value) {
        return (short) Math.round(Math.max(-1, Math.min(1, value)) * 32767);
    }

    void export(OutputStream stream) throws IOException {
        int frames = end();
        int bytes = frames * 4;
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
        out.writeBytes("RIFF");
        out.writeInt(Integer.reverseBytes(36 + bytes));
        out.writeBytes("WAVEfmt ");
        out.writeInt(Integer.reverseBytes(16));
        out.writeShort(Short.reverseBytes((short) 1));
        out.writeShort(Short.reverseBytes((short) 2));
        out.writeInt(Integer.reverseBytes(RATE));
        out.writeInt(Integer.reverseBytes(RATE * 4));
        out.writeShort(Short.reverseBytes((short) 4));
        out.writeShort(Short.reverseBytes((short) 16));
        out.writeBytes("data");
        out.writeInt(Integer.reverseBytes(bytes));
        byte[] bytesOut = new byte[2048 * 4];
        for (int frame = 0; frame < frames; frame += 2048) {
            short[] block = new short[Math.min(2048, frames - frame) * 2];
            render(block, frame, true, false);
            for (int i = 0; i < block.length; i++) {
                bytesOut[i * 2] = (byte) block[i];
                bytesOut[i * 2 + 1] = (byte) (block[i] >> 8);
            }
            out.write(bytesOut, 0, block.length * 2);
        }
        out.flush();
    }
}
