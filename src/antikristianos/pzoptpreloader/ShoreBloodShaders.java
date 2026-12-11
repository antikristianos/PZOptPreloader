package antikristianos.pzoptpreloader;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;

/** Retains the original blood colour and alpha while supplying the existing late-shore cache. */
public final class ShoreBloodShaders {
    private static GLCapabilities capabilities;
    private static boolean supported;
    private ShoreBloodShaders() { }
    private static boolean enabled(){
        if(RuntimeState.server||!ShoreBloodRepair.applies(RuntimeState.payload))return false;
        GLCapabilities current=GL.getCapabilities();
        if(current!=capabilities){supported=ShoreWeatherState.supported();capabilities=current;}
        return supported;
    }
    public static boolean filmDepthWrite(boolean requested){return requested&&!enabled();}
    public static String blood(String source){
        if(!enabled())return source;
        if(!source.contains("out vec4 fragColor;")||!source.contains("void main()")||source.contains("pzBloodCapture"))throw new IllegalStateException("Unsupported installed blood fragment shader");
        return source.replace("out vec4 fragColor;","layout(location=0) out vec4 fragColor;\nlayout(location=7) out vec4 pzBloodCapture;")
            .replace("void main()","void pzBloodOriginal()")+"\nvoid main() { pzBloodOriginal(); pzBloodCapture = fragColor; }\n";
    }
    public static CharSequence nativeBlood(CharSequence text){
        if(!enabled())return text;
        String source=text.toString();if(source.contains("pzBloodCapture"))return text;
        if(!source.contains("gl_FragColor = c;"))throw new IllegalStateException("Unsupported native CPU blood fragment shader");
        return source.replace("gl_FragColor = c;","gl_FragData[0] = c;\n    gl_FragData[7] = c; // pzBloodCapture");
    }
}
