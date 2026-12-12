package org.libsdl.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;

/**
 * MAP page: the schematic map of the place the game is in, drawn from a map file the player
 * supplied (MapStore): area outline, walkways or route, doors, signposts, people's usual spots,
 * start and goal, and the "you are here" marker when PlayerLocator gives one out.
 *
 * The marker glides from one reading to the next (readings come about ten times a second while
 * this tab is open); only this view is redrawn for that, and only while the marker moves. When
 * there is no marker, the foot of the card says why, in the words PlayerLocator made for it.
 *
 * What is drawn is only what the map file holds; +X is to the right and +Z down. The rose is an
 * ornament without a north mark, because the game's files name no north. A place without a
 * map file keeps the location card ("No map for this area yet").
 *
 * One finger moves the map, two fingers zoom; the button in the corner goes back to the whole
 * map or follows the marker.
 */
final class MapPageView extends GuardedView implements PanelPage {
    private static final float CARD_W = 1168f, CARD_H = 656f;
    private static final float CARD_COMPASS_X = 900f, CARD_COMPASS_Y = 356f, CARD_COMPASS_R = 150f;
    private static final float MARGIN_X = 70f, MARGIN_Y = 64f;
    /** The band at the foot of the card that the place name and the position line stand in. */
    private static final float TITLE_BAND = 120f;
    private static final long GLIDE_FRAME_MS = 33L;
    /** The middle of the part of the card the map is fitted into (above the title band). */
    private static final float VIEW_CY = (MARGIN_Y + CARD_H - TITLE_BAND) / 2f;
    private static final float FOLLOW_SPAN = 240f;      // metres across the card while following
    private static final float FOLLOW_FROM = 600f;      // maps longer than this follow by default
    private static final float MAX_SCALE = 60f;         // design pixels per metre
    private static final float CHIP_W = 252f, CHIP_H = 64f, CHIP_R = 24f, CHIP_T = 22f;
    private static final float DRAG_SLOP = 14f;
    private static final String POSITION_LINE = "Your position is not shown";
    /** The lines at the foot of the card: design pixels at a height of 1080, never below ROW_MIN. */
    private static final float ROW_TEXT = 28f, ROW_MIN = 26f, ROW_PITCH = 46f, ROW_BOTTOM = 624f,
        ROW_LIFTED = 522f;
    /** A reading further than this from the place drawn is a jump: the marker is set there at once. */
    private static final float SNAP_METRES = 40f;
    /** The outlines are moved with the canvas up to this far before they are laid out again. */
    private static final float SHIFT_LIMIT = 300f;

    private static final int L_YOU = 0, L_START = 1, L_DOOR = 2, L_EXIT = 3, L_SIGN = 4, L_PERSON = 5,
        L_HOUR = 6, L_GOAL = 7, L_CHECK = 8, L_ROUTE = 9, L_LINE = 10, L_WALK = 11, L_AREA = 12, L_VIEW = 13;

    private final Path card = new Path();
    private final Path waves = new Path();
    private Theme theme;
    private LiveState state = LiveState.WAITING;
    private String shown = "";

    // ---- the map on screen
    private String mapId;
    private MapData map;
    private boolean mapPending;
    private final Path wGround = new Path(), wWater = new Path(), wWalk = new Path(), wGuide = new Path(),
        wLines = new Path();
    private final Path tGround = new Path(), tWater = new Path(), tWalk = new Path(), tGuide = new Path(),
        tLines = new Path();
    private final Matrix matrix = new Matrix();
    private float builtScale = Float.NaN, builtX, builtY;
    private float shiftX, shiftY;       // how far the built outlines are moved by the canvas this frame
    private Shader land;
    private boolean landNight;

    // ---- view
    private boolean follow, free;
    private float freeScale, freeCx, freeCz;
    private float viewScale = 1f, viewCx, viewCz;       // what the last layout used

    // ---- the marker: the newest reading, and the glide from the place drawn before to it
    private PlayerLocator.Fix sampleFix;
    private String posLine, posDetail, coordsText = "";
    private boolean haveDrawn;
    private String animMap;
    private boolean animView;
    private float fromX, fromZ, fromA, toX, toZ, toA;
    private boolean toHead;
    private long animStart, animDur, lastFixMs;
    private float drawX, drawZ, drawA;
    private boolean drawHead;

    // ---- touch
    private final ScaleGestureDetector pinch;
    private boolean chipShown, chipPressed, dragging, moved;
    private float downX, downY, lastX, lastY;

    // ---- the legend and the line under the title, built when the map or the marker changes
    private static final int LEGEND_MAX = 14;
    private final int[] legendKind = new int[LEGEND_MAX], legendCount = new int[LEGEND_MAX];
    private final String[] legendNumber = new String[LEGEND_MAX];
    private final float[] legendW = new float[LEGEND_MAX];
    private int legendOffered, legendUse;
    private float legendGap, legendLeft;
    private MapData legendMap;
    private int legendMarker = -1;
    private int legendStageKind = Integer.MIN_VALUE;
    private String subTitleText = "";

    private final Runnable mapListener = new Runnable() {
        @Override
        public void run() {
            pickMap();
            invalidate();
        }
    };

    MapPageView(Context context) {
        super(context);
        setFocusable(false);
        card.addRoundRect(0f, 0f, CARD_W, CARD_H, 24f, 24f, Path.Direction.CW);
        buildWaves();
        MapStore.init(context.getApplicationContext() != null ? context.getApplicationContext() : context);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector detector) {
                zoom(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
    }

    /** Decorative wave strokes, scattered with a fixed seed, clear of the compass and the text. */
    private void buildWaves() {
        long seed = 977L;
        int placed = 0;
        for (int i = 0; i < 400 && placed < 22; i++) {
            seed = (seed * 6364136223846793005L + 1442695040888963407L);
            float x = 20f + ((seed >>> 33) % 1050L);
            seed = (seed * 6364136223846793005L + 1442695040888963407L);
            float y = 30f + ((seed >>> 33) % 590L);
            float dx = x + 30f - CARD_COMPASS_X, dy = y - CARD_COMPASS_Y;
            if (dx * dx + dy * dy < 250f * 250f) {
                continue;
            }
            if (x < 740f && y > 150f && y < 500f) {
                continue;
            }
            waves.moveTo(x, y);
            waves.rQuadTo(15f, -10f, 30f, 0f);
            waves.rQuadTo(15f, 10f, 30f, 0f);
            placed++;
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        MapStore.addListener(mapListener);
        pickMap();
    }

    @Override
    protected void onDetachedFromWindow() {
        MapStore.removeListener(mapListener);
        super.onDetachedFromWindow();
    }

    @Override
    public void applyTheme(Theme theme) {
        this.theme = theme;
        invalidate();
    }

    @Override
    public void applyState(LiveState newState) {
        state = newState;
        pickMap();
        if (state.status == LiveState.STATUS_LIVE) {
            setSample(state.auto.position, state.auto.positionLine, state.auto.positionDetail);
        } else {
            setSample(null, null, null);
        }
        String now = state.status + "|" + state.stage.title + "|" + state.stage.subtitle + "|"
            + state.stage.accent + "|" + nightWord() + "|" + mapId + "|" + (map != null) + "|" + mapPending;
        if (!now.equals(shown)) {
            shown = now;
            invalidate();
        }
    }

    /** A position reading between two states (main thread), from the fast poll. */
    void applyPosition(PlayerLocator.Sample sample) {
        if (sample != null && state.status == LiveState.STATUS_LIVE) {
            setSample(sample.fix, sample.line, sample.detail);
        }
    }

    private static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /** Takes a reading; the view is redrawn only when something of it changed. */
    private void setSample(PlayerLocator.Fix fix, String line, String detail) {
        boolean changed = !same(line, posLine) || !same(detail, posDetail) || (fix == null) != (sampleFix == null);
        posLine = line;
        posDetail = detail;
        PlayerLocator.Fix old = sampleFix;
        sampleFix = fix;
        if (fix == null) {
            haveDrawn = false;
        } else if (old == null || !haveDrawn || old.x != fix.x || old.z != fix.z || old.hasHeading != fix.hasHeading
            || old.hx != fix.hx || old.hz != fix.hz || old.view != fix.view || !same(old.mapId, fix.mapId)
            || !same(old.form, fix.form) || !same(old.source, fix.source)) {
            changed = true;
            aim(fix);
        }
        if (changed) {
            invalidate();
        }
    }

    /** Starts the glide from the place drawn now to the new reading; a jump is taken at once. */
    private void aim(PlayerLocator.Fix fix) {
        long now = SystemClock.uptimeMillis();
        if (haveDrawn) {
            advance(now);
        }
        boolean snap = !haveDrawn || !same(fix.mapId, animMap) || fix.view != animView
            || Math.hypot(fix.x - drawX, fix.z - drawZ) > SNAP_METRES;
        long gap = now - lastFixMs;
        lastFixMs = now;
        animMap = fix.mapId;
        animView = fix.view;
        toX = fix.x;
        toZ = fix.z;
        toHead = fix.hasHeading;
        toA = fix.hasHeading ? (float) Math.atan2(MapData.FLIP_Z ? -fix.hz : fix.hz, fix.hx) : 0f;
        if (snap) {
            fromX = toX;
            fromZ = toZ;
            fromA = toA;
            animDur = 0;
        } else {
            fromX = drawX;
            fromZ = drawZ;
            fromA = drawHead && toHead ? drawA : toA;
            // A little longer than the time between two readings, so the marker is still on its
            // way when the next one comes and does not stop and start.
            animDur = Math.max(60L, Math.min(350L, gap + gap / 8));
        }
        animStart = now;
        haveDrawn = true;
        advance(now);
        coordsText = (fix.view ? "camera" : fix.form + " " + fix.source) + "   x "
            + oneDecimal(fix.x) + "  z " + oneDecimal(fix.z);
    }

    private static String oneDecimal(float value) {
        int tenths = Math.round(value * 10f);
        return (tenths < 0 ? "-" : "") + Math.abs(tenths) / 10 + "." + Math.abs(tenths) % 10;
    }

    /** Works out the place to draw at this moment. True while the glide is not finished. */
    private boolean advance(long now) {
        float t = animDur <= 0 ? 1f : Math.max(0f, Math.min(1f, (now - animStart) / (float) animDur));
        drawX = fromX + (toX - fromX) * t;
        drawZ = fromZ + (toZ - fromZ) * t;
        float turn = toA - fromA;
        while (turn > Math.PI) {
            turn -= 2f * (float) Math.PI;
        }
        while (turn < -Math.PI) {
            turn += 2f * (float) Math.PI;
        }
        drawA = fromA + turn * t;
        drawHead = toHead;
        return t < 1f;
    }

    /** Looks up the map of the current place; a new map resets the view. */
    private void pickMap() {
        String id = state.status == LiveState.STATUS_LIVE ? MapStore.resolve(state.stageId, mapNight()) : null;
        MapData found = id == null ? null : MapStore.get(id);
        mapPending = state.status == LiveState.STATUS_LIVE && found == null
            && MapStore.pending(state.stageId, mapNight());
        if (found == map && (id == null ? mapId == null : id.equals(mapId))) {
            return;
        }
        mapId = id;
        if (found != map) {
            map = found;
            buildPaths();
            free = false;
            follow = map != null && Math.max(map.focus[2] - map.focus[0], map.focus[3] - map.focus[1]) > FOLLOW_FROM;
            dragging = false;
            chipPressed = false;
        }
    }

    /**
     * Which of a town's two files is taken: by the live flag alone, as AutoValues.poll does for
     * the locator, so the page and the marker always work on the same map.
     */
    private boolean mapNight() {
        return state.night == LiveState.NIGHT_YES;
    }

    /** The marker, only when it belongs to the map on screen. */
    private PlayerLocator.Fix fix() {
        PlayerLocator.Fix fix = state.status == LiveState.STATUS_LIVE && haveDrawn ? sampleFix : null;
        return fix != null && map != null && map.id.equals(fix.mapId) ? fix : null;
    }

    private String nightWord() {
        if (state.night == LiveState.NIGHT_UNKNOWN && state.stage.nightHint < 0) {
            return PanelGlyphs.DASH;
        }
        return state.isNight() ? "NIGHT" : "DAY";
    }

    // ------------------------------------------------------------ geometry

    private static void addRings(Path path, float[][] rings, boolean close) {
        for (float[] p : rings) {
            if (p.length < 4) {
                continue;
            }
            path.moveTo(p[0], p[1]);
            for (int i = 2; i + 1 < p.length; i += 2) {
                path.lineTo(p[i], p[i + 1]);
            }
            if (close) {
                path.close();
            }
        }
    }

    /** The map's outlines as paths in world units; they are moved to the screen by a matrix. */
    private void buildPaths() {
        wGround.rewind();
        wWater.rewind();
        wWalk.rewind();
        wGuide.rewind();
        wLines.rewind();
        builtScale = Float.NaN;
        if (map == null) {
            return;
        }
        addRings(wGround, map.ground, true);
        addRings(wWater, map.water, true);
        addRings(wWalk, map.walk, true);
        addRings(wGuide, map.guide, false);
        addRings(wLines, map.lines, false);
    }

    private float fitScale() {
        float[] f = map.focus;
        return Math.min((CARD_W - 2f * MARGIN_X) / (f[2] - f[0]),
            (CARD_H - MARGIN_Y - TITLE_BAND) / (f[3] - f[1]));
    }

    private boolean following(PlayerLocator.Fix fix) {
        return !free && follow && fix != null;
    }

    /** Decides scale and centre for this frame and moves the outlines there. */
    private void layout(PlayerLocator.Fix fix) {
        float fit = fitScale();
        if (free) {
            viewScale = freeScale;
            viewCx = freeCx;
            viewCz = freeCz;
        } else if (following(fix)) {
            viewScale = Math.max(fit, CARD_W / FOLLOW_SPAN);
            viewCx = drawX;
            viewCz = drawZ;
        } else {
            viewScale = fit;
            viewCx = (map.focus[0] + map.focus[2]) / 2f;
            viewCz = (map.focus[1] + map.focus[3]) / 2f;
        }
        float zs = MapData.FLIP_Z ? -viewScale : viewScale;
        float tx = CARD_W / 2f - viewCx * viewScale, ty = VIEW_CY - viewCz * zs;
        // While only the place changes (following the marker, a finger moving the map), the
        // outlines stay as they were built and the canvas is moved instead: laying them out again
        // on every frame would cost far more than drawing them.
        if (viewScale == builtScale && Math.abs(tx - builtX) <= SHIFT_LIMIT && Math.abs(ty - builtY) <= SHIFT_LIMIT) {
            shiftX = tx - builtX;
            shiftY = ty - builtY;
            return;
        }
        shiftX = 0f;
        shiftY = 0f;
        builtScale = viewScale;
        builtX = tx;
        builtY = ty;
        matrix.setScale(viewScale, zs);
        matrix.postTranslate(tx, ty);
        wGround.transform(matrix, tGround);
        tGround.setFillType(Path.FillType.EVEN_ODD);
        wWater.transform(matrix, tWater);
        tWater.setFillType(Path.FillType.EVEN_ODD);
        wWalk.transform(matrix, tWalk);
        tWalk.setFillType(Path.FillType.EVEN_ODD);
        wGuide.transform(matrix, tGuide);
        wLines.transform(matrix, tLines);
    }

    private float sx(float worldX) {
        return CARD_W / 2f + (worldX - viewCx) * viewScale;
    }

    private float sy(float worldZ) {
        return VIEW_CY + (worldZ - viewCz) * (MapData.FLIP_Z ? -viewScale : viewScale);
    }

    private static boolean onCard(float x, float y) {
        return x > -30f && x < CARD_W + 30f && y > -30f && y < CARD_H + 30f;
    }

    // ------------------------------------------------------------ touch

    private float chipLeft() {
        return CARD_W - CHIP_R - CHIP_W;
    }

    private boolean onChip(float x, float y) {
        return chipShown && x >= chipLeft() - 12f && x <= CARD_W - CHIP_R + 12f && y >= CHIP_T - 12f
            && y <= CHIP_T + CHIP_H + 12f;
    }

    /** Takes the view the page shows now as the start of a hand-moved one. */
    private void beginFree() {
        if (!free) {
            free = true;
            freeScale = viewScale;
            freeCx = viewCx;
            freeCz = viewCz;
        }
    }

    private void zoom(float factor, float focusViewX, float focusViewY) {
        float s = getWidth() / Theme.CONTENT_W;
        if (map == null || s <= 0f || Float.isNaN(factor) || factor <= 0f) {
            return;
        }
        beginFree();
        float fx = focusViewX / s, fy = focusViewY / s;
        float zs = MapData.FLIP_Z ? -1f : 1f;
        float worldX = freeCx + (fx - CARD_W / 2f) / freeScale;
        float worldZ = freeCz + (fy - VIEW_CY) / (freeScale * zs);
        float fit = fitScale();
        freeScale = Math.max(fit * 0.5f, Math.min(Math.max(MAX_SCALE, fit), freeScale * factor));
        freeCx = worldX - (fx - CARD_W / 2f) / freeScale;
        freeCz = worldZ - (fy - VIEW_CY) / (freeScale * zs);
        clampCentre();
        moved = true;
        invalidate();
    }

    private void clampCentre() {
        float[] b = map.bounds;
        freeCx = Math.max(b[0], Math.min(b[2], freeCx));
        freeCz = Math.max(b[1], Math.min(b[3], freeCz));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float s = getWidth() / Theme.CONTENT_W;
        if (s <= 0f || map == null) {
            return false;
        }
        float x = event.getX() / s, y = event.getY() / s;
        pinch.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (y > CARD_H) {
                    return false;
                }
                chipPressed = onChip(x, y);
                dragging = !chipPressed;
                moved = false;
                downX = lastX = x;
                downY = lastY = y;
                invalidate();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_POINTER_UP:
                // Two fingers: the pinch detector moves the map; the drag starts again after it.
                chipPressed = false;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (chipPressed && !onChip(x, y)) {
                    chipPressed = false;
                    invalidate();
                }
                if (event.getPointerCount() == 1 && !pinch.isInProgress()) {
                    if (!dragging && !chipPressed) {
                        dragging = true;
                        lastX = x;
                        lastY = y;
                        downX = x - 2f * DRAG_SLOP;     // already past the slop
                    }
                    if (dragging && (moved || Math.hypot(x - downX, y - downY) > DRAG_SLOP)) {
                        beginFree();
                        moved = true;
                        freeCx -= (x - lastX) / freeScale;
                        freeCz -= (y - lastY) / (MapData.FLIP_Z ? -freeScale : freeScale);
                        clampCentre();
                        invalidate();
                    }
                    lastX = x;
                    lastY = y;
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (chipPressed && onChip(x, y)) {
                    chip();
                }
                chipPressed = false;
                dragging = false;
                invalidate();
                return true;
            default:
                chipPressed = false;
                dragging = false;
                invalidate();
                return true;
        }
    }

    /** The corner button: back to the whole map, or follow the marker. */
    private void chip() {
        PlayerLocator.Fix fix = fix();
        if (free || following(fix)) {
            free = false;
            follow = false;
        } else if (fix != null) {
            follow = true;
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
        if (map == null) {
            chipShown = false;
            drawLocationCard(c, t);
        } else {
            drawMap(c, t);
        }
        c.restore();
    }

    private void drawSea(Canvas c, Theme t, float waveAlpha) {
        c.drawRect(0f, 0f, CARD_W, CARD_H, PanelGlyphs.fill(PanelGlyphs.linear(0f, 0f, CARD_W, CARD_H, t.seaA, t.seaB)));
        Paint wave = PanelGlyphs.stroke(PanelGlyphs.alpha(t.seaLine, waveAlpha), 3.5f);
        wave.setStrokeCap(Paint.Cap.ROUND);
        c.drawPath(waves, wave);
    }

    private static Paint line(int color, float width) {
        Paint p = PanelGlyphs.stroke(color, width);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        return p;
    }

    private void drawMap(Canvas c, Theme t) {
        PlayerLocator.Fix fix = fix();
        boolean gliding = fix != null && advance(SystemClock.uptimeMillis());
        layout(fix);
        if (land == null || landNight != t.night) {
            land = new LinearGradient(0f, CARD_H, CARD_W, 0f, t.landA, t.landB, Shader.TileMode.CLAMP);
            landNight = t.night;
        }

        c.save();
        c.clipPath(card);
        drawSea(c, t, 0.4f);
        c.save();
        c.translate(shiftX, shiftY);
        c.drawPath(tWater, PanelGlyphs.fill(PanelGlyphs.alpha(t.shallow, 0.9f)));
        c.drawPath(tGround, PanelGlyphs.fill(land));
        c.drawPath(tGround, line(PanelGlyphs.alpha(t.streetEdge, 0.55f), 1.5f));
        c.drawPath(tWalk, PanelGlyphs.fill(t.street));
        c.drawPath(tWalk, line(t.streetEdge, 2f));
        if (map.lines.length > 0) {
            c.drawPath(tLines, line(PanelGlyphs.alpha(t.streetEdge, 0.9f), 6f));
            c.drawPath(tLines, line(PanelGlyphs.alpha(t.street, 0.9f), 2.5f));
        }
        if (map.guide.length > 0) {
            c.drawPath(tGuide, line(t.streetEdge, 13f));
            c.drawPath(tGuide, line(t.street, 7f));
        }
        c.restore();

        // markers, least important first
        int many = map.people.length / 2 + map.checkpoints.length / 2 + map.doors.length / 2;
        float size = many > 60 ? 28f : 36f;
        float[] p = map.checkpoints;
        for (int i = 0; i + 1 < p.length; i += 2) {
            float x = sx(p[i]), y = sy(p[i + 1]);
            if (onCard(x, y)) {
                PanelGlyphs.markCheckpoint(c, x, y, size * 0.8f, t);
            }
        }
        p = map.people;
        for (int i = 0; i + 1 < p.length; i += 2) {
            float x = sx(p[i]), y = sy(p[i + 1]);
            if (onCard(x, y)) {
                PanelGlyphs.markPerson(c, x, y, size, t);
            }
        }
        p = map.signs;
        for (int i = 0; i + 1 < p.length; i += 2) {
            float x = sx(p[i]), y = sy(p[i + 1]);
            if (onCard(x, y)) {
                PanelGlyphs.markSign(c, x, y, size + 4f, t);
            }
        }
        p = map.hourglasses;
        for (int i = 0; i + 1 < p.length; i += 2) {
            float x = sx(p[i]), y = sy(p[i + 1]);
            if (onCard(x, y)) {
                PanelGlyphs.markHourglass(c, x, y, size, t);
            }
        }
        p = map.doors;
        for (int i = 0; i + 1 < p.length; i += 2) {
            float x = sx(p[i]), y = sy(p[i + 1]);
            if (onCard(x, y)) {
                PanelGlyphs.markDoor(c, x, y, size + 4f, t);
            }
        }
        p = map.exits;
        for (int i = 0; i + 2 < p.length; i += 3) {
            float x = sx(p[i]), y = sy(p[i + 1]);
            if (!onCard(x, y)) {
                continue;
            }
            PanelGlyphs.markExit(c, x, y, size + 4f, t);
            int code = Math.round(p[i + 2]);
            String label = code == 1 ? "WORLD MAP" : code == 2 ? "ENTRANCE STAGE" : code == 3 ? "TOWN" : null;
            if (label != null && p.length <= 3 * 4) {
                Paint text = PanelGlyphs.text(Theme.bold(), 30f, t.ink, 0.06f);
                float w = text.measureText(label);
                boolean left = x + 26f + w > CARD_W - 20f;
                text.setShadowLayer(5f, 0f, 0f, t.mkInk);
                PanelGlyphs.drawText(c, label, left ? x - 26f - w : x + 26f, y, text);
                text.clearShadowLayer();
            }
        }
        p = map.goals;
        for (int i = 0; i + 1 < p.length; i += 2) {
            float x = sx(p[i]), y = sy(p[i + 1]);
            if (map.spawn != null && Math.hypot(x - sx(map.spawn[0]), y - sy(map.spawn[2])) < 24.0) {
                // A lap course ends where it starts: the goal is set beside the start marker,
                // or it would lie hidden under it.
                x += 30f;
                y -= 30f;
            }
            if (onCard(x, y)) {
                PanelGlyphs.markGoal(c, x, y, 44f, t);
            }
        }
        if (map.spawn != null) {
            float x = sx(map.spawn[0]), y = sy(map.spawn[2]);
            if (onCard(x, y)) {
                PanelGlyphs.markSpawn(c, x, y, 44f, t);
            }
        }
        if (fix != null) {
            float x = sx(drawX), y = sy(drawZ);
            if (!free && !following(fix)) {
                // On the whole map a point that passed the locator's gate may lie outside the
                // fitted view: the marker then stands at the edge instead of vanishing.
                x = Math.max(26f, Math.min(CARD_W - 26f, x));
                y = Math.max(26f, Math.min(CARD_H - TITLE_BAND - 26f, y));
            }
            if (onCard(x, y)) {
                if (fix.view) {
                    PanelGlyphs.markView(c, x, y, 52f, t);
                } else {
                    PanelGlyphs.markYou(c, x, y, 52f, t, drawHead, (float) Math.cos(drawA), (float) Math.sin(drawA));
                }
            }
        }

        // ornament, place name, what the page can say about the position
        PanelGlyphs.compass(c, 84f, 100f, 46f, t, false);
        String title = state.stage.title;
        if (title == null || title.length() == 0) {
            title = map.id;
        }
        int marker = fix == null ? 0 : fix.view ? 2 : 1;
        if (map != legendMap || marker != legendMarker || state.stage.kind != legendStageKind) {
            rebuildLegend(marker);
        }
        // What stands at the right of the foot, from the top: why there is no marker, the state
        // of the fallbacks, and with a marker the row with its tag.
        String rowA = state.status == LiveState.STATUS_LIVE ? posLine : null;
        String rowB = state.status == LiveState.STATUS_LIVE ? posDetail : null;
        if (rowA == null) {
            rowA = rowB;
            rowB = null;
        }
        if (marker == 0 && rowA == null) {
            rowA = POSITION_LINE;
        }
        // The name, the line under it and the position line stand on plates, so that they stay
        // readable where land or lines run under them.
        int plate = PanelGlyphs.alpha(t.seaB, 0.55f);
        Paint text = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_MAP_TITLE), t.mapInk, 0.3f);
        float titleW = PanelGlyphs.fit(text, title, 500f, 30f);
        if (titleW > 500f) {
            title = PanelGlyphs.ellipsize(text, title, 500f);
            titleW = text.measureText(title);
        }
        float titleSize = text.getTextSize();
        text = PanelGlyphs.text(Theme.boldItalic(), Theme.design(Theme.T_MAP_SUB), PanelGlyphs.alpha(t.mapInk, 0.85f), 0f);
        float subW = text.measureText(subTitleText);
        float plateRight = 34f + Math.max(titleW, subW) + 18f;
        PanelGlyphs.roundRect(c, 16f, 552f, plateRight, 646f, 14f, PanelGlyphs.fill(plate));
        // The lines stand beside the place name, the lowest on the height of the line under it.
        // One that is too long for that room even at its smallest size moves them above the
        // name plate, where the whole width of the card is free.
        float beside = CARD_W - 30f - (plateRight + 32f), whole = CARD_W - 30f - 46f;
        int below = marker != 0 ? 1 : 0;
        int indexB = below, indexA = rowB != null ? below + 1 : below;
        boolean lift = false;
        if (rowA != null) {
            Paint probe = PanelGlyphs.text(Theme.bold(), ROW_MIN, 0, 0.02f);
            lift = (indexA < 2 && probe.measureText(rowA) > beside)
                || (rowB != null && indexB < 2 && probe.measureText(rowB) > beside);
        }
        if (rowA != null) {
            int k = lift ? indexA - below : indexA;
            drawRow(c, t, rowA, (lift ? ROW_LIFTED : ROW_BOTTOM) - ROW_PITCH * k, lift || k >= 2 ? whole : beside, plate);
        }
        if (rowB != null) {
            int k = lift ? 0 : indexB;
            drawRow(c, t, rowB, (lift ? ROW_LIFTED : ROW_BOTTOM) - ROW_PITCH * k, lift || k >= 2 ? whole : beside, plate);
        }
        if (marker != 0) {
            drawTagRow(c, t, fix, plate);
        }
        text = PanelGlyphs.text(Theme.bold(), titleSize, t.mapInk, 0.3f);
        text.setShadowLayer(7f, 0f, 0f, t.seaB);
        PanelGlyphs.drawText(c, title, 34f, 582f, text);
        text.clearShadowLayer();
        text = PanelGlyphs.text(Theme.boldItalic(), Theme.design(Theme.T_MAP_SUB), PanelGlyphs.alpha(t.mapInk, 0.85f), 0f);
        text.setShadowLayer(7f, 0f, 0f, t.seaB);
        PanelGlyphs.drawText(c, subTitleText, 34f, 624f, text);
        text.clearShadowLayer();

        // corner button
        String chip = free || following(fix) ? "WHOLE MAP" : fix != null ? "FOLLOW ME" : null;
        chipShown = chip != null;
        if (chip != null) {
            float l = chipLeft(), r = CARD_W - CHIP_R;
            PanelGlyphs.roundRect(c, l, CHIP_T, r, CHIP_T + CHIP_H, CHIP_H / 2f,
                PanelGlyphs.fill(PanelGlyphs.alpha(chipPressed ? t.panel2 : t.panel, 0.94f)));
            PanelGlyphs.roundRect(c, l + 1f, CHIP_T + 1f, r - 1f, CHIP_T + CHIP_H - 1f, CHIP_H / 2f - 1f,
                PanelGlyphs.stroke(chipPressed ? t.accent : t.line, 2f));
            text = PanelGlyphs.text(Theme.heavy(), 32f, t.accent, 0.06f);
            text.setTextAlign(Paint.Align.CENTER);
            PanelGlyphs.drawText(c, chip, (l + r) / 2f, CHIP_T + CHIP_H / 2f + 1f, text);
            text.setTextAlign(Paint.Align.LEFT);
        }
        c.restore();
        PanelGlyphs.roundRect(c, 1f, 1f, CARD_W - 1f, CARD_H - 1f, 23f, PanelGlyphs.stroke(t.line, 2f));
        drawLegend(c, t);
        if (gliding) {
            // This view alone, only until the marker has arrived, and at about 30 frames a second:
            // the page is drawn inside the game's process and must not compete with it.
            postInvalidateDelayed(GLIDE_FRAME_MS);
        }
    }

    /**
     * One line at the right of the foot of the card, on its own plate, with its middle on cy.
     * The text is 28 design pixels and never below 26, so it stays legible at a distance.
     */
    private void drawRow(Canvas c, Theme t, String s, float cy, float room, int plate) {
        float right = CARD_W - 30f;
        Paint text = PanelGlyphs.text(Theme.bold(), ROW_TEXT, t.mapInk, 0.02f);
        float w = PanelGlyphs.fit(text, s, room, ROW_MIN);
        if (w > room) {
            s = PanelGlyphs.ellipsize(text, s, room);
            w = text.measureText(s);
        }
        float size = text.getTextSize();
        PanelGlyphs.roundRect(c, right - w - 16f, cy - 21f, CARD_W - 14f, cy + 21f, 12f, PanelGlyphs.fill(plate));
        text = PanelGlyphs.text(Theme.bold(), size, t.mapInk, 0.02f);
        text.setTextAlign(Paint.Align.RIGHT);
        PanelGlyphs.drawText(c, s, right, cy, text);
        text.setTextAlign(Paint.Align.LEFT);
    }

    /** The lowest line while a marker shows: where the position comes from, and the numbers read. */
    private void drawTagRow(Canvas c, Theme t, PlayerLocator.Fix fix, int plate) {
        float cy = ROW_BOTTOM, right = CARD_W - 30f;
        Paint text = PanelGlyphs.text(Theme.bold(), ROW_TEXT, t.mapInk, 0.02f);
        float w = text.measureText(coordsText);
        float tagW = PanelGlyphs.text(Theme.bold(), Theme.design(Theme.T_TAG), 0, 0.04f).measureText(fix.tag()) + 28f;
        PanelGlyphs.roundRect(c, right - w - 14f - tagW - 14f, cy - 23f, CARD_W - 14f, cy + 23f, 12f,
            PanelGlyphs.fill(plate));
        text = PanelGlyphs.text(Theme.bold(), ROW_TEXT, t.mapInk, 0.02f);
        text.setTextAlign(Paint.Align.RIGHT);
        PanelGlyphs.drawText(c, coordsText, right, cy, text);
        text.setTextAlign(Paint.Align.LEFT);
        PanelGlyphs.tag(c, fix.tag(), right - w - 14f, cy, 1, 200f, t.accent, PanelGlyphs.alpha(t.panel, 0.94f));
    }

    private String subTitle() {
        String what;
        if (state.stage.kind == StageNames.KIND_LAB) {
            what = "Lab plan";
        } else if (map.kind == MapData.KIND_TOWN) {
            what = "Town plan";
        } else if (map.kind == MapData.KIND_ENTRANCE) {
            what = "Entrance Stage plan";
        } else if (state.stage.kind == StageNames.KIND_BOSS) {
            what = "Boss area";
        } else {
            what = "Stage route";
        }
        return map.group == 'C' ? what + ", lines and objects only" : what;
    }

    // ------------------------------------------------------------ legend

    private static String legendText(int kind) {
        switch (kind) {
            case L_YOU: return "You";
            case L_VIEW: return "View position";
            case L_START: return "Start point";
            case L_DOOR: return "Door";
            case L_EXIT: return "Way out";
            case L_SIGN: return "Signpost";
            case L_PERSON: return "Person's usual spot";
            case L_HOUR: return "Hourglass";
            case L_GOAL: return "Goal (main act)";
            case L_CHECK: return "Checkpoint";
            case L_ROUTE: return "Route";
            case L_LINE: return "Course line";
            case L_WALK: return "Walkway";
            default: return "Area";
        }
    }

    private void offer(int kind, int count, boolean present) {
        if (present && legendOffered < LEGEND_MAX) {
            legendKind[legendOffered] = kind;
            legendCount[legendOffered] = count;
            legendNumber[legendOffered] = count > 0 ? Integer.toString(count) : null;
            float w = (wideIcon(kind) ? 54f : 46f) + 10f
                + PanelGlyphs.text(Theme.regular(), 31f, 0, 0f).measureText(legendText(kind));
            if (count > 0) {
                w += 8f + PanelGlyphs.text(Theme.heavy(), 34f, 0, 0f).measureText(legendNumber[legendOffered]);
            }
            legendW[legendOffered] = w;
            legendOffered++;
        }
    }

    /**
     * Works out the legend and the line under the title. Called when the map, the marker's
     * presence or the stage's kind changed, not on every frame: the page is drawn inside the
     * game's process, and while the map is dragged that is once per display frame.
     */
    private static boolean wideIcon(int kind) {
        return kind >= L_ROUTE && kind <= L_AREA;
    }

    private void rebuildLegend(int marker) {
        legendMap = map;
        legendMarker = marker;
        legendStageKind = state.stage.kind;
        subTitleText = subTitle();
        final float left = 30f, right = CARD_W - 30f;

        // What this map has, most useful first; what does not fit in one line is left out.
        legendOffered = 0;
        offer(L_YOU, 0, marker == 1);
        offer(L_VIEW, 0, marker == 2);
        offer(L_START, 0, map.spawn != null);
        if (map.isTownLike()) {
            offer(L_DOOR, map.doors.length / 2, map.doors.length > 0);
            offer(L_EXIT, 0, map.exits.length > 0);
            offer(L_SIGN, map.signs.length / 2, map.signs.length > 0);
            offer(L_PERSON, map.people.length / 2, map.people.length > 0);
            offer(L_HOUR, 0, map.hourglasses.length > 0);
            offer(L_WALK, 0, map.walk.length > 0);
            offer(L_ROUTE, 0, map.guide.length > 0);
        } else {
            offer(L_ROUTE, 0, map.guide.length > 0);
            offer(L_GOAL, 0, map.goals.length > 0);
            offer(L_CHECK, map.checkpoints.length / 2, map.checkpoints.length > 0);
            offer(L_LINE, 0, map.lines.length > 0);
            offer(L_WALK, 0, map.walk.length > 0);
            offer(L_HOUR, 0, map.hourglasses.length > 0);
        }
        offer(L_AREA, 0, map.ground.length > 0);
        float total = 0f, widths = 0f;
        int use = 0;
        while (use < legendOffered) {
            float w = legendW[use];
            if (total + w + (use > 0 ? 26f : 0f) > right - left) {
                break;
            }
            total += w + (use > 0 ? 26f : 0f);
            widths += w;
            use++;
        }
        legendUse = use;
        legendGap = use > 1 ? Math.min(90f, (right - left - widths) / (use - 1)) : 0f;
        legendLeft = use > 1 && legendGap < 90f ? left : (CARD_W - widths - legendGap * (use - 1)) / 2f;
    }

    private void drawLegend(Canvas c, Theme t) {
        final float top = 672f, bottom = 740f, cy = (top + bottom) / 2f;
        PanelGlyphs.roundRect(c, 0f, top, CARD_W, bottom, 20f, PanelGlyphs.fill(t.panel));
        PanelGlyphs.roundRect(c, 1f, top + 1f, CARD_W - 1f, bottom - 1f, 19f, PanelGlyphs.stroke(t.line, 2f));
        float x = legendLeft;
        for (int i = 0; i < legendUse; i++) {
            int kind = legendKind[i];
            float icon = wideIcon(kind) ? 54f : 46f;
            float mx = x + icon / 2f;
            switch (kind) {
                case L_YOU: PanelGlyphs.markYou(c, mx, cy, 44f, t, true, 1f, 0f); break;
                case L_VIEW: PanelGlyphs.markView(c, mx, cy, 44f, t); break;
                case L_START: PanelGlyphs.markSpawn(c, mx, cy, 44f, t); break;
                case L_DOOR: PanelGlyphs.markDoor(c, mx, cy, 44f, t); break;
                case L_EXIT: PanelGlyphs.markExit(c, mx, cy, 44f, t); break;
                case L_SIGN: PanelGlyphs.markSign(c, mx, cy, 44f, t); break;
                case L_PERSON: PanelGlyphs.markPerson(c, mx, cy, 44f, t); break;
                case L_HOUR: PanelGlyphs.markHourglass(c, mx, cy, 44f, t); break;
                case L_GOAL: PanelGlyphs.markGoal(c, mx, cy, 44f, t); break;
                case L_CHECK: PanelGlyphs.markCheckpoint(c, mx, cy, 40f, t); break;
                case L_ROUTE:
                    c.drawLine(x + 6f, cy, x + icon - 6f, cy, line(t.streetEdge, 15f));
                    c.drawLine(x + 6f, cy, x + icon - 6f, cy, line(t.street, 9f));
                    break;
                case L_LINE:
                    c.drawLine(x + 4f, cy, x + icon - 4f, cy, line(t.streetEdge, 7f));
                    c.drawLine(x + 4f, cy, x + icon - 4f, cy, line(t.street, 3f));
                    break;
                case L_WALK:
                    PanelGlyphs.roundRect(c, x, cy - 10f, x + icon, cy + 10f, 6f, PanelGlyphs.fill(t.street));
                    PanelGlyphs.roundRect(c, x, cy - 10f, x + icon, cy + 10f, 6f, PanelGlyphs.stroke(t.streetEdge, 3f));
                    break;
                default:
                    PanelGlyphs.roundRect(c, x, cy - 10f, x + icon, cy + 10f, 6f, PanelGlyphs.fill(t.landA));
                    PanelGlyphs.roundRect(c, x, cy - 10f, x + icon, cy + 10f, 6f, PanelGlyphs.stroke(t.streetEdge, 3f));
                    break;
            }
            float tx = x + icon + 10f;
            Paint p = PanelGlyphs.text(Theme.regular(), 31f, t.ink, 0f);
            String label = legendText(kind);
            PanelGlyphs.drawText(c, label, tx, cy, p);
            tx += p.measureText(label);
            if (legendNumber[i] != null) {
                p = PanelGlyphs.text(Theme.heavy(), 34f, t.accent, 0f);
                PanelGlyphs.drawText(c, legendNumber[i], tx + 8f, cy, p);
            }
            x += legendW[i] + legendGap;
        }
    }

    // ------------------------------------------------------------ no map: the location card

    private void drawLocationCard(Canvas c, Theme t) {
        c.save();
        c.clipPath(card);
        drawSea(c, t, 0.55f);
        PanelGlyphs.compass(c, CARD_COMPASS_X, CARD_COMPASS_Y, CARD_COMPASS_R, t, false);
        c.restore();
        PanelGlyphs.roundRect(c, 1f, 1f, CARD_W - 1f, CARD_H - 1f, 23f, PanelGlyphs.stroke(t.line, 2f));

        // place, act, day or night
        final float left = 64f, width = 650f;
        Paint p = PanelGlyphs.text(Theme.bold(), 30f, PanelGlyphs.alpha(t.mapInk, 0.8f), 0.3f);
        PanelGlyphs.drawText(c, "LOCATION", left, 208f, p);

        String title = state.stage.title;
        if (title == null || title.length() == 0) {
            title = "NO STAGE";
        }
        p = PanelGlyphs.text(Theme.bold(), 88f, t.ink, 0.12f);
        PanelGlyphs.fit(p, title, width, 40f);
        title = PanelGlyphs.ellipsize(p, title, width);
        PanelGlyphs.drawText(c, title, left, 290f, p);

        String sub = state.stage.subtitle;
        float y = 372f;
        if (sub != null && sub.length() > 0) {
            p = PanelGlyphs.text(Theme.boldItalic(), Theme.design(Theme.T_MAP_TITLE), t.mapInk, 0.08f);
            sub = PanelGlyphs.ellipsize(p, sub, width);
            String accent = state.stage.accent;
            int at = accent == null || accent.length() == 0 ? -1 : sub.indexOf(accent);
            if (at < 0) {
                PanelGlyphs.drawText(c, sub, left, y, p);
            } else {
                float x = left;
                String before = sub.substring(0, at), after = sub.substring(at + accent.length());
                PanelGlyphs.drawText(c, before, x, y, p);
                x += p.measureText(before);
                p.setColor(t.accent);
                PanelGlyphs.drawText(c, accent, x, y, p);
                x += p.measureText(accent);
                p.setColor(t.mapInk);
                PanelGlyphs.drawText(c, after, x, y, p);
            }
            y += 76f;
        }
        String word = nightWord();
        float x = left;
        if ("NIGHT".equals(word)) {
            PanelGlyphs.moon(c, x, y - 26f, 52f);
            x += 68f;
        } else if ("DAY".equals(word)) {
            PanelGlyphs.sun(c, x, y - 26f, 52f);
            x += 68f;
        }
        p = PanelGlyphs.text(Theme.bold(), 38f, t.mapInk, 0.2f);
        PanelGlyphs.drawText(c, word, x, y, p);

        // strip under the card
        final float top = 672f, bottom = 740f;
        PanelGlyphs.roundRect(c, 0f, top, CARD_W, bottom, 20f, PanelGlyphs.fill(t.panel));
        PanelGlyphs.roundRect(c, 1f, top + 1f, CARD_W - 1f, bottom - 1f, 19f, PanelGlyphs.stroke(t.line, 2f));
        p = PanelGlyphs.text(Theme.regular(), 31f, t.muted, 0.02f);
        p.setTextAlign(Paint.Align.CENTER);
        String line = state.status != LiveState.STATUS_LIVE || state.stage.kind == StageNames.KIND_NONE
            ? "The map appears when the game is in a place"
            : mapPending ? "Opening the map" : "No map for this area yet";
        PanelGlyphs.drawText(c, line, CARD_W / 2f, (top + bottom) / 2f, p);
    }
}
