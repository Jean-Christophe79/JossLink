package com.drumseq.app;

import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.InputStream;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Sons de l'utilisateur (dossier « Sons ») décodés en mémoire, chargés en arrière-plan à la demande.
 * Un seul décodage à la fois ; quand un son est prêt, onLoaded est appelé sur le thread de l'interface.
 */
final class SoundLib implements Sequencer.SoundSource {
    /** Durée maximale d'un son (20 min). */
    private static final int MAX_SEC = 20 * 60;

    interface Listener {
        void onSoundLoaded(String name, Sound s, String error);
    }

    private final Storage storage;
    private final File cacheDir;
    private final int sr;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<String, Sound> loaded = new HashMap<>();
    private final Map<String, String> failed = new HashMap<>();
    private final Set<String> loading = new HashSet<>();
    private final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    SoundLib(Storage storage, File cacheDir, int sr, Listener l) {
        this.storage = storage;
        this.cacheDir = cacheDir;
        this.sr = sr;
        this.listener = l;
    }

    /** Le son s'il est prêt (sinon null, et son chargement est lancé). Utilisable depuis n'importe quel thread. */
    @Override
    public Sound sound(String name) {
        if (name == null) return null;
        synchronized (this) {
            Sound s = loaded.get(name);
            if (s != null || failed.containsKey(name)) return s;
        }
        load(name);
        return null;
    }

    synchronized boolean isLoading(String name) { return loading.contains(name); }

    synchronized String error(String name) { return failed.get(name); }

    /** Lance le chargement (sans effet s'il est déjà fait ou en cours). */
    void load(final String name) {
        synchronized (this) {
            if (name == null || loaded.containsKey(name) || loading.contains(name) || failed.containsKey(name)) return;
            loading.add(name);
        }
        worker.execute(() -> {
            Sound s = null;
            String err = null;
            try (InputStream in = storage.openSound(name)) {
                s = Sound.decode(name, in, new File(cacheDir, "decode.tmp"), sr, MAX_SEC);
            } catch (OutOfMemoryError e) {
                err = L.t("fichier trop long pour la mémoire du téléphone");
            } catch (Exception e) {
                err = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            final Sound fs = s;
            final String fe = err;
            synchronized (SoundLib.this) {
                loading.remove(name);
                if (fs != null) loaded.put(name, fs);
                else failed.put(name, fe);
            }
            ui.post(() -> listener.onSoundLoaded(name, fs, fe));
        });
    }

    /** Oublie un son (fichier remplacé) pour qu'il soit relu. */
    synchronized void forget(String name) {
        loaded.remove(name);
        failed.remove(name);
    }

    /** Libère la mémoire des sons qui ne servent plus. */
    synchronized void retain(Collection<String> keep) {
        loaded.keySet().retainAll(keep);
        failed.keySet().retainAll(keep);
    }
}
