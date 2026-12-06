package com.drumseq.app;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Dossier choisi par l'utilisateur (Storage Access Framework) : fichiers visibles et copiables. */
final class SafStore implements Store {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final ContentResolver cr;
    final Uri tree;
    private final String rootId;

    SafStore(ContentResolver cr, Uri tree) {
        this.cr = cr;
        this.tree = tree;
        this.rootId = DocumentsContract.getTreeDocumentId(tree);
    }

    /** Enfants d'un dossier : {docId, nom, mime}. */
    private List<String[]> children(String docId) {
        List<String[]> out = new ArrayList<>();
        Uri u = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        try (Cursor c = cr.query(u, new String[]{Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (c != null) while (c.moveToNext()) out.add(new String[]{c.getString(0), c.getString(1), c.getString(2)});
        } catch (Exception ignored) {
        }
        return out;
    }

    private String child(String docId, String name) {
        for (String[] c : children(docId)) if (name.equals(c[1])) return c[0];
        return null;
    }

    /** docId du chemin, ou null. */
    private String find(String path) {
        String id = rootId;
        for (String part : split(path)) {
            id = child(id, part);
            if (id == null) return null;
        }
        return id;
    }

    private static List<String> split(String path) {
        List<String> out = new ArrayList<>();
        for (String s : path.split("/")) if (!s.isEmpty()) out.add(s);
        return out;
    }

    private String dirId(String dir, boolean create) throws IOException {
        String id = rootId;
        for (String part : split(dir)) {
            String c = child(id, part);
            if (c == null) {
                if (!create) return null;
                Uri nu = DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, id),
                        Document.MIME_TYPE_DIR, part);
                if (nu == null) throw new IOException(L.t("impossible de créer le dossier ") + part);
                c = DocumentsContract.getDocumentId(nu);
            }
            id = c;
        }
        return id;
    }

    @Override public List<String> listFiles(String dir) {
        List<String> out = new ArrayList<>();
        try {
            String id = dirId(dir, false);
            if (id != null) for (String[] c : children(id)) {
                if (!Document.MIME_TYPE_DIR.equals(c[2]) && c[1].endsWith(".json")) out.add(c[1].substring(0, c[1].length() - 5));
            }
        } catch (IOException ignored) {
        }
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @Override public List<String> listDirs(String dir) {
        List<String> out = new ArrayList<>();
        try {
            String id = dirId(dir, false);
            if (id != null) for (String[] c : children(id)) if (Document.MIME_TYPE_DIR.equals(c[2])) out.add(c[1]);
        } catch (IOException ignored) {
        }
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @Override public List<String> listRaw(String dir) {
        List<String> out = new ArrayList<>();
        try {
            String id = dirId(dir, false);
            if (id != null) for (String[] c : children(id)) if (!Document.MIME_TYPE_DIR.equals(c[2])) out.add(c[1]);
        } catch (IOException ignored) {
        }
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @Override public InputStream openIn(String path) throws IOException {
        String id = find(path);
        if (id == null) throw new FileNotFoundException(path);
        InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id));
        if (in == null) throw new FileNotFoundException(path);
        return in;
    }

    @Override public OutputStream openOut(String path) throws IOException {
        int slash = path.lastIndexOf('/');
        String dir = slash < 0 ? "" : path.substring(0, slash);
        String name = path.substring(slash + 1);
        String parent = dirId(dir, true);
        String id = child(parent, name);
        Uri u = id != null ? DocumentsContract.buildDocumentUriUsingTree(tree, id)
                : DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, parent),
                "application/octet-stream", name);
        if (u == null) throw new IOException(L.t("impossible de créer ") + name);
        OutputStream out = cr.openOutputStream(u, "wt");
        if (out == null) throw new IOException(L.t("écriture impossible"));
        return out;
    }

    @Override public String read(String path) throws IOException {
        String id = find(path);
        if (id == null) throw new FileNotFoundException(path);
        try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))) {
            if (in == null) throw new FileNotFoundException(path);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), UTF8);
        }
    }

    @Override public void write(String path, String text) throws IOException {
        int slash = path.lastIndexOf('/');
        String dir = slash < 0 ? "" : path.substring(0, slash);
        String name = path.substring(slash + 1);
        String parent = dirId(dir, true);
        String id = child(parent, name);
        Uri u;
        if (id != null) {
            u = DocumentsContract.buildDocumentUriUsingTree(tree, id);
        } else {
            // octet-stream : le fournisseur garde le nom tel quel (pas de « .json.txt »)
            u = DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, parent),
                    "application/octet-stream", name);
            if (u == null) throw new IOException(L.t("impossible de créer ") + name);
        }
        try (OutputStream out = cr.openOutputStream(u, "wt")) {
            if (out == null) throw new IOException(L.t("écriture impossible"));
            out.write(text.getBytes(UTF8));
        }
    }

    @Override public boolean exists(String path) { return find(path) != null; }

    @Override public boolean deleteDir(String dir) { return delete(dir); }

    @Override public boolean delete(String path) {
        String id = find(path);
        if (id == null) return false;
        try {
            return DocumentsContract.deleteDocument(cr, DocumentsContract.buildDocumentUriUsingTree(tree, id));
        } catch (Exception e) {
            return false;
        }
    }

    @Override public void mkdirs(String dir) throws IOException { dirId(dir, true); }

    @Override public String describe() {
        String id = rootId; // ex. « primary:Documents/JossLink »
        int colon = id.indexOf(':');
        String vol = colon < 0 ? "" : id.substring(0, colon);
        String p = colon < 0 ? id : id.substring(colon + 1);
        return ("primary".equals(vol) ? L.t("Téléphone") : vol) + " › " + (p.isEmpty() ? "/" : p.replace("/", " › "));
    }
}
