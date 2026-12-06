package com.drumseq.app;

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

/** Stockage interne de l'appli (historique : songs/, patterns/, kits/, setlists/). */
final class FileStore implements Store {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final File root;

    FileStore(File root) { this.root = root; }

    private File f(String path) {
        String p = path;
        // rubriques : noms historiques des dossiers internes
        if (p.startsWith(Storage.SONGS)) p = "songs" + p.substring(Storage.SONGS.length());
        else if (p.startsWith(Storage.PATTERNS)) p = "patterns" + p.substring(Storage.PATTERNS.length());
        else if (p.startsWith(Storage.KITS)) p = "kits" + p.substring(Storage.KITS.length());
        else if (p.startsWith(Storage.SETLISTS)) p = "setlists" + p.substring(Storage.SETLISTS.length());
        else if (p.startsWith(Storage.SOUNDS)) p = "sounds" + p.substring(Storage.SOUNDS.length());
        return new File(root, p);
    }

    @Override public List<String> listFiles(String dir) {
        List<String> out = new ArrayList<>();
        File[] fs = f(dir).listFiles();
        if (fs != null) for (File x : fs) {
            String n = x.getName();
            if (x.isFile() && n.endsWith(".json")) out.add(n.substring(0, n.length() - 5));
        }
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @Override public List<String> listDirs(String dir) {
        List<String> out = new ArrayList<>();
        File[] fs = f(dir).listFiles();
        if (fs != null) for (File x : fs) if (x.isDirectory()) out.add(x.getName());
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @Override public String read(String path) throws IOException {
        try (InputStream in = new FileInputStream(f(path))) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), UTF8);
        }
    }

    @Override public void write(String path, String text) throws IOException {
        File file = f(path);
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(UTF8));
        }
    }

    @Override public List<String> listRaw(String dir) {
        List<String> out = new ArrayList<>();
        File[] fs = f(dir).listFiles();
        if (fs != null) for (File x : fs) if (x.isFile()) out.add(x.getName());
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @Override public InputStream openIn(String path) throws IOException { return new FileInputStream(f(path)); }

    @Override public OutputStream openOut(String path) throws IOException {
        File file = f(path);
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        return new FileOutputStream(file);
    }

    @Override public boolean exists(String path) { return f(path).exists(); }

    @Override public boolean delete(String path) { return f(path).delete(); }

    @Override public void mkdirs(String dir) { f(dir).mkdirs(); }

    @Override public boolean deleteDir(String dir) { return f(dir).delete(); }

    @Override public String describe() { return L.t("Interne à l'appli (invisible depuis le téléphone)"); }
}
