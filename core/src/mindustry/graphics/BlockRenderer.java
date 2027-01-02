package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.Texture.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.game.Teams.*;
import mindustry.gen.*;
import mindustry.world.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.blocks.environment.Floor.*;
import mindustry.world.blocks.power.*;

import java.util.*;

import static arc.Core.*;
import static mindustry.Vars.*;

public class BlockRenderer{
    //TODO cracks take up far to much space, so I had to limit it to 7. this means larger blocks won't have cracks - draw tiling mirrored stuff instead?
    public static final int crackRegions = 8, maxCrackSize = 7, chunkSize = 30, maxSpritesPerCacheTile = 6;
    public static final boolean drawQuadtreeDebug = false;
    public static final boolean blockDrawCountDebug = false;
    public static final Color shadowColor = new Color(0, 0, 0, 0.71f), blendShadowColor = Color.white.cpy().lerp(Color.black, shadowColor.a);

    private static final int initialRequests = 32 * 32;

    public final FloorRenderer floor = new FloorRenderer();
    public TextureRegion[][] cracks;

    private IntSeq chunksToDraw = new IntSeq();
    private IntSet chunksToDrawSet = new IntSet();
    private Seq<Tile> tileview = new Seq<>(false, initialRequests, Tile.class);
    private int[] blockSortCounts = new int[0];
    private Tile[] tileviewScratch = new Tile[0];
    private Seq<Building> tileExtraCachedView = new Seq<>(false, initialRequests, Building.class);
    private Seq<Building> tileWithConsumerView = new Seq<>(false, initialRequests, Building.class);
    private Seq<Tile> lightview = new Seq<>(false, initialRequests, Tile.class);
    //TODO I don't like this system
    private Seq<UpdateRenderState> updateFloors = new Seq<>(UpdateRenderState.class);

    public static final int VIEW_OVERSCAN_TILES = 4;

    private boolean hadMapLimit;
    private boolean viewCacheValid = false;
    private float cachedMinX, cachedMinY, cachedMaxX, cachedMaxY;

    /** Forces the next {@link #processBlocks()} call to recompute visible tiles for the active camera. */
    public void invalidateViewCache(){
        viewCacheValid = false;
    }
    private Team lastTeam;

    /** Returns true if the required camera world bounds are completely contained within the cached overscan bounds. */
    public static boolean isCoveredByOverscan(
        float reqMinX, float reqMinY, float reqMaxX, float reqMaxY,
        float cacheMinX, float cacheMinY, float cacheMaxX, float cacheMaxY
    ){
        if(reqMinX < cacheMinX || reqMinY < cacheMinY || reqMaxX > cacheMaxX || reqMaxY > cacheMaxY){
            return false;
        }
        // Rebuild if the user zoomed in far enough that the old overscan covers >2x the viewport width/height
        float reqW = reqMaxX - reqMinX;
        float reqH = reqMaxY - reqMinY;
        float cacheW = cacheMaxX - cacheMinX;
        float cacheH = cacheMaxY - cacheMinY;
        return cacheW <= reqW * 2.0f + tilesize * 16f && cacheH <= reqH * 2.0f + tilesize * 16f;
    }

    private void invalidateViewCacheIfNear(Tile tile){
        if(!viewCacheValid) return;
        float wx = tile.x * tilesize;
        float wy = tile.y * tilesize;
        float pad = tilesize * 3f;
        if(wx >= cachedMinX - pad && wx <= cachedMaxX + pad && wy >= cachedMinY - pad && wy <= cachedMaxY + pad){
            viewCacheValid = false;
        }
    }
    private float brokenFade = 0f;
    private FrameBuffer shadows = new FrameBuffer();
    private FrameBuffer dark = new FrameBuffer();
    private Seq<Building> outArray2 = new Seq<>();
    private Seq<Tile> shadowEvents = new Seq<>();
    private IntSet darkEvents = new IntSet();
    private IntSet procLinks = new IntSet(), procLights = new IntSet();

    private TileSpatialIndex blockTree = new TileSpatialIndex(1, 1, TileSpatialIndex.MODE_BLOCK);
    private TileSpatialIndex blockLightTree = new TileSpatialIndex(1, 1, TileSpatialIndex.MODE_BLOCK_LIGHT);
    private TileSpatialIndex overlayTree = new TileSpatialIndex(1, 1, TileSpatialIndex.MODE_OVERLAY);
    private TileSpatialIndex floorTree = new TileSpatialIndex(1, 1, TileSpatialIndex.MODE_FLOOR);

    private CacheChunk[][] cacheChunks;
    private CacheBatch cbatch = new CacheBatch(null);

    private Seq<SpriteCache>[] caches = new Seq[BuildingCacheLayer.amount];
    private Seq<IntSeq>[] queuedCacheDraws = new Seq[BuildingCacheLayer.amount];
    private IntSeq[] queuedCacheIndices = new IntSeq[BuildingCacheLayer.amount];
    private IntSet dirtyChunks = new IntSet();

    //only used when blockDrawCountDebug = true
    private ObjectIntMap<Block> blockDrawSprites = new ObjectIntMap<>();
    private ObjectIntMap<Block> blockDrawTotal = new ObjectIntMap<>();

    public BlockRenderer(){
        for(int i = 0; i < BuildingCacheLayer.amount; i++){
            caches[i] = new Seq<>();
            queuedCacheDraws[i] = new Seq<>();
            queuedCacheIndices[i] = new IntSeq();
        }

        Events.on(ClientLoadEvent.class, e -> {
            cracks = new TextureRegion[maxCrackSize][crackRegions];
            for(int size = 1; size <= maxCrackSize; size++){
                for(int i = 0; i < crackRegions; i++){
                    cracks[size - 1][i] = Core.atlas.find("cracks-" + size + "-" + i);
                }
            }
        });

        Events.on(WorldLoadEvent.class, event -> {
            reload();
        });

        //sometimes darkness gets disabled.
        Events.run(Trigger.newGame, () -> {
            if(hadMapLimit && !state.rules.limitMapArea){
                updateDarkness();
                renderer.minimap.updateAll();
            }
        });

        Events.on(TilePreChangeEvent.class, event -> {
            if(blockTree == null || floorTree == null || overlayTree == null) return;

            if(event.tile.block().drawCached){
                recacheBuilding(event.tile.block().buildingCacheLayer, event.tile);
            }

            if(indexBlock(event.tile)){
                blockTree.remove(event.tile);
                blockLightTree.remove(event.tile);
            }
            if(indexFloor(event.tile)) floorTree.remove(event.tile);
            if(indexOverlay(event.tile)) overlayTree.remove(event.tile);
        });

        Events.on(TileChangeEvent.class, event -> {
            boolean visible = event.tile.build == null || !event.tile.build.inFogTo(Vars.player.team());
            if(event.tile.build != null){
                event.tile.build.wasVisible = visible;
            }

            if(event.tile.block().drawCached){
                recacheBuilding(event.tile.block().buildingCacheLayer, event.tile);
            }

            if(visible){
                shadowEvents.add(event.tile);
            }

            invalidateViewCacheIfNear(event.tile);

            invalidateTile(event.tile);
            recordIndex(event.tile);
        });
    }

    public void recacheBuilding(BuildingCacheLayer layer, Tile tile){
        if(cacheChunks == null) return;

        int cx = tile.x / chunkSize, cy = tile.y / chunkSize;

        if(cx < 0 || cy < 0 || cx >= cacheChunks.length || cy >= cacheChunks[0].length) return;

        CacheChunk chunk = cacheChunks[cx][cy];

        if(chunk == null) return;

        chunk.dirty[layer.ordinal()] = true;
        int packed = Point2.pack(cx, cy);
        //don't re-cache the chunk unless it was in view
        if(chunksToDrawSet.contains(packed)){
            dirtyChunks.add(packed);
        }
    }

    public void cacheChunk(int layer, int cx, int cy){
        int required = chunkSize * chunkSize * maxSpritesPerCacheTile;

        CacheChunk chunk = cacheChunks[cx][cy];
        if(chunk == null){
            chunk = cacheChunks[cx][cy] = new CacheChunk();
        }

        SpriteCache cache = chunk.caches[layer];
        if(cache == null){
            var cacheArr = caches[layer];
            if(cacheArr.isEmpty() || cacheArr.peek().getSpritesUsed() + required > cacheArr.peek().getSpriteCapacity()){
                //there's no sense adding leftover space, since it will never be used
                cacheArr.add(new SpriteCache(16382 - (16382 % required), true));
                queuedCacheDraws[layer].add(new IntSeq());
            }
            cache = chunk.caches[layer] = cacheArr.peek();
            chunk.spriteCacheIndices[layer] = cacheArr.size - 1;
            cache.beginCache();
        }else{
            cache = chunk.caches[layer];
            cache.beginCache(chunk.cacheIds[layer]);
        }

        cbatch.cache = cache;
        Batch lastBatch = Core.batch;
        try{
            Draw.flush();
            batch = cbatch;
            Team pteam = player.team();
            chunk.lastSeenTeam = pteam;
            int x1 = cx * chunkSize, y1 = cy * chunkSize;
            int maxX = Math.min(x1 + chunkSize, world.width()), maxY = Math.min(y1 + chunkSize, world.height());

            for(int ty = y1; ty < maxY; ty++){
                for(int tx = x1; tx < maxX; tx++){
                    Tile tile = world.rawTile(tx, ty);
                    if(!tile.isCenter() || !tile.block().drawCached || tile.block().buildingCacheLayer.ordinal() != layer || ForkQoL.shouldHideDecorativeBlock(tile.block())) continue;

                    Block block = tile.block();
                    Building build = tile.build;

                    boolean visible = (build == null || !build.inFogTo(pteam));

                    if(visible || build.wasVisible){
                        block.drawBaseCached(tile);
                        Draw.reset();
                        Draw.z(Layer.block);

                        if(build != null && build.team != pteam && build.block.drawTeamOverlay){
                            build.drawTeam();
                            Draw.z(Layer.block);
                        }
                        Draw.reset();
                    }
                }
            }
        }finally{
            Draw.flush();
            batch = lastBatch;
        }

        chunk.dirty[layer] = false;
        cache.reserve(required);
        chunk.cacheIds[layer] = cache.endCache();
    }

    public void reload(){
        blockTree = new TileSpatialIndex(world.width(), world.height(), TileSpatialIndex.MODE_BLOCK);
        blockLightTree = new TileSpatialIndex(world.width(), world.height(), TileSpatialIndex.MODE_BLOCK_LIGHT);
        overlayTree = new TileSpatialIndex(world.width(), world.height(), TileSpatialIndex.MODE_OVERLAY);
        floorTree = new TileSpatialIndex(world.width(), world.height(), TileSpatialIndex.MODE_FLOOR);

        for(var arr : caches){
            for(SpriteCache cache : arr){
                cache.dispose();
            }
            arr.clear();
        }
        int chunksx = Mathf.ceil((float)(world.width()) / chunkSize), chunksy = Mathf.ceil((float)(world.height()) / chunkSize);
        cacheChunks = new CacheChunk[chunksx][chunksy];

        shadowEvents.clear();
        updateFloors.clear();
        viewCacheValid = false; //invalidate cached view bounds so blocks get updated
        hadMapLimit = state.rules.limitMapArea;

        shadows.getTexture().setFilter(TextureFilter.linear, TextureFilter.linear);
        shadows.resize(world.width(), world.height());
        shadows.begin(Color.white);
        Draw.proj().setOrtho(0, 0, shadows.getWidth(), shadows.getHeight());

        Draw.color(blendShadowColor);

        for(Tile tile : world.tiles){
            recordIndex(tile);

            if(tile.floor().updateRender(tile)){
                updateFloors.add(new UpdateRenderState(tile, tile.floor()));
            }

            if(tile.overlay().updateRender(tile)){
                updateFloors.add(new UpdateRenderState(tile, tile.overlay()));
            }

            if(tile.build != null && (tile.team() == player.team() || !state.rules.fog || (tile.build.visibleFlags & (1L << player.team().id)) != 0)){
                tile.build.wasVisible = true;
            }

            if(tile.block().displayShadow(tile) && (tile.build == null || tile.build.wasVisible) && !ForkQoL.shouldHideDecorativeBlock(tile.block())){
                Fill.rect(tile.x + 0.5f, tile.y + 0.5f, 1, 1);
            }
        }

        Draw.flush();
        Draw.color();
        shadows.end();

        updateDarkness();
    }

    public void updateShadows(boolean ignoreBuildings, boolean ignoreTerrain){
        shadows.getTexture().setFilter(TextureFilter.linear, TextureFilter.linear);
        shadows.resize(world.width(), world.height());
        shadows.begin(Color.white);
        Draw.proj().setOrtho(0, 0, shadows.getWidth(), shadows.getHeight());

        Draw.color(blendShadowColor);

        for(Tile tile : world.tiles){
            if(tile.block().displayShadow(tile) && (tile.build == null || tile.build.wasVisible) && !ForkQoL.shouldHideDecorativeBlock(tile.block()) && !(ignoreBuildings && !tile.block().isStatic()) && !(ignoreTerrain && tile.block().isStatic())){
                Fill.rect(tile.x + 0.5f, tile.y + 0.5f, 1, 1);
            }
        }

        Draw.flush();
        Draw.color();
        shadows.end();
    }

    public void updateDarkness(){
        darkEvents.clear();
        dark.getTexture().setFilter(TextureFilter.linear);
        dark.resize(world.width(), world.height());
        //fill darkness with black when map area is limited
        dark.begin(state.rules.limitMapArea ? Color.black : Color.white);

        Draw.proj().setOrtho(0, 0, dark.getWidth(), dark.getHeight());

        //clear out initial starting area
        if(state.rules.limitMapArea){
            Draw.color(Color.white);
            Fill.crect(state.rules.limitX, state.rules.limitY, state.rules.limitWidth, state.rules.limitHeight);
        }

        for(Tile tile : world.tiles){
            //skip lighting outside rect
            if(state.rules.limitMapArea && !Rect.contains(state.rules.limitX, state.rules.limitY, state.rules.limitWidth - 1, state.rules.limitHeight - 1, tile.x, tile.y)){
                continue;
            }

            float darkness = world.getDarkness(tile.x, tile.y);

            if(darkness > 0){
                float dark = 1f - Math.min((darkness + 0.5f) / 4f, 1f);
                Draw.colorl(dark);
                Fill.rect(tile.x + 0.5f, tile.y + 0.5f, 1, 1);
            }
        }

        Draw.flush();
        Draw.color();
        dark.end();
    }

    public void invalidateTile(Tile tile){
        invalidateViewCacheIfNear(tile);
    }

    public FrameBuffer getShadowBuffer(){
        return shadows;
    }

    public void removeFloorIndex(Tile tile){
        if(indexFloor(tile)) floorTree.remove(tile);
    }

    public void addFloorIndex(Tile tile){
        if(indexFloor(tile)) floorTree.insert(tile);
    }

    public void removeOverlayIndex(Tile tile){
        if(indexOverlay(tile)) overlayTree.remove(tile);
    }

    public void addOverlayIndex(Tile tile){
        if(indexOverlay(tile)) overlayTree.insert(tile);
    }

    boolean indexBlock(Tile tile){
        var block = tile.block();
        return tile.isCenter() && block != Blocks.air && block.cacheLayer == CacheLayer.normal;
    }

    boolean indexOverlay(Tile tile){
        return !tile.block().obstructsLight && tile.overlay().emitLight && world.getDarkness(tile.x, tile.y) < 3;
    }

    boolean indexFloor(Tile tile){
        return !tile.block().obstructsLight && tile.floor().emitLight && world.getDarkness(tile.x, tile.y) < 3;
    }

    void recordIndex(Tile tile){
        if(indexBlock(tile)){
            blockTree.insert(tile);
            if(tile.block().emitLight){
                blockLightTree.insert(tile);
            }
        }

        if(indexOverlay(tile)) overlayTree.insert(tile);
        if(indexFloor(tile)) floorTree.insert(tile);
    }

    public void recacheWall(Tile tile){
        for(int cx = tile.x - darkRadius; cx <= tile.x + darkRadius; cx++){
            for(int cy = tile.y - darkRadius; cy <= tile.y + darkRadius; cy++){
                Tile other = world.tile(cx, cy);
                if(other != null){
                    darkEvents.add(other.pos());
                    floor.recacheTile(other);
                    renderer.minimap.updatePixel(other);
                }
            }
        }
    }

    public void checkChanges(){
        darkEvents.each(pos -> {
            var tile = world.tile(pos);
            if(tile != null && tile.block().fillsTile){
                tile.data = world.getWallDarkness(tile);
            }
        });
    }

    public void drawDarkness(){
        if(!darkEvents.isEmpty()){
            Draw.flush();

            dark.begin();
            Draw.proj().setOrtho(0, 0, dark.getWidth(), dark.getHeight());

            darkEvents.each(pos -> {
                var tile = world.tile(pos);
                if(tile == null) return;
                float darkness = world.getDarkness(tile.x, tile.y);
                //then draw the shadow
                Draw.colorl(darkness <= 0f ? 1f : 1f - Math.min((darkness + 0.5f) / 4f, 1f));
                Fill.rect(tile.x + 0.5f, tile.y + 0.5f, 1, 1);
            });

            Draw.flush();
            Draw.color();
            dark.end();
            darkEvents.clear();

            Draw.proj(camera);
        }

        Draw.shader(Shaders.darkness);
        Draw.fbo(dark.getTexture(), world.width(), world.height(), tilesize, tilesize/2f);
        Draw.shader();
    }

    public void drawDestroyed(){
        if(!Core.settings.getBool("destroyedblocks")) return;

        if(control.input.isPlacing() || control.input.isBreaking() || (control.input.isRebuildSelecting() && !scene.hasKeyboard())){
            brokenFade = Mathf.lerpDelta(brokenFade, 1f, 0.1f);
        }else{
            brokenFade = Mathf.lerpDelta(brokenFade, 0f, 0.1f);
        }

        if(brokenFade > 0.001f){
            Rect cam = camera.bounds(Tmp.r1).grow(tilesize * 2f);
            float alpha = 0.33f * brokenFade;
            float mix = 0.2f + Mathf.absin(Time.globalTime, 6f, 0.2f);
            Draw.alpha(alpha);
            Draw.mixcol(Color.white, mix);
            for(BlockPlan plan : player.team().data().plans){
                Block b = plan.block;
                float px = plan.x * tilesize + b.offset;
                float py = plan.y * tilesize + b.offset;
                float half = b.size * tilesize * 0.5f;
                if(px + half < cam.x || px - half > cam.x + cam.width || py + half < cam.y || py - half > cam.y + cam.height) continue;

                Draw.rect(b.fullIcon, px, py, b.rotate ? plan.rotation * 90 + b.visualRotationOffset : 0f);
            }
            Draw.reset();
        }
    }

    public void processShadows(){
        processShadows(false, false);
    }

    public void processShadows(boolean ignoreBuildings, boolean ignoreTerrain){
        if(!shadowEvents.isEmpty()){
            Draw.flush();

            shadows.begin();
            Draw.proj().setOrtho(0, 0, shadows.getWidth(), shadows.getHeight());

            for(Tile tile : shadowEvents){
                if(tile == null) continue;
                //draw white/shadow color depending on blend
                Draw.color((!tile.block().displayShadow(tile) || ForkQoL.shouldHideDecorativeBlock(tile.block()) || (state.rules.fog && tile.build != null && !tile.build.wasVisible) || (ignoreBuildings && !tile.block().isStatic()) || (ignoreTerrain && tile.block().isStatic())) ? Color.white : blendShadowColor);
                Fill.rect(tile.x + 0.5f, tile.y + 0.5f, 1, 1);
            }

            Draw.flush();
            Draw.color();
            shadows.end();
            shadowEvents.clear();

            Draw.proj(camera);
        }
    }

    public void drawShadows(){
        processShadows();

        float ww = world.width() * tilesize, wh = world.height() * tilesize;
        float x = camera.position.x + tilesize / 2f, y = camera.position.y + tilesize / 2f;
        float u = (x - camera.width / 2f) / ww,
        v = (y - camera.height / 2f) / wh,
        u2 = (x + camera.width / 2f) / ww,
        v2 = (y + camera.height / 2f) / wh;

        Tmp.tr1.set(shadows.getTexture());
        Tmp.tr1.set(u, v2, u2, v);

        Draw.shader(Shaders.darkness);
        Draw.rect(Tmp.tr1, camera.position.x, camera.position.y, camera.width, camera.height);
        Draw.shader();
    }

    /** Process all blocks to draw. */
    public void processBlocks(){
        boolean prof = mindustry.async.MultiCoreConfig.profileRender;
        long t0 = prof ? System.nanoTime() : 0L;

        int avgx = (int)(camera.position.x / tilesize);
        int avgy = (int)(camera.position.y / tilesize);

        int rangex = (int)(camera.width / tilesize / 2);
        int rangey = (int)(camera.height / tilesize / 2);

        if(!state.isPaused()){
            int minTx = avgx - rangex - 3;
            int maxTx = avgx + rangex + 3;
            int minTy = avgy - rangey - 3;
            int maxTy = avgy + rangey + 3;
            int updates = updateFloors.size;
            var uitems = updateFloors.items;
            for(int i = 0; i < updates; i++){
                var stateTile = uitems[i];
                Tile t = stateTile.tile;
                if(t.x >= minTx && t.x <= maxTx && t.y >= minTy && t.y <= maxTy){
                    stateTile.floor.renderUpdate(stateTile);
                }
            }
        }

        Rect req = camera.bounds(Tmp.r3).grow(tilesize * 2f);
        if(viewCacheValid && lastTeam == player.team()
            && isCoveredByOverscan(req.x, req.y, req.x + req.width, req.y + req.height, cachedMinX, cachedMinY, cachedMaxX, cachedMaxY)){
            if(prof) RenderProfiler.add(RenderProfiler.S_PROC, System.nanoTime() - t0);
            return;
        }

        chunksToDraw.clear();
        chunksToDrawSet.clear();
        lastTeam = player.team();
        tileview.clear();
        tileExtraCachedView.clear();
        tileWithConsumerView.clear();
        lightview.clear();
        procLinks.clear();
        procLights.clear();
        dirtyChunks.clear();

        var bounds = req.grow(tilesize * VIEW_OVERSCAN_TILES);
        cachedMinX = bounds.x;
        cachedMinY = bounds.y;
        cachedMaxX = bounds.x + bounds.width;
        cachedMaxY = bounds.y + bounds.height;
        viewCacheValid = true;

        //draw floor lights
        floorTree.intersect(bounds, lightview::add);
        overlayTree.intersect(bounds, lightview::add);

        blockLightTree.intersect(bounds, tile -> {
            if(tile.block().emitLight && (tile.build == null || procLights.add(tile.build.pos()))){
                lightview.add(tile);
            }
        });

        Team pteam = player.team();

        blockTree.intersect(bounds, tile -> {
            var build = tile.build;
            var block = tile.block();

            if(block.drawCached){
                int coords = Point2.pack(tile.x / chunkSize, tile.y / chunkSize);
                if(chunksToDrawSet.add(coords)){
                    chunksToDraw.add(coords);
                }
            }

            if(build != null && block.hasConsumers && build.team == pteam){
                tileWithConsumerView.add(build);
            }

            if(!block.drawDynamic){
                if(build != null) tileExtraCachedView.add(build);
                return;
            }

            if(build == null || procLinks.add(build.id)){
                tileview.add(tile);
            }

            if(build != null && build.power != null && build.power.links.size > 0){
                for(Building other : build.getPowerConnections(outArray2)){
                    if(other.block instanceof PowerNode && procLinks.add(other.id)){ //TODO need a generic way to render connections!
                        tileview.add(other.tile);
                    }
                }
            }
        });

        sortTileViewByBlockId();

        for(var seq : queuedCacheIndices){
            seq.clear();
        }

        for(var arr : queuedCacheDraws){
            for(var seq : arr){
                seq.clear();
            }
        }

        //begin by checking any stale/uncached chunks, and caching them if necessary
        chunksToDraw.each(xy -> {
            int cx = Point2.x(xy);
            int cy = Point2.y(xy);
            CacheChunk chunk = cacheChunks[cx][cy];
            if(chunk == null || chunk.lastSeenTeam != pteam){
                for(int i = 0; i < BuildingCacheLayer.amount; i++){
                    cacheChunk(i, cx, cy);
                }
            }else{
                for(int i = 0; i < BuildingCacheLayer.amount; i++){
                    if(chunk.dirty[i]){
                        cacheChunk(i, cx, cy);
                    }
                }
            }
            //in case it was null (it can never be null after caching)
            chunk = cacheChunks[cx][cy];

            for(int layer = 0; layer < BuildingCacheLayer.amount; layer++){
                //record the sprite cache IDs that will be drawn in queuedCacheIndices, and record the actual cache IDs of the respective sprite caches in queuedCacheDraws
                IntSeq cacheIDsToDraw = queuedCacheDraws[layer].get(chunk.spriteCacheIndices[layer]);
                if(cacheIDsToDraw.isEmpty()){
                    queuedCacheIndices[layer].add(chunk.spriteCacheIndices[layer]);
                }
                cacheIDsToDraw.add(chunk.cacheIds[layer]);
            }
        });

        if(prof){
            RenderProfiler.add(RenderProfiler.S_PROC, System.nanoTime() - t0);
            RenderProfiler.count(RenderProfiler.C_REBUILDS, 1);
        }
    }

    public void sortTileViewByBlockId(){
        int n = tileview.size;
        if(n <= 1) return;
        int maxId = 0;
        Tile[] items = tileview.items;
        for(int i = 0; i < n; i++){
            int id = items[i].block().id;
            if(id > maxId) maxId = id;
        }
        int bucketCount = maxId + 1;
        if(blockSortCounts.length < bucketCount){
            blockSortCounts = new int[bucketCount];
        }
        if(tileviewScratch.length < n){
            tileviewScratch = new Tile[Math.max(n, tileviewScratch.length * 2)];
        }
        sortTilesByBlockId(items, n, bucketCount, blockSortCounts, tileviewScratch);
    }

    public static void sortTilesByBlockId(Tile[] items, int size, int bucketCount, int[] counts, Tile[] scratch){
        if(size <= 1) return;
        Arrays.fill(counts, 0, bucketCount, 0);
        for(int i = 0; i < size; i++){
            counts[items[i].block().id]++;
        }
        int sum = 0;
        for(int i = 0; i < bucketCount; i++){
            int c = counts[i];
            counts[i] = sum;
            sum += c;
        }
        for(int i = 0; i < size; i++){
            Tile t = items[i];
            scratch[counts[t.block().id]++] = t;
        }
        System.arraycopy(scratch, 0, items, 0, size);
    }

    private static void resetIfDirty(@Nullable TrackedSpriteBatch activeTsb){
        if(activeTsb == null || !activeTsb.isDefaultColorAndMix() || !activeTsb.isDefaultShaderAndBlending() || Draw.xscl != 1f || Draw.yscl != 1f){
            Draw.reset();
        }
    }

    public void drawBlocks(){
        boolean prof = mindustry.async.MultiCoreConfig.profileRender;
        long tBlocksStart = prof ? System.nanoTime() : 0L;
        Team pteam = player.team();

        drawDestroyed();

        if(chunksToDraw.size > 0){

            for(int mlayer = 0; mlayer < BuildingCacheLayer.amount; mlayer++){
                int layer = mlayer;
                float z = BuildingCacheLayer.layers[layer];

                Draw.draw(z, () -> {
                    if(layer == 0){
                        dirtyChunks.each(c -> {
                            int cx = Point2.x(c), cy = Point2.y(c);
                            var chunk = cacheChunks[cx][cy];

                            for(int l = 0; l < BuildingCacheLayer.amount; l++){
                                if(chunk == null || chunk.dirty[l]){
                                    cacheChunk(l, Point2.x(c), Point2.y(c));
                                }
                            }
                        });
                        dirtyChunks.clear();

                        //minor optimization: don't transfer the matrix every time
                        SpriteCache.getDefaultShader().bind();
                        SpriteCache.getDefaultShader().setUniformMatrix4("u_projectionViewMatrix", camera.mat);
                    }

                    queuedCacheIndices[layer].each(spriteCacheIndex -> {
                        Draw.flush();
                        SpriteCache sprites = caches[layer].get(spriteCacheIndex);
                        IntSeq cachesToDraw = queuedCacheDraws[layer].get(spriteCacheIndex);
                        sprites.begin(false);
                        cachesToDraw.each(sprites::draw);
                        sprites.end();
                    });
                });
            }
        }

        if(blockDrawCountDebug){
            blockDrawTotal.clear();
            blockDrawSprites.clear();
        }

        //draw most tile stuff
        boolean fog = state.rules.fog;
        boolean drawCracksLod = Lod.l3;
        TrackedSpriteBatch activeTsb = Core.batch instanceof TrackedSpriteBatch batch ? batch : null;
        TrackedSpriteBatch tsb = prof ? activeTsb : null;
        for(int i = 0; i < tileview.size; i++){
            Tile tile = tileview.items[i];
            Block block = tile.block();

            Building build = tile.build;

            if(Draw.z() != Layer.block) Draw.z(Layer.block);

            boolean visible = (!fog || build == null || !build.inFogTo(pteam));

            if(block != Blocks.air && (visible || build.wasVisible) && !ForkQoL.shouldHideDecorativeBlock(block)){
                if(blockDrawCountDebug) SpriteBatch.totalDrawCalls = 0;
                int sbBefore = tsb != null ? tsb.spriteDraws : 0;
                mindustry.mod.ModFaultQuarantine.runBlockDrawBase(block, tile);
                if(tsb != null){
                    int delta = tsb.spriteDraws - sbBefore;
                    if(delta > 0) RenderProfiler.addBlockSb(block, delta);
                }
                resetIfDirty(activeTsb);
                boolean drewExtra = false;

                if(block.customShadow){
                    Draw.z(Layer.block - 1);
                    block.drawShadow(tile);
                    drewExtra = true;
                }

                if(build != null){
                    if(visible){
                        build.visibleFlags |= (1L << pteam.id);
                        if(!build.wasVisible){
                            build.wasVisible = true;
                            updateShadow(build);
                            renderer.minimap.update(tile);
                            if(block.drawCached) build.recache();
                        }
                    }

                    if(drawCracksLod && build.damaged()){
                        Draw.z(Layer.blockCracks);
                        build.drawCracks();
                        drewExtra = true;
                    }

                    if(build.team != pteam && block.drawTeamOverlay){
                        Draw.z(Layer.block);
                        build.drawTeam();
                        drewExtra = true;
                    }
                }
                if(drewExtra) resetIfDirty(activeTsb);

                if(blockDrawCountDebug){
                    blockDrawTotal.increment(block, 1);
                    if(SpriteBatch.totalDrawCalls > 0) blockDrawSprites.increment(block, (int)SpriteBatch.totalDrawCalls);
                }
            }
        }

        if(blockDrawCountDebug && graphics.getFrameId() % 30 == 0){
            class Entry implements Comparable<Entry>{
                Block block;
                int amount;

                public Entry(Block block, int amount){
                    this.block = block;
                    this.amount = amount;
                }

                @Override
                public String toString(){
                    return block + ": " + amount + " (average: " + Strings.autoFixed((float)amount/blockDrawTotal.get(block), 1) + ")";
                }

                @Override
                public int compareTo(Entry entry){
                    return Integer.compare(amount, entry.amount);
                }
            }
            int total = 0;

            Seq<Entry> entries = new Seq<>();
            for(var v : blockDrawSprites){
                entries.add(new Entry(v.key, v.value));
                total += v.value;
            }
            entries.sort().reverse();
            Log.info("Draw calls:\n" + entries.toString("\n") + "\nTOTAL: " + total + "\n");
        }

        //draw overlay of extra cached tiles (they otherwise wouldn't draw cracks / status overlays)
        for(int i = 0; i < tileExtraCachedView.size; i++){
            Building build = tileExtraCachedView.items[i];

            boolean visible = !fog || !build.inFogTo(pteam);

            if(visible || build.wasVisible){
                if(visible){
                    build.visibleFlags |= (1L << pteam.id);
                    if(!build.wasVisible){
                        build.wasVisible = true;
                        updateShadow(build);
                        renderer.minimap.update(build.tile);
                        recacheBuilding(build.block.buildingCacheLayer, build.tile);
                    }
                }

                if(build.damaged() && Lod.l3){
                    Draw.z(Layer.blockCracks);
                    build.drawCracks();
                }
            }
        }

        if(prof){
            RenderProfiler.add(RenderProfiler.S_BLK_MAIN, System.nanoTime() - tBlocksStart);
            RenderProfiler.setCount(RenderProfiler.C_VIS_BLK, tileview.size);
        }

        if(renderer.drawStatus && Lod.l2){
            long tStatusStart = prof ? System.nanoTime() : 0L;
            for(int i = 0; i < tileWithConsumerView.size; i++){
                Building build = tileWithConsumerView.items[i];
                if(build.wasVisible){
                    //always guaranteed to be player team
                    build.drawStatus();
                }
            }
            if(prof) RenderProfiler.add(RenderProfiler.S_BLK_ST, System.nanoTime() - tStatusStart);
        }

        if(renderer.lights.enabled()){
            long tLightsStart = prof ? System.nanoTime() : 0L;
            //draw lights
            for(int i = 0; i < lightview.size; i++){
                Tile tile = lightview.items[i];
                Building entity = tile.build;

                if(entity != null){
                    entity.drawLight();
                }else if(tile.block().emitLight){
                    tile.block().drawEnvironmentLight(tile);
                }

                if(!tile.block().obstructsLight){
                    Floor floor = tile.floor();
                    Floor overlay = tile.overlay();

                    if(!floor.obstructsLight && overlay.emitLight){
                        overlay.drawEnvironmentLight(tile);
                    }
                    if(floor.forceDrawLight || (!overlay.obstructsLight && floor.emitLight)){
                        floor.drawEnvironmentLight(tile);
                    }
                }
            }
            if(prof) RenderProfiler.add(RenderProfiler.S_BLK_LT, System.nanoTime() - tLightsStart);
        }

        if(drawQuadtreeDebug){
            Draw.z(Layer.overlayUI);
            Lines.stroke(1f, Color.green);

            blockTree.intersect(camera.bounds(Tmp.r1), tile -> {
                Lines.rect(tile.getHitbox(Tmp.r2));
            });

            Draw.reset();
        }
    }

    public void updateShadow(Building build){
        if(build.tile == null) return;
        int size = build.block.size, of = build.block.sizeOffset, tx = build.tile.x, ty = build.tile.y;

        for(int x = 0; x < size; x++){
            for(int y = 0; y < size; y++){
                shadowEvents.add(world.tile(x + tx + of, y + ty + of));
            }
        }
    }

    public void updateShadowTile(Tile tile){
        shadowEvents.add(tile);
    }

    static class CacheChunk{
        SpriteCache[] caches = new SpriteCache[BuildingCacheLayer.amount];
        //index of cache variable in list of global sprite caches
        int[] spriteCacheIndices = new int[BuildingCacheLayer.amount];
        int[] cacheIds = new int[BuildingCacheLayer.amount];
        boolean[] dirty = new boolean[BuildingCacheLayer.amount];

        Team lastSeenTeam;

        {
            Arrays.fill(dirty, true);
        }
    }
}
