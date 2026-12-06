package com.drumseq.app;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Traduction de l'interface, sans dépendance.
 *
 * Le texte français du code sert de clé. Les traductions sont dans
 * assets/i18n/xx.txt : blocs de deux lignes (français, puis traduction),
 * séparés par une ligne vide ; « \n » = retour à la ligne ; « # » = commentaire.
 * Un texte absent du fichier reste en français.
 */
public final class L {
    /** Codes et noms des langues proposées (« jl » = Josslinkais). */
    public static final String[] CODES = {"fr", "en", "es", "de", "it", "pt", "jl"};
    public static final String[] NAMES = {"Français", "English", "Español", "Deutsch", "Italiano",
            "Português", "Josslinkais 🤪"};

    private static Map<String, String> map = new HashMap<>();
    private static String code = "fr";

    private L() { }

    /** Langue courante (code de CODES). */
    public static String code() { return code; }

    /** pref = « auto » (langue du téléphone) ou un code de CODES. */
    public static void load(Context ctx, String pref) {
        String c = pref;
        if (c == null || c.equals("auto")) {
            String sys = Locale.getDefault().getLanguage();
            c = "en";
            for (String k : CODES) if (k.equals(sys)) c = k;
        }
        code = c;
        Map<String, String> m = new HashMap<>();
        if (!c.equals("fr")) read(ctx.getAssets(), "i18n/" + c + ".txt", m);
        map = m;
    }

    private static void read(AssetManager am, String path, Map<String, String> m) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(am.open(path), "UTF-8"))) {
            String key = null, line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("#")) continue;
                if (line.trim().isEmpty()) { key = null; continue; }
                String s = line.replace("\\n", "\n");
                if (key == null) key = s;
                else { m.put(key, s); key = null; }
            }
        } catch (Exception ignored) {
            // pas de fichier : on reste en français
        }
    }

    /** Traduction d'un texte français. */
    public static String t(String fr) {
        String s = map.get(fr);
        return s != null ? s : fr;
    }

    /** Traduction d'un texte avec paramètres (%s, %d…). */
    public static String f(String fr, Object... args) {
        try {
            return String.format(t(fr), args);
        } catch (Exception e) {
            return String.format(fr, args);
        }
    }
}
