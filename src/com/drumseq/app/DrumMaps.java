package com.drumseq.app;

import java.util.HashMap;
import java.util.Map;

/**
 * Tables de notes MIDI des boîtes à rythme courantes, rangées dans l'ordre des
 * 32 instruments de l'appli :
 * Kick, Snare, HH Open, HH Closed, Clap, Crash, Low Tom, Mid Tom, High Tom,
 * Hi Timbale, Lo Timbale, Ride, Rim Shot, Cowbell, Tambourine, Shaker, Claves, Conga,
 * Kick 2, Snare 2, Snare 3, Low Tom 2, Mid Tom 2, High Tom 2, Crash 2, China, Ride Bell,
 * Pedal HH, Low Conga, Agogo, Bongo, Wood Block.
 * Les tables ci-dessous donnent les 12 premiers ; les suivants sont cherchés dans
 * le tableau des sons de la machine (voir EXTRAS).
 *
 * -1 = la machine n'a pas ce son (rien n'est envoyé en MIDI).
 * Quand une machine n'a pas l'instrument mais un son voisin, on le met à la
 * place et on le renomme (ex. Rim Shot, Cowbell, Claves).
 *
 * Servent à deux choses :
 *  - préréglage du kit (Config) : quelles notes envoyer à la machine ;
 *  - import de fichiers MIDI : quelles notes du fichier correspondent à quel instrument.
 *
 * Sources : manuels / MIDI implementation Roland (TR-8, TR-8S, TR-6S, TR-06),
 * cartes MIDI Roland TR et Behringer RD (notebook.zoeblade.com), manuel Korg Volca Beats,
 * General MIDI niveau 1 (canal 10).
 */
public final class DrumMaps {

    public static final class Machine {
        public final String name;
        public final int channel;
        public int[] notes;
        /** Noms d'instruments propres à la machine (null = nom standard). */
        public String[] names;
        /** Autres notes reconnues à l'import : {note, instrument, note, instrument…}. */
        public final int[] aliases;

        Machine(String name, int channel, int[] notes, String[] names, int[] aliases) {
            this.name = name;
            this.channel = channel;
            this.notes = notes;
            this.names = names;
            this.aliases = aliases;
        }

        /** Kit prêt à l'emploi pour cette machine. */
        public Kit toKit() {
            Kit k = new Kit();
            k.name = name;
            k.channel = channel;
            k.notes = notes.clone();
            for (int i = 0; i < Kit.SIZE; i++) {
                if (names != null && names[i] != null) k.names[i] = names[i];
            }
            return k;
        }
    }

    private static final String N = null;

    /** Notes General MIDI supplémentaires (reconnues à l'import pour toutes les tables). */
    private static final int[] GM_ALIASES = {
            35, 0,          // Acoustic Bass Drum → Kick
            40, 1,          // Electric Snare → Snare
            44, 3,          // Pedal Hi-Hat → HH Closed
            41, 6, 43, 6,   // Low Floor / High Floor Tom → Low Tom
            45, 6,          // Low Tom
            48, 7,          // Hi-Mid Tom → Mid Tom
            52, 5, 55, 5, 57, 5, // China, Splash, Crash 2 → Crash
            53, 11, 59, 11, // Ride Bell, Ride 2 → Ride
    };

    public static final Machine[] MACHINES = {
            new Machine("General MIDI", 10,
                    new int[]{36, 38, 46, 42, 39, 49, 45, 47, 50, 65, 66, 51}, null,
                    new int[]{}),
            // Drum Rack Ableton (noms Ableton : C1 = 36) : Kick C1, Snare C#1 (ou D1),
            // Clap D#1, HH fermé F#1, HH ouvert A#1, Crash C#2.
            new Machine("Ableton Drum Rack", 10,
                    new int[]{36, 37, 46, 42, 39, 49, 45, 47, 50, 65, 66, 51}, null,
                    new int[]{38, 1, 40, 1}),
            new Machine("Roland TR-626", 10,
                    new int[]{36, 38, 46, 42, 39, 49, 43, 47, 50, 65, 66, 51}, null,
                    new int[]{35, 0, 40, 1, 58, 1, 41, 6, 45, 7, 48, 8, 52, 5, 53, 11}),
            new Machine("Roland TR-707 / TR-727", 10,
                    new int[]{36, 38, 46, 42, 39, 49, 43, 47, 50, 65, 66, 51}, null,
                    new int[]{35, 0, 40, 1, 41, 6, 45, 7, 48, 8}),
            new Machine("Roland TR-505", 10,
                    new int[]{35, 38, 46, 42, 39, 49, 41, 45, 48, 65, 63, 51},
                    new String[]{N, N, N, N, N, N, N, N, N, "Timbale", "Lo Conga", N},
                    new int[]{36, 0, 40, 1, 43, 6, 47, 7, 50, 8, 62, 9}),
            new Machine("Roland TR-909", 10,
                    new int[]{36, 38, 46, 42, 39, 49, 43, 47, 50, 37, -1, 51},
                    new String[]{N, N, N, N, N, N, N, N, N, "Rim Shot", "—", N},
                    new int[]{35, 0, 40, 1, 41, 6, 45, 7, 48, 8, 44, 3}),
            new Machine("Roland TR-8", 10,
                    new int[]{36, 38, 46, 42, 39, 49, 43, 47, 50, 37, -1, 51},
                    new String[]{N, N, N, N, N, N, N, N, N, "Rim Shot", "—", N},
                    new int[]{35, 0, 40, 1, 41, 6, 45, 7, 48, 8, 44, 3}),
            new Machine("Roland TR-8S", 10,
                    new int[]{36, 38, 46, 42, 39, 49, 43, 47, 50, 37, -1, 51},
                    new String[]{N, N, N, N, N, N, N, N, N, "Rim Shot", "—", N},
                    new int[]{35, 0, 40, 1, 41, 6, 45, 7, 48, 8, 44, 3}),
            new Machine("Roland TR-6S", 10,
                    new int[]{36, 38, 46, 42, -1, -1, 43, -1, 50, -1, -1, -1},
                    new String[]{N, N, N, N, "—", "—", N, "—", N, "—", "—", "—"},
                    new int[]{35, 0, 40, 1, 41, 6, 48, 8}),
            new Machine("Roland TR-06 (606)", 10,
                    new int[]{36, 38, 46, 42, -1, 49, 47, -1, 50, -1, -1, -1},
                    new String[]{N, N, N, N, "—", "Cymbal", N, "—", N, "—", "—", "—"},
                    new int[]{35, 0, 40, 1, 44, 3, 45, 6, 48, 8}),
            new Machine("Behringer RD-6 (606)", 10,
                    new int[]{36, 40, 46, 42, 39, 51, 45, -1, 50, -1, -1, -1},
                    new String[]{N, N, N, N, N, "Cymbal", N, "—", N, "—", "—", "—"},
                    new int[]{}),
            new Machine("Behringer RD-8 (808)", 10,
                    new int[]{36, 40, 46, 42, 39, 51, 45, 47, 50, 56, 37, -1},
                    new String[]{N, N, N, N, N, "Cymbal", N, N, N, "Cowbell", "Rim Shot", "—"},
                    new int[]{}),
            new Machine("Behringer RD-9 (909)", 10,
                    new int[]{36, 38, 46, 42, 39, 49, 45, 47, 50, 37, -1, 51},
                    new String[]{N, N, N, N, N, N, N, N, N, "Rim Shot", "—", N},
                    new int[]{}),
            new Machine("Behringer RD-78 (CR-78)", 10,
                    new int[]{36, 40, 80, 46, 39, 49, 64, 61, 60, 56, 75, 54},
                    new String[]{N, N, "Metal Beat", "Hi-Hat", N, "Cymbal", "Low Conga",
                            "Low Bongo", "High Bongo", "Cowbell", "Claves", "Tambourine"},
                    new int[]{37, 1, 70, 3, 73, 11}),
            new Machine("Korg Volca Beats", 10,
                    new int[]{36, 38, 46, 42, 39, 49, 43, -1, 50, 67, 75, -1},
                    new String[]{N, N, N, N, N, N, N, "—", N, "Agogo", "Claves", "—"},
                    new int[]{}),
    };

    // ------------------------------------------------------------------ noms des sons

    private static final String GM_SOUNDS = "35 Acoustic Bass Drum|36 Bass Drum 1|37 Side Stick|38 Acoustic Snare|"
            + "39 Hand Clap|40 Electric Snare|41 Low Floor Tom|42 Closed Hi-Hat|43 High Floor Tom|44 Pedal Hi-Hat|"
            + "45 Low Tom|46 Open Hi-Hat|47 Low-Mid Tom|48 Hi-Mid Tom|49 Crash Cymbal 1|50 High Tom|51 Ride Cymbal 1|"
            + "52 Chinese Cymbal|53 Ride Bell|54 Tambourine|55 Splash Cymbal|56 Cowbell|57 Crash Cymbal 2|58 Vibraslap|"
            + "59 Ride Cymbal 2|60 Hi Bongo|61 Low Bongo|62 Mute Hi Conga|63 Open Hi Conga|64 Low Conga|"
            + "65 High Timbale|66 Low Timbale|67 High Agogo|68 Low Agogo|69 Cabasa|70 Maracas|71 Short Whistle|"
            + "72 Long Whistle|73 Short Guiro|74 Long Guiro|75 Claves|76 Hi Wood Block|77 Low Wood Block|"
            + "78 Mute Cuica|79 Open Cuica|80 Mute Triangle|81 Open Triangle";

    private static final String TR909_SOUNDS = "35 Bass Drum|36 Bass Drum|37 Rim Shot|38 Snare|39 Hand Clap|40 Snare|"
            + "41 Low Tom|42 Closed Hi-Hat|43 Low Tom|44 Closed Hi-Hat|45 Mid Tom|46 Open Hi-Hat|47 Mid Tom|"
            + "48 Hi Tom|49 Crash|50 Hi Tom|51 Ride";

    private static final String TR8S_SOUNDS = "35 Bass Drum (alt)|36 Bass Drum|37 Rim Shot|38 Snare|39 Hand Clap|"
            + "40 Snare (alt)|41 Low Tom (alt)|42 Closed Hi-Hat|43 Low Tom|44 Closed Hi-Hat (alt)|45 Mid Tom (alt)|"
            + "46 Open Hi-Hat|47 Mid Tom|48 Hi Tom (alt)|49 Crash|50 Hi Tom|51 Ride|54 Hand Clap (alt)|"
            + "56 Rim Shot (alt)|58 Open Hi-Hat (alt)|61 Crash (alt)|63 Ride (alt)";

    /** Sons d'une machine, d'après les tableaux MIDI des fabricants : « note nom|note nom… ». */
    private static String soundSpec(String machine) {
        switch (machine) {
            case "Roland TR-626":
                return "35 Bass Drum 1|36 Bass Drum 2|37 Rim Shot|38 Snare 1|39 Hand Clap|40 Snare 2|41 Low Tom 1|"
                        + "42 Closed Hi-Hat|43 Low Tom 2|45 Mid Tom 1|46 Open Hi-Hat|47 Mid Tom 2|48 Hi Tom 1|"
                        + "49 Crash|50 Hi Tom 2|51 Ride|52 China|53 Cup|54 Tambourine|56 Cowbell|58 Snare 3|"
                        + "62 Hi Conga Mute|63 Hi Conga Open|64 Low Conga|65 Hi Timbale|66 Low Timbale|"
                        + "67 Hi Agogo|68 Low Agogo|69 Shaker|75 Claves";
            case "Roland TR-707 / TR-727":
                return "35 Bass Drum 1|36 Bass Drum 2|37 Rim Shot|38 Snare 1|39 Hand Clap|40 Snare 2|41 Low Tom|"
                        + "42 Closed Hi-Hat|43 Low Tom|44 Closed Hi-Hat|45 Mid Tom|46 Open Hi-Hat|47 Mid Tom|"
                        + "48 Hi Tom|49 Crash|50 Hi Tom|51 Ride|54 Tambourine|56 Cowbell|60 Hi Bongo|61 Low Bongo|"
                        + "62 Hi Conga Mute|63 Hi Conga Open|64 Low Conga|65 Hi Timbale|66 Low Timbale|"
                        + "67 Hi Agogo|68 Low Agogo|69 Cabasa|70 Maracas|71 Short Whistle|72 Long Whistle|"
                        + "73 Quijada|74 Star Chime";
            case "Roland TR-505":
                return "35 Bass Drum|37 Rim Shot|38 Snare|39 Hand Clap|41 Low Tom|42 Closed Hi-Hat|45 Mid Tom|"
                        + "46 Open Hi-Hat|48 Hi Tom|49 Crash|51 Ride|62 Hi Conga|63 Low Conga|65 Timbale|"
                        + "67 Hi Cowbell|68 Low Cowbell";
            case "Roland TR-909":
                return TR909_SOUNDS;
            case "Roland TR-8":
                return TR909_SOUNDS + "|54 Tambourine (7X7)|56 Cowbell (7X7)";
            case "Roland TR-8S":
                return TR8S_SOUNDS;
            case "Roland TR-6S":
                return "35 Bass Drum (alt)|36 Bass Drum|38 Snare|40 Snare (alt)|41 Low Tom (alt)|42 Closed Hi-Hat|"
                        + "43 Low Tom|44 Closed Hi-Hat (alt)|46 Open Hi-Hat|48 Hi Tom (alt)|50 Hi Tom|58 Open Hi-Hat (alt)";
            case "Roland TR-06 (606)":
                return "35 Bass Drum|36 Bass Drum|38 Snare|40 Snare|42 Closed Hi-Hat|44 Closed Hi-Hat|45 Low Tom|"
                        + "46 Open Hi-Hat|47 Low Tom|48 Hi Tom|49 Cymbal|50 Hi Tom";
            case "Behringer RD-6 (606)":
                return "36 Bass Drum|39 Hand Clap|40 Snare|42 Closed Hi-Hat|45 Low Tom|46 Open Hi-Hat|50 Hi Tom|51 Cymbal";
            case "Behringer RD-8 (808)":
                return "36 Bass Drum|37 Rim Shot / Claves|39 Hand Clap / Maracas|40 Snare|42 Closed Hi-Hat|"
                        + "45 Low Tom / Low Conga|46 Open Hi-Hat|47 Mid Tom / Mid Conga|50 Hi Tom / Hi Conga|"
                        + "51 Cymbal|56 Cowbell";
            case "Behringer RD-9 (909)":
                return "36 Bass Drum|37 Rim Shot|38 Snare|39 Hand Clap|42 Closed Hi-Hat|45 Low Tom|46 Open Hi-Hat|"
                        + "47 Mid Tom|49 Crash|50 Hi Tom|51 Ride";
            case "Behringer RD-78 (CR-78)":
                return "36 Bass Drum|37 Rim Shot|39 Hand Clap|40 Snare|46 Hi-Hat|49 Cymbal|54 Tambourine|56 Cowbell|"
                        + "60 High Bongo|61 Low Bongo|64 Low Conga|70 Maracas|73 Guiro|75 Claves|80 Metal Beat";
            case "Korg Volca Beats":
                return "36 Kick|38 Snare|39 Clap|42 Closed Hi-Hat|43 Low Tom|46 Open Hi-Hat|49 Crash|50 Hi Tom|"
                        + "67 Agogo|75 Claves";
            default: // General MIDI, Ableton Drum Rack, kit perso
                return GM_SOUNDS;
        }
    }

    private static final Map<String, Map<Integer, String>> SOUNDS = new HashMap<>();

    /** Note → nom du son pour la machine (ou General MIDI si la machine est inconnue). */
    public static synchronized Map<Integer, String> sounds(String machine) {
        String key = resolve(machine == null ? "" : machine);
        Map<Integer, String> m = SOUNDS.get(key);
        if (m == null) {
            m = new java.util.TreeMap<>();
            for (String e : soundSpec(key).split("\\|")) {
                int sp = e.indexOf(' ');
                m.put(Integer.parseInt(e.substring(0, sp)), e.substring(sp + 1));
            }
            SOUNDS.put(key, m);
        }
        return m;
    }

    /** Instruments 13 à 32 : nom standard, puis mots cherchés (par ordre de préférence) dans les sons de la machine. */
    private static final String[][] EXTRAS = {
            {"Rim Shot", "rim", "side stick"},
            {"Cowbell", "cowbell"},
            {"Tambourine", "tambourine"},
            {"Shaker", "shaker", "maraca", "cabasa"},
            {"Claves", "clave"},
            {"Conga", "hi conga open", "open hi conga", "hi conga", "conga"},
            {"Kick 2", "bass drum", "kick"},
            {"Snare 2", "electric snare", "snare"},
            {"Snare 3", "snare"},
            {"Low Tom 2", "low floor tom", "low tom"},
            {"Mid Tom 2", "low-mid tom", "mid tom"},
            {"High Tom 2", "hi-mid tom", "high floor tom", "hi tom", "high tom"},
            {"Crash 2", "crash cymbal 2", "splash", "crash"},
            {"China", "china", "chinese"},
            {"Ride Bell", "ride bell", "cup", "ride"},
            {"Pedal HH", "pedal", "closed hi-hat"},
            {"Low Conga", "low conga"},
            {"Agogo", "agogo"},
            {"Bongo", "hi bongo", "high bongo", "bongo"},
            {"Wood Block", "wood block", "triangle", "guiro", "whistle"},
    };

    static {
        // complète chaque machine jusqu'à Kit.SIZE instruments avec les sons qu'elle possède (sinon « — »)
        for (Machine m : MACHINES) {
            int n0 = m.notes.length;
            int[] notes = java.util.Arrays.copyOf(m.notes, Kit.SIZE);
            String[] names = m.names == null ? new String[Kit.SIZE] : java.util.Arrays.copyOf(m.names, Kit.SIZE);
            Map<Integer, String> snd = sounds(m.name);
            java.util.Set<Integer> used = new java.util.HashSet<>();
            for (int i = 0; i < n0; i++) used.add(notes[i]);
            for (int j = 0; j < Kit.SIZE - n0 && j < EXTRAS.length; j++) {
                int found = -1;
                outer:
                for (int w = 1; w < EXTRAS[j].length; w++) {
                    for (Map.Entry<Integer, String> e : snd.entrySet()) {
                        String nm = e.getValue().toLowerCase(java.util.Locale.ROOT);
                        if (nm.contains(EXTRAS[j][w]) && !nm.contains("mute") && !used.contains(e.getKey())) {
                            found = e.getKey();
                            break outer;
                        }
                    }
                }
                notes[n0 + j] = found;
                if (found >= 0) used.add(found);
                names[n0 + j] = found >= 0 ? EXTRAS[j][0] : "—";
            }
            m.notes = notes;
            m.names = names;
        }
    }

    /** Retrouve la machine d'un nom de kit : exact, sinon nom court (« TR-626 », « Mon RD-8 »…), le plus long gagne. */
    private static String resolve(String kitName) {
        String up = kitName.toUpperCase(java.util.Locale.ROOT);
        String best = kitName;
        int bestLen = 0;
        for (Machine m : MACHINES) {
            if (m.name.equalsIgnoreCase(kitName)) return m.name;
            String full = m.name.toUpperCase(java.util.Locale.ROOT);
            for (String part : full.replaceAll("[()/]", " ").split("\\s+")) {
                if (part.length() < 4 || !part.matches(".*\\d.*")) continue; // TR-626, RD-8, CR-78, 707…
                java.util.regex.Matcher mm = java.util.regex.Pattern
                        .compile("(^|[^A-Z0-9])" + java.util.regex.Pattern.quote(part) + "($|[^A-Z0-9])").matcher(up);
                if (mm.find() && part.length() > bestLen) { best = m.name; bestLen = part.length(); }
            }
        }
        if (bestLen == 0 && up.contains("VOLCA")) return "Korg Volca Beats";
        return best;
    }

    /** Machine correspondant à un nom de kit (General MIDI si inconnue). */
    public static Machine machine(String kitName) {
        String r = resolve(kitName == null ? "" : kitName);
        for (Machine m : MACHINES) if (m.name.equals(r)) return m;
        return MACHINES[0];
    }

    public static String[] names() {
        String[] s = new String[MACHINES.length];
        for (int i = 0; i < s.length; i++) s[i] = MACHINES[i].name;
        return s;
    }

    /**
     * Table « note du fichier → instrument » pour l'import.
     * Priorité : notes de la machine > ses autres notes > General MIDI.
     */
    public static Map<Integer, Integer> importMap(Machine m) {
        Map<Integer, Integer> map = new HashMap<>();
        Machine gm = MACHINES[0];
        putPairs(map, GM_ALIASES);
        putNotes(map, gm.notes);
        putPairs(map, m.aliases);
        putNotes(map, m.notes);
        return map;
    }

    /** Table d'import à partir des notes d'un kit (« notes réglées dans Config »). */
    public static Map<Integer, Integer> importMap(Kit k) {
        return importMap(k.notes);
    }

    /** Table d'import exacte : une note par instrument (table perso), sans autre alias. */
    public static Map<Integer, Integer> importMap(int[] notes) {
        Map<Integer, Integer> map = new HashMap<>();
        putNotes(map, notes);
        return map;
    }

    private static void putNotes(Map<Integer, Integer> map, int[] notes) {
        // à l'envers : si deux instruments ont la même note, le premier gagne
        for (int i = notes.length - 1; i >= 0; i--) if (notes[i] >= 0) map.put(notes[i], i);
    }

    private static void putPairs(Map<Integer, Integer> map, int[] pairs) {
        for (int i = 0; i + 1 < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
    }
}
