package antikristianos.pzoptpreloader;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** One reviewed original source/game pair; older recipes retain their own boundaries. */
public final class Rc1Compatibility {
    public static final String REVISION="1abdfefce2",GAME_SHA256="08bcbefe2c0e1b6ef7993571593d8a8c389a0f9db0765f9d1e3a61df9bf49ee9";
    public static final String SOURCE_PROFILE_SHA256="7af83e168f3997aaccc9ca11eb03d39622e566f2b2e61f3e8b8e6b2132ef6a1c";
    private static JSONObject rules,profile,repairProfile;
    private Rc1Compatibility(){}
    public static boolean supports(Payload payload,String revision){return REVISION.equals(revision)&&NativeSource.is(payload)&&NativeSource.LATEST_COMMIT.equals(NativeSource.sourceCommit(payload));}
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
    public static synchronized JSONObject profile(Payload payload)throws IOException {
        if(profile!=null)return profile;byte[] source;
        try(InputStream in=Rc1Compatibility.class.getResourceAsStream("native-52286a9f.json")){
            if(in==null)throw new IOException("Reviewed source profile missing");source=in.readAllBytes();
        }
        if(!Compatibility.hash(source).equals(SOURCE_PROFILE_SHA256))throw new IOException("Reviewed source profile changed");
        var stock=new JSONObject();var inputs=rules().getJSONObject("inputs");for(String id:inputs.keySet())if(id.startsWith("g:"))stock.put(id.substring(2),new JSONObject().put("currentHash",inputs.getString(id)));
        profile=new JSONObject().put("payloadClasses",new JSONObject(new String(source,StandardCharsets.UTF_8)).getJSONObject("classes")).put("stockClasses",stock);return profile;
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
