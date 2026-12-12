package org.libsdl.app;

/**
 * The item slots of the save data. The save block holds 400 (count, flags) pairs; the game's own
 * item table, in memory, names the first COUNT of them. The panel ships no item names: a slot
 * is shown by its number only. No Android imports.
 *
 * The list is shown only while AutoValues has confirmed that the running game's item table has
 * exactly COUNT entries (AutoValues.compareItemTable), so the slot numbers mean the same items
 * as on the device the layout was checked on.
 */
final class ItemTable {
    /** Entries of the game's item table, as counted in memory. */
    static final int COUNT = 367;

    private ItemTable() {}

    /** The neutral label of slot i: "Item 1" for slot 0. */
    static String name(int i) {
        return "Item " + (i + 1);
    }
}
