package org.libsdl.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;

/**
 * STATS page: medal, lives and experience tiles, the Sonic and Werehog level panels and the
 * current-stage strip. Values appear by themselves (AutoValues); one the panel cannot read is a
 * single dim dash, never a made-up number, and tapping it opens the Finder for it.
 *
 * Each medal tile says how many medals are missing for the next medal level, and in
 * a stage the level panels shrink to make room for the rows of the game's result screen and
 * the score needed for each rank (StageScore). A total is printed only as a projection, and
 * only while every row that counts was read; the game itself keeps no running total.
 */
final class StatsPageView extends GuardedView implements PanelPage {
    private static final FinderTarget[] LEVELS = {
        FinderTarget.SONIC_SPEED, FinderTarget.SONIC_RING_ENERGY, FinderTarget.WEREHOG_COMBAT,
        FinderTarget.WEREHOG_STRENGTH, FinderTarget.WEREHOG_LIFE, FinderTarget.WEREHOG_UNLEASH,
        FinderTarget.WEREHOG_SHIELD};
    private static final String[] LEVEL_NAMES = {
        "Speed", "Ring Energy", "Combat", "Strength", "Life", "Unleash", "Shield"};
    // In the order of the game's status menu; the same order holds for the levels read from
    // the save data.

    private static final float PANEL_TOP = 172f;
    private static final float STRIP_TOP = 578f, STRIP_BOTTOM = 700f, HINT_Y = 721f;
    /** The stage block: result rows 468..566, rank targets 572..740. */
    private static final float BLOCK_TOP = 468f, BLOCK_BOTTOM = 740f, BAR_L = 28f, BAR_R = 1140f,
        BAR_TOP = 622f, BAR_BOTTOM = 674f, SEGMENT = (BAR_R - BAR_L) / 5f;
    private static final int[] DAY_ROWS = {StageScore.TIME, StageScore.RING, StageScore.SPEED,
        StageScore.ENEMY, StageScore.TRICK};
    private static final int[] NIGHT_ROWS = {StageScore.TIME, StageScore.RING, StageScore.ENEMY,
        StageScore.COMBO, StageScore.CRUSH};
    private static final String[] ROW_CAPTIONS = {"TIME BONUS", "RING BONUS", "SPEED BONUS", "ENEMY",
        "TRICK", "COMBO", "CRUSH"};
    private static final String[] RANK_LETTERS = {"D", "C", "B", "A", "S"};     // along the bar, left to right
    private static final int HIT_LEVEL0 = 4, HIT_SCORE = 11, HIT_RINGS = 12;

    /** Touch regions in design pixels: l, t, r, b. The last two follow the strip's layout. */
    private static final FinderTarget[] HIT_TARGETS = {
        FinderTarget.SUN_MEDALS, FinderTarget.MOON_MEDALS, FinderTarget.LIVES, FinderTarget.EXP,
        FinderTarget.SONIC_SPEED, FinderTarget.SONIC_RING_ENERGY, FinderTarget.WEREHOG_COMBAT,
        FinderTarget.WEREHOG_STRENGTH, FinderTarget.WEREHOG_LIFE, FinderTarget.WEREHOG_UNLEASH,
        FinderTarget.WEREHOG_SHIELD, FinderTarget.TOTAL_SCORE, FinderTarget.RINGS};
    private final float[][] hits = {
        {0, 0, 300, 156}, {316, 0, 616, 156}, {632, 0, 882, 156}, {898, 0, 1168, 156},
        {0, 246, 440, 404}, {0, 404, 440, 562},
        {456, 246, 1168, 351}, {456, 351, 812, 456}, {812, 351, 1168, 456},
        {456, 456, 812, 562}, {812, 456, 1168, 562},
        {0, 0, 0, 0}, {0, 0, 0, 0}};

    private final PanelRootView.FinderOpener opener;
    private final PanelRootView.RecordsOpener recordsOpener;
    private Theme theme;
    private LiveState state = LiveState.WAITING;
    private String shown = "";
    private int pressed = -1;

    // ---- the two layouts: town (as before) and stage (compact panels, the stage block)
    private boolean stageMode;
    private float panelBottom = 562f, rowsTop = 246f, headCy = 212f;

    // ---- the stage block's texts, made when the state changes, not while drawing
    private StageScore score = StageScore.NONE;
    private boolean scoreNight;
    private final String[] rowText = new String[StageScore.ROWS];
    private final String[] targetText = new String[5];      // D, C, B, A, S
    private String statusText = "", statusRank = "";
    private float fillX = BAR_L;
    private final String[] medalNeed = new String[2], medalRest = new String[2];
    private final float[] medalProgress = new float[2];

    StatsPageView(Context context, PanelRootView.FinderOpener opener, PanelRootView.RecordsOpener recordsOpener) {
        super(context);
        this.opener = opener;
        this.recordsOpener = recordsOpener;
        setFocusable(false);
    }

    /** Town layout: tiles 0..156, panels 172..562, strip 578..700. Stage layout: panels 172..452, block 468..740. */
    private void layout(boolean stage) {
        stageMode = stage;
        panelBottom = stage ? 452f : 562f;
        rowsTop = stage ? 236f : 246f;
        headCy = stage ? 204f : 212f;
        float sonic = (panelBottom - rowsTop) / 2f, were = (panelBottom - rowsTop) / 3f;
        set(4, 0f, rowsTop, 440f, rowsTop + sonic);
        set(5, 0f, rowsTop + sonic, 440f, panelBottom);
        set(6, 456f, rowsTop, 1168f, rowsTop + were);
        set(7, 456f, rowsTop + were, 812f, rowsTop + 2f * were);
        set(8, 812f, rowsTop + were, 1168f, rowsTop + 2f * were);
        set(9, 456f, rowsTop + 2f * were, 812f, panelBottom);
        set(10, 812f, rowsTop + 2f * were, 1168f, panelBottom);
        if (stage) {
            // The rows are too low for a thumb here: each panel is one target, which opens the
            // Finder for its first level that is not known.
            set(4, 0f, PANEL_TOP, 440f, panelBottom);
            set(6, 456f, PANEL_TOP, 1168f, panelBottom);
            set(5, 0f, 0f, 0f, 0f);
            for (int hit = 7; hit <= 10; hit++) {
                set(hit, 0f, 0f, 0f, 0f);
            }
            set(HIT_SCORE, 0f, 0f, 0f, 0f);
            set(HIT_RINGS, 0f, 0f, 0f, 0f);
        }
    }

    private void set(int hit, float l, float t, float r, float b) {
        float[] h = hits[hit];
        h[0] = l; h[1] = t; h[2] = r; h[3] = b;
    }

    @Override
    public void applyTheme(Theme theme) {
        this.theme = theme;
        invalidate();
    }

    @Override
    public void applyState(LiveState newState) {
        state = newState;
        String now = describe();
        if (!now.equals(shown)) {
            shown = now;
            boolean stage = state.status == LiveState.STATUS_LIVE && state.inStage();
            if (stage != stageMode) {
                pressed = -1;
                layout(stage);
            }
            prepare();
            invalidate();
        }
    }

    /** The texts and the bar's fill for the state just taken. */
    private void prepare() {
        for (int i = 0; i < 2; i++) {
            FinderTarget target = i == 0 ? FinderTarget.SUN_MEDALS : FinderTarget.MOON_MEDALS;
            medalNeed[i] = null;
            medalRest[i] = null;
            medalProgress[i] = 0f;
            if (!ok(target)) {
                continue;
            }
            long count = state.value(target);
            int need = LiveState.medalsToNextLevel(count);
            if (need > 0) {
                medalNeed[i] = Integer.toString(need);
                medalRest[i] = " to LV " + (LiveState.medalLevel(count) + 1);
                medalProgress[i] = LiveState.medalLevelProgress(count);
            } else if (need == 0) {
                medalRest[i] = "TOP LEVEL";
                medalProgress[i] = 1f;
            }
        }

        score = state.status == LiveState.STATUS_LIVE ? state.auto.score : StageScore.NONE;
        scoreNight = score == StageScore.NONE ? state.isNight() : score.night;
        for (int row = 0; row < StageScore.ROWS; row++) {
            switch (score.rowState(row)) {
                case StageScore.ROW_OK:
                case StageScore.ROW_SEEN:
                    rowText[row] = LiveState.formatNumber(score.rowValue(row));
                    break;
                case StageScore.ROW_OFF: rowText[row] = "not counted"; break;
                case StageScore.ROW_AT_GOAL: rowText[row] = "at the goal"; break;
                default: rowText[row] = PanelGlyphs.DASH; break;
            }
        }
        statusText = "";
        statusRank = "";
        fillX = BAR_L;
        if (score.state == StageScore.NO_TARGETS) {
            return;
        }
        for (int i = 0; i < 5; i++) {
            targetText[i] = LiveState.formatNumber(score.target(4 - i));
        }
        switch (score.state) {
            case StageScore.PROJECTED:
                statusText = "IF FINISHED NOW: " + LiveState.formatNumber(score.total);
                statusRank = "RANK " + StageScore.letter(score.rank);
                break;
            case StageScore.PROJECTED_NO_SPEED:
                // The speed bonus of this stage is fixed at the goal: it can only add to this.
                statusText = "IF FINISHED NOW: " + LiveState.formatNumber(score.total);
                statusRank = "+ SPEED";
                break;
            case StageScore.TARGETS:
                if (scoreNight && score.rowState(StageScore.RING) != StageScore.ROW_UNKNOWN
                    && score.rowState(StageScore.COMBO) != StageScore.ROW_UNKNOWN
                    && score.rowState(StageScore.CRUSH) != StageScore.ROW_UNKNOWN
                    && (score.rowState(StageScore.SPEED) == StageScore.ROW_UNKNOWN
                    || score.rowState(StageScore.TRICK) == StageScore.ROW_UNKNOWN)) {
                    // The Werehog's own rows were read; the stage's row mask also counts Sonic's.
                    statusText = "Sonic's rows also count: no projection";
                } else {
                    statusText = scoreNight ? "Werehog rows not read: no projection" : "A row is not read: no projection";
                }
                break;
            default:
                break;
        }
        if (score.total != StageScore.NO_VALUE) {
            // Five equal segments; inside one the fill is linear between its two targets.
            long below = 0;
            float x = BAR_R;
            for (int i = 0; i < 5; i++) {
                long target = score.target(4 - i);
                if (score.total < target) {
                    x = BAR_L + SEGMENT * (i + (score.total - below) / (float) (target - below));
                    break;
                }
                below = target;
            }
            fillX = Math.max(BAR_L, Math.min(BAR_R, x));
        }
    }

    /** Everything this page shows, as one string: a redraw happens only when it changes. */
    private String describe() {
        StringBuilder sb = new StringBuilder(200);
        sb.append(state.status).append(state.loading ? 'L' : '-').append(state.inStage() ? 'S' : '-');
        sb.append('|').append(state.stage.kind).append('|').append(state.stage.title);
        sb.append('|').append(state.stage.subtitle);
        sb.append('|').append(state.enemyScore).append('|').append(LiveState.formatTime(state.timeSeconds));
        for (FinderTarget target : HIT_TARGETS) {
            sb.append('|').append(state.valueState(target)).append(':').append(state.value(target));
        }
        for (long level : state.auto.levels) {
            sb.append('|').append(level);
        }
        sb.append('|').append(state.isNight() ? 'n' : 'd');
        state.auto.score.describe(sb);
        return sb.toString();
    }

    // ------------------------------------------------------------ values

    private boolean ok(FinderTarget target) {
        return state.status == LiveState.STATUS_LIVE &&
            state.valueState(target) == LiveState.VALUE_OK && state.value(target) != LiveState.NO_VALUE;
    }

    private String number(FinderTarget target) {
        return ok(target) ? LiveState.formatNumber(state.value(target)) : PanelGlyphs.DASH;
    }

    /** Level row i: the Finder's value, else the one read from the save data, else NO_VALUE. */
    private long level(int i) {
        if (ok(LEVELS[i])) {
            return state.value(LEVELS[i]);
        }
        return state.status == LiveState.STATUS_LIVE ? state.auto.levels[i] : LiveState.NO_VALUE;
    }

    private String levelName(int i) {
        return LEVEL_NAMES[i];
    }

    /** True when the tile or row of this touch region shows a value. */
    private boolean known(int hit) {
        if (stageMode && (hit == 4 || hit == 6)) {
            return firstUnknownLevel(hit) < 0;
        }
        if (hit >= HIT_LEVEL0 && hit < HIT_LEVEL0 + 7) {
            return level(hit - HIT_LEVEL0) != LiveState.NO_VALUE;
        }
        return ok(HIT_TARGETS[hit]);
    }

    /** Stage layout: the first level of a panel (hit 4 Sonic, hit 6 Werehog) that is not known, or -1. */
    private int firstUnknownLevel(int panelHit) {
        int from = panelHit == 4 ? 0 : 2, to = panelHit == 4 ? 2 : 7;
        for (int i = from; i < to; i++) {
            if (level(i) == LiveState.NO_VALUE) {
                return i;
            }
        }
        return -1;
    }

    private boolean anyUnknown() {
        for (int i = 0; i < HIT_TARGETS.length; i++) {
            if (!known(i)) {
                return true;
            }
        }
        return false;
    }

    /** Live numbers are dimmed while the game is loading. */
    private int live(int color) {
        return state.loading ? PanelGlyphs.alpha(color, 0.6f) : color;
    }

    /** The colour of the dash that stands for a value the panel cannot read. */
    private static int dim(int color) {
        return PanelGlyphs.alpha(color, 0.5f);
    }

    // ------------------------------------------------------------ touch

    private int hitAt(float x, float y) {
        for (int i = 0; i < hits.length; i++) {
            float[] h = hits[i];
            if (x >= h[0] && x < h[2] && y >= h[1] && y < h[3]) {
                return i;
            }
        }
        return -1;
    }

    private void press(int hit) {
        if (pressed != hit) {
            pressed = hit;
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float s = getWidth() / Theme.CONTENT_W;
        if (s <= 0f) {
            return false;
        }
        int hit = hitAt(event.getX() / s, event.getY() / s);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                // A value that is not read opens the Finder; a medal count that is read opens the
                // list of stages where medals are still missing.
                press(hit >= 0 && state.status == LiveState.STATUS_LIVE && (!known(hit) || hit <= 1) ? hit : -1);
                return pressed >= 0;
            case MotionEvent.ACTION_MOVE:
                if (hit != pressed) {
                    press(-1);
                }
                return true;
            case MotionEvent.ACTION_UP: {
                int fired = pressed >= 0 && hit == pressed ? pressed : -1;
                press(-1);
                if (fired >= 0 && fired <= 1 && known(fired)) {
                    if (recordsOpener != null) {
                        recordsOpener.openRecords(true);
                    }
                } else if (fired >= 0 && opener != null) {
                    FinderTarget target = HIT_TARGETS[fired];
                    if (stageMode && (fired == 4 || fired == 6)) {
                        int unknown = firstUnknownLevel(fired);
                        target = unknown >= 0 ? LEVELS[unknown] : null;
                    }
                    if (target != null) {
                        opener.openFinder(target);
                    }
                }
                return true;
            }
            default:
                press(-1);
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
        drawMedalTile(c, t, 0f, FinderTarget.SUN_MEDALS, "Sun Medals", true);
        drawMedalTile(c, t, 316f, FinderTarget.MOON_MEDALS, "Moon Medals", false);
        drawPlainTile(c, t, 632f, 250f, FinderTarget.LIVES, "LIVES", Theme.design(Theme.T_TILE_NUM));
        drawPlainTile(c, t, 898f, 270f, FinderTarget.EXP, "EXPERIENCE", Theme.design(Theme.T_EXP_NUM));
        drawSonic(c, t);
        drawWerehog(c, t);
        if (stageMode) {
            drawStageBlock(c, t);
        } else {
            drawStrip(c, t);
        }
        if (!stageMode && state.status == LiveState.STATUS_LIVE && anyUnknown()) {
            Paint p = PanelGlyphs.text(Theme.regular(), 30f, PanelGlyphs.alpha(t.muted, 0.85f), 0.02f);
            p.setTextAlign(Paint.Align.CENTER);
            PanelGlyphs.drawText(c, "Tap a value to find it", Theme.CONTENT_W / 2f, HINT_Y, p);
        }
        if (pressed >= 0 && pressed < hits.length) {
            // The pressed tile or row answers at once, before the Finder opens.
            float[] h = hits[pressed];
            PanelGlyphs.roundRect(c, h[0] + 3f, h[1] + 3f, h[2] - 3f, h[3] - 3f, 20f,
                PanelGlyphs.fill(PanelGlyphs.alpha(t.accent, 0.16f)));
            PanelGlyphs.roundRect(c, h[0] + 3f, h[1] + 3f, h[2] - 3f, h[3] - 3f, 20f,
                PanelGlyphs.stroke(t.accent, 4f));
        }
        c.restore();
    }

    private void tileBox(Canvas c, Theme t, float l, float w) {
        PanelGlyphs.box(c, l, 0f, l + w, 156f, 22f, PanelGlyphs.vertical(0f, 156f, t.panel2, t.panel), t.line);
    }

    private void drawMedalTile(Canvas c, Theme t, float l, FinderTarget target, String caption, boolean sun) {
        final float w = 300f;
        final int which = sun ? 0 : 1;
        tileBox(c, t, l, w);
        boolean ok = ok(target);
        Paint p = PanelGlyphs.text(Theme.regular(), Theme.design(Theme.T_CAP), t.muted, 0f);
        PanelGlyphs.drawText(c, caption, l + 20f, 33f, p);
        if (sun) {
            PanelGlyphs.sunMedal(c, l + 20f, 48f, 88f);
        } else {
            PanelGlyphs.moonMedal(c, l + 20f, 48f, 88f);
        }
        // The line along the bottom edge: how far this medal level is done. The tile's own
        // rounded box is drawn again inside a clip, so the line follows its corners.
        c.save();
        c.clipRect(l, 148f, l + w, 156f);
        PanelGlyphs.roundRect(c, l, 0f, l + w, 156f, 22f, PanelGlyphs.fill(t.line));
        if (ok && medalProgress[which] > 0f) {
            c.clipRect(l, 148f, l + w * medalProgress[which], 156f);
            PanelGlyphs.roundRect(c, l, 0f, l + w, 156f, 22f, PanelGlyphs.fill(live(t.accent)));
        }
        c.restore();
        if (ok) {
            // The pair the game's own HUD shows: the count, and the level it stands for.
            String levelText = "LV " + LiveState.medalLevel(state.value(target));
            p = PanelGlyphs.text(Theme.bold(), 30f, live(t.accent), 0.06f);
            p.setTextAlign(Paint.Align.RIGHT);
            PanelGlyphs.drawText(c, levelText, l + w - 20f, 33f, p);
            p = PanelGlyphs.text(Theme.heavy(), 64f, live(t.ink), 0f);
            String text = number(target);
            PanelGlyphs.fit(p, text, 156f, 30f);
            PanelGlyphs.drawText(c, text, l + 124f, 82f, p);
            // What is missing for the next medal level (the game's steps 15, 30, 45, 60, 80, 120).
            String need = medalNeed[which], rest = medalRest[which];
            float x = l + 124f;
            if (need != null) {
                p = PanelGlyphs.text(Theme.bold(), 30f, live(t.ink), 0f);
                PanelGlyphs.drawText(c, need, x, 126f, p);
                x += p.measureText(need);
            }
            if (rest != null) {
                p = PanelGlyphs.text(Theme.bold(), 30f, live(need == null ? t.accent : t.muted), 0f);
                PanelGlyphs.drawText(c, rest, x, 126f, p);
            }
        } else {
            p = PanelGlyphs.text(Theme.heavy(), 64f, dim(t.muted), 0f);
            PanelGlyphs.drawText(c, PanelGlyphs.DASH, l + 124f, 82f, p);
        }
    }

    private void drawPlainTile(Canvas c, Theme t, float l, float w, FinderTarget target, String caption, float size) {
        tileBox(c, t, l, w);
        boolean ok = ok(target);
        Paint p = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_CAP), t.accent, 0.1f);
        PanelGlyphs.fit(p, caption, w - 36f, 30f);
        PanelGlyphs.drawText(c, caption, l + 20f, 40f, p);
        if (ok) {
            p = PanelGlyphs.text(Theme.heavy(), size, live(t.ink), 0f);
            String text = number(target);
            PanelGlyphs.fit(p, text, w - 40f, 30f);
            PanelGlyphs.drawText(c, text, l + 20f, 98f, p);
        } else {
            p = PanelGlyphs.text(Theme.heavy(), size, dim(t.muted), 0f);
            PanelGlyphs.drawText(c, PanelGlyphs.DASH, l + 20f, 98f, p);
        }
    }

    private void sideBox(Canvas c, Theme t, float l, float w, boolean sonic) {
        final float top = PANEL_TOP, bottom = panelBottom;
        boolean current = sonic != t.night;
        Paint fill = PanelGlyphs.fill(PanelGlyphs.angled160(l, top, l + w, bottom,
            sonic ? Theme.SONIC_BG_A : Theme.WERE_BG_A, sonic ? Theme.SONIC_BG_B : Theme.WERE_BG_B));
        if (current) {
            fill.setShadowLayer(22f, 0f, 0f, PanelGlyphs.alpha(t.accent2, 0.75f));
        }
        PanelGlyphs.roundRect(c, l, top, l + w, bottom, 22f, fill);
        fill.clearShadowLayer();
        fill.setShader(null);
        int border = current ? t.accent : sonic ? Theme.SONIC_LINE : Theme.WERE_LINE;
        PanelGlyphs.roundRect(c, l + 1, top + 1, l + w - 1, bottom - 1, 21f, PanelGlyphs.stroke(border, 2f));

        // heading: glyph, name, and the time of day on the right
        final float cy = headCy;
        if (sonic) {
            PanelGlyphs.sun(c, l + 24f, cy - 22f, 44f);
        } else {
            PanelGlyphs.moon(c, l + 24f, cy - 22f, 44f);
        }
        Paint p = PanelGlyphs.text(Theme.heavy(), Theme.design(Theme.T_SIDE_TITLE),
            sonic ? Theme.SONIC_C1 : Theme.WERE_TITLE, 0.1f);
        PanelGlyphs.drawText(c, sonic ? "SONIC" : "WEREHOG", l + 80f, cy, p);
        p = PanelGlyphs.text(Theme.regular(), 30f, PanelGlyphs.alpha(sonic ? Theme.SONIC_C1 : Theme.WERE_TITLE, 0.8f), 0.2f);
        p.setTextAlign(Paint.Align.RIGHT);
        PanelGlyphs.drawText(c, sonic ? "DAY" : "NIGHT", l + w - 20f, cy, p);
        // a thin rule under the heading
        c.drawRect(l + 24f, rowsTop - 2f, l + w - 24f, rowsTop,
            PanelGlyphs.fill(PanelGlyphs.alpha(sonic ? Theme.SONIC_LINE : Theme.WERE_LINE, 0.8f)));
    }

    private void drawSonic(Canvas c, Theme t) {
        final float l = 0f, w = 440f, rowH = (panelBottom - rowsTop) / 2f;
        sideBox(c, t, l, w, true);
        for (int i = 0; i < 2; i++) {
            float cy = rowsTop + i * rowH + rowH / 2f;
            long value = level(i);
            boolean ok = value != LiveState.NO_VALUE;
            Paint p = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_BIG_NAME), Theme.SONIC_INK, 0f);
            String name = levelName(i);
            PanelGlyphs.fit(p, name, 230f, 30f);
            PanelGlyphs.drawText(c, name, l + 24f, cy, p);
            p = PanelGlyphs.text(Theme.heavy(), stageMode ? 72f : Theme.design(Theme.T_BIG_LEVEL),
                ok ? live(Theme.SONIC_C1) : dim(Theme.SONIC_INK), 0f);
            String text = ok ? LiveState.formatNumber(value) : PanelGlyphs.DASH;
            float right = l + w - 28f;
            float nw = PanelGlyphs.fit(p, text, 120f, 40f);
            p.setTextAlign(Paint.Align.RIGHT);
            PanelGlyphs.drawText(c, text, right, cy, p);
            if (ok) {
                p = PanelGlyphs.text(Theme.regular(), 30f, PanelGlyphs.alpha(Theme.SONIC_INK, 0.7f), 0.06f);
                p.setTextAlign(Paint.Align.RIGHT);
                PanelGlyphs.drawText(c, "LV", right - nw - 10f, cy + 8f, p);
            }
            if (i == 0) {
                c.drawRect(l + 24f, rowsTop + rowH - 1f, l + w - 24f, rowsTop + rowH + 1f,
                    PanelGlyphs.fill(PanelGlyphs.alpha(Theme.SONIC_LINE, 0.5f)));
            }
        }
    }

    private void drawWerehog(Canvas c, Theme t) {
        final float l = 456f, w = 712f, rowH = (panelBottom - rowsTop) / 3f;
        sideBox(c, t, l, w, false);
        werehogRow(c, 2, l + 24f, rowsTop, 664f, rowH);
        werehogRow(c, 3, l + 24f, rowsTop + rowH, 316f, rowH);
        werehogRow(c, 4, l + 24f + 348f, rowsTop + rowH, 316f, rowH);
        werehogRow(c, 5, l + 24f, rowsTop + 2f * rowH, 316f, rowH);
        werehogRow(c, 6, l + 24f + 348f, rowsTop + 2f * rowH, 316f, rowH);
        Paint rule = PanelGlyphs.fill(PanelGlyphs.alpha(Theme.WERE_LINE, 0.5f));
        c.drawRect(l + 24f, rowsTop + rowH - 1f, l + w - 24f, rowsTop + rowH + 1f, rule);
        c.drawRect(l + 24f, rowsTop + 2f * rowH - 1f, l + w - 24f, rowsTop + 2f * rowH + 1f, rule);
    }

    private void werehogRow(Canvas c, int index, float l, float top, float w, float h) {
        long value = level(index);
        boolean ok = value != LiveState.NO_VALUE;
        float cy = top + h / 2f;
        Paint p = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_ROW_NAME), Theme.WERE_INK, 0f);
        String name = levelName(index);
        PanelGlyphs.fit(p, name, w - 120f, 30f);
        PanelGlyphs.drawText(c, name, l, cy, p);
        p = PanelGlyphs.text(Theme.heavy(), Theme.design(Theme.T_ROW_LEVEL),
            ok ? live(Theme.WERE_C1) : dim(Theme.WERE_INK), 0f);
        String text = ok ? LiveState.formatNumber(value) : PanelGlyphs.DASH;
        PanelGlyphs.fit(p, text, 110f, 30f);
        p.setTextAlign(Paint.Align.RIGHT);
        PanelGlyphs.drawText(c, text, l + w - 4f, cy, p);
    }

    // ------------------------------------------------------------ the stage block

    /**
     * In a stage: the rows of the game's result screen as they stand now, and under them the
     * score needed for each rank. Nothing here is called "score" or "total": the game has no
     * running total, and what the bar fills with is the projection of StageScore.
     */
    private void drawStageBlock(Canvas c, Theme t) {
        final float top = BLOCK_TOP, bottom = BLOCK_BOTTOM;
        PanelGlyphs.box(c, 0f, top, 1168f, bottom, 22f, PanelGlyphs.vertical(top, bottom, t.panel2, t.panel), t.line);

        // ---- row A: the result rows of this form
        final int[] rows = scoreNight ? NIGHT_ROWS : DAY_ROWS;
        for (int i = 0; i < rows.length; i++) {
            int row = rows[i];
            float left = BAR_L + i * SEGMENT;
            if (i > 0) {
                c.drawRect(left - 1f, top + 16f, left + 1f, top + 84f, PanelGlyphs.fill(t.line));
                left += 16f;
            }
            float room = BAR_L + (i + 1) * SEGMENT - left - 12f;
            int rowState = score.rowState(row);
            boolean counted = rowState == StageScore.ROW_OK || rowState == StageScore.ROW_AT_GOAL;
            Paint p = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_CAP), counted ? t.accent : t.muted, 0.04f);
            PanelGlyphs.drawText(c, ROW_CAPTIONS[row], left, top + 26f, p);
            String text = rowText[row];
            if (text == null) {
                text = PanelGlyphs.DASH;
            }
            if (rowState == StageScore.ROW_OK || rowState == StageScore.ROW_SEEN) {
                p = PanelGlyphs.text(Theme.heavy(), 48f, live(rowState == StageScore.ROW_OK ? t.ink : t.muted), 0f);
                PanelGlyphs.fit(p, text, room, 30f);
            } else if (rowState == StageScore.ROW_OFF || rowState == StageScore.ROW_AT_GOAL) {
                p = PanelGlyphs.text(Theme.regular(), 32f, t.muted, 0f);
                PanelGlyphs.fit(p, text, room, 30f);
            } else {
                p = PanelGlyphs.text(Theme.heavy(), 48f, dim(t.muted), 0f);
            }
            PanelGlyphs.drawText(c, text, left, top + 70f, p);
        }

        // ---- row B: the rank targets
        c.drawRect(BAR_L, 570f, BAR_R, 572f, PanelGlyphs.fill(t.line));
        final int kind = score.state;
        boolean targets = kind != StageScore.NO_TARGETS;
        Paint p = PanelGlyphs.text(Theme.bold(), 30f, targets ? t.accent : t.muted, 0.1f);
        float captionW = p.measureText("SCORE NEEDED FOR EACH RANK");
        PanelGlyphs.drawText(c, "SCORE NEEDED FOR EACH RANK", BAR_L, 598f, p);
        if (!targets) {
            p = PanelGlyphs.text(Theme.regular(), 34f, t.muted, 0f);
            p.setTextAlign(Paint.Align.CENTER);
            // Said by cause: only a block that was read, with a first target of 0, has no targets.
            String none = state.loading ? "Loading"
                : score == StageScore.NONE ? "Rank targets not read yet"
                : score.target(0) == 0 ? "No rank targets in this place" : "Rank targets not readable";
            PanelGlyphs.drawText(c, none, Theme.CONTENT_W / 2f, 660f, p);
            return;
        }

        // status, right aligned: the projection (never a "score"), then the rank it would give
        float right = BAR_R;
        if (statusRank.length() > 0) {
            p = PanelGlyphs.text(Theme.heavy(), 34f, live(t.accent), 0.04f);
            p.setTextAlign(Paint.Align.RIGHT);
            float w = p.measureText(statusRank);
            PanelGlyphs.drawText(c, statusRank, right, 598f, p);
            right -= w + 22f;
        }
        if (statusText.length() > 0) {
            boolean projected = score.total != StageScore.NO_VALUE;
            p = PanelGlyphs.text(projected ? Theme.bold() : Theme.regular(), 30f,
                projected ? live(t.ink) : t.muted, projected ? 0.04f : 0f);
            float room = right - (BAR_L + captionW + 30f);
            String text = PanelGlyphs.ellipsize(p, statusText, room);
            p.setTextAlign(Paint.Align.RIGHT);
            PanelGlyphs.drawText(c, text, right, 598f, p);
        }

        if (kind == StageScore.TARGET_LIST) {
            // The game holds these five out of order: shown as they are, with no bar and no rank.
            for (int i = 0; i < 5; i++) {
                float cx = BAR_L + SEGMENT * (i + 0.5f);
                p = PanelGlyphs.text(Theme.heavy(), 40f, t.muted, 0f);
                p.setTextAlign(Paint.Align.CENTER);
                PanelGlyphs.drawText(c, RANK_LETTERS[i], cx, 648f, p);
                p = PanelGlyphs.text(Theme.regular(), 30f, t.ink, 0f);
                p.setTextAlign(Paint.Align.CENTER);
                PanelGlyphs.drawText(c, targetText[i], cx, 704f, p);
            }
            return;
        }

        // the bar: five equal slanted segments, D C B A S
        final float cy = (BAR_TOP + BAR_BOTTOM) / 2f, half = (BAR_BOTTOM - BAR_TOP) / 2f;
        boolean filled = fillX > BAR_L + 0.5f;
        c.save();
        c.translate(0f, cy);
        c.skew(Theme.SKEW_BAR, 0f);
        for (int i = 0; i < 5; i++) {
            float l = BAR_L + i * SEGMENT;
            PanelGlyphs.roundRect(c, l, -half, l + SEGMENT - 4f, half, 4f, PanelGlyphs.fill(t.panel));
            PanelGlyphs.roundRect(c, l + 1f, -half + 1f, l + SEGMENT - 5f, half - 1f, 3f, PanelGlyphs.stroke(t.line, 2f));
        }
        if (filled) {
            c.clipRect(BAR_L - 2f, -half, fillX, half);
            Paint fill = PanelGlyphs.fill(PanelGlyphs.horizontal(BAR_L, BAR_R, t.accent2, t.accent));
            for (int i = 0; i < 5 && BAR_L + i * SEGMENT < fillX; i++) {
                float l = BAR_L + i * SEGMENT;
                PanelGlyphs.roundRect(c, l, -half, l + SEGMENT - 4f, half, 4f, fill);
            }
            fill.setShader(null);
        }
        c.restore();
        // letters: muted over the empty track, drawn again in the dark ink where the fill is
        for (int pass = 0; pass < (filled ? 2 : 1); pass++) {
            c.save();
            if (pass == 1) {
                c.clipRect(0f, BAR_TOP, fillX, BAR_BOTTOM);
            }
            for (int i = 0; i < 5; i++) {
                p = PanelGlyphs.text(Theme.heavy(), 40f, pass == 1 ? t.onAccent : t.muted, 0f);
                p.setTextAlign(Paint.Align.RIGHT);
                PanelGlyphs.drawText(c, RANK_LETTERS[i], BAR_L + (i + 1) * SEGMENT - 18f, cy, p);
            }
            c.restore();
        }
        // the exact number under every tick
        boolean projected = score.total != StageScore.NO_VALUE;
        for (int i = 0; i < 5; i++) {
            boolean reached = projected && score.total >= score.target(4 - i);
            p = PanelGlyphs.text(Theme.regular(), 30f, !projected || reached ? t.ink : t.muted, 0f);
            float x = BAR_L + (i + 1) * SEGMENT;
            if (i == 4) {
                p.setTextAlign(Paint.Align.RIGHT);
                x = BAR_R;
            } else {
                p.setTextAlign(Paint.Align.CENTER);
            }
            PanelGlyphs.drawText(c, targetText[i], x, 704f, p);
        }
    }

    /** Right-aligned column of the strip: caption above, value below. Returns its left edge. */
    private float column(Canvas c, Theme t, float right, String caption, String value, float minWidth,
                         boolean has, boolean active) {
        final float capSize = Theme.design(Theme.T_CAP), valSize = Theme.design(Theme.T_STRIP_VAL);
        int capColor = active ? t.accent : t.muted;
        Paint cap = PanelGlyphs.text(Theme.bold(), capSize, capColor, 0.14f);
        float w = Math.max(minWidth, cap.measureText(caption));
        Paint val = PanelGlyphs.text(Theme.heavy(), valSize, has ? live(t.ink) : dim(t.muted), 0f);
        w = Math.max(w, val.measureText(value) + 6f);
        float left = right - w;
        PanelGlyphs.drawText(c, value, left, STRIP_TOP + 79f, val);
        cap = PanelGlyphs.text(Theme.bold(), capSize, capColor, 0.14f);
        PanelGlyphs.drawText(c, caption, left, STRIP_TOP + 31f, cap);
        return left;
    }

    private float separator(Canvas c, Theme t, float x) {
        final float gap = 18f;
        x -= gap;
        c.drawRect(x - 2f, STRIP_TOP + 26f, x, STRIP_TOP + 96f, PanelGlyphs.fill(t.line));
        return x - 2f - gap;
    }

    private void drawStrip(Canvas c, Theme t) {
        final float top = STRIP_TOP, bottom = STRIP_BOTTOM;
        PanelGlyphs.box(c, 0f, top, 1168f, bottom, 22f, PanelGlyphs.vertical(top, bottom, t.panel2, t.panel), t.line);
        // What is known is shown, nothing is guessed: an id the name table does not know is
        // shown raw with the numbers that were read. In a town the strip names the town and
        // shows the ring total, the one number the game's own screen shows there.
        final int kind = state.stage.kind;
        final boolean liveNow = state.status == LiveState.STATUS_LIVE;
        final boolean in = liveNow && state.inStage();
        final boolean raw = liveNow && (kind == StageNames.KIND_UNKNOWN || kind == StageNames.KIND_EVENT);
        final boolean town = liveNow && state.inTown();
        final boolean known = in || raw;
        final float valSize = Theme.design(Theme.T_STRIP_VAL);
        float x = 1140f;
        hits[HIT_SCORE][0] = hits[HIT_SCORE][2] = 0f;
        hits[HIT_RINGS][0] = hits[HIT_RINGS][2] = 0f;

        if (!town) {
            // TIME
            String time = known ? LiveState.formatTime(state.timeSeconds) : null;
            float timeW = PanelGlyphs.text(Theme.heavy(), valSize, t.ink, 0f).measureText("00:00.00");
            x = column(c, t, x, "TIME", time != null ? time : PanelGlyphs.DASH, timeW, time != null, known);
            x = separator(c, t, x);

            // ENEMY SCORE (the one score line that is read), and the total when the Finder has it
            boolean hasScore = known && state.enemyScore != LiveState.NO_VALUE;
            boolean total = ok(FinderTarget.TOTAL_SCORE);
            String score = hasScore ? LiveState.formatNumber(state.enemyScore) : PanelGlyphs.DASH;
            float right = x;
            if (total) {
                String totalText = "TOTAL " + LiveState.formatNumber(state.value(FinderTarget.TOTAL_SCORE));
                // PanelGlyphs hands out one shared paint: measure and draw one text at a time.
                float w = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_CAP), t.accent, 0.14f)
                    .measureText("ENEMY SCORE");
                w = Math.max(w, PanelGlyphs.text(Theme.heavy(), 44f, t.ink, 0f).measureText(score) + 6f);
                w = Math.max(w, PanelGlyphs.text(Theme.bold(), 30f, t.ink, 0.04f).measureText(totalText));
                x -= w;
                Paint tot = PanelGlyphs.text(Theme.bold(), 30f, live(t.ink), 0.04f);
                PanelGlyphs.drawText(c, totalText, x, top + 100f, tot);
                Paint val = PanelGlyphs.text(Theme.heavy(), 44f, hasScore ? live(t.ink) : dim(t.muted), 0f);
                PanelGlyphs.drawText(c, score, x, top + 60f, val);
                Paint cap = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_CAP), t.accent, 0.14f);
                PanelGlyphs.drawText(c, "ENEMY SCORE", x, top + 22f, cap);
            } else {
                x = column(c, t, x, "ENEMY SCORE", score, 0f, hasScore, known);
            }
            float[] hit = hits[HIT_SCORE];
            hit[0] = x - 18f; hit[1] = top; hit[2] = right + 18f; hit[3] = bottom;
            x = separator(c, t, x);
        }

        // RINGS: in a stage the rings held there, in a town the total
        boolean hasRings = ok(FinderTarget.RINGS);
        String rings = hasRings ? LiveState.formatNumber(state.value(FinderTarget.RINGS)) : PanelGlyphs.DASH;
        float ringsRight = x;
        float ringW = PanelGlyphs.text(Theme.heavy(), valSize, t.ink, 0f).measureText(rings) + 6f + 50f;
        x = column(c, t, x, town ? "RINGS (TOTAL)" : "RINGS", "", ringW, hasRings, hasRings || known);
        // a plain gold ring, then the number
        Paint ring = PanelGlyphs.stroke(hasRings ? live(0xFFFFC83C) : dim(t.muted), 7f);
        c.drawCircle(x + 19f, top + 79f, 15f, ring);
        Paint ringText = PanelGlyphs.text(Theme.heavy(), valSize, hasRings ? live(t.ink) : dim(t.muted), 0f);
        PanelGlyphs.drawText(c, rings, x + 50f, top + 79f, ringText);
        float[] hit = hits[HIT_RINGS];
        hit[0] = x - 18f; hit[1] = top; hit[2] = ringsRight + 18f; hit[3] = bottom;
        x = separator(c, t, x);

        // STAGE or PLACE
        final float stageL = 28f, stageW = x - stageL;
        boolean named = known || town;
        Paint p = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_CAP), named ? t.accent : t.muted, 0.14f);
        PanelGlyphs.drawText(c, town ? "PLACE" : "STAGE", stageL, top + 31f, p);
        String name;
        if (!liveNow) {
            name = PanelGlyphs.DASH;
        } else if (town) {
            String sub = state.stage.subtitle;
            name = state.stage.title + (sub != null && sub.length() > 0 ? " " + sub : "");
        } else if (kind == StageNames.KIND_NONE) {
            name = "Not in a stage";
        } else if (raw) {
            name = state.stage.title;
        } else {
            String sub = state.stage.subtitle;
            name = state.stage.title + (sub != null && sub.length() > 0 ? " " + sub : "");
        }
        if (name == null || name.length() == 0) {
            name = PanelGlyphs.DASH;
        }
        p = PanelGlyphs.text(Theme.regular(), Theme.design(Theme.T_STRIP_NAME),
            named ? t.ink : PanelGlyphs.alpha(t.muted, 0.75f), 0f);
        PanelGlyphs.fit(p, name, stageW, 30f);
        if (p.measureText(name) <= stageW) {
            PanelGlyphs.drawText(c, name, stageL, top + 79f, p);
        } else {
            PanelGlyphs.drawWrapped(c, name, stageL, top + 80f, stageW, 34f, p);
        }
    }
}
