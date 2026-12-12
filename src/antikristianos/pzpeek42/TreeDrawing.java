package antikristianos.pzpeek42;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import pzmod.peekaview.PeekAViewMod;
import zombie.core.PerformanceSettings;
import zombie.core.textures.Texture;
import zombie.iso.IsoCamera;
import zombie.iso.IsoTreeJumbo;
import zombie.iso.fboRenderChunk.FBORenderCell;
import zombie.iso.objects.IsoTree;
import zombie.iso.sprite.IsoSpriteManager;

/** Called after native animation updates, before invisible material lookup/preparation. */
public final class TreeDrawing {
    private static final VarHandle CUTAWAY;
    private static final VarHandle CACHED_TILES;
    public static long crownTextureSkips,ordinarySkips;
    static{
        try{CUTAWAY=MethodHandles.privateLookupIn(IsoTree.class,MethodHandles.lookup()).findVarHandle(IsoTree.class,"cutawayAlpha",float.class);}
        catch(Exception error){throw new ExceptionInInitializerError(error);}
        VarHandle cached=null;
        try{cached=MethodHandles.publicLookup().findStaticVarHandle(PerformanceSettings.class,"fboRenderChunk",boolean.class);}
        catch(NoSuchFieldException absent){if(!antikristianos.pzoptpreloader.Build423Compatibility.supportsRevision(antikristianos.pzoptpreloader.Compatibility.runtimeRevision()))throw new ExceptionInInitializerError(absent);}
        catch(IllegalAccessException error){throw new ExceptionInInitializerError(error);}
        CACHED_TILES=cached;
    }
    public static float alpha(IsoTree tree){return (float)CUTAWAY.get(tree);}
    public static void alpha(IsoTree tree,float value){CUTAWAY.set(tree,value);}
    public static Texture crownTexture(IsoSpriteManager manager,IsoTreeJumbo.TreeDescription description,IsoTree tree){
        if(Main.active && alpha(tree)==0){if(Diagnostics.ENABLED)crownTextureSkips++;return null;}
        return manager.getSprite(description.treetop()).getTextureForCurrentFrame(tree.getDir(),tree);
    }
    public static boolean hiddenOrdinary(IsoTree tree){
        if(!Main.active || !PeekAViewMod.fadeNWTrees || !PeekAViewMod.isActiveTreeFadeForCurrentRenderPlayer()
                || tree.fadeAlpha>=1 || Main.opacity(tree.fadeAlpha)!=0 || PeekAViewMod.fellsCrown(tree))return false;
        boolean stencil=(tree.renderFlag || tree.fadeAlpha<tree.getTargetAlpha(IsoCamera.frameState.playerIndex))
            && (CACHED_TILES!=null&&!(boolean)CACHED_TILES.get() || FBORenderCell.instance.renderTranslucentOnly);
        boolean hidden=stencil || (float)CUTAWAY.get(tree)!=1;
        if(Diagnostics.ENABLED && hidden)ordinarySkips++;
        return hidden;
    }
}
