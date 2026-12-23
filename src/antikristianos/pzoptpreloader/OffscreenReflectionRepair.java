package antikristianos.pzoptpreloader;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.jar.*;
import net.bytebuddy.jar.asm.*;
import org.json.*;

/** Strict final layer over both already-verified source ports, with native hook preflight. */
public final class OffscreenReflectionRepair {
    private static final String STATE="antikristianos/pzoptpreloader/OffscreenReflectionState";
    private static final String MOVING="pzopt/Ssr$Moving";
    private static JSONObject pins; private static volatile boolean nativeVerified;
    private OffscreenReflectionRepair(){ }
    private static synchronized JSONObject pins() throws IOException {
        if(pins==null)try(InputStream in=OffscreenReflectionRepair.class.getResourceAsStream("offscreen-repair-42.22.json")){
            if(in==null)throw new IOException("Offscreen source profile missing");pins=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }return pins;
    }
    public static synchronized void verifyNative() throws IOException {
        if(nativeVerified)return;
        JSONObject classes=pins().getJSONObject("native");
        try(JarFile game=new JarFile(Compatibility.gameJar().toFile())){
            for(String name:classes.keySet()){
                var entry=game.getJarEntry(name+".class");if(entry==null)throw new IOException("Missing native source hook: "+name);
                Map<String,String> methods;try(InputStream in=game.getInputStream(entry)){methods=Compatibility.methods(in.readAllBytes());}
                JSONObject expected=classes.getJSONObject(name);for(String key:expected.keySet())if(!RepairProfiles.matches(expected.getString(key),methods.get(key)))throw new IOException("Native source hook changed: "+name+"."+key);
            }
        }nativeVerified=true;
    }
    public static void prepareNativeHooks(){
        if(!nativeReady())return;
        try{ClassLoader loader=OffscreenReflectionRepair.class.getClassLoader();for(String target:List.of("zombie.core.ShaderHelper","zombie.core.opengl.CharacterModelCamera","zombie.vehicles.VehicleModelCamera"))Class.forName(target,false,loader);}
        catch(ClassNotFoundException error){throw new IllegalStateException("Native offscreen source target missing",error);}
    }
    public static boolean nativeReady(){return nativeVerified&&Compatibility.developmentRuntime();}
    public static byte[] patch(String name,byte[] bytes)throws IOException {
        if(MOVING.equals(name))return patchMoving(bytes);
        JSONObject all=pins().getJSONObject("payload");if(!all.has(name))return bytes;verifyNative();
        JSONObject expected=all.getJSONObject(name);Map<String,String> actual=Compatibility.methods(bytes);
        if(NativeSource.build423NativeRepair()&&name.equals("pzopt/CharDraw")){
            String cameraWalk="runWalk(Ljava/util/Set;ZZZLpzopt/CamCull$Snapshot;II)V";
            String walk=actual.containsKey(cameraWalk)?cameraWalk:"runWalk(Ljava/util/Set;ZZZ)V";
            expected=new JSONObject().put(walk,new JSONArray().put("e72bbbe2f8c9ce70f0e8cb687a88f7c05f3a062ece9cf6e45399e5765619cc65"));
        }
        for(String key:expected.keySet())if(expected.getJSONArray(key).toList().stream().noneMatch(previous->RepairProfiles.matches((String)previous,actual.get(key))))throw new IOException("Unsupported offscreen source method: "+name+"."+key+" actual="+actual.get(key));
        var targets=expected;
        boolean movingAdmission=name.equals("pzopt/Ssr")&&NativeSource.build423NativeRepair();
        ClassReader reader=new ClassReader(bytes);if(!reader.getClassName().equals(name))throw new IOException("Offscreen source class identity");
        int[] hits={0,0};ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String method,String desc,String sig,String[] exceptions){
                MethodVisitor out=super.visitMethod(access,method,desc,sig,exceptions);
                boolean moving=movingAdmission&&method.equals("addMoving")&&desc.equals("(Lzombie/iso/IsoMovingObject;)V");
                if(!targets.has(method+desc)&&!moving)return out;
                return new MethodVisitor(Opcodes.ASM9,out){
                    void call(String m,String d){super.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,m,d,false);hits[0]++;}
                    @Override public void visitCode(){super.visitCode();
                        if(moving){
                            Label nativeAdmission=new Label();
                            super.visitVarInsn(Opcodes.ALOAD,0);
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,"skipNativeMoving","(Lzombie/iso/IsoMovingObject;)Z",false);
                            super.visitJumpInsn(Opcodes.IFEQ,nativeAdmission);
                            super.visitInsn(Opcodes.RETURN);
                            super.visitLabel(nativeAdmission);
                            super.visitFrame(Opcodes.F_SAME,0,null,0,null);
                            hits[1]++;
                        }
                        if(name.endsWith("/FBORenderCell")&&(method.equals("renderPuddles")||method.equals("renderWater"))){super.visitVarInsn(Opcodes.ALOAD,0);super.visitVarInsn(Opcodes.ILOAD,1);call("queueSources","(Ljava/lang/Object;I)V");}

                    }
                    @Override public void visitLdcInsn(Object value){
                        super.visitLdcInsn(value);
                        if(name.endsWith("/IsoWorld")&&value instanceof Float f&&f==-100.0f)call("cullLower","(F)F");
                    }
                    @Override public void visitFieldInsn(int op,String owner,String field,String d){
                        if(name.endsWith("/IsoWorld")&&op==Opcodes.GETFIELD&&field.equals("current")&&d.equals("Lzombie/iso/IsoGridSquare;")){
                            super.visitInsn(Opcodes.DUP);call("trackModel","(Ljava/lang/Object;)V");
                        }super.visitFieldInsn(op,owner,field,d);
                    }
                    @Override public void visitMethodInsn(int op,String owner,String m,String d,boolean itf){
                        if(owner.equals(STATE))throw new IllegalStateException("Duplicate offscreen source adapter");
                        boolean visibility=m.equals("isOnScreen")&&d.equals("()Z")&&op==Opcodes.INVOKEVIRTUAL;
                        if(visibility)super.visitInsn(Opcodes.DUP);
                        if(name.endsWith("/ShaderUnit")&&owner.equals("org/lwjgl/opengl/GL20")&&m.equals("glShaderSource")&&d.equals("(ILjava/lang/CharSequence;)V")){
                            super.visitVarInsn(Opcodes.ALOAD,0);super.visitFieldInsn(Opcodes.GETFIELD,name,"fileName","Ljava/lang/String;");
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"antikristianos/pzoptpreloader/OffscreenReflectionShaders","filter","(Ljava/lang/CharSequence;Ljava/lang/String;)Ljava/lang/CharSequence;",false);hits[0]++;
                        }
                        super.visitMethodInsn(op,owner,m,d,itf);if(visibility)call("movingVisible","(Ljava/lang/Object;Z)Z");
                        if(name.endsWith("/IsoWorld")&&owner.equals("zombie/core/Core")&&m.equals("getOffscreenWidth")&&d.equals("(I)I"))call("cullWidth","(I)I");
                    }
                    @Override public void visitInsn(int op){
                        if(op==Opcodes.RETURN&&name.equals("pzopt/Ssr")){
                            if(method.equals("beforeComposite")){super.visitVarInsn(Opcodes.ILOAD,0);call("queueBegin","(I)V");}
                            else if(method.equals("chunkDraw")){super.visitVarInsn(Opcodes.ALOAD,0);call("chunkDraw","(Lzombie/core/textures/TextureDraw;)V");}
                            else if(!moving)call("surfaceUniforms","()V");
                        }super.visitInsn(op);
                    }
                };
            }
        },0);
        if(hits[0]==0||movingAdmission&&hits[1]!=1)throw new IOException("Offscreen source call shape missing: "+name);return writer.toByteArray();
    }

    private static byte[] patchMoving(byte[] bytes)throws IOException {
        // This draw and its private shader are verified together for the current PZOpt input.
        if(!"857c086addff03e8fb81da7f2e163109298b1935bb9a439375675e778edd22ac".equals(Compatibility.hash(bytes)))return bytes;
        verifyNative();
        ClassReader reader=new ClassReader(bytes);ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        int[] hits={0,0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String name,String desc,String sig,String[] exceptions){
                MethodVisitor out=super.visitMethod(access,name,desc,sig,exceptions);
                if(!name.equals("render")||!desc.equals("()V"))return out;
                return new MethodVisitor(Opcodes.ASM9,out){
                    @Override public void visitFieldInsn(int op,String owner,String field,String type){
                        super.visitFieldInsn(op,owner,field,type);
                        if(op==Opcodes.GETSTATIC&&owner.equals("pzopt/Ssr")&&field.equals("MOVING_FRAG")&&type.equals("Ljava/lang/String;")){
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,"antikristianos/pzoptpreloader/OffscreenReflectionShaders","moving","(Ljava/lang/String;)Ljava/lang/String;",false);hits[0]++;
                        }
                    }
                    @Override public void visitMethodInsn(int op,String owner,String method,String type,boolean itf){
                        if(op==Opcodes.INVOKESTATIC&&owner.equals("org/lwjgl/opengl/GL31")&&method.equals("glDrawArraysInstanced")&&type.equals("(IIII)V")){
                            super.visitVarInsn(Opcodes.ALOAD,0);
                            super.visitFieldInsn(Opcodes.GETFIELD,MOVING,"frame","Lpzopt/Ssr$Frame;");
                            super.visitFieldInsn(Opcodes.GETSTATIC,MOVING,"program","I");
                            super.visitMethodInsn(Opcodes.INVOKESTATIC,STATE,"drawMoving","(IIIILjava/lang/Object;I)V",false);hits[1]++;
                        }else super.visitMethodInsn(op,owner,method,type,itf);
                    }
                };
            }
        },0);
        if(hits[0]!=1||hits[1]!=1)throw new IOException("Moving reflection depth hook changed");
        return writer.toByteArray();
    }
}
