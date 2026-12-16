package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import net.bytebuddy.jar.asm.*;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.system.MemoryStack;
import zombie.core.ShaderHelper;
import zombie.core.SpriteRenderer;
import zombie.core.sprite.SpriteRenderState;
import zombie.core.textures.TextureDraw;
import zombie.debug.LineDrawer;
import zombie.iso.IsoCamera;

/** Use the native area selection with the depth and camera of the Viewpoint scene. */
public final class ViewpointAreaHighlights {
    private static final String AREAS="zombie/iso/fboRenderChunk/FBORenderAreaHighlights";
    private static final String DRAWER=AREAS+"$Drawer", AREA=AREAS+"$AreaHighlight";
    private static final String WORLD="viewpoint/render/WorldRenderer", CONTEXT="viewpoint/render/FrameContext";
    private static final String SCENE="viewpoint/render/SceneData", SCENE_DRAWER="viewpoint/SceneDrawer", VIEW="viewpoint/core/View";
    private static final String HOOK="antikristianos/pzoptpreloader/ViewpointAreaHighlights";
    private static final String GENERIC="Lzombie/core/textures/TextureDraw$GenericDrawer;";
    private static final String RELIEF="viewpoint/render/FarRelief$Lift", RELIEF_GRID="viewpoint/render/FarRelief$Field";
    private static final String WALL_CUTS="viewpoint/world/WallCuts";
    private static final Map<String,String> PINS=Map.ofEntries(
        Map.entry(AREAS,"a02ee5179a4ef32f56cb104ef85e9814544d305bd065b5fcb6d0c2e60cfd0989"),
        Map.entry(DRAWER,"0421d86d570152a349cf5f5ef4cd5c65761392d22c9cc5c0ced44583128c56aa"),
        Map.entry(AREA,"9d1b854af02417b793cf09deadd8a9144a0b650c128b84d0d232f8456850681f"),
        Map.entry(WORLD,"b8991c139730d087de5810d46e20dc612c3e690f112555604436ecd4cecddc14"),
        Map.entry(CONTEXT,"83b528aba343908386bf68f747cea27f7db201c68a802b6bd3ac63fc85745d7d"),
        Map.entry(SCENE,"8d5dbc108d88813e4740cb844de0e0da3bc85ffc4c2ee6cf47a28e301d411165"),
        Map.entry(SCENE_DRAWER,"1258a1b08c99ae3df7daec6959f949d5c00f6603c44813bdb5b521c832cc8866"),
        Map.entry(VIEW,"54cfb99bcc0f196196c8e22633b2051a7c40def681458daf149b0ee041e23876"),
        Map.entry(RELIEF,"3b491480029be58ae3be6f9a98fc645f10fc87574442b57549e27c1ddce645cf"),
        Map.entry(RELIEF_GRID,"b7301f892f2e53445e9805e1c2bd5c1cf7a99b25a6fbf9a15753af926cc2d4a6"),
        Map.entry(WALL_CUTS,"ad5dcff832b87acf42e6c4e19767ae2ffef387040b8d117f4d1d9ce357f6d7c2"));
    private static final double STOREY_HEIGHT=2.4494895935058594;
    private static final double FLOOR_OFFSET=0.01;
    private static final int RELIEF_CELL=4;
    private static final Batch[] frames=new Batch[SpriteRenderer.NUM_RENDER_STATES];
    private static final ThreadLocal<Batch> building=new ThreadLocal<>();
    private static volatile boolean installed,failed;
    private static Class<?> sceneDrawer;
    private static Field viewEnabled,highlights,scene,viewProjection,originX,originY,originZ,relief;
    private static Field x1,y1,x2,y2,z,red,green,blue,alpha;
    private static MethodHandle reliefGrid,reliefLevels,reliefScene,wallPieces,wallAt;

    private static final class Batch {
        final ArrayList<Outline> outlines=new ArrayList<>();
        SpriteRenderState state;
        TextureDraw.GenericDrawer drawer;
        long buildingTime,renderingTime;
        int count;
        boolean checkedQueue,perspective,acquired,rendered;

        void reset(SpriteRenderState state) {
            this.state=state;
            buildingTime=state.time;
            drawer=null;
            count=0;
            checkedQueue=perspective=acquired=rendered=false;
        }

        void add(float x,float y,float z,float width,float height,float r,float g,float b) {
            if(count==outlines.size())outlines.add(new Outline());
            Outline outline=outlines.get(count++);
            outline.x1=x;outline.y1=y;outline.z=z;outline.x2=x+width;outline.y2=y+height;
            outline.r=r;outline.g=g;outline.b=b;
        }
    }

    private static final class Outline {
        float x1,y1,x2,y2,z,r,g,b;
    }

    private ViewpointAreaHighlights() { }

    static synchronized void afterJavaMods() {
        if(installed||failed||!ViewpointAnimationCompatibility.selected()||!LifeStagesTextureCompatibility.supported())return;
        try {
            sceneDrawer=Class.forName(SCENE_DRAWER.replace('/','.'));
            viewEnabled=field(VIEW,"enabled");highlights=field(DRAWER,"highlights");
            scene=field(CONTEXT,"scene");viewProjection=field(CONTEXT,"viewProjection");
            originX=field(SCENE,"originX");originY=field(SCENE,"originY");originZ=field(SCENE,"originZ");
            relief=field(SCENE,"relief");
            var lookup=MethodHandles.publicLookup();
            Class<?> lift=relief.getType(),grid=Class.forName(RELIEF_GRID.replace('/','.'));
            reliefGrid=lookup.unreflect(lift.getMethod("grid")).asType(MethodType.methodType(Object.class,Object.class));
            reliefLevels=lookup.unreflect(lift.getMethod("levels")).asType(MethodType.methodType(float.class,Object.class));
            reliefScene=lookup.unreflect(lift.getMethod("scene",double.class,double.class))
                .asType(MethodType.methodType(float.class,Object.class,double.class,double.class));
            wallAt=lookup.unreflect(grid.getMethod("wall",int.class,int.class))
                .asType(MethodType.methodType(int.class,Object.class,int.class,int.class));
            wallPieces=lookup.unreflect(Class.forName(WALL_CUTS.replace('/','.')).getMethod("pieces",grid,
                double.class,double.class,float.class,float.class,float.class,float.class))
                .asType(MethodType.methodType(float[].class,Object.class,double.class,double.class,float.class,float.class,float.class,float.class));
            x1=field(AREA,"x1");y1=field(AREA,"y1");x2=field(AREA,"x2");y2=field(AREA,"y2");z=field(AREA,"z");
            red=field(AREA,"r");green=field(AREA,"g");blue=field(AREA,"b");alpha=field(AREA,"a");
            for(int index=0;index<frames.length;index++)frames[index]=new Batch();
            installed=ViewpointVerifiedBridge.install(PINS,Set.of(AREAS,DRAWER,WORLD),ViewpointAreaHighlights::patch,()->failed=true);
            if(installed)System.out.println("[PZOptPreloader/Viewpoint] native area highlights use the perspective world scene");
        }catch(ClassNotFoundException|NoClassDefFoundError waiting){/* The selected Viewpoint JAR is still loading. */}
        catch(Exception|LinkageError error){disable(error);}
    }

    private static Field field(String owner,String name)throws ReflectiveOperationException {
        Field field=Class.forName(owner.replace('/','.')).getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    public static void begin() {
        if(!installed||failed||IsoCamera.frameState.playerIndex!=0)return;
        SpriteRenderer renderer=SpriteRenderer.instance;
        SpriteRenderState state=renderer.getPopulatingState();
        Batch batch=frames[state.index];
        batch.reset(state);
        building.set(batch);
    }

    public static void end() { building.remove(); }

    public static void outline(float x,float y,float z,float width,float height,float r,float g,float b) {
        Batch batch=building.get();
        if(batch!=null&&!failed)try {
            if(!batch.checkedQueue){
                batch.checkedQueue=true;
                if(viewEnabled.getBoolean(null)){
                    for(int i=batch.state.numSprites-1;i>=0;i--){
                        TextureDraw.GenericDrawer candidate=batch.state.sprite[i].drawer;
                        if(sceneDrawer.isInstance(candidate)){batch.perspective=true;break;}
                    }
                }
            }
            if(batch.perspective){batch.add(x,y,z,width,height,r,g,b);return;}
        }catch(IllegalAccessException error){disable(error);}
        LineDrawer.addRect(x,y,z,width,height,r,g,b);
    }

    public static TextureDraw queue(SpriteRenderer renderer,TextureDraw.GenericDrawer drawer) {
        Batch batch=building.get();
        if(batch!=null&&batch.perspective&&!failed)batch.drawer=drawer;
        return renderer.drawGeneric(drawer);
    }

    private static Batch renderingBatch() {
        if(!installed||failed)return null;
        SpriteRenderState state=SpriteRenderer.instance.getRenderingState();
        if(state==null)return null;
        Batch batch=frames[state.index];
        if(!batch.perspective||batch.state!=state)return null;
        // Vanilla assigns the timestamp when the producing slot is published.
        if(!batch.acquired){
            if(state.time==batch.buildingTime)return null;
            batch.renderingTime=state.time;
            batch.acquired=true;
        }
        return batch.renderingTime==state.time?batch:null;
    }

    public static boolean skip(Object drawer) {
        Batch batch=renderingBatch();
        return batch!=null&&batch.rendered&&batch.drawer==drawer;
    }

    public static void draw(Object frame) {
        Batch batch=renderingBatch();
        if(batch==null||batch.count==0)return;
        try {
            Object world=scene.get(frame);
            Matrix4f matrix=(Matrix4f)viewProjection.get(frame);
            double ox=originX.getDouble(world),oy=originY.getDouble(world),oz=originZ.getDouble(world);
            if(!Double.isFinite(ox)||!Double.isFinite(oy)||!Double.isFinite(oz)||!matrix.isFinite())return;
            var fills=batch.drawer==null?null:(ArrayList<?>)highlights.get(batch.drawer);
            Object lift=relief.get(world);
            render(batch,fills,matrix,ox,oy,oz,lift);
            batch.rendered=true;
        }catch(VirtualMachineError|ThreadDeath fatal){throw fatal;}
        catch(Throwable error){disable(error);}
    }

    private static void render(Batch batch,ArrayList<?> fills,Matrix4f matrix,double ox,double oy,double oz,Object lift)
            throws Throwable {
        Object grid=lift!=null&&(float)reliefLevels.invokeExact(lift)>0?(Object)reliefGrid.invokeExact(lift):null;
        int program=GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int matrixMode=GL11.glGetInteger(GL11.GL_MATRIX_MODE);
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT|GL11.GL_DEPTH_BUFFER_BIT|GL11.GL_COLOR_BUFFER_BIT|GL11.GL_CURRENT_BIT|GL11.GL_LINE_BIT|GL11.GL_TEXTURE_BIT);
        try(var stack=MemoryStack.stackPush()){
            GL20.glUseProgram(0);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA,GL11.GL_ONE_MINUS_SRC_ALPHA,GL11.GL_ZERO,GL11.GL_ONE);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPushMatrix();
            GL11.glLoadMatrixf(matrix.get(stack.mallocFloat(16)));
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPushMatrix();
            GL11.glLoadIdentity();
            try {
                if(fills!=null&&!fills.isEmpty()){
                    GL11.glBegin(GL11.GL_TRIANGLES);
                    try{for(Object area:fills){
                        GL11.glColor4f(red.getFloat(area),green.getFloat(area),blue.getFloat(area),alpha.getFloat(area));
                        surface(x1.getInt(area),y1.getInt(area),x2.getInt(area),y2.getInt(area),z.getInt(area),ox,oy,oz,lift,grid,false);
                    }}finally{GL11.glEnd();}
                }
                GL11.glLineWidth(1);
                for(int i=0;i<batch.count;i++){
                    Outline outline=batch.outlines.get(i);
                    GL11.glColor4f(outline.r,outline.g,outline.b,1);
                    GL11.glBegin(GL11.GL_LINES);
                    try{surface(outline.x1,outline.y1,outline.x2,outline.y2,outline.z,ox,oy,oz,lift,grid,true);}
                    finally{GL11.glEnd();}
                }
            }finally{
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
            }
        }finally{
            GL11.glMatrixMode(matrixMode);
            GL11.glPopAttrib();
            ShaderHelper.forgetCurrentlyBound();
            ShaderHelper.glUseProgramObjectARB(program);
        }
    }

    private static void surface(double x1,double y1,double x2,double y2,double z,double ox,double oy,double oz,
            Object lift,Object grid,boolean outline) throws Throwable {
        if(x2<=x1||y2<=y1)return;
        float base=(float)(z*STOREY_HEIGHT-oy+FLOOR_OFFSET);
        if(grid==null){
            patchSurface(x1,y1,x2,y2,base,ox,oz,null,outline,15);
            return;
        }
        // The near Viewpoint floor mesh divides the map at relief grid lines and retaining walls.
        // The outline uses the same surface patches, skipping edges inside the selected rectangle.
        for(double top=y1;top<y2;){
            int row=(int)Math.floor(top/RELIEF_CELL);
            double bottom=Math.min(y2,(row+1.0)*RELIEF_CELL);
            for(double left=x1;left<x2;){
                int column=(int)Math.floor(left/RELIEF_CELL);
                double right=Math.min(x2,(column+1.0)*RELIEF_CELL);
                int edges=edges(left,top,right,bottom,x1,y1,x2,y2);
                if(!outline||edges!=0){
                    if((int)wallAt.invokeExact(grid,column,row)==0){
                        patchSurface(left,top,right,bottom,base,ox,oz,lift,outline,edges);
                    }else{
                        float[] pieces=(float[])wallPieces.invokeExact(grid,left,top,0f,0f,(float)(right-left),(float)(bottom-top));
                        for(int i=0;i<pieces.length;i+=6){
                            double a=left+pieces[i],b=top+pieces[i+1],c=left+pieces[i+2],d=top+pieces[i+3];
                            patchSurface(a,b,c,d,base,ox,oz,lift,outline,edges(a,b,c,d,x1,y1,x2,y2));
                        }
                    }
                }
                left=right;
            }
            top=bottom;
        }
    }

    private static int edges(double a,double b,double c,double d,double x1,double y1,double x2,double y2) {
        return (b==y1?1:0)|(c==x2?2:0)|(d==y2?4:0)|(a==x1?8:0);
    }

    private static void patchSurface(double x1,double y1,double x2,double y2,float base,double ox,double oz,
            Object lift,boolean outline,int edges) throws Throwable {
        // Viewpoint projects the negative map axes relative to its negative camera origin.
        float west=(float)(-x1-ox),east=(float)(-x2-ox),north=(float)(-y1-oz),south=(float)(-y2-oz);
        float nw=base,ne=base,se=base,sw=base;
        if(lift!=null){
            nw+=(float)reliefScene.invokeExact(lift,x1,y1);ne+=(float)reliefScene.invokeExact(lift,x2,y1);
            se+=(float)reliefScene.invokeExact(lift,x2,y2);sw+=(float)reliefScene.invokeExact(lift,x1,y2);
        }
        if(outline){
            if((edges&1)!=0){GL11.glVertex3f(west,nw,north);GL11.glVertex3f(east,ne,north);}
            if((edges&2)!=0){GL11.glVertex3f(east,ne,north);GL11.glVertex3f(east,se,south);}
            if((edges&4)!=0){GL11.glVertex3f(east,se,south);GL11.glVertex3f(west,sw,south);}
            if((edges&8)!=0){GL11.glVertex3f(west,sw,south);GL11.glVertex3f(west,nw,north);}
        }else{
            GL11.glVertex3f(west,nw,north);GL11.glVertex3f(east,ne,north);GL11.glVertex3f(east,se,south);
            GL11.glVertex3f(west,nw,north);GL11.glVertex3f(east,se,south);GL11.glVertex3f(west,sw,south);
        }
    }

    private static void disable(Throwable error) {
        if(failed)return;
        failed=true;
        System.err.println("[PZOptPreloader/Viewpoint] area highlights bridge inactive: "+error);
    }

    static byte[] patch(String name,byte[] input)throws IOException {
        ClassReader reader=new ClassReader(input);
        ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
        int[] hooks={0};
        reader.accept(new ClassVisitor(Opcodes.ASM9,writer){
            @Override public MethodVisitor visitMethod(int access,String method,String desc,String signature,String[] exceptions){
                MethodVisitor output=super.visitMethod(access,method,desc,signature,exceptions);
                boolean producer=name.equals(AREAS)&&method.equals("render")&&desc.equals("()V");
                boolean outline=name.equals(AREAS)&&method.equals("renderOutline")&&desc.equals("(L"+AREA+";)V");
                boolean drawer=name.equals(DRAWER)&&method.equals("render")&&desc.equals("()V");
                boolean perspective=name.equals(WORLD)&&method.equals("drawTranslucent")&&desc.equals("(L"+SCENE+";)V");
                if(!producer&&!outline&&!drawer&&!perspective)return output;
                return new MethodVisitor(Opcodes.ASM9,output){
                    private void hook(String name,String descriptor){
                        super.visitMethodInsn(Opcodes.INVOKESTATIC,HOOK,name,descriptor,false);hooks[0]++;
                    }
                    @Override public void visitCode(){
                        super.visitCode();
                        if(producer)hook("begin","()V");
                        if(drawer){
                            super.visitVarInsn(Opcodes.ALOAD,0);
                            hook("skip","(Ljava/lang/Object;)Z");
                            Label vanilla=new Label();
                            super.visitJumpInsn(Opcodes.IFEQ,vanilla);
                            super.visitInsn(Opcodes.RETURN);
                            super.visitLabel(vanilla);
                            super.visitFrame(Opcodes.F_SAME,0,null,0,null);
                        }
                    }
                    @Override public void visitInsn(int opcode){
                        if(producer&&opcode==Opcodes.RETURN)hook("end","()V");
                        super.visitInsn(opcode);
                    }
                    @Override public void visitMethodInsn(int opcode,String owner,String target,String descriptor,boolean itf){
                        if(producer&&owner.equals("zombie/core/SpriteRenderer")&&target.equals("drawGeneric")&&descriptor.equals("("+GENERIC+")Lzombie/core/textures/TextureDraw;")){
                            hook("queue","(Lzombie/core/SpriteRenderer;"+GENERIC+")Lzombie/core/textures/TextureDraw;");return;
                        }
                        if(outline&&owner.equals("zombie/debug/LineDrawer")&&target.equals("addRect")&&descriptor.equals("(FFFFFFFF)V")){
                            hook("outline",descriptor);return;
                        }
                        if(perspective&&owner.equals("viewpoint/render/AddonDraws")&&target.equals("afterOpaque")&&descriptor.equals("(L"+CONTEXT+";)V")){
                            super.visitInsn(Opcodes.DUP);hook("draw","(Ljava/lang/Object;)V");
                        }
                        super.visitMethodInsn(opcode,owner,target,descriptor,itf);
                    }
                };
            }
        },0);
        if(hooks[0]!=(name.equals(AREAS)?4:1))throw new IOException("Area highlight hook count differs: "+name);
        return writer.toByteArray();
    }
}
