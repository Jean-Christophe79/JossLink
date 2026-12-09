package com.drumseq.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import static com.drumseq.app.L.f;
import static com.drumseq.app.L.t;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.io.InputStream;

public class MainActivity extends Activity
        implements MidiOut.Listener, StepGrid.Listener, SongView.Listener {

    private static final int C_BTN = 0xFF3A3833;
    private static final int C_PLAY = 0xFF4F6B3A;
    private static final int C_PLAY_ON = 0xFF8DB05A;
    private static final int C_STOP = 0xFF8E3B2E;
    private static final int C_LEN = 0xFF4A5868;
    private static final int C_SONG = 0xFF6B5A44;

    /** Écrans : pattern seul, morceau (arrangement), édition d'une séquence du morceau. */
    private static final int MODE_PATTERN = 0, MODE_SONG = 1, MODE_SEQ = 2;

    private Storage storage;
    private MidiOut midi;
    private MidiIn midiIn;
    private AudioEngine audio;
    private Sequencer seq;
    private int outputMode;
    private Kit kit;
    private Pattern pattern;
    private Song song;
    private boolean dirty, songDirty;
    private int mode = MODE_PATTERN;
    private int editSeq = -1;
    /** Dossiers (sets) du morceau et du pattern en cours, relatifs à Morceaux/ et Patterns/. */
    private String songFolder = "", patternFolder = "";

    // --- setlist live
    private Setlist setlist;
    /** Morceau en cours dans la setlist, et suivant choisi à la main (-1 = l'ordre normal). */
    private int slIdx, slNext = -1;
    /** Morceau préparé pour l'enchaînement (et sa place dans la setlist). */
    private Song armedSong;
    private int armedIdx = -1;
    /** La lecture en cours suit un morceau (pour passer au suivant à la fin). */
    private boolean songPlayback;
    private TextView storageLbl;
    /** Table de mixage globale (dB par instrument), indépendante des patterns et des morceaux. */
    private int[] mixer;
    private final Runnable saveMixer = () -> storage.setMixer(mixer);
    private static final int REQ_TREE = 21;

    private StepGrid grid;
    private SongView songView;
    private Button playBtn, lenBtn, songBtn, undoBtn;
    private TextView bpmText, nameText, midiText;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Sequencer.Pos pos = new Sequencer.Pos();
    /*
     * Affichage de la lecture, calé sur le rafraîchissement de l'écran (vsync).
     * Une image calculée maintenant n'apparaît qu'environ 2 images plus tard :
     * on affiche donc la position qu'on ENTENDRA à ce moment-là (+ réglage fin dans Config).
     */
    private long frameTime;
    private long displayAheadNs = 33_000_000L;
    private final Choreographer.FrameCallback frameCb = ft -> {
        frameTime = ft;
        MainActivity.this.tick.run();
    };

    private void updateDisplayAhead() {
        float hz = getWindowManager().getDefaultDisplay().getRefreshRate();
        if (hz < 20 || hz > 240) hz = 60;
        displayAheadNs = (long) (2e9 / hz) + storage.getBarOffsetMs() * 1_000_000L;
    }

    private void stopTick() {
        ui.removeCallbacks(tick);
        Choreographer.getInstance().removeFrameCallback(frameCb);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            long t = (frameTime > 0 ? frameTime : System.nanoTime()) + displayAheadNs;
            frameTime = 0;
            Song ps = seq.currentSong();
            if (ps != null && ps == armedSong && ps != song) onChained();
            boolean ok = seq.position(t, pos);
            if (mode == MODE_SONG) {
                songView.setPlayPosition(ok && seq.isPlayingSong() ? pos.global : -1);
                songView.setLive(seq.liveIndex(), seq.pendingIndex(), seq.liveLoops());
            } else {
                grid.setPlayStep(ok && !seq.isSongMode() && seq.currentPattern() == current() ? pos.step : -1);
            }
            if (seq.isRunning()) {
                Choreographer.getInstance().postFrameCallback(frameCb);
            } else { // arrêt (ou fin du morceau)
                seq.stop();
                refreshPlay();
                grid.setPlayStep(-1);
                songView.setPlayPosition(-1);
                songView.setLive(-1, -1);
                songView.rewind(); // fin du morceau : retour au début
                // setlist sans enchaînement : le morceau suivant est chargé, prêt à jouer
                if (setlist != null && songPlayback) {
                    songPlayback = false;
                    int n = nextIndex();
                    if (n >= 0) loadSetlistSong(n);
                }
            }
        }
    };

    // ------------------------------------------------------------------ cycle de vie

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        storage = new Storage(this);
        L.load(this, storage.getLang());
        Kit.abletonNames = storage.getAbletonNames();
        legacyKit = storage.loadCurrentKit();
        pattern = withKit(storage.loadCurrentPattern());
        song = withKit(storage.loadCurrentSong());
        kit = pattern.kit;
        songFolder = storage.getFolder(Storage.SONGS);
        patternFolder = storage.getFolder(Storage.PATTERNS);
        String sln = storage.getActiveSetlist();
        if (sln != null) {
            try {
                setlist = storage.loadSetlist(sln);
                slIdx = Math.max(0, Math.min(storage.getSetlistIndex(), setlist.songs.size() - 1));
            } catch (Exception e) {
                setlist = null;
                storage.setActiveSetlist(null);
            }
        }
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        outputMode = storage.getOutputMode();
        midi = new MidiOut(this, this);
        midiIn = new MidiIn(this, this::onMidiIn);
        audio = new AudioEngine(this);
        seq = new Sequencer(midi, audio);
        sounds = new SoundLib(storage, getCacheDir(), audio.sampleRate(), this::onSoundLoaded);
        seq.setSoundSource(sounds);
        seq.setKit(kit);
        applySamples();
        preloadSongSounds();
        seq.setPattern(pattern);
        seq.setSong(song);
        seq.setBpm(pattern.bpm);
        mixer = storage.getMixer(pattern.levels);
        seq.setMixer(mixer);

        buildUi();
        grid.setLevels(mixer);
        updateDisplayAhead();
        setMode(MODE_PATTERN);

        if (!midi.isSupported()) {
            toast(t("Ce téléphone ne prend pas en charge le MIDI."));
        } else {
            midi.autoConnect(storage.getMidiPortKey());
            midiIn.start();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        audio.start();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // en arrière-plan : on garde le son seulement si ça joue
        if (!seq.isRunning()) audio.stop();
    }

    @Override
    protected void onPause() {
        super.onPause();
        storage.saveCurrentPattern(pattern);
        storage.saveCurrentSong(song);
        storage.setMixer(mixer);
    }

    @Override
    protected void onDestroy() {
        stopTick();
        seq.stop();
        midi.release();
        midiIn.release();
        audio.stop();
        super.onDestroy();
    }

    /** Touche retour d'Android : de l'édition d'une séquence on revient au mode Song. */
    @Override
    public void onBackPressed() {
        if (mode == MODE_SEQ) {
            setMode(MODE_SONG);
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ interface

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics()));
    }

    private Button makeButton(String label, int color) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(9), 0, dp(9), 0);
        b.setStateListAnimator(null);
        setButtonColor(b, color);
        return b;
    }

    private void setButtonColor(Button b, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(0); // boutons carrés
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x55FFFFFF), g, null));
    }

    private LinearLayout.LayoutParams barParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(46));
        lp.setMargins(dp(2), 0, dp(2), 0);
        return lp;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(StepGrid.BG);
        root.setPadding(dp(8), dp(6), dp(8), dp(6));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        playBtn = makeButton("▶", C_PLAY);
        playBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        playBtn.setMinWidth(dp(56));
        playBtn.setOnClickListener(v -> play());
        bar.addView(playBtn, barParams());

        Button stopBtn = makeButton("■", C_STOP);
        stopBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        stopBtn.setMinWidth(dp(56));
        stopBtn.setOnClickListener(v -> stop());
        bar.addView(stopBtn, barParams());

        // tempo : − / valeur / +   (appui long = ±10, tap sur la valeur = saisie)
        Button minus = makeButton("−", C_BTN);
        minus.setOnClickListener(v -> changeBpm(-1));
        minus.setOnLongClickListener(v -> { changeBpm(-10); return true; });
        bar.addView(minus, barParams());

        bpmText = new TextView(this);
        bpmText.setTextColor(Color.WHITE);
        bpmText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        bpmText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        bpmText.setGravity(Gravity.CENTER);
        bpmText.setMinWidth(dp(64));
        bpmText.setOnClickListener(v -> askBpm());
        bar.addView(bpmText, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(46)));

        Button plus = makeButton("+", C_BTN);
        plus.setOnClickListener(v -> changeBpm(1));
        plus.setOnLongClickListener(v -> { changeBpm(10); return true; });
        bar.addView(plus, barParams());

        // longueur : pattern 16 → 32 → 64 → 16 ; séquence : 1 à 64 au choix
        lenBtn = makeButton("16", C_LEN);
        lenBtn.setMinWidth(dp(48));
        lenBtn.setOnClickListener(v -> onLengthButton());
        LinearLayout.LayoutParams llp = barParams();
        llp.leftMargin = dp(6);
        bar.addView(lenBtn, llp);

        // mode Song : annuler la dernière modification du morceau
        undoBtn = makeButton("↶", C_BTN);
        undoBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        undoBtn.setMinWidth(dp(52));
        undoBtn.setOnClickListener(v -> undo());
        LinearLayout.LayoutParams ulp = barParams();
        ulp.leftMargin = dp(6);
        bar.addView(undoBtn, ulp);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(8), 0, dp(4), 0);
        nameText = new TextView(this);
        nameText.setTextColor(Color.WHITE);
        nameText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        nameText.setTypeface(Typeface.DEFAULT_BOLD);
        nameText.setSingleLine(true);
        nameText.setEllipsize(TextUtils.TruncateAt.END);
        midiText = new TextView(this);
        midiText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        midiText.setSingleLine(true);
        midiText.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(nameText);
        info.addView(midiText);
        info.setOnClickListener(v -> showLive());
        info.setOnLongClickListener(v -> { showDiagnostics(); return true; });
        bar.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        songBtn = makeButton("Song", C_SONG);
        songBtn.setOnClickListener(v -> {
            if (mode == MODE_PATTERN) setMode(MODE_SONG);
            else if (mode == MODE_SONG && songGrid()) { // un morceau est chargé : sa grille, avec ses instruments
                editSeq = firstSequence();
                setMode(MODE_SEQ);
            } else if (mode == MODE_SONG) setMode(MODE_PATTERN);
            else setMode(MODE_SONG);
        });
        songBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        songBtn.setLineSpacing(0, 0.9f);
        bar.addView(songBtn, barParams());

        Button newBtn = makeButton("New", C_BTN);
        newBtn.setOnClickListener(v -> askNew());
        bar.addView(newBtn, barParams());

        Button saveBtn = makeButton("Save", C_BTN);
        saveBtn.setOnClickListener(v -> askSave());
        bar.addView(saveBtn, barParams());

        Button loadBtn = makeButton("Load", C_BTN);
        loadBtn.setOnClickListener(v -> showLoad());
        bar.addView(loadBtn, barParams());

        Button cfgBtn = makeButton("Config", C_BTN);
        cfgBtn.setOnClickListener(v -> showConfig());
        bar.addView(cfgBtn, barParams());

        Button helpBtn = makeButton("?", C_BTN);
        helpBtn.setMinWidth(dp(40));
        helpBtn.setOnClickListener(v -> showHelp());
        bar.addView(helpBtn, barParams());

        root.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout body = new FrameLayout(this);
        grid = new StepGrid(this);
        grid.setListener(this);
        body.addView(grid, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        songView = new SongView(this);
        songView.setListener(this);
        body.addView(songView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        blp.topMargin = dp(8);
        root.addView(body, blp);

        setContentView(root);
    }

    /** Pattern affiché dans la grille : le pattern seul, ou la séquence en cours d'édition. */
    private Pattern current() {
        return mode == MODE_SEQ ? song.sequences.get(editSeq) : pattern;
    }

    private int currentBpm() {
        return mode == MODE_PATTERN && !songBehind() ? pattern.bpm : song.bpm;
    }

    /** Le morceau continue de jouer pendant qu'on est sur l'écran Pattern (réglage des niveaux…). */
    /**
     * Kit des fichiers d'avant les kits par projet (l'ancien kit commun à toute l'appli) :
     * ces fichiers gardent les instruments avec lesquels ils ont été faits.
     */
    private Kit legacyKit;

    private Pattern withKit(Pattern p) {
        if (p.kit == null) p.kit = legacyKit.copy();
        return p;
    }

    private Song withKit(Song s) {
        if (s.kit == null) s.kit = legacyKit.copy();
        return s;
    }

    /** Instruments en jeu : ceux du pattern en mode Pattern, sinon (ou si le morceau joue derrière) ceux du morceau. */
    private Kit activeKit() {
        return mode == MODE_PATTERN && !songBehind() ? pattern.kit : song.kit;
    }

    /** Le séquenceur, les samples et le routage suivent le kit du projet affiché. */
    private void syncKit() {
        Kit a = activeKit();
        if (a == null || a == kit) return;
        kit = a;
        seq.setKit(a);
        applySamples();
        refreshMidi();
    }

    private boolean songBehind() {
        return mode == MODE_PATTERN && seq.isRunning() && seq.isSongMode();
    }

    /**
     * Le bouton Pattern / Song ouvre la grille du morceau (et non le pattern libre) quand un morceau
     * est chargé et à l'arrêt. Pendant la lecture, il garde le pattern : le morceau continue derrière.
     */
    private boolean songGrid() { return !song.isEmpty() && !seq.isRunning(); }

    /**
     * La séquence à ouvrir : la dernière éditée, sinon le 1er bloc de l'arrangement qui a des notes
     * (pas un silence d'intro), sinon la 1re séquence qui a des notes, sinon la 1re.
     */
    private int firstSequence() {
        if (editSeq >= 0 && editSeq < song.sequences.size()) return editSeq;
        for (int s : song.arrangement) if (s >= 0 && s < song.sequences.size() && hasNotes(song.sequences.get(s))) return s;
        for (int s = 0; s < song.sequences.size(); s++) if (hasNotes(song.sequences.get(s))) return s;
        return 0;
    }

    private static boolean hasNotes(Pattern q) {
        for (int[] row : q.cells) for (int v : row) if (v != 0) return true;
        return false;
    }

    /** Grille d'un morceau : les instruments qui jouent dans le morceau d'abord, les autres à la fin, grisés. */
    private void songRowOrder() {
        boolean[] used = new boolean[Pattern.ROWS];
        for (Pattern q : song.sequences) {
            for (int r = 0; r < Pattern.ROWS; r++) {
                if (used[r]) continue;
                for (int st = 0; st < q.length && st < q.cells[r].length; st++) {
                    if (q.cells[r][st] != 0) { used[r] = true; break; }
                }
            }
        }
        int[] order = new int[Pattern.ROWS];
        boolean[] faded = new boolean[Pattern.ROWS];
        int k = 0;
        for (int r = 0; r < Pattern.ROWS; r++) if (used[r]) order[k++] = r;
        if (k == 0) { // morceau sans notes : ordre normal
            grid.setRowOrder(null, null);
            return;
        }
        for (int r = 0; r < Pattern.ROWS; r++) if (!used[r]) { order[k++] = r; faded[r] = true; }
        grid.setRowOrder(order, faded);
    }

    private void setMode(int m) {
        if (m == MODE_SEQ && (editSeq < 0 || editSeq >= song.sequences.size())) m = MODE_SONG;
        // le morceau qui joue continue en passant de Song à Pattern (et retour) : on règle les niveaux en live
        boolean keepSong = seq.isRunning() && seq.isSongMode() && (m == MODE_PATTERN || m == MODE_SONG);
        if (seq.isRunning() && !keepSong) stop();
        // un morceau tout neuf reprend le tempo du pattern
        if (m == MODE_SONG && song.isEmpty() && !songDirty) song.bpm = pattern.bpm;
        mode = m;
        if (m == MODE_SEQ) songRowOrder();
        else grid.setRowOrder(null, null);
        grid.setVisibility(m == MODE_SONG ? View.GONE : View.VISIBLE);
        songView.setVisibility(m == MODE_SONG ? View.VISIBLE : View.GONE);
        if (m != MODE_SONG) grid.setPattern(current());
        if (!keepSong) {
            seq.setSongMode(m == MODE_SONG);
            if (m != MODE_SONG) seq.setPattern(current());
            seq.setSong(song);
            seq.setBpm(currentBpm());
            songView.setSong(song);
        } else if (m == MODE_SONG) {
            songView.invalidate();
        }
        refreshAll();
    }

    private void refreshAll() {
        syncKit();
        grid.setLabels(kit.names);
        grid.setDefaultVelocity(kit.velocity);
        bpmText.setText(bpmLabel(currentBpm()));
        lenBtn.setVisibility(mode == MODE_SONG ? View.GONE : View.VISIBLE);
        refreshUndo();
        if (mode != MODE_SONG) lenBtn.setText(String.valueOf(current().length));
        songBtn.setText(modeLabel());
        grid.refresh();
        songView.invalidate();
        refreshName();
        refreshMidi();
        refreshPlay();
    }

    /** « Pattern » au-dessus de « Song » : le mode actif en blanc, l'autre grisé. */
    private CharSequence modeLabel() {
        if (mode == MODE_SEQ) return t("◀ Retour\nau Song"); // édition d'une séquence : bouton retour
        String top = mode == MODE_SONG && songGrid() ? t("Grille") : "Pattern", bottom = mode == MODE_SEQ ? t("Song · séq.") : "Song";
        android.text.SpannableString sp = new android.text.SpannableString(top + "\n" + bottom);
        int dim = 0x66FFFFFF;
        boolean pat = mode == MODE_PATTERN;
        sp.setSpan(new android.text.style.ForegroundColorSpan(pat ? Color.WHITE : dim), 0, top.length(), 0);
        sp.setSpan(new android.text.style.ForegroundColorSpan(pat ? dim : Color.WHITE),
                top.length() + 1, sp.length(), 0);
        return sp;
    }

    /** « 120 bpm » avec « bpm » en petit (gagne de la place dans la barre). */
    private CharSequence bpmLabel(int b) {
        android.text.SpannableString sp = new android.text.SpannableString(b + " bpm");
        int from = String.valueOf(b).length();
        sp.setSpan(new android.text.style.RelativeSizeSpan(0.6f), from, sp.length(), 0);
        sp.setSpan(new android.text.style.ForegroundColorSpan(0xFF9C968B), from, sp.length(), 0);
        return sp;
    }

    private void refreshName() {
        String s;
        if (mode == MODE_PATTERN) s = (dirty ? "● " : "") + pattern.name;
        else if (mode == MODE_SONG) s = (songDirty ? "● " : "") + "♫ " + song.name;
        else s = (songDirty ? "● " : "") + song.label(editSeq) + "  (♫ " + song.name + ")";
        nameText.setText(s);
    }

    /** Met à jour le routage (MIDI / sons internes) et la ligne d'état. */
    private void refreshMidi() {
        boolean connected = midi.isConnected();
        boolean toMidi = outputMode == 1 || outputMode == 3 || (outputMode == 0 && connected);
        boolean toAudio = outputMode == 2 || outputMode == 3 || (outputMode == 0 && !connected);
        // instruments samplés : sur le téléphone, ou à la boîte à rythme si elle est branchée (au choix)
        boolean[] rm = new boolean[Kit.SIZE], ra = new boolean[Kit.SIZE];
        boolean samplesOnPhone = false;
        for (int i = 0; i < Kit.SIZE; i++) {
            if (kit.hasSample(i)) {
                // pas de note MIDI (« — ») : la boîte à rythme n'a rien à jouer → le sample reste sur le téléphone
                boolean viaMidi = kit.sampleMidi[i] && kit.notes[i] >= 0 && connected && outputMode != 2;
                rm[i] = viaMidi;
                ra[i] = !viaMidi || outputMode == 3;
                samplesOnPhone |= ra[i];
            } else {
                rm[i] = toMidi;
                ra[i] = toAudio;
            }
        }
        seq.setRouting(rm, ra);

        String s;
        if (toMidi && connected) {
            midiText.setTextColor(0xFF9DBA6E);
            s = f("MIDI : %s · canal %d", midi.connectedKey(), kit.channel);
        } else if (toMidi) {
            midiText.setTextColor(0xFFD9A04A);
            s = !midi.isSupported() ? t("MIDI non disponible")
                    : midi.isConnecting() ? t("MIDI : connexion…") : t("MIDI : aucune interface");
        } else {
            midiText.setTextColor(0xFF86A7B5);
            s = t("Sons internes");
        }
        if (toAudio && toMidi) s += t(" + sons internes");
        else if (samplesOnPhone && !toAudio) s += t(" + samples");
        if (setlist != null) s = setlistLine() + "   " + s;
        else if (!connected && outputMode != 2) s += t(" — appui long ici : diagnostic");
        midiText.setText(s);
    }

    private static String[] tr(String[] a) {
        String[] o = new String[a.length];
        for (int i = 0; i < a.length; i++) o[i] = t(a[i]);
        return o;
    }

    private static final String[] OUTPUT_MODES = {
            "Auto (MIDI si branché, sinon sons internes)",
            "MIDI uniquement",
            "Sons internes uniquement",
            "MIDI + sons internes"
    };

    private void refreshPlay() {
        setButtonColor(playBtn, seq.isRunning() ? C_PLAY_ON : C_PLAY);
        if (songBtn != null) songBtn.setText(modeLabel()); // « Grille » à l'arrêt, « Pattern » pendant la lecture
        boolean behind = songBehind();
        grid.setDimmed(behind ? f("♫ « %s » joue (mode Song) · appui long sur un instrument puis glisse pour régler son niveau", song.name) : null);
        if (bpmText != null) bpmText.setText(bpmLabel(currentBpm()));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    /** Marque comme modifié ce qui est à l'écran (pattern ou morceau). */
    private void markDirty() {
        if (mode == MODE_PATTERN) dirty = true;
        else songDirty = true;
        refreshName();
        scheduleAutosave();
    }

    /** Sauvegarde du travail en cours peu après chaque modif (protège d'un arrêt brutal de l'appli). */
    private final Runnable autosave = new Runnable() {
        @Override
        public void run() {
            storage.saveCurrentPattern(pattern);
            storage.saveCurrentSong(song);
        }
    };

    private void scheduleAutosave() {
        ui.removeCallbacks(autosave);
        ui.postDelayed(autosave, 1500);
    }

    private void onLengthButton() {
        if (mode == MODE_PATTERN) {
            pattern.length = Pattern.nextLength(pattern.length);
            lenBtn.setText(String.valueOf(pattern.length));
            grid.refresh();
            markDirty();
        } else if (mode == MODE_SEQ) {
            final Pattern p = current();
            final EditText ed = numberField(p.length);
            new AlertDialog.Builder(this)
                    .setTitle(f("Nombre de pas de « %s » (1–64)", song.label(editSeq)))
                    .setView(wrap(ed))
                    .setPositiveButton("OK", (d, w) -> {
                        p.length = parse(ed, p.length, 1, Pattern.MAX_STEPS);
                        lenBtn.setText(String.valueOf(p.length));
                        grid.refresh();
                        markDirty();
                    })
                    .setNegativeButton(t("Annuler"), null)
                    .show();
        }
    }

    // ------------------------------------------------------------------ transport

    private void play() {
        if (mode == MODE_SONG && song.totalSteps() == 0 && song.clips.isEmpty()) {
            if (!song.sequences.isEmpty()) { // pas d'arrangement : mode session
                sessionStart();
                return;
            }
            toast(t("Le morceau est vide : touche une ligne pour ajouter des blocs"));
            return;
        }
        if (outputMode == 1 && !midi.isConnected()) toast(t("Aucune sortie MIDI connectée"));
        audio.start();
        seq.setSongMode(mode == MODE_SONG);
        seq.setSongFrom(mode == MODE_SONG ? songView.startStep() : 0);
        if (mode != MODE_SONG) seq.setPattern(current());
        seq.start();
        songPlayback = mode == MODE_SONG;
        armNext();
        refreshPlay();
        stopTick();
        ui.post(tick);
    }

    private void stop() {
        songPlayback = false;
        stopTick();
        seq.stop();
        audio.stopClips(); // y compris un son qui continuait après la fin du morceau
        refreshPlay();
        grid.setPlayStep(-1);
        songView.setPlayPosition(-1);
        songView.setLive(-1, -1);
        songView.rewind(); // Stop = retour au début
        if (activeKit() != kit) {
            syncKit();
            grid.setLabels(kit.names);
            grid.refresh();
        }
    }

    private void setBpm(int bpm) {
        bpm = Kit.clamp(bpm, Sequencer.MIN_BPM, Sequencer.MAX_BPM);
        if (mode == MODE_PATTERN && !songBehind()) pattern.bpm = bpm;
        else song.bpm = bpm;
        seq.setBpm(bpm);
        bpmText.setText(bpmLabel(bpm));
        songView.invalidate();
        markDirty();
    }

    private void changeBpm(int delta) {
        setBpm(currentBpm() + delta);
    }

    private void askBpm() {
        final EditText ed = numberField(currentBpm());
        new AlertDialog.Builder(this)
                .setTitle("Tempo (" + Sequencer.MIN_BPM + "–" + Sequencer.MAX_BPM + " BPM)")
                .setView(wrap(ed))
                .setPositiveButton("OK", (d, w) -> setBpm(parse(ed, currentBpm(),
                        Sequencer.MIN_BPM, Sequencer.MAX_BPM)))
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    private View wrap(View v) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), dp(8), dp(20), 0);
        l.addView(v, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return l;
    }

    /** Liste de choix où certaines lignes peuvent être grisées. */
    private ArrayAdapter<String> menuAdapter(String[] items, final boolean[] enabled) {
        return new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            @Override
            public boolean isEnabled(int pos) {
                return enabled == null || enabled[pos];
            }

            @Override
            public View getView(int pos, View convert, android.view.ViewGroup parent) {
                View v = super.getView(pos, convert, parent);
                v.setEnabled(isEnabled(pos));
                v.setAlpha(isEnabled(pos) ? 1f : 0.35f);
                return v;
            }
        };
    }

    // ------------------------------------------------------------------ grille

    @Override
    public void onPatternEdited() {
        markDirty();
    }

    @Override
    public void onLevelChanged() {
        ui.removeCallbacks(saveMixer);
        ui.postDelayed(saveMixer, 500);
    }

    @Override
    public void onRowPreview(int row) {
        seq.preview(row, current());
    }

    /** Presse-papier d'une page de 16 pas (reste disponible d'un pattern / d'une séquence à l'autre). */
    private int[][] pageClip;

    @Override
    public void onPageMenu(final int page) {
        final Pattern cp = current();
        final int from = page * Pattern.PAGE;
        final String range = (from + 1) + "–" + Math.min(from + Pattern.PAGE, cp.length);
        new AlertDialog.Builder(this)
                .setTitle(f("Grille %s", range))
                .setAdapter(menuAdapter(new String[]{t("Effacer"), t("Copier"), t("Coller")},
                        new boolean[]{true, true, pageClip != null}), (d, which) -> {
                    if (which == 0) {
                        new AlertDialog.Builder(this)
                                .setTitle(t("Attention"))
                                .setMessage(f("Effacer la grille %s ?", range))
                                .setPositiveButton(t("Effacer"), (d2, w2) -> {
                                    for (int r = 0; r < Pattern.ROWS; r++)
                                        for (int s = 0; s < Pattern.PAGE; s++) cp.cells[r][from + s] = 0;
                                    grid.invalidate();
                                    markDirty();
                                })
                                .setNegativeButton(t("Annuler"), null)
                                .show();
                    } else if (which == 1) {
                        pageClip = new int[Pattern.ROWS][Pattern.PAGE];
                        for (int r = 0; r < Pattern.ROWS; r++)
                            System.arraycopy(cp.cells[r], from, pageClip[r], 0, Pattern.PAGE);
                        toast(f("Grille %s copiée", range));
                    } else if (pageClip != null) {
                        for (int r = 0; r < Pattern.ROWS; r++)
                            System.arraycopy(pageClip[r], 0, cp.cells[r], from, Pattern.PAGE);
                        grid.invalidate();
                        markDirty();
                        toast(f("Collé dans %s", range));
                    }
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    // ------------------------------------------------------------------ morceau

    @Override
    public void onSequenceLabelTap(final int row) {
        int n = song.sequences.size();
        if (row == n && n < Song.MAX_SEQ) {
            sequenceDialog(-1);
            return;
        }
        if (row >= n) return;
        String[] items = {t("▶ Lancer (mode session)"), f("Enchaînement : %s…", song.followLabel(row)),
                t("Éditer la grille"), t("Renommer / nombre de pas"), t("Dupliquer la séquence"),
                t("Supprimer la séquence")};
        new AlertDialog.Builder(this)
                .setTitle(song.label(row))
                .setAdapter(menuAdapter(items, new boolean[]{true, true, true, true, n < Song.MAX_SEQ, true}), (d, w0) -> {
                    if (w0 == 0) {
                        footLaunch(row);
                        return;
                    }
                    if (w0 == 1) {
                        followDialog(row);
                        return;
                    }
                    int which = w0 - 2;
                    if (which == 0) {
                        editSeq = row;
                        setMode(MODE_SEQ);
                    } else if (which == 1) {
                        sequenceDialog(row);
                    } else if (which == 2) {
                        pushUndo(t("dupliquer la séquence"));
                        Pattern copy = song.sequences.get(row).copy();
                        copy.name = copy.name + t(" bis");
                        song.sequences.add(copy);
                        songChanged();
                    } else {
                        new AlertDialog.Builder(this)
                                .setTitle(t("Attention"))
                                .setMessage(f("Supprimer la séquence « %s » et tous ses blocs dans le morceau ?", song.label(row)))
                                .setPositiveButton(t("Supprimer"), (d2, w2) -> {
                                    pushUndo(t("supprimer la séquence"));
                                    song.removeSequence(row);
                                    songChanged();
                                })
                                .setNegativeButton(t("Annuler"), null)
                                .show();
                    }
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    /**
     * Enchaînement d'une séquence en mode session (comme les « follow actions » d'Ableton) :
     * en boucle sans fin, ou jouée N fois puis la séquence choisie (ou Stop).
     */
    private void followDialog(final int row) {
        final Pattern p = song.sequences.get(row);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        final android.widget.RadioGroup rg = new android.widget.RadioGroup(this);
        final android.widget.RadioButton loop = new android.widget.RadioButton(this);
        loop.setText(t("En boucle sans fin"));
        loop.setId(View.generateViewId());
        final android.widget.RadioButton times = new android.widget.RadioButton(this);
        times.setText(t("Jouer un nombre de fois, puis enchaîner"));
        times.setId(View.generateViewId());
        rg.addView(loop);
        rg.addView(times);
        box.addView(rg);

        LinearLayout r1 = new LinearLayout(this);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        r1.setPadding(dp(32), dp(6), 0, 0);
        TextView l1 = new TextView(this);
        l1.setText(t("Nombre de fois : "));
        r1.addView(l1);
        final EditText count = numberField(p.repeat > 0 ? p.repeat : 4);
        r1.addView(count, new LinearLayout.LayoutParams(dp(80), LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(r1);

        LinearLayout r2 = new LinearLayout(this);
        r2.setGravity(Gravity.CENTER_VERTICAL);
        r2.setPadding(dp(32), dp(6), 0, 0);
        TextView l2 = new TextView(this);
        l2.setText(t("Puis : "));
        r2.addView(l2);
        final Spinner next = new Spinner(this);
        List<String> opts = new ArrayList<>();
        opts.add(t("Stop"));
        for (int i = 0; i < song.sequences.size(); i++) opts.add(song.label(i) + (i == row ? t(" (elle-même)") : ""));
        next.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, opts));
        int f = p.repeat > 0 ? song.followOf(row) : (row + 1 < song.sequences.size() ? row + 1 : -1);
        next.setSelection(f + 1);
        r2.addView(next);
        box.addView(r2);

        TextView help = new TextView(this);
        help.setText(t("S'applique quand la séquence est lancée en mode session (menu ▶ Lancer, footswitch, "
                + "ou Play sans arrangement). Dans l'arrangement, les blocs s'enchaînent comme dessinés."));
        help.setTextColor(0xFF9C968B);
        help.setPadding(0, dp(12), 0, 0);
        box.addView(help);

        Runnable en = () -> {
            boolean on = times.isChecked();
            count.setEnabled(on);
            next.setEnabled(on);
            r1.setAlpha(on ? 1f : 0.4f);
            r2.setAlpha(on ? 1f : 0.4f);
        };
        rg.check(p.repeat > 0 ? times.getId() : loop.getId());
        rg.setOnCheckedChangeListener((g, id) -> en.run());
        en.run();

        new AlertDialog.Builder(this)
                .setTitle(f("Enchaînement de %s", song.label(row)))
                .setView(wrap(box))
                .setPositiveButton("OK", (d, w) -> {
                    int rep = times.isChecked() ? parse(count, 4, 1, Pattern.MAX_REPEAT) : 0;
                    int fol = rep > 0 ? next.getSelectedItemPosition() - 1 : Pattern.FOLLOW_STOP;
                    if (rep == p.repeat && (rep == 0 || fol == p.follow)) return;
                    pushUndo(t("enchaînement"));
                    p.repeat = rep;
                    p.follow = fol;
                    songChanged();
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    /** Mode session : lance la 1re séquence ; les enchaînements font le reste. */
    private void sessionStart() {
        footLaunch(0);
        songPlayback = true; // fin (Stop) : en setlist, le morceau suivant est chargé
    }

    /** Création (idx = -1) ou modification d'une séquence : nom, nombre de pas, contenu de départ. */
    private void sequenceDialog(final int idx) {
        final boolean create = idx < 0;
        final Pattern existing = create ? null : song.sequences.get(idx);
        int number = create ? song.sequences.size() + 1 : idx + 1;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView l1 = new TextView(this);
        l1.setText(f("Nom (le numéro %d. est ajouté automatiquement)", number));
        box.addView(l1);
        final EditText nameEd = new EditText(this);
        nameEd.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        nameEd.setSingleLine(true);
        nameEd.setHint(t("Intro, Couplet, Refrain, Pont…"));
        if (!create) nameEd.setText(existing.name);
        box.addView(nameEd);
        TextView l2 = new TextView(this);
        l2.setText(t("Nombre de pas (1 à 64)"));
        l2.setPadding(0, dp(10), 0, 0);
        box.addView(l2);
        final EditText stepsEd = numberField(create ? 16 : existing.length);
        stepsEd.setGravity(Gravity.START);
        box.addView(stepsEd);

        final Spinner src = new Spinner(this);
        final List<String> saved = storage.listPatterns();
        if (create) {
            TextView l3 = new TextView(this);
            l3.setText(t("Contenu de départ"));
            l3.setPadding(0, dp(10), 0, 0);
            box.addView(l3);
            List<String> opts = new ArrayList<>();
            opts.add(t("Grille vide"));
            opts.add(t("Importer un fichier MIDI (export Ableton…)"));
            opts.add(f("Copie du pattern en cours (« %s »)", pattern.name));
            for (String s : saved) opts.add(f("Pattern « %s »", s));
            src.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, opts));
            box.addView(src);
        }

        new AlertDialog.Builder(this)
                .setTitle(create ? f("Nouvelle séquence %d", number) : f("Séquence %d", number))
                .setView(wrap(box))
                .setPositiveButton("OK", (d, w) -> {
                    String name = nameEd.getText().toString().trim();
                    if (name.isEmpty()) name = create ? f("Séquence %d", number) : existing.name;
                    int steps = parse(stepsEd, create ? 16 : existing.length, 1, Pattern.MAX_STEPS);
                    if (!(create && src.getSelectedItemPosition() == 1))
                        pushUndo(create ? t("nouvelle séquence") : t("modifier la séquence"));
                    if (create) {
                        Pattern p;
                        int choice = src.getSelectedItemPosition();
                        if (choice == 1) {
                            importSeqName = nameEd.getText().toString().trim();
                            pickMidi(REQ_IMPORT_SEQ, false);
                            return;
                        } else if (choice == 2) {
                            p = pattern.copy();
                        } else if (choice >= 3) {
                            try {
                                p = storage.loadPattern(saved.get(choice - 3));
                            } catch (Exception e) {
                                toast(t("Erreur de chargement : ") + e.getMessage());
                                p = new Pattern();
                            }
                        } else {
                            p = new Pattern();
                        }
                        p.name = name;
                        p.length = steps;
                        song.sequences.add(p);
                    } else {
                        existing.name = name;
                        existing.length = steps;
                    }
                    songChanged();
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    @Override
    public void onStartChanged(int step) {
        toast(step <= 0 ? t("Départ : début du morceau")
                : f("Départ : mesure %d (%s) — touche à gauche de la règle pour revenir au début",
                        step / SongView.BAR + 1, Song.time(song.seconds(step))));
    }

    @Override
    public void onTimelineTap(int row, int entry) {
        int n = song.sequences.size();
        if (row >= n) {
            if (row == n && n < Song.MAX_SEQ) sequenceDialog(-1);
            return;
        }
        if (entry >= 0 && song.arrangement.get(entry) == row) return; // c'est le bloc lui-même
        pushUndo(entry < 0 ? t("ajouter un bloc") : t("remplacer un bloc"));
        if (entry < 0) song.arrangement.add(row);          // ajout au bout
        else song.arrangement.set(entry, row);              // remplacement
        songChanged();
    }

    private int blockHints;

    @Override
    public void onBlockTap(int entry) {
        if (blockHints++ < 3) toast(t("Double-tap : supprimer le bloc · appui long : le déplacer (ou menu)"));
    }

    @Override
    public void onBlockDoubleTap(int entry) {
        if (entry < 0 || entry >= song.arrangement.size()) return;
        pushUndo(t("supprimer un bloc"));
        song.arrangement.remove(entry);
        songChanged();
        toast(t("Bloc supprimé · ↶ pour annuler"));
    }

    @Override
    public void onBlockMoved(int from, int to) {
        List<Integer> a = song.arrangement;
        if (from < 0 || from >= a.size() || to < 0 || to >= a.size() || from == to) return;
        pushUndo(t("déplacer un bloc"));
        // case par case (taille constante) pour ne pas perturber une lecture en cours
        int v = a.get(from);
        if (from < to) for (int i = from; i < to; i++) a.set(i, a.get(i + 1));
        else for (int i = from; i > to; i--) a.set(i, a.get(i - 1));
        a.set(to, v);
        songChanged();
    }

    @Override
    public void onSequenceMoved(int from, int to) {
        pushUndo(t("déplacer la séquence"));
        song.moveSequence(from, to);
        songChanged();
        toast(f("%s déplacée", song.label(to)));
    }

    @Override
    public void onBlockLongPress(final int entry) {
        final int size = song.arrangement.size();
        String[] items = {t("Dupliquer (insérer une copie après)"), t("Déplacer vers la gauche"),
                t("Déplacer vers la droite"), t("Supprimer ce bloc")};
        new AlertDialog.Builder(this)
                .setTitle(f("Bloc %d : %s", entry + 1, song.label(song.arrangement.get(entry))))
                .setAdapter(menuAdapter(items, new boolean[]{true, entry > 0, entry < size - 1, true}),
                        (d, which) -> {
                            List<Integer> a = song.arrangement;
                            if (entry >= a.size()) return;
                            pushUndo(items[which].toLowerCase(java.util.Locale.ROOT));
                            int v = a.get(entry);
                            if (which == 0) {
                                a.add(entry + 1, v);
                            } else if (which == 1) {
                                a.set(entry, a.get(entry - 1));
                                a.set(entry - 1, v);
                            } else if (which == 2) {
                                a.set(entry, a.get(entry + 1));
                                a.set(entry + 1, v);
                            } else {
                                a.remove(entry);
                            }
                            songChanged();
                        })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    // ------------------------------------------------------------------ annuler (mode Song)

    /** État du morceau avant une modification : séquences (mêmes objets), noms, longueurs, arrangement. */
    private static final class SongSnapshot {
        final String what;
        final Pattern[] seqs;
        final String[] names;
        final int[] lengths, arr;
        final List<Song.AudioClip> clips = new ArrayList<>();

        SongSnapshot(Song s, String what) {
            for (Song.AudioClip c : s.clips) clips.add(c.copy());
            this.what = what;
            seqs = s.sequences.toArray(new Pattern[0]);
            names = new String[seqs.length];
            lengths = new int[seqs.length];
            for (int i = 0; i < seqs.length; i++) { names[i] = seqs[i].name; lengths[i] = seqs[i].length; }
            arr = new int[s.arrangement.size()];
            for (int i = 0; i < arr.length; i++) arr[i] = s.arrangement.get(i);
        }
    }

    private static final int UNDO_MAX = 50;
    private final java.util.ArrayDeque<SongSnapshot> undoStack = new java.util.ArrayDeque<>();

    /** À appeler juste avant de modifier la structure du morceau. */
    private void pushUndo(String what) {
        undoStack.push(new SongSnapshot(song, what));
        while (undoStack.size() > UNDO_MAX) undoStack.removeLast();
        refreshUndo();
    }

    private void undo() {
        SongSnapshot s = undoStack.poll();
        if (s == null) {
            toast(t("Rien à annuler"));
            return;
        }
        for (int i = 0; i < s.seqs.length; i++) { s.seqs[i].name = s.names[i]; s.seqs[i].length = s.lengths[i]; }
        restoreList(song.sequences, java.util.Arrays.asList(s.seqs));
        List<Integer> arr = new ArrayList<>();
        for (int v : s.arr) arr.add(v);
        restoreList(song.arrangement, arr);
        song.clips.clear();
        song.clips.addAll(s.clips);
        if (editSeq >= song.sequences.size()) editSeq = -1;
        songChanged();
        refreshUndo();
        toast(f("Annulé : %s", s.what));
    }

    /** Remet le contenu d'une liste en place, case par case quand c'est possible (lecture en cours). */
    private static <T> void restoreList(List<T> dst, List<T> src) {
        int common = Math.min(dst.size(), src.size());
        for (int i = 0; i < common; i++) if (dst.get(i) != src.get(i)) dst.set(i, src.get(i));
        if (src.size() > common) dst.addAll(src.subList(common, src.size()));
        while (dst.size() > src.size()) dst.remove(dst.size() - 1);
    }

    private void refreshUndo() {
        if (undoBtn == null) return;
        undoBtn.setVisibility(mode == MODE_SONG ? View.VISIBLE : View.GONE);
        undoBtn.setAlpha(undoStack.isEmpty() ? 0.35f : 1f);
    }

    private void songChanged() {
        songDirty = true;
        songView.clearSelection();
        refreshName();
        scheduleAutosave();
    }

    // ------------------------------------------------------------------ MIDI

    @Override
    public void onMidiStatusChanged() {
        refreshMidi();
    }

    @Override
    public void onMidiDevicesChanged() {
        midi.autoConnect(storage.getMidiPortKey());
        refreshMidi();
    }

    // ------------------------------------------------------------------ Save / Load

    /** (java.util.function n'existe qu'à partir d'Android 7 : petites interfaces maison.) */
    private interface NameTest { boolean test(String name); }

    private interface NameAction { void accept(String name); }

    private interface FolderAction { void accept(String folder, String name); }

    /** Tous les dossiers d'une rubrique (« Concert », « Concert/Rappels »…). */
    private List<String> allFolders(String kind, String folder) {
        List<String> out = new ArrayList<>();
        for (String d : storage.listDirs(kind, folder)) {
            String r = folder.isEmpty() ? d : folder + "/" + d;
            out.add(r);
            out.addAll(allFolders(kind, r));
        }
        return out;
    }

    /** Nom + dossier (set) puis enregistrement, avec confirmation si le fichier existe déjà. */
    private void askSaveIn(final String kind, String title, final String initial, String folder0,
                           final FolderAction save) {
        final String initialRel = Storage.rel(folder0, initial);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        final EditText ed = new EditText(this);
        ed.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        ed.setSingleLine(true);
        ed.setText(initial);
        ed.setSelectAllOnFocus(true);
        box.addView(ed);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView fl = new TextView(this);
        fl.setText(t("Dossier : "));
        row.addView(fl);
        final Spinner sp = new Spinner(this);
        row.addView(sp, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(row);
        final String[] folder = {folder0 == null ? "" : folder0};
        final List<String> folders = new ArrayList<>();
        final Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            folders.clear();
            folders.add("");
            folders.addAll(allFolders(kind, ""));
            if (!folders.contains(folder[0])) folders.add(folder[0]);
            List<String> labels = new ArrayList<>();
            for (String fo : folders) labels.add(fo.isEmpty() ? t("(racine)") : "📁 " + fo.replace("/", " › "));
            labels.add(t("+ Nouveau dossier…"));
            sp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
            sp.setSelection(folders.indexOf(folder[0]));
        };
        fill[0].run();
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                if (pos < folders.size()) {
                    folder[0] = folders.get(pos);
                    return;
                }
                askNewFolder(kind, "", nf -> { folder[0] = nf; fill[0].run(); });
                sp.setSelection(folders.indexOf(folder[0]));
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(t("Enregistrer"), (d, w) -> {
                    final String name = Storage.cleanName(ed.getText().toString());
                    if (name.isEmpty()) {
                        toast(t("Nom vide"));
                        return;
                    }
                    final String fo = folder[0];
                    String rel = Storage.rel(fo, name);
                    if (storage.exists(kind, rel) && !rel.equals(initialRel)) {
                        new AlertDialog.Builder(this)
                                .setMessage(f("« %s » existe déjà. Remplacer ?", rel))
                                .setPositiveButton(t("Remplacer"), (d2, w2) -> save.accept(fo, name))
                                .setNegativeButton(t("Annuler"), null)
                                .show();
                    } else {
                        save.accept(fo, name);
                    }
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    /** Crée un dossier (set) dans « parent ». */
    private void askNewFolder(final String kind, final String parent, final NameAction done) {
        final EditText ed = new EditText(this);
        ed.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        ed.setSingleLine(true);
        ed.setHint(t("Ex. Concert Pogo, Répètes…"));
        new AlertDialog.Builder(this)
                .setTitle(t("Nouveau dossier"))
                .setView(wrap(ed))
                .setPositiveButton("OK", (d, w) -> {
                    String n = Storage.cleanName(ed.getText().toString());
                    if (n.isEmpty()) return;
                    String fo = Storage.rel(parent, n);
                    try {
                        storage.mkdir(kind, fo);
                        done.accept(fo);
                    } catch (Exception e) {
                        toast(t("Erreur : ") + e.getMessage());
                    }
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    private void askSave() {
        if (song.isEmpty()) {
            askSavePattern();
            return;
        }
        String pat = f("Le pattern « %s »", pattern.name);
        String sng = f("Le morceau « %s »", song.name);
        final boolean songFirst = mode != MODE_PATTERN;
        String add = f("Ajouter « %s » à une setlist…", song.name);
        new AlertDialog.Builder(this)
                .setTitle(t("Enregistrer"))
                .setItems(songFirst ? new String[]{sng, pat, add} : new String[]{pat, sng, add}, (d, which) -> {
                    if (which == 2) addSongToSetlist();
                    else if ((which == 0) == songFirst) askSaveSong();
                    else askSavePattern();
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    /** « New » : repartir de zéro (morceau ou pattern vide), avec confirmation si rien n'est enregistré. */
    private void askNew() {
        final boolean songFirst = mode != MODE_PATTERN;
        String sng = t("Nouveau morceau (vide)"), pat = t("Nouveau pattern (vide)");
        new AlertDialog.Builder(this)
                .setTitle(t("Nouveau"))
                .setItems(songFirst ? new String[]{sng, pat} : new String[]{pat, sng}, (d, which) -> {
                    if ((which == 0) == songFirst) {
                        confirmDiscard(true, () -> {
                            if (seq.isRunning()) stop();
                            Song ns = new Song();
                            ns.bpm = song.bpm;
                            setSong(ns);
                        });
                    } else {
                        confirmDiscard(false, () -> {
                            if (seq.isRunning()) stop();
                            newPattern();
                        });
                    }
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    private void askSavePattern() {
        askSaveIn(Storage.PATTERNS, t("Enregistrer le pattern"), pattern.name, patternFolder, (folder, name) -> {
            pattern.name = name;
            try {
                storage.savePattern(pattern, folder);
                patternFolder = folder;
                storage.setFolder(Storage.PATTERNS, folder);
                dirty = false;
                refreshName();
                toast(t("Pattern enregistré"));
            } catch (Exception e) {
                toast(t("Erreur d'enregistrement : ") + e.getMessage());
            }
        });
    }

    private void askSaveSong() {
        askSaveIn(Storage.SONGS, t("Enregistrer le morceau"), song.name, songFolder, (folder, name) -> {
            song.name = name;
            try {
                storage.saveSong(song, folder);
                songFolder = folder;
                storage.setFolder(Storage.SONGS, folder);
                songDirty = false;
                refreshName();
                toast(t("Morceau enregistré"));
            } catch (Exception e) {
                toast(t("Erreur d'enregistrement : ") + e.getMessage());
            }
        });
    }

    private void showLoad() {
        final boolean songFirst = mode != MODE_PATTERN;
        String[] items = songFirst
                ? new String[]{t("Un morceau…"), t("Un pattern…"),
                t("Importer des fichiers MIDI (une séquence par fichier)…"), t("Setlists (live)…"),
                t("Importer un projet Ableton (.als)…"), t("Gérer les fichiers (supprimer…)")}
                : new String[]{t("Un pattern…"), t("Un morceau…"), t("Importer un fichier MIDI dans le pattern…"),
                t("Setlists (live)…"), t("Importer un projet Ableton (.als)…"), t("Gérer les fichiers (supprimer…)")};
        new AlertDialog.Builder(this)
                .setTitle(t("Charger"))
                .setItems(items, (d, which) -> {
                    if (which == 5) {
                        showFiles();
                    } else if (which == 4) {
                        pickMidi(REQ_ALS, false);
                    } else if (which == 3) {
                        showSetlists();
                    } else if (which == 2) {
                        if (songFirst) {
                            if (song.sequences.size() >= Song.MAX_SEQ) toast(f("Le morceau a déjà %d séquences", Song.MAX_SEQ));
                            else pickMidi(REQ_IMPORT_SONG, true);
                        } else {
                            confirmDiscard(false, () -> pickMidi(REQ_IMPORT_PATTERN, false));
                        }
                    } else if ((which == 0) == songFirst) showLoadSongs();
                    else showLoadPatterns();
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    // ------------------------------------------------------------------ gestionnaire de fichiers

    /** Gestionnaire de fichiers : setlists, morceaux, patterns et sons. Toute suppression est confirmée. */
    private void showFiles() {
        String[] items = {
                f("Setlists (%d)", storage.listSetlists().size()),
                f("Morceaux (%d)", storage.listSongs().size()),
                f("Patterns (%d)", storage.listPatterns().size()),
                f("Sons (%d)", storage.listSounds().size())};
        new AlertDialog.Builder(this)
                .setTitle(t("Gérer les fichiers"))
                .setItems(items, (d, w) -> {
                    if (w == 0) manageSetlists();
                    else if (w == 3) manageSounds();
                    else manageFolder(w == 1 ? Storage.SONGS : Storage.PATTERNS, "");
                })
                .setNegativeButton(t("Fermer"), null)
                .show();
    }

    /** Travail sur les fichiers en arrière-plan (le dossier du téléphone peut être lent), puis suite à l'écran. */
    private interface Work<T> { T run() throws Exception; }

    private interface Then<T> { void on(T r); }

    private <T> void inBackground(final Work<T> work, final Then<T> then) {
        new Thread(() -> {
            try {
                final T r = work.run();
                ui.post(() -> then.on(r));
            } catch (final Exception e) {
                ui.post(() -> toast(t("Erreur : ") + e.getMessage()));
            }
        }, "files").start();
    }

    private static void soundsOf(Kit k, java.util.Set<String> out) {
        if (k != null) for (int i = 0; i < Kit.SIZE; i++) if (k.hasSample(i)) out.add(k.samples[i]);
    }

    private static void soundsOf(Song s, java.util.Set<String> out) {
        soundsOf(s.kit, out);
        for (Song.AudioClip c : s.clips) if (c.file != null) out.add(c.file);
        for (Pattern q : s.sequences) soundsOf(q.kit, out);
    }

    /** Sons utilisés par ce qui reste : morceaux (sauf ceux de skip), patterns, kits, et ce qui est à l'écran. */
    private static final class Usage {
        final java.util.Set<String> used = new java.util.HashSet<>();
        /** Un fichier n'a pas pu être lu : on ne sait pas quels sons il utilise, on n'en supprime aucun. */
        boolean unsure;
    }

    private Usage soundUsage(java.util.Set<String> skipSongs, Kit k0, Song s0, String s0rel, Pattern p0) {
        Usage u = new Usage();
        for (String r : storage.listSongs()) {
            if (skipSongs.contains(r)) continue;
            try { soundsOf(storage.loadSong(r), u.used); } catch (Exception e) { u.unsure = true; }
        }
        for (String r : storage.listPatterns()) {
            try { soundsOf(storage.loadPattern(r).kit, u.used); } catch (Exception e) { u.unsure = true; }
        }
        for (String n : storage.listKits()) {
            try { soundsOf(storage.loadKit(n), u.used); } catch (Exception e) { u.unsure = true; }
        }
        soundsOf(k0, u.used);
        if (p0 != null) soundsOf(p0.kit, u.used);
        if (s0 != null && !skipSongs.contains(s0rel)) soundsOf(s0, u.used);
        return u;
    }

    /** Retire ces morceaux de toutes les setlists. Renvoie le nombre de setlists modifiées. */
    private int removeFromSetlists(java.util.Set<String> rels) throws Exception {
        int n = 0;
        for (String name : storage.listSetlists()) {
            Setlist sl = storage.loadSetlist(name);
            if (sl.songs.removeAll(rels)) {
                storage.saveSetlist(sl);
                n++;
            }
        }
        return n;
    }

    /** Après des changements de fichiers : la setlist active est relue (ou quittée si elle n'existe plus). */
    private void refreshActiveSetlist() {
        if (setlist == null) return;
        try {
            if (!storage.listSetlists().contains(setlist.name)) throw new Exception();
            setlist = storage.loadSetlist(setlist.name);
            if (setlist.songs.isEmpty()) throw new Exception();
            if (slIdx >= setlist.songs.size()) slIdx = setlist.songs.size() - 1;
            slNext = -1;
        } catch (Exception e) {
            setlist = null;
            storage.setActiveSetlist(null);
        }
        armNext();
        refreshMidi();
    }

    private void manageSetlists() {
        final List<String> names = storage.listSetlists();
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(t("Gérer les setlists"))
                .setNegativeButton(t("Retour"), (d, w) -> showFiles());
        if (names.isEmpty()) b.setMessage(t("Aucune setlist."));
        else b.setItems(names.toArray(new String[0]), (d, i) -> setlistActions(names.get(i)));
        b.show();
    }

    private void setlistActions(final String name) {
        String[] items = {t("Supprimer la setlist seulement (les morceaux restent)"),
                t("Supprimer la setlist, ses morceaux et leurs sons…")};
        new AlertDialog.Builder(this)
                .setTitle(name)
                .setItems(items, (d, w) -> {
                    if (w == 0) {
                        new AlertDialog.Builder(this)
                                .setMessage(f("Supprimer la setlist « %s » ? Ses morceaux restent dans Morceaux.", name))
                                .setPositiveButton(t("Supprimer"), (d2, w2) -> {
                                    storage.deleteSetlist(name);
                                    refreshActiveSetlist();
                                    toast(f("« %s » supprimée", name));
                                    manageSetlists();
                                })
                                .setNegativeButton(t("Annuler"), null)
                                .show();
                    } else {
                        purgeSetlist(name);
                    }
                })
                .setNegativeButton(t("Retour"), (d, w) -> manageSetlists())
                .show();
    }

    /**
     * Supprime une setlist avec ses morceaux et leurs sons : seulement les morceaux qu'aucune autre setlist
     * n'utilise, et seulement les sons que plus rien n'utilise (autres morceaux, patterns, kits, écran).
     */
    private void purgeSetlist(final String name) {
        final Kit k0 = kit;
        final Song s0 = song;
        final String s0rel = Storage.rel(songFolder, song.name);
        final Pattern p0 = pattern;
        toast(t("Analyse des fichiers…"));
        inBackground(() -> {
            Setlist sl = storage.loadSetlist(name);
            java.util.Set<String> other = new java.util.HashSet<>();
            for (String n : storage.listSetlists()) {
                if (n.equals(name)) continue;
                try { other.addAll(storage.loadSetlist(n).songs); } catch (Exception ignored) { }
            }
            java.util.Set<String> del = new java.util.LinkedHashSet<>();
            int kept = 0;
            for (String r : sl.songs) {
                if (other.contains(r)) kept++;
                else if (storage.songExists(r)) del.add(r);
            }
            java.util.Set<String> theirs = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String r : del) {
                try { soundsOf(storage.loadSong(r), theirs); } catch (Exception ignored) { }
            }
            Usage u = soundUsage(del, k0, s0, s0rel, p0);
            List<String> snd = new ArrayList<>();
            if (!u.unsure) for (String s : theirs) if (!u.used.contains(s) && storage.soundExists(s)) snd.add(s);
            return new Object[]{del, kept, snd, u.unsure};
        }, r -> {
            @SuppressWarnings("unchecked") final java.util.Set<String> del = (java.util.Set<String>) r[0];
            final int kept = (Integer) r[1];
            @SuppressWarnings("unchecked") final List<String> snd = (List<String>) r[2];
            boolean unsure = (Boolean) r[3];
            String msg = f("Supprimer définitivement la setlist « %s », %d morceau(x) et %d son(s) ?", name, del.size(), snd.size());
            if (kept > 0) msg += "\n\n" + f("%d morceau(x) sont gardés : ils sont aussi dans une autre setlist.", kept);
            msg += "\n\n" + t("Les sons encore utilisés par d'autres morceaux, patterns ou kits sont gardés.");
            if (unsure) msg += "\n\n" + t("Un fichier n'a pas pu être lu : aucun son n'est supprimé, par sécurité.");
            new AlertDialog.Builder(this)
                    .setTitle(t("Supprimer"))
                    .setMessage(msg)
                    .setPositiveButton(t("Supprimer"), (d, w) -> inBackground(() -> {
                        int n = 0, m = 0;
                        java.util.Set<String> dirs = new java.util.TreeSet<>(java.util.Collections.reverseOrder());
                        for (String s : del) {
                            if (storage.deleteSong(s)) n++;
                            for (String dd = Storage.folderOf(s); !dd.isEmpty(); dd = Storage.folderOf(dd)) dirs.add(dd);
                        }
                        for (String dd : dirs) storage.deleteDir(Storage.SONGS, dd); // dossiers devenus vides
                        for (String s : snd) if (storage.deleteSound(s)) m++;
                        storage.deleteSetlist(name);
                        return new int[]{n, m};
                    }, c -> {
                        refreshActiveSetlist();
                        toast(f("Setlist supprimée : %d morceau(x) et %d son(s) effacés", c[0], c[1]));
                        manageSetlists();
                    }))
                    .setNegativeButton(t("Annuler"), null)
                    .show();
        });
    }

    /** Morceaux ou patterns : dossiers puis fichiers. Tap sur un dossier = l'ouvrir, sur un fichier = le supprimer. */
    private void manageFolder(final String kind, final String folder) {
        final boolean songs = kind.equals(Storage.SONGS);
        final List<String> labels = new ArrayList<>();
        final List<String[]> acts = new ArrayList<>(); // {type, chemin}
        if (!folder.isEmpty()) {
            labels.add("◀  ..");
            acts.add(new String[]{"up", Storage.folderOf(folder)});
        }
        for (String d : storage.listDirs(kind, folder)) {
            labels.add("📁  " + d);
            acts.add(new String[]{"dir", folder.isEmpty() ? d : folder + "/" + d});
        }
        for (String n : storage.listNames(kind, folder)) {
            labels.add("🗑  " + n);
            acts.add(new String[]{"file", folder.isEmpty() ? n : folder + "/" + n});
        }
        String title = (songs ? t("Gérer les morceaux") : t("Gérer les patterns"))
                + (folder.isEmpty() ? "" : "  › " + folder.replace("/", " › "));
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title)
                .setNegativeButton(t("Retour"), (d, w) -> {
                    if (folder.isEmpty()) showFiles();
                    else manageFolder(kind, Storage.folderOf(folder));
                });
        if (!folder.isEmpty()) b.setNeutralButton(t("Supprimer ce dossier…"), (d, w) -> deleteFolder(kind, folder));
        if (labels.isEmpty()) b.setMessage(songs ? t("Aucun morceau.") : t("Aucun pattern."));
        else b.setItems(labels.toArray(new String[0]), (d, i) -> {
            final String[] a = acts.get(i);
            if (!a[0].equals("file")) {
                manageFolder(kind, a[1]);
                return;
            }
            new AlertDialog.Builder(this)
                    .setMessage(songs ? f("Supprimer définitivement le morceau « %s » ? Il sera aussi retiré des setlists.", a[1])
                            : f("Supprimer définitivement le pattern « %s » ?", a[1]))
                    .setPositiveButton(t("Supprimer"), (d2, w2) -> inBackground(() -> {
                        boolean ok = storage.delete(kind, a[1]);
                        if (ok && songs) removeFromSetlists(java.util.Collections.singleton(a[1]));
                        return ok;
                    }, ok -> {
                        if (songs) refreshActiveSetlist();
                        toast(ok ? f("« %s » supprimé", Setlist.title(a[1])) : t("Suppression impossible"));
                        manageFolder(kind, folder);
                    }))
                    .setNegativeButton(t("Annuler"), (d2, w2) -> manageFolder(kind, folder))
                    .show();
        });
        b.show();
    }

    private void deleteFolder(final String kind, final String folder) {
        final boolean songs = kind.equals(Storage.SONGS);
        int n = 0;
        java.util.ArrayDeque<String> q = new java.util.ArrayDeque<>();
        q.add(folder);
        while (!q.isEmpty()) {
            String d = q.poll();
            n += storage.listNames(kind, d).size();
            for (String s : storage.listDirs(kind, d)) q.add(d + "/" + s);
        }
        new AlertDialog.Builder(this)
                .setMessage(songs ? f("Supprimer définitivement le dossier « %s » et ses %d morceau(x) ? Ils seront aussi retirés des setlists. Les sons restent (Sons → supprimer les sons inutilisés).", folder, n)
                        : f("Supprimer définitivement le dossier « %s » et ses %d pattern(s) ?", folder, n))
                .setPositiveButton(t("Supprimer"), (d, w) -> inBackground(() -> {
                    List<String> gone = storage.deleteTree(kind, folder);
                    if (songs && !gone.isEmpty()) removeFromSetlists(new java.util.HashSet<>(gone));
                    return gone.size();
                }, c -> {
                    if (songs) refreshActiveSetlist();
                    toast(f("%d fichier(s) supprimé(s)", c));
                    manageFolder(kind, Storage.folderOf(folder));
                }))
                .setNegativeButton(t("Annuler"), (d, w) -> manageFolder(kind, folder))
                .show();
    }

    /** Sons : ceux que plus rien n'utilise sont signalés, et peuvent être supprimés d'un coup. */
    private void manageSounds() {
        final Kit k0 = kit;
        final Song s0 = song;
        final String s0rel = Storage.rel(songFolder, song.name);
        final Pattern p0 = pattern;
        toast(t("Analyse des fichiers…"));
        inBackground(() -> new Object[]{storage.listSounds(),
                soundUsage(java.util.Collections.<String>emptySet(), k0, s0, s0rel, p0)}, r -> {
            @SuppressWarnings("unchecked") final List<String> all = (List<String>) r[0];
            final Usage u = (Usage) r[1];
            final List<String> unused = new ArrayList<>();
            String[] items = new String[all.size()];
            for (int i = 0; i < all.size(); i++) {
                boolean free = !u.unsure && !u.used.contains(all.get(i));
                if (free) unused.add(all.get(i));
                items[i] = all.get(i) + (free ? "   · " + t("inutilisé") : "");
            }
            AlertDialog.Builder b = new AlertDialog.Builder(this)
                    .setTitle(f("Sons (%d)", all.size()))
                    .setNegativeButton(t("Retour"), (d, w) -> showFiles());
            if (all.isEmpty()) b.setMessage(t("Aucun son."));
            else b.setItems(items, (d, i) -> {
                final String s = all.get(i);
                boolean used = u.unsure || u.used.contains(s);
                new AlertDialog.Builder(this)
                        .setMessage(used ? f("« %s » est utilisé par un morceau, un pattern ou un kit : il ne sera plus joué. Supprimer quand même ?", s)
                                : f("Supprimer définitivement « %s » ?", s))
                        .setPositiveButton(t("Supprimer"), (d2, w2) -> inBackground(() -> storage.deleteSound(s), ok -> {
                            toast(ok ? f("« %s » supprimé", s) : t("Suppression impossible"));
                            manageSounds();
                        }))
                        .setNegativeButton(t("Annuler"), (d2, w2) -> manageSounds())
                        .show();
            });
            if (!unused.isEmpty()) b.setNeutralButton(f("Supprimer les inutilisés (%d)…", unused.size()), (d, w) ->
                    new AlertDialog.Builder(this)
                            .setMessage(f("Supprimer définitivement %d son(s) que plus aucun morceau, pattern ou kit n'utilise ?", unused.size()))
                            .setPositiveButton(t("Supprimer"), (d2, w2) -> inBackground(() -> {
                                int n = 0;
                                for (String s : unused) if (storage.deleteSound(s)) n++;
                                return n;
                            }, n -> {
                                toast(f("%d son(s) supprimé(s)", n));
                                manageSounds();
                            }))
                            .setNegativeButton(t("Annuler"), (d2, w2) -> manageSounds())
                            .show());
            b.show();
        });
    }

    /** Navigateur : dossiers (sets) puis fichiers. Tap = ouvrir, appui long = supprimer. */
    private void browse(final String kind, final String folder) {
        final boolean songs = kind.equals(Storage.SONGS);
        final List<String> labels = new ArrayList<>();
        final List<String[]> acts = new ArrayList<>(); // {type, chemin}
        if (!folder.isEmpty()) {
            labels.add("◀  ..");
            acts.add(new String[]{"dir", Storage.folderOf(folder)});
        }
        for (String d : storage.listDirs(kind, folder)) {
            labels.add("📁  " + d);
            acts.add(new String[]{"dir", folder.isEmpty() ? d : folder + "/" + d});
        }
        for (String n : storage.listNames(kind, folder)) {
            labels.add(n);
            acts.add(new String[]{"file", folder.isEmpty() ? n : folder + "/" + n});
        }
        String title = (songs ? t("Charger un morceau") : t("Charger un pattern"))
                + (folder.isEmpty() ? "" : "  › " + folder.replace("/", " › "));
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(title)
                .setNegativeButton(t("Annuler"), null)
                .setPositiveButton(t("Nouveau dossier"), (d, w) -> askNewFolder(kind, folder, nf -> browse(kind, nf)))
                .setNeutralButton(songs ? t("Nouveau morceau") : t("Nouveau (vide)"), (d, w) -> {
                    if (songs) confirmDiscard(true, () -> {
                        setSong(new Song());
                        songFolder = folder;
                        storage.setFolder(Storage.SONGS, folder);
                    });
                    else confirmDiscard(false, () -> {
                        newPattern();
                        patternFolder = folder;
                        storage.setFolder(Storage.PATTERNS, folder);
                    });
                });
        if (labels.isEmpty()) {
            b.setMessage(songs ? t("Aucun morceau enregistré pour l'instant.") : t("Aucun pattern enregistré pour l'instant."));
        } else {
            b.setItems(labels.toArray(new String[0]), (d, which) -> {
                String[] a = acts.get(which);
                if (a[0].equals("dir")) browse(kind, a[1]);
                else if (songs) confirmDiscard(true, () -> openSong(a[1]));
                else confirmDiscard(false, () -> loadPattern(a[1]));
            });
        }
        final AlertDialog dlg = b.create();
        dlg.setOnShowListener(di -> {
            if (dlg.getListView() == null) return;
            dlg.getListView().setOnItemLongClickListener((parent, view, p, id) -> {
                final String[] a = acts.get(p);
                if (labels.get(p).startsWith("◀")) return true;
                final boolean dir = a[0].equals("dir");
                new AlertDialog.Builder(this)
                        .setMessage(f("Supprimer « %s » ?", a[1]))
                        .setPositiveButton(t("Supprimer"), (d2, w2) -> {
                            boolean ok = dir ? storage.deleteDir(kind, a[1]) : storage.delete(kind, a[1]);
                            if (!ok && dir) toast(t("Le dossier n'est pas vide."));
                            dlg.dismiss();
                            browse(kind, folder);
                        })
                        .setNegativeButton(t("Annuler"), null)
                        .show();
                return true;
            });
        });
        dlg.show();
    }

    private void showLoadPatterns() { browse(Storage.PATTERNS, existingFolder(Storage.PATTERNS, patternFolder)); }

    private void showLoadSongs() { browse(Storage.SONGS, existingFolder(Storage.SONGS, songFolder)); }

    /** Le dossier s'il existe encore, sinon la racine. */
    private String existingFolder(String kind, String folder) {
        if (folder.isEmpty()) return folder;
        return storage.listDirs(kind, Storage.folderOf(folder)).contains(Setlist.title(folder)) ? folder : "";
    }

    private void openSong(String rel) {
        try {
            setSong(storage.loadSong(rel));
            songFolder = Storage.folderOf(rel);
            storage.setFolder(Storage.SONGS, songFolder);
            toast(f("« %s » chargé", Setlist.title(rel)));
        } catch (Exception e) {
            toast(t("Erreur de chargement : ") + e.getMessage());
        }
    }

    private void confirmDiscard(boolean forSong, Runnable action) {
        if (!(forSong ? songDirty : dirty)) {
            action.run();
            return;
        }
        new AlertDialog.Builder(this)
                .setMessage(forSong ? t("Le morceau en cours n'est pas enregistré. Continuer ?")
                        : t("Le pattern en cours n'est pas enregistré. Continuer ?"))
                .setPositiveButton(t("Continuer"), (d, w) -> action.run())
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    private void loadPattern(String name) {
        try {
            setPattern(storage.loadPattern(name));
            patternFolder = Storage.folderOf(name);
            storage.setFolder(Storage.PATTERNS, patternFolder);
            toast(f("« %s » chargé", Setlist.title(name)));
        } catch (Exception e) {
            toast(t("Erreur de chargement : ") + e.getMessage());
        }
    }

    private void newPattern() {
        Pattern p = new Pattern();
        p.bpm = pattern.bpm;
        p.kit = Kit.defaults(); // nouveau projet : instruments d'origine
        setPattern(p);
    }

    private void setPattern(Pattern p) {
        pattern = withKit(p);
        dirty = false;
        setMode(MODE_PATTERN);
    }

    private void setSong(Song s) {
        song = withKit(s);
        undoStack.clear();
        preloadSongSounds();
        songDirty = false;
        editSeq = -1;
        setMode(MODE_SONG);
    }

    // ------------------------------------------------------------------ Dossier d'enregistrement

    /** Nouveau dossier choisi (null = stockage interne) : on y copie ce qui manque, en arrière-plan. */
    private void onTreeChosen(final Uri tree) {
        if (tree != null) {
            try {
                getContentResolver().takePersistableUriPermission(tree,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) {
            }
        }
        toast(t("Copie des fichiers…"));
        new Thread(() -> {
            String msg;
            try {
                int n = storage.setTree(tree);
                msg = f("Dossier d'enregistrement : %s (%d fichiers copiés)", storage.store().describe(), n);
            } catch (Exception e) {
                msg = t("Erreur : ") + e.getMessage();
            }
            final String m = msg;
            ui.post(() -> {
                if (storageLbl != null) storageLbl.setText(storage.store().describe());
                new AlertDialog.Builder(this).setMessage(m).setPositiveButton("OK", null).show();
            });
        }, "copy").start();
    }

    // ------------------------------------------------------------------ Setlists (live)

    private int nextIndex() {
        if (setlist == null) return -1;
        if (slNext >= 0 && slNext < setlist.songs.size()) return slNext;
        return slIdx + 1 < setlist.songs.size() ? slIdx + 1 : -1;
    }

    private String setlistLine() {
        int n = nextIndex();
        return f("Setlist %d/%d", slIdx + 1, setlist.songs.size())
                + (n >= 0 ? "  ▸ " + Setlist.title(setlist.songs.get(n)) : t("  ▸ fin"));
    }

    /** Prépare l'enchaînement vers le morceau suivant (si la setlist enchaîne et que ça joue). */
    private void armNext() {
        armedSong = null;
        armedIdx = -1;
        int n = nextIndex();
        if (setlist != null && setlist.chain && n >= 0 && seq.isRunning() && songPlayback) {
            try {
                armedSong = withKit(storage.loadSong(setlist.songs.get(n)));
                armedIdx = n;
            } catch (Exception e) {
                toast(f("« %s » introuvable", setlist.songs.get(n)));
            }
        }
        seq.setNextSong(armedSong);
        if (armedSong != null) for (Song.AudioClip c : armedSong.clips) sounds.load(c.file);
        refreshMidi();
    }

    /** Le séquenceur vient d'enchaîner sur le morceau préparé : l'écran suit. */
    private void onChained() {
        song = armedSong;
        undoStack.clear();
        preloadSongSounds();
        slIdx = armedIdx;
        slNext = -1;
        storage.setSetlistIndex(slIdx);
        songFolder = Storage.folderOf(setlist.songs.get(slIdx));
        songDirty = false;
        editSeq = -1;
        songView.setSong(song);
        refreshAll();
        armNext();
    }

    /** Charge le morceau n° i de la setlist (prêt à jouer). */
    private boolean loadSetlistSong(int i) {
        String rel = setlist.songs.get(i);
        try {
            setSong(storage.loadSong(rel));
        } catch (Exception e) {
            toast(f("« %s » introuvable", rel));
            return false;
        }
        songFolder = Storage.folderOf(rel);
        storage.setFolder(Storage.SONGS, songFolder);
        slIdx = i;
        slNext = -1;
        storage.setSetlistIndex(i);
        refreshAll();
        return true;
    }

    /** Champ du milieu : liste live de la setlist (ou menu si aucune setlist n'est active). */
    private void showLive() {
        if (setlist == null) {
            showSetlists();
            return;
        }
        final boolean running = seq.isRunning();
        final int n = setlist.songs.size(), next = nextIndex();
        String[] items = new String[n];
        for (int i = 0; i < n; i++) {
            String mark = i == slIdx ? "▶  " : i == next ? "⏭  " : "     ";
            items[i] = mark + (i + 1) + ". " + Setlist.title(setlist.songs.get(i));
        }
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(f("Setlist « %s »", setlist.name))
                .setItems(items, (d, i) -> {
                    if (seq.isRunning()) { // ça joue : ce morceau sera le suivant
                        slNext = i;
                        armNext();
                        toast(f("Ensuite : %s", Setlist.title(setlist.songs.get(i))));
                    } else {
                        confirmDiscard(true, () -> loadSetlistSong(i));
                    }
                })
                .setPositiveButton(t("Fermer"), null)
                .setNeutralButton(t("Gérer…"), (d, w) -> showSetlists())
                .setNegativeButton(t("Quitter la setlist"), (d, w) -> {
                    setlist = null;
                    storage.setActiveSetlist(null);
                    armNext();
                    refreshMidi();
                })
                .create();
        dlg.setOnShowListener(di -> {
            if (dlg.getListView() != null) dlg.getListView().setOnItemLongClickListener((p, v, i, id) -> {
                dlg.dismiss(); // appui long : on lance ce morceau tout de suite
                if (seq.isRunning()) stop();
                if (loadSetlistSong(i)) play();
                return true;
            });
        });
        dlg.show();
        toast(running ? t("Tap = morceau suivant · appui long = lancer maintenant")
                : t("Tap = charger · appui long = lancer"));
    }

    /** Ajoute le morceau en cours (enregistré) à une setlist, existante ou nouvelle. */
    private void addSongToSetlist() {
        final String rel = Storage.rel(songFolder, song.name);
        if (songDirty || !storage.songExists(rel)) {
            toast(t("Enregistre d'abord le morceau, puis ajoute-le à une setlist."));
            askSaveSong();
            return;
        }
        final List<String> names = storage.listSetlists();
        String[] items = new String[names.size() + 1];
        items[0] = t("+ Nouvelle setlist");
        for (int i = 0; i < names.size(); i++) items[i + 1] = names.get(i);
        new AlertDialog.Builder(this)
                .setTitle(f("Ajouter « %s » à…", song.name))
                .setItems(items, (d, w) -> {
                    if (w == 0) {
                        Setlist sl = new Setlist();
                        sl.songs.add(rel);
                        editSetlist(sl, null);
                        return;
                    }
                    try {
                        Setlist sl = storage.loadSetlist(names.get(w - 1));
                        sl.songs.add(rel);
                        storage.saveSetlist(sl);
                        if (setlist != null && setlist.name.equals(sl.name)) {
                            setlist = sl;
                            armNext();
                        }
                        toast(f("« %s » ajouté à « %s » (%d morceaux)", song.name, sl.name, sl.songs.size()));
                    } catch (Exception e) {
                        toast(t("Erreur : ") + e.getMessage());
                    }
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    private void showSetlists() {
        final List<String> names = storage.listSetlists();
        String[] items = new String[names.size()];
        for (int i = 0; i < items.length; i++) {
            boolean active = setlist != null && setlist.name.equals(names.get(i));
            items[i] = (active ? "▶  " : "") + names.get(i);
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(t("Setlists"))
                .setNegativeButton(t("Fermer"), null)
                .setNeutralButton(t("Nouvelle setlist"), (d, w) -> editSetlist(new Setlist(), null));
        if (names.isEmpty()) b.setMessage(t("Aucune setlist pour l'instant. Une setlist enchaîne tes morceaux pour le live : touche « Nouvelle setlist », "
                + "ou enregistre un morceau puis Save → « Ajouter à une setlist… »."));
        else b.setItems(items, (d, i) -> {
            try {
                editSetlist(storage.loadSetlist(names.get(i)), names.get(i));
            } catch (Exception e) {
                toast(t("Erreur de chargement : ") + e.getMessage());
            }
        });
        final AlertDialog dlg = b.create();
        dlg.setOnShowListener(di -> {
            if (dlg.getListView() != null) dlg.getListView().setOnItemLongClickListener((p, v, i, id) -> {
                final String n = names.get(i);
                new AlertDialog.Builder(this)
                        .setMessage(f("Supprimer « %s » ?", n))
                        .setPositiveButton(t("Supprimer"), (d2, w2) -> {
                            storage.deleteSetlist(n);
                            if (setlist != null && setlist.name.equals(n)) {
                                setlist = null;
                                storage.setActiveSetlist(null);
                                armNext();
                            }
                            dlg.dismiss();
                            showSetlists();
                        })
                        .setNegativeButton(t("Annuler"), null)
                        .show();
                return true;
            });
        });
        dlg.show();
    }

    /** Édition d'une setlist : nom, enchaînement, morceaux (ajout, ordre, retrait). */
    private void editSetlist(final Setlist sl, final String oldName) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        final EditText nameEd = new EditText(this);
        nameEd.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        nameEd.setSingleLine(true);
        nameEd.setHint(t("Nom de la setlist"));
        nameEd.setText(sl.name);
        box.addView(nameEd);
        final android.widget.CheckBox chain = new android.widget.CheckBox(this);
        chain.setText(t("Enchaîner les morceaux sans arrêt (sinon : arrêt à la fin, le suivant est prêt)"));
        chain.setChecked(sl.chain);
        box.addView(chain);
        final LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        box.addView(rows);
        final Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            rows.removeAllViews();
            if (sl.songs.isEmpty()) {
                TextView e = new TextView(this);
                e.setText(t("Aucun morceau : touche « + Ajouter des morceaux… »."));
                e.setTextColor(0xFF9C968B);
                e.setPadding(0, dp(8), 0, dp(8));
                rows.addView(e);
            }
            for (int i = 0; i < sl.songs.size(); i++) {
                final int idx = i;
                LinearLayout r = new LinearLayout(this);
                r.setGravity(Gravity.CENTER_VERTICAL);
                TextView tv = new TextView(this);
                String p = sl.songs.get(i), fo = Storage.folderOf(p);
                tv.setText((i + 1) + ". " + Setlist.title(p) + (fo.isEmpty() ? "" : "   (" + fo + ")"));
                tv.setTextColor(Color.WHITE);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                r.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                Button up = makeButton("▲", C_BTN), down = makeButton("▼", C_BTN), del = makeButton("✕", C_STOP);
                up.setOnClickListener(v -> {
                    if (idx > 0) { sl.songs.add(idx - 1, sl.songs.remove(idx)); fill[0].run(); }
                });
                down.setOnClickListener(v -> {
                    if (idx < sl.songs.size() - 1) { sl.songs.add(idx + 1, sl.songs.remove(idx)); fill[0].run(); }
                });
                del.setOnClickListener(v -> { sl.songs.remove(idx); fill[0].run(); });
                for (Button bt : new Button[]{up, down, del}) r.addView(bt, new LinearLayout.LayoutParams(dp(44), dp(40)));
                rows.addView(r);
            }
        };
        fill[0].run();
        Button add = makeButton(t("+ Ajouter des morceaux…"), C_BTN);
        add.setOnClickListener(v -> {
            final List<String> all = storage.listSongs();
            if (all.isEmpty()) {
                toast(t("Aucun morceau enregistré pour l'instant."));
                return;
            }
            String[] labels = new String[all.size()];
            for (int i = 0; i < labels.length; i++) labels[i] = all.get(i).replace("/", " › ");
            final boolean[] chk = new boolean[all.size()];
            new AlertDialog.Builder(this)
                    .setTitle(t("Ajouter des morceaux"))
                    .setMultiChoiceItems(labels, chk, (d, w, on) -> chk[w] = on)
                    .setPositiveButton(t("Ajouter"), (d, w) -> {
                        for (int i = 0; i < chk.length; i++) if (chk[i]) sl.songs.add(all.get(i));
                        fill[0].run();
                    })
                    .setNegativeButton(t("Annuler"), null)
                    .show();
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44));
        alp.topMargin = dp(8);
        box.addView(add, alp);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(t("Setlist"))
                .setView(sv)
                .setPositiveButton(t("Enregistrer"), null)
                .setNeutralButton(t("▶ Jouer cette setlist"), null)
                .setNegativeButton(t("Annuler"), null)
                .create();
        dlg.setOnShowListener(di -> {
            View.OnClickListener save = v -> {
                String n = Storage.cleanName(nameEd.getText().toString());
                if (n.isEmpty()) {
                    toast(t("Nom vide"));
                    return;
                }
                sl.name = n;
                sl.chain = chain.isChecked();
                try {
                    if (oldName != null && !oldName.equals(n)) storage.deleteSetlist(oldName);
                    storage.saveSetlist(sl);
                } catch (Exception e) {
                    toast(t("Erreur d'enregistrement : ") + e.getMessage());
                    return;
                }
                boolean wasActive = setlist != null && (setlist.name.equals(n) || setlist.name.equals(oldName));
                dlg.dismiss();
                if (v == dlg.getButton(AlertDialog.BUTTON_NEUTRAL)) {
                    if (sl.songs.isEmpty()) {
                        toast(t("La setlist est vide."));
                        return;
                    }
                    setlist = sl;
                    storage.setActiveSetlist(sl.name);
                    confirmDiscard(true, () -> {
                        if (seq.isRunning()) stop();
                        loadSetlistSong(0);
                    });
                } else {
                    if (wasActive) { // la setlist active a été modifiée
                        setlist = sl;
                        storage.setActiveSetlist(sl.name);
                        slIdx = Math.min(slIdx, Math.max(0, sl.songs.size() - 1));
                        slNext = -1;
                        armNext();
                    }
                    toast(t("Setlist enregistrée"));
                }
            };
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(save);
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(save);
        });
        dlg.show();
    }

    // ------------------------------------------------------------------ Import MIDI

    private static final int REQ_IMPORT_PATTERN = 11, REQ_IMPORT_SEQ = 12, REQ_IMPORT_SONG = 13;
    private String importSeqName = "";

    private void pickMidi(int req, boolean multiple) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*"); // les .mid sont souvent vus comme « octet-stream »
        if (multiple) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, req);
        } catch (Exception e) {
            toast(t("Pas de sélecteur de fichiers sur ce téléphone"));
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_TREE && data.getData() != null) {
            onTreeChosen(data.getData());
            return;
        }
        if (req == REQ_ALS && data.getData() != null) {
            alsOpen(data.getData());
            return;
        }
        if (req == REQ_SOUND && data.getData() != null) {
            importSound(data.getData());
            return;
        }
        if (req != REQ_IMPORT_PATTERN && req != REQ_IMPORT_SEQ && req != REQ_IMPORT_SONG) return;
        final List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        chooseImportTable(table -> importMidi(req, uris, table));
    }

    private interface TableAction { void accept(Map<Integer, Integer> table); }
    /** Note « officielle » de chaque instrument dans la table d'import choisie (pour signaler les remplacements). */
    private int[] importPrimary = new int[0];

    /** Choix de la table de conversion : de quelle machine / quel logiciel vient le fichier ? */
    private void chooseImportTable(final TableAction then) {
        // 0 = ma table perso, 1 = notes du kit actuel, 2.. = machines
        String[] machines = DrumMaps.names();
        final String[] items = new String[machines.length + 2];
        items[0] = t("Ma table perso (mon Drum Rack)");
        items[1] = t("Notes du kit actuel (réglées dans Config)");
        System.arraycopy(machines, 0, items, 2, machines.length);
        String c = storage.getImportChoice();
        int s0 = 2;
        if (c.equals("perso")) s0 = 0;
        else if (c.equals("kit")) s0 = 1;
        else for (int i = 0; i < machines.length; i++) if (c.equals("machine:" + machines[i])) s0 = i + 2;
        final int[] sel = {s0};
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(t("Le fichier vient de…"))
                .setSingleChoiceItems(items, sel[0], (d, which) -> sel[0] = which)
                .setPositiveButton(t("Importer"), (d, w) -> {
                    int k = sel[0];
                    storage.setImportChoice(k == 0 ? "perso" : k == 1 ? "kit" : "machine:" + DrumMaps.MACHINES[k - 2].name);
                    importPrimary = (k == 0 ? storage.getCustomImportNotes()
                            : k == 1 ? kit.notes : DrumMaps.MACHINES[k - 2].notes).clone();
                    then.accept(k == 0 ? DrumMaps.importMap(storage.getCustomImportNotes())
                            : k == 1 ? DrumMaps.importMap(kit)
                            : DrumMaps.importMap(DrumMaps.MACHINES[k - 2]));
                })
                .setNeutralButton(t("Modifier ma table…"), null)
                .setNegativeButton(t("Annuler"), null)
                .create();
        dlg.setOnShowListener(di -> dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            dlg.dismiss();
            editCustomTable(() -> {
                storage.setImportChoice("perso");
                chooseImportTable(then);
            }, () -> chooseImportTable(then));
        }));
        dlg.show();
    }

    /** Édition de la table d'import perso : quelle note du fichier va sur chaque instrument. */
    private void editCustomTable(final Runnable after, final Runnable cancel) {
        final int[] notes = storage.getCustomImportNotes();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), 0, dp(20), dp(8));
        TextView help = new TextView(this);
        help.setText(t("Pour chaque instrument, la note de ton fichier MIDI (« — » = aucune). "
                + "Ex. Drum Rack Ableton : Kick C1 = 36, Snare C#1 = 37…"));
        help.setTextColor(0xFF9C968B);
        help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        help.setPadding(0, dp(8), 0, dp(4));
        box.addView(help);
        final Spinner[] ed = new Spinner[Kit.SIZE];
        for (int i = 0; i < Kit.SIZE; i++) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            View dot = new View(this);
            dot.setBackgroundColor(StepGrid.ROW_COLORS[i % StepGrid.ROW_COLORS.length]);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(6), dp(30));
            dlp.rightMargin = dp(8);
            row.addView(dot, dlp);
            TextView name = new TextView(this);
            name.setText(kit.names[i]);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            ed[i] = noteSpinner();
            setNoteChoices(ed[i], "Ableton Drum Rack", notes[i]);
            row.addView(ed[i], new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2.6f));
            box.addView(row);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle(t("Ma table perso"))
                .setView(sv)
                .setPositiveButton(t("Enregistrer"), (d, w) -> {
                    for (int i = 0; i < Kit.SIZE; i++) notes[i] = noteOf(ed[i], notes[i]);
                    storage.setCustomImportNotes(notes);
                    toast(t("Table perso enregistrée"));
                    after.run();
                })
                .setNegativeButton(t("Annuler"), (d, w) -> cancel.run())
                .show();
    }

    // ------------------------------------------------------------------ Import projet Ableton (.als)

    private static final int REQ_ALS = 22, REQ_SOUND = 23;

    // ------------------------------------------------------------------ choix d'un son (dossier « Sons »)

    interface SoundChosen { void chosen(String name); }

    private SoundChosen soundChosen;

    /** Liste des sons déjà importés + « Importer un fichier audio… ». */
    private void chooseSound(String title, final SoundChosen cb) {
        final List<String> names = storage.listSounds();
        String[] items = new String[names.size() + 1];
        items[0] = t("Importer un fichier audio (WAV, MP3…)…");
        for (int i = 0; i < names.size(); i++) items[i + 1] = "♪ " + names.get(i);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(items, (d, which) -> {
                    if (which > 0) { cb.chosen(names.get(which - 1)); return; }
                    soundChosen = cb;
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("audio/*");
                    try {
                        startActivityForResult(i, REQ_SOUND);
                    } catch (Exception e) {
                        toast(t("Pas de sélecteur de fichiers sur ce téléphone"));
                    }
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    /** Copie le fichier choisi dans « Sons » (en arrière-plan), puis le donne à qui l'a demandé. */
    private void importSound(final Uri uri) {
        final SoundChosen cb = soundChosen;
        soundChosen = null;
        final String name = rawName(uri);
        toast(f("Copie de « %s »…", name));
        new Thread(() -> {
            String res = null, err = null;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException(t("lecture impossible"));
                res = storage.importSound(in, name);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String r = res, er = err;
            runOnUiThread(() -> {
                if (r == null) { toast(t("Erreur : ") + er); return; }
                sounds.load(r);
                if (cb != null) cb.chosen(r);
            });
        }, "sound-import").start();
    }

    // ------------------------------------------------------------------ piste audio du morceau

    @Override
    public Sound clipSound(String file) { return sounds.sound(file); }

    @Override
    public void onAudioLevel(int db, boolean done) {
        song.audioLevel = db;
        audio.setClipMaster(Pattern.gain(db));
        if (done) songChanged();
    }

    @Override
    public void onAudioLabelTap() {
        toast(t("Appui long sur « Audio » puis glisse à gauche / à droite pour régler le niveau de la piste · touche la piste pour ajouter un son"));
    }

    @Override
    public void onAudioLaneTap(final int step) {
        chooseSound(f("Ajouter un son à %s", Song.time(song.seconds(step))), name -> {
            Runnable add = () -> {
                pushUndo(t("ajouter un son"));
                song.clips.add(new Song.AudioClip(name, step));
                sounds.load(name);
                retainSounds();
                songChanged();
            };
            if (overlapsSame(name, step)) {
                new AlertDialog.Builder(this)
                        .setTitle(t("Attention"))
                        .setMessage(f("« %s » est déjà dans la piste à cet endroit : les deux copies joueraient en même temps (son doublé, décalé). L'ajouter quand même ?",
                                SongView.soundTitle(name)))
                        .setPositiveButton(t("Ajouter"), (d, w) -> add.run())
                        .setNegativeButton(t("Annuler"), null)
                        .show();
            } else add.run();
        });
    }

    /** Vrai si le même fichier est déjà dans la piste audio et joue encore au pas donné. */
    private boolean overlapsSame(String name, int step) {
        Sound snd = sounds.sound(name);
        int len = snd == null ? 16 : Math.max(1, (int) Math.ceil(snd.seconds() * song.bpm / 15.0));
        for (Song.AudioClip c : song.clips)
            if (c.file.equals(name) && step < c.start + len && c.start < step + len) return true;
        return false;
    }

    private int clipHints;

    @Override
    public void onClipTap(int i) {
        if (clipHints++ < 3) toast(t("Double-tap : supprimer le son · appui long : le déplacer (ou menu)"));
    }

    @Override
    public void onClipDoubleTap(int i) {
        if (i < 0 || i >= song.clips.size()) return;
        pushUndo(t("supprimer un son"));
        song.clips.remove(i);
        songChanged();
        toast(t("Son supprimé · ↶ pour annuler"));
    }

    @Override
    public void onClipMoved(int i, int start) {
        if (i < 0 || i >= song.clips.size()) return;
        pushUndo(t("déplacer un son"));
        song.clips.get(i).start = Math.max(0, start);
        songChanged();
    }

    private static final int[] CLIP_DB = {6, 3, 0, -3, -6, -9, -12, -18, -24, -30, -40};

    @Override
    public void onClipLongPress(final int i) {
        if (i < 0 || i >= song.clips.size()) return;
        final Song.AudioClip c = song.clips.get(i);
        Sound snd = sounds.sound(c.file);
        String err = sounds.error(c.file);
        String title = SongView.soundTitle(c.file) + "  ·  " + Song.time(song.seconds(c.start))
                + (snd != null ? " → " + Song.time(song.seconds(c.start) + snd.seconds()) : "");
        String[] items = {t("Niveau…"), t("Caler au début du morceau"), t("Remplacer le son…"), t("Supprimer ce son")};
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(title);
        if (err != null) b.setMessage(f("Son illisible : %s", err));
        b.setItems(items, (d, which) -> {
            if (which == 0) {
                String[] lv = new String[CLIP_DB.length];
                int sel = 2;
                for (int k = 0; k < CLIP_DB.length; k++) {
                    lv[k] = (CLIP_DB[k] > 0 ? "+" : "") + CLIP_DB[k] + " dB";
                    if (CLIP_DB[k] == c.gainDb) sel = k;
                }
                new AlertDialog.Builder(this)
                        .setTitle(t("Niveau du son"))
                        .setSingleChoiceItems(lv, sel, (d2, w2) -> {
                            pushUndo(t("niveau d'un son"));
                            c.gainDb = CLIP_DB[w2];
                            songChanged();
                            d2.dismiss();
                        })
                        .setNegativeButton(t("Annuler"), null)
                        .show();
            } else if (which == 1) {
                pushUndo(t("déplacer un son"));
                c.start = 0;
                songChanged();
            } else if (which == 2) {
                chooseSound(t("Remplacer le son"), name -> {
                    pushUndo(t("remplacer un son"));
                    c.file = name;
                    sounds.load(name);
                    retainSounds();
                    songChanged();
                });
            } else {
                onClipDoubleTap(i);
            }
        });
        b.setNegativeButton(t("Annuler"), null).show();
    }

    private static final String[] NOTE_NAMES = {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};

    /** Nom de note façon Ableton (36 = C1). */
    private static String abletonNote(int n) {
        return n < 0 || n > 127 ? "—" : NOTE_NAMES[n % 12] + (n / 12 - 2);
    }

    /** Lecture du projet en arrière-plan (plusieurs Mo de XML), puis choix de la piste. */
    private void alsOpen(final Uri uri) {
        final String name = displayName(uri);
        toast(f("Lecture de « %s »…", name));
        new Thread(() -> {
            AlsProject p = null;
            String err = null;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException(t("lecture impossible"));
                p = AlsProject.read(in);
            } catch (Throwable e) {
                err = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            final AlsProject proj = p;
            final String error = err;
            ui.post(() -> {
                if (proj == null) {
                    new AlertDialog.Builder(this).setTitle(t("Import Ableton"))
                            .setMessage(t("Erreur : ") + error).setPositiveButton("OK", null).show();
                } else {
                    alsChooseTrack(proj, name);
                }
            });
        }, "als").start();
    }

    private void alsChooseTrack(final AlsProject p, final String name) {
        final List<AlsProject.Track> tracks = new ArrayList<>();
        for (AlsProject.Track tr : p.tracks) if (tr.drum && tr.clipCount() > 0) tracks.add(tr);
        for (AlsProject.Track tr : p.tracks) if (!tr.drum && tr.clipCount() > 0) tracks.add(tr);
        if (tracks.isEmpty()) {
            new AlertDialog.Builder(this).setTitle(t("Import Ableton"))
                    .setMessage(t("Aucune piste MIDI avec des clips dans ce projet."))
                    .setPositiveButton("OK", null).show();
            return;
        }
        if (tracks.size() == 1) {
            alsMapping(p, tracks.get(0), name);
            return;
        }
        String[] items = new String[tracks.size()];
        for (int i = 0; i < items.length; i++) {
            AlsProject.Track tr = tracks.get(i);
            items[i] = (tr.name.isEmpty() ? "?" : tr.name) + "  ·  "
                    + (tr.drum ? t("Drum Rack") + " · " : "") + f("%d clips", tr.clipCount());
        }
        final int[] sel = {0};
        new AlertDialog.Builder(this)
                .setTitle(t("Quelle piste contient la batterie ?"))
                .setSingleChoiceItems(items, 0, (d, w) -> sel[0] = w)
                .setPositiveButton("OK", (d, w) -> alsMapping(p, tracks.get(sel[0]), name))
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    /** Pour chaque note jouée dans la piste : quel instrument JossLink (« — » = ignorée). */
    private void alsMapping(final AlsProject p, final AlsProject.Track tr, final String name) {
        final Map<Integer, Integer> used = AlsImport.usage(tr);
        if (used.isEmpty()) {
            new AlertDialog.Builder(this).setTitle(t("Import Ableton"))
                    .setMessage(t("Les clips de cette piste ne contiennent aucune note."))
                    .setPositiveButton("OK", null).show();
            return;
        }
        Map<Integer, String> pads = AlsImport.padNames(tr);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), 0, dp(20), dp(8));
        TextView help = new TextView(this);
        help.setText(t("Pour chaque note jouée dans le projet, choisis l'instrument JossLink (« — » = ignorer). "
                + "Entre guillemets : le nom du pad dans le Drum Rack d'Ableton."));
        help.setTextColor(0xFF9C968B);
        help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        help.setPadding(0, dp(8), 0, dp(4));
        box.addView(help);
        String[] choices = new String[Kit.SIZE + 1];
        choices[0] = t("— (ignorer)");
        for (int i = 0; i < Kit.SIZE; i++) choices[i + 1] = (i + 1) + ". " + kit.names[i];
        final List<Integer> notes = new ArrayList<>(used.keySet());
        final Spinner[] sp = new Spinner[notes.size()];
        for (int k = 0; k < notes.size(); k++) {
            int n = notes.get(k);
            String pad = pads.get(n);
            if (pad == null) pad = DrumMaps.sounds("General MIDI").get(n);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout lbl = new LinearLayout(this);
            lbl.setOrientation(LinearLayout.VERTICAL);
            TextView a = new TextView(this);
            a.setText(abletonNote(n) + (pad != null ? "  « " + pad + " »" : ""));
            a.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            a.setSingleLine(true);
            a.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView b = new TextView(this);
            b.setText(f("note %d · %d coups", n, used.get(n)));
            b.setTextColor(0xFF9C968B);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            lbl.addView(a);
            lbl.addView(b);
            row.addView(lbl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f));
            sp[k] = new Spinner(this);
            ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, choices);
            ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            sp[k].setAdapter(ad);
            sp[k].setSelection(AlsImport.guessRow(pads.get(n), n, kit) + 1);
            row.addView(sp[k], new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.setPadding(0, dp(4), 0, dp(4));
            box.addView(row);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle(f("Affectation des instruments · %s", tr.name))
                .setView(sv)
                .setPositiveButton(t("Valider"), (d, w) -> {
                    int[] map = new int[128];
                    java.util.Arrays.fill(map, -1);
                    for (int k = 0; k < notes.size(); k++) map[notes.get(k)] = sp[k].getSelectedItemPosition() - 1;
                    alsMode(p, tr, name, map);
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    /** Clips → séquences, ou arrangement complet → morceau découpé en parties. */
    private void alsMode(final AlsProject p, final AlsProject.Track tr, final String name, final int[] map) {
        int arr = 0;
        for (AlsProject.Clip c : tr.arrangement) if (!c.disabled) arr++;
        final boolean hasArr = arr > 0;
        String clipsItem = f("Séquences existantes : un clip = une séquence (%d clips)", tr.clipCount());
        String[] items = hasArr ? new String[]{clipsItem,
                t("Morceau complet : l'arrangement découpé en parties, enchaînées comme dans Ableton"),
                t("Morceau complet, optimisé : le moins de séquences possible, sans changer une note"),
                t("Morceau complet, simplifié : idem, et les variantes à 1 ou 2 coups près sont fusionnées")}
                : new String[]{clipsItem};
        final int[] sel = {hasArr ? 2 : 0};
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(t("Que faut-il importer ?"))
                .setSingleChoiceItems(items, sel[0], (d, w) -> sel[0] = w)
                .setPositiveButton(t("Importer"), (d, w) -> confirmDiscard(true, () -> alsImport(p, tr, name, map, sel[0] - 1)))
                .setNegativeButton(t("Annuler"), null)
                .create();
        dlg.show();
    }

    /** how : -1 = un clip par séquence, sinon AlsImport.PARTS / EXACT / SIMPLE. */
    private void alsImport(final AlsProject p, final AlsProject.Track tr, final String name, final int[] map,
                           final int how) {
        if (how > AlsImport.PARTS) toast(t("Recherche du découpage optimal…"));
        new Thread(() -> {
            AlsImport.Result r;
            try {
                r = how >= 0 ? AlsImport.fromArrangement(p, tr, map, how) : AlsImport.fromClips(p, tr, map);
            } catch (RuntimeException e) {
                runOnUiThread(() -> toast(t("Erreur : ") + e));
                return;
            }
            final AlsImport.Result res = r;
            runOnUiThread(() -> alsApply(p, name, res));
        }, "als-import").start();
    }

    private void alsApply(AlsProject p, String name, AlsImport.Result r) {
        if (isFinishing()) return;
        if (r.sequences.isEmpty()) {
            toast(t("Rien à importer."));
            return;
        }
        Song s = new Song();
        s.name = name;
        s.kit = kit.copy(); // les notes ont été rangées d'après les instruments en cours
        if (p.tempo >= Sequencer.MIN_BPM && p.tempo <= Sequencer.MAX_BPM) s.bpm = p.tempo;
        s.sequences.addAll(r.sequences);
        s.arrangement.addAll(r.arrangement);
        setSong(s);
        refreshAll();
        songChanged();
        StringBuilder msg = new StringBuilder();
        msg.append(f("%d séquences, %d blocs dans le morceau.", r.sequences.size(), r.arrangement.size()));
        msg.append(" ").append(f("Tempo du fichier : %d bpm.", p.tempo)).append("\n");
        if (r.arrangement.isEmpty()) msg.append(t("Pas d'arrangement : mode session (Play lance la séquence 1).")).append("\n");
        if (r.follows > 0) msg.append(f("%d séquences avec un enchaînement (follow actions d'Ableton).", r.follows)).append("\n");
        if (r.followRandom > 0) {
            msg.append(f("%d follow actions au hasard : JossLink garde toujours la plus probable.", r.followRandom)).append("\n");
        }
        if (r.followApprox > 0) msg.append(f("%d enchaînements approximatifs : vérifie-les.", r.followApprox)).append("\n");
        if (r.dropped > 0) {
            msg.append("\n").append(f("Limite de %d séquences atteinte : %d parties différentes n'ont pas été importées.",
                    Song.MAX_SEQ, r.dropped)).append("\n");
        }
        if (r.truncated) msg.append(t("Tout ce qui dépasse 64 pas a été coupé.")).append("\n");
        if (r.changed > 0) msg.append(f("Simplification : %d coups modifiés pour fusionner des variantes.", r.changed)).append("\n");
        if (!r.ignored.isEmpty()) {
            msg.append("\n");
            for (Map.Entry<Integer, Integer> e : r.ignored.entrySet()) {
                msg.append("• ").append(f("La note %s (%d) n'a pas été attribuée (%d fois).",
                        abletonNote(e.getKey()), e.getKey(), e.getValue())).append("\n");
            }
        }
        msg.append("\n").append(t("Le morceau n'est pas encore enregistré : Save pour le garder."));
        new AlertDialog.Builder(this)
                .setTitle(t("Import Ableton"))
                .setMessage(msg.toString().trim())
                .setPositiveButton("OK", null)
                .show();
    }

    private String displayName(Uri uri) {
        String n = rawName(uri);
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        return n.trim();
    }

    /** Nom du fichier choisi, extension comprise. */
    private String rawName(Uri uri) {
        String n = null;
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) n = c.getString(0);
        } catch (Exception ignored) { }
        if (n == null) n = uri.getLastPathSegment();
        if (n == null) n = "Import MIDI";
        return n.trim();
    }

    private void importMidi(int req, List<Uri> uris, Map<Integer, Integer> table) {
        int ok = 0, firstBpm = 0;
        boolean truncated = false;
        Map<Integer, Integer> ignored = new java.util.TreeMap<>();
        Map<Integer, Integer> moved = new java.util.TreeMap<>();
        StringBuilder errors = new StringBuilder();
        boolean songWasEmpty = song.isEmpty();
        if (req != REQ_IMPORT_PATTERN) pushUndo(t("importer un fichier MIDI"));
        for (Uri uri : uris) {
            if (req == REQ_IMPORT_SONG && song.sequences.size() >= Song.MAX_SEQ) {
                errors.append(f("Limite de %d séquences atteinte : fichiers suivants ignorés.", Song.MAX_SEQ)).append("\n");
                break;
            }
            String name = displayName(uri);
            MidiFile.Result r;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException(t("lecture impossible"));
                MidiFile mf;
                try {
                    mf = MidiFile.read(in);
                } catch (RuntimeException e) {
                    throw new java.io.IOException(t("fichier MIDI illisible"));
                }
                r = mf.toPattern(table);
                if (firstBpm == 0) firstBpm = mf.bpm;
            } catch (Exception e) {
                errors.append("« ").append(name).append(" » : ").append(e.getMessage()).append("\n");
                continue;
            }
            for (Map.Entry<Integer, Integer> e : r.ignored.entrySet()) {
                Integer c = ignored.get(e.getKey());
                ignored.put(e.getKey(), (c == null ? 0 : c) + e.getValue());
            }
            for (Map.Entry<Integer, Integer> e : r.used.entrySet()) {
                boolean primary = false;
                for (int n : importPrimary) if (n == e.getKey()) primary = true;
                if (primary) continue;
                Integer c = moved.get(e.getKey());
                moved.put(e.getKey(), (c == null ? 0 : c) + e.getValue());
            }
            truncated |= r.truncated;
            Pattern p = r.pattern;
            ok++;
            if (req == REQ_IMPORT_PATTERN) {
                p.name = name;
                int len = p.length;
                p.length = len <= 16 ? 16 : (len <= 32 ? 32 : 64);
                if (firstBpm < Sequencer.MIN_BPM || firstBpm > Sequencer.MAX_BPM) p.bpm = pattern.bpm;
                setPattern(p);
                dirty = true;
                refreshName();
            } else {
                p.name = req == REQ_IMPORT_SEQ && !importSeqName.isEmpty() ? importSeqName : name;
                song.sequences.add(p);
                if (req == REQ_IMPORT_SONG) song.arrangement.add(song.sequences.size() - 1);
            }
            if (req != REQ_IMPORT_SONG) break;
        }
        if (req != REQ_IMPORT_PATTERN && ok > 0) {
            if (songWasEmpty && firstBpm >= Sequencer.MIN_BPM && firstBpm <= Sequencer.MAX_BPM) {
                song.bpm = firstBpm;
                seq.setBpm(firstBpm);
            }
            songChanged();
            refreshAll();
        }
        StringBuilder msg = new StringBuilder();
        if (ok > 0) {
            msg.append(req == REQ_IMPORT_PATTERN ? t("Pattern importé.") :
                    ok > 1 ? f("%d séquences importées.", ok) : t("1 séquence importée."));
            if (firstBpm > 0) msg.append(" ").append(f("Tempo du fichier : %d bpm.", firstBpm));
            msg.append("\n");
        }
        if (truncated) msg.append(t("Tout ce qui dépasse 64 pas a été coupé.")).append("\n");
        if (!ignored.isEmpty()) {
            msg.append("\n");
            for (Map.Entry<Integer, Integer> e : ignored.entrySet()) {
                msg.append("• ").append(f("La note %s (%d) n'a pas été attribuée (%d fois).",
                        Kit.noteName(e.getKey()), e.getKey(), e.getValue())).append("\n");
            }
            msg.append("\n");
            msg.append(t("Essaie une autre table, ou règle ces notes dans Config puis choisis « Notes du kit actuel »."));
        }
        if (!moved.isEmpty()) {
            msg.append("\n");
            for (Map.Entry<Integer, Integer> e : moved.entrySet()) {
                Integer row = table.get(e.getKey());
                String inst = row != null && row >= 0 && row < Kit.SIZE ? kit.names[row] : "?";
                msg.append("• ").append(f("La note %s (%d) n'a pas d'instrument dédié : jouée sur « %s » (%d fois).",
                        Kit.noteName(e.getKey()), e.getKey(), inst, e.getValue())).append("\n");
            }
            msg.append("\n");
            msg.append(t("Si ce n'est pas le bon son, choisis « Ma table perso » et attribue cette note à un instrument."));
            msg.append("\n");
        }
        msg.append(errors);
        if (ignored.isEmpty() && moved.isEmpty() && errors.length() == 0 && !truncated) {
            toast(msg.toString().trim());
        } else {
            new AlertDialog.Builder(this)
                    .setTitle(t("Import MIDI"))
                    .setMessage(msg.toString().trim())
                    .setPositiveButton("OK", null)
                    .show();
        }
    }

    // ------------------------------------------------------------------ Footswitch

    private static final int LEARN_NONE = -3, LEARN_START = -2, LEARN_STOP = -1;
    /** Fonction en cours d'apprentissage : LEARN_NONE, LEARN_START, LEARN_STOP ou n° de séquence. */
    private int learnTarget = LEARN_NONE;
    private TextView footLast;
    private Runnable footRefresh;

    /** Message reçu d'un footswitch / contrôleur MIDI. */
    private void onMidiIn(int status, int d1, int d2) {
        if (footLast != null) footLast.setText(t("Dernier message reçu : ") + Trigger.describe(status, d1, d2));
        Trigger t = Trigger.fromMessage(status, d1, d2);
        if (t == null) return; // relâché de pédale, Note Off…
        if (learnTarget != LEARN_NONE) {
            song.clearTrigger(t);
            if (learnTarget == LEARN_START) song.start = t;
            else if (learnTarget == LEARN_STOP) song.stop = t;
            else if (learnTarget < song.sequences.size()) song.sequences.get(learnTarget).trigger = t;
            learnTarget = LEARN_NONE;
            songChanged();
            if (footRefresh != null) footRefresh.run();
            return;
        }
        if (t.same(song.stop)) {
            if (seq.isRunning()) stop(); // arrête tout (morceau, séquence, pattern) et revient au début
            return;
        }
        if (t.same(song.start)) {
            footStart();
            return;
        }
        for (int i = 0; i < song.sequences.size(); i++) {
            if (t.same(song.sequences.get(i).trigger)) {
                footLaunch(i);
                return;
            }
        }
    }

    /** Start : lance le morceau (sans arrangement : mode session ; sans séquence : le pattern). Sans effet si ça joue déjà. */
    private void footStart() {
        if (seq.isRunning()) return;
        if (song.totalSteps() == 0 && song.clips.isEmpty() && !song.sequences.isEmpty()) {
            sessionStart(); // pas d'arrangement : mode session
            return;
        }
        if (song.totalSteps() > 0) {
            if (mode != MODE_SONG) setMode(MODE_SONG);
        } else if (mode == MODE_SONG) {
            setMode(MODE_PATTERN);
        }
        play();
    }

    /** Lance la séquence n° i en boucle (enchaînée à la fin de la boucle / du bloc si ça joue déjà). */
    private void footLaunch(int i) {
        Pattern p = song.sequences.get(i);
        if (!seq.isRunning()) {
            if (mode != MODE_SONG) setMode(MODE_SONG);
            seq.setBpm(song.bpm);
            audio.start();
        } else if (mode != MODE_SONG) {
            showSongViewKeepPlaying();
        }
        seq.setLaunchMode(song.launchMode);
        seq.launch(p, i);
        refreshPlay();
        stopTick();
        ui.post(tick);
    }

    /** Passe à l'écran morceau sans couper la lecture. */
    private void showSongViewKeepPlaying() {
        mode = MODE_SONG;
        grid.setVisibility(View.GONE);
        songView.setVisibility(View.VISIBLE);
        songView.setSong(song);
        refreshAll();
    }

    /** Empreinte des réglages du footswitch du morceau (pour savoir s'ils ont changé). */
    private static String footSig(Song s) {
        StringBuilder b = new StringBuilder();
        b.append(tSig(s.start)).append('|').append(tSig(s.stop)).append('|').append(s.launchMode);
        for (Pattern p : s.sequences) b.append('|').append(tSig(p.trigger));
        return b.toString();
    }

    private static String tSig(Trigger t) {
        return t == null ? "-" : t.type + ":" + t.channel + ":" + t.number;
    }

    /** Recopie les réglages du footswitch de « src » dans « dst » (séquences par position, sinon par nom). */
    private static void copyFoot(Song src, Song dst) {
        dst.start = src.start;
        dst.stop = src.stop;
        dst.launchMode = src.launchMode;
        boolean byIndex = src.sequences.size() == dst.sequences.size();
        for (int i = 0; i < dst.sequences.size(); i++) {
            Pattern d = dst.sequences.get(i);
            if (byIndex) {
                d.trigger = src.sequences.get(i).trigger;
                continue;
            }
            for (Pattern q : src.sequences) if (q.name.equals(d.name)) { d.trigger = q.trigger; break; }
        }
    }

    /**
     * Footswitch réglé : il est écrit tout de suite dans le fichier du morceau (seuls ces réglages : le reste
     * du travail en cours n'est pas enregistré), et Start / Stop peuvent valoir pour toute la setlist.
     */
    private void saveFootswitch(boolean wasDirty, Trigger oldStart, Trigger oldStop) {
        final String rel = Storage.rel(songFolder, song.name);
        if (!storage.songExists(rel)) {
            toast(t("Footswitch réglé : enregistre le morceau (Save) pour le garder"));
            return;
        }
        try {
            Song f = storage.loadSong(rel);
            copyFoot(song, f);
            storage.saveSong(f, Storage.folderOf(rel));
            if (!wasDirty) {
                songDirty = false;
                refreshName();
            }
            toast(t("Footswitch enregistré dans le morceau"));
        } catch (Exception e) {
            toast(t("Erreur : ") + e.getMessage());
            return;
        }
        boolean startStop = !tSig(oldStart).equals(tSig(song.start)) || !tSig(oldStop).equals(tSig(song.stop));
        if (!startStop || setlist == null || setlist.songs.size() < 2 || !setlist.songs.contains(rel)) return;
        final Trigger st = song.start, sp = song.stop;
        new AlertDialog.Builder(this)
                .setTitle(t("Toute la setlist ?"))
                .setMessage(f("Utiliser ces switchs Start / Stop pour les %d morceaux de la setlist « %s » ?",
                        setlist.songs.size(), setlist.name))
                .setPositiveButton(t("Toute la setlist"), (d, w) -> {
                    int n = 0;
                    for (String r : setlist.songs) {
                        if (r.equals(rel)) continue;
                        try {
                            Song s = storage.loadSong(r);
                            s.clearTrigger(st);
                            s.clearTrigger(sp);
                            s.start = st;
                            s.stop = sp;
                            storage.saveSong(s, Storage.folderOf(r));
                            n++;
                        } catch (Exception ignored) {
                        }
                    }
                    if (armedSong != null) {
                        armedSong.clearTrigger(st);
                        armedSong.clearTrigger(sp);
                        armedSong.start = st;
                        armedSong.stop = sp;
                    }
                    toast(f("Start / Stop enregistrés dans %d autre(s) morceau(x)", n));
                })
                .setNegativeButton(t("Ce morceau seulement"), null)
                .show();
    }

    private void showFootswitch() {
        final boolean wasDirty = songDirty;
        final String sig0 = footSig(song);
        final Trigger start0 = song.start, stop0 = song.stop;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));

        TextView help = new TextView(this);
        help.setText(t("Touche « Apprendre » puis appuie sur le switch. "
                + "Start lance le morceau (sans arrangement : la séquence 1, en mode session) ; Stop arrête tout "
                + "(morceau, séquence ou pattern) et revient au début. "
                + "Un switch de séquence la lance en boucle ; si ça joue déjà, elle prend le relais "
                + "à la fin de la mesure (synchro), à la fin de la séquence en cours, ou tout de suite en legato "
                + "(elle reprend à la même position, modulo sa longueur), selon le réglage ci-dessous."));
        help.setTextColor(0xFFC2BCB0);
        box.addView(help);

        TextView inputs = new TextView(this);
        List<String> in = midiIn.listening();
        inputs.setText(t("Entrées MIDI écoutées : ") + (in.isEmpty() ? t("aucune (branche le footswitch / l'interface)") : TextUtils.join(", ", in)));
        inputs.setTextColor(0xFF9C968B);
        inputs.setPadding(0, dp(8), 0, 0);
        box.addView(inputs);

        footLast = new TextView(this);
        footLast.setText(t("Dernier message reçu : —"));
        footLast.setTextColor(0xFF86A7B5);
        footLast.setPadding(0, dp(4), 0, dp(8));
        box.addView(footLast);

        // synchro des changements de séquence
        LinearLayout qRow = new LinearLayout(this);
        qRow.setGravity(Gravity.CENTER_VERTICAL);
        qRow.setPadding(0, 0, 0, dp(8));
        TextView qLbl = new TextView(this);
        qLbl.setText(t("Changement de séquence : "));
        qLbl.setTextColor(Color.WHITE);
        qRow.addView(qLbl);
        final Spinner qSp = new Spinner(this);
        qSp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{t("Fin de mesure (synchro)"), t("Fin de séquence"), t("Legato (garde la position)")}));
        qSp.setSelection(song.launchMode);
        qSp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (position != song.launchMode) {
                    song.launchMode = position;
                    seq.setLaunchMode(position);
                    songChanged();
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        qRow.addView(qSp);
        box.addView(qRow);

        final LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        box.addView(rows);

        footRefresh = () -> {
            rows.removeAllViews();
            addFootRow(rows, "Start", song.start, LEARN_START);
            addFootRow(rows, "Stop", song.stop, LEARN_STOP);
            for (int i = 0; i < song.sequences.size(); i++) {
                addFootRow(rows, f("Lancer %s", song.label(i)), song.sequences.get(i).trigger, i);
            }
            if (song.sequences.isEmpty()) {
                TextView none = new TextView(this);
                none.setText(t("Crée des séquences dans le mode Song pour pouvoir les lancer au footswitch."));
                none.setTextColor(0xFF9C968B);
                none.setPadding(0, dp(8), 0, 0);
                rows.addView(none);
            }
        };
        footRefresh.run();

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle(t("Footswitch"))
                .setView(sv)
                .setPositiveButton(t("Fermer"), null)
                .setOnDismissListener(d -> {
                    learnTarget = LEARN_NONE;
                    footLast = null;
                    footRefresh = null;
                    if (!footSig(song).equals(sig0)) saveFootswitch(wasDirty, start0, stop0);
                })
                .show();
    }

    private void addFootRow(LinearLayout rows, String name, Trigger t, final int target) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(3), 0, dp(3));

        TextView fn = new TextView(this);
        fn.setText(name);
        fn.setTextColor(Color.WHITE);
        fn.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(fn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView as = new TextView(this);
        boolean learning = learnTarget == target;
        as.setText(learning ? t("Appuie sur le switch…") : (t != null ? t.label() : "—"));
        as.setTextColor(learning ? 0xFFD9772E : 0xFFC2BCB0);
        row.addView(as, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f));

        Button learn = makeButton(learning ? t("Annuler") : t("Apprendre"), learning ? 0xFF7A4A22 : C_BTN);
        learn.setOnClickListener(v -> {
            learnTarget = learnTarget == target ? LEARN_NONE : target;
            if (footRefresh != null) footRefresh.run();
        });
        row.addView(learn, new LinearLayout.LayoutParams(dp(120), dp(40)));

        Button clear = makeButton("✕", C_BTN);
        clear.setEnabled(t != null);
        clear.setAlpha(t != null ? 1f : 0.35f);
        clear.setOnClickListener(v -> {
            if (target == LEARN_START) song.start = null;
            else if (target == LEARN_STOP) song.stop = null;
            else if (target < song.sequences.size()) song.sequences.get(target).trigger = null;
            songChanged();
            if (footRefresh != null) footRefresh.run();
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(44), dp(40));
        clp.leftMargin = dp(6);
        row.addView(clear, clp);
        rows.addView(row);
    }

    // ------------------------------------------------------------------ Config

    private TextView sectionTitle(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0xFFD9772E);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setPadding(0, dp(14), 0, dp(4));
        return t;
    }

    /** Menu déroulant de notes : « — », G#-1…G3 (Ableton) + notes nommées de la machine, nom du son entre parenthèses. */
    private Spinner noteSpinner() {
        Spinner sp = new Spinner(this);
        sp.setTag(new int[0]);
        return sp;
    }

    private void setNoteChoices(Spinner sp, String machine, int note) {
        Map<Integer, String> snd = DrumMaps.sounds(machine);
        java.util.TreeSet<Integer> set = new java.util.TreeSet<>(snd.keySet());
        for (int n = 20; n <= 67; n++) set.add(n);
        if (note >= 0) set.add(note);
        int[] vals = new int[set.size() + 1];
        String[] labels = new String[vals.length];
        vals[0] = -1;
        labels[0] = t("— (aucune)");
        int i = 1, sel = 0;
        for (int n : set) {
            String name = snd.get(n);
            vals[i] = n;
            labels[i] = Kit.noteName(n) + (name != null ? " (" + name + ")" : "") + "  · " + n;
            if (n == note) sel = i;
            i++;
        }
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setTag(vals);
        sp.setAdapter(ad);
        sp.setSelection(sel);
    }

    private static int noteOf(Spinner sp, int def) {
        int[] v = (int[]) sp.getTag();
        int p = sp.getSelectedItemPosition();
        return p >= 0 && p < v.length ? v[p] : def;
    }

    private EditText numberField(int value) {
        EditText e = new EditText(this);
        e.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(String.valueOf(value));
        e.setSelectAllOnFocus(true);
        e.setGravity(Gravity.CENTER);
        return e;
    }

    private static int parse(EditText e, int def, int lo, int hi) {
        try {
            return Kit.clamp(Integer.parseInt(e.getText().toString().trim()), lo, hi);
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private void showConfig() {
        final Kit k = kit.copy();

        ScrollView sv = new ScrollView(this);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), 0, dp(20), dp(8));
        sv.addView(box);

        // --- langue
        box.addView(sectionTitle("Langue / Language"));
        List<String> langs = new ArrayList<>();
        langs.add(t("Automatique (langue du téléphone)"));
        for (String n : L.NAMES) langs.add(n);
        final Spinner langSp = new Spinner(this);
        langSp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, langs));
        int li = 0;
        for (int i = 0; i < L.CODES.length; i++) if (L.CODES[i].equals(storage.getLang())) li = i + 1;
        langSp.setSelection(li);
        final int langBefore = li;
        box.addView(langSp);

        // --- dossier d'enregistrement
        box.addView(sectionTitle(t("Dossier d'enregistrement")));
        storageLbl = new TextView(this);
        storageLbl.setText(storage.store().describe());
        storageLbl.setTextColor(Color.WHITE);
        box.addView(storageLbl);
        LinearLayout stRow = new LinearLayout(this);
        Button pickDir = makeButton(t("Choisir un dossier sur le téléphone…"), C_BTN);
        pickDir.setOnClickListener(v -> {
            Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try {
                startActivityForResult(it, REQ_TREE);
            } catch (Exception e) {
                toast(t("Aucun sélecteur de fichiers sur ce téléphone"));
            }
        });
        stRow.addView(pickDir, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)));
        if (storage.getTree() != null) {
            Button internal = makeButton(t("Revenir au stockage interne"), C_BTN);
            internal.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setMessage(t("Revenir au stockage interne ? Les fichiers du dossier y seront copiés (rien n'est effacé)."))
                    .setPositiveButton("OK", (d, w) -> onTreeChosen(null))
                    .setNegativeButton(t("Annuler"), null)
                    .show());
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44));
            ilp.leftMargin = dp(8);
            stRow.addView(internal, ilp);
        }
        box.addView(stRow);
        TextView stHelp = new TextView(this);
        stHelp.setText(t("Conseil : crée un dossier « JossLink » dans Documents. Morceaux, patterns, kits et setlists "
                + "y sont rangés (avec tes dossiers de set) et restent visibles et copiables depuis un ordinateur."));
        stHelp.setTextColor(0xFF9C968B);
        stHelp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(stHelp);

        // --- sortie MIDI
        box.addView(sectionTitle(t("Sortie MIDI")));
        final List<MidiOut.Port> ports = midi.listPorts();
        List<String> portLabels = new ArrayList<>();
        portLabels.add(t("(aucune)"));
        int sel = 0;
        String cur = midi.connectedKey();
        for (int i = 0; i < ports.size(); i++) {
            portLabels.add(ports.get(i).label);
            if (ports.get(i).key().equals(cur)) sel = i + 1;
        }
        final Spinner portSp = new Spinner(this);
        portSp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, portLabels));
        portSp.setSelection(sel);
        box.addView(portSp);

        LinearLayout chRow = new LinearLayout(this);
        chRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView chLbl = new TextView(this);
        chLbl.setText(t("Canal MIDI"));
        chRow.addView(chLbl, new LinearLayout.LayoutParams(dp(150), LinearLayout.LayoutParams.WRAP_CONTENT));
        List<String> chans = new ArrayList<>();
        for (int i = 1; i <= 16; i++) chans.add(String.valueOf(i));
        final Spinner chSp = new Spinner(this);
        chSp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, chans));
        chRow.addView(chSp);
        box.addView(chRow);

        box.addView(sectionTitle(t("Sortie son")));
        final Spinner outSp = new Spinner(this);
        outSp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, tr(OUTPUT_MODES)));
        outSp.setSelection(outputMode);
        box.addView(outSp);

        // --- calage de la barre de lecture
        box.addView(sectionTitle(t("Calage de la barre de lecture")));
        LinearLayout calRow = new LinearLayout(this);
        calRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView calVal = new TextView(this);
        calVal.setMinWidth(dp(90));
        calVal.setGravity(Gravity.CENTER);
        calVal.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        final Runnable showCal = () -> {
            int ms = storage.getBarOffsetMs();
            calVal.setText((ms > 0 ? "+" : "") + ms + " ms");
        };
        Button calMinus = makeButton("−", C_BTN);
        Button calPlus = makeButton("+", C_BTN);
        calMinus.setOnClickListener(v -> {
            storage.setBarOffsetMs(storage.getBarOffsetMs() - 5);
            updateDisplayAhead();
            showCal.run();
        });
        calPlus.setOnClickListener(v -> {
            storage.setBarOffsetMs(storage.getBarOffsetMs() + 5);
            updateDisplayAhead();
            showCal.run();
        });
        showCal.run();
        calRow.addView(calMinus, new LinearLayout.LayoutParams(dp(48), dp(40)));
        calRow.addView(calVal);
        calRow.addView(calPlus, new LinearLayout.LayoutParams(dp(48), dp(40)));
        TextView calHelp = new TextView(this);
        calHelp.setText(t("   + si la barre est en retard sur le son, − si elle est en avance"));
        calHelp.setTextColor(0xFF9C968B);
        calRow.addView(calHelp);
        box.addView(calRow);

        // --- instruments
        box.addView(sectionTitle(t("Boîte à rythme")));
        final Runnable[] refill = new Runnable[1];
        Button presetBtn = makeButton(t("Choisir une machine (préréglage des notes)…"), C_BTN);
        presetBtn.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(t("Préréglage machine"))
                .setItems(DrumMaps.names(), (d, which) -> {
                    Kit pk = DrumMaps.MACHINES[which].toKit();
                    k.name = pk.name;
                    k.channel = pk.channel;
                    k.names = pk.names;
                    k.notes = pk.notes;
                    refill[0].run();
                    toast(pk.name + t(" — valide avec OK"));
                })
                .setNegativeButton(t("Annuler"), null)
                .show());
        box.addView(presetBtn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)));
        TextView presetHelp = new TextView(this);
        presetHelp.setText(t("Règle les notes et le canal pour ta machine. « — » = son absent sur la machine "
                + "(note -1 : rien n'est envoyé en MIDI). Tu peux ensuite tout modifier à la main."));
        presetHelp.setTextColor(0xFF9C968B);
        presetHelp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(presetHelp);

        box.addView(sectionTitle(t("Instruments  (nom · note MIDI · test · ♪ sample)")));
        final EditText[] nameEd = new EditText[Kit.SIZE];
        final Button[] smpBtn = new Button[Kit.SIZE];
        final TextView[] smpInfo = new TextView[Kit.SIZE];
        final Runnable[] refillSamples = new Runnable[1];
        final Spinner[] noteSp = new Spinner[Kit.SIZE];
        for (int i = 0; i < Kit.SIZE; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);

            View dot = new View(this);
            dot.setBackgroundColor(StepGrid.ROW_COLORS[i % StepGrid.ROW_COLORS.length]);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(6), dp(30));
            dlp.rightMargin = dp(8);
            row.addView(dot, dlp);

            nameEd[i] = new EditText(this);
            nameEd[i].setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            nameEd[i].setSingleLine(true);
            row.addView(nameEd[i], new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            noteSp[i] = noteSpinner();
            row.addView(noteSp[i], new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2.6f));

            Button test = makeButton("▶", C_BTN);
            test.setOnClickListener(v -> {
                int n = noteOf(noteSp[idx], k.notes[idx]);
                if (k.hasSample(idx) && !(k.sampleMidi[idx] && n >= 0 && midi.isConnected() && outputMode != 2)) {
                    Sound snd = sounds.sound(k.samples[idx]);
                    if (snd != null) audio.preview(snd, k.velocity / 127f);
                    else toast(f("Chargement de « %s »…", k.samples[idx]));
                } else if (midi.isConnected()) { if (n >= 0) midi.hit(chSp.getSelectedItemPosition() + 1, n, k.velocity); }
                else audio.preview(k.name, idx, n, k.velocity / 127f);
            });
            row.addView(test, new LinearLayout.LayoutParams(dp(48), dp(40)));

            smpBtn[i] = makeButton("♪", C_BTN);
            smpBtn[i].setOnClickListener(v -> sampleMenu(k, idx, refillSamples[0]));
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(48), dp(40));
            slp.leftMargin = dp(4);
            row.addView(smpBtn[i], slp);
            box.addView(row);

            smpInfo[i] = new TextView(this);
            smpInfo[i].setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            smpInfo[i].setTextColor(0xFF86A7B5);
            smpInfo[i].setPadding(dp(14), 0, 0, dp(4));
            box.addView(smpInfo[i]);
        }
        refillSamples[0] = () -> {
            for (int i = 0; i < Kit.SIZE; i++) {
                boolean has = k.hasSample(i);
                setButtonColor(smpBtn[i], has ? C_LEN : C_BTN);
                smpInfo[i].setVisibility(has ? View.VISIBLE : View.GONE);
                if (has) smpInfo[i].setText("♪ " + k.samples[i] + "  ·  " + (k.sampleMidi[i]
                        ? t("boîte à rythme MIDI si branchée, sinon téléphone") : t("joué par le téléphone")));
            }
        };
        refillSamples[0].run();

        // --- convention des noms de note (Roland 36 = C2, Ableton 36 = C1)
        LinearLayout nnRow = new LinearLayout(this);
        nnRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView nnLbl = new TextView(this);
        nnLbl.setText(t("Noms des notes : "));
        nnRow.addView(nnLbl);
        final Spinner nnSp = new Spinner(this);
        nnSp.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{t("Roland (36 = C2, 60 = C4)"), t("Ableton (36 = C1, 60 = C3)")}));
        nnSp.setSelection(Kit.abletonNames ? 1 : 0);
        nnSp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                Kit.abletonNames = pos == 1;
                storage.setAbletonNames(pos == 1);
                for (int i = 0; i < Kit.SIZE; i++) {
                    setNoteChoices(noteSp[i], k.name, noteOf(noteSp[i], k.notes[i]));
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });
        nnRow.addView(nnSp);
        box.addView(nnRow);

        // --- vélocité des nouvelles notes (chaque note a ensuite la sienne : appui long + glisser)
        box.addView(sectionTitle(t("Vélocité")));
        LinearLayout velRow = new LinearLayout(this);
        velRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView vl = new TextView(this);
        vl.setText(t("Notes ajoutées (1–127)"));
        velRow.addView(vl);
        final EditText velEd = numberField(0);
        velRow.addView(velEd, new LinearLayout.LayoutParams(dp(70), LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView vh = new TextView(this);
        vh.setText(t("Pour changer celle d'une note : appui long sur la case, puis glisse vers le haut ou le bas."));
        box.addView(velRow);
        box.addView(vh);

        // --- kits
        box.addView(sectionTitle(t("Footswitch MIDI (réglages enregistrés dans le morceau)")));
        Button footBtn = makeButton(t("Régler le footswitch…"), C_BTN);
        footBtn.setOnClickListener(v -> showFootswitch());
        box.addView(footBtn, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(44)));

        box.addView(sectionTitle(t("Kits d'affectation (changer de boîte à rythme)")));
        final EditText kitName = new EditText(this);
        kitName.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        kitName.setSingleLine(true);
        kitName.setHint(t("Nom du kit"));
        box.addView(kitName);

        // remplissage des champs à partir d'un kit
        final Runnable fill = () -> {
            chSp.setSelection(k.channel - 1);
            for (int i = 0; i < Kit.SIZE; i++) {
                nameEd[i].setText(k.names[i]);
                setNoteChoices(noteSp[i], k.name, k.notes[i]);
            }
            velEd.setText(String.valueOf(k.velocity));
            kitName.setText(k.name);
            refillSamples[0].run();
        };
        // lecture des champs vers le kit
        final Runnable collect = () -> {
            k.channel = chSp.getSelectedItemPosition() + 1;
            for (int i = 0; i < Kit.SIZE; i++) {
                String n = nameEd[i].getText().toString().trim();
                if (!n.isEmpty()) k.names[i] = n;
                k.notes[i] = noteOf(noteSp[i], k.notes[i]);
            }
            k.velocity = parse(velEd, k.velocity, 1, 127);
            String kn = Storage.cleanName(kitName.getText().toString());
            if (!kn.isEmpty()) k.name = kn;
        };
        fill.run();
        refill[0] = fill;

        LinearLayout kitBtns = new LinearLayout(this);
        Button saveKit = makeButton(t("Enregistrer ce kit"), C_BTN);
        saveKit.setOnClickListener(v -> {
            collect.run();
            try {
                storage.saveKit(k);
                toast(f("Kit « %s » enregistré", k.name));
            } catch (Exception e) {
                toast(t("Erreur : ") + e.getMessage());
            }
        });
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        klp.setMargins(0, dp(4), dp(6), 0);
        kitBtns.addView(saveKit, klp);

        Button loadKit = makeButton(t("Charger un kit…"), C_BTN);
        loadKit.setOnClickListener(v -> {
            final List<String> kits = storage.listKits();
            if (kits.isEmpty()) {
                toast(t("Aucun kit enregistré"));
                return;
            }
            final AlertDialog kd = new AlertDialog.Builder(this)
                    .setTitle(t("Charger un kit"))
                    .setItems(kits.toArray(new String[0]), (d, which) -> {
                        try {
                            Kit loaded = storage.loadKit(kits.get(which));
                            k.name = loaded.name;
                            k.channel = loaded.channel;
                            k.velocity = loaded.velocity;
                            k.names = loaded.names;
                            k.notes = loaded.notes;
                            fill.run();
                            toast(t("Kit chargé — valide avec OK"));
                        } catch (Exception e) {
                            toast(t("Erreur : ") + e.getMessage());
                        }
                    })
                    .setNegativeButton(t("Annuler"), null)
                    .create();
            kd.setOnShowListener(di -> kd.getListView().setOnItemLongClickListener((p, view, pos, id) -> {
                final String n = kits.get(pos);
                new AlertDialog.Builder(this)
                        .setMessage(f("Supprimer le kit « %s » ?", n))
                        .setPositiveButton(t("Supprimer"), (d2, w2) -> {
                            storage.deleteKit(n);
                            kd.dismiss();
                        })
                        .setNegativeButton(t("Annuler"), null)
                        .show();
                return true;
            }));
            kd.show();
        });
        LinearLayout.LayoutParams klp2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        klp2.setMargins(dp(6), dp(4), 0, 0);
        kitBtns.addView(loadKit, klp2);
        box.addView(kitBtns);

        // récupérer seulement les samples d'un kit enregistré (noms et notes inchangés)
        Button smpKit = makeButton(t("Récupérer les samples d'un kit…"), C_BTN);
        smpKit.setOnClickListener(v -> {
            final List<String> kits = storage.listKits();
            final List<Kit> withSmp = new ArrayList<>();
            final List<String> labels = new ArrayList<>();
            for (String n : kits) {
                try {
                    Kit kk = storage.loadKit(n);
                    int c = 0;
                    for (int i = 0; i < Kit.SIZE; i++) if (kk.hasSample(i)) c++;
                    if (c == 0) continue;
                    withSmp.add(kk);
                    labels.add(n + "  ·  " + (c == 1 ? t("1 sample") : f("%d samples", c)));
                } catch (Exception ignored) { }
            }
            if (withSmp.isEmpty()) {
                toast(t("Aucun kit enregistré avec des samples"));
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle(t("Récupérer les samples de…"))
                    .setItems(labels.toArray(new String[0]), (d, which) -> {
                        Kit src = withSmp.get(which);
                        int c = 0;
                        for (int i = 0; i < Kit.SIZE; i++) {
                            if (!src.hasSample(i)) continue;
                            k.samples[i] = src.samples[i];
                            k.sampleMidi[i] = src.sampleMidi[i];
                            c++;
                        }
                        refillSamples[0].run();
                        toast(f("%d samples récupérés (les autres instruments ne changent pas) — valide avec OK", c));
                    })
                    .setNegativeButton(t("Annuler"), null)
                    .show();
        });
        LinearLayout.LayoutParams sklp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        sklp.setMargins(0, dp(4), 0, 0);
        box.addView(smpKit, sklp);

        TextView hint = new TextView(this);
        hint.setText(t("Astuce : sur la grille, touche le nom d'un instrument pour l'écouter. "
                + "Si un son ne joue pas, vérifie les numéros de note réglés dans ta boîte à rythme "
                + "(menu MIDI) et règle-les ici s'ils diffèrent."));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setPadding(0, dp(12), 0, 0);
        box.addView(hint);

        new AlertDialog.Builder(this)
                .setTitle(t("Configuration"))
                .setView(sv)
                .setPositiveButton("OK", (d, w) -> {
                    collect.run();
                    final Kit before = kit;
                    final boolean songKit = !(mode == MODE_PATTERN && !songBehind());
                    applyKit(k);
                    if (songKit) offerSetlistKit(before, k);
                    outputMode = outSp.getSelectedItemPosition();
                    storage.setOutputMode(outputMode);
                    int p = portSp.getSelectedItemPosition();
                    if (p == 0) {
                        midi.close();
                        storage.setMidiPortKey("");
                    } else {
                        MidiOut.Port port = ports.get(p - 1);
                        storage.setMidiPortKey(port.key());
                        if (!port.key().equals(midi.connectedKey())) midi.connect(port);
                    }
                    refreshMidi();
                    int ls = langSp.getSelectedItemPosition();
                    if (ls != langBefore) {
                        storage.setLang(ls == 0 ? "auto" : L.CODES[ls - 1]);
                        recreate(); // reconstruit l'écran dans la nouvelle langue
                    }
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    // ------------------------------------------------------------------ Aide

    private void showHelp() {
        final android.app.Dialog dlg = new android.app.Dialog(this,
                android.R.style.Theme_Material_NoActionBar_Fullscreen);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(StepGrid.BG);
        root.setPadding(dp(8), dp(6), dp(8), 0);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final WebView wv = new WebView(this);
        Button back = makeButton("▲", C_BTN);
        back.setOnClickListener(v -> wv.scrollTo(0, 0));
        top.addView(back, barParams());
        View space = new View(this);
        top.addView(space, new LinearLayout.LayoutParams(0, 1, 1f));
        Button close = makeButton(t("Fermer"), C_BTN);
        close.setOnClickListener(v -> dlg.dismiss());
        top.addView(close, barParams());
        root.addView(top);
        wv.setBackgroundColor(StepGrid.BG);
        wv.setWebViewClient(new android.webkit.WebViewClient()); // liens entre langues : dans l'aide
        wv.loadUrl("file:///android_asset/help/" + L.code() + ".html");
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        wlp.topMargin = dp(6);
        root.addView(wv, wlp);
        dlg.setContentView(root);
        dlg.show();
    }

    // ------------------------------------------------------------------ Diagnostic

    private void showDiagnostics() {
        final TextView tv = new TextView(this);
        tv.setTextIsSelectable(true);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setText(Diagnostics.report(this));
        ScrollView sv = new ScrollView(this);
        sv.addView(wrap(tv));
        final AlertDialog d = new AlertDialog.Builder(this)
                .setTitle(t("Diagnostic MIDI / USB"))
                .setView(sv)
                .setPositiveButton(t("Fermer"), null)
                .setNeutralButton(t("Actualiser"), null)
                .setNegativeButton(t("Reconnecter"), null)
                .create();
        d.setOnShowListener(di -> {
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v ->
                    tv.setText(Diagnostics.report(this)));
            d.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
                midi.close();
                storage.setMidiPortKey(null);
                midi.autoConnect(null);
                refreshMidi();
                ui.postDelayed(() -> tv.setText(Diagnostics.report(this)), 800);
            });
        });
        d.show();
    }

    /** Sample d'un instrument (dans la copie de travail du kit de Config). */
    private void sampleMenu(final Kit k, final int i, final Runnable refresh) {
        String[] items = k.hasSample(i)
                ? new String[]{t("Changer de sample…"),
                (k.sampleMidi[i] ? "   " : "✓ ") + t("Toujours joué par le téléphone (sample)"),
                (k.sampleMidi[i] ? "✓ " : "   ") + t("Boîte à rythme MIDI si une sortie MIDI est branchée, sinon le sample"),
                t("Retirer le sample (retour à la boîte à rythme / son interne)")}
                : new String[]{t("Choisir un sample…")};
        new AlertDialog.Builder(this)
                .setTitle(f("Sample de « %s »", k.names[i]))
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        chooseSound(f("Sample de « %s »", k.names[i]), name -> {
                            k.samples[i] = name;
                            sounds.load(name);
                            refresh.run();
                            toast(t(" — valide avec OK").trim());
                        });
                    } else if (which == 1 || which == 2) {
                        k.sampleMidi[i] = which == 2;
                        refresh.run();
                    } else {
                        k.samples[i] = null;
                        refresh.run();
                    }
                })
                .setNegativeButton(t("Annuler"), null)
                .show();
    }

    /** Réglages d'instruments validés dans Config : ils vont dans le projet affiché (enregistrés avec lui). */
    private void applyKit(Kit k) {
        if (mode == MODE_PATTERN && !songBehind()) {
            pattern.kit = k;
            dirty = true;
        } else {
            song.kit = k;
            songDirty = true;
        }
        refreshName();
        scheduleAutosave();
        kit = k;
        seq.setKit(k);
        grid.setLabels(k.names);
        applySamples();
        refreshMidi();
    }

    /**
     * Réglages d'instruments changés sur un morceau de la setlist active : proposés pour toute la setlist
     * (seuls les réglages changés sont recopiés, chaque morceau garde le reste).
     */
    private void offerSetlistKit(final Kit before, final Kit after) {
        if (setlist == null || setlist.songs.size() < 2) return;
        final String cur = Storage.rel(songFolder, song.name);
        if (!setlist.songs.contains(cur)) return;
        if (Kit.carry(before, after, before.copy()) == 0) return;
        final Kit a = before.copy(), b = after.copy();
        new AlertDialog.Builder(this)
                .setTitle(t("Toute la setlist ?"))
                .setMessage(f("Appliquer ces réglages d'instruments aux %d morceaux de la setlist « %s » ?",
                        setlist.songs.size(), setlist.name) + "\n\n"
                        + t("Seuls les réglages que tu viens de changer sont recopiés (notes, noms, sons, canal…) : "
                        + "le reste de chaque morceau ne change pas."))
                .setPositiveButton(t("Toute la setlist"), (d, w) -> {
                    int n = 0, err = 0;
                    for (String rel : setlist.songs) {
                        try {
                            Song s = storage.loadSong(rel);
                            if (s.kit == null) s.kit = legacyKit.copy();
                            Kit.carry(a, b, s.kit);
                            for (Pattern p : s.sequences) if (p.kit != null) Kit.carry(a, b, p.kit);
                            storage.saveSong(s, Storage.folderOf(rel));
                            n++;
                        } catch (Exception e) {
                            err++;
                        }
                    }
                    if (armedSong != null && armedSong.kit != null) Kit.carry(a, b, armedSong.kit);
                    toast(f("Réglages appliqués à %d morceau(x) de la setlist", n)
                            + (err > 0 ? " · " + f("%d introuvable(s)", err) : ""));
                })
                .setNegativeButton(t("Ce morceau seulement"), null)
                .show();
    }

    // ------------------------------------------------------------------ sons de l'utilisateur

    private SoundLib sounds;

    /** Samples des instruments → moteur audio (ceux pas encore chargés arrivent via onSoundLoaded). */
    private void applySamples() {
        for (int i = 0; i < Kit.SIZE; i++) audio.setRowSample(i, kit.hasSample(i) ? sounds.sound(kit.samples[i]) : null);
        retainSounds();
    }

    /** Lance le décodage des sons de la piste audio du morceau (avant de jouer). */
    private void preloadSongSounds() {
        audio.setClipMaster(Pattern.gain(song.audioLevel));
        for (Song.AudioClip c : song.clips) sounds.load(c.file);
        retainSounds();
    }

    /** Garde en mémoire seulement les sons utilisés (kit, morceau, morceau suivant de la setlist). */
    private void retainSounds() {
        java.util.Set<String> keep = new java.util.HashSet<>();
        for (int i = 0; i < Kit.SIZE; i++) if (kit.hasSample(i)) keep.add(kit.samples[i]);
        for (Song.AudioClip c : song.clips) keep.add(c.file);
        if (armedSong != null) for (Song.AudioClip c : armedSong.clips) keep.add(c.file);
        sounds.retain(keep);
    }

    private void onSoundLoaded(String name, Sound s, String error) {
        if (isFinishing()) return;
        if (s == null) toast(f("Son « %s » illisible : %s", name, error));
        for (int i = 0; i < Kit.SIZE; i++) if (name.equals(kit.samples[i])) audio.setRowSample(i, s);
        songView.invalidate();
    }
}
