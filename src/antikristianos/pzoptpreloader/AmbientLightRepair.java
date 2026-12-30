package antikristianos.pzoptpreloader;

import java.io.IOException;
import net.bytebuddy.jar.asm.*;

/** Keep the most recent accepted ambient sample while the player has no fresh exterior data. */
final class AmbientLightRepair {
    static final String TARGET = "pzopt/PixelLight";
    private static final String READ = "ambientOutdoor()I";
    private static final String PIN = "72f384f843f32f43bed59c23f07221c33b828ec465558ea019210acf00e30cd4";

    private AmbientLightRepair() {}

    static byte[] patch(byte[] bytes) throws IOException {
        ClassReader reader = new ClassReader(bytes);
        if (!TARGET.equals(reader.getClassName()) || !PIN.equals(Compatibility.methods(bytes).get(READ)))
            throw new IOException("Unreviewed Pixel Lighting ambient source selection");

        ClassWriter writer = new ClassWriter(reader, 0);
        int[] changes = {0};
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] errors) {
                MethodVisitor out = super.visitMethod(access, name, desc, sig, errors);
                if (!READ.equals(name + desc)) return out;
                return new MethodVisitor(Opcodes.ASM9, out) {
                    @Override public void visitLdcInsn(Object value) {
                        // Only the age > 120 test expires a valid sample. The separate ambOut < 0
                        // branch still selects the native startup model until ambientCommit succeeds.
                        if (value instanceof Long age && age == 120L) {
                            changes[0]++;
                            value = Long.MAX_VALUE;
                        }
                        super.visitLdcInsn(value);
                    }
                };
            }
        }, 0);
        if (changes[0] != 1) throw new IOException("Unexpected ambient sample expiry count: " + changes[0]);
        return writer.toByteArray();
    }
}
