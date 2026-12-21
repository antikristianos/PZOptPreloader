package antikristianos.pzoptpreloader;

import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import zombie.core.ShaderHelper;
import zombie.core.skinnedmodel.*;
import zombie.core.skinnedmodel.model.ModelSlotRenderData;
import zombie.core.textures.TextureDraw;

/** Render-thread owned, current-frame source borders. The presented target and matrices are never resized. */
final class OffscreenReflectionGpu {
    static final int OPENING_UNIT=23,EDGE_UNIT=24,COLOUR_UNIT=25,DEPTH_UNIT=26,ACTOR_COLOUR_UNIT=27,ACTOR_DEPTH_UNIT=28;
    private static final Target[] TARGETS=new Target[4];
    private static final AtomicIntegerArray MOVING_VIEWS=new AtomicIntegerArray(4);
    private static final Map<Integer,Uniforms> PROGRAMS=new HashMap<>();
    private static final Set<Integer> TOUCHED=new HashSet<>();
    private static final IntBuffer INTS=BufferUtils.createIntBuffer(4);
    private static final IntBuffer EMPTY_KEY=BufferUtils.createIntBuffer(1);
    private static Target current;
    private static Object frame;
    private static boolean source,chunk,finished;
    private static boolean centreActor;
    private static int resolveProgram,actorResolveProgram;
    private static final ImageBinding HASH_BINDING=new ImageBinding(),TILE_BINDING=new ImageBinding();
    private static volatile long shaderGeneration;private static long cachedGeneration;
    static long allocations,chunkCopies,actorCopies,resolves,reprojectedFrames;
    private OffscreenReflectionGpu(){ }
    private static final class Target {
        int fbo,colour,depth,w,h,pad,top;
        int player,movingStamp=Integer.MIN_VALUE,movingOriginX,movingOriginY;
        boolean refreshMoving,currentModels,actorsReady;
        float modelLeft,modelRight,modelBottom,modelTop;
        Target actors;
        final GroundMask edges=new GroundMask();
        final float[] vp=new float[4],mapping=new float[6];
        final float[] movingViewport=new float[4],movingMapping=new float[6];
        void release(){
            if(fbo!=0)GL30.glDeleteFramebuffers(fbo);
            if(colour!=0)GL11.glDeleteTextures(colour);
            if(depth!=0)GL11.glDeleteTextures(depth);
            if(actors!=null){actors.release();actors=null;}
            edges.release();
            fbo=colour=depth=0;
        }
        void ensure(int width,int height,int side,int above){
            if(fbo!=0&&w==width&&h==height&&pad==side&&top==above)return;
            release();w=width;h=height;pad=side;top=above;
            if(w>GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE)||h>GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE))throw new IllegalStateException("Reflection source exceeds GPU target limit");
            colour=texture(w,h,GL30.GL_RGBA16F,GL11.GL_RGBA);depth=texture(w,h,GL30.GL_DEPTH_COMPONENT32F,GL11.GL_DEPTH_COMPONENT);
            fbo=GL30.glGenFramebuffers();GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,fbo);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER,GL30.GL_COLOR_ATTACHMENT0,GL11.GL_TEXTURE_2D,colour,0);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER,GL30.GL_DEPTH_ATTACHMENT,GL11.GL_TEXTURE_2D,depth,0);
            if(GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER)!=GL30.GL_FRAMEBUFFER_COMPLETE)throw new IllegalStateException("Reflection source framebuffer incomplete");allocations++;
        }
    }
    private static final class GroundMask {
        final Set<WallReflectionSource.GroundEdges> chunks=new HashSet<>();
        final Map<Integer,int[]> profiles=new HashMap<>();
        IntBuffer pixels,openingPixels;
        int texture,openingTexture,capacityWidth,capacityHeight,openingCapacity,x,y,width,height;
        boolean dirty;
        void add(WallReflectionSource.GroundEdges chunk){dirty|=chunks.add(chunk);}
        void clear(){chunks.clear();width=height=0;dirty=false;}
        void release(){
            if(texture!=0)GL11.glDeleteTextures(texture);
            if(openingTexture!=0)GL11.glDeleteTextures(openingTexture);
            texture=openingTexture=capacityWidth=capacityHeight=openingCapacity=0;clear();
        }
        void upload(){
            if(!dirty)return;
            int left=Integer.MAX_VALUE,bottom=Integer.MAX_VALUE,right=Integer.MIN_VALUE,top=Integer.MIN_VALUE;
            for(var chunk:chunks){
                left=Math.min(left,chunk.x());bottom=Math.min(bottom,chunk.y());
                right=Math.max(right,chunk.x()+8);top=Math.max(top,chunk.y()+8);
            }
            x=left;y=bottom;width=right-left;height=top-bottom;
            int count=width*height;
            if(pixels==null||pixels.capacity()<count)pixels=BufferUtils.createIntBuffer(count);
            pixels.clear().limit(count);
            for(int i=0;i<count;i++)pixels.put(i,0);
            profiles.clear();
            for(var chunk:chunks){
                int start=(chunk.y()-y)*width+chunk.x()-x;
                for(int row=0;row<8;row++)for(int col=0;col<8;col++){
                    int index=start+row*width+col;
                    pixels.put(index,pixels.get(index)|chunk.tiles()[row*8+col]);
                }
                for(var entry:chunk.openings().entrySet()){
                    int tile=entry.getKey();
                    profiles.merge(start+(tile/8)*width+tile%8,entry.getValue(),GroundMask::union);
                }
            }
            int openingCount=profiles.size();
            if(width>capacityWidth||height>capacityHeight){
                int limit=GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE);
                if(width>limit||height>limit)throw new IllegalStateException("Reflection edge map exceeds GPU texture limit");
                if(texture!=0)GL11.glDeleteTextures(texture);
                capacityWidth=Math.max(width,capacityWidth);capacityHeight=Math.max(height,capacityHeight);
                texture=integerTexture(capacityWidth,capacityHeight);
            }
            if(openingCount!=0){
                if(openingCapacity<openingCount){
                    int limit=GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE);
                    if(openingCount>limit)throw new IllegalStateException("Reflection openings exceed GPU texture limit");
                    if(openingTexture!=0)GL11.glDeleteTextures(openingTexture);
                    openingCapacity=Math.min(limit,Math.max(openingCount,Math.max(16,openingCapacity*2)));
                    openingTexture=integerTexture(ReflectionOpenings.TEXELS,openingCapacity);
                    openingPixels=BufferUtils.createIntBuffer(ReflectionOpenings.TEXELS*openingCapacity);
                }
                openingPixels.clear();
                int profile=0;
                for(var entry:profiles.entrySet()){
                    openingPixels.put(entry.getValue());
                    int index=entry.getKey();
                    pixels.put(index,pixels.get(index)|(++profile<<4));
                }
                openingPixels.flip();
            }
            int unpack=GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
            GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
            try{
                GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER,0);
                GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT,1);GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH,0);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS,0);GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS,0);
                GL45.glTextureSubImage2D(texture,0,0,0,width,height,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,pixels);
                if(openingCount!=0)GL45.glTextureSubImage2D(openingTexture,0,0,0,ReflectionOpenings.TEXELS,openingCount,
                    GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,openingPixels);
                dirty=false;
            }finally{GL11.glPopClientAttrib();GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER,unpack);}
        }
        private static int[] union(int[] first,int[] second){
            int[] mask=first.clone();
            for(int i=0;i<mask.length;i++)mask[i]|=second[i];
            return mask;
        }
        private static int integerTexture(int width,int height){
            int id=GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
            GL45.glTextureStorage2D(id,1,GL30.GL_R32UI,width,height);
            GL45.glTextureParameteri(id,GL11.GL_TEXTURE_MIN_FILTER,GL11.GL_NEAREST);
            GL45.glTextureParameteri(id,GL11.GL_TEXTURE_MAG_FILTER,GL11.GL_NEAREST);
            return id;
        }
    }
    private static int texture(int w,int h,int internal,int format){int id=GL11.glGenTextures();GL11.glBindTexture(GL11.GL_TEXTURE_2D,id);GL11.glTexImage2D(GL11.GL_TEXTURE_2D,0,internal,w,h,0,format,GL11.GL_FLOAT,(ByteBuffer)null);GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_MIN_FILTER,GL11.GL_NEAREST);GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_MAG_FILTER,GL11.GL_NEAREST);GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_WRAP_S,GL12.GL_CLAMP_TO_EDGE);GL11.glTexParameteri(GL11.GL_TEXTURE_2D,GL11.GL_TEXTURE_WRAP_T,GL12.GL_CLAMP_TO_EDGE);return id;}
    static boolean recentMoving(int player){return MOVING_VIEWS.get(player)!=0;}
    static void begin(int player){
        current=null;frame=null;chunk=false;finished=false;
        try{
            int index=Math.floorMod(player,4);
            if(!OffscreenReflectionState.enabled()){MOVING_VIEWS.set(index,0);return;}
            OffscreenReflectionAccess a=OffscreenReflectionAccess.get();Object f=a.renderFrame();
            if(!a.on(f)||!a.hasSources(f)){MOVING_VIEWS.set(index,0);return;}
            INTS.clear();GL11.glGetIntegerv(GL11.GL_VIEWPORT,INTS);
            Target t=TARGETS[index];if(t==null)TARGETS[index]=t=new Target();
            t.player=index;
            for(int i=0;i<4;i++)t.vp[i]=INTS.get(i);if(t.vp[2]<1||t.vp[3]<1)return;
            a.mapping(f,t.vp,t.mapping);
            // PZOpt's moving draw writes next-frame keys in the old screen coordinates.
            boolean previousMoving=t.movingStamp==a.stamp(f)-1;
            MOVING_VIEWS.set(index,previousMoving?1:0);
            t.refreshMoving=previousMoving&&(!Arrays.equals(t.movingViewport,t.vp)
                ||!Arrays.equals(t.movingMapping,t.mapping)||t.movingOriginX!=a.originX(f)||t.movingOriginY!=a.originY(f));
            if(t.refreshMoving){
                int hash=a.integer(a.hash),x=(int)t.vp[0],y=(int)t.vp[1];
                int w=Math.min((int)t.vp[2],GL45.glGetTextureLevelParameteri(hash,0,GL11.GL_TEXTURE_WIDTH)-x);
                int h=Math.min((int)t.vp[3],GL45.glGetTextureLevelParameteri(hash,0,GL11.GL_TEXTURE_HEIGHT)-y);
                if(w>0&&h>0)GL44.glClearTexSubImage(hash,0,x,y,0,w,h,1,GL30.GL_RED_INTEGER,GL11.GL_UNSIGNED_INT,EMPTY_KEY);
                GL42.glMemoryBarrier(GL42.GL_TEXTURE_UPDATE_BARRIER_BIT|GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
                reprojectedFrames++;
            }
            int top=(int)Math.ceil(a.reach(f,t.vp))+64;
            // Distortion is bounded by the original receiver's configured pixel-per-level displacement.
            int pad=(int)Math.ceil(Math.max(8f,Math.abs(1f/t.mapping[2])*a.integer(a.distortPct)/100f))+4;
            int fbo=GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING),active=GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);GL13.glActiveTexture(GL13.GL_TEXTURE0);int tex=GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GL11.glPushAttrib(GL11.GL_COLOR_BUFFER_BIT|GL11.GL_DEPTH_BUFFER_BIT|GL11.GL_SCISSOR_BIT|GL11.GL_ENABLE_BIT);
            try{t.ensure((int)t.vp[2]+2*pad,(int)t.vp[3]+top,pad,top);clearRaster(t);}
            finally{GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,fbo);GL11.glPopAttrib();GL11.glBindTexture(GL11.GL_TEXTURE_2D,tex);GL13.glActiveTexture(active);}
            t.edges.clear();t.actorsReady=false;t.currentModels=false;current=t;frame=f;
        }catch(Throwable error){OffscreenReflectionState.fail(error);}
    }
    private static void clearRaster(Target raster){
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,raster.fbo);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);GL11.glColorMask(true,true,true,true);GL11.glDepthMask(true);
        GL11.glClearColor(0,0,0,0);GL11.glClearDepth(1);GL11.glClear(GL11.GL_COLOR_BUFFER_BIT|GL11.GL_DEPTH_BUFFER_BIT);
    }
    static void groundEdges(WallReflectionSource.GroundEdges edges){
        if(current!=null&&!finished)current.edges.add(edges);
    }
    static void chunkDraw(TextureDraw draw){chunk=false;if(current!=null&&!finished&&draw!=null&&draw.tex1!=null)try{chunk=OffscreenReflectionAccess.get().relevant(frame,draw.tex1);}catch(Throwable e){OffscreenReflectionState.fail(e);}}
    static void compositeElements(int mode,int start,int end,int count,int type,long offset){
        compositeElements(mode,start,end,count,type,offset,false);
    }
    /** A complete physical replay also fills the centre for colour and depth lookup. */
    static void compositeElements(int mode,int start,int end,int count,int type,long offset,boolean completePhysical){
        if(!chunk||current==null||source||finished)return;
        int program=OffscreenReflectionAccess.get().program();if(program<=0||uniforms(program).clip<0)return;
        int fbo=GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        GL11.glPushAttrib(GL11.GL_COLOR_BUFFER_BIT|GL11.GL_DEPTH_BUFFER_BIT|GL11.GL_ENABLE_BIT|GL11.GL_VIEWPORT_BIT|GL11.GL_SCISSOR_BIT);
        try{enter();if(completePhysical)GL20.glUniform1f(uniforms(program).pass,2);GL11.glDisable(GL11.GL_BLEND);GL11.glDepthMask(true);GL11.glColorMask(true,true,true,true);GL11.glEnable(GL11.GL_DEPTH_TEST);GL11.glDepthFunc(GL11.GL_LEQUAL);GL12.glDrawRangeElements(mode,start,end,count,type,offset);chunkCopies++;}
        catch(Throwable error){OffscreenReflectionState.fail(error);}finally{leave(program);GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,fbo);GL11.glPopAttrib();}
    }
    static void cameraBegin(){if(source&&current!=null)GL11.glViewport(0,0,current.w,current.h);}
    private static void enter(){enter(current.fbo);}
    private static void enter(int fbo){source=true;TOUCHED.clear();GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,fbo);GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);cameraBegin();GL11.glDisable(GL11.GL_SCISSOR_TEST);GL11.glDisable(GL11.GL_STENCIL_TEST);programBound(OffscreenReflectionAccess.get().program());}
    private static void leave(int program){source=false;for(int p:TOUCHED){ShaderHelper.glUseProgramObjectARB(p);Uniforms u=uniforms(p);GL20.glUniform4f(u.clip,1,1,0,0);GL20.glUniform1f(u.pass,0);GL20.glUniform2f(u.origin,0,0);}TOUCHED.clear();ShaderHelper.glUseProgramObjectARB(program);}
    static void programBound(int program){
        if(!source||current==null||program<=0)return;Uniforms u=uniforms(program);Target t=current;TOUCHED.add(program);
        GL20.glUniform4f(u.clip,t.vp[2]/t.w,t.vp[3]/t.h,-(float)t.top/t.h,1);GL20.glUniform1f(u.pass,centreActor?2:1);GL20.glUniform4f(u.view,t.vp[0],t.vp[1],t.vp[2],t.vp[3]);GL20.glUniform2f(u.origin,t.vp[0]-t.pad,t.vp[1]);
    }
    static void renderActor(ModelSlotRenderData data,ModelCameraRenderData camera,boolean centreOnly,boolean currentModel,float modelRadius,float modelHeight){
        if(current==null||finished||(centreOnly&&!current.refreshMoving&&!currentModel))return;
        OffscreenReflectionAccess access=OffscreenReflectionAccess.get();var core=zombie.core.Core.getInstance();
        int projectionDepth=access.matrixDepth(core.projectionMatrixStack),modelDepth=access.matrixDepth(core.modelViewMatrixStack);
        int attributes=GL11.glGetInteger(GL11.GL_ATTRIB_STACK_DEPTH),clientAttributes=GL11.glGetInteger(GL11.GL_CLIENT_ATTRIB_STACK_DEPTH);
        int fbo=GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING),program=access.program();ModelCamera previous=ModelCamera.instance;
        ModelCamera own=data.character!=null?zombie.core.opengl.CharacterModelCamera.instance:zombie.vehicles.VehicleModelCamera.instance;
        float angle=own.useAngle,x=own.x,y=own.y,z=own.z,slotDepth=data.modelSlot.model.targetDepth;boolean iso=own.useWorldIso,vehicle=own.inVehicle,mask=own.depthMask;
        var models=data.modelData;if(modelDepths.length<models.size())modelDepths=new float[models.size()];for(int i=0;i<models.size();i++)modelDepths[i]=models.get(i).modelInstance==null?0:models.get(i).modelInstance.targetDepth;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);GL11.glPushClientAttrib(GL11.GL_CLIENT_ALL_ATTRIB_BITS);
        try{
            if(!data.checkReady())return;
            centreActor=current.refreshMoving||currentModel;
            Target raster=current;
            if(currentModel||!current.edges.chunks.isEmpty()){
                if(current.actors==null)current.actors=new Target();
                raster=current.actors;
                if(!current.actorsReady){
                    raster.ensure(current.w,current.h,current.pad,current.top);
                    clearRaster(raster);current.actorsReady=true;
                }
            }
            enter(raster.fbo);camera.render();cameraBegin();
            GL11.glEnable(GL11.GL_DEPTH_TEST);GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glColorMask(true,true,true,true);GL11.glDepthMask(true);
            access.renderModel(data);actorCopies++;
            if(currentModel)includeModel(current,access,own,modelRadius,modelHeight);
        }
        catch(Throwable error){OffscreenReflectionState.fail(error);}
        finally{
            access.restoreMatrix(core.projectionMatrixStack,projectionDepth);access.restoreMatrix(core.modelViewMatrixStack,modelDepth);
            centreActor=false;leave(program);GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,fbo);
            while(GL11.glGetInteger(GL11.GL_CLIENT_ATTRIB_STACK_DEPTH)>clientAttributes)GL11.glPopClientAttrib();
            while(GL11.glGetInteger(GL11.GL_ATTRIB_STACK_DEPTH)>attributes)GL11.glPopAttrib();
            ModelCamera.instance=previous;own.useAngle=angle;own.x=x;own.y=y;own.z=z;own.useWorldIso=iso;own.inVehicle=vehicle;own.depthMask=mask;
            data.modelSlot.model.targetDepth=slotDepth;for(int i=0;i<models.size();i++)if(models.get(i).modelInstance!=null)models.get(i).modelInstance.targetDepth=modelDepths[i];
        }
    }
    private static float[] modelDepths=new float[0];
    private static void includeModel(Target t,OffscreenReflectionAccess access,ModelCamera camera,float modelRadius,float modelHeight){
        float x=camera.x-access.originX(frame),y=camera.y-access.originY(frame);
        float u=x-y,v=x+y-6f*camera.z;
        float cx=(u-t.mapping[1])/t.mapping[0]-t.vp[0]+t.pad,cy=(v-t.mapping[3])/t.mapping[2]-t.vp[1];
        // Include the complete model, including its attachments.
        float halfWidth=modelRadius/Math.abs(t.mapping[0]),height=modelHeight/Math.abs(t.mapping[2]);
        float left=2f*(cx-halfWidth)/t.w-1,right=2f*(cx+halfWidth)/t.w-1;
        float bottom=2f*(cy-height*.25f)/t.h-1,top=2f*(cy+height)/t.h-1;
        if(!t.currentModels){
            t.modelLeft=left;t.modelRight=right;t.modelBottom=bottom;t.modelTop=top;t.currentModels=true;
        }else{
            t.modelLeft=Math.min(t.modelLeft,left);t.modelRight=Math.max(t.modelRight,right);
            t.modelBottom=Math.min(t.modelBottom,bottom);t.modelTop=Math.max(t.modelTop,top);
        }
    }

    static void drawMoving(int mode,int first,int count,int instances,Object movingFrame,int program){
        Target t=current;
        boolean matching=t!=null&&frame==movingFrame;
        OffscreenReflectionAccess access=OffscreenReflectionAccess.get();
        int active=GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE),edges=bound(EDGE_UNIT),openings=bound(OPENING_UNIT);
        try{
            bindEdges(program,matching?t:null,access);
            GL31.glDrawArraysInstanced(mode,first,count,instances);
        }finally{bind(EDGE_UNIT,edges);bind(OPENING_UNIT,openings);GL13.glActiveTexture(active);}
        if(!matching)return;
        t.movingStamp=access.stamp(frame);t.movingOriginX=access.originX(frame);t.movingOriginY=access.originY(frame);
        System.arraycopy(t.vp,0,t.movingViewport,0,t.vp.length);
        System.arraycopy(t.mapping,0,t.movingMapping,0,t.mapping.length);
        MOVING_VIEWS.set(t.player,1);
    }

    private static void bindEdges(int program,Target target,OffscreenReflectionAccess access){
        Uniforms u=uniforms(program);
        GL20.glUniform1i(u.edgeMap,EDGE_UNIT);
        GL20.glUniform1i(u.openingMap,OPENING_UNIT);
        if(target==null||target.edges.chunks.isEmpty()){GL20.glUniform4i(u.edgeRect,0,0,0,0);return;}
        GroundMask edges=target.edges;
        edges.upload();
        bind(EDGE_UNIT,edges.texture);
        bind(OPENING_UNIT,edges.openingTexture);
        GL20.glUniform4i(u.edgeRect,edges.x-access.originX(frame),edges.y-access.originY(frame),edges.width,edges.height);
    }
    static void finish(){
        chunk=false;if(current==null||finished)return;finished=true;
        int previous=OffscreenReflectionAccess.get().program(),fbo=GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING),active=GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int colour=bound(COLOUR_UNIT),depth=bound(DEPTH_UNIT),water=bound(15),edges=bound(EDGE_UNIT),openings=bound(OPENING_UNIT);
        HASH_BINDING.capture(6);TILE_BINDING.capture(5);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try{
            if(resolveProgram==0)resolveProgram=program(scatterFragment());
            Target t=current;OffscreenReflectionAccess a=OffscreenReflectionAccess.get();
            // Mirrors can release image 6 before puddles; explicitly borrow the current native PPR resources.
            GL42.glBindImageTexture(6,a.integer(a.hash),0,false,0,GL15.GL_READ_WRITE,GL30.GL_R32UI);GL42.glBindImageTexture(5,a.integer(a.tile),0,false,0,GL15.GL_READ_WRITE,GL30.GL_R32UI);bind(15,a.integer(a.map));
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,fbo);GL11.glViewport((int)t.vp[0],(int)t.vp[1],(int)t.vp[2],(int)t.vp[3]);GL11.glDisable(GL11.GL_DEPTH_TEST);GL11.glDisable(GL11.GL_SCISSOR_TEST);GL11.glDisable(GL11.GL_STENCIL_TEST);GL11.glColorMask(false,false,false,false);GL11.glDepthMask(false);
            scatter(resolveProgram,t,t,a);
            if(t.actorsReady){
                GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
                if(actorResolveProgram==0)actorResolveProgram=program(scatterFragment(true));
                scatter(actorResolveProgram,t,t.actors,a);
            }
            GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT|GL42.GL_TEXTURE_FETCH_BARRIER_BIT);resolves++;
        }catch(Throwable error){OffscreenReflectionState.fail(error);}finally{GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,fbo);GL11.glPopAttrib();HASH_BINDING.restore(6);TILE_BINDING.restore(5);bind(15,water);bind(COLOUR_UNIT,colour);bind(DEPTH_UNIT,depth);bind(EDGE_UNIT,edges);bind(OPENING_UNIT,openings);GL13.glActiveTexture(active);ShaderHelper.glUseProgramObjectARB(previous);}
    }
    private static void scatter(int program,Target t,Target raster,OffscreenReflectionAccess a){
        ShaderHelper.glUseProgramObjectARB(program);
        Uniforms u=uniforms(program);
        GL20.glUniform4f(u.view,t.vp[0],t.vp[1],t.vp[2],t.vp[3]);GL20.glUniform1f(u.pass,t.refreshMoving?2:1);GL20.glUniform2f(u.origin,t.vp[0]-t.pad,t.vp[1]);
        GL20.glUniform4f(extra(program,"pzSsrMapA"),t.mapping[0],t.mapping[1],t.mapping[2],t.mapping[3]);
        GL20.glUniform4f(extra(program,"pzSsrMapC"),t.mapping[4],t.mapping[5],0,1);
        int mapSize=a.integer(a.mapSize);
        GL20.glUniform4f(extra(program,"pzSsrO"),Math.floorMod(a.originX(frame),mapSize),Math.floorMod(a.originY(frame),mapSize),mapSize,a.epoch(frame));
        GL20.glUniform1i(extra(program,"pzSsrHash"),6);GL20.glUniform1i(extra(program,"pzSsrTiles"),5);
        GL20.glUniform1i(extra(program,"pzSsrFrame"),a.stamp(frame));GL20.glUniform1i(extra(program,"pzSsrWater"),15);
        GL20.glUniform1i(extra(program,"sourceColour"),COLOUR_UNIT);GL20.glUniform1i(extra(program,"sourceDepth"),DEPTH_UNIT);
        GL20.glUniform1f(extra(program,"pzSsrMapMin"),.4f);GL20.glUniform1f(extra(program,"pzSsrReach"),a.reach(frame,t.vp));
        if(raster!=t)bindEdges(program,t,a);
        bind(COLOUR_UNIT,raster.colour);bind(DEPTH_UNIT,raster.depth);
        // Only image atomics are written while sampling the active source raster.
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER,raster.fbo);GL11.glDrawBuffer(GL11.GL_NONE);GL11.glViewport(0,0,t.w,t.h);
        if(t.refreshMoving){GL11.glBegin(GL11.GL_QUADS);rectangle(-1,-1,1,1);GL11.glEnd();return;}
        borders(t);
        if(t.currentModels&&(!t.actorsReady||raster!=t)){
            GL20.glUniform1f(u.pass,2);
            GL11.glBegin(GL11.GL_QUADS);rectangle(t.modelLeft,t.modelBottom,t.modelRight,t.modelTop);GL11.glEnd();
        }
    }
    static String scatterFragment(){return scatterFragment(false);}
    static String scatterFragment(boolean actors){
        String scatter=OffscreenReflectionShaders.guardScatter(OffscreenReflectionAccess.get().scatter());
        if(actors)scatter=OffscreenReflectionShaders.clipGroundSegment(scatter);
        return "#version 150 compatibility\n#extension GL_ARB_shader_image_load_store : require\nuniform vec4 "+OffscreenReflectionShaders.VIEW+";\nuniform float "+OffscreenReflectionShaders.PASS+";\nuniform vec2 "+OffscreenReflectionShaders.ORIGIN+";\nuniform sampler2D sourceColour;uniform sampler2D sourceDepth;\n"+scatter+"\nvoid main(){vec2 p=gl_FragCoord.xy+"+OffscreenReflectionShaders.ORIGIN+";if("+OffscreenReflectionShaders.PASS+"<1.5 && all(greaterThanEqual(p,"+OffscreenReflectionShaders.VIEW+".xy))&&all(lessThan(p,"+OffscreenReflectionShaders.VIEW+".xy+"+OffscreenReflectionShaders.VIEW+".zw)))discard;ivec2 q=ivec2(gl_FragCoord.xy);vec4 c=texelFetch(sourceColour,q,0);if(c.a<0.5)discard;float d=texelFetch(sourceDepth,q,0).r;pzSsrScatter(c.rgb/max(c.a,0.001),d,p);gl_FragColor=vec4(0);}\n";
    }
    private static void borders(Target t){
        float y=2*t.vp[3]/t.h-1,left=2f*t.pad/t.w-1,right=2f*(t.pad+t.vp[2])/t.w-1;
        GL11.glBegin(GL11.GL_QUADS);rectangle(-1,y,1,1);rectangle(-1,-1,left,y);rectangle(right,-1,1,y);GL11.glEnd();
    }
    private static void rectangle(float x,float y,float r,float t){GL11.glVertex2f(x,y);GL11.glVertex2f(r,y);GL11.glVertex2f(r,t);GL11.glVertex2f(x,t);}
    static void surfaceUniforms(){
        try{int p=OffscreenReflectionAccess.get().program();if(p<=0)return;Uniforms u=uniforms(p);if(u.size<0)return;Target t=current;
            if(t==null||!finished||!OffscreenReflectionState.enabled()){
                GL20.glUniform4f(u.size,0,0,0,0);GL20.glUniform1i(u.depthOn,0);GL20.glUniform1i(u.actorOn,0);
                bindEdges(p,null,OffscreenReflectionAccess.get());return;
            }
            GL20.glUniform4f(u.view,t.vp[0],t.vp[1],t.vp[2],t.vp[3]);GL20.glUniform4f(u.size,t.pad,t.top,t.w,t.h);
            GL20.glUniform1i(u.colour,COLOUR_UNIT);GL20.glUniform1i(u.depth,DEPTH_UNIT);GL20.glUniform1i(u.depthOn,1);
            GL20.glUniform1i(u.actorOn,t.actorsReady?1:0);
            int active=GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            bind(COLOUR_UNIT,t.colour);bind(DEPTH_UNIT,t.depth);
            bindEdges(p,t,OffscreenReflectionAccess.get());
            if(t.actorsReady){
                GL20.glUniform1i(u.actorColour,ACTOR_COLOUR_UNIT);GL20.glUniform1i(u.actorDepth,ACTOR_DEPTH_UNIT);
                bind(ACTOR_COLOUR_UNIT,t.actors.colour);bind(ACTOR_DEPTH_UNIT,t.actors.depth);
            }
            GL13.glActiveTexture(active);
        }catch(Throwable error){OffscreenReflectionState.fail(error);}
    }
    private record Uniforms(int clip,int pass,int origin,int view,int size,int colour,int depth,int depthOn,
                            int edgeMap,int edgeRect,int openingMap,int actorColour,int actorDepth,int actorOn){ }
    static void shadersChanged(){shaderGeneration++;TreeReflectionLighting.shadersChanged();}
    private static Uniforms uniforms(int p){long generation=shaderGeneration;if(cachedGeneration!=generation){PROGRAMS.clear();EXTRA.clear();cachedGeneration=generation;}return PROGRAMS.computeIfAbsent(p,id->new Uniforms(loc(id,OffscreenReflectionShaders.CLIP),loc(id,OffscreenReflectionShaders.PASS),loc(id,OffscreenReflectionShaders.ORIGIN),loc(id,OffscreenReflectionShaders.VIEW),loc(id,OffscreenReflectionShaders.SIZE),loc(id,OffscreenReflectionShaders.COLOUR),loc(id,OffscreenReflectionShaders.DEPTH),loc(id,OffscreenReflectionShaders.DEPTH_ON),
        loc(id,OffscreenReflectionShaders.EDGE_MAP),loc(id,OffscreenReflectionShaders.EDGE_RECT),loc(id,OffscreenReflectionShaders.OPENING_MAP),
        loc(id,OffscreenReflectionShaders.ACTOR_COLOUR),loc(id,OffscreenReflectionShaders.ACTOR_DEPTH),loc(id,OffscreenReflectionShaders.ACTOR_ON)));}
    private static final Map<Integer,Map<String,Integer>> EXTRA=new HashMap<>();
    private static int loc(int p,String n){return GL20.glGetUniformLocation(p,n);}
    private static int extra(int program,String name){return EXTRA.computeIfAbsent(program,p->new HashMap<>()).computeIfAbsent(name,k->loc(program,k));}
    private static final class ImageBinding {
        int name,level,layered,layer,access,format;
        void capture(int unit){name=GL30.glGetIntegeri(GL42.GL_IMAGE_BINDING_NAME,unit);level=GL30.glGetIntegeri(GL42.GL_IMAGE_BINDING_LEVEL,unit);layered=GL30.glGetIntegeri(GL42.GL_IMAGE_BINDING_LAYERED,unit);layer=GL30.glGetIntegeri(GL42.GL_IMAGE_BINDING_LAYER,unit);access=GL30.glGetIntegeri(GL42.GL_IMAGE_BINDING_ACCESS,unit);format=GL30.glGetIntegeri(GL42.GL_IMAGE_BINDING_FORMAT,unit);}
        void restore(int unit){GL42.glBindImageTexture(unit,name,level,layered!=0,layer,access,format);}
    }
    private static int bound(int unit){GL13.glActiveTexture(GL13.GL_TEXTURE0+unit);return GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);}private static void bind(int unit,int texture){GL13.glActiveTexture(GL13.GL_TEXTURE0+unit);GL11.glBindTexture(GL11.GL_TEXTURE_2D,texture);}
    private static int program(String fragment){int v=shader(GL20.GL_VERTEX_SHADER,"#version 150 compatibility\nvoid main(){gl_Position=gl_Vertex;}"),f=shader(GL20.GL_FRAGMENT_SHADER,fragment),p=GL20.glCreateProgram();try{GL20.glAttachShader(p,v);GL20.glAttachShader(p,f);GL20.glLinkProgram(p);if(GL20.glGetProgrami(p,GL20.GL_LINK_STATUS)==0)throw new IllegalStateException(GL20.glGetProgramInfoLog(p));return p;}finally{GL20.glDeleteShader(v);GL20.glDeleteShader(f);}}
    private static int shader(int kind,String text){int s=GL20.glCreateShader(kind);GL20.glShaderSource(s,text);GL20.glCompileShader(s);if(GL20.glGetShaderi(s,GL20.GL_COMPILE_STATUS)==0){String log=GL20.glGetShaderInfoLog(s);GL20.glDeleteShader(s);throw new IllegalStateException(log);}return s;}
    static void clear(){for(int i=0;i<TARGETS.length;i++){if(TARGETS[i]!=null)TARGETS[i].release();TARGETS[i]=null;MOVING_VIEWS.set(i,0);}current=null;frame=null;chunk=source=finished=false;PROGRAMS.clear();EXTRA.clear();TOUCHED.clear();if(resolveProgram!=0)GL20.glDeleteProgram(resolveProgram);if(actorResolveProgram!=0)GL20.glDeleteProgram(actorResolveProgram);resolveProgram=actorResolveProgram=0;}
}
