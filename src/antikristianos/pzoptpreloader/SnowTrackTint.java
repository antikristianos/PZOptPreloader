package antikristianos.pzoptpreloader;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import zombie.characters.IsoPlayer;
import zombie.core.textures.Texture;
import zombie.debug.DebugOptions;
import zombie.iso.IsoCamera;
import zombie.iso.IsoCell;
import zombie.iso.IsoChunk;
import zombie.iso.IsoGridSquare;
import zombie.iso.IsoWorld;
import zombie.iso.SpriteDetails.IsoFlagType;
import zombie.iso.fboRenderChunk.FBORenderSnow;

/** Uses the native snow cover for track admission and for layering the ground colour. */
public final class SnowTrackTint {
    private static final int WIDTH = 8;
    private static final int GRASS = 1;
    private static final int SNOW = 5;
    // IDs are private to the draw packet. The simulation/persistence material table is untouched.
    private static final int GRASS_RELIEF = 9;
    private static final int GRASS_COLOUR = 10;
    private static final ThreadLocal<ColourPass> COLOUR_PASS = new ThreadLocal<>();

    private SnowTrackTint() { }

    public static int trackSurface(IsoGridSquare square, boolean fullySnowy) {
        try {
            int material = (int) Tracks.MATERIAL.invokeExact(square, fullySnowy);
            if (material != 0 || snowyCell() == null) return material;
            if (fullySnowy) return SNOW;

            // Native gridSquareIsSnow reports full tiles. The renderer also draws edge textures.
            IsoChunk chunk = square.getChunk();
            var properties = square.getProperties();
            if (chunk == null || !square.isOutside() || square.isInARoom() || square.getRoom() != null
                || !properties.has(IsoFlagType.solidfloor) || properties.has(IsoFlagType.water)) return material;
            var water = square.getWater();
            if (water != null && water.isValid()) return material;
            if (NativeAccess.GRID == null) return material;
            var tiles = snowTiles(FBORenderSnow.getInstance(), chunk, IsoPlayer.getPlayerIndex());
            if (tiles != null && hasSnow(tiles, square.getX() - chunk.wx * WIDTH, square.getY() - chunk.wy * WIDTH))
                return SNOW;
            return material;
        } catch (Throwable error) {
            throw failed(error);
        }
    }

    // Called at the two cell.w writes in the stamp and decay queues, after
    // eligibility filtering. Never change the cached dry surface used by the draw.
    public static int stampMaterial(int word, int x, int y) {
        int base = word >>> 24;
        if (base < GRASS || base >= SNOW || NativeAccess.GRID == null) return word;
        IsoCell cell = snowyCell();
        if (cell == null) return word;
        IsoChunk chunk = cell.getChunk(x >> 3, y >> 3);
        if (chunk == null) return word;
        try {
            Object grid = NativeAccess.GRID.invokeExact(FBORenderSnow.getInstance(), IsoPlayer.getPlayerIndex(), chunk, 0);
            Texture[][][] tiles = tilesForChunk(grid, x >> 3, y >> 3);
            int i = (x & 7) + 1, j = (y & 7) + 1;
            if (tiles == null) return word;
            Texture[] layers = tiles[i][j];
            if (layers[0] == null && layers[1] == null) return word;
            if (layers[0] != null && ((byte[][][]) NativeAccess.TYPES.get(grid))[i][j][0] == 0)
                return (SNOW << 24) | (word & 65535);
            return SnowTrackStamp.encode(word, layers);
        } catch (Throwable error) {
            throw failed(error);
        }
    }

    public static boolean dropPaved(boolean original) {
        // The worker has a cached pavement hint. Let the main-thread material test decide in snow.
        return original && snowyCell() == null;
    }

    public static void beforeSnow(IsoChunk chunk, int level) {
        IsoCell cell = snowyCell();
        if (level != 0 || chunk == null || cell == null || NativeAccess.GRID == null) return;
        try {
            if (!(boolean) Tracks.ON.invokeExact() || !(boolean) Tracks.LIVE.invokeExact(chunk.wx, chunk.wy)
                || (int) Tracks.DEBUG_VIEW.get() != 0
                || "patch".equals((String) Tracks.LOOK.invokeExact())) return;

            var snow = FBORenderSnow.getInstance();
            int player = IsoCamera.frameState.playerIndex;
            // Native RenderSnow will reuse this grid for the same chunk, target and neighbouring chunks.
            NativeAccess.UPDATE.invokeExact(snow, chunk, level, cell.getSnowTarget());
            byte[] materials = (byte[]) Tracks.SURFACES.invokeExact(chunk.wx, chunk.wy, System.currentTimeMillis());
            byte[] colours = colourOnly(materials, coverage(snow, chunk, player));
            if (colours == null) return;
            COLOUR_PASS.set(new ColourPass(chunk.wx, chunk.wy, colours));
            try {
                Tracks.BAKE.invokeExact(chunk, level);
            } finally {
                COLOUR_PASS.remove();
            }
        } catch (Throwable error) {
            throw failed(error);
        }
    }

    public static byte[] renderSurfaces(int wx, int wy, long now) {
        return renderMaterials(wx, wy, now, Tracks.SURFACES);
    }

    public static byte[] renderBakeSurfaces(int wx, int wy, long now) {
        return renderMaterials(wx, wy, now, BakeSurfaces.NATIVE);
    }

    private static byte[] renderMaterials(int wx, int wy, long now, MethodHandle surfaces) {
        ColourPass colour = COLOUR_PASS.get();
        if (colour != null && colour.wx == wx && colour.wy == wy) return colour.materials;
        try {
            byte[] original = (byte[]) surfaces.invokeExact(wx, wy, now);
            IsoCell cell = snowyCell();
            if (cell == null || NativeAccess.GRID == null || (int) Tracks.DEBUG_VIEW.get() != 0) return original;
            IsoChunk chunk = cell.getChunk(wx, wy);
            if (chunk == null) return original;
            return reliefOnly(original, coverage(FBORenderSnow.getInstance(), chunk, IsoCamera.frameState.playerIndex));
        } catch (Throwable error) {
            throw failed(error);
        }
    }

    public static boolean rebakeGrassColour(boolean original) {
        // Composite still needs a rebake when a track changes the grass beneath snow.
        return original || snowyCell() != null && NativeAccess.GRID != null;
    }

    // Called after PZO packs the eight material rows, before queuing the draw.
    public static void maskSnow(int[] packet, int wx, int wy) {
        IsoCell cell = IsoWorld.instance == null ? null : IsoWorld.instance.getCell();
        if (cell != null) maskSnow(packet, cell.getChunk(wx, wy));
    }

    public static void maskSnow(int[] packet, IsoChunk chunk) {
        if (chunk == null || (int) Tracks.DEBUG_VIEW.get() != 0) return;
        maskSnowLayers(packet, chunk);
        GroundTrackEdges.apply(packet, chunk);
    }

    static int naturalMaterial(zombie.iso.sprite.IsoSprite sprite) {
        try {
            int flags = (int) Tracks.SPRITE.invokeExact(sprite);
            return (int) Tracks.FROM.invokeExact(flags, (IsoGridSquare) null);
        } catch (Throwable error) {
            throw failed(error);
        }
    }

    private static void maskSnowLayers(int[] packet, IsoChunk chunk) {
        if (snowyCell() == null || NativeAccess.GRID == null) return;
        try {
            Object grid = NativeAccess.GRID.invokeExact(FBORenderSnow.getInstance(), IsoCamera.frameState.playerIndex, chunk, 0);
            Texture[][][] tiles = tilesForChunk(grid, chunk.wx, chunk.wy);
            if (tiles == null) return;
            byte[][][] types = (byte[][][]) NativeAccess.TYPES.get(grid);
            for (int y = 0; y < WIDTH; y++) {
                int row = packet[y];
                for (int x = 0; x < WIDTH; x++, row >>>= 4) {
                    int material = row & 15;
                    // The separate grass colour pass runs below the snow. Mask only the
                    // later relief pass and the ordinary track-bearing surfaces.
                    if (material != GRASS_RELIEF && (material < GRASS || material > SNOW)) continue;
                    Texture[] layers = tiles[x + 1][y + 1];
                    if (layers[0] != null && types[x + 1][y + 1][0] == 0) {
                        if (material != SNOW) {
                            int shift = x * 4;
                            packet[y] = (packet[y] & ~(15 << shift)) | (SNOW << shift);
                        }
                        continue;
                    }
                    if (material == SNOW) {
                        // A cached snow decision can outlive full coverage during a thaw.
                        IsoGridSquare square = chunk.getGridSquare(x, y, 0);
                        if (square == null) continue;
                        material = (int) Tracks.MATERIAL.invokeExact(square, false);
                    } else if (layers[0] == null && layers[1] == null) continue;
                    SnowTrackMask.tile(packet, x, y, layers, material);
                }
            }
        } catch (Throwable error) {
            throw failed(error);
        }
    }

    private static IsoCell snowyCell() {
        IsoCell cell = IsoWorld.instance == null ? null : IsoWorld.instance.getCell();
        return cell != null && cell.getSnowTarget() > 0 && DebugOptions.instance.weather.snow.getValue() ? cell : null;
    }

    private static Texture[][][] snowTiles(FBORenderSnow snow, IsoChunk chunk, int player) throws Throwable {
        Object grid = NativeAccess.GRID.invokeExact(snow, player, chunk, 0);
        return tilesForChunk(grid, chunk.wx, chunk.wy);
    }

    // GroundState can process a loaded chunk before RenderSnow refreshes the reused
    // level's grid. Native updateSnow places its origin one tile outside this chunk.
    static Texture[][][] tilesForChunk(Object grid, int wx, int wy) {
        if (grid == null || (int) NativeAccess.FRACTION.get(grid) <= 0
            || (int) NativeAccess.X.get(grid) != wx * WIDTH - 1
            || (int) NativeAccess.Y.get(grid) != wy * WIDTH - 1) return null;
        return (Texture[][][]) NativeAccess.TEXTURES.get(grid);
    }

    static boolean hasSnow(Texture[][][] tiles, int x, int y) {
        // Exclude the neighbour border even when stale coordinates still fit the array.
        if (x < 0 || x >= WIDTH || y < 0 || y >= WIDTH) return false;
        for (Texture texture : tiles[x + 1][y + 1]) if (texture != null) return true;
        return false;
    }

    private static long coverage(FBORenderSnow snow, IsoChunk chunk, int player) throws Throwable {
        return coverage(snowTiles(snow, chunk, player));
    }

    static long coverage(Texture[][][] tiles) {
        if (tiles == null) return 0;
        long mask = 0;
        for (int x = 0; x < WIDTH; x++) {
            for (int y = 0; y < WIDTH; y++) {
                if (hasSnow(tiles, x, y)) mask |= 1L << (x + y * WIDTH);
            }
        }
        return mask;
    }

    static byte[] colourOnly(byte[] materials, long snow) {
        byte[] colours = null;
        while (snow != 0) {
            int i = Long.numberOfTrailingZeros(snow);
            snow &= snow - 1;
            if ((materials[i] & 15) != GRASS) continue;
            if (colours == null) colours = new byte[WIDTH * WIDTH];
            colours[i] = GRASS_COLOUR;
        }
        return colours;
    }

    static byte[] reliefOnly(byte[] materials, long snow) {
        byte[] updated = materials;
        while (snow != 0) {
            int i = Long.numberOfTrailingZeros(snow);
            snow &= snow - 1;
            if ((materials[i] & 15) != GRASS) continue;
            if (updated == materials) updated = materials.clone();
            updated[i] = (byte) ((materials[i] & 0xF0) | GRASS_RELIEF);
        }
        return updated;
    }

    public static String shaderLOOK(String source) {
        source = replace(source, "int mat, vec3 L, float sun, float wet, float snowDepth, vec3 sky) {", """
            int mat, vec3 L, float sun, float wet, float snowDepth, vec3 sky) {
                bool preSnowColour = mat == 10;
                bool grassReliefOnly = mat == 9;
                if (preSnowColour || grassReliefOnly) mat = 1;
            """);
        source = replace(source, "if (mat == 1) {", "if (mat == 1 && !grassReliefOnly) {");
        return replace(source, "f *= relight * ao;", "if (preSnowColour) return f;\n    f *= relight * ao;");
    }

    public static String shaderBAKE_FRAG(String source) {
        source = replace(source, "if (m == 0 || m > 5) {", "if (m == 0 || (m > 5 && m != 9 && m != 10)) {");
        return replace(source, "f = MC[m];", "f = MC[m > 5 ? 1 : m];");
    }

    public static String shaderRT_FRAG(String source) {
        return replace(source, "m == 0 || m > 5 ||", "m == 0 || (m > 5 && m != 9) ||");
    }

    static String replace(String source, String target, String replacement) {
        int first = source.indexOf(target);
        if (first < 0 || first != source.lastIndexOf(target)) throw new IllegalStateException("Unverified ground-track shader expression: " + target);
        return source.replace(target, replacement);
    }

    private static RuntimeException failed(Throwable error) {
        if (error instanceof Error fatal) throw fatal;
        return new IllegalStateException("Ground-track snow layering failed", error);
    }

    private record ColourPass(int wx, int wy, byte[] materials) { }

    private static final class Tracks {
        static final MethodHandle ON, LOOK, LIVE, SURFACES, BAKE, MATERIAL, SPRITE, FROM;
        static final VarHandle DEBUG_VIEW;
        static {
            try {
                var lookup = MethodHandles.lookup();
                var loader = SnowTrackTint.class.getClassLoader();
                Class<?> tracks = Class.forName("pzopt.GroundTracks", false, loader);
                Class<?> state = Class.forName("pzopt.GroundState", false, loader);
                Class<?> tiles = Class.forName("pzopt.GroundTiles", false, loader);
                MATERIAL = lookup.findStatic(tiles, "surface", MethodType.methodType(int.class, IsoGridSquare.class, boolean.class));
                SPRITE = lookup.findStatic(tiles, "of", MethodType.methodType(int.class, zombie.iso.sprite.IsoSprite.class));
                FROM = lookup.findStatic(tiles, "surfaceFrom", MethodType.methodType(int.class, int.class, IsoGridSquare.class));
                var trackLookup = MethodHandles.privateLookupIn(tracks, lookup);
                ON = trackLookup.findStatic(tracks, "on", MethodType.methodType(boolean.class));
                LOOK = trackLookup.findStatic(tracks, "look", MethodType.methodType(String.class));
                BAKE = trackLookup.findStatic(tracks, "bakeFloor", MethodType.methodType(void.class, IsoChunk.class, int.class));
                var stateLookup = MethodHandles.privateLookupIn(state, lookup);
                LIVE = stateLookup.findStatic(state, "isLive", MethodType.methodType(boolean.class, int.class, int.class));
                SURFACES = stateLookup.findStatic(state, "surfaces", MethodType.methodType(byte[].class, int.class, int.class, long.class));
                DEBUG_VIEW = lookup.findStaticVarHandle(Class.forName("pzopt.Config", false, loader), "DEV_GROUND_TRACKS_VIEW", int.class);
            } catch (ReflectiveOperationException error) {
                throw new ExceptionInInitializerError(error);
            }
        }
    }

    private static final class BakeSurfaces {
        static final MethodHandle NATIVE = find();

        private static MethodHandle find() {
            try {
                var state = Class.forName("pzopt.GroundState", false, SnowTrackTint.class.getClassLoader());
                return MethodHandles.privateLookupIn(state, MethodHandles.lookup()).findStatic(state, "surfacesAtBake",
                    MethodType.methodType(byte[].class, int.class, int.class, long.class));
            } catch (ReflectiveOperationException error) {
                throw new ExceptionInInitializerError(error);
            }
        }
    }

    private static final class NativeAccess {
        static final MethodHandle UPDATE, GRID;
        static final VarHandle X, Y, FRACTION, TEXTURES, TYPES;
        static {
            MethodHandle update = null, grid = null;
            VarHandle x = null, y = null, fraction = null, textures = null, types = null;
            try {
                var lookup = MethodHandles.lookup();
                Class<?> owner = FBORenderSnow.class;
                Class<?> gridType = Class.forName(owner.getName() + "$SnowGrid", false, owner.getClassLoader());
                var snow = MethodHandles.privateLookupIn(owner, lookup);
                var data = MethodHandles.privateLookupIn(gridType, lookup);
                update = snow.findVirtual(owner, "updateSnow", MethodType.methodType(void.class, IsoChunk.class, int.class, int.class));
                x = data.findVarHandle(gridType, "worldX", int.class);
                y = data.findVarHandle(gridType, "worldY", int.class);
                fraction = data.findVarHandle(gridType, "frac", int.class);
                textures = data.findVarHandle(gridType, "grid", Texture[][][].class);
                types = data.findVarHandle(gridType, "gridType", byte[][][].class);
                grid = snow.findVirtual(owner, "getChunkSnowGrid", MethodType.methodType(gridType, int.class, IsoChunk.class, int.class))
                    .asType(MethodType.methodType(Object.class, FBORenderSnow.class, int.class, IsoChunk.class, int.class));
            } catch (ReflectiveOperationException error) {
                System.err.println("[PZOptPreloader] snow-track layering unavailable: " + error);
            }
            UPDATE = update;
            GRID = grid;
            X = x;
            Y = y;
            FRACTION = fraction;
            TEXTURES = textures;
            TYPES = types;
        }
    }
}
