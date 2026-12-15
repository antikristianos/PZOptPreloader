package antikristianos.pzoptpreloader;

import java.io.*;
import java.lang.instrument.*;
import java.nio.file.*;
import java.security.ProtectionDomain;
import net.bytebuddy.jar.asm.*;

/** Exact RC2 API projection for the external official Viewpoint 0.1.7 archive. */
public final class ViewpointSaveCompatibility {
    public static final String TARGET="viewpoint/far/LodCache";
    public static final String RESOURCE="946612112e095c873fa39a94c6c37e013b29039aceeb79bf458eb965377a670c";
    private static final String NATIVE_RESOURCE="f615dbc11c07191b504398181774732e6c06a886062c2cf88a2041832c0d33d0";
    private ViewpointSaveCompatibility(){}
    public static void install(Instrumentation instrumentation){
        if(!LifeStagesTextureCompatibility.supported())return;
        instrumentation.addTransformer(new ClassFileTransformer(){
            @Override public byte[] transform(ClassLoader loader,String name,Class<?> redefined,ProtectionDomain domain,byte[] input){
                if(redefined!=null||!TARGET.equals(name))return null;
                try{
                    if(domain==null||domain.getCodeSource()==null)throw new IOException("Missing Viewpoint archive provenance");
                    String archive=Compatibility.hash(Files.readAllBytes(Path.of(domain.getCodeSource().getLocation().toURI())));
                    // This release already reads the save name through IsoWorld.getWorld().
                    if(ViewpointVerifiedBridge.ORIGINAL_0171.equals(archive)&&NATIVE_RESOURCE.equals(Compatibility.hash(input)))return null;
                    if(!"8d0d5a73227d3ba0724cab076f621435ebaed8ed2c73bfaf7d32a90b0a249e1f".equals(archive))throw new IOException("Unreviewed Viewpoint archive");
                    byte[] output=patch(input);System.out.println("[PZOptPreloader/Viewpoint] reviewed LOD cache reads the native RC2 save-name getter");return output;
                }catch(Exception|LinkageError error){System.err.println("[PZOptPreloader/Viewpoint] LOD save API bridge refused: "+error);return null;}
            }
        },false);
    }
    public static byte[] patch(byte[] input)throws IOException {
        if(!RESOURCE.equals(Compatibility.hash(input)))throw new IOException("Unreviewed Viewpoint LOD cache");
        ClassReader reader=new ClassReader(input);ClassWriter writer=new ClassWriter(reader,0);int[] sites={0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){@Override public MethodVisitor visitMethod(int access,String name,String descriptor,String signature,String[] exceptions){
            return new MethodVisitor(Opcodes.ASM9,super.visitMethod(access,name,descriptor,signature,exceptions)){
                @Override public void visitFieldInsn(int opcode,String owner,String field,String desc){
                    if(opcode==Opcodes.GETSTATIC&&owner.equals("zombie/core/Core")&&field.equals("gameSaveWorld")&&desc.equals("Ljava/lang/String;")){
                        sites[0]++;super.visitMethodInsn(Opcodes.INVOKESTATIC,owner,"gameSaveWorld","()Ljava/lang/String;",false);
                    }else super.visitFieldInsn(opcode,owner,field,desc);
                }
            };
        }},0);
        if(sites[0]!=1)throw new IOException("Native save-name read differs");return writer.toByteArray();
    }
}
