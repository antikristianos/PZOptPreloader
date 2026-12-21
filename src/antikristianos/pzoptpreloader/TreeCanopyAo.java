package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import net.bytebuddy.jar.asm.*;
import zombie.iso.objects.IsoTree;

/** Scale PZO's vertical canopy AO using the seasonal leaf overlay rather than the camera fade. */
public final class TreeCanopyAo {
    static final String TARGET = "pzopt/ChunkAo";
    private static final String HELPER = "antikristianos/pzoptpreloader/TreeCanopyAo";
    private static final String CACHE = "chunkTreeEntry(Lzombie/iso/IsoChunk;)[Ljava/lang/Object;";
    private static final String NEAR = "collectTrees(Lpzopt/ChunkAo$Job;Lzombie/iso/IsoChunk;II)I";
    private static final String FAR = "farTrees(Lpzopt/ChunkAo$Job;Lzombie/iso/IsoChunk;IIII)I";
    private static final Map<String, String> PINS = Map.of(
        CACHE, "4fafb08327c398a26f7dd4cda83df5317f7671f649d10f9ef9ff4322404415f6",
        NEAR, "d86087708cf2a3ab8ea7bec6adaecd43fcd3df52d92aca6f862d4b8f7d9c7163",
        FAR, "f50adeb3bab17fb533ff71d69b42b1ce93b6f1bd9aeeb094e3dc7d7f775c8a7c"
    );
    private static final List<String> DECIDUOUS = List.of(
        "e_riverbirch", "e_cockspurhawthorn", "e_dogwood", "e_carolinasilverbell",
        "e_yellowwood", "e_easternredbud", "e_redmaple", "e_americanlinden"
    );

    // Native dimensions are below these strides. Cache the stage without changing the array shape.
    private static final float HEIGHT_STRIDE = 8.0f;
    private static final float RADIUS_STRIDE = 2.0f;

    private TreeCanopyAo() { }

    private static boolean deciduous(String name) {
        for (String species : DECIDUOUS) {
            if (name.startsWith(species) && (name.startsWith("_1_", species.length())
                || name.startsWith("JUMBO_1_", species.length()) || name.startsWith("JUMBOXL_1_", species.length())
                || name.startsWith("JUMBOXXL_1_", species.length()))) return true;
        }
        return false;
    }

    public static float cacheSize(float size, IsoTree tree) {
        var sprite = tree.getSprite();
        String name = sprite == null ? null : sprite.getName();
        int youth = sprite != null && size == 1.0f ? Math.max(0, 4 - tree.getSize()) : 0;
        float cached = size + HEIGHT_STRIDE * youth;
        // The native cache compares this tuple to detect changes and refresh the neighbouring chunks.
        return bareDeciduous(tree, name) ? -cached : cached;
    }

    static boolean bareDeciduous(IsoTree tree, String name) {
        if (name == null || !deciduous(name)) return false;
        int tile = name.lastIndexOf('_') + 1;
        var attached = tree.getAttachedAnimSprite();
        if (attached != null) {
            for (int i = 0; i < attached.size(); i++) {
                var instance = attached.get(i);
                var overlay = instance == null ? null : instance.getParentSprite();
                String overlayName = overlay == null ? null : overlay.getName();
                if (overlayName != null && !name.equals(overlayName)
                    && overlayName.regionMatches(0, name, 0, tile)) return false;
            }
        }
        return true;
    }

    public static float nativeHeight(float cached) {
        return Math.abs(cached) % HEIGHT_STRIDE;
    }

    public static float aoRadius(float nativeRadius, float cached) {
        int youth = (int) (Math.abs(cached) / HEIGHT_STRIDE);
        return Math.copySign(nativeRadius + RADIUS_STRIDE * youth, cached);
    }

    static byte[] patch(byte[] bytes) throws IOException {
        Map<String, String> actual = Compatibility.methods(bytes);
        for (var entry : PINS.entrySet()) {
            if (!entry.getValue().equals(actual.get(entry.getKey())))
                throw new IOException("Unreviewed canopy AO method " + entry.getKey());
        }
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] sites = new int[6];
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] exceptions) {
                MethodVisitor out = super.visitMethod(access, method, desc, sig, exceptions);
                String key = method + desc;
                return new MethodVisitor(Opcodes.ASM9, out) {
                    boolean arrayLoad;
                    boolean radiusStore;
                    int treeFields;

                    @Override
                    public void visitMethodInsn(int op, String owner, String called, String type, boolean itf) {
                        super.visitMethodInsn(op, owner, called, type, itf);
                        if (key.equals(CACHE) && op == Opcodes.INVOKESTATIC && owner.equals(TARGET)
                            && called.equals("treeLevels") && type.equals("(Lzombie/iso/objects/IsoTree;)F")) {
                            super.visitVarInsn(Opcodes.ALOAD, 10);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HELPER, "cacheSize",
                                "(FLzombie/iso/objects/IsoTree;)F", false);
                            sites[0]++;
                        }
                    }

                    @Override
                    public void visitVarInsn(int op, int slot) {
                        if (arrayLoad && op == Opcodes.FSTORE && ((key.equals(NEAR) && (slot == 35 || slot == 36))
                            || (key.equals(FAR) && slot == 10))) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HELPER, "nativeHeight", "(F)F", false);
                            sites[key.equals(FAR) ? 2 : 1]++;
                        }
                        super.visitVarInsn(op, slot);
                    }

                    @Override
                    public void visitFieldInsn(int op, String owner, String field, String type) {
                        if (key.equals(NEAR) && op == Opcodes.GETFIELD && owner.equals("pzopt/ChunkAo$Job") && field.equals("treeB")) {
                            radiusStore = treeFields++ == 0;
                            sites[3]++;
                        }
                        if (key.equals("<clinit>()V") && op == Opcodes.PUTSTATIC && owner.equals(TARGET) && field.equals("AO_FRAG")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HELPER, "shader", "(Ljava/lang/String;)Ljava/lang/String;", false);
                            sites[5]++;
                        }
                        super.visitFieldInsn(op, owner, field, type);
                    }

                    @Override
                    public void visitInsn(int op) {
                        arrayLoad = op == Opcodes.FALOAD;
                        if (radiusStore && op == Opcodes.FASTORE) {
                            // Redistribute stage and leaf state into the radius used by the AO shader.
                            super.visitVarInsn(Opcodes.ALOAD, 27);
                            super.visitVarInsn(Opcodes.ILOAD, 30);
                            super.visitInsn(Opcodes.ICONST_3);
                            super.visitInsn(Opcodes.IADD);
                            super.visitInsn(Opcodes.FALOAD);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HELPER, "aoRadius", "(FF)F", false);
                            radiusStore = false;
                            sites[4]++;
                        }
                        super.visitInsn(op);
                    }
                };
            }
        }, 0);
        if (!java.util.Arrays.equals(sites, new int[]{1, 2, 1, 4, 1, 1}))
            throw new IOException("Unexpected canopy AO instruction inventory " + java.util.Arrays.toString(sites));
        return writer.toByteArray();
    }

    public static String shader(String source) {
        String geometry = "vec3 k = vec3(treeA[i].w, treeA[i].w, treeB[i].x);";
        String vertical = "1.0 - exp(-sunTree.y * crownPath(P, vec3(0.0, 0.0, 1.0)))";
        source = replaceOnce(source, "float crownChord(int i, vec3 o, vec3 r) {", "float crownChord(int i, vec3 o, vec3 r, float widthScale) {");
        source = replaceOnce(source, geometry, "vec3 k = vec3(vec2(treeA[i].w * widthScale), mod(abs(treeB[i].x), 2.0));");
        source = replaceOnce(source, "path += crownChord(i, P, sunWorld.xyz);", "path += crownChord(i, P, sunWorld.xyz, 1.0);");
        source = replaceOnce(source, vertical, "pzCanopyAo(P)");
        int start = source.indexOf("float crownPath(");
        int end = source.indexOf("float treeShade(", start);
        if (start < 0 || end <= start || source.indexOf("crownPath(", start + "float crownPath(".length()) >= 0)
            throw new IllegalStateException("Unsupported native vertical crown shader");
        String seasonal = source.substring(0, start) + """
            float pzCanopyAo(vec3 p) {
                float depth = 0.0;
                float weighted = 0.0;
                int n = int(sunTree.z + 0.5);
                for (int i = 0; i < 32; i++) {
                    if (i >= n) break;
                    float youth = floor(abs(treeB[i].x) / 2.0);
                    float chord = crownChord(i, p, vec3(0.0, 0.0, 1.0), 1.0 - 0.2 * youth);
                    depth += chord;
                    weighted += chord * (treeB[i].x < 0.0 ? 0.25 : 0.5);
                }
                return depth > 0.0 ? (1.0 - exp(-sunTree.y * depth)) * (weighted / depth) : 0.0;
            }
            """ + source.substring(end);
        return BushContactAo.shader(seasonal);
    }

    static String replaceOnce(String source, String before, String after) {
        int match = source.indexOf(before);
        if (match < 0 || match != source.lastIndexOf(before))
            throw new IllegalStateException("Unexpected native canopy shader expression: " + before);
        return source.substring(0, match) + after + source.substring(match + before.length());
    }
}
