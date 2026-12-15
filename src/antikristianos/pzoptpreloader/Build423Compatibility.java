package antikristianos.pzoptpreloader;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import net.bytebuddy.jar.asm.*;

/** One native adapter for the 42.23 game family, independent of RC/revision IDs. */
public final class Build423Compatibility {
    public static final String SOURCE_PROFILE_SHA256="7af83e168f3997aaccc9ca11eb03d39622e566f2b2e61f3e8b8e6b2132ef6a1c";
    private static JSONObject rules,profile,repairProfile;
    private static Boolean family;
    private Build423Compatibility() { }
    public static boolean supportsVersion(zombie.core.GameVersion version) {
        return version!=null&&version.getMajor()==42&&version.getMinor()==23;
    }
    /** Read native version metadata without initializing Core/Kahlua before injection. */
    public static synchronized boolean supportsGame(){
        if(family!=null)return family;
        try(var game=new java.util.jar.JarFile(Compatibility.gameJar().toFile())){
            byte[] bytes;try(var in=game.getInputStream(game.getJarEntry("zombie/core/Core.class"))){bytes=in.readAllBytes();}
            var initializer=new InputCode(bytes).methods.get("<clinit>()V");
            if(initializer!=null)for(int i=5;i<initializer.instructions.size();i++){
                var instruction=initializer.instructions.get(i);
                if(!instruction.kind.equals("field")||instruction.opcode!=Opcodes.PUTSTATIC
                    ||!instruction.arguments[0].equals("zombie/core/Core")||!instruction.arguments[1].equals("gameVersion"))continue;
                var constructor=initializer.instructions.get(i-1);
                if(!constructor.kind.equals("method")||constructor.opcode!=Opcodes.INVOKESPECIAL
                    ||!constructor.arguments[0].equals("zombie/core/GameVersion")||!constructor.arguments[1].equals("<init>")
                    ||!constructor.arguments[2].equals("(IIILjava/lang/String;)V"))throw new IOException("Native game version metadata shape changed");
                return family=integer(initializer.instructions.get(i-5))==42&&integer(initializer.instructions.get(i-4))==23;
            }
            throw new IOException("Native game version metadata missing");
        }catch(IOException|RuntimeException error){System.err.println("[PZOptPreloader] game family unavailable: "+error);return family=false;}
    }
    private static int integer(InputCode.Instruction instruction)throws IOException{
        if(instruction.kind.equals("int")||instruction.kind.equals("ldc")&&instruction.arguments[0] instanceof Integer)
            return ((Number)instruction.arguments[0]).intValue();
        if(instruction.kind.equals("op")&&instruction.opcode>=Opcodes.ICONST_M1&&instruction.opcode<=Opcodes.ICONST_5)
            return instruction.opcode-Opcodes.ICONST_0;
        throw new IOException("Native numeric version component missing");
    }
    // The argument identifies the currently installed input, never a fixed allow-list.
    public static boolean supportsRevision(String revision){return supportsGame()&&Objects.equals(revision,Compatibility.runtimeRevision());}
    public static boolean supports(Payload payload,String revision) {
        return isPort(payload,revision)||supportsRevision(revision)&&NativeSource.builtFor423(payload)
            &&NativeSource.BUILD_423_REVISION.equals(revision);
    }
    static boolean isPort(Payload payload,String revision) {
        return supportsRevision(revision)&&NativeSource.is(payload)&&NativeSource.LATEST_COMMIT.equals(NativeSource.sourceCommit(payload));
    }
    public static synchronized JSONObject rules()throws IOException {
        if(rules!=null)return rules;
        try(InputStream in=Build423Compatibility.class.getResourceAsStream("port-52286a9f-42.23.json")) {
            if(in==null)throw new IOException("42.23 adapter missing");
            JSONObject plan=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            if(!"42.23".equals(plan.getString("targetFamily"))||!NativeSource.LATEST_COMMIT.equals(plan.getString("sourceCommit"))
                ||!NativeSource.REVISION.equals(plan.getString("sourceRevision"))||!SOURCE_PROFILE_SHA256.equals(plan.getString("sourceProfileSha256"))
                ||plan.getJSONObject("classes").length()!=1628)throw new IOException("42.23 source recipe identity differs");
            rules=Build423Inputs.bind(plan);return rules;
        }
    }
    public static JSONObject rules(String revision)throws IOException {
        if(!supportsRevision(revision))throw new IOException("Installed game is outside 42.23");
        return rules();
    }
    public static JSONObject profile(Payload payload)throws IOException {return profile(payload,Compatibility.runtimeRevision());}
    public static synchronized JSONObject profile(Payload payload,String revision)throws IOException {
        if(profile!=null)return profile;
        byte[] source;try(InputStream in=Build423Compatibility.class.getResourceAsStream("native-52286a9f.json")) {
            if(in==null)throw new IOException("Original source profile missing");source=in.readAllBytes();
        }
        if(!Compatibility.hash(source).equals(SOURCE_PROFILE_SHA256))throw new IOException("Original source profile changed");
        JSONObject stock=new JSONObject(),inputs=rules(revision).getJSONObject("inputs");
        for(String id:inputs.keySet())if(id.startsWith("g:"))stock.put(id.substring(2),new JSONObject().put("currentHash",inputs.getString(id)));
        profile=new JSONObject().put("payloadClasses",new JSONObject(new String(source,StandardCharsets.UTF_8)).getJSONObject("classes")).put("stockClasses",stock);
        return profile;
    }
    private static synchronized JSONObject repairs()throws IOException {
        if(repairProfile!=null)return repairProfile;
        try(InputStream in=Build423Compatibility.class.getResourceAsStream("repair-52286a9f-42.23.json")) {
            if(in==null)throw new IOException("42.23 repair profile missing");
            JSONObject plan=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            if(!NativeSource.LATEST_COMMIT.equals(plan.getString("sourceCommit"))||!"42.23".equals(plan.getString("targetFamily"))
                ||!SOURCE_PROFILE_SHA256.equals(plan.getString("sourceProfileSha256")))throw new IOException("42.23 repair source identity differs");
            repairProfile=plan;return plan;
        }
    }
    static boolean repairPin(String expected,String actual)throws IOException {return actual.equals(repairs().getJSONObject("aliases").optString(expected));}
    /** Use the public save-name API throughout 42.23. */
    static byte[] groundState(byte[] bytes,String revision)throws IOException {
        if(!supportsRevision(revision))return bytes;
        if(bytes==null||!Compatibility.hash(bytes).equals("78060bdfc954dcc71ac579ece71d9863aaf602e237cf5cc429c4a4bd0e8ae99c"))
            throw new IOException("Original GroundState input differs");
        ClassWriter writer=new ClassWriter(0);int[] sites={0};
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String name,String descriptor,String signature,String[] exceptions){
                MethodVisitor visitor=super.visitMethod(access,name,descriptor,signature,exceptions);
                if(!name.equals("frameStart")||!descriptor.equals("(I)V"))return visitor;
                return new MethodVisitor(Opcodes.ASM9,visitor){
                    @Override public void visitFieldInsn(int opcode,String owner,String name,String descriptor){
                        if(opcode==Opcodes.GETSTATIC&&owner.equals("zombie/core/Core")&&name.equals("gameSaveWorld")&&descriptor.equals("Ljava/lang/String;")){
                            sites[0]++;super.visitMethodInsn(Opcodes.INVOKESTATIC,owner,name,"()Ljava/lang/String;",false);
                        }else super.visitFieldInsn(opcode,owner,name,descriptor);
                    }
                };
            }
        },0);
        if(sites[0]!=1)throw new IOException("GroundState save-name reader shape changed");
        return writer.toByteArray();
    }
    static boolean frameResource(String name,String hash)throws IOException {
        var all=repairs().optJSONObject("frameResources");var values=all==null?null:all.optJSONArray(name);
        if(values!=null)for(Object value:values)if(hash.equals(value))return true;return false;
    }
}
