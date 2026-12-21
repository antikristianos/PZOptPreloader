package antikristianos.pzoptpreloader;

import java.util.Locale;
import java.util.Set;
import java.util.regex.*;

/** Own source-only raster and lookup adapters; original shader bodies remain installed inputs. */
public final class OffscreenReflectionShaders {
    public static final String VIEW="pzOptReflectionView", SIZE="pzOptReflectionSize", ORIGIN="pzOptReflectionOrigin", PASS="pzOptReflectionPass", COLOUR="pzOptReflectionColour", CLIP="pzOptReflectionClip";
    public static final String DEPTH="pzOptReflectionDepth",DEPTH_ON="pzOptReflectionDepthOn";
    static final String EDGE_MAP="pzOptReflectionEdges",EDGE_RECT="pzOptReflectionEdgeRect",OPENING_MAP="pzOptReflectionOpenings";
    static final String ACTOR_COLOUR="pzOptReflectionActorColour",ACTOR_DEPTH="pzOptReflectionActorDepth",ACTOR_ON="pzOptReflectionActorOn";
    /** 0: native source; 1: camera chunk owned by a complete physical source; 2: physical replay. */
    public static final String PHYSICAL_MASK_ON="pzOptPhysicalMaskOn";
    private OffscreenReflectionShaders() { }

    public static String moving(String source) {
        return clipGroundSegment(source);
    }

    static String clipGroundSegment(String source){
        String call="uvec3 q = uvec3(clamp(rgb, 0.0, 1.0) * vec3(31.0, 31.0, 15.0) + 0.5);";
        String scatter="void pzSsrScatter(";
        if(source.indexOf(call)<0||source.indexOf(call)!=source.lastIndexOf(call)
            ||source.indexOf(scatter)<0||source.indexOf(scatter)!=source.lastIndexOf(scatter))
            throw new IllegalStateException("Unknown moving reflection scatter");
        return source.replace(scatter,groundClipping()+scatter).replace(call,"""
               // Use the final water/puddle key row after the native half-resolution rounding.
               float ground = v + 6.0 * (h + pzSsrMapC.z);
               float receiver = pzSsrMapA.z * (float(yb) + 0.5) + pzSsrMapA.w + 6.0 * pzSsrMapC.z;
               if (pzOptGroundBlocked(vec2(ground + u, ground - u) * 0.5,
                                     vec2(receiver + u, receiver - u) * 0.5, h, pzSsrMapC.z)) return;
            """+call);
    }

    private static String groundClipping(){
        return """
            uniform usampler2D pzOptReflectionEdges;
            uniform usampler2D pzOptReflectionOpenings;
            uniform ivec4 pzOptReflectionEdgeRect;
            bool pzOptGroundEdge(ivec2 square, int edge, float along, float height) {
                ivec2 q = square - pzOptReflectionEdgeRect.xy;
                if (any(lessThan(q, ivec2(0))) || any(greaterThanEqual(q, pzOptReflectionEdgeRect.zw))) return false;
                uint tile = texelFetch(pzOptReflectionEdges, q, 0).r;
                if ((tile & (1u << uint(edge))) != 0u) return true;
                int profile = int(tile >> 4u) - 1;
                if (profile < 0 || height < 0.0 || height >= 1.0) return false;
                int column = int(clamp(along * 32.0, 0.0, 31.0));
                int row = edge * 64 + int(height * 64.0);
                return (texelFetch(pzOptReflectionOpenings, ivec2(row, profile), 0).r & (1u << uint(column))) != 0u;
            }
            bool pzOptGroundBlocked(vec2 start, vec2 receiver, float height, float level) {
                if (pzOptReflectionEdgeRect.z == 0 || level < 0.0 || level >= 2.0) return false;
                int shift = 2 * int(level);
                vec2 travel = receiver - start;
                ivec2 first = ivec2(floor(min(start, receiver))) + ivec2(1);
                ivec2 last = ivec2(floor(max(start, receiver)));
                ivec2 begin = max(first, pzOptReflectionEdgeRect.xy);
                last = min(last, pzOptReflectionEdgeRect.xy + pzOptReflectionEdgeRect.zw - ivec2(1));
                for (int x = begin.x; x <= last.x; x++) {
                    float fraction = (float(x) - start.x) / travel.x;
                    float y = start.y + fraction * travel.y;
                    if (pzOptGroundEdge(ivec2(x, int(floor(y))), shift, fract(y), height * (1.0 - fraction))) return true;
                }
                for (int y = begin.y; y <= last.y; y++) {
                    float fraction = (float(y) - start.y) / travel.y;
                    float x = start.x + fraction * travel.x;
                    if (pzOptGroundEdge(ivec2(int(floor(x)), y), shift + 1, fract(x), height * (1.0 - fraction))) return true;
                }
                return false;
            }
            """;
    }
    private static final Set<String> DAMN_MODEL_SHADERS=Set.of(
        "damn_vehicle_shader","damn_vehicle_noreflect_shader","damn_vehicle_solid_shader",
        "damn_vehicle_tinted_shader","damn_wheel_shader");

    static boolean vehicleProjection(String material){
        return material!=null&&(material.startsWith("vehicle")||DAMN_MODEL_SHADERS.contains(material));
    }
    public static CharSequence filter(CharSequence input,String path) {
        if(input==null||path==null)return input;
        OffscreenReflectionState.shadersChanged();
        String name=path.replace('\\','/').toLowerCase(Locale.ROOT), source=SwayLightingShader.stabilize(input.toString());
        boolean chunk=name.matches(".*/(?:chunkshader|pzopt_(?:chunkbase|chunkstock|sfchunk|swchunk))\\.(?:frag|vert)"),
            model=name.matches(".*/(?:animaleffect|(?:basiceffect|vehicle|imposter|skinned|itemmodel|worlditem)[^/]*)\\.(?:frag|vert)");
        if(!model&&(name.endsWith(".vert")||name.endsWith(".frag"))){
            String material=name.substring(name.lastIndexOf('/')+1,name.length()-5);
            if(material.endsWith("_static"))material=material.substring(0,material.length()-7);
            model=DAMN_MODEL_SHADERS.contains(material);
        }
        if (NativeSource.hasAgentConditions(RuntimeState.payload)) {
            source = VoxelCanopyShader.smoothLighting(source);
        }
        if(source.contains("float pzSsrLookup("))source=lookup(source);
        if(chunk||model)source=name.endsWith(".vert")?vertex(source):raster(source,chunk);
        return source;
    }
    private static String vertex(String source) {
        if(source.contains("pzOptReflectionVertexMain"))throw new IllegalStateException("Duplicate reflection source vertex");
        Pattern entry=Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)");Matcher m=entry.matcher(source);
        if(!m.find())throw new IllegalStateException("Missing reflection vertex entry");
        source=source.substring(0,m.start())+"uniform vec4 "+CLIP+";\nvoid pzOptReflectionVertexMain()"+source.substring(m.end());
        if(entry.matcher(source).find())throw new IllegalStateException("Ambiguous reflection vertex entry");
        return source+"\nvoid main(){pzOptReflectionVertexMain();if("+CLIP+".w>0.5){gl_Position.x*="+CLIP+".x;gl_Position.y="+CLIP+".y*gl_Position.y+"+CLIP+".z*gl_Position.w;}}\n";
    }
    private static String lookup(String source) {
        if(source.contains("vec3 pzOptReflectionSample("))throw new IllegalStateException("Duplicate reflection source lookup");
        int start=source.indexOf("float pzSsrLookup("),end=source.indexOf("vec4 pzSsrPpr(",start);
        if(end<0)throw new IllegalStateException("Unknown reflection lookup boundary");
        String body=source.substring(start,end);
        Pattern sample=Pattern.compile("r\\s*=\\s*texture2D\\(pzSsrColor,\\s*\\((src.+?)\\)\\s*/\\s*vec2\\(textureSize\\(pzSsrColor,\\s*0\\)\\)\\)\\.rgb;",Pattern.DOTALL);
        Matcher match=sample.matcher(body);if(!match.find())throw new IllegalStateException("Unknown original reflection colour sample");
        String replacement="r = pzOptReflectionSample("+match.group(1)+", vec2(float(p.x)+0.5,src.y), pk, half_, float(p.y));";
        body=body.substring(0,match.start())+replacement+body.substring(match.end());
        if(sample.matcher(body).find())throw new IllegalStateException("Ambiguous reflection colour sample");
        String fade="clamp((pzSsrQ.y - src.y) / 48.0, 0.0, 1.0)";
        if(body.indexOf(fade)<0||body.indexOf(fade)!=body.lastIndexOf(fade))throw new IllegalStateException("Unknown reflection source fade");
        body=body.replace(fade,"pzOptReflectionFade(src.y)");
        String strength="return clamp(pzSsrMapC.w * fade * clamp(fr, 0.35, 2.2) * keep, 0.0, 1.0);";
        if(body.indexOf(strength)<0||body.indexOf(strength)!=body.lastIndexOf(strength))throw new IllegalStateException("Unknown native reflection strength");
        body=body.replace(strength,strength.replace(";"," * pzOptReflectionCoverage;"));
        String helper=groundClipping()+"uniform sampler2D "+COLOUR+";\nuniform sampler2D "+DEPTH+";\nuniform int "+DEPTH_ON+";\nuniform vec4 "+VIEW+";\nuniform vec4 "+SIZE+";\n"
            +"uniform sampler2D "+ACTOR_COLOUR+", "+ACTOR_DEPTH+";\nuniform int "+ACTOR_ON+";\nfloat pzOptReflectionCoverage=1.0;\n"
            +"vec3 pzOptReflectionSample(vec2 p) {\n"
            +" if ("+SIZE+".y > 0.0 && (p.x < "+VIEW+".x || p.x >= "+VIEW+".x+"+VIEW+".z || p.y >= "+VIEW+".y+"+VIEW+".w)) {\n"
            +"  vec2 q=p-"+VIEW+".xy+vec2("+SIZE+".x,0.0);\n"
            +"  if(any(lessThan(q,vec2(0.0))) || any(greaterThanEqual(q,"+SIZE+".zw))) return vec3(10000.0);\n"
            +"  vec4 c=texture2D("+COLOUR+",q/"+SIZE+".zw);\n  if(c.a<0.01)return vec3(10000.0);pzOptReflectionCoverage=c.a;return c.rgb/max(c.a,0.001);\n }\n"
            +" return texture2D(pzSsrColor,p/vec2(textureSize(pzSsrColor,0))).rgb;\n}\n"
            +"bool pzOptReflectionOwns(sampler2D colours,sampler2D depths,vec2 q,vec3 keyColour,bool halfSource,float receiverY) {\n"
            +" if(any(lessThan(q,vec2(0.0))) || any(greaterThanEqual(q,"+SIZE+".zw))) return false;\n"
            +" vec4 base=texture2D(colours,q/"+SIZE+".zw);vec3 bits=vec3(31.0,31.0,15.0);\n"
            +" if(base.a<0.01)return false;\n"
            +" if("+DEPTH_ON+">0 && abs(pzSsrMapA.z)>0.000001){\n"
            +"  float sy=q.y+"+VIEW+".y,d=texture2D(depths,q/"+SIZE+".zw).r;\n"
            +"  float h=(pzSsrMapC.x*d+pzSsrMapC.y-(pzSsrMapA.z*sy+pzSsrMapA.w))/8.0-pzSsrMapC.z;\n"
            +"  float y=floor(sy-12.0*h/-pzSsrMapA.z+0.5);if(halfSource)y=floor(y/2.0)*2.0;\n"
            +"  return h>0.02 && abs(y-receiverY)<=1.0;\n }\n"
            +" vec3 nativeRGB=clamp(base.rgb/max(base.a,0.001),0.0,1.0);\n"
            +" return base.a>=0.01 && all(lessThanEqual(abs(nativeRGB-keyColour),0.5/bits+vec3(0.001)));\n}\n"
            +"bool pzOptReflectionRaised(sampler2D depths,vec2 q) {\n"
            +" if("+DEPTH_ON+"<=0 || abs(pzSsrMapA.z)<=0.000001)return true;\n"
            +" float sy=q.y+"+VIEW+".y,d=texture2D(depths,q/"+SIZE+".zw).r;\n"
            +" return (pzSsrMapC.x*d+pzSsrMapC.y-(pzSsrMapA.z*sy+pzSsrMapA.w))/8.0-pzSsrMapC.z>0.02;\n}\n"
            +"""
            vec2 pzOptReflectionFloor(vec2 p, float height) {
                float u=pzSsrMapA.x*p.x+pzSsrMapA.y;
                float v=pzSsrMapA.z*p.y+pzSsrMapA.w+6.0*(height+pzSsrMapC.z);
                return vec2(v+u,v-u)*0.5;
            }
            """
            +"vec3 pzOptReflectionSample(vec2 p,vec2 keySource,vec3 keyColour,bool halfSource,float receiverY) {\n pzOptReflectionCoverage=1.0;\n"
            +" if("+SIZE+".y>0.0) {\n"
            +"  vec2 origin="+VIEW+".xy-vec2("+SIZE+".x,0.0),q=keySource-origin;\n"
            +"  bool actor="+ACTOR_ON+">0 && pzOptReflectionOwns("+ACTOR_COLOUR+","+ACTOR_DEPTH+",q,keyColour,halfSource,receiverY);\n"
            +"  bool adjacent="+ACTOR_ON+">0 && !actor && halfSource && pzOptReflectionOwns("+ACTOR_COLOUR+","+ACTOR_DEPTH+",q+vec2(1.0,0.0),keyColour,halfSource,receiverY);\n"
            +"  if(actor||adjacent) {\n"
            +"    vec2 sampleSource=keySource+vec2(adjacent?1.0:0.0,0.0);\n"
            +"    if(pzOptReflectionEdgeRect.z!=0 && "+DEPTH_ON+">0) {\n"
            +"      float d=texture2D("+ACTOR_DEPTH+",(sampleSource-origin)/"+SIZE+".zw).r;\n"
            +"      float h=(pzSsrMapC.x*d+pzSsrMapC.y-(pzSsrMapA.z*sampleSource.y+pzSsrMapA.w))/8.0-pzSsrMapC.z;\n"
            +"      if(pzOptGroundBlocked(pzOptReflectionFloor(sampleSource,h),pzOptReflectionFloor(gl_FragCoord.xy,0.0),h,pzSsrMapC.z)){pzOptReflectionCoverage=0.0;return keyColour;}\n"
            +"    }\n"
            +"    vec2 sampleAt=p-origin;\n"
            +"    if(all(greaterThanEqual(sampleAt,vec2(0.0))) && all(lessThan(sampleAt,"+SIZE+".zw))) {\n"
            +"      vec4 c=texture2D("+ACTOR_COLOUR+",sampleAt/"+SIZE+".zw);\n"
            +"      if(c.a>=0.01 && pzOptReflectionRaised("+ACTOR_DEPTH+",sampleAt)){pzOptReflectionCoverage=c.a;return c.rgb/max(c.a,0.001);}\n"
            +"    }\n"
            +"    return keyColour;\n  }\n"
            +"  bool owned=pzOptReflectionOwns("+COLOUR+","+DEPTH+",q,keyColour,halfSource,receiverY);\n"
            +"  if(halfSource && !owned) owned=pzOptReflectionOwns("+COLOUR+","+DEPTH+",q+vec2(1.0,0.0),keyColour,halfSource,receiverY);\n"
            +"  if(owned) {\n"
            +"    q=p-origin;\n"
            +"    if(all(greaterThanEqual(q,vec2(0.0))) && all(lessThan(q,"+SIZE+".zw))) {\n"
            +"     vec4 c=texture2D("+COLOUR+",q/"+SIZE+".zw);if(c.a>=0.01 && pzOptReflectionRaised("+DEPTH+",q)){pzOptReflectionCoverage=c.a;return c.rgb/max(c.a,0.001);}\n"
            +"    }\n"
            +"    return keyColour;\n  }\n }\n"
            +" return pzOptReflectionSample(p);\n}\n"
            +"float pzOptReflectionFade(float y) {\n"
            +" float top="+SIZE+".y>0.0 ? "+VIEW+".y+"+VIEW+".w+"+SIZE+".y : pzSsrQ.y;\n"
            +" return clamp((top-y)/48.0,0.0,1.0);\n}\n";
        return source.substring(0,start)+helper+body+source.substring(end);
    }
    private static String raster(String source,boolean chunk) {
        if(source.contains("vec4 pzOptReflectionFragment("))throw new IllegalStateException("Duplicate reflection source raster");
        boolean scatter=chunk&&source.contains("void pzSsrScatter(");
        boolean masked=scatter&&Pattern.compile("\\b(?:varying|in)\\s+vec2\\s+texCoord\\b").matcher(source).find();
        if(scatter){
            source=guardScatter(source);
        }
        if(masked){
            source=SwayLightingShader.keepPhysicalReplayStill(source);
            String cutoff="if (pzSsrMapC.w <= 0.0 || PZ_SSR_OUT.a < 0.5) return;";
            if(source.indexOf(cutoff)<0||source.indexOf(cutoff)!=source.lastIndexOf(cutoff))throw new IllegalStateException("Unknown native reflection material cutoff");
            source=source.replace(cutoff,"if (pzSsrMapC.w <= 0.0 || PZ_SSR_OUT.a < (("+PHYSICAL_MASK_ON+">1.5 || "+PASS+">1.5)?0.01:0.5)) return;");
            String call="pzSsrScatter(PZ_SSR_OUT.rgb / PZ_SSR_OUT.a, gl_FragDepth, gl_FragCoord.xy);";
            if(source.indexOf(call)<0||source.indexOf(call)!=source.lastIndexOf(call))throw new IllegalStateException("Unknown camera reflection source boundary");
            source=source.replace(call,"if("+PHYSICAL_MASK_ON+"<0.5 || "+PHYSICAL_MASK_ON+">1.5) "+call);
        }
        source=source.replace("gl_FragCoord","pzOptReflectionFragment()");
        Pattern main=Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)");Matcher m=main.matcher(source);
        if(!m.find())throw new IllegalStateException("Unknown source fragment entry");
        source=source.substring(0,m.start())+"void pzOptReflectionCameraMain()"+source.substring(m.end());
        if(main.matcher(source).find())throw new IllegalStateException("Ambiguous source fragment entry");
        Pattern fn=Pattern.compile("\\b(?:void|bool|float|int|uint|[biu]?vec[234]|mat[234])\\s+\\w+\\s*\\(");Matcher first=fn.matcher(source);
        if(!first.find())throw new IllegalStateException("Missing source shader function boundary");
        String helper="uniform vec4 "+VIEW+";\nuniform vec2 "+ORIGIN+";\nuniform float "+PASS+";\n"
            +(masked?"uniform float "+PHYSICAL_MASK_ON+";\n":"")
            +"vec4 pzOptReflectionFragment(){return gl_FragCoord+vec4("+ORIGIN+",0.0,0.0);}\n";
        int declarations=NativeSource.retainLighting(RuntimeState.payload)?globalHeader(source):first.start();
        source=source.substring(0,declarations)+helper+source.substring(declarations);
        return source+"\nvoid main(){\n vec2 p=pzOptReflectionFragment().xy;\n"
            +" if("+PASS+">0.5 && "+PASS+"<1.5 && all(greaterThanEqual(p,"+VIEW+".xy)) && all(lessThan(p,"+VIEW+".xy+"+VIEW+".zw))) discard;\n"
            +" pzOptReflectionCameraMain();\n"
            +(scatter?" if("+PASS+">0.5 && PZ_SSR_OUT.a<0.01) discard;\n":"")+"}\n";
    }
    /** Put declarations outside optional Lighting functions, after the native directive prologue. */
    private static int globalHeader(String source){
        int position=0,depth=0,outer=-1;
        while(position<source.length()){
            char c=source.charAt(position);
            if(Character.isWhitespace(c)){position++;continue;}
            if(source.startsWith("//",position)){int end=source.indexOf('\n',position);position=end<0?source.length():end+1;continue;}
            if(source.startsWith("/*",position)){int end=source.indexOf("*/",position+2);if(end<0)throw new IllegalStateException("Unclosed shader header comment");position=end+2;continue;}
            if(c=='#'){
                int start=position,end;
                do{end=source.indexOf('\n',position);if(end<0)end=source.length();String line=source.substring(position,end).stripTrailing();position=end<source.length()?end+1:end;if(!line.endsWith("\\"))break;}while(position<source.length());
                String directive=source.substring(start,end).stripLeading();
                if(directive.matches("(?s)#\\s*(?:if|ifdef|ifndef)\\b.*")){if(depth++==0)outer=start;}
                else if(directive.matches("(?s)#\\s*endif\\b.*")){if(--depth<0)throw new IllegalStateException("Unbalanced shader header conditional");if(depth==0)outer=-1;}
                continue;
            }
            if(depth==0)return position;
            if(outer<0||source.substring(outer,position).matches("(?s).*#\\s*extension\\b.*"))throw new IllegalStateException("Mixed conditional extension/declaration header requires review");
            return outer;
        }
        throw new IllegalStateException("Missing shader declarations");
    }
    /** Receiver writes remain inside the original image and this player's visible viewport. */
    public static String guardScatter(String source) {
        String anchor="imageAtomicMax(pzSsrHash, ivec2(x, yb),";
        int pos=source.indexOf(anchor);if(pos<0||pos!=source.lastIndexOf(anchor))throw new IllegalStateException("Unknown reflection reduction boundary");
        String guard="if("+PASS+">0.5 && (float(x)<"+VIEW+".x || float(x)>= "+VIEW+".x+"+VIEW+".z || float(yb)<"+VIEW+".y || float(yb)>= "+VIEW+".y+"+VIEW+".w)) return;\n   ";
        return source.substring(0,pos)+guard+source.substring(pos);
    }
}
