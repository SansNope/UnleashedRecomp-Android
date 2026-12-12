package org.libsdl.app;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

/**
 * The addresses the Finder saved, one per target: finder.json (rewritten through a .tmp file) and
 * finder.txt (readable log, append only, capped at 1 MiB).
 *
 * An address is kept twice: absolute, and as base pointer + offset when it lay in a window after
 * one of the known base pointers. The second form is preferred when reading, because heap
 * addresses move between runs of the game.
 */
final class FinderStore {
    private static final String TAG = "GuestMem";
    /** The engine build the addresses belong to (the one GuestMem accepts). */
    static final String BUILD = "e0fca95d759d7b6e4f71c651937096b894e86459";
    private static final long TEXT_CAP = 1L << 20;
    private static final long JSON_CAP = 1L << 20;

    static final class Entry {
        final FinderTarget target;
        final int type;            // FinderEngine.TYPE_*
        final long address;        // absolute guest address at the moment of saving
        final int base;            // FinderEngine.BASE_*
        final long offset;
        final String runId;        // run in which it was saved
        final long savedAtMillis;
        final long valueWhenSaved;
        final int rounds;
        final String stageId;      // stage at the moment of saving, may be null

        Entry(FinderTarget target, int type, long address, int base, long offset, String runId,
              long savedAtMillis, long valueWhenSaved, int rounds, String stageId) {
            this.target = target;
            this.type = type;
            this.address = address;
            this.base = base;
            this.offset = offset;
            this.runId = runId;
            this.savedAtMillis = savedAtMillis;
            this.valueWhenSaved = valueWhenSaved;
            this.rounds = rounds;
            this.stageId = stageId;
        }
    }

    private final File dir;         // may be null: nothing is persisted then
    private final String runId;
    /** Replaced as a whole on every change, so any thread may read it. */
    private volatile Entry[] entries = new Entry[FinderTarget.COUNT];
    /** Entries of the file that this version does not understand; written back unchanged. */
    private final ArrayList<JSONObject> foreign = new ArrayList<JSONObject>();
    /** True when finder.json on disk belongs to another engine build and was not read. */
    private boolean otherBuildOnDisk;

    FinderStore(File dir, String runId) {
        this.dir = dir;
        this.runId = runId == null ? "" : runId;
    }

    String runId() {
        return runId;
    }

    // ------------------------------------------------------------------ reading

    /** Worker thread. A missing or broken file is an empty store. */
    void load() {
        Entry[] loaded = new Entry[FinderTarget.COUNT];
        foreign.clear();
        otherBuildOnDisk = false;
        try {
            File file = dir == null ? null : new File(dir, "finder.json");
            if (file != null && file.isFile() && file.length() > 0 && file.length() <= JSON_CAP) {
                JSONObject root = new JSONObject(readText(file));
                String build = root.optString("build", "");
                if (!BUILD.equals(build)) {
                    otherBuildOnDisk = true;
                    Log.i(TAG, "finder.json is for another engine build; not used");
                } else {
                    JSONArray list = root.optJSONArray("entries");
                    for (int i = 0; list != null && i < list.length(); i++) {
                        JSONObject item = list.optJSONObject(i);
                        if (item == null) {
                            continue;
                        }
                        Entry entry = null;
                        try {
                            entry = fromJson(item);
                        } catch (Throwable broken) {
                            // Kept as a foreign entry below.
                        }
                        if (entry == null) {
                            foreign.add(item);
                        } else {
                            loaded[entry.target.ordinal()] = entry;
                        }
                    }
                }
            }
        } catch (Throwable throwable) {
            Log.w(TAG, "finder.json could not be read: " + GuestMem.describe(throwable));
            loaded = new Entry[FinderTarget.COUNT];
        }
        entries = loaded;
        int count = 0;
        for (Entry entry : loaded) {
            if (entry != null) {
                count++;
            }
        }
        Log.i(TAG, "Finder store: " + count + " saved address(es)");
    }

    /** Any thread; null when the target has no saved address. */
    Entry get(FinderTarget target) {
        if (target == null) {
            return null;
        }
        Entry[] now = entries;
        int i = target.ordinal();
        return i < now.length ? now[i] : null;
    }

    /**
     * Guest address to read now, or -1 with state[0] = LiveState.VALUE_STALE / VALUE_UNRESOLVED.
     * On success state[0] is LiveState.VALUE_OK. A base pointer of 0 means "null right now".
     */
    long resolve(Entry entry, long save, long stageMember, long gameParam, long appMember,
                 int[] state) {
        int result = LiveState.VALUE_UNRESOLVED;
        long address = -1;
        if (entry != null) {
            long basePointer = 0;
            switch (entry.base) {
                case FinderEngine.BASE_SAVE: basePointer = save; break;
                case FinderEngine.BASE_STAGE: basePointer = stageMember; break;
                case FinderEngine.BASE_PARAM: basePointer = gameParam; break;
                case FinderEngine.BASE_APP: basePointer = appMember; break;
                default: break;
            }
            if (entry.base == FinderEngine.BASE_STATIC) {
                address = entry.address;
            } else if (entry.base == FinderEngine.BASE_NONE) {
                if (runId.equals(entry.runId)) {
                    address = entry.address;
                } else {
                    result = LiveState.VALUE_STALE;
                }
            } else if (basePointer != 0 && entry.offset >= 0) {
                address = basePointer + entry.offset;
            }
            int width = entry.type == FinderEngine.TYPE_U8 ? 1
                : entry.type == FinderEngine.TYPE_U16 ? 2 : 4;
            if (address <= 0 || address + width > 0xFFFFFFF0L) {
                address = -1;
            } else {
                result = LiveState.VALUE_OK;
            }
        }
        if (state != null && state.length > 0) {
            state[0] = result;
        }
        return address;
    }

    // ------------------------------------------------------------------ writing (worker)

    void put(Entry entry) {
        if (entry == null || entry.target == null) {
            return;
        }
        Entry[] next = entries.clone();
        next[entry.target.ordinal()] = entry;
        entries = next;
        writeJson();
        StringBuilder line = new StringBuilder();
        line.append("SAVE   ").append(entry.target.label).append("   ")
            .append(typeName(entry.type)).append("  ").append(hex8(entry.address));
        String where = where(entry.base, entry.offset);
        if (where != null) {
            line.append(" = ").append(where);
        } else if (entry.base == FinderEngine.BASE_STATIC) {
            line.append(" (fixed address)");
        } else {
            line.append(" (heap address, this run only)");
        }
        line.append("   value ").append(entry.valueWhenSaved).append("   ").append(entry.rounds)
            .append(entry.rounds == 1 ? " search" : " searches");
        if (entry.stageId != null) {
            line.append("   in ").append(entry.stageId);
        }
        appendText(line.toString());
    }

    void remove(FinderTarget target) {
        if (target == null) {
            return;
        }
        boolean had = get(target) != null;
        Entry[] next = entries.clone();
        next[target.ordinal()] = null;
        entries = next;
        if (had) {
            writeJson();
        }
        appendText("RESET  " + target.label);
    }

    private void writeJson() {
        if (dir == null) {
            return;
        }
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("build", BUILD);
            JSONArray list = new JSONArray();
            for (Entry entry : entries) {
                if (entry != null) {
                    list.put(toJson(entry));
                }
            }
            for (JSONObject item : foreign) {
                list.put(item);
            }
            root.put("entries", list);

            File file = new File(dir, "finder.json");
            if (otherBuildOnDisk && file.isFile()) {
                // The other build's addresses are kept aside, not overwritten.
                File aside = new File(dir, "finder.other-build.json");
                if (aside.exists() || !file.renameTo(aside)) {
                    Log.w(TAG, "finder.json of another build could not be kept aside");
                }
            }
            otherBuildOnDisk = false;
            File temp = new File(dir, "finder.json.tmp");
            FileOutputStream stream = new FileOutputStream(temp, false);
            try {
                stream.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
                stream.getFD().sync();
            } finally {
                stream.close();
            }
            if (!temp.renameTo(file)) {
                throw new java.io.IOException("rename failed");
            }
        } catch (Throwable throwable) {
            Log.w(TAG, "finder.json could not be written: " + GuestMem.describe(throwable));
        }
    }

    private void appendText(String line) {
        if (dir == null) {
            return;
        }
        File file = new File(dir, "finder.txt");
        try {
            if (file.length() > TEXT_CAP) {
                trim(file);
            }
            String entry = stamp(System.currentTimeMillis()) + "  " + line + "\n";
            FileOutputStream stream = new FileOutputStream(file, true);
            try {
                stream.write(entry.getBytes(StandardCharsets.UTF_8));
            } finally {
                stream.close();
            }
        } catch (Throwable throwable) {
            Log.w(TAG, "finder.txt could not be written: " + GuestMem.describe(throwable));
        }
    }

    /** Keeps the newest half of the file, cut at the start of a line. */
    private static void trim(File file) throws Exception {
        int keep = (int) (TEXT_CAP / 2);
        byte[] tail = new byte[keep];
        RandomAccessFile in = new RandomAccessFile(file, "r");
        try {
            in.seek(in.length() - keep);
            in.readFully(tail);
        } finally {
            in.close();
        }
        int from = 0;
        for (int i = 0; i < keep; i++) {
            if (tail[i] == '\n') {
                from = i + 1;
                break;
            }
        }
        FileOutputStream stream = new FileOutputStream(file, false);
        try {
            stream.write("(older lines removed)\n".getBytes(StandardCharsets.UTF_8));
            stream.write(tail, from, keep - from);
        } finally {
            stream.close();
        }
    }

    // ------------------------------------------------------------------ JSON form

    private static JSONObject toJson(Entry entry) throws Exception {
        JSONObject item = new JSONObject();
        item.put("target", entry.target.name());
        item.put("type", typeName(entry.type));
        item.put("address", hex8(entry.address));
        item.put("base", baseName(entry.base));
        item.put("offset", "0x" + Long.toHexString(entry.offset));
        item.put("run", entry.runId);
        item.put("saved", stamp(entry.savedAtMillis));
        item.put("value", entry.valueWhenSaved);
        item.put("rounds", entry.rounds);
        if (entry.stageId != null) {
            item.put("stage", entry.stageId);
        }
        return item;
    }

    /** Null when the entry names a target, type or base this version does not know. */
    private static Entry fromJson(JSONObject item) throws Exception {
        FinderTarget target = null;
        String name = item.optString("target", "");
        for (FinderTarget candidate : FinderTarget.values()) {
            if (candidate.name().equals(name)) {
                target = candidate;
            }
        }
        int type = typeOf(item.optString("type", ""));
        int base = baseOf(item.optString("base", ""));
        if (target == null || type == 0 || base < 0) {
            return null;
        }
        long address = parseHex(item.getString("address"));
        long offset = parseHex(item.optString("offset", "0x0"));
        if (address <= 0 || address > 0xFFFFFFF0L || offset < 0 || offset > 0xFFFFFFF0L) {
            return null;
        }
        // Only what the Finder itself can have written: an offset inside its base window, or an
        // address inside the zones it searches. Anything else (a damaged or hand-edited file)
        // is kept in the file but never read.
        boolean plausible;
        switch (base) {
            case FinderEngine.BASE_SAVE: plausible = offset < FinderEngine.WINDOW_SAVE; break;
            case FinderEngine.BASE_STAGE: plausible = offset < FinderEngine.WINDOW_STAGE; break;
            case FinderEngine.BASE_PARAM: plausible = offset < FinderEngine.WINDOW_PARAM; break;
            case FinderEngine.BASE_APP: plausible = offset < FinderEngine.WINDOW_APP; break;
            case FinderEngine.BASE_STATIC:
                plausible = offset == 0 && address >= FinderEngine.IMAGE_START
                    && address < FinderEngine.IMAGE_END;
                break;
            default:
                plausible = offset == 0 && ((address >= FinderEngine.HEAP_START
                    && address < FinderEngine.HEAP_END) || (address >= FinderEngine.IMAGE_START
                    && address < FinderEngine.IMAGE_END));
                break;
        }
        if (!plausible) {
            Log.i(TAG, "finder.json: entry for " + name + " is outside the searched areas; not used");
            return null;
        }
        long saved = 0;
        try {
            Date date = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .parse(item.optString("saved", ""));
            saved = date == null ? 0 : date.getTime();
        } catch (Throwable ignored) {
        }
        String stage = item.has("stage") ? item.optString("stage", null) : null;
        return new Entry(target, type, address, base, offset, item.optString("run", ""), saved,
            item.optLong("value", 0), item.optInt("rounds", 0), stage);
    }

    private static long parseHex(String text) {
        String digits = text.startsWith("0x") || text.startsWith("0X") ? text.substring(2) : text;
        return Long.parseLong(digits, 16);
    }

    static String typeName(int type) {
        switch (type) {
            case FinderEngine.TYPE_U8: return "u8";
            case FinderEngine.TYPE_U16: return "u16";
            case FinderEngine.TYPE_U32: return "u32";
            case FinderEngine.TYPE_F32: return "float";
            default: return "?";
        }
    }

    private static int typeOf(String name) {
        if ("u8".equals(name)) return FinderEngine.TYPE_U8;
        if ("u16".equals(name)) return FinderEngine.TYPE_U16;
        if ("u32".equals(name)) return FinderEngine.TYPE_U32;
        if ("float".equals(name)) return FinderEngine.TYPE_F32;
        return 0;
    }

    private static String baseName(int base) {
        switch (base) {
            case FinderEngine.BASE_STATIC: return "STATIC";
            case FinderEngine.BASE_SAVE: return "SAVE";
            case FinderEngine.BASE_STAGE: return "STAGE";
            case FinderEngine.BASE_PARAM: return "PARAM";
            case FinderEngine.BASE_APP: return "APP";
            default: return "NONE";
        }
    }

    private static int baseOf(String name) {
        if ("NONE".equals(name)) return FinderEngine.BASE_NONE;
        if ("STATIC".equals(name)) return FinderEngine.BASE_STATIC;
        if ("SAVE".equals(name)) return FinderEngine.BASE_SAVE;
        if ("STAGE".equals(name)) return FinderEngine.BASE_STAGE;
        if ("PARAM".equals(name)) return FinderEngine.BASE_PARAM;
        if ("APP".equals(name)) return FinderEngine.BASE_APP;
        return -1;
    }

    /** "save+0x1584" for a base-relative address, otherwise null. */
    static String where(int base, long offset) {
        String name;
        switch (base) {
            case FinderEngine.BASE_SAVE: name = "save"; break;
            case FinderEngine.BASE_STAGE: name = "stage"; break;
            case FinderEngine.BASE_PARAM: name = "param"; break;
            case FinderEngine.BASE_APP: name = "app"; break;
            default: return null;
        }
        return name + "+0x" + Long.toHexString(offset).toUpperCase(Locale.ROOT);
    }

    static String hex8(long address) {
        return String.format(Locale.US, "0x%08x", address);
    }

    private static String stamp(long millis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(millis));
    }

    private static String readText(File file) throws Exception {
        byte[] data = new byte[(int) file.length()];
        FileInputStream in = new FileInputStream(file);
        try {
            int done = 0;
            while (done < data.length) {
                int n = in.read(data, done, data.length - done);
                if (n < 0) {
                    break;
                }
                done += n;
            }
            return new String(data, 0, done, StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }
}
