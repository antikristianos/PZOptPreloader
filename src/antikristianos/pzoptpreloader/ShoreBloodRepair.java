package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.util.*;
import net.bytebuddy.jar.asm.*;

/** Preserve floor blood through the later RC2 shore-land draw. Installed inputs stay unchanged. */
public final class ShoreBloodRepair {
    private static final String CELL="zombie/iso/fboRenderChunk/FBORenderCell",GPU="pzopt/BloodDecals$Gpu",WET="pzopt/BloodWet$Gpu";
    private static final String STATE="antikristianos/pzoptpreloader/ShoreWeatherState",SHADERS="antikristianos/pzoptpreloader/ShoreBloodShaders";
    private ShoreBloodRepair() { }
    public static boolean applies(Payload payload){
        return NativeSource.retainLighting(payload)&&Build423Compatibility.supportsRevision(Compatibility.runtimeRevision());
    }
    public static byte[] patch(String name,byte[] bytes)throws IOException {
        if(!Set.of(CELL,GPU,WET).contains(name))return bytes;
        Map<String,String> methods=Compatibility.methods(bytes);
        String method=name.equals(CELL)?"pzoptBakeBlood(Lzombie/iso/IsoChunk;I)V":name.equals(GPU)?"draw(Lpzopt/BloodDecals$Drawer;)V":"draw(Lpzopt/BloodWet$Pass;)V";
        String pin=name.equals(CELL)?"64eff0bbed2fdeb8ef1050ac83406b1bbbbee803edd9b051b61d9c637dbf3fcb":name.equals(GPU)?"e47f5f8c75eed032f9b5fc6712f358361390f525581705e9b35480ec0e1619e8":"d2dfb0cc339ea428fd2435b63e8cdd2eef042850a1399e57ea2df7b455c1636a";
        if(!pin.equals(methods.get(method))||name.equals(GPU)&&!"192ef2be19816f4058890f4c86baf30abe7cf676dd2f6f7fb1933d6004ab5770".equals(methods.get("init()Z")))
            throw new IOException("Unsupported RC2 shore blood boundary: "+name);
        ClassReader reader=new ClassReader(bytes);ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);int[] hits=new int[4];
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String m,String d,String sig,String[] exceptions){
                if(name.equals(CELL)&&m.equals("pzoptBakeBlood")){
                    scope(super.visitMethod(access,m,d,sig,exceptions),name,d,false);hits[0]++;
                    return super.visitMethod(Opcodes.ACC_PRIVATE,m+"$pzShoreBlood",d,sig,exceptions);
                }
                MethodVisitor target;
                if(name.equals(GPU)&&m.equals("draw")){
                    scope(super.visitMethod(access,m,d,sig,exceptions),name,d,true);hits[0]++;
                    target=super.visitMethod(Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC,m+"$pzShoreBlood",d,sig,exceptions);
                }else target=super.visitMethod(access,m,d,sig,exceptions);
                return new MethodVisitor(Opcodes.ASM9,target){
                    boolean mainDepth;
                    @Override public void visitIntInsn(int op,int operand){if(name.equals(WET)&&m.equals("draw")&&op==Opcodes.SIPUSH&&operand==GL_LESS)mainDepth=true;super.visitIntInsn(op,operand);}
                    @Override public void visitMethodInsn(int op,String owner,String called,String desc,boolean itf){
                        if(name.equals(GPU)&&m.equals("init")&&owner.equals("pzopt/Shaders")&&called.equals("program")){
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,SHADERS,"blood","(Ljava/lang/String;)Ljava/lang/String;",false);hits[1]++;
                        }
                        if(name.equals(WET)&&m.equals("draw")&&mainDepth&&owner.equals("org/lwjgl/opengl/GL11")&&called.equals("glDepthMask")){
                            // Replace only the main film's request. Glints and every cleanup keep their native writes.
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,SHADERS,"filmDepthWrite","(Z)Z",false);mainDepth=false;hits[2]++;
                        }
                        super.visitMethodInsn(op,owner,called,desc,itf);
                        if(name.equals(GPU)&&m.equals("draw")&&owner.equals("org/lwjgl/opengl/GL14")&&called.equals("glBlendFuncSeparate")){
                            // Local 1 is the pinned native plant-redraw branch flag.
                            super.visitVarInsn(Opcodes.ILOAD,1);super.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,"bloodBlend","(Z)V",false);hits[3]++;
                        }
                    }
                };
            }
        },0);
        if(name.equals(CELL)&&hits[0]!=1||name.equals(GPU)&&(hits[0]!=1||hits[1]!=1||hits[3]!=2)||name.equals(WET)&&hits[2]!=1)
            throw new IOException("Unexpected shore blood hook count: "+name+Arrays.toString(hits));
        return writer.toByteArray();
    }
    private static final int GL_LESS=513;
    private static void scope(MethodVisitor m,String owner,String desc,boolean append){
        Label start=new Label(),end=new Label(),handler=new Label();m.visitCode();
        if(append){
            m.visitVarInsn(Opcodes.ALOAD,0);m.visitFieldInsn(Opcodes.GETFIELD,"pzopt/BloodDecals$Drawer","expect","Lzombie/core/textures/Texture;");
            m.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,"beginBloodAppend","(Lzombie/core/textures/Texture;)Z",false);m.visitVarInsn(Opcodes.ISTORE,1);
        }else{
            m.visitVarInsn(Opcodes.ALOAD,1);m.visitVarInsn(Opcodes.ILOAD,2);m.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,"beginBlood","(Lzombie/iso/IsoChunk;I)V",false);
        }
        m.visitTryCatchBlock(start,end,handler,"java/lang/Throwable");m.visitLabel(start);
        m.visitVarInsn(Opcodes.ALOAD,0);if(!append){m.visitVarInsn(Opcodes.ALOAD,1);m.visitVarInsn(Opcodes.ILOAD,2);}
        m.visitMethodInsn(append?Opcodes.INVOKESTATIC:Opcodes.INVOKESPECIAL,owner,(append?"draw":"pzoptBakeBlood")+"$pzShoreBlood",desc,false);m.visitLabel(end);
        finish(m,append);m.visitInsn(Opcodes.RETURN);
        m.visitLabel(handler);m.visitFrame(append?Opcodes.F_FULL:Opcodes.F_SAME1,append?2:0,append?new Object[]{"pzopt/BloodDecals$Drawer",Opcodes.INTEGER}:null,1,new Object[]{"java/lang/Throwable"});
        int error=append?2:3;m.visitVarInsn(Opcodes.ASTORE,error);finish(m,append);m.visitVarInsn(Opcodes.ALOAD,error);m.visitInsn(Opcodes.ATHROW);m.visitMaxs(0,0);m.visitEnd();
    }
    private static void finish(MethodVisitor m,boolean append){if(append)m.visitVarInsn(Opcodes.ILOAD,1);m.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,append?"endBloodAppend":"end",append?"(Z)V":"()V",false);}
}
