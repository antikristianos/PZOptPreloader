package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.util.Arrays;
import net.bytebuddy.jar.asm.*;
import zombie.iso.IsoObject;
import zombie.iso.objects.IsoTree;
import zombie.iso.sprite.IsoSprite;

/** Separate ground AO cast by shrubs from other blockers in the existing vegetation mask. */
public final class BushContactAo {
    static final String JOB = "pzopt/ChunkAo$Job";
    private static final String CHUNK = TreeCanopyAo.TARGET;
    private static final String HELPER = "antikristianos/pzoptpreloader/BushContactAo";
    private static final String MASK = "vegetationMask([ILzombie/iso/IsoChunk;II)Z";
    private static final int NATIVE_WORDS = 32;
    private static final int BARE_WORD = 56;
    private static final int ANY_BUSH = 80;
    private static final String EROSION = "f_bushes_1_";

    private BushContactAo() { }

    private static int bushTile(String name) {
        if (name == null || !name.startsWith(EROSION)) return -1;
        try {
            return Integer.parseInt(name, EROSION.length(), name.length(), 10);
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static boolean shrub(IsoSprite sprite) {
        if (sprite == null || sprite.solidfloor) return false;
        String name = sprite.getName();
        int tile = bushTile(name);
        return sprite.isBush || (tile >= 0 && tile < 32) || "d_generic_1_86".equals(name);
    }

    static boolean bare(IsoObject bush) {
        int tile = bushTile(bush.getSprite().getName());
        if (tile < 0 || tile >= 32) return false;
        int base = tile & 15;
        int summerLeaf = 64 + (base & 7) + (base < 8 ? 0 : 32);
        var attached = bush.getAttachedAnimSprite();
        if (attached != null) {
            for (int i = 0; i < attached.size(); i++) {
                var instance = attached.get(i);
                var overlay = instance == null ? null : instance.getParentSprite();
                int overlayTile = overlay == null ? -1 : bushTile(overlay.getName());
                if (overlayTile == base + 32 || overlayTile == base + 48 || overlayTile == summerLeaf) return false;
            }
        }
        return true;
    }

    public static void mark(int[] mask, int level, int x, int y, IsoObject object) {
        if (x < 0 || x >= 16 || y < 0 || y >= 16 || !shrub(object.getSprite())) return;
        var square = object.getSquare();
        if (square == null) return;
        var objects = square.getObjects();
        for (int i = 0; i < objects.size(); i++) {
            IsoObject neighbour = objects.get(i);
            IsoSprite sprite = neighbour.getSprite();
            if (neighbour != object && sprite != null && !sprite.solidfloor
                && (neighbour instanceof IsoTree || !shrub(sprite))) return;
        }
        int bit = y * 16 + x;
        int offset = bare(object) ? BARE_WORD : NATIVE_WORDS;
        mask[offset + level * 8 + (bit >> 5)] |= 1 << (bit & 31);
        mask[ANY_BUSH] = 1;
    }

    public static boolean finishMask(boolean marked, int[] mask, boolean nativeWanted) {
        if (!nativeWanted) Arrays.fill(mask, 0, NATIVE_WORDS, 0);
        return (nativeWanted && marked) || mask[ANY_BUSH] != 0;
    }

    static byte[] patch(String name, byte[] bytes) throws IOException {
        boolean job = name.equals(JOB);
        var methods = Compatibility.methods(bytes);
        if (job ? !"e61405fa5a1f4fd441c68633ea33079841ac72d460a610f91e2db79399858ffc".equals(methods.get("<init>()V"))
            : !"83b7d14d1676e739de56bd03d93afdee4850e4201041cf70a066ad3e949faf36".equals(methods.get(MASK)))
            throw new IOException("Unreviewed bush AO mask " + name);
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] sites = new int[4];
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String desc, String signature, String[] exceptions) {
                MethodVisitor out = super.visitMethod(access, method, desc, signature, exceptions);
                if (job && method.equals("<init>")) return new MethodVisitor(Opcodes.ASM9, out) {
                    @Override
                    public void visitIntInsn(int op, int operand) {
                        if (op == Opcodes.BIPUSH && operand == NATIVE_WORDS && sites[0]++ == 0)
                            operand = ANY_BUSH + 1; // The pinned constructor first allocates veg, then its three other 32-word arrays.
                        super.visitIntInsn(op, operand);
                    }
                };
                return new MethodVisitor(Opcodes.ASM9, out) {
                    @Override
                    public void visitMethodInsn(int op, String owner, String called, String type, boolean itf) {
                        if ((method.equals("context") || method.equals("runMask")) && owner.equals(CHUNK)
                            && called.equals("vegetationWanted") && type.equals("()Z")) {
                            super.visitFieldInsn(Opcodes.GETSTATIC, "pzopt/Config", "AO", "Z");
                            sites[1]++;
                            return;
                        }
                        super.visitMethodInsn(op, owner, called, type, itf);
                        if ((method + desc).equals(MASK) && owner.equals(CHUNK) && called.equals("markVegetation")
                            && type.equals("([IIII)Z") && ++sites[2] == 3) {
                            super.visitVarInsn(Opcodes.ALOAD, 0);
                            super.visitVarInsn(Opcodes.ILOAD, 9);
                            super.visitVarInsn(Opcodes.ILOAD, 11);
                            super.visitVarInsn(Opcodes.ILOAD, 5);
                            super.visitInsn(Opcodes.ISUB);
                            super.visitVarInsn(Opcodes.ILOAD, 10);
                            super.visitVarInsn(Opcodes.ILOAD, 6);
                            super.visitInsn(Opcodes.ISUB);
                            super.visitVarInsn(Opcodes.ALOAD, 15);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HELPER, "mark", "([IIIILzombie/iso/IsoObject;)V", false);
                        }
                    }

                    @Override
                    public void visitInsn(int op) {
                        if (op == Opcodes.IRETURN && (method + desc).equals(MASK)) {
                            super.visitVarInsn(Opcodes.ALOAD, 0);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, CHUNK, "vegetationWanted", "()Z", false);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HELPER, "finishMask", "(Z[IZ)Z", false);
                            sites[3]++;
                        }
                        super.visitInsn(op);
                    }
                };
            }
        }, 0);
        if (!Arrays.equals(sites, job ? new int[]{4, 0, 0, 0} : new int[]{0, 2, 3, 2}))
            throw new IOException("Unexpected bush AO instruction inventory " + Arrays.toString(sites));
        return writer.toByteArray();
    }

    static String shader(String source) {
        source = TreeCanopyAo.replaceOnce(source, "uniform uint veg[32];", "uniform uint veg[81];");
        source = TreeCanopyAo.replaceOnce(source, "bool leafAt(vec2 c, float depth, float ys) {", """
            uint popc(uint v);
            int pzBushAt(vec3 s) {
                ivec2 tile = ivec2(floor(s.xy));
                if (any(lessThan(tile, ivec2(0))) || any(greaterThanEqual(tile, ivec2(16)))
                    || abs(s.z - floor(s.z + 0.5)) <= 0.06) return 0;
                int bit = tile.y * 16 + tile.x;
                uint flag = 1u << uint(bit & 31);
                int word = clamp(int(floor(s.z + 0.05)), 0, 2) * 8 + (bit >> 5);
                if ((veg[32 + word] & flag) != 0u) return 1;
                return (veg[56 + word] & flag) != 0u ? 2 : 0;
            }
            vec2 pzBushSectors(uint hard, uvec2 bush) {
                return vec2(float(popc(bush.x & ~hard)), float(popc(bush.y & ~(hard | bush.x))));
            }
            float pzBushAo(float ao, float vis, float wsum, float strength, vec2 occluded) {
                float hits = occluded.x + occluded.y;
                if (hits <= 0.0 || wsum <= 0.0) return ao;
                float withoutBush = clamp(1.0 - (1.0 - (vis + hits) / wsum) * strength, 0.0, 1.0);
                return mix(withoutBush, ao, dot(occluded, vec2(0.5, 0.25)) / hits);
            }
            bool leafAt(vec2 c, float depth, float ys) {
            """.stripTrailing());
        int aoStart = source.indexOf("bool roofAo = mode.w > 0.5");
        if (aoStart < 0) throw new IllegalStateException("Unsupported native ground AO loop");
        String header = source.substring(0, aoStart);
        source = TreeCanopyAo.replaceOnce(source.substring(aoStart), "bool roofAo = mode.w > 0.5",
            "bool pzBushes = g > 0.94 && iso1.w > 0.5 && veg[80] != 0u;\n"
            + "   vec2 pzBushOccluded = vec2(0.0);\n   bool roofAo = mode.w > 0.5");
        source = TreeCanopyAo.replaceOnce(source, "for (int side = 0; side < 2; side++) {",
            "uvec2 pzBushMask = uvec2(0u);\n      for (int side = 0; side < 2; side++) {");
        source = TreeCanopyAo.replaceOnce(source, "mask |= sectors(min(uF, uB), max(uF, uB));", """
            uint covered = sectors(min(uF, uB), max(uF, uB));
            int bush = pzBushes ? pzBushAt(squareAt(sp, sd, ys)) : 0;
            if (bush == 1) pzBushMask.x |= covered;
            else if (bush == 2) pzBushMask.y |= covered;
            else mask |= covered;
            """.stripTrailing());
        source = TreeCanopyAo.replaceOnce(source, "vis += (1.0 - float(popc(mask)) / 32.0) * pnl;",
            "pzBushOccluded += pzBushSectors(mask, pzBushMask) * (pnl / 32.0);\n"
            + "      mask |= pzBushMask.x | pzBushMask.y;\n      vis += (1.0 - float(popc(mask)) / 32.0) * pnl;");
        return header + TreeCanopyAo.replaceOnce(source, "if (mode.w > 1.5) ao = roofAo ? 0.25 : 1.0;",
            "ao = pzBushAo(ao, vis, wsum, sk, pzBushOccluded);\n   if (mode.w > 1.5) ao = roofAo ? 0.25 : 1.0;");
    }
}
