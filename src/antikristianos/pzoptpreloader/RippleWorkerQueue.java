package antikristianos.pzoptpreloader;

import java.lang.invoke.*;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentLinkedQueue;
import zombie.characters.IsoZombie;

/** Batch-owned effects: producers retain identities; the joined game thread owns native region queries. */
public final class RippleWorkerQueue {
    private static final class Buffer { final ArrayList<IsoZombie> zombies=new ArrayList<>(); }
    private static final ThreadLocal<Buffer> LOCAL=ThreadLocal.withInitial(Buffer::new);
    private static final ConcurrentLinkedQueue<Buffer> PENDING=new ConcurrentLinkedQueue<>();
    private static final class Replay {
        static final MethodHandle CALL=resolve();
        private static MethodHandle resolve() {
            try {return MethodHandles.publicLookup().findStatic(Class.forName("pzopt.Ripples"),"zombieUpdated",
                MethodType.methodType(void.class,IsoZombie.class));}
            catch(ReflectiveOperationException error){throw new ExceptionInInitializerError(error);}
        }
    }
    private RippleWorkerQueue() {}
    public static boolean defer(IsoZombie zombie,boolean batchTask) {
        if(!batchTask)return false;
        Buffer buffer=LOCAL.get();
        if(buffer.zombies.isEmpty())PENDING.add(buffer);
        buffer.zombies.add(zombie);
        return true;
    }
    /** Called only after the native join and deferred-square application, independently of Lua replay settings. */
    public static Throwable drain(Throwable failure) {
        Buffer buffer;
        while((buffer=PENDING.poll())!=null) {
            try {
                for(IsoZombie zombie:buffer.zombies) {
                    try {Replay.CALL.invokeExact(zombie);}
                    catch(Throwable error) {
                        if(failure==null)failure=error;
                        else if(failure!=error)failure.addSuppressed(error);
                    }
                }
            } finally {buffer.zombies.clear();}
        }
        return failure;
    }
}
