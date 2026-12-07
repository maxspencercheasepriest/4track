package com.fourtrack.demo;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.*;

/** Chromatic tuner using the YIN pitch estimator on the phone mic. */
final class Tuner {
    private static final int SIZE = 4096, HOP = 1024;
    volatile float frequency, level, reference = 440;
    private volatile boolean running;
    private Thread thread;

    synchronized void start(Context context) {
        if (running) return;
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Microphone permission required");
        int min = AudioRecord.getMinBufferSize(Tape.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord recorder = new AudioRecord(MediaRecorder.AudioSource.MIC, Tape.RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, Math.max(SIZE * 2, min));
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
        frequency = 0;
        running = true;
        thread = new Thread(() -> listen(recorder), "4-Track tuner");
        thread.start();
    }

    synchronized void stop() {
        if (!running) return;
        running = false;
        try { thread.join(600); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        frequency = 0;
        level = 0;
    }

    private void listen(AudioRecord recorder) {
        float[] window = new float[SIZE];
        float[] scratch = new float[SIZE / 2];
        short[] chunk = new short[HOP];
        int filled = 0, hops = 0, misses = 0;
        try {
            while (running) {
                int read = recorder.read(chunk, 0, HOP);
                if (read <= 0) break;
                System.arraycopy(window, read, window, 0, SIZE - read);
                double sum = 0;
                for (int i = 0; i < read; i++) {
                    float value = chunk[i] / 32768f;
                    window[SIZE - read + i] = value;
                    sum += value * value;
                }
                level = (float) Math.sqrt(sum / read);
                filled += read;
                if (filled < SIZE || ++hops % 2 != 0) continue;
                float found = level < .006f ? 0 : detect(window, Tape.RATE, scratch);
                if (found <= 0) {
                    if (++misses > 4) frequency = 0;
                } else {
                    misses = 0;
                    float old = frequency;
                    frequency = old > 0 && Math.abs(found / old - 1) < .03f ? old * .6f + found * .4f : found;
                }
            }
        } finally {
            recorder.stop();
            recorder.release();
            running = false;
        }
    }

    static float detect(float[] x, int rate, float[] d) {
        int tauMin = rate / 1500, tauMax = Math.min(d.length - 2, rate / 38);
        int width = x.length - tauMax;
        float total = 0;
        d[0] = 1;
        for (int tau = 1; tau <= tauMax; tau++) {
            float s = 0;
            for (int j = 0; j < width; j++) {
                float delta = x[j] - x[j + tau];
                s += delta * delta;
            }
            total += s;
            d[tau] = total == 0 ? 1 : s * tau / total;
        }
        int best = -1;
        for (int tau = tauMin; tau <= tauMax; tau++) {
            if (d[tau] < .12f) {
                while (tau < tauMax && d[tau + 1] < d[tau]) tau++;
                best = tau;
                break;
            }
        }
        if (best < 2 || best >= tauMax) return 0;
        float a = d[best - 1], b = d[best], c = d[best + 1];
        float curve = a - 2 * b + c;
        float shift = curve == 0 ? 0 : (a - c) / (2 * curve);
        return rate / (best + shift);
    }
}
