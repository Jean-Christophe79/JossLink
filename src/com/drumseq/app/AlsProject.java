package com.drumseq.app;

import org.xml.sax.Attributes;
import org.xml.sax.helpers.DefaultHandler;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

import javax.xml.parsers.SAXParserFactory;

/**
 * Lecture d'un projet Ableton Live (.als = XML compressé en gzip), en flux (SAX) : les projets font
 * souvent 5 à 20 Mo de XML, on ne garde que l'utile (tempo, pistes MIDI, pads du Drum Rack, clips, notes).
 */
final class AlsProject {
    int tempo = 120;
    final List<Track> tracks = new ArrayList<>();

    static final class Track {
        String name = "";
        boolean drum;
        final List<Pad> pads = new ArrayList<>();
        final List<Clip> arrangement = new ArrayList<>();
        final List<Clip> session = new ArrayList<>();

        int clipCount() { return arrangement.size() + session.size(); }
    }

    static final class Pad {
        String name = "";
        int note = -1;
    }

    static final class Clip {
        String name = "";
        double start, end, loopStart, loopEnd, startRel;
        boolean loopOn, disabled;
        /** {temps en temps (noires), note, vélocité} relatifs au contenu du clip. */
        final List<double[]> notes = new ArrayList<>();
    }

    static AlsProject read(InputStream raw) throws Exception {
        InputStream in = new BufferedInputStream(raw, 65536);
        in.mark(2);
        int b0 = in.read(), b1 = in.read();
        in.reset();
        if (b0 == 0x1f && b1 == 0x8b) in = new GZIPInputStream(in, 65536);
        else if (b0 != '<') throw new java.io.IOException(L.t("ce n'est pas un projet Ableton (.als)"));
        final AlsProject p = new AlsProject();
        SAXParserFactory f = SAXParserFactory.newInstance();
        f.setNamespaceAware(false);
        f.setValidating(false);
        f.newSAXParser().parse(in, new Handler(p));
        if (!p.sawLiveSet) throw new java.io.IOException(L.t("ce n'est pas un projet Ableton (.als)"));
        return p;
    }

    private boolean sawLiveSet;

    private static final class Handler extends DefaultHandler {
        private final AlsProject p;
        private final ArrayList<String> stack = new ArrayList<>();
        private Track track;
        private int trackDepth = -1, drumDepth = -1, branchDepth = -1, clipDepth = -1;
        private boolean drumDone, tempoDone, clipArr, clipKeep;
        private Pad pad;
        private Clip clip;
        private int key = -1;
        /** Notes du KeyTrack en cours (la MidiKey arrive après les notes). */
        private final List<double[]> keyNotes = new ArrayList<>();

        Handler(AlsProject p) { this.p = p; }

        private String parent(int up) {
            int i = stack.size() - 1 - up;
            return i >= 0 ? stack.get(i) : "";
        }

        private boolean inStack(String tag) { return stack.contains(tag); }

        private static double num(Attributes a, double def) {
            String v = a.getValue("Value");
            if (v == null) return def;
            try { return Double.parseDouble(v); } catch (NumberFormatException e) { return def; }
        }

        @Override
        public void startElement(String uri, String local, String qName, Attributes a) {
            String tag = qName != null && !qName.isEmpty() ? qName : local;
            stack.add(tag);
            int depth = stack.size();
            if (tag.equals("LiveSet")) p.sawLiveSet = true;

            if (!tempoDone && tag.equals("Manual") && parent(1).equals("Tempo")
                    && (inStack("MasterTrack") || inStack("MainTrack"))) {
                p.tempo = (int) Math.round(num(a, 120));
                tempoDone = true;
            }

            if (tag.equals("MidiTrack") && parent(1).equals("Tracks")) {
                track = new Track();
                trackDepth = depth;
                drumDepth = branchDepth = clipDepth = -1;
                drumDone = false;
                return;
            }
            if (track == null) return;

            if (depth == trackDepth + 2 && tag.equals("EffectiveName") && parent(1).equals("Name")) {
                track.name = val(a);
            }
            // pads du premier Drum Rack de la piste
            if (tag.equals("DrumGroupDevice") && !drumDone && drumDepth < 0) {
                track.drum = true;
                drumDepth = depth;
            }
            if (drumDepth > 0 && tag.equals("DrumBranch") && parent(1).equals("Branches") && depth == drumDepth + 2) {
                pad = new Pad();
                branchDepth = depth;
            }
            if (pad != null && depth == branchDepth + 2) {
                if (tag.equals("EffectiveName") && parent(1).equals("Name")) pad.name = val(a);
                else if (tag.equals("ReceivingNote") && parent(1).equals("BranchInfo")) {
                    pad.note = 128 - (int) num(a, 128 + 1); // Ableton stocke la note « à l'envers »
                }
            }
            // clips
            if (tag.equals("MidiClip") && clipDepth < 0) {
                clipDepth = depth;
                clipArr = inStack("ArrangerAutomation");
                clipKeep = (clipArr || inStack("ClipSlotList")) && !inStack("TakeLanes");
                clip = new Clip();
                clip.start = attrNum(a, "Time", 0);
            }
            if (clip != null) {
                if (depth == clipDepth + 1) {
                    switch (tag) {
                        case "CurrentStart": clip.start = num(a, clip.start); break;
                        case "CurrentEnd": clip.end = num(a, clip.end); break;
                        case "Name": clip.name = val(a); break;
                        case "Disabled": clip.disabled = "true".equals(a.getValue("Value")); break;
                        default: break;
                    }
                } else if (depth == clipDepth + 2 && parent(1).equals("Loop")) {
                    switch (tag) {
                        case "LoopStart": clip.loopStart = num(a, 0); break;
                        case "LoopEnd": clip.loopEnd = num(a, 0); break;
                        case "StartRelative": clip.startRel = num(a, 0); break;
                        case "LoopOn": clip.loopOn = "true".equals(a.getValue("Value")); break;
                        default: break;
                    }
                }
                if (tag.equals("KeyTrack")) { key = -1; keyNotes.clear(); }
                if (tag.equals("MidiKey") && parent(1).equals("KeyTrack")) key = (int) num(a, -1);
                if (tag.equals("MidiNoteEvent") && !"false".equals(a.getValue("IsEnabled"))) {
                    keyNotes.add(new double[]{attrNum(a, "Time", 0), -1, attrNum(a, "Velocity", 100)});
                }
            }
        }

        private static String val(Attributes a) {
            String v = a.getValue("Value");
            return v == null ? "" : v.trim();
        }

        private static double attrNum(Attributes a, String n, double def) {
            String v = a.getValue(n);
            if (v == null) return def;
            try { return Double.parseDouble(v); } catch (NumberFormatException e) { return def; }
        }

        @Override
        public void endElement(String uri, String local, String qName) {
            int depth = stack.size();
            String tag = stack.remove(depth - 1);
            if (track == null) return;
            if (depth == clipDepth) {
                if (clipKeep && clip.loopEnd > clip.loopStart) (clipArr ? track.arrangement : track.session).add(clip);
                clip = null;
                clipDepth = -1;
            } else if (tag.equals("KeyTrack")) {
                if (clip != null && key >= 0 && key <= 127) {
                    for (double[] n : keyNotes) { n[1] = key; clip.notes.add(n); }
                }
                keyNotes.clear();
                key = -1;
            } else if (depth == branchDepth) {
                if (pad.note >= 0 && pad.note <= 127) track.pads.add(pad);
                pad = null;
                branchDepth = -1;
            } else if (depth == drumDepth) {
                drumDepth = -1;
                drumDone = true;
            } else if (depth == trackDepth) {
                if (track.clipCount() > 0 || track.drum) p.tracks.add(track);
                track = null;
                trackDepth = -1;
            }
        }
    }
}
