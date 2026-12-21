package antikristianos.pzoptpreloader;

/** Blend voxel and native lighting across the occupancy cells around a tree crown. */
final class VoxelCanopyShader {
    private static final String PIXEL_LIGHT = "vec3 vxlPixel(vec3 P, vec3 n, float lz, vec3 Ln) {";
    private static final String CROWN_GATE = """
           if (n.z < 0.95 || P.z - lz > 0.12) {
              ivec2 cs = ivec2(floor(P.xy)) + ivec2(vxlMap.xy);
              if ((texelFetch(vxlE, ivec3(cs & (int(vxlWin.z) - 1), int(lz - vxlWin.w)), 0).r & 16u) != 0u) return Ln;
           }
        """.stripTrailing();
    private static final String WEIGHT =
        "vxlW = clamp(2.0 * T1.a, 0.0, 1.0) * clamp((edge - 1.0) / 4.0, 0.0, 1.0);";

    private static final String CROWN_SAMPLE = """
        float pzOptCrownCell(ivec2 square, int slice) {
           return float((texelFetch(vxlE, ivec3(square & (int(vxlWin.z) - 1), slice), 0).r & 16u) != 0u);
        }

        """;
    private static final String CROWN_BLEND = """
           // Keep the native fallback for a receiver fully inside a dense crown.
           float pzCrownVoxelWeight = 1.0;
           float pzAbove = P.z - lz;
           float pzCanopy = max(1.0 - smoothstep(0.75, 0.98, n.z), smoothstep(0.04, 0.30, pzAbove));
           if (pzCanopy > 0.0) {
              vec2 position = P.xy + vxlMap.xy - 0.5;
              ivec2 square = ivec2(floor(position));
              vec2 fraction = fract(position);
              int slice = int(lz - vxlWin.w);
              float south = mix(pzOptCrownCell(square, slice), pzOptCrownCell(square + ivec2(1, 0), slice), fraction.x);
              float north = mix(pzOptCrownCell(square + ivec2(0, 1), slice),
                                pzOptCrownCell(square + ivec2(1, 1), slice), fraction.x);
              float crown = mix(south, north, fraction.y);
              // Retain more of the native fill close to a crown so one lit sample cannot darken a whole leaf.
              float crownEdge = 1.0 - crown;
              pzCrownVoxelWeight -= (1.0 - crownEdge * crownEdge) * pzCanopy;
              if (pzCrownVoxelWeight <= 0.001) return Ln;
           }
        """.stripTrailing();

    private VoxelCanopyShader() { }

    static String smoothLighting(String source) {
        if (!source.contains("#define PPL_VOXEL") || !once(source, PIXEL_LIGHT)
                || !once(source, CROWN_GATE) || !once(source, WEIGHT)) {
            return source;
        }
        return source.replace(PIXEL_LIGHT, CROWN_SAMPLE + PIXEL_LIGHT)
            .replace(CROWN_GATE, CROWN_BLEND)
            .replace(WEIGHT, WEIGHT + "\n   vxlW *= pzCrownVoxelWeight;");
    }

    private static boolean once(String source, String text) {
        int first = source.indexOf(text);
        return first >= 0 && first == source.lastIndexOf(text);
    }
}
