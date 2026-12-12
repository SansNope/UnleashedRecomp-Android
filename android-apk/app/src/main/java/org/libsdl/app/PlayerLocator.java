package org.libsdl.app;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;

/**
 * Finds the player's world position for the MAP tab's "you are here" marker.
 *
 * Sources, tried in this order on every poll; the first that passes all its checks is used:
 *   ids   the verified chain: the game document's list of player
 *         actor ids, slot 0 -> the message manager's actor map -> the player object -> its
 *         context -> its matrix node; position = three floats at node + 0x70. The object's class
 *         is only a label: any object that carries the id and whose context points back at it
 *         (or whose +0xC4 is the node itself, as for the two boss players) is taken.
 *   day   the static day context pointer 0x83362F98 (day forms only).
 *   swp   one bounded walk over the whole actor map for a known player class (at most three
 *         per level load), when the id list does not lead to the player.
 *   scan  a context found by AutoValues' heap search (once per level load and one retry).
 *   cam   the camera's own position, proven by its view matrix (K1, K2, K3). Never drawn as
 *         the player: it comes out as a Fix with view = true.
 *
 * A marker is given out as soon as a source resolves, two readings in a row agree, and the
 * point lies inside the map's bounds grown by a margin. Nothing else holds it back: the start
 * point match and the town walkway statistic are still worked out, but only for
 * the log.
 *
 * When there is no marker, line() says why in one short line made for the screen: the first
 * hop that failed and the raw value seen there. detail() adds the state of the fallbacks.
 * These lines are shown on the panel, so a screenshot is enough to report a problem.
 * Hex is printed in capitals without "0x".
 *
 *   POS wait: no place is loaded            no stage id
 *   POS wait: game is loading               the loading byte is set
 *   POS root: doc V                         u32(0x83367900) = V is not a heap pointer
 *   POS root: doc D member V                u32(D + 8) = V is not a heap pointer
 *   POS root: app V                         u32(0x833678A0) = V is not a heap pointer
 *   POS root: app A member V                u32(A + 4) = V is not a heap pointer
 *   POS ids: b B n N id I                   id list: begin B, N entries ("?" = begin/end make no
 *                                           list), slot 0 = I ("-" = not read); shown when I is 0
 *   POS mgr: appMem M +0C V                 the message manager pointer V is not a heap pointer
 *   POS walk: id I absent, S steps, mgr M   the actor map has no entry for the id (S nodes visited)
 *   POS walk: id I moved A/B                two walks gave two values: the map was changing
 *   POS obj: actor A                        the map's value is not a usable pointer
 *   POS obj: P +54 V not id I               the object at P carries the id V, not the player's
 *   POS ctx: obj P +C4 V                    the object's context pointer V is not a heap pointer
 *   POS ctx: X vt T back B                  X = u32(P + 0xC4) has vtable T and owner B: it neither
 *                                           points back at P nor is a matrix node itself
 *   POS node: ctx X +10 V                   the context's node pointer V is not a heap pointer
 *   POS node: N vt T                        the node at N has vtable T, and its numbers do not prove it
 *   POS num N1: pos x,y,z                   position not finite ("nan", "big") or exactly 0,0,0
 *   POS num N2: q2 Q pos x,y,z              the rotation's squared length Q is not 1
 *   POS num N5: changed while it was read   three double reads in a row differed
 *   POS read: TEXT                          a read threw; the first 45 characters of its message
 *   POS ok F S x,y,z wait: 2nd reading      form F from source S read; the next poll confirms it
 *   POS ok F S x,y,z jump N m               moved N m since the last poll: hidden for this poll
 *   POS ok F S x,y,z no map loaded          read, but the place has no map (yet)
 *   Position read, off this map: x X z Z [height Y]
 *                                           read and steady, but outside the map's bounds + margin;
 *                                           detail: "POS ok F S, map x a..b z c..d" or "map height a..b"
 *   FB day D swp W scan C cam K             the fallbacks, when the chain stopped before the node:
 *       day   - not tried | night not used by night (a day object may be parked) | 0 static is
 *             null | bad not a pointer | vt not a day context | back owner does not point back |
 *             node | num | ok
 *       swp   wait not run yet | no mgr | no map | big | found/actors (taken only when exactly
 *             one has the form the day/night flag names)
 *       scan  wait | run nMB | none nMB ts | ok nMB ts | n found nMB ts (none taken: not exactly
 *             one of the flag's form) | read failed | off (why)
 *       cam   no world | K1 type marks | busy | K2 view matrix not rigid | num | K3 position does
 *             not match the view matrix | wait | no map | off map x,z | ok
 *   FB cam K                                the same when the node was reached but its numbers failed
 *
 * Only reads. Runs on the GuestLive worker. No Android imports: time comes in as a parameter.
 */
final class PlayerLocator {
    /** Big-endian guest reads; any failure is an exception. */
    interface Reader {
        long u32(long address) throws Exception;
        int u8(long address) throws Exception;
        void block(long address, byte[] into, int length) throws Exception;
    }

    interface Log {
        void line(String text);
    }

    static final int SRC_IDS = 0, SRC_DAY = 1, SRC_SWEEP = 2, SRC_SCAN = 3, SRC_CAMERA = 4;
    private static final String[] SRC_NAME = {"ids", "day", "swp", "scan", "cam"};

    /** One accepted position, immutable. */
    static final class Fix {
        final String mapId;
        final float x, y, z;
        /** True when (hx, hz) is a unit direction in the map plane. */
        final boolean hasHeading;
        final float hx, hz;
        /** True when this is the camera's place, not the player's: another symbol, tag VIEW. */
        final boolean view;
        /** "S" day Sonic, "W" Werehog, "SS" the third day class, "?" another class, "" camera. */
        final String form;
        /** "ids", "day", "swp", "scan" or "cam". */
        final String source;

        Fix(String mapId, float x, float y, float z, boolean hasHeading, float hx, float hz) {
            this(mapId, x, y, z, hasHeading, hx, hz, false, "", "ids");
        }

        Fix(String mapId, float x, float y, float z, boolean hasHeading, float hx, float hz,
            boolean view, String form, String source) {
            this.mapId = mapId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.hasHeading = hasHeading;
            this.hx = hx;
            this.hz = hz;
            this.view = view;
            this.form = form;
            this.source = source;
        }

        /** The word shown beside the legend. */
        String tag() {
            return view ? "VIEW" : "LIVE";
        }
    }

    /** What one poll gave: the marker or null, and the lines for the screen (each may be null). */
    static final class Sample {
        static final Sample NONE = new Sample(null, null, null);
        final Fix fix;
        final String line, detail;

        Sample(Fix fix, String line, String detail) {
            this.fix = fix;
            this.line = line;
            this.detail = detail;
        }
    }

    // ---- fixed guest addresses and type markers of this build
    private static final long GAME_DOCUMENT = 0x83367900L, APP_DOCUMENT = 0x833678A0L;
    private static final long NEXT_ACTOR_ID = 0x8332BDB4L;
    private static final long DAY_STATIC = 0x83362F98L;
    /** Player object vtables at +0x00, +0x28, +0xC0: day Sonic, Werehog, the third day class. */
    private static final long[][] PLAYER_VT = {
        {0x82016BF4L, 0x82016BDCL, 0x82016BCCL},
        {0x8202038CL, 0x82020374L, 0x82020364L},
        {0x82026DF4L, 0x82026DDCL, 0x82026DCCL}};
    private static final long[] CONTEXT_VT = {0x820182C4L, 0x8201DD6CL, 0x82027084L};
    private static final String[] FORM_NAME = {"S", "W", "SS"};
    private static final int TYPE_WEREHOG = 1;
    private static final long NODE_VT = 0x8203A824L;
    private static final long CAMERA_VT = 0x82029104L, CAMERA_VT_28 = 0x820290F0L,
        CAMERA_INNER_VT = 0x82028FD0L;

    private static final int MAX_WALK = 48;
    private static final int SWEEP_NODES = 8192, SWEEP_STACK = 64, SWEEP_RUNS = 3;
    private static final long FALLBACK_AFTER_MS = 2000L;
    private static final int NODE_FROM = 0x60, NODE_BYTES = 0xA0;
    private static final int CAMERA_FROM = 0x130, CAMERA_BYTES = 0xA0;
    private static final float SPAWN_XZ = 3f, SPAWN_Y = 5f;
    private static final int STAT_MIN = 20, STAT_KEEP = 60;
    private static final float STAT_WIDTH = 10f;
    private static final float STAT_SPREAD = 15f, STAT_NEAR = 2f, STAT_SHARE = 0.9f, STAT_RIVAL = 0.5f;
    /** A start point this close to the origin proves nothing: a zeroed value would match it. */
    private static final float SPAWN_FROM_ORIGIN = 6f;
    private static final float BOUNDS_GROW = 30f, BOUNDS_SHARE = 0.1f, HEIGHT_GROW = 100f;
    private static final float STEP_FOR_HEADING = 1.5f;
    private static final long HEADING_KEEP_MS = 2000L, STATE_LOG_MS = 5000L;

    private final Reader mem;
    private final Log log;
    private final byte[] nodeA = new byte[NODE_BYTES], nodeB = new byte[NODE_BYTES];
    private final byte[] camA = new byte[CAMERA_BYTES], camB = new byte[CAMERA_BYTES];
    private final long[] sweepStack = new long[SWEEP_STACK];
    private final HashSet<String> once = new HashSet<String>();

    // ---- whole session
    private String frameProof;          // null, "start point" or "town walkways": for the log only

    // ---- current place
    private String lastStage;
    private boolean lastLoading;
    private long placeSinceMs;
    private long cacheId, cacheMgr, cacheP;
    private long foundCtx;
    private int foundSrc;
    private int sweepRuns;
    private long sweepNextMs;
    private String sweepStatus = "wait";
    private String scanStatus = "wait";
    private String dayStatus = "-";
    private String ctxWhy = "";
    private long camCache;
    private String camWhy = "";
    private boolean needScan;
    private int prevSrc = -1;
    private boolean havePrev;
    private float prevX, prevY, prevZ;
    private long prevMs;
    private int stable;
    private boolean haveFirst, firstJudged, firstChecked, firstConfirmed;
    private float firstX, firstY, firstZ;
    private final float[] statX = new float[STAT_KEEP], statZ = new float[STAT_KEEP];
    private int statCount, statNext, statAdded;
    private boolean statLogged, statRivalLogged;
    private int n4Fresh;
    private boolean haveStep;
    private float stepX, stepZ;
    private float moveX, moveZ;
    private long moveMs;
    private boolean haveMove;
    private int headSamples, headAgree, headOpposite, headBatches, headSign;
    private boolean haveNodeHeading;
    private float nodeHx, nodeHz;

    // ---- this poll
    private String fail;                // the first failing hop of the verified chain
    private long rP, rMember, rMgr;
    private int rForm;
    private float x, y, z, qx, qy, qz, qw;
    private boolean localIsWorld;
    private String line, detail;
    private Sample sample = Sample.NONE;
    private String screenKey, screenText;
    private long screenMs;

    PlayerLocator(Reader mem, Log log) {
        this.mem = mem;
        this.log = log;
    }

    /** "start point", "town walkways" or null: a quality note for the log, not a gate. */
    String frameProof() {
        return frameProof;
    }

    /** What the last poll gave; never null. */
    Sample sample() {
        return sample;
    }

    /** The screen's line of the last poll: why there is no marker, or null. */
    String line() {
        return line;
    }

    /** The second line of the last poll: the state of the fallbacks, or null. */
    String detail() {
        return detail;
    }

    // ------------------------------------------------------------------ the heap search (AutoValues)

    /** True when no cheaper source found the player for two seconds: the heap search may run. */
    boolean needsScan() {
        return needScan;
    }

    /** The short word the fallback line shows for the heap search ("run 143MB", "none 143MB 6s"). */
    void scanStatus(String status) {
        scanStatus = status == null ? "wait" : status;
    }

    /** The context the heap search settled on. It is checked again on every poll before use. */
    void scanResult(long context) {
        if (context != 0 && foundCtx == 0) {
            foundCtx = context;
            foundSrc = SRC_SCAN;
            log.line("pos scan: context " + hex(context) + " taken; checked again on every poll");
        }
    }

    /**
     * The form (0 day Sonic, 1 Werehog, 2 third class) of the player whose context this is, or
     * -1 when the address is not a live player context. Used by the heap search on every word
     * that looks like one of the three context vtables.
     */
    int contextForm(long ctx) throws Exception {
        if (!heapPointer(ctx)) {
            return -1;
        }
        long vt = mem.u32(ctx);
        int form = vt == CONTEXT_VT[0] ? 0 : vt == CONTEXT_VT[1] ? 1 : vt == CONTEXT_VT[2] ? 2 : -1;
        if (form < 0) {
            return -1;
        }
        long p = heap(mem.u32(ctx + 0x100));
        if (p == 0 || mem.u32(p + 0xC4) != ctx || playerType(p) != form || mem.u32(p + 0x54) == 0) {
            return -1;
        }
        long node = heap(mem.u32(ctx + 0x10));
        return node != 0 && mem.u32(node) == NODE_VT ? form : -1;
    }

    // ------------------------------------------------------------------ one poll

    Fix poll(long nowMs, boolean loading, String stageId, float stageTime, MapData map) {
        return poll(nowMs, loading, stageId, stageTime, map, false);
    }

    /**
     * One reading. map is the place's map or null (none, or not loaded yet); werehog is the
     * game's own day/night flag (it only breaks a tie between two candidates). Never throws;
     * null = no marker, and line() then says why.
     */
    Fix poll(long nowMs, boolean loading, String stageId, float stageTime, MapData map, boolean werehog) {
        Fix fix = null;
        line = null;
        detail = null;
        try {
            boolean changed = stageId == null ? lastStage != null : !stageId.equals(lastStage);
            if (changed) {
                resetPlace();
            } else if (loading != lastLoading) {
                // A loading screen inside one place: the player object may be another one after
                // it, and the fallbacks get a new budget. The readings collected for the log stay.
                reload();
            }
            lastStage = stageId;
            lastLoading = loading;
            if (stageId == null) {
                needScan = false;
                line = "POS wait: no place is loaded";
            } else if (loading) {
                needScan = false;
                line = "POS wait: game is loading";
            } else {
                if (placeSinceMs == 0) {
                    placeSinceMs = nowMs;
                }
                fix = resolve(nowMs, map, werehog);
            }
        } catch (Throwable throwable) {
            dropCache();
            havePrev = false;
            stable = 0;
            needScan = false;
            fix = null;
            String text = throwable.getMessage();
            if (text == null || text.length() == 0) {
                text = throwable.getClass().getSimpleName();
            }
            line = "POS read: " + (text.length() > 45 ? text.substring(0, 45) : text);
            detail = null;
            once("read", "pos read failed: " + throwable.getClass().getSimpleName() + ": " + text);
        }
        Sample last = sample;
        if (fix != null || !same(line, last.line) || !same(detail, last.detail) || last.fix != null) {
            sample = fix == null && line == null && detail == null ? Sample.NONE : new Sample(fix, line, detail);
        }
        try {
            logScreen(nowMs, fix);
        } catch (Throwable throwable) {
            // The log is a convenience; it must never cost the marker.
        }
        return fix;
    }

    private static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private void resetPlace() {
        reload();
        haveFirst = false;
        firstJudged = false;
        firstChecked = false;
        firstConfirmed = false;
        statCount = 0;
        statNext = 0;
        statAdded = 0;
        statLogged = false;
        statRivalLogged = false;
        headSamples = headAgree = headOpposite = headBatches = 0;
        headSign = 0;
    }

    private void reload() {
        dropCache();
        placeSinceMs = 0;
        foundCtx = 0;
        sweepRuns = 0;
        sweepNextMs = 0;
        sweepStatus = "wait";
        camCache = 0;
        needScan = false;
        prevSrc = -1;
        havePrev = false;
        stable = 0;
        n4Fresh = 0;
        haveStep = false;
        haveMove = false;
    }

    private void dropCache() {
        cacheId = cacheMgr = cacheP = 0;
    }

    /** A Fix, or null with line (and detail) set. */
    private Fix resolve(long nowMs, MapData map, boolean werehog) throws Exception {
        fail = null;
        rP = rMember = rMgr = 0;
        rForm = -1;
        dayStatus = "-";

        // ---- the player, from the first source that resolves
        int src = -1;
        long node = idsNode();
        boolean chainFailed = node == 0;
        if (node != 0) {
            String bad = numbers(node);
            if (bad == null) {
                src = SRC_IDS;
            } else {
                fail = bad;
            }
        } else {
            long idsP = rP;
            long other = 0;
            if (werehog) {
                // A day object may stay parked while the Werehog is played:
                // by night the day static is never the player.
                dayStatus = "night";
            } else {
                other = dayNode();
            }
            if (other != 0) {
                if (numbers(other) == null) {
                    src = SRC_DAY;
                } else {
                    dayStatus = "num";
                }
            }
            if (src < 0 && foundCtx == 0 && nowMs - placeSinceMs >= FALLBACK_AFTER_MS) {
                sweep(nowMs, werehog);
            }
            if (src < 0 && foundCtx != 0) {
                other = contextForm(foundCtx) >= 0 ? contextNode(foundCtx) : 0;
                if (other == 0) {
                    log.line("pos " + SRC_NAME[foundSrc] + ": the context " + hex(foundCtx) + " went away");
                    foundCtx = 0;
                } else if (numbers(other) == null) {
                    src = foundSrc;
                }
            }
            if (src < 0) {
                rP = idsP;
                rForm = -1;
            } else if (once.add("fallback-" + src)) {
                log.line("pos source: " + SRC_NAME[src] + " is used, the verified chain stopped at \"" + fail + "\"");
            }
        }
        needScan = src < 0 && chainFailed && foundCtx == 0 && nowMs - placeSinceMs >= FALLBACK_AFTER_MS;

        // ---- the camera, when no player was found
        String camStatus = "-";
        if (src < 0) {
            camStatus = camera(rP, rMember);
            if (camStatus == null) {
                src = SRC_CAMERA;
                camStatus = "ok";
            }
        }
        if (src < 0) {
            prevSrc = -1;
            havePrev = false;
            stable = 0;
            line = fail;
            detail = fallbacks(chainFailed, camStatus);
            return null;
        }
        boolean cam = src == SRC_CAMERA;
        String form = cam ? "" : rForm >= 0 ? FORM_NAME[rForm] : "?";

        // ---- continuity: two readings in a row from the same source that agree
        if (src != prevSrc) {
            prevSrc = src;
            havePrev = false;
            stable = 0;
            haveStep = false;
            haveMove = false;
        }
        float vmax = cam ? 400f : rForm == TYPE_WEREHOG ? 60f : 200f;
        boolean jumped = false;
        float jump = 0f;
        if (havePrev && nowMs - prevMs <= 2000L) {
            float dt = Math.max(0.05f, (nowMs - prevMs) / 1000f);
            jump = dist(x, y, z, prevX, prevY, prevZ);
            if (jump > vmax * dt + 2f) {
                jumped = true;
                stable = 0;
            } else {
                stable = Math.min(stable + 1, 1000);
            }
        } else {
            stable = 0;
        }
        havePrev = true;
        prevX = x;
        prevY = y;
        prevZ = z;
        prevMs = nowMs;

        if (!cam) {
            quality(map, jumped);
            if (jumped) {
                haveStep = false;
            }
            heading(nowMs);
            if (frameProof == null && stable >= 1 && map != null && map.group == 'A' && map.isTownLike()
                && map.walk.length > 0) {
                statistic(map, x, z);
            }
        }

        // ---- the gate: a second reading, a map, and the point on it
        String gate = null, gateShort = null, gateDetail = null;
        if (stable < 1) {
            gate = jumped ? "jump " + Math.round(jump) + " m" : "wait: 2nd reading";
            gateShort = "wait";
        } else if (map == null) {
            gate = "no map loaded";
            gateShort = "no map";
        } else {
            float[] box = map.bounds;
            float grow = BOUNDS_GROW;
            if (!map.isTownLike()) {
                grow = Math.max(grow, BOUNDS_SHARE * Math.max(box[2] - box[0], box[3] - box[1]));
            }
            if (x < box[0] - grow || x > box[2] + grow || z < box[1] - grow || z > box[3] + grow) {
                gate = "Position read, off this map: x " + Math.round(x) + " z " + Math.round(z);
                gateDetail = "map x " + Math.round(box[0]) + ".." + Math.round(box[2]) + " z " + Math.round(box[1])
                    + ".." + Math.round(box[3]);
                gateShort = "off map " + Math.round(x) + "," + Math.round(z);
            } else if (map.yRange != null && (y < map.yRange[0] - HEIGHT_GROW || y > map.yRange[1] + HEIGHT_GROW)) {
                gate = "Position read, off this map: x " + Math.round(x) + " z " + Math.round(z) + " height "
                    + Math.round(y);
                gateDetail = "map height " + Math.round(map.yRange[0]) + ".." + Math.round(map.yRange[1]);
                gateShort = "off map height " + Math.round(y);
            }
        }
        if (gate != null) {
            if (cam) {
                line = fail;
                detail = fallbacks(chainFailed, gateShort);
            } else if (gateDetail != null) {
                line = gate;
                detail = "POS ok " + form + " " + SRC_NAME[src] + ", " + gateDetail;
            } else {
                line = "POS ok " + form + " " + SRC_NAME[src] + " " + Math.round(x) + "," + Math.round(y) + ","
                    + Math.round(z) + " " + gate;
            }
            return null;
        }

        if (cam) {
            // The camera marker shows, and the screen still says why the player was not found.
            line = fail;
            detail = fallbacks(chainFailed, camStatus);
            return new Fix(map.id, x, y, z, false, 0f, 0f, true, "", SRC_NAME[src]);
        }
        boolean arrow = false;
        float hx = 0f, hz = 0f;
        if (headSign != 0 && haveNodeHeading) {
            arrow = true;
            hx = headSign * nodeHx;
            hz = headSign * nodeHz;
        } else if (haveMove && nowMs - moveMs <= HEADING_KEEP_MS) {
            arrow = true;
            hx = moveX;
            hz = moveZ;
        }
        return new Fix(map.id, x, y, z, arrow, hx, hz, false, form, SRC_NAME[src]);
    }

    /** "FB day 0 swp 0/812 scan none 143MB 6s cam K1": where each fallback stands. */
    private String fallbacks(boolean chainFailed, String camStatus) {
        if (!chainFailed) {
            return "FB cam " + camStatus;       // the chain reached the node: no other player source to try
        }
        return "FB day " + dayStatus + " swp " + sweepStatus + " scan " + scanStatus + " cam " + camStatus;
    }

    // ------------------------------------------------------------------ source 1: the id list

    /** The player's matrix node by the verified chain, or 0 with fail set to the hop that stopped it. */
    private long idsNode() throws Exception {
        long docRaw = mem.u32(GAME_DOCUMENT), doc = heap(docRaw);
        if (doc == 0) {
            fail = "POS root: doc " + hx(docRaw);
            return 0;
        }
        long memberRaw = mem.u32(doc + 0x08), member = heap(memberRaw);
        if (member == 0) {
            fail = "POS root: doc " + hx(doc) + " member " + hx(memberRaw);
            return 0;
        }
        rMember = member;
        long appRaw = mem.u32(APP_DOCUMENT), app = heap(appRaw);
        if (app == 0) {
            fail = "POS root: app " + hx(appRaw);
            return 0;
        }
        long appMemRaw = mem.u32(app + 0x04), appMem = heap(appMemRaw);
        if (appMem == 0) {
            fail = "POS root: app " + hx(app) + " member " + hx(appMemRaw);
            return 0;
        }
        long mgrRaw = mem.u32(appMem + 0x0C), mgr = heap(mgrRaw);
        rMgr = mgr;

        // ---- the id list: slot 0 is the player being played
        long bRaw = mem.u32(member + 0x38), e = mem.u32(member + 0x3C), b = heap(bRaw);
        long count = b != 0 && e >= b && (e - b) % 4 == 0 ? (e - b) / 4 : -1;
        boolean listOk = count >= 1 && count <= 64;
        long id = listOk ? mem.u32(b) : 0;
        if (id == 0) {
            fail = "POS ids: b " + hx(bRaw) + " n " + (count < 0 ? "?" : Long.toString(count)) + " id "
                + (listOk ? "0" : "-");
            once("ids-none", "pos IDs: b=" + hex(bRaw) + " e=" + hex(e) + " mgr=" + hex(mgrRaw)
                + " -> no player id (list " + (listOk ? "ok, slot 0 is 0" : "not usable") + ")");
            dropCache();
            return 0;
        }
        if (mgr == 0) {
            fail = "POS mgr: appMem " + hx(appMem) + " +0C " + hx(mgrRaw);
            dropCache();
            return 0;
        }
        if (once.add("ids-ok")) {
            log.line("pos IDs: b=" + hex(b) + " e=" + hex(e) + " id=" + hex(id) + " nextId="
                + hex(mem.u32(NEXT_ACTOR_ID)) + " mgr=" + hex(mgr) + " -> id list and manager passed");
        }

        // ---- the player object: from the cache, or by walking the actor map twice
        long p;
        if (cacheP != 0 && cacheId == id && cacheMgr == mgr) {
            p = cacheP;
        } else {
            int[] steps = new int[1];
            long actor = walk(mgr, id, steps);
            if (actor == 0) {
                fail = "POS walk: id " + hx(id) + " absent, " + steps[0] + " steps, mgr " + hx(mgr);
                once("walk-none", "pos actor walk: id " + hex(id) + " not found in " + steps[0] + " steps");
                return 0;
            }
            long again = walk(mgr, id, null);
            if (actor != again) {
                fail = "POS walk: id " + hx(id) + " moved " + hx(actor) + "/" + hx(again);
                return 0;
            }
            // The map holds the object's actor part (object + 0x28); the object base is tried too.
            p = actor - 0x28;
            if (!(heapPointer(p) && mem.u32(p + 0x54) == id) && mem.u32(actor + 0x54) == id) {
                p = actor;
                once("walk-base", "pos actor walk: the map value is the object base here");
            }
            if (!heapPointer(p)) {
                fail = "POS obj: actor " + hx(actor);
                return 0;
            }
            if (once.add("walk-ok")) {
                log.line("pos actor walk: steps=" + steps[0] + " actor=" + hex(actor) + " object=" + hex(p)
                    + " class words " + hex(mem.u32(p)) + " / " + hex(mem.u32(p + 0x28)) + " / "
                    + hex(mem.u32(p + 0xC0)) + " (" + formWord(playerType(p)) + "), manager at +0x98 "
                    + (mem.u32(p + 0x98) == mgr ? "agrees" : "differs: " + hex(mem.u32(p + 0x98))));
            }
        }
        long idAt = mem.u32(p + 0x54);
        if (idAt != id) {
            dropCache();
            fail = "POS obj: " + hx(p) + " +54 " + hx(idAt) + " not id " + hx(id);
            return 0;
        }
        rP = p;
        rForm = playerType(p);

        // ---- its context (which points back at it), or the node itself
        long xRaw = mem.u32(p + 0xC4), xp = heap(xRaw);
        if (xp == 0) {
            dropCache();
            fail = "POS ctx: obj " + hx(p) + " +C4 " + hx(xRaw);
            return 0;
        }
        long xvt = mem.u32(xp), back = mem.u32(xp + 0x100);
        long node;
        if (back == p) {
            long nodeRaw = mem.u32(xp + 0x10);
            node = heap(nodeRaw);
            if (node == 0) {
                dropCache();
                fail = "POS node: ctx " + hx(xp) + " +10 " + hx(nodeRaw);
                return 0;
            }
        } else if (xvt == NODE_VT) {
            node = xp;                  // an object that holds its node directly (the two boss players)
        } else {
            dropCache();
            fail = "POS ctx: " + hx(xp) + " vt " + hx(xvt) + " back " + hx(back);
            once("ctx-bad", "pos ctx failed: object " + hex(p) + " class words " + hex(mem.u32(p)) + " / "
                + hex(mem.u32(p + 0x28)) + " / " + hex(mem.u32(p + 0xC0)) + ", +0xC4 " + hex(xp) + " vtable "
                + hex(xvt) + " owner " + hex(back));
            return 0;
        }
        long nvt = mem.u32(node);
        if (nvt != NODE_VT && !nodeByNumbers(node)) {
            dropCache();
            fail = "POS node: " + hx(node) + " vt " + hx(nvt);
            return 0;
        }
        cacheId = id;
        cacheMgr = mgr;
        cacheP = p;
        if (once.add("ctx-ok-" + rForm)) {
            log.line("pos ctx: " + formWord(rForm) + ", +0xC4 " + hex(xp) + " vtable " + hex(xvt)
                + (back == p ? " points back at the object" : " is the node itself") + ", node " + hex(node)
                + " vtable " + hex(nvt) + ", day static " + hex(mem.u32(DAY_STATIC))
                + (mem.u32(DAY_STATIC) == xp ? " agrees" : ""));
        }
        return node;
    }

    /** std::map lower bound, at most MAX_WALK steps; 0 when the id is not there. */
    private long walk(long mgr, long id, int[] stepsOut) throws Exception {
        if (stepsOut != null) {
            stepsOut[0] = 0;
        }
        long head = heap(mem.u32(mgr + 0x08));
        if (head == 0) {
            return 0;
        }
        long n = heap(mem.u32(head + 0x04));
        long candidate = head;
        int steps = 0;
        while (true) {
            if (n == 0) {
                break;
            }
            if (n == head || mem.u8(n + 0x15) != 0) {
                break;
            }
            if (++steps > MAX_WALK) {
                candidate = head;
                break;
            }
            if (mem.u32(n + 0x0C) < id) {
                n = heap(mem.u32(n + 0x08));
            } else {
                candidate = n;
                n = heap(mem.u32(n));
            }
        }
        if (stepsOut != null) {
            stepsOut[0] = steps;
        }
        if (candidate == head || mem.u32(candidate + 0x0C) != id) {
            return 0;
        }
        return heap(mem.u32(candidate + 0x10));
    }

    /** Index into PLAYER_VT, or -1. */
    private int playerType(long p) throws Exception {
        long a = mem.u32(p);
        for (int i = 0; i < PLAYER_VT.length; i++) {
            if (a == PLAYER_VT[i][0]) {
                return mem.u32(p + 0x28) == PLAYER_VT[i][1] && mem.u32(p + 0xC0) == PLAYER_VT[i][2] ? i : -1;
            }
        }
        return -1;
    }

    private static String formWord(int type) {
        return type == 0 ? "day Sonic" : type == TYPE_WEREHOG ? "Werehog" : type == 2 ? "third day class"
            : "a class not in the list";
    }

    /**
     * A node whose vtable is not the known one is still taken when its numbers prove it: the
     * translation of its local matrix (+0xB0) is its position (+0x70), bit for bit, and its
     * rotation is one.
     */
    private boolean nodeByNumbers(long node) throws Exception {
        long a = mem.u32(node + 0x70), b = mem.u32(node + 0x74), c = mem.u32(node + 0x78);
        if ((a | b | c) == 0 || a != mem.u32(node + 0xB0) || b != mem.u32(node + 0xB4) || c != mem.u32(node + 0xB8)) {
            return false;
        }
        float q0 = fl(mem.u32(node + 0x60)), q1 = fl(mem.u32(node + 0x64)), q2 = fl(mem.u32(node + 0x68)),
            q3 = fl(mem.u32(node + 0x6C));
        float n = q0 * q0 + q1 * q1 + q2 * q2 + q3 * q3;
        return sane(fl(a)) && sane(fl(b)) && sane(fl(c)) && n >= 0.98f && n <= 1.02f;
    }

    // ------------------------------------------------------------------ sources 2..4: a context

    /** The node behind a player context whose owner points back at it, or 0 (ctxWhy says which hop). */
    private long contextNode(long ctx) throws Exception {
        long p = heap(mem.u32(ctx + 0x100));
        if (p == 0 || mem.u32(p + 0xC4) != ctx) {
            ctxWhy = "back";
            return 0;
        }
        long node = heap(mem.u32(ctx + 0x10));
        if (node == 0 || (mem.u32(node) != NODE_VT && !nodeByNumbers(node))) {
            ctxWhy = "node";
            return 0;
        }
        rP = p;
        rForm = playerType(p);
        return node;
    }

    /** The static day context (day Sonic and the third class register there; the Werehog does not). */
    private long dayNode() throws Exception {
        long raw = mem.u32(DAY_STATIC), ctx = heap(raw);
        if (ctx == 0) {
            dayStatus = raw == 0 ? "0" : "bad";
            return 0;
        }
        long vt = mem.u32(ctx);
        if (vt != CONTEXT_VT[0] && vt != CONTEXT_VT[2]) {
            dayStatus = "vt";
            return 0;
        }
        long node = contextNode(ctx);
        dayStatus = node == 0 ? ctxWhy : "ok";
        return node;
    }

    /**
     * One in-order walk over the whole actor map, looking for objects of a known player class
     * whose context points back at them. Taken only when exactly one
     * of the form the game's day/night flag names.
     */
    private void sweep(long nowMs, boolean werehog) throws Exception {
        if (rMgr == 0) {
            sweepStatus = "no mgr";
            return;
        }
        if (sweepRuns >= SWEEP_RUNS || nowMs < sweepNextMs) {
            return;
        }
        sweepRuns++;
        sweepNextMs = nowMs + 4000L * sweepRuns;
        long head = heap(mem.u32(rMgr + 0x08));
        if (head == 0) {
            sweepStatus = "no map";
            return;
        }
        long n = heap(mem.u32(head + 0x04));
        int sp = 0, nodes = 0, pushed = 0, found = 0, ofForm = 0;
        long one = 0, oneOfForm = 0;
        while (true) {
            while (n != 0 && n != head && mem.u8(n + 0x15) == 0) {
                if (sp == SWEEP_STACK || ++pushed > SWEEP_NODES) {
                    sweepStatus = "big";
                    log.line("pos sweep: the actor map is too large or not a tree, given up after " + nodes + " nodes");
                    return;
                }
                sweepStack[sp++] = n;
                n = heap(mem.u32(n));
            }
            if (sp == 0) {
                break;
            }
            n = sweepStack[--sp];
            nodes++;
            long value = heap(mem.u32(n + 0x10));
            for (int k = 0; k < 2 && value != 0; k++) {
                long p = k == 0 ? value - 0x28 : value;
                int type = heapPointer(p) ? playerType(p) : -1;
                if (type < 0) {
                    continue;
                }
                long ctx = heap(mem.u32(p + 0xC4));
                if (ctx != 0 && mem.u32(ctx + 0x100) == p && contextForm(ctx) == type) {
                    found++;
                    one = ctx;
                    if ((type == TYPE_WEREHOG) == werehog) {
                        ofForm++;
                        oneOfForm = ctx;
                    }
                    break;
                }
            }
            n = heap(mem.u32(n + 0x08));
        }
        sweepStatus = found + "/" + nodes;
        // A lone object of the other form is not the one being played (a parked day Sonic by night).
        long taken = ofForm == 1 ? oneOfForm : 0;
        log.line("pos sweep " + sweepRuns + ": " + nodes + " actors, " + found + " player objects, " + ofForm
            + " of the " + (werehog ? "night" : "day") + " form -> " + (taken != 0 ? "context " + hex(taken) + " taken"
                : "none taken"));
        if (taken != 0) {
            foundCtx = taken;
            foundSrc = SRC_SWEEP;
        }
    }

    // ------------------------------------------------------------------ the node's numbers

    /**
     * Reads the node into x, y, z and the rotation. Null when the numbers are a place; else the
     * screen's line.
     */
    private String numbers(long node) throws Exception {
        int fresh = 0;
        boolean steady = false;
        for (int attempt = 0; attempt < 3 && !steady; attempt++) {
            mem.block(node + NODE_FROM, nodeA, NODE_BYTES);
            fresh = mem.u8(node + 0x38);
            mem.block(node + NODE_FROM, nodeB, NODE_BYTES);
            steady = Arrays.equals(nodeA, nodeB);
        }
        if (!steady) {
            return "POS num N5: changed while it was read";
        }
        qx = f(0x60);
        qy = f(0x64);
        qz = f(0x68);
        qw = f(0x6C);
        float lx = f(0x70), ly = f(0x74), lz = f(0x78);
        float wx = f(0xF0), wy = f(0xF4), wz = f(0xF8);
        if (!sane(lx) || !sane(ly) || !sane(lz) || (lx == 0f && ly == 0f && lz == 0f)) {
            return "POS num N1: pos " + show(lx) + "," + show(ly) + "," + show(lz);
        }
        float qn = qx * qx + qy * qy + qz * qz + qw * qw;
        if (!(qn >= 0.98f && qn <= 1.02f)) {
            return String.format(Locale.US, "POS num N2: q2 %.3f pos %s,%s,%s", qn, show(lx), show(ly), show(lz));
        }
        // The position is the node's own value, the one the game's GetPosition returns. The world
        // matrix is a cache that is filled in later; it is looked at only when the node says it is
        // up to date, and it replaces the local value only when it then differs three times in a
        // row (a node that hangs under a moving parent).
        boolean worldOk = Math.abs(f(0xFC) - 1f) < 0.001f && unit(0xC0) && unit(0xD0) && unit(0xE0)
            && sane(wx) && sane(wy) && sane(wz);
        boolean differs = worldOk && dist(lx, ly, lz, wx, wy, wz) >= 0.5f;
        if (fresh != 0) {
            n4Fresh = differs ? Math.min(n4Fresh + 1, 1000) : 0;
        }
        localIsWorld = worldOk && !differs;
        if (differs && fresh != 0 && n4Fresh >= 3) {
            x = wx;
            y = wy;
            z = wz;
            once("n4", String.format(Locale.US, "pos N4: the node has a parent (local %.1f, %.1f, %.1f, world "
                + "%.1f, %.1f, %.1f), the world translation is used", lx, ly, lz, wx, wy, wz));
        } else {
            x = lx;
            y = ly;
            z = lz;
        }
        if (once.add("pos-ok")) {
            log.line(String.format(Locale.US, "pos first numbers: local (%.2f, %.2f, %.2f) world (%.2f, %.2f, %.2f) "
                + "cache byte %d |q|^2 %.4f -> passed", lx, ly, lz, wx, wy, wz, fresh, qn));
        }
        return null;
    }

    private static String show(float v) {
        return Float.isNaN(v) ? "nan" : Float.isInfinite(v) || Math.abs(v) >= 100000f ? "big"
            : Integer.toString(Math.round(v));
    }

    // ------------------------------------------------------------------ source 5: the camera

    /** Null when x, y, z hold the camera's place; else the short word of the check that failed. */
    private String camera(long p, long member) throws Exception {
        long cam = camCache != 0 && cameraK1(camCache) ? camCache : 0;
        if (cam == 0) {
            camCache = 0;
            cam = findCamera(p, member);
            if (cam == 0) {
                return camWhy;
            }
            camCache = cam;
        }
        mem.block(cam + CAMERA_FROM, camA, CAMERA_BYTES);
        mem.block(cam + CAMERA_FROM, camB, CAMERA_BYTES);
        if (!Arrays.equals(camA, camB)) {
            return "busy";
        }
        float[] m = new float[16];
        for (int i = 0; i < 16; i++) {
            m[i] = fl(be32(camA, i * 4));
        }
        float cx = fl(be32(camA, 0x80)), cy = fl(be32(camA, 0x84)), cz = fl(be32(camA, 0x88));
        // K2: the view matrix is a rigid one (three unit axes at right angles, determinant +1)
        double l0 = Math.sqrt(m[0] * m[0] + m[1] * m[1] + m[2] * m[2]);
        double l1 = Math.sqrt(m[4] * m[4] + m[5] * m[5] + m[6] * m[6]);
        double l2 = Math.sqrt(m[8] * m[8] + m[9] * m[9] + m[10] * m[10]);
        double o01 = m[0] * m[4] + m[1] * m[5] + m[2] * m[6];
        double o02 = m[0] * m[8] + m[1] * m[9] + m[2] * m[10];
        double o12 = m[4] * m[8] + m[5] * m[9] + m[6] * m[10];
        double det = m[0] * (m[5] * m[10] - m[6] * m[9]) - m[1] * (m[4] * m[10] - m[6] * m[8])
            + m[2] * (m[4] * m[9] - m[5] * m[8]);
        boolean k2 = Math.abs(l0 - 1) < 0.001 && Math.abs(l1 - 1) < 0.001 && Math.abs(l2 - 1) < 0.001
            && Math.abs(o01) < 0.001 && Math.abs(o02) < 0.001 && Math.abs(o12) < 0.001
            && Math.abs(m[15] - 1f) < 0.001 && det > 0.9;
        if (!k2) {
            once("cam-k2", String.format(Locale.US, "pos camera %s: K2 failed (lengths %.4f %.4f %.4f, det %.3f)",
                hex(cam), l0, l1, l2, det));
            return "K2";
        }
        if (!sane(cx) || !sane(cy) || !sane(cz) || (cx == 0f && cy == 0f && cz == 0f)) {
            return "num";
        }
        // K3: the view matrix sends the camera's own place to the origin. Only the true position
        // does that; both ways of laying a matrix out in memory are tried.
        double rx = cx * m[0] + cy * m[4] + cz * m[8] + m[12];
        double ry = cx * m[1] + cy * m[5] + cz * m[9] + m[13];
        double rz = cx * m[2] + cy * m[6] + cz * m[10] + m[14];
        double rows = Math.sqrt(rx * rx + ry * ry + rz * rz);
        double sx = cx * m[0] + cy * m[1] + cz * m[2] + m[3];
        double sy = cx * m[4] + cy * m[5] + cz * m[6] + m[7];
        double sz = cx * m[8] + cy * m[9] + cz * m[10] + m[11];
        double columns = Math.sqrt(sx * sx + sy * sy + sz * sz);
        double limit = 0.02 * (1.0 + Math.sqrt(cx * cx + cy * cy + cz * cz));
        if (!(Math.min(rows, columns) < limit)) {
            once("cam-k3", String.format(Locale.US, "pos camera %s: K3 failed, residual %.3f (rows) / %.3f (columns), "
                + "limit %.3f", hex(cam), rows, columns, limit));
            return "K3";
        }
        if (once.add("cam-ok")) {
            log.line(String.format(Locale.US, "pos camera %s: K1 K2 K3 passed (residual %.3f rows / %.3f columns), "
                + "position (%.1f, %.1f, %.1f)", hex(cam), rows, columns, cx, cy, cz));
        }
        x = cx;
        y = cy;
        z = cz;
        return null;
    }

    private boolean cameraK1(long cam) throws Exception {
        return mem.u32(cam) == CAMERA_VT && mem.u32(cam + 0x28) == CAMERA_VT_28
            && mem.u32(cam + 0x120) == CAMERA_INNER_VT;
    }

    /** The camera of the world W, when it carries the camera's three type marks; else 0. */
    private long cameraOf(long world) throws Exception {
        long worldMember = world == 0 ? 0 : heap(mem.u32(world + 0x98));
        long cam = worldMember == 0 ? 0 : heap(mem.u32(worldMember + 0x0C));
        return cam != 0 && cameraK1(cam) ? cam : 0;
    }

    /**
     * Through the player's world when a player object was reached, else through the game
     * document's list of worlds (at most 8, the one named "main" first).
     */
    private long findCamera(long p, long member) throws Exception {
        int worlds = 0;
        if (p != 0) {
            long holder = heap(mem.u32(p + 0xBC));
            long world = holder == 0 ? 0 : heap(mem.u32(holder + 0x04));
            if (world != 0) {
                worlds++;
                long cam = cameraOf(world);
                if (cam != 0) {
                    return cam;
                }
            }
        }
        long first = 0;
        long head = member == 0 ? 0 : heap(mem.u32(member + 0x10));
        if (head != 0) {
            long[] stack = new long[16];
            int sp = 0, seen = 0, turns = 0;
            long n = heap(mem.u32(head + 0x04));
            while (seen < 8 && turns++ < 64) {
                while (n != 0 && n != head && sp < stack.length) {
                    stack[sp++] = n;
                    n = heap(mem.u32(n));
                    if (++turns > 64) {
                        break;
                    }
                }
                if (sp == 0) {
                    break;
                }
                n = stack[--sp];
                seen++;
                long world = heap(mem.u32(n + 0x10));
                if (world != 0) {
                    worlds++;
                    long cam = cameraOf(world);
                    if (cam != 0) {
                        long name = heap(mem.u32(n + 0x0C));
                        if (name != 0 && mem.u8(name) == 'm' && mem.u8(name + 1) == 'a' && mem.u8(name + 2) == 'i'
                            && mem.u8(name + 3) == 'n' && mem.u8(name + 4) == 0) {
                            return cam;
                        }
                        if (first == 0) {
                            first = cam;
                        }
                    }
                }
                n = heap(mem.u32(n + 0x08));
            }
        }
        if (first == 0) {
            camWhy = worlds == 0 ? "no world" : "K1";
        }
        return first;
    }

    // ------------------------------------------------------------------ notes for the log only

    /**
     * The first reading in a place against the map's start point. It once was the
     * proof the marker waited for; now it is a line in the log that says how good the frame is.
     */
    private void quality(MapData map, boolean jumped) {
        if (!haveFirst) {
            haveFirst = true;
            firstX = x;
            firstY = y;
            firstZ = z;
        } else if (!firstChecked) {
            firstChecked = true;
            firstConfirmed = !jumped && stable >= 1;
        }
        if (firstJudged || map == null || !firstChecked) {
            return;
        }
        firstJudged = true;
        if (!firstConfirmed) {
            log.line("pos first fix in " + map.id + ": the next reading did not confirm it, not compared");
        } else if (map.spawn == null) {
            log.line("pos first fix in " + map.id + ": the map has no start point to compare with");
        } else {
            float sx = map.spawn[0], sz = map.spawn[2];
            float d = (float) Math.hypot(firstX - sx, firstZ - sz);
            float dy = Math.abs(firstY - map.spawn[1]);
            boolean near = d <= SPAWN_XZ && dy <= SPAWN_Y;
            boolean fromOrigin = Math.hypot(sx, sz) >= SPAWN_FROM_ORIGIN;
            boolean telling = fromOrigin && spawnTellsFrames(sx, sz);
            boolean match = map.group == 'A' && near && telling;
            log.line(String.format(Locale.US, "pos first fix in %s (group %c): (%.1f, %.1f, %.1f), %.1f m from the "
                + "start point, %.1f m in height -> %s", map.id, map.group, firstX, firstY, firstZ, d, dy,
                match ? "MATCH" : !near ? "no match (normal when the place was not entered at its start)"
                    : !fromOrigin ? "near, but this start point is too close to the origin to prove anything"
                    : !telling ? "near, but this start point looks the same in a mirrored frame"
                    : "near, but only a group A map can prove the frame"));
            if (match && frameProof == null) {
                frameProof = "start point";
                log.line("pos frame: confirmed by the start point of " + map.id);
            }
        }
    }

    /**
     * False when the start point lies so close to one of its own mirrored or turned images that
     * a reading in that wrong frame would match it as well: such a start point proves nothing.
     */
    static boolean spawnTellsFrames(float x, float z) {
        float[] ix = {x, -x, -x, z, -z, z, -z};
        float[] iz = {-z, z, -z, x, -x, -x, x};
        for (int i = 0; i < ix.length; i++) {
            if (Math.hypot(x - ix[i], z - iz[i]) < 2f * SPAWN_XZ + 2f) {
                return false;
            }
        }
        return true;
    }

    /**
     * The arrow. Movement direction needs no assumption. The node's own Z column is used only
     * after eight movement samples agreed with it (or with its opposite) at least seven times.
     */
    private void heading(long nowMs) {
        // candidate 1: world matrix Z column; candidate 2: the quaternion applied to (0, 0, 1)
        float zx = f(0xE0), zy = f(0xE4), zz = f(0xE8);
        float fx = 2f * (qx * qz + qw * qy), fy = 2f * (qy * qz - qw * qx), fz = 1f - 2f * (qx * qx + qy * qy);
        float flat = (float) Math.hypot(zx, zz);
        haveNodeHeading = localIsWorld && Math.abs(zx - fx) < 0.02f && Math.abs(zy - fy) < 0.02f
            && Math.abs(zz - fz) < 0.02f && flat > 0.3f;
        if (haveNodeHeading) {
            nodeHx = zx / flat;
            nodeHz = zz / flat;
        }
        if (!haveStep || stable < 1) {
            haveStep = true;
            stepX = x;
            stepZ = z;
            return;
        }
        float dx = x - stepX, dz = z - stepZ;
        float step = (float) Math.hypot(dx, dz);
        if (step <= STEP_FOR_HEADING) {
            return;
        }
        stepX = x;
        stepZ = z;
        moveX = dx / step;
        moveZ = dz / step;
        moveMs = nowMs;
        haveMove = true;
        if (headSign != 0 || headBatches >= 4 || !haveNodeHeading) {
            return;
        }
        float dot = moveX * nodeHx + moveZ * nodeHz;
        headSamples++;
        if (dot > 0.7f) {
            headAgree++;
        } else if (dot < -0.7f) {
            headOpposite++;
        }
        if (headSamples < 8) {
            return;
        }
        headBatches++;
        String verdict;
        if (headAgree >= 7) {
            headSign = 1;
            verdict = "the node's +Z is forward: accepted";
        } else if (headOpposite >= 7) {
            headSign = -1;
            verdict = "the node's -Z is forward: accepted, flipped";
        } else {
            verdict = "no clear answer: the arrow stays on the movement direction";
        }
        log.line("pos heading validation: " + headSamples + " samples, " + headAgree + " agree, "
            + headOpposite + " opposite -> " + verdict);
        headSamples = headAgree = headOpposite = 0;
    }

    /**
     * For the log: many readings in a town or Entrance Stage that lie on its walkways (the
     * navigation mesh outline), while the same readings mirrored, turned or moved by 12 m or 25 m
     * do NOT lie on them, confirm that the map and the game use one frame.
     */
    private void statistic(MapData map, float x, float z) {
        if (statCount > 0) {
            int last = (statNext + STAT_KEEP - 1) % STAT_KEEP;
            if (Math.hypot(x - statX[last], z - statZ[last]) < 1.0) {
                return;                 // standing still adds nothing
            }
        }
        statX[statNext] = x;
        statZ[statNext] = z;
        statNext = (statNext + 1) % STAT_KEEP;
        statCount = Math.min(statCount + 1, STAT_KEEP);
        statAdded++;
        if (statCount < STAT_MIN || statAdded % 4 != 0) {
            return;
        }
        float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, z0 = Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
        for (int i = 0; i < statCount; i++) {
            x0 = Math.min(x0, statX[i]);
            x1 = Math.max(x1, statX[i]);
            z0 = Math.min(z0, statZ[i]);
            z1 = Math.max(z1, statZ[i]);
        }
        // The path must have width as well as length: a straight walk fits many frames.
        float spread = Math.max(x1 - x0, z1 - z0);
        if (spread < STAT_SPREAD || Math.min(x1 - x0, z1 - z0) < STAT_WIDTH) {
            return;
        }
        int own = onWalk(map, 0);
        int rival = 0, rivalFrame = 0;
        if (own >= STAT_SHARE * statCount) {
            for (int frame = 1; frame < FRAMES; frame++) {
                int n = onWalk(map, frame);
                if (n > rival) {
                    rival = n;
                    rivalFrame = frame;
                }
            }
        }
        boolean fits = own >= STAT_SHARE * statCount;
        boolean proven = fits && rival <= STAT_RIVAL * statCount;
        if (proven || !statLogged || (fits && !statRivalLogged)) {
            statLogged = true;
            statRivalLogged |= fits;
            log.line(String.format(Locale.US, "pos frame statistic in %s: %d readings over %.0f m, %d within "
                + "%.0f m of a walkway%s -> %s", map.id, statCount, spread, own, STAT_NEAR,
                fits ? "; best wrong frame (" + frameName(rivalFrame) + ") fits " + rival : "",
                proven ? "CONFIRMED" : fits ? "not confirmed: the path would fit a wrong frame too"
                    : "not confirmed yet"));
        }
        if (proven) {
            frameProof = "town walkways";
            log.line("pos frame: confirmed by the walkways of " + map.id);
        }
    }

    /** The true frame, seven mirrored or turned ones, and shifts of 12 m and 25 m in eight directions. */
    private static final int FRAMES = 24;
    private static final String[] FRAME_NAMES = {"true", "Z mirrored", "X mirrored", "turned 180", "X and Z swapped",
        "swapped and turned", "turned 90", "turned 270"};

    private static String frameName(int frame) {
        return frame < 8 ? FRAME_NAMES[frame] : "moved " + (frame < 16 ? 12 : 25) + " m at " + (frame % 8) * 45 + " degrees";
    }

    /** How many of the kept readings lie within STAT_NEAR of a walkway when read in the given frame. */
    private int onWalk(MapData map, int frame) {
        int near = 0;
        for (int i = 0; i < statCount; i++) {
            float x = statX[i], z = statZ[i], tx, tz;
            switch (frame) {
                case 0: tx = x; tz = z; break;
                case 1: tx = x; tz = -z; break;
                case 2: tx = -x; tz = z; break;
                case 3: tx = -x; tz = -z; break;
                case 4: tx = z; tz = x; break;
                case 5: tx = -z; tz = -x; break;
                case 6: tx = z; tz = -x; break;
                case 7: tx = -z; tz = x; break;
                default: {
                    double angle = (frame % 8) * Math.PI / 4.0;
                    float by = frame < 16 ? 12f : 25f;
                    tx = x + by * (float) Math.cos(angle);
                    tz = z + by * (float) Math.sin(angle);
                    break;
                }
            }
            if (map.walkDistance(tx, tz) <= STAT_NEAR) {
                near++;
            }
        }
        return near;
    }

    // ------------------------------------------------------------------ helpers

    private void once(String key, String text) {
        if (once.add(key)) {
            log.line(text);
        }
    }

    /**
     * What the screen shows, into the log: at once when the kind of state changes (another step
     * code, marker or none), and every five seconds while only its numbers move.
     */
    private void logScreen(long nowMs, Fix fix) {
        String key, text;
        if (fix != null) {
            key = fix.tag() + fix.form + fix.source + (line == null ? "" : head(line));
            text = String.format(Locale.US, "pos screen: marker %s %s %s at (%.1f, %.1f, %.1f)%s", fix.tag(), fix.form,
                fix.source, fix.x, fix.y, fix.z, line == null ? "" : " | " + line + (detail == null ? "" : " | " + detail));
        } else {
            key = line == null ? "" : head(line);
            text = "pos screen: " + line + (detail == null ? "" : " | " + detail);
        }
        boolean newKind = !key.equals(screenKey);
        // While only the numbers move: a failing state every five seconds, a marker every thirty.
        if (!newKind && (text.equals(screenText) || nowMs - screenMs < (fix != null ? 6 : 1) * STATE_LOG_MS)) {
            return;
        }
        if (newKind && screenKey != null && nowMs - screenMs < 250L && fix == null) {
            return;                     // a state that lasts one poll (the second reading) is not worth a line
        }
        screenKey = key;
        screenText = text;
        screenMs = nowMs;
        log.line(text);
    }

    /** The step code of a line: its first two words ("POS ids:"). */
    private static String head(String text) {
        int a = text.indexOf(' ');
        int b = a < 0 ? -1 : text.indexOf(' ', a + 1);
        return b < 0 ? text : text.substring(0, b);
    }

    private float f(int nodeOffset) {
        return fl(be32(nodeA, nodeOffset - NODE_FROM));
    }

    private static float fl(long bits) {
        return Float.intBitsToFloat((int) bits);
    }

    private boolean unit(int nodeOffset) {
        float a = f(nodeOffset), b = f(nodeOffset + 4), c = f(nodeOffset + 8);
        float n = a * a + b * b + c * c;
        return n >= 0.98f * 0.98f && n <= 1.02f * 1.02f;
    }

    private static boolean sane(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v) && Math.abs(v) < 100000f;
    }

    private static float dist(float ax, float ay, float az, float bx, float by, float bz) {
        float dx = ax - bx, dy = ay - by, dz = az - bz;
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static long be32(byte[] b, int at) {
        return ((b[at] & 0xFFL) << 24) | ((b[at + 1] & 0xFFL) << 16) | ((b[at + 2] & 0xFFL) << 8)
            | (b[at + 3] & 0xFFL);
    }

    /** The game's two heaps, 4-byte aligned. */
    static boolean heapPointer(long p) {
        return (p & 3L) == 0 && ((p >= 0x00020000L && p < 0x7FEA0000L) || (p >= 0xA0000000L && p < 0xFFFF0000L));
    }

    private static long heap(long value) {
        return heapPointer(value) ? value : 0;
    }

    private static String hex(long value) {
        return "0x" + Long.toHexString(value);
    }

    /** Hex for the screen: capitals, no prefix ("4C2B0000"). */
    private static String hx(long value) {
        return Long.toHexString(value).toUpperCase(Locale.US);
    }
}
