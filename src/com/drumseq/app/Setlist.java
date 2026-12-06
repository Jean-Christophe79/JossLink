package com.drumseq.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Liste ordonnée de morceaux pour le live (chemins relatifs à Morceaux/, sans .json). */
public class Setlist {
    public String name = "";
    /** Vrai : les morceaux s'enchaînent sans arrêt ; faux : arrêt à la fin, le suivant est prêt. */
    public boolean chain = true;
    public final List<String> songs = new ArrayList<>();

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("chain", chain);
        JSONArray a = new JSONArray();
        for (String s : songs) a.put(s);
        o.put("songs", a);
        return o;
    }

    public static Setlist fromJson(JSONObject o) {
        Setlist s = new Setlist();
        s.name = o.optString("name", "");
        s.chain = o.optBoolean("chain", true);
        JSONArray a = o.optJSONArray("songs");
        if (a != null) for (int i = 0; i < a.length(); i++) s.songs.add(a.optString(i));
        return s;
    }

    /** Nom affiché d'un morceau : « Concert/Pogo » → « Pogo ». */
    public static String title(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? path : path.substring(i + 1);
    }
}
