package org.libsdl.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * The map files the player supplied: which places have one, and the parsed maps.
 *
 * The app ships no map data. Map files are looked for in the folder "maps" of the app's
 * external files directory (Android/data/<package>/files/maps/<stage id>.json); see
 * docs/second-screen-panel.md for the format. Without such files every place shows the MAP
 * tab's location card.
 *
 * Reading and parsing happen on one background thread ("MapLoad"); get() never blocks. Any
 * thread may call resolve() and get(). A file that fails to parse is treated as "no map".
 */
final class MapStore {
    private static final String TAG = "SecondScreen";
    private static final String DIR = "maps";
    private static final int KEEP = 6;
    private static final int MAX_BYTES = 512 * 1024;

    private static final Object LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    // ---- guarded by LOCK
    private static boolean sStarted;
    private static File sDir;                       // null when there is no external storage
    private static ExecutorService sExecutor;
    private static HashSet<String> sKnown;          // null until the folder was listed
    private static final LinkedHashMap<String, MapData> sCache =
        new LinkedHashMap<String, MapData>(8, 0.75f, true);
    private static final HashSet<String> sLoading = new HashSet<String>();
    private static final HashSet<String> sBroken = new HashSet<String>();
    private static final ArrayList<Runnable> sListeners = new ArrayList<Runnable>();

    private MapStore() {}

    /** Idempotent; any thread. Starts listing the folder. */
    static void init(Context context) {
        synchronized (LOCK) {
            if (sStarted || context == null) {
                return;
            }
            sStarted = true;
            try {
                File base = context.getExternalFilesDir(null);
                sDir = base == null ? null : new File(base, DIR);
            } catch (Throwable throwable) {
                sDir = null;
            }
            sExecutor = Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable runnable) {
                    Thread thread = new Thread(runnable, "MapLoad");
                    thread.setDaemon(true);
                    thread.setPriority(Thread.MIN_PRIORITY);
                    return thread;
                }
            });
            sExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    list();
                }
            });
        }
    }

    /** Main thread: run after the folder was listed and after every map that finished loading. */
    static void addListener(Runnable listener) {
        synchronized (LOCK) {
            if (listener != null && !sListeners.contains(listener)) {
                sListeners.add(listener);
            }
        }
    }

    static void removeListener(Runnable listener) {
        synchronized (LOCK) {
            sListeners.remove(listener);
        }
    }

    /**
     * The map file for a stage id, or null when there is none (or the folder is not listed
     * yet). At night a town id without "_Night" takes the night file when one exists: the
     * ground is the same, the object spots differ.
     */
    static String resolve(String stageId, boolean night) {
        if (stageId == null || stageId.length() == 0 || stageId.length() > 48) {
            return null;
        }
        synchronized (LOCK) {
            if (sKnown == null) {
                return null;
            }
            if (night && stageId.startsWith("Town_") && !stageId.endsWith("_Night")
                && sKnown.contains(stageId + "_Night")) {
                return stageId + "_Night";
            }
            return sKnown.contains(stageId) ? stageId : null;
        }
    }

    /** True while the folder is not listed or this map is still being read. */
    static boolean pending(String stageId, boolean night) {
        synchronized (LOCK) {
            if (!sStarted) {
                return false;
            }
            if (sKnown == null) {
                return true;
            }
        }
        String id = resolve(stageId, night);
        synchronized (LOCK) {
            return id != null && !sCache.containsKey(id) && !sBroken.contains(id);
        }
    }

    /** The parsed map, or null while it loads (a load is started) or when it cannot be used. */
    static MapData get(final String id) {
        synchronized (LOCK) {
            if (id == null || sKnown == null || !sKnown.contains(id) || sBroken.contains(id)) {
                return null;
            }
            MapData map = sCache.get(id);
            if (map != null || sLoading.contains(id) || sExecutor == null) {
                return map;
            }
            sLoading.add(id);
            try {
                sExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        load(id);
                    }
                });
            } catch (RuntimeException exception) {
                sLoading.remove(id);
            }
            return null;
        }
    }

    // ------------------------------------------------------------------ MapLoad thread

    private static void list() {
        HashSet<String> known = new HashSet<String>();
        try {
            File dir;
            synchronized (LOCK) {
                dir = sDir;
            }
            String[] names = dir != null && dir.isDirectory() ? dir.list() : null;
            if (names != null) {
                for (String name : names) {
                    if (name.endsWith(".json") && name.length() > 5 && name.length() <= 48 + 5) {
                        known.add(name.substring(0, name.length() - 5));
                    }
                }
            }
        } catch (Throwable throwable) {
            Log.w(TAG, "The map folder could not be listed", throwable);
        }
        synchronized (LOCK) {
            sKnown = known;
        }
        Log.i(TAG, "Map files found: " + known.size());
        tell();
    }

    private static void load(String id) {
        MapData map = null;
        try {
            File dir;
            synchronized (LOCK) {
                dir = sDir;
            }
            if (dir == null) {
                throw new IllegalStateException("no map folder");
            }
            File file = new File(dir, id + ".json");
            if (file.length() > MAX_BYTES) {
                throw new IllegalArgumentException("map file is too large");
            }
            InputStream in = new FileInputStream(file);
            try {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream(64 * 1024);
                byte[] buffer = new byte[16 * 1024];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    bytes.write(buffer, 0, n);
                    if (bytes.size() > MAX_BYTES) {
                        throw new IllegalArgumentException("map file is too large");
                    }
                }
                MapData parsed = MapData.parse(bytes.toString("ISO-8859-1"));
                if (!id.equals(parsed.id)) {
                    throw new IllegalArgumentException("map file names another place");
                }
                map = parsed;
            } finally {
                in.close();
            }
        } catch (Throwable throwable) {
            Log.w(TAG, "Map " + id + " could not be used: " + throwable);
        }
        synchronized (LOCK) {
            sLoading.remove(id);
            if (map == null) {
                sBroken.add(id);
            } else {
                sCache.put(id, map);
                Iterator<Map.Entry<String, MapData>> oldest = sCache.entrySet().iterator();
                while (sCache.size() > KEEP && oldest.hasNext()) {
                    oldest.next();
                    oldest.remove();
                }
            }
        }
        tell();
    }

    private static void tell() {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                Runnable[] listeners;
                synchronized (LOCK) {
                    listeners = sListeners.toArray(new Runnable[0]);
                }
                for (Runnable listener : listeners) {
                    try {
                        listener.run();
                    } catch (RuntimeException exception) {
                        Log.w(TAG, "A map listener failed", exception);
                    }
                }
            }
        });
    }
}
