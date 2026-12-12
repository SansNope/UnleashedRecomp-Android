package org.libsdl.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

/** One page of the panel's content area. */
interface PanelPage {
    void applyTheme(Theme theme);           // main thread; store and invalidate
    void applyState(LiveState state);       // main thread; never null
}

/**
 * A page that contains its own faults. Drawing and touch run on the game's main thread, where
 * an uncaught exception would end the game: after one the page stops drawing and stops
 * reacting, and says so in one calm line, until it is opened again (resetFault).
 */
abstract class GuardedView extends View {
    private boolean failed;
    private Paint notice;

    GuardedView(Context context) {
        super(context);
    }

    /** A page that is opened again gets a fresh start: one bad frame must not end it for good. */
    void resetFault() {
        if (failed) {
            failed = false;
            invalidate();
        }
    }

    @Override
    public void draw(Canvas c) {
        int count = c.save();
        if (!failed) {
            try {
                super.draw(c);
                c.restoreToCount(count);
                return;
            } catch (RuntimeException exception) {
                failed = true;
                Log.w("SecondScreen", "A panel page failed while drawing", exception);
            }
        }
        try {
            c.restoreToCount(count);
            if (notice == null) {
                notice = new Paint(Paint.ANTI_ALIAS_FLAG);
                notice.setColor(0xFFA0A0A0);
                notice.setTextAlign(Paint.Align.CENTER);
            }
            notice.setTextSize(Math.max(12f, getHeight() * 34f / Theme.CONTENT_H));
            c.drawText("This page is unavailable", getWidth() / 2f, getHeight() / 2f, notice);
        } catch (RuntimeException ignored) {
            // Nothing more to do for this frame.
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (failed) {
            return true;
        }
        try {
            return super.dispatchTouchEvent(event);
        } catch (RuntimeException exception) {
            failed = true;
            Log.w("SecondScreen", "A panel page failed on a touch", exception);
            invalidate();
            return true;
        }
    }
}

/**
 * The whole bottom-screen page: header plate, day/night badge, the content area with the
 * five pages, and the tab row. Draws header and tabs itself; the pages are child views.
 * Nothing here is focusable, so controller keys keep going to the game.
 */
final class PanelRootView extends ViewGroup implements LivePoller.Listener, LivePoller.PositionListener,
    FinderEngine.Listener {
    static final int TAB_MAP = PanelTabs.MAP, TAB_ITEMS = PanelTabs.ITEMS, TAB_STATS = PanelTabs.STATS,
        TAB_RECORDS = PanelTabs.RECORDS, TAB_FINDER = PanelTabs.FINDER;

    interface FinderOpener { void openFinder(FinderTarget target); }   // target may be null

    /** Opens the RECORDS page, with its "missing medals" filter switched on when asked. */
    interface RecordsOpener { void openRecords(boolean missingMedals); }

    /** Survives the window being recreated. */
    private static int sTab = TAB_STATS;
    /** The view that currently owns the Finder engine's listener. */
    private static PanelRootView sListenerOwner;

    private final StatsPageView statsPage;
    private final MapPageView mapPage;
    private final ItemsPageView itemsPage;
    private final FinderPageView finderPage;
    private final RecordsPageView recordsPage;
    private final View[] pages;

    private Theme theme;
    private LiveState state = LiveState.WAITING;
    private FinderEngine boundEngine;
    private Shader backdrop;
    private String shown = "";
    private int pressedTab = -1;
    /** Set by a fault in drawing or touch: only the background is drawn until the retry. */
    private boolean uiFailed;
    private int uiFailures;
    private static final int UI_RETRIES = 3;
    private static final long UI_RETRY_MS = 2000L;

    PanelRootView(Context context) {
        super(context);
        setWillNotDraw(false);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setClipChildren(false);
        setClipToPadding(false);
        setMotionEventSplittingEnabled(false);

        FinderOpener opener = new FinderOpener() {
            @Override
            public void openFinder(FinderTarget target) {
                if (target != null) {
                    finderPage.preselect(target);
                }
                showTab(TAB_FINDER);
            }
        };
        RecordsOpener recordsOpener = new RecordsOpener() {
            @Override
            public void openRecords(boolean missingMedals) {
                if (missingMedals) {
                    recordsPage.showMissing();
                }
                showTab(TAB_RECORDS);
            }
        };
        mapPage = new MapPageView(context);
        itemsPage = new ItemsPageView(context, opener);
        statsPage = new StatsPageView(context, opener, recordsOpener);
        recordsPage = new RecordsPageView(context);
        finderPage = new FinderPageView(context);
        pages = new View[] {mapPage, itemsPage, statsPage, recordsPage, finderPage};
        for (View page : pages) {
            page.setFocusable(false);
            page.setFocusableInTouchMode(false);
            addView(page);
        }
        theme = Theme.of(false, 0, 0);
        pushTheme();
        updatePages(false);
    }

    // ------------------------------------------------------------ tabs

    void showTab(int tab) {
        if (tab < TAB_MAP || tab > TAB_FINDER) {
            return;
        }
        boolean changed = tab != sTab;
        if (!changed && pages[tab] instanceof GuardedView) {
            ((GuardedView) pages[tab]).resetFault();    // tapping its own tab retries a failed page
        }
        sTab = tab;
        if (changed && tab == TAB_RECORDS) {
            recordsPage.opened();
        }
        updatePages(changed);
        invalidate();
    }

    int currentTab() {
        return sTab;
    }

    private boolean blocked() {
        return state.status == LiveState.STATUS_UNAVAILABLE || state.status == LiveState.STATUS_UNSUPPORTED;
    }

    private void updatePages(boolean animate) {
        boolean blocked = blocked() || uiFailed;
        for (int i = 0; i < pages.length; i++) {
            View page = pages[i];
            boolean show = !blocked && i == sTab;
            if (show && animate) {
                page.animate().cancel();
                page.setAlpha(0f);
                page.setTranslationX(40f * theme.scale);
                page.animate().alpha(1f).translationX(0f).setDuration(220L).start();
            }
            int visibility = show ? VISIBLE : INVISIBLE;
            if (page.getVisibility() != visibility) {
                if (show && page instanceof GuardedView) {
                    ((GuardedView) page).resetFault();
                }
                page.setVisibility(visibility);
            }
        }
        updateFastPosition();
    }

    /**
     * The player position is read ten times a second only while the MAP tab is really on
     * screen; on every other tab, and with the panel hidden, the worker reads four times a second.
     */
    private void updateFastPosition() {
        LivePoller.setFastPosition(isAttachedToWindow() && getWindowVisibility() == VISIBLE
            && sTab == TAB_MAP && !blocked() && !uiFailed);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateFastPosition();
    }

    @Override
    public void onPosition(PlayerLocator.Sample sample) {
        if (sample != null && !uiFailed) {
            mapPage.applyPosition(sample);
        }
    }

    // ------------------------------------------------------------ live data

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        LivePoller.addListener(this);
        LivePoller.addPositionListener(this);
        bindFinder();
        updateFastPosition();
    }

    @Override
    protected void onDetachedFromWindow() {
        LivePoller.removeListener(this);
        LivePoller.removePositionListener(this);
        LivePoller.setFastPosition(false);
        if (sListenerOwner == this) {
            if (boundEngine != null) {
                boundEngine.setListener(null);
            }
            sListenerOwner = null;
        }
        boundEngine = null;
        finderPage.bind(null);
        super.onDetachedFromWindow();
    }

    /** The engine does not exist before LivePoller.start(): this is retried on every state. */
    private void bindFinder() {
        if (!isAttachedToWindow()) {
            return;
        }
        FinderEngine engine = LivePoller.finder();
        if (engine == boundEngine && (engine == null || sListenerOwner == this)) {
            return;
        }
        boundEngine = engine;
        finderPage.bind(engine);
        if (engine != null) {
            sListenerOwner = this;
            engine.setListener(this);
        }
    }

    @Override
    public void onLiveState(LiveState newState) {
        if (newState == null) {
            return;
        }
        boolean wasBlocked = blocked();
        state = newState;
        if (theme.night != state.isNight()) {
            theme = Theme.of(state.isNight(), getWidth(), getHeight());
            backdrop = null;
            pushTheme();
            invalidate();
        }
        for (View page : pages) {
            ((PanelPage) page).applyState(state);
        }
        bindFinder();
        if (wasBlocked != blocked()) {
            updatePages(false);
        }
        LivePoller.addPositionListener(this);
        updateFastPosition();
        String now = describe();
        if (!now.equals(shown)) {
            shown = now;
            invalidate();
        }
    }

    @Override
    public void onFinderStatus(FinderEngine.Status status) {
        if (status != null) {
            finderPage.applyFinder(status);
        }
    }

    private void pushTheme() {
        for (View page : pages) {
            ((PanelPage) page).applyTheme(theme);
        }
    }

    /** What the header shows, as one string: a redraw happens only when it changes. */
    private String describe() {
        return state.status + "|" + headerTitle() + "|" + headerSub() + "|" + state.stage.accent + "|" + badge();
    }

    private String headerTitle() {
        if (state.status == LiveState.STATUS_WAITING) {
            return "WAITING FOR THE GAME";
        }
        String title = state.stage.title;
        return title == null || title.length() == 0 ? "NO STAGE" : title;
    }

    private String headerSub() {
        if (state.status == LiveState.STATUS_WAITING) {
            return "";
        }
        String sub = state.stage.subtitle;
        return sub == null ? "" : sub;
    }

    /** 1 night, 0 day, -1 not known (no live flag and no hint in the stage id). */
    private int badge() {
        if (state.night == LiveState.NIGHT_UNKNOWN && state.stage.nightHint < 0) {
            return -1;
        }
        return state.isNight() ? 1 : 0;
    }

    // ------------------------------------------------------------ layout

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(w, h);
        Theme t = Theme.of(false, w, h);
        int cw = MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(Theme.CONTENT_W * t.scale)), MeasureSpec.EXACTLY);
        int ch = MeasureSpec.makeMeasureSpec(Math.max(1, Math.round(Theme.CONTENT_H * t.scale)), MeasureSpec.EXACTLY);
        for (View page : pages) {
            page.measure(cw, ch);
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        Theme th = Theme.of(false, r - l, b - t);
        int left = Math.round(th.x(Theme.CONTENT_X)), top = Math.round(th.y(Theme.CONTENT_Y));
        for (View page : pages) {
            page.layout(left, top, left + page.getMeasuredWidth(), top + page.getMeasuredHeight());
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        theme = Theme.of(theme.night, w, h);
        pushTheme();
        invalidate();
    }

    // ------------------------------------------------------------ fault containment

    private void uiFailed(String where, RuntimeException exception) {
        if (uiFailed) {
            return;
        }
        uiFailed = true;
        uiFailures++;
        Log.w("SecondScreen", "The panel failed " + where, exception);
        post(new Runnable() {
            @Override
            public void run() {
                for (View page : pages) {
                    page.setVisibility(INVISIBLE);
                }
                invalidate();
            }
        });
        // One bad frame must not leave the panel dead for the whole session: try again a few
        // times, then stay on the plain background.
        if (uiFailures <= UI_RETRIES) {
            postDelayed(new Runnable() {
                @Override
                public void run() {
                    uiFailed = false;
                    pressedTab = -1;
                    backdrop = null;
                    updatePages(false);
                    invalidate();
                }
            }, UI_RETRY_MS);
        }
    }

    /** Header, tabs and pages are drawn in here; an exception must not reach the game. */
    @Override
    public void draw(Canvas c) {
        int count = c.save();
        if (!uiFailed) {
            try {
                super.draw(c);
                c.restoreToCount(count);
                return;
            } catch (RuntimeException exception) {
                uiFailed("while drawing", exception);
            }
        }
        try {
            c.restoreToCount(count);
            c.drawColor(theme.bg0);
        } catch (RuntimeException ignored) {
            // Nothing more to do for this frame.
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (uiFailed) {
            return true;        // touch still stays on the panel
        }
        try {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                // One line per tap: shows from a PC that touches arrive, where, and on which tab.
                Log.i("SecondScreen", "down " + Math.round(event.getX()) + "," + Math.round(event.getY()) +
                    " tab=" + tabAt(event.getX(), event.getY()) + " page=" + sTab +
                    " view=" + getWidth() + "x" + getHeight());
            }
            return super.dispatchTouchEvent(event);
        } catch (RuntimeException exception) {
            uiFailed("on a touch", exception);
            return true;
        }
    }

    // ------------------------------------------------------------ touch

    private int tabAt(float viewX, float viewY) {
        return PanelTabs.tabAt((viewX - theme.originX) / theme.scale, (viewY - theme.originY) / theme.scale);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressedTab = tabAt(event.getX(), event.getY());
                invalidate();
                break;
            case MotionEvent.ACTION_MOVE:
                if (pressedTab >= 0 && tabAt(event.getX(), event.getY()) != pressedTab) {
                    pressedTab = -1;
                    invalidate();
                }
                break;
            case MotionEvent.ACTION_UP:
                if (pressedTab >= 0) {
                    int tab = pressedTab;
                    pressedTab = -1;
                    showTab(tab);
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                pressedTab = -1;
                invalidate();
                break;
            default:
                break;
        }
        // Touch stays on the panel: nothing below it should react.
        return true;
    }

    // ------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas c) {
        Theme t = theme;
        c.drawColor(t.bg0);
        c.save();
        c.translate(t.originX, t.originY);
        c.scale(t.scale, t.scale);

        // backdrop: radial-gradient(900px 130px at 12% 0%, bg1, bg0)
        if (backdrop == null) {
            backdrop = new RadialGradient(0, 0, 900f, t.bg1, t.bg0, Shader.TileMode.CLAMP);
        }
        c.save();
        c.clipRect(0, 0, Theme.DESIGN_W, Theme.DESIGN_H);
        c.translate(Theme.DESIGN_W * 0.12f, 0);
        c.scale(1f, 130f / 900f);
        c.drawCircle(0, 0, 900f, PanelGlyphs.fill(backdrop));
        c.restore();

        drawPlate(c, t);
        drawBadge(c, t);
        drawStreak(c, t, 70, 128, 420);
        drawStreak(c, t, 760, 888, 400);
        if (blocked()) {
            String line = state.status == LiveState.STATUS_UNSUPPORTED
                ? "This engine version is not supported" : "Live data unavailable";
            Paint p = PanelGlyphs.text(Theme.regular(), 44f, t.muted, 0.02f);
            p.setTextAlign(Paint.Align.CENTER);
            PanelGlyphs.drawText(c, line, Theme.DESIGN_W / 2f, Theme.CONTENT_Y + Theme.CONTENT_H / 2f, p);
        }
        drawTabs(c, t);
        c.restore();
    }

    private void drawStreak(Canvas c, Theme t, float left, float top, float width) {
        Paint p = PanelGlyphs.fill(PanelGlyphs.horizontal(left, left + width, t.accent & 0x00FFFFFF,
            PanelGlyphs.alpha(t.accent, 0.7f)));
        c.drawRect(left, top, left + width, top + 3f, p);
    }

    private void drawPlate(Canvas c, Theme t) {
        final float top = 20f, bottom = 120f, cy = 70f;
        // plate: left -50, 860 wide, the last 10 px are the accent edge
        Path plate = PanelGlyphs.para(-50f, top, 800f, bottom, Theme.SKEW);
        c.drawPath(plate, PanelGlyphs.fill(new android.graphics.LinearGradient(-50f, 0, 800f, 0,
            new int[] {t.plateA, t.plateB, t.panel2}, new float[] {0f, 0.68f, 1f}, Shader.TileMode.CLAMP)));
        c.drawPath(PanelGlyphs.para(800f, top, 810f, bottom, Theme.SKEW), PanelGlyphs.fill(t.accent));
        c.drawPath(PanelGlyphs.para(824f, top, 838f, bottom, Theme.SKEW),
            PanelGlyphs.fill(PanelGlyphs.alpha(t.accent, 0.55f)));
        c.drawPath(PanelGlyphs.para(848f, top, 862f, bottom, Theme.SKEW),
            PanelGlyphs.fill(PanelGlyphs.alpha(t.accent, 0.25f)));

        // text: name, slash, subtitle; shrunk together until it fits
        final float x0 = 36f, avail = 734f;
        String name = headerTitle(), sub = headerSub();
        boolean hasSub = sub.length() > 0;
        float k = 1f, nameSize = 60f, subSize = 36f, wName = 0f, wSub = 0f;
        final float slashSpace = 24f + 8f + 22f;
        while (true) {
            nameSize = Theme.design(Theme.T_PLATE_NAME) * k;
            subSize = Math.max(30f, Theme.design(Theme.T_PLATE_SUB) * k);
            wName = PanelGlyphs.text(Theme.heavy(), nameSize, t.ink, 0.02f).measureText(name);
            wSub = hasSub ? PanelGlyphs.text(Theme.boldItalic(), subSize, t.ink, 0.03f).measureText(sub) : 0f;
            float total = wName + (hasSub ? slashSpace + wSub + 6f : 0f);
            if (total <= avail || k <= 0.6f) {
                break;
            }
            k = Math.round((k - 0.05f) * 100f) / 100f;
        }
        if (hasSub && wName + slashSpace + wSub + 6f > avail) {
            float room = avail - wName - slashSpace - 6f;
            if (room >= 90f) {
                sub = PanelGlyphs.ellipsize(PanelGlyphs.text(Theme.boldItalic(), subSize, t.ink, 0.03f), sub, room);
            } else {
                hasSub = false;
            }
        }
        Paint p = PanelGlyphs.text(Theme.heavy(), nameSize, t.ink, 0.02f);
        if (wName > avail) {
            name = PanelGlyphs.ellipsize(p, name, avail);
            wName = p.measureText(name);
        }
        PanelGlyphs.drawText(c, name, x0, cy, p);
        if (!hasSub) {
            return;
        }
        float x = x0 + wName + 24f;
        c.drawPath(PanelGlyphs.para(x, cy - 26f, x + 8f, cy + 26f, Theme.SKEW), PanelGlyphs.fill(t.accent));
        x += 8f + 22f;
        p = PanelGlyphs.text(Theme.boldItalic(), subSize, t.ink, 0.03f);
        String accent = state.stage.accent;
        int at = accent == null || accent.length() == 0 ? -1 : sub.indexOf(accent);
        if (at < 0) {
            PanelGlyphs.drawText(c, sub, x, cy + 2f, p);
            return;
        }
        String before = sub.substring(0, at), after = sub.substring(at + accent.length());
        if (before.length() > 0) {
            PanelGlyphs.drawText(c, before, x, cy + 2f, p);
            x += p.measureText(before);
        }
        p.setColor(t.accent);
        PanelGlyphs.drawText(c, accent, x, cy + 2f, p);
        x += p.measureText(accent);
        if (after.length() > 0) {
            p.setColor(t.ink);
            PanelGlyphs.drawText(c, after, x, cy + 2f, p);
        }
    }

    private void drawBadge(Canvas c, Theme t) {
        final float l = 906f, r = 1196f, top = 20f, bottom = 120f, cy = 68f;
        Path path = PanelGlyphs.para(l, top, r, bottom, Theme.SKEW);
        c.drawPath(path, PanelGlyphs.fill(t.panel));
        c.save();
        c.clipRect(l - 20f, bottom - 6f, r + 20f, bottom);
        c.drawPath(path, PanelGlyphs.fill(t.accent));
        c.restore();
        c.drawPath(path, PanelGlyphs.stroke(t.line, 2f));

        int badge = badge();
        float cx = (l + r) / 2f;
        Paint p = PanelGlyphs.text(Theme.heavy(), Theme.design(Theme.T_BADGE), t.ink, 0.06f);
        if (badge < 0) {
            p.setColor(t.muted);
            p.setTextAlign(Paint.Align.CENTER);
            PanelGlyphs.drawText(c, PanelGlyphs.DASH, cx, cy, p);
            return;
        }
        String word = badge == 1 ? "NIGHT" : "DAY";
        float w = p.measureText(word), total = 56f + 14f + w;
        float x = cx - total / 2f;
        if (badge == 1) {
            PanelGlyphs.moon(c, x, cy - 28f, 56f);
        } else {
            PanelGlyphs.sun(c, x, cy - 28f, 56f);
        }
        p = PanelGlyphs.text(Theme.heavy(), Theme.design(Theme.T_BADGE), t.ink, 0.06f);
        PanelGlyphs.drawText(c, word, x + 70f, cy, p);
    }

    private void drawTabs(Canvas c, Theme t) {
        PanelTabs.draw(c, t, sTab, pressedTab);
    }
}
