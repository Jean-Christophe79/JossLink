package com.drumseq.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Lecture d'un fichier MIDI standard (.mid, formats 0 et 1), par ex. un clip
 * de batterie exporté d'Ableton (clic droit sur le clip → Exporter le clip MIDI),
 * et conversion en séquence de doubles-croches.
 */
public final class MidiFile {

    /** Notes lues : tick, note, vélocité. */
    public final List<int[]> notes = new ArrayList<>();
    /** Ticks par noire. */
    public int division = 96;
    /** Fin du fichier (le plus grand « fin de piste »), en ticks. */
    public long endTick;
    /** Tempo du fichier (0 si absent). */
    public int bpm;

    public static MidiFile read(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bo.write(buf, 0, n);
            if (bo.size() > 8 * 1024 * 1024) throw new IOException(L.t("fichier trop gros"));
        }
        return parse(bo.toByteArray());
    }

    public static MidiFile parse(byte[] d) throws IOException {
        MidiFile mf = new MidiFile();
        int p = 0;
        // un en-tête RIFF (fichiers .rmi) peut précéder MThd
        int start = indexOf(d, "MThd", 0);
        if (start < 0) throw new IOException(L.t("ce n'est pas un fichier MIDI"));
        p = start + 4;
        int hlen = be32(d, p);
        p += 4;
        int tracks = be16(d, p + 2);
        int div = be16(d, p + 4);
        if ((div & 0x8000) != 0) throw new IOException(L.t("format temporel SMPTE non pris en charge"));
        mf.division = Math.max(1, div);
        p += hlen;
        for (int t = 0; t < tracks && p + 8 <= d.length; t++) {
            int tstart = indexOf(d, "MTrk", p);
            if (tstart < 0) break;
            int len = be32(d, tstart + 4);
            int q = tstart + 8;
            int end = Math.min(d.length, q + len);
            long tick = 0;
            int status = 0;
            while (q < end) {
                long[] vl = varLen(d, q);
                tick += vl[0];
                q = (int) vl[1];
                if (q >= end) break;
                int b = d[q] & 0xFF;
                if (b == 0xFF) { // méta-événement
                    int type = d[q + 1] & 0xFF;
                    long[] ml = varLen(d, q + 2);
                    int mlen = (int) ml[0];
                    int mp = (int) ml[1];
                    if (type == 0x51 && mlen == 3 && mf.bpm == 0) {
                        int us = ((d[mp] & 0xFF) << 16) | ((d[mp + 1] & 0xFF) << 8) | (d[mp + 2] & 0xFF);
                        if (us > 0) mf.bpm = (int) Math.round(60_000_000.0 / us);
                    }
                    if (type == 0x2F) mf.endTick = Math.max(mf.endTick, tick);
                    q = mp + mlen;
                    continue;
                }
                if (b == 0xF0 || b == 0xF7) { // sysex
                    long[] sl = varLen(d, q + 1);
                    q = (int) (sl[1] + sl[0]);
                    continue;
                }
                if (b >= 0x80) {
                    status = b;
                    q++;
                } else if (status == 0) {
                    throw new IOException(L.t("piste MIDI illisible"));
                }
                int hi = status & 0xF0;
                int need = (hi == 0xC0 || hi == 0xD0) ? 1 : 2;
                int d1 = d[q] & 0x7F;
                int d2 = need == 2 && q + 1 < end ? d[q + 1] & 0x7F : 0;
                q += need;
                if (hi == 0x90 && d2 > 0) mf.notes.add(new int[]{(int) tick, d1, d2});
            }
            p = end;
        }
        return mf;
    }

    /** Résultat de la conversion. */
    public static final class Result {
        public Pattern pattern;
        /** Notes du fichier sans instrument correspondant : note → nombre de coups. */
        public final Map<Integer, Integer> ignored = new TreeMap<>();
        /** Notes du fichier importées : note → nombre de coups. */
        public final Map<Integer, Integer> used = new TreeMap<>();
        public int imported;
        public boolean truncated;
    }

    /**
     * Quantifie en doubles-croches, en gardant la vélocité de chaque note (la plus forte si deux tombent sur la même case).
     * Longueur = fin du clip (ou dernière note), arrondie au temps, 64 pas max.
     */
    public Result toPattern(Map<Integer, Integer> map) {
        Result r = new Result();
        Pattern p = new Pattern();
        double stepTicks = division / 4.0;
        int last = -1;
        for (int[] e : notes) {
            Integer row = map.get(e[1]);
            if (row == null || row < 0 || row >= Pattern.ROWS) {
                Integer c = r.ignored.get(e[1]);
                r.ignored.put(e[1], c == null ? 1 : c + 1);
                continue;
            }
            Integer uc = r.used.get(e[1]);
            r.used.put(e[1], uc == null ? 1 : uc + 1);
            int step = (int) Math.round(e[0] / stepTicks);
            if (step >= Pattern.MAX_STEPS) {
                r.truncated = true;
                continue;
            }
            int v = Pattern.vel(e[2]);
            if (p.cells[row][step] < v) p.cells[row][step] = v;
            last = Math.max(last, step);
            r.imported++;
        }
        int len = (int) Math.ceil(endTick / stepTicks - 0.25);
        len = Math.max(len, last + 1);
        len = ((len + 3) / 4) * 4; // au temps près
        if (len > Pattern.MAX_STEPS) {
            r.truncated = true;
            len = Pattern.MAX_STEPS;
        }
        p.length = Math.max(Pattern.PAGE, len);
        if (bpm >= Sequencer.MIN_BPM && bpm <= Sequencer.MAX_BPM) p.bpm = bpm;
        r.pattern = p;
        return r;
    }

    private static int indexOf(byte[] d, String tag, int from) {
        outer:
        for (int i = from; i + 4 <= d.length; i++) {
            for (int j = 0; j < 4; j++) if (d[i + j] != tag.charAt(j)) continue outer;
            return i;
        }
        return -1;
    }

    private static int be32(byte[] d, int p) throws IOException {
        if (p + 4 > d.length) throw new IOException(L.t("fichier MIDI tronqué"));
        return ((d[p] & 0xFF) << 24) | ((d[p + 1] & 0xFF) << 16) | ((d[p + 2] & 0xFF) << 8) | (d[p + 3] & 0xFF);
    }

    private static int be16(byte[] d, int p) throws IOException {
        if (p + 2 > d.length) throw new IOException(L.t("fichier MIDI tronqué"));
        return ((d[p] & 0xFF) << 8) | (d[p + 1] & 0xFF);
    }

    /** {valeur, position après}. */
    private static long[] varLen(byte[] d, int p) throws IOException {
        long v = 0;
        for (int i = 0; i < 4; i++) {
            if (p >= d.length) throw new IOException(L.t("fichier MIDI tronqué"));
            int b = d[p++] & 0xFF;
            v = (v << 7) | (b & 0x7F);
            if ((b & 0x80) == 0) break;
        }
        return new long[]{v, p};
    }
}
