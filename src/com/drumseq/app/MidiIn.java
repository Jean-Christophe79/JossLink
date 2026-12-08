package com.drumseq.app;

import android.content.Context;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Réception MIDI (footswitch, contrôleur…) : on écoute TOUTES les sorties de
 * tous les périphériques MIDI branchés (interface USB, pédalier USB…), y compris
 * ceux branchés après le lancement. Les messages arrivent sur le thread principal.
 */
public class MidiIn {

    public interface Listener {
        /** status = octet de statut (ex. 0xB0 = CC canal 1), d1 / d2 = données (0 si absentes). */
        void onMidiIn(int status, int d1, int d2);
    }

    private final MidiManager manager;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final Map<Integer, MidiDevice> devices = new HashMap<>();
    private final Map<Integer, String> names = new HashMap<>();
    private final Map<Integer, List<MidiOutputPort>> ports = new HashMap<>();

    private final MidiManager.DeviceCallback callback = new MidiManager.DeviceCallback() {
        @Override
        public void onDeviceAdded(MidiDeviceInfo info) { openSoon(info, 0); }

        @Override
        public void onDeviceRemoved(MidiDeviceInfo info) { close(info.getId()); }
    };

    public MidiIn(Context ctx, Listener l) {
        manager = (MidiManager) ctx.getSystemService(Context.MIDI_SERVICE);
        listener = l;
    }

    @SuppressWarnings("deprecation")
    public void start() {
        if (manager == null) return;
        for (MidiDeviceInfo info : manager.getDevices()) openSoon(info, 0);
        manager.registerDeviceCallback(callback, ui);
    }

    /**
     * L'écoute (footswitch) s'ouvre un peu après la sortie MIDI : ouvrir le même appareil deux fois
     * en même temps ralentit ou fait échouer la connexion sur certaines tablettes. Réessaie si besoin.
     */
    private static final int DELAY_MS = 1200, RETRIES = 6;

    private void openSoon(final MidiDeviceInfo info, final int tries) {
        ui.postDelayed(() -> open(info, tries), DELAY_MS);
    }

    private boolean present(MidiDeviceInfo info) {
        for (MidiDeviceInfo i : manager.getDevices()) if (i.getId() == info.getId()) return true;
        return false;
    }

    /** Noms des périphériques écoutés (pour l'écran Footswitch). */
    public synchronized List<String> listening() {
        return new ArrayList<>(names.values());
    }

    private void open(final MidiDeviceInfo info, final int tries) {
        if (manager == null || info.getOutputPortCount() == 0 || !present(info)) return;
        synchronized (this) {
            if (devices.containsKey(info.getId())) return;
            devices.put(info.getId(), null); // ouverture en cours
        }
        manager.openDevice(info, d -> {
            if (d == null) {
                synchronized (MidiIn.this) { devices.remove(info.getId()); }
                if (tries < RETRIES) openSoon(info, tries + 1);
                return;
            }
            synchronized (MidiIn.this) {
                devices.put(info.getId(), d);
                Bundle b = info.getProperties();
                String n = b.getString(MidiDeviceInfo.PROPERTY_NAME);
                names.put(info.getId(), n != null && !n.isEmpty() ? n : L.t("Périphérique MIDI"));
                List<MidiOutputPort> list = new ArrayList<>();
                for (int i = 0; i < info.getOutputPortCount(); i++) {
                    MidiOutputPort op = d.openOutputPort(i);
                    if (op != null) {
                        op.connect(new Parser());
                        list.add(op);
                    }
                }
                ports.put(info.getId(), list);
            }
        }, ui);
    }

    private synchronized void close(int id) {
        MidiDevice d = devices.remove(id);
        names.remove(id);
        closePorts(ports.remove(id));
        if (d != null) try { d.close(); } catch (IOException ignored) { }
    }

    public synchronized void release() {
        if (manager != null) manager.unregisterDeviceCallback(callback);
        for (List<MidiOutputPort> l : ports.values()) closePorts(l);
        ports.clear();
        for (MidiDevice d : devices.values()) {
            if (d != null) try { d.close(); } catch (IOException ignored) { }
        }
        devices.clear();
        names.clear();
    }

    private static void closePorts(List<MidiOutputPort> l) {
        if (l == null) return;
        for (MidiOutputPort op : l) {
            try { op.close(); } catch (IOException ignored) { }
        }
    }

    /** Découpe le flux MIDI en messages (statut courant, sysex ignoré, horloge ignorée). */
    private final class Parser extends MidiReceiver {
        private int status, need, have, d1;
        private boolean sysex;

        @Override
        public void onSend(byte[] data, int offset, int count, long timestamp) {
            for (int i = offset; i < offset + count; i++) {
                int b = data[i] & 0xFF;
                if (b >= 0xF8) { // temps réel : on ne garde que Start / Continue / Stop
                    if (b == 0xFA || b == 0xFB || b == 0xFC) post(b, 0, 0);
                    continue;
                }
                if (b == 0xF0) { sysex = true; continue; }
                if (b == 0xF7) { sysex = false; continue; }
                if (sysex) continue;
                if (b >= 0x80) {
                    status = b;
                    have = 0;
                    int hi = b & 0xF0;
                    need = (hi == 0xC0 || hi == 0xD0) ? 1 : (b >= 0xF0 ? 0 : 2);
                    if (b >= 0xF0) status = 0; // messages système : ignorés
                    continue;
                }
                if (status == 0) continue;
                if (have == 0) {
                    d1 = b;
                    have = 1;
                    if (need == 1) { post(status, d1, 0); have = 0; }
                } else {
                    post(status, d1, b);
                    have = 0; // statut courant : on garde status
                }
            }
        }

        private void post(final int s, final int a, final int c) {
            ui.post(() -> listener.onMidiIn(s, a, c));
        }
    }
}
