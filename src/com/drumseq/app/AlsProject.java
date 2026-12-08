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
 * souvent 5 à 20 Mo de XML, on ne garde que l'utile (tempo, pistes MIDI, pads du Drum Rack, clips, notes,
 * et pour les pistes audio : clips, fichier joué, calage au tempo).
 */
final class AlsProject {
    int tempo = 120;
    /** Tempo exact du projet (tempo est arrondi). */
    double tempoExact = 120;
    /** Pistes MIDI ayant des clips ou un Drum Rack. */
    final List<Track> tracks = new ArrayList<>();
    /** Pistes audio ayant des clips. */
    final List<Track> audioTracks = new ArrayList<>();

    static final class Track {
        String name = "";
        /** Position de la piste dans le projet (0 = première, toutes sortes de pistes comptées). */
        int index;
        boolean drum, audio;
        final List<Pad> pads = new ArrayList<>();
        final List<Clip> arrangement = new ArrayList<>();
        final List<Clip> session = new ArrayList<>();

        int clipCount() { return arrangement.size() + session.size(); }
    }

    static final class Pad {
        String name = "";
        int note = -1;
        /** Sample du pad (1er Simpler / Sampler) : fichier relatif au projet et chemin absolu, "" si aucun. */
        String sampleFile = "", sampleAbs = "";
        /** Portion jouée, en images (frames) du fichier ; -1 = tout. */
        long sampleStart = -1, sampleEnd = -1;
        double sampleRate, sampleVolume = 1;

        boolean hasSample() { return !sampleFile.isEmpty() || !sampleAbs.isEmpty(); }
    }

    static final class Clip {
        String name = "";
        double start, end, loopStart, loopEnd, startRel;
        boolean loopOn, disabled;
        /** {temps en temps (noires), note, vélocité} relatifs au contenu du clip. */
        final List<double[]> notes = new ArrayList<>();
        // clips audio
        boolean warped;
        /** Fichier joué : chemin relatif au dossier du projet, et chemin absolu au moment de l'enregistrement. */
        String file = "", absFile = "";
        /** Repères de calage {seconde dans le fichier, temps dans le clip}. */
        final List<double[]> warp = new ArrayList<>();
        // clips de Session : case (scène) et « follow action »
        /** N° de la case dans la colonne de la piste (0 = 1re scène), -1 pour l'arrangement. */
        int slot = -1;
        boolean followOn, followLinked = true;
        /** Live 11+ : interrupteur explicite ; sinon (Live 10) l'action est active si elle n'est pas « aucune ». */
        boolean followSwitch;
        /** Actions A / B (0 aucune, 1 Stop, 2 Rejouer, 3 Précédent, 4 Suivant, 5 Premier, 6 Dernier, 7 Au hasard, 8 Autre, 9 Saut). */
        int followA, followB, chanceA = 100, chanceB, jumpA = 1, jumpB = 1, loopIterations = 1;
        /** Délai de l'action en temps (noires), si elle n'est pas liée à la longueur du clip. */
        double followTime = 4;
    }

    static final int FA_NONE = 0, FA_STOP = 1, FA_AGAIN = 2, FA_PREV = 3, FA_NEXT = 4, FA_FIRST = 5,
            FA_LAST = 6, FA_ANY = 7, FA_OTHER = 8, FA_JUMP = 9;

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
    private int trackCount;

    private static final class Handler extends DefaultHandler {
        private final AlsProject p;
        private final ArrayList<String> stack = new ArrayList<>();
        private Track track;
        private int trackDepth = -1, drumDepth = -1, branchDepth = -1, clipDepth = -1;
        private boolean drumDone, tempoDone, clipArr, clipKeep;
        private Pad pad;
        /** Profondeur de la 1re zone de sample (MultiSamplePart) du pad en cours, -1 = aucune / déjà lue. */
        private int partDepth = -1;
        private boolean partDone;
        private Clip clip;
        private int key = -1;
        /** Case en cours dans la liste des cases de Session de la piste. */
        private int slot = -1;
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
                p.tempoExact = num(a, 120);
                p.tempo = (int) Math.round(p.tempoExact);
                tempoDone = true;
            }

            if (parent(1).equals("Tracks") && parent(2).equals("LiveSet")) p.trackCount++; // toute piste (MIDI, audio, groupe, retour)
            if ((tag.equals("MidiTrack") || tag.equals("AudioTrack")) && parent(1).equals("Tracks")) {
                track = new Track();
                track.audio = tag.equals("AudioTrack");
                track.index = p.trackCount - 1;
                trackDepth = depth;
                drumDepth = branchDepth = clipDepth = -1;
                drumDone = false;
                return;
            }
            if (track == null) return;

            if (tag.equals("ClipSlotList")) slot = -1;
            else if (tag.equals("ClipSlot") && parent(1).equals("ClipSlotList")) slot++;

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
                partDepth = -1;
                partDone = false;
            }
            if (pad != null && !partDone && partDepth < 0 && tag.equals("MultiSamplePart")) partDepth = depth;
            if (pad != null && partDepth > 0) {
                if (depth == partDepth + 1) {
                    switch (tag) {
                        case "SampleStart": pad.sampleStart = (long) num(a, -1); break;
                        case "SampleEnd": pad.sampleEnd = (long) num(a, -1); break;
                        case "Volume": pad.sampleVolume = num(a, 1); break;
                        default: break;
                    }
                } else if (depth == partDepth + 2 && parent(1).equals("SampleRef") && tag.equals("DefaultSampleRate")) {
                    pad.sampleRate = num(a, 0);
                } else if (depth == partDepth + 3 && parent(1).equals("FileRef") && parent(2).equals("SampleRef")) {
                    if (tag.equals("RelativePath")) pad.sampleFile = val(a);
                    else if (tag.equals("Path")) pad.sampleAbs = val(a);
                }
            }
            if (pad != null && depth == branchDepth + 2) {
                if (tag.equals("EffectiveName") && parent(1).equals("Name")) pad.name = val(a);
                else if (tag.equals("ReceivingNote") && parent(1).equals("BranchInfo")) {
                    pad.note = 128 - (int) num(a, 128 + 1); // Ableton stocke la note « à l'envers »
                }
            }
            // clips
            if ((tag.equals("MidiClip") || tag.equals("AudioClip")) && clipDepth < 0) {
                clipDepth = depth;
                clipArr = inStack("ArrangerAutomation");
                clipKeep = (clipArr || inStack("ClipSlotList")) && !inStack("TakeLanes") && !inStack("FreezeSequencer");
                clip = new Clip();
                clip.start = attrNum(a, "Time", 0);
                if (!clipArr) clip.slot = slot;
            }
            if (clip != null) {
                if (depth == clipDepth + 1) {
                    switch (tag) {
                        case "CurrentStart": clip.start = num(a, clip.start); break;
                        case "CurrentEnd": clip.end = num(a, clip.end); break;
                        case "Name": clip.name = val(a); break;
                        case "Disabled": clip.disabled = "true".equals(a.getValue("Value")); break;
                        case "IsWarped": clip.warped = "true".equals(a.getValue("Value")); break;
                        default: break;
                    }
                } else if (depth == clipDepth + 2 && tag.equals("WarpMarker") && parent(1).equals("WarpMarkers")) {
                    clip.warp.add(new double[]{attrNum(a, "SecTime", 0), attrNum(a, "BeatTime", 0)});
                } else if (depth == clipDepth + 3 && parent(1).equals("FileRef") && parent(2).equals("SampleRef")) {
                    if (tag.equals("RelativePath")) clip.file = val(a);
                    else if (tag.equals("Path")) clip.absFile = val(a);
                } else if (depth == clipDepth + 2 && parent(1).equals("FollowAction")) {
                    int v = (int) num(a, 0);
                    switch (tag) {
                        case "FollowActionEnabled":
                            clip.followSwitch = true;
                            clip.followOn = "true".equals(a.getValue("Value"));
                            break;
                        case "IsLinked": clip.followLinked = "true".equals(a.getValue("Value")); break;
                        case "FollowTime": clip.followTime = num(a, 4); break;
                        case "LoopIterations": clip.loopIterations = Math.max(1, v); break;
                        case "FollowActionA": clip.followA = v; break;
                        case "FollowActionB": clip.followB = v; break;
                        case "FollowChanceA": clip.chanceA = v; break;
                        case "FollowChanceB": clip.chanceB = v; break;
                        case "JumpIndexA": clip.jumpA = v; break;
                        case "JumpIndexB": clip.jumpB = v; break;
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
                if (!clip.followSwitch) {
                    clip.followOn = (clip.followA != FA_NONE && clip.chanceA > 0) || (clip.followB != FA_NONE && clip.chanceB > 0);
                }
                if (clipKeep && clip.loopEnd > clip.loopStart) (clipArr ? track.arrangement : track.session).add(clip);
                clip = null;
                clipDepth = -1;
            } else if (tag.equals("KeyTrack")) {
                if (clip != null && key >= 0 && key <= 127) {
                    for (double[] n : keyNotes) { n[1] = key; clip.notes.add(n); }
                }
                keyNotes.clear();
                key = -1;
            } else if (depth == partDepth) {
                partDepth = -1;
                partDone = true;
            } else if (depth == branchDepth) {
                if (pad.note >= 0 && pad.note <= 127) track.pads.add(pad);
                pad = null;
                branchDepth = -1;
            } else if (depth == drumDepth) {
                drumDepth = -1;
                drumDone = true;
            } else if (depth == trackDepth) {
                if (track.audio) { if (track.clipCount() > 0) p.audioTracks.add(track); }
                else if (track.clipCount() > 0 || track.drum) p.tracks.add(track);
                track = null;
                trackDepth = -1;
            }
        }
    }
}
