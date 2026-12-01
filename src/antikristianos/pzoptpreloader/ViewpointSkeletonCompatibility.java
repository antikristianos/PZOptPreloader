package antikristianos.pzoptpreloader;

import java.io.*;
import java.lang.instrument.*;
import java.lang.reflect.*;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import zombie.characters.IsoGameCharacter;

/** Switch only after actual native animation completion, using VP's own lossless handback. */
public final class ViewpointSkeletonCompatibility {
    private static volatile boolean installed,failed,nativeOwned;
    private static Field view,on,pending,thinned,skipped,count,animActive,animPending,animEnabled,animFailed,taken,pendingAt,pendingDelta,pendingDeferred,slotPlayer;
    private static Method animated,clear,clearRate,rateUpdated,toggleGet,frameJoin,animJoin,framePending;
    private static Object batch,toggle;
    private static Map<?,?> owned;
    private static final class Callback {Object pending,thinned;int at;float delta;long deferred;void forget(){pending=thinned=null;}}
    private static Callback[] callbacks=new Callback[4];private static Object[] rateCallbacks=new Object[4];
    private static int callbackDepth,rateDepth;
    private ViewpointSkeletonCompatibility(){ }
    private static Field field(Class<?> type,String name)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);return f;}
    // Buddy retains Java advice across mod-list changes. Its shared skeleton state
    // still needs protection when the next world's Lua/mod list omits Viewpoint.
    public static boolean active(){return installed&&!failed;}
    public static boolean nativeOwner(){return active()&&nativeOwned;}
    public static void beginSelection(){/* Keep the current owner until a completed animation barrier. */}
    // A previously ported zombie may lose its model before its lazy pose has been returned.
    public static boolean owns(IsoGameCharacter character){return active()&&!nativeOwned&&owned.containsKey(character);}
    private static boolean callbacksComplete()throws IllegalAccessException{return callbackDepth==0&&rateDepth==0&&pending.get(null)==null&&thinned.get(null)==null&&skipped.get(null)==null;}
    public static void callbacksCleared(){for(Callback c:callbacks)if(c!=null)c.forget();Arrays.fill(rateCallbacks,null);callbackDepth=rateDepth=0;}
    /** Original callback fields are shared; retain an outer model's reservation through nested updates. */
    public static void callbackBegin(boolean rate){
        if(!active()||Thread.currentThread()!=zombie.GameWindow.gameThread)return;
        try{
            if(rate){if(rateDepth==rateCallbacks.length)rateCallbacks=Arrays.copyOf(rateCallbacks,rateDepth*2);rateCallbacks[rateDepth++]=skipped.get(null);skipped.set(null,null);return;}
            if(callbackDepth==callbacks.length)callbacks=Arrays.copyOf(callbacks,callbackDepth*2);
            Callback c=callbacks[callbackDepth];if(c==null)callbacks[callbackDepth]=c=new Callback();callbackDepth++;
            c.pending=pending.get(null);c.thinned=thinned.get(null);c.at=pendingAt.getInt(null);c.delta=pendingDelta.getFloat(null);c.deferred=pendingDeferred.getLong(null);
            pending.set(null,null);thinned.set(null,null);
        }catch(ReflectiveOperationException error){throw new IllegalStateException("Skeleton callback capture failed",error);}
    }
    public static void callbackEnd(boolean rate){
        if(!active()||Thread.currentThread()!=zombie.GameWindow.gameThread)return;
        try{
            if(rate){if(rateDepth==0)return;Object outer=rateCallbacks[--rateDepth];rateCallbacks[rateDepth]=null;skipped.set(null,outer);return;}
            if(callbackDepth==0)return;Callback c=callbacks[--callbackDepth];
            pending.set(null,c.pending);thinned.set(null,c.thinned);pendingAt.setInt(null,c.at);pendingDelta.setFloat(null,c.delta);pendingDeferred.setLong(null,c.deferred);c.forget();
        }catch(ReflectiveOperationException error){throw new IllegalStateException("Skeleton callback restore failed",error);}
    }
    /** An interrupted producer cannot enter the kernel. Hand back the last complete pose; never advance tracks again. */
    public static void beforeAnimated(){
        if(!active()||nativeOwned||Thread.currentThread()!=zombie.GameWindow.gameThread)return;
        try{
            int rows=count.getInt(batch);Object[] entries=(Object[])taken.get(null);boolean complete=callbacksComplete();
            for(int i=0;complete&&i<rows;i++)complete=i<entries.length&&entries[i]!=null;
            if(complete)return;
            frameJoin.invoke(null);animJoin.invoke(null);
            if((boolean)framePending.invoke(null)||animActive.getBoolean(null)||animPending.getInt(null)!=0)throw new IOException("Skeleton recovery still has native work");
            ArrayList<zombie.core.skinnedmodel.animation.AnimationPlayer> players=new ArrayList<>();
            for(var entry:owned.entrySet()){
                var player=(zombie.core.skinnedmodel.animation.AnimationPlayer)slotPlayer.get(entry.getValue());
                if(player!=null&&player.getIsoGameCharacter()==entry.getKey())players.add(player);
            }
            clear.invoke(null);rateUpdated.invoke(null);
            for(var player:players)player.updateBones=true;
            callbacksCleared();
            if(count.getInt(batch)!=0||!owned.isEmpty()||!callbacksComplete())throw new IOException("Incomplete original skeleton recovery");
            System.out.println("[PZOptPreloader/Viewpoint] incomplete skeleton batch handed back; last complete poses retained; rows="+rows+", players="+players.size());
        }catch(ReflectiveOperationException|IOException error){throw new IllegalStateException("Skeleton batch recovery failed",error);}
    }
    public static void animationFinished(){
        if(!active()||Thread.currentThread()!=zombie.GameWindow.gameThread)return;
        try{
            boolean next=(!ViewpointAnimationCompatibility.selected()||!view.getBoolean(null))&&animEnabled.getBoolean(null)&&!animFailed.getBoolean(null);
            if(next==nativeOwned)return;
            // FinishAnimation can deliberately defer draw/background bone work. Join it only at an owner change.
            frameJoin.invoke(null);animJoin.invoke(null);
            if((boolean)framePending.invoke(null)||animActive.getBoolean(null)||animPending.getInt(null)!=0||!callbacksComplete())return;
            if(next){
                // Late model completions can append rows after MovingObjectUpdateScheduler.postupdate.
                if(count.getInt(batch)!=0)animated.invoke(null);
                if(count.getInt(batch)!=0||!callbacksComplete())return;
                clearRate.invoke(null);clear.invoke(null);
                if(!owned.isEmpty()||count.getInt(batch)!=0)throw new IOException("Incomplete original skeleton handback");
                on.setBoolean(null,false);
            }else on.setBoolean(null,(boolean)toggleGet.invoke(toggle));
            nativeOwned=next;
            System.out.println("[PZOptPreloader/Viewpoint] skeleton owner="+(next?"native ISO":"Viewpoint perspective")+"; animation batches completed");
        }catch(Throwable error){failed=true;nativeOwned=false;while(error instanceof InvocationTargetException&&error.getCause()!=null)error=error.getCause();System.err.println("[PZOptPreloader/Viewpoint] skeleton handback refused: "+error);}
    }
    private static Map<String,byte[]> capture(Instrumentation inst,Map<String,Class<?>> targets)throws Exception{
        Map<String,byte[]> bytes=new ConcurrentHashMap<>();ClassFileTransformer observer=new ClassFileTransformer(){@Override public byte[] transform(ClassLoader l,String n,Class<?> t,ProtectionDomain d,byte[] b){if(t!=null&&targets.get(n)==t)bytes.put(n,b.clone());return null;}};inst.addTransformer(observer,true);try{inst.retransformClasses(targets.values().toArray(Class<?>[]::new));}finally{inst.removeTransformer(observer);}if(bytes.size()!=targets.size())throw new IOException("Skeleton instrumentation capture incomplete");return bytes;
    }
    public static synchronized void afterJavaMods(){
        if(installed||failed||!ViewpointAnimationCompatibility.selected())return;
        try{
            ClassLoader loader=ViewpointSkeletonCompatibility.class.getClassLoader();Map<String,Class<?>> targets=new TreeMap<>();Map<String,Map<String,String>> resources=new TreeMap<>();
            for(var entry:ViewpointSkeletonRepair.RESOURCES.entrySet()){byte[] code;try(InputStream in=loader.getResourceAsStream(entry.getKey()+".class")){if(in==null)return;code=in.readAllBytes();}if(!entry.getValue().equals(Compatibility.hash(code)))throw new IOException("Unreviewed Viewpoint skeleton resource: "+entry.getKey());if(entry.getKey().equals(ViewpointSkeletonRepair.PORT)||entry.getKey().equals(ViewpointSkeletonRepair.RATE)){resources.put(entry.getKey(),Compatibility.methods(code));targets.put(entry.getKey(),Class.forName(entry.getKey().replace('/','.'),false,loader));}}
            Class<?> port=targets.get(ViewpointSkeletonRepair.PORT),rate=targets.get(ViewpointSkeletonRepair.RATE),ab=Class.forName("pzopt.AnimBatch"),fb=Class.forName("pzopt.FrameBatch");
            view=field(Class.forName("viewpoint.core.View"),"enabled");on=field(port,"on");pending=field(port,"pending");thinned=field(port,"thinned");skipped=field(rate,"skipped");batch=field(port,"batch").get(null);count=field(batch.getClass(),"count");Object slots=field(port,"slots").get(null);owned=(Map<?,?>)field(slots.getClass(),"slots").get(slots);
            taken=field(port,"taken");pendingAt=field(port,"pendingAt");pendingDelta=field(port,"pendingDelta");pendingDeferred=field(port,"pendingDeferred");slotPlayer=field(Class.forName("viewpoint.sim.SkeletonSlots$Slot"),"player");rateUpdated=rate.getMethod("updated");
            animated=port.getMethod("animated");clear=port.getMethod("clear");clearRate=rate.getMethod("clear");toggle=field(port,"ON").get(null);toggleGet=toggle.getClass().getMethod("get");frameJoin=fb.getMethod("join");animJoin=ab.getMethod("join");framePending=fb.getMethod("hasPending");animActive=field(ab,"active");animPending=field(ab,"pendingCount");animEnabled=field(ab,"ENABLED");animFailed=field(ab,"failed");
            Instrumentation inst=(Instrumentation)field(Class.forName("me.zed_0xff.zombie_buddy.Loader"),"g_instrumentation").get(null);if(inst==null||!inst.isRetransformClassesSupported())throw new IOException("Skeleton instrumentation unavailable");for(Class<?> t:targets.values())if(!inst.isModifiableClass(t))throw new IOException("Unmodifiable skeleton target");
            Map<String,byte[]> original=capture(inst,targets);Map<String,Map<String,String>> expected=new TreeMap<>();for(var entry:original.entrySet()){if(!resources.get(entry.getKey()).equals(Compatibility.methods(entry.getValue())))throw new IOException("Changed live skeleton methods: "+entry.getKey());expected.put(entry.getKey(),Compatibility.methods(ViewpointSkeletonRepair.patch(entry.getKey(),entry.getValue())));}
            ClassFileTransformer transformer=new ClassFileTransformer(){@Override public byte[] transform(ClassLoader l,String n,Class<?> t,ProtectionDomain d,byte[] b){if(t==null||targets.get(n)!=t)return null;try{return ViewpointSkeletonRepair.patch(n,b);}catch(Throwable error){failed=true;System.err.println("[PZOptPreloader/Viewpoint] skeleton transform refused: "+error);return null;}}};inst.addTransformer(transformer,true);try{Map<String,byte[]> actual=capture(inst,targets);if(failed)throw new IOException("Skeleton transformation refused");for(var entry:actual.entrySet())if(!expected.get(entry.getKey()).equals(Compatibility.methods(entry.getValue())))throw new IOException("Skeleton effective bytes differ: "+entry.getKey());}catch(Throwable error){inst.removeTransformer(transformer);throw error;}
            installed=true;System.out.println("[PZOptPreloader/Viewpoint] mode-aware skeleton handback ready at native animation completion; crash protection retained");
        }catch(ClassNotFoundException|NoClassDefFoundError waiting){/* Retry at the next existing optional-Java lifecycle boundary. */}
        catch(Throwable error){failed=true;System.err.println("[PZOptPreloader/Viewpoint] skeleton compatibility inactive: "+error);}
    }
}
