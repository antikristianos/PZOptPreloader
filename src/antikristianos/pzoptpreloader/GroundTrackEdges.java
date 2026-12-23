package antikristianos.pzoptpreloader;

import java.util.Arrays;
import java.util.WeakHashMap;
import zombie.core.textures.Texture;
import zombie.iso.IsoChunk;
import zombie.iso.IsoGridSquare;
import zombie.iso.SpriteDetails.IsoFlagType;

/** Populated along with PZO's material cache. Only integer snapshots cross to the render thread. */
public final class GroundTrackEdges {
    private static final WeakHashMap<IsoChunk, GroundTrackEdges> CACHE = new WeakHashMap<>();
    private final int wx, wy;
    private final int[] rects = new int[64 * 8];
    private long active;
    private int atlas;

    private GroundTrackEdges(IsoChunk chunk) {
        wx = chunk.wx;
        wy = chunk.wy;
    }

    private static GroundTrackEdges current(IsoChunk chunk) {
        var entry = CACHE.get(chunk);
        if (entry != null && (entry.wx != chunk.wx || entry.wy != chunk.wy)) {
            CACHE.remove(chunk);
            return null;
        }
        return entry;
    }

    public static int surface(IsoGridSquare square, boolean fullySnowy) {
        int nativeMaterial = SnowTrackTint.trackSurface(square, fullySnowy);
        var chunk = square.getChunk();
        if (chunk == null || square.getZ() != 0) return nativeMaterial;
        int x = square.getX() - 8 * chunk.wx, y = square.getY() - 8 * chunk.wy;
        if ((x | y) < 0 || x >= 8 || y >= 8) return nativeMaterial;
        int index = x + 8 * y;
        var entry = current(chunk);
        if (entry != null) entry.active &= ~(1L << index);
        if (fullySnowy || (nativeMaterial != 0 && nativeMaterial != 5)) return nativeMaterial;
        var floor = square.getFloor();
        var attached = floor == null ? null : floor.getAttachedAnimSprite();
        if (attached == null || attached.isEmpty() || !square.isOutside() || square.isInARoom()
                || square.getRoom() != null || !square.getProperties().has(IsoFlagType.solidfloor)
                || square.getProperties().has(IsoFlagType.water)) return nativeMaterial;
        var water = square.getWater();
        if (water != null && water.isValid()) return nativeMaterial;

        int layers = 0, top = 0;
        for (int j = 0; j < attached.size(); j++) {
            var instance = attached.get(j);
            var sprite = instance == null ? null : instance.parentSprite;
            if (sprite == null || sprite.name == null || !sprite.name.startsWith("blends_natural_01_")) continue;
            int material = SnowTrackTint.naturalMaterial(sprite);
            if (material == 0) continue;
            Texture texture = sprite.getTextureForFrame(0, floor.getDir());
            if (texture == null || !texture.isReady() || texture.getID() <= 0 || layers == 4) return nativeMaterial;
            if (entry == null) {
                entry = new GroundTrackEdges(chunk);
                CACHE.put(chunk, entry);
            }
            if (layers == 0) {
                if (entry.active == 0) entry.atlas = texture.getID();
                Arrays.fill(entry.rects, index * 8, index * 8 + 8, 0);
            }
            // Stock blends_natural_01 layers share one atlas. Never mix in a different page.
            if (texture.getID() != entry.atlas || !SnowTrackMask.rect(entry.rects, index*8 + layers*2, texture, material))
                return nativeMaterial;
            layers++;
            top = material;
        }
        if (layers == 0) return nativeMaterial;
        entry.active |= 1L << index;
        return nativeMaterial == 5 ? 5 : top;
    }

    static void apply(int[] packet, IsoChunk chunk) {
        var entry = current(chunk);
        if (entry == null || entry.active == 0) return;
        for (long bits = entry.active; bits != 0; bits &= bits - 1) {
            int i = Long.numberOfTrailingZeros(bits);
            int y = i >> 3, shift = (i & 7) * 4;
            int m = (packet[y] >>> shift) & 15;
            // Do not touch the separate grass underpaint or a full snow square.
            if (m != 11 && (m < 1 || m > 4)) continue;
            packet[SnowTrackMask.GROUND] = entry.atlas;
            System.arraycopy(entry.rects, i * 8, packet, SnowTrackMask.GROUND + 1 + i * 8, 8);
            packet[y] = (packet[y] & ~(15 << shift)) | ((m == 11 ? 13 : 12) << shift);
        }
    }
}
