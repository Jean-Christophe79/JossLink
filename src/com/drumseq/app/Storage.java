package com.drumseq.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Sauvegarde : patterns et kits en fichiers JSON (stockage interne de l'appli). */
public class Storage {
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final SharedPreferences prefs;

    public Storage(Context ctx) {
        prefs = ctx.getSharedPreferences("drumseq", Context.MODE_PRIVATE);
        internalRoot = ctx.getFilesDir();
        resolver = ctx.getContentResolver();
        store = openStore();
        if (!prefs.getBoolean("initialized", false)) {
            try {
                saveKit(Kit.defaults());
            } catch (Exception ignored) {
            }
            prefs.edit().putBoolean("initialized", true).apply();
        }
    }

    // ---- état courant (restauré au redémarrage) ----

    public Kit loadCurrentKit() {
        String s = prefs.getString("kit", null);
        if (s != null) {
            try {
                return Kit.fromJson(new JSONObject(s));
            } catch (Exception ignored) {
            }
        }
        return Kit.defaults();
    }

    public void saveCurrentKit(Kit k) {
        try {
            prefs.edit().putString("kit", k.toJson().toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public Pattern loadCurrentPattern() {
        String s = prefs.getString("pattern", null);
        if (s != null) {
            try {
                return Pattern.fromJson(new JSONObject(s));
            } catch (Exception ignored) {
            }
        }
        return new Pattern();
    }

    public void saveCurrentPattern(Pattern p) {
        try {
            prefs.edit().putString("pattern", p.toJson().toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public String getMidiPortKey() {
        return prefs.getString("midiPort", null);
    }

    public void setMidiPortKey(String key) {
        prefs.edit().putString("midiPort", key).apply();
    }

    /** Réglage fin de la barre de lecture, en ms (+ = barre plus en avance). */
    public int getBarOffsetMs() {
        return prefs.getInt("barOffsetMs", 0);
    }

    public void setBarOffsetMs(int ms) {
        prefs.edit().putInt("barOffsetMs", Kit.clamp(ms, -200, 300)).apply();
    }

    /** 0 = auto (MIDI si branché, sinon sons internes), 1 = MIDI, 2 = sons internes, 3 = les deux. */
    /** Noms de notes façon Ableton (36 = C1) plutôt que Roland (36 = C2). */
    public boolean getAbletonNames() {
        return prefs.getBoolean("abletonNames", false);
    }

    public void setAbletonNames(boolean on) {
        prefs.edit().putBoolean("abletonNames", on).apply();
    }

    /** Langue de l'interface : « auto » ou un code de L.CODES. */
    public String getLang() {
        return prefs.getString("lang", "auto");
    }

    public void setLang(String code) {
        prefs.edit().putString("lang", code).apply();
    }

    /** Table choisie pour l'import MIDI : « kit », « perso » ou « machine:<nom DrumMaps> ». */
    public String getImportChoice() {
        return prefs.getString("importChoice", "machine:Ableton Drum Rack");
    }

    public void setImportChoice(String c) {
        prefs.edit().putString("importChoice", c).apply();
    }

    /** Table d'import perso : note du fichier pour chacun des 12 instruments (-1 = aucune). */
    public int[] getCustomImportNotes() {
        int[] def = DrumMaps.MACHINES[1].notes.clone(); // départ : Ableton Drum Rack
        String s = prefs.getString("importPerso", null);
        if (s == null) return def;
        String[] p = s.split(",");
        for (int i = 0; i < def.length && i < p.length; i++) {
            try { def[i] = Kit.clamp(Integer.parseInt(p[i].trim()), -1, 127); } catch (NumberFormatException ignored) { }
        }
        return def;
    }

    public void setCustomImportNotes(int[] notes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < notes.length; i++) sb.append(i > 0 ? "," : "").append(notes[i]);
        prefs.edit().putString("importPerso", sb.toString()).apply();
    }

    public int getOutputMode() {
        return prefs.getInt("outputMode", 0);
    }

    public void setOutputMode(int m) {
        prefs.edit().putInt("outputMode", m).apply();
    }

    public Song loadCurrentSong() {
        String s = prefs.getString("song", null);
        if (s != null) {
            try {
                return Song.fromJson(new JSONObject(s));
            } catch (Exception ignored) {
            }
        }
        return new Song();
    }

    public void saveCurrentSong(Song song) {
        try {
            prefs.edit().putString("song", song.toJson().toString()).apply();
        } catch (Exception ignored) {
        }
    }

    // ---- bibliothèque (morceaux, patterns, kits, setlists) ----

    public static final String SONGS = "Morceaux", PATTERNS = "Patterns", KITS = "Kits", SETLISTS = "Setlists",
            SOUNDS = "Sons";

    private Store store;
    private final File internalRoot;
    private final android.content.ContentResolver resolver;

    public Store store() { return store; }

    /** Dossier choisi sur le téléphone (null = stockage interne). */
    public android.net.Uri getTree() {
        String s = prefs.getString("tree", null);
        return s == null ? null : android.net.Uri.parse(s);
    }

    private Store openStore() {
        android.net.Uri t = getTree();
        if (t != null) {
            for (android.content.UriPermission up : resolver.getPersistedUriPermissions()) {
                if (up.getUri().equals(t) && up.isWritePermission()) return new SafStore(resolver, t);
            }
        }
        return new FileStore(internalRoot);
    }

    /**
     * Passe à un dossier du téléphone (ou null = interne). Les fichiers de l'ancien emplacement
     * absents du nouveau y sont copiés. Retourne le nombre de fichiers copiés.
     */
    public int setTree(android.net.Uri tree) throws IOException {
        Store from = store;
        Store to = tree == null ? new FileStore(internalRoot) : new SafStore(resolver, tree);
        int n = 0;
        for (String kind : new String[]{SONGS, PATTERNS, KITS, SETLISTS}) n += copyTree(from, to, kind);
        for (String f : from.listRaw(SOUNDS)) { // sons (fichiers audio)
            String p = SOUNDS + "/" + f;
            if (to.exists(p)) continue;
            try (java.io.InputStream in = from.openIn(p); java.io.OutputStream out = to.openOut(p)) {
                copy(in, out);
                n++;
            }
        }
        prefs.edit().putString("tree", tree == null ? null : tree.toString()).apply();
        store = to;
        return n;
    }

    private static int copyTree(Store from, Store to, String dir) throws IOException {
        int n = 0;
        for (String f : from.listFiles(dir)) {
            String p = dir + "/" + f + ".json";
            if (!to.exists(p)) { to.write(p, from.read(p)); n++; }
        }
        for (String d : from.listDirs(dir)) n += copyTree(from, to, dir + "/" + d);
        return n;
    }

    static void copy(java.io.InputStream in, java.io.OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
    }

    // ---- sons (fichiers audio : samples d'instruments, pistes audio du morceau) ----

    public List<String> listSounds() { return store.listRaw(SOUNDS); }

    public boolean soundExists(String name) { return store.exists(SOUNDS + "/" + name); }

    public java.io.InputStream openSound(String name) throws IOException { return store.openIn(SOUNDS + "/" + name); }

    /** Copie un fichier audio dans « Sons » ; renvoie le nom retenu (sans écraser un autre son). */
    public String importSound(java.io.InputStream in, String name) throws IOException {
        String n = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (n.isEmpty()) n = "son";
        String base = n, ext = "";
        int dot = n.lastIndexOf('.');
        if (dot > 0) { base = n.substring(0, dot); ext = n.substring(dot); }
        for (int k = 2; store.exists(SOUNDS + "/" + n); k++) n = base + " (" + k + ")" + ext;
        try (java.io.OutputStream out = store.openOut(SOUNDS + "/" + n)) { copy(in, out); }
        return n;
    }

    private static String path(String kind, String rel) { return kind + "/" + rel + ".json"; }

    /** « dossier » + « nom » → chemin relatif « dossier/nom ». */
    public static String rel(String folder, String name) {
        String n = cleanName(name);
        return folder == null || folder.isEmpty() ? n : folder + "/" + n;
    }

    /** Dossier d'un chemin relatif (« » à la racine). */
    public static String folderOf(String rel) {
        int i = rel.lastIndexOf('/');
        return i < 0 ? "" : rel.substring(0, i);
    }

    public List<String> listDirs(String kind, String folder) { return store.listDirs(join(kind, folder)); }

    public List<String> listNames(String kind, String folder) { return store.listFiles(join(kind, folder)); }

    /** Tous les fichiers d'une rubrique, sous-dossiers compris (« dossier/nom »). */
    public List<String> listAll(String kind) {
        List<String> out = new ArrayList<>();
        collect(kind, "", out);
        return out;
    }

    private void collect(String kind, String folder, List<String> out) {
        for (String n : listNames(kind, folder)) out.add(folder.isEmpty() ? n : folder + "/" + n);
        for (String d : listDirs(kind, folder)) collect(kind, folder.isEmpty() ? d : folder + "/" + d, out);
    }

    private static String join(String kind, String folder) {
        return folder == null || folder.isEmpty() ? kind : kind + "/" + folder;
    }

    public void mkdir(String kind, String folder) throws IOException { store.mkdirs(join(kind, folder)); }

    public boolean exists(String kind, String rel) { return store.exists(path(kind, rel)); }

    public boolean delete(String kind, String rel) { return store.delete(path(kind, rel)); }

    /** Supprime un dossier vide. */
    public boolean deleteDir(String kind, String folder) {
        String d = join(kind, folder);
        if (!store.listFiles(d).isEmpty() || !store.listDirs(d).isEmpty()) return false;
        return store.deleteDir(d);
    }

    /**
     * Supprime un dossier et tout ce qu'il contient (sous-dossiers compris).
     * Renvoie les fichiers supprimés (chemins relatifs à kind, sans « .json »).
     */
    public List<String> deleteTree(String kind, String folder) {
        List<String> out = new java.util.ArrayList<>();
        for (String d : listDirs(kind, folder)) out.addAll(deleteTree(kind, folder + "/" + d));
        for (String n : listNames(kind, folder)) {
            String r = rel(folder, n);
            if (delete(kind, r)) out.add(r);
        }
        deleteDir(kind, folder);
        return out;
    }

    public boolean deleteSound(String name) { return store.delete(SOUNDS + "/" + name); }

    // ---- morceaux ----

    public List<String> listSongs() { return listAll(SONGS); }

    public boolean songExists(String rel) { return exists(SONGS, rel); }

    public void saveSong(Song s, String folder) throws Exception {
        store.write(path(SONGS, rel(folder, s.name)), s.toJson().toString(2));
    }

    public Song loadSong(String rel) throws Exception {
        Song s = Song.fromJson(new JSONObject(store.read(path(SONGS, rel))));
        s.name = Setlist.title(rel);
        return s;
    }

    public boolean deleteSong(String rel) { return delete(SONGS, rel); }

    // ---- patterns ----

    public List<String> listPatterns() { return listAll(PATTERNS); }

    public boolean patternExists(String rel) { return exists(PATTERNS, rel); }

    public void savePattern(Pattern p, String folder) throws Exception {
        store.write(path(PATTERNS, rel(folder, p.name)), p.toJson().toString(2));
    }

    public Pattern loadPattern(String rel) throws Exception {
        Pattern p = Pattern.fromJson(new JSONObject(store.read(path(PATTERNS, rel))));
        p.name = Setlist.title(rel);
        return p;
    }

    public boolean deletePattern(String rel) { return delete(PATTERNS, rel); }

    // ---- kits ----

    public List<String> listKits() { return store.listFiles(KITS); }

    public boolean kitExists(String name) { return exists(KITS, cleanName(name)); }

    public void saveKit(Kit k) throws Exception {
        store.write(path(KITS, cleanName(k.name)), k.toJson().toString(2));
    }

    public Kit loadKit(String name) throws Exception {
        Kit k = Kit.fromJson(new JSONObject(store.read(path(KITS, name))));
        k.name = name;
        return k;
    }

    public boolean deleteKit(String name) { return delete(KITS, name); }

    // ---- setlists ----

    public List<String> listSetlists() { return store.listFiles(SETLISTS); }

    public void saveSetlist(Setlist sl) throws Exception {
        store.write(path(SETLISTS, cleanName(sl.name)), sl.toJson().toString(2));
    }

    public Setlist loadSetlist(String name) throws Exception {
        Setlist sl = Setlist.fromJson(new JSONObject(store.read(path(SETLISTS, name))));
        sl.name = name;
        return sl;
    }

    public boolean deleteSetlist(String name) { return delete(SETLISTS, name); }

    /** Table de mixage : 12 niveaux en dB (def = valeurs de départ si jamais réglée). */
    public int[] getMixer(int[] def) {
        int[] out = def.clone();
        String v = prefs.getString("mixer", null);
        if (v == null) return out;
        String[] p = v.split(",");
        for (int i = 0; i < out.length && i < p.length; i++) {
            try {
                out[i] = Kit.clamp(Integer.parseInt(p[i].trim()), Pattern.LEVEL_MIN_DB, Pattern.LEVEL_MAX_DB);
            } catch (NumberFormatException ignored) { }
        }
        return out;
    }

    public void setMixer(int[] lv) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lv.length; i++) sb.append(i > 0 ? "," : "").append(lv[i]);
        prefs.edit().putString("mixer", sb.toString()).apply();
    }

    /** Setlist active en live (null = aucune) et position dedans. */
    public String getActiveSetlist() { return prefs.getString("setlist", null); }

    public void setActiveSetlist(String name) { prefs.edit().putString("setlist", name).apply(); }

    public int getSetlistIndex() { return prefs.getInt("setlistIdx", 0); }

    public void setSetlistIndex(int i) { prefs.edit().putInt("setlistIdx", i).apply(); }

    /** Dossier courant du morceau / du pattern (là où « Enregistrer » propose d'écrire). */
    public String getFolder(String kind) { return prefs.getString("folder." + kind, ""); }

    public void setFolder(String kind, String folder) { prefs.edit().putString("folder." + kind, folder).apply(); }

    /** Nettoie un nom pour en faire un nom de fichier sûr. */
    public static String cleanName(String name) {
        String s = name == null ? "" : name.trim();
        s = s.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1F]", "_");
        if (s.length() > 60) s = s.substring(0, 60);
        return s;
    }

}
