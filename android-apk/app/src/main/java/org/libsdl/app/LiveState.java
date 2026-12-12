package org.libsdl.app;

import java.util.Locale;

/**
 * One immutable reading of the game, made by LivePoller on the worker thread and handed to the
 * screen on the main thread. Holds no guest pointers.
 */
final class LiveState {
    static final int STATUS_WAITING = 0;      // game memory not set up yet
    static final int STATUS_LIVE = 1;
    static final int STATUS_UNSUPPORTED = 2;  // build-id mismatch: "Engine version not supported"
    static final int STATUS_UNAVAILABLE = 3;  // polling disabled: "Live data unavailable"

    static final int NIGHT_UNKNOWN = -1, NIGHT_NO = 0, NIGHT_YES = 1;

    static final int VALUE_NOT_FOUND = 0;     // no saved address
    static final int VALUE_OK = 1;
    static final int VALUE_STALE = 2;         // saved as a heap address in an earlier run
    static final int VALUE_UNRESOLVED = 3;    // its base pointer is null right now
    static final int VALUE_OUT_OF_RANGE = 4;  // read, but above FinderTarget.max

    static final long NO_VALUE = Long.MIN_VALUE;
    static final LiveState WAITING = empty(STATUS_WAITING, 0);

    final int status;
    final long tick;                // counts polls; UI may use it to skip redraws
    final String stageId;           // raw id, null when none or unreadable
    final StageNames.Info stage;    // never null; StageNames.parse(stageId)
    final int night;                // NIGHT_*: the live flag
    final boolean loading;
    final float timeSeconds;        // Float.NaN when not in a stage
    final long enemyScore;          // NO_VALUE when not in a stage
    final long trickScore;          // NO_VALUE when not in a stage

    private final long[] values;    // by FinderTarget.ordinal(); null = none
    private final int[] valueStates;
    private final int autoMask;     // bit ordinal(): the value came from AutoValues, not the Finder

    /** What AutoValues read by itself this poll; never null. Every field may be "none". */
    final Auto auto;

    /** Immutable once handed to a LiveState. NO_VALUE / NaN / null = not shown. */
    static final class Auto {
        static final Auto NONE = new Auto();
        long ringsBank = NO_VALUE;      // the total the town HUD prints
        long stageRings = NO_VALUE;     // rings held in the stage being played
        long sunMedals = NO_VALUE;
        long moonMedals = NO_VALUE;
        long exp = NO_VALUE;
        /**
         * Sonic 0..1 (Speed, Ring Energy), Werehog 2..6 (Combat, Strength, Life, Unleash, Shield):
         * the order of the game's own status menu.
         */
        final long[] levels = {NO_VALUE, NO_VALUE, NO_VALUE, NO_VALUE, NO_VALUE, NO_VALUE, NO_VALUE};
        long itemKinds = NO_VALUE;      // entries of the item table with a count above 0
        long itemTotal = NO_VALUE;
        long trickScore = NO_VALUE;
        long bestScore = NO_VALUE;      // logged, not drawn
        float bestTime = Float.NaN;     // logged, not drawn
        long gameMode = NO_VALUE;       // logged, not drawn
        boolean rankTable;              // S..D thresholds passed their check (logged, not drawn)
        long lives = NO_VALUE;          // the count the stage HUD prints
        /**
         * Count of item i of ItemTable, or null while the item table size is not confirmed for the
         * running game. Never changed after it was handed out; a new array means new counts.
         */
        byte[] itemCounts;
        /** Where the player is on the place's map, or null: no marker. */
        PlayerLocator.Fix position;
        /** Why there is no marker (the first failing step and the value seen there), or null. */
        String positionLine;
        /** The state of the fallback sources, or null. */
        String positionDetail;
        /** The rank targets and result rows of the stage being played; never null. */
        StageScore score = StageScore.NONE;
        /** The stage records of the save data, or null while they are not confirmed. */
        StageRecords records;
    }

    /** The arrays are owned by the new object; the caller must not keep them. */
    LiveState(int status, long tick, String stageId, int night, boolean loading,
              float timeSeconds, long enemyScore, long trickScore,
              long[] values, int[] valueStates, int autoMask, Auto auto) {
        this.status = status;
        this.tick = tick;
        this.stageId = stageId;
        this.stage = StageNames.parse(stageId);
        this.night = night == NIGHT_NO || night == NIGHT_YES ? night : NIGHT_UNKNOWN;
        this.loading = loading;
        this.timeSeconds = timeSeconds;
        this.enemyScore = enemyScore;
        this.trickScore = trickScore;
        this.values = values;
        this.valueStates = valueStates;
        this.autoMask = autoMask;
        this.auto = auto == null ? Auto.NONE : auto;
    }

    /** True when value(target) was read by AutoValues (no Finder address in use). */
    boolean isAuto(FinderTarget target) {
        return target != null && (autoMask & (1 << target.ordinal())) != 0;
    }

    /** The medal counts at which levels 2..7 begin (the game's own steps, sub_8251ACB8). */
    private static final int[] MEDAL_STEPS = {15, 30, 45, 60, 80, 120};

    /** Medals still needed for the next medal level; 0 at the highest level; -1 for a count out of 0..200. */
    static int medalsToNextLevel(long count) {
        if (count < 0 || count > 200) {
            return -1;
        }
        for (int step : MEDAL_STEPS) {
            if (count < step) {
                return (int) (step - count);
            }
        }
        return 0;
    }

    /** How far the count is from this level's first medal to the next level's, 0..1; 1 at the highest level. */
    static float medalLevelProgress(long count) {
        if (count < 0) {
            return 0f;
        }
        int from = 0;
        for (int step : MEDAL_STEPS) {
            if (count < step) {
                return (count - from) / (float) (step - from);
            }
            from = step;
        }
        return 1f;
    }

    /** The medal level the game derives from a medal count (its own thresholds), 1..7. */
    static int medalLevel(long count) {
        return count >= 120 ? 7 : count >= 80 ? 6 : count >= 60 ? 5 : count >= 45 ? 4
            : count >= 30 ? 3 : count >= 15 ? 2 : 1;
    }

    /** A town, a town entrance or a lab: the ring number the game shows there is the total. */
    boolean inTown() {
        int kind = stage.kind;
        return kind == StageNames.KIND_TOWN || kind == StageNames.KIND_ENTRANCE ||
            kind == StageNames.KIND_LAB;
    }

    /** A state with no readings at all. */
    static LiveState empty(int status, long tick) {
        return new LiveState(status, tick, null, NIGHT_UNKNOWN, false, Float.NaN,
            NO_VALUE, NO_VALUE, null, null, 0, null);
    }

    /** NO_VALUE unless valueState(target) == VALUE_OK. */
    long value(FinderTarget target) {
        if (target == null || values == null || valueStates == null) {
            return NO_VALUE;
        }
        int i = target.ordinal();
        if (i >= values.length || i >= valueStates.length || valueStates[i] != VALUE_OK) {
            return NO_VALUE;
        }
        return values[i];
    }

    int valueState(FinderTarget target) {
        if (target == null || valueStates == null || target.ordinal() >= valueStates.length) {
            return VALUE_NOT_FOUND;
        }
        return valueStates[target.ordinal()];
    }

    /** The live flag; the hint in the stage id only when the flag is unknown. */
    boolean isNight() {
        if (night == NIGHT_YES) {
            return true;
        }
        return night == NIGHT_UNKNOWN && stage.nightHint == 1;
    }

    boolean inStage() {
        int kind = stage.kind;
        boolean act = kind == StageNames.KIND_DAY_ACT || kind == StageNames.KIND_NIGHT_ACT ||
            kind == StageNames.KIND_ACT || kind == StageNames.KIND_BOSS;
        return act && !Float.isNaN(timeSeconds);
    }

    /** "01:14.20"; null for NaN, a negative value or 100 minutes and more. */
    static String formatTime(float seconds) {
        if (Float.isNaN(seconds) || Float.isInfinite(seconds) || seconds < 0f || seconds >= 6000f) {
            return null;
        }
        // 74.2f is 74.19999...; the small addition keeps it at .20 without rounding up real time.
        long hundredths = (long) Math.floor(seconds * 100.0 + 0.001);
        if (hundredths >= 600000L) {
            return null;
        }
        long minutes = hundredths / 6000;
        long rest = hundredths % 6000;
        return String.format(Locale.US, "%02d:%02d.%02d", minutes, rest / 100, rest % 100);
    }

    /** "12,480". */
    static String formatNumber(long value) {
        return String.format(Locale.US, "%,d", value);
    }
}
