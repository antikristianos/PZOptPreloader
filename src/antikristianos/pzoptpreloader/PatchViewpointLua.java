package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.io.Reader;
import me.zed_0xff.zombie_buddy.Patch;
import se.krka.kahlua.vm.ChunkOrigin;
import se.krka.kahlua.vm.KahluaTable;

/** Use the native Lua compiler for the two reviewed Viewpoint client scripts. */
@Patch(className="se.krka.kahlua.luaj.compiler.LuaCompiler",methodName="loadis")
public final class PatchViewpointLua {
    @Patch.OnEnter
    public static void enter(@Patch.Argument(value=0,readOnly=false) Reader input,
        @Patch.Argument(1) String name,@Patch.Argument(2) KahluaTable environment,
        @Patch.Argument(3) ChunkOrigin origin)throws IOException {
        input=ViewpointLuaCompatibility.reader(input,origin);
    }
}
