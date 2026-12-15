package antikristianos.pzoptpreloader;

import java.io.*;
import java.lang.instrument.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.security.ProtectionDomain;
import net.bytebuddy.jar.asm.*;

/** Complete the original registered tick gate after recursive class loading has settled. */
public final class ViewpointTickCompatibility {
    private static boolean installed,installing,refused;
    private ViewpointTickCompatibility(){}
    public static synchronized void afterJavaMods(){
        if(installed||installing||refused||!LifeStagesTextureCompatibility.supported()||!ViewpointAnimationCompatibility.selected())return;
        installing=true;
        try{
            ClassLoader loader=ViewpointTickCompatibility.class.getClassLoader();
            Class<?> advice=Class.forName("viewpoint.Patch_TickUpdate",false,loader);
            String archive=Compatibility.hash(Files.readAllBytes(Path.of(advice.getProtectionDomain().getCodeSource().getLocation().toURI())));
            if(!"8d0d5a73227d3ba0724cab076f621435ebaed8ed2c73bfaf7d32a90b0a249e1f".equals(archive)
                &&!ViewpointVerifiedBridge.ORIGINAL_0171.equals(archive))throw new IOException("Unreviewed Viewpoint archive");
            try(InputStream input=loader.getResourceAsStream("viewpoint/Patch_TickUpdate.class")){
                if(input==null||!"8a110e9bb4ca798fa0599ad57c3a9a47c4f46611828a445d688c10ec730878e3".equals(Compatibility.hash(input.readAllBytes())))throw new IOException("Unreviewed original tick advice");
            }
            Field field=Class.forName("me.zed_0xff.zombie_buddy.Loader").getDeclaredField("g_instrumentation");field.setAccessible(true);
            Instrumentation instrumentation=(Instrumentation)field.get(null);
            Class<?> target=Class.forName("zombie.gameStates.IngameState",false,loader);
            if(instrumentation==null||!instrumentation.isModifiableClass(target))throw new IOException("Native tick class is not modifiable");
            byte[][] live={null};ClassFileTransformer observer=new ClassFileTransformer(){@Override public byte[] transform(ClassLoader l,String n,Class<?> type,ProtectionDomain domain,byte[] bytes){if(type==target)live[0]=bytes.clone();return null;}};
            // Reapply the already registered original transformers to their native
            // target. No replacement world-update body or time setter is installed.
            instrumentation.addTransformer(observer,true);
            try{instrumentation.retransformClasses(target);}finally{instrumentation.removeTransformer(observer);}
            if(live[0]==null)throw new IOException("Missing effective tick class");int[] gates={0,0};
            new ClassReader(live[0]).accept(new ClassVisitor(Opcodes.ASM9){@Override public MethodVisitor visitMethod(int a,String n,String d,String s,String[] e){
                if(!n.equals("update")||!d.equals("()Lzombie/gameStates/GameStateMachine$StateAction;"))return null;
                return new MethodVisitor(Opcodes.ASM9){@Override public void visitMethodInsn(int op,String owner,String name,String desc,boolean itf){if(owner.equals("viewpoint/TickHooks")){if(name.equals("updating"))gates[0]++;if(name.equals("updated"))gates[1]++;}}};
            }},0);
            if(gates[0]!=1||gates[1]!=1)throw new IOException("Original tick gate missing or duplicated: "+gates[0]+"/"+gates[1]);
            installed=true;System.out.println("[PZOptPreloader/Viewpoint] original native world-update tick gate verified after Java loading");
        }catch(ClassNotFoundException waiting){/* Retry only at an existing Java/Lua lifecycle boundary. */}
        catch(Throwable error){refused=true;System.err.println("[PZOptPreloader/Viewpoint] original world-update tick gate unavailable: "+error);}
        finally{installing=false;}
    }
}
