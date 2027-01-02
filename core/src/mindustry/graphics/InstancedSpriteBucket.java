package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.math.geom.*;
import arc.util.*;

import java.nio.*;
import java.util.*;

/**
 * Accumulates 2D quad instances for a single draw layer in a compact 44-byte native buffer
 * and flushes them in a single {@code glDrawArraysInstanced} call when OpenGL 3.3+ is available.
 */
public final class InstancedSpriteBucket{
    public static final int strideBytes = 44;
    private static final int strideInts = strideBytes / 4;
    private static final boolean littleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    private static final int WHITE_RGBA = 0xFFFFFFFF;
    private static final int CLEAR_MIX = littleEndian ? 0x00FFFFFF : 0xFFFFFF00;
    public static final int defaultInitialCapacity = 4096;
    public static final int maxInstances = 65536;

    private final int initialCap;
    private final int maxCap;
    private final boolean ordered;
    private @Nullable int[] staging;
    private @Nullable ByteBuffer buffer;
    private @Nullable IntBuffer intView;
    private boolean synced = true;
    private int capacity;
    private int count;
    private @Nullable Texture boundTexture;

    private @Nullable Texture[] runTextures;
    private @Nullable int[] runStarts;
    private @Nullable int[] runCounts;
    private int runNum = 0;

    private static final int RING_SIZE = 3;
    private final int[] vaos = {-1, -1, -1};
    private final int[] instanceVbos = {-1, -1, -1};
    private final int[] vboAllocatedBytes = {0, 0, 0};
    private int ringIndex = 0;

    public InstancedSpriteBucket(){
        this(defaultInitialCapacity, maxInstances, false);
    }

    public InstancedSpriteBucket(int initialCapacity, int maxCapacity){
        this(initialCapacity, maxCapacity, false);
    }

    public InstancedSpriteBucket(int initialCapacity, int maxCapacity, boolean ordered){
        this.ordered = ordered;
        this.initialCap = Math.max(16, initialCapacity);
        this.capacity = 0;
        this.maxCap = Math.max(this.initialCap, maxCapacity);
    }

    private void ensureAllocated(){
        if(staging != null) return;
        this.capacity = this.initialCap;
        this.staging = new int[this.capacity * strideInts];
        this.buffer = Buffers.newByteBuffer(this.capacity * strideBytes);
        this.buffer.order(ByteOrder.nativeOrder());
        this.intView = this.buffer.asIntBuffer();
        if(ordered){
            this.runTextures = new Texture[16];
            this.runStarts = new int[16];
            this.runCounts = new int[16];
        }
    }

    public boolean isAllocated(){
        return staging != null;
    }

    public int count(){
        return count;
    }

    public int capacity(){
        return capacity > 0 ? capacity : initialCap;
    }

    public boolean canAccept(Texture tex, int slots){
        if(ordered){
            return tex != null && count + slots <= maxCap;
        }
        return (boundTexture == null || boundTexture == tex) && count + slots <= maxCap;
    }

    public boolean isOrdered(){
        return ordered;
    }

    public int runCount(){
        return runNum;
    }

    public @Nullable Texture runTexture(int index){
        return runTextures != null && index >= 0 && index < runNum ? runTextures[index] : null;
    }

    public int runLength(int index){
        return runCounts != null && index >= 0 && index < runNum ? runCounts[index] : 0;
    }

    public ByteBuffer rawBuffer(){
        ensureAllocated();
        syncToNativeBuffer();
        return buffer;
    }

    private void syncToNativeBuffer(){
        if(synced || staging == null || intView == null) return;
        intView.clear();
        intView.put(staging, 0, count * strideInts);
        synced = true;
    }

    public void clear(){
        if(count == 0 && boundTexture == null && runNum == 0) return;
        count = 0;
        boundTexture = null;
        if(ordered && runTextures != null && runNum > 0){
            Arrays.fill(runTextures, 0, runNum, null);
        }
        runNum = 0;
        synced = true;
        if(buffer != null) buffer.clear();
    }

    public boolean tryAdd(TextureRegion region, float x, float y, float width, float height, float rotationDeg){
        return tryAddPacked(region, x, y, width, height, rotationDeg, WHITE_RGBA, CLEAR_MIX);
    }

    public boolean tryAddPackedRgba(TextureRegion region, float x, float y, float width, float height, float rotationDeg, int rgba){
        return tryAddPacked(region, x, y, width, height, rotationDeg, rgba, CLEAR_MIX);
    }

    public boolean tryAdd(TextureRegion region, float x, float y, float width, float height, float rotationDeg, Color color, @Nullable Color mixColor){
        int rgba = packRgba(color.r, color.g, color.b, color.a);
        int mixRgba = mixColor == null ? CLEAR_MIX : packRgba(mixColor.r, mixColor.g, mixColor.b, mixColor.a);
        return tryAddPacked(region, x, y, width, height, rotationDeg, rgba, mixRgba);
    }

    public boolean tryAdd(
        TextureRegion region,
        float x, float y, float width, float height, float rotationDeg,
        float r, float g, float b, float a,
        float mr, float mg, float mb, float ma
    ){
        int rgba = packRgba(r, g, b, a);
        int mixRgba = (ma <= 0f && mr >= 1f && mg >= 1f && mb >= 1f) ? CLEAR_MIX : packRgba(mr, mg, mb, ma);
        return tryAddPacked(region, x, y, width, height, rotationDeg, rgba, mixRgba);
    }

    private boolean tryAddPacked(
        TextureRegion region,
        float x, float y, float width, float height, float rotationDeg,
        int rgba, int mixRgba
    ){
        if(region == null || region.texture == null) return false;

        Texture tex = region.texture;
        if(boundTexture == null){
            boundTexture = tex;
        }else if(!ordered && boundTexture != tex){
            return false;
        }

        if(staging == null){
            ensureAllocated();
        }else if(count >= capacity){
            if(!grow()) return false;
        }

        int off = count * strideInts;
        int[] st = staging;
        st[off] = Float.floatToRawIntBits(x);
        st[off + 1] = Float.floatToRawIntBits(y);
        st[off + 2] = Float.floatToRawIntBits(width);
        st[off + 3] = Float.floatToRawIntBits(height);
        st[off + 4] = Float.floatToRawIntBits(region.u);
        st[off + 5] = Float.floatToRawIntBits(region.v);
        st[off + 6] = Float.floatToRawIntBits(region.u2);
        st[off + 7] = Float.floatToRawIntBits(region.v2);
        st[off + 8] = Float.floatToRawIntBits(rotationDeg * Mathf.degreesToRadians);
        st[off + 9] = rgba;
        st[off + 10] = mixRgba;

        if(ordered){
            if(runNum > 0 && runTextures[runNum - 1] == tex){
                runCounts[runNum - 1]++;
            }else{
                if(runNum >= runTextures.length){
                    int nextRuns = runTextures.length * 2;
                    runTextures = Arrays.copyOf(runTextures, nextRuns);
                    runStarts = Arrays.copyOf(runStarts, nextRuns);
                    runCounts = Arrays.copyOf(runCounts, nextRuns);
                }
                runTextures[runNum] = tex;
                runStarts[runNum] = count;
                runCounts[runNum] = 1;
                runNum++;
            }
        }

        count++;
        synced = false;
        return true;
    }

    private static int toByteInt(float v){
        int iv = (int)(v * 255f + 0.5f);
        return iv <= 0 ? 0 : (iv >= 255 ? 255 : iv);
    }

    public static int packRgba(float r, float g, float b, float a){
        int ri = toByteInt(r), gi = toByteInt(g), bi = toByteInt(b), ai = toByteInt(a);
        return littleEndian
            ? (ri | (gi << 8) | (bi << 16) | (ai << 24))
            : ((ri << 24) | (gi << 16) | (bi << 8) | ai);
    }

    private boolean grow(){
        if(capacity >= maxCap) return false;
        int nextCap = Math.min(maxCap, capacity * 2);
        staging = Arrays.copyOf(staging, nextCap * strideInts);
        ByteBuffer next = Buffers.newByteBuffer(nextCap * strideBytes);
        next.order(ByteOrder.nativeOrder());
        buffer = next;
        intView = next.asIntBuffer();
        capacity = nextCap;
        synced = false;
        return true;
    }

    /** Exact CPU equivalent of the vertex shader quad corner transform, for unit testing. */
    public static void computeCorner(float x, float y, float width, float height, float rotRad, float qx, float qy, Vec2 out){
        float lx = qx * width;
        float ly = qy * height;
        float c = Mathf.cos(rotRad), s = Mathf.sin(rotRad);
        out.set(x + lx * c - ly * s, y + lx * s + ly * c);
    }

    public int flush(
        Shader shader, int quadVbo, Mat projection,
        int locQuadPos, int locPosSize, int locUv, int locRot, int locColor, int locMixColor
    ){
        return flush(shader, quadVbo, projection, locQuadPos, locPosSize, locUv, locRot, locColor, locMixColor, Blending.normal);
    }

    public int flush(
        Shader shader, int quadVbo, Mat projection,
        int locQuadPos, int locPosSize, int locUv, int locRot, int locColor, int locMixColor,
        Blending blending
    ){
        if(count == 0 || boundTexture == null){
            clear();
            return 0;
        }

        Draw.flush();
        shader.bind();
        shader.setUniformMatrix4("u_projTrans", projection);
        Core.gl20.glEnable(Gl.blend);
        blending.apply();

        int calls = flushBound(quadVbo, locQuadPos, locPosSize, locUv, locRot, locColor, locMixColor);

        if(blending != Blending.normal){
            Blending.normal.apply();
        }
        return calls;
    }

    /**
     * Flushes this bucket assuming the caller has already flushed SpriteBatch, bound the instanced shader
     * + projection uniform, enabled blending, and applied the desired blend mode.
     */
    public int flushBound(
        int quadVbo,
        int locQuadPos, int locPosSize, int locUv, int locRot, int locColor, int locMixColor
    ){
        if(count == 0 || boundTexture == null){
            clear();
            return 0;
        }

        int slot = ringIndex;
        ringIndex = (ringIndex + 1) % RING_SIZE;

        if(vaos[slot] == -1){
            IntBuffer tmp = Buffers.newIntBuffer(1);
            Core.gl30.glGenVertexArrays(1, tmp);
            vaos[slot] = tmp.get(0);
            instanceVbos[slot] = Core.gl20.glGenBuffer();

            Core.gl30.glBindVertexArray(vaos[slot]);

            Core.gl20.glBindBuffer(Gl.arrayBuffer, quadVbo);
            Core.gl20.glEnableVertexAttribArray(locQuadPos);
            Core.gl20.glVertexAttribPointer(locQuadPos, 2, Gl.floatV, false, 8, 0);
            Core.gl30.glVertexAttribDivisor(locQuadPos, 0);

            Core.gl20.glBindBuffer(Gl.arrayBuffer, instanceVbos[slot]);
            Core.gl20.glEnableVertexAttribArray(locPosSize);
            Core.gl20.glVertexAttribPointer(locPosSize, 4, Gl.floatV, false, strideBytes, 0);
            Core.gl30.glVertexAttribDivisor(locPosSize, 1);

            Core.gl20.glEnableVertexAttribArray(locUv);
            Core.gl20.glVertexAttribPointer(locUv, 4, Gl.floatV, false, strideBytes, 16);
            Core.gl30.glVertexAttribDivisor(locUv, 1);

            Core.gl20.glEnableVertexAttribArray(locRot);
            Core.gl20.glVertexAttribPointer(locRot, 1, Gl.floatV, false, strideBytes, 32);
            Core.gl30.glVertexAttribDivisor(locRot, 1);

            Core.gl20.glEnableVertexAttribArray(locColor);
            Core.gl20.glVertexAttribPointer(locColor, 4, Gl.unsignedByte, true, strideBytes, 36);
            Core.gl30.glVertexAttribDivisor(locColor, 1);

            Core.gl20.glEnableVertexAttribArray(locMixColor);
            Core.gl20.glVertexAttribPointer(locMixColor, 4, Gl.unsignedByte, true, strideBytes, 40);
            Core.gl30.glVertexAttribDivisor(locMixColor, 1);

            Core.gl30.glBindVertexArray(0);
            Core.gl20.glBindBuffer(Gl.arrayBuffer, 0);
        }

        Core.gl30.glBindVertexArray(vaos[slot]);
        Core.gl20.glBindBuffer(Gl.arrayBuffer, instanceVbos[slot]);

        syncToNativeBuffer();
        int uploadBytes = count * strideBytes;
        buffer.position(0);
        buffer.limit(uploadBytes);
        int allocBytes = capacity * strideBytes;
        if(allocBytes > vboAllocatedBytes[slot]){
            vboAllocatedBytes[slot] = allocBytes;
        }
        // Explicitly orphan the VBO store before uploading so drivers with deep command queues
        // at high FPS never stall waiting on an in-flight ring slot.
        Core.gl20.glBufferData(Gl.arrayBuffer, vboAllocatedBytes[slot], null, Gl.streamDraw);
        Core.gl20.glBufferSubData(Gl.arrayBuffer, 0, uploadBytes, buffer);

        int drawCalls = 0;
        if(ordered && runNum > 0){
            boolean shiftedOffsets = runNum > 1 || runStarts[0] != 0;
            for(int r = 0; r < runNum; r++){
                runTextures[r].bind(0);
                if(shiftedOffsets){
                    int base = runStarts[r] * strideBytes;
                    Core.gl20.glVertexAttribPointer(locPosSize, 4, Gl.floatV, false, strideBytes, base);
                    Core.gl20.glVertexAttribPointer(locUv, 4, Gl.floatV, false, strideBytes, base + 16);
                    Core.gl20.glVertexAttribPointer(locRot, 1, Gl.floatV, false, strideBytes, base + 32);
                    Core.gl20.glVertexAttribPointer(locColor, 4, Gl.unsignedByte, true, strideBytes, base + 36);
                    Core.gl20.glVertexAttribPointer(locMixColor, 4, Gl.unsignedByte, true, strideBytes, base + 40);
                }
                Core.gl30.glDrawArraysInstanced(Gl.triangleStrip, 0, 4, runCounts[r]);
                drawCalls++;
            }
            if(shiftedOffsets){
                Core.gl20.glVertexAttribPointer(locPosSize, 4, Gl.floatV, false, strideBytes, 0);
                Core.gl20.glVertexAttribPointer(locUv, 4, Gl.floatV, false, strideBytes, 16);
                Core.gl20.glVertexAttribPointer(locRot, 1, Gl.floatV, false, strideBytes, 32);
                Core.gl20.glVertexAttribPointer(locColor, 4, Gl.unsignedByte, true, strideBytes, 36);
                Core.gl20.glVertexAttribPointer(locMixColor, 4, Gl.unsignedByte, true, strideBytes, 40);
            }
        }else{
            boundTexture.bind(0);
            Core.gl30.glDrawArraysInstanced(Gl.triangleStrip, 0, 4, count);
            drawCalls = 1;
        }

        Core.gl30.glBindVertexArray(0);
        Core.gl20.glBindBuffer(Gl.arrayBuffer, 0);

        clear();
        return drawCalls;
    }

    public void dispose(){
        for(int i = 0; i < RING_SIZE; i++){
            if(vaos[i] != -1 && Core.gl30 != null){
                IntBuffer tmp = Buffers.newIntBuffer(1);
                tmp.put(0, vaos[i]);
                Core.gl30.glDeleteVertexArrays(1, tmp);
                vaos[i] = -1;
            }
            if(instanceVbos[i] != -1 && Core.gl20 != null){
                Core.gl20.glDeleteBuffer(instanceVbos[i]);
                instanceVbos[i] = -1;
            }
            vboAllocatedBytes[i] = 0;
        }
        ringIndex = 0;
        boundTexture = null;
        if(ordered && runTextures != null && runNum > 0){
            Arrays.fill(runTextures, 0, runNum, null);
        }
        runNum = 0;
        count = 0;
    }
}
