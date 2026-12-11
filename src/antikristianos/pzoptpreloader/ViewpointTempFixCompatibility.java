package antikristianos.pzoptpreloader;

import java.lang.invoke.*;
import java.nio.file.*;
import zombie.ZomboidFileSystem;

/** Complete only an explicitly selected, exact own addon at the populated native mod-list boundary. */
public final class ViewpointTempFixCompatibility {
    public static final String ARCHIVE="dd5932c0fc2564f96ae5d31adf8c51857ab3673216d59c396a8fdcbfbff5a0ba";
    public static final String ARCHIVE_RC3="a675d04eb70f898f822ff32fecc17d868f957ec7668ee61f631f15700f158d29";
    public static final String ARCHIVE_RC4="7b43db60d67d6a4f954205268b7ede387b9042b959bcd0c86bdc54c56ea130d8";
    private static MethodHandle start;
    private static boolean refused;
    private ViewpointTempFixCompatibility(){}
    public static boolean completeSelection(){
        if(refused||!LifeStagesTextureCompatibility.supported())return false;
        var ids=ZomboidFileSystem.instance.getModIDs();
        if(!zombie.core.Core.optionModsEnabled||ids==null||!ids.contains("VP-TempFix")||ids.contains("Viewpoint"))return false;
        try{
            if(start==null){
                Class<?> bootstrap=Class.forName("antikristianos.vptempfix.Bootstrap",false,ViewpointTempFixCompatibility.class.getClassLoader());
                Path original=Path.of(bootstrap.getProtectionDomain().getCodeSource().getLocation().toURI());
                String hash=Compatibility.hash(Files.readAllBytes(original));
                if(!ARCHIVE.equals(hash)&&!ARCHIVE_RC3.equals(hash)&&!ARCHIVE_RC4.equals(hash))throw new java.io.IOException("Unreviewed VP-TempFix archive");
                start=MethodHandles.publicLookup().findStatic(bootstrap,"start",MethodType.methodType(void.class));
            }
            start.invokeExact();
            if(ids.contains("Viewpoint")){System.out.println("[PZOptPreloader/Viewpoint] selected VP-TempFix completed at the populated native mod list");return true;}
        }catch(ClassNotFoundException waiting){/* The next existing Java/Lua lifecycle boundary may supply the addon. */}
        catch(Throwable error){refused=true;System.err.println("[PZOptPreloader/Viewpoint] optional selected-addon completion refused: "+error);}
        return false;
    }
}
