package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.Set;
import net.bytebuddy.jar.asm.*;

/** Viewpoint can replace IsoCell.render, including the sole call to Ground.frameStart. */
public final class ViewpointGroundTracks {
    private static final String HOOKS="viewpoint/Hooks";
    private static final Map<String,String> PINS=Map.of(
        HOOKS,"d3610e616a33c14142477304300a15236da631f384fad2c51ef3db7e9e414043",
        "viewpoint/FP","5ccff40b51a9dab4ea0063272c1ed2d206e48d79dc41e87a9023091410fd0ed2",
        "viewpoint/Patch_IsoCell","7d18487dbef2904016e35c00b1be37c509f39af9db3446ffdf0ae4eff959d0a3");
    private static volatile boolean installed, failed;
    private static MethodHandle tracks, overrides, frameStart;

    private ViewpointGroundTracks() {}

    public static synchronized void afterJavaMods(){
        if(installed||failed||!ViewpointAnimationCompatibility.selected()
            ||!NativeSource.BUILD_423_HAIR_COMMIT.equals(NativeSource.sourceCommit(RuntimeState.payload)))return;
        try {
            var lookup=MethodHandles.publicLookup();
            var loader=ViewpointGroundTracks.class.getClassLoader();
            tracks=lookup.findStaticGetter(Class.forName("pzopt.Config",false,loader),"GROUND_TRACKS",boolean.class);
            overrides=lookup.findStatic(Class.forName("pzopt.Overrides",false,loader),"enabled",MethodType.methodType(boolean.class));
            frameStart=lookup.findStatic(Class.forName("pzopt.Ground",false,loader),"frameStart",MethodType.methodType(void.class,int.class));
            installed=ViewpointVerifiedBridge.install(PINS,Set.of(HOOKS),ViewpointGroundTracks::patch,()->failed=true);
            if(installed)System.out.println("[PZOptPreloader/Viewpoint] ground tracks follow perspective movement");
        } catch(ClassNotFoundException waiting) {
            // The final Java mod selection will retry after PZO becomes available.
        } catch(Exception|LinkageError error) {
            disable(error);
        }
    }

    private static void disable(Throwable error){
        failed=true;
        System.err.println("[PZOptPreloader/Viewpoint] perspective ground tracks inactive: "+error);
    }

    // Only the successful player-zero perspective path skips ISO. Warmup, fallback, split
    // screens and failed scene builds keep their original PZO call. Frame replays never enter here.
    public static void onCellResult(boolean skipped){
        if(!skipped||!installed||failed||!ViewpointAnimationCompatibility.selected())return;
        try {
            if((boolean)tracks.invokeExact()&&(boolean)overrides.invokeExact())frameStart.invokeExact(0);
        } catch(Throwable error) {
            disable(error);
        }
    }

    private static byte[] patch(String name,byte[] bytes)throws IOException{
        var reader=new ClassReader(bytes);
        if(!HOOKS.equals(name)||!HOOKS.equals(reader.getClassName()))throw new IOException("Unexpected cell hook");
        var writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        int[] sites={0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String method,String desc,String sig,String[] errors){
                MethodVisitor out=super.visitMethod(access,method,desc,sig,errors);
                if(!method.equals("skipIsoCellRender")||!desc.equals("(Lzombie/iso/IsoCell;)Z"))return out;
                return new MethodVisitor(Opcodes.ASM9,out){
                    @Override public void visitInsn(int opcode){
                        if(opcode==Opcodes.IRETURN){
                            super.visitInsn(Opcodes.DUP);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,Type.getInternalName(ViewpointGroundTracks.class),
                                "onCellResult","(Z)V",false);
                            sites[0]++;
                        }
                        super.visitInsn(opcode);
                    }
                };
            }
        },0);
        if(sites[0]!=1)throw new IOException("Viewpoint cell return changed");
        return writer.toByteArray();
    }
}
