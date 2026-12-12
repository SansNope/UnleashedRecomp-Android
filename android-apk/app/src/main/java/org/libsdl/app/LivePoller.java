package org.libsdl.app;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Reads the game's state four times a second and hands it to the screen; while the MAP tab is
 * open, the player position alone is read about ten times a second on top of that.
 *
 * Owns the one background thread ("GuestLive") on which every memory read of the app happens:
 * the poll, the Finder's searches and the Finder's files. Only reads; any unexpected error turns
 * live data off ("Live data unavailable") and leaves the game alone.
 */
final class LivePoller {
    interface Listener { void onLiveState(LiveState state); }   // main thread

    /** The player position between two states, about ten times a second while it is asked for. */
    interface PositionListener { void onPosition(PlayerLocator.Sample sample); }   // main thread

    private static final String TAG = "GuestMem";
    private static final long FIRST_POLL_MS = 1000;
    private static final long PERIOD_MS = 250;
    private static final long FAST_MS = 100;            // the position alone, while the MAP tab is open
    private static final int REFRESH_EVERY = 20;        // polls: 5 s
    private static final int WAITING_EVERY = 4;         // polls: 1 s while the game is not up
    private static final long WAITING_LIMIT_MS = 120000;

    private static final long GAME_DOCUMENT = 0x83367900L;
    private static final long APP_DOCUMENT = 0x833678A0L;
    private static final long IS_LOADING = 0x83367A4CL;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // ---- main thread only
    private static final ArrayList<Listener> sListeners = new ArrayList<Listener>();
    private static final ArrayList<PositionListener> sPositionListeners = new ArrayList<PositionListener>();
    /** Set from the main thread, read by the worker: the MAP tab is on screen. */
    private static volatile boolean sFastPosition;
    private static ScheduledExecutorService sExecutor;
    private static FinderEngine sFinder;
    private static int sGeneration;

    // ---- guarded by LOCK
    private static Run sRun;
    private static volatile LiveState sCurrent = LiveState.WAITING;

    private LivePoller() {}

    /** Main thread, idempotent. */
    static void start(Context context) {
        if (sExecutor != null) {
            return;
        }
        final GuestMem mem = new GuestMem();
        File dir = null;
        File internal = null, external = null;
        boolean debuggable = false;
        try {
            Context application = context.getApplicationContext();
            if (application == null) {
                application = context;
            }
            MapStore.init(application);
            debuggable = (application.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            internal = application.getFilesDir();
            external = application.getExternalFilesDir(null);
            dir = external != null ? external : internal;
        } catch (Throwable throwable) {
            Log.w(TAG, "No files directory; Finder results will not be kept", throwable);
        }
        // The internal directory is the one "adb run-as" reaches; the external one is easier to pull.
        final File[] dirs = {internal, external};
        // The memory dump hook exists only in debuggable builds.
        final GuestDump dump = new GuestDump(mem, dirs, debuggable);
        final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            new ThreadFactory() {
                @Override
                public Thread newThread(final Runnable runnable) {
                    Thread thread = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                runnable.run();
                            } finally {
                                // The worker closes the descriptors itself before it ends,
                                // and a dump that was still being written.
                                try {
                                    dump.close();
                                } finally {
                                    mem.close();
                                }
                            }
                        }
                    }, "GuestLive");
                    thread.setDaemon(true);
                    thread.setPriority(Thread.MIN_PRIORITY);
                    return thread;
                }
            });
        String runId = Process.myPid() + "-" + Process.getStartElapsedRealtime();
        final FinderStore store = new FinderStore(dir, runId);
        FinderEngine finder = new FinderEngine(executor, mem, store, MAIN);
        Run run = new Run(mem, store, finder, sGeneration, new AutoValues(mem, dirs),
            dump);

        sExecutor = executor;
        sFinder = finder;
        synchronized (LOCK) {
            sRun = run;
            sCurrent = LiveState.WAITING;
        }
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        store.load();
                    } catch (Throwable throwable) {
                        Log.w(TAG, "Finder store failed to load", throwable);
                    }
                }
            });
            run.future = executor.scheduleWithFixedDelay(run, FIRST_POLL_MS, PERIOD_MS,
                TimeUnit.MILLISECONDS);
            final Run polled = run;
            run.fastFuture = executor.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    polled.fast();
                }
            }, FIRST_POLL_MS + FAST_MS / 2, FAST_MS, TimeUnit.MILLISECONDS);
        } catch (Throwable throwable) {
            Log.w(TAG, "Could not schedule the live poll", throwable);
        }
        Log.i(TAG, "Live data started");
    }

    /** Main thread, idempotent. */
    static void stop() {
        ScheduledExecutorService executor = sExecutor;
        FinderEngine finder = sFinder;
        sExecutor = null;
        sFinder = null;
        sGeneration++;
        synchronized (LOCK) {
            if (sRun != null) {
                sRun.stopped = true;
            }
            sRun = null;
            sCurrent = LiveState.WAITING;
        }
        sListeners.clear();
        sPositionListeners.clear();
        if (finder != null) {
            finder.close();         // also cancels a running search
        }
        if (executor == null) {
            return;
        }
        try {
            executor.shutdownNow();
        } catch (Throwable throwable) {
            Log.w(TAG, "Could not stop live data", throwable);
        }
        Log.i(TAG, "Live data stopped");
    }

    /** Main thread; the listener is called at once with current(). */
    static void addListener(Listener listener) {
        if (listener == null) {
            return;
        }
        if (!sListeners.contains(listener)) {
            sListeners.add(listener);
        }
        listener.onLiveState(sCurrent);
    }

    static void removeListener(Listener listener) {
        sListeners.remove(listener);
    }

    /** Main thread. Samples arrive only while setFastPosition(true) holds. */
    static void addPositionListener(PositionListener listener) {
        if (listener != null && !sPositionListeners.contains(listener)) {
            sPositionListeners.add(listener);
        }
    }

    static void removePositionListener(PositionListener listener) {
        sPositionListeners.remove(listener);
    }

    /** Main thread: true while the MAP tab is on screen. Costs nothing while false. */
    static void setFastPosition(boolean wanted) {
        if (sFastPosition != wanted) {
            sFastPosition = wanted;
        }
    }

    /** Main thread: delivers a position of the run with this generation. */
    private static void deliverPosition(PlayerLocator.Sample sample, int generation) {
        if (generation != sGeneration || sExecutor == null) {
            return;
        }
        PositionListener[] listeners = sPositionListeners.toArray(new PositionListener[0]);
        for (PositionListener listener : listeners) {
            try {
                listener.onPosition(sample);
            } catch (Throwable throwable) {
                Log.w(TAG, "A position listener failed", throwable);
            }
        }
    }

    /** Any thread, never null. */
    static LiveState current() {
        return sCurrent;
    }

    /** Main thread; null before start() and after stop(). */
    static FinderEngine finder() {
        return sFinder;
    }

    /** Main thread: delivers a state of the run with this generation. */
    private static void deliver(LiveState state, int generation) {
        if (generation != sGeneration || sExecutor == null) {
            return;
        }
        Listener[] listeners = sListeners.toArray(new Listener[0]);
        for (Listener listener : listeners) {
            try {
                listener.onLiveState(state);
            } catch (Throwable throwable) {
                Log.w(TAG, "A live data listener failed", throwable);
            }
        }
    }

    // ------------------------------------------------------------------ worker

    private static final class Run implements Runnable {
        private final GuestMem mem;
        private final FinderStore store;
        private final FinderEngine finder;
        private final int generation;
        private final AutoValues auto;
        private final GuestDump dump;
        volatile ScheduledFuture<?> future;
        volatile ScheduledFuture<?> fastFuture;
        volatile boolean stopped;

        // ---- the fast position poll (same worker thread as poll())
        private boolean fastOff;        // ended for this run by an unexpected error
        private boolean polledLive;     // the last full poll published a live state
        private boolean lastLoading;
        private boolean lastNight;
        private float lastTime = Float.NaN;
        private PlayerLocator.Sample lastSample;

        private boolean dead;           // polling ended for good in this run
        private boolean everReady;
        private boolean needRefresh = true;
        private long tick;
        private long firstPollAt;
        private int waitingPolls;
        private int sinceRefresh;
        private int lastStatus = -1;
        private String lastStage;
        private boolean loggedError;
        private final int[] resolveState = new int[1];

        Run(GuestMem mem, FinderStore store, FinderEngine finder, int generation,
            AutoValues auto, GuestDump dump) {
            this.auto = auto;
            this.dump = dump;
            this.mem = mem;
            this.store = store;
            this.finder = finder;
            this.generation = generation;
        }

        @Override
        public void run() {
            if (dead || stopped) {
                return;
            }
            try {
                poll();
            } catch (Throwable throwable) {
                if (!loggedError) {
                    loggedError = true;
                    Log.w(TAG, "Live data stopped by an unexpected error", throwable);
                }
                end(LiveState.STATUS_UNAVAILABLE);
            }
        }

        /**
         * The player position alone, between two full polls: one byte for the loading flag and
         * the position chain (a few words and two small blocks). Does nothing unless the MAP
         * tab is on screen and the last full poll was a live one. Never throws.
         */
        void fast() {
            if (dead || stopped || fastOff || !sFastPosition || !polledLive || needRefresh || !mem.ready) {
                return;
            }
            try {
                boolean loading;
                try {
                    loading = mem.u8(IS_LOADING) != 0;
                } catch (GuestMem.ReadException exception) {
                    needRefresh = true;
                    return;
                }
                if (loading != lastLoading) {
                    return;             // a load began or ended: the next full poll looks first
                }
                final PlayerLocator.Sample sample = auto.pollPosition(loading, lastStage, lastNight, lastTime);
                PlayerLocator.Sample before = lastSample;
                if (sample == before || (sample.fix == null && before != null && before.fix == null
                    && same(sample.line, before.line) && same(sample.detail, before.detail))) {
                    return;             // nothing new to draw
                }
                if (sample.fix != null && before != null && before.fix != null && sample.fix.x == before.fix.x
                    && sample.fix.z == before.fix.z && sample.fix.hasHeading == before.fix.hasHeading
                    && sample.fix.hx == before.fix.hx && sample.fix.hz == before.fix.hz
                    && sample.fix.view == before.fix.view && same(sample.fix.mapId, before.fix.mapId)
                    && same(sample.line, before.line) && same(sample.detail, before.detail)) {
                    return;             // standing still
                }
                lastSample = sample;
                synchronized (LOCK) {
                    if (sRun != this || stopped) {
                        return;
                    }
                }
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        deliverPosition(sample, generation);
                    }
                });
            } catch (Throwable throwable) {
                fastOff = true;
                Log.w(TAG, "The fast position poll stopped after an unexpected error", throwable);
            }
        }

        private static boolean same(String a, String b) {
            return a == null ? b == null : a.equals(b);
        }

        /** Ends polling for this run and shows the given status. Never throws. */
        private void end(int status) {
            dead = true;
            polledLive = false;
            try {
                ScheduledFuture<?> scheduled = future;
                if (scheduled != null) {
                    scheduled.cancel(false);
                }
            } catch (Throwable ignored) {
            }
            try {
                ScheduledFuture<?> scheduled = fastFuture;
                if (scheduled != null) {
                    scheduled.cancel(false);
                }
            } catch (Throwable ignored) {
            }
            try {
                finder.disable();
            } catch (Throwable ignored) {
            }
            try {
                dump.close();
            } catch (Throwable ignored) {
            }
            try {
                publish(LiveState.empty(status, tick));
            } catch (Throwable ignored) {
            }
        }

        private void publish(final LiveState state) {
            synchronized (LOCK) {
                if (sRun != this || stopped) {
                    return;
                }
                sCurrent = state;
            }
            if (state.status != lastStatus) {
                lastStatus = state.status;
                Log.i(TAG, "Live data: " + statusName(state.status) +
                    (state.status == LiveState.STATUS_LIVE ? "" : failureText()));
            }
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    deliver(state, generation);
                }
            });
        }

        private String failureText() {
            return mem.failure == null ? "" : " (" + mem.failure + ")";
        }

        private void poll() {
            polledLive = false;
            tick++;
            if (firstPollAt == 0) {
                firstPollAt = SystemClock.elapsedRealtime();
            }
            if (finder.isBroken()) {
                end(LiveState.STATUS_UNAVAILABLE);
                return;
            }

            // 1. the checks of GuestMem: first poll, every 5 s, and after a failed read
            sinceRefresh++;
            if (needRefresh || !mem.ready || sinceRefresh >= REFRESH_EVERY) {
                if (!everReady && waitingPolls++ % WAITING_EVERY != 0) {
                    return;             // one try per second while the game is not up yet
                }
                sinceRefresh = 0;
                if (!mem.refresh()) {
                    if ("MISMATCH".equals(mem.buildStatus)) {
                        end(LiveState.STATUS_UNSUPPORTED);
                    } else if (everReady) {
                        end(LiveState.STATUS_UNAVAILABLE);
                    } else if (SystemClock.elapsedRealtime() - firstPollAt > WAITING_LIMIT_MS) {
                        end(LiveState.STATUS_UNAVAILABLE);
                    } else if (lastStatus != LiveState.STATUS_WAITING) {
                        publish(LiveState.empty(LiveState.STATUS_WAITING, tick));
                    }
                    return;
                }
                everReady = true;
                needRefresh = false;
            }

            // 2. loading and night
            boolean loading = false;
            try {
                loading = mem.u8(IS_LOADING) != 0;
            } catch (GuestMem.ReadException exception) {
                // A fixed address inside the checked block cannot fail unless the reader did.
                needRefresh = true;
            }
            int night;
            try {
                night = mem.isWerehog() != 0 ? LiveState.NIGHT_YES : LiveState.NIGHT_NO;
            } catch (GuestMem.ReadException exception) {
                night = LiveState.NIGHT_UNKNOWN;
            }

            // 3. stage id; a null pointer on the way is normal in menus and while loading
            long stageMember = 0;
            String stageId = null;
            try {
                long document = mem.pointer(GAME_DOCUMENT, "game document");
                stageMember = mem.pointer(document + 0x08, "game member");
                long namePointer = mem.pointer(stageMember + 0xAC, "stage name pointer");
                String name = mem.cString(namePointer);
                // Read twice: a value that moved between the reads is in the middle of a change.
                long again = mem.u32(stageMember + 0xAC);
                if (name != null && !name.isEmpty() && again == namePointer &&
                    name.equals(mem.cString(again))) {
                    stageId = name;
                }
            } catch (GuestMem.ReadException exception) {
                // No stage this poll.
            }

            // 4. the stage's own numbers
            float timeSeconds = Float.NaN;
            long enemyScore = LiveState.NO_VALUE;
            long trickScore = LiveState.NO_VALUE;
            if (stageMember != 0 && stageId != null) {
                try {
                    long enemy = mem.u32(stageMember + 0x20C);
                    long trick = mem.u32(stageMember + 0x210);
                    float time = mem.f32(stageMember + 0x5C);
                    enemyScore = enemy;
                    trickScore = trick;
                    if (enemy > 9999999L) {
                        enemyScore = LiveState.NO_VALUE;
                    }
                    if (!Float.isNaN(time) && !Float.isInfinite(time) && time >= 0f && time <= 35999f) {
                        timeSeconds = time;
                    }
                } catch (GuestMem.ReadException exception) {
                    enemyScore = LiveState.NO_VALUE;
                    trickScore = LiveState.NO_VALUE;
                }
            }

            // 5. base pointers for the Finder, each on its own; 0 = null right now
            long appMember = 0;
            long gameParam = 0;
            long save = 0;
            try {
                long document = mem.pointer(APP_DOCUMENT, "app document");
                appMember = mem.pointer(document + 0x04, "app member");
                gameParam = mem.pointer(appMember + 0x138, "game parameter");
                save = mem.pointer(gameParam + 0x94, "save block");
            } catch (GuestMem.ReadException exception) {
                // Whatever was reached stays; the rest is null.
            }

            // 6. the values the Finder saved
            long[] values = new long[FinderTarget.COUNT];
            int[] states = new int[FinderTarget.COUNT];
            FinderTarget[] targets = FinderTarget.values();
            for (int i = 0; i < targets.length && i < FinderTarget.COUNT; i++) {
                values[i] = LiveState.NO_VALUE;
                states[i] = LiveState.VALUE_NOT_FOUND;
                FinderStore.Entry entry = store.get(targets[i]);
                if (entry == null) {
                    continue;
                }
                long address = store.resolve(entry, save, stageMember, gameParam, appMember,
                    resolveState);
                if (address < 0) {
                    states[i] = resolveState[0];
                    continue;
                }
                try {
                    long value;
                    switch (entry.type) {
                        case FinderEngine.TYPE_U8: value = mem.u8(address); break;
                        case FinderEngine.TYPE_U16: value = mem.u16(address); break;
                        case FinderEngine.TYPE_U32: value = mem.u32(address); break;
                        case FinderEngine.TYPE_F32: {
                            float f = mem.f32(address);
                            value = Float.isNaN(f) || Float.isInfinite(f) || f < 0f || f > 1.0e9f
                                ? Long.MAX_VALUE : (long) Math.floor(f);
                            break;
                        }
                        default: value = Long.MAX_VALUE; break;
                    }
                    if (value > targets[i].max) {
                        states[i] = LiveState.VALUE_OUT_OF_RANGE;
                    } else {
                        values[i] = value;
                        states[i] = LiveState.VALUE_OK;
                    }
                } catch (GuestMem.ReadException exception) {
                    states[i] = LiveState.VALUE_UNRESOLVED;
                }
            }

            // 6b. the values read with no Finder
            LiveState.Auto automatic = auto.poll(loading, stageId, night == LiveState.NIGHT_YES,
                timeSeconds);
            trickScore = automatic.trickScore;
            int autoMask = 0;
            for (int i = 0; i < targets.length && i < FinderTarget.COUNT; i++) {
                long value = autoValue(automatic, targets[i], stageId);
                // A chain taken from the game's code outranks an address the user searched for;
                // only experience (plausible, not confirmed) yields to a usable Finder address.
                if (states[i] == LiveState.VALUE_OK && targets[i] == FinderTarget.EXP) {
                    continue;
                }
                if (value != LiveState.NO_VALUE) {
                    values[i] = value;
                    states[i] = LiveState.VALUE_OK;
                    autoMask |= 1 << i;
                }
            }

            // 7. the Finder's short candidate list, then the new state
            finder.onStage(stageId);
            finder.onPoll(save, stageMember, gameParam, appMember);

            if (stageId == null ? lastStage != null : !stageId.equals(lastStage)) {
                lastStage = stageId;
                Log.i(TAG, "Stage: " + (stageId == null ? "(none)" : stageId));
            }
            publish(new LiveState(LiveState.STATUS_LIVE, tick, stageId, night, loading,
                timeSeconds, enemyScore, trickScore, values, states, autoMask, automatic));
            // What the fast position poll works with until the next full poll.
            lastLoading = loading;
            lastNight = night == LiveState.NIGHT_YES;
            lastTime = timeSeconds;
            lastSample = null;
            polledLive = true;

            // 8. a memory dump asked for from a PC, a slice per poll
            dump.tick(stageId, auto.basesText(), auto.basePointers());
        }

        /**
         * The automatic value for a Finder target, or NO_VALUE. The seven levels are not here:
         * the STATS page takes them from Auto.levels.
         */
        private static long autoValue(LiveState.Auto a, FinderTarget target, String stageId) {
            switch (target) {
                case SUN_MEDALS: return a.sunMedals;
                case MOON_MEDALS: return a.moonMedals;
                case EXP: return a.exp;
                case LIVES: return a.lives;
                case RINGS: {
                    int kind = StageNames.parse(stageId).kind;
                    boolean town = kind == StageNames.KIND_TOWN || kind == StageNames.KIND_ENTRANCE ||
                        kind == StageNames.KIND_LAB;
                    // In a town the game's HUD shows the total; in a stage, the rings held there.
                    return town ? a.ringsBank : a.stageRings;
                }
                default: return LiveState.NO_VALUE;
            }
        }

        private static String statusName(int status) {
            switch (status) {
                case LiveState.STATUS_WAITING: return "waiting for the game";
                case LiveState.STATUS_LIVE: return "live";
                case LiveState.STATUS_UNSUPPORTED: return "engine version not supported";
                default: return "unavailable";
            }
        }
    }
}
