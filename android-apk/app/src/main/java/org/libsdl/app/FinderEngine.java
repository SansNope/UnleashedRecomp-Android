package org.libsdl.app;

import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ScheduledExecutorService;

/**
 * The Finder: searches the game's memory for a number the player can see, then narrows the
 * matches each time the number changes, until a few addresses are left to pick from.
 *
 * Strictly read-only. All memory work runs on LivePoller's one worker thread, in slices of at
 * most 8 MiB or 40 ms so the live poll keeps running in between. The public methods are called
 * on the main thread and only enqueue work; every Status handed out is immutable.
 *
 * Search scope (kernel/heap.cpp): the windows after the known base pointers, the user
 * heap 0x00020000..0x7FEA0000 and the game image 0x82000000..0x84000000, resident pages only.
 * The reserved gap, the function table and the physical heap are never read.
 */
final class FinderEngine {
    static final int TYPE_U8 = 1, TYPE_U16 = 2, TYPE_U32 = 4, TYPE_F32 = 5;

    static final int BASE_NONE = 0;     // heap address, valid in this run only
    static final int BASE_STATIC = 1;   // address in the game image: fixed, no base needed
    static final int BASE_SAVE = 2;     // save block pointer,        window 0xA000
    static final int BASE_STAGE = 3;    // stage (game document) member, window 0x400
    static final int BASE_PARAM = 4;    // game parameter object,     window 0x100
    static final int BASE_APP = 5;      // application document member, window 0x1E0

    static final int PHASE_IDLE = 0;       // nothing scanned yet for the selected target
    static final int PHASE_SCANNING = 1;   // first scan running
    static final int PHASE_NARROWING = 2;
    static final int PHASE_RESULTS = 3;    // count is final; candidates filled when count <= 8
    static final int PHASE_FAILED = 4;     // message says why

    static final int MAX_LISTED = 8;
    static final int MAX_CANDIDATES = 2000000;

    static final long WINDOW_SAVE = 0xA000L, WINDOW_STAGE = 0x400L, WINDOW_PARAM = 0x100L,
        WINDOW_APP = 0x1E0L;
    static final long MAX_VALUE = 999999999L;

    interface Listener { void onFinderStatus(Status status); }   // main thread

    static final class Candidate {
        final long address;     // guest address
        final int type;         // TYPE_*
        final String live;      // current value as text ("37", "74.20"); "?" when unreadable
        final int base;         // BASE_*
        final long offset;      // from that base; 0 for BASE_NONE / BASE_STATIC
        final String where;     // "save+0x1584", "stage+0x5C", "0x83361234", "heap 0x046d1234"

        Candidate(long address, int type, String live, int base, long offset, String where) {
            this.address = address;
            this.type = type;
            this.live = live;
            this.base = base;
            this.offset = offset;
            this.where = where;
        }
    }

    static final class Status {
        final FinderTarget target;     // null until one is selected
        final int phase;
        final int round;               // completed scans in this session (0, 1, 2, ...)
        final long lastValue;          // value of the last completed scan, LiveState.NO_VALUE if none
        final long count;              // candidates left
        final float progress;          // 0..1 while SCANNING / NARROWING; -1 = running, amount unknown
        final long scannedBytes, totalBytes;
        final boolean skipped8, skipped16;   // those widths were dropped: too many matches
        final boolean quickOnly;       // no bulk reader: only the base windows were searched
        final boolean swapCapped;      // swapped-out memory beyond the cap was left unread
        final boolean saved;           // the target already has a saved address
        final String message;          // one calm line for the user, or null
        final Candidate[] candidates;  // length 0 unless phase RESULTS and 1 <= count <= 8

        Status(FinderTarget target, int phase, int round, long lastValue, long count,
               float progress, long scannedBytes, long totalBytes, boolean skipped8,
               boolean skipped16, boolean quickOnly, boolean swapCapped, boolean saved,
               String message,
               Candidate[] candidates) {
            this.target = target;
            this.phase = phase;
            this.round = round;
            this.lastValue = lastValue;
            this.count = count;
            this.progress = progress;
            this.scannedBytes = scannedBytes;
            this.totalBytes = totalBytes;
            this.skipped8 = skipped8;
            this.skipped16 = skipped16;
            this.quickOnly = quickOnly;
            this.swapCapped = swapCapped;
            this.saved = saved;
            this.message = message;
            this.candidates = candidates;
        }
    }

    private static final String TAG = "GuestMem";
    private static final Candidate[] NO_CANDIDATES = new Candidate[0];
    private static final String UNAVAILABLE = "Live data unavailable";

    static final long HEAP_START = 0x00020000L, HEAP_END = 0x7FEA0000L;
    static final long IMAGE_START = 0x82000000L, IMAGE_END = 0x84000000L;
    /** Most swapped-out memory one first scan may read (each such read swaps the page back in). */
    private static final long SWAP_CAP = 128L << 20;
    private static final long GUEST_LIMIT = 0xFFFFFFF0L;
    private static final long SELF_CHECK_ADDRESS = 0x83367900L;   // a page known to be in use
    private static final int CHUNK = 1 << 20;
    private static final int NARROW_BLOCK = 1 << 16;
    private static final int NARROW_BLOCK_MIN = 16;
    private static final long SLICE_BYTES = 8L << 20;
    private static final long SLICE_MS = 40;
    private static final long SCAN_LIMIT_MS = 15000;
    private static final long POST_MS = 100;
    private static final int PLAN_PAGES = 8192;
    private static final int MAX_RUNS = 65536;
    private static final long RUN_GAP = 64L << 10;
    private static final int ZERO_CHUNKS_STOP = 32;
    private static final int TYPE_MASK = 0x0F;
    private static final int PINNED = 0x40;

    private final ScheduledExecutorService executor;
    private final GuestMem mem;
    private final FinderStore store;
    private final Handler main;

    // ---- main thread only
    private Listener mListener;

    // ---- any thread
    private volatile Status mStatus;
    /** Raised on the main thread by everything that ends a running search. */
    private volatile int mCancelSeq;
    private volatile boolean mClosed;
    private volatile boolean mBroken;
    private volatile boolean mDisabled;

    // ---- worker thread only: the session
    private FinderTarget mTarget;
    private int mPhase = PHASE_IDLE;
    private int mRound;
    private long mLastValue = LiveState.NO_VALUE;
    private String mMessage;
    private int[] mAddress;         // guest addresses (unsigned 32 bit)
    private byte[] mType;           // TYPE_* or'ed with PINNED
    private int mCount;
    private boolean mSkipped8, mSkipped16, mQuickOnly, mSwapCapped;
    private float mProgress;
    private long mScannedBytes, mTotalBytes;
    private Candidate[] mListed = NO_CANDIDATES;
    private Runnable mJob;          // the running scan or narrow, null when none
    private long mLastPost;
    private byte[] mBuffer;         // the one chunk buffer, reused

    // ---- worker thread only: what the poll last saw
    private long mBaseSave, mBaseStage, mBaseParam, mBaseApp;
    private String mStageId;

    FinderEngine(ScheduledExecutorService executor, GuestMem mem, FinderStore store, Handler main) {
        this.executor = executor;
        this.mem = mem;
        this.store = store;
        this.main = main;
        mStatus = new Status(null, PHASE_IDLE, 0, LiveState.NO_VALUE, 0, 0f, 0, 0, false, false,
            false, false, false, null, NO_CANDIDATES);
    }

    // ------------------------------------------------------------------ main thread API

    /** Main thread; null clears; fires once with status(). */
    void setListener(Listener listener) {
        mListener = listener;
        if (listener != null) {
            try {
                listener.onFinderStatus(mStatus);
            } catch (Throwable throwable) {
                Log.w(TAG, "The Finder page failed", throwable);
            }
        }
    }

    /** Main thread: the listener set last, or null. */
    Listener listener() {
        return mListener;
    }

    /** Any thread, never null. */
    Status status() {
        return mStatus;
    }

    /** Cancels a running scan and drops the old session. */
    void select(final FinderTarget target) {
        mCancelSeq++;
        submit(new Runnable() {
            @Override
            public void run() {
                dropSession();
                mTarget = target;
                publish();
            }
        });
    }

    /** Round 0: full scan; later: narrow. Ignored while a scan runs. */
    void scan(final long value) {
        final int seq = mCancelSeq;
        submit(new Runnable() {
            @Override
            public void run() {
                startScan(value, seq);
            }
        });
    }

    /** A running scan stops at its next chunk; a narrow keeps its old list. */
    void cancel() {
        mCancelSeq++;
    }

    /** Drops the session, keeps the saved address. */
    void newSearch() {
        mCancelSeq++;
        submit(new Runnable() {
            @Override
            public void run() {
                dropSession();
                publish();
            }
        });
    }

    /** Index into Status.candidates; writes the store, then the session ends. */
    void save(final int candidateIndex) {
        submit(new Runnable() {
            @Override
            public void run() {
                saveCandidate(candidateIndex);
            }
        });
    }

    /** Drops the saved address of that target, and the session when it is the selected one. */
    void reset(final FinderTarget target) {
        if (target == null) {
            return;
        }
        if (mStatus.target == target) {
            mCancelSeq++;
        }
        submit(new Runnable() {
            @Override
            public void run() {
                store.remove(target);
                Log.i(TAG, "Finder: reset " + target.label);
                if (target == mTarget) {
                    dropSession();
                }
                publish();
            }
        });
    }

    // ------------------------------------------------------------------ for LivePoller

    /** Main thread, from LivePoller.stop(): nothing is posted or started after this. */
    void close() {
        mClosed = true;
        mCancelSeq++;
        mListener = null;
    }

    /** Worker: live data stopped for good; searches are refused from now on. */
    void disable() {
        mDisabled = true;
        if (mJob != null) {
            mJob = null;
            endWithMessage(UNAVAILABLE);
            publish();
        }
    }

    /** True after an unexpected error in a search; LivePoller then stops live data. */
    boolean isBroken() {
        return mBroken;
    }

    /** Worker: the stage id of this poll (recorded with a saved address), may be null. */
    void onStage(String stageId) {
        mStageId = stageId;
    }

    /** Worker, once per poll: the current base pointers (0 = null right now). */
    void onPoll(long save, long stageMember, long gameParam, long appMember) {
        mBaseSave = save;
        mBaseStage = stageMember;
        mBaseParam = gameParam;
        mBaseApp = appMember;
        if (mPhase == PHASE_RESULTS && mJob == null && mCount >= 1 && mCount <= MAX_LISTED) {
            Candidate[] fresh = buildListed();
            if (!sameListed(fresh, mListed)) {
                mListed = fresh;
                publish();
            }
        }
    }

    // ------------------------------------------------------------------ worker: plumbing

    private void submit(final Runnable work) {
        if (mClosed) {
            return;
        }
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    if (mClosed) {
                        return;
                    }
                    try {
                        work.run();
                    } catch (Throwable throwable) {
                        broken(throwable);
                    }
                }
            });
        } catch (Throwable rejected) {
            // The executor was shut down: live data is stopping.
        }
    }

    private void resubmit(Runnable job) {
        try {
            executor.execute(job);
        } catch (Throwable rejected) {
            // Shut down; the job simply ends here.
        }
    }

    private void broken(Throwable throwable) {
        if (!mBroken) {
            Log.w(TAG, "Finder stopped by an unexpected error", throwable);
        }
        mBroken = true;
        mDisabled = true;
        mJob = null;
        try {
            endWithMessage(UNAVAILABLE);
            publish();
        } catch (Throwable ignored) {
        }
    }

    private void publish() {
        boolean results = mPhase == PHASE_RESULTS;
        final Status status = new Status(mTarget, mPhase, mRound, mLastValue, mCount, mProgress,
            mScannedBytes, mTotalBytes, mSkipped8, mSkipped16, mQuickOnly, mSwapCapped,
            mTarget != null && store.get(mTarget) != null, mMessage,
            results && mListed.length >= 1 ? mListed : NO_CANDIDATES);
        mStatus = status;
        mLastPost = SystemClock.uptimeMillis();
        if (mClosed) {
            return;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                Listener listener = mListener;
                if (listener != null && !mClosed) {
                    // Main thread: a fault in the page must not end the game.
                    try {
                        listener.onFinderStatus(status);
                    } catch (Throwable throwable) {
                        Log.w(TAG, "The Finder page failed", throwable);
                    }
                }
            }
        });
    }

    private void publishProgress() {
        if (SystemClock.uptimeMillis() - mLastPost >= POST_MS) {
            publish();
        }
    }

    private void dropSession() {
        mJob = null;
        mAddress = null;
        mType = null;
        mCount = 0;
        mRound = 0;
        mLastValue = LiveState.NO_VALUE;
        mPhase = PHASE_IDLE;
        mSkipped8 = false;
        mSkipped16 = false;
        mQuickOnly = false;
        mSwapCapped = false;
        mListed = NO_CANDIDATES;
        mMessage = null;
        mProgress = 0f;
        mScannedBytes = 0;
        mTotalBytes = 0;
    }

    /** A search that could not run or was stopped: the list of an earlier round is kept. */
    private void endWithMessage(String message) {
        if (mRound > 0) {
            mPhase = PHASE_RESULTS;
        } else {
            dropSession();
            mPhase = PHASE_FAILED;
        }
        mProgress = 0f;
        mMessage = message;
    }

    private void startScan(long value, int seq) {
        if (seq != mCancelSeq || mTarget == null || mJob != null) {
            return;
        }
        if (mPhase == PHASE_FAILED) {
            mPhase = PHASE_IDLE;
        }
        String refusal = null;
        if (mDisabled) {
            refusal = UNAVAILABLE;
        } else if (value < 0 || value > MAX_VALUE) {
            refusal = "Enter a value up to 999,999,999";
        } else if (mRound == 0 && value == 0) {
            refusal = "Enter a value above 0 for the first search";
        } else if (!mem.refresh()) {
            refusal = UNAVAILABLE;
        }
        if (refusal != null) {
            endWithMessage(refusal);
            publish();
            return;
        }
        if (mBuffer == null) {
            mBuffer = new byte[CHUNK];
        }
        mMessage = null;
        mProgress = 0f;
        mScannedBytes = 0;
        mTotalBytes = 0;
        Runnable job;
        if (mRound == 0) {
            mPhase = PHASE_SCANNING;
            mListed = NO_CANDIDATES;
            job = new ScanJob(value, seq, mTarget.timeLike);
        } else {
            mPhase = PHASE_NARROWING;
            job = new NarrowJob(value, seq);
        }
        mJob = job;
        publish();
        resubmit(job);
    }

    private void saveCandidate(int index) {
        if (mTarget == null || mJob != null || mPhase != PHASE_RESULTS ||
            index < 0 || index >= mListed.length || index >= mCount) {
            return;
        }
        long address = mAddress[index] & 0xFFFFFFFFL;
        int type = mType[index] & TYPE_MASK;
        if (address != mListed[index].address) {
            return;
        }
        long[] offset = new long[1];
        int base = baseOf(address, offset);
        FinderStore.Entry entry = new FinderStore.Entry(mTarget, type, address, base, offset[0],
            store.runId(), System.currentTimeMillis(), mLastValue, mRound, mStageId);
        store.put(entry);
        Log.i(TAG, "Finder: saved " + mTarget.label + " " + FinderStore.typeName(type) + " " +
            whereText(address, base, offset[0]));
        dropSession();
        mMessage = "Saved";
        publish();
    }

    // ------------------------------------------------------------------ worker: candidates shown

    /** Which base window the address lies in right now; offset[0] gets the distance. */
    private int baseOf(long address, long[] offset) {
        offset[0] = 0;
        if (inWindow(address, mBaseSave, WINDOW_SAVE)) {
            offset[0] = address - mBaseSave;
            return BASE_SAVE;
        }
        if (inWindow(address, mBaseStage, WINDOW_STAGE)) {
            offset[0] = address - mBaseStage;
            return BASE_STAGE;
        }
        if (inWindow(address, mBaseParam, WINDOW_PARAM)) {
            offset[0] = address - mBaseParam;
            return BASE_PARAM;
        }
        if (inWindow(address, mBaseApp, WINDOW_APP)) {
            offset[0] = address - mBaseApp;
            return BASE_APP;
        }
        return address >= IMAGE_START && address < IMAGE_END ? BASE_STATIC : BASE_NONE;
    }

    private static boolean inWindow(long address, long base, long window) {
        return base != 0 && address >= base && address < base + window;
    }

    private static String whereText(long address, int base, long offset) {
        String relative = FinderStore.where(base, offset);
        if (relative != null) {
            return relative;
        }
        String hex = FinderStore.hex8(address);
        return base == BASE_STATIC ? hex : "heap " + hex;
    }

    private Candidate[] buildListed() {
        if (mCount < 1 || mCount > MAX_LISTED || mAddress == null) {
            return NO_CANDIDATES;
        }
        Candidate[] list = new Candidate[mCount];
        long[] offset = new long[1];
        for (int i = 0; i < mCount; i++) {
            long address = mAddress[i] & 0xFFFFFFFFL;
            int type = mType[i] & TYPE_MASK;
            String live;
            try {
                switch (type) {
                    case TYPE_U8: live = String.valueOf(mem.u8(address)); break;
                    case TYPE_U16: live = String.valueOf(mem.u16(address)); break;
                    case TYPE_U32: live = String.valueOf(mem.u32(address)); break;
                    case TYPE_F32: {
                        float f = mem.f32(address);
                        live = Float.isNaN(f) || Float.isInfinite(f) || Math.abs(f) > 1.0e9f
                            ? "?" : String.format(Locale.US, "%.2f", f);
                        break;
                    }
                    default: live = "?"; break;
                }
            } catch (GuestMem.ReadException exception) {
                live = "?";
            }
            int base = baseOf(address, offset);
            list[i] = new Candidate(address, type, live, base, offset[0],
                whereText(address, base, offset[0]));
        }
        return list;
    }

    private static boolean sameListed(Candidate[] a, Candidate[] b) {
        if (a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (a[i].address != b[i].address || a[i].type != b[i].type ||
                !a[i].live.equals(b[i].live) || !a[i].where.equals(b[i].where)) {
                return false;
            }
        }
        return true;
    }

    private void shrink() {
        if (mAddress != null && mCount < mAddress.length / 4) {
            int size = Math.max(mCount, 16);
            mAddress = Arrays.copyOf(mAddress, size);
            mType = Arrays.copyOf(mType, size);
        }
    }

    private String typeCounts() {
        int u8 = 0, u16 = 0, u32 = 0, f32 = 0;
        for (int i = 0; i < mCount; i++) {
            switch (mType[i] & TYPE_MASK) {
                case TYPE_U8: u8++; break;
                case TYPE_U16: u16++; break;
                case TYPE_U32: u32++; break;
                case TYPE_F32: f32++; break;
                default: break;
            }
        }
        return "u32 " + u32 + ", u16 " + u16 + ", u8 " + u8 + ", float " + f32;
    }

    // ------------------------------------------------------------------ worker: first scan

    private final class ScanJob implements Runnable {
        private static final int S_WINDOWS = 0, S_CHECK = 1, S_PLAN = 2, S_RUNS = 3,
            S_WALK_HEAP = 4, S_WALK_IMAGE = 5, S_DONE = 6;
        private static final int STEP_DONE = -1, STEP_FAILED = -2;

        private final long value;
        private final int v;
        private final int seq;
        private final boolean timeLike;
        private final boolean can16, can8;
        private final long started = SystemClock.elapsedRealtime();
        private int state = S_WINDOWS;
        private boolean do16, do8;
        private int overflowStage;

        // the base windows, merged and ascending
        private final long[] windowStart = new long[4];
        private final long[] windowEnd = new long[4];
        private int windowCount;

        // resident runs (pagemap mode)
        private boolean pagemap;
        private final boolean[] present = new boolean[PLAN_PAGES];
        private final boolean[] swapped = new boolean[PLAN_PAGES];
        private long swapBytes;
        private boolean swapCapped;
        private long[] runStart = new long[1024];
        private long[] runEnd = new long[1024];
        private int runCount;
        private long gap = RUN_GAP;
        private long planCursor;
        private boolean planImage;
        private long openStart = -1, openEnd;
        private int runIndex;

        private long cursor;
        private int zeroChunks;

        ScanJob(long value, int seq, boolean timeLike) {
            this.value = value;
            this.v = (int) value;
            this.seq = seq;
            this.timeLike = timeLike;
            this.can16 = value <= 0xFFFFL;
            this.can8 = value <= 0xFFL;
            this.do16 = can16;
            this.do8 = can8;
        }

        @Override
        public void run() {
            if (mJob != this || mClosed) {
                return;
            }
            try {
                long sliceStart = SystemClock.uptimeMillis();
                long sliceBytes = 0;
                while (true) {
                    if (seq != mCancelSeq) {
                        fail("Cancelled");
                        return;
                    }
                    if (SystemClock.elapsedRealtime() - started > SCAN_LIMIT_MS) {
                        fail("Search took too long");
                        return;
                    }
                    int step = step();
                    if (step == STEP_DONE) {
                        finish();
                        return;
                    }
                    if (step == STEP_FAILED) {
                        return;
                    }
                    sliceBytes += step;
                    if (sliceBytes >= SLICE_BYTES ||
                        SystemClock.uptimeMillis() - sliceStart >= SLICE_MS) {
                        break;
                    }
                }
                mProgress = !pagemap && state >= S_WALK_HEAP ? -1f
                    : mTotalBytes > 0 ? Math.min(1f, (float) mScannedBytes / mTotalBytes) : 0f;
                publishProgress();
                resubmit(this);
            } catch (GuestMem.ReadException exception) {
                Log.i(TAG, "Finder scan stopped: " + exception.getMessage());
                fail(UNAVAILABLE);
            } catch (Throwable throwable) {
                broken(throwable);
            }
        }

        private void fail(String message) {
            if (mJob == this) {
                mJob = null;
                endWithMessage(message);
                Log.i(TAG, "Finder scan ended: " + message);
                publish();
            }
        }

        private void finish() {
            long ms = SystemClock.elapsedRealtime() - started;
            Log.i(TAG, String.format(Locale.US,
                "Finder scan: %s = %d, reader %s, pagemap %s, %s %d MB in %d run(s), %.1f s, " +
                    "hits %d (%s)%s%s%s%s",
                mTarget == null ? "?" : mTarget.label, value, mem.blockReader(),
                pagemap ? "yes" : "no", pagemap ? "resident" : "walked", mScannedBytes >> 20,
                runCount, ms / 1000f, mCount, typeCounts(), mSkipped8 ? ", 8-bit skipped" : "",
                mSkipped16 ? ", 16-bit skipped" : "", mQuickOnly ? ", quick search only" : "",
                pagemap ? ", swapped-out " + (swapBytes >> 20) + " MB read" +
                    (swapCapped ? ", the rest skipped (cap)" : "") : ""));
            mJob = null;
            mProgress = 1f;
            if (mCount == 0) {
                boolean quick = mQuickOnly;
                boolean dropped = mSkipped8 || mSkipped16;
                dropSession();
                mPhase = PHASE_FAILED;
                mMessage = quick ? "No match in the save data area (quick search only)"
                    : dropped ? "Too many matches. Change the value in the game and search again."
                    : "No match. Check the value and search again.";
            } else {
                shrink();
                mRound = 1;
                mLastValue = value;
                mPhase = PHASE_RESULTS;
                mSwapCapped = swapCapped;
                mMessage = mQuickOnly ? "Quick search only (save data area)" : null;
                mListed = buildListed();
            }
            publish();
        }

        /** One unit of work. Returns the bytes read, STEP_DONE or STEP_FAILED. */
        private int step() throws GuestMem.ReadException {
            switch (state) {
                case S_WINDOWS: {
                    int bytes = scanWindows();
                    if (bytes == STEP_FAILED) {
                        return STEP_FAILED;
                    }
                    if (!mem.hasBulkReader()) {
                        mQuickOnly = true;
                        return STEP_DONE;
                    }
                    state = S_CHECK;
                    return bytes;
                }
                case S_CHECK: {
                    int page = mem.pageSize();
                    boolean[] one = new boolean[1];
                    boolean[] oneSwapped = new boolean[1];
                    pagemap = mem.residency(SELF_CHECK_ADDRESS & ~(long) (page - 1), 1, one, oneSwapped)
                        && (one[0] || oneSwapped[0]);
                    if (pagemap) {
                        planCursor = alignUp(HEAP_START, page);
                        planImage = false;
                        state = S_PLAN;
                    } else {
                        startWalk();
                    }
                    return 0;
                }
                case S_PLAN:
                    plan();
                    return 0;
                case S_RUNS: {
                    if (runIndex >= runCount) {
                        return STEP_DONE;
                    }
                    int length = (int) Math.min(CHUNK, runEnd[runIndex] - cursor);
                    mem.block(cursor, mBuffer, length);
                    if (!match(mBuffer, length, cursor, false)) {
                        return tooMany();
                    }
                    mScannedBytes += length;
                    cursor += length;
                    if (cursor >= runEnd[runIndex]) {
                        runIndex++;
                        if (runIndex < runCount) {
                            cursor = runStart[runIndex];
                        }
                    }
                    return length;
                }
                case S_WALK_HEAP: {
                    int length = (int) Math.min(CHUNK, HEAP_END - cursor);
                    mem.block(cursor, mBuffer, length);
                    if (allZero(mBuffer, length)) {
                        zeroChunks++;
                    } else {
                        zeroChunks = 0;
                        if (!match(mBuffer, length, cursor, false)) {
                            return tooMany();
                        }
                    }
                    mScannedBytes += length;
                    cursor += length;
                    mTotalBytes = mScannedBytes + (IMAGE_END - IMAGE_START);
                    if (zeroChunks >= ZERO_CHUNKS_STOP || cursor >= HEAP_END) {
                        cursor = IMAGE_START;
                        state = S_WALK_IMAGE;
                    }
                    return length;
                }
                case S_WALK_IMAGE: {
                    int length = (int) Math.min(CHUNK, IMAGE_END - cursor);
                    mem.block(cursor, mBuffer, length);
                    if (!allZero(mBuffer, length) && !match(mBuffer, length, cursor, false)) {
                        return tooMany();
                    }
                    mScannedBytes += length;
                    cursor += length;
                    if (cursor >= IMAGE_END) {
                        state = S_DONE;
                        return STEP_DONE;
                    }
                    return length;
                }
                default:
                    return STEP_DONE;
            }
        }

        private int tooMany() {
            fail("Too many matches. Change the value in the game and search again.");
            return STEP_FAILED;
        }

        private void startWalk() {
            pagemap = false;
            runCount = 0;
            cursor = HEAP_START;
            zeroChunks = 0;
            mTotalBytes = IMAGE_END - IMAGE_START;
            state = S_WALK_HEAP;
        }

        // ---- zone W

        private void addWindow(long base, long window) {
            if (base == 0) {
                return;
            }
            long start = base & ~3L;
            long end = Math.min((base + window + 3) & ~3L, GUEST_LIMIT & ~3L);
            if (start < 0 || end <= start) {
                return;
            }
            windowStart[windowCount] = start;
            windowEnd[windowCount] = end;
            windowCount++;
        }

        private int scanWindows() throws GuestMem.ReadException {
            addWindow(mBaseSave, WINDOW_SAVE);
            addWindow(mBaseStage, WINDOW_STAGE);
            addWindow(mBaseParam, WINDOW_PARAM);
            addWindow(mBaseApp, WINDOW_APP);
            // ascending, then overlapping windows become one
            for (int i = 1; i < windowCount; i++) {
                for (int j = i; j > 0 && windowStart[j] < windowStart[j - 1]; j--) {
                    long s = windowStart[j]; windowStart[j] = windowStart[j - 1]; windowStart[j - 1] = s;
                    long e = windowEnd[j]; windowEnd[j] = windowEnd[j - 1]; windowEnd[j - 1] = e;
                }
            }
            int merged = 0;
            for (int i = 0; i < windowCount; i++) {
                if (merged > 0 && windowStart[i] <= windowEnd[merged - 1]) {
                    windowEnd[merged - 1] = Math.max(windowEnd[merged - 1], windowEnd[i]);
                } else {
                    windowStart[merged] = windowStart[i];
                    windowEnd[merged] = windowEnd[i];
                    merged++;
                }
            }
            windowCount = merged;
            int total = 0;
            for (int i = 0; i < windowCount; i++) {
                long at = windowStart[i];
                while (at < windowEnd[i]) {
                    int length = (int) Math.min(CHUNK, windowEnd[i] - at);
                    mem.block(at, mBuffer, length);
                    if (!match(mBuffer, length, at, true)) {
                        return tooMany();
                    }
                    at += length;
                    total += length;
                }
            }
            mScannedBytes += total;
            return total;
        }

        private boolean inWindows(long address) {
            for (int i = 0; i < windowCount; i++) {
                if (address >= windowStart[i] && address < windowEnd[i]) {
                    return true;
                }
            }
            return false;
        }

        private boolean overlapsWindows(long start, long end) {
            for (int i = 0; i < windowCount; i++) {
                if (start < windowEnd[i] && windowStart[i] < end) {
                    return true;
                }
            }
            return false;
        }

        // ---- pagemap plan

        /** One pagemap batch: which pages of the heap, then of the image, are resident. */
        private void plan() {
            int page = mem.pageSize();
            long zoneEnd = planImage ? IMAGE_END & ~(long) (page - 1) : HEAP_END & ~(long) (page - 1);
            if (planCursor < zoneEnd) {
                int pages = (int) Math.min(PLAN_PAGES, (zoneEnd - planCursor) / page);
                if (!mem.residency(planCursor, pages, present, swapped)) {
                    Log.i(TAG, "Finder: pagemap stopped answering; walking the heap instead");
                    startWalk();
                    return;
                }
                for (int i = 0; i < pages; i++) {
                    if (!present[i]) {
                        // Swapped out: reading it swaps it back into RAM, so only up to a cap.
                        if (!swapped[i]) {
                            continue;
                        }
                        if (swapBytes + page > SWAP_CAP) {
                            swapCapped = true;
                            closeRun();     // no run is joined across a page left unread
                            continue;
                        }
                        swapBytes += page;
                    }
                    long at = planCursor + (long) i * page;
                    if (openStart >= 0 && at - openEnd < gap) {
                        openEnd = at + page;
                    } else {
                        closeRun();
                        openStart = at;
                        openEnd = at + page;
                    }
                }
                planCursor += (long) pages * page;
                return;
            }
            closeRun();       // runs never join across the two zones
            if (!planImage) {
                planImage = true;
                planCursor = alignUp(IMAGE_START, page);
                return;
            }
            long total = 0;
            for (int i = 0; i < runCount; i++) {
                total += runEnd[i] - runStart[i];
            }
            mTotalBytes = mScannedBytes + total;
            runIndex = 0;
            cursor = runCount > 0 ? runStart[0] : 0;
            state = S_RUNS;
        }

        private void closeRun() {
            if (openStart < 0) {
                return;
            }
            if (runCount == runStart.length) {
                runStart = Arrays.copyOf(runStart, runCount * 2);
                runEnd = Arrays.copyOf(runEnd, runCount * 2);
            }
            runStart[runCount] = openStart;
            runEnd[runCount] = openEnd;
            runCount++;
            openStart = -1;
            while (runCount > MAX_RUNS) {
                gap *= 2;
                int kept = 0;
                for (int i = 0; i < runCount; i++) {
                    // Only runs of the same zone are joined.
                    if (kept > 0 && runStart[i] - runEnd[kept - 1] < gap &&
                        (runStart[i] < HEAP_END) == (runEnd[kept - 1] <= HEAP_END)) {
                        runEnd[kept - 1] = runEnd[i];
                    } else {
                        runStart[kept] = runStart[i];
                        runEnd[kept] = runEnd[i];
                        kept++;
                    }
                }
                runCount = kept;
            }
        }

        // ---- matching

        /**
         * Tests every 4-byte aligned word of the chunk, widest type first. Returns false when the
         * candidate list overflowed for the third time.
         */
        private boolean match(byte[] b, int length, long guest, boolean pinned) {
            final int want = v;
            final boolean checkWindows = !pinned && overlapsWindows(guest, guest + length);
            final boolean floats = timeLike;
            final double low = value, high = value + 1.0;
            final int spread = want * 0x01010101;
            boolean try16 = do16 || (pinned && can16);
            boolean try8 = do8 || (pinned && can8);
            for (int i = 0; i + 4 <= length; i += 4) {
                int w = ((b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16) |
                    ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
                if (w == 0) {
                    continue;
                }
                if (w == want) {
                    if (!hit(guest + i, TYPE_U32, pinned, checkWindows)) {
                        return false;
                    }
                    continue;
                }
                if (floats) {
                    float f = Float.intBitsToFloat(w);
                    if (f >= low && f < high) {
                        if (!hit(guest + i, TYPE_F32, pinned, checkWindows)) {
                            return false;
                        }
                        continue;
                    }
                }
                // A 16-bit match covers its own low byte (narrowing can turn it into that
                // byte); the other bytes of the word are still tested on their own.
                boolean first = false;
                boolean second = false;
                if (try16) {
                    first = (w >>> 16) == want;
                    second = (w & 0xFFFF) == want;
                    if (first || second) {
                        if (first && !hit(guest + i, TYPE_U16, pinned, checkWindows)) {
                            return false;
                        }
                        if (second && !hit(guest + i + 2, TYPE_U16, pinned, checkWindows)) {
                            return false;
                        }
                        try16 = do16 || (pinned && can16);
                        try8 = do8 || (pinned && can8);
                    }
                }
                if (try8) {
                    int x = w ^ spread;
                    if (((x - 0x01010101) & ~x & 0x80808080) != 0) {
                        for (int k = 0; k < 4; k++) {
                            if ((k == 1 && first) || (k == 3 && second)) {
                                continue;
                            }
                            if (((w >>> (24 - 8 * k)) & 0xFF) == want &&
                                !hit(guest + i + k, TYPE_U8, pinned, checkWindows)) {
                                return false;
                            }
                        }
                        try16 = do16 || (pinned && can16);
                        try8 = do8 || (pinned && can8);
                    }
                }
            }
            return true;
        }

        /** Records one match. Returns false when nothing more can be dropped to make room. */
        private boolean hit(long address, int type, boolean pinned, boolean checkWindows) {
            if (checkWindows && inWindows(address)) {
                return true;        // already recorded with the base windows
            }
            while (true) {
                if (!pinned && ((type == TYPE_U8 && !do8) || (type == TYPE_U16 && !do16))) {
                    return true;
                }
                if (mAddress == null) {
                    mAddress = new int[65536];
                    mType = new byte[65536];
                    mCount = 0;
                }
                if (mCount < mAddress.length) {
                    break;
                }
                if (mAddress.length < MAX_CANDIDATES && grow()) {
                    break;
                }
                // Full: narrower widths go first, the matches near a base pointer stay.
                if (overflowStage == 0) {
                    overflowStage = 1;
                    if (can8) {
                        dropType(TYPE_U8);
                        mSkipped8 = true;
                        do8 = false;
                    }
                } else if (overflowStage == 1) {
                    overflowStage = 2;
                    if (can16) {
                        dropType(TYPE_U16);
                        mSkipped16 = true;
                        do16 = false;
                    }
                } else {
                    return false;
                }
            }
            mAddress[mCount] = (int) address;
            mType[mCount] = (byte) (type | (pinned ? PINNED : 0));
            mCount++;
            return true;
        }

        private boolean grow() {
            int size = (int) Math.min(MAX_CANDIDATES, mAddress.length * 2L);
            try {
                int[] address = Arrays.copyOf(mAddress, size);
                byte[] type = Arrays.copyOf(mType, size);
                mAddress = address;
                mType = type;
                return true;
            } catch (OutOfMemoryError tight) {
                return false;       // treated like a full list
            }
        }

        private void dropType(int type) {
            int kept = 0;
            for (int i = 0; i < mCount; i++) {
                if (mType[i] == type) {      // unpinned entries of that type only
                    continue;
                }
                mAddress[kept] = mAddress[i];
                mType[kept] = mType[i];
                kept++;
            }
            mCount = kept;
        }
    }

    private static long alignUp(long value, int page) {
        return (value + page - 1) & ~(long) (page - 1);
    }

    private static boolean allZero(byte[] b, int length) {
        for (int i = 0; i < length; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ worker: narrowing

    private final class NarrowJob implements Runnable {
        private final long value;
        private final int seq;
        private final boolean can16, can8;
        private final boolean bulk;
        private final byte[] verdict;       // new type per candidate, 0 = gone
        private final long started = SystemClock.elapsedRealtime();
        private final int before;
        private int next;

        NarrowJob(long value, int seq) {
            this.value = value;
            this.seq = seq;
            this.can16 = value <= 0xFFFFL;
            this.can8 = value <= 0xFFL;
            this.bulk = mem.hasBulkReader();
            this.before = mCount;
            this.verdict = new byte[Math.max(mCount, 1)];
        }

        @Override
        public void run() {
            if (mJob != this || mClosed) {
                return;
            }
            try {
                long sliceStart = SystemClock.uptimeMillis();
                while (next < before) {
                    if (seq != mCancelSeq) {
                        stop("Cancelled");
                        return;
                    }
                    group();
                    if (SystemClock.uptimeMillis() - sliceStart >= SLICE_MS) {
                        break;
                    }
                }
                if (next < before) {
                    mProgress = (float) next / before;
                    publishProgress();
                    resubmit(this);
                    return;
                }
                finish();
            } catch (GuestMem.ReadException exception) {
                Log.i(TAG, "Finder narrowing stopped: " + exception.getMessage());
                stop(UNAVAILABLE);
            } catch (Throwable throwable) {
                broken(throwable);
            }
        }

        /** The old list is untouched: verdicts are only applied in finish(). */
        private void stop(String message) {
            if (mJob == this) {
                mJob = null;
                endWithMessage(message);
                publish();
            }
        }

        /** All candidates of one 64 KiB block: one bulk read when there are 16 or more. */
        private void group() throws GuestMem.ReadException {
            long blockStart = (mAddress[next] & 0xFFFFFFFFL) & ~(long) (NARROW_BLOCK - 1);
            int end = next + 1;
            while (end < before &&
                ((mAddress[end] & 0xFFFFFFFFL) & ~(long) (NARROW_BLOCK - 1)) == blockStart) {
                end++;
            }
            long available = Math.min(NARROW_BLOCK, GUEST_LIMIT - blockStart);
            byte[] b = null;
            if (bulk && end - next >= NARROW_BLOCK_MIN && available >= 4) {
                mem.block(blockStart, mBuffer, (int) available);
                b = mBuffer;
            }
            for (int i = next; i < end; i++) {
                long address = mAddress[i] & 0xFFFFFFFFL;
                int type = mType[i] & TYPE_MASK;
                int size = type == TYPE_U8 ? 1 : type == TYPE_U16 ? 2 : 4;
                int at = (int) (address - blockStart);
                long raw;
                if (b != null && at + size <= available) {
                    raw = 0;
                    for (int k = 0; k < size; k++) {
                        raw = (raw << 8) | (b[at + k] & 0xFF);
                    }
                } else if (size == 1) {
                    raw = mem.u8(address);
                } else if (size == 2) {
                    raw = mem.u16(address);
                } else {
                    raw = mem.u32(address);
                }
                verdict[i] = (byte) judge(type, raw);
            }
            next = end;
        }

        /** The type the candidate lives on with, or 0. */
        private int judge(int type, long raw) {
            switch (type) {
                case TYPE_U32:
                    if (raw == value) {
                        return TYPE_U32;
                    }
                    if (can16 && (raw & 0xFFFF) == value) {
                        return TYPE_U16;        // the u16 at +2
                    }
                    if (can8 && (raw & 0xFF) == value) {
                        return TYPE_U8;         // the u8 at +3
                    }
                    return 0;
                case TYPE_U16:
                    if (raw == value) {
                        return TYPE_U16;
                    }
                    if (can8 && (raw & 0xFF) == value) {
                        return TYPE_U8;         // the u8 at +1
                    }
                    return 0;
                case TYPE_U8:
                    return raw == value ? TYPE_U8 : 0;
                case TYPE_F32: {
                    float f = Float.intBitsToFloat((int) raw);
                    return f >= (double) value && f < value + 1.0 ? TYPE_F32 : 0;
                }
                default:
                    return 0;
            }
        }

        private void finish() {
            int kept = 0;
            for (int i = 0; i < before; i++) {
                int now = verdict[i];
                if (now == 0) {
                    continue;
                }
                int old = mType[i] & TYPE_MASK;
                int shift = old == TYPE_U32 && now == TYPE_U16 ? 2
                    : old == TYPE_U32 && now == TYPE_U8 ? 3
                    : old == TYPE_U16 && now == TYPE_U8 ? 1 : 0;
                mAddress[kept] = mAddress[i] + shift;
                mType[kept] = (byte) (now | (mType[i] & PINNED));
                kept++;
            }
            mCount = kept;
            shrink();
            mJob = null;
            mRound++;
            mLastValue = value;
            mPhase = PHASE_RESULTS;
            mProgress = 1f;
            mMessage = kept == 0 ? "No match left. Start a new search." : null;
            mListed = buildListed();
            Log.i(TAG, String.format(Locale.US,
                "Finder narrow %d: %s = %d, %d -> %d (%s), %d ms",
                mRound, mTarget == null ? "?" : mTarget.label, value, before, kept, typeCounts(),
                SystemClock.elapsedRealtime() - started));
            publish();
        }
    }
}
