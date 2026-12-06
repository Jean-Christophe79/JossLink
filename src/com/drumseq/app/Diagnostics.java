package com.drumseq.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiManager;
import android.os.Build;

/** Rapport texte de tout ce qu'Android voit côté MIDI et USB. */
@SuppressWarnings("deprecation")
public final class Diagnostics {

    public static String report(Context ctx) {
        StringBuilder sb = new StringBuilder();
        PackageManager pm = ctx.getPackageManager();
        sb.append("Android ").append(Build.VERSION.RELEASE)
          .append(" (API ").append(Build.VERSION.SDK_INT).append(") · ")
          .append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append(L.t("Support MIDI : ")).append(yes(pm.hasSystemFeature(PackageManager.FEATURE_MIDI))).append('\n');
        sb.append(L.t("Support USB hôte (OTG) : ")).append(yes(pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST))).append("\n\n");

        // --- MIDI vu par Android
        sb.append(L.t("== Périphériques MIDI (MidiManager) ==\n"));
        MidiManager mm = (MidiManager) ctx.getSystemService(Context.MIDI_SERVICE);
        if (mm == null) {
            sb.append(L.t("MidiManager indisponible\n"));
        } else {
            MidiDeviceInfo[] infos = mm.getDevices();
            if (infos.length == 0) sb.append(L.t("(aucun)\n"));
            for (MidiDeviceInfo info : infos) {
                String name = info.getProperties().getString(MidiDeviceInfo.PROPERTY_NAME);
                sb.append("• ").append(name).append("  [").append(type(info.getType())).append("]\n")
                  .append(L.t("   sorties utilisables (in ports) : ")).append(info.getInputPortCount())
                  .append(L.t("  · entrées (out ports) : ")).append(info.getOutputPortCount()).append('\n');
            }
        }

        // --- USB brut
        sb.append(L.t("\n== Périphériques USB branchés ==\n"));
        UsbManager um = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        if (um == null) {
            sb.append(L.t("UsbManager indisponible\n"));
        } else if (um.getDeviceList().isEmpty()) {
            sb.append(L.t("(aucun) → le téléphone ne voit RIEN sur l'USB :\n"))
              .append(L.t("   - OTG désactivé ? (Paramètres > Connexions)\n"))
              .append(L.t("   - hub qui ne passe pas en mode hôte / pas alimenté ?\n"))
              .append(L.t("   - essaie l'interface MIDI branchée directement\n"))
              .append(L.t("     (adaptateur USB-C → USB-A simple)\n"));
        } else {
            for (UsbDevice d : um.getDeviceList().values()) {
                sb.append("• ").append(String.format("%04X:%04X", d.getVendorId(), d.getProductId()));
                String prod = null, man = null;
                try { prod = d.getProductName(); man = d.getManufacturerName(); } catch (Exception ignored) { }
                if (man != null) sb.append("  ").append(man);
                if (prod != null) sb.append("  ").append(prod);
                sb.append(L.t("  (classe ")).append(d.getDeviceClass()).append(")\n");
                boolean midiIf = false;
                for (int i = 0; i < d.getInterfaceCount(); i++) {
                    UsbInterface itf = d.getInterface(i);
                    sb.append(L.t("   interface ")).append(i).append(L.t(" : classe ")).append(itf.getInterfaceClass())
                      .append(L.t(" / sous-classe ")).append(itf.getInterfaceSubclass())
                      .append(" · ").append(itf.getEndpointCount()).append(L.t(" endpoints"));
                    if (itf.getInterfaceClass() == 1 && itf.getInterfaceSubclass() == 3) {
                        sb.append(L.t("  ← MIDI standard"));
                        midiIf = true;
                    } else if (itf.getInterfaceClass() == 255) {
                        sb.append(L.t("  ← propriétaire"));
                    } else if (itf.getInterfaceClass() == 9) {
                        sb.append(L.t("  ← hub"));
                    }
                    sb.append('\n');
                }
                if (!midiIf && d.getDeviceClass() != 9) {
                    sb.append(L.t("   ⚠ pas d'interface MIDI standard : Android ne la verra pas comme MIDI\n"));
                }
            }
        }
        return sb.toString();
    }

    private static String yes(boolean b) { return b ? L.t("oui") : L.t("NON"); }

    private static String type(int t) {
        switch (t) {
            case MidiDeviceInfo.TYPE_USB: return "USB";
            case MidiDeviceInfo.TYPE_VIRTUAL: return L.t("virtuel");
            case MidiDeviceInfo.TYPE_BLUETOOTH: return "Bluetooth";
            default: return "type " + t;
        }
    }

    private Diagnostics() { }
}
