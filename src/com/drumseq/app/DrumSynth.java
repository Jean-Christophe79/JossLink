package com.drumseq.app;

import java.util.Random;

/**
 * Sons de boîte à rythme générés au démarrage (synthèse, pas d'échantillons).
 * Objectif : son propre et pêchu, chaque instrument bien distinct.
 *  - Kick  : sinus avec chute de hauteur rapide + clic d'attaque, saturé doux
 *  - Snare : deux modes de fût accordés + timbre (bruit 2–9 kHz) court
 *  - Hats  : banc de 6 carrés inharmoniques (anti-aliasés) filtré très haut
 *  - Clap  : 4 impacts serrés + queue courte, bande 1–2,5 kHz
 *  - Crash : spectre métallique dense, plus grave et beaucoup plus long
 *  - Toms  : sinus accordé avec légère chute de hauteur + attaque de peau
 *  - Timbales : fût métallique (modes inharmoniques) brillant et sonnant
 *  - Ride  : synthèse modale plus longue et plus "ping" que la crash
 * Ordre : Kick, Snare, HH Open, HH Closed, Clap, Crash,
 *         Low Tom, Mid Tom, High Tom, Hi Timbale, Lo Timbale, Ride.
 */
final class DrumSynth {

    private final int sr;
    private final Random rnd = new Random(707);

    static float[][] build(int sampleRate) {
        DrumSynth d = new DrumSynth(sampleRate);
        float[][] base = {d.kick(), d.snare(), d.openHat(), d.closedHat(), d.clap(), d.crash(),
                d.tom(95, 0.22), d.tom(140, 0.18), d.tom(200, 0.15),
                d.timbale(430), d.timbale(310), d.ride()};
        // instruments 13–32 (Rim Shot, Cowbell… Wood Block) : sons General MIDI
        String[] extra = {"Rim Shot", "Cowbell", "Tambourine", "Maracas", "Claves", "Open Hi Conga",
                "Bass Drum 1", "Electric Snare", "Snare 3", "Low Floor Tom", "Low-Mid Tom", "Hi-Mid Tom",
                "Crash Cymbal 2", "Chinese Cymbal", "Ride Bell", "Pedal Hi-Hat", "Low Conga", "High Agogo",
                "Hi Bongo", "Hi Wood Block"};
        int[] notes = {37, 56, 54, 70, 75, 63,
                35, 40, 58, 41, 45, 48, 57, 52, 53, 44, 64, 67, 60, 76};
        float[][] out = java.util.Arrays.copyOf(base, base.length + extra.length);
        for (int i = 0; i < extra.length; i++) {
            float[] g = {0};
            float[] x = d.byName(extra[i], notes[i], g);
            if (x == null) x = new float[1];
            float k = (float) Math.pow(10, g[0] / 20.0);
            for (int j = 0; j < x.length; j++) x[j] *= k;
            out[base.length + i] = x;
        }
        return out;
    }

    DrumSynth(int sr) { this.sr = sr; }

    // ------------------------------------------------------------------ sons par nom (TR-626 / GM)

    /**
     * Son synthétisé d'après le nom donné par le fabricant (tableau MIDI de la machine),
     * ou null si on ne sait pas le faire. gainDb[0] reçoit le niveau conseillé.
     */
    float[] byName(String name, int note, float[] gainDb) {
        String n = name.toLowerCase(java.util.Locale.ROOT);
        boolean alt = n.contains(" 1") || n.contains("acoustic") || n.contains("(alt)");
        gainDb[0] = -6;
        if (n.contains("bass drum") || n.contains("kick")) {
            gainDb[0] = 0;
            return alt ? kickVar(38, 0.2, 1.4) : kickVar(50, 0.11, 0.9);
        }
        if (n.contains("rim") || n.contains("side stick")) { gainDb[0] = -6; return rim(); }
        if (n.contains("snare")) {
            gainDb[0] = 2;
            if (n.contains("3")) return snareVar(240, 0.14, 2600, 0.6);   // TR-626 Snare 3 : sèche, aiguë
            if (n.contains("2") || n.contains("electric") || n.contains("(alt)")) return snareVar(200, 0.22, 2000, 1.0);
            return snare();
        }
        if (n.contains("clap")) { gainDb[0] = -12; return clap(); }
        if (n.contains("hi-hat") || n.contains("hihat")) {
            gainDb[0] = -9;
            if (n.contains("open")) return openHat();
            if (n.contains("pedal")) return hatShort(0.008);
            return n.contains("closed") ? closedHat() : hatShort(0.03);
        }
        if (n.contains("tom")) {
            gainDb[0] = -3;
            double f0 = 70 * Math.pow(2, (note - 41) / 14.0);   // 41 ≈ 70 Hz … 50 ≈ 110 Hz… monte avec la note
            if (n.contains("floor")) f0 *= 0.9;
            return tom(f0 * 1.25, n.contains("low") ? 0.22 : n.contains("mid") ? 0.18 : 0.15);
        }
        if (n.contains("china")) { gainDb[0] = -14; return cymbal(260, 9000, 0.55, 1.0, 0.5); }
        if (n.contains("splash")) { gainDb[0] = -14; return cymbal(500, 15000, 0.45, 0.7, 0.3); }
        if (n.contains("crash") || n.equals("cymbal") || n.startsWith("cymbal")) {
            gainDb[0] = -15;
            return alt || n.contains("2") ? cymbal(340, 14000, 1.1, 1.2, 0.35) : crash();
        }
        if (n.contains("cup") || (n.contains("bell") && !n.contains("cowbell"))) { gainDb[0] = -12; return rideBell(); }
        if (n.contains("ride")) { gainDb[0] = -12; return ride(); }
        if (n.contains("tambourine")) { gainDb[0] = -10; return tambourine(); }
        if (n.contains("cowbell")) {
            gainDb[0] = -9;
            return n.contains("low") ? cowbell(0.8) : cowbell(1.0);
        }
        if (n.contains("metal")) { gainDb[0] = -10; return cowbell(1.6); }
        if (n.contains("conga")) {
            gainDb[0] = -4;
            double f0 = n.contains("low") ? 190 : 285;
            return conga(f0, n.contains("mute") ? 0.045 : 0.16);
        }
        if (n.contains("bongo")) { gainDb[0] = -5; return conga(n.contains("low") ? 330 : 430, 0.09); }
        if (n.contains("timbale")) {
            gainDb[0] = -6;
            return timbale(n.contains("lo") ? 310 : 430);
        }
        if (n.contains("agogo")) { gainDb[0] = -9; return agogo(n.contains("low") ? 640 : 900); }
        if (n.contains("shaker") || n.contains("cabasa") || n.contains("maraca")) {
            gainDb[0] = -12;
            return shaker(n.contains("maraca") ? 0.035 : 0.07, n.contains("cabasa") ? 5500 : 7000);
        }
        if (n.contains("clave")) { gainDb[0] = -8; return clave(2500, 0.03); }
        if (n.contains("wood block")) { gainDb[0] = -8; return clave(n.contains("low") ? 800 : 1100, 0.04); }
        if (n.contains("whistle")) { gainDb[0] = -12; return whistle(n.contains("long") ? 0.45 : 0.12); }
        if (n.contains("guiro")) { gainDb[0] = -10; return guiro(n.contains("long") ? 0.35 : 0.15); }
        if (n.contains("cuica")) { gainDb[0] = -8; return cuica(n.contains("open")); }
        if (n.contains("triangle")) { gainDb[0] = -14; return triangle(n.contains("open") ? 1.0 : 0.12); }
        if (n.contains("star chime")) { gainDb[0] = -14; return starChime(); }
        if (n.contains("vibraslap") || n.contains("quijada")) { gainDb[0] = -12; return rattle(); }
        return null;
    }

    private float[] kickVar(double fEnd, double decay, double drive) {
        float[] x = buf(decay * 4);
        double ph = 0;
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            double f = fEnd + 110 * Math.exp(-t / 0.012) + 15 * Math.exp(-t / 0.06);
            ph += 2 * Math.PI * f / sr;
            double amp = Math.exp(-t / decay) * ramp(t, 0.0006);
            x[i] = (float) (Math.tanh(1 + drive * 1.6 * Math.sin(ph) * amp) - Math.tanh(1)) ;
        }
        float[] click = noise(0.006);
        biquad(click, BP, 3000, 0.9);
        for (int i = 0; i < click.length; i++) x[i] += click[i] * 0.5f * (float) Math.exp(-t(i) / 0.001);
        removeDc(x);
        return finish(x, 0.98f);
    }

    private float[] snareVar(double f0, double noiseTau, double hp, double body) {
        float[] x = buf(noiseTau * 3);
        float[] wires = noise(noiseTau * 3);
        biquad(wires, HP, hp, 0.7);
        biquad(wires, LP, 9500, 0.7);
        double p1 = 0, p2 = 0;
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            p1 += 2 * Math.PI * f0 * (1 + 0.25 * Math.exp(-t / 0.006)) / sr;
            p2 += 2 * Math.PI * f0 * 1.75 / sr;
            double b = (Math.sin(p1) * Math.exp(-t / 0.04) + 0.4 * Math.sin(p2) * Math.exp(-t / 0.025)) * body;
            double nz = wires[i] * Math.exp(-t / (noiseTau / 2.5));
            x[i] = (float) Math.tanh(1.6 * (b + nz * 1.4) * ramp(t, 0.0004));
        }
        return finish(x, 0.9f);
    }

    /** Rim shot façon TR : deux résonances brèves (~500 Hz / ~1,7 kHz) + clic. */
    private float[] rim() {
        float[] x = buf(0.06);
        float[] click = noise(0.004);
        biquad(click, HP, 4000, 0.7);
        double a = 0, b = 0;
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            a += 2 * Math.PI * 1700 / sr;
            b += 2 * Math.PI * 480 / sr;
            double s = Math.sin(a) * Math.exp(-t / 0.008) + 0.7 * Math.sin(b) * Math.exp(-t / 0.012);
            if (i < click.length) s += click[i] * 0.6;
            x[i] = (float) Math.tanh(2.2 * s);
        }
        return finish(x, 0.9f);
    }

    private float[] hatShort(double tau) {
        float[] x = hatSource(tau * 7 + 0.02);
        for (int i = 0; i < x.length; i++) x[i] *= (float) (Math.exp(-t(i) / tau) * ramp(t(i), 0.0003));
        return finish(x, 0.6f);
    }

    /** Cymbale modale paramétrable (china, splash, crash 2). */
    private float[] cymbal(double fLo, double fHi, double tauBase, double len, double washTau) {
        float[] x = buf(len);
        float[] modes = new float[x.length];
        for (int k = 0; k < 80; k++) {
            double f = fLo * Math.pow(fHi / fLo, rnd.nextDouble());
            double g = (1 / (1 + Math.pow(fLo * 5 / f, 2))) * (0.5 + rnd.nextDouble());
            addMode(modes, f, g, tauBase * (0.4 + 0.6 * rnd.nextDouble()) * Math.pow(4000 / f, 0.25), 2 * Math.PI * rnd.nextDouble());
        }
        normalize(modes);
        float[] wash = noise(len);
        biquad(wash, HP, fLo * 8, 0.7);
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            x[i] = (float) ((modes[i] * 0.75 + wash[i] * 0.4 * Math.exp(-t / washTau)) * ramp(t, 0.0008)
                    * Math.min(1, (len - t) / 0.15));
        }
        return finish(x, 0.6f);
    }

    private float[] rideBell() {
        float[] x = buf(1.6);
        double[] bf = {1520, 2380, 3950, 5300, 7200};
        double[] ba = {1, 0.8, 0.55, 0.35, 0.2};
        for (int k = 0; k < bf.length; k++) addMode(x, bf[k], ba[k], 0.5 - k * 0.06, 0);
        float[] tick = noise(0.015);
        biquad(tick, BP, 5000, 1.0);
        for (int i = 0; i < tick.length; i++) x[i] += tick[i] * 0.6f * (float) Math.exp(-t(i) / 0.003);
        for (int i = 0; i < x.length; i++) x[i] *= (float) Math.min(1, (1.6 - t(i)) / 0.3);
        return finish(x, 0.6f);
    }

    private float[] tambourine() {
        float[] x = buf(0.35);
        float[] jingle = new float[x.length];
        for (int k = 0; k < 24; k++) {
            addMode(jingle, 4500 + 6000 * rnd.nextDouble(), 0.5 + rnd.nextDouble(), 0.05 + 0.08 * rnd.nextDouble(),
                    2 * Math.PI * rnd.nextDouble());
        }
        normalize(jingle);
        float[] nz = noise(0.35);
        biquad(nz, HP, 6000, 0.7);
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            double e = Math.exp(-t / 0.07) + (t > 0.018 ? 0.5 * Math.exp(-(t - 0.018) / 0.06) : 0);
            x[i] = (float) ((jingle[i] * 0.8 + nz[i] * 0.5) * e * ramp(t, 0.001));
        }
        return finish(x, 0.7f);
    }

    /** Cowbell façon TR : deux carrés à 540 / 800 Hz (×scale) filtrés, attaque sèche + queue. */
    private float[] cowbell(double scale) {
        float[] x = squareBank(0.4, new double[]{540, 800}, scale);
        biquad(x, BP, 900 * scale, 1.4);
        biquad(x, HP, 400 * scale, 0.7);
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            x[i] *= (float) ((0.6 * Math.exp(-t / 0.012) + 0.4 * Math.exp(-t / 0.09)) * ramp(t, 0.0004));
        }
        return finish(x, 0.8f);
    }

    private float[] conga(double f0, double tau) {
        float[] x = buf(Math.max(0.12, tau * 5));
        float[] slap = noise(0.01);
        biquad(slap, BP, 2500, 1.0);
        double p1 = 0, p2 = 0;
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            double f = f0 * (1 + 0.12 * Math.exp(-t / 0.01));
            p1 += 2 * Math.PI * f / sr;
            p2 += 2 * Math.PI * f * 1.6 / sr;
            double s = Math.sin(p1) * Math.exp(-t / tau) + 0.3 * Math.sin(p2) * Math.exp(-t / (tau * 0.5));
            if (i < slap.length) s += slap[i] * 0.4 * Math.exp(-t / 0.002);
            x[i] = (float) (s * ramp(t, 0.0005));
        }
        return finish(x, 0.9f);
    }

    private float[] agogo(double f0) {
        float[] x = buf(0.6);
        double[] r = {1, 2.4, 3.9};
        double[] a = {1, 0.45, 0.2};
        for (int k = 0; k < r.length; k++) addMode(x, f0 * r[k], a[k], 0.18 / (k + 1), 0);
        float[] stick = noise(0.006);
        biquad(stick, HP, 3000, 0.7);
        for (int i = 0; i < stick.length; i++) x[i] += stick[i] * 0.4f;
        return finish(x, 0.8f);
    }

    private float[] shaker(double tau, double fc) {
        float[] x = noise(tau * 5 + 0.03);
        biquad(x, BP, fc, 1.2);
        biquad(x, HP, 3500, 0.7);
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            x[i] *= (float) (Math.min(1, t / 0.012) * Math.exp(-Math.max(0, t - 0.012) / tau));
        }
        return finish(x, 0.7f);
    }

    private float[] clave(double f0, double tau) {
        float[] x = buf(tau * 6);
        addMode(x, f0, 1, tau, 0);
        addMode(x, f0 * 2.7, 0.25, tau * 0.4, 0);
        return finish(x, 0.9f);
    }

    private float[] whistle(double len) {
        float[] x = buf(len);
        double ph = 0;
        float[] breath = noise(len);
        biquad(breath, BP, 2400, 3);
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            ph += 2 * Math.PI * 2400 * (1 + 0.02 * Math.sin(2 * Math.PI * 28 * t)) / sr;
            double env = Math.min(1, t / 0.01) * Math.min(1, (len - t) / 0.03);
            x[i] = (float) ((Math.sin(ph) + breath[i] * 0.3) * env);
        }
        return finish(x, 0.7f);
    }

    private float[] guiro(double len) {
        float[] x = buf(len);
        float[] nz = noise(len);
        biquad(nz, BP, 3200, 1.5);
        double period = 0.012;
        for (int i = 0; i < x.length; i++) {
            double t = t(i), ph = (t % period) / period;
            x[i] = (float) (nz[i] * Math.exp(-ph * 6) * Math.min(1, (len - t) / 0.03));
        }
        return finish(x, 0.7f);
    }

    private float[] cuica(boolean open) {
        double len = open ? 0.3 : 0.12;
        float[] x = buf(len);
        double ph = 0;
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            double f = open ? 420 + 380 * Math.min(1, t / 0.08) : 600 - 150 * t / len;
            ph += 2 * Math.PI * f / sr;
            x[i] = (float) (Math.tanh(1.5 * Math.sin(ph)) * Math.exp(-t / (len / 2.5)) * ramp(t, 0.003));
        }
        return finish(x, 0.8f);
    }

    private float[] triangle(double tau) {
        float[] x = buf(tau * 4 + 0.02);
        double[] r = {1, 2.76, 5.4, 8.9};
        for (int k = 0; k < r.length; k++) addMode(x, 1250 * r[k] * 1.0, 1.0 / (k + 1), tau, 0);
        return finish(x, 0.6f);
    }

    private float[] starChime() {
        float[] x = buf(1.2);
        for (int k = 0; k < 8; k++) {
            float[] b = buf(1.2 - k * 0.07);
            addMode(b, 2600 + k * 380, 1, 0.3, 0);
            int off = (int) (k * 0.07 * sr);
            for (int i = 0; i < b.length && off + i < x.length; i++) x[off + i] += b[i] * (1 - k * 0.08f);
        }
        return finish(x, 0.6f);
    }

    private float[] rattle() {
        float[] x = buf(0.5);
        float[] nz = noise(0.5);
        biquad(nz, BP, 2800, 2);
        for (int i = 0; i < x.length; i++) {
            double t = t(i), ph = (t % 0.025) / 0.025;
            x[i] = (float) (nz[i] * Math.exp(-ph * 8) * Math.exp(-t / 0.15));
        }
        return finish(x, 0.7f);
    }

    private static void removeDc(float[] x) {
        double m = 0, y = 0;
        for (int i = 0; i < x.length; i++) { y = x[i] - m + 0.999 * y; m = x[i]; x[i] = (float) y; }
    }

    // ------------------------------------------------------------------ instruments

    private float[] kick() {
        float[] x = buf(0.45);
        double ph = 0;
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            // hauteur : attaque ~175 Hz qui plonge très vite vers ~44 Hz
            double f = 44 + 120 * Math.exp(-t / 0.010) + 18 * Math.exp(-t / 0.06);
            ph += 2 * Math.PI * f / sr;
            double amp = Math.exp(-t / 0.13) * ramp(t, 0.0006);
            double body = Math.tanh(2.6 * Math.sin(ph) * amp) / Math.tanh(2.6);
            // léger "knock" (harmonique 2, très bref) pour rester audible sur un petit haut-parleur
            double knock = 0.22 * Math.sin(2 * ph) * Math.exp(-t / 0.02);
            x[i] = (float) (body + knock * ramp(t, 0.0006));
        }
        float[] click = noise(0.008);
        biquad(click, BP, 2500, 0.9);
        for (int i = 0; i < click.length; i++) x[i] += click[i] * 0.6f * (float) Math.exp(-t(i) / 0.001);
        return finish(x, 0.98f);
    }

    private float[] snare() {
        float[] x = buf(0.3);
        float[] wires = noise(0.3);
        biquad(wires, HP, 1600, 0.7);
        biquad(wires, LP, 8500, 0.7);
        float[] snap = noise(0.02);
        biquad(snap, BP, 3500, 1.0);
        double p1 = 0, p2 = 0, p3 = 0;
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            // fût : fondamentale ~165 Hz + modes à 285 / 440 Hz, plus long qu'avant = plus de corps
            p1 += 2 * Math.PI * 165 * (1 + 0.3 * Math.exp(-t / 0.007)) / sr;
            p2 += 2 * Math.PI * 285 * (1 + 0.2 * Math.exp(-t / 0.007)) / sr;
            p3 += 2 * Math.PI * 440 / sr;
            double body = (0.9 * Math.sin(p1) * Math.exp(-t / 0.055)
                    + 0.45 * Math.sin(p2) * Math.exp(-t / 0.04)
                    + 0.15 * Math.sin(p3) * Math.exp(-t / 0.02));
            double nz = wires[i] * (0.6 * Math.exp(-t / 0.02) + 0.4 * Math.exp(-t / 0.07));
            double s = body * 1.25 + nz * 1.5;
            if (i < snap.length) s += snap[i] * 0.5 * Math.exp(-t / 0.003);
            x[i] = (float) (Math.tanh(1.7 * s * ramp(t, 0.0004)));
        }
        return finish(x, 0.9f);
    }

    private static final double[] HAT_FREQS = {205.3, 304.4, 369.6, 522.7, 540.0, 800.0};

    /** Source "cymbale" : 6 carrés inharmoniques, filtrés dans les aigus. */
    private float[] hatSource(double len) {
        float[] m = squareBank(len, HAT_FREQS, 1.0);
        biquad(m, HP, 7500, 0.7);
        biquad(m, BP, 10500, 0.8);
        float[] air = noise(len);
        biquad(air, HP, 9000, 0.7);
        for (int i = 0; i < m.length; i++) m[i] = m[i] * 1.6f + air[i] * 0.12f;
        return m;
    }

    private float[] closedHat() {
        float[] x = hatSource(0.09);
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            x[i] *= (float) (Math.exp(-t / 0.013) * ramp(t, 0.0003));
        }
        return finish(x, 0.6f);
    }

    private float[] openHat() {
        float[] x = hatSource(0.5);
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            x[i] *= (float) ((0.35 * Math.exp(-t / 0.01) + 0.65 * Math.exp(-t / 0.12)) * ramp(t, 0.0003));
        }
        return finish(x, 0.55f);
    }

    private float[] clap() {
        float[] n = noise(0.2);
        float[] a = n.clone();
        biquad(a, BP, 1150, 2.0);
        float[] b = n.clone();
        biquad(b, BP, 2300, 2.2);
        double[] hits = {0, 0.0085, 0.017, 0.0255};
        float[] x = new float[n.length];
        for (int i = 0; i < x.length; i++) {
            double t = t(i), e = 0;
            for (double h : hits) if (t >= h) e = Math.max(e, Math.exp(-(t - h) / 0.0022));
            if (t >= 0.0255) e = Math.max(e, 0.85 * Math.exp(-(t - 0.0255) / 0.028));
            x[i] = (float) ((a[i] + 0.45 * b[i]) * e);
        }
        return finish(x, 0.85f);
    }

    /**
     * Crash par synthèse modale : ~90 résonances inharmoniques (comme les modes
     * de vibration d'une vraie cymbale) qui battent entre elles, + souffle
     * filtré + impact de baguette. Durée audible ~1 s.
     */
    private float[] crash() {
        double len = 1.25;
        float[] x = buf(len);
        int n = x.length;
        float[] modes = new float[n];
        for (int k = 0; k < 90; k++) {
            double f = 380 * Math.pow(15000 / 380.0, rnd.nextDouble());
            // creux dans le grave, maximum vers 3–9 kHz, roll-off au-delà de 11 kHz
            double g = (1 / (1 + Math.pow(2600 / f, 2))) * (1 / (1 + Math.pow(f / 11000, 2)));
            g *= 0.5 + rnd.nextDouble();
            double tau = (0.13 + 0.17 * rnd.nextDouble()) * Math.pow(5000 / f, 0.2);
            double d = Math.exp(-1 / (tau * sr));
            double w = 2 * Math.PI * f / sr, c = Math.cos(w), sn = Math.sin(w);
            double ph = 2 * Math.PI * rnd.nextDouble(), re = Math.cos(ph), im = Math.sin(ph);
            double a = g;
            for (int i = 0; i < n && a > g * 1e-4; i++) {
                modes[i] += (float) (im * a);
                double r2 = re * c - im * sn;
                im = re * sn + im * c;
                re = r2;
                a *= d;
            }
        }
        normalize(modes);

        float[] wash = noise(len);
        biquad(wash, HP, 3500, 0.7);
        biquad(wash, LP, 12000, 0.7);
        float[] hit = noise(0.05);
        biquad(hit, BP, 6000, 0.8);

        for (int i = 0; i < n; i++) {
            double t = t(i);
            double s = modes[i] * 0.75
                    + wash[i] * 0.35 * Math.exp(-t / 0.22)
                    + (i < hit.length ? hit[i] * 0.9 * Math.exp(-t / 0.008) : 0);
            x[i] = (float) (s * ramp(t, 0.0008));
        }
        return finish(x, 0.6f);
    }

    /** Tom : fondamentale qui descend légèrement + 2e mode + attaque de peau (bruit filtré). */
    private float[] tom(double f0, double tau) {
        float[] x = buf(tau * 5);
        float[] skin = noise(0.03);
        biquad(skin, BP, f0 * 6, 1.2);
        double p1 = 0, p2 = 0;
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            double f = f0 * (1 + 0.45 * Math.exp(-t / 0.025));
            p1 += 2 * Math.PI * f / sr;
            p2 += 2 * Math.PI * f * 1.52 / sr;
            double s = Math.sin(p1) * Math.exp(-t / tau)
                    + 0.25 * Math.sin(p2) * Math.exp(-t / (tau * 0.35));
            s = Math.tanh(1.6 * s) / Math.tanh(1.6);
            if (i < skin.length) s += skin[i] * 0.5 * Math.exp(-t / 0.004);
            x[i] = (float) (s * ramp(t, 0.0008));
        }
        return finish(x, 0.9f);
    }

    /** Timbale : coque métallique, modes inharmoniques qui sonnent + attaque claquante. */
    private float[] timbale(double f0) {
        float[] x = buf(0.8);
        double[] ratio = {1, 1.59, 2.14, 2.30, 2.92};
        double[] amp = {1, 0.55, 0.35, 0.3, 0.15};
        double[] tau = {0.16, 0.12, 0.09, 0.08, 0.05};
        double[] ph = new double[ratio.length];
        float[] stick = noise(0.02);
        biquad(stick, HP, 3000, 0.7);
        for (int i = 0; i < x.length; i++) {
            double t = t(i);
            double bend = 1 + 0.06 * Math.exp(-t / 0.012);
            double s = 0;
            for (int k = 0; k < ratio.length; k++) {
                ph[k] += 2 * Math.PI * f0 * ratio[k] * bend / sr;
                s += amp[k] * Math.sin(ph[k]) * Math.exp(-t / tau[k]);
            }
            if (i < stick.length) s += stick[i] * 0.8 * Math.exp(-t / 0.003);
            x[i] = (float) (s * ramp(t, 0.0005));
        }
        return finish(x, 0.8f);
    }

    /** Ride : modes métalliques à décroissance lente + "ping" de cloche + attaque de baguette. */
    private float[] ride() {
        double len = 2.2;
        float[] x = buf(len);
        int n = x.length;
        float[] modes = new float[n];
        for (int k = 0; k < 70; k++) {
            double f = 450 * Math.pow(12000 / 450.0, rnd.nextDouble());
            double g = (1 / (1 + Math.pow(2200 / f, 2))) * (1 / (1 + Math.pow(f / 9000, 2)));
            g *= 0.4 + rnd.nextDouble();
            double tau = (0.45 + 0.5 * rnd.nextDouble()) * Math.pow(4000 / f, 0.3);
            addMode(modes, f, g, tau, 2 * Math.PI * rnd.nextDouble());
        }
        normalize(modes);
        float[] bell = new float[n];
        double[] bf = {1520, 2380, 3950, 5300};
        double[] ba = {1, 0.7, 0.5, 0.3};
        for (int k = 0; k < bf.length; k++) addMode(bell, bf[k], ba[k], 0.35, 0);
        normalize(bell);
        float[] tick = noise(0.02);
        biquad(tick, BP, 5000, 1.0);
        for (int i = 0; i < n; i++) {
            double t = t(i);
            double s = modes[i] * 0.55 + bell[i] * 0.35
                    + (i < tick.length ? tick[i] * 0.9 * Math.exp(-t / 0.003) : 0);
            x[i] = (float) (s * ramp(t, 0.0006) * Math.min(1, (len - t) / 0.6)); // fin en fondu
        }
        return finish(x, 0.6f);
    }

    /** Ajoute une sinusoïde amortie (fréquence f, gain g, constante de temps tau). */
    private void addMode(float[] out, double f, double g, double tau, double phase) {
        double d = Math.exp(-1 / (tau * sr));
        double w = 2 * Math.PI * f / sr, c = Math.cos(w), sn = Math.sin(w);
        double re = Math.cos(phase), im = Math.sin(phase), a = g;
        for (int i = 0; i < out.length && a > g * 1e-4; i++) {
            out[i] += (float) (im * a);
            double r2 = re * c - im * sn;
            im = re * sn + im * c;
            re = r2;
            a *= d;
        }
    }

    private static void normalize(float[] x) {
        float m = 0;
        for (float v : x) m = Math.max(m, Math.abs(v));
        if (m > 0) for (int i = 0; i < x.length; i++) x[i] /= m;
    }

    // ------------------------------------------------------------------ briques

    private float[] squareBank(double len, double[] freqs, double scale) {
        float[] x = buf(len);
        double[] ph = new double[freqs.length];
        for (int k = 0; k < ph.length; k++) ph[k] = rnd.nextDouble();
        for (int i = 0; i < x.length; i++) {
            double s = 0;
            for (int k = 0; k < freqs.length; k++) {
                double dt = freqs[k] * scale / sr;
                double p = ph[k];
                double v = p < 0.5 ? 1 : -1;
                v += blep(p, dt);
                double p2 = p + 0.5;
                if (p2 >= 1) p2 -= 1;
                v -= blep(p2, dt);
                s += v;
                p += dt;
                if (p >= 1) p -= 1;
                ph[k] = p;
            }
            x[i] = (float) (s / freqs.length);
        }
        return x;
    }

    /** Correction PolyBLEP : supprime le repliement (aliasing) des ondes carrées. */
    private static double blep(double t, double dt) {
        if (t < dt) {
            t /= dt;
            return t + t - t * t - 1;
        } else if (t > 1 - dt) {
            t = (t - 1) / dt;
            return t * t + t + t + 1;
        }
        return 0;
    }

    private static double ramp(double t, double attack) { return t >= attack ? 1 : t / attack; }

    private float[] buf(double sec) { return new float[(int) (sec * sr)]; }

    private double t(int i) { return (double) i / sr; }

    private float[] noise(double sec) {
        float[] x = buf(sec);
        for (int i = 0; i < x.length; i++) x[i] = rnd.nextFloat() * 2 - 1;
        return x;
    }

    private static final int LP = 0, HP = 1, BP = 2;

    /** Filtre biquad (formules RBJ). */
    private void biquad(float[] x, int type, double fc, double q) {
        fc = Math.min(fc, sr * 0.45);
        double w = 2 * Math.PI * fc / sr, cw = Math.cos(w), alpha = Math.sin(w) / (2 * q);
        double b0, b1, b2;
        if (type == LP) { b0 = (1 - cw) / 2; b1 = 1 - cw; b2 = (1 - cw) / 2; }
        else if (type == HP) { b0 = (1 + cw) / 2; b1 = -(1 + cw); b2 = (1 + cw) / 2; }
        else { b0 = alpha; b1 = 0; b2 = -alpha; }
        double a0 = 1 + alpha, a1 = -2 * cw, a2 = 1 - alpha;
        b0 /= a0; b1 /= a0; b2 /= a0; a1 /= a0; a2 /= a0;
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
        for (int i = 0; i < x.length; i++) {
            double in = x[i];
            double y = b0 * in + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = in; y2 = y1; y1 = y;
            x[i] = (float) y;
        }
    }

    /** Fondu de sortie (évite les clics) + normalisation. */
    private float[] finish(float[] x, float peak) {
        int fade = Math.min(x.length, (int) (0.006 * sr));
        for (int i = 0; i < fade; i++) x[x.length - 1 - i] *= (float) i / fade;
        float m = 0;
        for (float v : x) m = Math.max(m, Math.abs(v));
        if (m > 0) {
            float g = peak / m;
            for (int i = 0; i < x.length; i++) x[i] *= g;
        }
        return x;
    }
}
