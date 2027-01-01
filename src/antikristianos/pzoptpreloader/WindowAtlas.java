package antikristianos.pzoptpreloader;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import zombie.core.textures.Texture;

/** Methods prefixed pz are inserted into the reviewed Mirrors class by WindowReflectionRepair. */
final class WindowAtlas {
    // Compile-time names of the native members. Only the pz members are added.
    private static final class Settings {
        static int MIRRORS_STATIC_BUDGET_PCT;
        static boolean MIRRORS_WINDOW_HALF_RES;
        static String MIRRORS_PROP_GLOSS;
        static int MIRRORS_PROP_GLOSS_RAYS;
    }
    private static final class Pane {
        Object key;
        Texture tex;
        float u0, u1, v0, v1;
        boolean mirror;
        int prop;
    }
    private static final class Tile {
        Texture tex;
        int x, y, w, h, gen;
        float scale;
        long refreshed;
    }
    private static int atlasGen, skipNow, shelfX, shelfY, shelfH;
    private static long usedArea, frames;
    private static IdentityHashMap<Object,Tile> TILES;
    private static int tileW(Pane p, float u) { throw new AssertionError(); }
    private static int tileH(Pane p, float v) { throw new AssertionError(); }
    private static Tile tileFor(Pane p, float u, float v, boolean moving) { throw new AssertionError(); }

    // Windows and the four ordinary prop materials share the same atlas scale.
    // A mirror prop can also arrive with mirror=false. It always uses full resolution.
    private static boolean pzRetainable(Pane p) {
        return !p.mirror && (p.prop == 0 || p.prop == 1 || p.prop == 2 || p.prop == 4 || p.prop == 5);
    }

    private static int pzCompare(float stored, float current, Pane p, boolean horizontal) {
        if (stored == current) return 0;
        if (!pzRetainable(p)) return 1;
        float span = horizontal ? p.u1 - p.u0 : p.v1 - p.v0;
        // Only equality is tested. Native allocation bounds are checked separately.
        return span > 0 && Math.abs(stored - current) * span <= .5f ? 0 : 1;
    }

    private static Tile pzVisible(Tile t, Pane p) {
        return t != null && pzRetainable(p) && t.tex != p.tex ? null : t;
    }

    private static boolean pzUsable(Tile t, Pane p, int generation) {
        return t != null && t.gen == generation && t.refreshed >= 0 && t.tex == p.tex
            && t.scale == (Settings.MIRRORS_WINDOW_HALF_RES ? .5f : 1f);
    }

    private static Tile pzSelect(Pane p, float u, float v, boolean moving, float spent, float width, float height) {
        int pct = Settings.MIRRORS_STATIC_BUDGET_PCT;
        if (!moving && pzRetainable(p) && spent > 0 && pct > 0 && (skipNow & 256) == 0) {
            Tile old = TILES.get(p.key);
            if (pzUsable(old, p, atlasGen)) {
                float cost = (float)tileW(p, u) * tileH(p, v) * old.scale * old.scale;
                if ((p.prop == 4 || p.prop == 5) && "bake".equals(Settings.MIRRORS_PROP_GLOSS))
                    cost *= Math.max(1, Settings.MIRRORS_PROP_GLOSS_RAYS);
                // Native budget enforcement comes after allocation. Do not lose
                // a usable mapping to a replacement that cannot be drawn yet.
                if (spent + cost > pct / 100f * width * height) return null;
            }
        }
        return tileFor(p, u, v, moving);
    }

    // Only needed following a repack with live receivers. 8x8 cells, rounded
    // outwards including the one-pixel gutter. No additional GPU textures.
    private static BitSet pzCells;
    private static long pzLastAllocation;

    private static void pzForget() { pzCells = null; }

    private static void pzRetain(IdentityHashMap<Object,Tile> tiles, ArrayList<Pane> active) {
        if (pzCells != null) pzCells.clear();
        // Native compaction already advanced atlasGen. Keep only the actual
        // previous-frame owners. Unseen keys cannot inherit a rectangle.
        for (int i = 0; i < active.size(); i++) {
            Pane p = active.get(i);
            if (!pzRetainable(p)) continue;
            Tile t = tiles.get(p.key);
            if (!pzUsable(t, p, atlasGen - 1)) continue;
            t.gen = atlasGen;
            if (pzCells == null) pzCells = new BitSet(256 * 256);
            pzLastAllocation = frames;
            pzMark(t.x, t.y, t.w, t.h);
        }
        if (pzCells == null || pzCells.isEmpty()) {
            pzForget();
            tiles.clear();
        } else {
            var it = tiles.values().iterator();
            while (it.hasNext()) if (it.next().gen != atlasGen) it.remove();
        }
    }

    private static long pzPinnedArea() { return pzCells == null ? 0L : pzCells.cardinality() * 64L; }

    private static void pzMark(int x, int y, int w, int h) {
        int end = Math.min(256, (y + h + 8) >> 3);
        int right = Math.min(256, (x + w + 8) >> 3);
        for (int row = y >> 3; row < end; row++)
            pzCells.set(row * 256 + (x >> 3), row * 256 + right);
    }

    // Called only for a new tile. While live rectangles are pinned, feed safe
    // coordinates to the native allocator for ALL users of the shared atlas.
    private static void pzPlace(Pane p, int w, int h) {
        if (pzCells == null) return;
        if (w <= 0 || h <= 0) {
            shelfX = shelfH = 0;
            shelfY = 2048;
            return;
        }
        // A replacement may have left a hole. Rebuild only on the first new
        // allocation of a later pass, never while a batch is being assembled.
        if (pzLastAllocation != frames) {
            pzCells.clear();
            for (Tile t : TILES.values()) pzMark(t.x, t.y, t.w, t.h);
            pzLastAllocation = frames;
            usedArea = pzPinnedArea();
        }
        // A shrinking receiver can be redrawn in its own rectangle. No new space
        // is needed and the old coordinates have already been reserved.
        Tile old = TILES.get(p.key);
        if (pzRetainable(p) && pzUsable(old, p, atlasGen) && w <= old.w && h <= old.h) {
            shelfX = old.x;
            shelfY = old.y;
            shelfH = 0;
            usedArea -= (long)(w + 1) * (h + 1);
            return;
        }
        int cols = Math.min(256, (w + 8) >> 3), rows = Math.min(256, (h + 8) >> 3);
        // Prefer a regular layout for runs of equal-size receivers before
        // filling gaps. First-fit alone strands space between different zooms.
        if (pzFit(w, h, cols, rows, true) || pzFit(w, h, cols, rows, false)) return;
        // Native full-atlas handling returns null without touching the old entry.
        shelfX = shelfH = 0;
        shelfY = 2048;
    }

    private static boolean pzFit(int w, int h, int cols, int rows, boolean aligned) {
        for (int y = 0; y + rows <= 256; y += aligned ? rows : 1) {
            int x = 0;
            search: while (x + cols <= 256) {
                for (int row = y; row < y + rows; row++) {
                    int start = row * 256;
                    int hit = pzCells.nextSetBit(start + x);
                    if (hit >= 0 && hit < start + x + cols) {
                        x = pzCells.nextClearBit(hit) - start;
                        if (aligned) x = (x + cols - 1) / cols * cols;
                        continue search;
                    }
                }
                shelfX = x * 8;
                shelfY = y * 8;
                shelfH = 0;
                pzMark(shelfX, shelfY, w, h);
                return true;
            }
        }
        return false;
    }
}
