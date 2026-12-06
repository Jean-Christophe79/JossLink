package com.drumseq.app;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Message MIDI déclencheur appris pour un switch du footswitch :
 * Note On, Control Change (appui = valeur ≥ 64, le relâché est ignoré),
 * Program Change, ou Start / Continue / Stop.
 */
public final class Trigger {
    public static final int NOTE = 0, CC = 1, PC = 2, REALTIME = 3;

    public final int type;
    public final int channel; // 0..15
    public final int number;

    public Trigger(int type, int channel, int number) {
        this.type = type;
        this.channel = channel;
        this.number = number;
    }

    /** Le déclencheur correspondant à ce message, ou null si ce n'est pas un "appui". */
    public static Trigger fromMessage(int status, int d1, int d2) {
        if (status >= 0xF8) return new Trigger(REALTIME, 0, status);
        int hi = status & 0xF0, ch = status & 0x0F;
        if (hi == 0x90 && d2 > 0) return new Trigger(NOTE, ch, d1);
        if (hi == 0xB0 && d2 >= 64) return new Trigger(CC, ch, d1);
        if (hi == 0xC0) return new Trigger(PC, ch, d1);
        return null;
    }

    public boolean same(Trigger o) {
        return o != null && o.type == type && o.channel == channel && o.number == number;
    }

    public String label() {
        String ch = L.f(" · canal %d", channel + 1);
        switch (type) {
            case NOTE: return "Note " + Kit.noteName(number) + " (" + number + ")" + ch;
            case CC: return "CC " + number + ch;
            case PC: return "Program " + (number + 1) + ch;
            default: return number == 0xFA ? "Start" : number == 0xFB ? "Continue" : "Stop";
        }
    }

    /** Description lisible d'un message reçu (pour l'écran Footswitch). */
    public static String describe(int status, int d1, int d2) {
        if (status >= 0xF8) return status == 0xFA ? "Start" : status == 0xFB ? "Continue" : "Stop";
        int hi = status & 0xF0, ch = (status & 0x0F) + 1;
        switch (hi) {
            case 0x90: return (d2 > 0 ? "Note On " : "Note Off ") + Kit.noteName(d1) + L.f(" vél. %d", d2) + L.f(" · canal %d", ch);
            case 0x80: return "Note Off " + Kit.noteName(d1) + L.f(" · canal %d", ch);
            case 0xB0: return "CC " + d1 + " = " + d2 + L.f(" · canal %d", ch);
            case 0xC0: return "Program " + (d1 + 1) + L.f(" · canal %d", ch);
            default: return String.format("%02X %02X %02X", status, d1, d2);
        }
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("type", type);
        o.put("channel", channel);
        o.put("number", number);
        return o;
    }

    public static Trigger fromJson(JSONObject o) {
        if (o == null) return null;
        return new Trigger(Kit.clamp(o.optInt("type", CC), 0, 3),
                Kit.clamp(o.optInt("channel", 0), 0, 15),
                Kit.clamp(o.optInt("number", 0), 0, 255));
    }
}
