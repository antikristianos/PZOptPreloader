package antikristianos.pzoptpreloader;

import java.io.IOException;
import net.bytebuddy.jar.asm.ClassReader;
import net.bytebuddy.jar.asm.ClassVisitor;
import net.bytebuddy.jar.asm.ClassWriter;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.jar.asm.Opcodes;

/** Verified b111dddc and be12b170 packet layout. The existing material array is cleared by PZO on every reuse. */
final class SnowTrackMaskRepair implements Opcodes {
    private static final String TRACKS = "pzopt/GroundTracks";
    private static final String BAKE = TRACKS + "$Bake", COMP = TRACKS + "$Comp";
    private static final String MASK = "antikristianos/pzoptpreloader/SnowTrackMask";
    private static final String TINT = "antikristianos/pzoptpreloader/SnowTrackTint";

    private SnowTrackMaskRepair() {}

    static byte[] patch(String name, byte[] input) throws IOException {
        boolean bake = name.equals(BAKE), comp = name.equals(COMP);
        if (!bake && !comp && !name.equals(TRACKS) && !name.equals(TRACKS + "Glsl")) return input;
        // The outer and shader classes have already passed SnowTrackTintRepair's pins.
        if (bake || comp) {
            String pin = bake ? "408f2e34693b9d6977519a98d7f7eba80480b42819c57c61e381665f38ba021b"
                              : "3923eb2b8e80c8814346dd9528183d8b8f437e53be2b1590c077c17fcd1840e2";
            if (!pin.equals(Compatibility.hash(input))) throw new IOException("Unexpected snow packet " + name);
        }
        var reader = new ClassReader(input);
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] sites = {0};
        reader.accept(new ClassVisitor(ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] errors) {
                return new MethodVisitor(ASM9, super.visitMethod(access, method, desc, sig, errors)) {
                    @Override public void visitIntInsn(int op, int operand) {
                        if ((bake || comp) && method.equals("<init>") && op == BIPUSH && operand == 8) {
                            super.visitIntInsn(SIPUSH, SnowTrackMask.WORDS);
                            sites[0]++;
                        } else super.visitIntInsn(op, operand);
                    }

                    @Override public void visitFieldInsn(int op, String owner, String field, String type) {
                        if (name.equals(TRACKS) && method.equals("bakeFloor") && op == PUTFIELD
                                && owner.equals(BAKE) && field.equals("goX")) {
                            // Local 4 holds the bake packet. Local 0 is its chunk.
                            super.visitVarInsn(ALOAD, 4);
                            super.visitFieldInsn(GETFIELD, BAKE, "mat", "[I");
                            super.visitVarInsn(ALOAD, 0);
                            super.visitMethodInsn(INVOKESTATIC, TINT, "maskSnow", "([ILzombie/iso/IsoChunk;)V", false);
                            sites[0]++;
                        }
                        if (name.equals(TRACKS) && method.equals("afterComposite") && op == GETFIELD
                                && owner.equals(COMP) && field.equals("cx")) {
                            // The composite loop has packed row array 36 for chunk (24,23).
                            super.visitVarInsn(ALOAD, 36);
                            super.visitVarInsn(ILOAD, 24);
                            super.visitVarInsn(ILOAD, 23);
                            super.visitMethodInsn(INVOKESTATIC, TINT, "maskSnow", "([III)V", false);
                            sites[0]++;
                        }
                        if (name.equals(TRACKS + "Glsl") && op == PUTSTATIC && owner.equals(name)
                                && field.equals("BAKE_VERT")) {
                            super.visitMethodInsn(INVOKESTATIC, MASK, "bakeVertex", "(Ljava/lang/String;)Ljava/lang/String;", false);
                            sites[0]++;
                        }
                        if (name.equals(TRACKS + "Glsl") && op == PUTSTATIC && owner.equals(name)
                                && (field.equals("BAKE_FRAG") || field.equals("RT_FRAG"))) {
                            super.visitInsn(field.equals("RT_FRAG") ? ICONST_1 : ICONST_0);
                            super.visitMethodInsn(INVOKESTATIC, MASK, "shader", "(Ljava/lang/String;Z)Ljava/lang/String;", false);
                            sites[0]++;
                        }
                        super.visitFieldInsn(op, owner, field, type);
                    }

                    @Override public void visitMethodInsn(int op, String owner, String call, String type, boolean itf) {
                        boolean batch = method.equals("renderComposite");
                        if (name.equals(TRACKS) && (batch || method.equals("renderBake"))
                                && owner.equals("org/lwjgl/opengl/GL11") && call.equals("glDrawArrays") && type.equals("(III)V")) {
                            super.visitFieldInsn(GETSTATIC, TRACKS, batch ? "compProg" : "bakeProg", "I");
                            super.visitVarInsn(ALOAD, 0);
                            super.visitFieldInsn(GETFIELD, batch ? COMP : BAKE, "mat", batch ? "[[I" : "[I");
                            if (batch) {
                                super.visitVarInsn(ILOAD, 24);
                                super.visitInsn(AALOAD);
                            }
                            super.visitMethodInsn(INVOKESTATIC, MASK, "draw", "(IIII[I)V", false);
                            sites[0]++;
                        } else super.visitMethodInsn(op, owner, call, type, itf);
                    }
                };
            }
        }, 0);
        int expected = bake || comp ? 1 : name.equals(TRACKS) ? 4 : 3;
        if (sites[0] != expected) throw new IOException("Unexpected snow mask sites " + name + " " + sites[0]);
        return writer.toByteArray();
    }
}
