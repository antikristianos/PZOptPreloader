package antikristianos.pzoptpreloader;

import java.util.Arrays;
import se.krka.kahlua.vm.KahluaTable;
import zombie.Lua.LuaManager;
import zombie.characters.IsoPlayer;
import zombie.iso.IsoMovingObject;
import zombie.scripting.objects.VehicleScript;
import zombie.vehicles.BaseVehicle;

/** Apply DAMN sorting depth in render snapshots without changing actor or seat coordinates. */
public final class SeatedIsoDepth {
    private static KahluaTable environment,damn,sorting,openTop,glass,managed,applied;
    private static final State[] states=new State[4];
    // Metadata only. Remote players and their vehicles must not outlive their network session.
    private static final java.util.Map<VehicleScript,State> remoteScripts=new java.util.WeakHashMap<>();
    private static final class State {
        IsoPlayer player;BaseVehicle vehicle;VehicleScript script;float floor,offset,armedOffset;
        boolean mini,armed;
    }
    private SeatedIsoDepth(){ }
    public static void reset(){environment=damn=sorting=openTop=glass=managed=applied=null;Arrays.fill(states,null);remoteScripts.clear();}
    private static KahluaTable table(Object object){return object instanceof KahluaTable value?value:null;}
    private static boolean truth(Object object){return object!=null&&!Boolean.FALSE.equals(object);}
    private static boolean near(float a,float b){return Math.abs(a-b)<.0001f;}
    private static boolean context(){
        KahluaTable env=LuaManager.env,d=env==null?null:table(env.rawget("DAMN"));
        KahluaTable depth=d==null?null:table(d.rawget("DepthSorting"));
        KahluaTable top=depth==null?null:table(depth.rawget("OpenTopOffsets"));
        KahluaTable closed=depth==null?null:table(depth.rawget("GlassOffsets"));
        KahluaTable active=depth==null?null:table(depth.rawget("AppliedFloorZ"));
        KahluaTable cars=d==null?null:table(d.rawget("vehiclesManaged"));
        if(env!=environment||d!=damn||depth!=sorting||top!=openTop||closed!=glass||cars!=managed||active!=applied){
            reset();environment=env;damn=d;sorting=depth;openTop=top;glass=closed;managed=cars;applied=active;
        }
        return sorting!=null&&applied!=null;
    }
    private static State state(int index,IsoPlayer player,BaseVehicle vehicle,VehicleScript script,float floor){
        State state=states[index];
        if(state!=null&&state.player==player&&state.vehicle==vehicle&&state.script==script&&state.floor==floor)return state;
        state=metadata(script);state.player=player;state.vehicle=vehicle;state.script=script;state.floor=floor;
        states[index]=state;return state;
    }
    private static State metadata(VehicleScript script){
        State state=new State();state.offset=Float.NaN;
        String name=script.getFullName();Object top=openTop==null?null:openTop.rawget(name);
        if(truth(top)){
            if(top instanceof Number n)state.offset=n.floatValue();
        }else if(managed!=null&&truth(managed.rawget(name))&&glass!=null){
            Object amount=glass.rawget(name);
            state.offset=amount instanceof Number n?n.floatValue():amount==null?.15f:Float.NaN;
            state.mini="Base.69miniMrB".equals(name);
        }
        return state;
    }
    public static float sortingZ(IsoMovingObject object){
        float actual=object.getZ();
        if(!(object instanceof IsoPlayer player)||!Float.isFinite(actual))return actual;
        int index=-1;for(int i=0;i<IsoPlayer.players.length&&i<states.length;i++)if(IsoPlayer.players[i]==player){index=i;break;}
        if(index<0&&(!player.remote||!zombie.network.GameClient.client||zombie.network.GameServer.server))return actual;
        BaseVehicle vehicle=player.getVehicle();
        if(vehicle==null){if(index>=0)states[index]=null;return actual;}
        if(zombie.GameWindow.gameThread!=null&&Thread.currentThread()!=zombie.GameWindow.gameThread)return actual;
        VehicleScript script=vehicle.getScript();float floor=(float)Math.floor(vehicle.getZ());
        if(script==null||!Float.isFinite(floor)||!context())return actual;
        // Only local players reliably receive DAMN's OnPlayerUpdate. For a remote
        // occupant require the vehicle's reciprocal seat assignment on this frame.
        int seat=index<0?vehicle.getSeat(player):-1;
        if(index<0&&seat<0)return actual;
        State state=index<0?remoteScripts.computeIfAbsent(script,SeatedIsoDepth::metadata):state(index,player,vehicle,script,floor);
        float offset=state.mini&&(index<0?seat:vehicle.getSeat(player))==4?.55f:state.offset;
        if(!Float.isFinite(offset)||offset<=0||offset>=1)return actual;
        float expected=floor+offset;Object saved=applied.rawget(player);
        if(saved!=null&&(!(saved instanceof Number number)||number.floatValue()!=floor))return actual;
        if(index<0)return near(actual,floor)?expected:actual;
        if(state.armed&&state.armedOffset!=offset)state.armed=false;
        if(saved!=null&&near(actual,expected)){state.armed=true;state.armedOffset=offset;}
        return state.armed&&(near(actual,floor)||near(actual,expected))?expected:actual;
    }
}
