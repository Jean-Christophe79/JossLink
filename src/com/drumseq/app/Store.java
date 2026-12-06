package com.drumseq.app;

import java.io.IOException;
import java.util.List;

/**
 * Bibliothèque de fichiers : chemins relatifs en « / », premier niveau = rubrique
 * (Morceaux, Patterns, Kits, Setlists), puis dossiers libres (sets) et fichiers .json.
 * Deux implémentations : FileStore (stockage interne) et SafStore (dossier choisi sur le téléphone).
 */
interface Store {
    /** Noms des fichiers .json du dossier (sans extension), triés. */
    List<String> listFiles(String dir);

    /** Sous-dossiers du dossier, triés. */
    List<String> listDirs(String dir);

    String read(String path) throws IOException;

    /** Écrit (crée les dossiers manquants, remplace le fichier existant). */
    void write(String path, String text) throws IOException;

    boolean exists(String path);

    boolean delete(String path);

    void mkdirs(String dir) throws IOException;

    /** Supprime un dossier (vide). */
    boolean deleteDir(String dir);

    /** Tous les fichiers du dossier (noms complets, sans les dossiers), triés. */
    List<String> listRaw(String dir);

    /** Ouvre un fichier en lecture (sons). */
    java.io.InputStream openIn(String path) throws IOException;

    /** Ouvre un fichier en écriture (crée les dossiers manquants, remplace le fichier existant). */
    java.io.OutputStream openOut(String path) throws IOException;

    /** Emplacement lisible par l'utilisateur. */
    String describe();
}
