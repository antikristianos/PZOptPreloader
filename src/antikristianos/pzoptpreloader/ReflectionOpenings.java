package antikristianos.pzoptpreloader;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL45;
import zombie.core.textures.Texture;

/** Opaque pixels on a one-tile door or window plane, cached independently of camera alpha. */
final class ReflectionOpenings {
    static final int COLUMNS=32,ROWS=64,EDGES=4,TEXELS=EDGES*ROWS;
    private static final int OPAQUE_ALPHA=250;
    private static final Map<Texture,int[][]> PROFILES=new WeakHashMap<>();
    private static ByteBuffer rgba;

    record Opening(int tile,int edge,Texture texture){ }

    private ReflectionOpenings(){ }

    static Map<Integer,int[]> bake(List<Opening> openings){
        if(openings.isEmpty())return Map.of();
        Map<Integer,int[]> tiles=new HashMap<>();
        for(var opening:openings){
            int[] mask=profile(opening.texture(),(opening.edge()&1)!=0);
            if(mask==null)continue;
            int[] tile=tiles.computeIfAbsent(opening.tile(),ignored->new int[TEXELS]);
            int start=opening.edge()*ROWS;
            for(int i=0;i<ROWS;i++)tile[start+i]|=mask[i];
        }
        return tiles;
    }

    static int[] profile(Texture texture,boolean north){
        if(texture==null||!texture.isReady()||texture.getWidthOrig()<=0||texture.getHeightOrig()<=0)return null;
        int id=texture.getID();
        if(id<=0)return null;
        int side=north?1:0;
        int[][] profiles=PROFILES.computeIfAbsent(texture,ignored->new int[2][]);
        if(profiles[side]!=null)return profiles[side];
        int w=texture.getWidth(),h=texture.getHeight();
        if(w<=0||h<=0)return null;
        int bytes=Math.multiplyExact(Math.multiplyExact(w,h),4);
        if(rgba==null||rgba.capacity()<bytes)rgba=BufferUtils.createByteBuffer(bytes);
        rgba.clear().limit(bytes);
        int pack=GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        try{
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,0);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT,1);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH,0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS,0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS,0);
            int x=Math.round(texture.getXStart()*texture.getWidthHW());
            int y=Math.round(texture.getYStart()*texture.getHeightHW());
            GL45.glGetTextureSubImage(id,0,x,y,0,w,h,1,GL11.GL_RGBA,GL11.GL_UNSIGNED_BYTE,rgba);
        }finally{
            GL11.glPopClientAttrib();
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER,pack);
        }
        return profiles[side]=sample(rgba,w,h,texture.getWidthOrig(),texture.getHeightOrig(),
            texture.getOffsetX(),texture.getOffsetY(),north);
    }

    static int[] sample(ByteBuffer rgba,int width,int height,int originalWidth,int originalHeight,
                        float trimX,float trimY,boolean north){
        int[] rows=new int[ROWS];
        // Native tile edge projection: from the centre of the tile image to a front corner.
        float tile=originalWidth*.5f,base=originalHeight*.75f;
        float halfWidth=tile/(2*COLUMNS),halfHeight=tile*3/(2*ROWS)+halfWidth*.5f;
        for(int column=0;column<COLUMNS;column++){
            float along=(column+.5f)/COLUMNS;
            float screenX=tile+(north?along:-along)*tile-trimX;
            int left=Math.max(0,(int)Math.floor(screenX-halfWidth));
            int right=Math.min(width,(int)Math.ceil(screenX+halfWidth));
            for(int row=0;row<ROWS;row++){
                float z=(row+.5f)/ROWS;
                float screenY=base+along*tile*.5f-z*tile*3-trimY;
                int top=Math.max(0,(int)Math.floor(screenY-halfHeight));
                int bottom=Math.min(height,(int)Math.ceil(screenY+halfHeight));
                if(opaque(rgba,width,left,right,top,bottom))rows[row]|=1<<column;
            }
        }
        return rows;
    }

    private static boolean opaque(ByteBuffer rgba,int width,int left,int right,int top,int bottom){
        for(int y=top;y<bottom;y++)for(int x=left;x<right;x++)
            if((rgba.get(4*(y*width+x)+3)&255)>=OPAQUE_ALPHA)return true;
        return false;
    }
}
