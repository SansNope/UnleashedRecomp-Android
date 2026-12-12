package org.libsdl.app;

import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.ArrayList;

/**
 * Drawing helpers of the bottom-screen panel: shared paints, text fitting, parallelograms
 * and the glyphs. Every glyph is an original shape built from lines, arcs and gradients;
 * there are no bitmaps and no game art. Main thread only (the paints are shared).
 */
final class PanelGlyphs {
    static final String DASH = "—";
    static final String EN_DASH = "–";
    static final String ELLIPSIS = "…";

    private static final Paint TEXT = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private static final Paint FILL = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint STROKE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint G = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Path PATH = new Path();
    private static final Path GP = new Path();
    private static final RectF RECT = new RectF();

    private static Path sMoon, sMedalMoon;
    private static Shader sSunMedal, sMoonMedal;
    private static DashPathEffect sMedalDash, sCompassDash;

    private PanelGlyphs() {}

    // ------------------------------------------------------------ paints

    static Paint text(Typeface typeface, float size, int color, float letterSpacing) {
        TEXT.setTypeface(typeface);
        TEXT.setTextSize(size);
        TEXT.setColor(color);
        TEXT.setLetterSpacing(letterSpacing);
        TEXT.setTextScaleX(1f);
        TEXT.setTextAlign(Paint.Align.LEFT);
        return TEXT;
    }

    static Paint fill(int color) {
        FILL.setStyle(Paint.Style.FILL);
        FILL.setShader(null);
        FILL.clearShadowLayer();
        FILL.setColor(color);
        return FILL;
    }

    static Paint fill(Shader shader) {
        FILL.setStyle(Paint.Style.FILL);
        FILL.clearShadowLayer();
        FILL.setColor(0xFFFFFFFF);
        FILL.setShader(shader);
        return FILL;
    }

    static Paint stroke(int color, float width) {
        STROKE.setStyle(Paint.Style.STROKE);
        STROKE.setShader(null);
        STROKE.setPathEffect(null);
        STROKE.setStrokeCap(Paint.Cap.BUTT);
        STROKE.setStrokeJoin(Paint.Join.MITER);
        STROKE.setColor(color);
        STROKE.setStrokeWidth(width);
        return STROKE;
    }

    static int alpha(int color, float alpha) {
        int a = Math.round(((color >>> 24) & 0xFF) * alpha);
        if (a < 0) a = 0;
        if (a > 255) a = 255;
        return (a << 24) | (color & 0x00FFFFFF);
    }

    // Two-colour gradients are kept: the pages ask for the same few on every frame, and a new
    // shader object per shape per frame is avoidable work inside the game's process.
    private static final int GRADIENTS = 128;
    private static final float[] sGradientLine = new float[GRADIENTS * 4];
    private static final int[] sGradientColors = new int[GRADIENTS * 2];
    private static final Shader[] sGradients = new Shader[GRADIENTS];

    /** A two-colour linear gradient; the same arguments give the same object again. */
    static Shader linear(float x0, float y0, float x1, float y1, int c1, int c2) {
        int h = Float.floatToIntBits(x0);
        h = h * 31 + Float.floatToIntBits(y0);
        h = h * 31 + Float.floatToIntBits(x1);
        h = h * 31 + Float.floatToIntBits(y1);
        h = h * 31 + c1;
        h = h * 31 + c2;
        h ^= h >>> 15;
        int home = h & (GRADIENTS - 1), slot = home;
        for (int probe = 0; probe < 4; probe++) {
            int i = (home + probe) & (GRADIENTS - 1);
            Shader kept = sGradients[i];
            if (kept == null) {
                slot = i;
                break;
            }
            if (sGradientLine[i * 4] == x0 && sGradientLine[i * 4 + 1] == y0 &&
                sGradientLine[i * 4 + 2] == x1 && sGradientLine[i * 4 + 3] == y1 &&
                sGradientColors[i * 2] == c1 && sGradientColors[i * 2 + 1] == c2) {
                return kept;
            }
        }
        Shader made = new LinearGradient(x0, y0, x1, y1, c1, c2, Shader.TileMode.CLAMP);
        sGradientLine[slot * 4] = x0;
        sGradientLine[slot * 4 + 1] = y0;
        sGradientLine[slot * 4 + 2] = x1;
        sGradientLine[slot * 4 + 3] = y1;
        sGradientColors[slot * 2] = c1;
        sGradientColors[slot * 2 + 1] = c2;
        sGradients[slot] = made;
        return made;
    }

    static Shader vertical(float top, float bottom, int c1, int c2) {
        return linear(0, top, 0, bottom, c1, c2);
    }

    static Shader horizontal(float left, float right, int c1, int c2) {
        return linear(left, 0, right, 0, c1, c2);
    }

    /** CSS linear-gradient(160deg, c1, c2) over the given box. */
    static Shader angled160(float l, float t, float r, float b, int c1, int c2) {
        float dx = 0.342f, dy = 0.940f;
        float len = Math.abs((r - l) * dx) + Math.abs((b - t) * dy);
        float cx = (l + r) / 2f, cy = (t + b) / 2f;
        return linear(cx - dx * len / 2f, cy - dy * len / 2f,
            cx + dx * len / 2f, cy + dy * len / 2f, c1, c2);
    }

    // ------------------------------------------------------------ shapes

    /** A box skewed around its centre line, as CSS skewX does. Returns a shared path. */
    static Path para(float l, float t, float r, float b, float skew) {
        float d = -skew * (b - t) / 2f;
        PATH.rewind();
        PATH.moveTo(l + d, t);
        PATH.lineTo(r + d, t);
        PATH.lineTo(r - d, b);
        PATH.lineTo(l - d, b);
        PATH.close();
        return PATH;
    }

    static void roundRect(Canvas c, float l, float t, float r, float b, float radius, Paint paint) {
        RECT.set(l, t, r, b);
        c.drawRoundRect(RECT, radius, radius, paint);
    }

    /** A panel box: gradient fill and a 2 px border. */
    static void box(Canvas c, float l, float t, float r, float b, float radius, Shader fill, int border) {
        roundRect(c, l, t, r, b, radius, fill(fill));
        FILL.setShader(null);
        roundRect(c, l + 1, t + 1, r - 1, b - 1, radius - 1, stroke(border, 2f));
    }

    // ------------------------------------------------------------ text

    /** Baseline that puts the text's vertical middle on cy. */
    static float baseline(Paint paint, float cy) {
        return cy - (paint.ascent() + paint.descent()) / 2f;
    }

    /** Draws text with its vertical middle on cy; x follows the paint's alignment. */
    static void drawText(Canvas c, String s, float x, float cy, Paint paint) {
        c.drawText(s, x, baseline(paint, cy), paint);
    }

    /** Shrinks the paint's text size in steps of 2 until the text fits. Returns the width. */
    static float fit(Paint paint, String s, float maxWidth, float minSize) {
        float size = paint.getTextSize();
        float w = paint.measureText(s);
        while (w > maxWidth && size - 2f >= minSize) {
            size -= 2f;
            paint.setTextSize(size);
            w = paint.measureText(s);
        }
        return w;
    }

    static String ellipsize(Paint paint, String s, float maxWidth) {
        if (paint.measureText(s) <= maxWidth) {
            return s;
        }
        int n = s.length();
        while (n > 1) {
            n--;
            String cut = s.substring(0, n).trim() + ELLIPSIS;
            if (paint.measureText(cut) <= maxWidth) {
                return cut;
            }
        }
        return ELLIPSIS;
    }

    private static ArrayList<String> wrap(Paint paint, String s, float width) {
        ArrayList<String> lines = new ArrayList<String>();
        String[] words = s.split(" ");
        StringBuilder line = new StringBuilder();
        for (String word : words) {
            if (line.length() == 0) {
                line.append(word);
            } else if (paint.measureText(line + " " + word) <= width) {
                line.append(' ').append(word);
            } else {
                lines.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (line.length() > 0) {
            lines.add(line.toString());
        }
        return lines;
    }

    /**
     * Draws text in at most two lines inside the given width, the block centred on cy.
     * Too long: the letters are narrowed (down to 75 %), then the second line is cut.
     */
    static void drawWrapped(Canvas c, String s, float x, float cy, float width, float lineHeight, Paint paint) {
        if (width <= 10f || s == null) {
            return;
        }
        // The last layout is kept: the same line is drawn again on every frame of a search.
        if (!(s.equals(sWrapText) && width == sWrapWidth && paint.getTextSize() == sWrapSize &&
                paint.getTypeface() == sWrapFace && paint.getLetterSpacing() == sWrapSpacing)) {
            sWrapText = s;
            sWrapWidth = width;
            sWrapSize = paint.getTextSize();
            sWrapFace = paint.getTypeface();
            sWrapSpacing = paint.getLetterSpacing();
            sWrapFirst = null;
            sWrapSecond = null;
            sWrapScale = 1f;
            ArrayList<String> lines = null;
            for (float k : SQUEEZE) {
                paint.setTextScaleX(k);
                sWrapScale = k;
                lines = wrap(paint, s, width);
                if (lines.size() <= 2) {
                    break;
                }
            }
            if (lines != null && !lines.isEmpty()) {       // empty: the text was only spaces
                sWrapFirst = ellipsize(paint, lines.get(0), width);
                if (lines.size() == 2) {
                    sWrapSecond = lines.get(1);
                } else if (lines.size() > 2) {
                    StringBuilder rest = new StringBuilder(lines.get(1));
                    for (int i = 2; i < lines.size(); i++) {
                        rest.append(' ').append(lines.get(i));
                    }
                    sWrapSecond = ellipsize(paint, rest.toString(), width);
                }
            }
        }
        if (sWrapFirst == null) {
            paint.setTextScaleX(1f);
            return;
        }
        paint.setTextScaleX(sWrapScale);
        if (sWrapSecond == null) {
            drawText(c, sWrapFirst, x, cy, paint);
        } else {
            drawText(c, sWrapFirst, x, cy - lineHeight / 2f, paint);
            drawText(c, sWrapSecond, x, cy + lineHeight / 2f, paint);
        }
        paint.setTextScaleX(1f);
    }

    private static final float[] SQUEEZE = {1f, 0.92f, 0.84f, 0.75f};
    private static String sWrapText, sWrapFirst, sWrapSecond;
    private static float sWrapWidth, sWrapSize, sWrapSpacing, sWrapScale = 1f;
    private static Typeface sWrapFace;

    /**
     * The small outlined pill ("NOT FOUND YET"). align: -1 = x is the left edge, 0 = the
     * centre, 1 = the right edge. Text is 30 px and never smaller; where the pill is too wide
     * its padding is cut first, then the letters are narrowed. fillColor 0 = no fill.
     * Returns the pill's width.
     */
    static float tag(Canvas c, String s, float x, float cy, int align, float maxWidth, int color, int fillColor) {
        float size = Theme.design(Theme.T_TAG), pad = 14f;
        Paint p = text(Theme.bold(), size, color, 0.04f);
        float w = p.measureText(s);
        if (w + 2 * pad > maxWidth) {
            pad = 8f;
        }
        if (w + 2 * pad > maxWidth) {
            p.setTextScaleX(Math.max(0.7f, (maxWidth - 2 * pad) / w));
            w = p.measureText(s);
        }
        float total = w + 2 * pad;
        float left = align < 0 ? x : align == 0 ? x - total / 2f : x - total;
        float h = 42f;
        if (fillColor != 0) {
            roundRect(c, left, cy - h / 2f, left + total, cy + h / 2f, h / 2f, fill(fillColor));
        }
        roundRect(c, left + 1, cy - h / 2f + 1, left + total - 1, cy + h / 2f - 1, h / 2f - 1,
            stroke(alpha(color, 0.7f), 2f));
        drawText(c, s, left + pad, cy, p);
        p.setTextScaleX(1f);
        return total;
    }

    /** One segmented level bar; x, cy = left end and middle line. */
    static void levelBar(Canvas c, float x, float cy, float height, float pitch, int cells, int filled,
                         int off, int c1, int c2) {
        float w = pitch - 5f;
        Shader shader = filled > 0 ? horizontal(0, w, c2, c1) : null;
        c.save();
        c.translate(x, cy);
        c.skew(Theme.SKEW_BAR, 0f);
        for (int i = 0; i < cells; i++) {
            Paint p = i < filled ? fill(shader) : fill(off);
            roundRect(c, 0, -height / 2f, w, height / 2f, 4f, p);
            c.translate(pitch, 0f);
        }
        FILL.setShader(null);
        c.restore();
    }

    // ------------------------------------------------------------ glyphs (48 x 48 box)

    private static Paint g(Paint.Style style, int color, float width) {
        G.setStyle(style);
        G.setShader(null);
        G.setPathEffect(null);
        G.setColor(color);
        G.setStrokeWidth(width);
        G.setStrokeCap(Paint.Cap.ROUND);
        G.setStrokeJoin(Paint.Join.ROUND);
        return G;
    }

    private static void begin(Canvas c, float x, float y, float size) {
        c.save();
        c.translate(x, y);
        c.scale(size / 48f, size / 48f);
    }

    static void sun(Canvas c, float x, float y, float size) {
        begin(c, x, y, size);
        c.drawCircle(24, 24, 9.5f, g(Paint.Style.FILL, 0xFFFFC24A, 0));
        g(Paint.Style.STROKE, 0xFFFFC24A, 4f);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4;
            float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
            c.drawLine(24 + 14 * cos, 24 + 14 * sin, 24 + 20 * cos, 24 + 20 * sin, G);
        }
        c.restore();
    }

    static void moon(Canvas c, float x, float y, float size) {
        if (sMoon == null) {
            Path full = new Path();
            full.addCircle(24, 24, 20, Path.Direction.CW);
            Path cut = new Path();
            cut.addCircle(43.2f, 14f, 16, Path.Direction.CW);
            sMoon = new Path();
            sMoon.op(full, cut, Path.Op.DIFFERENCE);
        }
        begin(c, x, y, size);
        c.drawPath(sMoon, g(Paint.Style.FILL, 0xFFB3A4FF, 0));
        G.setColor(0xFF7FE0FF);
        c.drawCircle(37, 11, 2.2f, G);
        c.drawCircle(43, 19, 1.5f, G);
        c.restore();
    }

    /** Folded map. */
    static void map(Canvas c, float x, float y, float size, int color) {
        begin(c, x, y, size);
        GP.rewind();
        GP.moveTo(5, 12); GP.lineTo(17, 7); GP.lineTo(31, 12); GP.lineTo(43, 7);
        GP.lineTo(43, 36); GP.lineTo(31, 41); GP.lineTo(17, 36); GP.lineTo(5, 41); GP.close();
        GP.moveTo(17, 7); GP.lineTo(17, 36);
        GP.moveTo(31, 12); GP.lineTo(31, 41);
        c.drawPath(GP, g(Paint.Style.STROKE, color, 4f));
        c.restore();
    }

    static void bag(Canvas c, float x, float y, float size, int color) {
        begin(c, x, y, size);
        GP.rewind();
        GP.moveTo(9, 18); GP.lineTo(39, 18); GP.lineTo(42, 41); GP.lineTo(6, 41); GP.close();
        GP.moveTo(17, 18); GP.lineTo(17, 14);
        RECT.set(17, 7, 31, 21);
        GP.arcTo(RECT, 180, 180);
        GP.lineTo(31, 18);
        c.drawPath(GP, g(Paint.Style.STROKE, color, 4f));
        c.restore();
    }

    /** Three bars (the STATS tab). */
    static void bars(Canvas c, float x, float y, float size, int color) {
        begin(c, x, y, size);
        g(Paint.Style.STROKE, color, 7f);
        c.drawLine(10, 40, 10, 26, G);
        c.drawLine(24, 40, 24, 9, G);
        c.drawLine(38, 40, 38, 18, G);
        c.restore();
    }

    static void magnifier(Canvas c, float x, float y, float size, int color) {
        begin(c, x, y, size);
        g(Paint.Style.STROKE, color, 5f);
        c.drawCircle(20, 20, 12.5f, G);
        G.setStrokeWidth(6.5f);
        c.drawLine(30, 30, 41, 41, G);
        c.restore();
    }

    /** A plain cup (the RECORDS tab). */
    static void trophy(Canvas c, float x, float y, float size, int color) {
        begin(c, x, y, size);
        GP.rewind();
        GP.moveTo(14, 7); GP.lineTo(34, 7); GP.lineTo(34, 17);
        RECT.set(14, 7, 34, 27);
        GP.arcTo(RECT, 0, 180);
        GP.close();
        GP.moveTo(24, 27); GP.lineTo(24, 36);
        GP.moveTo(15, 41); GP.lineTo(33, 41);
        GP.moveTo(18, 36); GP.lineTo(30, 36);
        c.drawPath(GP, g(Paint.Style.STROKE, color, 4f));
        RECT.set(5, 9, 17, 21);
        c.drawArc(RECT, 90, 180, false, g(Paint.Style.STROKE, color, 3.5f));
        RECT.set(31, 9, 43, 21);
        c.drawArc(RECT, 270, 180, false, G);
        c.restore();
    }

    /** A tick. */
    static void tick(Canvas c, float x, float y, float size, int color) {
        begin(c, x, y, size);
        GP.rewind();
        GP.moveTo(8, 25); GP.lineTo(19, 36); GP.lineTo(40, 12);
        c.drawPath(GP, g(Paint.Style.STROKE, color, 6f));
        c.restore();
    }

    /** A check box, ticked or empty. */
    static void checkbox(Canvas c, float x, float y, float size, int color, boolean ticked) {
        begin(c, x, y, size);
        RECT.set(5, 5, 43, 43);
        c.drawRoundRect(RECT, 7, 7, g(Paint.Style.STROKE, color, 4f));
        if (ticked) {
            GP.rewind();
            GP.moveTo(13, 25); GP.lineTo(21, 33); GP.lineTo(35, 15);
            c.drawPath(GP, g(Paint.Style.STROKE, color, 5.5f));
        }
        c.restore();
    }

    /** A chevron pointing down, or up. */
    static void chevron(Canvas c, float x, float y, float size, int color, boolean up) {
        begin(c, x, y, size);
        GP.rewind();
        if (up) {
            GP.moveTo(9, 31); GP.lineTo(24, 16); GP.lineTo(39, 31);
        } else {
            GP.moveTo(9, 17); GP.lineTo(24, 32); GP.lineTo(39, 17);
        }
        c.drawPath(GP, g(Paint.Style.STROKE, color, 6f));
        c.restore();
    }

    static void backspace(Canvas c, float x, float y, float size, int color) {
        begin(c, x, y, size);
        GP.rewind();
        GP.moveTo(17, 10); GP.lineTo(43, 10); GP.lineTo(43, 38); GP.lineTo(17, 38); GP.lineTo(4, 24); GP.close();
        GP.moveTo(24, 18); GP.lineTo(35, 30);
        GP.moveTo(35, 18); GP.lineTo(24, 30);
        c.drawPath(GP, g(Paint.Style.STROKE, color, 4f));
        c.restore();
    }

    // ------------------------------------------------------------ medal coins (96 x 96 box)

    static void sunMedal(Canvas c, float x, float y, float size) {
        if (sSunMedal == null) {
            sSunMedal = new RadialGradient(-7.9f, -11.9f, 52.8f,
                new int[] {0xFFFFF0B0, 0xFFF7A823, 0xFFB25E0C}, new float[] {0f, 0.55f, 1f},
                Shader.TileMode.CLAMP);
        }
        c.save();
        c.translate(x + size / 2f, y + size / 2f);
        c.scale(size / 96f, size / 96f);
        GP.rewind();
        GP.moveTo(-7, -32); GP.lineTo(0, -46); GP.lineTo(7, -32); GP.close();
        g(Paint.Style.FILL, 0xFFF0641E, 0);
        for (int i = 0; i < 12; i++) {
            c.drawPath(GP, G);
            c.rotate(30);
        }
        G.setShader(sSunMedal);
        G.setColor(0xFFFFFFFF);
        c.drawCircle(0, 0, 33, G);
        c.drawCircle(0, 0, 33, g(Paint.Style.STROKE, 0xFF7A3C06, 2f));
        c.drawCircle(0, 0, 25, g(Paint.Style.STROKE, 0x8C7A3C06, 2f));
        c.drawCircle(0, 0, 10, g(Paint.Style.FILL, 0xFFFFF0B0, 0));
        GP.rewind();
        GP.moveTo(-3, -11); GP.lineTo(0, -19); GP.lineTo(3, -11); GP.close();
        for (int i = 0; i < 8; i++) {
            c.drawPath(GP, G);
            c.rotate(45);
        }
        c.restore();
    }

    static void moonMedal(Canvas c, float x, float y, float size) {
        if (sMoonMedal == null) {
            sMoonMedal = new RadialGradient(-8.6f, -13f, 57.6f,
                new int[] {0xFFE8F4FF, 0xFF8EA6FF, 0xFF3A3FA8}, new float[] {0f, 0.55f, 1f},
                Shader.TileMode.CLAMP);
            sMedalDash = new DashPathEffect(new float[] {3f, 6f}, 0f);
            Path full = new Path();
            full.addCircle(-1.59f, 0, 24, Path.Direction.CW);
            Path cut = new Path();
            cut.addCircle(25.32f, 0, 28, Path.Direction.CW);
            sMedalMoon = new Path();
            sMedalMoon.op(full, cut, Path.Op.DIFFERENCE);
        }
        c.save();
        c.translate(x + size / 2f, y + size / 2f);
        c.scale(size / 96f, size / 96f);
        g(Paint.Style.STROKE, 0xFF7C66F0, 3f);
        G.setStrokeCap(Paint.Cap.BUTT);
        G.setPathEffect(sMedalDash);
        c.drawCircle(0, 0, 43, G);
        g(Paint.Style.FILL, 0xFFFFFFFF, 0);
        G.setShader(sMoonMedal);
        c.drawCircle(0, 0, 36, G);
        c.drawCircle(0, 0, 36, g(Paint.Style.STROKE, 0xFF1D1B66, 2f));
        c.drawCircle(0, 0, 28, g(Paint.Style.STROKE, 0x801D1B66, 2f));
        c.drawPath(sMedalMoon, g(Paint.Style.FILL, 0xFF1D1B66, 0));
        G.setColor(0xFFE8F4FF);
        c.drawCircle(13, -6, 2.5f, G);
        c.drawCircle(19, 7, 1.8f, G);
        c.restore();
    }

    // ------------------------------------------------------------ map markers (40 x 40, centred)
    // Every marker has a dark keyline, so it reads on land, street and sea alike.

    private static void beginMark(Canvas c, float cx, float cy, float size) {
        c.save();
        c.translate(cx, cy);
        c.scale(size / 40f, size / 40f);
    }

    static void markSpawn(Canvas c, float cx, float cy, float size, Theme t) {
        beginMark(c, cx, cy, size);
        c.drawCircle(0, 0, 19, g(Paint.Style.FILL, alpha(t.spawn, 0.3f), 0));
        c.drawCircle(0, 0, 12, g(Paint.Style.FILL, t.spawn, 0));
        c.drawCircle(0, 0, 12, g(Paint.Style.STROKE, t.mkInk, 3f));
        GP.rewind();
        GP.moveTo(0, -8); GP.lineTo(2.2f, -2.2f); GP.lineTo(8, 0); GP.lineTo(2.2f, 2.2f);
        GP.lineTo(0, 8); GP.lineTo(-2.2f, 2.2f); GP.lineTo(-8, 0); GP.lineTo(-2.2f, -2.2f); GP.close();
        c.drawPath(GP, g(Paint.Style.FILL, t.mkInk, 0));
        c.restore();
    }

    static void markDoor(Canvas c, float cx, float cy, float size, Theme t) {
        beginMark(c, cx, cy, size);
        GP.rewind();
        GP.moveTo(-9, 14); GP.lineTo(-9, -3);
        RECT.set(-9, -12, 9, 6);
        GP.arcTo(RECT, 180, 180);
        GP.lineTo(9, 14); GP.close();
        c.drawPath(GP, g(Paint.Style.FILL, t.mkDoor, 0));
        c.drawPath(GP, g(Paint.Style.STROKE, t.mkInk, 3f));
        c.drawCircle(4, 5, 2, g(Paint.Style.FILL, t.mkInk, 0));
        c.restore();
    }

    static void markSign(Canvas c, float cx, float cy, float size, Theme t) {
        beginMark(c, cx, cy, size);
        c.drawLine(-3, 14, -3, -12, g(Paint.Style.STROKE, t.mkInk, 8f));
        GP.rewind();
        GP.moveTo(-3, -15); GP.lineTo(8, -15); GP.lineTo(15, -8.5f); GP.lineTo(8, -2); GP.lineTo(-3, -2); GP.close();
        c.drawPath(GP, g(Paint.Style.FILL, t.mkSign, 0));
        c.drawPath(GP, g(Paint.Style.STROKE, t.mkInk, 2.5f));
        c.drawLine(-3, 14, -3, -2, g(Paint.Style.STROKE, t.mkSign, 3f));
        c.restore();
    }

    static void markPerson(Canvas c, float cx, float cy, float size, Theme t) {
        beginMark(c, cx, cy, size);
        c.drawCircle(0, 0, 9, g(Paint.Style.FILL, t.mkPerson, 0));
        c.drawCircle(0, 0, 9, g(Paint.Style.STROKE, t.mkInk, 3f));
        c.restore();
    }

    static void markGoal(Canvas c, float cx, float cy, float size, Theme t) {
        beginMark(c, cx, cy, size);
        c.drawCircle(0, 0, 15, g(Paint.Style.FILL, t.mkInk, 0));
        c.drawCircle(0, 0, 15, g(Paint.Style.STROKE, t.spawn, 2.5f));
        c.drawLine(-5, 9, -5, -9, g(Paint.Style.STROKE, t.mkSign, 3f));
        GP.rewind();
        GP.moveTo(-5, -10); GP.lineTo(9, -5); GP.lineTo(-5, 0); GP.close();
        c.drawPath(GP, g(Paint.Style.FILL, t.spawn, 0));
        c.drawPath(GP, g(Paint.Style.STROKE, t.mkInk, 1.5f));
        c.restore();
    }

    /** A way out of the place: an arrow leaving a ring. */
    static void markExit(Canvas c, float cx, float cy, float size, Theme t) {
        beginMark(c, cx, cy, size);
        c.drawCircle(0, 0, 13, g(Paint.Style.FILL, t.mkSign, 0));
        c.drawCircle(0, 0, 13, g(Paint.Style.STROKE, t.mkInk, 3f));
        GP.rewind();
        GP.moveTo(-7, 0); GP.lineTo(6, 0);
        GP.moveTo(1, -6); GP.lineTo(7, 0); GP.lineTo(1, 6);
        c.drawPath(GP, g(Paint.Style.STROKE, t.mkInk, 3.5f));
        c.restore();
    }

    static void markHourglass(Canvas c, float cx, float cy, float size, Theme t) {
        beginMark(c, cx, cy, size);
        c.drawCircle(0, 0, 14, g(Paint.Style.FILL, t.mkInk, 0));
        c.drawCircle(0, 0, 14, g(Paint.Style.STROKE, t.mkSign, 2.5f));
        GP.rewind();
        GP.moveTo(-6, -8); GP.lineTo(6, -8); GP.lineTo(-6, 8); GP.lineTo(6, 8); GP.close();
        c.drawPath(GP, g(Paint.Style.STROKE, t.mkSign, 2.5f));
        c.restore();
    }

    static void markCheckpoint(Canvas c, float cx, float cy, float size, Theme t) {
        beginMark(c, cx, cy, size);
        GP.rewind();
        GP.moveTo(0, -10); GP.lineTo(10, 0); GP.lineTo(0, 10); GP.lineTo(-10, 0); GP.close();
        c.drawPath(GP, g(Paint.Style.FILL, t.accent2, 0));
        c.drawPath(GP, g(Paint.Style.STROKE, t.mkInk, 3f));
        c.restore();
    }

    /**
     * "You are here": a dot, or an arrow along (dx, dy) in screen directions when heading is
     * set. Its colour and white keyline are used by no other marker.
     */
    static void markYou(Canvas c, float cx, float cy, float size, Theme t, boolean heading, float dx, float dy) {
        beginMark(c, cx, cy, size);
        c.drawCircle(0, 0, 19, g(Paint.Style.FILL, alpha(t.you, 0.35f), 0));
        if (heading) {
            c.rotate((float) Math.toDegrees(Math.atan2(dy, dx)));
            GP.rewind();
            GP.moveTo(15, 0); GP.lineTo(-10, -11); GP.lineTo(-4, 0); GP.lineTo(-10, 11); GP.close();
            c.drawPath(GP, g(Paint.Style.FILL, t.you, 0));
            c.drawPath(GP, g(Paint.Style.STROKE, 0xFFFFFFFF, 3f));
        } else {
            c.drawCircle(0, 0, 10, g(Paint.Style.FILL, t.you, 0));
            c.drawCircle(0, 0, 10, g(Paint.Style.STROKE, 0xFFFFFFFF, 3f));
        }
        c.restore();
    }

    /**
     * The camera's place, shown when the player's own position cannot be read: an eye inside a
     * ring. It has no arrow and none of the "you" marker's shape, so it cannot be taken for it.
     */
    static void markView(Canvas c, float cx, float cy, float size, Theme t) {
        beginMark(c, cx, cy, size);
        c.drawCircle(0, 0, 19, g(Paint.Style.FILL, alpha(t.you, 0.25f), 0));
        c.drawCircle(0, 0, 17, g(Paint.Style.STROKE, 0xFFFFFFFF, 5f));
        c.drawCircle(0, 0, 17, g(Paint.Style.STROKE, t.you, 2.5f));
        GP.rewind();
        GP.moveTo(-12, 0); GP.quadTo(0, -11, 12, 0); GP.quadTo(0, 11, -12, 0); GP.close();
        c.drawPath(GP, g(Paint.Style.FILL, 0xFFFFFFFF, 0));
        c.drawPath(GP, g(Paint.Style.STROKE, t.mkInk, 2f));
        c.drawCircle(0, 0, 4.5f, g(Paint.Style.FILL, t.mkInk, 0));
        c.restore();
    }

    // ------------------------------------------------------------ compass

    /** A compass rose, centred on (cx, cy) with the given outer radius. */
    static void compass(Canvas c, float cx, float cy, float radius, Theme t) {
        compass(c, cx, cy, radius, t, true);
    }

    /**
     * The rose with or without its north mark. On a real map it is drawn without: the game's
     * files name no north, so the rose is an ornament there and must not claim a direction.
     */
    static void compass(Canvas c, float cx, float cy, float radius, Theme t, boolean north) {
        if (sCompassDash == null) {
            sCompassDash = new DashPathEffect(new float[] {2f, 7f}, 0f);
        }
        c.save();
        c.translate(cx, cy);
        c.scale(radius / 46f, radius / 46f);
        c.drawCircle(0, 0, 46, g(Paint.Style.FILL, alpha(t.seaB, 0.92f), 0));
        c.drawCircle(0, 0, 46, g(Paint.Style.STROKE, alpha(t.mapInk, 0.92f), 2.5f));
        g(Paint.Style.STROKE, alpha(t.mapInk, 0.8f), 1.5f);
        G.setPathEffect(sCompassDash);
        c.drawCircle(0, 0, 38, G);

        GP.rewind();
        GP.moveTo(0, -35); GP.lineTo(7, -7); GP.lineTo(0, 0); GP.close();
        GP.moveTo(0, 35); GP.lineTo(-7, 7); GP.lineTo(0, 0); GP.close();
        GP.moveTo(35, 0); GP.lineTo(7, 7); GP.lineTo(0, 0); GP.close();
        GP.moveTo(-35, 0); GP.lineTo(-7, -7); GP.lineTo(0, 0); GP.close();
        c.drawPath(GP, g(Paint.Style.FILL, t.mapInk, 0));

        GP.rewind();
        GP.moveTo(0, -35); GP.lineTo(-7, -7); GP.lineTo(0, 0); GP.close();
        GP.moveTo(0, 35); GP.lineTo(7, 7); GP.lineTo(0, 0); GP.close();
        GP.moveTo(35, 0); GP.lineTo(7, -7); GP.lineTo(0, 0); GP.close();
        GP.moveTo(-35, 0); GP.lineTo(-7, 7); GP.lineTo(0, 0); GP.close();
        c.drawPath(GP, g(Paint.Style.FILL, t.seaA, 0));
        c.drawPath(GP, g(Paint.Style.STROKE, t.mapInk, 1.5f));

        if (north) {
            GP.rewind();
            GP.moveTo(0, -35); GP.lineTo(7, -7); GP.lineTo(0, 0); GP.lineTo(-7, -7); GP.close();
            c.drawPath(GP, g(Paint.Style.FILL, t.spawn, 0));

            Paint p = text(Theme.bold(), 32f, t.mapInk, 0f);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText("N", 0, -56, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        c.restore();
    }
}
