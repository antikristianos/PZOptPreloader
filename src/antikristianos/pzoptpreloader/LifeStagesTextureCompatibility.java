package antikristianos.pzoptpreloader;

import java.io.*;
import java.lang.instrument.*;
import java.lang.invoke.*;
import java.nio.file.*;
import java.security.ProtectionDomain;
import net.bytebuddy.jar.asm.*;
import zombie.characters.IsoGameCharacter;
import zombie.core.skinnedmodel.visual.HumanVisual;

/** Original Life Stages remains an external input. Adapt only its reviewed overload capture. */
public final class LifeStagesTextureCompatibility {
    public static final String TARGET="pz/playablechildren/PatchChildTextureBake$CaptureHumanVisual";
    public static final String ARCHIVE="fd53c4948cc676279209c8caec69e48e10ae61824b58865dbdb865a1269389d5";
    public static final String RESOURCE="08222de0b2cba6024b0792998fd8485b417f702dec95c5345c0eaa97b682a554";
    private static final String OWNER="pz/playablechildren/PatchChildTextureBake";
    private static volatile MethodHandle remember,await;
    private static volatile VarHandle pendingTextures;
    private static volatile Path originalJar;
    private static boolean installed;
    private LifeStagesTextureCompatibility(){}
    public static boolean supported(){
        return !RuntimeState.server && RuntimeState.payload!=null
            && Build423Compatibility.supportsRevision(Compatibility.runtimeRevision())
            && NativeSource.LATEST_COMMIT.equals(NativeSource.sourceCommit(RuntimeState.payload));
    }
    public static synchronized void install(Instrumentation instrumentation){
        if(installed||!supported())return;
        instrumentation.addTransformer(new ClassFileTransformer(){
            @Override public byte[] transform(ClassLoader loader,String name,Class<?> redefined,ProtectionDomain domain,byte[] input){
                if(redefined!=null||!TARGET.equals(name))return null;
                try{
                    if(domain==null||domain.getCodeSource()==null)throw new IOException("Missing original archive identity");
                    Path jar=Path.of(domain.getCodeSource().getLocation().toURI()).toRealPath();
                    if(!ARCHIVE.equals(Compatibility.hash(Files.readAllBytes(jar))))throw new IOException("Unreviewed Life Stages archive");
                    byte[] output=patch(input);originalJar=jar;
                    System.out.println("[PZOptPreloader/LifeStages] reviewed texture capture accepts native init overloads; original stage textures retained");
                    return output;
                }catch(Exception|LinkageError error){
                    System.err.println("[PZOptPreloader/LifeStages] texture compatibility refused: "+error);return null;
                }
            }
        },false);
        installed=true;
    }
    public static byte[] patch(byte[] input)throws IOException {
        if(!RESOURCE.equals(Compatibility.hash(input)))throw new IOException("Unreviewed Life Stages capture advice");
        ClassReader reader=new ClassReader(input);ClassWriter writer=new ClassWriter(reader,0);int[] sites={0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public AnnotationVisitor visitAnnotation(String descriptor,boolean visible){
                if(descriptor.equals("Lme/zed_0xff/zombie_buddy/Patch;")){sites[0]++;return null;}
                return super.visitAnnotation(descriptor,visible);
            }
        },0);
        if(sites[0]!=1)throw new IOException("Original capture registration differs");return writer.toByteArray();
    }
    private static synchronized MethodHandle originalRemember()throws Exception {
        if(remember!=null)return remember;
        ClassLoader loader=LifeStagesTextureCompatibility.class.getClassLoader();Class<?> owner=Class.forName(OWNER.replace('/','.'),false,loader);
        if(originalJar==null||!originalJar.equals(Path.of(owner.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath()))throw new IOException("Original texture owner differs");
        try(InputStream input=loader.getResourceAsStream(OWNER+".class")){
            if(input==null||!"c2c07ed16134c657f630094728a9182606ea812401d992ff4ac3d9b25591897c".equals(Compatibility.hash(input.readAllBytes())))throw new IOException("Original texture owner resource differs");
        }
        MethodHandles.Lookup lookup=MethodHandles.publicLookup();
        await=lookup.findStatic(owner,"awaitTextures",MethodType.methodType(void.class,Object.class,java.util.ArrayList.class));
        pendingTextures=MethodHandles.privateLookupIn(zombie.core.skinnedmodel.model.ModelInstanceTextureCreator.class,MethodHandles.lookup())
            .findVarHandle(zombie.core.skinnedmodel.model.ModelInstanceTextureCreator.class,"texturesNotReady",java.util.ArrayList.class);
        return remember=lookup.findStatic(owner,"remember",MethodType.methodType(void.class,Object.class,HumanVisual.class));
    }
    /** Nonhuman/null inputs clear a pooled creator's old stage through the original policy. */
    public static void capture(Object creator,Object input){
        if(originalJar==null)return;
        Object visual=input instanceof IsoGameCharacter character?character.getVisual():input;
        HumanVisual human=visual instanceof HumanVisual value?value:null;
        try{MethodHandle callback=remember;if(callback==null)callback=originalRemember();callback.invokeExact(creator,human);}
        catch(Throwable error){throw new IllegalStateException("Verified Life Stages texture capture unavailable",error);}
    }
    public static void completed(zombie.core.skinnedmodel.model.ModelInstanceTextureCreator creator){
        if(originalJar==null)return;
        try{if(remember==null)originalRemember();java.util.ArrayList textures=(java.util.ArrayList)pendingTextures.get(creator);await.invokeExact((Object)creator,textures);}
        catch(Throwable error){throw new IllegalStateException("Verified Life Stages texture readiness unavailable",error);}
    }
}
