package antikristianos.pzoptpreloader;

import java.util.HashMap;
import java.util.Map;
import net.bytebuddy.jar.asm.*;

/** Skip empty debugger lookups in the reviewed c00dd209 client Lua VM. */
public final class LuaBreakpointCostRepair {
    static final String TARGET = "se/krka/kahlua/vm/KahluaThread";
    private static final String HASH = "60027885d4736506f9c488d493685304cc28f3f8d590f1c06982ac9c7e95a30b";
    private static final Map<String, String> BREAKPOINT_METHODS = Map.of(
        "luaMainloop", "()V",
        "hasBreakpoint", "(Ljava/lang/String;I)Z",
        "hasDataBreakpoint", "(Lse/krka/kahlua/vm/KahluaTable;Ljava/lang/Object;)Z",
        "hasReadDataBreakpoint", "(Lse/krka/kahlua/vm/KahluaTable;Ljava/lang/Object;)Z"
    );

    private LuaBreakpointCostRepair() { }

    public static boolean hasBreakpointKey(HashMap<?, ?> breakpoints, Object key) {
        return !breakpoints.isEmpty() && breakpoints.containsKey(key);
    }

    static byte[] patch(byte[] bytes) {
        if (!HASH.equals(Compatibility.hash(bytes))) {
            System.err.println("[PZOptPreloader] empty Lua debugger lookup patch skipped for unreviewed KahluaThread");
            return bytes;
        }

        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, 0);
        int[] sites = {0};
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String desc, String signature, String[] exceptions) {
                MethodVisitor out = super.visitMethod(access, method, desc, signature, exceptions);
                if (!desc.equals(BREAKPOINT_METHODS.get(method))) return out;
                return new MethodVisitor(Opcodes.ASM9, out) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String called, String type, boolean itf) {
                        if (opcode == Opcodes.INVOKEVIRTUAL && owner.equals("java/util/HashMap")
                            && called.equals("containsKey") && type.equals("(Ljava/lang/Object;)Z")) {
                            sites[0]++;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,
                                "antikristianos/pzoptpreloader/LuaBreakpointCostRepair", "hasBreakpointKey",
                                "(Ljava/util/HashMap;Ljava/lang/Object;)Z", false);
                        } else super.visitMethodInsn(opcode, owner, called, type, itf);
                    }
                };
            }
        }, 0);
        if (sites[0] == BREAKPOINT_METHODS.size()) return writer.toByteArray();
        System.err.println("[PZOptPreloader] empty Lua debugger lookup patch refused an unexpected instruction inventory");
        return bytes;
    }
}
