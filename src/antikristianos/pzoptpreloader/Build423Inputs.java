package antikristianos.pzoptpreloader;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.jar.*;
import org.json.*;

/** Bind the installed native APIs, not a game archive/revision allow-list. */
final class Build423Inputs {
    private Build423Inputs() { }
    static String schema(InputCode code) {
        List<String> rows=new ArrayList<>();
        rows.add(code.name+":"+code.parent+":"+Arrays.toString(code.interfaces));
        for(var f:code.fields)rows.add("F:"+f.access()+":"+f.name()+f.descriptor());
        for(var m:code.methods.values())rows.add("M:"+m.access+":"+m.key()+":"+Arrays.toString(m.exceptions));
        Collections.sort(rows);
        return Compatibility.hash(String.join("\n",rows).getBytes(StandardCharsets.UTF_8));
    }
    static JSONObject bind(JSONObject original)throws IOException {
        JSONObject plan=new JSONObject(original.toString());
        Map<String,InputCode> inputs=new HashMap<>();
        try(JarFile game=new JarFile(Compatibility.gameJar().toFile())) {
            JSONObject required=plan.getJSONObject("inputs"),schemas=plan.getJSONObject("nativeSchemas");
            for(String id:required.keySet())if(id.startsWith("g:")) {
                var entry=game.getJarEntry(id.substring(2)+".class");
                if(entry==null)throw new IOException("Required 42.23 API missing: "+id);
                byte[] bytes;try(var in=game.getInputStream(entry)){bytes=in.readAllBytes();}
                InputCode code=new InputCode(bytes);
                if(!schema(code).equals(schemas.getString(id)))throw new IOException("42.23 native API shape changed: "+id);
                required.put(id,Compatibility.hash(bytes));inputs.put(id,code);
            }
            for(String name:plan.getJSONObject("classes").keySet())for(Object raw:plan.getJSONObject("classes").getJSONObject(name).getJSONArray("methods")) {
                JSONObject method=(JSONObject)raw;JSONArray nativeMethod=method.optJSONArray("nativeMethod");
                if(nativeMethod==null)continue;
                var current=inputs.get(nativeMethod.getString(0)).methods.get(nativeMethod.getString(1));
                method.getJSONArray("pieces").getJSONArray(0).put(3,current.instructions.size());
                JSONArray handlers=new JSONArray();
                for(var h:current.handlers)handlers.put(new JSONArray().put(h.start()).put(h.end()).put(h.target()).put(h.type()==null?JSONObject.NULL:h.type()));
                method.put("handlers",handlers).put("fingerprint",PortRecipes.fingerprint(current.instructions,current.handlers));
            }
        }
        return plan;
    }
    static String revisionShape(List<InputCode.Instruction> code,List<InputCode.Handler> handlers) {
        StringBuilder text=new StringBuilder();
        for(var i:code) {
            Object[] values=i.arguments.clone();
            if(i.kind.equals("ldc")&&values[0] instanceof String s&&s.matches("[a-fA-F0-9]{10}"))values[0]="<game-revision>";
            text.append(i.kind).append(':').append(i.opcode).append(':').append(Arrays.deepToString(values)).append('\n');
        }
        for(var h:handlers)text.append(h).append('\n');
        return Compatibility.hash(text.toString().getBytes(StandardCharsets.UTF_8));
    }
}
