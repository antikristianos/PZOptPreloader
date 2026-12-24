package antikristianos.pzoptpreloader;

import java.io.IOException;
import net.bytebuddy.jar.asm.*;
import zombie.core.skinnedmodel.shader.Shader;
import zombie.tileDepth.TileDepthTexture;
import zombie.tileDepth.TileDepthTextureManager;

/** Only the two reviewed client entry points in be12b170. */
public final class ClientResourceRepair {
    private static final String SELF="antikristianos/pzoptpreloader/ClientResourceRepair";
    private static final String MANAGER="zombie/tileDepth/TileDepthTextureManager";
    private static final String DEPTH="Lzombie/tileDepth/TileDepthTexture;";
    private static final String SHADER="Lzombie/core/skinnedmodel/shader/Shader;";
    private static final String GLASS_FOR="glassFor("+SHADER+"Lzombie/core/skinnedmodel/model/ModelSlotRenderData;"
        +"Lzombie/core/skinnedmodel/model/ModelInstanceRenderData;Lzombie/core/skinnedmodel/model/VehicleModelInstance;)"+SHADER;
    private ClientResourceRepair(){}

    public static TileDepthTexture readyDepth(TileDepthTextureManager manager){
        // prepareUnder already defers a missing texture. The world and final load callbacks retry.
        return manager.isLoadingFinished()?manager.getDefaultDepthTexture():null;
    }

    public static Shader glassSource(Shader shader){
        // DAMN owns its pane alpha. Do not request a synthetic second pass for these static materials.
        if(shader!=null&&shader.isStatic()){
            String name=shader.getName();
            if("damn_vehicle_shader".equals(name)||"damn_vehicle_noreflect_shader".equals(name))return null;
        }
        return shader;
    }

    static byte[] patch(String name,byte[] bytes)throws IOException{
        boolean depth=name.equals("pzopt/TileDepthFix");
        if(!depth&&!name.equals("pzopt/CarGlass"))return bytes;
        String target=depth?"prepareUnder()V":GLASS_FOR;
        String pin=depth?"2ccf89f2d03f4d2b113bbb6874b740eaecc4fff792c6ca8b399766bb8f047700"
            :"05a6e63680dbd648778f65256285fbfac37fab0ae2e649158f7f2277940afd5f";
        ClassReader reader=new ClassReader(bytes);
        if(!name.equals(reader.getClassName())||!pin.equals(Compatibility.methods(bytes).get(target)))
            throw new IOException("Unreviewed client resource method "+name+"."+target);
        int[] sites={0};
        ClassWriter writer=new ClassWriter(reader,0);
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String method,String desc,String sig,String[] errors){
                MethodVisitor out=super.visitMethod(access,method,desc,sig,errors);
                if(!target.equals(method+desc))return out;
                return new MethodVisitor(Opcodes.ASM9,out){
                    @Override public void visitMethodInsn(int op,String owner,String method,String desc,boolean itf){
                        if(depth&&op==Opcodes.INVOKEVIRTUAL&&owner.equals(MANAGER)&&method.equals("getDefaultDepthTexture")
                                &&desc.equals("()"+DEPTH)){
                            sites[0]++;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,SELF,"readyDepth","(L"+MANAGER+";)"+DEPTH,false);
                        }else super.visitMethodInsn(op,owner,method,desc,itf);
                    }
                    @Override public void visitVarInsn(int op,int slot){
                        super.visitVarInsn(op,slot);
                        // First read is the native null check, before glass map and shader-cache lookup.
                        if(!depth&&op==Opcodes.ALOAD&&slot==0&&sites[0]==0){
                            sites[0]++;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,SELF,"glassSource","("+SHADER+")"+SHADER,false);
                        }
                    }
                };
            }
        },0);
        if(sites[0]!=1)throw new IOException("Unexpected resource guard count for "+name);
        return writer.toByteArray();
    }
}
