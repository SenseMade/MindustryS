package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.Texture.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import arc.util.pooling.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.entities.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.io.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.world.*;

import static mindustry.Vars.*;

public class MinimapRenderer{
    private static final float baseSize = 16f, updateInterval = 2f, mipmapInterval = 30f;
    public static final int DIRTY_CHUNK_TILES = 16;
    private static final Color BLOCK_COLORS_UNIT_FILL = new Color(0.28f, 0.305f, 0.355f, 1f);
    private static final float[][] UNIT_OUTLINE_DIRS = {
        {0.78f, 0.78f}, {-0.78f, 0.78f},
        {0.78f, -0.78f}, {-0.78f, -0.78f}
    };

    /** Number of outline offset quads drawn per non-vanilla minimap unit. */
    public static int unitOutlinePassCount(){
        return UNIT_OUTLINE_DIRS.length;
    }

    /** Returns unit outline offset in world units: 1px at 4px/tile, clamped to >= 1.15 screen px when zoomed out. */
    public static float computeUnitOutlineOffset(float scaleFactor){
        return Math.max(tilesize / (float)MinimapSpriteRenderer.PX_PER_TILE, scaleFactor * 1.15f);
    }

    /** Resolves the unscaled full unit icon for minimap rendering, falling back when unavailable. */
    public static @Nullable TextureRegion resolveMinimapUnitRegion(@Nullable UnitType type, @Nullable TextureRegion fallback){
        if(type != null && type.fullIcon != null && type.fullIcon.found()){
            return type.fullIcon;
        }
        return fallback;
    }

    private final Seq<Unit> units = new Seq<>();
    private Pixmap pixmap;
    private Texture texture;
    private TextureRegion region;
    private Rect rect = new Rect();
    private float zoom = 4;

    private IntSet updates = new IntSet();
    private final Bits dirtyChunks = new Bits();
    private @Nullable Pixmap chunkScratch;
    private int chunksX = 0, chunksY = 0;
    private float updateCounter = 0f;
    private boolean mipmapDirty = false;
    private float mipmapTimer = 0f;
    private int currentQuality = -1;
    private int pxPerTile = 1;

    /** Maps a tile coordinate to its dirty-chunk linear index. */
    public static int dirtyChunkIndex(int tileX, int tileY, int chunksX){
        return (tileY / DIRTY_CHUNK_TILES) * chunksX + (tileX / DIRTY_CHUNK_TILES);
    }

    /** Computes the clamped pixel X origin for uploading a {@code DIRTY_CHUNK_TILES}-wide chunk into the minimap texture. */
    public static int chunkUploadOriginX(int chunkX, int mapWidthTiles, int pxPerTile){
        int chunkPx = DIRTY_CHUNK_TILES * pxPerTile;
        int totalPx = mapWidthTiles * pxPerTile;
        int px0 = chunkX * chunkPx;
        if(totalPx <= chunkPx) return 0;
        return Math.min(px0, totalPx - chunkPx);
    }

    /** Computes the clamped inverted-Y pixel origin for uploading a {@code DIRTY_CHUNK_TILES}-tall chunk into the minimap texture. */
    public static int chunkUploadOriginY(int chunkY, int mapHeightTiles, int pxPerTile){
        int chunkPx = DIRTY_CHUNK_TILES * pxPerTile;
        int totalPx = mapHeightTiles * pxPerTile;
        int ty1 = Math.min((chunkY + 1) * DIRTY_CHUNK_TILES, mapHeightTiles);
        int py0 = (mapHeightTiles - ty1) * pxPerTile;
        if(totalPx <= chunkPx) return 0;
        return Math.min(py0, totalPx - chunkPx);
    }

    public MinimapRenderer(){
        Events.on(AtlasPackEvent.class, e -> MinimapSpriteRenderer.bakeFromPacker(e.multiPacker));

        Events.on(WorldLoadEvent.class, event -> {
            reset();
            updateAll();
        });

        Events.on(TileChangeEvent.class, event -> {
            if(!ui.editor.isShown()){
                update(event.tile);

                //update floor below block.
                if(event.tile.block().solid && event.tile.y > 0 && event.tile.isCenter()){
                    event.tile.getLinkedTiles(t -> {
                        Tile tile = world.tile(t.x, t.y - 1);
                        if(tile != null && tile.block() == Blocks.air){
                            update(tile);
                        }
                    });
                }
            }
        });

        Events.on(TilePreChangeEvent.class, e -> {
            //update floor below a *recently removed* block.
            if(e.tile.block().solid && e.tile.y > 0){
                Tile tile = world.tile(e.tile.x, e.tile.y - 1);
                if(tile.block() == Blocks.air){
                    Time.run(0f, () -> update(tile));
                }
            }
            if(pxPerTile > 1){
                Time.run(0f, () -> markWithNeighbors(e.tile));
            }
        });

        Events.on(BuildTeamChangeEvent.class, event -> update(event.build.tile));
    }

    public void update(){
        //updates are batched to occur every 2 frames
        if((updateCounter += Time.delta) >= updateInterval){
            updateCounter %= updateInterval;

            if(!updates.isEmpty()){
                if(pixmap == null || texture == null || pixmap.isDisposed() || texture.isDisposed()){
                    updates.clear();
                    return;
                }

                if(pxPerTile == 1){
                    if(updates.size <= 16){
                        updates.each(pos -> {
                            Tile tile = world.tile(pos);
                            if(tile == null) return;

                            int color = colorFor(tile);
                            pixmap.set(tile.x, pixmap.height - 1 - tile.y, color);

                            Pixmaps.drawPixel(texture, tile.x, pixmap.height - 1 - tile.y, color);
                        });
                    }else{
                        dirtyChunks.clear();
                        int[] dirtyCount = {0};
                        updates.each(pos -> {
                            Tile tile = world.tile(pos);
                            if(tile == null) return;

                            int color = colorFor(tile);
                            pixmap.set(tile.x, pixmap.height - 1 - tile.y, color);
                            int cIdx = dirtyChunkIndex(tile.x, tile.y, chunksX);
                            if(!dirtyChunks.get(cIdx)){
                                dirtyChunks.set(cIdx);
                                dirtyCount[0]++;
                            }
                        });
                        uploadDirtyChunks(dirtyCount[0]);
                    }
                }else{
                    MinimapSpriteRenderer.ensureStampsBaked();
                    dirtyChunks.clear();
                    int[] dirtyCount = {0};
                    updates.each(pos -> {
                        Tile tile = world.tile(pos);
                        if(tile == null) return;

                        MinimapSpriteRenderer.renderTile4x(pixmap, world.tiles, tile, currentQuality, true);
                        int cIdx = dirtyChunkIndex(tile.x, tile.y, chunksX);
                        if(!dirtyChunks.get(cIdx)){
                            dirtyChunks.set(cIdx);
                            dirtyCount[0]++;
                        }
                    });

                    if(dirtyCount[0] > 0){
                        uploadDirtyChunks(dirtyCount[0]);
                        mipmapDirty = true;
                    }
                }

                updates.clear();
            }
        }

        if(mipmapDirty && pxPerTile > 1 && texture != null && !texture.isDisposed()){
            mipmapTimer += Time.delta;
            if(mipmapTimer >= mipmapInterval){
                mipmapDirty = false;
                mipmapTimer = 0f;
                if(Core.gl20 != null){
                    texture.bind();
                    Core.gl20.glGenerateMipmap(Gl.texture2d);
                }
            }
        }
    }

    public Pixmap getPixmap(){
        return pixmap;
    }

    public @Nullable Texture getTexture(){
        return texture;
    }

    public void zoomBy(float amount){
        zoom += amount;
        setZoom(zoom);
    }

    public void setZoom(float amount){
        zoom = Mathf.clamp(amount, 1f, Math.min(world.width(), world.height()) / baseSize / 2f);
    }

    public float getZoom(){
        return zoom;
    }

    public void rebuildForQualityChange(){
        if(world == null || world.tiles == null || world.width() <= 0 || world.height() <= 0) return;
        if(state != null && state.isGame()){
            float prevZoom = zoom;
            reset();
            setZoom(prevZoom);
            updateAll();
        }
    }

    public @Nullable Pixmap createThumbnailPixmap(int maxDim){
        Pixmap raw = null;
        if(currentQuality == ForkQoL.MINIMAP_DETAILED_SPRITES && pxPerTile == MinimapSpriteRenderer.PX_PER_TILE
            && pixmap != null && !pixmap.isDisposed()){
            raw = pixmap.copy();
        }else if(world != null && world.tiles != null && world.width() > 0 && world.height() > 0){
            raw = MinimapSpriteRenderer.renderTilesRaw(world.tiles, state != null && state.isGame());
        }
        if(raw == null){
            return null;
        }
        if(state != null && state.isGame() && world != null && Groups.unit != null && Groups.unit.size() > 0){
            MinimapSpriteRenderer.renderUnits4x(raw, world.width(), world.height(), Groups.unit, player != null ? player.team() : null);
        }
        return MinimapSpriteRenderer.capPixmap(raw, maxDim);
    }

    private void uploadDirtyChunks(int dirtyCount){
        if(dirtyCount <= 0 || pixmap == null || texture == null) return;
        int totalChunks = Math.max(1, chunksX * chunksY);
        int chunkPx = DIRTY_CHUNK_TILES * pxPerTile;

        // If map is smaller than one chunk or most chunks are dirty, do a single full upload
        if(pixmap.width < chunkPx || pixmap.height < chunkPx || dirtyCount * 2 >= totalChunks || chunkScratch == null || chunkScratch.isDisposed()){
            texture.draw(pixmap);
            dirtyChunks.clear();
            return;
        }

        int mw = world.width();
        int mh = world.height();
        for(int idx = dirtyChunks.nextSetBit(0); idx >= 0; idx = dirtyChunks.nextSetBit(idx + 1)){
            int cx = idx % chunksX;
            int cy = idx / chunksX;
            int px0 = chunkUploadOriginX(cx, mw, pxPerTile);
            int py0 = chunkUploadOriginY(cy, mh, pxPerTile);
            chunkScratch.draw(pixmap, 0, 0, px0, py0, chunkPx, chunkPx);
            texture.draw(chunkScratch, px0, py0);
        }
        dirtyChunks.clear();
    }

    public void reset(){
        updates.clear();
        dirtyChunks.clear();
        mipmapDirty = false;
        mipmapTimer = 0f;
        if(pixmap != null){
            pixmap.dispose();
        }
        if(chunkScratch != null){
            chunkScratch.dispose();
            chunkScratch = null;
        }
        if(texture != null){
            texture.dispose();
        }
        currentQuality = ForkQoL.minimapQuality;
        pxPerTile = currentQuality == ForkQoL.MINIMAP_VANILLA ? 1 : MinimapSpriteRenderer.PX_PER_TILE;
        if(pxPerTile > 1 && maxTextureSize > 0 && (world.width() * pxPerTile > maxTextureSize || world.height() * pxPerTile > maxTextureSize)){
            pxPerTile = 1;
        }
        chunksX = Math.max(1, (world.width() + DIRTY_CHUNK_TILES - 1) / DIRTY_CHUNK_TILES);
        chunksY = Math.max(1, (world.height() + DIRTY_CHUNK_TILES - 1) / DIRTY_CHUNK_TILES);
        setZoom(4f);
        pixmap = new Pixmap(world.width() * pxPerTile, world.height() * pxPerTile);
        int chunkPx = DIRTY_CHUNK_TILES * pxPerTile;
        if(pixmap.width >= chunkPx && pixmap.height >= chunkPx){
            chunkScratch = new Pixmap(chunkPx, chunkPx);
        }
        texture = new Texture(pixmap, pxPerTile > 1);
        if(pxPerTile > 1){
            texture.setFilter(TextureFilter.mipMapLinearLinear, TextureFilter.nearest);
        }else{
            texture.setFilter(TextureFilter.nearest, TextureFilter.nearest);
        }
        region = new TextureRegion(texture);
    }

    public void drawEntities(float x, float y, float w, float h, boolean fullView){

        if(ForkQoL.minimapShowUnits){
            if(!fullView){
                updateUnitArray();
            }else{
                units.clear();
                Groups.unit.copy(units);
            }
        }else{
            units.clear();
        }

        float sz = baseSize * zoom;
        float dx = (Core.camera.position.x / tilesize);
        float dy = (Core.camera.position.y / tilesize);
        dx = Mathf.clamp(dx, sz, world.width() - sz);
        dy = Mathf.clamp(dy, sz, world.height() - sz);

        rect.set((dx - sz) * tilesize, (dy - sz) * tilesize, sz * 2 * tilesize, sz * 2 * tilesize);

        Tmp.m2.set(Draw.trans());

        float scaleFactor;
        var trans = Tmp.m1.idt();
        trans.translate(x, y);
        if(!fullView){
            trans.scl(Tmp.v1.set(scaleFactor = w / rect.width, h / rect.height));
            trans.translate(-rect.x, -rect.y);
        }else{
            trans.scl(Tmp.v1.set(scaleFactor = w / world.unitWidth(), h / world.unitHeight()));
        }
        trans.translate(tilesize / 2f, tilesize / 2f);
        Draw.trans(trans);

        scaleFactor = 1f / scaleFactor;

        if(ForkQoL.minimapShowUnits){
            boolean useFog = state.rules.fog;
            mindustry.game.Team viewerTeam = player != null ? player.team() : null;
            if(currentQuality == ForkQoL.MINIMAP_VANILLA){
                float scale = Scl.scl(1f) * tilesize * 3;
                Draw.color();
                for(int uIdx = 0, uLen = units.size; uIdx < uLen; uIdx++){
                    Unit unit = units.get(uIdx);
                    if((useFog && viewerTeam != null && unit.inFogTo(viewerTeam)) || !unit.type.drawMinimap) continue;

                    var region = unit.icon();
                    Draw.mixcol(unit.team.color, 1f);
                    Draw.rect(region, unit.x, unit.y, scale, scale * (float)region.height / region.width, unit.rotation() - 90);
                }
                Draw.mixcol();
            }else{
                if(units.size > 1){
                    units.sort(MinimapSpriteRenderer.UNIT_DRAW_ORDER);
                }
                float outline = computeUnitOutlineOffset(scaleFactor);
                boolean blockColorsMode = currentQuality == ForkQoL.MINIMAP_BLOCK_COLORS;
                float minCellWorldW = scaleFactor * 8f;
                float minOutlineWorldW = fullView ? 0f : scaleFactor * 3.5f;

                for(int uIdx = 0, uLen = units.size; uIdx < uLen; uIdx++){
                    Unit unit = units.get(uIdx);
                    if((useFog && viewerTeam != null && unit.inFogTo(viewerTeam)) || !unit.type.drawMinimap) continue;

                    boolean usingFullIcon = unit.type.fullIcon != null && unit.type.fullIcon.found();
                    TextureRegion region = resolveMinimapUnitRegion(unit.type, unit.icon());
                    if(region == null || !region.found()) continue;

                    float uw = region.width * region.scl();
                    float uh = region.height * region.scl();
                    if(uw <= 0f || uh <= 0f){
                        uw = uh = Math.max(1f, unit.hitSize);
                    }
                    float rot = unit.rotation() - 90f;

                    Draw.color();
                    if(uw >= minOutlineWorldW){
                        Draw.mixcol(unit.team.color, 1f);
                        for(int i = 0; i < UNIT_OUTLINE_DIRS.length; i++){
                            float[] dir = UNIT_OUTLINE_DIRS[i];
                            Draw.rect(region, unit.x + dir[0] * outline, unit.y + dir[1] * outline, uw, uh, rot);
                        }
                    }

                    if(blockColorsMode){
                        Draw.mixcol(uw >= minOutlineWorldW ? BLOCK_COLORS_UNIT_FILL : unit.team.color, 1f);
                        Draw.rect(region, unit.x, unit.y, uw, uh, rot);
                    }else{
                        Draw.mixcol();
                        Draw.rect(region, unit.x, unit.y, uw, uh, rot);

                        if(usingFullIcon && uw >= minCellWorldW && unit.type.drawCell && unit.type.cellRegion != null && unit.type.cellRegion.found()){
                            TextureRegion cell = unit.type.cellRegion;
                            float cw = cell.width * cell.scl();
                            float ch = cell.height * cell.scl();
                            if(cw > 0f && ch > 0f){
                                Draw.color(unit.team.color);
                                Draw.rect(cell, unit.x, unit.y, cw, ch, rot);
                            }
                        }
                    }
                }
                Draw.color();
                Draw.mixcol();
            }
        }

        if(fullView){
            for(Player player : Groups.player){
                if(!player.dead() && net.active()){
                    drawLabel(player.x, player.y, player.name, player.color, scaleFactor);
                }
                if(player.pingTime > 0f && renderer.showPings){

                    float rad = 12f;

                    Draw.color(Tmp.c1.set(player.color).mul(Color.darkGray));
                    Lines.stroke(Scl.scl(scaleFactor * 9f));
                    Lines.poly(player.pingX, player.pingY, 4, scaleFactor * rad, 0f);

                    Fill.poly(player.pingX, player.pingY + scaleFactor * 30f, 3, scaleFactor * 16f, -90f);

                    Draw.color(player.color);
                    Lines.stroke(Scl.scl(scaleFactor * 3f));
                    Lines.poly(player.pingX, player.pingY, 4, scaleFactor * rad, 0f);

                    Fill.poly(player.pingX, player.pingY + scaleFactor * 30f, 3, scaleFactor * 10f, -90f);

                    if(player.pingText != null){
                        drawLabel(player.pingX, player.pingY + scaleFactor * 65f, player.name, player.color, scaleFactor * 0.7f, false);
                        drawLabel(player.pingX, player.pingY + scaleFactor * 50f, player.pingText, Color.white, scaleFactor, false);
                    }else{
                        drawLabel(player.pingX, player.pingY + scaleFactor * 50f, player.name, player.color, scaleFactor, false);
                    }

                    Draw.color();
                }
            }
        }

        Draw.reset();

        if(state.rules.fog){
            if(fullView){
                float z = zoom;
                //max zoom out fixes everything, somehow?
                setZoom(99999f);
                getRegion();
                zoom = z;
            }
            Draw.shader(Shaders.fog);
            Texture staticTex = renderer.fog.getStaticTexture(), dynamicTex = renderer.fog.getDynamicTexture();

            //crisp pixels
            dynamicTex.setFilter(TextureFilter.nearest);

            Tmp.tr1.set(dynamicTex);
            Tmp.tr1.set(0f, 1f, 1f, 0f);

            float wf = world.width() * tilesize;
            float hf = world.height() * tilesize;

            Draw.color(state.rules.dynamicColor, Float.isNaN(state.rules.dynamicColor.a) ? 0.5f : Math.max(0.5f, state.rules.dynamicColor.a));
            Draw.rect(Tmp.tr1, wf / 2, hf / 2, wf, hf);

            if(state.rules.staticFog){
                staticTex.setFilter(TextureFilter.nearest);

                Tmp.tr1.texture = staticTex;
                //must be black to fit with borders
                Draw.color(0f, 0f, 0f, 1f);
                Draw.rect(Tmp.tr1, wf / 2, hf / 2, wf, hf);
            }

            Draw.color();
            Draw.shader();
        }

        //TODO might be useful in the standard minimap too
        if(fullView){
            drawSpawns();

            if(!mobile){
                //draw bounds for camera - not drawn on mobile because you can't shift it by tapping anyway
                Rect r = Core.camera.bounds(Tmp.r1);
                Lines.stroke(Scl.scl(3f) * scaleFactor);
                Draw.color(Pal.accent);
                Lines.rect(r.x, r.y, r.width, r.height);
                Draw.reset();
            }
        }

        LongSeq indicators = control.indicators.list();
        float fin = ((Time.globalTime / 30f) % 1f);
        float rad = fin * 5f + tilesize - 2f;
        Lines.stroke(Scl.scl((1f - fin) * 4f + 0.5f));

        for(int i = 0; i < indicators.size; i++){
            long ind = indicators.items[i];
            int
                pos = Indicator.pos(ind),
                ix = Point2.x(pos),
                iy = Point2.y(pos);
            float time = Indicator.time(ind), offset = 0f;

            //fix multiblock offset - this is suboptimal
            Building build = world.build(pos);
            if(build != null){
                offset = build.block.offset / tilesize;
            }

            Draw.color(Color.orange, Color.scarlet, Mathf.clamp(time / 70f));

            Lines.square((ix + 0.5f + offset) * tilesize, (iy + 0.5f + offset) * tilesize, rad);
        }

        Draw.reset();

        //TODO autoscale markers
        state.rules.objectives.eachRunning(obj -> {
            for(var marker : obj.markers){
                if(marker.minimap != -1){
                    marker.draw(1);
                }
            }
        });
        for(var marker : state.markers.mapMarkers){
            marker.draw(1);
        }
        if(ui != null && ui.sidebarfrag != null && ui.sidebarfrag.hasAnyActiveWatchlistTarget()){
            ui.sidebarfrag.drawStickerMinimapHighlights(scaleFactor);
        }
        Draw.reset();

        Draw.trans(Tmp.m2);
    }

    public void drawSpawns(){
        if(state.rules.hideSpawns || !state.hasSpawns() || !state.rules.waves) return;

        TextureRegion icon = Icon.units.getRegion();

        Lines.stroke(Scl.scl(3f));

        Draw.color(state.rules.waveTeam.color, Tmp.c2.set(state.rules.waveTeam.color).value(1.2f), Mathf.absin(Time.time, 16f, 1f));

        float rad = state.rules.dropZoneRadius;
        float curve = Mathf.curve(Time.time % 240f, 120f, 240f);

        for(Tile tile : spawner.getSpawns()){
            float tx = tile.worldx();
            float ty = tile.worldy();

            Draw.rect(icon, tx, ty, icon.width, icon.height);
            Lines.circle(tx, ty, rad);
            if(curve > 0f) Lines.circle(tx, ty, rad * Interp.pow3Out.apply(curve));
        }

        Draw.reset();
    }

    public @Nullable TextureRegion getRegion(){
        if(texture == null) return null;

        float sz = Mathf.clamp(baseSize * zoom, baseSize, Math.min(world.width(), world.height()));
        float dx = (Core.camera.position.x / tilesize);
        float dy = (Core.camera.position.y / tilesize);
        dx = Mathf.clamp(dx, sz, world.width() - sz);
        dy = Mathf.clamp(dy, sz, world.height() - sz);
        float invWorldWidth = 1f / Math.max(1, world.width());
        float invWorldHeight = 1f / Math.max(1, world.height());
        float x = dx - sz, y = world.height() - dy - sz, width = sz * 2, height = sz * 2;
        region.set(x * invWorldWidth, y * invWorldHeight, (x + width) * invWorldWidth, (y + height) * invWorldHeight);
        return region;
    }

    public void updateAll(){
        if(pixmap == null || texture == null || pixmap.isDisposed() || texture.isDisposed()) return;
        if(pxPerTile == 1){
            for(Tile tile : world.tiles){
                pixmap.set(tile.x, pixmap.height - 1 - tile.y, colorFor(tile));
            }
            texture.draw(pixmap);
        }else{
            MinimapSpriteRenderer.ensureStampsBaked();
            for(Tile tile : world.tiles){
                MinimapSpriteRenderer.renderTile4x(pixmap, world.tiles, tile, currentQuality, true);
            }
            texture.draw(pixmap);
            mipmapDirty = false;
            mipmapTimer = 0f;
            if(Core.gl20 != null){
                texture.bind();
                Core.gl20.glGenerateMipmap(Gl.texture2d);
            }
        }
    }

    public void update(Tile tile){
        if(world.isGenerating() || !state.isGame()) return;

        if(tile.build != null && tile.isCenter()){
            tile.getLinkedTiles(other -> {
                if(!other.isCenter()){
                    if(pxPerTile > 1){
                        markWithNeighbors(other);
                    }else{
                        updatePixel(other);
                    }
                }

                if(tile.block().solid && other.y > 0){
                    Tile low = world.tile(other.x, other.y - 1);
                    if(!low.solid()){
                        updatePixel(low);
                    }
                }
            });
        }

        if(pxPerTile > 1){
            markWithNeighbors(tile);
        }else{
            updatePixel(tile);
        }
    }

    private void markWithNeighbors(Tile tile){
        if(tile == null || world == null || world.tiles == null) return;
        for(int dy = -1; dy <= 1; dy++){
            int ny = tile.y + dy;
            if(ny < 0 || ny >= world.height()) continue;
            for(int dx = -1; dx <= 1; dx++){
                int nx = tile.x + dx;
                if(nx < 0 || nx >= world.width()) continue;
                updates.add(Point2.pack(nx, ny));
            }
        }
    }

    public void updatePixel(Tile tile){
        updates.add(tile.pos());
    }

    public void updateUnitArray(){
        float sz = baseSize * zoom;
        float dx = (Core.camera.position.x / tilesize);
        float dy = (Core.camera.position.y / tilesize);
        dx = Mathf.clamp(dx, sz, world.width() - sz);
        dy = Mathf.clamp(dy, sz, world.height() - sz);

        units.clear();
        Units.nearby((dx - sz) * tilesize, (dy - sz) * tilesize, sz * 2 * tilesize, sz * 2 * tilesize, units::add);
    }

    private Block realBlock(Tile tile){
        //TODO doesn't work properly until player goes and looks at block
        return tile.build == null ? tile.block() : state.rules.fog && !tile.build.wasVisible ? Blocks.air : tile.block();
    }

    private int colorFor(Tile tile){
        if(tile == null) return 0;
        Block real = realBlock(tile);
        int bc = real.minimapColor(tile);
        if(bc == 0 && tile.block() == Blocks.air && tile.overlay() == Blocks.air) bc = tile.floor().minimapColor(tile);

        Color color = Tmp.c1.set(bc == 0 ? MapIO.colorFor(real, tile.floor(), tile.overlay(), tile.team()) : bc);
        color.mul(1f - Mathf.clamp(world.getDarkness(tile.x, tile.y) / 4f));

        if(real == Blocks.air && tile.y < world.height() - 1 && realBlock(world.tile(tile.x, tile.y + 1)).solid){
            color.mul(0.7f);
        }else if(tile.floor().isLiquid && (tile.y >= world.height() - 1 || !world.tile(tile.x, tile.y + 1).floor().isLiquid)){
            color.mul(0.84f, 0.84f, 0.9f, 1f);
        }

        return color.rgba();
    }

    public void drawLabel(float x, float y, String text, Color color, float scaleFactor){
        drawLabel(x, y, text, color ,scaleFactor, true);
    }

    public void drawLabel(float x, float y, String text, Color color, float scaleFactor, boolean bg){
        Font font = Fonts.outline;
        GlyphLayout l = Pools.obtain(GlyphLayout.class, GlyphLayout::new);
        boolean ints = font.usesIntegerPositions();
        font.getData().setScale(1 / 1.25f / Scl.scl(1f) * scaleFactor * 1f);
        font.setUseIntegerPositions(false);

        l.setText(font, text, color, 90f * scaleFactor, Align.left, false);

        if(bg){
            float margin = 3f * scaleFactor;
            Draw.color(0f, 0f, 0f, 0.2f);
            Fill.rect(x, y + l.height/2f - l.height/2f, l.width + margin, l.height + margin);
            Draw.color();
        }

        font.setColor(color);
        font.draw(text, x - l.width/2f, y + l.height/2f, 90f * scaleFactor, Align.left, false);
        font.setUseIntegerPositions(ints);

        font.getData().setScale(1f);

        Pools.free(l);
    }
}
