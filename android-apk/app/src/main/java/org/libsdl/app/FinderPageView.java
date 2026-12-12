package org.libsdl.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.view.MotionEvent;

/**
 * FINDER page: the list of things to find on the left; on the right a large keypad to
 * enter the value shown in the game, or the last few candidates to pick from. This view
 * only sends requests to {@link FinderEngine}; it never reads game memory itself.
 */
final class FinderPageView extends GuardedView implements PanelPage {
    private static final FinderTarget[] TARGETS = FinderTarget.values();

    // geometry in design pixels (content area 1168 x 740); every touch target is 150 high
    private static final float LIST_W = 400f, ROW_H = 150f, PAGE_H = 740f;
    private static final float RX = 416f, RIGHT = 1168f, ROW_A_H = 92f;
    private static final float KEY_X = 420f, KEY_Y = 104f, KEY_W = 178f, KEY_H = 150f, KEY_GAP = 12f;
    private static final float ROW_C_Y = 590f, ROW_C_H = 150f, MAIN_W = 428f, SIDE_W = 150f;
    private static final float CARD_W = 242f, CARD_H = 150f, CARD_GAP = 12f;
    private static final float DRAG_SLOP = 18f;
    private static final int KEY_COLS = 4, KEY_ROWS = 3, CARD_COLS = 3, CARD_ROWS = 3;

    private static final int NONE = -1, KEY_CLR = 10, KEY_BACK = 11,
        BTN_MAIN = 20, BTN_NEW = 21, BTN_RESET = 22, CARD_0 = 30, LIST = 100;
    private static final int MAX_DIGITS = 9;
    private static final String SWITCH_MESSAGE = "Tap again to switch (this search will be lost)";

    /** List text: "SONIC" / "WEREHOG" above the name where the label starts with it. */
    private static final String[] HEAD = new String[TARGETS.length];
    private static final String[] NAME = new String[TARGETS.length];
    static {
        for (int i = 0; i < TARGETS.length; i++) {
            String label = TARGETS[i].label;
            if (label.startsWith("Sonic ") && label.length() > 6) {
                HEAD[i] = "SONIC";
                NAME[i] = label.substring(6);
            } else if (label.startsWith("Werehog ") && label.length() > 8) {
                HEAD[i] = "WEREHOG";
                NAME[i] = label.substring(8);
            } else {
                NAME[i] = label;
            }
        }
    }

    private Theme theme;
    private LiveState state = LiveState.WAITING;
    private FinderEngine engine;
    private FinderEngine.Status status;
    private FinderTarget pending;

    private String entry = "";
    private String localMessage;
    private String shownList = "";
    private final String[] valueText = new String[TARGETS.length];
    private boolean forceKeypad, savePending, confirmReset;
    private FinderTarget confirmTarget;
    private float scroll;

    private int pressed = NONE;
    private int activeId = -1;
    private boolean dragging;
    private float downY, downScroll;

    // the status line is rebuilt only when what it is made of changed
    private String line;
    private FinderEngine.Status lineStatus;
    private String lineLocal;
    private FinderTarget lineConfirm;
    private int linePercent = -2;

    private final Runnable clearConfirm = new Runnable() {
        @Override
        public void run() {
            confirmReset = false;
            invalidate();
        }
    };

    private final Runnable clearSwitch = new Runnable() {
        @Override
        public void run() {
            confirmTarget = null;
            invalidate();
        }
    };

    FinderPageView(Context context) {
        super(context);
        setFocusable(false);
    }

    // ------------------------------------------------------------ wiring

    /** null = live data not running. */
    void bind(FinderEngine newEngine) {
        if (engine == newEngine) {
            return;
        }
        engine = newEngine;
        status = null;
        entry = "";
        localMessage = null;
        forceKeypad = false;
        savePending = false;
        resetConfirm();
        if (engine != null && pending != null) {
            FinderTarget target = pending;
            pending = null;
            engine.select(target);
        }
        invalidate();
    }

    /** never null */
    void applyFinder(FinderEngine.Status newStatus) {
        if (newStatus == null) {
            return;
        }
        FinderEngine.Status old = status;
        status = newStatus;
        if (old == null || old.target != newStatus.target) {
            entry = "";
            forceKeypad = false;
            localMessage = null;
            resetConfirm();
            if (newStatus.target != null) {
                reveal(newStatus.target.ordinal());
            }
        } else if (old.round != newStatus.round) {
            entry = "";
            forceKeypad = false;
        }
        if (savePending && newStatus.candidates.length == 0) {
            savePending = false;
            // Only when the engine really stored it: a refused save must not read "Saved".
            if (newStatus.saved && newStatus.phase == FinderEngine.PHASE_IDLE) {
                localMessage = "Saved";
            }
        }
        invalidate();
    }

    /** From a "not found yet" tile. */
    void preselect(FinderTarget target) {
        if (target == null) {
            return;
        }
        reveal(target.ordinal());
        if (engine == null) {
            pending = target;
        } else if (status == null || status.target != target) {
            engine.select(target);
        }
        invalidate();
    }

    @Override
    public void applyTheme(Theme theme) {
        this.theme = theme;
        invalidate();
    }

    @Override
    public void applyState(LiveState newState) {
        state = newState;
        StringBuilder sb = new StringBuilder(96);
        for (FinderTarget target : TARGETS) {
            int vs = state.valueState(target);
            sb.append(vs);
            if (vs == LiveState.VALUE_OK) {
                sb.append(':').append(state.value(target));
            }
            sb.append('|');
        }
        String now = sb.toString();
        if (!now.equals(shownList)) {
            shownList = now;
            for (int i = 0; i < TARGETS.length; i++) {
                valueText[i] = valueLine(TARGETS[i]);
            }
            invalidate();
        }
    }

    /** Second line of a list row: the live value, or why there is none. null = nothing saved. */
    private String valueLine(FinderTarget target) {
        switch (state.valueState(target)) {
            case LiveState.VALUE_NOT_FOUND:
                return null;
            case LiveState.VALUE_OK: {
                long value = state.value(target);
                return value == LiveState.NO_VALUE ? "saved" : LiveState.formatNumber(value);
            }
            case LiveState.VALUE_STALE:
                return "find again";
            case LiveState.VALUE_UNRESOLVED:
                return "not loaded now";
            default:
                return "check the value";
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        resetConfirm();
        super.onDetachedFromWindow();
    }

    private void resetConfirm() {
        removeCallbacks(clearConfirm);
        removeCallbacks(clearSwitch);
        confirmReset = false;
        confirmTarget = null;
    }

    // ------------------------------------------------------------ state helpers

    private FinderTarget target() {
        return status == null ? null : status.target;
    }

    private boolean busy() {
        return status != null && (status.phase == FinderEngine.PHASE_SCANNING
            || status.phase == FinderEngine.PHASE_NARROWING);
    }

    private int candidateCount() {
        return status == null || status.candidates == null ? 0
            : Math.min(status.candidates.length, FinderEngine.MAX_LISTED);
    }

    private boolean candidateMode() {
        return engine != null && candidateCount() > 0 && !forceKeypad && !busy();
    }

    private float maxScroll() {
        return Math.max(0f, TARGETS.length * ROW_H - PAGE_H);
    }

    private void reveal(int row) {
        float top = row * ROW_H, bottom = top + ROW_H;
        if (top < scroll) {
            scroll = top;
        } else if (bottom > scroll + PAGE_H) {
            scroll = bottom - PAGE_H;
        }
        scroll = Math.max(0f, Math.min(scroll, maxScroll()));
    }

    private int percent() {
        FinderEngine.Status st = status;
        if (st == null || !busy() || st.progress < 0f) {
            return -1;
        }
        return Math.round(Math.min(1f, st.progress) * 100f);
    }

    private String statusLine() {
        int percent = percent();
        if (line != null && lineStatus == status && lineLocal == localMessage
                && lineConfirm == confirmTarget && linePercent == percent) {
            return line;
        }
        lineStatus = status;
        lineLocal = localMessage;
        lineConfirm = confirmTarget;
        linePercent = percent;
        line = buildStatusLine(percent);
        return line;
    }

    private String buildStatusLine(int percent) {
        FinderEngine.Status st = status;
        if (st == null || st.target == null) {
            return "Pick what to find from the list";
        }
        if (confirmTarget != null) {
            return SWITCH_MESSAGE;
        }
        if (busy()) {
            return percent >= 0 ? "Searching " + percent + " %" : "Searching" + PanelGlyphs.ELLIPSIS;
        }
        if (localMessage != null) {
            return localMessage;
        }
        boolean hasMessage = st.message != null && st.message.length() > 0;
        boolean counted = st.phase == FinderEngine.PHASE_RESULTS && st.count > 0;
        // A message alone only when there is no match count to show with it.
        if (hasMessage && !counted) {
            return st.message;
        }
        String hint = st.round == 0 ? "Enter the value shown in the game, then SCAN"
            : "Change it in the game, enter the new value, SCAN";
        if (st.skipped16) {
            hint += " (8/16-bit skipped)";
        } else if (st.skipped8) {
            hint += " (8-bit skipped)";
        }
        if (st.quickOnly) {
            hint += " (quick search)";
        }
        if (st.swapCapped) {
            hint += " (idle memory skipped)";
        }
        if (counted) {
            String text = LiveState.formatNumber(st.count) + (st.count == 1 ? " match. " : " matches. ") + hint;
            // "(quick search)" above already says what the quick-search message says.
            return hasMessage && !st.quickOnly ? st.message + ". " + text : text;
        }
        return hint;
    }

    private static String typeName(int type) {
        switch (type) {
            case FinderEngine.TYPE_U8: return "u8";
            case FinderEngine.TYPE_U16: return "u16";
            case FinderEngine.TYPE_U32: return "u32";
            case FinderEngine.TYPE_F32: return "float";
            default: return "?";
        }
    }

    // ------------------------------------------------------------ touch

    private static int keyId(int row, int col) {
        if (col < 3) {
            return row * 3 + col + 1;
        }
        return row == 0 ? KEY_BACK : row == 1 ? KEY_CLR : 0;
    }

    private static boolean isKey(int id) {
        return (id >= 0 && id <= 9) || id == KEY_CLR || id == KEY_BACK;
    }

    private int hitRight(float x, float y) {
        if (y >= ROW_C_Y - 6f) {
            if (x < RX + MAIN_W + 6f) return BTN_MAIN;
            if (x < RX + MAIN_W + 12f + SIDE_W + 6f) return BTN_NEW;
            return BTN_RESET;
        }
        if (y < KEY_Y - 6f) {
            return NONE;
        }
        if (candidateMode()) {
            int col = (int) ((x - RX + CARD_GAP / 2f) / (CARD_W + CARD_GAP));
            int row = (int) ((y - KEY_Y + CARD_GAP / 2f) / (CARD_H + CARD_GAP));
            if (col < 0 || col >= CARD_COLS || row < 0 || row >= CARD_ROWS) {
                return NONE;
            }
            int index = row * CARD_COLS + col;
            return index < candidateCount() ? CARD_0 + index : NONE;
        }
        int col = (int) ((x - KEY_X + KEY_GAP / 2f) / (KEY_W + KEY_GAP));
        int row = (int) ((y - KEY_Y + KEY_GAP / 2f) / (KEY_H + KEY_GAP));
        if (col < 0 || col >= KEY_COLS || row < 0 || row >= KEY_ROWS) {
            return NONE;
        }
        return keyId(row, col);
    }

    /** A finger went down: it becomes the one that is followed. */
    private void press(MotionEvent event, int index, float s) {
        float x = event.getX(index) / s, y = event.getY(index) / s;
        activeId = event.getPointerId(index);
        dragging = false;
        if (x < LIST_W + 8f) {
            pressed = LIST;
            downY = y;
            downScroll = scroll;
        } else {
            pressed = engine == null ? NONE : hitRight(x, y);
        }
    }

    /** The followed finger was lifted at x, y. */
    private void release(float x, float y) {
        if (pressed == LIST) {
            if (!dragging && x < LIST_W + 8f) {
                int row = (int) ((y + scroll) / ROW_H);
                if (row >= 0 && row < TARGETS.length) {
                    pickTarget(TARGETS[row]);
                }
            }
        } else if (pressed != NONE && hitRight(x, y) == pressed) {
            act(pressed);
        }
        pressed = NONE;
        activeId = -1;
        dragging = false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float s = getWidth() / Theme.CONTENT_W;
        if (s <= 0f) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                press(event, 0, s);
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN: {
                // Two thumbs: the second one lands before the first lifts. A key held by the
                // first thumb counts as typed; then the new finger is the one followed.
                if (pressed == LIST) {
                    return true;        // the list keeps its finger
                }
                if (isKey(pressed)) {
                    act(pressed);
                }
                press(event, event.getActionIndex(), s);
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                int index = event.findPointerIndex(activeId);
                if (index < 0) {
                    return true;
                }
                float x = event.getX(index) / s, y = event.getY(index) / s;
                if (pressed == LIST) {
                    if (!dragging && Math.abs(y - downY) > DRAG_SLOP) {
                        dragging = true;
                    }
                    if (dragging) {
                        float next = Math.max(0f, Math.min(downScroll - (y - downY), maxScroll()));
                        if (next != scroll) {
                            scroll = next;
                            invalidate();
                        }
                    }
                } else if (pressed != NONE && hitRight(x, y) != pressed) {
                    pressed = NONE;
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                int index = event.getActionIndex();
                if (event.getPointerId(index) == activeId) {
                    release(event.getX(index) / s, event.getY(index) / s);
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                int index = event.findPointerIndex(activeId);
                if (index >= 0) {
                    release(event.getX(index) / s, event.getY(index) / s);
                }
                pressed = NONE;
                activeId = -1;
                dragging = false;
                invalidate();
                return true;
            }
            default:
                pressed = NONE;
                activeId = -1;
                dragging = false;
                invalidate();
                return true;
        }
    }

    private void pickTarget(FinderTarget target) {
        if (engine == null) {
            pending = target;
            return;
        }
        if (target() == target) {
            if (confirmTarget != null) {
                removeCallbacks(clearSwitch);
                confirmTarget = null;
            }
            return;
        }
        // A search in progress or already narrowed is only dropped on a second tap.
        boolean hasSearch = status != null && status.target != null && (busy() || status.round > 0);
        if (hasSearch && confirmTarget != target) {
            confirmTarget = target;
            removeCallbacks(clearSwitch);
            postDelayed(clearSwitch, 3000L);
            return;
        }
        removeCallbacks(clearSwitch);
        confirmTarget = null;
        engine.select(target);
    }

    private void act(int id) {
        if (engine == null) {
            return;
        }
        if (confirmTarget != null) {
            removeCallbacks(clearSwitch);
            confirmTarget = null;
        }
        FinderTarget target = target();
        if (id >= 0 && id <= 9) {
            if (busy() || target == null) {
                return;
            }
            localMessage = null;
            if (entry.equals("0")) {
                entry = "";
            }
            if (entry.length() < MAX_DIGITS) {
                entry += (char) ('0' + id);
            }
            return;
        }
        switch (id) {
            case KEY_CLR:
                entry = "";
                break;
            case KEY_BACK:
                if (entry.length() > 0) {
                    entry = entry.substring(0, entry.length() - 1);
                }
                break;
            case BTN_MAIN:
                if (busy()) {
                    engine.cancel();
                } else if (candidateMode()) {
                    forceKeypad = true;        // KEYPAD: narrow further
                } else if (entry.length() == 0) {
                    if (forceKeypad && candidateCount() > 0) {
                        forceKeypad = false;   // MATCHES: back to the candidate cards
                    }
                } else if (target != null) {
                    long value;
                    try {
                        value = Long.parseLong(entry);
                    } catch (NumberFormatException exception) {
                        entry = "";
                        break;
                    }
                    localMessage = null;
                    engine.scan(value);
                }
                break;
            case BTN_NEW:
                if (target != null) {
                    entry = "";
                    forceKeypad = false;
                    localMessage = null;
                    engine.newSearch();
                }
                break;
            case BTN_RESET:
                if (target == null) {
                    break;
                }
                if (!confirmReset) {
                    confirmReset = true;
                    removeCallbacks(clearConfirm);
                    postDelayed(clearConfirm, 3000L);
                } else {
                    resetConfirm();
                    entry = "";
                    forceKeypad = false;
                    localMessage = null;
                    engine.reset(target);
                }
                break;
            default:
                if (id >= CARD_0 && id < CARD_0 + FinderEngine.MAX_LISTED && candidateMode()
                        && id - CARD_0 < candidateCount()) {
                    savePending = true;
                    engine.save(id - CARD_0);
                }
                break;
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
        drawList(c, t);
        if (engine == null) {
            drawRowA(c, t, null, "Live data unavailable", false);
            c.saveLayerAlpha(RX - 20f, KEY_Y - 6f, RIGHT + 20f, PAGE_H + 6f, 80);
            drawKeys(c, t);
            drawRowC(c, t);
            c.restore();
        } else if (candidateMode()) {
            drawRowA(c, t, null, confirmTarget != null ? SWITCH_MESSAGE
                : "Tap the one that matches the game", false);
            drawCards(c, t);
            drawRowC(c, t);
        } else {
            boolean off = busy() || target() == null;
            drawRowA(c, t, entry, statusLine(), true);
            if (off) {
                c.saveLayerAlpha(RX - 20f, KEY_Y - 6f, RIGHT + 20f, ROW_C_Y - 6f, 90);
            }
            drawKeys(c, t);
            if (off) {
                c.restore();
            }
            drawRowC(c, t);
        }
        c.restore();
        if (busy()) {
            postInvalidateDelayed(80L);
        }
    }

    private void drawList(Canvas c, Theme t) {
        FinderTarget selected = target();
        if (selected == null && engine == null) {
            selected = pending;
        }
        final float l = 14f, r = 370f, rt = 4f, rb = ROW_H - 4f, cy = ROW_H / 2f;
        final float textLeft = l + 30f, textWidth = r - 22f - textLeft;
        c.save();
        c.clipRect(0f, 0f, LIST_W + 4f, PAGE_H);
        for (int i = 0; i < TARGETS.length; i++) {
            float top = i * ROW_H - scroll;
            if (top > PAGE_H || top + ROW_H < 0f) {
                continue;
            }
            FinderTarget target = TARGETS[i];
            boolean sel = target == selected;
            // Drawn at the origin, so the gradients are the same objects for every row.
            c.save();
            c.translate(0f, top);
            Path row = PanelGlyphs.para(l, rt, r, rb, Theme.SKEW_ITEM);
            if (sel) {
                c.drawPath(row, PanelGlyphs.fill(PanelGlyphs.vertical(rt, rb, t.accent, t.accent2)));
            } else {
                c.drawPath(row, PanelGlyphs.fill(PanelGlyphs.horizontal(l, r, t.panel2, t.panel)));
            }
            if (target == confirmTarget) {
                c.drawPath(row, PanelGlyphs.stroke(t.accent, 4f));
            }
            c.drawPath(PanelGlyphs.para(l, rt, l + 10f, rb, Theme.SKEW_ITEM),
                PanelGlyphs.fill(sel ? t.ink : t.line));

            String head = HEAD[i], value = valueText[i];
            int lines = 1 + (head != null ? 1 : 0) + (value != null ? 1 : 0);
            float y = cy - (lines - 1) * 20f;
            if (head != null) {
                Paint p = PanelGlyphs.text(Theme.bold(), 30f, sel ? t.onAccent : t.muted, 0.1f);
                PanelGlyphs.drawText(c, head, textLeft, y, p);
                y += 40f;
            }
            Paint p = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_BODY), sel ? t.onAccent : t.ink, 0f);
            PanelGlyphs.fit(p, NAME[i], textWidth, 30f);
            PanelGlyphs.drawText(c, PanelGlyphs.ellipsize(p, NAME[i], textWidth), textLeft, y, p);
            if (value != null) {
                y += 40f;
                c.drawCircle(textLeft + 9f, y, 9f, PanelGlyphs.fill(sel ? t.onAccent : t.accent));
                boolean number = state.valueState(target) == LiveState.VALUE_OK
                    && state.value(target) != LiveState.NO_VALUE;
                p = number ? PanelGlyphs.text(Theme.heavy(), 36f, sel ? t.onAccent : t.ink, 0f)
                    : PanelGlyphs.text(Theme.regular(), 30f, sel ? t.onAccent : t.muted, 0f);
                PanelGlyphs.drawText(c, PanelGlyphs.ellipsize(p, value, textWidth - 30f), textLeft + 30f, y, p);
            }
            c.restore();
        }
        c.restore();

        // scroll thumb, as on the ITEMS page's list
        float max = maxScroll();
        if (max > 0f) {
            final float trackTop = 8f, trackH = PAGE_H - 16f, x = LIST_W - 12f;
            PanelGlyphs.roundRect(c, x, trackTop, x + 10f, trackTop + trackH, 5f, PanelGlyphs.fill(t.panel2));
            float h = Math.max(90f, trackH * PAGE_H / (TARGETS.length * ROW_H));
            float y = trackTop + (trackH - h) * scroll / max;
            PanelGlyphs.roundRect(c, x, y, x + 10f, y + h, 5f, PanelGlyphs.fill(t.accent2));
        }
    }

    /** Row A: the typed value (when withEntry) and one status line; the progress bar at its foot. */
    private void drawRowA(Canvas c, Theme t, String typed, String line, boolean withEntry) {
        PanelGlyphs.box(c, RX, 0f, RIGHT, ROW_A_H, 18f, PanelGlyphs.vertical(0f, ROW_A_H, t.panel2, t.panel), t.line);
        final float cy = ROW_A_H / 2f - 2f;
        float x = RX + 26f;
        if (withEntry) {
            boolean empty = typed == null || typed.length() == 0;
            String text = empty ? PanelGlyphs.DASH : typed;
            Paint p = PanelGlyphs.text(Theme.heavy(), Theme.design(Theme.T_TILE_NUM), empty ? t.muted : t.ink, 0.02f);
            float w = PanelGlyphs.fit(p, text, 290f, 44f);
            PanelGlyphs.drawText(c, text, x, cy, p);
            x += Math.max(w, 70f) + 28f;
            c.drawRect(x - 15f, 18f, x - 13f, ROW_A_H - 24f, PanelGlyphs.fill(t.line));
        }
        boolean strong = localMessage != null || confirmTarget != null
            || (status != null && status.message != null) || !withEntry;
        Paint p = PanelGlyphs.text(Theme.regular(), withEntry ? 30f : 34f,
            engine == null ? t.muted : strong ? t.ink : t.muted, 0f);
        PanelGlyphs.drawWrapped(c, line, x, cy, RIGHT - 22f - x, 34f, p);

        if (engine != null && busy()) {
            final float l = RX + 14f, r = RIGHT - 14f, top = ROW_A_H - 12f, bottom = ROW_A_H - 4f;
            PanelGlyphs.roundRect(c, l, top, r, bottom, 4f, PanelGlyphs.fill(t.panel));
            float progress = status.progress;
            if (progress >= 0f) {
                float w = (r - l) * Math.min(1f, progress);
                if (w > 2f) {
                    PanelGlyphs.roundRect(c, l, top, l + w, bottom, 4f,
                        PanelGlyphs.fill(PanelGlyphs.horizontal(l, r, t.accent2, t.accent)));
                }
            } else {
                // amount unknown: a block that travels
                float span = r - l, block = span * 0.28f;
                float phase = (SystemClock.uptimeMillis() % 1400L) / 1400f;
                float bl = l - block + (span + block) * phase;
                PanelGlyphs.roundRect(c, Math.max(l, bl), top, Math.min(r, bl + block), bottom, 4f,
                    PanelGlyphs.fill(t.accent));
            }
        }
    }

    private void keyShape(Canvas c, Theme t, float l, float top, float r, float bottom, boolean down, boolean primary) {
        Path path = PanelGlyphs.para(l + 6f, top, r - 6f, bottom, Theme.SKEW_ITEM);
        if (primary || down) {
            Paint fill = PanelGlyphs.fill(PanelGlyphs.vertical(top, bottom,
                down && primary ? t.accent2 : t.accent, t.accent2));
            if (primary) {
                fill.setShadowLayer(20f, 0f, 0f, PanelGlyphs.alpha(t.accent2, 0.7f));
            }
            c.drawPath(path, fill);
            fill.clearShadowLayer();
        } else {
            c.drawPath(path, PanelGlyphs.fill(PanelGlyphs.vertical(top, bottom, t.panel2, t.panel)));
        }
        c.save();
        c.clipRect(l - 20f, top, r + 20f, top + 8f);
        c.drawPath(path, PanelGlyphs.fill(primary || down ? t.ink : t.line));
        c.restore();
        c.drawPath(path, PanelGlyphs.stroke(primary || down ? t.accent : t.line, 2f));
    }

    private void drawKeys(Canvas c, Theme t) {
        for (int row = 0; row < KEY_ROWS; row++) {
            for (int col = 0; col < KEY_COLS; col++) {
                int id = keyId(row, col);
                float l = KEY_X + col * (KEY_W + KEY_GAP), top = KEY_Y + row * (KEY_H + KEY_GAP);
                boolean down = pressed == id;
                keyShape(c, t, l, top, l + KEY_W, top + KEY_H, down, false);
                int color = down ? t.onAccent : t.ink;
                float cx = l + KEY_W / 2f, cy = top + KEY_H / 2f + 3f;
                if (id == KEY_BACK) {
                    PanelGlyphs.backspace(c, cx - 32f, cy - 32f, 64f, color);
                } else if (id == KEY_CLR) {
                    Paint p = PanelGlyphs.text(Theme.heavy(), 44f, down ? t.onAccent : t.muted, 0.08f);
                    p.setTextAlign(Paint.Align.CENTER);
                    PanelGlyphs.drawText(c, "CLR", cx, cy, p);
                } else {
                    Paint p = PanelGlyphs.text(Theme.heavy(), Theme.design(Theme.T_KEY), color, 0f);
                    p.setTextAlign(Paint.Align.CENTER);
                    PanelGlyphs.drawText(c, DIGITS[id], cx, cy, p);
                }
            }
        }
    }

    private static final String[] DIGITS = {"0", "1", "2", "3", "4", "5", "6", "7", "8", "9"};

    private void drawRowC(Canvas c, Theme t) {
        final float top = ROW_C_Y, bottom = ROW_C_Y + ROW_C_H, cy = top + ROW_C_H / 2f + 3f;
        boolean hasTarget = engine != null && target() != null;
        boolean cards = candidateMode();

        // main button: SCAN / CANCEL / KEYPAD / MATCHES
        String main = "SCAN";
        boolean mainOn = hasTarget && entry.length() > 0;
        if (engine != null && busy()) {
            main = "CANCEL";
            mainOn = true;
        } else if (cards) {
            main = "KEYPAD";
            mainOn = true;
        } else if (engine != null && forceKeypad && candidateCount() > 0 && entry.length() == 0) {
            main = "MATCHES";
            mainOn = true;
        }
        float l = RX, r = RX + MAIN_W;
        boolean down = pressed == BTN_MAIN;
        if (mainOn) {
            keyShape(c, t, l, top, r, bottom, down, true);
        } else {
            keyShape(c, t, l, top, r, bottom, false, false);
        }
        Paint p = PanelGlyphs.text(Theme.heavy(), Theme.design(Theme.T_TAB), mainOn ? t.onAccent : t.muted, 0.08f);
        p.setTextAlign(Paint.Align.CENTER);
        PanelGlyphs.drawText(c, main, (l + r) / 2f, cy, p);

        // NEW
        l = r + 12f;
        r = l + SIDE_W;
        down = pressed == BTN_NEW;
        keyShape(c, t, l, top, r, bottom, down, false);
        p = PanelGlyphs.text(Theme.heavy(), 36f, down ? t.onAccent : hasTarget ? t.ink : t.muted, 0.06f);
        p.setTextAlign(Paint.Align.CENTER);
        PanelGlyphs.drawText(c, "NEW", (l + r) / 2f, cy, p);

        // RESET, asks once
        l = r + 12f;
        r = RIGHT;
        down = pressed == BTN_RESET;
        keyShape(c, t, l, top, r, bottom, down, false);
        if (confirmReset && !down) {
            c.drawPath(PanelGlyphs.para(l + 6f, top, r - 6f, bottom, Theme.SKEW_ITEM), PanelGlyphs.stroke(t.accent, 4f));
        }
        p = PanelGlyphs.text(Theme.heavy(), 36f,
            down ? t.onAccent : confirmReset ? t.accent : hasTarget ? t.ink : t.muted, 0.06f);
        p.setTextAlign(Paint.Align.CENTER);
        PanelGlyphs.drawText(c, confirmReset ? "SURE?" : "RESET", (l + r) / 2f, cy, p);
    }

    private void drawCards(Canvas c, Theme t) {
        FinderEngine.Candidate[] list = status.candidates;
        int n = candidateCount();
        for (int i = 0; i < n; i++) {
            FinderEngine.Candidate candidate = list[i];
            if (candidate == null) {
                continue;
            }
            float l = RX + (i % CARD_COLS) * (CARD_W + CARD_GAP), top = KEY_Y + (i / CARD_COLS) * (CARD_H + CARD_GAP);
            float r = l + CARD_W, bottom = top + CARD_H;
            boolean down = pressed == CARD_0 + i;
            Path path = PanelGlyphs.para(l + 8f, top, r - 8f, bottom, Theme.SKEW_ITEM);
            if (down) {
                c.drawPath(path, PanelGlyphs.fill(PanelGlyphs.vertical(top, bottom, t.accent, t.accent2)));
            } else {
                c.drawPath(path, PanelGlyphs.fill(PanelGlyphs.horizontal(l, r, t.panel2, t.panel)));
            }
            c.drawPath(path, PanelGlyphs.stroke(down ? t.accent : t.line, 2f));
            c.drawPath(PanelGlyphs.para(l + 8f, top, l + 18f, bottom, Theme.SKEW_ITEM),
                PanelGlyphs.fill(down ? t.ink : t.accent));

            // three lines: the live value, where it is, its width
            final float x = l + 40f, room = r - 28f - x;
            String live = candidate.live == null ? "?" : candidate.live;
            Paint p = PanelGlyphs.text(Theme.heavy(), Theme.design(Theme.T_STRIP_VAL), down ? t.onAccent : t.ink, 0f);
            PanelGlyphs.fit(p, live, room, 32f);
            PanelGlyphs.drawText(c, PanelGlyphs.ellipsize(p, live, room), x, top + 44f, p);
            String where = candidate.where == null ? "" : candidate.where;
            p = PanelGlyphs.text(Theme.regular(), 30f, down ? t.onAccent : t.ink, 0f);
            float ww = p.measureText(where);
            if (ww > room) {
                p.setTextScaleX(Math.max(0.72f, room / ww));
            }
            PanelGlyphs.drawText(c, PanelGlyphs.ellipsize(p, where, room), x - 8f, top + 92f, p);
            p = PanelGlyphs.text(Theme.bold(), 30f, down ? t.onAccent : t.accent, 0.06f);
            PanelGlyphs.drawText(c, typeName(candidate.type), x - 14f, top + 126f, p);
        }
    }
}
