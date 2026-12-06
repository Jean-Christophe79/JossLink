package com.drumseq.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Morceau = jusqu'à 16 séquences (chacune une grille de 1 à 64 pas, avec son nom)
 * + un arrangement : la liste ordonnée des séquences à jouer.
 * Les listes sont "copy-on-write" : on peut modifier le morceau pendant la lecture.
 */
public class Song {
    public static final int MAX_SEQ = 32;

    public String name = L.t("Sans titre");
    public volatile int bpm = 120;
    public final List<Pattern> sequences = new CopyOnWriteArrayList<>();
    /** Indices de séquences, dans l'ordre de lecture. */
    public final List<Integer> arrangement = new CopyOnWriteArrayList<>();
    /** Piste audio : sons (fichiers de « Sons ») posés librement sur la timeline, en parallèle des séquences. */
    public final List<AudioClip> clips = new CopyOnWriteArrayList<>();
    /** Niveau de toute la piste audio, en dB (AUDIO_MIN_DB à AUDIO_MAX_DB). */
    public static final int AUDIO_MIN_DB = -40, AUDIO_MAX_DB = 6;
    public volatile int audioLevel;
    /** Instruments du morceau (noms, notes, samples…), enregistrés avec lui. Nouveau morceau : kit d'origine. */
    public Kit kit = Kit.defaults();

    public static final class AudioClip {
        public String file;
        /** Départ, en pas (double-croches) depuis le début du morceau. */
        public volatile int start;
        /** Niveau en dB (0 = tel quel). */
        public volatile int gainDb;

        public AudioClip(String file, int start) { this.file = file; this.start = start; }

        public AudioClip copy() {
            AudioClip c = new AudioClip(file, start);
            c.gainDb = gainDb;
            return c;
        }
    }
    /** Switchs du footswitch affectés à Start et à Stop (null = aucun). */
    public Trigger start, stop;
    /** Footswitch : enchaînement des séquences (Sequencer.LAUNCH_BAR / LAUNCH_SEQ_END / LAUNCH_LEGATO). */
    public int launchMode = Sequencer.LAUNCH_BAR;

    /** Retire ce déclencheur de toutes les fonctions (un switch = une seule fonction). */
    public void clearTrigger(Trigger t) {
        if (t == null) return;
        if (t.same(start)) start = null;
        if (t.same(stop)) stop = null;
        for (Pattern p : sequences) if (t.same(p.trigger)) p.trigger = null;
    }

    public boolean isEmpty() { return sequences.isEmpty(); }

    /** "1.Intro" */
    public String label(int i) {
        return (i + 1) + "." + sequences.get(i).name;
    }

    /** Longueur (en pas) de l'élément n° entry de l'arrangement, 0 si invalide. */
    public int entryLength(int entry) {
        int si = arrangement.get(entry);
        return si >= 0 && si < sequences.size() ? sequences.get(si).length : 0;
    }

    /** Séquence qui suit la n° i en mode session (après ses répétitions), -1 = arrêt ou boucle sans fin. */
    public int followOf(int i) {
        if (i < 0 || i >= sequences.size()) return -1;
        Pattern p = sequences.get(i);
        return p.repeat > 0 && p.follow >= 0 && p.follow < sequences.size() ? p.follow : -1;
    }

    /** Résumé de l'enchaînement d'une séquence : « ∞ », « ×4 → 3 », « ×2 → Stop ». */
    public String followLabel(int i) {
        Pattern p = sequences.get(i);
        if (p.repeat <= 0) return "∞";
        int f = followOf(i);
        return "×" + p.repeat + " → " + (f >= 0 ? String.valueOf(f + 1) : L.t("Stop"));
    }

    public int totalSteps() {
        int n = 0;
        for (int i = 0; i < arrangement.size(); i++) n += entryLength(i);
        return n;
    }

    /** Durée d'un nombre de pas (double-croches) au tempo du morceau, en secondes. */
    public double seconds(double steps) {
        return steps * 15.0 / bpm;
    }

    public static String time(double sec) {
        int s = (int) Math.round(sec);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    /** Supprime une séquence et la retire de l'arrangement (les numéros suivants se décalent). */
    public void removeSequence(int idx) {
        sequences.remove(idx);
        for (Pattern p : sequences) { // enchaînements : la séquence supprimée → boucle sans fin
            if (p.repeat > 0 && p.follow == idx) { p.repeat = 0; p.follow = Pattern.FOLLOW_STOP; }
            else if (p.follow > idx) p.follow--;
        }
        List<Integer> next = new ArrayList<>();
        for (int v : arrangement) {
            if (v == idx) continue;
            next.add(v > idx ? v - 1 : v);
        }
        arrangement.clear();
        arrangement.addAll(next);
    }

    /**
     * Déplace la séquence n° from à la place n° to (les numéros se recalculent tout seuls).
     * L'arrangement suit : chaque bloc continue de jouer la même séquence.
     * Modifs case par case (taille constante) pour ne pas perturber une lecture en cours.
     */
    public void moveSequence(int from, int to) {
        int n = sequences.size();
        if (from < 0 || from >= n || to < 0 || to >= n || from == to) return;
        List<Pattern> order = new ArrayList<>(sequences);
        Pattern moved = order.remove(from);
        order.add(to, moved);
        int[] map = new int[n]; // ancien indice -> nouvel indice
        for (int i = 0; i < n; i++) map[i] = order.indexOf(sequences.get(i));
        for (int i = 0; i < n; i++) sequences.set(i, order.get(i));
        for (Pattern p : sequences) if (p.follow >= 0 && p.follow < n) p.follow = map[p.follow];
        for (int i = 0; i < arrangement.size(); i++) {
            int v = arrangement.get(i);
            if (v >= 0 && v < n) arrangement.set(i, map[v]);
        }
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("bpm", bpm);
        JSONArray seqs = new JSONArray();
        for (Pattern p : sequences) seqs.put(p.toJson());
        o.put("sequences", seqs);
        JSONArray arr = new JSONArray();
        for (int v : arrangement) arr.put(v);
        o.put("arrangement", arr);
        if (audioLevel != 0) o.put("audioLevel", audioLevel);
        if (!clips.isEmpty()) {
            JSONArray au = new JSONArray();
            for (AudioClip c : clips) {
                JSONObject co = new JSONObject();
                co.put("file", c.file);
                co.put("start", c.start);
                co.put("gainDb", c.gainDb);
                au.put(co);
            }
            o.put("audio", au);
        }
        if (start != null) o.put("start", start.toJson());
        if (stop != null) o.put("stop", stop.toJson());
        o.put("launchMode", launchMode);
        if (kit != null) o.put("kit", kit.toJson());
        return o;
    }

    public static Song fromJson(JSONObject o) {
        Song s = new Song();
        s.name = o.optString("name", s.name);
        s.bpm = Kit.clamp(o.optInt("bpm", s.bpm), Sequencer.MIN_BPM, Sequencer.MAX_BPM);
        s.start = Trigger.fromJson(o.optJSONObject("start"));
        if (s.start == null) s.start = Trigger.fromJson(o.optJSONObject("playStop")); // ancien réglage Play/Stop
        s.stop = Trigger.fromJson(o.optJSONObject("stop"));
        JSONObject ko = o.optJSONObject("kit");
        s.kit = ko != null ? Kit.fromJson(ko) : null; // null : fichier d'avant les kits par morceau
        s.launchMode = Kit.clamp(o.optInt("launchMode",
                o.optBoolean("launchAtBar", true) ? Sequencer.LAUNCH_BAR : Sequencer.LAUNCH_SEQ_END), 0, 2);
        JSONArray seqs = o.optJSONArray("sequences");
        if (seqs != null) {
            for (int i = 0; i < seqs.length() && i < MAX_SEQ; i++) {
                JSONObject po = seqs.optJSONObject(i);
                if (po != null) s.sequences.add(Pattern.fromJson(po));
            }
        }
        JSONArray arr = o.optJSONArray("arrangement");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                int v = arr.optInt(i, -1);
                if (v >= 0 && v < s.sequences.size()) s.arrangement.add(v);
            }
        }
        s.audioLevel = Kit.clamp(o.optInt("audioLevel", 0), AUDIO_MIN_DB, AUDIO_MAX_DB);
        JSONArray au = o.optJSONArray("audio");
        if (au != null) {
            for (int i = 0; i < au.length(); i++) {
                JSONObject co = au.optJSONObject(i);
                if (co == null || co.optString("file", "").isEmpty()) continue;
                AudioClip c = new AudioClip(co.optString("file"), Math.max(0, co.optInt("start", 0)));
                c.gainDb = Kit.clamp(co.optInt("gainDb", 0), -40, 12);
                s.clips.add(c);
            }
        }
        return s;
    }
}
