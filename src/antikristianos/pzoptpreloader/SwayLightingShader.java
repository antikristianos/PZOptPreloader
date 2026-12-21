package antikristianos.pzoptpreloader;

/** Keep the lighting projection stable across the edge of a wind-displaced sprite. */
public final class SwayLightingShader {
    static final String PHYSICAL_REPLAY = "pzOptSwayPhysicalReplay";
    private static final String NATIVE_COLOUR_FETCH =
        "vec4 pzSwFetch(sampler2D s, vec2 uv) { return textureLod(s, uv, pzSwLod); }";
    private static final String FILTERED_COLOUR_FETCH = """
        vec4 pzSwFetch(sampler2D s, vec2 uv) {
            vec4 colour = textureLod(s, uv, pzSwLod);
            vec2 texel = 1.0 / vec2(textureSize(s, 0));
            if (pzSwLod > 0.0 || colour.a < 0.01 || all(lessThan(abs(uv - texCoord.st), 0.125 * texel)))
                return colour;
            vec2 halfTexel = 0.5 * texel;
            vec4 a = textureLod(s, uv + vec2(-halfTexel.x, -halfTexel.y), pzSwLod);
            vec4 b = textureLod(s, uv + vec2( halfTexel.x, -halfTexel.y), pzSwLod);
            vec4 c = textureLod(s, uv + vec2(-halfTexel.x,  halfTexel.y), pzSwLod);
            vec4 d = textureLod(s, uv + vec2( halfTexel.x,  halfTexel.y), pzSwLod);
            vec4 coverage = vec4(a.a, b.a, c.a, d.a);
            if (any(greaterThan(abs(coverage - colour.a), vec4(0.01)))) return colour;
            return vec4(0.25 * (a.rgb + b.rgb + c.rgb + d.rgb), colour.a);
        }
        """;

    private SwayLightingShader() { }

    public static String stabilize(String source) {
        if (!source.contains("void pzSway()")) {
            return source;
        }
        // A small box filter suppresses shimmer in continuous coverage without changing the silhouette.
        return stabilizeProjection(source).replace(NATIVE_COLOUR_FETCH, FILTERED_COLOUR_FETCH);
    }

    static String keepPhysicalReplayStill(String source) {
        String sway = "void pzSway() {";
        String initialization = "pzSwLod = pzSwOn.w;";
        if (!source.contains(sway) || !source.contains(initialization) || source.contains(PHYSICAL_REPLAY)) {
            return source;
        }
        return source.replace(sway, "uniform int " + PHYSICAL_REPLAY + ";\n" + sway)
            .replace(initialization, initialization + "\n   if (" + PHYSICAL_REPLAY + " != 0) return;");
    }

    public static String stabilizeProjection(String source) {
        if (!source.contains("void pzSway()") || !source.contains("vec3 pplPos(")) {
            return source;
        }

        // The samples follow the sprite. Their projection derivatives must still describe the chunk quad.
        if (source.contains("float zty = pzSwT.t * float(textureSize(DEPTH, 0).y);")) {
            source = source.replace("float zwy = dFdy(zty);",
                "float zwy = dFdy(texCoord.t) * float(textureSize(DEPTH, 0).y);");
        }
        if (source.contains("pplTt = pzSwT.st * vec2(textureSize(DEPTH, 0));")) {
            source = source.replace("dFdx(pplTt)", "(dFdx(texCoord.st) * vec2(textureSize(DEPTH, 0)))")
                .replace("dFdy(pplTt)", "(dFdy(texCoord.st) * vec2(textureSize(DEPTH, 0)))");
        }
        return source;
    }
}
