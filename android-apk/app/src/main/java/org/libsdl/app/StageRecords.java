package org.libsdl.app;

/**
 * One reading of the stage records in the save block, matched against the game's own table of
 * record keys (StageTable): best score, best time, best rank and the Sun and Moon Medals
 * collected, per stage.
 *
 * A field that is not known is "none" here and a dash on the screen:
 * - a record that was never finished (best time at its default) has no score, time or rank;
 * - a best rank is given only for acts, bosses, the extra stage and trials;
 * - a medal count above the stage's own total is kept as a count without a total.
 *
 * Immutable, built on the worker thread, no guest pointers, no Android imports.
 */
final class StageRecords {
    static final int RECORDS = 512, RECORD_SIZE = 0x40;
    /** The getter's "no record" time; the constructor's default is 6000.0. */
    private static final float NEVER_FINISHED = 5940f;
    private static final long MAX_SCORE = 99999999L;
    private static final int MAX_OTHER = 24;

    /** Records in use (up to the first key 0). */
    final int used;
    /** By StageTable row. */
    private final boolean[] has = new boolean[StageTable.COUNT];
    private final byte[] sun = new byte[StageTable.COUNT];
    private final byte[] moon = new byte[StageTable.COUNT];
    private final boolean[] finished = new boolean[StageTable.COUNT];
    private final int[] score = new int[StageTable.COUNT];          // 0 = none
    private final float[] time = new float[StageTable.COUNT];       // NaN = none
    private final byte[] rank = new byte[StageTable.COUNT];         // -1 = none
    /** Records whose key the table does not know: key, Sun count, Moon count. */
    final int otherCount;
    private final long[] otherKey = new long[MAX_OTHER];
    private final byte[] otherSun = new byte[MAX_OTHER], otherMoon = new byte[MAX_OTHER];

    /** Medals over the rows of the table, and over every record in use. */
    final int sunFound, moonFound, sunAll, moonAll;
    /** Table rows that have a record. */
    final int rowsWithRecord;
    /** Table rows that were finished at least once. */
    final int rowsFinished;
    /**
     * True when "n of N" may be shown: every medal sits in a record the table knows, no key is
     * there twice and no stage holds more than its total. Then the sum over the rows equals
     * the totals the STATS page shows.
     */
    final boolean totalsJustified;
    /** Keys seen twice (the game uses the first). */
    final int duplicates;
    /** The key of the stage being played (0 = none), and its table row or -1. */
    final long currentKey;
    final int currentRow;
    /** Changes whenever anything in this object differs from the one before. */
    final long stamp;
    /** One line for the log. */
    final String summary;

    private StageRecords(byte[] save, int used, long currentKey, String stageId, long stamp) {
        this.used = used;
        this.stamp = stamp;
        java.util.Arrays.fill(time, Float.NaN);
        java.util.Arrays.fill(rank, (byte) -1);
        int others = 0, twice = 0, sumSun = 0, sumMoon = 0, allSun = 0, allMoon = 0, with = 0, done = 0;
        boolean over = false, otherMedals = false;
        StringBuilder unknown = null;
        for (int i = 0; i < used; i++) {
            int at = i * RECORD_SIZE;
            long key = be32(save, at);
            int m = Long.bitCount(be32(save, at + 0x04)), s = Long.bitCount(be32(save, at + 0x08));
            allSun += s;
            allMoon += m;
            int row = StageTable.find(key);
            if (row < 0) {
                if (others < MAX_OTHER) {
                    otherKey[others] = key;
                    otherSun[others] = (byte) s;
                    otherMoon[others] = (byte) m;
                    others++;
                }
                if (s + m > 0) {
                    otherMedals = true;
                }
                if (unknown == null) {
                    unknown = new StringBuilder();
                }
                if (unknown.length() < 80) {
                    unknown.append(' ').append(key);
                }
                continue;
            }
            if (has[row]) {
                twice++;
                continue;
            }
            has[row] = true;
            with++;
            sun[row] = (byte) s;
            moon[row] = (byte) m;
            sumSun += s;
            sumMoon += m;
            if (s > StageTable.SUN[row] || m > StageTable.MOON[row]) {
                over = true;
            }
            float t = Float.intBitsToFloat((int) be32(save, at + 0x10));
            boolean fin = !Float.isNaN(t) && !Float.isInfinite(t) && t > 0f && t < NEVER_FINISHED;
            finished[row] = fin;
            if (fin) {
                done++;
                time[row] = t;
                long best = be32(save, at + 0x0C);
                score[row] = best > 0 && best <= MAX_SCORE ? (int) best : 0;
                long r = be32(save, at + 0x14);
                rank[row] = r <= 5 && ranked(row) ? (byte) r : (byte) -1;
            }
        }
        otherCount = others;
        duplicates = twice;
        sunFound = sumSun;
        moonFound = sumMoon;
        sunAll = allSun;
        moonAll = allMoon;
        rowsWithRecord = with;
        rowsFinished = done;
        totalsJustified = !over && !otherMedals && twice == 0 && sumSun == allSun && sumMoon == allMoon
            && sumSun <= StageTable.SUN_TOTAL && sumMoon <= StageTable.MOON_TOTAL;

        int row = currentKey == 0 ? -1 : StageTable.find(currentKey);
        boolean keyFits = row >= 0 && StageTable.hasStage(row, stageId);
        this.currentKey = currentKey;
        this.currentRow = keyFits ? row : -1;
        summary = "records " + used + ", in the table " + with + ", finished " + done
            + ", medals sun " + sumSun + " moon " + sumMoon
            + (unknown == null ? "" : ", keys not in the table:" + unknown)
            + (twice == 0 ? "" : ", keys seen twice " + twice)
            + (over ? ", a stage holds more medals than its total" : "")
            + ", n-of-N " + (totalsJustified ? "shown" : "NOT shown")
            + ", stage key " + currentKey + (currentKey == 0 ? "" : keyFits ? " (row " + row + ")"
                : row < 0 ? " (not in the table, not used)" : " (belongs to another stage id, not used)");
    }

    /**
     * save: the checked save block. Null when the records are not contiguous (the game's own
     * loops stop at the first key 0, so anything after a gap is not to be trusted).
     */
    static StageRecords parse(byte[] save, long currentKey, String stageId) {
        if (save == null || save.length < RECORDS * RECORD_SIZE) {
            return null;
        }
        int used = RECORDS;
        for (int i = 0; i < RECORDS; i++) {
            long key = be32(save, i * RECORD_SIZE);
            if (key == 0) {
                if (used == RECORDS) {
                    used = i;
                }
            } else if (used != RECORDS) {
                return null;
            }
        }
        return new StageRecords(save, used, currentKey, stageId, stampOf(save, used, currentKey, stageId));
    }

    /** A checksum of everything parse() looks at; equal stamps mean an equal result. */
    static long stampOf(byte[] save, int used, long currentKey, String stageId) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(save, 0, Math.min(used, RECORDS) * RECORD_SIZE);
        long h = crc.getValue() ^ (currentKey << 32) ^ ((long) used << 52);
        return h * 31 + (stageId == null ? 0 : stageId.hashCode());
    }

    /** Records in use in a save block, without building anything; -1 when not contiguous. */
    static int usedIn(byte[] save) {
        int used = RECORDS;
        for (int i = 0; i < RECORDS; i++) {
            long key = be32(save, i * RECORD_SIZE);
            if (key == 0) {
                if (used == RECORDS) {
                    used = i;
                }
            } else if (used != RECORDS) {
                return -1;
            }
        }
        return used;
    }

    /** A best rank means something only where the stage has a rank table. */
    static boolean ranked(int row) {
        int kind = StageTable.KIND[row];
        return kind == StageTable.KIND_DAY_ACT || kind == StageTable.KIND_NIGHT_ACT
            || kind == StageTable.KIND_BOSS || kind == StageTable.KIND_EXTRA
            || kind == StageTable.KIND_TRIAL;
    }

    boolean has(int row) {
        return has[row];
    }

    int sun(int row) {
        return sun[row];
    }

    int moon(int row) {
        return moon[row];
    }

    /** False when the stage holds more medals of this kind than its total: show the count alone. */
    boolean sunFits(int row) {
        return sun[row] <= StageTable.SUN[row];
    }

    boolean moonFits(int row) {
        return moon[row] <= StageTable.MOON[row];
    }

    boolean finished(int row) {
        return finished[row];
    }

    /** 0 = none. */
    int score(int row) {
        return score[row];
    }

    /** NaN = none. */
    float time(int row) {
        return time[row];
    }

    /** 0..5 = S..E, -1 = none. */
    int rank(int row) {
        return rank[row];
    }

    long otherKey(int i) {
        return otherKey[i];
    }

    int otherSun(int i) {
        return otherSun[i];
    }

    int otherMoon(int i) {
        return otherMoon[i];
    }

    private static long be32(byte[] b, int at) {
        return ((b[at] & 0xFFL) << 24) | ((b[at + 1] & 0xFFL) << 16) | ((b[at + 2] & 0xFFL) << 8)
            | (b[at + 3] & 0xFFL);
    }
}
