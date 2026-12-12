package org.libsdl.app;

import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Read-only view of the game's guest memory (the emulated console's 4 GB block) from Java.
 *
 * The block's address is taken from libmain.so's exported g_memory object. Nothing here ever
 * writes, and no host address is read before it has been checked against /proc/self/maps:
 *
 *   1. libmain.so's executable mapping with file offset 0 gives libBase;
 *   2. the GNU build-id note at libBase + 0x308 must be the one the offsets were taken from;
 *   3. g_memory (libBase + 0x5e9c0a8) gives the base; 0 and -1 are refused;
 *   4. base .. base + 4 GB must be covered by rw-p ranges with no gap;
 *   5. guest reads are base + (address and 0xFFFFFFFF), never near the 4 GB end, big-endian.
 *
 * All methods must be called from one thread. Callers can only pass 32-bit guest addresses.
 */
final class GuestMem {
    /** Thrown when a read is refused or fails; never thrown for a crash (those are prevented). */
    static final class ReadException extends Exception {
        ReadException(String message) {
            super(message);
        }
    }

    // Offsets valid only for the libmain.so with EXPECTED_BUILD_ID.
    private static final long NOTE_OFFSET = 0x308L;            // Elf64_Nhdr of .note.gnu.build-id
    private static final long BUILD_ID_OFFSET = 0x318L;        // the 20 id bytes (after header + "GNU\0")
    private static final long G_MEMORY_OFFSET = 0x5e9c0a8L;    // Memory g_memory (uint8_t* base)
    private static final long IS_WEREHOG_OFFSET = 0x5eac700L;  // App::s_isWerehog (1 byte)
    private static final long LIB_SPAN = 0x6092898L;           // end of the last PT_LOAD (vaddr + memsz)
    private static final String EXPECTED_BUILD_ID = "e0fca95d759d7b6e4f71c651937096b894e86459";
    private static final byte[] NOTE_HEADER = {
        4, 0, 0, 0, 0x14, 0, 0, 0, 3, 0, 0, 0, 'G', 'N', 'U', 0};

    private static final long GUEST_SIZE = 0x100000000L;
    private static final long GUEST_LIMIT = 0xFFFFFFF0L;       // nothing is read at or above this
    static final int MAX_STRING = 64;

    // ---- state published for the probe (valid after refresh())
    String unsafeStatus = "not tried";
    String reader = "none";
    String buildStatus = "not checked";
    String rangeStatus = "not checked";
    String failure;                 // null when ready
    long libBase;
    long base;
    boolean ready;
    final List<String> bigRanges = new ArrayList<String>();

    // ---- /proc/self/maps snapshot, in file order (ascending addresses)
    private long[] mStart = new long[0];
    private long[] mEnd = new long[0];
    private boolean[] mRead = new boolean[0];
    private boolean[] mRwPrivate = new boolean[0];
    private int mCount;

    // ---- sun.misc.Unsafe, by reflection
    private Object mUnsafe;
    private Method mGetByte;
    private Method mGetInt;
    private Method mGetLong;
    private boolean mUnsafeTried;

    // ---- /proc/self/mem
    private FileDescriptor mMemFd;

    // ---- bulk reads and page residency (used by the Finder's scan)
    static final int MAX_BLOCK = 1 << 20;
    private static final String BLOCK_PEEK = "peek";
    private static final String BLOCK_PROCMEM = "procmem";
    private static final String BLOCK_BYTES = "bytes";
    private String mBlockReader;            // null = not decided since the last refresh()
    private Method mPeekByteArray;
    private boolean mPeekTried;
    private FileDescriptor mPagemapFd;
    private byte[] mPagemapBuffer = new byte[0];
    private int mPageSize;

    // ------------------------------------------------------------------ setup

    /**
     * Runs the checks 1-4 again from a fresh /proc/self/maps. Returns true when guest reads are
     * allowed; otherwise {@link #failure} says which check stopped it.
     */
    boolean refresh() {
        ready = false;
        mBlockReader = null;
        failure = null;
        libBase = 0;
        base = 0;
        buildStatus = "not checked";
        rangeStatus = "not checked";
        try {
            failure = check();
        } catch (Throwable throwable) {
            failure = "check failed: " + describe(throwable);
        }
        ready = failure == null;
        return ready;
    }

    private String check() throws ReadException {
        // 1. maps
        String mapsError = loadMaps();
        if (mapsError != null) {
            return "maps: " + mapsError;
        }
        if (libBase == 0) {
            return "maps: libmain.so is not loaded (yet)";
        }

        // 2. reader
        loadUnsafe();
        if (mUnsafe != null) {
            reader = "unsafe";
        } else {
            String memError = openMem();
            if (memError != null) {
                reader = "none";
                return "no reader: unsafe " + unsafeStatus + "; procmem " + memError;
            }
            reader = "procmem";
        }

        // 3. build-id
        if (!libReadable(0, 4) || !libReadable(NOTE_OFFSET, 16) || !libReadable(BUILD_ID_OFFSET, 20)) {
            buildStatus = "unreadable";
            return "build: the note is not inside a readable mapping of libmain.so";
        }
        byte[] magic = hostBytes(libBase, 4);
        if (magic[0] != 0x7F || magic[1] != 'E' || magic[2] != 'L' || magic[3] != 'F') {
            buildStatus = "no ELF header";
            return "build: no ELF header at libBase";
        }
        byte[] header = hostBytes(libBase + NOTE_OFFSET, 16);
        for (int i = 0; i < 16; i++) {
            if (header[i] != NOTE_HEADER[i]) {
                buildStatus = "no note";
                return "build: no build-id note at 0x308 (" + hex(header) + ")";
            }
        }
        String id = hex(hostBytes(libBase + BUILD_ID_OFFSET, 20));
        if (!EXPECTED_BUILD_ID.equals(id)) {
            buildStatus = "MISMATCH";
            return "build: engine version not supported (" + id + ")";
        }
        buildStatus = "match";

        // 4. g_memory
        // g_memory is a variable (.bss), so it must sit in private read/write memory. This also
        // rejects a plain file mapping of libmain.so, where the same offset holds file bytes.
        if (!libRwPrivate(G_MEMORY_OFFSET, 8)) {
            rangeStatus = "g_memory unreadable";
            return "base: g_memory is not inside an rw-p mapping of libmain.so";
        }
        long candidate = hostLong(libBase + G_MEMORY_OFFSET);
        base = candidate;
        if (candidate == 0 || candidate == -1) {
            rangeStatus = "no";
            return "base: g_memory is " + (candidate == 0 ? "0" : "-1") + " (game memory not set up)";
        }
        if (candidate < 0 || (candidate & 0xFFFL) != 0 || candidate > 0x00FFFFFF00000000L) {
            rangeStatus = "no";
            return "base: implausible value 0x" + Long.toHexString(candidate);
        }
        String rangeError = coversGuest(candidate);
        if (rangeError != null) {
            rangeStatus = "NO";
            return "base: " + rangeError;
        }
        rangeStatus = "yes";
        return null;
    }

    /** Parses /proc/self/maps. Returns null on success. */
    private String loadMaps() {
        bigRanges.clear();
        mCount = 0;
        libBase = 0;
        BufferedReader in = null;
        try {
            in = new BufferedReader(new FileReader("/proc/self/maps"), 1 << 16);
            String line;
            while ((line = in.readLine()) != null) {
                try {
                    parseLine(line);
                } catch (RuntimeException malformed) {
                    // A line we cannot parse describes a range we will simply never read.
                }
            }
        } catch (Throwable throwable) {
            mCount = 0;
            libBase = 0;
            return describe(throwable);
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return mCount == 0 ? "empty" : null;
    }

    /**
     * One line of /proc/self/maps: "start-end perms offset dev inode [path]". Parsed without
     * regular expressions, because this runs for every line on every probe run.
     */
    private void parseLine(String line) {
        int dash = line.indexOf('-');
        if (dash <= 0) {
            return;
        }
        int afterEnd = line.indexOf(' ', dash + 1);
        if (afterEnd < 0 || afterEnd + 5 >= line.length() || line.charAt(afterEnd + 5) != ' ') {
            return;
        }
        long start = parseHex(line, 0, dash);
        long end = parseHex(line, dash + 1, afterEnd);
        if (Long.compareUnsigned(end, start) <= 0) {
            return;
        }
        int perms = afterEnd + 1;
        boolean read = line.charAt(perms) == 'r';
        boolean write = line.charAt(perms + 1) == 'w';
        boolean execute = line.charAt(perms + 2) == 'x';
        boolean rwPrivate = read && write && line.charAt(perms + 3) == 'p';
        if (mCount == mStart.length) {
            int size = Math.max(1024, mCount * 2);
            mStart = java.util.Arrays.copyOf(mStart, size);
            mEnd = java.util.Arrays.copyOf(mEnd, size);
            mRead = java.util.Arrays.copyOf(mRead, size);
            mRwPrivate = java.util.Arrays.copyOf(mRwPrivate, size);
        }
        mStart[mCount] = start;
        mEnd[mCount] = end;
        mRead[mCount] = read;
        mRwPrivate[mCount] = rwPrivate;
        mCount++;

        // The image's first segment (file offset 0) is read + execute; a plain data mapping of the
        // same file is not taken.
        if (libBase == 0 && start != 0 && read && execute && line.endsWith("/libmain.so")) {
            int offsetStart = perms + 5;
            int offsetEnd = line.indexOf(' ', offsetStart);
            if (offsetEnd > offsetStart && parseHex(line, offsetStart, offsetEnd) == 0) {
                libBase = start;
            }
        }
        if (read && write && Long.compareUnsigned(end - start, GUEST_SIZE) >= 0 &&
            bigRanges.size() < 4) {
            bigRanges.add(Long.toHexString(start) + "-" + Long.toHexString(end) + " " +
                line.substring(perms, perms + 4));
        }
    }

    /** Hexadecimal number in line[from, to); throws NumberFormatException when it is not one. */
    private static long parseHex(String line, int from, int to) {
        if (to <= from || to - from > 16) {
            throw new NumberFormatException("not a 64-bit hex number");
        }
        long value = 0;
        for (int i = from; i < to; i++) {
            int digit = Character.digit(line.charAt(i), 16);
            if (digit < 0) {
                throw new NumberFormatException("not a hex digit");
            }
            value = (value << 4) | digit;
        }
        return value;
    }

    /** Index of the range holding address, or -1. */
    private int rangeOf(long address) {
        for (int i = 0; i < mCount; i++) {
            if (Long.compareUnsigned(mStart[i], address) <= 0 &&
                Long.compareUnsigned(address, mEnd[i]) < 0) {
                return i;
            }
        }
        return -1;
    }

    /**
     * True when address .. address+length lies in readable ranges with no gap; with rwPrivate set,
     * every one of those ranges must also be rw-p.
     */
    private boolean readable(long address, long length, boolean rwPrivate) {
        if (length <= 0) {
            return false;
        }
        long last = address + length;
        if (Long.compareUnsigned(last, address) <= 0) {
            return false;
        }
        int i = rangeOf(address);
        if (i < 0 || !mRead[i] || (rwPrivate && !mRwPrivate[i])) {
            return false;
        }
        long covered = mEnd[i];
        while (Long.compareUnsigned(covered, last) < 0) {
            i++;
            if (i >= mCount || mStart[i] != covered || !mRead[i] || (rwPrivate && !mRwPrivate[i])) {
                return false;
            }
            covered = mEnd[i];
        }
        return true;
    }

    /** True when offset .. offset+length is inside libmain.so's image and readable. */
    private boolean libReadable(long offset, int length) {
        if (libBase == 0 || offset < 0 || length <= 0 || offset + length > LIB_SPAN) {
            return false;
        }
        return readable(libBase + offset, length, false);
    }

    /** As libReadable, and the bytes are in private read/write memory (the library's variables). */
    private boolean libRwPrivate(long offset, int length) {
        if (libBase == 0 || offset < 0 || length <= 0 || offset + length > LIB_SPAN) {
            return false;
        }
        return readable(libBase + offset, length, true);
    }

    /** Null when candidate .. candidate + 4 GB lies in rw-p ranges with no gap between them. */
    private String coversGuest(long candidate) {
        int i = rangeOf(candidate);
        if (i < 0) {
            return "0x" + Long.toHexString(candidate) + " is not in any mapping";
        }
        if (!mRwPrivate[i]) {
            return "0x" + Long.toHexString(candidate) + " is not in an rw-p range";
        }
        long need = candidate + GUEST_SIZE;
        long covered = mEnd[i];
        while (Long.compareUnsigned(covered, need) < 0) {
            i++;
            if (i >= mCount || mStart[i] != covered || !mRwPrivate[i]) {
                return "the rw-p memory ends at 0x" + Long.toHexString(covered) + ", before base + 4 GB";
            }
            covered = mEnd[i];
        }
        return null;
    }

    private void loadUnsafe() {
        if (mUnsafeTried) {
            return;
        }
        mUnsafeTried = true;
        try {
            Class<?> type = Class.forName("sun.misc.Unsafe");
            Field field;
            try {
                field = type.getDeclaredField("theUnsafe");
            } catch (NoSuchFieldException missing) {
                field = type.getDeclaredField("THE_ONE");
            }
            field.setAccessible(true);
            Object unsafe = field.get(null);
            if (unsafe == null) {
                unsafeStatus = "FAILED (field is null)";
                return;
            }
            mGetByte = type.getMethod("getByte", long.class);
            mGetInt = type.getMethod("getInt", long.class);
            mGetLong = type.getMethod("getLong", long.class);
            mUnsafe = unsafe;
            unsafeStatus = "ok";
        } catch (Throwable throwable) {
            mUnsafe = null;
            unsafeStatus = "FAILED (" + describe(throwable) + ")";
        }
    }

    /** Opens /proc/self/mem read-only if it is not open. Returns null on success. */
    private String openMem() {
        if (mMemFd != null) {
            return null;
        }
        try {
            mMemFd = Os.open("/proc/self/mem", OsConstants.O_RDONLY, 0);
            return null;
        } catch (Throwable throwable) {
            mMemFd = null;
            return describe(throwable);
        }
    }

    /** Closes the /proc/self/mem descriptor and forbids further reads until refresh(). */
    void close() {
        ready = false;
        FileDescriptor fd = mMemFd;
        mMemFd = null;
        if (fd != null) {
            try {
                Os.close(fd);
            } catch (Throwable ignored) {
            }
        }
        FileDescriptor pagemap = mPagemapFd;
        mPagemapFd = null;
        if (pagemap != null) {
            try {
                Os.close(pagemap);
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ host reads (private)

    private byte[] memBytes(long address, int length) throws ReadException {
        String error = openMem();
        if (error != null) {
            throw new ReadException("open /proc/self/mem: " + error);
        }
        byte[] out = new byte[length];
        int done = 0;
        try {
            while (done < length) {
                int n = Os.pread(mMemFd, out, done, length - done, address + done);
                if (n <= 0) {
                    throw new ReadException("pread returned " + n);
                }
                done += n;
            }
        } catch (ReadException exception) {
            throw exception;
        } catch (Throwable throwable) {
            throw new ReadException("pread: " + describe(throwable));
        }
        return out;
    }

    private byte[] hostBytes(long address, int length) throws ReadException {
        if (mUnsafe == null) {
            return memBytes(address, length);
        }
        byte[] out = new byte[length];
        try {
            for (int i = 0; i < length; i++) {
                out[i] = (Byte) mGetByte.invoke(mUnsafe, address + i);
            }
        } catch (Throwable throwable) {
            throw new ReadException("unsafe getByte: " + describe(throwable));
        }
        return out;
    }

    /** Host-endian (little) 64-bit value. */
    private long hostLong(long address) throws ReadException {
        if (mUnsafe != null) {
            try {
                return (Long) mGetLong.invoke(mUnsafe, address);
            } catch (Throwable throwable) {
                throw new ReadException("unsafe getLong: " + describe(throwable));
            }
        }
        byte[] b = memBytes(address, 8);
        long value = 0;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (b[i] & 0xFFL);
        }
        return value;
    }

    private long guestHost(long guest, int length) throws ReadException {
        if (!ready) {
            throw new ReadException("reader not ready");
        }
        if (guest < 0 || guest > GUEST_LIMIT || length <= 0 || guest + length > GUEST_LIMIT) {
            throw new ReadException("guest address 0x" + Long.toHexString(guest) + " refused");
        }
        return base + (guest & 0xFFFFFFFFL);
    }

    // ------------------------------------------------------------------ guest reads

    /** True when value can be a guest pointer: user heap or the image and above. */
    static boolean isPointer(long value) {
        return value != 0 && ((value >= 0x20000L && value < 0x7FEA0000L) ||
            (value >= 0x82000000L && value <= GUEST_LIMIT));
    }

    int u8(long guest) throws ReadException {
        return hostBytes(guestHost(guest, 1), 1)[0] & 0xFF;
    }

    int u16(long guest) throws ReadException {
        byte[] b = hostBytes(guestHost(guest, 2), 2);
        return ((b[0] & 0xFF) << 8) | (b[1] & 0xFF);
    }

    /** Big-endian 32-bit value, as an unsigned number. */
    long u32(long guest) throws ReadException {
        long host = guestHost(guest, 4);
        if (mUnsafe != null) {
            try {
                int raw = (Integer) mGetInt.invoke(mUnsafe, host);
                return Integer.reverseBytes(raw) & 0xFFFFFFFFL;
            } catch (Throwable throwable) {
                throw new ReadException("unsafe getInt: " + describe(throwable));
            }
        }
        return be32(memBytes(host, 4));
    }

    float f32(long guest) throws ReadException {
        return Float.intBitsToFloat((int) u32(guest));
    }

    /** Reads a guest pointer and validates it; throws when it is null or out of range. */
    long pointer(long guest, String name) throws ReadException {
        long value = u32(guest);
        if (value == 0) {
            throw new ReadException(name + " is null");
        }
        if (!isPointer(value)) {
            throw new ReadException(name + " is not a pointer (0x" + Long.toHexString(value) + ")");
        }
        return value;
    }

    /** NUL-terminated printable ASCII string of at most 64 bytes, or null. */
    String cString(long guest) throws ReadException {
        if (!isPointer(guest) || guest + MAX_STRING > GUEST_LIMIT) {
            return null;
        }
        byte[] b = hostBytes(guestHost(guest, MAX_STRING), MAX_STRING);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < MAX_STRING; i++) {
            int c = b[i] & 0xFF;
            if (c == 0) {
                return text.toString();
            }
            if (c < 0x20 || c > 0x7E) {
                return null;
            }
            text.append((char) c);
        }
        return null;
    }

    /** One byte of App::s_isWerehog (host flag inside libmain.so). */
    int isWerehog() throws ReadException {
        if (!ready || !libRwPrivate(IS_WEREHOG_OFFSET, 1)) {
            throw new ReadException("s_isWerehog is not readable");
        }
        return hostBytes(libBase + IS_WEREHOG_OFFSET, 1)[0] & 0xFF;
    }

    /** The same big-endian 32-bit guest value, read through /proc/self/mem. */
    long u32ViaProcMem(long guest) throws ReadException {
        return be32(memBytes(guestHost(guest, 4), 4));
    }

    boolean usesUnsafe() {
        return mUnsafe != null;
    }

    // ------------------------------------------------------------------ bulk reads

    /**
     * Bulk copy of length guest bytes into dst[0..length). Goes through guestHost() like every
     * other read. length 1..1 MiB.
     */
    void block(long guest, byte[] dst, int length) throws ReadException {
        if (dst == null || length <= 0 || length > MAX_BLOCK || dst.length < length) {
            throw new ReadException("block of " + length + " bytes refused");
        }
        long host = guestHost(guest, length);
        String which = blockReader();
        if (BLOCK_PEEK.equals(which)) {
            try {
                mPeekByteArray.invoke(null, host, dst, 0, length);
            } catch (Throwable throwable) {
                throw new ReadException("peekByteArray: " + describe(throwable));
            }
        } else if (BLOCK_PROCMEM.equals(which)) {
            memInto(host, dst, length);
        } else {
            unsafeInto(host, dst, length);
        }
    }

    /**
     * "peek", "procmem" or "bytes": which reader block() uses. Decided once per refresh(), by
     * reading the first bytes of the game image with each candidate and comparing them with the
     * ordinary reader. Before refresh() succeeded the answer is "bytes" and is not kept.
     */
    String blockReader() {
        if (mBlockReader != null) {
            return mBlockReader;
        }
        if (!ready) {
            return BLOCK_BYTES;
        }
        mBlockReader = decideBlockReader();
        return mBlockReader;
    }

    /** True when blockReader() is "peek" or "procmem" (a full scan is only allowed then). */
    boolean hasBulkReader() {
        return !BLOCK_BYTES.equals(blockReader());
    }

    private String decideBlockReader() {
        final int probe = 64;
        byte[] expected;
        long host;
        try {
            host = guestHost(0x82000000L, probe);
            expected = hostBytes(host, probe);
        } catch (Throwable throwable) {
            return BLOCK_BYTES;
        }
        if (!mPeekTried) {
            mPeekTried = true;
            try {
                // On Android 13's "unsupported" list: callable by reflection.
                mPeekByteArray = Class.forName("libcore.io.Memory").getMethod(
                    "peekByteArray", long.class, byte[].class, int.class, int.class);
            } catch (Throwable throwable) {
                mPeekByteArray = null;
            }
        }
        if (mPeekByteArray != null) {
            try {
                byte[] got = new byte[probe];
                mPeekByteArray.invoke(null, host, got, 0, probe);
                if (java.util.Arrays.equals(got, expected)) {
                    return BLOCK_PEEK;
                }
            } catch (Throwable throwable) {
                // Falls through to the next reader.
            }
            mPeekByteArray = null;
        }
        if (openMem() == null) {
            try {
                byte[] got = new byte[probe];
                memInto(host, got, probe);
                if (java.util.Arrays.equals(got, expected)) {
                    return BLOCK_PROCMEM;
                }
            } catch (Throwable throwable) {
                // Falls through to the byte loop.
            }
        }
        return BLOCK_BYTES;
    }

    private void memInto(long address, byte[] dst, int length) throws ReadException {
        String error = openMem();
        if (error != null) {
            throw new ReadException("open /proc/self/mem: " + error);
        }
        int done = 0;
        try {
            while (done < length) {
                int n = Os.pread(mMemFd, dst, done, length - done, address + done);
                if (n <= 0) {
                    throw new ReadException("pread returned " + n);
                }
                done += n;
            }
        } catch (ReadException exception) {
            throw exception;
        } catch (Throwable throwable) {
            throw new ReadException("pread: " + describe(throwable));
        }
    }

    private void unsafeInto(long address, byte[] dst, int length) throws ReadException {
        if (mUnsafe == null) {
            memInto(address, dst, length);
            return;
        }
        try {
            for (int i = 0; i < length; i++) {
                dst[i] = (Byte) mGetByte.invoke(mUnsafe, address + i);
            }
        } catch (Throwable throwable) {
            throw new ReadException("unsafe getByte: " + describe(throwable));
        }
    }

    /** Page size from Os.sysconf(OsConstants._SC_PAGESIZE). */
    int pageSize() {
        if (mPageSize == 0) {
            long size = 0;
            try {
                size = Os.sysconf(OsConstants._SC_PAGESIZE);
            } catch (Throwable ignored) {
            }
            mPageSize = size >= 4096 && size <= (1 << 20) && Long.bitCount(size) == 1
                ? (int) size : 4096;
        }
        return mPageSize;
    }

    /**
     * Reads /proc/self/pagemap (8-byte little-endian entries at (hostAddress / pageSize) * 8) for
     * pageCount pages starting at the page-aligned guest address. present[i] = bit 63 (in RAM);
     * swapped[i] = bit 62 (swapped out: reading such a page brings it back into RAM). Never
     * touches guest memory itself. Returns false, and leaves the arrays untouched, when the
     * range is refused or the file cannot be opened or read.
     */
    boolean residency(long guest, int pageCount, boolean[] present, boolean[] swapped) {
        int page = pageSize();
        if (!ready || present == null || swapped == null || pageCount <= 0 ||
            pageCount > (1 << 16) || present.length < pageCount || swapped.length < pageCount ||
            guest < 0 || (guest & (page - 1)) != 0 ||
            guest + (long) pageCount * page > GUEST_SIZE || ((base + guest) & (page - 1)) != 0) {
            return false;
        }
        int length = pageCount * 8;
        try {
            if (mPagemapFd == null) {
                mPagemapFd = Os.open("/proc/self/pagemap", OsConstants.O_RDONLY, 0);
            }
            if (mPagemapBuffer.length < length) {
                mPagemapBuffer = new byte[length];
            }
            long offset = ((base + guest) / page) * 8L;
            int done = 0;
            while (done < length) {
                int n = Os.pread(mPagemapFd, mPagemapBuffer, done, length - done, offset + done);
                if (n <= 0) {
                    return false;
                }
                done += n;
            }
        } catch (Throwable throwable) {
            return false;
        }
        for (int i = 0; i < pageCount; i++) {
            // Little-endian entry: bits 63 and 62 are the top two bits of its last byte.
            int top = mPagemapBuffer[i * 8 + 7];
            present[i] = (top & 0x80) != 0;
            swapped[i] = (top & 0x40) != 0;
        }
        return true;
    }

    // ------------------------------------------------------------------ helpers

    private static long be32(byte[] b) {
        return ((b[0] & 0xFFL) << 24) | ((b[1] & 0xFFL) << 16) | ((b[2] & 0xFFL) << 8) | (b[3] & 0xFFL);
    }

    static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            text.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return text.toString();
    }

    static String describe(Throwable throwable) {
        Throwable cause = throwable;
        if (throwable instanceof java.lang.reflect.InvocationTargetException &&
            throwable.getCause() != null) {
            cause = throwable.getCause();
        }
        String message = cause.getMessage();
        return cause.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }
}
