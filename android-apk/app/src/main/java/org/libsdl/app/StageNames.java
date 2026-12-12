package org.libsdl.app;

/**
 * Turns the game's stage id ("ActD_MykonosAct1") into what the header shows ("APOTOS", "DAY ACT 1").
 *
 * Only what the id itself says is used. The place table holds the tokens found in this libmain.so;
 * an id that is not fully understood is shown raw and never guessed. No Android imports.
 */
final class StageNames {
    static final int KIND_NONE = 0;       // null or empty id
    static final int KIND_TOWN = 1;       // Town_<place>, Town_<place>_Night
    static final int KIND_ENTRANCE = 2;   // Town_<place>ETF...
    static final int KIND_LAB = 3;        // Town_EULabo, Town_PetraLabo
    static final int KIND_DAY_ACT = 4;    // ActD_...
    static final int KIND_NIGHT_ACT = 5;  // ActN_...
    static final int KIND_ACT = 6;        // Act_... (day/night not in the id)
    static final int KIND_BOSS = 7;       // Boss...
    static final int KIND_EVENT = 8;      // Event_...
    static final int KIND_UNKNOWN = 9;    // anything else: shown raw

    static final class Info {
        final String raw;        // the id as read, or null
        final int kind;
        final String place;      // "Apotos" ... or null when the id names no known place
        final String title;      // header big text
        final String subtitle;   // header small text, upper case, or ""
        final String accent;     // the part of subtitle drawn in the accent colour, or ""
        final int nightHint;     // -1 unknown, 0 day, 1 night (from the id only)

        Info(String raw, int kind, String place, String title, String subtitle, String accent,
             int nightHint) {
            this.raw = raw;
            this.kind = kind;
            this.place = place;
            this.title = title;
            this.subtitle = subtitle;
            this.accent = accent;
            this.nightHint = nightHint;
        }
    }

    private static final Info NONE = new Info(null, KIND_NONE, null, "NO STAGE", "", "", -1);

    /** Id token, place. A token ending in "Labo" is a lab. */
    private static final String[][] PLACES = {
        {"Mykonos", "Apotos"},
        {"Africa", "Mazuri"},
        {"EU", "Spagonia"},
        {"EuropeanCity", "Spagonia"},
        {"EULabo", "Spagonia"},
        {"China", "Chun-nan"},
        {"Snow", "Holoska"},
        {"Petra", "Shamar"},
        {"PetraCapital", "Shamar"},
        {"PetraLabo", "Shamar"},
        {"NY", "Empire City"},
        {"NYCity", "Empire City"},
        {"Beach", "Adabat"},
        {"SouthEastAsia", "Adabat"},
        {"EggmanLand", "Eggmanland"},
        {"EggManBase", "Eggmanland"},
    };

    private StageNames() {}

    /** Never null, never throws. */
    static Info parse(String stageId) {
        if (stageId == null || stageId.isEmpty()) {
            return NONE;
        }
        try {
            Info info = understand(stageId);
            if (info != null) {
                return info;
            }
        } catch (RuntimeException ignored) {
            // Falls through to the raw form.
        }
        return new Info(stageId, KIND_UNKNOWN, null, stageId, "", "", -1);
    }

    /** Null when the id is not fully understood. */
    private static Info understand(String id) {
        if (id.startsWith("Boss")) {
            return new Info(id, KIND_BOSS, null, upper(id), "BOSS", "BOSS", -1);
        }
        if (id.startsWith("Event_")) {
            return new Info(id, KIND_EVENT, null, id, "EVENT", "EVENT", -1);
        }
        if (id.startsWith("Town_")) {
            return town(id, id.substring(5));
        }
        if (id.startsWith("ActD_")) {
            return act(id, id.substring(5), KIND_DAY_ACT, 0);
        }
        if (id.startsWith("ActN_")) {
            return act(id, id.substring(5), KIND_NIGHT_ACT, 1);
        }
        if (id.startsWith("Act_")) {
            return act(id, id.substring(4), KIND_ACT, -1);
        }
        return null;
    }

    private static Info town(String id, String rest) {
        int token = longestToken(rest);
        if (token < 0) {
            return null;
        }
        String place = PLACES[token][1];
        boolean lab = PLACES[token][0].endsWith("Labo");
        String tail = rest.substring(PLACES[token][0].length());
        int kind = lab ? KIND_LAB : KIND_TOWN;
        String word = lab ? "LAB" : "TOWN";
        if (!lab && tail.startsWith("ETF")) {
            kind = KIND_ENTRANCE;
            word = "ENTRANCE";
            tail = tail.substring(3);
        }
        int night;
        if (tail.isEmpty()) {
            night = -1;
        } else if (tail.equals("_Night")) {
            night = 1;
        } else {
            return null;
        }
        return new Info(id, kind, place, upper(place), word, word, night);
    }

    private static Info act(String id, String rest, int kind, int night) {
        String word = "ACT";
        boolean sub = false;
        boolean mission = false;
        if (rest.startsWith("Sub")) {
            word = "SUB";
            sub = true;
            rest = rest.substring(3);
        } else if (rest.startsWith("Mission_")) {
            word = "MISSION";
            mission = true;
            rest = rest.substring(8);
        } else if (rest.startsWith("Mission")) {
            word = "MISSION";
            mission = true;
            rest = rest.substring(7);
        } else if (rest.startsWith("Terrain_")) {
            word = "TERRAIN";
            rest = rest.substring(8);
        }
        int token = longestToken(rest);
        if (token < 0 || PLACES[token][0].endsWith("Labo")) {
            return null;
        }
        String place = PLACES[token][1];
        String tail = rest.substring(PLACES[token][0].length());

        String accent;
        if (tail.isEmpty()) {
            if (sub) {
                return null;            // a Sub id always carries its number
            }
            accent = word;
        } else if (word.equals("ACT") && tail.equals("Evil")) {
            night = 1;
            accent = word;
        } else if (word.equals("ACT") && tail.startsWith("Act") && digits(tail, 3)) {
            accent = "ACT " + tail.substring(3);
        } else if ((sub || mission) && tail.startsWith("_") && digits(tail, 1)) {
            accent = word + " " + tail.substring(1);
        } else {
            return null;
        }
        String subtitle = night == 0 ? "DAY " + accent : night == 1 ? "NIGHT " + accent : accent;
        return new Info(id, kind, place, upper(place), subtitle, accent, night);
    }

    /** Index of the longest table token at the start of text, or -1. */
    private static int longestToken(String text) {
        int best = -1;
        for (int i = 0; i < PLACES.length; i++) {
            if (text.startsWith(PLACES[i][0]) &&
                (best < 0 || PLACES[i][0].length() > PLACES[best][0].length())) {
                best = i;
            }
        }
        return best;
    }

    /** True when text[from..] is one to four decimal digits. */
    private static boolean digits(String text, int from) {
        int count = text.length() - from;
        if (count < 1 || count > 4) {
            return false;
        }
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static String upper(String text) {
        return text.toUpperCase(java.util.Locale.ROOT);
    }
}
