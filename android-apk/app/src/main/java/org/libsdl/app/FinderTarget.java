package org.libsdl.app;

/**
 * What the Finder can look for. The order is frozen: ordinal() indexes the value arrays of
 * LiveState, and name() is the key in finder.json.
 */
enum FinderTarget {
    SUN_MEDALS("Sun Medals", 999, false),
    MOON_MEDALS("Moon Medals", 999, false),
    LIVES("Lives", 999, false),
    RINGS("Rings", 9999, false),
    EXP("Experience", 99999999L, false),
    SONIC_SPEED("Sonic Speed level", 99, false),
    SONIC_RING_ENERGY("Sonic Ring Energy level", 99, false),
    WEREHOG_COMBAT("Werehog Combat level", 99, false),
    WEREHOG_STRENGTH("Werehog Strength level", 99, false),
    WEREHOG_LIFE("Werehog Life level", 99, false),
    WEREHOG_UNLEASH("Werehog Unleash level", 99, false),
    WEREHOG_SHIELD("Werehog Shield level", 99, false),
    ITEM_COUNT("Item count", 999, false),
    TOTAL_SCORE("Total score", 99999999L, false),
    CUSTOM("Other number", 999999999L, true);

    /** Shown in the Finder list and in finder.txt. */
    final String label;
    /** A live value above this is reported as LiveState.VALUE_OUT_OF_RANGE. */
    final long max;
    /** Also search big-endian float (v <= f < v + 1). */
    final boolean timeLike;

    static final int COUNT = 15;

    FinderTarget(String label, long max, boolean timeLike) {
        this.label = label;
        this.max = max;
        this.timeLike = timeLike;
    }
}
