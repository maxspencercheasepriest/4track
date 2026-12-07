package com.fourtrack.demo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Eight-voice subtractive synth with an arpeggiator. press/release are called from the UI thread;
 *  block/next run on the audio thread. */
final class Synth {
    static final String[] WAVES = {"Sine", "Saw", "Square", "Tri"};
    static final String[] ARP_MODES = {"Up", "Down", "Up/Down", "Random", "As played"};
    static final String[] ARP_RATES = {"1/4", "1/8", "1/8T", "1/16"};
    static final String[] ARP_OCTAVES = {"1 oct", "2 oct", "3 oct"};
    private static final int[] DIVISION = {1, 2, 3, 4};
    static final float MIN_CUTOFF = 60, MAX_CUTOFF = 7000;

    static final class Preset {
        final String name;
        final int wave1, wave2;
        final float mix, detune, cutoff, resonance, envelope, attack, decay, sustain, release;
        Preset(String name, int wave1, int wave2, float mix, float detune, float cutoff, float resonance,
               float envelope, float attack, float decay, float sustain, float release) {
            this.name = name; this.wave1 = wave1; this.wave2 = wave2; this.mix = mix; this.detune = detune;
            this.cutoff = cutoff; this.resonance = resonance; this.envelope = envelope; this.attack = attack;
            this.decay = decay; this.sustain = sustain; this.release = release;
        }
    }

    static final Preset[] PRESETS = {
        new Preset("Bass", 1, 2, .5f, -1200, 500, .35f, 2.2f, .003f, .25f, .55f, .12f),
        new Preset("Pad", 1, 1, .5f, 9, 1400, .15f, .8f, .6f, 1.2f, .8f, 1.4f),
        new Preset("Lead", 2, 1, .45f, 7, 2200, .45f, 1.5f, .005f, .3f, .7f, .25f),
        new Preset("Keys", 3, 0, .4f, 1200, 2600, .1f, 1f, .004f, .8f, .35f, .45f),
        new Preset("E.Piano", 0, 0, .35f, 1200, 5000, 0f, 0f, .002f, 1.4f, .2f, .6f),
        new Preset("Pluck", 1, 2, .3f, 5, 900, .5f, 3f, .001f, .22f, 0f, .2f),
    };

    volatile int wave1, wave2, preset, arpMode, arpRate = 1, arpOctaves;
    volatile float mix, detune, cutoff, resonance, envelope, attack, decay, sustain, release, gate = .6f;
    volatile boolean arp, latch;
    /** Notes currently gated on, for the keyboard display. Written by the audio thread. */
    final boolean[] sounding = new boolean[128];

    private final int rate;
    private final ConcurrentLinkedQueue<int[]> events = new ConcurrentLinkedQueue<>();
    private final Voice[] voices = new Voice[8];
    private final ArrayList<Integer> held = new ArrayList<>();
    private final Random random = new Random();
    private int physical, arpTimer, arpStep, arpNote = -1, arpGate, beatFrames = 22050;
    private long age;
    // per-block snapshot of the parameters
    private int w1, w2;
    private float cMix, ratio, cCutoff, damp, cEnv, attackStep, decayCoef, cSustain, releaseCoef;

    Synth(int rate) {
        this.rate = rate;
        for (int i = 0; i < voices.length; i++) voices[i] = new Voice();
        load(0);
    }

    void load(int index) {
        Preset p = PRESETS[index];
        preset = index; wave1 = p.wave1; wave2 = p.wave2; mix = p.mix; detune = p.detune; cutoff = p.cutoff;
        resonance = p.resonance; envelope = p.envelope; attack = p.attack; decay = p.decay; sustain = p.sustain; release = p.release;
    }

    void press(int note) { events.add(new int[]{1, note}); }
    void release(int note) { events.add(new int[]{0, note}); }
    void releaseAll() { events.add(new int[]{2, 0}); }

    void block(int beatFrames) {
        this.beatFrames = beatFrames;
        int[] event;
        while ((event = events.poll()) != null) {
            int note = Math.max(0, Math.min(127, event[1]));
            if (event[0] == 1) {
                physical++;
                if (arp) {
                    if (latch && physical == 1) held.clear();
                    if (!held.contains(note)) held.add(note);
                } else noteOn(note);
            } else if (event[0] == 0) {
                physical = Math.max(0, physical - 1);
                if (arp) { if (!latch) held.remove(Integer.valueOf(note)); }
                else noteOff(note);
            } else {
                physical = 0;
                held.clear();
                arpNote = -1;
                arpTimer = 0;
                for (Voice v : voices) if (v.stage != 0 && v.stage != 4) { v.stage = 4; sounding[v.note] = false; }
            }
        }
        w1 = wave1; w2 = wave2; cMix = mix;
        ratio = (float) Math.pow(2, detune / 1200.0);
        cCutoff = cutoff; cEnv = envelope;
        damp = 2 - 1.9f * Math.max(0, Math.min(1, resonance));
        attackStep = 1f / (Math.max(.001f, attack) * rate);
        decayCoef = (float) Math.exp(-4.6 / (Math.max(.005, decay) * rate));
        cSustain = sustain;
        releaseCoef = (float) Math.exp(-4.6 / (Math.max(.005, release) * rate));
    }

    float next() {
        if (arp && !held.isEmpty()) {
            if (arpTimer <= 0) {
                if (arpNote >= 0) noteOff(arpNote);
                arpNote = pick();
                noteOn(arpNote);
                int step = Math.max(1, beatFrames / DIVISION[arpRate]);
                arpTimer = step;
                arpGate = Math.max(1, (int) (step * gate));
            }
            arpTimer--;
            if (arpGate > 0 && --arpGate == 0 && arpNote >= 0) { noteOff(arpNote); arpNote = -1; }
        } else if (arpNote >= 0) {
            noteOff(arpNote);
            arpNote = -1;
            arpTimer = 0;
        }
        float sum = 0;
        for (Voice v : voices) if (v.stage != 0) sum += v.next();
        return sum * .3f;
    }

    private int pick() {
        ArrayList<Integer> notes = new ArrayList<>(held);
        if (arpMode != 4) Collections.sort(notes);
        ArrayList<Integer> sequence = new ArrayList<>();
        for (int octave = 0; octave <= arpOctaves; octave++) for (int n : notes) sequence.add(Math.min(127, n + 12 * octave));
        if (arpMode == 1) Collections.reverse(sequence);
        if (arpMode == 2 && sequence.size() > 2) for (int i = sequence.size() - 2; i > 0; i--) sequence.add(sequence.get(i));
        if (arpMode == 3) return sequence.get(random.nextInt(sequence.size()));
        return sequence.get(arpStep++ % sequence.size());
    }

    private void noteOn(int note) {
        Voice chosen = null;
        for (Voice v : voices) if (v.stage != 0 && v.note == note) chosen = v;
        if (chosen == null) for (Voice v : voices) if (v.stage == 0) { chosen = v; break; }
        if (chosen == null) {
            chosen = voices[0];
            for (Voice v : voices) if (v.started < chosen.started) chosen = v;
            sounding[chosen.note] = false;
        }
        chosen.note = note;
        chosen.frequency = (float) (440 * Math.pow(2, (note - 69) / 12.0));
        chosen.stage = 1;
        chosen.started = age++;
        sounding[note] = true;
    }

    private void noteOff(int note) {
        for (Voice v : voices) if (v.note == note && v.stage != 0 && v.stage != 4) v.stage = 4;
        sounding[note] = false;
    }

    static float wave(int type, float phase, float step) {
        switch (type) {
            case 0: return (float) Math.sin(2 * Math.PI * phase);
            case 1: return 2 * phase - 1 - blep(phase, step);
            case 2: {
                float value = phase < .5f ? 1 : -1;
                return value + blep(phase, step) - blep((phase + .5f) % 1, step);
            }
            default: return 4 * Math.abs(phase - .5f) - 1;
        }
    }

    private static float blep(float t, float dt) {
        if (t < dt) { t /= dt; return t + t - t * t - 1; }
        if (t > 1 - dt) { t = (t - 1) / dt; return t * t + t + t + 1; }
        return 0;
    }

    private final class Voice {
        int note, stage;
        long started;
        float frequency, phase1, phase2, env, low, band;

        float next() {
            switch (stage) {
                case 1: env += attackStep; if (env >= 1) { env = 1; stage = 2; } break;
                case 2: env = cSustain + (env - cSustain) * decayCoef;
                    if (Math.abs(env - cSustain) < 1e-4f) { env = cSustain; stage = 3; }
                    break;
                case 4: env *= releaseCoef; if (env < 1e-4f) { env = 0; stage = 0; low = band = 0; return 0; } break;
                default: break;
            }
            if (stage == 3 && cSustain <= 0) { stage = 0; env = 0; low = band = 0; sounding[note] = false; return 0; }
            float step1 = frequency / rate, step2 = Math.min(.45f, step1 * ratio);
            float osc = (1 - cMix) * wave(w1, phase1, step1) + cMix * wave(w2, phase2, step2);
            phase1 += step1; if (phase1 >= 1) phase1 -= 1;
            phase2 += step2; if (phase2 >= 1) phase2 -= 1;
            float fc = Math.max(20, Math.min(MAX_CUTOFF, cCutoff * (float) Math.pow(2, cEnv * env)));
            float f = (float) (2 * Math.sin(Math.PI * fc / rate));
            low += f * band;
            float high = osc - low - damp * band;
            band += f * high;
            return low * env;
        }
    }
}
