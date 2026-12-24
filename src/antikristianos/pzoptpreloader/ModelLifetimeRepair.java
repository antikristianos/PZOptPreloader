package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.util.Map;
import java.util.jar.JarFile;
import net.bytebuddy.jar.asm.*;
import static net.bytebuddy.jar.asm.Opcodes.*;

/** Keep the game pool from recycling a model until its last draw packet is released. */
final class ModelLifetimeRepair {
    private static final String MANAGER = "zombie/core/skinnedmodel/ModelManager";
    private static final String MODEL = "zombie/core/skinnedmodel/model/ModelInstance";
    static final String DATA = MODEL + "RenderData";
    private static final String PINS = "pzoptPreloaderDrawRefs";
    private static final String INIT = "initModel(L" + MODEL + ";Lzombie/core/skinnedmodel/advancedanimation/AnimatedModel$AnimatedModelInstanceRenderData;)V";
    private static final String RELEASE = "release(L" + DATA + ";)Z";
    private static final String RESET = "resetModelInstance(L" + MODEL + ";Ljava/lang/Object;)V";
    private static final String DROP = "derefModelInstance(L" + MODEL + ";)Z";

    private ModelLifetimeRepair() {}

    static boolean applies(Payload source) {
        return NativeSource.currentFeatures(source)
            && NativeSource.BUILD_423_HAIR_COMMIT.equals(NativeSource.sourceCommit(source));
    }

    // Compose all three definitions before the early-class adapter, including the stock
    // packet class when Faster conditions is off. No fields are added to saved games.
    static void prepare(Map<String, byte[]> definitions) throws IOException {
        byte[] stock;
        try (JarFile game = new JarFile(Compatibility.gameJar().toFile())) {
            var entry = game.getJarEntry(DATA + ".class");
            if (entry == null || definitions.containsKey(DATA))
                throw new IOException("Unexpected model draw packet source");
            try (var input = game.getInputStream(entry)) { stock = input.readAllBytes(); }
        }
        byte[] instance = definitions.get(MODEL), manager = definitions.get(MANAGER);
        verify(MODEL, instance, Map.of("reset()V", "de894a0d99b50b1325e371683357318e7592f1fc848eb56da2f96ac1f9295979",
            "isRendering()Z", "8cdc66912fa96144f290e8385d205f1db135bcee4f8917c5d32cf318b9d717f9"));
        verify(MANAGER, manager, Map.of(RESET, "1e38063f3208b06fce64cb45b296e12bee3f88b623fababc90e24e5a19d00c88",
            DROP, "cb197a436585a2e143e8456790c59ab3c0a47a8330eb710704f9c397216c6fb0"));
        verify(DATA, stock, Map.of(INIT, "e2babe7f0c4797295ce3ced86b26a33e86ae57a440abd5ab79c6e4067572ea06",
            RELEASE, "e12045b7737967f4571a76f4c63239018b1d02b704d5fb9784f94e6179f633d8"));
        ClassReader reader = new ClassReader(instance);
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(writer, 0);
        writer.visitField(ACC_PUBLIC | ACC_SYNTHETIC | ACC_TRANSIENT, PINS, "I", null, null).visitEnd();
        definitions.put(MODEL, writer.toByteArray());
        definitions.put(MANAGER, protect(manager));
        definitions.put(DATA, protect(stock));
    }

    private static void verify(String name, byte[] bytes, Map<String, String> pins) throws IOException {
        if (bytes == null || !name.equals(new ClassReader(bytes).getClassName())
                || !Compatibility.methods(bytes).entrySet().containsAll(pins.entrySet()))
            throw new IOException("Unreviewed model lifetime boundary " + name);
    }

    private static byte[] protect(byte[] bytes) throws IOException {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] sites = {0, 0};
        reader.accept(new ClassVisitor(ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
                MethodVisitor out = super.visitMethod(access, name, desc, sig, exceptions);
                String key = name + desc;
                if (!INIT.equals(key) && !RESET.equals(key) && !DROP.equals(key) && !RELEASE.equals(key)) return out;
                sites[0]++;
                return new Locked(out, key, sites);
            }
        }, 0);
        if (sites[0] != 2 || sites[1] != (DATA.equals(reader.getClassName()) ? 1 : 0))
            throw new IOException("Unexpected model lifetime sites in " + reader.getClassName());
        return writer.toByteArray();
    }

    // The pinned methods leave local 1 unchanged. Only the single-packet release is
    // static and uses a separate local for the model. Never hold a lock across frames.
    private static final class Locked extends MethodVisitor {
        private final String key;
        private final int[] sites;
        private final int lock;
        private final Label start = new Label(), end = new Label(), handler = new Label();

        Locked(MethodVisitor out, String key, int[] sites) {
            super(ASM9, out);
            this.key = key;
            this.sites = sites;
            lock = RELEASE.equals(key) ? 2 : 1;
        }

        private void enter() {
            mv.visitVarInsn(ALOAD, lock);
            mv.visitInsn(MONITORENTER);
            mv.visitLabel(start);
        }

        private void exit() {
            mv.visitVarInsn(ALOAD, lock);
            mv.visitInsn(MONITOREXIT);
        }

        private void changePins(int op) {
            mv.visitVarInsn(ALOAD, lock);
            mv.visitInsn(DUP);
            mv.visitFieldInsn(GETFIELD, MODEL, PINS, "I");
            mv.visitInsn(ICONST_1);
            mv.visitInsn(op);
            mv.visitFieldInsn(PUTFIELD, MODEL, PINS, "I");
        }

        @Override public void visitCode() {
            super.visitCode();
            if (RELEASE.equals(key)) return;
            if (INIT.equals(key)) { enter(); return; }
            // Keep the native null contract. A non-packet drop can consume only
            // an unreserved reference. The native method performs the decrement.
            Label nonNull = new Label(), original = new Label();
            mv.visitVarInsn(ALOAD, lock);
            mv.visitJumpInsn(IFNONNULL, nonNull);
            if (DROP.equals(key)) mv.visitInsn(ICONST_0);
            mv.visitInsn(DROP.equals(key) ? IRETURN : RETURN);
            mv.visitLabel(nonNull);
            mv.visitFrame(F_SAME, 0, null, 0, null);
            enter();
            mv.visitVarInsn(ALOAD, lock);
            mv.visitFieldInsn(GETFIELD, MODEL, PINS, "I");
            mv.visitJumpInsn(IFEQ, original);
            mv.visitVarInsn(ALOAD, lock);
            mv.visitInsn(DUP);
            mv.visitFieldInsn(GETFIELD, MODEL, "renderRefCount", "I");
            mv.visitVarInsn(ALOAD, lock);
            mv.visitFieldInsn(GETFIELD, MODEL, PINS, "I");
            if (DROP.equals(key)) {
                mv.visitInsn(ICONST_1);
                mv.visitInsn(IADD);
            }
            mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "max", "(II)I", false);
            mv.visitFieldInsn(PUTFIELD, MODEL, "renderRefCount", "I");
            mv.visitLabel(original);
            mv.visitFrame(F_SAME, 0, null, 0, null);
        }

        @Override public void visitFieldInsn(int op, String owner, String name, String desc) {
            if (RELEASE.equals(key) && op == GETSTATIC && MANAGER.equals(owner) && name.equals("instance")) {
                // Texture postRender is complete. Retire this pin and the matching
                // native reference together, before the packet is cleared and pooled.
                mv.visitVarInsn(ALOAD, 0);
                mv.visitFieldInsn(GETFIELD, DATA, "modelInstance", "L" + MODEL + ";");
                mv.visitVarInsn(ASTORE, lock);
                enter();
                changePins(ISUB);
            }
            super.visitFieldInsn(op, owner, name, desc);
        }

        @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
            super.visitMethodInsn(op, owner, name, desc, itf);
            if (RELEASE.equals(key) && MANAGER.equals(owner) && DROP.equals(name + desc)) {
                sites[1]++;
                mv.visitLabel(end);
                exit();
            }
        }

        @Override public void visitInsn(int op) {
            if (!RELEASE.equals(key) && (op == RETURN || op == IRETURN)) {
                if (INIT.equals(key)) changePins(IADD);
                exit();
            }
            super.visitInsn(op);
        }

        @Override public void visitMaxs(int stack, int locals) {
            if (!RELEASE.equals(key)) mv.visitLabel(end);
            mv.visitTryCatchBlock(start, end, handler, null);
            mv.visitLabel(handler);
            Object[] args = RELEASE.equals(key) ? new Object[]{DATA, TOP, MODEL}
                : new Object[]{INIT.equals(key) ? DATA : MANAGER, MODEL};
            mv.visitFrame(F_FULL, args.length, args, 1, new Object[]{"java/lang/Throwable"});
            exit();
            mv.visitInsn(ATHROW);
            super.visitMaxs(stack, locals);
        }
    }
}
