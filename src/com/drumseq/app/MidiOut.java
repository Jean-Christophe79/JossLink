package com.drumseq.app;

import android.content.Context;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiInputPort;
import android.media.midi.MidiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Sortie MIDI via l'API Android native (android.media.midi), sans bibliothèque.
 * Gère le branchement / débranchement à chaud des interfaces USB-MIDI.
 *
 * Note : dans l'API Android, un "input port" est un port dans lequel l'appli ÉCRIT
 * (= le MIDI OUT de l'interface, qui va vers la TR-626).
 */
@SuppressWarnings("deprecation")
public class MidiOut {

    public interface Listener {
        /** Connexion établie / perdue. */
        void onMidiStatusChanged();
        /** Un périphérique a été branché ou débranché. */
        void onMidiDevicesChanged();
    }

    /** Un port de sortie disponible (périphérique + numéro de port). */
    public static class Port {
        public final MidiDeviceInfo info;
        public final int index;
        public final String label;

        Port(MidiDeviceInfo info, int index, String label) {
            this.info = info;
            this.index = index;
            this.label = label;
        }

        /** Clé stable pour mémoriser le choix entre deux sessions. */
        public String key() { return label; }
    }

    private final MidiManager manager;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private MidiDevice device;
    private volatile MidiInputPort port;
    private String connectedKey;
    private boolean connecting;
    /**
     * Juste après le branchement, Android met souvent une à trois secondes à préparer l'interface USB :
     * une ouverture trop tôt échoue. On réessaie alors toutes les RETRY_MS, RETRIES fois au plus.
     */
    private static final int RETRIES = 12, RETRY_MS = 500;
    private int tries;
    private Runnable retry;

    private final MidiManager.DeviceCallback callback = new MidiManager.DeviceCallback() {
        @Override
        public void onDeviceAdded(MidiDeviceInfo info) {
            tries = 0; // nouvel appareil : nouvelle série d'essais
            listener.onMidiDevicesChanged();
        }

        @Override
        public void onDeviceRemoved(MidiDeviceInfo info) {
            if (device != null && device.getInfo().getId() == info.getId()) {
                close();
                listener.onMidiStatusChanged();
            }
            listener.onMidiDevicesChanged();
        }
    };

    public MidiOut(Context ctx, Listener listener) {
        this.listener = listener;
        this.manager = (MidiManager) ctx.getSystemService(Context.MIDI_SERVICE);
        if (manager != null) manager.registerDeviceCallback(callback, main);
    }

    public boolean isSupported() { return manager != null; }

    public boolean isConnected() { return port != null; }

    public String connectedKey() { return port != null ? connectedKey : null; }

    /** Connexion en cours (ou essai suivant prévu). */
    public boolean isConnecting() { return port == null && (connecting || retry != null); }

    /** Liste tous les ports dans lesquels on peut envoyer du MIDI. */
    public List<Port> listPorts() {
        List<Port> out = new ArrayList<>();
        if (manager == null) return out;
        for (MidiDeviceInfo info : manager.getDevices()) {
            int n = info.getInputPortCount();
            String dev = deviceName(info);
            for (int i = 0; i < n; i++) {
                String label = dev;
                if (n > 1) {
                    String pn = portName(info, i);
                    label += " — " + (pn != null && !pn.isEmpty() ? pn : "port " + (i + 1));
                }
                out.add(new Port(info, i, label));
            }
        }
        return out;
    }

    /**
     * Connexion automatique : le port mémorisé s'il est présent,
     * sinon le premier port USB trouvé.
     */
    public void autoConnect(String preferredKey) {
        // "" = l'utilisateur a choisi "(aucune)" : pas de connexion automatique
        if (manager == null || port != null || connecting || "".equals(preferredKey)) return;
        List<Port> ports = listPorts();
        Port chosen = null;
        for (Port p : ports) {
            if (p.key().equals(preferredKey)) { chosen = p; break; }
        }
        if (chosen == null) {
            for (Port p : ports) {
                if (p.info.getType() == MidiDeviceInfo.TYPE_USB) { chosen = p; break; }
            }
        }
        if (chosen != null) connect(chosen);
    }

    public void connect(final Port p) {
        if (manager == null) return;
        cancelRetry();
        close();
        connecting = true;
        manager.openDevice(p.info, new MidiManager.OnDeviceOpenedListener() {
            @Override
            public void onDeviceOpened(MidiDevice d) {
                connecting = false;
                if (d == null) {
                    retryLater(p);
                    listener.onMidiStatusChanged();
                    return;
                }
                MidiInputPort ip = d.openInputPort(p.index);
                if (ip == null) {
                    try { d.close(); } catch (IOException ignored) { }
                    retryLater(p);
                    listener.onMidiStatusChanged();
                    return;
                }
                device = d;
                connectedKey = p.key();
                port = ip;
                tries = 0;
                listener.onMidiStatusChanged();
            }
        }, main);
    }

    /** L'ouverture a échoué : nouvel essai un peu plus tard, tant que l'appareil est branché. */
    private void retryLater(final Port p) {
        if (tries >= RETRIES) return;
        tries++;
        retry = () -> {
            retry = null;
            if (port != null || connecting) return;
            for (Port q : listPorts()) {
                if (q.info.getId() == p.info.getId() && q.index == p.index) { connect(q); return; }
            }
            listener.onMidiStatusChanged(); // débranché entre-temps
        };
        main.postDelayed(retry, RETRY_MS);
    }

    private void cancelRetry() {
        if (retry != null) main.removeCallbacks(retry);
        retry = null;
    }

    public void close() {
        MidiInputPort ip = port;
        port = null;
        if (ip != null) {
            try { ip.close(); } catch (IOException ignored) { }
        }
        if (device != null) {
            try { device.close(); } catch (IOException ignored) { }
            device = null;
        }
        connectedKey = null;
    }

    public void release() {
        cancelRetry();
        synchronized (queue) {
            queue.clear();
            if (sender != null) sender.interrupt();
            sender = null;
        }
        close();
        if (manager != null) manager.unregisterDeviceCallback(callback);
    }

    // ---- envoi ----

    /*
     * Programmation maison : on ne compte pas sur Android pour respecter l'horodatage
     * (selon les versions / pilotes USB, il émet parfois tout de suite, donc en avance).
     * Un thread prioritaire garde la file triée et émet chaque message pile à l'heure.
     */
    private static final class Ev {
        final long t, order;
        final byte[] msg;
        Ev(long t, long order, byte[] msg) { this.t = t; this.order = order; this.msg = msg; }
    }

    private final PriorityQueue<Ev> queue = new PriorityQueue<>(64, (a, b) ->
            a.t != b.t ? Long.compare(a.t, b.t) : Long.compare(a.order, b.order));
    private long order;
    private Thread sender;

    private void ensureSender() {
        synchronized (queue) {
            if (sender != null) return;
            sender = new Thread(this::senderLoop, "midi-out");
            sender.setPriority(Thread.MAX_PRIORITY);
            sender.start();
        }
    }

    private void senderLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);
        try {
            while (true) {
                Ev e;
                synchronized (queue) {
                    while (queue.isEmpty()) queue.wait();
                    long d = queue.peek().t - System.nanoTime();
                    if (d > 2_000_000L) { // encore loin : on dort (réveillé si un message plus tôt arrive)
                        long w = d - 1_500_000L;
                        queue.wait(w / 1_000_000L, (int) (w % 1_000_000L));
                        continue;
                    }
                    e = queue.peek();
                }
                // dernière milliseconde : attente active pour la précision
                while (System.nanoTime() < e.t) Thread.yield();
                synchronized (queue) {
                    if (queue.peek() != e) continue; // file vidée entre-temps (stop)
                    queue.poll();
                }
                sendNow(e.msg);
            }
        } catch (InterruptedException ignored) {
        }
    }

    private void sendNow(byte[] msg) {
        MidiInputPort ip = port;
        if (ip == null) return;
        try {
            ip.send(msg, 0, msg.length);
        } catch (IOException ignored) {
        }
    }

    /** Envoie un message à un instant précis (horloge System.nanoTime()). */
    public void send(byte[] msg, long timestampNanos) {
        if (port == null) return;
        if (timestampNanos - System.nanoTime() <= 500_000L) {
            sendNow(msg);
            return;
        }
        ensureSender();
        synchronized (queue) {
            queue.add(new Ev(timestampNanos, order++, msg));
            queue.notifyAll();
        }
    }

    public void noteOn(int channel, int note, int velocity, long ts) {
        send(new byte[]{(byte) (0x90 | ((channel - 1) & 0x0F)), (byte) note, (byte) velocity}, ts);
    }

    public void noteOff(int channel, int note, long ts) {
        send(new byte[]{(byte) (0x80 | ((channel - 1) & 0x0F)), (byte) note, 0}, ts);
    }

    /** Joue une note immédiatement (pré-écoute). */
    public void hit(int channel, int note, int velocity) {
        long now = System.nanoTime();
        noteOn(channel, note, velocity, now);
        noteOff(channel, note, now + 50_000_000L);
    }

    /** Annule les événements programmés mais pas encore émis. */
    public void flush() {
        synchronized (queue) {
            queue.clear();
            queue.notifyAll();
        }
        MidiInputPort ip = port;
        if (ip == null) return;
        try {
            ip.flush();
        } catch (IOException ignored) {
        }
    }

    // ---- noms ----

    private static String deviceName(MidiDeviceInfo info) {
        Bundle b = info.getProperties();
        String name = b.getString(MidiDeviceInfo.PROPERTY_NAME);
        if (name == null || name.isEmpty()) {
            String man = b.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER);
            String prod = b.getString(MidiDeviceInfo.PROPERTY_PRODUCT);
            name = ((man != null ? man + " " : "") + (prod != null ? prod : "")).trim();
        }
        if (name.isEmpty()) name = L.t("Périphérique MIDI ") + info.getId();
        return name;
    }

    private static String portName(MidiDeviceInfo info, int index) {
        for (MidiDeviceInfo.PortInfo pi : info.getPorts()) {
            if (pi.getType() == MidiDeviceInfo.PortInfo.TYPE_INPUT && pi.getPortNumber() == index) {
                return pi.getName();
            }
        }
        return null;
    }
}
