package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.util.Map;
import net.bytebuddy.jar.asm.*;

/** Exact current-source boundaries; no native region implementation is replaced. */
public final class RippleWorkerRepair {
    private static final String RIPPLES="pzopt/Ripples", BATCH="pzopt/UpdateBatch";
    private static final String QUEUE="antikristianos/pzoptpreloader/RippleWorkerQueue";
    private static final Map<String,String> PINS=Map.of(
        RIPPLES,"c49eb1793c49e7af48a8e844a0883dfa055b88da768b35c01ce49392014415e0",
        BATCH,"90d0c6cbd6f693165db0f0c01338d37ed106986ed0a07c769339d4bd722da713");
    private RippleWorkerRepair() {}
    public static byte[] patch(String name,byte[] bytes)throws IOException {
        if(!PINS.containsKey(name))return bytes;
        String target=name.equals(RIPPLES)?"zombieUpdated(Lzombie/characters/IsoZombie;)V":"joinPending()V";
        if(!RepairProfiles.matches(PINS.get(name),Compatibility.methods(bytes).get(target)))
            throw new IOException("Unreviewed ripple worker boundary: "+name+"."+target);
        ClassReader reader=new ClassReader(bytes);
        if(!name.equals(reader.getClassName()))throw new IOException("Ripple worker class identity differs");
        ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        int[] edits={0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int a,String n,String d,String s,String[] e) {
                MethodVisitor out=super.visitMethod(a,n,d,s,e);
                if(!(n+d).equals(target))return out;
                return new MethodVisitor(Opcodes.ASM9,out){
                    @Override public void visitCode() {
                        super.visitCode();
                        if(name.equals(RIPPLES)) {
                            super.visitVarInsn(Opcodes.ALOAD,0);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,BATCH,"onBatchTaskNow","()Z",false);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,QUEUE,"defer","(Lzombie/characters/IsoZombie;Z)Z",false);
                            Label nativeBody=new Label();super.visitJumpInsn(Opcodes.IFEQ,nativeBody);
                            super.visitInsn(Opcodes.RETURN);super.visitLabel(nativeBody);
                            super.visitFrame(Opcodes.F_SAME,0,null,0,null);edits[0]++;
                        }
                    }
                    @Override public void visitMethodInsn(int op,String owner,String method,String desc,boolean itf) {
                        super.visitMethodInsn(op,owner,method,desc,itf);
                        if(name.equals(BATCH)&&op==Opcodes.INVOKESTATIC&&owner.equals(BATCH)
                                &&method.equals("applyDeferredSquares")&&desc.equals("()V")) {
                            super.visitFieldInsn(Opcodes.GETSTATIC,BATCH,"flightFailure","Ljava/lang/Throwable;");
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,QUEUE,"drain","(Ljava/lang/Throwable;)Ljava/lang/Throwable;",false);
                            super.visitFieldInsn(Opcodes.PUTSTATIC,BATCH,"flightFailure","Ljava/lang/Throwable;");edits[0]++;
                        }
                    }
                };
            }
        },0);
        if(edits[0]!=1)throw new IOException("Ripple worker edit count differs: "+name);
        return writer.toByteArray();
    }
}
