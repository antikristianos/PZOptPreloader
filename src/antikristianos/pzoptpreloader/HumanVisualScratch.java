package antikristianos.pzoptpreloader;

import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.zip.*;
import java.lang.instrument.*;
import java.security.ProtectionDomain;
import net.bytebuddy.jar.asm.*;

/** Separate the native shared clothing-location scratch list by updater thread. */
public final class HumanVisualScratch {
    private static final ThreadLocal<List<?>> LOCAL=ThreadLocal.withInitial(ArrayList::new);
    private static boolean completed,completing,refused;
    private HumanVisualScratch(){ }
    public static List<?> redirect(List<?> incoming){
        if(!Compatibility.developmentRuntime()||!NativeState.valid||incoming!=NativeState.shared)return incoming;
        return LOCAL.get();
    }
    /** Recursive type loading can miss Buddy's initial target snapshot. Complete at its existing lifecycle. */
    public static synchronized void afterJavaMods(){
        if(completed||completing||refused||!Compatibility.developmentRuntime()
            ||!java.util.Set.of(Rc1Compatibility.REVISION_3,Rc1Compatibility.REVISION_4).contains(Compatibility.runtimeRevision())
            ||!NativeSource.LATEST_COMMIT.equals(NativeSource.sourceCommit(RuntimeState.payload)))return;
        completing=true;
        try(ZipFile game=new ZipFile(Compatibility.gameJar().toFile())){
            var entry=game.getEntry("zombie/core/skinnedmodel/visual/HumanVisual.class");
            if(entry==null)throw new IOException("Native outfit input missing");
            try(InputStream input=game.getInputStream(entry)){
                if(!Compatibility.hash(input.readAllBytes()).equals("59f86fd13cf79a7c12c456a6dee26d5afa5649f551a3d848a2ef8bb13e28e04f"))throw new IOException("Native outfit input changed");
            }
            Field field=Class.forName("me.zed_0xff.zombie_buddy.Loader").getDeclaredField("g_instrumentation");field.setAccessible(true);
            Instrumentation instrumentation=(Instrumentation)field.get(null);
            Class<?> target=Class.forName("zombie.core.skinnedmodel.visual.HumanVisual",false,HumanVisualScratch.class.getClassLoader());
            if(instrumentation==null||!instrumentation.isModifiableClass(target))throw new IOException("Native outfit target is not modifiable");
            byte[][] live={null};ClassFileTransformer observer=new ClassFileTransformer(){
                @Override public byte[] transform(ClassLoader loader,String name,Class<?> type,ProtectionDomain domain,byte[] bytes){if(type==target)live[0]=bytes.clone();return null;}
            };
            instrumentation.addTransformer(observer,true);
            try{instrumentation.retransformClasses(target);}finally{instrumentation.removeTransformer(observer);}
            if(live[0]==null)throw new IOException("Missing effective outfit target");
            int[] calls={0,0};
            new ClassReader(live[0]).accept(new ClassVisitor(Opcodes.ASM9){
                @Override public MethodVisitor visitMethod(int access,String name,String descriptor,String signature,String[] exceptions){
                    int slot=name.equals("getItemVisualLocations")&&descriptor.equals("(Lzombie/core/skinnedmodel/visual/ItemVisuals;Ljava/util/List;)V")?0:
                        name.equals("addClothingItem")&&descriptor.equals("(Lzombie/core/skinnedmodel/visual/ItemVisuals;Ljava/util/List;Ljava/lang/String;Lzombie/core/skinnedmodel/population/ClothingItemReference;)Lzombie/core/skinnedmodel/visual/ItemVisual;")?1:-1;
                    if(slot<0)return null;
                    return new MethodVisitor(Opcodes.ASM9){@Override public void visitMethodInsn(int opcode,String owner,String method,String desc,boolean itf){
                        if(opcode==Opcodes.INVOKESTATIC&&owner.equals("antikristianos/pzoptpreloader/HumanVisualScratch")&&method.equals("redirect")&&desc.equals("(Ljava/util/List;)Ljava/util/List;"))calls[slot]++;
                    }};
                }
            },ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
            if(calls[0]!=1||calls[1]!=1)throw new IOException("Native outfit advice missing or duplicated: "+calls[0]+"/"+calls[1]);
            completed=true;System.out.println("[PZOptPreloader] native clothing scratch advice verified after Java loading");
        }catch(Throwable error){refused=true;System.err.println("[PZOptPreloader] native clothing scratch completion refused: "+error);}
        finally{completing=false;}
    }
    private static final class NativeState {
        static final List<?> shared;static final boolean valid;
        static {List<?> list=null;boolean matches=false;try(ZipFile game=new ZipFile(Compatibility.gameJar().toFile())){
            var entry=game.getEntry("zombie/core/skinnedmodel/visual/HumanVisual.class");
            if(entry!=null)try(InputStream in=game.getInputStream(entry)){matches=Compatibility.hash(in.readAllBytes()).equals("59f86fd13cf79a7c12c456a6dee26d5afa5649f551a3d848a2ef8bb13e28e04f");}
            if(matches){Class<?> type=Class.forName("zombie.core.skinnedmodel.visual.HumanVisual");Field field=type.getDeclaredField("itemVisualLocations");field.setAccessible(true);list=(List<?>)field.get(null);}
        }catch(ReflectiveOperationException|IOException error){System.err.println("[PZOptPreloader] Native outfit scratch boundary unavailable: "+error);matches=false;}
        shared=list;valid=matches&&list!=null;}
    }
}
