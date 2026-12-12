package org.libsdl.app;

import android.graphics.Typeface;

/**
 * Colours, type sizes and geometry of the bottom-screen panel. One immutable object per
 * (day or night, view size). The design canvas is 1240 x 1080; everything is drawn in
 * design pixels on a canvas scaled by {@link #scale}.
 */
final class Theme {
    static final float DESIGN_W = 1240f, DESIGN_H = 1080f;

    /** Content area of the pages inside the design canvas. */
    static final float CONTENT_X = 36f, CONTENT_Y = 140f, CONTENT_W = 1168f, CONTENT_H = 740f;

    final boolean night;
    final float scale;            // design px -> view px
    final float originX, originY; // top-left of the design canvas in the view
    final int height;             // view height the type sizes refer to

    // colour tokens of the theme
    final int bg0, bg1, panel, panel2, line, ink, muted, accent, accent2, onAccent,
              plateA, plateB, seaA, seaB, seaLine, mapInk, spawn;

    // the map's own colours, and the "you" marker
    final int shallow, landA, landB, street, streetEdge, mkInk, mkDoor, mkSign, mkPerson, you;

    // item rows, fixed in both themes
    static final int G_ITEM = 0xFF3FC7B4;


    // fixed in both themes
    static final int SONIC_C1 = 0xFFFFC24A, SONIC_C2 = 0xFFF0641E, SONIC_OFF = 0xFF3F2812,
                     SONIC_BG_A = 0xFF2E1A08, SONIC_BG_B = 0xFF160C05, SONIC_LINE = 0xFF6B4318,
                     WERE_C1 = 0xFF7FE0FF, WERE_C2 = 0xFF8C74FF, WERE_OFF = 0xFF262058,
                     WERE_BG_A = 0xFF1B1548, WERE_BG_B = 0xFF0B0920, WERE_LINE = 0xFF3D3587,
                     WERE_TITLE = 0xFFB3A4FF;
    static final int SONIC_INK = 0xFFFBEBD0, WERE_INK = 0xFFECE9FF;

    // type sizes as fractions of the 1080 design height
    static final float T_PLATE_NAME = 60f / 1080, T_PLATE_SUB = 36f / 1080, T_BADGE = 44f / 1080,
        T_TAB = 50f / 1080, T_TAB_STACKED = 38f / 1080, T_CAP = 30f / 1080, T_TILE_NUM = 72f / 1080, T_EXP_NUM = 64f / 1080,
        T_SIDE_TITLE = 36f / 1080, T_BIG_NAME = 38f / 1080, T_BIG_LEVEL = 86f / 1080,
        T_ROW_NAME = 34f / 1080, T_ROW_LEVEL = 48f / 1080, T_STRIP_VAL = 56f / 1080,
        T_STRIP_NAME = 34f / 1080, T_SEAL = 66f / 1080, T_MAP_TITLE = 44f / 1080,
        T_MAP_SUB = 30f / 1080, T_BODY = 34f / 1080, T_TAG = 30f / 1080, T_KEY = 64f / 1080;
    static final float SKEW = -0.2493f;       // tan(-14 deg), header plate, badge, tabs
    static final float SKEW_BAR = -0.2867f;   // tan(-16 deg), level bars
    static final float SKEW_ITEM = -0.1763f;  // tan(-10 deg), item rows, list rows, cards

    private static Typeface sHeavy, sBold, sBoldItalic, sRegular;

    private Theme(boolean night, float scale, float originX, float originY) {
        this.night = night;
        this.scale = scale;
        this.originX = originX;
        this.originY = originY;
        this.height = Math.round(DESIGN_H * scale);
        if (night) {
            bg0 = 0xFF05040D; bg1 = 0xFF1B1548; panel = 0xFF110E2A; panel2 = 0xFF1B1740;
            line = 0xFF3D3587; ink = 0xFFECE9FF; muted = 0xFFA29CD6;
            accent = 0xFFB3A4FF; accent2 = 0xFF7C66F0; onAccent = 0xFF0E0833;
            plateA = 0xFF6A52EA; plateB = 0xFF2A2078;
            seaA = 0xFF0A1038; seaB = 0xFF040618; seaLine = 0xFF2B3A8C;
            mapInk = 0xFF9AA6F2; spawn = 0xFFFFD36B;
            shallow = 0xFF27348A; landA = 0xFF2D2770; landB = 0xFF1D1950;
            street = 0xFFCFC8FF; streetEdge = 0xFF120E36;
            mkInk = 0xFF0A0826; mkDoor = 0xFF7FE0FF; mkSign = 0xFFECE9FF; mkPerson = 0xFFFF8FC7;
            you = 0xFF4DF0A0;
        } else {
            bg0 = 0xFF0C0806; bg1 = 0xFF2B1709; panel = 0xFF1C120B; panel2 = 0xFF2A1B10;
            line = 0xFF5A3B1F; ink = 0xFFFBEBD0; muted = 0xFFC2A27A;
            accent = 0xFFFFB02E; accent2 = 0xFFF0641E; onAccent = 0xFF2A1202;
            plateA = 0xFFE2571A; plateB = 0xFF7A2C0A;
            seaA = 0xFF11535C; seaB = 0xFF0A3138; seaLine = 0xFF2E7C84;
            mapInk = 0xFFBFE3E0; spawn = 0xFFFFB02E;
            shallow = 0xFF2A8A90; landA = 0xFFCDAE74; landB = 0xFFA9864F;
            street = 0xFFFAEDCF; streetEdge = 0xFF7E5830;
            mkInk = 0xFF24130A; mkDoor = 0xFF1C8E9C; mkSign = 0xFFFFF4DA; mkPerson = 0xFFE0346B;
            you = 0xFF2F7BFF;
        }
    }

    static Theme of(boolean night, int viewWidth, int viewHeight) {
        if (viewWidth <= 0 || viewHeight <= 0) {
            return new Theme(night, 1f, 0f, 0f);
        }
        float scale = Math.min(viewWidth / DESIGN_W, viewHeight / DESIGN_H);
        float originX = (viewWidth - DESIGN_W * scale) / 2f;
        float originY = (viewHeight - DESIGN_H * scale) / 2f;
        return new Theme(night, scale, originX, originY);
    }

    float px(float design) {
        return design * scale;
    }

    float x(float designX) {
        return originX + designX * scale;
    }

    float y(float designY) {
        return originY + designY * scale;
    }

    float text(float fractionOfHeight) {
        return fractionOfHeight * DESIGN_H * scale;
    }

    /** A type size token in design pixels (for canvases that are already scaled). */
    static float design(float fractionOfHeight) {
        return fractionOfHeight * DESIGN_H;
    }

    /** sans-serif-condensed, weight 900, italic. */
    static Typeface heavy() {
        if (sHeavy == null) {
            sHeavy = Typeface.create(Typeface.create("sans-serif-condensed", Typeface.BOLD), 900, true);
        }
        return sHeavy;
    }

    /** sans-serif-condensed, bold. */
    static Typeface bold() {
        if (sBold == null) {
            sBold = Typeface.create("sans-serif-condensed", Typeface.BOLD);
        }
        return sBold;
    }

    /** sans-serif-condensed, bold italic (the header's small text). */
    static Typeface boldItalic() {
        if (sBoldItalic == null) {
            sBoldItalic = Typeface.create(Typeface.create("sans-serif-condensed", Typeface.BOLD), 700, true);
        }
        return sBoldItalic;
    }

    /** sans-serif-condensed. */
    static Typeface regular() {
        if (sRegular == null) {
            sRegular = Typeface.create("sans-serif-condensed", Typeface.NORMAL);
        }
        return sRegular;
    }
}
