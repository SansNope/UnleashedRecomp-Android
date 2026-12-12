package org.libsdl.app;

import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;

/**
 * Debug-only inspection hook for a PC. It is active only in debuggable builds
 * (ApplicationInfo.FLAG_DEBUGGABLE, checked at run time by the caller); in a release build
 * tick() returns at once and no file is ever looked at or written.
 *
 * When a file "dump.request" appears in one of the app's files directories, it is deleted and
 * the pages of guest memory that are in RAM are copied to dumps/N.bin beside it, with a text
 * index dumps/N.txt (written last, so its presence means the dump is complete).
 *
 *   adb shell run-as com.sega.sonicunr touch files/dump.request
 *   adb exec-out run-as com.sega.sonicunr cat files/dumps/1.txt
 *
 * Runs in short slices on the GuestLive worker between polls, so the game keeps running; the
 * copy is therefore not one instant of time. Only reads the game. All dumps together stay below
 * 1.5 GB and only the three newest are kept.
 */
final class GuestDump {
    private static final String TAG = "GuestMem";
    private static final long TOTAL_CAP = 1536L * 1024 * 1024;
    private static final long MIN_BUDGET = 192L * 1024 * 1024;
    private static final long KEEP_FREE = 512L * 1024 * 1024;
    private static final int KEEP_DUMPS = 3;
    private static final long END = 0xFFFF0000L;
    private static final int BATCH_PAGES = 4096;
    private static final int SLICE_MS = 50;
    private static final int SLICE_BYTES = 8 << 20;
    private static final int CHECK_EVERY = 4;       // polls: once a second
    private static final long WINDOW = 512 * 1024;

    private final GuestMem mem;
    private final File[] dirs;
    private final boolean enabled;
    private final boolean[] present = new boolean[BATCH_PAGES];
    private final boolean[] swapped = new boolean[BATCH_PAGES];
    private byte[] buffer;
    private long polls;

    // ---- the running dump (null stream = none)
    private FileOutputStream out;
    private Writer index;
    private File binFile, partFile, indexFile;
    private int number;
    private long budget, written, cursor, started;
    private int batchPages, batchAt;
    private boolean pagemap;
    private long[] ranges;          // without a page map: start, end pairs
    private int rangeAt;
    private long runStart = -1, runEnd, runOffset;
    private int runs;

    /** enabled must be true only for a debuggable build. */
    GuestDump(GuestMem mem, File[] dirs, boolean enabled) {
        this.mem = mem;
        this.dirs = dirs == null ? new File[0] : dirs;
        this.enabled = enabled;
    }

    /** Once per poll, after the values were read. Never throws. */
    void tick(String stageId, String basesText, long[] bases) {
        if (!enabled) {
            return;
        }
        try {
            if (out == null) {
                if (polls++ % CHECK_EVERY != 0) {
                    return;
                }
                for (File dir : dirs) {
                    if (dir == null) {
                        continue;
                    }
                    File request = new File(dir, "dump.request");
                    if (request.exists()) {
                        if (request.delete()) {
                            start(dir, stageId, basesText, bases);
                        }
                        return;
                    }
                }
                return;
            }
            slice();
        } catch (Throwable throwable) {
            Log.w(TAG, "Memory dump stopped", throwable);
            end("FAILED " + GuestMem.describe(throwable));
        }
    }

    /** Ends a dump that is still running, when polling stops. Worker thread. Never throws. */
    void close() {
        try {
            if (out != null || index != null) {
                end("FAILED live data stopped");
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ start

    private static int numberOf(File file) {
        String name = file.getName();
        int dot = name.indexOf('.');
        try {
            return dot > 0 ? Integer.parseInt(name.substring(0, dot)) : -1;
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    private static void deleteDump(File folder, int n) {
        new File(folder, n + ".bin").delete();
        new File(folder, n + ".txt").delete();
        new File(folder, n + ".txt.part").delete();
    }

    private void start(File dir, String stageId, String basesText, long[] bases) throws Exception {
        written = 0;
        cursor = 0;
        batchPages = 0;
        batchAt = 0;
        runStart = -1;
        runs = 0;
        started = SystemClock.elapsedRealtime();
        File folder = new File(dir, "dumps");
        if (!folder.isDirectory() && !folder.mkdirs()) {
            Log.w(TAG, "Memory dump: cannot create " + folder);
            return;
        }
        // Existing dumps, oldest first.
        ArrayList<Integer> numbers = new ArrayList<Integer>();
        File[] files = folder.listFiles();
        if (files != null) {
            for (File file : files) {
                int n = numberOf(file);
                if (n >= 0 && !numbers.contains(n)) {
                    numbers.add(n);
                }
            }
        }
        Collections.sort(numbers);
        number = numbers.isEmpty() ? 1 : numbers.get(numbers.size() - 1) + 1;
        while (numbers.size() > KEEP_DUMPS - 1) {
            deleteDump(folder, numbers.remove(0));
        }
        budget = TOTAL_CAP - sizeOf(folder, numbers);
        while (budget < MIN_BUDGET && !numbers.isEmpty()) {
            deleteDump(folder, numbers.remove(0));
            budget = TOTAL_CAP - sizeOf(folder, numbers);
        }
        // The cap is for all dumps together: what the other directory holds counts too.
        for (File other : dirs) {
            if (other == null || other.equals(dir)) {
                continue;
            }
            File[] others = new File(other, "dumps").listFiles();
            if (others != null) {
                for (File file : others) {
                    budget -= file.length();
                }
            }
        }
        budget = Math.min(budget, folder.getUsableSpace() - KEEP_FREE);

        binFile = new File(folder, number + ".bin");
        partFile = new File(folder, number + ".txt.part");
        indexFile = new File(folder, number + ".txt");
        index = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(partFile, false), "UTF-8"));
        index.write("# guest memory dump " + number + "\n");
        index.write("# time " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()) + "\n");
        index.write("# stage " + (stageId == null ? "(none)" : stageId) + "\n");
        index.write("# " + basesText + "\n");
        index.write("# statics gameDocument=0x83367900 appDocument=0x833678a0 dayContext=0x83362f98" +
            " loading=0x83367a4c\n");
        index.write("# reader " + mem.blockReader() + ", page " + mem.pageSize() + " bytes, values big-endian\n");
        index.write("# lines: guestStart guestEnd fileOffset (hex). Pages not listed were not in RAM" +
            " or were all zero.\n");
        if (budget < (16 << 20)) {
            out = new FileOutputStream(binFile, false);
            end("FAILED not enough free space");
            return;
        }
        out = new FileOutputStream(binFile, false);
        if (buffer == null) {
            buffer = new byte[64 * 4096];
        }
        int page = mem.pageSize();
        // As the Finder does: the page map counts only when it reports a page that is surely in RAM.
        long checkPage = 0x83367900L & ~(long) (page - 1);
        pagemap = page <= buffer.length && mem.residency(checkPage, 1, present, swapped) &&
            (present[0] || swapped[0]);
        if (!pagemap) {
            // No page map: the game image and half a megabyte around each known object.
            index.write("# no page map: only the game image data and windows around the base pointers\n");
            ArrayList<Long> list = new ArrayList<Long>();
            list.add(0x82000000L);
            list.add(0x84000000L);
            if (bases != null) {
                for (long base : bases) {
                    if (AutoValues.heapPointer(base)) {
                        long from = Math.max(0x20000L, (base - WINDOW) & ~0xFFFL);
                        list.add(from);
                        list.add(Math.min(END, from + 2 * WINDOW));
                    }
                }
            }
            ranges = new long[list.size()];
            for (int i = 0; i < ranges.length; i++) {
                ranges[i] = list.get(i);
            }
            rangeAt = 0;
            cursor = ranges[0];
        }
        Log.i(TAG, "Memory dump " + number + " started in " + folder + " (room for " + (budget >> 20) + " MB)");
    }

    private static long sizeOf(File folder, ArrayList<Integer> numbers) {
        long total = 0;
        for (int n : numbers) {
            total += new File(folder, n + ".bin").length() + new File(folder, n + ".txt").length();
        }
        return total;
    }

    // ------------------------------------------------------------------ copy

    private void slice() throws Exception {
        long sliceEnd = SystemClock.uptimeMillis() + SLICE_MS;
        long before = written;
        while (SystemClock.uptimeMillis() < sliceEnd && written - before < SLICE_BYTES) {
            if (!mem.ready) {
                end("FAILED the reader stopped");
                return;
            }
            if (written >= budget) {
                end("TRUNCATED at the size limit, guest address 0x" + Long.toHexString(cursor));
                return;
            }
            if (pagemap ? !stepResident() : !stepRanges()) {
                end("complete");
                return;
            }
        }
    }

    /** One run of resident pages. False when the whole address space is done. */
    private boolean stepResident() throws Exception {
        int page = mem.pageSize();
        if (batchAt >= batchPages) {
            cursor += (long) batchPages * page;
            if (cursor >= END) {
                return false;
            }
            batchPages = (int) Math.min(BATCH_PAGES, (END - cursor) / page);
            batchAt = 0;
            if (batchPages <= 0) {
                return false;
            }
            if (!mem.residency(cursor, batchPages, present, swapped)) {
                throw new GuestMem.ReadException("page map stopped answering at 0x" + Long.toHexString(cursor));
            }
        }
        while (batchAt < batchPages && !present[batchAt]) {
            batchAt++;
        }
        if (batchAt >= batchPages) {
            return true;
        }
        int first = batchAt;
        while (batchAt < batchPages && present[batchAt] &&
            (long) (batchAt - first + 1) * page <= buffer.length) {
            batchAt++;
        }
        copy(cursor + (long) first * page, (batchAt - first) * page, page);
        return true;
    }

    /** One block of the fixed ranges. False when all are done. */
    private boolean stepRanges() throws Exception {
        while (rangeAt < ranges.length && cursor >= ranges[rangeAt + 1]) {
            rangeAt += 2;
            if (rangeAt < ranges.length) {
                cursor = ranges[rangeAt];
            }
        }
        if (rangeAt >= ranges.length) {
            return false;
        }
        int page = 4096;
        int length = (int) Math.min(buffer.length, ranges[rangeAt + 1] - cursor);
        copy(cursor, length, page);
        cursor += length;
        return true;
    }

    /** Reads one block and writes its pages that are not all zero. */
    private void copy(long guest, int length, int page) throws Exception {
        mem.block(guest, buffer, length);
        int from = -1;
        for (int at = 0; at <= length; at += page) {
            boolean keep = at < length && !zero(buffer, at, Math.min(page, length - at));
            if (keep && from < 0) {
                from = at;
            } else if (!keep && from >= 0) {
                int size = at - from;
                long address = guest + from;
                if (runStart >= 0 && address == runEnd) {
                    runEnd += size;
                } else {
                    closeRun();
                    runStart = address;
                    runEnd = address + size;
                    runOffset = written;
                }
                out.write(buffer, from, size);
                written += size;
                from = -1;
            }
        }
    }

    private static boolean zero(byte[] b, int from, int length) {
        for (int i = from, end = from + length; i < end; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private void closeRun() throws Exception {
        if (runStart >= 0) {
            index.write(Long.toHexString(runStart) + " " + Long.toHexString(runEnd) + " " +
                Long.toHexString(runOffset) + "\n");
            runs++;
            runStart = -1;
        }
    }

    // ------------------------------------------------------------------ end

    /** Closes the files and publishes the index under its final name. Never throws. */
    private void end(String result) {
        FileOutputStream stream = out;
        Writer writer = index;
        out = null;
        boolean indexOk = false;
        try {
            if (writer != null) {
                closeRun();
                writer.write("# end " + result + ", " + written + " bytes in " + runs + " runs, " +
                    (SystemClock.elapsedRealtime() - started) / 1000 + " s\n");
                indexOk = true;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (stream != null) {
                stream.close();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (writer != null) {
                writer.close();
            }
            // Only an index with its end line gets the final name.
            if (indexOk && partFile != null && indexFile != null) {
                partFile.renameTo(indexFile);
            }
        } catch (Throwable ignored) {
        }
        index = null;
        runStart = -1;
        Log.i(TAG, "Memory dump " + number + ": " + result + ", " + (written >> 20) + " MB");
    }
}
