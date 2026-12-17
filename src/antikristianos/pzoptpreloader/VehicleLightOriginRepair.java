package antikristianos.pzoptpreloader;

import java.io.IOException;
import net.bytebuddy.jar.asm.*;
import org.joml.Vector3f;
import zombie.scripting.objects.VehicleScript;
import zombie.vehicles.BaseVehicle;
import zombie.vehicles.VehiclePart;

/** Correct the stock headlight origins before the game submits them to its lighting providers. */
public final class VehicleLightOriginRepair {
    private static final String TARGET = "zombie/characters/IsoGameCharacter$TorchInfo";
    private static final String TORCH_SOURCE = "pzopt/TorchSource";
    private static final String SET = "(Lzombie/vehicles/VehiclePart;)L" + TARGET + ";";
    private static final String SET_PIN = "705fb3a152c87d608f3d931d696526995129ee7544153631c0178a26afc3c60e";
    private static final String LENS = "(L" + TARGET + ";Lzombie/vehicles/VehiclePart;I)V";
    private static final String LENS_PIN = "b21db95e0c02583e792b96f8e161256d4c7dd641a5e719055b378cfe167f6366";
    private static final String VEHICLE = "zombie/vehicles/BaseVehicle";
    private static final String VECTOR = "Lorg/joml/Vector3f;";
    private static final String OWNER = "antikristianos/pzoptpreloader/VehicleLightOriginRepair";

    private VehicleLightOriginRepair() { }

    static byte[] patch(String name, byte[] bytes) throws IOException {
        boolean pixelLighting = TORCH_SOURCE.equals(name);
        if (!pixelLighting && !TARGET.equals(name)) return bytes;
        String targetMethod = pixelLighting ? "vehicleLens" : "set";
        String targetSignature = pixelLighting ? LENS : SET;
        String targetPin = pixelLighting ? LENS_PIN : SET_PIN;
        String helper = pixelLighting ? "rearLensWorldPosition" : "worldPosition";
        ClassReader reader = new ClassReader(bytes);
        if (!name.equals(reader.getClassName()) || !targetPin.equals(Compatibility.methods(bytes).get(targetMethod + targetSignature))) {
            throw new IOException("Unreviewed vehicle light origin method: " + name + "." + targetMethod);
        }
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] replacements = {0};
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
                MethodVisitor out = super.visitMethod(access, method, descriptor, signature, exceptions);
                if (!method.equals(targetMethod) || !descriptor.equals(targetSignature)) return out;
                return new MethodVisitor(Opcodes.ASM9, out) {
                    @Override public void visitMethodInsn(int opcode, String owner, String called, String desc, boolean itf) {
                        if (opcode == Opcodes.INVOKEVIRTUAL && owner.equals(VEHICLE) && called.equals("getWorldPos")
                                && desc.equals("(" + VECTOR + VECTOR + ")" + VECTOR)) {
                            super.visitVarInsn(Opcodes.ALOAD, 1);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, OWNER, helper,
                                "(L" + VEHICLE + ";" + VECTOR + VECTOR + "Lzombie/vehicles/VehiclePart;)" + VECTOR, false);
                            replacements[0]++;
                        } else {
                            super.visitMethodInsn(opcode, owner, called, desc, itf);
                        }
                    }
                };
            }
        }, 0);
        if (replacements[0] != 1) throw new IOException("Missing unique vehicle light world transform");
        return writer.toByteArray();
    }

    public static Vector3f rearLensWorldPosition(BaseVehicle vehicle, Vector3f local, Vector3f output, VehiclePart part) {
        // PixelLight refreshes the source from the current vehicle pose before building its frame.
        String id = part.getId();
        if ("HeadlightRearLeft".equals(id) || "HeadlightRearRight".equals(id)) {
            return worldPosition(vehicle, local, output, part);
        }
        return vehicle.getWorldPos(local, output);
    }

    public static Vector3f worldPosition(BaseVehicle vehicle, Vector3f local, Vector3f output, VehiclePart part) {
        Vector3f offset = part.getLight().offset;
        if (Float.isFinite(offset.y) && Math.abs(offset.y) > 1f) {
            String wheelId = switch (part.getId()) {
                case "HeadlightLeft" -> "FrontLeft";
                case "HeadlightRight" -> "FrontRight";
                case "HeadlightRearLeft" -> "RearLeft";
                case "HeadlightRearRight" -> "RearRight";
                default -> null;
            };
            if (wheelId != null) {
                VehicleScript script = vehicle.getScript();
                Vector3f extents = script.getExtents();
                boolean rear = wheelId.startsWith("Rear");
                boolean rearDefault = rear && offset.y == -1.6f;
                float rearOverride = rearDefault ? configuredRearOffset(part) : Float.NaN;
                // Stock Lua supplies 2.0/2.5 at the front and forces -1.6 at the rear.
                // Those shared defaults need a position derived from the particular chassis.
                boolean chassisPlacement = rear ? rearDefault && Float.isNaN(rearOverride)
                    : isSharedFrontOffset(offset.y);
                if (Float.isFinite(extents.z) && extents.z > 0) {
                    float halfLength = extents.z * 0.5f;
                    float longitudinal = Float.isNaN(rearOverride) ? offset.y : rearOverride;
                    if (chassisPlacement) local.z = Math.copySign(halfLength, longitudinal);
                    else if (Math.abs(longitudinal) <= 1f) local.z = longitudinal * halfLength;
                    else local.z = Math.copySign(Math.min(Math.abs(longitudinal), halfLength), longitudinal);
                }
                if (chassisPlacement && Math.abs(offset.x) == 0.5f && Float.isFinite(extents.x) && extents.x > 0) {
                    float halfWidth = extents.x * 0.5f;
                    VehicleScript.Wheel wheel = script.getWheelById(wheelId);
                    float lateral = halfWidth * 0.8f;
                    if (wheel != null && Float.isFinite(wheel.offset.x)
                            && Math.signum(wheel.offset.x) == Math.signum(offset.x)) {
                        lateral = Math.min(Math.abs(wheel.offset.x), halfWidth);
                    }
                    local.x = Math.copySign(lateral, offset.x);
                }
            }
        }
        return vehicle.getWorldPos(local, output);
    }

    private static boolean isSharedFrontOffset(float offset) {
        return offset == 2f || offset == 2.5f;
    }

    private static float configuredRearOffset(VehiclePart part) {
        // VehiclePart.getTable copies the Lua table. Read the script value without a copy.
        var tables = part.getScriptPart().tables;
        var settings = tables == null ? null : tables.get("headlight");
        Object value = settings == null ? null : settings.rawget("yOffset");
        float offset;
        if (value instanceof Number number) offset = number.floatValue();
        else if (value instanceof String text) {
            if (text.equals("2.5") || text.equals("2.0") || text.equals("2")) return Float.NaN;
            try { offset = Float.parseFloat(text); }
            catch (NumberFormatException invalid) { return Float.NaN; }
        } else return Float.NaN;
        return Float.isFinite(offset) && !isSharedFrontOffset(Math.abs(offset)) ? -Math.abs(offset) : Float.NaN;
    }
}
