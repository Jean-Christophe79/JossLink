package com.drumseq.app;

import android.content.res.AssetManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Sons internes à partir des samples embarqués (assets/samples/*.wav, PCM 16 bits).
 * Chaque son est remis à la fréquence de la sortie audio et normalisé.
 * Si un fichier manque ou est illisible, on garde le son synthétisé correspondant.
 */
final class SampleBank {
    /** Même ordre que Kit : Kick, Snare, HH Open, HH Closed, Clap, Crash. */
    static final String[] FILES = {"kick", "snare", "hh_open", "hh_closed", "clap", "crash",
            "low_tom", "mid_tom", "high_tom", "hi_timbale", "lo_timbale", "ride",
            "rim", "cowbell", "tambourine", "shaker", "claves", "conga",
            "kick2", "snare2", "snare3", "low_tom2", "mid_tom2", "high_tom2", "crash2", "china",
            "ride_bell", "pedal_hh", "low_conga", "agogo", "bongo", "wood_block"}; // à partir de « rim » : synthétisés
    /** Gain appliqué après normalisation, en dB (Snare +3, HH -9, Clap -12, Crash -15). */
    static final float[] GAIN_DB = {0, 3, -9, -9, -12, -15,
            -3, -3, -3, -6, -6, -12,
            0, 0, 0, 0, 0, 0,
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}; // à partir de « rim » : niveau déjà réglé par DrumSynth.byName

    private SampleBank() { }

    static float[][] load(AssetManager am, int sr) {
        float[][] out = new float[FILES.length][];
        float[][] synth = null;
        for (int i = 0; i < FILES.length; i++) {
            try {
                out[i] = readWav(am, "samples/" + FILES[i] + ".wav", sr);

            } catch (Exception e) {
                android.util.Log.w("DrumSeq", "sample " + FILES[i] + " illisible", e);
                out[i] = null;
            }
            android.util.Log.i("DrumSeq", "sample " + FILES[i] + (out[i] != null
                    ? " chargé, " + out[i].length + " éch., gain " + GAIN_DB[i] + " dB"
                    : " absent -> son synthétisé"));
            if (out[i] == null || out[i].length == 0) {
                if (synth == null) synth = DrumSynth.build(sr);
                out[i] = synth[i];
            }
            float g = (float) Math.pow(10, GAIN_DB[i] / 20.0);
            for (int k = 0; k < out[i].length; k++) out[i][k] *= g;
        }
        return out;
    }

    private static float[] readWav(AssetManager am, String path, int sr) throws IOException {
        byte[] b;
        try (InputStream in = am.open(path)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            b = bo.toByteArray();
        }
        if (b.length < 12 || !tag(b, 0, "RIFF") || !tag(b, 8, "WAVE")) return null;
        int channels = 1, rate = 0, bits = 0, dataOff = -1, dataLen = 0;
        int p = 12;
        while (p + 8 <= b.length) {
            int len = le32(b, p + 4);
            if (tag(b, p, "fmt ")) {
                channels = le16(b, p + 10);
                rate = le32(b, p + 12);
                bits = le16(b, p + 22);
            } else if (tag(b, p, "data")) {
                dataOff = p + 8;
                dataLen = Math.min(len, b.length - dataOff);
                break;
            }
            p += 8 + len + (len & 1);
        }
        if (dataOff < 0 || bits != 16 || channels < 1 || rate <= 0) return null;
        int frames = dataLen / (2 * channels);
        float[] x = new float[frames];
        for (int f = 0; f < frames; f++) {
            float s = 0;
            for (int c = 0; c < channels; c++) {
                int o = dataOff + (f * channels + c) * 2;
                s += (short) ((b[o] & 0xFF) | (b[o + 1] << 8)) / 32768f;
            }
            x[f] = s / channels;
        }
        if (rate != sr) x = resample(x, rate, sr);
        // normalisation + micro fondu de fin (évite les clics)
        float m = 0;
        for (float v : x) m = Math.max(m, Math.abs(v));
        if (m > 0) for (int i = 0; i < x.length; i++) x[i] *= 0.95f / m;
        int fade = Math.min(x.length, sr / 500);
        for (int i = 0; i < fade; i++) x[x.length - 1 - i] *= i / (float) fade;
        return x;
    }

    /** Rééchantillonnage linéaire (les samples sont livrés en 48 kHz, la plupart des sorties aussi). */
    private static float[] resample(float[] x, int from, int to) {
        int n = (int) ((long) x.length * to / from);
        float[] y = new float[n];
        double step = from / (double) to;
        for (int i = 0; i < n; i++) {
            double pos = i * step;
            int k = (int) pos;
            float fr = (float) (pos - k);
            float a = x[Math.min(k, x.length - 1)], c = x[Math.min(k + 1, x.length - 1)];
            y[i] = a + (c - a) * fr;
        }
        return y;
    }

    private static boolean tag(byte[] b, int o, String t) {
        if (o + 4 > b.length) return false;
        for (int i = 0; i < 4; i++) if (b[o + i] != t.charAt(i)) return false;
        return true;
    }

    private static int le16(byte[] b, int o) { return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8; }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }
}
