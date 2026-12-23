package antikristianos.pzoptpreloader;

import java.util.IdentityHashMap;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import zombie.core.textures.Texture;

/** Select the material for each of PZO's 16 x 16 state samples before computing sinkage. */
public final class SnowTrackStamp {
    private static final int LIMIT = 48;
    private static final IdentityHashMap<Texture,Integer> INDEX = new IdentityHashMap<>();
    private record Page(int id, int[] rects) {}
    private static volatile Page page;
    private static Page uploaded;
    private static int program, previous = -1;

    private SnowTrackStamp() {}

    // Game thread. Publish immutable rectangles only when a new snow piece appears.
    private static int sprite(Texture texture) {
        if (texture == null) return 0;
        if (!texture.isReady() || texture.getID() <= 0) return -1;
        int id = texture.getID();
        Page current = page;
        if (current != null && id != current.id) return -1;
        Integer known = INDEX.get(texture);
        if (known != null) return known;
        int next = INDEX.size() + 1;
        if (next > LIMIT) return -1;
        int[] rects = current == null ? new int[LIMIT * 2] : current.rects.clone();
        if (!SnowTrackMask.rect(rects, 2 * (next - 1), texture, 0)) return -1;
        INDEX.put(texture, next);
        page = new Page(id, rects);
        return next;
    }

    // Only the high half of cell.w is material data. Preserve the low half for the
    // primitive count. The marker, dry material and two 6-bit indices fit 16 bits.
    static int encode(int word, Texture[] layers) {
        int a = sprite(layers[0]), b = sprite(layers[1]);
        if (a < 0 || b < 0 || (a | b) == 0) return word;
        return 0x80000000 | ((word >>> 24) << 28) | (b << 22) | (a << 16) | (word & 65535);
    }

    // The pinned program uses image unit 0 and SSBOs 1..3. The atlas is a regular
    // texture sampler. Restore its binding on every native cleanup path.
    public static void begin(int id) {
        Page current = page;
        if (current == null) return;
        if (program != id || uploaded != current) {
            int loc = GL20.glGetUniformLocation(id, "plStampRects[0]");
            if (loc < 0) return;
            GL20.glUniform2iv(loc, current.rects);
            uploaded = current;
            program = id;
        }
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE5);
        previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, current.id);
        GL13.glActiveTexture(active);
    }

    public static void end() {
        if (previous < 0) return;
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE5);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
        GL13.glActiveTexture(active);
        previous = -1;
    }

    public static String shader(String source) {
        String select = """
            layout(binding = 5) uniform sampler2D plStampAtlas;
            uniform ivec2 plStampRects[48];
            """ + SnowTrackMask.layerShader() + """
            int plStampMaterial(uint packedCell, ivec2 local) {
                if ((packedCell & 0x80000000u) == 0u) return int(packedCell >> 24);
                int dry = int(packedCell >> 28) & 7;
                int a = int(packedCell >> 16) & 63;
                int b = int(packedCell >> 22) & 63;
                vec2 d = (vec2(local) + 0.5) / GS_TPS;
                vec2 point = vec2(63.0 + 64.0 * (d.x-d.y), 192.0 + 32.0 * (d.x+d.y));
                float cover = a == 0 ? 0.0 : plLayer(plStampAtlas, plStampRects[a-1], point);
                if (b != 0) cover += (1.0-cover) * plLayer(plStampAtlas, plStampRects[b-1], point);
                return cover >= 0.5 ? 5 : dry;
            }
            """;
        source = SnowTrackTint.replace(source, "void main() {", select + "void main() {");
        return SnowTrackTint.replace(source, "int mat = int(cell.w >> 24);",
            "int mat = plStampMaterial(cell.w, ivec2(gl_LocalInvocationID.xy));");
    }
}
