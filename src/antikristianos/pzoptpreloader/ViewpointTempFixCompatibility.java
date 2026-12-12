package antikristianos.pzoptpreloader;

import java.lang.invoke.*;
import java.nio.file.*;
import zombie.ZomboidFileSystem;

/** Complete only the explicitly selected addon's native file at the populated mod-list boundary. */
public final class ViewpointTempFixCompatibility {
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
                Path original=Path.of(bootstrap.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
                var selected=zombie.gameStates.ChooseGameInfo.getModDetails("VP-TempFix");
                if(selected==null||!original.equals(Path.of(selected.getVersionDir(),"media/java/client/VPTempFix.jar").toRealPath()))
                    throw new java.io.IOException("VP-TempFix class is outside the selected native addon");
                start=MethodHandles.publicLookup().findStatic(bootstrap,"start",MethodType.methodType(void.class));
            }
            start.invokeExact();
            if(ids.contains("Viewpoint")){System.out.println("[PZOptPreloader/Viewpoint] selected VP-TempFix completed at the populated native mod list");return true;}
        }catch(ClassNotFoundException waiting){/* The next existing Java/Lua lifecycle boundary may supply the addon. */}
        catch(Throwable error){refused=true;System.err.println("[PZOptPreloader/Viewpoint] optional selected-addon completion refused: "+error);}
        return false;
    }
}
