package antikristianos.pzoptpreloader;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Reviewed 42.23 RC1/RC2 pairs; older recipes retain their own boundaries. */
public final class Rc1Compatibility {
    public static final String REVISION="1abdfefce2",GAME_SHA256="08bcbefe2c0e1b6ef7993571593d8a8c389a0f9db0765f9d1e3a61df9bf49ee9";
    public static final String REVISION_2="a394c913e1",GAME_SHA256_2="99e9d7c5f055ca66de6bdf8d415734b2dfa9b436fd17762dfd02763f3b5b98fc";
    public static final String SOURCE_PROFILE_SHA256="7af83e168f3997aaccc9ca11eb03d39622e566f2b2e61f3e8b8e6b2132ef6a1c";
    private static JSONObject rules,rules2,repairProfile;
    private static final Map<String,JSONObject> profiles=new HashMap<>();
    private Rc1Compatibility(){}
    public static boolean supportsRevision(String revision){return REVISION.equals(revision)||REVISION_2.equals(revision);}
    public static String gameSha256(String revision)throws IOException {
        if(REVISION.equals(revision))return GAME_SHA256;
        if(REVISION_2.equals(revision))return GAME_SHA256_2;
        throw new IOException("Unreviewed 42.23 revision: "+revision);
    }
    public static boolean supports(Payload payload,String revision){return supportsRevision(revision)&&NativeSource.is(payload)&&NativeSource.LATEST_COMMIT.equals(NativeSource.sourceCommit(payload));}
    public static synchronized JSONObject rules()throws IOException {
        if(rules!=null)return rules;
        try(InputStream in=Rc1Compatibility.class.getResourceAsStream("port-52286a9f-42.23.json")){
            if(in==null)throw new IOException("RC1 installed-input rules missing");var loaded=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            if(!NativeSource.LATEST_COMMIT.equals(loaded.getString("sourceCommit"))||!NativeSource.REVISION.equals(loaded.getString("sourceRevision"))||!REVISION.equals(loaded.getString("targetRevision"))
                ||!GAME_SHA256.equals(loaded.getString("targetGameSha256"))||!SOURCE_PROFILE_SHA256.equals(loaded.getString("sourceProfileSha256"))||loaded.getJSONObject("classes").length()!=1628)
                throw new IOException("RC1 rule identity differs");
            rules=loaded;return rules;
        }
    }
    public static synchronized JSONObject rules(String revision)throws IOException {
        if(REVISION.equals(revision))return rules();
        if(!REVISION_2.equals(revision))throw new IOException("Unreviewed 42.23 recipe revision");
        if(rules2!=null)return rules2;
        JSONObject next=new JSONObject(rules().toString());String menu="zombie/gameStates/MainScreenState";
        JSONObject inputs=next.getJSONObject("inputs");
        if(!"220e01a20142df5f7979228c4ca5681866a0115dee0e0467b4faaf7bb0a6abec".equals(inputs.getString("g:"+menu)))throw new IOException("RC1 menu baseline changed");
        inputs.put("g:"+menu,"a2f1a386fb8e3d754dab212d29118808648861bb2e3d5b5784a4b34454d8dcec");
        int changed=0;
        for(Object raw:next.getJSONObject("classes").getJSONObject(menu).getJSONArray("methods")){
            JSONObject method=(JSONObject)raw;
            if(!method.getString("name").equals("writeOutCurrentVersion")||!method.getString("descriptor").equals("()V"))continue;
            if(!"89b10e7af5a85a3bb159ddcbc1ce43fef5299c12a2b2fb47cbeeffff04dc0645".equals(method.getString("fingerprint")))throw new IOException("RC1 version writer baseline changed");
            // Offline review proves equal instructions/handlers except three exact revision literals.
            method.put("fingerprint","c584d57d3cb9f6fea544041f2cb1704b71d8e1ace29ee96b9cbc821f15d968da");changed++;
        }
        if(changed!=1)throw new IOException("RC2 version writer count changed");
        next.put("targetRevision",REVISION_2).put("targetGameSha256",GAME_SHA256_2);
        rules2=next;return rules2;
    }
    public static JSONObject profile(Payload payload)throws IOException {return profile(payload,Compatibility.runtimeRevision());}
    public static synchronized JSONObject profile(Payload payload,String revision)throws IOException {
        JSONObject cached=profiles.get(revision);if(cached!=null)return cached;byte[] source;
        try(InputStream in=Rc1Compatibility.class.getResourceAsStream("native-52286a9f.json")){
            if(in==null)throw new IOException("Reviewed source profile missing");source=in.readAllBytes();
        }
        if(!Compatibility.hash(source).equals(SOURCE_PROFILE_SHA256))throw new IOException("Reviewed source profile changed");
        var stock=new JSONObject();var inputs=rules(revision).getJSONObject("inputs");for(String id:inputs.keySet())if(id.startsWith("g:"))stock.put(id.substring(2),new JSONObject().put("currentHash",inputs.getString(id)));
        JSONObject profile=new JSONObject().put("payloadClasses",new JSONObject(new String(source,StandardCharsets.UTF_8)).getJSONObject("classes")).put("stockClasses",stock);profiles.put(revision,profile);return profile;
    }
    private static synchronized JSONObject repairs()throws IOException {
        if(repairProfile!=null)return repairProfile;
        try(InputStream in=Rc1Compatibility.class.getResourceAsStream("repair-52286a9f-42.23.json")){
            if(in==null)throw new IOException("RC1 repair review missing");var loaded=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            if(!NativeSource.LATEST_COMMIT.equals(loaded.getString("sourceCommit"))||!REVISION.equals(loaded.getString("targetRevision"))||!GAME_SHA256.equals(loaded.getString("targetGameSha256"))
                ||!SOURCE_PROFILE_SHA256.equals(loaded.getString("sourceProfileSha256")))throw new IOException("RC1 repair identity differs");
            repairProfile=loaded;return loaded;
        }
    }
    static boolean repairPin(String expected,String actual)throws IOException {return actual.equals(repairs().getJSONObject("aliases").optString(expected));}
    static boolean frameResource(String name,String hash)throws IOException {
        var all=repairs().optJSONObject("frameResources");var values=all==null?null:all.optJSONArray(name);
        if(values!=null)for(Object value:values)if(hash.equals(value))return true;return false;
    }
}
