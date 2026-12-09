package com.drumseq.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Affectation des instruments : nom affiché + note MIDI, canal, vélocités.
 * Un "kit" peut être enregistré / rappelé pour changer de boîte à rythme.
 */
public class Kit {
    public static final int SIZE = 32;

    public String name = "Roland TR-626";
    /** Canal MIDI 1..16 (les boîtes à rythme sont en général sur le canal 10). */
    public int channel = 10;
    /** Vélocité des notes ajoutées dans la grille (1 à 127). */
    public int velocity = 100;
    public String[] names = {"Kick", "Snare", "HH Open", "HH Closed", "Clap", "Crash",
            "Low Tom", "Mid Tom", "High Tom", "Hi Timbale", "Lo Timbale", "Ride",
            "Rim Shot", "Cowbell", "Tambourine", "Shaker", "Claves", "Conga",
            "Kick 2", "Snare 2", "Snare 3", "Low Tom 2", "Mid Tom 2", "High Tom 2", "Crash 2", "China",
            "Ride Bell", "Pedal HH", "Low Conga", "Agogo", "Bongo", "Wood Block"};
    /** Notes MIDI (-1 = pas de note). Préréglages par machine : voir DrumMaps. */
    public int[] notes = {36, 38, 46, 42, 39, 49,
            45, 47, 50, 65, 66, 51,
            37, 56, 54, 69, 75, 63,
            35, 40, 58, 41, 45, 48, -1, 52, 53, -1, 64, 67, -1, -1};
    /** Sample de l'utilisateur (nom dans « Sons »), null = boîte à rythme / son interne. */
    public String[] samples = new String[SIZE];
    /** Instrument samplé : true = joué par la boîte à rythme (MIDI) si une sortie MIDI est branchée. */
    public boolean[] sampleMidi = new boolean[SIZE];

    public boolean hasSample(int i) { return samples[i] != null && !samples[i].isEmpty(); }

    public static Kit defaults() {
        return new Kit();
    }

    public Kit copy() {
        Kit k = new Kit();
        k.name = name;
        k.channel = channel;
        k.velocity = velocity;
        k.names = names.clone();
        k.notes = notes.clone();
        k.samples = samples.clone();
        k.sampleMidi = sampleMidi.clone();
        return k;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("channel", channel);
        o.put("velocity", velocity);
        JSONArray arr = new JSONArray();
        for (int i = 0; i < SIZE; i++) {
            JSONObject ins = new JSONObject();
            ins.put("name", names[i]);
            ins.put("note", notes[i]);
            if (hasSample(i)) {
                ins.put("sample", samples[i]);
                ins.put("sampleMidi", sampleMidi[i]);
            }
            arr.put(ins);
        }
        o.put("instruments", arr);
        return o;
    }

    public static Kit fromJson(JSONObject o) {
        Kit k = new Kit();
        k.name = o.optString("name", k.name);
        k.channel = clamp(o.optInt("channel", k.channel), 1, 16);
        k.velocity = clamp(o.optInt("velocity", k.velocity), 1, 127);
        JSONArray arr = o.optJSONArray("instruments");
        if (arr != null) {
            for (int i = 0; i < SIZE && i < arr.length(); i++) {
                JSONObject ins = arr.optJSONObject(i);
                if (ins == null) continue;
                k.names[i] = ins.optString("name", k.names[i]);
                k.notes[i] = clamp(ins.optInt("note", k.notes[i]), -1, 127);
                String smp = ins.optString("sample", "");
                k.samples[i] = smp.isEmpty() ? null : smp;
                k.sampleMidi[i] = ins.optBoolean("sampleMidi", false);
            }
            if (arr.length() < SIZE) {
                // kit d'une version à 12 ou 18 instruments : les suivants viennent du préréglage de la machine
                Kit m = DrumMaps.machine(k.name).toKit();
                for (int i = arr.length(); i < SIZE; i++) {
                    k.names[i] = m.names[i];
                    k.notes[i] = m.notes[i];
                }
            }
        }
        return k;
    }

    /**
     * Recopie dans « t » ce qui a changé entre « a » (avant) et « b » (après) : canal, vélocité, machine,
     * et pour chaque ligne le nom, la note, le son et son routage. Le reste de « t » ne bouge pas.
     * Renvoie le nombre de réglages changés.
     */
    public static int carry(Kit a, Kit b, Kit t) {
        int n = 0;
        if (a.channel != b.channel) { t.channel = b.channel; n++; }
        if (a.velocity != b.velocity) { t.velocity = b.velocity; n++; }
        if (!a.name.equals(b.name)) { t.name = b.name; n++; }
        for (int i = 0; i < SIZE; i++) {
            if (!a.names[i].equals(b.names[i])) { t.names[i] = b.names[i]; n++; }
            if (a.notes[i] != b.notes[i]) { t.notes[i] = b.notes[i]; n++; }
            if (a.hasSample(i) != b.hasSample(i) || (a.hasSample(i) && !a.samples[i].equals(b.samples[i]))) {
                t.samples[i] = b.samples[i]; n++;
            }
            if (a.sampleMidi[i] != b.sampleMidi[i]) { t.sampleMidi[i] = b.sampleMidi[i]; n++; }
        }
        return n;
    }

    static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static final String[] NOTE_NAMES =
            {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};

    /** Convention des noms de note : false = Roland (60 = C4), true = Ableton (60 = C3, 36 = C1). */
    public static volatile boolean abletonNames;

    /** Nom de note selon la convention choisie dans Config. */
    public static String noteName(int n) {
        if (n < 0 || n > 127) return "—";
        return NOTE_NAMES[n % 12] + (n / 12 - (abletonNames ? 2 : 1));
    }
}
