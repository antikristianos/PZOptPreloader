package antikristianos.pzoptpreloader;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import net.bytebuddy.jar.asm.*;
import se.krka.kahlua.vm.ChunkOrigin;
import zombie.ZomboidFileSystem;
import zombie.gameStates.ChooseGameInfo;

/** Compatibility for the reviewed Viewpoint client scripts on Build 42.23. */
public final class ViewpointLuaCompatibility {
    private static final String BUILD_SCRIPT="Viewpoint_Build.lua";
    private static final String BUILD_SCRIPT_HASH="56165240c5ba69f1fb72f2da524bd4d2cd51cd1ead51a94f69e6e84972f08951";
    private static final String UPDATED_BUILD_SCRIPT_HASH="0001cbb01d48f550d5e8b115732b0f1435a4905f7001912bd623891647b590c6";
    private static final String OLD_EVENT="Events.OnDoTileBuilding2";
    private static final String KEYBOARD_EVENT="Events.OnDoTileBuilding_Keyboard";
    private static final String BUILD_START="    turnByKeyOnly(\"ISMoveableCursor\")";
    private static final String ROTATE_MOVEABLE="""
        local function turnMoveablesByKey()
            local class = ISMoveableCursor
            if not class or not class.rotateWhilePlacing or not class.rotateKey
                or class.rotateKey == wrapped.moveableRotateKey then return end
            local rotate = class.rotateKey
            wrapped.moveableRotateKey = function(self, key, joypad)
                if viewOn() and not joypad and self:getMoveableMode() == "place"
                    and getCore():isKey(KeybindId.ROTATE_BUILDING, key) then
                    local entry = self.objectListCache and self.objectListCache[self.objectIndex]
                    local props = entry and entry.moveProps
                    if props and (props:canRotateDirection() or props:hasFaces()) then
                        if not self.cursorFacing and not props:canRotateDirection()
                            and self.origMoveProps == props and self.currentMoveProps then
                            local face = self.currentMoveProps:getFaceIndex()
                            if face >= 1 and face <= 4 then self.cursorFacing = face end
                        end
                        return self:rotateWhilePlacing()
                    end
                end
                return rotate(self, key, joypad)
            end
            class.rotateKey = wrapped.moveableRotateKey
        end

        """;
    private static final String BUILD_DRIVER="viewpoint/building/BuildDriver";
    private static final String BUILD_DRIVER_HASH="d359678826f7d69d127fd47329a6158870f5e6a2dee00ddbaa0345dd6d59b4b5";
    private static final String NATIVE_BUILD_DRIVER_HASH="94c5f89fa96b5d395a44404d5fa54ce1dddbc3cf4e8b2287892045190b2abb33";
    private static final String BUILD_RUN="(Lzombie/iso/IsoCell;Lse/krka/kahlua/vm/KahluaTable;IIIILviewpoint/building/BuildAim$Target;)V";
    private static boolean driverInstalled;
    private static volatile boolean driverRefused;
    private ViewpointLuaCompatibility(){ }

    static boolean nativeKeyboardDriver()throws IOException {
        return ViewpointVerifiedBridge.resourceMatches(BUILD_DRIVER,NATIVE_BUILD_DRIVER_HASH);
    }

    static synchronized void afterJavaMods(){
        if(driverInstalled||driverRefused||!LifeStagesTextureCompatibility.supported()||!ViewpointAnimationCompatibility.selected())return;
        try{
            if(nativeKeyboardDriver()){
                driverInstalled=true;
                return;
            }
            driverInstalled=ViewpointVerifiedBridge.install(Map.of(BUILD_DRIVER,BUILD_DRIVER_HASH),Set.of(BUILD_DRIVER),
                ViewpointLuaCompatibility::patchBuildDriver,()->driverRefused=true);
            if(driverInstalled)System.out.println("[PZOptPreloader/Viewpoint] perspective build driver uses the native keyboard build event");
        }catch(Exception|LinkageError error){
            driverRefused=true;
            System.err.println("[PZOptPreloader/Viewpoint] perspective build driver unavailable: "+error);
        }
    }

    private static byte[] patchBuildDriver(String name,byte[] bytes)throws IOException{
        ClassReader reader=new ClassReader(bytes);
        if(!BUILD_DRIVER.equals(name)||!name.equals(reader.getClassName()))throw new IOException("Viewpoint build driver identity differs");
        ClassWriter writer=new ClassWriter(reader,0);
        int[] replacements={0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String method,String descriptor,String signature,String[] exceptions){
                MethodVisitor visitor=super.visitMethod(access,method,descriptor,signature,exceptions);
                if(!method.equals("run")||!descriptor.equals(BUILD_RUN))return visitor;
                return new MethodVisitor(Opcodes.ASM9,visitor){
                    @Override public void visitLdcInsn(Object value){
                        if("OnDoTileBuilding2".equals(value)){
                            value="OnDoTileBuilding_Keyboard";
                            replacements[0]++;
                        }
                        super.visitLdcInsn(value);
                    }
                };
            }
        },0);
        if(replacements[0]!=1)throw new IOException("Viewpoint build driver event inventory differs");
        return writer.toByteArray();
    }

    public static Reader reader(Reader input,ChunkOrigin origin)throws IOException{
        if(!LifeStagesTextureCompatibility.supported()||origin==null||!"Viewpoint".equals(origin.modId())||origin.filename()==null)return input;
        Path file=Path.of(origin.filename()).toAbsolutePath().normalize();
        // A missing mod must not trigger Vanilla's directory discovery during Lua reload.
        if(!BUILD_SCRIPT.equals(file.getFileName().toString())||ZomboidFileSystem.instance.getModDir("Viewpoint")==null)return input;
        var selected=ChooseGameInfo.getModDetails("Viewpoint");
        if(selected==null||!ViewpointVerifiedBridge.WORKSHOP_VERSION.equals(selected.getModVersion())||!file.equals(
            Path.of(selected.getVersionDir(),"media/lua/client",BUILD_SCRIPT).toAbsolutePath().normalize()))return input;

        StringWriter text=new StringWriter();
        input.transferTo(text);
        String source=text.toString();
        String hash=Compatibility.hash(source.getBytes(StandardCharsets.UTF_8));
        boolean legacy=BUILD_SCRIPT_HASH.equals(hash);
        boolean nativeEvent=UPDATED_BUILD_SCRIPT_HASH.equals(hash);
        if((!legacy||source.split(java.util.regex.Pattern.quote(OLD_EVENT),-1).length!=4)
                &&(!nativeEvent||!source.contains(KEYBOARD_EVENT+" or "+OLD_EVENT))){
            System.err.println("[PZOptPreloader/Viewpoint] unreviewed Lua input: "+BUILD_SCRIPT);
            return new StringReader(source);
        }
        int start=source.indexOf(BUILD_START);
        String drive="local function driveOnly(";
        int driver=source.indexOf(drive);
        if(start<0||driver<0||source.lastIndexOf(BUILD_START)!=start||source.lastIndexOf(drive)!=driver){
            System.err.println("[PZOptPreloader/Viewpoint] unreviewed building hooks: "+BUILD_SCRIPT);
            return new StringReader(source);
        }
        source=source.replace(drive,ROTATE_MOVEABLE+drive)
            .replace(BUILD_START,BUILD_START+"\n    turnMoveablesByKey()");
        System.out.println("[PZOptPreloader/Viewpoint] 42.23 Lua compatibility for "+BUILD_SCRIPT);
        return new StringReader(legacy?source.replace(OLD_EVENT,KEYBOARD_EVENT):source);
    }
}
