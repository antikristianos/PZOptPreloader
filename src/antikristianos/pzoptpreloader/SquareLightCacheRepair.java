package antikristianos.pzoptpreloader;

import java.io.IOException;
import net.bytebuddy.jar.asm.*;
import static net.bytebuddy.jar.asm.Opcodes.*;

/** Only the renderer's square cache needs the mutable draw colour during a deferred refresh. */
final class SquareLightCacheRepair {
    private static final String SQUARE = "zombie/iso/IsoGridSquare";
    private static final String LIGHT = SQUARE + "$ILighting";
    private static final String JNI = "zombie/iso/LightingJNI$JNILighting";
    private static final String COLOUR = "Lzombie/core/textures/ColorInfo;";
    private static final String GET = "()" + COLOUR;
    private static final String BRIDGE = "pzoptPreloaderCacheColour";
    private static final String DESC = "(L" + LIGHT + ";)" + COLOUR;
    private static final String CACHE = "cacheLightInfo()V";

    private SquareLightCacheRepair() {}

    static byte[] patch(String name, byte[] bytes) throws IOException {
        boolean square = SQUARE.equals(name);
        if (!square && !JNI.equals(name)) return bytes;
        ClassReader reader = new ClassReader(bytes);
        var pins = Compatibility.methods(bytes);
        boolean reviewed = square
            ? "a4acdde4a2e3a4ddcd40d2a56ac78425c7e0953c5620c8cf3cea6f0e992f14fd".equals(pins.get(CACHE))
            : "064cf9d2909837f58dc975c6fb37faf70f2e1caff8a226eb3c8ff29174e282cc".equals(pins.get("lightInfo" + GET))
                && "2633d3ad4a842ae3d20d3023fb4e3d2c702e78522428f347c10c949c59dc51c3".equals(pins.get("pzoptWhiten()V"))
                && !pins.containsKey(BRIDGE + DESC);
        if (!reviewed || !name.equals(reader.getClassName()))
            throw new IOException("Unreviewed square lighting cache in " + name);

        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] sites = {0};
        reader.accept(new ClassVisitor(ASM9, writer) {
            @Override public FieldVisitor visitField(int access, String field, String desc, String sig, Object value) {
                if (!square && field.equals("lightInfo") && desc.equals(COLOUR) && (access & ACC_STATIC) == 0)
                    sites[0]++;
                return super.visitField(access, field, desc, sig, value);
            }
            @Override public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] errors) {
                MethodVisitor out = super.visitMethod(access, method, desc, sig, errors);
                if (!square || !CACHE.equals(method + desc)) return out;
                return new MethodVisitor(ASM9, out) {
                    @Override public void visitMethodInsn(int op, String owner, String call, String type, boolean itf) {
                        if (op == INVOKEINTERFACE && LIGHT.equals(owner) && "lightInfo".equals(call) && GET.equals(type)) {
                            sites[0]++;
                            super.visitMethodInsn(INVOKESTATIC, JNI, BRIDGE, DESC, false);
                        } else super.visitMethodInsn(op, owner, call, type, itf);
                    }
                };
            }
            @Override public void visitEnd() {
                if (!square) addCacheReader(super.visitMethod(ACC_PUBLIC | ACC_STATIC | ACC_SYNTHETIC, BRIDGE, DESC, null, null));
                super.visitEnd();
            }
        }, 0);
        if (sites[0] != 1) throw new IOException("Unexpected lighting cache layout in " + name);
        return writer.toByteArray();
    }

    private static void addCacheReader(MethodVisitor out) {
        // Keep the original lazy update and the return value of every other ILighting implementation.
        Label done = new Label();
        out.visitCode();
        out.visitVarInsn(ALOAD, 0);
        out.visitMethodInsn(INVOKEINTERFACE, LIGHT, "lightInfo", GET, true);
        out.visitVarInsn(ALOAD, 0);
        out.visitTypeInsn(INSTANCEOF, JNI);
        out.visitJumpInsn(IFEQ, done);
        // PixelLight whitens and restores this object in place. A copy would miss both transitions.
        out.visitInsn(POP);
        out.visitVarInsn(ALOAD, 0);
        out.visitTypeInsn(CHECKCAST, JNI);
        out.visitFieldInsn(GETFIELD, JNI, "lightInfo", COLOUR);
        out.visitLabel(done);
        out.visitFrame(F_SAME1, 0, null, 1, new Object[]{"zombie/core/textures/ColorInfo"});
        out.visitInsn(ARETURN);
        out.visitMaxs(0, 0);
        out.visitEnd();
    }
}
