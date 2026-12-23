package antikristianos.pzoptpreloader;

import java.util.*;
import me.zed_0xff.zombie_buddy.Exposer;
import me.zed_0xff.zombie_buddy.PatchEngine;
import zombie.ZomboidFileSystem;

/** B42.22 only: immutable session decisions are captured at the completed native mod-loading boundary. */
@Exposer.LuaClass(name="PZOptPeek")
public final class PeekIntegration {
    private static volatile boolean ready, selected, stairs;
    private static volatile String status="waiting for the session mod list";
    private static boolean bridgeLoaded, patchesInstalled;
    private static long epoch, attemptedEpoch=-1;
    private PeekIntegration() { }
    private static boolean supported() {
        return !RuntimeState.server && RuntimeState.payload!=null
            && Compatibility.currentGame();
    }
    public static synchronized void beforeModSet(Object[] arguments) {
        if(!supported() || arguments.length!=1 || !(arguments[0] instanceof List<?> || arguments[0] instanceof String))return;
        ready=false;selected=false;stairs=false;
        ViewpointCoreCompatibility.beforeModSelection();
        ViewpointAnimationCompatibility.beginSelection();
        if(bridgeLoaded)antikristianos.pzpeek42.Main.active=false;
    }
    public static synchronized void afterModSet(Object[] arguments) {
        if(!supported() || arguments.length!=1 || !(arguments[0] instanceof List<?> || arguments[0] instanceof String) || arguments[0] instanceof String && ready)return;
        captureFinalMods();
        // Installed Buddy completes the selected Java-mod pass before this native
        // loadMods call returns. Core.ResetLua initializes Lua BEFORE loadMods,
        // so waiting for another LuaManager.init would leave the bridge paused
        // while the option scripts are loaded. Complete this selection now.
        afterJavaMods();
    }
    private static void captureFinalMods() {
        List<String> loaded=ZomboidFileSystem.instance.getModIDs();
        Set<String> ids=zombie.core.Core.optionModsEnabled && loaded!=null?Set.copyOf(loaded):Set.of();
        ViewpointAnimationCompatibility.captureFinalMods(ids);
        selected=ids.contains("PeekAView")
            || Build423Compatibility.supportsRevision(Compatibility.runtimeRevision()) && ids.contains("PAV-TempFix");
        stairs=ids.contains("Staircast") || ids.contains("StaircastRP");
        if(ids.contains("PZPeek") || ids.contains("PZPeek_WIP")) {
            selected=false;status="inactive: standalone PZPeek belongs to B42.21";
        } else status=selected?"PeekAView selected; waiting for completed Java mod loading":"inactive: PeekAView is not selected";
        ready=true;epoch++;
    }
    public static synchronized void afterJavaMods() {
        if(!supported())return;
        HumanVisualScratch.afterJavaMods();
        // First activation may install this lifecycle hook inside the already running loadMods call.
        // Lua initialization is the next final-list event, not a polling/retry loop.
        if(!ready)captureFinalMods();
        ViewpointLuaCompatibility.afterJavaMods();
        ViewpointTickCompatibility.afterJavaMods();
        ViewpointFrameCompatibility.afterJavaMods();
        ViewpointNativePresentationCompatibility.afterJavaMods();
        ViewpointGroundTracks.afterJavaMods();
        ViewpointTextureCompatibility.afterJavaMods();
        ViewpointPacingCompatibility.afterJavaMods();
        ViewpointCoreCompatibility.afterJavaMods();
        ViewpointSkeletonCompatibility.afterJavaMods();
        ViewpointHotpathCompatibility.afterJavaMods();
        ViewpointVehicleCompatibility.afterJavaMods();
        ViewpointVehicleInteriorCompatibility.afterJavaMods();
        ViewpointSeatedHeightCompatibility.afterJavaMods();
        ViewpointPresentationCompatibility.afterJavaMods();
        AttachedWeaponCompatibility.afterJavaMods();
        ViewpointWeatherCompatibility.afterJavaMods();
        ViewpointAreaHighlights.afterJavaMods();
        if(!selected || attemptedEpoch==epoch)return;
        attemptedEpoch=epoch;
        try {
            if(!bridgeLoaded) {
                antikristianos.pzpeek42.PeekApiCompatibility.install();
                antikristianos.pzpeek42.Main.main(new String[0]);
                bridgeLoaded=true;
            }
            if(!patchesInstalled) {
                antikristianos.pzpeek42.Main.prepareAfterModsLoaded();
                // Agent-appended JARs are absent from ClassGraph's application-loader
                // classpath. Buddy's null-loader path scans its registered mod JARs.
                verifyPatchDiscovery(PatchEngine.collectPatches("antikristianos.pzpeek42",null));
                PatchEngine.applyPatches("antikristianos.pzpeek42",null);
                patchesInstalled=true;
            }
            antikristianos.pzpeek42.Main.initializeAfterModsLoaded();
            antikristianos.pzpeek42.Main.resumeSelectedSession();
            status=antikristianos.pzpeek42.Main.status;
        } catch(Throwable error) {
            if(bridgeLoaded)antikristianos.pzpeek42.Main.active=false;
            status="inactive: "+error;
            System.err.println("[PZOptPreloader/PeekAView] "+status);
        }
    }
    private static void verifyPatchDiscovery(List<Class<?>> discovered) throws ClassNotFoundException {
        Set<Class<?>> expected=new HashSet<>();
        for(String name:List.of("PatchTrees","PatchTargets","PatchPerformance","PatchDrawGeometry")) {
            Class<?> group=Class.forName("antikristianos.pzpeek42."+name,false,PeekIntegration.class.getClassLoader());
            if(group.isAnnotationPresent(me.zed_0xff.zombie_buddy.Patch.class))expected.add(group);
            for(Class<?> nested:group.getDeclaredClasses())
                if(nested.isAnnotationPresent(me.zed_0xff.zombie_buddy.Patch.class))expected.add(nested);
        }
        if(!new HashSet<>(discovered).equals(expected))
            throw new IllegalStateException("Incomplete optional patch discovery: expected "+expected.size()+", found "+discovered.size());
    }
    public static boolean sessionReady(){return ready;}
    public static boolean selected(){return ready && selected;}
    public static boolean stairsSelected(){return ready && stairs;}
    public static boolean isActive(){return ready && selected && bridgeLoaded && antikristianos.pzpeek42.Main.active;}
    public static void extendPropCutaway(zombie.iso.fboRenderChunk.FBORenderCell renderer,int player,ArrayList<zombie.characters.IsoGameCharacter.Location> locations){
        if(!isActive()||RuntimeState.payload==null||!("154126d0".equals(RuntimeState.payload.build.getProperty("commit"))||NativeSource.is(RuntimeState.payload))||WallReflectionSource.sourcePass())return;
        antikristianos.pzpeek42.PropCutaway.extend(renderer,player,locations);
    }
    public static String getStatus(){return status;}
    public static double getVisibility(){return bridgeLoaded?antikristianos.pzpeek42.Main.getVisibility():30;}
    public static void setVisibility(double value){if(bridgeLoaded)antikristianos.pzpeek42.Main.setVisibility(value);}
}
