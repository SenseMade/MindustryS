package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.util.*;
import mindustry.*;
import mindustry.async.*;

import java.nio.*;

/**
 * Coordinates hardware-instanced GPU quad batches across high-volume world layers
 * (conveyor belts/slices/items, ducts, conduits, stack conveyors, turret parts, unit shadows,
 * and basic bullets) on OpenGL 3.3+ devices, transparently falling back to standard
 * {@link Draw#rect} calls on incompatible backends or mods.
 */
public final class InstancedRenderer implements Disposable{
    public static final int UNIT_GROUND = 0, UNIT_LEG = 1, UNIT_FLYING_LOW = 2, UNIT_FLYING = 3;

    public static int unitBandForZ(float z){
        if(z >= Layer.groundUnit - 0.001f && z <= Layer.groundUnit + 0.015f) return UNIT_GROUND;
        if(z >= Layer.legUnit - 0.001f && z <= Layer.legUnit + 0.015f) return UNIT_LEG;
        if(z >= Layer.flyingUnitLow - 0.001f && z <= Layer.flyingUnitLow + 0.015f) return UNIT_FLYING_LOW;
        if(z >= Layer.flyingUnit - 0.001f && z <= Layer.flyingUnit + 0.015f) return UNIT_FLYING;
        return -1;
    }

    public static float unitEngineZ(int band){
        return switch(band){
            case UNIT_GROUND -> Layer.groundUnit - 0.006f;
            case UNIT_LEG -> Layer.legUnit - 0.006f;
            case UNIT_FLYING_LOW -> Layer.flyingUnitLow - 0.006f;
            case UNIT_FLYING -> Layer.flyingUnit - 0.006f;
            default -> Layer.flyingUnit - 0.006f;
        };
    }

    private final class UnitLayerBand{
        final LayerBucket outlines, bodies, cells, weaponOutlines, weapons, weaponCells;

        UnitLayerBand(float baseLayer, int capacity){
            outlines = new LayerBucket(baseLayer - 0.008f, capacity);
            bodies = new LayerBucket(baseLayer - 0.005f, capacity);
            cells = new LayerBucket(baseLayer - 0.004f, capacity);
            weaponOutlines = new LayerBucket(baseLayer - 0.003f, capacity);
            weapons = new LayerBucket(baseLayer - 0.002f, capacity);
            weaponCells = new LayerBucket(baseLayer - 0.001f, capacity);
        }
    }

    private static final int MAX_EXTRA_PAGES = 15;

    /**
     * Groups contiguous {@link LayerBucket}s that have no intervening SpriteBatch z-layers so they flush
     * under a single {@code Draw.flush()} + {@code shader.bind()} + {@code u_projTrans} upload.
     */
    private final class FlushGroup{
        final float layer;
        final LayerBucket[] buckets;
        final Runnable flusher;
        boolean activeThisFrame = false;

        FlushGroup(LayerBucket... buckets){
            this.layer = buckets[0].layer;
            this.buckets = buckets;
            for(LayerBucket b : buckets){
                b.group = this;
            }
            this.flusher = () -> flushGroup(this);
        }
    }

    private final class LayerBucket{
        final float layer;
        final Blending blending;
        final boolean ordered;
        final InstancedSpriteBucket primary;
        final int secondaryInitialCapacity;
        @Nullable InstancedSpriteBucket[] extras;
        final Runnable flusher;
        @Nullable FlushGroup group;
        boolean activeThisFrame = false;

        LayerBucket(float layer, int initialCapacity){
            this(layer, initialCapacity, Blending.normal, false);
        }

        LayerBucket(float layer, int initialCapacity, boolean ordered){
            this(layer, initialCapacity, Blending.normal, ordered);
        }

        LayerBucket(float layer, int initialCapacity, Blending blending){
            this(layer, initialCapacity, blending, false);
        }

        LayerBucket(float layer, int initialCapacity, Blending blending, boolean ordered){
            this.layer = layer;
            this.blending = blending;
            this.ordered = ordered;
            this.primary = new InstancedSpriteBucket(initialCapacity, InstancedSpriteBucket.maxInstances, ordered);
            this.secondaryInitialCapacity = Math.max(256, initialCapacity / 4);
            this.flusher = () -> {
                flushBucket(this.primary, this.blending);
                if(this.extras != null){
                    for(int i = 0; i < this.extras.length; i++){
                        if(this.extras[i] != null){
                            flushBucket(this.extras[i], this.blending);
                        }
                    }
                }
            };
        }

        void clear(){
            primary.clear();
            if(extras != null){
                for(int i = 0; i < extras.length; i++){
                    if(extras[i] != null) extras[i].clear();
                }
            }
        }

        void dispose(){
            primary.dispose();
            if(extras != null){
                for(int i = 0; i < extras.length; i++){
                    if(extras[i] != null) extras[i].dispose();
                }
            }
        }

        int count(){
            int total = primary.count();
            if(extras != null){
                for(int i = 0; i < extras.length; i++){
                    if(extras[i] != null) total += extras[i].count();
                }
            }
            return total;
        }

        void markActive(){
            if(!activeThisFrame){
                activeThisFrame = true;
                activeBuckets[activeBucketCount++] = this;
                if(group != null && !group.activeThisFrame){
                    group.activeThisFrame = true;
                    activeGroups[activeGroupCount++] = group;
                }
            }
        }

        boolean tryAdd(TextureRegion region, float x, float y, float width, float height, float rotationDeg){
            if(primary.tryAdd(region, x, y, width, height, rotationDeg)){
                markActive();
                return true;
            }
            if(ordered || region == null || region.texture == null) return false;
            if(extras == null) extras = new InstancedSpriteBucket[MAX_EXTRA_PAGES];
            for(int i = 0; i < extras.length; i++){
                if(extras[i] == null){
                    extras[i] = new InstancedSpriteBucket(secondaryInitialCapacity, InstancedSpriteBucket.maxInstances);
                }
                if(extras[i].tryAdd(region, x, y, width, height, rotationDeg)){
                    markActive();
                    return true;
                }
            }
            return false;
        }

        boolean tryAdd(TextureRegion region, float x, float y, float width, float height, float rotationDeg, Color color, @Nullable Color mixColor){
            if(primary.tryAdd(region, x, y, width, height, rotationDeg, color, mixColor)){
                markActive();
                return true;
            }
            if(ordered || region == null || region.texture == null) return false;
            if(extras == null) extras = new InstancedSpriteBucket[MAX_EXTRA_PAGES];
            for(int i = 0; i < extras.length; i++){
                if(extras[i] == null){
                    extras[i] = new InstancedSpriteBucket(secondaryInitialCapacity, InstancedSpriteBucket.maxInstances);
                }
                if(extras[i].tryAdd(region, x, y, width, height, rotationDeg, color, mixColor)){
                    markActive();
                    return true;
                }
            }
            return false;
        }

        boolean tryAdd(
            TextureRegion region,
            float x, float y, float width, float height, float rotationDeg,
            float r, float g, float b, float a,
            float mr, float mg, float mb, float ma
        ){
            if(primary.tryAdd(region, x, y, width, height, rotationDeg, r, g, b, a, mr, mg, mb, ma)){
                markActive();
                return true;
            }
            if(ordered || region == null || region.texture == null) return false;
            if(extras == null) extras = new InstancedSpriteBucket[MAX_EXTRA_PAGES];
            for(int i = 0; i < extras.length; i++){
                if(extras[i] == null){
                    extras[i] = new InstancedSpriteBucket(secondaryInitialCapacity, InstancedSpriteBucket.maxInstances);
                }
                if(extras[i].tryAdd(region, x, y, width, height, rotationDeg, r, g, b, a, mr, mg, mb, ma)){
                    markActive();
                    return true;
                }
            }
            return false;
        }

        @Nullable InstancedSpriteBucket targetBucket(Texture tex, int slots){
            if(tex == null) return null;
            if(primary.canAccept(tex, slots)){
                markActive();
                return primary;
            }
            if(ordered) return null;
            if(extras == null) extras = new InstancedSpriteBucket[MAX_EXTRA_PAGES];
            for(int i = 0; i < extras.length; i++){
                if(extras[i] == null){
                    extras[i] = new InstancedSpriteBucket(secondaryInitialCapacity, InstancedSpriteBucket.maxInstances);
                }
                if(extras[i].canAccept(tex, slots)){
                    markActive();
                    return extras[i];
                }
            }
            return null;
        }
    }

    // Declared in strict ascending Draw.z() order.
    private final LayerBucket blockUnder = new LayerBucket(Layer.blockUnder, 2048);
    private final LayerBucket conduitUnderTops = new LayerBucket(Layer.blockUnder + 0.001f, 1024);
    private final LayerBucket ductItems = new LayerBucket(Layer.blockUnder + 0.1f, 2048);
    private final LayerBucket ductTops = new LayerBucket(Layer.blockUnder + 0.2f, 2048);
    private final LayerBucket conveyorBelts = new LayerBucket(Layer.block - 0.2f, 4096);
    private final LayerBucket stackConveyorBases = new LayerBucket(Layer.block - 0.105f, 1024);
    private final LayerBucket conveyorItems = new LayerBucket(Layer.block - 0.1f, 4096);
    private final LayerBucket blockBases = new LayerBucket(Layer.block - 0.0005f, 2048, true);
    private final LayerBucket blockBaseAdditive = new LayerBucket(Layer.block - 0.0003f, 512, Blending.additive);
    private final LayerBucket conduitTops = new LayerBucket(Layer.block + 0.001f, 2048);
    private final LayerBucket blockOverlays = new LayerBucket(Layer.block + 0.005f, 2048, true);
    private final LayerBucket blockCracks = new LayerBucket(Layer.blockCracks, 1024);
    private final LayerBucket blockAfterCracksAdditive = new LayerBucket(Layer.blockAfterCracks + 0.002f, 1024, Blending.additive);
    private final LayerBucket blockAfterCracks = new LayerBucket(Layer.blockAfterCracks + 0.005f, 2048, true);
    private final LayerBucket blockAdditive = new LayerBucket(Layer.blockAdditive, 2048, Blending.additive);
    private final LayerBucket surgeStackBases = new LayerBucket(Layer.blockAdditive + 0.01f, 1024);
    private final LayerBucket surgeStackItems = new LayerBucket(Layer.blockAdditive + 0.015f, 1024);
    private final LayerBucket blockOver = new LayerBucket(Layer.blockOver, 1024, true);
    private final LayerBucket blockOverTop = new LayerBucket(Layer.blockOver + 0.1f, 1024);
    private final LayerBucket turretShadows = new LayerBucket(Layer.turret - 0.5f, 2048);
    private final LayerBucket turretOutlines = new LayerBucket(Layer.turret - 0.01f, 1024);
    private final LayerBucket turretPartsUnder = new LayerBucket(Layer.turret - 0.006f, 2048, true);
    private final LayerBucket turretBodies = new LayerBucket(Layer.turret - 0.005f, 2048);
    private final LayerBucket turretLiquids = new LayerBucket(Layer.turret - 0.003f, 1024);
    private final LayerBucket turretTops = new LayerBucket(Layer.turret - 0.001f, 1024);
    private final LayerBucket turretPartsOver = new LayerBucket(Layer.turret - 0.0005f, 2048, true);
    private final LayerBucket groundUnitShadows = new LayerBucket(Layer.groundUnit - 1f, 1024);
    private final LayerBucket groundUnitSoftShadows = new LayerBucket(Layer.groundUnit - 0.01f, 1024);
    private final UnitLayerBand groundBand = new UnitLayerBand(Layer.groundUnit, 1024);
    private final LayerBucket directionBridges = new LayerBucket(Layer.power - 1f, 2048, true);
    private final LayerBucket itemBridges = new LayerBucket(Layer.power - 0.01f, 2048, true);
    private final LayerBucket powerLasers = new LayerBucket(Layer.power, 2048);
    private final LayerBucket blockStatus = new LayerBucket(Layer.power + 1f, 2048);
    private final LayerBucket legUnitSoftShadows = new LayerBucket(Layer.legUnit - 0.01f, 1024);
    private final UnitLayerBand legBand = new UnitLayerBand(Layer.legUnit, 1024);
    private final LayerBucket flyingUnitShadows = new LayerBucket(Layer.darkness, 1024);
    private final LayerBucket flyingLowSoftShadows = new LayerBucket(Layer.flyingUnitLow - 0.01f, 1024);
    private final UnitLayerBand flyingLowBand = new UnitLayerBand(Layer.flyingUnitLow, 1024);
    private final LayerBucket flyingUnitSoftShadows = new LayerBucket(Layer.bullet - 1f, 1024);
    private final LayerBucket bulletBack = new LayerBucket(Layer.bullet - 0.005f, 4096);
    private final LayerBucket bulletFront = new LayerBucket(Layer.bullet - 0.001f, 4096);
    private final UnitLayerBand flyingBand = new UnitLayerBand(Layer.flyingUnit, 1024);

    private final UnitLayerBand[] unitBands = {groundBand, legBand, flyingLowBand, flyingBand};

    private final LayerBucket[] allBuckets = {
        blockUnder,
        conduitUnderTops,
        ductItems,
        ductTops,
        conveyorBelts,
        stackConveyorBases,
        conveyorItems,
        blockBases,
        blockBaseAdditive,
        conduitTops,
        blockOverlays,
        blockCracks,
        blockAfterCracksAdditive,
        blockAfterCracks,
        blockAdditive,
        surgeStackBases,
        surgeStackItems,
        blockOver,
        blockOverTop,
        turretShadows,
        turretOutlines,
        turretPartsUnder,
        turretBodies,
        turretLiquids,
        turretTops,
        turretPartsOver,
        groundUnitShadows,
        groundUnitSoftShadows,
        groundBand.outlines,
        groundBand.bodies,
        groundBand.cells,
        groundBand.weaponOutlines,
        groundBand.weapons,
        groundBand.weaponCells,
        directionBridges,
        itemBridges,
        powerLasers,
        blockStatus,
        legUnitSoftShadows,
        legBand.outlines,
        legBand.bodies,
        legBand.cells,
        legBand.weaponOutlines,
        legBand.weapons,
        legBand.weaponCells,
        flyingUnitShadows,
        flyingLowSoftShadows,
        flyingLowBand.outlines,
        flyingLowBand.bodies,
        flyingLowBand.cells,
        flyingLowBand.weaponOutlines,
        flyingLowBand.weapons,
        flyingLowBand.weaponCells,
        flyingUnitSoftShadows,
        bulletBack,
        bulletFront,
        flyingBand.outlines,
        flyingBand.bodies,
        flyingBand.cells,
        flyingBand.weaponOutlines,
        flyingBand.weapons,
        flyingBand.weaponCells
    };

    private final LayerBucket[] activeBuckets = new LayerBucket[allBuckets.length];
    private int activeBucketCount = 0;

    // Contiguous z-layer groups guaranteed to have zero intervening SpriteBatch layers
    private final FlushGroup[] coalescedGroups = {
        new FlushGroup(blockBases, blockBaseAdditive),
        new FlushGroup(blockAfterCracksAdditive, blockAfterCracks),
        new FlushGroup(turretOutlines, turretPartsUnder, turretBodies, turretLiquids, turretTops, turretPartsOver),
        new FlushGroup(groundBand.bodies, groundBand.cells, groundBand.weaponOutlines, groundBand.weapons, groundBand.weaponCells),
        new FlushGroup(legBand.bodies, legBand.cells, legBand.weaponOutlines, legBand.weapons, legBand.weaponCells),
        new FlushGroup(flyingLowBand.bodies, flyingLowBand.cells, flyingLowBand.weaponOutlines, flyingLowBand.weapons, flyingLowBand.weaponCells),
        new FlushGroup(bulletBack, bulletFront),
        new FlushGroup(flyingBand.bodies, flyingBand.cells, flyingBand.weaponOutlines, flyingBand.weapons, flyingBand.weaponCells)
    };
    private final FlushGroup[] activeGroups = new FlushGroup[coalescedGroups.length];
    private int activeGroupCount = 0;

    private boolean checkedAvailability = false;
    private boolean available = false;
    private boolean inWorldDraw = false;
    private int suppressDepth = 0;
    private @Nullable TextureRegion teamBorderRegion;
    private @Nullable TextureRegion circleShadowRegion;

    private int frameInstances = 0, frameDrawCalls = 0;
    private int lastFrameInstances = 0, lastFrameDrawCalls = 0;

    private @Nullable Shader shader;
    private int quadVbo = -1;
    private int locQuadPos, locPosSize, locUv, locRot, locColor, locMixColor;

    public boolean isAvailable(){
        if(!checkedAvailability){
            checkedAvailability = true;
            available = !Vars.headless
                && Core.gl30 != null
                && Core.gl20 != null
                && Core.graphics != null
                && Core.graphics.getGLVersion().atLeast(3, 3)
                && initGpuResources();
        }
        return available;
    }

    public boolean isActive(){
        return inWorldDraw && suppressDepth == 0 && Core.batch instanceof TrackedSpriteBatch tsb && tsb.isDefaultShaderAndBlending();
    }

    /** Returns true when an immediate off-layer instanced flush (e.g. LightRenderer FBO pass) is supported. */
    public boolean canFlushImmediate(){
        return MultiCoreConfig.gpuInstancing && suppressDepth == 0 && isAvailable() && shader != null && quadVbo != -1;
    }

    /**
     * Immediately flushes a caller-owned bucket using the current projection matrix and active GL blend state
     * (preserving custom blend equations such as {@code LightRenderer}'s {@code GL_MAX} alpha pass).
     */
    public int flushImmediateBucket(InstancedSpriteBucket bucket){
        if(bucket == null) return 0;
        int n = bucket.count();
        if(n == 0 || !canFlushImmediate()){
            bucket.clear();
            return 0;
        }
        Draw.flush();
        shader.bind();
        shader.setUniformMatrix4("u_projTrans", Draw.proj());
        Core.gl20.glEnable(Gl.blend);
        int calls;
        if(MultiCoreConfig.profileRender){
            long t0 = System.nanoTime();
            calls = bucket.flushBound(quadVbo, locQuadPos, locPosSize, locUv, locRot, locColor, locMixColor);
            RenderProfiler.add(RenderProfiler.S_INST, System.nanoTime() - t0);
        }else{
            calls = bucket.flushBound(quadVbo, locQuadPos, locPosSize, locUv, locRot, locColor, locMixColor);
        }
        frameInstances += n;
        frameDrawCalls += calls;
        return calls;
    }

    public boolean isBlockLayerActive(float expectedZ){
        return inWorldDraw
            && suppressDepth == 0
            && Core.batch instanceof TrackedSpriteBatch tsb
            && tsb.isDefaultShaderAndBlending()
            && tsb.isDefaultColorAndMix()
            && Draw.xscl == 1f
            && Draw.yscl == 1f
            && Math.abs(Draw.z() - expectedZ) < 0.0001f;
    }

    public boolean canAcceptBlockBase(int slots){
        return slots >= 0 && blockBases.primary.count() + slots <= InstancedSpriteBucket.maxInstances;
    }

    public boolean canAcceptBlockOverlays(int slots){
        return slots >= 0 && blockOverlays.primary.count() + slots <= InstancedSpriteBucket.maxInstances;
    }

    public boolean canAcceptBlockBaseAdditive(int slots){
        return slots >= 0 && blockBaseAdditive.primary.count() + slots <= InstancedSpriteBucket.maxInstances;
    }

    public boolean canAcceptBlockAfterCracksAdditive(int slots){
        return slots >= 0 && blockAfterCracksAdditive.primary.count() + slots <= InstancedSpriteBucket.maxInstances;
    }

    public boolean canAcceptBlockAfterCracks(int slots){
        return slots >= 0 && blockAfterCracks.primary.count() + slots <= InstancedSpriteBucket.maxInstances;
    }

    public boolean canAcceptBlockAdditive(int slots){
        return slots >= 0 && blockAdditive.primary.count() + slots <= InstancedSpriteBucket.maxInstances;
    }

    public boolean canAcceptBlockOverTop(int slots){
        return slots >= 0 && blockOverTop.primary.count() + slots <= InstancedSpriteBucket.maxInstances;
    }

    public int blockBaseCount(){
        return blockBases.count();
    }

    public int blockAfterCracksCount(){
        return blockAfterCracks.count();
    }

    public void pushSuppress(){
        suppressDepth++;
    }

    public void popSuppress(){
        if(suppressDepth > 0) suppressDepth--;
    }

    public void beginFrame(){
        lastFrameInstances = frameInstances;
        lastFrameDrawCalls = frameDrawCalls;
        frameInstances = 0;
        frameDrawCalls = 0;
        suppressDepth = 0;
        for(int i = 0; i < activeBucketCount; i++){
            LayerBucket lb = activeBuckets[i];
            lb.clear();
            lb.activeThisFrame = false;
            activeBuckets[i] = null;
        }
        activeBucketCount = 0;
        for(int i = 0; i < activeGroupCount; i++){
            activeGroups[i].activeThisFrame = false;
            activeGroups[i] = null;
        }
        activeGroupCount = 0;

        inWorldDraw = MultiCoreConfig.useGpuInstancing() && isAvailable() && Core.batch instanceof TrackedSpriteBatch;
    }

    public void endFrame(){
        if(inWorldDraw){
            for(int i = 0; i < activeGroupCount; i++){
                FlushGroup fg = activeGroups[i];
                Draw.draw(fg.layer, fg.flusher);
            }
            for(int i = 0; i < activeBucketCount; i++){
                LayerBucket lb = activeBuckets[i];
                if(lb.group == null && lb.count() > 0){
                    Draw.draw(lb.layer, lb.flusher);
                }
            }
        }
        inWorldDraw = false;
        suppressDepth = 0;
    }

    public int lastFrameInstances(){
        return lastFrameInstances;
    }

    public int lastFrameDrawCalls(){
        return lastFrameDrawCalls;
    }

    private static boolean addRegion(LayerBucket lb, TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg){
        if(region == null) return false;
        float scl = region.scl();
        return lb.tryAdd(region, x, y, region.width * scl * xscl, region.height * scl * yscl, rotationDeg);
    }

    private static boolean addRegion(LayerBucket lb, TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, float r, float g, float b, float a){
        if(region == null) return false;
        float scl = region.scl();
        return lb.tryAdd(region, x, y, region.width * scl * xscl, region.height * scl * yscl, rotationDeg, r, g, b, a, 1f, 1f, 1f, 0f);
    }

    private static boolean addSpin(LayerBucket lb, TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        if(region == null || region.texture == null) return false;
        float rMod = Mathf.mod(rotationDeg, 90f);
        boolean secondQuad = rMod > 0.0001f;
        InstancedSpriteBucket target = lb.targetBucket(region.texture, secondQuad ? 2 : 1);
        if(target == null) return false;
        float scl = region.scl();
        float w = region.width * scl, h = region.height * scl;
        target.tryAdd(region, x, y, w, h, rMod, r, g, b, a, 1f, 1f, 1f, 0f);
        if(secondQuad){
            target.tryAdd(region, x, y, w, h, rMod - 90f, r, g, b, (rMod / 90f) * a, 1f, 1f, 1f, 0f);
        }
        return true;
    }

    public boolean addBlockUnder(TextureRegion region, float x, float y, float rotationDeg){
        return addRegion(blockUnder, region, x, y, 1f, 1f, rotationDeg);
    }

    public boolean addBlockUnder(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(blockUnder, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addConduitUnderTop(TextureRegion region, float x, float y, float rotationDeg){
        return addRegion(conduitUnderTops, region, x, y, 1f, 1f, rotationDeg);
    }

    public boolean addDuctItem(TextureRegion region, float x, float y, float width, float height){
        return ductItems.tryAdd(region, x, y, width, height, 0f);
    }

    public boolean addDuctTop(TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg){
        return addRegion(ductTops, region, x, y, xscl, yscl, rotationDeg);
    }

    public boolean addConveyorBelt(TextureRegion region, float x, float y, float width, float height, float rotationDeg){
        return conveyorBelts.tryAdd(region, x, y, width, height, rotationDeg);
    }

    public boolean addStackConveyorBase(TextureRegion region, float x, float y, float rotationDeg){
        return addRegion(stackConveyorBases, region, x, y, 1f, 1f, rotationDeg);
    }

    public boolean addConveyorItem(TextureRegion region, float x, float y, float width, float height){
        return conveyorItems.tryAdd(region, x, y, width, height, 0f);
    }

    public boolean addBlockBase(TextureRegion region, float x, float y){
        return addRegion(blockBases, region, x, y, 1f, 1f, 0f);
    }

    public boolean addBlockBase(TextureRegion region, float x, float y, float rotationDeg){
        return addRegion(blockBases, region, x, y, 1f, 1f, rotationDeg);
    }

    public boolean addBlockBase(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(blockBases, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addBlockBase(TextureRegion region, float x, float y, float rotationDeg, Color color, @Nullable Color mixColor){
        if(region == null) return false;
        float scl = region.scl();
        return blockBases.tryAdd(region, x, y, region.width * scl, region.height * scl, rotationDeg, color, mixColor);
    }

    public boolean addBlockBaseSpin(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addSpin(blockBases, region, x, y, rotationDeg, r, g, b, a);
    }

    public boolean addBlockBaseRect(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float r, float g, float b, float a){
        return blockBases.tryAdd(region, x, y, width, height, rotationDeg, r, g, b, a, 1f, 1f, 1f, 0f);
    }

    public boolean addBlockBaseAdditiveRect(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float r, float g, float b, float a){
        return blockBaseAdditive.tryAdd(region, x, y, width, height, rotationDeg, r, g, b, a, 1f, 1f, 1f, 0f);
    }

    public boolean addConduitTop(TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg){
        return addRegion(conduitTops, region, x, y, xscl, yscl, rotationDeg);
    }

    public boolean addBlockOverlay(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(blockOverlays, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addBlockOverlay(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a, float mr, float mg, float mb, float ma){
        if(region == null) return false;
        float scl = region.scl();
        return blockOverlays.tryAdd(region, x, y, region.width * scl, region.height * scl, rotationDeg, r, g, b, a, mr, mg, mb, ma);
    }

    public boolean addBlockOverlayRect(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float r, float g, float b, float a){
        return blockOverlays.tryAdd(region, x, y, width, height, rotationDeg, r, g, b, a, 1f, 1f, 1f, 0f);
    }

    public boolean addBlockOverlayCircleShadow(float x, float y, float rad, float alpha){
        if(circleShadowRegion == null && Core.atlas != null){
            circleShadowRegion = Core.atlas.find("circle-shadow");
        }
        if(circleShadowRegion == null || !circleShadowRegion.found()) return false;
        return blockOverlays.tryAdd(circleShadowRegion, x, y, rad, rad, 0f, 0f, 0f, 0f, 0.4f * alpha, 1f, 1f, 1f, 0f);
    }

    public boolean addBlockOverlaySquare(TextureRegion white, float x, float y, float rad, float stroke, float r, float g, float b, float a){
        if(stroke <= 0.001f) return true;
        if(white == null || white.texture == null) return false;
        InstancedSpriteBucket target = blockOverlays.targetBucket(white.texture, 4);
        if(target == null) return false;
        float side = rad * 2f;
        float halfStroke = stroke * 0.5f;
        target.tryAdd(white, x, y - rad + halfStroke, side, stroke, 0f, r, g, b, a, 1f, 1f, 1f, 0f);
        target.tryAdd(white, x, y + rad - halfStroke, side, stroke, 0f, r, g, b, a, 1f, 1f, 1f, 0f);
        target.tryAdd(white, x + rad - halfStroke, y, stroke, side, 0f, r, g, b, a, 1f, 1f, 1f, 0f);
        target.tryAdd(white, x - rad + halfStroke, y, stroke, side, 0f, r, g, b, a, 1f, 1f, 1f, 0f);
        return true;
    }

    public boolean addBlockTeamBorder(float x, float y, Color color){
        if(teamBorderRegion == null && Core.atlas != null){
            teamBorderRegion = Core.atlas.find("block-border");
        }
        if(teamBorderRegion == null || !teamBorderRegion.found()) return false;
        return addRegion(blockOverlays, teamBorderRegion, x, y, 1f, 1f, 0f, color.r, color.g, color.b, color.a);
    }

    public boolean addBlockCrack(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(blockCracks, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addBlockOverlaySpin(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addSpin(blockOverlays, region, x, y, rotationDeg, r, g, b, a);
    }

    public boolean addBlockAfterCracksAdditive(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(blockAfterCracksAdditive, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addBlockAfterCracks(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(blockAfterCracks, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addBlockAfterCracksSpin(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addSpin(blockAfterCracks, region, x, y, rotationDeg, r, g, b, a);
    }

    public boolean addBlockAdditive(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(blockAdditive, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addSurgeStackBase(TextureRegion region, float x, float y, float rotationDeg){
        return addRegion(surgeStackBases, region, x, y, 1f, 1f, rotationDeg);
    }

    public boolean addSurgeStackItem(TextureRegion region, float x, float y, float width, float height){
        return surgeStackItems.tryAdd(region, x, y, width, height, 0f);
    }

    public boolean addBlockOver(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(blockOver, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addBlockOverSpin(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addSpin(blockOver, region, x, y, rotationDeg, r, g, b, a);
    }

    public boolean addBlockOverTop(TextureRegion region, float x, float y, float rotationDeg){
        return addRegion(blockOverTop, region, x, y, 1f, 1f, rotationDeg);
    }

    public boolean addTurretShadow(TextureRegion region, float x, float y, float rotationDeg, Color color){
        return addRegion(turretShadows, region, x, y, 1f, 1f, rotationDeg, color.r, color.g, color.b, color.a);
    }

    public boolean addTurretOutline(TextureRegion region, float x, float y, float rotationDeg){
        return addRegion(turretOutlines, region, x, y, 1f, 1f, rotationDeg);
    }

    public boolean addTurretBody(TextureRegion region, float x, float y, float rotationDeg){
        return addRegion(turretBodies, region, x, y, 1f, 1f, rotationDeg);
    }

    public boolean addTurretLiquid(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(turretLiquids, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addTurretTop(TextureRegion region, float x, float y, float rotationDeg){
        return addRegion(turretTops, region, x, y, 1f, 1f, rotationDeg);
    }

    public boolean canAcceptTurretParts(int underSlots, int overSlots){
        return underSlots >= 0 && overSlots >= 0
            && turretPartsUnder.primary.count() + underSlots <= InstancedSpriteBucket.maxInstances
            && turretPartsOver.primary.count() + overSlots <= InstancedSpriteBucket.maxInstances;
    }

    public boolean addTurretPartOutline(TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg){
        return addRegion(turretOutlines, region, x, y, xscl, yscl, rotationDeg);
    }

    public boolean addTurretPartUnder(TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, Color color, @Nullable Color mixColor){
        if(region == null) return false;
        float scl = region.scl();
        return turretPartsUnder.tryAdd(region, x, y, region.width * scl * xscl, region.height * scl * yscl, rotationDeg, color, mixColor);
    }

    public boolean addTurretPartOver(TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, Color color, @Nullable Color mixColor){
        if(region == null) return false;
        float scl = region.scl();
        return turretPartsOver.tryAdd(region, x, y, region.width * scl * xscl, region.height * scl * yscl, rotationDeg, color, mixColor);
    }

    public boolean addGroundShadow(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float r, float g, float b, float a){
        return groundUnitShadows.tryAdd(region, x, y, width, height, rotationDeg, r, g, b, a, 1f, 1f, 1f, 0f);
    }

    public boolean addGroundSoftShadow(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float a){
        return groundUnitSoftShadows.tryAdd(region, x, y, width, height, rotationDeg, 0f, 0f, 0f, a, 1f, 1f, 1f, 0f);
    }

    public boolean addLegSoftShadow(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float a){
        return legUnitSoftShadows.tryAdd(region, x, y, width, height, rotationDeg, 0f, 0f, 0f, a, 1f, 1f, 1f, 0f);
    }

    public boolean addFlyingLowSoftShadow(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float a){
        return flyingLowSoftShadows.tryAdd(region, x, y, width, height, rotationDeg, 0f, 0f, 0f, a, 1f, 1f, 1f, 0f);
    }

    private boolean addUnitQuad(int band, LayerBucket lb, TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, Color color, @Nullable Color mixColor){
        if(band < 0 || band >= unitBands.length || region == null) return false;
        float scl = region.scl();
        return lb.tryAdd(region, x, y, region.width * scl * xscl, region.height * scl * yscl, rotationDeg, color, mixColor);
    }

    public boolean addUnitOutline(int band, TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, Color color, @Nullable Color mixColor){
        return band >= 0 && band < unitBands.length && addUnitQuad(band, unitBands[band].outlines, region, x, y, xscl, yscl, rotationDeg, color, mixColor);
    }

    public boolean addUnitBody(int band, TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, Color color, @Nullable Color mixColor){
        return band >= 0 && band < unitBands.length && addUnitQuad(band, unitBands[band].bodies, region, x, y, xscl, yscl, rotationDeg, color, mixColor);
    }

    public boolean addUnitCell(int band, TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, Color color, @Nullable Color mixColor){
        return band >= 0 && band < unitBands.length && addUnitQuad(band, unitBands[band].cells, region, x, y, xscl, yscl, rotationDeg, color, mixColor);
    }

    public boolean addUnitWeaponOutline(int band, boolean top, TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, Color color, @Nullable Color mixColor){
        if(band < 0 || band >= unitBands.length) return false;
        LayerBucket target = top ? unitBands[band].weaponOutlines : unitBands[band].outlines;
        return addUnitQuad(band, target, region, x, y, xscl, yscl, rotationDeg, color, mixColor);
    }

    public boolean addUnitWeapon(int band, TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, Color color, @Nullable Color mixColor){
        return band >= 0 && band < unitBands.length && addUnitQuad(band, unitBands[band].weapons, region, x, y, xscl, yscl, rotationDeg, color, mixColor);
    }

    public boolean addUnitWeaponCell(int band, TextureRegion region, float x, float y, float xscl, float yscl, float rotationDeg, Color color, @Nullable Color mixColor){
        return band >= 0 && band < unitBands.length && addUnitQuad(band, unitBands[band].weaponCells, region, x, y, xscl, yscl, rotationDeg, color, mixColor);
    }

    public boolean addPowerLaser(TextureRegion line, TextureRegion start, TextureRegion end, float x1, float y1, float x2, float y2, float scale, boolean useLod, float r, float g, float b, float a){
        if(a < 1f / 255f) return true;
        if(line == null || line.texture == null || start == null || start.texture == null || end == null || end.texture == null) return false;

        float scl = 8f * scale * Draw.scl;
        float rot = Mathf.angle(x2 - x1, y2 - y1);
        float vx = Mathf.cosDeg(rot) * scl, vy = Mathf.sinDeg(rot) * scl;
        float lod = useLod ? (start.width * scale * start.scl() < 10f ? Lod.alpha1 : Lod.alpha2) : 1f;
        float ax = x1 + vx, ay = y1 + vy, bx = x2 - vx, by = y2 - vy;
        float len = Mathf.dst(ax, ay, bx, by);

        boolean drawCaps = lod > 0.0001f;
        boolean drawLine = len > 0.001f;
        int slots = (drawCaps ? 2 : 0) + (drawLine ? 1 : 0);
        if(slots == 0) return true;

        if(line.texture == start.texture && line.texture == end.texture){
            InstancedSpriteBucket target = powerLasers.targetBucket(line.texture, slots);
            if(target == null) return false;
            if(drawCaps){
                float capAlpha = lod * a;
                target.tryAdd(start, x1, y1, start.width * scale * start.scl(), start.height * scale * start.scl(), rot + 180f, r, g, b, capAlpha, 1f, 1f, 1f, 0f);
                target.tryAdd(end, x2, y2, end.width * scale * end.scl(), end.height * scale * end.scl(), rot, r, g, b, capAlpha, 1f, 1f, 1f, 0f);
            }
            if(drawLine){
                target.tryAdd(line, (ax + bx) * 0.5f, (ay + by) * 0.5f, len, 12f * scale, rot, r, g, b, a, 1f, 1f, 1f, 0f);
            }
            return true;
        }
        return false;
    }

    public boolean addFlyingShadow(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float r, float g, float b, float a){
        return flyingUnitShadows.tryAdd(region, x, y, width, height, rotationDeg, r, g, b, a, 1f, 1f, 1f, 0f);
    }

    public boolean addFlyingSoftShadow(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float a){
        return flyingUnitSoftShadows.tryAdd(region, x, y, width, height, rotationDeg, 0f, 0f, 0f, a, 1f, 1f, 1f, 0f);
    }

    public boolean addBulletBack(TextureRegion region, float x, float y, float width, float height, float rotationDeg, Color color, @Nullable Color mixColor){
        return bulletBack.tryAdd(region, x, y, width, height, rotationDeg, color, mixColor);
    }

    public boolean addBulletFront(TextureRegion region, float x, float y, float width, float height, float rotationDeg, Color color, @Nullable Color mixColor){
        return bulletFront.tryAdd(region, x, y, width, height, rotationDeg, color, mixColor);
    }

    public float[] bucketLayers(){
        float[] layers = new float[allBuckets.length];
        for(int i = 0; i < allBuckets.length; i++){
            layers[i] = allBuckets[i].layer;
        }
        return layers;
    }

    public int totalQueuedInstances(){
        int total = 0;
        for(LayerBucket lb : allBuckets){
            total += lb.count();
        }
        return total;
    }

    public boolean addDirectionBridge(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float r, float g, float b, float a){
        return directionBridges.tryAdd(region, x, y, width, height, rotationDeg, r, g, b, a, 1f, 1f, 1f, 0f);
    }

    public boolean addDirectionBridgeRegion(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(directionBridges, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addItemBridge(TextureRegion region, float x, float y, float width, float height, float rotationDeg, float r, float g, float b, float a){
        return itemBridges.tryAdd(region, x, y, width, height, rotationDeg, r, g, b, a, 1f, 1f, 1f, 0f);
    }

    public boolean addItemBridgeRegion(TextureRegion region, float x, float y, float rotationDeg, float r, float g, float b, float a){
        return addRegion(itemBridges, region, x, y, 1f, 1f, rotationDeg, r, g, b, a);
    }

    public boolean addBlockStatusPair(TextureRegion white, float x, float y, float outerSize, float innerSize, Color innerColor, float alpha){
        if(white == null || white.texture == null) return false;
        InstancedSpriteBucket target = blockStatus.targetBucket(white.texture, 2);
        if(target == null) return false;
        target.tryAdd(white, x, y, outerSize, outerSize, 45f, Pal.gray.r, Pal.gray.g, Pal.gray.b, alpha, 1f, 1f, 1f, 0f);
        target.tryAdd(white, x, y, innerSize, innerSize, 45f, innerColor.r, innerColor.g, innerColor.b, alpha, 1f, 1f, 1f, 0f);
        return true;
    }

    public int blockBaseRunCount(){
        return blockBases.primary.runCount();
    }

    public @Nullable Texture blockBaseRunTexture(int index){
        return blockBases.primary.runTexture(index);
    }

    private void flushGroup(FlushGroup fg){
        if(shader == null || quadVbo == -1) return;
        boolean prof = MultiCoreConfig.profileRender;
        long t0 = prof ? System.nanoTime() : 0L;

        boolean bound = false;
        Blending activeBlend = null;
        LayerBucket[] buckets = fg.buckets;
        for(int i = 0, len = buckets.length; i < len; i++){
            LayerBucket lb = buckets[i];
            if(!lb.activeThisFrame) continue;
            if(!bound){
                Draw.flush();
                shader.bind();
                shader.setUniformMatrix4("u_projTrans", Draw.proj());
                Core.gl20.glEnable(Gl.blend);
                bound = true;
            }
            if(activeBlend != lb.blending){
                lb.blending.apply();
                activeBlend = lb.blending;
            }
            flushBoundSingle(lb.primary);
            if(lb.extras != null){
                for(int e = 0; e < lb.extras.length; e++){
                    if(lb.extras[e] != null){
                        flushBoundSingle(lb.extras[e]);
                    }
                }
            }
        }
        if(bound && activeBlend != Blending.normal){
            Blending.normal.apply();
        }
        if(prof && bound){
            RenderProfiler.add(RenderProfiler.S_INST, System.nanoTime() - t0);
        }
    }

    private void flushBoundSingle(InstancedSpriteBucket bucket){
        int n = bucket.count();
        if(n == 0) return;
        frameInstances += n;
        frameDrawCalls += bucket.flushBound(quadVbo, locQuadPos, locPosSize, locUv, locRot, locColor, locMixColor);
    }

    private void flushBucket(InstancedSpriteBucket bucket, Blending blending){
        int n = bucket.count();
        if(shader == null || quadVbo == -1 || n == 0) return;
        frameInstances += n;
        int calls;
        if(MultiCoreConfig.profileRender){
            long t0 = System.nanoTime();
            calls = bucket.flush(shader, quadVbo, Draw.proj(), locQuadPos, locPosSize, locUv, locRot, locColor, locMixColor, blending);
            RenderProfiler.add(RenderProfiler.S_INST, System.nanoTime() - t0);
        }else{
            calls = bucket.flush(shader, quadVbo, Draw.proj(), locQuadPos, locPosSize, locUv, locRot, locColor, locMixColor, blending);
        }
        frameDrawCalls += calls;
    }

    private boolean initGpuResources(){
        try{
            shader = new Shader(
                """
                attribute vec2 a_quadPos;
                attribute vec4 a_posSize;
                attribute vec4 a_uv;
                attribute float a_rot;
                attribute vec4 a_color;
                attribute vec4 a_mix_color;
                uniform mat4 u_projTrans;
                varying vec4 v_color;
                varying vec4 v_mix_color;
                varying vec2 v_texCoords;

                void main(){
                    vec2 local = a_quadPos * a_posSize.zw;
                    float c = cos(a_rot);
                    float s = sin(a_rot);
                    vec2 world = a_posSize.xy + vec2(local.x * c - local.y * s, local.x * s + local.y * c);
                    v_color = a_color;
                    v_mix_color = a_mix_color;
                    v_texCoords = vec2(mix(a_uv.x, a_uv.z, a_quadPos.x + 0.5), mix(a_uv.y, a_uv.w, 0.5 - a_quadPos.y));
                    gl_Position = u_projTrans * vec4(world, 0.0, 1.0);
                }
                """,
                """
                varying lowp vec4 v_color;
                varying lowp vec4 v_mix_color;
                varying highp vec2 v_texCoords;
                uniform highp sampler2D u_texture;

                void main(){
                    vec4 c = texture2D(u_texture, v_texCoords);
                    gl_FragColor = v_color * mix(c, vec4(v_mix_color.rgb, c.a), v_mix_color.a);
                }
                """
            );

            locQuadPos = shader.getAttributeLocation("a_quadPos");
            locPosSize = shader.getAttributeLocation("a_posSize");
            locUv = shader.getAttributeLocation("a_uv");
            locRot = shader.getAttributeLocation("a_rot");
            locColor = shader.getAttributeLocation("a_color");
            locMixColor = shader.getAttributeLocation("a_mix_color");

            if(locQuadPos < 0 || locPosSize < 0 || locUv < 0 || locRot < 0 || locColor < 0 || locMixColor < 0){
                Log.warn("[GPU Instancing] Missing shader attribute locations; disabling GPU instancing.");
                dispose();
                return false;
            }

            // Sampler unit 0 persists on the shader program object; no need to re-upload every bucket flush
            shader.bind();
            shader.setUniformi("u_texture", 0);

            quadVbo = Core.gl20.glGenBuffer();
            FloatBuffer quadVerts = Buffers.newFloatBuffer(8);
            quadVerts.put(new float[]{
                -0.5f, -0.5f,
                 0.5f, -0.5f,
                -0.5f,  0.5f,
                 0.5f,  0.5f
            });
            quadVerts.flip();
            Core.gl20.glBindBuffer(Gl.arrayBuffer, quadVbo);
            Core.gl20.glBufferData(Gl.arrayBuffer, 8 * 4, quadVerts, Gl.staticDraw);
            Core.gl20.glBindBuffer(Gl.arrayBuffer, 0);
            return true;
        }catch(Throwable t){
            Log.warn("[GPU Instancing] Initialization failed; falling back to SpriteBatch.", t);
            dispose();
            return false;
        }
    }

    @Override
    public void dispose(){
        for(LayerBucket lb : allBuckets){
            lb.dispose();
        }
        if(quadVbo != -1 && Core.gl20 != null){
            Core.gl20.glDeleteBuffer(quadVbo);
            quadVbo = -1;
        }
        if(shader != null){
            shader.dispose();
            shader = null;
        }
    }
}
