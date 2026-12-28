package antikristianos.pzoptpreloader;

import java.io.IOException;
import net.bytebuddy.jar.asm.*;
import static net.bytebuddy.jar.asm.Opcodes.*;

/** PZO F5 keys its per-vehicle model index by the identity of each part. */
final class VehicleModelCacheRepair {
    static final String TARGET = "zombie/vehicles/BaseVehicle";
    private static final String ADOPT = "adoptParts(Lzombie/vehicles/VehicleParts;)V";
    private static final String LOOKUP = "pzoptInfoForPart(Lzombie/vehicles/VehiclePart;)L" + TARGET + "$ModelInfo;";

    private VehicleModelCacheRepair() {}

    static byte[] patch(byte[] bytes) throws IOException {
        ClassReader reader = new ClassReader(bytes);
        var pins = Compatibility.methods(bytes);
        if (!TARGET.equals(reader.getClassName())
                || !"979234ba569370b66ca960c32f0a445db0a2b64bdf0a3a7e0c18caaf0bfb12e5".equals(pins.get(ADOPT))
                || !"77fe49c204d9df2faa329c0d52a819e687d46b961981b8033bb161a04b70c126".equals(pins.get(LOOKUP)))
            throw new IOException("Unreviewed vehicle part adoption or model index");

        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] writes = {0};
        reader.accept(new ClassVisitor(ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] errors) {
                MethodVisitor out = super.visitMethod(access, name, desc, sig, errors);
                if (!ADOPT.equals(name + desc)) return out;
                return new MethodVisitor(ASM9, out) {
                    @Override public void visitFieldInsn(int op, String owner, String field, String type) {
                        super.visitFieldInsn(op, owner, field, type);
                        if (op == PUTFIELD && owner.equals(TARGET + "$ModelInfo")
                                && field.equals("part") && type.equals("Lzombie/vehicles/VehiclePart;")) {
                            // Only an actual rebind can stale the map. Let PZO rebuild it on demand.
                            super.visitVarInsn(ALOAD, 0);
                            super.visitInsn(ACONST_NULL);
                            super.visitFieldInsn(PUTFIELD, TARGET, "pzoptByPart", "L" + TARGET + "$PzoptPartModels;");
                            writes[0]++;
                        }
                    }
                };
            }
        }, 0);
        if (writes[0] != 1) throw new IOException("Unexpected vehicle part rebind count " + writes[0]);
        return writer.toByteArray();
    }
}
