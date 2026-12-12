package org.libsdl.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

import java.util.ArrayList;

/**
 * RECORDS page: the stage records of the save data, by country. Each country's
 * heading is its medal checklist (Sun and Moon Medals found out of the game's own totals); an
 * opened country lists its stages with best score, best time, best rank and the medals found
 * there. The switch at the top leaves only the stages where medals are still missing.
 *
 * Everything comes from one StageRecords snapshot (worker thread). A field that is not known
 * is a dash; "n of N" is printed only while the snapshot says the totals are justified and its
 * sums equal the medal counts the STATS page shows.
 *
 * The rows are built when the snapshot, the switch or the opened country changes, never while
 * drawing. Scrolling works as on the ITEMS page.
 */
final class RecordsPageView extends GuardedView implements PanelPage {
    private static final float PAGE_H = Theme.CONTENT_H, BAND_H = 150f, LIST_TOP = 166f, LIST_W = 1142f;
    private static final float LIST_H = PAGE_H - LIST_TOP;
    private static final float HEAD_H = 150f, HEAD_GAP = 12f, ROW_H = 132f, ROW_GAP = 10f;
    private static final float TOGGLE_L = 760f, TOGGLE_R = 1168f;
    private static final float TEXT_X = 104f, TIME_X = 400f, SUN_X = 610f, MOON_X = 812f,
        BADGE_L = 1016f, BADGE_R = 1104f;
    private static final int RANK_GOLD = 0xFFFFC83C, RANK_GOLD_INK = 0xFF2A1202;

    /** The order of the journey, by the country digit of the record key. */
    private static final int[] COUNTRY_ORDER = {6, 1, 5, 3, 9, 8, 7, 2, 4};
    private static final String[] COUNTRY_NAMES = {null, "Mazuri", "Adabat", "Chun-nan", "Eggmanland",
        "Spagonia", "Apotos", "Empire City", "Shamar", "Holoska"};
    private static final int OTHER = 10, NONE_OPEN = 0;

    private static final int T_HEADER = 0, T_ROW = 1;
    private static final int PRESS_NONE = -1, PRESS_TOGGLE = -2;

    /** One line of the list: a country heading or a stage. */
    private static final class Item {
        int type, group, tableRow = -1;
        float top;
        String name;
        float nameSize;
        String sunText, moonText;
        boolean sunAccent, moonAccent, sunTick, moonTick;
        // heading
        String note;
        boolean complete;
        // stage
        int night = -1;
        boolean current, finished, ranked, played = true;
        String line2, score, time, rank;
        int rankValue = -1;
    }

    // ---- survive the window being recreated
    private static int sOpen = NONE_OPEN;
    private static float sScroll;
    private static boolean sFilter;

    private final OverScroller scroller;
    private final int touchSlop, minFling, maxFling;
    private VelocityTracker velocity;
    private Theme theme;
    private LiveState state = LiveState.WAITING;
    private String shown = "";

    // ---- the list
    private StageRecords listed;            // the snapshot the items were built from
    private boolean listedJustified, listedFilter;
    private int listedOpen = -2;
    private final ArrayList<Item> items = new ArrayList<Item>();
    private float contentHeight;
    private boolean wantCurrent;            // the page was just opened: go to the stage being played
    private String sunTotalText = PanelGlyphs.DASH, moonTotalText = PanelGlyphs.DASH, countText = "";

    // ---- touch
    private boolean scrolling;
    private float downX, downY, lastY;
    private int pressed = PRESS_NONE;

    RecordsPageView(Context context) {
        super(context);
        setFocusable(false);
        scroller = new OverScroller(context);
        ViewConfiguration configuration = ViewConfiguration.get(context);
        touchSlop = configuration.getScaledTouchSlop();
        minFling = configuration.getScaledMinimumFlingVelocity();
        maxFling = configuration.getScaledMaximumFlingVelocity();
    }

    @Override
    public void applyTheme(Theme theme) {
        this.theme = theme;
        invalidate();
    }

    /** The tab was just selected: the country of the stage being played opens, at its row. */
    void opened() {
        scroller.forceFinished(true);       // a fling left running must not undo the jump below
        wantCurrent = true;
        refresh();
        changed();
    }

    /** Asked for from the STATS page's medal tiles. */
    void showMissing() {
        scroller.forceFinished(true);
        sFilter = true;
        refresh();
        changed();
    }

    @Override
    public void applyState(LiveState newState) {
        state = newState;
        refresh();
        String now = signature();
        if (!now.equals(shown)) {
            shown = now;
            invalidate();
        }
    }

    /** Everything the page shows that comes with a state; a redraw happens only when it changes. */
    private String signature() {
        return state.status + (state.loading ? "L" : "-") + System.identityHashCode(listed)
            + (listedJustified ? "J" : "-") + (listedFilter ? "F" : "-") + listedOpen;
    }

    private void changed() {
        shown = signature();
        invalidate();
    }

    private StageRecords records() {
        return state.status == LiveState.STATUS_LIVE ? state.auto.records : null;
    }

    /** "n of N" needs the snapshot's own verdict and the same sums as the STATS page's counts. */
    private boolean justified(StageRecords records) {
        if (records == null || !records.totalsJustified) {
            return false;
        }
        long sun = state.value(FinderTarget.SUN_MEDALS), moon = state.value(FinderTarget.MOON_MEDALS);
        return (sun == LiveState.NO_VALUE || sun == records.sunFound)
            && (moon == LiveState.NO_VALUE || moon == records.moonFound);
    }

    /** Builds the list again when anything it is made from has changed. */
    private void refresh() {
        StageRecords records = records();
        boolean just = justified(records);
        boolean filter = sFilter && just;
        if (wantCurrent && records != null) {
            wantCurrent = false;
            if (records.currentRow >= 0) {
                sOpen = StageTable.country(StageTable.KEY[records.currentRow]);
                listedOpen = -2;        // forces the build below
                build(records, just, filter);
                for (int i = 0; i < items.size(); i++) {
                    Item item = items.get(i);
                    if (item.type == T_ROW && item.tableRow == records.currentRow) {
                        sScroll = clamp(item.top - HEAD_H - HEAD_GAP);
                    }
                }
                return;
            }
        }
        if (records != listed || just != listedJustified || filter != listedFilter || sOpen != listedOpen) {
            build(records, just, filter);
        }
    }

    private float maxScroll() {
        return Math.max(0f, contentHeight - LIST_H);
    }

    private float clamp(float scroll) {
        return Math.max(0f, Math.min(maxScroll(), scroll));
    }

    // ------------------------------------------------------------ building

    /** A stage is listed when it has a record, holds medals, or is a main stage on the disc. */
    private static boolean worthListing(StageRecords records, int row) {
        if (records.has(row) || StageTable.SUN[row] + StageTable.MOON[row] > 0) {
            return true;
        }
        int kind = StageTable.KIND[row];
        boolean main = kind == StageTable.KIND_DAY_ACT || kind == StageTable.KIND_NIGHT_ACT
            || kind == StageTable.KIND_BOSS || kind == StageTable.KIND_EXTRA;
        return main && StageTable.DLC[row] == 0 && StageTable.STAGE_ID[row].length() > 0;
    }

    private static boolean missing(StageRecords records, int row) {
        return (StageTable.SUN[row] > 0 && records.sun(row) < StageTable.SUN[row])
            || (StageTable.MOON[row] > 0 && records.moon(row) < StageTable.MOON[row]);
    }

    private void build(StageRecords records, boolean just, boolean filter) {
        listed = records;
        listedJustified = just;
        listedFilter = filter;
        listedOpen = sOpen;
        items.clear();
        contentHeight = 0f;
        sunTotalText = moonTotalText = PanelGlyphs.DASH;
        countText = "";
        if (records == null) {
            return;
        }
        sunTotalText = records.sunAll + (just ? " / " + StageTable.SUN_TOTAL : "");
        moonTotalText = records.moonAll + (just ? " / " + StageTable.MOON_TOTAL : "");
        int withRecord = records.rowsWithRecord + records.otherCount;
        countText = withRecord + (withRecord == 1 ? " place with a record, " : " places with a record, ")
            + records.rowsFinished + " finished";

        float y = 0f;
        for (int country : COUNTRY_ORDER) {
            int sunFound = 0, sunTotal = 0, moonFound = 0, moonTotal = 0, stages = 0;
            boolean fits = true;
            for (int row = 0; row < StageTable.COUNT; row++) {
                if (StageTable.country(StageTable.KEY[row]) != country) {
                    continue;
                }
                sunTotal += StageTable.SUN[row];
                moonTotal += StageTable.MOON[row];
                sunFound += records.sun(row);
                moonFound += records.moon(row);
                fits &= records.sunFits(row) && records.moonFits(row);
                if (filter ? missing(records, row) : worthListing(records, row)) {
                    stages++;
                }
            }
            if (filter && stages == 0) {
                continue;       // nothing missing here
            }
            if (!filter && stages == 0) {
                continue;
            }
            Item head = new Item();
            head.type = T_HEADER;
            head.group = country;
            head.top = y;
            head.name = COUNTRY_NAMES[country];
            boolean showTotals = just && fits;
            if (filter) {
                int sunLeft = sunTotal - sunFound, moonLeft = moonTotal - moonFound;
                head.sunText = sunLeft > 0 ? sunLeft + " missing" : sunFound + "/" + sunTotal;
                head.moonText = moonLeft > 0 ? moonLeft + " missing" : moonFound + "/" + moonTotal;
                head.sunAccent = sunLeft > 0;
                head.moonAccent = moonLeft > 0;
            } else {
                head.sunText = showTotals ? sunFound + "/" + sunTotal : Integer.toString(sunFound);
                head.moonText = showTotals ? moonFound + "/" + moonTotal : Integer.toString(moonFound);
            }
            // A country with no medals of a kind (Eggmanland has none at all) shows no count for
            // it, and is never ticked off as a finished checklist.
            if (sunTotal == 0 && sunFound == 0) {
                head.sunText = null;
            }
            if (moonTotal == 0 && moonFound == 0) {
                head.moonText = null;
            }
            head.complete = showTotals && sunTotal + moonTotal > 0 && sunFound == sunTotal && moonFound == moonTotal;
            head.note = stages + (stages == 1 ? " stage" : " stages");
            items.add(head);
            y += HEAD_H + HEAD_GAP;
            if (sOpen != country) {
                continue;
            }
            for (int row = 0; row < StageTable.COUNT; row++) {
                if (StageTable.country(StageTable.KEY[row]) != country) {
                    continue;
                }
                if (!(filter ? missing(records, row) : worthListing(records, row))) {
                    continue;
                }
                Item item = stageItem(records, row, just, filter);
                item.group = country;
                item.top = y;
                items.add(item);
                y += ROW_H + ROW_GAP;
            }
            y += 4f;
        }
        if (!filter && records.otherCount > 0) {
            // Records under keys the game's table does not list: shown as they are, never named.
            Item head = new Item();
            head.type = T_HEADER;
            head.group = OTHER;
            head.top = y;
            head.name = "OTHER RECORDS";
            int sun = 0, moon = 0;
            for (int i = 0; i < records.otherCount; i++) {
                sun += records.otherSun(i);
                moon += records.otherMoon(i);
            }
            head.sunText = Integer.toString(sun);
            head.moonText = Integer.toString(moon);
            head.note = records.otherCount + (records.otherCount == 1 ? " record" : " records");
            items.add(head);
            y += HEAD_H + HEAD_GAP;
            if (sOpen == OTHER) {
                for (int i = 0; i < records.otherCount; i++) {
                    Item item = new Item();
                    item.type = T_ROW;
                    item.group = OTHER;
                    item.top = y;
                    item.name = "Record " + records.otherKey(i);
                    item.nameSize = 38f;
                    item.line2 = "Not in the game's stage list";
                    item.sunText = records.otherSun(i) > 0 ? Integer.toString(records.otherSun(i)) : null;
                    item.moonText = records.otherMoon(i) > 0 ? Integer.toString(records.otherMoon(i)) : null;
                    items.add(item);
                    y += ROW_H + ROW_GAP;
                }
            }
        }
        contentHeight = items.isEmpty() ? 0f : y;
        sScroll = clamp(sScroll);
    }

    private Item stageItem(StageRecords records, int row, boolean just, boolean filter) {
        Item item = new Item();
        item.type = T_ROW;
        item.tableRow = row;
        item.current = row == records.currentRow;
        int kind = StageTable.KIND[row];
        long key = StageTable.KEY[row];
        // Entrance Stages keep one record for day and night, Eggmanland has no night branch,
        // and the lab row and the extra stage are neither.
        boolean timeless = kind == StageTable.KIND_ENTRANCE || kind == StageTable.KIND_LAB
            || kind == StageTable.KIND_EXTRA || StageTable.country(key) == 4;
        item.night = timeless ? -1 : StageTable.night(key);

        // the name, shrunk or cut to its room once, here
        float room = BADGE_L - 24f - TEXT_X - (item.current ? 110f : 0f);
        Paint p = PanelGlyphs.text(Theme.bold(), 38f, 0xFFFFFFFF, 0f);
        String name = StageTable.label(row);
        PanelGlyphs.fit(p, name, room, 30f);
        item.nameSize = p.getTextSize();
        item.name = PanelGlyphs.ellipsize(p, name, room);

        boolean has = records.has(row);
        item.played = has;
        item.finished = has && records.finished(row);
        item.ranked = StageRecords.ranked(row);
        if (!has) {
            // No record says only that: the game makes one when a medal is taken or a result is
            // stored, so a place may have been visited without one.
            item.line2 = item.ranked ? "No record yet" : null;
        } else if (!item.finished) {
            item.line2 = item.ranked ? "Not finished yet" : null;
        } else {
            item.score = records.score(row) > 0 ? LiveState.formatNumber(records.score(row)) : PanelGlyphs.DASH;
            String time = LiveState.formatTime(records.time(row));
            item.time = time != null ? time : PanelGlyphs.DASH;
            item.rankValue = records.rank(row);
            item.rank = StageScore.letter(item.rankValue);
        }

        int sunTotal = StageTable.SUN[row], moonTotal = StageTable.MOON[row];
        int sun = has ? records.sun(row) : 0, moon = has ? records.moon(row) : 0;
        if (sunTotal > 0 || sun > 0) {
            boolean n = just && sun <= sunTotal;
            item.sunTick = n && sun == sunTotal;
            item.sunAccent = n && sun < sunTotal;
            item.sunText = !n ? Integer.toString(sun) : filter && sun < sunTotal
                ? (sunTotal - sun) + " missing" : sun + "/" + sunTotal;
        }
        if (moonTotal > 0 || moon > 0) {
            boolean n = just && moon <= moonTotal;
            item.moonTick = n && moon == moonTotal;
            item.moonAccent = n && moon < moonTotal;
            item.moonText = !n ? Integer.toString(moon) : filter && moon < moonTotal
                ? (moonTotal - moon) + " missing" : moon + "/" + moonTotal;
        }
        return item;
    }

    // ------------------------------------------------------------ touch

    /** The open group's heading stays at the top of the list while its rows are on screen. */
    private int pinnedIndex() {
        if (listedOpen == NONE_OPEN) {
            return -1;
        }
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            if (item.type == T_HEADER && item.group == listedOpen) {
                return item.top - sScroll < 0f ? i : -1;
            }
        }
        return -1;
    }

    /** Where the pinned heading is drawn (list coordinates of the screen): pushed up by the next heading. */
    private float pinnedY(int index) {
        float end = contentHeight;
        for (int i = index + 1; i < items.size(); i++) {
            if (items.get(i).type == T_HEADER) {
                end = items.get(i).top;
                break;
            }
        }
        return Math.min(0f, end - sScroll - HEAD_H - HEAD_GAP);
    }

    /** The heading under a point of the page (design pixels), or PRESS_NONE. */
    private int headerAt(float x, float y) {
        if (y < LIST_TOP || y >= PAGE_H || x < 0f || x >= LIST_W) {
            return PRESS_NONE;
        }
        float ly = y - LIST_TOP;
        int pinned = pinnedIndex();
        if (pinned >= 0) {
            float py = pinnedY(pinned);
            if (ly >= py && ly < py + HEAD_H) {
                return pinned;
            }
        }
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            float top = item.top - sScroll;
            if (item.type == T_HEADER && ly >= top && ly < top + HEAD_H) {
                return i;
            }
        }
        return PRESS_NONE;
    }

    private int targetAt(float x, float y) {
        if (y >= 0f && y < BAND_H && x >= TOGGLE_L - 12f && x <= TOGGLE_R) {
            return listed != null && listedJustified ? PRESS_TOGGLE : PRESS_NONE;
        }
        return headerAt(x, y);
    }

    private void press(int target) {
        if (pressed != target) {
            pressed = target;
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float s = getWidth() / Theme.CONTENT_W;
        if (s <= 0f) {
            return false;
        }
        if (velocity == null) {
            velocity = VelocityTracker.obtain();
        }
        velocity.addMovement(event);
        float x = event.getX(), y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scroller.forceFinished(true);
                scrolling = false;
                wantCurrent = false;
                downX = x;
                downY = lastY = y;
                press(targetAt(x / s, y / s));
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!scrolling && Math.abs(y - downY) > touchSlop && downY / s >= LIST_TOP) {
                    scrolling = true;
                    lastY = y;
                    press(PRESS_NONE);
                }
                if (scrolling) {
                    sScroll = clamp(sScroll - (y - lastY) / s);
                    lastY = y;
                    invalidate();
                } else if (pressed != PRESS_NONE && targetAt(x / s, y / s) != pressed) {
                    press(PRESS_NONE);
                }
                return true;
            case MotionEvent.ACTION_UP: {
                if (scrolling) {
                    velocity.computeCurrentVelocity(1000, maxFling);
                    float v = velocity.getYVelocity();
                    if (Math.abs(v) > minFling && maxScroll() > 0f) {
                        scroller.fling(0, Math.round(sScroll * s), 0, Math.round(-v), 0, 0, 0,
                            Math.round(maxScroll() * s));
                        postInvalidateOnAnimation();
                    }
                }
                int fired = !scrolling && pressed != PRESS_NONE && targetAt(x / s, y / s) == pressed
                    ? pressed : PRESS_NONE;
                scrolling = false;
                velocity.recycle();
                velocity = null;
                press(PRESS_NONE);
                if (fired != PRESS_NONE) {
                    fire(fired, y / s - LIST_TOP);
                }
                return true;
            }
            default:
                scrolling = false;
                if (velocity != null) {
                    velocity.recycle();
                    velocity = null;
                }
                press(PRESS_NONE);
                return true;
        }
    }

    private void fire(int target, float listY) {
        if (target == PRESS_TOGGLE) {
            sFilter = !sFilter;
            sScroll = 0f;
            refresh();
            changed();
            return;
        }
        if (target < 0 || target >= items.size()) {
            return;
        }
        Item head = items.get(target);
        int group = head.group;
        // Where the heading is on screen now; it stays under the finger after the list changed.
        int pinned = pinnedIndex();
        float screenY = pinned == target ? pinnedY(pinned) : head.top - sScroll;
        sOpen = sOpen == group ? NONE_OPEN : group;
        refresh();
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            if (item.type == T_HEADER && item.group == group) {
                sScroll = clamp(item.top - Math.max(0f, screenY));
                break;
            }
        }
        changed();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            float s = getWidth() / Theme.CONTENT_W;
            if (s > 0f) {
                sScroll = clamp(scroller.getCurrY() / s);
            }
            postInvalidateOnAnimation();
        }
    }

    // ------------------------------------------------------------ drawing

    private int live(int color) {
        return state.loading ? PanelGlyphs.alpha(color, 0.6f) : color;
    }

    @Override
    protected void onDraw(Canvas c) {
        Theme t = theme;
        if (t == null || getWidth() == 0) {
            return;
        }
        float s = getWidth() / Theme.CONTENT_W;
        c.save();
        c.scale(s, s);
        drawBand(c, t);
        String message = null;
        if (state.status == LiveState.STATUS_WAITING) {
            message = "Records appear when the game is running";
        } else if (listed == null) {
            message = "Save data not loaded yet";
        } else if (items.isEmpty()) {
            message = listedFilter ? "No medals missing in the stages listed" : "No stage records yet";
        }
        if (message != null) {
            Paint p = PanelGlyphs.text(Theme.regular(), 40f, t.muted, 0f);
            p.setTextAlign(Paint.Align.CENTER);
            PanelGlyphs.drawText(c, message, Theme.CONTENT_W / 2f, 370f, p);
        } else {
            drawList(c, t);
        }
        c.restore();
    }

    private void drawBand(Canvas c, Theme t) {
        PanelGlyphs.box(c, 0f, 0f, 744f, BAND_H, 22f, PanelGlyphs.vertical(0f, BAND_H, t.panel2, t.panel), t.line);
        boolean known = listed != null;
        PanelGlyphs.sunMedal(c, 22f, 26f, 44f);
        Paint p = PanelGlyphs.text(Theme.heavy(), 40f, known ? live(t.ink) : PanelGlyphs.alpha(t.muted, 0.5f), 0f);
        PanelGlyphs.drawText(c, "Sun", 76f, 48f, p);
        float x = 76f + p.measureText("Sun") + 14f;
        PanelGlyphs.drawText(c, sunTotalText, x, 48f, p);
        PanelGlyphs.moonMedal(c, 388f, 26f, 44f);
        p = PanelGlyphs.text(Theme.heavy(), 40f, known ? live(t.ink) : PanelGlyphs.alpha(t.muted, 0.5f), 0f);
        PanelGlyphs.drawText(c, "Moon", 442f, 48f, p);
        x = 442f + p.measureText("Moon") + 14f;
        PanelGlyphs.drawText(c, moonTotalText, x, 48f, p);
        if (countText.length() > 0) {
            p = PanelGlyphs.text(Theme.regular(), 32f, t.muted, 0f);
            PanelGlyphs.drawText(c, countText, 24f, 108f, p);
        }

        // the switch: only the stages where medals are still missing
        boolean enabled = known && listedJustified, on = enabled && listedFilter, down = pressed == PRESS_TOGGLE;
        final float l = TOGGLE_L + 14f, r = TOGGLE_R - 14f;
        android.graphics.Path plate = PanelGlyphs.para(l, 0f, r, BAND_H, Theme.SKEW_ITEM);
        float a = enabled ? 1f : 0.45f;
        if (on) {
            c.drawPath(plate, PanelGlyphs.fill(PanelGlyphs.vertical(0f, BAND_H, t.accent, t.accent2)));
        } else {
            c.drawPath(plate, PanelGlyphs.fill(PanelGlyphs.alpha(down ? t.panel2 : t.panel, a)));
        }
        c.drawPath(plate, PanelGlyphs.stroke(PanelGlyphs.alpha(on || down ? t.accent : t.line, a), 2f));
        int ink = on ? t.onAccent : PanelGlyphs.alpha(t.muted, a);
        PanelGlyphs.checkbox(c, l + 30f, BAND_H / 2f - 26f, 52f, ink, on);
        p = PanelGlyphs.text(Theme.heavy(), 38f, ink, 0.04f);
        PanelGlyphs.drawText(c, "MISSING", l + 100f, enabled ? 52f : 40f, p);
        PanelGlyphs.drawText(c, "MEDALS", l + 94f, enabled ? 100f : 82f, p);
        if (!enabled) {
            p = PanelGlyphs.text(Theme.regular(), 30f, PanelGlyphs.alpha(t.muted, 0.8f), 0f);
            PanelGlyphs.drawText(c, known ? "totals not known" : "no save data", l + 88f, 122f, p);
        }
    }

    private void drawList(Canvas c, Theme t) {
        c.save();
        c.clipRect(0f, LIST_TOP, Theme.CONTENT_W, PAGE_H);
        c.translate(0f, LIST_TOP);
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            float top = item.top - sScroll;
            float h = item.type == T_HEADER ? HEAD_H : ROW_H;
            if (top > LIST_H || top + h < 0f) {
                continue;
            }
            if (item.type == T_HEADER) {
                // Drawn in its own coordinates: the gradient's arguments stay the same while
                // the list scrolls, so PanelGlyphs hands out the kept shader.
                c.save();
                c.translate(0f, top);
                drawHeader(c, t, item, 0f, pressed == i);
                c.restore();
            } else {
                drawRow(c, t, item, top);
            }
        }
        int pinned = pinnedIndex();
        if (pinned >= 0) {
            float y = pinnedY(pinned);
            c.drawRect(0f, y - 2f, LIST_W, y + HEAD_H + 6f, PanelGlyphs.fill(t.bg0));
            c.save();
            c.translate(0f, y);
            drawHeader(c, t, items.get(pinned), 0f, pressed == pinned);
            c.restore();
        }
        float more = maxScroll() - sScroll;
        if (more > 1f) {
            c.drawRect(0f, LIST_H - 40f, LIST_W, LIST_H, PanelGlyphs.fill(
                PanelGlyphs.vertical(LIST_H - 40f, LIST_H, t.bg0 & 0x00FFFFFF, t.bg0)));
        }
        if (maxScroll() > 0f) {
            final float trackTop = 4f, trackH = LIST_H - 8f, x = LIST_W + 10f;
            PanelGlyphs.roundRect(c, x, trackTop, x + 8f, trackTop + trackH, 4f, PanelGlyphs.fill(t.line));
            float thumb = Math.max(60f, trackH * LIST_H / contentHeight);
            float at = trackTop + (trackH - thumb) * (sScroll / maxScroll());
            PanelGlyphs.roundRect(c, x, at, x + 8f, at + thumb, 4f, PanelGlyphs.fill(t.accent));
        }
        c.restore();
    }

    /** A medal glyph and its count; returns the x after it. */
    private float medal(Canvas c, Theme t, boolean sun, String text, boolean accent, boolean tick,
                        float x, float cy, float glyph, float size) {
        if (text == null) {
            return x;
        }
        if (sun) {
            PanelGlyphs.sunMedal(c, x, cy - glyph / 2f, glyph);
        } else {
            PanelGlyphs.moonMedal(c, x, cy - glyph / 2f, glyph);
        }
        Paint p = PanelGlyphs.text(Theme.bold(), size, live(accent ? t.accent : t.ink), 0f);
        float tx = x + glyph + 8f;
        PanelGlyphs.drawText(c, text, tx, cy, p);
        float end = tx + p.measureText(text);
        if (tick) {
            PanelGlyphs.tick(c, end + 6f, cy - 14f, 28f, live(t.accent));
            end += 34f;
        }
        return end;
    }

    private void drawHeader(Canvas c, Theme t, Item item, float top, boolean down) {
        boolean open = item.group == listedOpen;
        PanelGlyphs.box(c, 0f, top, LIST_W, top + HEAD_H, 22f,
            PanelGlyphs.vertical(top, top + HEAD_H, down ? t.panel : t.panel2, t.panel),
            open || down ? t.accent : t.line);
        Paint p = PanelGlyphs.text(Theme.heavy(), 46f, t.ink, 0.02f);
        PanelGlyphs.drawText(c, item.name, 28f, top + 52f, p);
        float cy = top + 110f;
        boolean accent = item.complete;
        float x = medal(c, t, true, item.sunText, accent || item.sunAccent, false, 28f, cy, 36f, 34f);
        x = medal(c, t, false, item.moonText, accent || item.moonAccent, false, x + 28f, cy, 36f, 34f);
        p = PanelGlyphs.text(Theme.regular(), 30f, t.muted, 0f);
        PanelGlyphs.drawText(c, item.note, x + 30f, cy, p);
        if (item.complete) {
            PanelGlyphs.tick(c, 990f, top + 53f, 44f, t.accent);
        }
        PanelGlyphs.chevron(c, 1058f, top + 47f, 56f, t.accent, open);
    }

    private void drawRow(Canvas c, Theme t, Item item, float top) {
        final float l = 28f, r = LIST_W - 12f, cy1 = top + 42f, cy2 = top + 98f;
        c.drawPath(PanelGlyphs.para(l, top, r, top + ROW_H, Theme.SKEW_ITEM),
            PanelGlyphs.fill(PanelGlyphs.horizontal(l, r, t.panel2, t.panel)));
        if (item.current) {
            c.drawPath(PanelGlyphs.para(l, top, l + 8f, top + ROW_H, Theme.SKEW_ITEM), PanelGlyphs.fill(t.accent));
        }
        if (item.night == 1) {
            PanelGlyphs.moon(c, 50f, cy1 - 22f, 44f);
        } else if (item.night == 0) {
            PanelGlyphs.sun(c, 50f, cy1 - 22f, 44f);
        }
        Paint p = PanelGlyphs.text(Theme.bold(), item.nameSize, item.played ? t.ink : t.muted, 0f);
        float nameEnd = TEXT_X + p.measureText(item.name);
        PanelGlyphs.drawText(c, item.name, TEXT_X, cy1, p);
        if (item.current) {
            PanelGlyphs.tag(c, "NOW", nameEnd + 14f, cy1, -1, 96f, t.accent, 0);
        }

        if (item.score != null) {
            p = PanelGlyphs.text(Theme.bold(), 30f, t.muted, 0.08f);
            PanelGlyphs.drawText(c, "BEST", TEXT_X, cy2 + 2f, p);
            float x = TEXT_X + p.measureText("BEST") + 14f;
            boolean dash = PanelGlyphs.DASH.equals(item.score);
            p = PanelGlyphs.text(Theme.heavy(), 36f, dash ? PanelGlyphs.alpha(t.muted, 0.5f) : live(t.ink), 0f);
            PanelGlyphs.drawText(c, item.score, x, cy2, p);
            dash = PanelGlyphs.DASH.equals(item.time);
            p = PanelGlyphs.text(Theme.heavy(), 36f, dash ? PanelGlyphs.alpha(t.muted, 0.5f) : live(t.ink), 0f);
            PanelGlyphs.drawText(c, item.time, TIME_X, cy2, p);
        } else if (item.line2 != null) {
            p = PanelGlyphs.text(Theme.regular(), 32f, t.muted, 0f);
            PanelGlyphs.drawText(c, item.line2, TEXT_X, cy2, p);
        }
        medal(c, t, true, item.sunText, item.sunAccent, item.sunTick, SUN_X, cy2, 36f, 34f);
        medal(c, t, false, item.moonText, item.moonAccent, item.moonTick, MOON_X, cy2, 36f, 34f);

        if (!item.ranked) {
            return;         // towns, Entrance Stages and missions have no rank
        }
        // the best rank: S gold, A to D outlined, E quiet, none a dash
        final float bt = top + 18f, bb = top + 114f, bcx = (BADGE_L + BADGE_R) / 2f, bcy = top + 66f;
        android.graphics.Path badge = PanelGlyphs.para(BADGE_L, bt, BADGE_R, bb, Theme.SKEW_ITEM);
        int rank = item.rankValue;
        String letter = item.rank != null ? item.rank : PanelGlyphs.DASH;
        int ink;
        if (rank == 0) {
            c.drawPath(badge, PanelGlyphs.fill(RANK_GOLD));
            ink = RANK_GOLD_INK;
        } else if (rank >= 1 && rank <= 4) {
            c.drawPath(badge, PanelGlyphs.fill(t.panel2));
            c.drawPath(badge, PanelGlyphs.stroke(t.accent, 3f));
            ink = t.ink;
        } else {
            c.drawPath(badge, PanelGlyphs.stroke(t.line, 2f));
            ink = rank == 5 ? t.muted : PanelGlyphs.alpha(t.muted, 0.5f);
        }
        p = PanelGlyphs.text(Theme.heavy(), 60f, rank >= 0 ? live(ink) : ink, 0f);
        p.setTextAlign(Paint.Align.CENTER);
        PanelGlyphs.drawText(c, letter, bcx, bcy, p);
    }
}
