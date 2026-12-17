package antikristianos.pzoptpreloader;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import net.bytebuddy.jar.asm.*;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;

/** Preserves the native startup screens and handles initial game-window activation. */
public final class StartupScreens {
    public static final String LOGO="zombie/gameStates/TISLogoState",WINDOW="zombie/GameWindow";
    public static final String DISPLAY = "org/lwjglx/opengl/Display";
    private static boolean initialFocusChecked;

    private StartupScreens(){}

    public static void focusInitialWindow(long window) {
        // Display.create runs on the GLFW main thread. A later mode change must never retry this.
        if (initialFocusChecked) return;
        initialFocusChecked = true;
        if (GLFW.glfwGetPlatform() != GLFW.GLFW_PLATFORM_WIN32
                || GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_VISIBLE) != GLFW.GLFW_TRUE
                || GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_ICONIFIED) == GLFW.GLFW_TRUE) return;

        try {
            long handle = GLFWNativeWin32.glfwGetWin32Window(window);
            if (handle == 0) return;
            HWND target = new HWND(Pointer.createConstant(handle));
            User32 user32 = User32.INSTANCE;
            // GLFW_FOCUSED queries GetActiveWindow on Win32, which can refer to a background input queue.
            boolean foreground = target.equals(user32.GetForegroundWindow());
            String result = "already foreground";
            if (!foreground) {
                boolean accepted = user32.SetForegroundWindow(target);
                foreground = target.equals(user32.GetForegroundWindow());
                result = foreground ? "activated" : accepted ? "requested" : "declined by Windows";
            }
            System.out.println("[PZOptPreloader] Startup window activation: " + result);
        } catch (RuntimeException | LinkageError error) {
            System.err.println("[PZOptPreloader] Startup window activation unavailable: " + error);
        }
    }

    public static byte[] patchInitialFocus(String name, byte[] bytes) throws IOException {
        if (!DISPLAY.equals(name)) return bytes;
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        int[] presentations = {0};
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
                MethodVisitor target = super.visitMethod(access, method, descriptor, signature, exceptions);
                if (!method.equals("create") || !descriptor.equals("()V")) return target;
                return new MethodVisitor(Opcodes.ASM9, target) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String call, String type, boolean itf) {
                        boolean firstPresentation = opcode == Opcodes.INVOKESTATIC && owner.equals("org/lwjgl/glfw/GLFW")
                                && call.equals("glfwSwapBuffers") && type.equals("(J)V");
                        if (firstPresentation) super.visitInsn(Opcodes.DUP2);
                        super.visitMethodInsn(opcode, owner, call, type, itf);
                        if (firstPresentation) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "antikristianos/pzoptpreloader/StartupScreens",
                                    "focusInitialWindow", "(J)V", false);
                            presentations[0]++;
                        }
                    }
                };
            }
        }, 0);
        if (presentations[0] != 1) throw new IOException("Initial display presentation count=" + presentations[0]);
        return writer.toByteArray();
    }

    public static boolean nativeLogo(String name){return name.equals(LOGO)||name.startsWith(LOGO+"$");}
    public static void retainNativeLogos(Map<String,byte[]> definitions)throws IOException{
        byte[] logo=definitions.get(LOGO);if(logo==null)throw new IOException("Original logo override missing");
        var methods=Compatibility.methods(logo);
        if(!"600be2715e46a27aaa54cb140ecce115c81c81bc29bd1bfefdca7dc23893b10e".equals(methods.get("render()V"))
                ||!"11ae3731e6cefb055a8fa05cdbfc4b4808398deda8ffd4251a86fc9a96272299".equals(methods.get("update()Lzombie/gameStates/GameStateMachine$StateAction;")))throw new IOException("Original logo skip boundary changed");
        if(!definitions.keySet().stream().filter(StartupScreens::nativeLogo).collect(java.util.stream.Collectors.toSet()).equals(Set.of(LOGO,LOGO+"$LogoElement")))throw new IOException("Original logo family changed");
        definitions.keySet().removeIf(StartupScreens::nativeLogo);
    }
    public static byte[] patch(String name,byte[] bytes)throws IOException{
        if(!name.equals(WINDOW))return bytes;
        String actual=Compatibility.methods(bytes).get("init()V"),expected="bc3409d0d7b6f57435030078469ce206cb281fc2d150216337d360ace54be742";
        if(!expected.equals(actual)&&!NativeSource.rc1RepairPin(expected,actual))throw new IOException("Startup warning boundary changed");
        ClassReader reader=new ClassReader(bytes);ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);int[] calls={0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String method,String descriptor,String signature,String[] exceptions){
                MethodVisitor target=super.visitMethod(access,method,descriptor,signature,exceptions);
                if(!method.equals("init")||!descriptor.equals("()V"))return target;
                return new MethodVisitor(Opcodes.ASM9,target){
                    @Override public void visitMethodInsn(int op,String owner,String call,String type,boolean itf){
                        if(op==Opcodes.INVOKESTATIC&&owner.equals("pzopt/Overrides")&&call.equals("enabled")&&type.equals("()Z")){
                            super.visitInsn(Opcodes.ICONST_0);calls[0]++;
                        }else super.visitMethodInsn(op,owner,call,type,itf);
                    }
                };
            }
        },0);
        if(calls[0]!=1)throw new IOException("Startup warning gate count="+calls[0]);return writer.toByteArray();
    }
}
