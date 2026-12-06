package com.drumseq.app;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.os.Build;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;

/**
 * Moteur audio interne : mixe les samples (SampleBank, secours : DrumSynth) sur la sortie audio
 * active (haut-parleur, casque, Bluetooth… Android choisit tout seul).
 *
 * Les déclenchements sont horodatés (System.nanoTime) et convertis en
 * position d'échantillon grâce à AudioTrack.getTimestamp() : le tempo est
 * précis à l'échantillon près, même en Bluetooth (où la latence est grande).
 */
public class AudioEngine {

    private static final int BLOCK = 256;
    private static final int VOICES = 24, CLIP_VOICES = 8;
    /** Groupe "hi-hat" : le charley fermé coupe le charley ouvert (comme sur une vraie TR). */
    private static final int ROW_OHH = 2, ROW_CHH = 3;

    private static final class Event {
        final int row; final float gain; final long t; final float[] data;
        final short[] pcm; // son stéréo de l'utilisateur (sinon data, mono)
        final boolean clip;
        final int offset; // images à sauter au début (piste audio lancée en retard)
        Event(int row, float gain, long t, float[] data, short[] pcm, boolean clip, int offset) {
            this.row = row; this.gain = gain; this.t = t; this.data = data; this.pcm = pcm;
            this.clip = clip; this.offset = offset;
        }
    }

    private static final class Voice {
        float[] data;   // mono
        short[] pcm;    // ou stéréo entrelacé
        int pos, delay, row;
        float gain;
        boolean choke;

        boolean active() { return data != null || pcm != null; }

        void off() { data = null; pcm = null; }
    }

    private final int sr;
    private final float[][] samples;
    private final NoteSounds noteSounds;
    /** Son joué par chaque rangée (dépend de la note réglée dans le kit). */
    private volatile float[][] rowSounds;
    /** Sample de l'utilisateur affecté à chaque rangée (null = son interne). */
    private final Sound[] rowSamples = new Sound[Kit.SIZE];
    private final ArrayList<Event> pending = new ArrayList<>();
    private final Voice[] voices = new Voice[VOICES];
    private final Voice[] clipVoices = new Voice[CLIP_VOICES];
    private volatile boolean killClips;
    /** Niveau de la piste audio (réglable en direct). */
    private volatile float clipMaster = 1f;

    public void setClipMaster(float g) { clipMaster = g; }

    private AudioTrack track;
    private Thread thread;
    private volatile boolean running;
    private volatile long latencyNs = 100_000_000L;
    private long framesWritten;

    public AudioEngine(android.content.Context ctx) {
        int rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC);
        sr = rate > 0 ? rate : 48000;
        samples = SampleBank.load(ctx.getAssets(), sr);
        noteSounds = new NoteSounds(sr, samples);
        rowSounds = samples.clone();
        for (int i = 0; i < VOICES; i++) voices[i] = new Voice();
        for (int i = 0; i < CLIP_VOICES; i++) clipVoices[i] = new Voice();
    }

    public int sampleRate() { return sr; }

    /** Sample de l'utilisateur pour une rangée (null = son interne). */
    public void setRowSample(int row, Sound s) {
        if (row >= 0 && row < rowSamples.length) rowSamples[row] = s;
    }

    /** Lance un son de piste audio à l'instant t (offset : images déjà « passées »). */
    public void playClip(Sound s, float gain, long t, int offset) {
        if (!running || s == null || gain <= 0 || offset >= s.frames) return;
        synchronized (pending) {
            pending.add(new Event(-1, gain, t, null, s.pcm, true, Math.max(0, offset)));
        }
    }

    /** Coupe les pistes audio (Stop). */
    public void stopClips() {
        synchronized (pending) {
            Iterator<Event> it = pending.iterator();
            while (it.hasNext()) if (it.next().clip) it.remove();
        }
        killClips = true;
    }

    public boolean isRunning() { return running; }

    /** Latence de sortie mesurée (du calcul au haut-parleur). */
    public long latencyNs() { return latencyNs; }

    public synchronized void start() {
        if (running) return;
        try {
            int minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack.Builder b = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(sr)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build())
                    .setBufferSizeInBytes(Math.max(minBuf, BLOCK * 4 * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM);
            if (Build.VERSION.SDK_INT >= 26) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            track = b.build();
            track.play();
        } catch (Exception e) {
            track = null;
            return;
        }
        framesWritten = 0;
        running = true;
        thread = new Thread(this::loop, "audio");
        thread.start();
    }

    public synchronized void stop() {
        if (!running) return;
        running = false;
        try { thread.join(500); } catch (InterruptedException ignored) { }
        thread = null;
        try {
            track.stop();
        } catch (Exception ignored) {
        }
        track.release();
        track = null;
        flush();
        stopClips();
    }

    /** Le kit a changé : chaque rangée prend le son de sa note (calculé en arrière-plan). */
    public void setKit(Kit k) {
        final String name = k.name;
        final int[] notes = k.notes.clone();
        new Thread(() -> {
            float[][] r = new float[Kit.SIZE][];
            for (int i = 0; i < r.length; i++) r[i] = noteSounds.forRow(name, i, notes[i]);
            rowSounds = r;
        }, "notesounds").start();
    }

    /** Programme un son pour l'instant t (horloge System.nanoTime). */
    public void trigger(int row, float gain, long t) {
        if (row < 0 || row >= samples.length) return;
        Sound smp = rowSamples[row];
        if (smp != null) triggerPcm(row, smp.pcm, gain, t);
        else trigger(row, rowSounds[row], gain, t);
    }

    /** Pré-écoute d'une rangée avec une note donnée (réglages en cours dans Config). */
    public void preview(String kitName, int row, int note, float gain) {
        if (row < 0 || row >= samples.length) return;
        trigger(row, noteSounds.forRow(kitName, row, note), gain, System.nanoTime());
    }

    /** Pré-écoute d'un son de l'utilisateur. */
    public void preview(Sound s, float gain) {
        if (s != null) triggerPcm(-1, s.pcm, gain, System.nanoTime());
    }

    private void trigger(int row, float[] data, float gain, long t) {
        if (!running || data == null || gain <= 0) return;
        synchronized (pending) {
            pending.add(new Event(row, gain, t, data, null, false, 0));
        }
    }

    private void triggerPcm(int row, short[] pcm, float gain, long t) {
        if (!running || pcm == null || gain <= 0) return;
        synchronized (pending) {
            pending.add(new Event(row, gain, t, null, pcm, false, 0));
        }
    }

    /** Annule les sons programmés qui n'ont pas encore commencé (sauf les pistes audio : voir stopClips). */
    public void flush() {
        synchronized (pending) {
            Iterator<Event> it = pending.iterator();
            while (it.hasNext()) if (!it.next().clip) it.remove();
        }
    }

    // ------------------------------------------------------------------ rendu

    private void loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        short[] out = new short[BLOCK * 2];
        float[] mixL = new float[BLOCK], mixR = new float[BLOCK];
        AudioTimestamp ts = new AudioTimestamp();
        boolean haveTs = false;
        long refFrame = 0, refNano = 0;
        int blockCount = 0;
        AudioTrack tr = track;

        while (running) {
            long now = System.nanoTime();
            // correspondance "numéro d'échantillon ↔ heure de sortie"
            if (!haveTs || (blockCount & 7) == 0) {
                if (tr.getTimestamp(ts)) {
                    refFrame = ts.framePosition;
                    refNano = ts.nanoTime;
                    haveTs = true;
                }
            }
            if (!haveTs) {
                refFrame = tr.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                refNano = now;
            }
            blockCount++;
            long f0 = framesWritten;
            latencyNs = Math.max(0, (long) ((f0 - refFrame) * 1e9 / sr) + refNano - now);

            synchronized (pending) {
                Iterator<Event> it = pending.iterator();
                while (it.hasNext()) {
                    Event e = it.next();
                    long f = refFrame + (long) ((e.t - refNano) * (double) sr / 1e9);
                    if (f < f0 + BLOCK) {
                        int delay = (int) Math.max(0, f - f0);
                        if (e.clip) {
                            // départ en retard (ex. lecture lancée après coup) : on saute ce qui est déjà passé
                            int late = (int) Math.max(0, f0 - f);
                            startClip(e.pcm, e.gain, delay, e.offset + late);
                        } else {
                            startVoice(e.row, e.data, e.pcm, e.gain, delay);
                        }
                        it.remove();
                    }
                }
            }
            if (killClips) {
                killClips = false;
                for (Voice v : clipVoices) v.off();
            }

            Arrays.fill(mixL, 0f);
            Arrays.fill(mixR, 0f);
            for (Voice v : voices) if (v.active()) render(v, mixL, mixR, 1f);
            float cm = clipMaster;
            for (Voice v : clipVoices) if (v.active()) render(v, mixL, mixR, cm);
            for (int i = 0; i < BLOCK; i++) {
                // saturation douce : pas d'écrêtage dur quand plusieurs sons s'empilent
                out[2 * i] = (short) (Math.tanh(mixL[i] * 0.85f) * 32767);
                out[2 * i + 1] = (short) (Math.tanh(mixR[i] * 0.85f) * 32767);
            }
            int w = tr.write(out, 0, BLOCK * 2);
            if (w < 0) break;
            framesWritten += BLOCK;
        }
    }

    private void startClip(short[] pcm, float gain, int delay, int offset) {
        Voice target = null;
        for (Voice v : clipVoices) if (!v.active()) { target = v; break; }
        if (target == null) return; // 8 pistes audio en même temps au maximum
        target.data = null;
        target.pcm = pcm;
        target.row = -1;
        target.pos = offset * 2;
        target.delay = delay;
        target.gain = gain;
        target.choke = false;
    }

    private void startVoice(int row, float[] data, short[] pcm, float gain, int delay) {
        if (row == ROW_OHH || row == ROW_CHH) {
            for (Voice v : voices) {
                if (v.active() && (v.row == ROW_OHH || v.row == ROW_CHH) && v.delay == 0) v.choke = true;
            }
        }
        Voice target = null;
        for (Voice v : voices) if (!v.active()) { target = v; break; }
        if (target == null) {
            target = voices[0];
            for (Voice v : voices) if (v.pos > target.pos) target = v;
        }
        target.data = data;
        target.pcm = pcm;
        target.row = row;
        target.pos = 0;
        target.delay = delay;
        target.gain = gain;
        target.choke = false;
    }

    private static final float S16 = 1f / 32768f;

    private static void render(Voice v, float[] mixL, float[] mixR, float master) {
        float[] d = v.data;
        short[] p = v.pcm;
        for (int i = 0; i < BLOCK; i++) {
            if (v.delay > 0) { v.delay--; continue; }
            if (d != null) {
                if (v.pos >= d.length) { v.off(); return; }
                float x = d[v.pos++] * v.gain * master;
                mixL[i] += x;
                mixR[i] += x;
            } else {
                if (v.pos + 1 >= p.length) { v.off(); return; }
                float g = S16 * v.gain * master;
                mixL[i] += p[v.pos++] * g;
                mixR[i] += p[v.pos++] * g;
            }
            if (v.choke) {
                v.gain *= 0.995f;
                if (v.gain < 0.0005f) { v.off(); return; }
            }
        }
    }
}
