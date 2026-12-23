package antikristianos.pzoptpreloader;

import java.nio.IntBuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import zombie.core.textures.Texture;

/** Native ground and snow coverage travel with the pooled material rows. */
public final class SnowTrackMask {
    // Words 0..7 are PZO's material rows. One atlas ID and two cropped sprites per square follow.
    static final int ATLAS = 8, BASE = 9, GROUND = BASE + 64 * 4, WORDS = GROUND + 1 + 64 * 8;
    private static final int UNIT = 5; // state and real-time mirror use 3 and 4
    private static final IntBuffer RECTS = BufferUtils.createIntBuffer(64 * 8); // render thread

    private SnowTrackMask() {}

    static void tile(int[] packet, int x, int y, Texture[] layers, int ground) {
        int first = BASE + 4 * (x + y * 8);
        for (int layer = 0; layer < 2; layer++) {
            Texture sprite = layers[layer];
            if (sprite == null || !sprite.isReady()) continue;
            int id = sprite.getID();
            if (id <= 0 || (packet[ATLAS] != 0 && packet[ATLAS] != id)) continue;
            if (rect(packet, first + 2 * layer, sprite, 0)) packet[ATLAS] = id;
        }
        // Snow atlas coordinates use only 28 bits. Keep the uncovered material even
        // when only the second snow sprite exists. Code 11 remains draw-local.
        packet[first] |= ground << 28;
        int material = (packet[first + 1] | packet[first + 3]) == 0 ? ground : 11;
        int shift = x * 4;
        packet[y] = (packet[y] & ~(15 << shift)) | (material << shift);
    }

    static boolean rect(int[] data, int first, Texture sprite, int material) {
        int w = sprite.getWidth(), h = sprite.getHeight();
        int left = (int) sprite.getOffsetX(), top = (int) sprite.getOffsetY();
        if (w < 1 || h < 1 || w > 255 || h > 255 || left < 0 || left > 255 || top < 0 || top > 255) return false;
        int u = Math.round(sprite.getXStart() * sprite.getWidthHW());
        int v = Math.round(sprite.getYStart() * sprite.getHeightHW());
        if (u < 0 || u >= 16384 || v < 0 || v >= 16384) return false;
        data[first] = u | (v << 14) | (material << 28);
        data[first+1] = left | (top << 8) | (w << 16) | (h << 24);
        return true;
    }

    private record Locations(int snow, int snowRects, int ground, int groundRects) {
        Locations(int id) {
            this(GL20.glGetUniformLocation(id,"plSnowAtlas"), GL20.glGetUniformLocation(id,"plSnowRects[0]"),
                 GL20.glGetUniformLocation(id,"plGroundAtlas"), GL20.glGetUniformLocation(id,"plGroundRects[0]"));
        }
    }
    private static final java.util.Map<Integer,Locations> PROGRAMS = new java.util.HashMap<>();

    private static int bind(int unit, int[] packet, int base, int length, int sampler, int rects) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        int old = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL20.glUniform1i(sampler, unit);
        RECTS.clear().put(packet, base + 1, length).flip();
        GL20.glUniform4iv(rects, RECTS);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, packet[base]);
        return old;
    }

    public static void draw(int mode, int first, int count, int program, int[] packet) {
        if (packet[ATLAS] == 0 && packet[GROUND] == 0) {
            GL11.glDrawArrays(mode, first, count);
            return;
        }
        var loc = PROGRAMS.computeIfAbsent(program, Locations::new);
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int oldSnow = -1, oldGround = -1;
        try {
            if (packet[ATLAS] != 0) oldSnow = bind(UNIT,packet,ATLAS,256,loc.snow,loc.snowRects);
            if (packet[GROUND] != 0) oldGround = bind(UNIT+1,packet,GROUND,512,loc.ground,loc.groundRects);
            GL11.glDrawArrays(mode, first, count);
        } finally {
            if (oldGround != -1) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + UNIT + 1);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D,oldGround);
            }
            if (oldSnow != -1) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + UNIT);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D,oldSnow);
            }
            GL13.glActiveTexture(active);
        }
    }

    // Floor sprites at the outside of a cached chunk can extend beyond the exact
    // 8 x 8 diamond. Extend the bake only. Interpolate the same expanded world
    // coordinates so that the track field does not stretch. Screen draws still
    // meet edge to edge and never multiply the same fragment twice.
    public static String bakeVertex(String source) {
        return SnowTrackTint.replace(source, "float ts = uGo.z;", """
            float ts = uGo.z;
            p += sign(p - vec2(4.0)) * (2.0 / (32.0 * ts));
            """);
    }

    static String layerShader() {
        return """
            float plLayer(sampler2D atlas, ivec2 packedRect, vec2 point) {
                if (packedRect.y == 0) return 0.0;
                vec2 offset = vec2(packedRect.y & 255, (packedRect.y >> 8) & 255);
                vec2 size = vec2((packedRect.y >> 16) & 255, (packedRect.y >> 24) & 255);
                vec2 at = point - offset;
                if (any(lessThan(at, vec2(0.0))) || any(greaterThanEqual(at, size))) return 0.0;
                vec2 origin = vec2(packedRect.x & 16383, (packedRect.x >> 14) & 16383);
                vec2 pixel = origin + clamp(at, vec2(0.5), size - 0.5);
                return textureLod(atlas, pixel / vec2(textureSize(atlas, 0)), 0.0).a;
            }
            """;
    }

    public static String shader(String source, boolean realtime) {
        String mask = """
            uniform sampler2D plSnowAtlas;
            uniform ivec4 plSnowRects[64];
            uniform sampler2D plGroundAtlas;
            uniform ivec4 plGroundRects[128];
            """ + layerShader() + """
            // Accumulate in native layer order. Equal materials need only one relief calculation.
            vec3 plFactor(int i, int code) {
                if (code < 11) return gtFactor(vP, code, uLight.xyz, uLight.w, uWeather.x, uWeather.y, uSky);
                vec2 d = vP - vec2(i & 7, i >> 3);
                // The stock 2x floor and snow diamonds are centred at x=63 in
                // the 128-wide sprite. Their last opaque texel is one column
                // left of the mathematical tile edge. Keep subpixel filtering
                // off the transparent padding when the camera is zoomed.
                vec2 p = vec2(64.0 * (d.x - d.y), 32.0 * (d.x + d.y - 1.0));
                if (abs(p.x) + 2.0 * abs(p.y) > 61.5) {
                    p.y = clamp(floor(p.y) + 0.5, -31.5, 31.5);
                    float limit = 63.5 - 2.0 * abs(p.y);
                    p.x = clamp(p.x, -limit, limit);
                }
                vec2 point = vec2(63.0, 224.0) + p;
                float snow = 0.0;
                int ground = 0;
                if (code != 12) {
                    ivec4 r = plSnowRects[i];
                    if (code == 11) ground = int(uint(r.x) >> 28u);
                    float a = plLayer(plSnowAtlas,r.xy,point);
                    snow = a + (1.0-a)*plLayer(plSnowAtlas,r.zw,point);
                }
                vec4 weights = vec4(0.0);
                if (ground != 0 && snow < 1.0) {
                    // Material 9 already received its grass colour beneath the snow.
                    weights[ground == 9 ? 0 : ground - 1] = 1.0 - snow;
                } else if (code != 11 && snow < 1.0) {
                    for (int j=0; j<4; j++) {
                        ivec4 pair = plGroundRects[2*i+(j>>1)];
                        ivec2 r = (j&1)==0 ? pair.xy : pair.zw;
                        if (r.y==0) break;
                        float a = plLayer(plGroundAtlas,r,point);
                        weights *= 1.0-a;
                        weights[(r.x>>28)-1] += a;
                    }
                    weights *= 1.0-snow;
                }
                if (snow == 0.0 && all(equal(weights,vec4(0.0)))) discard;
                vec3 factor = vec3(1.0);
                for (int mat=1; mat<=5; mat++) {
                    float a = mat==5 ? snow : weights[mat-1];
                    if (a > 0.0) {
                        int material = mat == 1 && ground == 9 ? 9 : mat;
                        vec3 f = gtFactor(vP, material, uLight.xyz, uLight.w, uWeather.x, uWeather.y, uSky);
                        factor += a * (clamp(f,0.0,2.0)-1.0);
                    }
                }
                return factor;
            }
            """;
        String call = "gtFactor(vP, m, uLight.xyz, uLight.w, uWeather.x, uWeather.y, uSky)";
        if (source.split(java.util.regex.Pattern.quote(call),-1).length != (realtime ? 3 : 2))
            throw new IllegalStateException("Unexpected track factor sites");
        // Weight the fresh and baked factors before the native ratio is taken.
        source = source.replace(call, "plFactor(i, plCode)");
        source = SnowTrackTint.replace(source, "void main() {", mask + "void main() {");
        String material = "int m = (uMat[w >> 2][w & 3] >> ((i & 7) * 4)) & 15;";
        return SnowTrackTint.replace(source, material, material + "\n   int plCode = m; if (m >= 11 && m <= 13) m = 5;");
    }
}
