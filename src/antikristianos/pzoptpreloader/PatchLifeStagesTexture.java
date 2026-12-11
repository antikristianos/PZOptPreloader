package antikristianos.pzoptpreloader;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.core.skinnedmodel.model.ModelInstanceTextureCreator;

/** Schema-stable own advice accepts the actual overload parameter, then delegates original policy. */
@Patch(className="zombie.core.skinnedmodel.model.ModelInstanceTextureCreator",methodName="init")
public final class PatchLifeStagesTexture {
    @Patch.OnEnter public static void before(@Patch.This Object creator,@Patch.Argument(0) Object input){LifeStagesTextureCompatibility.capture(creator,input);}
    @Patch.OnExit public static void after(@Patch.This ModelInstanceTextureCreator creator){LifeStagesTextureCompatibility.completed(creator);}
}
