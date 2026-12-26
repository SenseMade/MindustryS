package mindustry.graphics;

import arc.graphics.*;
import arc.graphics.g2d.*;
import mindustry.async.*;

/**
 * {@link SpriteBatch} extension that records whether any draw submission occurred in the
 * {@link Layer#shields} or {@link Layer#buildBeam} bands during the current frame, allowing
 * {@link mindustry.core.Renderer} to skip full-screen {@code effectBuffer} FBO blits when unused.
 */
public class TrackedSpriteBatch extends SpriteBatch{
    public static final int maxBatchSprites = 8191;

    private final float[] staging;
    public boolean hasShieldDraw;
    public boolean hasBuildBeamDraw;
    public boolean hasBlockBuildDraw;
    public int spriteDraws;
    public int runnableDraws;

    public TrackedSpriteBatch(){
        this(maxBatchSprites);
    }

    public TrackedSpriteBatch(int size){
        super(size);
        this.staging = buffer != null ? new float[buffer.capacity()] : new float[0];
    }

    public void resetLayerTracking(){
        hasShieldDraw = false;
        hasBuildBeamDraw = false;
        hasBlockBuildDraw = false;
        spriteDraws = 0;
        runnableDraws = 0;
    }

    public boolean isDefaultShaderAndBlending(){
        return customShader == null && blending == Blending.normal;
    }

    public boolean isDefaultColorAndMix(){
        return colorPacked == Color.whiteFloatBits && mixColorPacked == Color.clearFloatBits;
    }

    public static boolean isShieldLayer(float z){
        return z >= Layer.shields - 0.5f && z <= Layer.shields + 0.5f;
    }

    public static boolean isBuildBeamLayer(float z){
        return z >= Layer.buildBeam - 0.5f && z <= Layer.buildBeam + 0.5f;
    }

    /** Matches exact {@link Layer#blockBuilding} draws while excluding {@code Draw.drawRange}'s ±0.001 wrapper runnables. */
    public static boolean isBlockBuildLayer(float z){
        return Math.abs(z - Layer.blockBuilding) < 0.0005f;
    }

    private void trackLayer(){
        if(isShieldLayer(z)){
            hasShieldDraw = true;
        }else if(isBuildBeamLayer(z)){
            hasBuildBeamDraw = true;
        }else if(isBlockBuildLayer(z)){
            hasBlockBuildDraw = true;
        }
    }

    @Override
    protected void draw(Texture texture, float[] spriteVertices, int offset, int count){
        trackLayer();
        if(MultiCoreConfig.profileRender && !flushing) spriteDraws++;
        super.draw(texture, spriteVertices, offset, count);
    }

    @Override
    protected void draw(TextureRegion region, float x, float y, float originX, float originY, float width, float height, float rotation){
        trackLayer();
        if(MultiCoreConfig.profileRender && !flushing) spriteDraws++;
        super.draw(region, x, y, originX, originY, width, height, rotation);
    }

    @Override
    protected void draw(Runnable request){
        trackLayer();
        if(MultiCoreConfig.profileRender) runnableDraws++;
        super.draw(request);
    }

    @Override
    protected void drawSuper(Texture texture, float[] spriteVertices, int offset, int count){
        int capacity = staging.length;
        int remaining = capacity;
        if(texture != lastTexture){
            switchTexture(texture);
        }else{
            remaining -= idx;
            if(remaining == 0){
                flush();
                remaining = capacity;
            }
        }
        int copyCount = Math.min(remaining, count);
        System.arraycopy(spriteVertices, offset, staging, idx, copyCount);
        idx += copyCount;
        count -= copyCount;
        while(count > 0){
            offset += copyCount;
            flush();
            copyCount = Math.min(capacity, count);
            System.arraycopy(spriteVertices, offset, staging, 0, copyCount);
            idx += copyCount;
            count -= copyCount;
        }
    }

    @Override
    protected void drawSuper(TextureRegion region, float x, float y, float originX, float originY, float width, float height, float rotation){
        Texture texture = region.texture;
        if(texture != lastTexture){
            switchTexture(texture);
        }else if(idx == staging.length){
            flush();
        }
        constructVertices(staging, idx, region, x, y, originX, originY, width, height, rotation);
        idx += SPRITE_SIZE;
    }

    @Override
    protected void flush(){
        if(!flushing){
            flushing = true;
            try{
                flushRequests();
            }finally{
                flushing = false;
            }
            if(idx == 0) return;
            buffer.position(0);
            buffer.limit(staging.length);
            buffer.put(staging, 0, idx);
            super.flush();
            return;
        }
        if(idx == 0) return;
        buffer.position(0);
        buffer.limit(staging.length);
        buffer.put(staging, 0, idx);
        super.flush();
    }
}
