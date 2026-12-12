package antikristianos.pzoptpreloader;

import java.io.*;
import java.lang.instrument.*;
import java.net.*;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.jar.*;
import net.bytebuddy.jar.asm.*;
import net.bytebuddy.jar.asm.commons.*;

/** Adapts the removed B42.21 scale field in the installed optional mod, never copying its code. */
public final class PeekNativeApi {
    private static final String PREFIX="pzmod/peekaview/";
    private static final String PLAYER_ADVICE=PREFIX+"Patch_IsoPlayer$Patch_render";
    private static final String PLAYER_ADVICE_SHA="b37623ad4cda538c8090575e14a96b3e6b4275f8d42fe1a9600e9ddb4a05aa9f";
    private static final String PAV_TEMP_ADVICE_SHA="6c2af454891ad169f4403fc8af6f0f49cddd69e2f0e3d9d9665582a0c17fd332";
    private static boolean installed;
    private PeekNativeApi() { }
    public static synchronized void install() throws Exception {
        if(installed)return;
        if(!Compatibility.currentGame())throw new IllegalStateException("Peek API adapter requires a verified game");
        boolean rc1=Build423Compatibility.supports(RuntimeState.payload,Compatibility.runtimeRevision());
        ClassLoader loader=PeekNativeApi.class.getClassLoader();
        URL resource=loader.getResource(PREFIX+"PeekAViewMod.class");
        if(resource==null || !(resource.openConnection() instanceof JarURLConnection connection))throw new IOException("Selected PeekAView JAR is unavailable");
        Set<String> targets=new HashSet<>();Map<String,byte[]> foreign=new HashMap<>();
        try(JarFile jar=new JarFile(new File(connection.getJarFileURL().toURI()))) {
            if(rc1){
                JarEntry advice=jar.getJarEntry(PLAYER_ADVICE+".class");
                if(advice==null)throw new IOException("Missing reviewed RC1 Peek player advice");
                try(InputStream in=jar.getInputStream(advice)){verifyRc1Advice(in.readAllBytes());}
            }
            for(var entry:jar.stream().filter(e->e.getName().startsWith(PREFIX)&&e.getName().endsWith(".class")).toList()) {
                byte[] bytes;try(InputStream in=jar.getInputStream(entry)){bytes=in.readAllBytes();}
                String name=entry.getName().substring(0,entry.getName().length()-6);
                new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9){
                    @Override public AnnotationVisitor visitAnnotation(String descriptor,boolean visible){
                        if(!descriptor.equals("Lme/zed_0xff/zombie_buddy/Patch;"))return null;
                        return new AnnotationVisitor(Opcodes.ASM9){
                            @Override public void visit(String key,Object value){if(key.equals("className")&&value instanceof String s)targets.add(s.replace('.','/'));}
                        };
                    }
                },ClassReader.SKIP_CODE|ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
                foreign.put(name,adapt(bytes,rc1));
            }
        }
        Map<String,byte[]> checked=new HashMap<>();
        for(String name:RuntimeState.payload.classNames())checked.put(name,RuntimeState.payload.classBytes(name,false));
        checked.putAll(foreign);
        try(JarFile game=new JarFile(Compatibility.gameJar().toFile())){ClassReferences.verify(checked,game);}
        var field=Class.forName("me.zed_0xff.zombie_buddy.Loader").getDeclaredField("g_instrumentation");field.setAccessible(true);
        Instrumentation instrumentation=(Instrumentation)field.get(null);
        instrumentation.addTransformer(new ClassFileTransformer(){
            @Override public byte[] transform(ClassLoader cl,String name,Class<?> type,ProtectionDomain domain,byte[] bytes){
                return name!=null && (name.startsWith(PREFIX)||targets.contains(name))?adapt(bytes,rc1):null;
            }
        },true);
        List<Class<?>> loaded=new ArrayList<>();
        for(Class<?> type:instrumentation.getAllLoadedClasses()) {
            String name=type.getName().replace('.','/');
            if((name.startsWith(PREFIX)||targets.contains(name))&&instrumentation.isModifiableClass(type))loaded.add(type);
        }
        instrumentation.retransformClasses(loaded.toArray(Class<?>[]::new));
        installed=true;
    }
    public static byte[] adapt(byte[] bytes) {
        return adapt(bytes,false);
    }
    static void verifyRc1Advice(byte[] bytes)throws IOException {
        String hash=Compatibility.hash(bytes);
        if(!PLAYER_ADVICE_SHA.equals(hash)&&!PAV_TEMP_ADVICE_SHA.equals(hash))throw new IOException("Changed RC1 Peek player advice");
    }
    private static byte[] adapt(byte[] bytes,boolean rc1) {
        ClassReader reader=new ClassReader(bytes);ClassWriter writer=new ClassWriter(reader,0);
        boolean[] changed={false};
        ClassVisitor remapped=new ClassRemapper(writer,new Remapper(Opcodes.ASM9){
            @Override public String map(String type){
                if(type.equals("zombie/util/list/PZArrayList")){changed[0]=true;return "java/util/List";}
                return type;
            }
        });
        reader.accept(new ClassVisitor(Opcodes.ASM9,remapped){
            @Override public MethodVisitor visitMethod(int access,String name,String descriptor,String signature,String[] exceptions){
                return new MethodVisitor(Opcodes.ASM9,super.visitMethod(access,name,descriptor,signature,exceptions)){
                    @Override public void visitFieldInsn(int opcode,String owner,String field,String type){
                        // The reviewed advice immediately returns for the cached renderer.
                        // RC1 removed only the legacy renderer toggle; do not restore that path.
                        boolean player=reader.getClassName().equals(PLAYER_ADVICE)&&name.equals("enter")
                            &&descriptor.equals("(Lzombie/characters/IsoPlayer;FFFZILpzmod/peekaview/FakeFrameState;FFFLzombie/iso/IsoGridSquare;Lzombie/iso/IsoGridSquare;)V")
                            ||reader.getClassName().equals("zombie/characters/IsoPlayer")&&name.equals("render")
                            &&descriptor.equals("(FFFLzombie/core/textures/ColorInfo;ZZLzombie/core/opengl/Shader;)V");
                        if(rc1&&player&&opcode==Opcodes.GETSTATIC&&owner.equals("zombie/core/PerformanceSettings")&&field.equals("fboRenderChunk")&&type.equals("Z")){
                            super.visitInsn(Opcodes.ICONST_1);changed[0]=true;
                        } else if(opcode==Opcodes.GETSTATIC&&owner.equals("zombie/core/Core")&&field.equals("tileScale")&&type.equals("I")) {
                            super.visitInsn(Opcodes.ICONST_2);changed[0]=true;
                        } else super.visitFieldInsn(opcode,owner,field,type);
                    }
                    @Override public void visitMethodInsn(int opcode,String owner,String method,String type,boolean itf){
                        if(owner.equals("zombie/util/list/PZArrayList")&&opcode==Opcodes.INVOKEVIRTUAL){
                            super.visitMethodInsn(Opcodes.INVOKEINTERFACE,"java/util/List",method,type,true);changed[0]=true;
                        } else super.visitMethodInsn(opcode,owner,method,type,itf);
                    }
                };
            }
        },0);
        return changed[0]?writer.toByteArray():bytes;
    }
}
