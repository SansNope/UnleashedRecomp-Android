package org.libsdl.app;

import java.util.ArrayList;
import java.util.HashMap;

/**
 * One level's schematic map: outlines, lines and points in the game's world frame (X and Z on
 * the map plane, Y up, game units). The app ships no map files: they are supplied by the
 * player (see MapStore and docs/second-screen-panel.md). Numbers only. Immutable; no Android imports.
 *
 * Drawing convention: +X to the right, +Z down the screen.
 */
final class MapData {
    static final int KIND_TOWN = 0, KIND_ENTRANCE = 1, KIND_ACT = 2;

    /**
     * Set to true to draw +Z up instead of down. The game's projection is right-handed, so
     * false is the true picture; the flag is kept in case a device run shows otherwise.
     */
    static final boolean FLIP_Z = false;

    final String id;
    final int kind;
    /**
     * 'A' = ground checked against spawn and objects; 'B' = picture only (no spawn in the file, or
     * a boss arena); 'C' = no trusted ground: lines and objects only, never a marker.
     */
    final char group;
    final float[] bounds;       // minX, minZ, maxX, maxZ of everything
    final float[] focus;        // the box the tab fits first (bounds without far outliers)
    final float[] yRange;       // lowest and highest known height, or null
    final float[] spawn;        // x, y, z, yaw in degrees; or null
    final float[][] ground;     // closed rings x0,z0,x1,z1..; even-odd; a collision footprint
    final float[][] water;
    final float[][] walk;       // the game's own navigation mesh outline
    final float[][] guide;      // the stage's guide line(s), open polylines
    final float[][] lines;      // other course splines
    final float[] exits;        // x, z, code (0 none, 1 World Map, 2 Entrance Stage, 3 Town)
    final float[] doors, signs, hourglasses, people, goals, checkpoints;    // x, z pairs

    private final float[][] groundBox, walkBox;

    private MapData(HashMap<String, Object> o) {
        id = (String) o.get("id");
        String k = (String) o.get("kind");
        kind = "town".equals(k) ? KIND_TOWN : "entrance".equals(k) ? KIND_ENTRANCE : KIND_ACT;
        String g = (String) o.get("grp");
        group = g != null && g.length() == 1 ? g.charAt(0) : 'C';
        bounds = floats(o.get("b"), 4, true);
        focus = floats(o.get("f"), 4, true);
        yRange = floats(o.get("yr"), 2, false);
        spawn = floats(o.get("spawn"), 4, false);
        ground = rings(o.get("ground"), 6);
        water = rings(o.get("water"), 6);
        walk = rings(o.get("walk"), 6);
        guide = rings(o.get("guide"), 4);
        lines = rings(o.get("lines"), 4);
        exits = points(o.get("exit"), 3);
        doors = points(o.get("door"), 2);
        signs = points(o.get("sign"), 2);
        hourglasses = points(o.get("hour"), 2);
        people = points(o.get("npc"), 2);
        goals = points(o.get("goal"), 2);
        checkpoints = points(o.get("check"), 2);
        groundBox = boxes(ground);
        walkBox = boxes(walk);
        if (id == null || id.length() == 0 || !(bounds[2] > bounds[0]) || !(bounds[3] > bounds[1])
            || !(focus[2] > focus[0]) || !(focus[3] > focus[1])) {
            throw new IllegalArgumentException("map file is incomplete");
        }
        // A file with no ground, no walkways and next to no lines is no map: the tab then keeps
        // its location card instead of an empty sea with a title.
        int linePoints = 0;
        for (float[] r : guide) {
            linePoints += r.length / 2;
        }
        for (float[] r : lines) {
            linePoints += r.length / 2;
        }
        if (ground.length == 0 && walk.length == 0 && linePoints < 8) {
            throw new IllegalArgumentException("map file has nothing to draw");
        }
    }

    /** Throws IllegalArgumentException when the text is not a map file. */
    static MapData parse(String json) {
        Object root;
        try {
            root = new Reader(json).value();
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("map file does not parse: " + exception.getMessage());
        }
        if (!(root instanceof HashMap)) {
            throw new IllegalArgumentException("map file is not an object");
        }
        @SuppressWarnings("unchecked")
        HashMap<String, Object> object = (HashMap<String, Object>) root;
        Object version = object.get("v");
        if (!(version instanceof Double) || ((Double) version).intValue() != 1) {
            throw new IllegalArgumentException("map file version not known");
        }
        try {
            return new MapData(object);
        } catch (ClassCastException exception) {
            throw new IllegalArgumentException("map file has a field of the wrong type");
        }
    }

    boolean isTownLike() {
        return kind == KIND_TOWN || kind == KIND_ENTRANCE;
    }

    /** Ground or walk outlines exist, so a position can be tested against them. */
    boolean hasFootprint() {
        return group != 'C' && (ground.length > 0 || walk.length > 0);
    }

    // ------------------------------------------------------------------ geometry

    /**
     * Distance in the map plane from (x, z) to the footprint: 0 inside the ground or the walk
     * outline, else the distance to the nearest outline edge. Float.MAX_VALUE with no footprint.
     */
    float footprintDistance(float x, float z) {
        if (!hasFootprint()) {
            return Float.MAX_VALUE;
        }
        if (inside(ground, groundBox, x, z) || inside(walk, walkBox, x, z)) {
            return 0f;
        }
        float best = edgeDistanceSq(ground, groundBox, x, z, Float.MAX_VALUE, true);
        best = edgeDistanceSq(walk, walkBox, x, z, best, true);
        return best == Float.MAX_VALUE ? Float.MAX_VALUE : (float) Math.sqrt(best);
    }

    /**
     * As footprintDistance, against the navigation mesh outline alone (streets and squares, no
     * roofs): the narrow shape the frame proof is made with. Float.MAX_VALUE with no outline.
     */
    float walkDistance(float x, float z) {
        if (group == 'C' || walk.length == 0) {
            return Float.MAX_VALUE;
        }
        if (inside(walk, walkBox, x, z)) {
            return 0f;
        }
        float best = edgeDistanceSq(walk, walkBox, x, z, Float.MAX_VALUE, true);
        return best == Float.MAX_VALUE ? Float.MAX_VALUE : (float) Math.sqrt(best);
    }

    /** Distance from (x, z) to the nearest guide or course line; Float.MAX_VALUE with none. */
    float lineDistance(float x, float z) {
        float best = edgeDistanceSq(guide, null, x, z, Float.MAX_VALUE, false);
        best = edgeDistanceSq(lines, null, x, z, best, false);
        return best == Float.MAX_VALUE ? Float.MAX_VALUE : (float) Math.sqrt(best);
    }

    /** Even-odd test against all rings together (holes are rings too). */
    private static boolean inside(float[][] rings, float[][] boxes, float x, float z) {
        boolean in = false;
        for (int r = 0; r < rings.length; r++) {
            float[] box = boxes[r];
            if (x < box[0] || x > box[2] || z < box[1] || z > box[3]) {
                continue;
            }
            float[] p = rings[r];
            int n = p.length / 2;
            for (int i = 0, j = n - 1; i < n; j = i++) {
                float xi = p[2 * i], zi = p[2 * i + 1], xj = p[2 * j], zj = p[2 * j + 1];
                if ((zi > z) != (zj > z) && x < (xj - xi) * (z - zi) / (zj - zi) + xi) {
                    in = !in;
                }
            }
        }
        return in;
    }

    private static float edgeDistanceSq(float[][] lines, float[][] boxes, float x, float z, float best,
                                        boolean closed) {
        for (int r = 0; r < lines.length; r++) {
            if (boxes != null && best != Float.MAX_VALUE) {
                float[] box = boxes[r];
                float dx = x < box[0] ? box[0] - x : x > box[2] ? x - box[2] : 0f;
                float dz = z < box[1] ? box[1] - z : z > box[3] ? z - box[3] : 0f;
                if (dx * dx + dz * dz >= best) {
                    continue;
                }
            }
            float[] p = lines[r];
            int n = p.length / 2;
            if (n == 0) {
                continue;
            }
            if (n == 1) {
                float dx = x - p[0], dz = z - p[1];
                best = Math.min(best, dx * dx + dz * dz);
                continue;
            }
            int start = closed ? 0 : 1;
            for (int i = start; i < n; i++) {
                int j = i == 0 ? n - 1 : i - 1;
                float ax = p[2 * j], az = p[2 * j + 1], bx = p[2 * i], bz = p[2 * i + 1];
                float ex = bx - ax, ez = bz - az;
                float len = ex * ex + ez * ez;
                float t = len <= 0f ? 0f : ((x - ax) * ex + (z - az) * ez) / len;
                t = t < 0f ? 0f : t > 1f ? 1f : t;
                float dx = x - (ax + t * ex), dz = z - (az + t * ez);
                float d = dx * dx + dz * dz;
                if (d < best) {
                    best = d;
                }
            }
        }
        return best;
    }

    private static float[][] boxes(float[][] rings) {
        float[][] out = new float[rings.length][];
        for (int r = 0; r < rings.length; r++) {
            float[] p = rings[r];
            float x0 = Float.MAX_VALUE, z0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, z1 = -Float.MAX_VALUE;
            for (int i = 0; i + 1 < p.length; i += 2) {
                x0 = Math.min(x0, p[i]);
                x1 = Math.max(x1, p[i]);
                z0 = Math.min(z0, p[i + 1]);
                z1 = Math.max(z1, p[i + 1]);
            }
            out[r] = new float[] {x0, z0, x1, z1};
        }
        return out;
    }

    // ------------------------------------------------------------------ fields

    private static boolean finite(float[] values) {
        for (float v : values) {
            if (Float.isNaN(v) || Float.isInfinite(v) || Math.abs(v) > 1.0e6f) {
                return false;
            }
        }
        return true;
    }

    private static float[] floats(Object value, int count, boolean required) {
        if (value instanceof float[] && ((float[]) value).length == count && finite((float[]) value)) {
            return (float[]) value;
        }
        if (required) {
            throw new IllegalArgumentException("map file lacks a box");
        }
        return null;
    }

    /** A flat list whose length is a multiple of step; anything else is an empty list. */
    private static float[] points(Object value, int step) {
        if (value instanceof float[]) {
            float[] p = (float[]) value;
            if (p.length % step == 0 && finite(p)) {
                return p;
            }
        }
        return new float[0];
    }

    /** A list of flat x,z lists; lists that are too short or malformed are left out. */
    private static float[][] rings(Object value, int minNumbers) {
        if (!(value instanceof Object[])) {
            return new float[0][];
        }
        ArrayList<float[]> out = new ArrayList<float[]>();
        for (Object ring : (Object[]) value) {
            if (ring instanceof float[]) {
                float[] p = (float[]) ring;
                if (p.length >= minNumbers && p.length % 2 == 0 && finite(p)) {
                    out.add(p);
                }
            }
        }
        return out.toArray(new float[0][]);
    }

    // ------------------------------------------------------------------ a small JSON reader

    /**
     * Reads the subset of JSON the map files use. Objects become HashMap, a list of numbers
     * becomes float[], any other list Object[], a number alone Double, text String.
     */
    private static final class Reader {
        private final String s;
        private int at;
        private int depth;

        Reader(String s) {
            this.s = s;
        }

        private void space() {
            while (at < s.length() && s.charAt(at) <= ' ') {
                at++;
            }
        }

        private char peek() {
            space();
            if (at >= s.length()) {
                throw new IllegalArgumentException("ends early");
            }
            return s.charAt(at);
        }

        private void expect(char c) {
            if (peek() != c) {
                throw new IllegalArgumentException("'" + c + "' expected at " + at);
            }
            at++;
        }

        Object value() {
            if (++depth > 8) {
                throw new IllegalArgumentException("nested too deep");
            }
            try {
                char c = peek();
                if (c == '{') {
                    return object();
                }
                if (c == '[') {
                    return array();
                }
                if (c == '"') {
                    return string();
                }
                if (s.startsWith("null", at)) {
                    at += 4;
                    return null;
                }
                if (s.startsWith("true", at)) {
                    at += 4;
                    return Boolean.TRUE;
                }
                if (s.startsWith("false", at)) {
                    at += 5;
                    return Boolean.FALSE;
                }
                return Double.valueOf(number());
            } finally {
                depth--;
            }
        }

        private double number() {
            int start = at;
            while (at < s.length()) {
                char c = s.charAt(at);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    at++;
                } else {
                    break;
                }
            }
            if (at == start) {
                throw new IllegalArgumentException("value expected at " + at);
            }
            return Double.parseDouble(s.substring(start, at));
        }

        private String string() {
            expect('"');
            int start = at;
            while (at < s.length() && s.charAt(at) != '"') {
                if (s.charAt(at) == '\\') {
                    throw new IllegalArgumentException("escapes are not used in map files");
                }
                at++;
            }
            String text = s.substring(start, at);
            expect('"');
            return text;
        }

        private HashMap<String, Object> object() {
            HashMap<String, Object> map = new HashMap<String, Object>();
            expect('{');
            if (peek() == '}') {
                at++;
                return map;
            }
            while (true) {
                String key = string();
                expect(':');
                map.put(key, value());
                if (peek() == ',') {
                    at++;
                    continue;
                }
                expect('}');
                return map;
            }
        }

        private Object array() {
            expect('[');
            if (peek() == ']') {
                at++;
                return new Object[0];
            }
            char first = peek();
            if (first == '[' || first == '{' || first == '"') {
                ArrayList<Object> list = new ArrayList<Object>();
                while (true) {
                    list.add(value());
                    if (peek() == ',') {
                        at++;
                        continue;
                    }
                    expect(']');
                    return list.toArray();
                }
            }
            float[] numbers = new float[64];
            int count = 0;
            while (true) {
                space();
                if (count == numbers.length) {
                    numbers = java.util.Arrays.copyOf(numbers, count * 2);
                }
                numbers[count++] = (float) number();
                if (peek() == ',') {
                    at++;
                    continue;
                }
                expect(']');
                return java.util.Arrays.copyOf(numbers, count);
            }
        }
    }
}
