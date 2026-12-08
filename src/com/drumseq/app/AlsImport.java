package com.drumseq.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Conversion d'une piste MIDI d'un projet Ableton en séquences JossLink.
 *  - mode CLIPS : chaque clip (arrangement puis session) devient une séquence ;
 *  - mode SONG : la timeline de l'arrangement est découpée en blocs enchaînés comme dans Ableton :
 *    PARTS = une partie par clip, réduite à sa plus petite boucle (16 / 32 / 48 / 64 pas) ;
 *    EXACT = le découpage qui demande le moins de séquences différentes, sans changer une note ;
 *    SIMPLE = idem, en fusionnant aussi les variantes presque identiques (1 ou 2 coups d'écart).
 * Grille : double-croches (4 pas par temps), mesures en 4/4.
 */
final class AlsImport {
    static final class Result {
        final List<Pattern> sequences = new ArrayList<>();
        final List<Integer> arrangement = new ArrayList<>();
        /** note → nombre de coups non attribués. */
        final Map<Integer, Integer> ignored = new TreeMap<>();
        boolean truncated;
        int dropped; // séquences au-delà de Song.MAX_SEQ
        int changed; // coups modifiés par la simplification (fusion des variantes)
        /** Mode CLIPS : séquences avec un enchaînement ; follow actions au hasard (on garde la plus probable) ; approximations. */
        int follows, followRandom, followApprox;
        /** Mode SONG : temps (noires) d'Ableton qui correspond au pas 0 du morceau. */
        double origin;
    }

    // ------------------------------------------------------------------ notes utilisées / étiquettes

    static List<AlsProject.Clip> clips(AlsProject.Track t) {
        List<AlsProject.Clip> l = new ArrayList<>();
        for (AlsProject.Clip c : t.arrangement) if (!c.disabled) l.add(c);
        l.addAll(t.session);
        return l;
    }

    /** Note → nombre de coups dans les clips de la piste (triées par note). */
    static Map<Integer, Integer> usage(AlsProject.Track t) {
        Map<Integer, Integer> m = new TreeMap<>();
        for (AlsProject.Clip c : clips(t)) {
            for (double[] n : c.notes) {
                if (n[0] < c.loopStart - 1e-6 || n[0] >= c.loopEnd - 1e-6) continue;
                int k = (int) n[1];
                Integer v = m.get(k);
                m.put(k, (v == null ? 0 : v) + 1);
            }
        }
        return m;
    }

    /** Note → nom du pad du Drum Rack (étiquette Ableton). */
    static Map<Integer, String> padNames(AlsProject.Track t) {
        Map<Integer, String> m = new HashMap<>();
        for (AlsProject.Pad p : t.pads) if (!p.name.isEmpty() && !m.containsKey(p.note)) m.put(p.note, p.name);
        return m;
    }

    /** Note → pad du Drum Rack (le premier pour une note donnée), avec son sample éventuel. */
    static Map<Integer, AlsProject.Pad> pads(AlsProject.Track t) {
        Map<Integer, AlsProject.Pad> m = new HashMap<>();
        for (AlsProject.Pad p : t.pads) if (!m.containsKey(p.note)) m.put(p.note, p);
        return m;
    }

    /** Famille de son d'après un nom (« Kick 808 », « HH Open », « Low Tom »…), ou null. */
    static String family(String name) {
        if (name == null) return null;
        String n = " " + name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ") + " ";
        if (n.contains("cowbell") || n.contains(" cb ")) return "cowbell";
        if ((n.contains("open") && (n.contains("hat") || n.contains("hh") || n.contains("hihat")))
                || n.contains(" oh ") || n.contains(" ohh ") || n.contains(" oh") && n.contains("hat")) return "ohat";
        if (n.contains("hat") || n.contains(" hh") || n.contains(" chh ") || n.contains(" ch ")) return "chat";
        if (n.contains("kick") || n.contains(" bd") || n.contains("bass drum") || n.contains(" kik")) return "kick";
        if (n.contains("clap") || n.contains(" cp ")) return "clap";
        if (n.contains(" ride")) return "ride"; // « Ride Stick… » est une ride, pas un rim shot
        if (n.contains("rim") || n.contains("stick") || n.contains(" rs ")) return "rim";
        if (n.contains("snare") || n.contains(" sd") || n.contains(" sn ")) return "snare";
        if (n.contains("crash") || n.contains("splash") || n.contains("china") || n.contains(" cy ")
                || n.contains("cymbal")) return "crash";
        if (n.contains("ride") || n.contains(" bell")) return "ride";
        if (n.contains("timbale")) return n.contains(" lo") ? "timL" : "timH";
        if (n.contains("tom")) {
            if (n.contains(" lo") || n.contains("floor") || n.contains(" lt ")) return "tomL";
            if (n.contains(" hi") || n.contains(" ht ")) return "tomH";
            if (n.contains(" mid") || n.contains(" mt ")) return "tomM";
            return "tom";
        }
        if (n.contains(" lt ")) return "tomL";
        if (n.contains(" mt ")) return "tomM";
        if (n.contains(" ht ")) return "tomH";
        if (n.contains("conga")) return "conga";
        if (n.contains("bongo")) return "bongo";
        if (n.contains("tamb")) return "tamb";
        if (n.contains("shak") || n.contains("maraca") || n.contains("cabasa")) return "shaker";
        if (n.contains("clave")) return "clave";
        if (n.contains("agogo")) return "agogo";
        if (n.contains("perc")) return "perc";
        return null;
    }

    /**
     * Proposition d'instrument (0..11, ou -1) pour une note du projet : d'après l'étiquette du pad,
     * sinon le nom General MIDI de la note, sinon la note réglée dans le kit.
     */
    static int guessRow(String padName, int note, Kit kit) {
        String fam = family(padName);
        if (fam == null) fam = family(DrumMaps.sounds("General MIDI").get(note));
        if (fam != null) {
            int r = rowOf(fam, kit);
            if (r >= 0) return r;
            if (fam.startsWith("tom") || fam.startsWith("tim")) { // un tom quelconque
                r = rowOf("tom", kit);
                if (r >= 0) return r;
            }
        }
        for (int i = 0; i < Kit.SIZE; i++) if (kit.notes[i] == note) return i;
        return -1;
    }

    private static int rowOf(String fam, Kit kit) {
        for (int i = 0; i < Kit.SIZE; i++) if (fam.equals(family(kit.names[i]))) return i;
        if (fam.equals("tom")) for (int i = 0; i < Kit.SIZE; i++) {
            String f = family(kit.names[i]);
            if (f != null && f.startsWith("tom")) return i;
        }
        return -1;
    }

    // ------------------------------------------------------------------ conversion

    private static int step(double beats) { return (int) Math.round(beats * 4); }

    /** Une note sur la case : sa vélocité d'Ableton (la plus forte si deux tombent sur la même case). */
    private static void hit(int[][] cells, int row, int s, double vel) {
        int v = Pattern.vel((int) Math.round(vel));
        if (cells[row][s] < v) cells[row][s] = v;
    }

    private static void ignore(Result r, int note) {
        Integer c = r.ignored.get(note);
        r.ignored.put(note, (c == null ? 0 : c) + 1);
    }

    /**
     * Mode CLIPS : un clip = une séquence (boucle la plus courte si le clip se répète).
     * Clips de Session seuls : pas d'arrangement (mode session), et les « follow actions » d'Ableton
     * deviennent des enchaînements (séquence jouée N fois puis la suivante, ou Stop).
     */
    static Result fromClips(AlsProject p, AlsProject.Track t, int[] rowOfNote) {
        Result r = new Result();
        Map<String, Integer> plain = new HashMap<>(); // clips identiques en boucle sans fin : une seule séquence
        List<AlsProject.Clip> arr = new ArrayList<>();
        for (AlsProject.Clip c : t.arrangement) if (!c.disabled) arr.add(c);
        Collections.sort(arr, (a, b) -> Double.compare(a.start, b.start));
        List<AlsProject.Clip> ses = new ArrayList<>(t.session);
        Collections.sort(ses, (a, b) -> Integer.compare(a.slot, b.slot));
        List<AlsProject.Clip> list = new ArrayList<>(arr);
        list.addAll(ses);
        List<List<int[]>> chains = new ArrayList<>(); // par clip : {séquence, nombre de fois} dans l'ordre
        int num = 0;
        for (AlsProject.Clip c : list) {
            num++;
            int len = Math.max(1, step(c.loopEnd - c.loopStart));
            int[][] cells = new int[Kit.SIZE][len];
            for (double[] n : c.notes) {
                if (n[0] < c.loopStart - 1e-6 || n[0] >= c.loopEnd - 1e-6) continue;
                int s = step(n[0] - c.loopStart);
                if (s >= len) continue;
                int row = rowOfNote[(int) n[1]];
                if (row < 0) { ignore(r, (int) n[1]); continue; }
                hit(cells, row, s, n[2]);
            }
            // parties du clip ; les parties identiques qui se suivent = une séquence répétée
            List<int[]> runs = new ArrayList<>(); // {début, longueur, nombre de fois}
            for (int[] part : split(cells, 0, len, false)) {
                int[] last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
                if (last != null && last[1] == part[1] && same(cells, last[0], part[0], part[1])) last[2]++;
                else runs.add(new int[]{part[0], part[1], 1});
            }
            boolean session = c.slot >= 0;
            boolean forever = !session || (!c.followOn && c.loopOn);
            String base = c.name.isEmpty() ? "Clip " + num : c.name;
            List<int[]> chain = new ArrayList<>();
            int k = 0;
            for (int[] run : runs) {
                k++;
                String name = runs.size() > 1 ? base + " (" + k + "/" + runs.size() + ")" : base;
                Map<String, Integer> seen = forever && runs.size() == 1 ? plain : new HashMap<>();
                int idx = add(r, seen, cells, run[0], run[1], name, p.tempo, false);
                if (idx >= 0) chain.add(new int[]{idx, run[2]});
            }
            chains.add(chain);
        }
        // enchaînements
        for (int i = 0; i < list.size(); i++) {
            List<int[]> chain = chains.get(i);
            if (chain.isEmpty()) continue;
            AlsProject.Clip c = list.get(i);
            int times = 0;      // 0 = en boucle sans fin
            int target = Pattern.FOLLOW_STOP;
            if (c.slot >= 0 && c.followOn) {
                boolean useA = c.chanceA >= c.chanceB;
                int act = useA ? c.followA : c.followB;
                if (c.chanceA > 0 && c.chanceB > 0 && c.followA != c.followB) r.followRandom++;
                if (act == AlsProject.FA_ANY || act == AlsProject.FA_OTHER) { r.followRandom++; act = AlsProject.FA_NEXT; }
                double clipBeats = Math.max(0.25, c.loopEnd - c.loopStart);
                if (c.followLinked) {
                    times = Math.max(1, c.loopIterations);
                } else {
                    double n = c.followTime / clipBeats;
                    times = Math.max(1, (int) Math.round(n));
                    if (Math.abs(n - times) > 0.01) r.followApprox++;
                }
                int tc = followTarget(ses, c, act, useA ? c.jumpA : c.jumpB);
                if (act == AlsProject.FA_NONE || act == AlsProject.FA_AGAIN || tc == ses.indexOf(c)) {
                    times = 0; // rejoue le même clip : en boucle
                } else if (tc >= 0) {
                    List<int[]> tch = chains.get(arr.size() + tc);
                    if (tch.isEmpty()) r.followApprox++;
                    else target = tch.get(0)[0];
                }
            } else if (c.slot >= 0 && !c.loopOn) {
                times = 1; // clip non bouclé : joué une fois puis arrêt (comme dans Ableton)
            }
            if (chain.size() == 1) {
                Pattern q = r.sequences.get(chain.get(0)[0]);
                if (times == 0) {
                    q.repeat = 0;
                } else {
                    long n = (long) chain.get(0)[1] * times;
                    if (n > Pattern.MAX_REPEAT) r.followApprox++;
                    q.repeat = (int) Math.min(n, Pattern.MAX_REPEAT);
                    q.follow = target;
                }
            } else { // plusieurs parties : enchaînées une à une, la dernière mène à la suite
                if (times > 1) r.followApprox++; // le clip entier n'est joué qu'une fois avant l'enchaînement
                for (int j = 0; j < chain.size(); j++) {
                    Pattern q = r.sequences.get(chain.get(j)[0]);
                    q.repeat = chain.get(j)[1];
                    q.follow = j + 1 < chain.size() ? chain.get(j + 1)[0] : times == 0 ? chain.get(0)[0] : target;
                }
            }
            for (int[] e : chain) if (r.sequences.get(e[0]).repeat > 0) r.follows++;
        }
        r.arrangement.clear();
        if (!arr.isEmpty()) { // des clips de l'arrangement : chaque séquence une fois, dans l'ordre
            for (int i = 0; i < r.sequences.size(); i++) r.arrangement.add(i);
        }
        return r;
    }

    /**
     * Clip visé par une follow action (indice dans la liste des clips de Session, triée par case), -1 = Stop.
     * Comme dans Ableton, Suivant / Précédent / Premier / Dernier / Saut restent dans le groupe de clips
     * qui se suivent sans case vide.
     */
    static int followTarget(List<AlsProject.Clip> ses, AlsProject.Clip c, int act, int jump) {
        int i = ses.indexOf(c);
        if (i < 0 || act == AlsProject.FA_STOP) return -1;
        int a = i, b = i;
        while (a > 0 && ses.get(a - 1).slot == ses.get(a).slot - 1) a--;
        while (b + 1 < ses.size() && ses.get(b + 1).slot == ses.get(b).slot + 1) b++;
        switch (act) {
            case AlsProject.FA_NEXT: return i < b ? i + 1 : a;
            case AlsProject.FA_PREV: return i > a ? i - 1 : b;
            case AlsProject.FA_FIRST: return a;
            case AlsProject.FA_LAST: return b;
            case AlsProject.FA_JUMP: return a + Math.max(0, Math.min(b - a, jump - 1));
            default: return i;
        }
    }

    static final int PARTS = 0, EXACT = 1, SIMPLE = 2;

    /** Mode SONG : la timeline de l'arrangement, découpée en séquences enchaînées. */
    static Result fromArrangement(AlsProject p, AlsProject.Track t, int[] rowOfNote, int how) {
        Result r = new Result();
        List<AlsProject.Clip> arr = new ArrayList<>();
        for (AlsProject.Clip c : t.arrangement) if (!c.disabled && c.end > c.start) arr.add(c);
        if (arr.isEmpty()) return r;
        Collections.sort(arr, (a, b) -> Double.compare(a.start, b.start));
        double first = arr.get(0).start, last = 0;
        for (AlsProject.Clip c : arr) last = Math.max(last, c.end);
        double origin = Math.floor(first / 4 + 1e-6) * 4; // début de la mesure du premier clip
        r.origin = origin;
        int total = step(last - origin);
        int[][] cells = new int[Kit.SIZE][total];
        java.util.TreeSet<Integer> cuts = new java.util.TreeSet<>();
        cuts.add(0);
        cuts.add(total);
        Map<Integer, String> nameAt = new HashMap<>();
        for (AlsProject.Clip c : arr) {
            int a = step(c.start - origin), b = Math.min(total, step(c.end - origin));
            cuts.add(a);
            cuts.add(b);
            if (!c.name.isEmpty() && !nameAt.containsKey(a)) nameAt.put(a, c.name);
            double L = c.loopEnd - c.loopStart, dur = c.end - c.start;
            for (double[] n : c.notes) {
                double t0 = n[0];
                if (t0 < c.loopStart - 1e-6 || t0 >= c.loopEnd - 1e-6) continue;
                int row = rowOfNote[(int) n[1]];
                if (c.loopOn && L > 0) {
                    double off = ((t0 - c.loopStart - c.startRel) % L + L) % L;
                    for (; off < dur - 1e-6; off += L) {
                        int s = a + step(off);
                        if (s >= b) break;
                        if (row < 0) ignore(r, (int) n[1]); else hit(cells, row, s, n[2]);
                    }
                } else {
                    double off = t0 - c.loopStart;
                    if (off >= dur - 1e-6) continue;
                    int s = a + step(off);
                    if (s >= b) continue;
                    if (row < 0) ignore(r, (int) n[1]); else hit(cells, row, s, n[2]);
                }
            }
        }
        Map<String, Integer> seen = new HashMap<>();
        // découpage optimisé : le moins de séquences différentes possible, sans changer une seule note
        List<int[]> opt = how == PARTS ? null : optimize(cells, total, cuts, how == SIMPLE);
        if (opt != null) {
            for (int[] blk : opt) {
                int a = blk[2], len = blk[1]; // contenu : celui de la variante retenue
                if (a != blk[0]) r.changed += diff(cells, a, blk[0], len);
                String name = isEmpty(cells, a, a + len) ? "Silence" : covering(arr, origin, a);
                if (name == null) name = nameAt.get(a);
                if (name == null) name = "Partie";
                int idx = add(r, seen, cells, a, len, name, p.tempo, true);
                if (idx >= 0) r.arrangement.add(idx);
            }
            numberParts(r);
            return r;
        }
        // sinon (découpage hors de la grille des temps) : une partie par clip
        Integer[] cs = cuts.toArray(new Integer[0]);
        int part = 0;
        String lastName = null;
        for (int i = 0; i + 1 < cs.length; i++) {
            int a = cs[i], b = cs[i + 1];
            if (b <= a) continue;
            boolean empty = isEmpty(cells, a, b);
            String name = nameAt.get(a);
            if (name == null) name = covering(arr, origin, a);
            if (empty) name = "Silence";
            else if (name == null) name = lastName != null ? lastName : "Partie " + (++part);
            if (!empty) lastName = name;
            for (int[] blk : split(cells, a, b, empty)) {
                int idx = add(r, seen, cells, blk[0], blk[1], name, p.tempo, true);
                if (idx >= 0) r.arrangement.add(idx);
            }
        }
        return r;
    }

    /** « Partie » seule → « Partie 1 », « Partie 2 »… */
    private static void numberParts(Result r) {
        int k = 0;
        for (Pattern q : r.sequences) if (q.name.startsWith("Partie")) q.name = "Partie " + (++k);
    }

    /**
     * Découpage de la timeline [0, total) en blocs (≤ 64 pas, multiples d'un temps) qui minimise le nombre
     * de séquences DIFFÉRENTES nécessaires pour rejouer exactement le morceau, puis le nombre de blocs.
     * Frontières possibles : débuts / fins de clips, et chaque mesure à partir de chacune d'elles.
     * Méthode : on part de toutes les séquences candidates (chaque tranche possible) et on retire, des moins
     * utiles aux plus utiles, toutes celles dont le morceau peut se passer (programmation dynamique).
     * simplify : les tranches de même longueur (≥ 2 mesures) presque identiques (≤ 6 % de coups d'écart,
     * 1 au minimum, jamais pour moins de 16 coups) comptent comme une seule séquence : la plus fréquente.
     * Renvoie {début, longueur, début du contenu à jouer} des blocs, ou null si la grille ne s'y prête pas.
     */
    static List<int[]> optimize(int[][] cells, int total, java.util.TreeSet<Integer> cuts, boolean simplify) {
        if (total <= 0) return null;
        for (int c : cuts) if (c % 4 != 0) return null;
        java.util.TreeSet<Integer> bs = new java.util.TreeSet<>();
        for (int c : cuts) for (int x = c; x <= total; x += 16) bs.add(x);
        bs.add(total);
        int nb = bs.size();
        if (nb > 3000) return null;
        int[] B = new int[nb];
        int k = 0;
        for (int x : bs) B[k++] = x;
        // arêtes : tranche [B[j], B[i]) de longueur ≤ 64, avec l'identifiant de son contenu
        Map<String, Integer> ids = new HashMap<>();
        List<int[]> rep = new ArrayList<>(); // id → {début, longueur} d'un exemple
        List<int[]>[] in = new List[nb];
        int maxLen = Pattern.MAX_STEPS;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < nb; i++) {
            in[i] = new ArrayList<>();
            for (int j = i - 1; j >= 0 && B[i] - B[j] <= maxLen; j--) {
                int a = B[j], len = B[i] - B[j];
                if (len % 4 != 0) continue;
                sb.setLength(0);
                sb.append(len).append(':');
                for (int[] row : cells) for (int s = a; s < a + len; s++) sb.append((char) ('0' + row[s]));
                String key = sb.toString();
                Integer id = ids.get(key);
                if (id == null) {
                    id = rep.size();
                    ids.put(key, id);
                    rep.add(new int[]{a, len});
                }
                in[i].add(new int[]{j, id});
            }
        }
        int n0 = rep.size();
        int[] cluster = new int[n0]; // id exact → séquence jouée
        for (int i = 0; i < n0; i++) cluster[i] = i;
        if (simplify) {
            long[] occ = new long[n0];
            for (int i = 0; i < nb; i++) for (int[] e : in[i]) occ[e[1]]++;
            int[] hits = new int[n0];
            for (int id = 0; id < n0; id++) hits[id] = hits(cells, rep.get(id)[0], rep.get(id)[1]);
            Integer[] byOcc = new Integer[n0];
            for (int i = 0; i < n0; i++) byOcc[i] = i;
            java.util.Arrays.sort(byOcc, (x, y) -> Long.compare(occ[y], occ[x]));
            List<Integer> centers = new ArrayList<>();
            for (int id : byOcc) {
                int[] ri = rep.get(id);
                for (int c : centers) {
                    int[] rc = rep.get(c);
                    if (rc[1] != ri[1] || ri[1] < 32) continue; // seulement des tranches d'au moins 2 mesures
                    int mh = Math.min(hits[c], hits[id]);
                    if (mh < 16) continue;
                    int tol = Math.max(1, Math.round(mh * 0.06f));
                    if (Math.abs(hits[c] - hits[id]) > tol) continue;
                    if (diff(cells, rc[0], ri[0], ri[1], tol) <= tol) { cluster[id] = c; break; }
                }
                if (cluster[id] == id) centers.add(id);
            }
            for (int i = 0; i < nb; i++) for (int[] e : in[i]) e[1] = cluster[e[1]];
        }
        int n = n0;
        boolean[] allowed = new boolean[n];
        java.util.Arrays.fill(allowed, true);
        if (cover(in, nb, allowed, null) < 0) return null;
        // glouton (couverture d'ensemble) : à chaque tour, on ajoute la séquence qui laisse le moins
        // de pas non couverts ; puis on retire celles devenues inutiles
        java.util.Arrays.fill(allowed, false);
        List<Integer> chosen = new ArrayList<>();
        int left = uncovered(in, B, allowed);
        while (left > 0) {
            int bestId = -1, bestLeft = left;
            for (int id = 0; id < n; id++) {
                if (allowed[id] || cluster[id] != id) continue;
                allowed[id] = true;
                int u = uncovered(in, B, allowed);
                allowed[id] = false;
                if (u < bestLeft || (u == bestLeft && bestId >= 0 && u < left
                        && rep.get(id)[1] > rep.get(bestId)[1])) { bestLeft = u; bestId = id; }
            }
            if (bestId < 0) return null;
            allowed[bestId] = true;
            chosen.add(bestId);
            left = bestLeft;
        }
        for (int i = chosen.size() - 1; i >= 0; i--) {
            int id = chosen.get(i);
            allowed[id] = false;
            if (cover(in, nb, allowed, null) < 0) allowed[id] = true;
        }
        improve(in, nb, allowed, cluster, System.currentTimeMillis() + 2500);
        List<int[]> path = new ArrayList<>();
        cover(in, nb, allowed, path);
        List<int[]> out = new ArrayList<>();
        for (int[] e : path) out.add(new int[]{B[e[0]], B[e[1]] - B[e[0]], rep.get(e[2])[0]});
        return out;
    }

    /**
     * Recherche locale (dans le temps imparti) : remplacer 2 séquences par 1 seule tant que c'est possible,
     * puis échanger une séquence contre une autre si le morceau demande alors moins de blocs.
     */
    private static void improve(List<int[]>[] in, int nb, boolean[] allowed, int[] cluster, long deadline) {
        int n = allowed.length;
        boolean better = true;
        while (better && System.currentTimeMillis() < deadline) {
            better = false;
            List<Integer> d = new ArrayList<>();
            for (int i = 0; i < n; i++) if (allowed[i]) d.add(i);
            search:
            for (int x = 0; x < d.size(); x++) {
                for (int y = x + 1; y < d.size(); y++) {
                    int w1 = d.get(x), w2 = d.get(y);
                    allowed[w1] = allowed[w2] = false;
                    for (int c = 0; c < n; c++) {
                        if (allowed[c] || cluster[c] != c || c == w1 || c == w2) continue;
                        allowed[c] = true;
                        if (cover(in, nb, allowed, null) >= 0) { better = true; break search; }
                        allowed[c] = false;
                    }
                    allowed[w1] = allowed[w2] = true;
                    if (System.currentTimeMillis() > deadline) break search;
                }
            }
        }
        // même nombre de séquences, moins de blocs
        int blocks = cover(in, nb, allowed, null);
        better = true;
        while (better && System.currentTimeMillis() < deadline) {
            better = false;
            for (int w = 0; w < n && !better; w++) {
                if (!allowed[w]) continue;
                allowed[w] = false;
                for (int c = 0; c < n; c++) {
                    if (allowed[c] || cluster[c] != c || c == w) continue;
                    allowed[c] = true;
                    int b = cover(in, nb, allowed, null);
                    if (b >= 0 && b < blocks) { blocks = b; better = true; break; }
                    allowed[c] = false;
                }
                if (!better) allowed[w] = true;
            }
        }
    }

    /** Nombre minimal de pas non couverts par les séquences permises (les trous se comptent pas à pas). */
    private static int uncovered(List<int[]>[] in, int[] B, boolean[] allowed) {
        int nb = B.length;
        int[] best = new int[nb];
        for (int i = 1; i < nb; i++) {
            int v = best[i - 1] + B[i] - B[i - 1];
            for (int[] e : in[i]) if (allowed[e[1]] && best[e[0]] < v) v = best[e[0]];
            best[i] = v;
        }
        return best[nb - 1];
    }

    /** Nombre minimal de blocs pour couvrir la timeline avec les séquences permises (-1 : impossible). */
    private static int cover(List<int[]>[] in, int nb, boolean[] allowed, List<int[]> path) {
        int[] best = new int[nb], from = new int[nb], via = new int[nb];
        java.util.Arrays.fill(best, Integer.MAX_VALUE);
        best[0] = 0;
        for (int i = 1; i < nb; i++) {
            for (int[] e : in[i]) {
                if (!allowed[e[1]] || best[e[0]] == Integer.MAX_VALUE) continue;
                if (best[e[0]] + 1 < best[i]) { best[i] = best[e[0]] + 1; from[i] = e[0]; via[i] = e[1]; }
            }
        }
        if (best[nb - 1] == Integer.MAX_VALUE) return -1;
        if (path != null) {
            for (int i = nb - 1; i > 0; i = from[i]) path.add(0, new int[]{from[i], i, via[i]});
        }
        return best[nb - 1];
    }

    private static String covering(List<AlsProject.Clip> arr, double origin, int s) {
        for (AlsProject.Clip c : arr) {
            if (step(c.start - origin) <= s && s < step(c.end - origin) && !c.name.isEmpty()) return c.name;
        }
        return null;
    }

    private static int hits(int[][] cells, int a, int len) {
        int h = 0;
        for (int[] row : cells) for (int s = a; s < a + len; s++) if (row[s] != 0) h++;
        return h;
    }

    /** Nombre de cases qui diffèrent entre [a, a+len) et [b, b+len) (arrêt dès que max est dépassé). */
    private static int diff(int[][] cells, int a, int b, int len, int max) {
        int d = 0;
        for (int[] row : cells) for (int s = 0; s < len; s++) if (row[a + s] != row[b + s] && ++d > max) return d;
        return d;
    }

    private static int diff(int[][] cells, int a, int b, int len) { return diff(cells, a, b, len, Integer.MAX_VALUE); }

    private static boolean isEmpty(int[][] cells, int a, int b) {
        for (int[] row : cells) for (int s = a; s < b; s++) if (row[s] != 0) return false;
        return true;
    }

    static boolean same(int[][] cells, int a, int b, int len) {
        for (int[] row : cells) for (int s = 0; s < len; s++) if (row[a + s] != row[b + s]) return false;
        return true;
    }

    /**
     * Découpe [a, b) en blocs {début, longueur, répétition?} : plus petite boucle P parmi 16/32/48/64
     * qui se répète sur toute la partie (le reste éventuel = un bloc plus court), sinon blocs de 64.
     */
    static List<int[]> split(int[][] cells, int a, int b, boolean empty) {
        List<int[]> out = new ArrayList<>();
        int len = b - a;
        int period = -1;
        if (empty) {
            period = 64;
        } else {
            for (int P : new int[]{16, 32, 48, 64}) {
                if (P >= len) break;
                boolean ok = true;
                for (int s = a + P; s + P <= b && ok; s += P) ok = same(cells, a, s, P);
                int rest = (b - a) % P;
                if (ok && rest > 0) ok = same(cells, a, b - rest, rest);
                if (ok) { period = P; break; }
            }
        }
        int rep = 1;
        if (period < 0) {
            if (len <= Pattern.MAX_STEPS) { out.add(new int[]{a, len, 0}); return out; }
            period = Pattern.MAX_STEPS;
            rep = 0;
        }
        for (int s = a; s < b; s += period) out.add(new int[]{s, Math.min(period, b - s), rep});
        return out;
    }

    /** Ajoute (ou retrouve) la séquence [s, s+len) ; renvoie son indice, -1 si limite atteinte. */
    private static int add(Result r, Map<String, Integer> seen, int[][] cells, int s, int len,
                           String name, int bpm, boolean song) {
        if (len > Pattern.MAX_STEPS) { len = Pattern.MAX_STEPS; r.truncated = true; }
        StringBuilder key = new StringBuilder().append(len).append(':');
        for (int[] row : cells) for (int i = 0; i < len; i++) key.append((char) ('0' + row[s + i]));
        Integer idx = seen.get(key.toString());
        if (idx != null) return idx;
        if (r.sequences.size() >= Song.MAX_SEQ) { r.dropped++; return -1; }
        Pattern p = new Pattern();
        p.length = len;
        p.bpm = Kit.clamp(bpm, Sequencer.MIN_BPM, Sequencer.MAX_BPM);
        for (int row = 0; row < Kit.SIZE; row++) System.arraycopy(cells[row], s, p.cells[row], 0, len);
        p.name = unique(r, name);
        r.sequences.add(p);
        seen.put(key.toString(), r.sequences.size() - 1);
        return r.sequences.size() - 1;
    }

    private static String unique(Result r, String name) {
        String n = name;
        for (int k = 2; ; k++) {
            boolean taken = false;
            for (Pattern q : r.sequences) if (q.name.equals(n)) taken = true;
            if (!taken) return n;
            n = name + " " + (char) ('a' + k - 1);
        }
    }
}
