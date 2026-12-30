package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.util.Map;
import net.bytebuddy.jar.asm.*;
import net.bytebuddy.jar.asm.commons.MethodRemapper;
import net.bytebuddy.jar.asm.commons.SimpleRemapper;
import static net.bytebuddy.jar.asm.Opcodes.*;

/** Only the reviewed be12b170 client has these locals, scheduling and atlas semantics. */
final class WindowReflectionRepair {
    static final String TARGET = "pzopt/Mirrors";
    private static final String PIN = "a1f1ba7a734a09932ec617a5e88eb5894eddb5bde876ca39da54616e73e7aeb3";
    private static final String TILE = TARGET + "$Tile", PANE = TARGET + "$Refl";

    private WindowReflectionRepair() {}

    static byte[] patch(byte[] bytes) throws IOException {
        if (!PIN.equals(Compatibility.hash(bytes))) throw new IOException("Unreviewed window reflection cache");
        ClassReader original = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(original, ClassWriter.COMPUTE_MAXS);
        int[] hooks = new int[7];
        original.accept(new ClassVisitor(ASM9, writer) {
            @Override public MethodVisitor visitMethod(int a, String n, String d, String sig, String[] errors) {
                MethodVisitor out = super.visitMethod(a, n, d, sig, errors);
                int pane = switch (n) {
                    case "beginFrame" -> 19;
                    case "tileFor" -> 0;
                    case "compactAtlas" -> 8;
                    case "composite" -> 5;
                    default -> -1;
                };
                if (pane < 0) return out;
                return new MethodVisitor(ASM9, out) {
                    boolean place;
                    int axis;
                    @Override public void visitFieldInsn(int op, String owner, String field, String desc) {
                        if (op == GETFIELD && owner.equals(TILE) && (field.equals("ppu") || field.equals("ppv")))
                            axis = field.equals("ppu") ? 1 : 2;
                        if (pane == 0 && !place && op == GETSTATIC && field.equals("shelfX")) {
                            place = true;
                            hooks[0]++;
                            super.visitVarInsn(ALOAD, 0);
                            super.visitVarInsn(ILOAD, 6);
                            super.visitVarInsn(ILOAD, 7);
                            call("pzPlace", "(L" + PANE + ";II)V");
                        }
                        if (pane == 8 && op == PUTSTATIC && field.equals("usedArea")) {
                            hooks[1]++;
                            super.visitInsn(POP2);
                            call("pzPinnedArea", "()J");
                        }
                        super.visitFieldInsn(op, owner, field, desc);
                    }
                    @Override public void visitInsn(int op) {
                        if (axis != 0 && op == FCMPL) {
                            hooks[2]++;
                            super.visitVarInsn(ALOAD, pane);
                            super.visitInsn(axis == 1 ? ICONST_1 : ICONST_0);
                            call("pzCompare", "(FFL" + PANE + ";Z)I");
                            axis = 0;
                        } else super.visitInsn(op);
                    }
                    @Override public void visitTypeInsn(int op, String type) {
                        super.visitTypeInsn(op, type);
                        if (pane == 5 && op == CHECKCAST && type.equals(TILE)) {
                            hooks[3]++;
                            super.visitVarInsn(ALOAD, pane);
                            call("pzVisible", "(L" + TILE + ";L" + PANE + ";)L" + TILE + ";");
                        }
                    }
                    @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
                        if (pane == 19 && owner.equals(TARGET) && name.equals("tileFor")) {
                            hooks[4]++;
                            // Spent pixels and actual viewport width/height of the current pass.
                            for (int local : new int[]{15, 5, 6}) super.visitVarInsn(FLOAD, local);
                            call("pzSelect", "(L" + PANE + ";FFZFFF)L" + TILE + ";");
                            return;
                        }
                        if (owner.equals("java/util/IdentityHashMap") && name.equals("clear") && (pane == 8 || pane == 0)) {
                            if (pane == 8) {
                                hooks[5]++;
                                super.visitVarInsn(ALOAD, 0);
                                call("pzRetain", "(Ljava/util/IdentityHashMap;Ljava/util/ArrayList;)V");
                                return;
                            }
                            hooks[6]++;
                            call("pzForget", "()V"); // native diagnostic reset inside tileFor
                        }
                        super.visitMethodInsn(op, owner, name, desc, itf);
                    }
                    private void call(String method, String desc) {
                        super.visitMethodInsn(INVOKESTATIC, TARGET, method, desc, false);
                    }
                };
            }
        }, 0);
        if (!java.util.Arrays.equals(hooks, new int[]{1,1,6,1,1,1,1}))
            throw new IOException("Window reflection hooks changed " + java.util.Arrays.toString(hooks));
        appendPolicy(writer);
        return writer.toByteArray();
    }

    // Compile the policy as ordinary Java. Remap its compile-only field types into the
    // helper itself for direct access without reflective lookups on the render path.
    private static void appendPolicy(ClassWriter writer) throws IOException {
        String owner = Type.getInternalName(WindowAtlas.class);
        var remap = new SimpleRemapper(ASM9, Map.of(owner, TARGET, owner + "$Pane", PANE,
            owner + "$Tile", TILE, owner + "$Settings", "pzopt/Config"));
        try (var in = WindowAtlas.class.getResourceAsStream("WindowAtlas.class")) {
            if (in == null) throw new IOException("Missing window reflection policy");
            new ClassReader(in).accept(new ClassVisitor(ASM9) {
                @Override public FieldVisitor visitField(int a, String n, String d, String s, Object v) {
                    return n.startsWith("pz") ? writer.visitField(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC,
                        n, remap.mapDesc(d), null, v) : null;
                }
                @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                    if (!n.startsWith("pz")) return null;
                    return new MethodRemapper(writer.visitMethod(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, n,
                        remap.mapMethodDesc(d), null, null), remap);
                }
            }, ClassReader.SKIP_DEBUG);
        }
    }
}
