package com.fourtrack.demo;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.SparseIntArray;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

public final class MainActivity extends Activity {
    static final int INK = 0xff191816, PANEL = 0xff282724, EDGE = 0xff4e4840;
    static final int CREAM = 0xfff2e6ce, DIM = 0xffb6aa96, AMBER = 0xffffad59, GREEN = 0xff91ce72;
    static final int[] COLORS = {0xffea746b, 0xff68b5eb, 0xfff1c85e, 0xff83bf85};
    static final int MAGIC = 0x34545232;
    private static final String[] PAGES = {"Deck", "Edit", "Keys", "Tune", "Tempo", "Files", "I/O"};
    private static final String[] NOTES = {"C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B"};
    private static final int RECORD_REQUEST = 12, TUNER_REQUEST = 13, CALIBRATE_REQUEST = 14;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayList<View> animated = new ArrayList<>();
    private final ArrayDeque<Edit> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private final Tuner tuner = new Tuner();
    private Tape tape;
    private SharedPreferences prefs;
    private LinearLayout root, body;
    private ScrollView scroll;
    private TextView counter, play, record;
    private String page = "Deck", project = "My Song";
    private int selected, importLane, pendingRecord, octave;
    private boolean busy;
    private long lastTap;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (counter != null) {
                int position = tape.position, beat = tape.beat();
                if (tape.recording() && position < tape.recordStart()) {
                    counter.setText(String.format(Locale.US, "COUNT-IN  %d", (tape.recordStart() - position + beat - 1) / beat));
                } else {
                    int beats = Math.max(0, position) / beat, bar = tape.beatsPerBar;
                    int ms = (int) (Math.max(0, position) * 1000L / Tape.RATE);
                    counter.setText(String.format(Locale.US, "%03d : %02d           %02d:%02d.%02d", beats / bar + 1, beats % bar + 1,
                        ms / 60000, ms / 1000 % 60, ms / 10 % 100));
                }
            }
            if (play != null) play.setText(tape.playing ? "Ⅱ" : "▶");
            if (record != null) record.setText(tape.recording() ? "■" : "●");
            for (View view : animated) view.invalidate();
            if (tape.recording() && (!tape.playing || tape.position >= Tape.LIMIT)) stop();
            handler.postDelayed(this, 55);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        prefs = getPreferences(0);
        tape = new Tape();
        tape.latency = prefs.getInt("latency", 0);
        tape.countIn = prefs.getInt("countIn", 1);
        tuner.reference = prefs.getFloat("reference", 440);
        project = prefs.getString("project", "My Song");
        if (!load(project)) tape.demo();
        show("Deck");
        handler.post(tick);
    }

    @Override protected void onPause() {
        super.onPause();
        tuner.stop();
        tape.synth.releaseAll();
        stop();
        save();
    }

    @Override protected void onResume() {
        super.onResume();
        if (page.equals("Tune")) startTuner();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        tuner.stop();
        tape.close();
        super.onDestroy();
    }

    private int dp(float value) { return (int) (getResources().getDisplayMetrics().density * value + .5f); }

    private boolean micAllowed() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private GradientDrawable finish(int fill, int border, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radius));
        d.setStroke(dp(1), border);
        return d;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER);
        view.setFontFeatureSettings("tnum");
        return view;
    }

    private TextView left(String text, int size, int color) {
        TextView view = label(text, size, color);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        return view;
    }

    private TextView strong(String text, int size, int color) {
        TextView view = label(text, size, color);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private TextView key(String text, int fill, int color, Runnable action) {
        TextView key = strong(text, 13, color);
        key.setBackground(finish(fill, fill == PANEL ? EDGE : fill, 7));
        key.setMinimumHeight(dp(44));
        key.setPadding(dp(5), 0, dp(5), 0);
        key.setSingleLine(true);
        key.setEllipsize(TextUtils.TruncateAt.END);
        key.setOnClickListener(v -> action.run());
        key.setFocusable(true);
        key.setForeground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x38ffffff), null, null));
        return key;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private LinearLayout panel() {
        LinearLayout layout = column();
        layout.setPadding(dp(10), dp(10), dp(10), dp(10));
        layout.setBackground(finish(PANEL, EDGE, 12));
        return layout;
    }

    private void add(LinearLayout parent, View child, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, height < 0 ? height : dp(height));
        p.bottomMargin = dp(8);
        parent.addView(child, p);
    }

    private void weight(LinearLayout parent, View child, int height) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(height), 1);
        p.setMarginEnd(dp(4));
        parent.addView(child, p);
    }

    private void show(String name) {
        if (tape.recording() && !name.equals(page)) stop();
        if (!name.equals("Tune")) tuner.stop();
        if (page.equals("Keys") && !name.equals("Keys")) tape.synth.releaseAll();
        int keepY = name.equals(page) && scroll != null ? scroll.getScrollY() : 0;
        page = name;
        animated.clear();
        counter = play = record = null;
        root = column();
        root.setBackgroundColor(INK);
        root.setPadding(dp(10), dp(5), dp(10), dp(5));
        LinearLayout header = row();
        TextView brand = strong("▰  4-Track", 23, CREAM);
        brand.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        header.addView(brand, new LinearLayout.LayoutParams(0, dp(49), 1));
        header.addView(key(project, PANEL, CREAM, () -> show("Files")));
        root.addView(header);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body = column();
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout nav = row();
        for (String title : PAGES) {
            TextView tab = key(title, page.equals(title) ? AMBER : PANEL, page.equals(title) ? INK : CREAM, () -> show(title));
            tab.setTextSize(12);
            tab.setPadding(dp(1), 0, dp(1), 0);
            weight(nav, tab, 47);
        }
        root.addView(nav);
        setContentView(root);
        switch (name) {
            case "Deck": deck(); break;
            case "Edit": edit(); break;
            case "Keys": keys(); break;
            case "Tune": tune(); break;
            case "Tempo": tempo(); break;
            case "Files": projects(); break;
            case "I/O": io(); break;
            case "Settings": settings(); break;
        }
        if (keepY > 0) scroll.post(() -> scroll.scrollTo(0, keepY));
    }

    private String trackLabel(int lane) {
        Tape.Track track = tape.tracks[lane];
        return (lane + 1) + " " + track.name + (track.synth ? " ♪" : "");
    }

    // ---------- Deck ----------

    private void deck() {
        LinearLayout console = panel();
        LinearLayout heading = row();
        TextView title = strong("CASSETTE PORTASTUDIO", 11, DIM);
        title.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        heading.addView(title, new LinearLayout.LayoutParams(0, dp(28), 1));
        heading.addView(key(tape.bpm + " BPM · " + tape.beatsPerBar + "/4", PANEL, AMBER, () -> show("Tempo")));
        add(console, heading, -2);
        Cassette cassette = new Cassette();
        animated.add(cassette);
        add(console, cassette, 132);
        counter = strong("", 19, CREAM);
        counter.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        counter.setBackground(finish(0xff100f0e, EDGE, 6));
        add(console, counter, 38);
        add(console, label("BAR / BEAT                          MIN / SEC", 9, DIM), 14);
        transport(console);
        add(body, console, -2);

        LinearLayout mixer = row();
        for (int lane = 0; lane < 4; lane++) weight(mixer, strip(lane), 252);
        add(body, mixer, -2);
        add(body, label("Tap a track name to rename it or switch it between mic and synth.", 12, DIM), 22);

        LinearLayout master = panel();
        LinearLayout masterRow = row();
        masterRow.addView(strong("MASTER", 12, CREAM));
        masterRow.addView(slider(100, Math.round(tape.master * 100), progress -> tape.master = progress / 100f,
            "Master volume"), new LinearLayout.LayoutParams(0, dp(44), 1));
        masterRow.addView(key("⚙", PANEL, CREAM, () -> show("Settings")), new LinearLayout.LayoutParams(dp(45), dp(44)));
        master.addView(masterRow);
        add(body, master, -2);
    }

    private LinearLayout strip(int lane) {
        Tape.Track track = tape.tracks[lane];
        LinearLayout strip = panel();
        strip.setPadding(dp(5), dp(6), dp(5), dp(3));
        TextView name = strong(trackLabel(lane), 10, INK);
        name.setBackground(finish(COLORS[lane], COLORS[lane], 5));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(dp(3), 0, dp(3), 0);
        name.setContentDescription("Track " + (lane + 1) + " " + track.name + ". Tap to rename.");
        name.setOnClickListener(v -> trackDialog(lane));
        add(strip, name, 24);
        Meter meter = new Meter(track);
        animated.add(meter);
        add(strip, meter, 36);
        LinearLayout knobs = row();
        knobs.addView(label("PAN", 9, DIM));
        knobs.addView(slider(100, Math.round(track.pan * 50 + 50), value -> track.pan = (value - 50) / 50f,
            "Track " + (lane + 1) + " pan"), new LinearLayout.LayoutParams(0, dp(34), 1));
        strip.addView(knobs);
        Fader fader = new Fader(lane);
        animated.add(fader);
        add(strip, fader, 80);
        LinearLayout controls = row();
        weight(controls, key("R", track.arm ? COLORS[lane] : PANEL, track.arm ? INK : CREAM, () -> arm(lane, !track.arm, false)), 44);
        weight(controls, key("S", track.solo ? AMBER : PANEL, track.solo ? INK : CREAM, () -> { track.solo = !track.solo; show(page); }), 44);
        weight(controls, key("M", track.mute ? AMBER : PANEL, track.mute ? INK : CREAM, () -> { track.mute = !track.mute; show(page); }), 44);
        strip.addView(controls);
        return strip;
    }

    private void arm(int lane, boolean on, boolean synth) {
        if (tape.recording()) return;
        for (Tape.Track channel : tape.tracks) channel.arm = false;
        Tape.Track track = tape.tracks[lane];
        track.arm = on;
        if (synth && !track.synth) {
            track.synth = true;
            toast("Track " + (lane + 1) + " now records the synth");
        }
        selected = lane;
        show(page);
    }

    private void trackDialog(int lane) {
        if (tape.recording()) return;
        Tape.Track track = tape.tracks[lane];
        LinearLayout box = column();
        box.setPadding(dp(22), dp(6), dp(22), 0);
        EditText input = new EditText(this);
        input.setText(track.name);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(12)});
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        input.setSelectAllOnFocus(true);
        box.addView(input);
        TextView hint = left("Records from", 13, DIM);
        hint.setPadding(0, dp(10), 0, 0);
        box.addView(hint);
        RadioGroup source = new RadioGroup(this);
        source.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton mic = new RadioButton(this), synth = new RadioButton(this);
        mic.setText("Mic");
        synth.setText("Synth (Keys page)");
        mic.setId(View.generateViewId());
        synth.setId(View.generateViewId());
        source.addView(mic);
        source.addView(synth);
        source.check(track.synth ? synth.getId() : mic.getId());
        box.addView(source);
        new AlertDialog.Builder(this).setTitle("Track " + (lane + 1)).setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", (dialog, which) -> {
                if (tape.recording()) return;
                String text = input.getText().toString().trim().toUpperCase(Locale.UK);
                track.name = text.isEmpty() ? "TRACK " + (lane + 1) : text;
                track.synth = source.getCheckedRadioButtonId() == synth.getId();
                save();
                show(page);
            }).show();
    }

    private interface Change { void update(int value); }

    private SeekBar slider(int max, int initial, Change change, String description) {
        SeekBar seek = new SeekBar(this);
        seek.setMax(max);
        seek.setProgress(initial);
        seek.setContentDescription(description);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) { if (user) change.update(value); }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        return seek;
    }

    /** A labelled slider row: name on the left, live value on the right. */
    private void control(LinearLayout parent, String name, int max, int initial, Change change, ValueText text) {
        LinearLayout line = row();
        line.addView(left(name, 13, CREAM), new LinearLayout.LayoutParams(dp(96), dp(44)));
        TextView value = label(text.of(initial), 12, DIM);
        line.addView(slider(max, initial, v -> { change.update(v); value.setText(text.of(v)); }, name),
            new LinearLayout.LayoutParams(0, dp(44), 1));
        line.addView(value, new LinearLayout.LayoutParams(dp(62), dp(44)));
        parent.addView(line);
    }

    private interface ValueText { String of(int value); }

    private TextView cycle(String title, String[] options, int current, Change change) {
        int[] index = {current};
        TextView[] holder = new TextView[1];
        holder[0] = key(title + ": " + options[current], PANEL, CREAM, () -> {
            index[0] = (index[0] + 1) % options.length;
            holder[0].setText(title + ": " + options[index[0]]);
            change.update(index[0]);
        });
        return holder[0];
    }

    private Switch toggle(String text, boolean active, Change change) {
        Switch toggle = new Switch(this);
        toggle.setText(text);
        toggle.setTextColor(CREAM);
        toggle.setChecked(active);
        toggle.setOnCheckedChangeListener((v, state) -> change.update(state ? 1 : 0));
        return toggle;
    }

    private void transport(LinearLayout parent) {
        LinearLayout row = row();
        weight(row, key("◀◀", 0xff59544b, CREAM, () -> { stop(); tape.position = 0; }), 46);
        weight(row, key("▶▶", 0xff59544b, CREAM, () -> {
            if (!tape.recording()) tape.position = Math.min(tape.end(), Math.max(0, tape.position) + tape.beat() * tape.beatsPerBar);
        }), 46);
        weight(row, key("■", 0xffc9bda8, INK, this::stop), 46);
        play = key("▶", 0xff8fce76, INK, () -> {
            if (tape.recording()) return;
            if (tape.playing) tape.playing = false;
            else if (tape.end() > 0) {
                if (tape.loop && (tape.position < tape.loopIn || tape.position >= tape.loopOut))
                    tape.position = tape.loopIn;
                else if (tape.position >= tape.end()) tape.position = 0;
                tape.playing = true;
            } else toast("Import or record audio to start playback");
        });
        weight(row, play, 46);
        record = key("●", 0xffe46458, INK, this::record);
        weight(row, record, 46);
        parent.addView(row);
    }

    // ---------- Recording ----------

    private void record() {
        if (tape.recording()) { stop(); return; }
        int lane = -1;
        for (int i = 0; i < 4; i++) if (tape.tracks[i].arm) lane = i;
        if (lane < 0) { toast("Arm a track with its R button"); return; }
        pendingRecord = lane;
        if (tape.tracks[lane].synth || micAllowed()) beginRecording();
        else requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, RECORD_REQUEST);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (!granted) { toast("Microphone permission is needed for this"); return; }
        if (request == RECORD_REQUEST) beginRecording();
        else if (request == TUNER_REQUEST && page.equals("Tune")) startTuner();
        else if (request == CALIBRATE_REQUEST) toast("Microphone allowed. Tap Auto-calibrate again.");
    }

    private void beginRecording() {
        if (tape.position >= Tape.LIMIT) { toast("Rewind before recording"); return; }
        tuner.stop();
        try { tape.record(this, pendingRecord); }
        catch (RuntimeException e) { toast("Microphone unavailable"); }
    }

    private void stop() {
        Tape.Take take = tape.stop();
        if (take != null) {
            push(new Edit(take.lane, take.before, take.after));
            save();
        }
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show(); }

    // ---------- Undo ----------

    private static final class Edit {
        final int lane;
        final short[] before, after;
        Edit(int lane, short[] before, short[] after) { this.lane = lane; this.before = before; this.after = after; }
    }

    private void push(Edit edit) {
        if (undo.size() >= 10) undo.removeFirst();
        undo.addLast(edit);
        redo.clear();
    }

    private void change(int lane, short[] samples) {
        stop();
        push(new Edit(lane, tape.tracks[lane].samples, samples));
        tape.tracks[lane].samples = samples;
        save();
    }

    private void history(boolean reverse) {
        ArrayDeque<Edit> source = reverse ? undo : redo;
        if (source.isEmpty()) { toast(reverse ? "Nothing to undo" : "Nothing to redo"); return; }
        stop();
        Edit edit = source.removeLast();
        tape.tracks[edit.lane].samples = reverse ? edit.before : edit.after;
        (reverse ? redo : undo).addLast(edit);
        save();
    }

    // ---------- Edit ----------

    private void edit() {
        LinearLayout panel = panel();
        add(panel, strong("TAPE EDITOR", 12, AMBER), 24);
        LinearLayout tracks = row();
        for (int i = 0; i < 4; i++) {
            int lane = i;
            weight(tracks, key((i + 1) + " " + tape.tracks[i].name, selected == i ? COLORS[i] : PANEL,
                selected == i ? INK : COLORS[i], () -> { selected = lane; show(page); }), 44);
        }
        add(panel, tracks, -2);
        Waveforms waves = new Waveforms();
        animated.add(waves);
        add(panel, waves, 244);
        add(panel, label("Tap the tape to seek. Select a track to edit.", 12, DIM), 27);
        LinearLayout markers = row();
        weight(markers, key("Set IN", PANEL, CREAM, () -> tape.loopIn = Math.max(0, tape.position)), 44);
        weight(markers, key("Set OUT", PANEL, CREAM, () -> tape.loopOut = Math.max(0, tape.position)), 44);
        weight(markers, key(tape.loop ? "Loop on" : "Loop off", tape.loop ? AMBER : PANEL, tape.loop ? INK : CREAM, () -> {
            if (!tape.loop && tape.loopOut <= tape.loopIn) {
                tape.loopIn = 0;
                tape.loopOut = tape.end();
            }
            if (tape.loopOut == 0) { toast("Add audio before looping"); return; }
            tape.loop = !tape.loop;
            show(page);
        }), 44);
        add(panel, markers, -2);
        LinearLayout tools = row();
        weight(tools, key("Trim", PANEL, CREAM, () -> editRange(true)), 44);
        weight(tools, key("Cut", PANEL, CREAM, () -> editRange(false)), 44);
        weight(tools, key("Undo", PANEL, CREAM, () -> history(true)), 44);
        weight(tools, key("Redo", PANEL, CREAM, () -> history(false)), 44);
        add(panel, tools, -2);
        transport(panel);
        add(body, panel, -2);
    }

    private void editRange(boolean trim) {
        short[] original = tape.tracks[selected].samples;
        int first = Math.min(tape.loopIn, original.length);
        int last = Math.min(tape.loopOut, original.length);
        if (last <= first) { toast("Set IN and OUT around the audio first"); return; }
        short[] result;
        if (trim) result = Arrays.copyOfRange(original, first, last);
        else {
            result = new short[original.length - (last - first)];
            System.arraycopy(original, 0, result, 0, first);
            System.arraycopy(original, last, result, first, original.length - last);
        }
        change(selected, result);
        tape.position = 0;
        tape.loopIn = tape.loopOut = 0;
        tape.loop = false;
        show(page);
    }

    // ---------- Keys ----------

    private void keys() {
        Synth synth = tape.synth;
        LinearLayout panel = panel();
        LinearLayout head = row();
        head.addView(left("TAPE KEYS", 14, AMBER), new LinearLayout.LayoutParams(0, dp(44), 1));
        TextView range = label("C" + (3 + octave) + "–C" + (5 + octave), 13, CREAM);
        head.addView(key("Oct −", PANEL, CREAM, () -> shiftOctave(-1)), new LinearLayout.LayoutParams(dp(64), dp(44)));
        head.addView(range, new LinearLayout.LayoutParams(dp(64), dp(44)));
        head.addView(key("Oct +", PANEL, CREAM, () -> shiftOctave(1)), new LinearLayout.LayoutParams(dp(64), dp(44)));
        add(panel, head, -2);
        Keyboard keyboard = new Keyboard();
        animated.add(keyboard);
        add(panel, keyboard, 170);
        transport(panel);
        add(panel, left("Record keys onto", 12, DIM), 26);
        LinearLayout lanes = row();
        for (int i = 0; i < 4; i++) {
            int lane = i;
            Tape.Track track = tape.tracks[i];
            boolean armed = track.arm && track.synth;
            weight(lanes, key(trackLabel(i), armed ? COLORS[i] : PANEL, armed ? INK : COLORS[i],
                () -> arm(lane, !armed, true)), 44);
        }
        add(panel, lanes, -2);
        add(body, panel, -2);

        LinearLayout sound = panel();
        add(sound, left("SOUND", 12, AMBER), 22);
        HorizontalScrollView presetScroll = new HorizontalScrollView(this);
        LinearLayout presets = row();
        for (int i = 0; i < Synth.PRESETS.length; i++) {
            int index = i;
            TextView preset = key(Synth.PRESETS[i].name, synth.preset == i ? AMBER : PANEL, synth.preset == i ? INK : CREAM,
                () -> { synth.load(index); show(page); });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(84), dp(44));
            p.setMarginEnd(dp(4));
            presets.addView(preset, p);
        }
        presetScroll.addView(presets);
        add(sound, presetScroll, -2);
        LinearLayout waves = row();
        weight(waves, cycle("Osc 1", Synth.WAVES, synth.wave1, v -> synth.wave1 = v), 44);
        weight(waves, cycle("Osc 2", Synth.WAVES, synth.wave2, v -> synth.wave2 = v), 44);
        add(sound, waves, -2);
        control(sound, "Osc 2 level", 100, Math.round(synth.mix * 100), v -> synth.mix = v / 100f, v -> v + "%");
        control(sound, "Osc 2 tune", 2400, Math.round(synth.detune) + 1200, v -> synth.detune = v - 1200,
            v -> String.format(Locale.US, "%+.2f st", (v - 1200) / 100f));
        control(sound, "Cutoff", 1000, cutoffPosition(synth.cutoff), v -> synth.cutoff = cutoffHz(v),
            v -> Math.round(cutoffHz(v)) + " Hz");
        control(sound, "Resonance", 100, Math.round(synth.resonance * 100), v -> synth.resonance = v / 100f, v -> v + "%");
        control(sound, "Filter env", 40, Math.round(synth.envelope * 10), v -> synth.envelope = v / 10f,
            v -> String.format(Locale.US, "%.1f oct", v / 10f));
        control(sound, "Attack", 2000, Math.round(synth.attack * 1000), v -> synth.attack = v / 1000f, v -> v + " ms");
        control(sound, "Decay", 3000, Math.round(synth.decay * 1000), v -> synth.decay = v / 1000f, v -> v + " ms");
        control(sound, "Sustain", 100, Math.round(synth.sustain * 100), v -> synth.sustain = v / 100f, v -> v + "%");
        control(sound, "Release", 3000, Math.round(synth.release * 1000), v -> synth.release = v / 1000f, v -> v + " ms");
        add(body, sound, -2);

        LinearLayout arp = panel();
        LinearLayout arpHead = row();
        arpHead.addView(left("ARPEGGIATOR", 12, AMBER), new LinearLayout.LayoutParams(0, dp(44), 1));
        arpHead.addView(toggle("On", synth.arp, v -> { synth.releaseAll(); synth.arp = v != 0; }));
        Switch latch = toggle("Latch", synth.latch, v -> { synth.latch = v != 0; if (v == 0) synth.releaseAll(); });
        latch.setPadding(dp(14), 0, 0, 0);
        arpHead.addView(latch);
        add(arp, arpHead, -2);
        LinearLayout arpRow = row();
        weight(arpRow, cycle("Mode", Synth.ARP_MODES, synth.arpMode, v -> synth.arpMode = v), 44);
        weight(arpRow, cycle("Rate", Synth.ARP_RATES, synth.arpRate, v -> synth.arpRate = v), 44);
        weight(arpRow, cycle("Range", Synth.ARP_OCTAVES, synth.arpOctaves, v -> synth.arpOctaves = v), 44);
        add(arp, arpRow, -2);
        control(arp, "Gate", 90, Math.round(synth.gate * 100) - 10, v -> synth.gate = (v + 10) / 100f, v -> (v + 10) + "%");
        add(arp, label("The arp follows the BPM. Latch keeps it running after you let go.", 12, DIM), 36);
        add(body, arp, -2);
    }

    private void shiftOctave(int direction) {
        int next = Math.max(-2, Math.min(2, octave + direction));
        if (next == octave) return;
        tape.synth.releaseAll();
        octave = next;
        show(page);
    }

    private static float cutoffHz(int position) {
        return (float) (Synth.MIN_CUTOFF * Math.pow(Synth.MAX_CUTOFF / Synth.MIN_CUTOFF, position / 1000.0));
    }

    private static int cutoffPosition(float hz) {
        return (int) Math.round(Math.log(hz / Synth.MIN_CUTOFF) / Math.log(Synth.MAX_CUTOFF / Synth.MIN_CUTOFF) * 1000);
    }

    // ---------- Tuner ----------

    private void tune() {
        stop();
        LinearLayout panel = panel();
        add(panel, strong("TUNER", 14, AMBER), 28);
        TunerView view = new TunerView();
        animated.add(view);
        add(panel, view, 230);
        LinearLayout ref = row();
        TextView value = strong("A4 = " + Math.round(tuner.reference) + " Hz", 14, CREAM);
        weight(ref, key("−", PANEL, CREAM, () -> reference(-1, value)), 44);
        weight(ref, value, 44);
        weight(ref, key("+", PANEL, CREAM, () -> reference(1, value)), 44);
        add(panel, ref, -2);
        add(panel, label("Play one string at a time near the phone's mic. Standard guitar: E2 A2 D3 G3 B3 E4. Bass: E1 A1 D2 G2.", 12, DIM), 52);
        add(body, panel, -2);
        if (micAllowed()) startTuner();
        else requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, TUNER_REQUEST);
    }

    private void reference(int step, TextView value) {
        tuner.reference = Math.max(430, Math.min(450, tuner.reference + step));
        prefs.edit().putFloat("reference", tuner.reference).apply();
        value.setText("A4 = " + Math.round(tuner.reference) + " Hz");
    }

    private void startTuner() {
        if (tape.recording()) return;
        try { tuner.start(this); }
        catch (RuntimeException e) { toast("Microphone unavailable"); }
    }

    // ---------- Tempo ----------

    private void tempo() {
        LinearLayout panel = panel();
        add(panel, strong("METRONOME", 14, AMBER), 28);
        TextView bpm = strong(tape.bpm + " BPM", 40, CREAM);
        add(panel, bpm, 78);
        add(panel, slider(200, tape.bpm - 40, value -> {
            tape.bpm = value + 40;
            bpm.setText(tape.bpm + " BPM");
        }, "Tempo"), 48);
        add(panel, key("Tap tempo", AMBER, INK, () -> {
            long now = SystemClock.elapsedRealtime();
            long gap = now - lastTap;
            lastTap = now;
            if (gap >= 250 && gap <= 1500) {
                tape.bpm = (int) Math.round(60000.0 / gap);
                show(page);
            }
        }), 46);
        add(panel, left("Beats per bar", 12, DIM), 24);
        LinearLayout signature = row();
        for (int b = 2; b <= 7; b++) {
            int beats = b;
            boolean on = tape.beatsPerBar == b;
            weight(signature, key(b + "/4", on ? AMBER : PANEL, on ? INK : CREAM, () -> { tape.beatsPerBar = beats; show(page); }), 44);
        }
        add(panel, signature, -2);
        add(panel, left("Count-in before recording", 12, DIM), 24);
        LinearLayout count = row();
        String[] counts = {"Off", "1 bar", "2 bars"};
        for (int c = 0; c < counts.length; c++) {
            int bars = c;
            boolean on = tape.countIn == c;
            weight(count, key(counts[c], on ? AMBER : PANEL, on ? INK : CREAM, () -> {
                tape.countIn = bars;
                prefs.edit().putInt("countIn", bars).apply();
                show(page);
            }), 44);
        }
        add(panel, count, -2);
        add(panel, toggle("Click on playback", tape.click, value -> tape.click = value != 0), 48);
        add(panel, toggle("Click on recording", tape.recordClick, value -> tape.recordClick = value != 0), 48);
        add(panel, label("The first beat of each bar is accented. The count-in always clicks.", 12, DIM), 36);
        add(body, panel, -2);
    }

    // ---------- Settings ----------

    private int ms(int frames) { return Math.round(frames * 1000f / Tape.RATE); }

    private void settings() {
        LinearLayout panel = panel();
        add(panel, strong("AUDIO SETTINGS", 14, AMBER), 32);
        add(panel, left("Recording latency offset", 13, CREAM), 24);
        TextView value = strong(ms(tape.latency) + " ms", 22, CREAM);
        add(panel, value, 34);
        SeekBar bar = slider(500, ms(tape.latency), v -> {
            tape.latency = v * Tape.RATE / 1000;
            value.setText(v + " ms");
            prefs.edit().putInt("latency", tape.latency).apply();
        }, "Latency offset");
        add(panel, bar, 44);
        add(panel, key("Auto-calibrate", AMBER, INK, () -> calibrate(bar, value)), 46);
        add(panel, label("Auto-calibrate plays clicks through the speaker and listens for them. Unplug headphones, turn the volume up and keep quiet. " +
            "Wired headphones usually match the speaker. Bluetooth adds a lot more delay, so avoid it for overdubs. " +
            "If takes still sound late, raise the offset; if early, lower it.", 12, DIM), 110);
        add(panel, label("44.1 kHz · 16-bit · up to 5 minutes per track", 12, DIM), 24);
        add(panel, key("Back to deck", PANEL, CREAM, () -> show("Deck")), 46);
        add(body, panel, -2);
    }

    private void calibrate(SeekBar bar, TextView value) {
        if (busy || tape.recording()) return;
        if (!micAllowed()) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, CALIBRATE_REQUEST);
            return;
        }
        stop();
        busy = true;
        ProgressDialog progress = ProgressDialog.show(this, "", "Listening for clicks… keep quiet", true, false);
        new Thread(() -> {
            int result;
            try { result = tape.calibrate(this); } catch (RuntimeException e) { result = -2; }
            int frames = result;
            runOnUiThread(() -> {
                busy = false;
                if (!isDestroyed()) progress.dismiss();
                if (frames >= 0) {
                    tape.latency = frames;
                    prefs.edit().putInt("latency", frames).apply();
                    bar.setProgress(ms(frames));
                    value.setText(ms(frames) + " ms");
                    toast("Latency set to " + ms(frames) + " ms");
                } else toast(frames == -2 ? "Microphone unavailable"
                    : "Couldn't hear the clicks clearly. Turn the volume up and try again.");
            });
        }, "4-Track calibration").start();
    }

    // ---------- Import / export ----------

    private void io() {
        LinearLayout panel = panel();
        add(panel, strong("IMPORT / EXPORT", 14, AMBER), 32);
        add(panel, label("Choose a track for audio import", 14, CREAM), 35);
        LinearLayout lanes = row();
        for (int i = 0; i < 4; i++) {
            int lane = i;
            weight(lanes, key(trackLabel(i), importLane == i ? COLORS[i] : PANEL, importLane == i ? INK : CREAM,
                () -> { importLane = lane; show(page); }), 44);
        }
        add(panel, lanes, -2);
        add(panel, key("Import audio", PANEL, CREAM, () -> {
            if (busy) return;
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("audio/*").addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(intent, 21);
        }), 47);
        add(panel, key("Export stereo WAV", AMBER, INK, () -> {
            if (busy) return;
            if (tape.end() == 0) { toast("Nothing to export"); return; }
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("audio/wav")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, project + ".wav");
            startActivityForResult(intent, 22);
        }), 47);
        add(panel, label("Imports replace the chosen track and can be undone. Tracks hold up to 5 minutes.", 12, DIM), 44);
        add(body, panel, -2);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null || busy) return;
        if (request != 21 && request != 22) return;
        Uri uri = data.getData();
        int lane = importLane;
        busy = true;
        body.setEnabled(false);
        ProgressDialog progress = ProgressDialog.show(this, "", request == 21 ? "Importing audio…" : "Exporting WAV…", true, false);
        new Thread(() -> {
            try {
                if (request == 21) {
                    short[] samples = AudioImport.decode(this, uri);
                    runOnUiThread(() -> {
                        if (!isDestroyed()) { change(lane, samples); toast("Imported to track " + (lane + 1)); }
                    });
                } else {
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "w")) {
                        if (out == null) throw new IOException("Destination unavailable");
                        tape.export(out);
                    }
                    runOnUiThread(() -> toast("WAV exported"));
                }
            } catch (Exception e) {
                runOnUiThread(() -> toast(request == 21 ? "Could not decode this audio file" : "Could not export WAV"));
            } finally {
                runOnUiThread(() -> {
                    busy = false;
                    body.setEnabled(true);
                    if (!isDestroyed()) progress.dismiss();
                });
            }
        }, "4-Track file I/O").start();
    }

    // ---------- Projects ----------

    private File file(String name) { return new File(getFilesDir(), name + ".tape"); }

    private static void writeSamples(DataOutputStream out, short[] samples) throws IOException {
        byte[] bytes = new byte[8192];
        for (int i = 0; i < samples.length; ) {
            int n = Math.min(4096, samples.length - i);
            for (int j = 0; j < n; j++) {
                short value = samples[i + j];
                bytes[j * 2] = (byte) (value >> 8);
                bytes[j * 2 + 1] = (byte) value;
            }
            out.write(bytes, 0, n * 2);
            i += n;
        }
    }

    private static short[] readSamples(DataInputStream in, int length) throws IOException {
        short[] samples = new short[length];
        byte[] bytes = new byte[8192];
        for (int i = 0; i < length; ) {
            int n = Math.min(4096, length - i);
            in.readFully(bytes, 0, n * 2);
            for (int j = 0; j < n; j++) samples[i + j] = (short) ((bytes[j * 2] << 8) | (bytes[j * 2 + 1] & 0xff));
            i += n;
        }
        return samples;
    }

    private void save() {
        File temporary = new File(getFilesDir(), "save.tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(temporary)))) {
            out.writeInt(MAGIC);
            out.writeInt(2);
            out.writeInt(tape.bpm);
            out.writeInt(tape.beatsPerBar);
            out.writeFloat(tape.master);
            for (Tape.Track track : tape.tracks) {
                short[] samples = track.samples;
                out.writeFloat(track.gain);
                out.writeFloat(track.pan);
                out.writeBoolean(track.mute);
                out.writeBoolean(track.solo);
                out.writeBoolean(track.synth);
                out.writeUTF(track.name);
                out.writeInt(samples.length);
                writeSamples(out, samples);
            }
        } catch (IOException e) {
            toast("Could not save project");
            return;
        }
        if (temporary.renameTo(file(project))) prefs.edit().putString("project", project).apply();
        else toast("Could not save project");
    }

    /** Reads version 2 files and the original format (which started with the BPM). */
    private boolean load(String name) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file(name))))) {
            int first = in.readInt();
            boolean current = first == MAGIC;
            int bpm, bar = 4;
            if (current) {
                in.readInt();
                bpm = in.readInt();
                bar = in.readInt();
            } else bpm = first;
            if (bpm < 40 || bpm > 240 || bar < 2 || bar > 7) return false;
            float master = in.readFloat();
            Tape.Track[] loaded = new Tape.Track[4];
            for (int i = 0; i < 4; i++) {
                Tape.Track track = loaded[i] = new Tape.Track(current ? "" : Tape.DEMO_NAMES[i]);
                track.gain = in.readFloat();
                track.pan = in.readFloat();
                track.mute = in.readBoolean();
                track.solo = in.readBoolean();
                if (current) {
                    track.synth = in.readBoolean();
                    track.name = in.readUTF();
                }
                int length = in.readInt();
                if (length < 0 || length > Tape.LIMIT) return false;
                track.samples = readSamples(in, length);
            }
            tape.bpm = bpm;
            tape.beatsPerBar = bar;
            tape.master = master;
            System.arraycopy(loaded, 0, tape.tracks, 0, 4);
            return true;
        } catch (IOException e) { return false; }
    }

    private void projects() {
        save();
        LinearLayout panel = panel();
        add(panel, key("+ New project", AMBER, INK, () -> nameDialog("New project", false, false)), 47);
        File[] projects = getFilesDir().listFiles((dir, name) -> name.endsWith(".tape"));
        if (projects != null) {
            Arrays.sort(projects, Comparator.comparing(File::getName));
            for (File file : projects) {
                String name = file.getName().substring(0, file.getName().length() - 5);
                LinearLayout row = row();
                TextView open = key(name, PANEL, name.equals(project) ? AMBER : CREAM, () -> {
                    if (busy) return;
                    stop();
                    if (!load(name)) { toast("Could not open project"); return; }
                    project = name;
                    resetTransport();
                    prefs.edit().putString("project", project).apply();
                    show("Deck");
                });
                open.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                row.addView(open, new LinearLayout.LayoutParams(0, dp(46), 1));
                row.addView(key("⋮", PANEL, CREAM, () -> projectMenu(name)), new LinearLayout.LayoutParams(dp(45), dp(46)));
                add(panel, row, -2);
            }
        }
        add(body, panel, -2);
    }

    private void projectMenu(String name) {
        if (busy) return;
        if (!name.equals(project)) {
            stop();
            save();
            if (!load(name)) { toast("Could not open project"); return; }
            project = name;
            resetTransport();
            prefs.edit().putString("project", project).apply();
        }
        new AlertDialog.Builder(this).setTitle(name).setItems(new String[]{"Rename", "Duplicate", "Delete"}, (d, item) -> {
            if (item == 0) nameDialog("Rename project", true, false);
            else if (item == 1) nameDialog("Duplicate project", false, true);
            else new AlertDialog.Builder(this).setTitle("Delete " + name + "?")
                .setNegativeButton("Cancel", null).setPositiveButton("Delete", (dialog, which) -> {
                    stop();
                    if (!file(name).delete()) { toast("Could not delete project"); return; }
                    File[] remaining = getFilesDir().listFiles((dir, value) -> value.endsWith(".tape"));
                    if (remaining != null && remaining.length > 0) {
                        String first = remaining[0].getName();
                        project = first.substring(0, first.length() - 5);
                        if (!load(project)) clearTracks();
                    } else {
                        project = "Untitled";
                        clearTracks();
                    }
                    resetTransport();
                    show("Files");
                }).show();
        }).show();
    }

    private void nameDialog(String title, boolean rename, boolean copy) {
        if (busy) return;
        EditText input = new EditText(this);
        if (rename || copy) input.setText(project + (copy ? " Copy" : ""));
        input.setSingleLine(true);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(input).setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty() || name.length() > 48 || name.contains("/") || name.contains("\\")) {
                input.setError("Enter a name up to 48 characters without slashes");
                return;
            }
            if (name.equals(project) && rename) { dialog.dismiss(); return; }
            if (file(name).exists()) { input.setError("That project already exists"); return; }
            stop();
            if (rename && !file(project).renameTo(file(name))) { input.setError("Could not rename project"); return; }
            if (!rename && !copy) clearTracks();
            project = name;
            resetTransport();
            save();
            dialog.dismiss();
            show("Files");
        }));
        dialog.show();
    }

    private void clearTracks() {
        for (int i = 0; i < 4; i++) tape.tracks[i] = new Tape.Track("TRACK " + (i + 1));
        tape.bpm = 120;
        tape.beatsPerBar = 4;
        tape.master = .85f;
    }

    private void resetTransport() {
        tape.position = tape.loopIn = tape.loopOut = 0;
        tape.loop = false;
        undo.clear();
        redo.clear();
    }

    // ---------- Drawing ----------

    private abstract class Drawing extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Drawing() { super(MainActivity.this); }

        void rect(Canvas canvas, float x, float y, float right, float bottom, float radius, int color) {
            paint.setColor(color);
            canvas.drawRoundRect(x, y, right, bottom, radius, radius, paint);
        }

        void dot(Canvas canvas, float x, float y, float radius, int color) {
            paint.setColor(color);
            canvas.drawCircle(x, y, radius, paint);
        }

        void line(Canvas canvas, float x, float y, float x2, float y2, float width, int color) {
            paint.setColor(color);
            paint.setStrokeWidth(width);
            canvas.drawLine(x, y, x2, y2, paint);
        }

        void type(Canvas canvas, String text, float x, float y, float size, int color) {
            type(canvas, text, x, y, size, color, Paint.Align.CENTER);
        }

        void type(Canvas canvas, String text, float x, float y, float size, int color, Paint.Align align) {
            paint.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
            paint.setTextAlign(align);
            paint.setTextSize(size);
            paint.setColor(color);
            canvas.drawText(text, x, y, paint);
        }
    }

    private final class Cassette extends Drawing {
        @Override protected void onDraw(Canvas canvas) {
            canvas.save();
            canvas.scale(getWidth() / 350f, getHeight() / 132f);
            rect(canvas, 0, 0, 350, 132, 10, 0xff0f0e0d);
            rect(canvas, 25, 8, 325, 124, 13, 0xff5c5148);
            rect(canvas, 29, 11, 321, 120, 11, 0xff26211e);
            rect(canvas, 45, 30, 305, 84, 24, 0xff141210);
            rect(canvas, 118, 43, 232, 73, 7, 0xff41362b);
            rect(canvas, 124, 48, 226, 68, 6, 0xff765a3f);
            rect(canvas, 129, 53, 221, 63, 3, 0xff33251e);
            float rotation = tape.position / 120f;
            reel(canvas, 94, 56, rotation);
            reel(canvas, 256, 56, rotation);
            rect(canvas, 57, 89, 293, 111, 3, CREAM);
            rect(canvas, 61, 103, 289, 105, 1, 0xffc7804c);
            String title = project.length() > 27 ? project.substring(0, 26) + "…" : project;
            type(canvas, title, 175, 101, 13, 0xff342920);
            type(canvas, "SIDE A   /   TYPE II", 175, 25, 8, DIM);
            for (int x : new int[]{36, 314}) for (int y : new int[]{19, 112}) {
                dot(canvas, x, y, 3, 0xff786e62);
                line(canvas, x - 2, y + 1, x + 2, y - 1, 1, INK);
            }
            if (tape.recording()) dot(canvas, 309, 24, 4, COLORS[0]);
            canvas.restore();
        }

        private void reel(Canvas canvas, int x, int y, float rotation) {
            dot(canvas, x, y, 27, 0xff57524b);
            dot(canvas, x, y, 24, 0xffa09787);
            dot(canvas, x, y, 20, 0xff211d19);
            canvas.save();
            canvas.rotate(rotation, x, y);
            for (int angle = 0; angle < 360; angle += 60) {
                line(canvas, x + 10, y, x + 18, y, 5, 0xffa29a8c);
                canvas.rotate(60, x, y);
            }
            canvas.restore();
            dot(canvas, x, y, 8, 0xff4b4339);
            dot(canvas, x, y, 4, 0xff171512);
        }
    }

    private final class Meter extends Drawing {
        final Tape.Track track;
        Meter(Tape.Track track) { this.track = track; }
        @Override protected void onDraw(Canvas canvas) {
            canvas.save();
            canvas.scale(getWidth() / 80f, getHeight() / 38f);
            rect(canvas, 0, 0, 80, 38, 5, 0xff171512);
            rect(canvas, 3, 3, 77, 35, 3, 0xffe0bd80);
            for (int i = 0; i < 7; i++) {
                double radians = Math.toRadians(227 + 14 * i);
                float x = (float) Math.cos(radians), y = (float) Math.sin(radians);
                line(canvas, 40 + 24 * x, 32 + 24 * y, 40 + 29 * x, 32 + 29 * y, 1.2f,
                    i >= 5 ? 0xff963b2a : 0xff584331);
            }
            type(canvas, "VU", 40, 29, 6, 0xff715338);
            float level = Math.max(track.meter, track.input);
            double radians = Math.toRadians(225 + 88 * Math.min(1, Math.sqrt(level)));
            line(canvas, 40, 34, 40 + 30 * (float) Math.cos(radians), 34 + 30 * (float) Math.sin(radians), 1.3f, 0xff9c3c2d);
            canvas.restore();
        }
    }

    private final class Fader extends Drawing {
        final int lane;
        Fader(int lane) {
            this.lane = lane;
            setContentDescription("Track " + (lane + 1) + " volume");
            setFocusable(true);
        }
        @Override protected void onDraw(Canvas canvas) {
            Tape.Track track = tape.tracks[lane];
            float x = getWidth() * .57f;
            float top = dp(11), bottom = getHeight() - dp(10);
            rect(canvas, x - dp(3), top, x + dp(3), bottom, dp(3), 0xff10100f);
            for (int i = 0; i < 7; i++) {
                float y = top + (bottom - top) * i / 6;
                line(canvas, x + dp(11), y, x + dp(16), y, dp(1), DIM);
            }
            float level = Math.max(track.meter, track.input);
            for (int i = 0; i < 8; i++) {
                float y = bottom - i * (bottom - top) / 8;
                int color = level * 13 > i ? (i > 5 ? AMBER : GREEN) : 0xff454137;
                rect(canvas, x - dp(23), y - dp(3), x - dp(18), y, dp(1), color);
            }
            float y = bottom - track.gain * (bottom - top);
            rect(canvas, x - dp(9), y - dp(8), x + dp(9), y + dp(8), dp(3), COLORS[lane]);
            line(canvas, x - dp(7), y, x + dp(7), y, dp(2), 0xff2c2722);
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getAction() == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
            if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL)
                getParent().requestDisallowInterceptTouchEvent(false);
            if (event.getAction() != MotionEvent.ACTION_CANCEL) {
                tape.tracks[lane].gain = Math.min(1, Math.max(0, (getHeight() - dp(10) - event.getY()) / (getHeight() - dp(21))));
                invalidate();
            }
            return true;
        }
    }

    private final class Waveforms extends Drawing {
        final short[][] cachedSamples = new short[4][];
        final float[][] peaks = new float[4][];
        int cachedWidth, cachedDuration;
        int duration() { return Math.max(tape.end(), tape.beat() * tape.beatsPerBar); }
        @Override protected void onDraw(Canvas canvas) {
            int width = getWidth(), duration = duration();
            if (width < 1) return;
            float height = getHeight() / 4f;
            for (int lane = 0; lane < 4; lane++) {
                float y = lane * height;
                rect(canvas, 0, y + 2, width, y + height - 2, dp(4), lane == selected ? 0xff40382e : 0xff1a1917);
                short[] audio = tape.tracks[lane].samples;
                if (cachedSamples[lane] != audio || cachedWidth != width || cachedDuration != duration) {
                    cachedSamples[lane] = audio;
                    peaks[lane] = new float[width];
                    int step = Math.max(1, duration / width);
                    for (int x = 0; x < width; x++) {
                        int frame = (int) ((long) x * duration / width);
                        int peak = 0;
                        for (int i = frame; i < Math.min(audio.length, frame + step); i += Math.max(1, step / 28))
                            peak = Math.max(peak, Math.abs((int) audio[i]));
                        peaks[lane][x] = peak / 32768f;
                    }
                }
                for (int x = 0; x < width; x++) {
                    float peak = peaks[lane][x] * height * .64f;
                    if (peak > 0) line(canvas, x, y + height / 2 - peak, x, y + height / 2 + peak, 1, COLORS[lane]);
                }
                type(canvas, (lane + 1) + " " + tape.tracks[lane].name, dp(8), y + dp(16), dp(10), COLORS[lane], Paint.Align.LEFT);
            }
            cachedWidth = width;
            cachedDuration = duration;
            int bar = tape.beatsPerBar * tape.beat();
            for (int frame = 0; frame < duration; frame += bar) {
                float x = width * (frame / (float) duration);
                line(canvas, x, 0, x, getHeight(), 1, 0x48ffffff);
            }
            for (int marker : new int[]{tape.loopIn, tape.loopOut}) if (marker > 0) {
                float x = width * (marker / (float) duration);
                line(canvas, x, 0, x, getHeight(), dp(2), AMBER);
            }
            float x = width * (Math.max(0, tape.position) / (float) duration);
            line(canvas, x, 0, x, getHeight(), dp(2), CREAM);
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getAction() == MotionEvent.ACTION_DOWN || event.getAction() == MotionEvent.ACTION_MOVE) {
                getParent().requestDisallowInterceptTouchEvent(true);
                if (!tape.recording()) tape.position = (int) (Math.max(0, Math.min(1, event.getX() / getWidth())) * duration());
            }
            if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL)
                getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
            return true;
        }
    }

    /** Two-octave multi-touch keyboard. Each finger is tracked so chords and glides work. */
    private final class Keyboard extends Drawing {
        final int[] white = {0, 2, 4, 5, 7, 9, 11, 12, 14, 16, 17, 19, 21, 23, 24};
        final int[] black = {1, 3, -1, 6, 8, 10, -1, 13, 15, -1, 18, 20, 22, -1};
        final SparseIntArray fingers = new SparseIntArray();
        Keyboard() { setContentDescription("Two octave synth keyboard"); }

        int base() { return 48 + 12 * octave; }

        boolean lit(int note) {
            if (note < 0 || note > 127) return false;
            if (tape.synth.sounding[note]) return true;
            for (int i = 0; i < fingers.size(); i++) if (fingers.valueAt(i) == note) return true;
            return false;
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth() / (float) white.length;
            int base = base();
            for (int i = 0; i < white.length; i++) {
                rect(canvas, i * w, 0, (i + 1) * w - dp(1), getHeight(), dp(3), lit(base + white[i]) ? AMBER : CREAM);
                if (white[i] % 12 == 0) type(canvas, "C" + (3 + octave + white[i] / 12), (i + .5f) * w, getHeight() - dp(9), dp(10), INK);
            }
            for (int i = 0; i < black.length; i++) if (black[i] >= 0) {
                rect(canvas, (i + .69f) * w, 0, (i + 1.31f) * w, getHeight() * .62f, dp(3),
                    lit(base + black[i]) ? AMBER : INK);
            }
        }

        int noteAt(float x, float y) {
            float position = x * white.length / getWidth();
            int index = Math.max(0, Math.min(white.length - 1, (int) position));
            int note = white[index];
            int boundary = Math.round(position);
            if (y < getHeight() * .62f && Math.abs(position - boundary) < .31f &&
                boundary > 0 && boundary <= black.length && black[boundary - 1] >= 0) note = black[boundary - 1];
            return base() + note;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            Synth synth = tape.synth;
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN: {
                    getParent().requestDisallowInterceptTouchEvent(true);
                    int index = event.getActionIndex();
                    int note = noteAt(event.getX(index), event.getY(index));
                    fingers.put(event.getPointerId(index), note);
                    synth.press(note);
                    break;
                }
                case MotionEvent.ACTION_MOVE:
                    for (int i = 0; i < event.getPointerCount(); i++) {
                        int id = event.getPointerId(i);
                        int old = fingers.get(id, -1);
                        int note = noteAt(event.getX(i), event.getY(i));
                        if (old >= 0 && old != note) {
                            synth.release(old);
                            synth.press(note);
                            fingers.put(id, note);
                        }
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP: {
                    int id = event.getPointerId(event.getActionIndex());
                    int old = fingers.get(id, -1);
                    if (old >= 0) synth.release(old);
                    fingers.delete(id);
                    if (action == MotionEvent.ACTION_UP) getParent().requestDisallowInterceptTouchEvent(false);
                    break;
                }
                case MotionEvent.ACTION_CANCEL:
                    for (int i = 0; i < fingers.size(); i++) synth.release(fingers.valueAt(i));
                    fingers.clear();
                    getParent().requestDisallowInterceptTouchEvent(false);
                    break;
                default: break;
            }
            invalidate();
            return true;
        }
    }

    /** Tuner face styled like the deck's VU meters: ±50 cents. */
    private final class TunerView extends Drawing {
        float shown;

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            rect(canvas, 0, 0, w, h, dp(10), 0xff100f0e);
            rect(canvas, dp(6), dp(6), w - dp(6), h * .62f, dp(6), 0xffe0bd80);
            float cx = w / 2, cy = h * .62f - dp(8), radius = Math.min(w * .42f, h * .5f);
            for (int c = -50; c <= 50; c += 10) {
                double angle = Math.toRadians(270 + c * 1.1);
                float x = (float) Math.cos(angle), y = (float) Math.sin(angle);
                float inner = c == 0 ? radius * .78f : radius * .86f;
                line(canvas, cx + inner * x, cy + inner * y, cx + radius * x, cy + radius * y, dp(c == 0 ? 2.5f : 1.2f),
                    Math.abs(c) <= 10 ? 0xff3f7a32 : 0xff584331);
            }
            type(canvas, "♭", cx - radius * .8f, cy - radius * .2f, dp(18), 0xff715338);
            type(canvas, "♯", cx + radius * .8f, cy - radius * .2f, dp(18), 0xff715338);
            float hz = tuner.frequency;
            String note = "—", detail = "Play a note";
            float cents = 0;
            int color = CREAM;
            if (hz > 0) {
                double midi = 69 + 12 * Math.log(hz / tuner.reference) / Math.log(2);
                int nearest = (int) Math.round(midi);
                cents = (float) ((midi - nearest) * 100);
                note = NOTES[Math.floorMod(nearest, 12)] + (Math.floorDiv(nearest, 12) - 1);
                detail = String.format(Locale.US, "%+.0f cents  ·  %.1f Hz", cents, hz);
                color = Math.abs(cents) < 5 ? GREEN : CREAM;
                shown += (cents - shown) * .35f;
            } else shown += (-50 - shown) * .1f;
            double angle = Math.toRadians(270 + Math.max(-50, Math.min(50, shown)) * 1.1);
            line(canvas, cx, cy, cx + radius * .95f * (float) Math.cos(angle), cy + radius * .95f * (float) Math.sin(angle),
                dp(2), 0xff9c3c2d);
            dot(canvas, cx, cy, dp(5), 0xff342920);
            type(canvas, note, cx, h * .62f + dp(48), dp(40), color);
            type(canvas, detail, cx, h - dp(12), dp(13), DIM);
        }
    }
}
