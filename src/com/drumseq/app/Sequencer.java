package com.drumseq.app;

import java.util.List;

/**
 * Séquenceur (doubles-croches), deux modes :
 *  - pattern : boucle sur un pattern ou une séquence (1 à 64 pas) ;
 *  - morceau : enchaîne les séquences de l'arrangement, puis s'arrête.
 *
 * Principe : un thread dédié programme les notes un peu à l'avance avec un
 * horodatage absolu. Android (MIDI) et le moteur audio émettent ensuite
 * chaque événement à l'heure exacte. En audio interne, l'avance s'adapte à
 * la latence de la sortie (Bluetooth compris).
 *
 * start() / stop() / toggle() sont les points d'entrée prévus pour
 * le futur pilotage par footswitch MIDI.
 */
public class Sequencer {
    public static final int MIN_BPM = 30;
    public static final int MAX_BPM = 300;

    private static final long MIDI_LOOKAHEAD_NS = 80_000_000L;
    private static final long NS_PER_MIN = 60_000_000_000L;

    private final MidiOut midi;
    private final AudioEngine audio;
    private volatile Pattern pattern;
    private volatile Song song;
    private volatile boolean songMode;
    private volatile Kit kit;
    private volatile int bpm = 120;
    private volatile boolean useMidi = true;
    private volatile boolean useAudio;
    /** Routage par instrument (samples de l'utilisateur sur le téléphone, le reste en MIDI…). */
    private volatile boolean[] rowMidi = filled(true), rowAudio = filled(false);

    private static boolean[] filled(boolean v) {
        boolean[] b = new boolean[Kit.SIZE];
        java.util.Arrays.fill(b, v);
        return b;
    }

    /** Sons des pistes audio du morceau (chargés à part). */
    public interface SoundSource {
        /** Le son décodé, ou null s'il n'est pas (encore) disponible. */
        Sound sound(String file);
    }
    private volatile SoundSource sounds;

    public void setSoundSource(SoundSource s) { sounds = s; }

    /** Séquence demandée au footswitch, jouée à la fin de la boucle / du bloc en cours. */
    private static final class Launch {
        final Pattern p;
        final int idx;
        Launch(Pattern p, int idx) { this.p = p; this.idx = idx; }
    }
    private volatile Launch pending;
    /** Enchaînement des séquences lancées au footswitch. */
    public static final int LAUNCH_BAR = 0, LAUNCH_SEQ_END = 1, LAUNCH_LEGATO = 2;
    private volatile int launchMode = LAUNCH_BAR;

    /**
     * LAUNCH_BAR : à la prochaine mesure (16 pas), la nouvelle séquence part de son début ;
     * LAUNCH_SEQ_END : à la fin de la séquence / du bloc en cours ;
     * LAUNCH_LEGATO : au pas suivant, en gardant la position (modulo la longueur de la nouvelle séquence).
     */
    public void setLaunchMode(int m) { launchMode = m; }
    /** N° de la séquence lancée au footswitch qui joue en boucle (-1 = aucune). */
    private volatile int liveIdx = -1;
    /** Vrai tant que la lecture suit l'arrangement du morceau. */
    private volatile boolean playingSong;

    /** Jeton d'une lecture : chaque start() a le sien, un ancien thread ne peut donc jamais repartir. */
    private static final class Run { volatile boolean alive = true; }
    private volatile Run run;
    private Thread thread;

    /** Position de lecture : ce qui a été programmé, avec l'heure (pour l'affichage). */
    public static final class Pos {
        public int step;      // pas dans le pattern / la séquence
        public int entry;     // n° du bloc dans l'arrangement (mode morceau), sinon -1
        public double global; // pas depuis le début du morceau (fractionnaire)
    }

    private static final int RING = 256;
    private final long[] rT = new long[RING], rDur = new long[RING];
    private final int[] rStep = new int[RING], rEntry = new int[RING], rGlobal = new int[RING];
    private int rHead, rCount;

    public Sequencer(MidiOut midi, AudioEngine audio) {
        this.midi = midi;
        this.audio = audio;
    }

    public void setPattern(Pattern p) { pattern = p; }

    public void setSong(Song s) { song = s; }

    /** Table de mixage : niveaux (dB) des 12 instruments, communs à tout ce qui joue, réglables en direct. */
    private volatile int[] mixer;

    public void setMixer(int[] lv) { mixer = lv; }

    /** Morceau qui enchaîne à la fin du morceau en cours (setlist) ; null = arrêt à la fin. */
    private volatile Song nextSong;

    public void setNextSong(Song s) { nextSong = s; }

    /** Morceau en cours de lecture (change tout seul lors d'un enchaînement de setlist). */
    public Song currentSong() { return song; }

    /** Pris en compte au prochain start(). */
    public void setSongMode(boolean on) { songMode = on; }

    /** Mode morceau : la lecture démarre à ce pas (0 = début du morceau). */
    private volatile int songFrom;

    public void setSongFrom(int step) { songFrom = Math.max(0, step); }

    public boolean isSongMode() { return songMode; }

    public void setKit(Kit k) {
        kit = k;
        audio.setKit(k);
    }

    public void setBpm(int b) { bpm = Kit.clamp(b, MIN_BPM, MAX_BPM); }

    /** Où part chaque instrument : MIDI, téléphone (son interne ou sample), ou les deux. */
    public void setRouting(boolean[] toMidi, boolean[] toAudio) {
        boolean m = false, a = false;
        for (int i = 0; i < Kit.SIZE; i++) { m |= toMidi[i]; a |= toAudio[i]; }
        rowMidi = toMidi.clone();
        rowAudio = toAudio.clone();
        useMidi = m;
        useAudio = a;
    }

    /** Le téléphone joue quelque chose : on cale tout le monde sur la latence de sa sortie audio. */
    private boolean audioTiming(boolean sm) {
        if (useAudio) return true;
        Song s = song;
        return sm && s != null && !s.clips.isEmpty();
    }

    /** Fin du morceau en pas : la fin de l'arrangement, ou le départ du dernier son de la piste audio. */
    public static int songEnd(Song s) {
        int end = s.totalSteps();
        for (Song.AudioClip c : s.clips) end = Math.max(end, c.start + 1);
        return end;
    }

    /** Vrai pendant la lecture ; repasse à faux tout seul à la fin d'un morceau. */
    public boolean isRunning() {
        Run r = run;
        return r != null && r.alive;
    }

    public synchronized void start() {
        if (thread != null) stop();
        synchronized (rT) { rCount = 0; rHead = 0; }
        final Run r = new Run();
        run = r;
        final boolean sm = songMode;
        thread = new Thread(() -> loop(r, sm), "sequencer");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    public synchronized void stop() {
        if (thread == null) return;
        Run r = run;
        boolean wasRunning = r != null && r.alive;
        if (r != null) r.alive = false;
        run = null;
        Thread t = thread;
        thread = null;
        t.interrupt();
        try { t.join(300); } catch (InterruptedException ignored) { }
        synchronized (rT) { rCount = 0; rHead = 0; }
        pending = null;
        liveIdx = -1;
        playingSong = false;
        nextSong = null;
        if (!wasRunning) return; // fin naturelle d'un morceau : les notes sont déjà terminées (les sons finissent)
        // Annule ce qui était programmé à l'avance, puis coupe toutes les notes.
        midi.flush();
        audio.flush();
        audio.stopClips();
        Kit k = kit;
        long now = System.nanoTime();
        for (int i = 0; i < Kit.SIZE; i++) if (k.notes[i] >= 0) midi.noteOff(k.channel, k.notes[i], now);
    }

    /**
     * Lance une séquence du morceau en boucle (footswitch). Si ça joue déjà, elle
     * prend le relais à la fin de la boucle ou du bloc en cours (enchaînement calé).
     */
    public synchronized void launch(Pattern p, int idx) {
        if (isRunning()) {
            pending = new Launch(p, idx);
            return;
        }
        if (thread != null) stop();
        pattern = p;
        liveIdx = idx;
        songMode = false;
        start();
    }

    public int liveIndex() { return isRunning() ? liveIdx : -1; }

    /** Nombre de boucles déjà jouées par la séquence lancée (pour l'affichage « 2/4 »). */
    private volatile int liveLoops;

    public int liveLoops() { return liveLoops; }

    public int pendingIndex() {
        Launch l = pending;
        return isRunning() && l != null ? l.idx : -1;
    }

    public boolean isPlayingSong() { return isRunning() && playingSong; }

    /** Pattern / séquence joué en boucle en ce moment. */
    public Pattern currentPattern() { return pattern; }

    public void toggle() {
        if (isRunning()) stop(); else start();
    }

    /** Joue un instrument tout de suite (pré-écoute), au niveau réglé. */
    public void preview(int row, Pattern from) {
        Kit k = kit;
        int[] ov = mixer;
        float g = Pattern.gain((ov != null ? ov : from.levels)[row]);
        long now = System.nanoTime();
        if (rowMidi[row] && k.notes[row] >= 0) midi.hit(k.channel, k.notes[row], midiVelocity(k.velocity, g));
        if (rowAudio[row]) audio.trigger(row, k.velocity / 127f * g, now);
    }

    /** Position entendue à l'instant donné ; faux si rien ne joue. */
    public boolean position(long now, Pos out) {
        if (!isRunning()) return false;
        synchronized (rT) {
            int best = -1;
            long bestT = Long.MIN_VALUE;
            for (int i = 0; i < rCount; i++) {
                long t = rT[i];
                if (t <= now && t > bestT) {
                    bestT = t;
                    best = i;
                }
            }
            if (best < 0) return false;
            out.step = rStep[best];
            out.entry = rEntry[best];
            out.global = rGlobal[best] + Math.min(1.0, (now - bestT) / (double) rDur[best]);
            return true;
        }
    }

    /** Pas en cours (mode pattern), ou -1. */
    public int currentStep(long now) {
        Pos p = new Pos();
        return position(now, p) ? p.step : -1;
    }

    private void mark(long t, long dur, int step, int entry, int global) {
        synchronized (rT) {
            rT[rHead] = t;
            rDur[rHead] = dur;
            rStep[rHead] = step;
            rEntry[rHead] = entry;
            rGlobal[rHead] = global;
            rHead = (rHead + 1) % RING;
            if (rCount < RING) rCount++;
        }
    }

    private long lookahead(boolean sm) {
        long la = MIDI_LOOKAHEAD_NS;
        if (audioTiming(sm)) la = Math.max(la, audio.latencyNs() + 40_000_000L);
        return la;
    }

    private void loop(Run r, boolean sm) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        long startDelay = audioTiming(sm) ? audio.latencyNs() + 20_000_000L : 30_000_000L;
        long next = System.nanoTime() + startDelay;
        int step = 0, entry = 0, global = 0;
        long count = 0; // pas joués depuis le départ (repère des mesures)
        int loops = 0;  // boucles jouées par la séquence lancée (enchaînements automatiques)
        liveLoops = 0;
        long endT = -1;
        Song s = song;
        playingSong = sm;
        int from = sm && s != null ? Math.min(songFrom, songEnd(s)) : 0;
        if (from > 0) { // départ en cours de morceau : le bon bloc, le bon pas, et les sons déjà commencés
            int g = 0;
            entry = s.arrangement.size();
            for (int e = 0; e < s.arrangement.size(); e++) {
                int len = s.entryLength(e);
                if (g + len > from) { entry = e; step = from - g; break; }
                g += len;
            }
            global = from;
            count = from;
            startClipsFrom(s, from, next);
        }
        while (r.alive) {
            long now = System.nanoTime();
            long la = lookahead(sm);
            while (r.alive && endT < 0 && next < now + la) {
                long dur = NS_PER_MIN / (bpm * 4L);
                if (!sm) {
                    Pattern p = pattern;
                    if (step >= p.length) step = 0;
                    Launch l = pending;
                    int lm = launchMode;
                    boolean at = lm == LAUNCH_LEGATO || (lm == LAUNCH_BAR ? count % Pattern.PAGE == 0 : step == 0);
                    if (l != null && at) { // la séquence demandée prend le relais
                        step = lm == LAUNCH_LEGATO ? step % l.p.length : 0;
                        pending = null;
                        pattern = p = l.p;
                        liveIdx = l.idx;
                        loops = 0;
                    }
                    int len = p.length;
                    int[] mx = mixer;
                    playStep(p, mx != null ? mx : p.levels, step, next, dur);
                    mark(next, dur, step, -1, step);
                    step = (step + 1) % len;
                    count++;
                    if (step == 0) { // une boucle de plus : enchaînement automatique (follow action) ?
                        loops++;
                        Song cs = song;
                        int li = liveIdx;
                        if (pending == null && cs != null && li >= 0 && li < cs.sequences.size()
                                && cs.sequences.get(li) == p && p.repeat > 0 && loops >= p.repeat) {
                            loops = 0;
                            int f = cs.followOf(li);
                            if (f < 0) {
                                endT = next + dur; // Stop : fin naturelle après ce pas
                            } else {
                                pattern = cs.sequences.get(f);
                                liveIdx = f;
                            }
                        }
                    }
                    liveLoops = loops;
                } else {
                    Pattern p = songPattern(s, entry, step);
                    Launch l = pending;
                    int lm = launchMode;
                    boolean at = lm == LAUNCH_LEGATO || (lm == LAUNCH_BAR ? count % Pattern.PAGE == 0 : p == null);
                    if (l != null && at) { // on passe à la séquence demandée, en boucle
                        pending = null;
                        sm = false;
                        playingSong = false;
                        pattern = l.p;
                        liveIdx = l.idx;
                        loops = 0;
                        step = lm == LAUNCH_LEGATO && p != null ? step % l.p.length : 0;
                        continue;
                    }
                    while (p == null && entry < s.arrangement.size()) {
                        entry++;
                        step = 0;
                        p = songPattern(s, entry, step);
                    }
                    int end = songEnd(s);
                    if (global >= end) p = null;
                    if (p == null && global < end) { // après les blocs : on attend le dernier son de la piste audio
                        startClips(s, global, next);
                        mark(next, dur, 0, -1, global);
                        global++;
                        count++;
                        next += dur;
                        continue;
                    }
                    if (p == null) { // fin du morceau
                        Song ns = nextSong;
                        if (ns != null && ns != s && songEnd(ns) > 0) { // setlist : on enchaîne, sans trou
                            nextSong = null;
                            song = s = ns;
                            if (ns.kit != null && ns.kit != kit) setKit(ns.kit); // chaque morceau a ses instruments
                            bpm = Kit.clamp(ns.bpm, MIN_BPM, MAX_BPM);
                            entry = 0;
                            step = 0;
                            global = 0;
                            count = 0;
                            continue;
                        }
                        endT = next;
                        break;
                    }
                    int[] mx = mixer;
                    playStep(p, mx != null ? mx : p.levels, step, next, dur);
                    startClips(s, global, next);
                    mark(next, dur, step, entry, global);
                    step++;
                    global++;
                    count++;
                }
                next += dur;
            }
            if (endT >= 0 && System.nanoTime() >= endT) {
                r.alive = false; // fin naturelle : on ne reboucle jamais
                return;
            }
            try {
                Thread.sleep(4);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** Lance les sons de la piste audio qui commencent à ce pas. */
    private void startClips(Song s, int global, long t) {
        SoundSource src = sounds;
        if (src == null || s.clips.isEmpty()) return;
        for (Song.AudioClip c : s.clips) {
            if (c.start != global) continue;
            Sound snd = src.sound(c.file);
            if (snd != null) audio.playClip(snd, Pattern.gain(c.gainDb), t, 0);
        }
    }

    /** Départ en cours de morceau : les sons de la piste audio déjà commencés reprennent au bon endroit. */
    private void startClipsFrom(Song s, int from, long t) {
        SoundSource src = sounds;
        if (src == null) return;
        for (Song.AudioClip c : s.clips) {
            if (c.start >= from) continue;
            Sound snd = src.sound(c.file);
            if (snd == null) continue;
            double sec = (from - c.start) * 15.0 / Math.max(1, bpm);
            int offset = (int) (sec * snd.sr);
            if (offset < snd.frames) audio.playClip(snd, Pattern.gain(c.gainDb), t, offset);
        }
    }

    /** La séquence à jouer pour (bloc, pas), ou null si ce pas n'existe pas. */
    private static Pattern songPattern(Song s, int entry, int step) {
        try {
            List<Integer> arr = s.arrangement;
            if (entry >= arr.size()) return null;
            int si = arr.get(entry);
            if (si < 0 || si >= s.sequences.size()) return null;
            Pattern p = s.sequences.get(si);
            return step < p.length ? p : null;
        } catch (IndexOutOfBoundsException e) {
            return null; // modifié pendant la lecture
        }
    }

    private void playStep(Pattern p, int[] levels, int step, long t, long stepDur) {
        Kit k = kit;
        boolean[] toMidi = rowMidi, toAudio = rowAudio;
        long off = t + Math.min(stepDur / 2, 60_000_000L);
        for (int r = 0; r < Kit.SIZE; r++) {
            int v = p.cells[r][step];
            if (v == 0) continue;
            float g = Pattern.gain(levels[r]);
            int vel = Pattern.vel(v); // la vélocité de la case
            if (toMidi[r] && k.notes[r] >= 0) {
                midi.noteOn(k.channel, k.notes[r], midiVelocity(vel, g), t);
                midi.noteOff(k.channel, k.notes[r], off);
            }
            if (toAudio[r]) audio.trigger(r, vel / 127f * g, t);
        }
    }

    /** Vélocité MIDI = vélocité × gain du niveau (plafonnée à 127). */
    private static int midiVelocity(int vel, float gain) {
        return Kit.clamp(Math.round(vel * gain), 1, 127);
    }
}
