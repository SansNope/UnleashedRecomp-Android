package org.libsdl.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/**
 * The tab row of the panel: MAP, ITEMS, STATS, RECORDS and the narrower FIND. Geometry, hit
 * test and drawing in design pixels (1240 x 1080 canvas), kept apart from PanelRootView so the
 * PC stand-in can draw and tap the very same row. Main thread only.
 */
final class PanelTabs {
    static final int MAP = 0, ITEMS = 1, STATS = 2, RECORDS = 3, FINDER = 4, COUNT = 5;

    static final float LEFT = 52f, TOP = 900f, HEIGHT = 156f, GAP = 18f, FIND_W = 150f,
        MAIN_W = (1136f - FIND_W - 4 * GAP) / 4f;
    private static final String[] NAMES = {"MAP", "ITEMS", "STATS", "RECORDS", "FIND"};

    private PanelTabs() {}

    static float width(int tab) {
        return tab == FINDER ? FIND_W : MAIN_W;
    }

    /** The tab under a point in design pixels, following the slant; -1 = none. */
    static int tabAt(float x, float y) {
        if (y < TOP - 8f) {
            return -1;
        }
        x -= -Theme.SKEW * (TOP + HEIGHT / 2f - Math.min(y, TOP + HEIGHT));
        float left = LEFT;
        for (int i = 0; i < COUNT; i++) {
            float w = width(i);
            if (x >= left - GAP / 2f && x < left + w + GAP / 2f) {
                return i;
            }
            left += w + GAP;
        }
        return -1;
    }

    /** Draws the row on a canvas that is already in design pixels. */
    static void draw(Canvas c, Theme t, int selectedTab, int pressedTab) {
        float left = LEFT;
        final float top = TOP, bottom = TOP + HEIGHT;
        for (int i = 0; i < COUNT; i++) {
            float right = left + width(i);
            boolean selected = i == selectedTab;
            Path path = PanelGlyphs.para(left, top, right, bottom, Theme.SKEW);
            if (selected) {
                Paint fill = PanelGlyphs.fill(PanelGlyphs.vertical(top, bottom, t.accent, t.accent2));
                fill.setShadowLayer(26f, 0f, 0f, PanelGlyphs.alpha(t.accent2, 0.8f));
                c.drawPath(path, fill);
                fill.clearShadowLayer();
            } else {
                c.drawPath(path, PanelGlyphs.fill(i == pressedTab ? t.panel2 : t.panel));
            }
            c.save();
            c.clipRect(left - 30f, top, right + 30f, top + 10f);
            c.drawPath(path, PanelGlyphs.fill(selected ? t.ink : t.line));
            c.restore();
            c.drawPath(path, PanelGlyphs.stroke(selected || i == pressedTab ? t.accent : t.line, 2f));

            // Glyph above the word, both following the slant.
            int color = selected ? t.onAccent : t.muted;
            float cx = (left + right) / 2f;
            float gy = top + 58f, ty = top + 120f;
            float gx = cx - Theme.SKEW * (top + HEIGHT / 2f - gy);
            float tx = cx - Theme.SKEW * (top + HEIGHT / 2f - ty);
            switch (i) {
                case MAP: PanelGlyphs.map(c, gx - 28f, gy - 28f, 56f, color); break;
                case ITEMS: PanelGlyphs.bag(c, gx - 28f, gy - 28f, 56f, color); break;
                case STATS: PanelGlyphs.bars(c, gx - 28f, gy - 28f, 56f, color); break;
                case RECORDS: PanelGlyphs.trophy(c, gx - 28f, gy - 28f, 56f, color); break;
                default: PanelGlyphs.magnifier(c, gx - 28f, gy - 28f, 56f, color); break;
            }
            Paint p = i == FINDER ? PanelGlyphs.text(Theme.heavy(), 30f, color, 0.08f)
                : PanelGlyphs.text(Theme.heavy(), Theme.design(Theme.T_TAB_STACKED), color, 0.06f);
            PanelGlyphs.fit(p, NAMES[i], width(i) - 36f, 30f);
            p.setTextAlign(Paint.Align.CENTER);
            PanelGlyphs.drawText(c, NAMES[i], tx, ty, p);
            left = right + GAP;
        }
    }
}
