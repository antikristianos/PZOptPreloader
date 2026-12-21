package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import net.bytebuddy.jar.asm.*;
import zombie.iso.objects.IsoTree;

/** Preserve part of the skylight absorbed by seasonal tree crowns in PZO's voxel lighting. */
public final class VoxelCanopySky {
    private static final String OCCUPANCY = "pzopt/GodRays";
    private static final String VOXEL = "pzopt/VoxelLight";
    private static final String HELPER = "antikristianos/pzoptpreloader/VoxelCanopySky";
    private static final int BARE_EXTERIOR_CROWN = 0x80000000;
    private static final int ROOM = 32 | 0x7fff0000;

    static final String SKY_LOSS = """
        void pzSkyCanopy(inout vec2 canopy, uint voxel, float visibility) {
            if (visibility >= 1.0) return;
            float lost = canopy.x * (1.0 - visibility);
            bool exterior = (voxel & 32u) == 0u;
            canopy.x -= lost;
            if (exterior) canopy.y += lost * ((voxel & 2147483648u) != 0u ? 0.75 : 0.5);
        }

        """;

    private VoxelCanopySky() { }

    public static float seasonalHeight(float height, IsoTree tree) {
        var sprite = tree.getSprite();
        return sprite != null && TreeCanopyAo.bareDeciduous(tree, sprite.getName()) ? -height : height;
    }

    public static int markExteriorCrown(int cell, float height) {
        // Interior occupancy retains all sixteen bits of the native room ID.
        if ((cell & ROOM) != 0) return cell;
        return height < 0.0f ? cell | BARE_EXTERIOR_CROWN : cell & ~BARE_EXTERIOR_CROWN;
    }

    static byte[] patch(String name, byte[] input) throws IOException {
        boolean occupancy = name.equals(OCCUPANCY);
        if (!occupancy && !name.equals(VOXEL)) return input;
        String expected = occupancy
            ? "6ff4f500485958c49ccb80f44b38c223bec1526667599d6c830159b160822dc6"
            : "91d6ea4019165c3a2dbd18badaac432b470f0157b2410ca060f42c30349c2b82";
        try {
            if (!expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input))))
                throw new IOException("Unreviewed seasonal skylight input: " + name);
        } catch (NoSuchAlgorithmException error) {
            throw new IOException(error);
        }

        var reader = new ClassReader(input);
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] sites = new int[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String desc, String sign, String[] errors) {
                var out = super.visitMethod(access, method, desc, sign, errors);
                if (occupancy && method.equals("trees")) return new MethodVisitor(Opcodes.ASM9, out) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String called, String type, boolean itf) {
                        super.visitMethodInsn(opcode, owner, called, type, itf);
                        if (!owner.equals(OCCUPANCY) || !called.equals("treeLevels")) return;
                        super.visitVarInsn(Opcodes.ALOAD, 7);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, HELPER, "seasonalHeight", "(FLzombie/iso/objects/IsoTree;)F", false);
                        sites[0]++;
                    }
                };
                if (occupancy && method.equals("crowns")) return new MethodVisitor(Opcodes.ASM9, out) {
                    @Override
                    public void visitVarInsn(int opcode, int slot) {
                        if (opcode == Opcodes.FSTORE && slot == 10) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", "abs", "(F)F", false);
                            sites[0]++;
                        }
                        super.visitVarInsn(opcode, slot);
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (opcode == Opcodes.IASTORE) {
                            super.visitVarInsn(Opcodes.ALOAD, 8);
                            super.visitVarInsn(Opcodes.ILOAD, 9);
                            super.visitInsn(Opcodes.ICONST_3);
                            super.visitInsn(Opcodes.IADD);
                            super.visitInsn(Opcodes.FALOAD);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HELPER, "markExteriorCrown", "(IF)I", false);
                            sites[0]++;
                        }
                        super.visitInsn(opcode);
                    }
                };
                if (!occupancy && method.equals("<clinit>")) return new MethodVisitor(Opcodes.ASM9, out) {
                    @Override
                    public void visitFieldInsn(int opcode, String owner, String field, String type) {
                        String adapter = switch (field) {
                            case "TRACE_GLSL" -> "addSkyTrace";
                            case "INJECT_CS" -> "injectSky";
                            case "CASCADE_CS" -> "cascadeSky";
                            default -> null;
                        };
                        if (opcode == Opcodes.PUTSTATIC && owner.equals(VOXEL) && adapter != null) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, HELPER, adapter, "(Ljava/lang/String;)Ljava/lang/String;", false);
                            sites[0]++;
                        }
                        super.visitFieldInsn(opcode, owner, field, type);
                    }
                };
                return out;
            }
        }, 0);
        if (sites[0] != 3) throw new IOException("Unexpected seasonal skylight patch sites: " + name);
        return writer.toByteArray();
    }

    public static String addSkyTrace(String source) {
        int start = source.indexOf("float trace(vec3 p, vec3 q)");
        int end = source.indexOf("vec3 traceHit(", start);
        if (start < 0 || end <= start) throw new IllegalStateException("Missing native voxel trace");
        String sky = source.substring(start, end)
            .replace("float trace(vec3 p, vec3 q)", "float pzTraceSky(vec3 p, vec3 q)")
            .replace("float T = 1.0, t = 0.0;", "float T = 1.0, t = 0.0;\n   vec2 canopy = vec2(1.0, 0.0);")
            .replace("if (a1 > a0) T *= exp(-uOpt.y * float(cr) / 15.0 * (a1 - a0));",
                     "if (a1 > a0) pzSkyCanopy(canopy, o, exp(-uOpt.y * float(cr) / 15.0 * (a1 - a0)));")
            .replace("return T;", "return T * (canopy.x + canopy.y);");
        return source + "\n" + SKY_LOSS + sky;
    }

    public static String injectSky(String source) {
        source = TreeCanopyAo.replaceOnce(source,
            "float t0 = trace(c0, c0 + vec3(dir.xy * 3.0, dir.z * 3.0 / uOpt.w));",
            "float t0 = pzTraceSky(c0, c0 + vec3(dir.xy * 3.0, dir.z * 3.0 / uOpt.w));");
        source = TreeCanopyAo.replaceOnce(source, "sky += w * trace(c0, q);", "sky += w * pzTraceSky(c0, q);");
        source = TreeCanopyAo.replaceOnce(source, "float sky = 0.0;", "float sky = 0.0;\n   vec2 canopy = vec2(0.0);");
        source = TreeCanopyAo.replaceOnce(source, "sky = 1.0 - 0.7 * float((o >> 8) & 15u) / 15.0;",
            "canopy.x = 1.0;\n      pzSkyCanopy(canopy, o, 1.0 - 0.7 * float((o >> 8) & 15u) / 15.0);");
        source = TreeCanopyAo.replaceOnce(source, "if ((a & 65u) != 0u) { sky = 0.0; break; }",
            "if ((a & 65u) != 0u) { canopy = vec2(0.0); break; }");
        source = TreeCanopyAo.replaceOnce(source, "sky *= 1.0 - 0.7 * float((a >> 8) & 15u) / 15.0;",
            "pzSkyCanopy(canopy, a, 1.0 - 0.7 * float((a >> 8) & 15u) / 15.0);");
        return TreeCanopyAo.replaceOnce(source, "imageStore(outS, s, vec4(A.rgb * A.a * uOpt2.z, sky));",
            "imageStore(outS, s, vec4(A.rgb * A.a * uOpt2.z, sky + canopy.x + canopy.y));");
    }

    public static String cascadeSky(String source) {
        return TreeCanopyAo.replaceOnce(source, "v[k] = trace(a, q);", "v[k] = pzTraceSky(a, q);");
    }
}