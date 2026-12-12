package antikristianos.pzoptpreloader;

import java.io.IOException;
import net.bytebuddy.jar.asm.*;

/** B42.22 client: defer the installed next-frame scatter until all late shoreline surfaces have read this frame. */
public final class ShoreReflectionRepair {
    public static final String TARGET="zombie/iso/fboRenderChunk/FBORenderCell";
    public static final String DESCRIPTOR="(Lzombie/iso/IsoCell$PerPlayerRender;IJ)V";
    private static final String STATE="antikristianos/pzoptpreloader/ShoreReflectionState";
    private static final String NAME="performRenderTiles",ORIGINAL="pzoptPreloaderRenderTilesBeforeReflectionFinish",FINISH="pzoptPreloaderFinishShoreReflections";
    private static final String PUDDLES="pzoptPreloaderShorePuddlesWithoutSnow",PUDDLES_DESC="(L"+TARGET+";II)V";
    private static final String HASH="b2425759ca540d918331aaadfc2cce36d8522f41d7f4dd63da7a0acdaefda713";
    private ShoreReflectionRepair() { }
    public static byte[] patch(String name,byte[] bytes)throws IOException {
        if(!TARGET.equals(name))return bytes;
        ClassReader reader=new ClassReader(bytes);
        String descriptor=NativeSource.rc1Repair()?"(IJ)V":DESCRIPTOR;
        String actual=Compatibility.methods(bytes).get(NAME+descriptor);
        if(!TARGET.equals(reader.getClassName())||!RepairProfiles.matches(HASH,actual))
            throw new IOException("Unsupported late-shore reflection boundary: "+name+" actual="+actual);
        int[] hits=new int[4];
        ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int a,String n,String d,String s,String[] e){
                if(n.equals(ORIGINAL)||n.equals(FINISH)||n.equals(PUDDLES))throw new IllegalStateException("Late-shore scope already present");
                if(!n.equals(NAME)||!d.equals(descriptor))return super.visitMethod(a,n,d,s,e);
                wrapper(super.visitMethod(a,n,d,s,e),descriptor);
                return new MethodVisitor(Opcodes.ASM9,super.visitMethod(a,ORIGINAL,d,s,e)){
                    @Override public void visitMethodInsn(int op,String owner,String method,String desc,boolean itf){
                        if(op==Opcodes.INVOKESTATIC&&owner.equals("pzopt/Ssr")&&method.equals("afterWater")&&desc.equals("()V")){
                            hits[0]++;super.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,"defer","()V",false);return;
                        }
                        if(owner.equals("pzopt/CapsuleShadow")&&method.equals("beforeFog")&&desc.equals("(I)V")){
                            hits[3]++;super.visitMethodInsn(Opcodes.INVOKESTATIC,TARGET,FINISH,"()V",false);
                        }
                        if(owner.equals(TARGET)&&method.equals("renderWaterShore")&&desc.equals("(I)V"))hits[1]++;
                        if(owner.equals(TARGET)&&method.equals("renderPuddlesTranslucentFloorsOnly")&&desc.equals("(II)V")){
                            if(op!=Opcodes.INVOKEVIRTUAL)throw new IllegalStateException("Unsupported shore puddle invocation");
                            hits[2]++;super.visitMethodInsn(Opcodes.INVOKESTATIC,TARGET,PUDDLES,PUDDLES_DESC,false);return;
                        }
                        super.visitMethodInsn(op,owner,method,desc,itf);
                    }
                };
            }
            @Override public void visitEnd(){
                MethodVisitor puddles=super.visitMethod(Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC|Opcodes.ACC_SYNTHETIC,PUDDLES,PUDDLES_DESC,null,null);
                Label allowed=new Label();puddles.visitCode();
                puddles.visitMethodInsn(Opcodes.INVOKESTATIC,"zombie/iso/fboRenderChunk/FBORenderSnow","getInstance","()Lzombie/iso/fboRenderChunk/FBORenderSnow;",false);
                puddles.visitMethodInsn(Opcodes.INVOKEVIRTUAL,"zombie/iso/fboRenderChunk/FBORenderSnow","isSnowAnywhere","()Z",false);
                puddles.visitJumpInsn(Opcodes.IFEQ,allowed);puddles.visitInsn(Opcodes.RETURN);
                puddles.visitLabel(allowed);puddles.visitFrame(Opcodes.F_SAME,0,null,0,null);
                puddles.visitVarInsn(Opcodes.ALOAD,0);puddles.visitVarInsn(Opcodes.ILOAD,1);puddles.visitVarInsn(Opcodes.ILOAD,2);
                puddles.visitMethodInsn(Opcodes.INVOKEVIRTUAL,TARGET,"renderPuddlesTranslucentFloorsOnly","(II)V",false);
                puddles.visitInsn(Opcodes.RETURN);puddles.visitMaxs(0,0);puddles.visitEnd();
                MethodVisitor m=super.visitMethod(Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC|Opcodes.ACC_SYNTHETIC,FINISH,"()V",null,null);
                Label done=new Label();m.visitCode();m.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,"consume","()Z",false);
                m.visitJumpInsn(Opcodes.IFEQ,done);m.visitMethodInsn(Opcodes.INVOKESTATIC,"pzopt/Ssr","afterWater","()V",false);
                m.visitLabel(done);m.visitFrame(Opcodes.F_SAME,0,null,0,null);m.visitInsn(Opcodes.RETURN);m.visitMaxs(0,0);m.visitEnd();
                super.visitEnd();
            }
        },0);
        if(hits[0]!=1||hits[1]!=1||hits[2]!=1||hits[3]!=1)throw new IOException("Unsupported early-water/late-shore shape");
        return writer.toByteArray();
    }
    private static void wrapper(MethodVisitor m,String descriptor){
        boolean rc1=descriptor.equals("(IJ)V");int player=rc1?1:2,clock=player+1,failure=clock+2;
        Label start=new Label(),end=new Label(),handler=new Label();
        m.visitCode();m.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,"begin","()V",false);
        m.visitTryCatchBlock(start,end,handler,"java/lang/Throwable");m.visitLabel(start);
        m.visitVarInsn(Opcodes.ALOAD,0);if(!rc1)m.visitVarInsn(Opcodes.ALOAD,1);m.visitVarInsn(Opcodes.ILOAD,player);m.visitVarInsn(Opcodes.LLOAD,clock);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL,TARGET,ORIGINAL,descriptor,false);m.visitLabel(end);
        m.visitMethodInsn(Opcodes.INVOKESTATIC,TARGET,FINISH,"()V",false);m.visitInsn(Opcodes.RETURN);
        m.visitLabel(handler);m.visitFrame(Opcodes.F_SAME1,0,null,1,new Object[]{"java/lang/Throwable"});m.visitVarInsn(Opcodes.ASTORE,failure);
        m.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,"abort","()V",false);m.visitVarInsn(Opcodes.ALOAD,failure);m.visitInsn(Opcodes.ATHROW);
        m.visitMaxs(0,0);m.visitEnd();
    }
}
