package antikristianos.pzoptpreloader;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.jar.JarFile;
import net.bytebuddy.jar.asm.*;
import org.json.JSONObject;

/** Exact native-source identity and final-definition filtering; never rewrites installed input. */
public final class NativeSource {
    public static final String COMMIT="fad57862",NEXT_COMMIT="20f89d32",LATEST_COMMIT="52286a9f",REVISION="3d39148846";
    public static final String BUILD_423_COMMIT="25212dd7", BUILD_423_UPDATE_COMMIT="a2c716a1", BUILD_423_REVISION="bda9fe80f6";
    public static final String BUILD_423_LIGHTING_COMMIT="05e195ed";
    public static final String BUILD_423_WINDOWS_COMMIT="60782574", BUILD_423_OCCUPANTS_COMMIT="b0c5f043";
    public static final String BUILD_423_CONDITIONS_COMMIT="e0bbea19";
    public static final String BUILD_423_COMPOSITE_COMMIT="c00dd209", BUILD_423_BRANCH_COMMIT="b111dddc", BUILD_423_HAIR_COMMIT="be12b170";
    private static final ThreadLocal<Boolean> REPAIR=ThreadLocal.withInitial(()->false);
    private record Context(Payload payload){ }
    private static final ThreadLocal<ArrayDeque<Context>> CONTEXT=ThreadLocal.withInitial(ArrayDeque::new);
    private static final Map<String,JSONObject> PROFILES=new HashMap<>();
    private NativeSource(){ }
    private static String profileKey(String commit){
        if(commit==null)return null;
        if(commit.startsWith(COMMIT))return COMMIT;
        if(commit.startsWith(NEXT_COMMIT))return NEXT_COMMIT;
        if(commit.startsWith(LATEST_COMMIT))return LATEST_COMMIT;
        if (commit.equals(BUILD_423_CONDITIONS_COMMIT + "-dirty")) return BUILD_423_CONDITIONS_COMMIT;
        // Reflections consult this identity inside draw calls. Check the same ASCII suffix without compiling patterns.
        int length = commit.length();
        if (length < 8 || length > 40) return null;
        String key = length == 8 ? commit : commit.substring(0, 8);
        if (!is423Profile(key)) return null;
        for (int i = 8; i < length; i++) {
            char c = commit.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) return null;
        }
        return key;
    }
    static boolean reviewedCommit(String commit){return profileKey(commit)!=null;}
    static boolean reviewed423Commit(String commit){
        String key=profileKey(commit);
        return is423Profile(key);
    }
    private static boolean is423Profile(String key){
        return BUILD_423_COMMIT.equals(key)||BUILD_423_UPDATE_COMMIT.equals(key)||BUILD_423_LIGHTING_COMMIT.equals(key)
            ||BUILD_423_WINDOWS_COMMIT.equals(key)||BUILD_423_OCCUPANTS_COMMIT.equals(key)||BUILD_423_CONDITIONS_COMMIT.equals(key)||hasCompositeRepairs(key);
    }
    static boolean reviewedCommit(String commit,String revision){
        String key=profileKey(commit);
        if(key==null)return false;
        if(is423Profile(key))return BUILD_423_REVISION.equals(revision);
        return REVISION.equals(revision);
    }
    public static String sourceCommit(Payload p){return p==null?null:profileKey(p.build.getProperty("commit",""));}
    public static boolean is(Payload p){
        return p!=null&&reviewedCommit(p.build.getProperty("commit"),p.build.getProperty("revision"));
    }
    public static boolean builtFor423(Payload p){return is(p)&&BUILD_423_REVISION.equals(p.build.getProperty("revision"));}
    /** Reviewed sources carrying the repairs first introduced for 20f89d32. */
    public static boolean currentFeatures(Payload p){return is(p)&&!COMMIT.equals(sourceCommit(p));}
    /** Older originals retain the user's former visual exclusions. */
    public static boolean retainLighting(Payload p){return builtFor423(p)||is(p)&&LATEST_COMMIT.equals(sourceCommit(p));}
    static boolean frameResource(Payload p,String name,String hash){
        if(!retainLighting(p))return false;
        try{if(Build423Compatibility.isPort(p,Compatibility.runtimeRevision())&&Build423Compatibility.frameResource(name,hash))return true;
            var resources=profile(p).optJSONObject("frameResources");var values=resources==null?null:resources.optJSONArray(name);
            if(values!=null)for(Object value:values)if(hash.equals(value))return true;return false;
        }catch(IOException error){throw new IllegalStateException(error);}
    }
    static JSONObject profile(Payload p)throws IOException {
        String key=sourceCommit(p);if(key==null)throw new IOException("Unknown native source profile");
        return profile(key);
    }
    private static synchronized JSONObject profile(String key)throws IOException {
        JSONObject profile=PROFILES.get(key);
        if(profile==null)try(InputStream in=NativeSource.class.getResourceAsStream("native-"+key+".json")){
            if(in==null)throw new IOException("Native source profile missing: "+key);
            profile=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            if(BUILD_423_WINDOWS_COMMIT.equals(key)||BUILD_423_OCCUPANTS_COMMIT.equals(key)){
                // Both archives replace only reviewed classes from the exact 05e195ed inventory.
                JSONObject replacements=profile.getJSONObject("classes");
                JSONObject repairAliases=profile.optJSONObject("repairAliases");
                profile=new JSONObject(profile(BUILD_423_LIGHTING_COMMIT).toString());
                JSONObject classes=profile.getJSONObject("classes");
                for(String name:replacements.keySet()){
                    if(!classes.has(name))throw new IOException("Unexpected class in native source profile: "+name);
                    classes.put(name,replacements.getString(name));
                }
                if(repairAliases!=null)for(String old:repairAliases.keySet())
                    profile.getJSONObject("repairAliases").put(old,repairAliases.getString(old));
            }
            PROFILES.put(key,profile);
        }
        return profile;
    }
    public static void verify(Payload p)throws IOException {
        verify(p,Compatibility.runtimeRevision());
    }
    public static void verify(Payload p,String actual)throws IOException {
        if(!is(p))return;
        JSONObject selected=profile(p),expected=selected.getJSONObject("classes");
        if(expected.length()!=p.classes.size())throw new IOException("Native source class inventory differs");
        for(var entry:p.classes.entrySet())if(!Compatibility.hash(Files.readAllBytes(entry.getValue())).equals(expected.optString(entry.getKey())))
            throw new IOException("Native source class changed: "+entry.getKey());
        boolean port=Build423Compatibility.isPort(p,actual);if(port)Build423Compatibility.profile(p,actual);
        if(!port&&!Compatibility.hash(Files.readAllBytes(Compatibility.gameJar())).equals(selected.getString("gameSha256")))throw new IOException("Native game identity differs");
    }
    public static boolean enter(Payload p){boolean previous=REPAIR.get();CONTEXT.get().push(new Context(p));REPAIR.set(is(p));return previous;}
    public static void leave(boolean previous){ArrayDeque<Context> contexts=CONTEXT.get();if(!contexts.isEmpty())contexts.pop();REPAIR.set(previous);}
    static boolean currentRepair(){return REPAIR.get();}
    static boolean build423NativeRepair(){
        Context context=CONTEXT.get().peek();
        return context!=null&&builtFor423(context.payload());
    }
    public static boolean hasBranchRepairs(String commit) {
        return BUILD_423_BRANCH_COMMIT.equals(commit) || BUILD_423_HAIR_COMMIT.equals(commit);
    }

    public static boolean hasCompositeRepairs(String commit) {
        return BUILD_423_COMPOSITE_COMMIT.equals(commit) || hasBranchRepairs(commit);
    }

    public static boolean hasAgentConditions(Payload payload) {
        String commit=sourceCommit(payload);
        return BUILD_423_CONDITIONS_COMMIT.equals(commit)||hasCompositeRepairs(commit);
    }
    static boolean build423ConditionsRepair(){
        Context context=CONTEXT.get().peek();
        return context!=null&&hasAgentConditions(context.payload());
    }
    static boolean rc1Repair(){Context context=CONTEXT.get().peek();return REPAIR.get()&&context!=null&&Build423Compatibility.supports(context.payload(),Compatibility.runtimeRevision());}
    static boolean rc1RepairPin(String expected,String actual){return rc1Repair()&&repairPin(expected,actual);}
    public static boolean repairPin(String previous,String actual){
        if(!REPAIR.get()||actual==null)return false;
        try{Context context=CONTEXT.get().peek();Payload payload=context==null?RuntimeState.payload:context.payload();
            if(Build423Compatibility.isPort(payload,Compatibility.runtimeRevision()))return Build423Compatibility.repairPin(previous,actual);
            return actual.equals(profile(payload).getJSONObject("repairAliases").optString(previous));}
        catch(IOException e){throw new IllegalStateException(e);}
    }
    private static String normalized(byte[] bytes){ClassWriter w=new ClassWriter(0);new ClassReader(bytes).accept(w,ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);return Compatibility.hash(w.toByteArray());}
    public static Set<String> omitVanilla(Map<String,byte[]> definitions)throws IOException {
        Set<String> omitted=new TreeSet<>();
        try(JarFile game=new JarFile(Compatibility.gameJar().toFile())){for(var entry:definitions.entrySet()){
            var stock=game.getJarEntry(entry.getKey()+".class");if(stock==null)continue;
            byte[] nativeBytes;try(InputStream in=game.getInputStream(stock)){nativeBytes=in.readAllBytes();}
            if(Arrays.equals(nativeBytes,entry.getValue())||normalized(nativeBytes).equals(normalized(entry.getValue())))omitted.add(entry.getKey());
        }}
        omitted.forEach(definitions::remove);return Set.copyOf(omitted);
    }
}
