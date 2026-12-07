package com.fourtrack.demo;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.*;
import java.io.*;
import java.util.Arrays;

final class Tape {
    static final int RATE = 44100;
    static final int LIMIT = RATE * 60;
    final Track[] tracks = {new Track(), new Track(), new Track(), new Track()};
    volatile int bpm = 120, position, loopIn, loopOut;
    volatile boolean playing, loop, click, recordClick;
    volatile float master = .85f;
    volatile int note = -1;
    private volatile boolean closed;
    private volatile AudioRecord microphone;
    private Thread capture;
    private final Thread output;

    static final class Track {
        volatile short[] samples = new short[0];
        volatile float gain = .8f, pan, meter;
        volatile boolean mute, solo, arm;
    }

    Tape() {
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
        }
    }

    private boolean hasSolo() {
        for (Track track : tracks) if (track.solo) return true;
        return false;
    }

    private void render(short[] buffer, int start, boolean monitor, long clock) {
        boolean solo = hasSolo();
        Arrays.fill(buffer, (short) 0);
        float[] peaks = new float[4];
        for (int i = 0; i < buffer.length / 2; i++) {
            int frame = start + i;
            float left = 0, right = 0;
            if (start >= 0) {
                for (int lane = 0; lane < tracks.length; lane++) {
                    Track track = tracks[lane];
                    short[] samples = track.samples;
                    if (track.mute || (solo && !track.solo) || frame >= samples.length) continue;
                    float value = samples[frame] / 32768f * track.gain;
                    peaks[lane] = Math.max(peaks[lane], Math.abs(value));
                    left += value * (1 - Math.max(0, track.pan));
                    right += value * (1 + Math.min(0, track.pan));
                }
                if (monitor && (microphone == null ? click : recordClick)) {
                    int pulse = frame % beat();
                    if (pulse < 1050) {
                        double tick = Math.sin(pulse * .19) * (1 - pulse / 1050.0) * .24;
                        left += tick;
                        right += tick;
                    }
                }
            }
            int key = note;
            if (monitor && key >= 0) {
                double phase = 2 * Math.PI * (clock + i) * 440 * Math.pow(2, (key - 69) / 12.0) / RATE;
                float tone = (float) ((Math.sin(phase) + .24 * Math.sin(2 * phase)) * .23);
                left += tone;
                right += tone;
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
            long clock = 0;
            while (!closed) {
                int start = position;
                boolean active = playing;
                int end = microphone != null ? LIMIT : end();
                if (loop && loopOut > loopIn && microphone == null) end = Math.min(end, loopOut);
                if (active && start >= end) {
                    if (loop && loopIn < end && microphone == null) position = start = loopIn;
                    else playing = active = false;
                }
                int frames = active ? Math.min(block.length / 2, end - start) : block.length / 2;
                short[] chunk = frames == block.length / 2 ? block : new short[frames * 2];
                render(chunk, active ? start : -1, true, clock);
                int written = out.write(chunk, 0, chunk.length);
                if (written < 0) break;
                clock += written / 2;
                if (active && playing && position == start) position = start + written / 2;
            }
        } catch (RuntimeException ignored) {
            playing = false;
        } finally {
            if (out != null) out.release();
        }
    }

    synchronized void record(Context context, int lane) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Microphone permission required");
        if (microphone != null || position >= LIMIT) return;
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, Math.max(4096, min));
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
        int start = position;
        microphone = recorder;
        playing = true;
        capture = new Thread(() -> {
            short[] take = new short[LIMIT - start];
            int length = 0;
            while (length < take.length) {
                int read = recorder.read(take, length, Math.min(take.length - length, 1024));
                if (read <= 0) break;
                length += read;
            }
            if (length > 0) {
                Track track = tracks[lane];
                short[] edited = Arrays.copyOf(track.samples, Math.max(track.samples.length, start + length));
                System.arraycopy(take, 0, edited, start, length);
                track.samples = edited;
            }
        }, "4-Track microphone");
        capture.start();
    }

    synchronized boolean recording() { return microphone != null; }

    synchronized void stop() {
        playing = false;
        if (microphone == null) return;
        microphone.stop();
        try { capture.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        microphone.release();
        microphone = null;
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
        for (int frame = 0; frame < frames; frame += 2048) {
            short[] block = new short[Math.min(2048, frames - frame) * 2];
            render(block, frame, false, 0);
            for (short value : block) out.writeShort(Short.reverseBytes(value));
        }
        out.flush();
    }
}
