package org.libsdl.app;

/**
 * The rank targets of the stage being played and the rows of the game's result screen, worked
 * out from the game's own score block with the game's own formula (stage-change code
 * sub_82B6FD28, result builders sub_8235C908 and sub_823BD6F8, rank rule sub_8245F010).
 *
 * The game keeps no running total. What is offered here is a projection: the result the game
 * would print if the goal were touched at this moment. It is given only while every row that
 * counts in this stage was read and passed its check; otherwise the targets and the rows that
 * are known are shown and no total and no rank is claimed.
 *
 * Immutable, no guest pointers, no Android imports.
 */
final class StageScore {
    static final int TIME = 0, RING = 1, SPEED = 2, ENEMY = 3, TRICK = 4, COMBO = 5, CRUSH = 6, ROWS = 7;

    /** The row's bit is clear in the stage's row mask: the game does not add it. */
    static final int ROW_OFF = 0;
    /** Counted, read and checked. */
    static final int ROW_OK = 1;
    /** Counted (or not known whether), and not readable right now. */
    static final int ROW_UNKNOWN = 2;
    /** Counted, but the game only fixes it at the goal (speed bonus without point markers). */
    static final int ROW_AT_GOAL = 3;
    /** Read and checked, but the row mask is not valid: whether it counts is not known. */
    static final int ROW_SEEN = 4;

    /** No rank targets here (town, no table, or the block failed a check). */
    static final int NO_TARGETS = 0;
    /** Five targets, and nothing that may be called a total. */
    static final int TARGETS = 1;
    /** Five targets that are not in falling order (one table of the game is like that): a plain list. */
    static final int TARGET_LIST = 2;
    /** Projection of every counted row except the speed bonus, which the game fixes at the goal. */
    static final int PROJECTED_NO_SPEED = 3;
    /** Projection of every counted row, and the rank it would give. */
    static final int PROJECTED = 4;

    static final long NO_VALUE = Long.MIN_VALUE;
    static final int BLOCK = 0x48;              // member+0x1D8 .. member+0x220
    static final long BLOCK_OFFSET = 0x1D8L;
    private static final long MAX_PART = 9999999L, MAX_TOTAL = 99999999L;
    private static final String LETTERS = "SABCDE";

    static final StageScore NONE = new StageScore();

    final int state;
    /** S, A, B, C, D; meaningful unless state is NO_TARGETS. */
    private final long[] targets = new long[5];
    private final int[] rowState = new int[ROWS];
    private final long[] rowValue = new long[ROWS];
    /** The projection; NO_VALUE unless state is PROJECTED or PROJECTED_NO_SPEED. */
    final long total;
    /** 0..5 = S..E for the projection; -1 unless state is PROJECTED. */
    final int rank;
    /** True when the rows shown are the Werehog's (Time, Ring, Enemy, Combo, Crush). */
    final boolean night;
    /** Why there is no projection, for the log; null when there is one. */
    final String note;

    private StageScore() {
        state = NO_TARGETS;
        total = NO_VALUE;
        rank = -1;
        night = false;
        note = "no stage";
        for (int i = 0; i < ROWS; i++) {
            rowState[i] = ROW_UNKNOWN;
            rowValue[i] = NO_VALUE;
        }
    }

    private StageScore(int state, long[] targets, int[] rowState, long[] rowValue, long total, int rank,
                       boolean night, String note) {
        this.state = state;
        System.arraycopy(targets, 0, this.targets, 0, 5);
        System.arraycopy(rowState, 0, this.rowState, 0, ROWS);
        System.arraycopy(rowValue, 0, this.rowValue, 0, ROWS);
        this.total = total;
        this.rank = rank;
        this.night = night;
        this.note = note;
    }

    /** Target i of S, A, B, C, D. */
    long target(int i) {
        return targets[i];
    }

    int rowState(int row) {
        return rowState[row];
    }

    /** NO_VALUE unless the row's state is ROW_OK or ROW_SEEN. */
    long rowValue(int row) {
        return rowValue[row];
    }

    static String letter(int rank) {
        return rank >= 0 && rank < LETTERS.length() ? LETTERS.substring(rank, rank + 1) : null;
    }

    /** The game's rule: the first target reached, S to D, else E. Targets must be valid. */
    static int rankOf(long[] sToD, long total) {
        for (int i = 0; i < 5; i++) {
            if (total >= sToD[i]) {
                return i;
            }
        }
        return 5;
    }

    /** Everything a page draws from this object, for its "did anything change" string. */
    void describe(StringBuilder sb) {
        sb.append(state).append(night ? 'N' : 'D').append(total).append('r').append(rank);
        for (int i = 0; i < 5; i++) {
            sb.append(',').append(targets[i]);
        }
        for (int i = 0; i < ROWS; i++) {
            sb.append(';').append(rowState[i]).append(':').append(rowValue[i]);
        }
    }

    // ------------------------------------------------------------------ the block as read

    /** The words of the score block, taken from one read of BLOCK bytes at member+0x1D8. */
    static final class Raw {
        final long[] targets = new long[5];     // +0x00 S, A, B, C, D (+0x14, E, is never compared)
        float baseTime;                         // +0x18
        long speedSlots;                        // +0x1C  MaxSpeedCount
        final float[] speeds = new float[3];    // +0x20, +0x24, +0x28
        long speedCount;                        // +0x30
        long enemy;                             // +0x34
        long trick;                             // +0x38
        long mask;                              // +0x3C  bits 0..6 = Time, Ring, Speed, Enemy, Trick, Combo, Crush
        long timeFactor;                        // +0x44

        static Raw parse(byte[] b) {
            Raw raw = new Raw();
            for (int i = 0; i < 5; i++) {
                raw.targets[i] = be32(b, 4 * i);
            }
            raw.baseTime = Float.intBitsToFloat((int) be32(b, 0x18));
            raw.speedSlots = be32(b, 0x1C);
            for (int i = 0; i < 3; i++) {
                raw.speeds[i] = Float.intBitsToFloat((int) be32(b, 0x20 + 4 * i));
            }
            raw.speedCount = be32(b, 0x30);
            raw.enemy = be32(b, 0x34);
            raw.trick = be32(b, 0x38);
            raw.mask = be32(b, 0x3C);
            raw.timeFactor = be32(b, 0x44);
            return raw;
        }

        /** The words that stay the same for the whole stage are the same in both readings. */
        boolean sameStage(Raw other) {
            if (other == null || mask != other.mask || timeFactor != other.timeFactor
                || speedSlots != other.speedSlots
                || Float.floatToIntBits(baseTime) != Float.floatToIntBits(other.baseTime)) {
                return false;
            }
            for (int i = 0; i < 5; i++) {
                if (targets[i] != other.targets[i]) {
                    return false;
                }
            }
            return true;
        }

        /** One line for the log. */
        String text() {
            return "targets " + targets[0] + "/" + targets[1] + "/" + targets[2] + "/" + targets[3] + "/"
                + targets[4] + " mask 0x" + Long.toHexString(mask) + " baseTime " + baseTime + " factor "
                + timeFactor + " speedSlots " + speedSlots;
        }
    }

    private static long be32(byte[] b, int at) {
        return ((b[at] & 0xFFL) << 24) | ((b[at + 1] & 0xFFL) << 16) | ((b[at + 2] & 0xFFL) << 8)
            | (b[at + 3] & 0xFFL);
    }

    private static boolean finite(float f) {
        return !Float.isNaN(f) && !Float.isInfinite(f);
    }

    // ------------------------------------------------------------------ the rules

    /**
     * raw: the block, already seen twice with the same stage words, or null.
     * inAct: the stage id is an act or a boss (the block holds defaults before the first stage).
     * night: the game's live Werehog flag. time: the stage clock or NaN.
     * dayRings / nightRings: the ring count behind the day player or the Werehog object, or
     * NO_VALUE; combo, crush: the Werehog object's counters or NO_VALUE.
     */
    static StageScore of(Raw raw, boolean inAct, boolean night, float time, long dayRings, long nightRings,
                         long combo, long crush) {
        if (raw == null || !inAct) {
            return NONE;
        }
        int[] states = new int[ROWS];
        long[] values = new long[ROWS];
        for (int i = 0; i < ROWS; i++) {
            states[i] = ROW_UNKNOWN;
            values[i] = NO_VALUE;
        }

        // ---- each row by itself, as the builder of this form computes it
        long timeBonus = NO_VALUE;
        if (finite(time) && time >= 0f && raw.timeFactor >= 1 && raw.timeFactor <= 10000
            && finite(raw.baseTime) && raw.baseTime > 0f && raw.baseTime <= 36000f) {
            // Single precision, truncated, as sub_8245F0B0 does it.
            float bonus = (float) raw.timeFactor * Math.max(raw.baseTime - time, 0f);
            if (bonus >= 0f && bonus <= (float) MAX_TOTAL) {
                timeBonus = (long) (int) bonus;
            }
        }
        long rings = night ? nightRings : dayRings;
        long ringBonus = rings != NO_VALUE && rings >= 0 && rings <= 9999L ? 100L * rings : NO_VALUE;
        long speedBonus = NO_VALUE;
        boolean speedAtGoal = false;
        if (!night && raw.speedSlots <= 3 && raw.speedCount <= raw.speedSlots) {
            if (raw.speedSlots == 0) {
                speedAtGoal = true;
            } else {
                int n = (int) raw.speedSlots;
                float sum = 0f;
                boolean ok = true;
                for (int i = 0; i < n; i++) {
                    float v = raw.speeds[i];
                    if (!finite(v) || v < 0f || v > 2000f) {
                        ok = false;
                    }
                    sum += v;
                }
                if (ok) {
                    // Empty slots are 0 and count in the average (sub_8245F0F0).
                    speedBonus = (long) (int) (220f * Math.max(sum / (float) n - 20f, 0f));
                }
            }
        }
        long enemy = raw.enemy <= MAX_PART ? raw.enemy : NO_VALUE;
        long trick = !night && raw.trick <= MAX_PART ? raw.trick : NO_VALUE;
        long comboValue = night && combo != NO_VALUE && combo >= 0 && combo <= MAX_PART ? combo : NO_VALUE;
        long crushValue = night && crush != NO_VALUE && crush >= 0 && crush <= MAX_PART ? crush : NO_VALUE;
        long[] read = {timeBonus, ringBonus, speedBonus, enemy, trick, comboValue, crushValue};

        // ---- which rows count
        boolean maskOk = raw.mask != 0 && (raw.mask & ~0x7FL) == 0;
        boolean all = maskOk, allButSpeed = maskOk;
        long sum = 0;
        for (int row = 0; row < ROWS; row++) {
            boolean on = (raw.mask & (1L << row)) != 0;
            // The day builder writes rows 0..4, the Werehog's rows 0, 1, 3, 5, 6: a row that is
            // switched on but not written by this form's builder is not known to the app.
            boolean written = night ? row != SPEED && row != TRICK : row != COMBO && row != CRUSH;
            if (!maskOk) {
                if (written && read[row] != NO_VALUE) {
                    states[row] = ROW_SEEN;
                    values[row] = read[row];
                }
                continue;
            }
            if (!on) {
                states[row] = ROW_OFF;
                continue;
            }
            if (written && read[row] != NO_VALUE) {
                states[row] = ROW_OK;
                values[row] = read[row];
                sum += read[row];
            } else if (written && row == SPEED && speedAtGoal) {
                states[row] = ROW_AT_GOAL;
                all = false;
            } else {
                all = false;
                allButSpeed = false;
            }
        }

        // ---- the targets
        boolean targetsOk = true, falling = true;
        for (int i = 0; i < 5; i++) {
            long v = raw.targets[i];
            if (v < 1 || v > MAX_PART) {
                targetsOk = false;
            }
            if (i > 0 && v >= raw.targets[i - 1]) {
                falling = false;
            }
        }
        if (!targetsOk) {
            return new StageScore(NO_TARGETS, raw.targets, states, values, NO_VALUE, -1, night,
                raw.targets[0] == 0 ? "no rank table in this place" : "a target is out of range");
        }
        if (!falling) {
            return new StageScore(TARGET_LIST, raw.targets, states, values, NO_VALUE, -1, night,
                "the targets are not in falling order");
        }
        if (!maskOk) {
            return new StageScore(TARGETS, raw.targets, states, values, NO_VALUE, -1, night,
                "row mask 0x" + Long.toHexString(raw.mask) + " is not valid");
        }
        if (sum > MAX_TOTAL) {
            return new StageScore(TARGETS, raw.targets, states, values, NO_VALUE, -1, night, "sum out of range");
        }
        if (all) {
            return new StageScore(PROJECTED, raw.targets, states, values, sum, rankOf(raw.targets, sum), night, null);
        }
        if (allButSpeed) {
            return new StageScore(PROJECTED_NO_SPEED, raw.targets, states, values, sum, -1, night,
                "the speed bonus is fixed at the goal");
        }
        StringBuilder missing = new StringBuilder("rows not read:");
        for (int row = 0; row < ROWS; row++) {
            if (states[row] == ROW_UNKNOWN) {
                missing.append(' ').append(ROW_NAMES[row]);
            }
        }
        return new StageScore(TARGETS, raw.targets, states, values, NO_VALUE, -1, night, missing.toString());
    }

    private static final String[] ROW_NAMES = {"time", "ring", "speed", "enemy", "trick", "combo", "crush"};
}
