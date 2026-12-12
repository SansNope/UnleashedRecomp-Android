package org.libsdl.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

import java.util.ArrayList;

/**
 * ITEMS page: the occupied item slots of the save data with their counts. The panel ships no
 * item names or categories, so each slot is shown by its number ("Item 12").
 *
 * The list is shown only while AutoValues has confirmed that the running game's item table has
 * the expected size. Otherwise the page says how many kinds are owned and nothing more, and
 * offers the Finder. Across a loading screen the last confirmed list stays, dimmed, so the page
 * does not jump to the fallback and back.
 */
final class ItemsPageView extends GuardedView implements PanelPage {
    private static final float BTN_W = 460f, BTN_H = 156f;
    private static final float LIST_W = 1142f, PAGE_H = Theme.CONTENT_H;
    private static final float HEAD_H = 70f, ITEM_H = 112f, GAP_X = 22f, GAP_Y = 14f, SIDE = 16f;
    private static final float ITEM_W = (LIST_W - 2f * SIDE - GAP_X) / 2f;

    /** The one group of the list: the panel ships no item categories. */
    private static final char GROUP = 'I';
    /** How long the last confirmed list stays after a loading screen ended without new counts. */
    private static final long HOLD_MS = 3000L;

    /** One line of the list: a group heading or an item. */
    private static final class Row {
        boolean heading;
        char group;
        String name, quantity, note;
        float left, top;
    }

    private final PanelRootView.FinderOpener opener;
    private final OverScroller scroller;
    private final int touchSlop, minFling, maxFling;
    private VelocityTracker velocity;
    private Theme theme;
    private LiveState state = LiveState.WAITING;
    private String shown = "";

    // ---- the list
    private byte[] listed;                      // the counts the rows were built from
    private boolean held;                       // listed is the last confirmed list, kept over a load
    private long holdFromMs;                    // last time counts were there or the game was loading
    private final ArrayList<Row> rows = new ArrayList<Row>();
    private float contentHeight;
    private float scroll;
    private boolean scrolling;
    private float downY, lastY;

    // ---- the fallback page
    private boolean pressed;
    private float buttonTop = 440f;

    ItemsPageView(Context context, PanelRootView.FinderOpener opener) {
        super(context);
        this.opener = opener;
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

    @Override
    public void applyState(LiveState newState) {
        state = newState;
        byte[] counts = counts();
        long nowMs = SystemClock.uptimeMillis();
        if (counts != null) {
            held = false;
            holdFromMs = nowMs;
            if (counts != listed) {
                listed = counts;
                build();
            }
        } else if (listed != null && state.status == LiveState.STATUS_LIVE
            && (state.loading || nowMs - holdFromMs < HOLD_MS)) {
            // A loading screen takes the counts away for its length and two polls more.
            held = true;
            if (state.loading) {
                holdFromMs = nowMs;
            }
        } else {
            held = false;
            if (listed != null) {
                listed = null;
                build();
            }
        }
        String now = state.valueState(FinderTarget.ITEM_COUNT) + ":" + state.value(FinderTarget.ITEM_COUNT)
            + (state.loading ? "L" : "") + state.status + ":" + state.auto.itemKinds + ":" + state.auto.itemTotal
            + ":" + System.identityHashCode(listed) + (held ? "H" : "");
        if (!now.equals(shown)) {
            shown = now;
            invalidate();
        }
    }

    /** The confirmed counts, or null: then only totals may be shown. */
    private byte[] counts() {
        byte[] counts = state.status == LiveState.STATUS_LIVE ? state.auto.itemCounts : null;
        return counts != null && counts.length == ItemTable.COUNT ? counts : null;
    }

    // ------------------------------------------------------------ the list

    private static String plural(int n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }

    private void build() {
        rows.clear();
        contentHeight = 0f;
        if (listed == null) {
            return;         // the scroll position is kept; the next list bounds it
        }
        // One list of the occupied save slots, in slot order. No names or categories are
        // shipped, so every slot is shown by its number.
        float y = 0f;
        int kinds = 0, held = 0;
        for (int i = 0; i < ItemTable.COUNT; i++) {
            if (listed[i] > 0) {
                kinds++;
                held += listed[i];
            }
        }
        if (kinds > 0) {
            Row head = new Row();
            head.heading = true;
            head.group = GROUP;
            head.name = "ITEMS";
            head.note = plural(kinds, "kind", "kinds") + " / " + held + " held";
            head.top = y;
            rows.add(head);
            y += HEAD_H + 2f;
            int column = 0;
            for (int i = 0; i < ItemTable.COUNT; i++) {
                if (listed[i] <= 0) {
                    continue;
                }
                Row row = new Row();
                row.group = GROUP;
                row.name = ItemTable.name(i);
                row.quantity = Integer.toString(listed[i]);
                row.left = SIDE + column * (ITEM_W + GAP_X);
                row.top = y;
                rows.add(row);
                if (column == 1) {
                    y += ITEM_H + GAP_Y;
                }
                column ^= 1;
            }
            if (column == 1) {
                y += ITEM_H + GAP_Y;
            }
            y += 18f - GAP_Y;
        }
        contentHeight = rows.isEmpty() ? 0f : y + 56f;
        scroll = Math.max(0f, Math.min(scroll, maxScroll()));
    }

    private float maxScroll() {
        return Math.max(0f, contentHeight - PAGE_H);
    }

    private static int color(char group) {
        return Theme.G_ITEM;
    }

    private static void glyph(Canvas c, char group, float x, float y, float size, int color) {
        PanelGlyphs.bag(c, x, y, size, color);
    }

    // ------------------------------------------------------------ touch

    private boolean found() {
        return state.valueState(FinderTarget.ITEM_COUNT) == LiveState.VALUE_OK
            && state.value(FinderTarget.ITEM_COUNT) != LiveState.NO_VALUE;
    }

    private boolean onButton(float x, float y) {
        float l = (Theme.CONTENT_W - BTN_W) / 2f;
        return x >= l - 16f && x <= l + BTN_W + 16f && y >= buttonTop - 8f && y <= buttonTop + BTN_H + 8f;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float s = getWidth() / Theme.CONTENT_W;
        if (s <= 0f) {
            return false;
        }
        return listed != null ? listTouch(event, s) : buttonTouch(event, s);
    }

    private boolean listTouch(MotionEvent event, float s) {
        if (velocity == null) {
            velocity = VelocityTracker.obtain();
        }
        velocity.addMovement(event);
        float y = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scroller.forceFinished(true);
                scrolling = false;
                downY = lastY = y;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!scrolling && Math.abs(y - downY) > touchSlop) {
                    scrolling = true;
                    lastY = y;
                }
                if (scrolling) {
                    scroll = Math.max(0f, Math.min(maxScroll(), scroll - (y - lastY) / s));
                    lastY = y;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (scrolling) {
                    velocity.computeCurrentVelocity(1000, maxFling);
                    float v = velocity.getYVelocity();
                    if (Math.abs(v) > minFling && maxScroll() > 0f) {
                        scroller.fling(0, Math.round(scroll * s), 0, Math.round(-v), 0, 0, 0,
                            Math.round(maxScroll() * s));
                        postInvalidateOnAnimation();
                    }
                }
                scrolling = false;
                velocity.recycle();
                velocity = null;
                return true;
            default:
                scrolling = false;
                if (velocity != null) {
                    velocity.recycle();
                    velocity = null;
                }
                return true;
        }
    }

    @Override
    public void computeScroll() {
        if (listed != null && scroller.computeScrollOffset()) {
            float s = getWidth() / Theme.CONTENT_W;
            if (s > 0f) {
                scroll = Math.max(0f, Math.min(maxScroll(), scroller.getCurrY() / s));
            }
            postInvalidateOnAnimation();
        }
    }

    private boolean buttonTouch(MotionEvent event, float s) {
        boolean on = onButton(event.getX() / s, event.getY() / s);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = on;
                invalidate();
                return on;
            case MotionEvent.ACTION_MOVE:
                if (pressed && !on) {
                    pressed = false;
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                boolean fire = pressed && on;
                pressed = false;
                invalidate();
                if (fire && opener != null) {
                    opener.openFinder(FinderTarget.ITEM_COUNT);
                }
                return true;
            default:
                pressed = false;
                invalidate();
                return true;
        }
    }

    // ------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas c) {
        Theme t = theme;
        if (t == null || getWidth() == 0) {
            return;
        }
        float s = getWidth() / Theme.CONTENT_W;
        c.save();
        c.scale(s, s);
        if (listed == null) {
            drawFallback(c, t);
        } else if (rows.isEmpty()) {
            drawEmpty(c, t);
        } else {
            drawList(c, t);
        }
        c.restore();
    }

    private void drawList(Canvas c, Theme t) {
        c.save();
        c.clipRect(0f, 0f, Theme.CONTENT_W, PAGE_H);
        boolean dim = state.loading || held;
        for (int r = 0; r < rows.size(); r++) {
            Row row = rows.get(r);
            float top = row.top - scroll;
            if (top > PAGE_H || top + ITEM_H < 0f) {
                continue;
            }
            int g = color(row.group);
            if (row.heading) {
                drawHeading(c, t, row, top, g);
            } else {
                drawItem(c, t, row, top, g, dim);
            }
        }
        float more = maxScroll() - scroll;
        if (more > 1f) {
            c.drawRect(0f, PAGE_H - 70f, LIST_W, PAGE_H, PanelGlyphs.fill(
                PanelGlyphs.vertical(PAGE_H - 70f, PAGE_H, t.bg0 & 0x00FFFFFF, t.bg0)));
        }
        if (maxScroll() > 0f) {
            final float trackTop = 8f, trackH = PAGE_H - 16f, x = Theme.CONTENT_W - 10f;
            PanelGlyphs.roundRect(c, x, trackTop, x + 10f, trackTop + trackH, 5f, PanelGlyphs.fill(t.panel2));
            float thumb = Math.max(80f, trackH * PAGE_H / contentHeight);
            float at = trackTop + (trackH - thumb) * (scroll / maxScroll());
            PanelGlyphs.roundRect(c, x, at, x + 10f, at + thumb, 5f, PanelGlyphs.fill(t.accent2));
        }
        c.restore();
    }

    private void drawHeading(Canvas c, Theme t, Row row, float top, int g) {
        final float tagTop = top + 10f, tagH = 50f, cy = top + HEAD_H / 2f;
        Paint p = PanelGlyphs.text(Theme.heavy(), 34f, 0xFF140A04, 0.06f);
        float tw = p.measureText(row.name);
        float l = 10f, w = 18f + 36f + 10f + tw + 26f;
        c.drawPath(PanelGlyphs.para(l, tagTop, l + w, tagTop + tagH, Theme.SKEW), PanelGlyphs.fill(g));
        glyph(c, row.group, l + 18f, cy - 18f, 36f, 0xFF140A04);
        p = PanelGlyphs.text(Theme.heavy(), 34f, 0xFF140A04, 0.06f);
        PanelGlyphs.drawText(c, row.name, l + 18f + 36f + 10f, cy, p);
        p = PanelGlyphs.text(Theme.regular(), 30f, t.muted, 0f);
        p.setTextAlign(Paint.Align.RIGHT);
        float nw = p.measureText(row.note);
        PanelGlyphs.drawText(c, row.note, LIST_W - 8f, cy, p);
        float ruleL = l + w + 18f, ruleR = LIST_W - 8f - nw - 18f;
        if (ruleR > ruleL + 20f) {
            c.drawRect(ruleL, cy - 1.5f, ruleR, cy + 1.5f, PanelGlyphs.fill(
                PanelGlyphs.horizontal(ruleL, ruleR, PanelGlyphs.alpha(g, 0.8f), g & 0x00FFFFFF)));
        }
    }

    private void drawItem(Canvas c, Theme t, Row row, float top, int g, boolean dim) {
        final float l = row.left, w = ITEM_W, h = ITEM_H, cy = top + h / 2f;
        Path shape = PanelGlyphs.para(l, top, l + w, top + h, Theme.SKEW_ITEM);
        c.drawPath(shape, PanelGlyphs.fill(PanelGlyphs.horizontal(l, l + w, t.panel2, t.panel)));
        c.drawPath(PanelGlyphs.para(l, top, l + 10f, top + h, Theme.SKEW_ITEM), PanelGlyphs.fill(g));
        glyph(c, row.group, l + 28f, top + 24f, 64f, g);
        int ink = dim ? PanelGlyphs.alpha(t.ink, 0.6f) : t.ink;
        float right = l + w - 30f, used;
        if (row.quantity != null) {
            Paint p = PanelGlyphs.text(Theme.heavy(), 56f, ink, 0f);
            p.setTextAlign(Paint.Align.RIGHT);
            float cw = p.measureText(row.quantity);
            PanelGlyphs.drawText(c, row.quantity, right, cy, p);
            p = PanelGlyphs.text(Theme.regular(), 30f, t.muted, 0f);
            p.setTextAlign(Paint.Align.RIGHT);
            PanelGlyphs.drawText(c, "x", right - cw - 6f, cy + 6f, p);
            used = cw + 6f + p.measureText("x");
        } else {
            Paint p = PanelGlyphs.text(Theme.heavy(), 44f, ink, 0f);
            p.setTextAlign(Paint.Align.RIGHT);
            used = p.measureText(row.note);
            PanelGlyphs.drawText(c, row.note, right, cy, p);
        }
        Paint p = PanelGlyphs.text(Theme.regular(), Theme.design(Theme.T_BODY), t.ink, 0f);
        float room = w - 110f - 30f - used - 18f;
        PanelGlyphs.fit(p, row.name, room, 30f);
        PanelGlyphs.drawText(c, PanelGlyphs.ellipsize(p, row.name, room), l + 110f, cy, p);
    }

    private void drawEmpty(Canvas c, Theme t) {
        final float cx = Theme.CONTENT_W / 2f;
        PanelGlyphs.bag(c, cx - 80f, 150f, 160f, t.muted);
        Paint p = PanelGlyphs.text(Theme.heavy(), 56f, t.ink, 0.02f);
        p.setTextAlign(Paint.Align.CENTER);
        PanelGlyphs.drawText(c, "No items held", cx, 366f, p);
        p = PanelGlyphs.text(Theme.regular(), Theme.design(Theme.T_BODY), t.muted, 0f);
        p.setTextAlign(Paint.Align.CENTER);
        PanelGlyphs.drawText(c, "Read from the save data", cx, 428f, p);
    }

    /** Item table not confirmed: totals only, and the Finder. */
    private void drawFallback(Canvas c, Theme t) {
        final float cx = Theme.CONTENT_W / 2f;
        boolean found = found();
        float y = found ? 20f : 70f;

        PanelGlyphs.bag(c, cx - 80f, y, 160f, t.muted);
        y += 160f + 56f;
        Paint p = PanelGlyphs.text(Theme.heavy(), 56f, t.ink, 0.02f);
        p.setTextAlign(Paint.Align.CENTER);
        // The item table of the save data is read by itself: how many, but here not which.
        boolean counted = state.status == LiveState.STATUS_LIVE &&
            state.auto.itemKinds != LiveState.NO_VALUE && state.auto.itemTotal != LiveState.NO_VALUE;
        String headline = counted
            ? "Items: " + LiveState.formatNumber(state.auto.itemKinds)
                + (state.auto.itemKinds == 1 ? " kind owned" : " kinds owned")
            : found ? "Item list not found yet" : "Items not found yet";
        PanelGlyphs.drawText(c, headline, cx, y, p);
        y += 62f;
        p = PanelGlyphs.text(Theme.regular(), Theme.design(Theme.T_BODY), t.muted, 0f);
        p.setTextAlign(Paint.Align.CENTER);
        PanelGlyphs.drawText(c, counted ? "The item list could not be confirmed for this game data"
            : found ? "One item count found with the Finder"
            : "Use the Finder to locate an item count", cx, y, p);
        y += found ? 44f : 72f;

        if (found) {
            // one row in the item list's style
            final float w = 620f, h = 112f, l = cx - w / 2f;
            Path row = PanelGlyphs.para(l, y, l + w, y + h, Theme.SKEW_ITEM);
            c.drawPath(row, PanelGlyphs.fill(PanelGlyphs.horizontal(l, l + w, t.panel2, t.panel)));
            c.drawPath(PanelGlyphs.para(l, y, l + 10f, y + h, Theme.SKEW_ITEM), PanelGlyphs.fill(t.accent));
            PanelGlyphs.bag(c, l + 28f, y + 24f, 64f, t.accent);
            String count = LiveState.formatNumber(state.value(FinderTarget.ITEM_COUNT));
            p = PanelGlyphs.text(Theme.heavy(), 56f, state.loading ? PanelGlyphs.alpha(t.ink, 0.6f) : t.ink, 0f);
            p.setTextAlign(Paint.Align.RIGHT);
            float cw = p.measureText(count);
            PanelGlyphs.drawText(c, count, l + w - 30f, y + h / 2f, p);
            p = PanelGlyphs.text(Theme.regular(), 30f, t.muted, 0f);
            p.setTextAlign(Paint.Align.RIGHT);
            PanelGlyphs.drawText(c, "x", l + w - 36f - cw, y + h / 2f + 6f, p);
            p = PanelGlyphs.text(Theme.regular(), Theme.design(Theme.T_BODY), t.ink, 0f);
            String name = PanelGlyphs.ellipsize(p, "Item (found with the Finder)", w - 110f - 70f - cw);
            PanelGlyphs.drawText(c, name, l + 110f, y + h / 2f, p);
            y += h + 36f;
        }

        // OPEN FINDER
        buttonTop = y;
        final float l = cx - BTN_W / 2f;
        Path button = PanelGlyphs.para(l, y, l + BTN_W, y + BTN_H, Theme.SKEW);
        Paint fill = PanelGlyphs.fill(PanelGlyphs.vertical(y, y + BTN_H,
            pressed ? t.accent2 : t.accent, t.accent2));
        fill.setShadowLayer(24f, 0f, 0f, PanelGlyphs.alpha(t.accent2, 0.7f));
        c.drawPath(button, fill);
        fill.clearShadowLayer();
        c.save();
        c.clipRect(l - 30f, y, l + BTN_W + 30f, y + 10f);
        c.drawPath(button, PanelGlyphs.fill(t.ink));
        c.restore();
        p = PanelGlyphs.text(Theme.heavy(), 46f, t.onAccent, 0.08f);
        float tw = p.measureText("OPEN FINDER");
        float x = cx - (52f + 16f + tw) / 2f;
        PanelGlyphs.magnifier(c, x, y + BTN_H / 2f - 22f, 52f, t.onAccent);
        p = PanelGlyphs.text(Theme.heavy(), 46f, t.onAccent, 0.08f);
        PanelGlyphs.drawText(c, "OPEN FINDER", x + 68f, y + BTN_H / 2f + 4f, p);
    }
}
