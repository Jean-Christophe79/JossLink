package com.drumseq.app;

import java.util.HashMap;
import java.util.Map;

/**
 * Son interne de chaque instrument selon SA note MIDI : si la note est celle prévue par la machine
 * pour cette rangée, on garde le son de base (samples / synthèse) ; sinon on synthétise le son
 * que la machine met sur cette note (Rim Shot, Cowbell, Conga… d'après son tableau MIDI).
 */
final class NoteSounds {
    private final int sr;
    private final float[][] base;
    private final Map<String, float[]> cache = new HashMap<>();
    private DrumSynth synth;

    NoteSounds(int sr, float[][] base) {
        this.sr = sr;
        this.base = base;
    }

    synchronized float[] forRow(String kitName, int row, int note) {
        if (note < 0) return base[row];
        DrumMaps.Machine m = DrumMaps.machine(kitName);
        Map<Integer, String> names = DrumMaps.sounds(m.name);
        if (m.notes[row] == note) return base[row];
        String name = names.get(note);
        if (name == null) return base[row];
        // même son qu'une autre rangée de la machine (ex. 909 : 35 et 36 = Bass Drum) → son de base de celle-ci
        for (int r = 0; r < Kit.SIZE; r++) {
            if (m.notes[r] >= 0 && name.equals(names.get(m.notes[r]))) return base[r];
        }
        String key = name + "#" + note;
        float[] d = cache.get(key);
        if (d == null) {
            if (synth == null) synth = new DrumSynth(sr);
            float[] g = {0};
            d = synth.byName(name, note, g);
            if (d == null) d = base[row];
            else {
                float k = (float) Math.pow(10, g[0] / 20.0);
                for (int i = 0; i < d.length; i++) d[i] *= k;
            }
            cache.put(key, d);
        }
        return d;
    }
}
