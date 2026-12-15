package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.util.Map;
import net.bytebuddy.jar.asm.ClassReader;
import net.bytebuddy.jar.asm.ClassVisitor;
import net.bytebuddy.jar.asm.ClassWriter;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.jar.asm.Opcodes;

/** Admits snowy ground for tracks and keeps worn-grass colour below the native snow. */
final class SnowTrackTintRepair {
    private static final String STATE = "pzopt/GroundState";
    private static final String TRACKS = "pzopt/GroundTracks";
    private static final String RULES = TRACKS + "$1";
    private static final String GLSL = TRACKS + "Glsl";
    private static final String CELL = "zombie/iso/fboRenderChunk/FBORenderCell";
    private static final String TINT = "antikristianos/pzoptpreloader/SnowTrackTint";
    private static final String CHUNK_LEVEL = "(Lzombie/iso/IsoChunk;I)V";
    private static final String MATERIALS = "(IIJ)[B";
    private static final String SURFACE = "(Lzombie/iso/IsoGridSquare;Z)I";
    private static final Map<String, String> PINS = Map.of(
        STATE, "9527c58db473e0dc486749f498c5d52a896de1d0034b52258f16413b8cad3f18",
        TRACKS, "0373685c0c08b44b439d18fcacd8dd7d68737500001391961c3354c7a62056e8",
        RULES, "c8cc41b54bca63e2514bf412f37f329520077777a33becc40bcf65d8b3847634",
        GLSL, "f452527fa11d16bcfc9cdf62769b1907a3dd552e2c5a6be181b07b84edfd50ff");

    private SnowTrackTintRepair() { }

    static boolean targets(String name) {
        return CELL.equals(name) || PINS.containsKey(name);
    }

    static byte[] patch(String name, byte[] bytes) throws IOException {
        if (!targets(name)) return bytes;
        if (!CELL.equals(name)) {
            String expected = PINS.get(name);
            String actual = Compatibility.hash(bytes);
            if (!expected.equals(actual) && !NativeSource.rc1RepairPin(expected, actual)) {
                throw new IOException("Unverified ground-track input: " + name);
            }
        }
        var reader = new ClassReader(bytes);
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] sites = new int[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] errors) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, method, descriptor, signature, errors)) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String call, String type, boolean itf) {
                        if (CELL.equals(name) && method.equals("pzoptBakeSnow") && descriptor.equals(CHUNK_LEVEL)
                            && ((owner.equals("zombie/iso/fboRenderChunk/FBORenderSnow") && call.equals("RenderSnow") && type.equals(CHUNK_LEVEL))
                                || (owner.equals("antikristianos/pzoptpreloader/ShoreWeatherState") && call.equals("snow")
                                    && type.equals("(Lzombie/iso/fboRenderChunk/FBORenderSnow;Lzombie/iso/IsoChunk;I)V")))) {
                            super.visitInsn(Opcodes.DUP2);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, TINT, "beforeSnow", CHUNK_LEVEL, false);
                            sites[0]++;
                        }
                        if (TRACKS.equals(name) && ((method.equals("bakeFloor") && descriptor.equals(CHUNK_LEVEL))
                            || (method.equals("afterComposite") && descriptor.equals("(I)V")))
                            && opcode == Opcodes.INVOKESTATIC && owner.equals(STATE) && call.equals("surfaces") && type.equals(MATERIALS)) {
                            super.visitMethodInsn(opcode, TINT, "renderSurfaces", type, false);
                            sites[0]++;
                            return;
                        }
                        if (STATE.equals(name) && method.equals("surfaces") && descriptor.equals(MATERIALS)
                            && opcode == Opcodes.INVOKESTATIC && owner.equals("pzopt/GroundTiles") && call.equals("surface") && type.equals(SURFACE)) {
                            super.visitMethodInsn(opcode, TINT, "trackSurface", type, false);
                            sites[0]++;
                            return;
                        }
                        super.visitMethodInsn(opcode, owner, call, type, itf);
                    }

                    @Override
                    public void visitInsn(int opcode) {
                        if (RULES.equals(name) && method.equals("rebakes") && opcode == Opcodes.IRETURN) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, TINT, "rebakeGrassColour", "(Z)Z", false);
                            sites[0]++;
                        }
                        super.visitInsn(opcode);
                    }

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String field, String type) {
                        if (STATE.equals(name) && method.equals("frameStart") && descriptor.equals("(I)V")
                            && opcode == Opcodes.PUTSTATIC && owner.equals("pzopt/GroundMovers") && field.equals("dropPaved") && type.equals("Z")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, TINT, "dropPaved", "(Z)Z", false);
                            sites[0]++;
                        }
                        if (GLSL.equals(name) && method.equals("<clinit>") && opcode == Opcodes.PUTSTATIC && owner.equals(GLSL)
                            && (field.equals("LOOK") || field.equals("BAKE_FRAG") || field.equals("RT_FRAG"))) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, TINT, "shader" + field, "(Ljava/lang/String;)Ljava/lang/String;", false);
                            sites[0]++;
                        }
                        super.visitFieldInsn(opcode, owner, field, type);
                    }
                };
            }
        }, 0);
        int expected = GLSL.equals(name) ? 3 : STATE.equals(name) || TRACKS.equals(name) ? 2 : 1;
        if (sites[0] != expected) throw new IOException("Unexpected snow-track sites: " + name + ": " + sites[0]);
        return writer.toByteArray();
    }
}
