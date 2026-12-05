package dev.dyclaim.manager;

import dev.dyclaim.model.ClaimData;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * Claims of one world by chunk position, read on every protection event. A lookup takes two ints, boxes nothing and
 * takes no lock: it is a few array reads in an open-addressing table.
 * <p>
 * Writers are serialized by this object's monitor. A slot's key never changes once written, a value is published with
 * release semantics after its key, and readers load the value with acquire semantics before they compare the key, so a
 * reader on any thread sees either the previous or the new claim of a chunk, never a claim of another chunk. A removed
 * claim leaves a tombstone; when live claims and tombstones fill half of the table, a new table is built and published.
 */
final class ChunkTable {
    private static final VarHandle VALUES = MethodHandles.arrayElementVarHandle(ClaimData[].class);
    private static final ClaimData REMOVED = new ClaimData();

    private static final class Table {
        final long[] keys; final ClaimData[] values; final int mask;
        int live, used;
        Table(int capacity) { keys = new long[capacity]; values = new ClaimData[capacity]; mask = capacity - 1; }
    }

    private volatile Table table = new Table(16);

    static long cell(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }
    private static int slot(long key, int mask) { long h = key * 0x9E3779B97F4A7C15L; return (int) (h ^ (h >>> 29)) & mask; }

    /** The claim at this chunk, or null. Lock-free and allocation-free. */
    ClaimData get(int x, int z) {
        Table t = table; long key = cell(x, z); int mask = t.mask;
        for (int i = slot(key, mask); ; i = (i + 1) & mask) {
            ClaimData value = (ClaimData) VALUES.getAcquire(t.values, i);
            if (value == null) return null;
            if (t.keys[i] == key) return value == REMOVED ? null : value;
        }
    }

    synchronized void put(int x, int z, ClaimData claim) {
        if (claim == null) throw new IllegalArgumentException("claim");
        Table t = table; long key = cell(x, z);
        int i = find(t, key);
        if (i >= 0) {
            if (t.values[i] == REMOVED) t.live++;
            VALUES.setRelease(t.values, i, claim);
            return;
        }
        if ((t.used + 1) * 2 > t.values.length) { t = rebuild(t, t.live + 1); table = t; }
        insert(t, key, claim);
    }

    /** Removes the chunk only while it still holds this claim, like {@code Map.remove(key, value)}. */
    synchronized boolean remove(int x, int z, ClaimData claim) {
        Table t = table; int i = find(t, cell(x, z));
        if (i < 0 || t.values[i] != claim) return false;
        VALUES.setRelease(t.values, i, REMOVED); t.live--;
        return true;
    }

    synchronized int size() { return table.live; }

    private static int find(Table t, long key) {
        for (int i = slot(key, t.mask); ; i = (i + 1) & t.mask) {
            if (t.values[i] == null) return -1;
            if (t.keys[i] == key) return i;
        }
    }

    private static void insert(Table t, long key, ClaimData claim) {
        int i = slot(key, t.mask);
        while (t.values[i] != null) i = (i + 1) & t.mask;
        t.keys[i] = key;
        VALUES.setRelease(t.values, i, claim);
        t.live++; t.used++;
    }

    /** A new table with room for twice the live claims; tombstones are dropped. */
    private static Table rebuild(Table old, int needed) {
        int capacity = 16;
        while (capacity < needed * 4) capacity <<= 1;
        Table next = new Table(capacity);
        for (int i = 0; i < old.values.length; i++) {
            ClaimData value = old.values[i];
            if (value != null && value != REMOVED) insert(next, old.keys[i], value);
        }
        return next;
    }
}
