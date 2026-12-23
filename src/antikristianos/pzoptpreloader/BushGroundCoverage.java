package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.lang.invoke.*;
import net.bytebuddy.jar.asm.*;
import zombie.iso.IsoObject;
import zombie.iso.objects.IsoTree;
import zombie.iso.sprite.IsoSprite;
import zombie.tileDepth.TileDepthTexture;
import zombie.tileDepth.TileDepthTextureManager;

/** Keep ground-bush soft coverage out of the opaque cached depth footprint. */
public final class BushGroundCoverage {
    private static final String CELL="zombie/iso/fboRenderChunk/FBORenderCell";
    private static final String METHOD="pzoptPerFrameTranslucentTile",DESC="(Lzombie/iso/IsoObject;)Z";
    private static final String PIN="9063c6fd7fa355b83e2a03a215ccb343f0ee04a5cb03c371dabb37f3b6249c3e";
    private BushGroundCoverage(){ }
    public static byte[] patch(String name,byte[] bytes)throws IOException {
        if(!name.equals(CELL)||!NativeSource.currentRepair())return bytes;
        String fingerprint = Compatibility.methods(bytes).get(METHOD + DESC);
        if (!RepairProfiles.matches(PIN, fingerprint)) throw new IOException("Unsupported ground-bush admission boundary");
        int returns = PIN.equals(fingerprint) ? 7 : 8;
        ClassReader reader=new ClassReader(bytes);ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);int[] hits={0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String n,String d,String signature,String[] exceptions){
                MethodVisitor next=super.visitMethod(access,n,d,signature,exceptions);
                if(!n.equals(METHOD)||!d.equals(DESC))return next;
                return new MethodVisitor(Opcodes.ASM9,next){@Override public void visitInsn(int opcode){
                    if(opcode==Opcodes.IRETURN){super.visitVarInsn(Opcodes.ALOAD,0);super.visitMethodInsn(Opcodes.INVOKESTATIC,"antikristianos/pzoptpreloader/BushGroundCoverage","perFrame","(ZLzombie/iso/IsoObject;)Z",false);hits[0]++;}
                    super.visitInsn(opcode);
                }};
            }
        },0);
        if(hits[0]!=returns)throw new IOException("Ground-bush admission return shape: "+hits[0]);
        return writer.toByteArray();
    }
    public static byte[] reflectionDepth(String name,byte[] bytes)throws IOException{
        String sprite="zombie/iso/sprite/IsoSprite";
        if(!name.equals(sprite))return bytes;
        String setup="(Lzombie/iso/IsoObject;FFFFZ)Z";
        String manager="zombie/tileDepth/TileDepthTextureManager";
        String texture="Lzombie/tileDepth/TileDepthTexture;";
        if(!"626a64579e187527e1d889f7ba1dcc7f3522c1eea229062ebbc55a4ea79f0a20".equals(
            Compatibility.methods(bytes).get("setupTileDepth"+setup)))
            throw new IOException("Unsupported bush fallback depth boundary");
        ClassReader reader=new ClassReader(bytes);
        ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        int[] hits={0,0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String method,String desc,String signature,String[] exceptions){
                MethodVisitor next=super.visitMethod(access,method,desc,signature,exceptions);
                if(!method.equals("setupTileDepth")||!desc.equals(setup))return next;
                return new MethodVisitor(Opcodes.ASM9,next){
                    private boolean fallback;
                    @Override public void visitVarInsn(int opcode,int slot){
                        super.visitVarInsn(opcode,slot);
                        if(fallback&&opcode==Opcodes.FLOAD&&slot==5){
                            super.visitVarInsn(Opcodes.ALOAD,0);
                            super.visitVarInsn(Opcodes.ALOAD,1);
                            super.visitVarInsn(Opcodes.ALOAD,10);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"antikristianos/pzoptpreloader/BushGroundCoverage",
                                "reflectionRootZ","(FL"+sprite+";Lzombie/iso/IsoObject;"+texture+")F",false);
                            fallback=false;
                            hits[1]++;
                        }
                    }
                    @Override public void visitMethodInsn(int opcode,String owner,String called,String type,boolean itf){
                        if(owner.equals(manager)&&called.equals("getDefaultDepthTexture")&&type.equals("()"+texture)){
                            super.visitVarInsn(Opcodes.ALOAD,0);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"antikristianos/pzoptpreloader/BushGroundCoverage",
                                "reflectionTexture","(L"+manager+";L"+sprite+";)"+texture,false);
                            fallback=true;
                            hits[0]++;
                            return;
                        }
                        super.visitMethodInsn(opcode,owner,called,type,itf);
                    }
                };
            }
        },0);
        if(hits[0]!=1||hits[1]!=1)throw new IOException("Bush fallback depth call shape changed");
        return writer.toByteArray();
    }
    /** Use the vertical native depth ramp for bushes without authored depth. */
    public static TileDepthTexture reflectionTexture(TileDepthTextureManager manager,IsoSprite sprite){
        if(sprite.isBush&&WallReflectionSource.sourcePass()){
            TileDepthTexture upright=manager.getBillboardDepthTexture();
            if(upright!=null&&!upright.isEmpty())return upright;
        }
        return manager.getDefaultDepthTexture();
    }
    /** Align the trimmed artwork's lowest row with its ground projection on the tile. */
    public static float reflectionRootZ(float renderZ,IsoSprite sprite,IsoObject object,TileDepthTexture depth){
        if(!sprite.isBush||object==null||!WallReflectionSource.sourcePass()
            ||depth!=TileDepthTextureManager.getInstance().getBillboardDepthTexture())return renderZ;
        var art=sprite.getTextureForCurrentFrame(object.getDir(),object);
        if(art==null)return renderZ;
        // The native 128 x 256 depth canvas has its tile centre at 224, with 32 pixels per x+y unit.
        // On that canvas the billboard runs from depth 0 at row 64 to 1/2 at row 256.
        float rootRow=art.getOffsetY()+art.getHeight()-.5f;
        float groundXPlusY=1f+(rootRow-224f)/32f;
        float billboardDepth=(rootRow-64f)/384f;
        // The native blend spans x+1, y+1, z+1 (four depth units). Draw Z moves two per level.
        return renderZ-(2f*(1f-billboardDepth)-.5f*groundXPlusY);
    }
    public static boolean perFrame(boolean original,IsoObject object){
        if(original)return true;
        if(object==null||object.square==null||object.square.z!=0||object instanceof IsoTree)return false;
        var sprite=object.getSprite();if(sprite==null||!sprite.isBush||sprite.solidfloor||!object.getDoRender())return false;
        Payload payload=RuntimeState.payload;
        if(RuntimeState.server||payload==null||!NativeSource.is(payload)||Native.ENABLED==null)return false;
        try{return (boolean)Native.ENABLED.invokeExact();}catch(Throwable unavailable){return false;}
    }
    private static final class Native {
        static final MethodHandle ENABLED=enabled();
        static MethodHandle enabled(){try{return MethodHandles.publicLookup().unreflect(Class.forName("pzopt.Overrides").getMethod("enabled"));}catch(ReflectiveOperationException|LinkageError unavailable){return null;}}
    }
}
