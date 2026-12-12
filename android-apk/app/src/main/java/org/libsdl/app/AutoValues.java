package org.libsdl.app;

import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The values the panel reads by itself, with no Finder: every address chain here was taken from
 * the recompiled game code and its headers, and is listed in CHAINS below.
 *
 * Runs on the GuestLive worker only, once per poll, and only reads. Every pointer on the way is
 * checked before it is followed; a value that fails any check is "none" for that poll and
 * comes back only after two good polls in a row. One failed value never hides another.
 *
 * Each value's state (ok, or why not) is logged once per change under the tag GuestMem and
 * appended to autovalues.txt in the app's files directories, so a PC can read what happened.
 */
final class AutoValues {
    private static final String TAG = "GuestMem";

    // ---- fixed guest addresses and constants
    private static final long GAME_DOCUMENT = 0x83367900L;
    private static final long APP_DOCUMENT = 0x833678A0L;
    private static final long DAY_CONTEXT = 0x83362F98L;
    private static final long VT_GAME_PARAMETER = 0x82032EFCL;
    private static final long VT_DAY_A = 0x820182C4L, VT_DAY_B = 0x82027084L;
    private static final long VT_WEREHOG = 0x8201DD6CL;
    private static final int SAVE_SIZE = 0x877C;
    private static final int RECORDS = 512, RECORD_SIZE = 0x40;
    private static final int[] LEVEL_OFFSETS = {
        0x85F0, 0x85F8, 0x85B4, 0x85BC, 0x85C4, 0x85CC, 0x85D4};

    // ---- value slots
    private static final int RINGS_BANK = 0, SUN = 1, MOON = 2, EXP = 3, LEVEL0 = 4 /* ..10 */,
        ITEM_KINDS = 11, ITEM_TOTAL = 12, STAGE_RINGS = 13, TRICK = 14, RANK_TABLE = 15,
        MODE = 16, BEST_SCORE = 17, BEST_TIME = 18, GAUGE = 19, COMBO = 20, CRUSH = 21,
        SAVE_GATE = 22, WEREHOG = 23, LIVES = 24, ITEM_TABLE = 25, BASES = 26, SLOTS = 27;
    private static final int ITEM_SLOTS = 400;
    private static final String[] NAMES = {
        "rings_total", "sun_medals", "moon_medals", "experience",
        "sonic_level_85F0", "sonic_level_85F8", "werehog_level_85B4", "werehog_level_85BC",
        "werehog_level_85C4", "werehog_level_85CC", "werehog_level_85D4",
        "item_kinds", "item_total", "stage_rings", "trick_score", "rank_thresholds",
        "game_mode", "best_score", "best_time", "unleash_gauge", "combo_score", "crush_score",
        "save_gate", "werehog_context", "lives", "item_table", "bases"};
    private static final String[] CHAINS = {
        "u32(save+0x85A8)", "bits of u32(save+0x40*i+0x08)", "bits of u32(save+0x40*i+0x04)",
        "u32(save+0x85DC)", "u32(save+0x85F0)", "u32(save+0x85F8)", "u32(save+0x85B4)",
        "u32(save+0x85BC)", "u32(save+0x85C4)", "u32(save+0x85CC)", "u32(save+0x85D4)",
        "u8(save+0x8008+2*i)>0", "sum u8(save+0x8008+2*i)", "u32(ctx+0x538) or u32(X+0x660)",
        "u32(member+0x210)", "u32(member+0x1D8..0x1E8)", "u32(member+0x220)",
        "u32(rec+0x0C), key u32(stagePar+0x18)", "f32(rec+0x10)", "f32(X+0x688)",
        "u32(X+0x678)", "u32(X+0x674)", "[[[0x833678A0]+4]+0x138]+0x94", "vtable 0x8201DD6C",
        "u32(save+0x8000) while u8(stagePar+0x20)==0", "entry count of [[appMem+0x14C]+4..+8]",
        ""};

    private static final long NONE = LiveState.NO_VALUE;
    private static final long FILE_CAP = 256 * 1024;
    private static final int LINES_PER_MINUTE = 120;

    private final GuestMem mem;
    private final File[] dirs;
    private final byte[] save = new byte[SAVE_SIZE];

    private final long[] raw = new long[SLOTS];
    private final int[] good = new int[SLOTS];
    private final String[] why = new String[SLOTS];
    private final String[] logged = new String[SLOTS];

    // ---- pointers of this poll (0 = not reached)
    private long pDoc, pMember, pApp, pAppMem, pGp, pSave, pStagePar, pDayCtx, pWere;
    private long gateGp, gateSave;
    private int gatePolls;

    // ---- Werehog context search
    private static final int SCAN_IDLE = 0, SCAN_RUNNING = 1, SCAN_OFF = 2;
    private static final long[] ZONE_START = {0x00020000L, 0xA0000000L};
    private static final long[] ZONE_END = {0x7FEA0000L, 0xFFFF0000L};
    private static final int SCAN_PAGES = 1024, SCAN_SLICE_MS = 60, SCAN_TRIES = 4, SCAN_TRIES_MARKER = 2;
    private static final long SCAN_RETRY_MS = 15000;
    private int scanState = SCAN_IDLE;
    private int scanZone, scanTries, scanFound;
    /** Player contexts the search met, by form (day Sonic, Werehog, third class), and the last of each. */
    private final int[] scanForms = new int[3];
    private final long[] scanFormAt = new long[3];
    private boolean scanNight;
    private String scanShort = "wait";
    private long scanCursor, scanCandidate, scanRetryAt, scanStarted, scanBytes;
    private String scanNote = "not looked for yet";
    private String lastStage;
    private boolean lastLoading;

    // ---- item list: the game's item table must have the expected size
    private boolean itemCheckDue = true;
    private int itemCheckRetries;
    private boolean itemTableOk;
    private String itemTableWhy = "not compared yet";
    private byte[] itemCounts;          // the array last handed out; replaced, never changed

    // ---- player position
    private final PlayerLocator locator;

    // ---- the stage's score block and the stage records
    private static final int RECORDS_EVERY = 8;         // polls: 2 s
    private final byte[] scoreBlock = new byte[StageScore.BLOCK];
    private StageScore.Raw scoreRaw, scoreBefore;       // this poll's block and the one before
    private boolean scoreAct;
    private int ringSource;                             // 0 none, 1 day player, 2 Werehog object
    private String scoreLogged = "";
    private StageRecords records;                       // the snapshot last handed out, or null
    private boolean recordsSeen;                        // the save block passed its gate this poll
    private int recordsPolls;
    private boolean recordsDue = true;
    private long recordsKey = -1;
    private String recordsLogged = "";

    private final boolean[] present = new boolean[SCAN_PAGES];
    private final boolean[] swapped = new boolean[SCAN_PAGES];
    private byte[] scanBuffer;

    // ---- log
    private long minuteStart;
    private int minuteLines;
    private boolean limited;
    private final StringBuilder pending = new StringBuilder();
    private final SimpleDateFormat clock = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    AutoValues(GuestMem mem, File[] dirs) {
        this.mem = mem;
        this.dirs = dirs == null ? new File[0] : dirs;
        final GuestMem memory = mem;
        this.locator = new PlayerLocator(new PlayerLocator.Reader() {
            @Override
            public long u32(long address) throws Exception {
                return memory.u32(address);
            }

            @Override
            public int u8(long address) throws Exception {
                return memory.u8(address);
            }

            @Override
            public void block(long address, byte[] into, int length) throws Exception {
                memory.block(address, into, length);
            }
        }, new PlayerLocator.Log() {
            @Override
            public void line(String text) {
                emit(text);
            }
        });
    }

    /** The numeric base pointers of the last poll, for the memory dump's windows. */
    long[] basePointers() {
        return new long[] {pDoc, pMember, pApp, pAppMem, pGp, pSave, pStagePar, pDayCtx, pWere};
    }

    /** The same pointers as one line of text. */
    String basesText() {
        return "doc=" + hex(pDoc) + " member=" + hex(pMember) + " app=" + hex(pApp) +
            " appMember=" + hex(pAppMem) + " gameParam=" + hex(pGp) + " save=" + hex(pSave) +
            " stagePar=" + hex(pStagePar) + " dayCtx=" + hex(pDayCtx) + " werehogCtx=" + hex(pWere);
    }

    // ------------------------------------------------------------------ one poll

    /**
     * Reads everything once. stageId is the id LivePoller already verified (null = none);
     * werehog is the live day/night flag; stageTime the stage clock or NaN. Never throws.
     */
    LiveState.Auto poll(boolean loading, String stageId, boolean werehog, float stageTime) {
        for (int i = 0; i < SLOTS; i++) {
            raw[i] = NONE;
            why[i] = null;
        }
        pDoc = pMember = pApp = pAppMem = pGp = pSave = pStagePar = pDayCtx = 0;
        int kind = StageNames.parse(stageId).kind;
        scoreBefore = scoreRaw;
        scoreRaw = null;
        scoreAct = false;
        ringSource = 0;
        recordsSeen = false;

        boolean stageChanged = stageId == null ? lastStage != null : !stageId.equals(lastStage);
        if (stageChanged || (loading && !lastLoading)) {
            // A new place or a loading screen: the Werehog object of before is gone.
            pWere = 0;
            scanState = SCAN_IDLE;
            scanTries = 0;
            scanRetryAt = 0;
            scanNote = "not looked for yet";
            if (scanShort != null && !scanShort.startsWith("off")) {
                scanShort = "wait";
            }
        }
        if (lastLoading && !loading) {
            itemCheckDue = true;        // a load may have replaced the item table
            itemCheckRetries = 0;
            recordsDue = true;          // and a stage may have been finished
        }
        if (stageChanged) {
            recordsDue = true;
        }
        lastStage = stageId;
        lastLoading = loading;

        try {
            readSave(loading, stageId);
        } catch (Throwable throwable) {
            fail(SAVE_GATE, "read failed: " + GuestMem.describe(throwable));
            gatePolls = 0;
        }
        try {
            readStage(stageId, kind);
        } catch (Throwable throwable) {
            fail(TRICK, "read failed");
            scoreRaw = null;
        }
        try {
            readPlayer(loading, kind, werehog);
        } catch (Throwable throwable) {
            fail(STAGE_RINGS, "read failed: " + GuestMem.describe(throwable));
        }

        // Two good polls in a row before a value is shown.
        LiveState.Auto out = new LiveState.Auto();
        for (int i = 0; i < SLOTS; i++) {
            good[i] = raw[i] != NONE ? Math.min(good[i] + 1, 2) : 0;
        }
        out.ringsBank = shown(RINGS_BANK);
        out.sunMedals = shown(SUN);
        out.moonMedals = shown(MOON);
        out.exp = shown(EXP);
        for (int i = 0; i < 7; i++) {
            out.levels[i] = shown(LEVEL0 + i);
        }
        out.itemKinds = shown(ITEM_KINDS);
        out.itemTotal = shown(ITEM_TOTAL);
        out.lives = shown(LIVES);
        if (out.itemKinds != NONE && shown(ITEM_TABLE) != NONE) {
            out.itemCounts = countsOf(save);
        }
        PlayerLocator.Sample position = position(loading, stageId, werehog, stageTime);
        out.position = position.fix;
        out.positionLine = position.line;
        out.positionDetail = position.detail;
        out.stageRings = shown(STAGE_RINGS);
        out.trickScore = shown(TRICK);
        out.rankTable = shown(RANK_TABLE) != NONE;
        out.gameMode = shown(MODE);
        out.bestScore = shown(BEST_SCORE);
        long time = shown(BEST_TIME);
        out.bestTime = time == NONE ? Float.NaN : Float.intBitsToFloat((int) time);

        // The rank targets and the result rows: the block must have shown the same
        // stage words on two polls in a row; the counters behind the player objects follow the
        // two-good-polls rule of their own slots.
        try {
            StageScore.Raw steady = scoreRaw != null && scoreRaw.sameStage(scoreBefore) ? scoreRaw : null;
            long rings = shown(STAGE_RINGS);
            boolean wereNow = raw[WEREHOG] != NONE;
            out.score = StageScore.of(steady, scoreAct && !loading, werehog, stageTime,
                ringSource == 1 ? rings : NONE, ringSource == 2 ? rings : NONE,
                wereNow ? shown(COMBO) : NONE, wereNow ? shown(CRUSH) : NONE);
            reportScore(out.score);
        } catch (Throwable throwable) {
            out.score = StageScore.NONE;
        }
        // The stage records: the last snapshot stays over a loading screen, and goes with the save gate.
        if (!recordsSeen && !loading) {
            records = null;
            recordsDue = true;
        }
        out.records = records;

        try {
            report();
        } catch (Throwable throwable) {
            // The log is a convenience; it must never cost the values.
        }
        return out;
    }

    /**
     * The player position alone, for the fast poll while the MAP tab is open. Same thread as
     * poll(); the stage id and the day/night flag are the ones of the last full poll. Never throws.
     */
    PlayerLocator.Sample pollPosition(boolean loading, String stageId, boolean werehog, float stageTime) {
        PlayerLocator.Sample position = position(loading, stageId, werehog, stageTime);
        try {
            flush();
        } catch (Throwable throwable) {
            // The log is a convenience.
        }
        return position;
    }

    private PlayerLocator.Sample position(boolean loading, String stageId, boolean werehog, float stageTime) {
        try {
            // The map of this place (null while it loads, or when there is none), then the marker.
            String mapId = MapStore.resolve(stageId, werehog);
            MapData map = mapId == null ? null : MapStore.get(mapId);
            locator.poll(SystemClock.elapsedRealtime(), loading, stageId, stageTime, map, werehog);
            return locator.sample();
        } catch (Throwable throwable) {
            return new PlayerLocator.Sample(null, "POS read: " + throwable.getClass().getSimpleName(), null);
        }
    }

    private long shown(int slot) {
        return good[slot] >= 2 ? raw[slot] : NONE;
    }

    private void fail(int slot, String reason) {
        raw[slot] = NONE;
        if (why[slot] == null) {
            why[slot] = reason;
        }
    }

    private void failSave(String reason) {
        fail(SAVE_GATE, reason);
        for (int slot = RINGS_BANK; slot <= ITEM_TOTAL; slot++) {
            fail(slot, "save data not confirmed");
        }
        fail(BEST_SCORE, "save data not confirmed");
        fail(BEST_TIME, "save data not confirmed");
        fail(LIVES, "save data not confirmed");
        fail(ITEM_TABLE, "save data not confirmed");
    }

    /** The 367 item counts as their own array; the same object again while nothing changed. */
    private byte[] countsOf(byte[] block) {
        byte[] now = new byte[ItemTable.COUNT];
        for (int i = 0; i < ItemTable.COUNT; i++) {
            now[i] = block[0x8008 + 2 * i];
        }
        if (itemCounts == null || !java.util.Arrays.equals(itemCounts, now)) {
            itemCounts = now;
        }
        return itemCounts;
    }

    // ------------------------------------------------------------------ pointers

    /** The game's two heaps (kernel/heap.cpp), 4-byte aligned. */
    static boolean heapPointer(long p) {
        return (p & 3L) == 0 && ((p >= 0x00020000L && p < 0x7FEA0000L) ||
            (p >= 0xA0000000L && p < 0xFFFF0000L));
    }

    /** Reads a heap pointer; 0 when the word is not one. */
    private long heap(long address) throws GuestMem.ReadException {
        long value = mem.u32(address);
        return heapPointer(value) ? value : 0;
    }

    private static boolean insideOneHeap(long start, long length) {
        long end = start + length;
        return (start >= 0x00020000L && end <= 0x7FEA0000L) ||
            (start >= 0xA0000000L && end <= 0xFFFF0000L);
    }

    private static long be32(byte[] b, int at) {
        return ((b[at] & 0xFFL) << 24) | ((b[at + 1] & 0xFFL) << 16) |
            ((b[at + 2] & 0xFFL) << 8) | (b[at + 3] & 0xFFL);
    }

    private static boolean finite(float f) {
        return !Float.isNaN(f) && !Float.isInfinite(f);
    }

    // ------------------------------------------------------------------ save block

    private void readSave(boolean loading, String stageId) throws GuestMem.ReadException {
        pApp = heap(APP_DOCUMENT);
        if (pApp == 0) {
            gatePolls = 0;
            failSave("application document is null");
            return;
        }
        pAppMem = heap(pApp + 0x04);
        pGp = pAppMem == 0 ? 0 : heap(pAppMem + 0x138);
        if (pGp == 0) {
            gatePolls = 0;
            failSave("game parameter is null");
            return;
        }
        if (mem.u32(pGp) != VT_GAME_PARAMETER) {
            gatePolls = 0;
            failSave("game parameter has another vtable");
            return;
        }
        pSave = heap(pGp + 0x94);
        pStagePar = heap(pGp + 0x98);
        if (pSave == 0 || !insideOneHeap(pSave, SAVE_SIZE)) {
            gatePolls = 0;
            pSave = 0;
            failSave("save block pointer is not in a heap");
            return;
        }
        if (pStagePar == 0) {
            gatePolls = 0;
            failSave("stage parameter pointer is not in a heap");
            return;
        }
        mem.block(pSave, save, SAVE_SIZE);

        // Range checks on the fixed words: all must hold or nothing of the block is shown.
        long rings = be32(save, 0x85A8);
        long exp = be32(save, 0x85DC);
        boolean levelsOk = true;
        for (int offset : LEVEL_OFFSETS) {
            long level = be32(save, offset);
            if (level < 1 || level > 99) {
                levelsOk = false;
            }
        }
        if (rings > 999999L || exp > 9999L || !levelsOk) {
            gatePolls = 0;
            failSave("a fixed word is out of range (rings " + (rings > 999999L ? "bad" : "ok") +
                ", experience " + (exp > 9999L ? "bad" : "ok") +
                ", levels " + (levelsOk ? "ok" : "bad") + ")");
            return;
        }
        if (loading) {
            gatePolls = 0;
            failSave("the game is loading");
            return;
        }
        boolean samePlace = pGp == gateGp && pSave == gateSave;
        if (!samePlace) {
            gateGp = pGp;
            gateSave = pSave;
            gatePolls = 0;
        }
        gatePolls = Math.min(gatePolls + 1, 2);
        if (gatePolls < 2) {
            if (samePlace && records != null) {
                // The same save block is only being confirmed again (the first poll after a
                // loading screen): the records snapshot stays, and is looked at again next poll.
                recordsSeen = true;
                recordsDue = true;
            }
            failSave("waiting for a second good reading");
            return;
        }
        int placeKind = StageNames.parse(stageId).kind;
        if (placeKind == StageNames.KIND_NONE || placeKind == StageNames.KIND_UNKNOWN) {
            // Title screen and menus: the block holds a new game's defaults, not the player's.
            // Shown only in a place the name table understands, until the title's id is known.
            if (placeKind == StageNames.KIND_UNKNOWN) {
                recordsInListedStage(stageId);
            }
            failSave("no place is loaded");
            return;
        }
        raw[SAVE_GATE] = 1;

        // Records: the game's own loops stop at the first key 0.
        int used = RECORDS;
        boolean contiguous = true, defaults = true;
        for (int i = 0; i < RECORDS; i++) {
            int at = i * RECORD_SIZE;
            long key = be32(save, at);
            if (key == 0) {
                if (used == RECORDS) {
                    used = i;
                }
                if (be32(save, at + 0x14) != 5 || be32(save, at + 0x1C) != 0xFFFFFFFFL) {
                    defaults = false;
                }
            } else if (used != RECORDS) {
                contiguous = false;
            }
        }
        long sun = 0, moon = 0;
        for (int i = 0; i < used; i++) {
            moon += Long.bitCount(be32(save, i * RECORD_SIZE + 0x04));
            sun += Long.bitCount(be32(save, i * RECORD_SIZE + 0x08));
        }
        // The game's own cached totals, when it says they are valid, must agree.
        long cachedMoon = mem.u32(pStagePar + 0x0C), cachedSun = mem.u32(pStagePar + 0x10);
        boolean moonCached = mem.u8(pStagePar + 0x14) == 1, sunCached = mem.u8(pStagePar + 0x15) == 1;
        String recordNote = contiguous ? null : "stage records are not contiguous";
        medal(MOON, moon, moonCached, cachedMoon, recordNote);
        medal(SUN, sun, sunCached, cachedSun, recordNote);
        why[SAVE_GATE] = "records used " + used + (contiguous ? "" : ", NOT contiguous") +
            (defaults ? "" : ", unused records differ from the defaults") +
            ", cached totals " + (sunCached ? "sun " + cachedSun : "sun -") +
            (moonCached ? " moon " + cachedMoon : " moon -");

        raw[RINGS_BANK] = rings;
        raw[EXP] = exp;
        for (int i = 0; i < 7; i++) {
            raw[LEVEL0 + i] = be32(save, LEVEL_OFFSETS[i]);
        }

        // Lives: the number the stage HUD prints, unless the game is in its override mode, where
        // it shows another counter. A value out of range hides this row only.
        long lives = be32(save, 0x8000);
        if (mem.u8(pStagePar + 0x20) != 0) {
            fail(LIVES, "the game shows another counter here (override mode)");
        } else if (lives > 99L) {
            fail(LIVES, "out of range");
        } else {
            raw[LIVES] = lives;
        }

        // Item table: 400 pairs of (count, flags); every count must be 0..99.
        long kinds = 0, total = 0;
        boolean itemsOk = true;
        for (int i = 0; i < ITEM_SLOTS; i++) {
            int count = save[0x8008 + 2 * i] & 0xFF;
            if (count > 99) {
                itemsOk = false;
                break;
            }
            if (count > 0) {
                kinds++;
                total += count;
            }
        }
        if (itemsOk) {
            raw[ITEM_KINDS] = kinds;
            raw[ITEM_TOTAL] = total;
        } else {
            fail(ITEM_KINDS, "an item count is above 99");
            fail(ITEM_TOTAL, "an item count is above 99");
        }
        checkItemTable(itemsOk);

        // Best score and time of the stage being played (logged only).
        long key = mem.u32(pStagePar + 0x18);
        readRecords(contiguous, key, stageId, sun, moon);
        int match = -1, matches = 0;
        if (key != 0) {
            for (int i = 0; i < used; i++) {
                if (be32(save, i * RECORD_SIZE) == key) {
                    match = i;
                    matches++;
                }
            }
        }
        if (matches != 1) {
            fail(BEST_SCORE, key == 0 ? "no stage key" : "stage key found " + matches + " times");
            fail(BEST_TIME, "no record");
        } else {
            int at = match * RECORD_SIZE;
            long score = be32(save, at + 0x0C);
            int timeBits = (int) be32(save, at + 0x10);
            float time = Float.intBitsToFloat(timeBits);
            if (be32(save, at + 0x1C) == 0xFFFFFFFFL || score == 0 || score > 99999999L) {
                fail(BEST_SCORE, "stage not played yet");
                fail(BEST_TIME, "stage not played yet");
            } else {
                raw[BEST_SCORE] = score;
                if (finite(time) && time > 0f && time < 36000f) {
                    raw[BEST_TIME] = timeBits & 0xFFFFFFFFL;
                } else {
                    fail(BEST_TIME, "not a time");
                }
            }
        }
    }

    /**
     * The per-slot item list is shown only while the game's own item table, in memory, has
     * exactly ItemTable.COUNT entries, and the save slots past them are empty. The check is
     * made once per attach and again after every load.
     */
    private void checkItemTable(boolean countsOk) {
        if (!countsOk) {
            fail(ITEM_TABLE, "an item count is above 99");
            return;
        }
        for (int i = ItemTable.COUNT; i < ITEM_SLOTS; i++) {
            if (save[0x8008 + 2 * i] != 0) {
                fail(ITEM_TABLE, "save slot " + i + " is in use, past the end of the known table");
                return;
            }
        }
        if (itemCheckDue) {
            itemCheckDue = false;
            try {
                itemTableWhy = compareItemTable();
                itemCheckRetries = 0;
            } catch (Throwable throwable) {
                // A read that failed says nothing about the table: compared again on the next
                // polls, a few times, instead of leaving the list off until the next load.
                itemTableWhy = "read failed: " + GuestMem.describe(throwable);
                if (++itemCheckRetries <= 5) {
                    itemCheckDue = true;
                }
            }
            itemTableOk = itemTableWhy == null;
        }
        if (itemTableOk) {
            raw[ITEM_TABLE] = ItemTable.COUNT;
        } else {
            fail(ITEM_TABLE, itemTableWhy);
        }
    }

    /**
     * Null when the game's item table has the expected number of entries and every entry points
     * at a readable record; else what differs. No names are compared: the panel ships none.
     */
    private String compareItemTable() throws GuestMem.ReadException {
        long table = pAppMem == 0 ? 0 : heap(pAppMem + 0x14C);
        if (table == 0) {
            return "the game's item table pointer is not in a heap";
        }
        long begin = heap(table + 0x04), end = heap(table + 0x08);
        if (begin == 0 || end == 0) {
            return "the game's item table has no entries";
        }
        if (end - begin != ItemTable.COUNT * 8L) {
            return "the game's item table has " + (end - begin) / 8 + " entries, not " + ItemTable.COUNT;
        }
        for (int i = 0; i < ItemTable.COUNT; i++) {
            long record = heap(begin + 8L * i);
            if (record == 0 || heap(record) == 0) {
                return "entry " + i + " is unreadable";
            }
        }
        return null;
    }

    /**
     * A place the name table does not understand, but which the game's own stage list has under
     * the key the game holds for the stage being played (the extra stage): a stage of the
     * player's save is running, so the stage records are still read. Nothing else of the save
     * block is shown there; any other unknown place (title, menus) leaves the records off.
     */
    private void recordsInListedStage(String stageId) throws GuestMem.ReadException {
        long key = mem.u32(pStagePar + 0x18);
        if (key == 0 || key > 0x7FFFFFFFL || !StageTable.hasStage(StageTable.find(key), stageId)) {
            return;
        }
        int used = StageRecords.usedIn(save);
        if (used < 0) {
            return;
        }
        long sun = 0, moon = 0;
        for (int i = 0; i < used; i++) {
            moon += Long.bitCount(be32(save, i * RECORD_SIZE + 0x04));
            sun += Long.bitCount(be32(save, i * RECORD_SIZE + 0x08));
        }
        readRecords(true, key, stageId, sun, moon);
    }

    /**
     * The stage record snapshot: looked at every two seconds, after a loading screen, on a new
     * stage or stage key and when the medal sums moved; built anew only when its bytes changed.
     */
    private void readRecords(boolean contiguous, long key, String stageId, long sun, long moon) {
        recordsSeen = true;
        if (!contiguous || key > 0x7FFFFFFFL) {
            records = null;
            recordsDue = true;
            return;
        }
        StageRecords now = records;
        boolean look = recordsDue || now == null || key != recordsKey || ++recordsPolls >= RECORDS_EVERY
            || now.sunAll != sun || now.moonAll != moon;
        if (!look) {
            return;
        }
        recordsDue = false;
        recordsPolls = 0;
        recordsKey = key;
        int used = StageRecords.usedIn(save);
        if (used < 0) {
            records = null;
            return;
        }
        if (now != null && now.stamp == StageRecords.stampOf(save, used, key, stageId)) {
            return;
        }
        try {
            records = StageRecords.parse(save, key, stageId);
        } catch (Throwable throwable) {
            records = null;
        }
        String line = records == null ? "none" : records.summary;
        if (!line.equals(recordsLogged)) {
            recordsLogged = line;
            emit("auto stage_records: " + line);
        }
    }

    /** One line whenever the tracker's state, its stage words or the set of rows read changes. */
    private void reportScore(StageScore score) {
        StringBuilder sb = new StringBuilder(160);
        sb.append("state ").append(score.state).append(score.night ? " night" : " day");
        if (scoreRaw != null) {
            sb.append(", ").append(scoreRaw.text());
        }
        sb.append(", rows");
        for (int row = 0; row < StageScore.ROWS; row++) {
            sb.append(' ').append(score.rowState(row));
        }
        if (score.note != null) {
            sb.append(" (").append(score.note).append(')');
        }
        String line = sb.toString();
        if (!line.equals(scoreLogged)) {
            scoreLogged = line;
            emit("auto rank_tracker: " + line + (score.total == StageScore.NO_VALUE ? ""
                : ", projection " + score.total + (score.rank >= 0 ? " rank " + StageScore.letter(score.rank) : "")));
        }
    }

    private void medal(int slot, long sum, boolean cached, long cachedValue, String recordNote) {
        if (recordNote != null) {
            fail(slot, recordNote);
        } else if (sum > 400) {
            fail(slot, "count above 400");
        } else if (cached && cachedValue != sum) {
            fail(slot, "differs from the game's own total");
        } else {
            raw[slot] = sum;
        }
    }

    // ------------------------------------------------------------------ stage document

    private void readStage(String stageId, int kind) throws GuestMem.ReadException {
        pDoc = heap(GAME_DOCUMENT);
        pMember = pDoc == 0 ? 0 : heap(pDoc + 0x08);
        if (pMember == 0 || stageId == null) {
            fail(TRICK, "no stage");
            fail(RANK_TABLE, "no stage");
            fail(MODE, "no stage");
            return;
        }
        long s = mem.u32(pMember + 0x1D8), a = mem.u32(pMember + 0x1DC), b = mem.u32(pMember + 0x1E0),
            c = mem.u32(pMember + 0x1E4), d = mem.u32(pMember + 0x1E8);
        boolean table = s > a && a > b && b > c && c > d && d > 0 && s <= 99999999L;
        if (table) {
            raw[RANK_TABLE] = s;
        } else {
            fail(RANK_TABLE, "no rank table in this place");
        }
        boolean act = kind == StageNames.KIND_DAY_ACT || kind == StageNames.KIND_NIGHT_ACT ||
            kind == StageNames.KIND_ACT || kind == StageNames.KIND_BOSS;
        // The whole score block in one read, so that its words belong to one moment.
        scoreAct = act;
        if (act) {
            mem.block(pMember + StageScore.BLOCK_OFFSET, scoreBlock, StageScore.BLOCK);
            scoreRaw = StageScore.Raw.parse(scoreBlock);
        }
        long trick = mem.u32(pMember + 0x210);
        if (act && trick <= 9999999L) {
            raw[TRICK] = trick;
        } else {
            fail(TRICK, act ? "out of range" : "not in a stage");
        }
        long mode = mem.u32(pMember + 0x220);
        if (mode == 0 || mode == 1 || mode == 2 || mode == 4) {
            raw[MODE] = mode;
        } else {
            fail(MODE, "not one of 0, 1, 2, 4");
        }
    }

    // ------------------------------------------------------------------ player contexts

    /** The day player context behind the static pointer, or 0. */
    private long dayContext() throws GuestMem.ReadException {
        long ctx = heap(DAY_CONTEXT);
        if (ctx == 0) {
            return 0;
        }
        long vtable = mem.u32(ctx);
        if (vtable != VT_DAY_A && vtable != VT_DAY_B) {
            return 0;
        }
        long player = heap(ctx + 0x100);
        return player != 0 && mem.u32(player + 0xC4) == ctx ? ctx : 0;
    }

    /** All the checks of a Werehog context candidate. */
    private boolean werehogContext(long x) throws GuestMem.ReadException {
        if (!heapPointer(x) || mem.u32(x) != VT_WEREHOG) {
            return false;
        }
        long player = heap(x + 0x100);
        if (player == 0 || mem.u32(player + 0xC4) != x) {
            return false;
        }
        float gauge = mem.f32(x + 0x688);
        return finite(gauge) && gauge >= 0f && gauge <= 1000f && mem.u32(x + 0x660) <= 9999L;
    }

    private void readPlayer(boolean loading, int kind, boolean werehog) throws GuestMem.ReadException {
        boolean act = kind == StageNames.KIND_DAY_ACT || kind == StageNames.KIND_NIGHT_ACT ||
            kind == StageNames.KIND_ACT || kind == StageNames.KIND_BOSS;
        pDayCtx = dayContext();

        // Werehog: keep a found object only while it still passes every check.
        if (pWere != 0 && !werehogContext(pWere)) {
            pWere = 0;
            scanNote = "the object went away";
        }
        if (pWere == 0 && pDayCtx == 0) {
            // Free shortcut: the static pointer, in case the Werehog object registers there too.
            long candidate = heap(DAY_CONTEXT);
            if (candidate != 0 && werehogContext(candidate)) {
                pWere = candidate;
                scanNote = "found through the static pointer";
            }
        }
        boolean forWerehog = pWere == 0 && pDayCtx == 0 && act && werehog && !loading &&
            kind != StageNames.KIND_DAY_ACT;
        // The marker's last player source: once per level load and one retry, in any place.
        boolean forMarker = !loading && locator.needsScan() &&
            (scanState == SCAN_RUNNING || scanTries < SCAN_TRIES_MARKER);
        if (forWerehog || forMarker) {
            scanNight = werehog;
            try {
                scan();
            } catch (GuestMem.ReadException exception) {
                // A failed read in the middle of a block: this run is given up, so that no hit
                // is counted twice. The counts start anew with the next run; scanTries limits them.
                if (scanState == SCAN_RUNNING) {
                    scanState = SCAN_IDLE;
                    scanRetryAt = SystemClock.elapsedRealtime() + SCAN_RETRY_MS;
                    scanShort = "read failed";
                    scanNote = "search stopped by a failed read";
                } else {
                    throw exception;
                }
            }
        } else if (scanState == SCAN_RUNNING) {
            // No longer wanted: a later search starts clean instead of going on from old counts.
            scanState = SCAN_IDLE;
            scanShort = "wait";
            scanNote = "search stopped, not needed";
        }
        locator.scanStatus(scanState == SCAN_RUNNING ? "run " + (scanBytes >> 20) + "MB" : scanShort);
        if (pWere != 0) {
            raw[WEREHOG] = pWere;
            float gauge = mem.f32(pWere + 0x688);
            raw[GAUGE] = Float.floatToIntBits(gauge) & 0xFFFFFFFFL;
            long combo = mem.u32(pWere + 0x678), crush = mem.u32(pWere + 0x674);
            if (combo <= 9999999L) {
                raw[COMBO] = combo;
            }
            if (crush <= 9999999L) {
                raw[CRUSH] = crush;
            }
        } else {
            fail(WEREHOG, scanNote);
            fail(GAUGE, "no Werehog object");
            fail(COMBO, "no Werehog object");
            fail(CRUSH, "no Werehog object");
        }

        if (!act) {
            fail(STAGE_RINGS, "not in a stage");
        } else if (loading) {
            fail(STAGE_RINGS, "the game is loading");
        } else if (pDayCtx != 0 && kind != StageNames.KIND_NIGHT_ACT) {
            long rings = mem.u32(pDayCtx + 0x538);
            if (rings <= 9999L) {
                raw[STAGE_RINGS] = rings;
                ringSource = 1;
            } else {
                fail(STAGE_RINGS, "day ring count out of range");
            }
        } else if (pWere != 0 && pDayCtx == 0) {
            // Checked again here: the object may have been found by the search in this very poll.
            long rings = werehogContext(pWere) ? mem.u32(pWere + 0x660) : NONE;
            if (rings != NONE && rings <= 9999L) {
                raw[STAGE_RINGS] = rings;
                ringSource = 2;
            } else {
                fail(STAGE_RINGS, "Werehog ring count out of range");
            }
        } else {
            fail(STAGE_RINGS, werehog ? "no Werehog object (" + scanNote + ")"
                : "no day player object behind 0x83362F98");
        }
    }

    // ------------------------------------------------------------------ Werehog search

    /**
     * One short slice of the search for the Werehog object: resident heap pages only, read in
     * blocks, looking for its vtable word. Accepted only when exactly one object in the whole
     * heap passes every check.
     */
    private void scan() throws GuestMem.ReadException {
        long now = SystemClock.elapsedRealtime();
        if (scanState == SCAN_OFF) {
            return;
        }
        if (scanState == SCAN_IDLE) {
            if (scanTries >= SCAN_TRIES || now < scanRetryAt) {
                return;
            }
            if (!mem.hasBulkReader()) {
                scanState = SCAN_OFF;
                scanNote = "no block reader, search not possible";
                scanShort = "off (no reader)";
                return;
            }
            int checkPage = mem.pageSize();
            if (!mem.residency(0x83367900L & ~(long) (checkPage - 1), 1, present, swapped)
                || !(present[0] || swapped[0])) {
                scanState = SCAN_OFF;
                scanNote = "page map not readable, search not possible";
                scanShort = "off (pagemap)";
                return;
            }
            scanTries++;
            scanState = SCAN_RUNNING;
            scanZone = 0;
            scanCursor = ZONE_START[0];
            scanFound = 0;
            scanCandidate = 0;
            scanForms[0] = scanForms[1] = scanForms[2] = 0;
            scanBytes = 0;
            scanStarted = now;
            scanNote = "searching";
        }
        int page = mem.pageSize();
        if (scanBuffer == null) {
            scanBuffer = new byte[64 * 4096];
        }
        if (page > scanBuffer.length) {
            scanState = SCAN_OFF;
            scanNote = "unexpected page size, search not possible";
            scanShort = "off (page size)";
            return;
        }
        long sliceEnd = SystemClock.uptimeMillis() + SCAN_SLICE_MS;
        while (SystemClock.uptimeMillis() < sliceEnd) {
            long zoneEnd = ZONE_END[scanZone] & ~(long) (page - 1);
            if (scanCursor >= zoneEnd) {
                scanZone++;
                if (scanZone >= ZONE_START.length) {
                    finishScan();
                    return;
                }
                scanCursor = (ZONE_START[scanZone] + page - 1) & ~(long) (page - 1);
                continue;
            }
            int pages = (int) Math.min(SCAN_PAGES, (zoneEnd - scanCursor) / page);
            if (!mem.residency(scanCursor, pages, present, swapped)) {
                scanState = SCAN_OFF;
                scanNote = "page map not readable, search not possible";
                scanShort = "off (pagemap)";
                return;
            }
            int i = 0;
            while (i < pages) {
                if (!present[i]) {
                    i++;
                    continue;
                }
                int j = i + 1;
                while (j < pages && present[j] && (long) (j - i + 1) * page <= scanBuffer.length) {
                    j++;
                }
                long at = scanCursor + (long) i * page;
                int length = (j - i) * page;
                mem.block(at, scanBuffer, length);
                scanBytes += length;
                for (int k = 0; k + 4 <= length; k += 4) {
                    // The three player context vtables: 0x820182C4, 0x8201DD6C, 0x82027084.
                    if (scanBuffer[k] != (byte) 0x82) {
                        continue;
                    }
                    int b1 = scanBuffer[k + 1], b2 = scanBuffer[k + 2] & 0xFF, b3 = scanBuffer[k + 3] & 0xFF;
                    boolean wereWord = b1 == 0x01 && b2 == 0xDD && b3 == 0x6C;
                    if (!wereWord && !(b1 == 0x01 && b2 == 0x82 && b3 == 0xC4) &&
                        !(b1 == 0x02 && b2 == 0x70 && b3 == 0x84)) {
                        continue;
                    }
                    if (wereWord && werehogContext(at + k)) {
                        scanFound++;
                        scanCandidate = at + k;
                    }
                    int form;
                    try {
                        form = locator.contextForm(at + k);
                    } catch (GuestMem.ReadException exception) {
                        throw exception;
                    } catch (Exception exception) {
                        form = -1;
                    }
                    if (form >= 0) {
                        scanForms[form]++;
                        scanFormAt[form] = at + k;
                    }
                }
                i = j;
            }
            scanCursor += (long) pages * page;
        }
    }

    private void finishScan() {
        scanState = SCAN_IDLE;
        long seconds = (SystemClock.elapsedRealtime() - scanStarted) / 1000;
        String took = " (" + (scanBytes >> 20) + " MB in " + seconds + " s, try " + scanTries + ")";
        // For the marker: exactly one player context of the form the game's day/night flag names.
        // More than that, or only one of the other form, is never guessed at.
        int players = scanForms[0] + scanForms[1] + scanForms[2];
        int ofForm = scanNight ? scanForms[1] : scanForms[0] + scanForms[2];
        long chosen = 0;
        if (ofForm == 1) {
            // Only the form the flag names: a lone context of the other form is not the player.
            chosen = scanNight ? scanFormAt[1] : scanForms[0] == 1 ? scanFormAt[0] : scanFormAt[2];
        }
        scanShort = (chosen != 0 ? "ok " : players == 0 ? "none " : players + " found ") + (scanBytes >> 20) +
            "MB " + seconds + "s";
        emit("pos scan: " + players + " player contexts (day " + scanForms[0] + ", Werehog " + scanForms[1] +
            ", third " + scanForms[2] + ")" + took + (chosen != 0 ? " -> " + hex(chosen) : " -> none taken"));
        locator.scanResult(chosen);
        if (chosen == 0) {
            scanRetryAt = SystemClock.elapsedRealtime() + SCAN_RETRY_MS;
        }
        if (scanFound == 1) {
            pWere = scanCandidate;
            scanNote = "found by search" + took;
        } else if (scanFound == 0) {
            scanRetryAt = SystemClock.elapsedRealtime() + SCAN_RETRY_MS;
            scanNote = "search found none" + took;
        } else {
            scanTries = SCAN_TRIES;     // more than one: never guess
            scanNote = "search found " + scanFound + " objects, none taken" + took;
        }
    }

    // ------------------------------------------------------------------ log

    private static String hex(long value) {
        return "0x" + Long.toHexString(value);
    }

    private String valueText(int slot) {
        long value = raw[slot];
        if (slot == BEST_TIME || slot == GAUGE) {
            return String.format(Locale.US, "%.2f", Float.intBitsToFloat((int) value));
        }
        return slot == WEREHOG ? hex(value) : Long.toString(value);
    }

    /** One line per value whose state changed since the last line about it. */
    private void report() {
        why[BASES] = basesText();
        for (int slot = 0; slot < SLOTS; slot++) {
            boolean ok = slot != BASES && good[slot] >= 2;
            if (slot != BASES && raw[slot] != NONE && !ok) {
                continue;       // first good poll: wait for the second
            }
            // A value's number may move every poll (rings, gauge); only the state is logged,
            // with the number of that moment. Slow values are logged again when they change.
            boolean slow = slot <= ITEM_KINDS || slot == RANK_TABLE || slot == MODE ||
                slot == BEST_SCORE || slot == WEREHOG || slot == LIVES || slot == ITEM_TABLE;
            String state = ok ? "ok" + (slot == SAVE_GATE && why[slot] != null ? " " + why[slot] : "")
                : (why[slot] == null ? "none" : why[slot]);
            String key = ok && slow ? state + raw[slot] : state;
            if (key.equals(logged[slot])) {
                continue;
            }
            logged[slot] = key;
            String line;
            if (slot == BASES) {
                line = "auto bases: " + state;
            } else if (ok) {
                line = "auto " + NAMES[slot] + ": ok = " + valueText(slot) + " via " + CHAINS[slot] +
                    (slot == SAVE_GATE ? " [" + why[slot] + "]" : "");
            } else {
                line = "auto " + NAMES[slot] + ": none (" + state + ")";
            }
            emit(line);
        }
        flush();
    }

    private void emit(String line) {
        long now = SystemClock.elapsedRealtime();
        if (now - minuteStart > 60000) {
            minuteStart = now;
            minuteLines = 0;
            limited = false;
        }
        if (minuteLines >= LINES_PER_MINUTE) {
            if (!limited) {
                limited = true;
                Log.i(TAG, "auto: too many changes, log paused for a minute");
                pending.append(clock.format(new Date())).append("  (log paused for a minute)\n");
            }
            return;
        }
        minuteLines++;
        Log.i(TAG, line);
        pending.append(clock.format(new Date())).append("  ").append(line).append('\n');
    }

    private void flush() {
        if (pending.length() == 0) {
            return;
        }
        byte[] bytes;
        try {
            bytes = pending.toString().getBytes("UTF-8");
        } catch (Exception exception) {
            bytes = new byte[0];
        }
        pending.setLength(0);
        for (File dir : dirs) {
            if (dir == null) {
                continue;
            }
            try {
                File file = new File(dir, "autovalues.txt");
                if (file.length() > FILE_CAP) {
                    keepTail(file);
                }
                FileOutputStream stream = new FileOutputStream(file, true);
                try {
                    stream.write(bytes);
                } finally {
                    stream.close();
                }
            } catch (Throwable throwable) {
                // No file this time; logcat still has the line.
            }
        }
    }

    /** Cuts the file to its newest half. */
    private static void keepTail(File file) throws Exception {
        int keep = (int) (FILE_CAP / 2);
        byte[] tail = new byte[keep];
        RandomAccessFile in = new RandomAccessFile(file, "r");
        try {
            in.seek(in.length() - keep);
            in.readFully(tail);
        } finally {
            in.close();
        }
        int start = 0;
        while (start < keep && tail[start] != '\n') {
            start++;
        }
        start = start < keep ? start + 1 : 0;
        FileOutputStream out = new FileOutputStream(file, false);
        try {
            out.write(tail, start, keep - start);
        } finally {
            out.close();
        }
    }
}
