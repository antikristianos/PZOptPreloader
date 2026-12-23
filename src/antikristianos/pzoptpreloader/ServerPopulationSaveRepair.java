package antikristianos.pzoptpreloader;

import java.io.IOException;
import net.bytebuddy.jar.asm.*;

/** The curated server uses the stock population manager, which owns no PZO spawn queue. */
final class ServerPopulationSaveRepair {
    private static final String MANAGER = "zombie/popman/ZombiePopulationManager";

    private ServerPopulationSaveRepair() {}

    static byte[] patch(byte[] bytes) throws IOException {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, 0);
        int[] flushes = {0}, updates = {0};
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] errors) {
                MethodVisitor out = super.visitMethod(access, name, desc, sig, errors);
                if (!name.equals("save") || !desc.equals("()V")) return out;
                return new MethodVisitor(Opcodes.ASM9, out) {
                    @Override public void visitMethodInsn(int op, String owner, String method, String type, boolean itf) {
                        if (op == Opcodes.INVOKEVIRTUAL && MANAGER.equals(owner) && type.equals("()V")) {
                            if (method.equals("pzoptFlushSpawnsForSave")) {
                                // Consume the receiver. The following updateRealZombies and both save paths stay intact.
                                super.visitInsn(Opcodes.POP);
                                flushes[0]++;
                                return;
                            }
                            if (method.equals("updateRealZombies")) updates[0]++;
                        }
                        super.visitMethodInsn(op, owner, method, type, itf);
                    }
                };
            }
        }, 0);
        if (flushes[0] == 0) return bytes;
        if (flushes[0] != 1 || updates[0] != 1) throw new IOException("Unexpected population save sequence");
        return writer.toByteArray();
    }
}
