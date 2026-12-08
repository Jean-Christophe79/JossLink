package com.drumseq.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Pattern 6 instruments x 1 à 64 pas (16 / 32 / 64 en mode pattern, libre pour une séquence).
 * Les 64 pas sont toujours en mémoire : passer de 64 à 16 n'efface rien.
 * Valeur d'une case : 0 = vide, sinon la vélocité de la note (1 à 127).
 * Format fichier lisible : une chaîne par instrument, '.' / 'x', plus « velocity » : pour chaque
 * instrument, les vélocités de ses notes dans l'ordre (seulement si l'une d'elles n'est pas 100).
 */
public class Pattern {
    public static final int PAGE = 16;
    public static final int MAX_STEPS = 64;
    public static final int ROWS = Kit.SIZE;
    /** Vélocité par défaut d'une note (et des 'x' des anciens fichiers ; 'X' = accent → 127). */
    public static final int DEFAULT_VEL = 100;

    /** Vélocité valide (1 à 127). */
    public static int vel(int v) { return Kit.clamp(v, 1, 127); }

    public String name = L.t("Sans titre");
    public volatile int bpm = 120;
    /** Nombre de pas joués : 16, 32 ou 64. */
    public volatile int length = 16;
    public final int[][] cells = new int[ROWS][MAX_STEPS];
    public static final int LEVEL_MIN_DB = -20;
    public static final int LEVEL_MAX_DB = 6;
    /** Niveau de chaque instrument en dB, de -20 à +6 (0 = niveau d'origine). */
    public final int[] levels = new int[ROWS];
    /** Switch du footswitch qui lance cette séquence (mode morceau), ou null. Non copié par copy(). */
    public Trigger trigger;
    /**
     * Instruments du pattern (noms, notes, samples…), enregistrés avec lui.
     * null pour une séquence de morceau (le morceau a son propre kit) ou un fichier d'avant cette version.
     * Non copié par copy().
     */
    public Kit kit;

    /**
     * Enchaînement automatique (comme les « follow actions » d'Ableton), quand la séquence est lancée
     * en mode session : repeat = 0 → en boucle sans fin ; sinon jouée repeat fois, puis follow
     * (n° de la séquence suivante, ou FOLLOW_STOP = arrêt).
     */
    public static final int FOLLOW_STOP = -1, MAX_REPEAT = 99;
    public int repeat;
    public int follow = FOLLOW_STOP;

    /** Gain linéaire correspondant à un niveau en dB. */
    public static float gain(int db) { return (float) Math.pow(10, db / 20.0); }

    /** Nombre de pages de 16 pas (la dernière peut être incomplète, ex. 20 pas = 2 pages). */
    public int pages() { return (length + PAGE - 1) / PAGE; }

    /** 16 → 32 → 64 → 16 */
    public static int nextLength(int len) {
        return len == 16 ? 32 : (len == 32 ? 64 : 16);
    }

    public Pattern copy() {
        Pattern p = new Pattern();
        p.name = name;
        p.bpm = bpm;
        p.length = length;
        p.repeat = repeat;
        p.follow = follow;
        System.arraycopy(levels, 0, p.levels, 0, ROWS);
        for (int r = 0; r < ROWS; r++) System.arraycopy(cells[r], 0, p.cells[r], 0, MAX_STEPS);
        return p;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("bpm", bpm);
        o.put("length", length);
        JSONArray lv = new JSONArray();
        for (int l : levels) lv.put(l);
        o.put("levelsDb", lv);
        // lignes écrites : jusqu'à la dernière utilisée (au moins 18, comme avant) — fichiers plus légers
        int used = Math.min(ROWS, 18);
        for (int r = ROWS - 1; r >= used; r--) {
            boolean any = false;
            for (int s = 0; s < MAX_STEPS && !any; s++) any = cells[r][s] > 0;
            if (any) { used = r + 1; break; }
        }
        JSONArray rows = new JSONArray();
        for (int r = 0; r < used; r++) {
            StringBuilder sb = new StringBuilder(MAX_STEPS);
            for (int s = 0; s < MAX_STEPS; s++) sb.append(cells[r][s] > 0 ? 'x' : '.');
            rows.put(sb.toString());
        }
        o.put("steps", rows);
        boolean custom = false;
        for (int r = 0; r < used && !custom; r++) for (int s = 0; s < MAX_STEPS; s++) {
            if (cells[r][s] > 0 && cells[r][s] != DEFAULT_VEL) { custom = true; break; }
        }
        if (custom) {
            JSONArray vel = new JSONArray();
            for (int r = 0; r < used; r++) {
                JSONArray vr = new JSONArray();
                for (int s = 0; s < MAX_STEPS; s++) if (cells[r][s] > 0) vr.put(cells[r][s]);
                vel.put(vr);
            }
            o.put("velocity", vel);
        }
        if (trigger != null) o.put("trigger", trigger.toJson());
        if (repeat > 0) {
            o.put("repeat", repeat);
            o.put("follow", follow);
        }
        if (kit != null) o.put("kit", kit.toJson());
        return o;
    }

    public static Pattern fromJson(JSONObject o) {
        Pattern p = new Pattern();
        p.name = o.optString("name", p.name);
        p.trigger = Trigger.fromJson(o.optJSONObject("trigger"));
        JSONObject ko = o.optJSONObject("kit");
        if (ko != null) p.kit = Kit.fromJson(ko);
        p.bpm = Kit.clamp(o.optInt("bpm", p.bpm), Sequencer.MIN_BPM, Sequencer.MAX_BPM);
        p.length = Kit.clamp(o.optInt("length", 16), 1, MAX_STEPS);
        p.repeat = Kit.clamp(o.optInt("repeat", 0), 0, MAX_REPEAT);
        p.follow = Math.max(FOLLOW_STOP, o.optInt("follow", FOLLOW_STOP));
        JSONArray db = o.optJSONArray("levelsDb");
        JSONArray pct = o.optJSONArray("levels"); // anciens fichiers : niveaux en %
        for (int i = 0; i < ROWS; i++) {
            int v = 0;
            if (db != null && i < db.length()) {
                v = db.optInt(i, 0);
            } else if (pct != null && i < pct.length()) {
                int pc = pct.optInt(i, 100);
                v = pc <= 0 ? LEVEL_MIN_DB : (int) Math.round(20 * Math.log10(pc / 100.0));
            }
            p.levels[i] = Kit.clamp(v, LEVEL_MIN_DB, LEVEL_MAX_DB);
        }
        JSONArray rows = o.optJSONArray("steps");
        JSONArray vel = o.optJSONArray("velocity");
        if (rows != null) {
            for (int r = 0; r < ROWS && r < rows.length(); r++) {
                String line = rows.optString(r, "");
                JSONArray vr = vel != null ? vel.optJSONArray(r) : null;
                int k = 0;
                for (int s = 0; s < MAX_STEPS && s < line.length(); s++) {
                    char c = line.charAt(s);
                    if (c != 'x' && c != 'X') continue;
                    int v = c == 'X' ? 127 : DEFAULT_VEL;
                    if (vr != null && k < vr.length()) v = vr.optInt(k, v);
                    k++;
                    p.cells[r][s] = vel(v);
                }
            }
        }
        return p;
    }
}
