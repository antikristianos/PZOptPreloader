package antikristianos.pzoptpreloader;

import java.util.*;
import zombie.characters.*;
import zombie.characters.animals.IsoAnimal;
import zombie.core.Core;
import zombie.core.SpriteRenderer;
import zombie.core.opengl.*;
import zombie.core.skinnedmodel.*;
import zombie.core.skinnedmodel.model.*;
import zombie.core.textures.*;
import zombie.iso.*;
import zombie.iso.fboRenderChunk.FBORenderLevels;
import zombie.vehicles.*;

/** Existing render decisions collect bounded source candidates; no additional world traversal. */
public final class OffscreenReflectionState {
    private static final IdentityHashMap<IsoMovingObject,Integer> TRACKED=new IdentityHashMap<>();
    private static final ArrayList<IsoMovingObject> OBJECTS=new ArrayList<>();
    private static final Commands[][] COMMANDS=new Commands[3][4];
    private static final CameraProjection[] PROJECTIONS={new CameraProjection(),new CameraProjection(),new CameraProjection(),new CameraProjection()};
    private static volatile boolean failed;
    private static int warnings;
    public static long candidateUpdates,modelSnapshots,modelReleases;
    static long currentAnimalSnapshots,nativeAnimalBoxesSkipped;
    static{for(int state=0;state<3;state++)for(int player=0;player<4;player++)COMMANDS[state][player]=new Commands(player);}
    private OffscreenReflectionState(){ }
    public static boolean enabled(){return !failed&&OffscreenReflectionRepair.nativeReady()&&OffscreenReflectionAccess.get().enabled();}
    private static float worldMargin(){OffscreenReflectionAccess a=OffscreenReflectionAccess.get();return 384f*Math.max(0,a.integer(a.reachPct))/100f+128f;}
    /** Original scene-cull geometry is in unzoomed camera pixels. Other cull/quality/removal decisions stay native. */
    public static float cullLower(float value){return enabled()?value-worldMargin():value;}
    public static int cullWidth(int value){return enabled()?value+(int)Math.ceil(worldMargin()):value;}
    public static boolean chunkVisible(Object value,boolean original){
        if(original||!enabled()||!(value instanceof FBORenderLevels levels))return original;
        OffscreenReflectionAccess a=OffscreenReflectionAccess.get();int player=levels.getPlayerIndex();float zoom=Math.max(.01f,Core.getInstance().getZoom(player)),m=worldMargin()/zoom;
        float x=a.bound(value,"renderX"),y=a.bound(value,"renderY"),w=a.bound(value,"renderW"),h=a.bound(value,"renderH");
        return x+w>-m&&x<IsoCamera.getScreenWidth(player)+m&&y+h>-m&&y<IsoCamera.getScreenHeight(player);
    }
    private static boolean wanted(IsoMovingObject object,int player){
        return wanted(object,player,currentModel(object)||OffscreenReflectionGpu.recentMoving(player));
    }
    private static boolean wanted(IsoMovingObject object,int player,boolean includeCentre){
        if(object==null||object.getCurrentSquare()==null||object.getZ()<0||object.getZ()>=2)return false;
        float zoom=Math.max(.01f,Core.getInstance().getZoom(player));PlayerCamera camera=IsoCamera.cameras[player];
        float x=IsoUtils.XToScreen(object.getX(),object.getY(),object.getZ(),0)-camera.getOffX();
        float y=IsoUtils.YToScreen(object.getX(),object.getY(),object.getZ(),0)-camera.getOffY();
        float width=IsoCamera.getScreenWidth(player)*zoom,height=IsoCamera.getScreenHeight(player)*zoom,m=worldMargin();
        float half=object instanceof BaseVehicle?256f:96f,high=object instanceof BaseVehicle?384f:256f;
        return x+half>-m&&x-half<width+m&&y+64>-m&&y-high<height&&(includeCentre||x-half<0||x+half>width||y-high<0);
    }
    private static void track(IsoMovingObject object,boolean want){synchronized(TRACKED){
        Integer index=TRACKED.get(object);if(want&&index==null){TRACKED.put(object,OBJECTS.size());OBJECTS.add(object);candidateUpdates++;}
        else if(!want&&index!=null){int last=OBJECTS.size()-1;IsoMovingObject tail=OBJECTS.remove(last);TRACKED.remove(object);if(index!=last){OBJECTS.set(index,tail);TRACKED.put(tail,index);}candidateUpdates++;}
    }}
    public static void trackModel(Object value){
        if(!(value instanceof IsoMovingObject object)||!enabled())return;
        boolean want=false;for(int player=0;player<IsoPlayer.numPlayers&&player<4;player++)if(IsoPlayer.players[player]!=null&&wanted(object,player)){want=true;break;}track(object,want);
    }
    public static boolean movingVisible(Object value,boolean original){
        if(!(value instanceof IsoMovingObject object)||!enabled())return original;
        int player=IsoCamera.frameState.playerIndex;boolean want=wanted(object,player);if(want)track(object,true);else trackModel(object);return original||want;
    }
    private static Commands commands(int player){
        int index=Math.floorMod(SpriteRenderer.instance.getMainStateIndex(),COMMANDS.length);Commands c=COMMANDS[index][Math.floorMod(player,4)];
        long frame=SpriteRenderer.instance.states.getPopulating().time;if(c.frame!=frame){c.frame=frame;c.queued=false;c.next=0;c.currentModels.clear();}return c;
    }
    private static boolean currentAnimal(IsoMovingObject object){return object instanceof IsoAnimal&&NativeSource.builtFor423(RuntimeState.payload);}
    static boolean currentModel(IsoMovingObject object){
        return (object instanceof BaseVehicle||object instanceof IsoAnimal||object instanceof IsoPlayer)
            &&NativeSource.builtFor423(RuntimeState.payload);
    }
    static boolean canReflectIndependently(IsoMovingObject object){
        return !(object instanceof IsoGameCharacter character&&character.isSeatedInVehicle()
            &&NativeSource.builtFor423(RuntimeState.payload));
    }
    public static boolean skipNativeMoving(IsoMovingObject object){
        if(!canReflectIndependently(object))return enabled();
        if(currentModel(object)&&enabled()&&commands(IsoCamera.frameState.playerIndex).currentModels.contains(object)){
            if(object instanceof IsoAnimal)nativeAnimalBoxesSkipped++;
            return true;
        }
        return false;
    }
    public static void queueBegin(int player){if(!enabled())return;Commands c=commands(player);SpriteRenderer.instance.drawGeneric(c.begin);}
    /** Recover missing per-player light data through native preparation; ready lighting retains its owner. */
    static ModelSlotRenderData snapshotSource(ModelManager.ModelSlot slot){
        ModelSlotRenderData data=ModelSlotRenderData.alloc();slot.renderRefCount++;
        try{
            data.modelSlot=slot;OffscreenReflectionAccess.get().resetSource(data);
            int player=IsoCamera.frameState.playerIndex;
            if(slot.character!=null&&(slot.model.playerData==null||slot.model.playerData[player]==null))slot.model.updateLights();
            data.initModel(slot);data.init(slot);data.renderToTexture=false;return data;
        }catch(Throwable error){
            try{data.postRender();modelReleases++;}catch(Throwable suppressed){error.addSuppressed(suppressed);}throw error;
        }
    }
    public static void queueSources(Object cell,int player){
        if(!enabled())return;Commands c=commands(player);if(c.queued)return;c.queued=true;
        OffscreenReflectionAccess a=OffscreenReflectionAccess.get();Object f=a.gameFrame();int puddles=0;
        boolean refreshCentre=PROJECTIONS[player].update(player)&&OffscreenReflectionGpu.recentMoving(player);
        if(IsoPlayer.players[player]!=null&&(refreshCentre||currentModel(IsoPlayer.players[player])))track(IsoPlayer.players[player],true);
        if(f!=null&&a.awaitDrawData())synchronized(TRACKED){
            for(int index=0;index<OBJECTS.size()&&c.next<128;){
                IsoMovingObject object=OBJECTS.get(index);if(object.getCurrentSquare()==null){track(object,false);continue;}index++;
                if(!wanted(object,player)){
                    boolean retained=false;for(int other=0;other<IsoPlayer.numPlayers&&other<4;other++)if(IsoPlayer.players[other]!=null&&wanted(object,other)){retained=true;break;}
                    if(!retained){track(object,false);index--;}continue;
                }
                // The independent actor raster has no cabin mask. Only the vehicle supplies the occupied cabin.
                if(!canReflectIndependently(object))continue;
                boolean direct=currentModel(object),centreOnly=!wanted(object,player,false);
                if(centreOnly&&!refreshCentre&&!direct)continue;
                int near=a.near(f,object);if(near<2)continue;
                if(near==2){float dx=object.getX()-IsoCamera.frameState.camCharacterX,dy=object.getY()-IsoCamera.frameState.camCharacterY;if(dx*dx+dy*dy>196||puddles>=40)continue;puddles++;}
                IsoGameCharacter character=object instanceof IsoGameCharacter chr?chr:null;
                ModelManager.ModelSlot slot=character!=null?(character.legsSprite==null?null:character.legsSprite.modelSlot):(object.getSprite()==null?null:object.getSprite().modelSlot);
                if(slot==null||!slot.active||slot.remove){track(object,false);index--;continue;}
                if(slot.model==null||slot.model.model==null||!slot.model.model.isReady())continue;
                if(direct&&object instanceof BaseVehicle){
                    var shader=slot.model.model.effect;
                    if(shader==null||!OffscreenReflectionShaders.vehicleProjection(shader.getName()))continue;
                }
                ActorDraw draw=c.actor();ModelSlotRenderData data=null;ModelCameraRenderData camera=null;
                try{
                    data=snapshotSource(slot);
                    camera=ModelCameraRenderData.s_pool.alloc();
                    if(direct&&object instanceof BaseVehicle vehicle){
                        // This raster needs the vehicle's world projection even when the ordinary model uses a bitmap.
                        camera.init(VehicleModelCamera.instance,0f,true,vehicle.getX(),vehicle.getY(),vehicle.getZ(),false);
                        var script=vehicle.getScript();
                        var extents=script==null?null:script.getExtents();
                        draw.modelRadius=extents==null?6f:Math.max(4f,Math.abs(extents.x)+Math.abs(extents.z)+2f);
                        draw.modelHeight=extents==null?18f:Math.max(14f,draw.modelRadius+6f*Math.abs(extents.y)+2f);
                    }else{
                        camera.init(character!=null?CharacterModelCamera.instance:VehicleModelCamera.instance,slot);
                        draw.modelRadius=4f;
                        draw.modelHeight=14f;
                    }
                    draw.data=data;draw.camera=camera;draw.centreOnly=centreOnly;draw.currentModel=direct;
                    SpriteRenderer.instance.drawGeneric(draw);modelSnapshots++;
                    if(direct){c.currentModels.add(object);if(currentAnimal(object))currentAnimalSnapshots++;}
                }catch(Throwable error){
                    if(camera!=null)camera.postRender();if(data!=null)try{data.postRender();modelReleases++;}catch(Throwable suppressed){error.addSuppressed(suppressed);}warn(error);
                }
            }
        }
        SpriteRenderer.instance.drawGeneric(c.finish);
    }
    public static void chunkDraw(TextureDraw draw){OffscreenReflectionGpu.chunkDraw(draw);}
    public static void surfaceUniforms(){OffscreenReflectionGpu.surfaceUniforms();}
    public static void drawMoving(int mode,int first,int count,int instances,Object frame,int program){
        OffscreenReflectionGpu.drawMoving(mode,first,count,instances,frame,program);
    }
    public static void cameraBegin(){OffscreenReflectionGpu.cameraBegin();}
    public static void shadersChanged(){OffscreenReflectionGpu.shadersChanged();}
    public static void programBound(int program){OffscreenReflectionGpu.programBound(program);}
    public static void compositeElements(int mode,int start,int end,int count,int type,long offset){OffscreenReflectionGpu.compositeElements(mode,start,end,count,type,offset);}
    public static void clear(){synchronized(TRACKED){TRACKED.clear();OBJECTS.clear();}SpriteRenderer.instance.drawGeneric(new TextureDraw.GenericDrawer(){@Override public void render(){OffscreenReflectionGpu.clear();}});}
    static void fail(Throwable error){failed=true;warn(error);}
    static void warn(Throwable error){if(warnings++<5)System.err.println("[PZOptPreloader] Offscreen reflection source: "+error);}
    private static final class CameraProjection{
        float x,y,zoom;
        int width,height;
        boolean update(int player){
            PlayerCamera camera=IsoCamera.cameras[player];
            float nextX=camera.getOffX(),nextY=camera.getOffY(),nextZoom=Core.getInstance().getZoom(player);
            int nextWidth=IsoCamera.getScreenWidth(player),nextHeight=IsoCamera.getScreenHeight(player);
            boolean changed=x!=nextX||y!=nextY||zoom!=nextZoom||width!=nextWidth||height!=nextHeight;
            x=nextX;y=nextY;zoom=nextZoom;width=nextWidth;height=nextHeight;
            return changed;
        }
    }
    private static final class Commands{
        final ArrayList<ActorDraw> actors=new ArrayList<>();long frame=Long.MIN_VALUE;boolean queued;int next;final TextureDraw.GenericDrawer begin,finish;
        final Set<IsoMovingObject> currentModels=Collections.newSetFromMap(new IdentityHashMap<>());
        Commands(int player){begin=new TextureDraw.GenericDrawer(){@Override public void render(){OffscreenReflectionGpu.begin(player);}};finish=new TextureDraw.GenericDrawer(){@Override public void render(){OffscreenReflectionGpu.finish();}};}
        ActorDraw actor(){if(next==actors.size())actors.add(new ActorDraw());return actors.get(next++);}
    }
    private static final class ActorDraw extends TextureDraw.GenericDrawer {
        ModelSlotRenderData data;ModelCameraRenderData camera;boolean centreOnly,currentModel;
        float modelRadius,modelHeight;
        @Override public void render(){if(data!=null&&camera!=null)OffscreenReflectionGpu.renderActor(data,camera,centreOnly,currentModel,modelRadius,modelHeight);}
        @Override public void postRender(){try{if(data!=null){data.postRender();modelReleases++;}}finally{data=null;if(camera!=null)camera.postRender();camera=null;}}
    }
}
