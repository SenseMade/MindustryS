package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.io.*;
import mindustry.type.*;
import mindustry.world.*;
import java.util.Comparator;

import static mindustry.Vars.*;

/**
 * Renders 4px/tile minimap tiles and always-detailed 4px/tile thumbnails with
 * combined adjacent team outlines and optional pre-baked downsampled block sprites.
 */
public final class MinimapSpriteRenderer{
    public static final int PX_PER_TILE = 4;
    public static final int THUMBNAIL_MAX_DIM = 1024;

    private static final IntMap<BlockStamp> stamps = new IntMap<>();
    private static final IntMap<UnitStamp> unitStamps = new IntMap<>();
    private static boolean bakedFromPacker = false;
    private static boolean bakedFromAtlas = false;

    /** Shared minimap/thumbnail draw ordering: ground < flying, non-boss < boss, smaller < larger, id. */
    public static final Comparator<Unit> UNIT_DRAW_ORDER = (a, b) -> {
        if(a == b) return 0;
        if(a == null) return -1;
        if(b == null) return 1;
        boolean af = a.isFlying(), bf = b.isFlying();
        if(af != bf) return af ? 1 : -1;
        boolean ab = a.isBoss(), bb = b.isBoss();
        if(ab != bb) return ab ? 1 : -1;
        int cmp = Float.compare(a.hitSize, b.hitSize);
        if(cmp != 0) return cmp;
        return Integer.compare(a.id, b.id);
    };

    private MinimapSpriteRenderer(){
    }

    public static final class BlockStamp{
        public final int dim;
        public final int[] rgba;
        public final @Nullable byte[] teamW0, teamW1, teamW2;

        public BlockStamp(int dim, int[] rgba){
            this(dim, rgba, null, null, null);
        }

        public BlockStamp(int dim, int[] rgba, @Nullable byte[] teamW0, @Nullable byte[] teamW1, @Nullable byte[] teamW2){
            this.dim = dim;
            this.rgba = rgba;
            this.teamW0 = teamW0;
            this.teamW1 = teamW1;
            this.teamW2 = teamW2;
        }
    }

    private static final class UnitStamp{
        final int width, height;
        final float worldWidth, worldHeight;
        final int[] rgba;
        final @Nullable byte[] cellAlpha;
        final @Nullable byte[] cellLuma;

        UnitStamp(int width, int height, float worldWidth, float worldHeight, int[] rgba, @Nullable byte[] cellAlpha, @Nullable byte[] cellLuma){
            this.width = width;
            this.height = height;
            this.worldWidth = worldWidth;
            this.worldHeight = worldHeight;
            this.rgba = rgba;
            this.cellAlpha = cellAlpha;
            this.cellLuma = cellLuma;
        }
    }

    /** Clears all cached sprite stamps so they will be re-baked on next use. */
    public static synchronized void clearCache(){
        stamps.clear();
        unitStamps.clear();
        bakedFromPacker = false;
        bakedFromAtlas = false;
    }

    /**
     * Extracts downsampled 4px/tile stamps for all synthetic blocks directly from the
     * {@link MultiPacker} during {@code AtlasPackEvent} (safe even when mods dispose atlas pixmaps).
     */
    public static synchronized void bakeFromPacker(@Nullable MultiPacker packer){
        if(packer == null || content == null) return;
        stamps.clear();
        unitStamps.clear();
        Seq<Block> blocks = content.blocks();
        for(int i = 0; i < blocks.size; i++){
            Block block = blocks.get(i);
            if(block == null || (!block.synthetic() && !block.hasBuilding())) continue;
            PixmapRegion pr = findPackedRegion(packer, block);
            if(pr != null && pr.pixmap != null && !pr.pixmap.isDisposed() && pr.width > 0 && pr.height > 0){
                int dim = Math.max(1, block.size) * PX_PER_TILE;
                PixmapRegion teamPr = packer.getPacked(block.name + "-team");
                stamps.put(block.id, bakeBlockStamp(pr, teamPr, dim));
            }
        }
        Seq<UnitType> units = content.units();
        for(int i = 0; i < units.size; i++){
            UnitType unit = units.get(i);
            if(unit == null || !unit.drawMinimap) continue;
            PixmapRegion pr = findPackedUnitRegion(packer, unit);
            if(pr != null && pr.pixmap != null && !pr.pixmap.isDisposed() && pr.width > 0 && pr.height > 0){
                PixmapRegion cellPr = unit.drawCell ? findPackedUnitCellRegion(packer, unit) : null;
                unitStamps.put(unit.id, bakeUnitStamp(pr, cellPr));
            }
        }
        bakedFromPacker = true;
    }

    private static @Nullable PixmapRegion findPackedUnitRegion(MultiPacker packer, UnitType unit){
        PixmapRegion pr = packer.getPacked("unit-" + unit.name + "-full");
        if(pr != null) return pr;
        pr = packer.getPacked(unit.name + "-full");
        if(pr != null) return pr;
        return packer.getPacked(unit.name);
    }

    private static @Nullable PixmapRegion findPackedUnitCellRegion(MultiPacker packer, UnitType unit){
        PixmapRegion pr = packer.getPacked(unit.name + "-cell");
        if(pr != null) return pr;
        return packer.getPacked("power-cell");
    }

    private static @Nullable PixmapRegion findPackedRegion(MultiPacker packer, Block block){
        PixmapRegion pr;
        if(block.fullOverride != null && !block.fullOverride.isEmpty()){
            pr = packer.getPacked(block.fullOverride);
            if(pr != null) return pr;
        }
        pr = packer.getPacked("block-" + block.name + "-full");
        if(pr != null) return pr;
        pr = packer.getPacked(block.name + "-full");
        if(pr != null) return pr;
        pr = packer.getPacked(block.name);
        if(pr != null) return pr;
        pr = packer.getPacked("block-" + block.name);
        if(pr != null) return pr;
        pr = packer.getPacked(block.name + "1");
        if(pr != null) return pr;
        return packer.getPacked("block-" + block.name + "-ui");
    }

    /**
     * Read-only scoped session for decoding {@link TextureAtlas.AtlasRegion} pixels without mutating
     * {@link TextureAtlas#getPixmaps()} or {@link TextureAtlas.AtlasRegion#pixmapRegion}, and without
     * ever disposing pixmaps owned by live textures (such as {@link UI#packer}'s font atlas pages
     * whose {@link PixmapTextureData} has {@code disposePixmap() == false}).
     */
    static final class AtlasPixmapSession implements AutoCloseable{
        private final @Nullable ObjectMap<Texture, Pixmap> atlasPixmaps;
        private final ObjectMap<Texture, Pixmap> pageCache = new ObjectMap<>();
        private final ObjectSet<Texture> failedTextures = new ObjectSet<>();
        private final Seq<Pixmap> ownedPixmaps = new Seq<>();

        AtlasPixmapSession(@Nullable TextureAtlas atlas){
            this.atlasPixmaps = atlas != null ? atlas.getPixmaps() : null;
        }

        @Nullable PixmapRegion read(@Nullable TextureAtlas.AtlasRegion region){
            if(region == null || region.width <= 0 || region.height <= 0) return null;

            // Borrow if the region already carries a live PixmapRegion, without mutating it.
            if(region.pixmapRegion != null && region.pixmapRegion.pixmap != null && !region.pixmapRegion.pixmap.isDisposed()){
                return region.pixmapRegion;
            }

            Texture tex = region.texture;
            if(tex == null || failedTextures.contains(tex)) return null;

            Pixmap page = pageCache.get(tex);
            if(page == null){
                page = resolveTexturePixmap(tex);
                if(page == null || page.isDisposed()){
                    failedTextures.add(tex);
                    return null;
                }
                pageCache.put(tex, page);
            }

            if(page.isDisposed()) return null;
            int rx = region.getX();
            int ry = region.getY();
            if(rx < 0 || ry < 0 || rx + region.width > page.width || ry + region.height > page.height){
                return null;
            }
            return new PixmapRegion(page, rx, ry, region.width, region.height);
        }

        private @Nullable Pixmap resolveTexturePixmap(Texture tex){
            // 1. Borrow if TextureAtlas already has a live Pixmap cached for this texture.
            if(atlasPixmaps != null){
                Pixmap cached = atlasPixmaps.get(tex);
                if(cached != null && !cached.isDisposed()){
                    return cached;
                }
            }

            TextureData data = tex.getTextureData();
            if(data == null || data.isCustom()) return null;

            // Only dispose pixmaps that TextureData freshly allocated for the caller (e.g. FileTextureData).
            // Never dispose a PixmapTextureData's backing Pixmap or any Pixmap owned by UI.packer.
            boolean callerOwns = shouldDisposeDecodedPixmap(data);

            // Guard against consuming a FileTextureData that still holds an unuploaded prepared Pixmap.
            if(callerOwns && data.isPrepared()) return null;

            Pixmap decoded = data.getPixmap();
            if(decoded == null || decoded.isDisposed()) return null;

            if(callerOwns && !isUiPackerPixmap(decoded)){
                ownedPixmaps.add(decoded);
            }
            return decoded;
        }

        static boolean shouldDisposeDecodedPixmap(@Nullable TextureData data){
            if(data == null || data.isCustom()) return false;
            if(data instanceof PixmapTextureData) return false;
            return data.disposePixmap();
        }

        private static boolean isUiPackerPixmap(Pixmap pixmap){
            if(UI.packer == null) return false;
            Seq<PixmapPacker.Page> pages = UI.packer.getPages();
            if(pages == null) return false;
            for(int i = 0; i < pages.size; i++){
                PixmapPacker.Page page = pages.get(i);
                if(page != null && page.getPixmap() == pixmap){
                    return true;
                }
            }
            return false;
        }

        @Override
        public void close(){
            for(int i = 0; i < ownedPixmaps.size; i++){
                Pixmap pixmap = ownedPixmaps.get(i);
                if(pixmap != null && !pixmap.isDisposed()){
                    try{
                        pixmap.dispose();
                    }catch(Throwable ignored){
                    }
                }
            }
            ownedPixmaps.clear();
            pageCache.clear();
            failedTextures.clear();
        }
    }

    /**
     * Lazily bakes 4px/tile block sprite stamps from {@code Core.atlas} if not already baked
     * from {@link MultiPacker}. Decodes file-backed atlas pages through an isolated read-only
     * {@link AtlasPixmapSession} so {@code Core.atlas}, {@code AtlasRegion.pixmapRegion}, and
     * live shared pixmaps (such as {@link UI#packer}'s font atlas) are never mutated or disposed.
     */
    public static synchronized void ensureStampsBaked(){
        if(Vars.headless || Core.atlas == null || content == null) return;
        if(bakedFromAtlas || bakedFromPacker) return;
        bakedFromAtlas = true;

        try(AtlasPixmapSession reader = new AtlasPixmapSession(Core.atlas)){
            Seq<Block> blocks = content.blocks();
            for(int i = 0; i < blocks.size; i++){
                Block block = blocks.get(i);
                if(block == null || (!block.synthetic() && !block.hasBuilding())) continue;
                if(stamps.containsKey(block.id)) continue;

                TextureRegion reg = null;
                if(block.fullIcon != null && block.fullIcon.found()){
                    reg = block.fullIcon;
                }else if(block.uiIcon != null && block.uiIcon.found()){
                    reg = block.uiIcon;
                }

                if(reg instanceof TextureAtlas.AtlasRegion at){
                    try{
                        PixmapRegion pr = reader.read(at);
                        if(pr != null && pr.pixmap != null && !pr.pixmap.isDisposed() && pr.width > 0 && pr.height > 0){
                            int dim = Math.max(1, block.size) * PX_PER_TILE;
                            PixmapRegion teamPr = null;
                            if(block.teamRegion instanceof TextureAtlas.AtlasRegion tat && tat.found()){
                                try{
                                    teamPr = reader.read(tat);
                                }catch(Throwable ignored){
                                }
                            }
                            stamps.put(block.id, bakeBlockStamp(pr, teamPr, dim));
                        }
                    }catch(Throwable ignored){
                    }
                }
            }

            Seq<UnitType> units = content.units();
            for(int i = 0; i < units.size; i++){
                UnitType unit = units.get(i);
                if(unit == null || !unit.drawMinimap) continue;
                if(unitStamps.containsKey(unit.id)) continue;

                boolean usingFull = unit.fullIcon != null && unit.fullIcon.found();
                TextureRegion reg = null;
                if(usingFull){
                    reg = unit.fullIcon;
                }else if(unit.uiIcon != null && unit.uiIcon.found()){
                    reg = unit.uiIcon;
                }

                if(reg instanceof TextureAtlas.AtlasRegion at){
                    try{
                        PixmapRegion pr = reader.read(at);
                        if(pr != null && pr.pixmap != null && !pr.pixmap.isDisposed() && pr.width > 0 && pr.height > 0){
                            PixmapRegion cellPr = null;
                            if(usingFull && unit.drawCell && unit.cellRegion instanceof TextureAtlas.AtlasRegion cat && cat.found()){
                                try{
                                    cellPr = reader.read(cat);
                                }catch(Throwable ignored){
                                }
                            }
                            unitStamps.put(unit.id, bakeUnitStamp(pr, cellPr));
                        }
                    }catch(Throwable ignored){
                    }
                }
            }
        }
    }

    /**
     * Bakes a {@code targetDim x targetDim} block stamp while separating any centered
     * {@code teamRegion} pixels into 3-tone palette weights so all 256 teams render accurately.
     */
    public static BlockStamp bakeBlockStamp(PixmapRegion pr, @Nullable PixmapRegion teamPr, int targetDim){
        if(teamPr == null || teamPr.pixmap == null || teamPr.pixmap.isDisposed() || teamPr.width <= 0 || teamPr.height <= 0){
            return new BlockStamp(targetDim, downsampleRegion(pr, targetDim));
        }

        int n = targetDim * targetDim;
        int[] rgba = new int[n];
        byte[] w0 = new byte[n];
        byte[] w1 = new byte[n];
        byte[] w2 = new byte[n];
        boolean anyTeam = false;

        int sw = pr.width, sh = pr.height;
        int tw = teamPr.width, th = teamPr.height;
        int ox = (sw - tw) / 2;
        int oy = (sh - th) / 2;

        for(int dy = 0; dy < targetDim; dy++){
            int y0 = dy * sh / targetDim;
            int y1 = Math.max(y0 + 1, ((dy + 1) * sh) / targetDim);
            if(y1 > sh) y1 = sh;
            for(int dx = 0; dx < targetDim; dx++){
                int x0 = dx * sw / targetDim;
                int x1 = Math.max(x0 + 1, ((dx + 1) * sw) / targetDim);
                if(x1 > sw) x1 = sw;

                long rSum = 0, gSum = 0, bSum = 0, baseASum = 0;
                long sum0 = 0, sum1 = 0, sum2 = 0;
                int count = 0;

                for(int sy = y0; sy < y1; sy++){
                    int ty = sy - oy;
                    for(int sx = x0; sx < x1; sx++){
                        int tx = sx - ox;
                        int ta = 0;
                        if(tx >= 0 && tx < tw && ty >= 0 && ty < th){
                            int tc = teamPr.get(tx, ty);
                            ta = tc & 0xff;
                            if(ta > 0){
                                int bucket = switch(tc){
                                    case 0xffffffff -> 0;
                                    case 0xdcc6c6ff, 0xdbc5c5ff -> 1;
                                    case 0x9d7f7fff, 0x9e8080ff -> 2;
                                    default -> {
                                        int tr = (tc >>> 24) & 0xff;
                                        int tg = (tc >>> 16) & 0xff;
                                        int tb = (tc >>> 8) & 0xff;
                                        float luma = 0.299f * tr + 0.587f * tg + 0.114f * tb;
                                        yield luma >= 230f ? 0 : (luma >= 180f ? 1 : 2);
                                    }
                                };
                                if(bucket == 0) sum0 += ta;
                                else if(bucket == 1) sum1 += ta;
                                else sum2 += ta;
                            }
                        }

                        int c = pr.get(sx, sy);
                        int a = c & 0xff;
                        int remA = (a * (255 - ta)) / 255;
                        if(remA > 0){
                            rSum += (long)((c >>> 24) & 0xff) * remA;
                            gSum += (long)((c >>> 16) & 0xff) * remA;
                            bSum += (long)((c >>> 8) & 0xff) * remA;
                            baseASum += remA;
                        }
                        count++;
                    }
                }

                int idx = dy * targetDim + dx;
                int outA = count > 0 ? (int)((baseASum + (count >> 1)) / count) : 0;
                if(outA <= 0 || baseASum <= 0){
                    rgba[idx] = 0;
                }else{
                    int outR = clampByte((int)((rSum + (baseASum >> 1)) / baseASum));
                    int outG = clampByte((int)((gSum + (baseASum >> 1)) / baseASum));
                    int outB = clampByte((int)((bSum + (baseASum >> 1)) / baseASum));
                    rgba[idx] = packRgba(outR, outG, outB, clampByte(outA));
                }

                if(count > 0){
                    int bw0 = clampByte((int)((sum0 + (count >> 1)) / count));
                    int bw1 = clampByte((int)((sum1 + (count >> 1)) / count));
                    int bw2 = clampByte((int)((sum2 + (count >> 1)) / count));
                    w0[idx] = (byte)bw0;
                    w1[idx] = (byte)bw1;
                    w2[idx] = (byte)bw2;
                    if(bw0 + bw1 + bw2 > 0) anyTeam = true;
                }
            }
        }
        return anyTeam ? new BlockStamp(targetDim, rgba, w0, w1, w2) : new BlockStamp(targetDim, rgba);
    }

    /** Area-averaged premultiplied-alpha downsampler returning packed RGBA8888 row-major pixels. */
    static int[] downsampleRegion(PixmapRegion src, int targetDim){
        return downsampleRegionRect(src, targetDim, targetDim);
    }

    /** Area-averaged premultiplied-alpha rectangular downsampler returning packed RGBA8888 row-major pixels. */
    static int[] downsampleRegionRect(PixmapRegion src, int targetW, int targetH){
        int[] out = new int[targetW * targetH];
        int sw = src.width;
        int sh = src.height;
        if(sw <= 0 || sh <= 0 || targetW <= 0 || targetH <= 0) return out;

        for(int dy = 0; dy < targetH; dy++){
            int y0 = dy * sh / targetH;
            int y1 = Math.max(y0 + 1, ((dy + 1) * sh) / targetH);
            if(y1 > sh) y1 = sh;
            for(int dx = 0; dx < targetW; dx++){
                int x0 = dx * sw / targetW;
                int x1 = Math.max(x0 + 1, ((dx + 1) * sw) / targetW);
                if(x1 > sw) x1 = sw;

                long rSum = 0, gSum = 0, bSum = 0, aSum = 0;
                int count = 0;
                for(int sy = y0; sy < y1; sy++){
                    for(int sx = x0; sx < x1; sx++){
                        int c = src.get(sx, sy);
                        int a = c & 0xff;
                        if(a > 0){
                            int r = (c >>> 24) & 0xff;
                            int g = (c >>> 16) & 0xff;
                            int b = (c >>> 8) & 0xff;
                            rSum += (long)r * a;
                            gSum += (long)g * a;
                            bSum += (long)b * a;
                            aSum += a;
                        }
                        count++;
                    }
                }
                int outA = count > 0 ? (int)((aSum + (count >> 1)) / count) : 0;
                if(outA <= 0 || aSum <= 0){
                    out[dy * targetW + dx] = 0;
                }else{
                    int outR = clampByte((int)((rSum + (aSum >> 1)) / aSum));
                    int outG = clampByte((int)((gSum + (aSum >> 1)) / aSum));
                    int outB = clampByte((int)((bSum + (aSum >> 1)) / aSum));
                    out[dy * targetW + dx] = packRgba(outR, outG, outB, clampByte(outA));
                }
            }
        }
        return out;
    }

    private static UnitStamp bakeUnitStamp(PixmapRegion pr, @Nullable PixmapRegion cellPr){
        // 2x oversampled relative to 4px/tile (8px/tile) for smooth rotated sampling on thumbnails.
        int tw = Math.max(4, Math.round(pr.width / 4f));
        int th = Math.max(4, Math.round(pr.height / 4f));
        float worldW = pr.width * 0.25f;
        float worldH = pr.height * 0.25f;
        int[] rgba = downsampleRegionRect(pr, tw, th);

        byte[] cellAlpha = null;
        byte[] cellLuma = null;
        if(cellPr != null && cellPr.pixmap != null && !cellPr.pixmap.isDisposed() && cellPr.width > 0 && cellPr.height > 0){
            cellAlpha = new byte[tw * th];
            cellLuma = new byte[tw * th];
            int sw = pr.width, sh = pr.height;
            int cw = cellPr.width, ch = cellPr.height;
            int ox = (sw - cw) / 2;
            int oy = (sh - ch) / 2;
            for(int dy = 0; dy < th; dy++){
                int y0 = dy * sh / th;
                int y1 = Math.max(y0 + 1, ((dy + 1) * sh) / th);
                if(y1 > sh) y1 = sh;
                for(int dx = 0; dx < tw; dx++){
                    int x0 = dx * sw / tw;
                    int x1 = Math.max(x0 + 1, ((dx + 1) * sw) / tw);
                    if(x1 > sw) x1 = sw;

                    long lSum = 0, aSum = 0;
                    int count = 0;
                    for(int sy = y0; sy < y1; sy++){
                        int cy = sy - oy;
                        for(int sx = x0; sx < x1; sx++){
                            int cx = sx - ox;
                            if(cx >= 0 && cx < cw && cy >= 0 && cy < ch){
                                int c = cellPr.get(cx, cy);
                                int a = c & 0xff;
                                if(a > 0){
                                    int r = (c >>> 24) & 0xff;
                                    int g = (c >>> 16) & 0xff;
                                    int b = (c >>> 8) & 0xff;
                                    int luma = clampByte(Math.round(0.299f * r + 0.587f * g + 0.114f * b));
                                    lSum += (long)luma * a;
                                    aSum += a;
                                }
                            }
                            count++;
                        }
                    }
                    int idx = dy * tw + dx;
                    if(count > 0 && aSum > 0){
                        cellAlpha[idx] = (byte)clampByte((int)((aSum + (count >> 1)) / count));
                        cellLuma[idx] = (byte)clampByte((int)((lSum + (aSum >> 1)) / aSum));
                    }
                }
            }
        }
        return new UnitStamp(tw, th, worldW, worldH, rgba, cellAlpha, cellLuma);
    }

    /** Renders a single tile's 4x4 block of pixels into {@code out}. */
    public static void renderTile4x(Pixmap out, Tiles tiles, Tile tile, int quality, boolean useFog){
        if(out == null || tiles == null || tile == null) return;
        int w = tiles.width, h = tiles.height;
        int tx = tile.x, ty = tile.y;
        int basePx = tx * PX_PER_TILE;
        int basePy = (h - 1 - ty) * PX_PER_TILE;
        if(basePx < 0 || basePy < 0 || basePx + PX_PER_TILE > out.width || basePy + PX_PER_TILE > out.height) return;

        Block real = realBlock(tile, useFog);
        boolean hasDarkness = world != null && world.tiles == tiles;
        float darkMul = hasDarkness ? (1f - Mathf.clamp(world.getDarkness(tx, ty) / 4f)) : 1f;

        if(!real.synthetic()){
            int bc = real.minimapColor(tile);
            if(bc == 0 && real == Blocks.air && tile.overlay() == Blocks.air){
                bc = tile.floor().minimapColor(tile);
            }
            int col = bc != 0 ? bc : MapIO.colorFor(real, tile.floor(), tile.overlay(), tile.team());
            col = mulRgba(col, darkMul, darkMul, darkMul);

            boolean dropShadow = real == Blocks.air && ty < h - 1 && realBlock(tiles.getn(tx, ty + 1), useFog).solid;
            boolean liquidShore = !dropShadow && tile.floor().isLiquid && (ty >= h - 1 || !tiles.getn(tx, ty + 1).floor().isLiquid);

            if(dropShadow){
                int sh0 = mulRgba(col, 0.7f, 0.7f, 0.7f);
                int sh1 = mulRgba(col, 0.85f, 0.85f, 0.85f);
                for(int sy = 0; sy < PX_PER_TILE; sy++){
                    int rowCol = sy <= 1 ? sh0 : (sy == 2 ? sh1 : col);
                    for(int sx = 0; sx < PX_PER_TILE; sx++){
                        out.set(basePx + sx, basePy + sy, rowCol);
                    }
                }
            }else{
                if(liquidShore){
                    col = mulRgba(col, 0.84f, 0.84f, 0.9f);
                }
                for(int sy = 0; sy < PX_PER_TILE; sy++){
                    for(int sx = 0; sx < PX_PER_TILE; sx++){
                        out.set(basePx + sx, basePy + sy, col);
                    }
                }
            }
            return;
        }

        // Synthetic building tile
        // Match vanilla minimap: blocks with dynamic minimapColor (Sorters, Inverted Sorters, Duct Routers,
        // Illuminators / LightBlocks, and modded equivalents) render their exact configured color across the tile.
        int dynamicColor = real.minimapColor(tile);
        if(dynamicColor != 0){
            int col = mulRgba(dynamicColor | 0xff, darkMul, darkMul, darkMul);
            for(int sy = 0; sy < PX_PER_TILE; sy++){
                for(int sx = 0; sx < PX_PER_TILE; sx++){
                    out.set(basePx + sx, basePy + sy, col);
                }
            }
            return;
        }

        int floorOverride = (tile.overlay() == Blocks.air) ? tile.floor().minimapColor(tile) : 0;
        int baseFloor = floorOverride != 0 ? floorOverride : MapIO.colorFor(Blocks.air, tile.floor(), tile.overlay(), Team.derelict);
        baseFloor = mulRgba(baseFloor, darkMul, darkMul, darkMul);

        Team team = tile.team();
        int teamId = team.id;
        int teamRgba = team.color.rgba8888();
        int size = Math.max(1, real.size);

        int cx = tx, cy = ty, centerPos = tile.pos(), rot = 0;
        if(tile.build != null){
            cx = tile.build.tileX();
            cy = tile.build.tileY();
            centerPos = tile.build.pos();
            rot = tile.build.rotation;
        }

        boolean sameN = isSameTeamSynthetic(tiles, tx, ty + 1, teamId, useFog);
        boolean sameS = isSameTeamSynthetic(tiles, tx, ty - 1, teamId, useFog);
        boolean sameE = isSameTeamSynthetic(tiles, tx + 1, ty, teamId, useFog);
        boolean sameW = isSameTeamSynthetic(tiles, tx - 1, ty, teamId, useFog);
        boolean sameNE = isSameTeamSynthetic(tiles, tx + 1, ty + 1, teamId, useFog);
        boolean sameNW = isSameTeamSynthetic(tiles, tx - 1, ty + 1, teamId, useFog);
        boolean sameSE = isSameTeamSynthetic(tiles, tx + 1, ty - 1, teamId, useFog);
        boolean sameSW = isSameTeamSynthetic(tiles, tx - 1, ty - 1, teamId, useFog);

        boolean diffBuildE = sameE && neighborCenterPos(tiles, tx + 1, ty) != centerPos;
        boolean diffBuildS = sameS && neighborCenterPos(tiles, tx, ty - 1) != centerPos;

        int blockFillRgba = resolveBlockFill(real, tile, teamRgba);
        int seamRgba = mulRgba(blockFillRgba, 0.76f, 0.76f, 0.76f);

        BlockStamp stamp = (quality == ForkQoL.MINIMAP_DETAILED_SPRITES) ? stamps.get(real.id) : null;
        if(stamp != null && stamp.dim != size * PX_PER_TILE){
            stamp = null;
        }

        int originX = cx - (size - 1) / 2;
        int originY = cy - (size - 1) / 2;
        int localX = Mathf.clamp(tx - originX, 0, size - 1);
        int localY = Mathf.clamp(ty - originY, 0, size - 1);
        int stampTileX = localX;
        int stampTileY = (size - 1) - localY;
        boolean rotate = real.rotate;

        for(int sy = 0; sy < PX_PER_TILE; sy++){
            for(int sx = 0; sx < PX_PER_TILE; sx++){
                int finalRgba;
                if(isOutlinePixel(sx, sy, sameN, sameS, sameE, sameW, sameNE, sameNW, sameSE, sameSW)){
                    finalRgba = teamRgba;
                }else if(quality == ForkQoL.MINIMAP_BLOCK_COLORS && ((diffBuildE && sx == 3) || (diffBuildS && sy == 3))){
                    finalRgba = seamRgba;
                }else if(stamp != null){
                    int px = stampTileX * PX_PER_TILE + sx;
                    int py = stampTileY * PX_PER_TILE + sy;
                    int sc = sampleStamp(stamp, px, py, rotate, rot, team);
                    finalRgba = blendOver(sc, baseFloor);
                }else{
                    finalRgba = blockFillRgba;
                }
                out.set(basePx + sx, basePy + sy, finalRgba);
            }
        }
    }

    /** Renders a full {@link Tiles} grid as a 4px/tile Detailed Sprites pixmap without capping dimensions. */
    public static Pixmap renderTilesRaw(Tiles tiles, boolean useFog){
        ensureStampsBaked();
        Pixmap raw = new Pixmap(tiles.width * PX_PER_TILE, tiles.height * PX_PER_TILE);
        for(int y = 0; y < tiles.height; y++){
            for(int x = 0; x < tiles.width; x++){
                Tile tile = tiles.getn(x, y);
                renderTile4x(raw, tiles, tile, ForkQoL.MINIMAP_DETAILED_SPRITES, useFog);
            }
        }
        return raw;
    }

    /** Renders a full {@link Tiles} grid as a 4px/tile Detailed Sprites thumbnail, capped at {@code maxDim}. */
    public static Pixmap renderTilesThumbnail(Tiles tiles, int maxDim){
        return renderTilesThumbnail(tiles, maxDim, false);
    }

    /** Renders a full {@link Tiles} grid as a 4px/tile Detailed Sprites thumbnail, capped at {@code maxDim}. */
    public static Pixmap renderTilesThumbnail(Tiles tiles, int maxDim, boolean useFog){
        return capPixmap(renderTilesRaw(tiles, useFog), maxDim);
    }

    /**
     * Composites visible units onto a 4px/tile thumbnail pixmap using Detailed Sprites
     * with team-colored cell cores and 1px team outlines, sorted by {@link #UNIT_DRAW_ORDER}.
     */
    public static void renderUnits4x(Pixmap out, int worldWidth, int worldHeight, @Nullable Iterable<Unit> units, @Nullable Team viewerTeam){
        if(out == null || out.isDisposed() || units == null || worldWidth <= 0 || worldHeight <= 0) return;
        ensureStampsBaked();

        Seq<Unit> visible = new Seq<>();
        for(Unit u : units){
            if(u == null || u.type == null || !u.type.drawMinimap) continue;
            if(viewerTeam != null && u.inFogTo(viewerTeam)) continue;
            visible.add(u);
        }
        if(visible.isEmpty()) return;

        visible.sort(UNIT_DRAW_ORDER);
        float pxPerWorldUnit = PX_PER_TILE / (float)tilesize;

        for(int i = 0; i < visible.size; i++){
            Unit u = visible.get(i);
            int teamRgba = (u.team != null ? u.team.color : Team.derelict.color).rgba8888() | 0xff;
            int teamR = (teamRgba >>> 24) & 0xff;
            int teamG = (teamRgba >>> 16) & 0xff;
            int teamB = (teamRgba >>> 8) & 0xff;

            float cx = (u.x / tilesize + 0.5f) * PX_PER_TILE;
            float cy = (worldHeight - (u.y / tilesize + 0.5f)) * PX_PER_TILE;

            UnitStamp stamp = unitStamps.get(u.type.id);
            if(stamp == null){
                // Headless / missing-stamp fallback: dark-steel disc + 1px team outline.
                float r = Math.max(1f, u.hitSize * 0.25f);
                float rOut = r + 1.15f;
                int x0 = Math.max(0, (int)Math.floor(cx - rOut - 1f));
                int x1 = Math.min(out.width - 1, (int)Math.ceil(cx + rOut + 1f));
                int y0 = Math.max(0, (int)Math.floor(cy - rOut - 1f));
                int y1 = Math.min(out.height - 1, (int)Math.ceil(cy + rOut + 1f));
                int fillRgba = 0x484e5aff;
                for(int py = y0; py <= y1; py++){
                    float dy = (py + 0.5f) - cy;
                    for(int px = x0; px <= x1; px++){
                        float dx = (px + 0.5f) - cx;
                        float dist = (float)Math.sqrt(dx * dx + dy * dy);
                        if(dist <= r){
                            out.set(px, py, fillRgba);
                        }else if(dist <= rOut){
                            out.set(px, py, teamRgba);
                        }
                    }
                }
                continue;
            }

            float cw = stamp.worldWidth * pxPerWorldUnit;
            float ch = stamp.worldHeight * pxPerWorldUnit;
            if(cw <= 0f || ch <= 0f) continue;

            float theta = (u.rotation() - 90f) * Mathf.degRad;
            float cos = Mathf.cos(theta);
            float sin = Mathf.sin(theta);

            float halfW = (Math.abs(cw * cos) + Math.abs(ch * sin)) * 0.5f + 2f;
            float halfH = (Math.abs(cw * sin) + Math.abs(ch * cos)) * 0.5f + 2f;

            int x0 = Math.max(0, (int)Math.floor(cx - halfW));
            int x1 = Math.min(out.width - 1, (int)Math.ceil(cx + halfW));
            int y0 = Math.max(0, (int)Math.floor(cy - halfH));
            int y1 = Math.min(out.height - 1, (int)Math.ceil(cy + halfH));
            int boxW = x1 - x0 + 1;
            int boxH = y1 - y0 + 1;
            if(boxW <= 0 || boxH <= 0) continue;

            int[] local = new int[boxW * boxH];
            float invCw = 1f / cw;
            float invCh = 1f / ch;

            for(int ly = 0; ly < boxH; ly++){
                int py = y0 + ly;
                float wy = cy - (py + 0.5f);
                for(int lx = 0; lx < boxW; lx++){
                    int px = x0 + lx;
                    float wx = (px + 0.5f) - cx;
                    float lr = wx * cos + wy * sin;
                    float lu = -wx * sin + wy * cos;
                    float uNorm = lr * invCw + 0.5f;
                    float vNorm = 0.5f - lu * invCh;
                    if(uNorm < 0f || uNorm >= 1f || vNorm < 0f || vNorm >= 1f) continue;

                    // 2x2 area sample from the 2x oversampled unit stamp.
                    float fx = uNorm * stamp.width - 0.5f;
                    float fy = vNorm * stamp.height - 0.5f;
                    int sx0 = Mathf.clamp((int)Math.floor(fx), 0, stamp.width - 1);
                    int sy0 = Mathf.clamp((int)Math.floor(fy), 0, stamp.height - 1);
                    int sx1 = Math.min(stamp.width - 1, sx0 + 1);
                    int sy1 = Math.min(stamp.height - 1, sy0 + 1);

                    long rSum = 0, gSum = 0, bSum = 0, aSum = 0;
                    for(int sy = 0; sy < 2; sy++){
                        int sry = sy == 0 ? sy0 : sy1;
                        for(int sx = 0; sx < 2; sx++){
                            int srx = sx == 0 ? sx0 : sx1;
                            int sIdx = sry * stamp.width + srx;
                            int c = stamp.rgba[sIdx];
                            if(stamp.cellAlpha != null && stamp.cellLuma != null){
                                int ca = stamp.cellAlpha[sIdx] & 0xff;
                                if(ca > 0){
                                    int luma = stamp.cellLuma[sIdx] & 0xff;
                                    int cr = (teamR * luma) / 255;
                                    int cg = (teamG * luma) / 255;
                                    int cb = (teamB * luma) / 255;
                                    int cellRgba = packRgba(cr, cg, cb, ca);
                                    c = blendOverAlpha(cellRgba, c);
                                }
                            }
                            int a = c & 0xff;
                            if(a > 0){
                                rSum += (long)((c >>> 24) & 0xff) * a;
                                gSum += (long)((c >>> 16) & 0xff) * a;
                                bSum += (long)((c >>> 8) & 0xff) * a;
                                aSum += a;
                            }
                        }
                    }
                    int outA = (int)((aSum + 2) / 4);
                    if(outA > 0 && aSum > 0){
                        int outR = clampByte((int)((rSum + (aSum >> 1)) / aSum));
                        int outG = clampByte((int)((gSum + (aSum >> 1)) / aSum));
                        int outB = clampByte((int)((bSum + (aSum >> 1)) / aSum));
                        local[ly * boxW + lx] = packRgba(outR, outG, outB, clampByte(outA));
                    }
                }
            }

            for(int ly = 0; ly < boxH; ly++){
                int py = y0 + ly;
                for(int lx = 0; lx < boxW; lx++){
                    int idx = ly * boxW + lx;
                    int px = x0 + lx;
                    int c = local[idx];
                    if((c & 0xff) >= 96){
                        out.set(px, py, blendOver(c, out.get(px, py)));
                    }else if(
                        (lx > 0 && (local[idx - 1] & 0xff) >= 96) ||
                        (lx < boxW - 1 && (local[idx + 1] & 0xff) >= 96) ||
                        (ly > 0 && (local[idx - boxW] & 0xff) >= 96) ||
                        (ly < boxH - 1 && (local[idx + boxW] & 0xff) >= 96)
                    ){
                        out.set(px, py, teamRgba);
                    }
                }
            }
        }
    }

    /**
     * Renders a streamed map preview (from {@link MapIO#generatePreview(mindustry.maps.Map)})
     * at 4px/tile using Detailed Sprites and combined adjacent team outlines, capped at {@code maxDim}.
     */
    public static Pixmap renderMapPreview(
        int width,
        int height,
        short[] floorIds,
        short[] overlayIds,
        short[] wallIds,
        byte[] teamIds,
        int[] buildCenterPos,
        byte[] rotations,
        int[] tileColorOverrides,
        int maxDim
    ){
        ensureStampsBaked();
        Pixmap raw = new Pixmap(width * PX_PER_TILE, height * PX_PER_TILE);
        int len = width * height;

        for(int ty = 0; ty < height; ty++){
            int basePy = (height - 1 - ty) * PX_PER_TILE;
            for(int tx = 0; tx < width; tx++){
                int idx = tx + ty * width;
                if(idx < 0 || idx >= len) continue;
                int basePx = tx * PX_PER_TILE;

                Block floor = safeBlock(floorIds[idx]);
                Block overlay = safeBlock(overlayIds[idx]);
                Block wall = safeBlock(wallIds[idx]);
                int teamId = teamIds[idx] & 0xff;
                Team team = Team.get(teamId);

                if(!wall.synthetic()){
                    int col = tileColorOverrides[idx];
                    if(col == 0){
                        col = MapIO.colorFor(wall, floor, overlay, team);
                    }
                    boolean dropShadow = wall == Blocks.air && ty < height - 1 && safeBlock(wallIds[idx + width]).solid;
                    boolean isLiq = floor.isFloor() && floor.asFloor().isLiquid;
                    boolean northLiq = ty < height - 1 && safeBlock(floorIds[idx + width]).isFloor() && safeBlock(floorIds[idx + width]).asFloor().isLiquid;
                    boolean liquidShore = !dropShadow && isLiq && !northLiq;

                    if(dropShadow){
                        int sh0 = mulRgba(col, 0.7f, 0.7f, 0.7f);
                        int sh1 = mulRgba(col, 0.85f, 0.85f, 0.85f);
                        for(int sy = 0; sy < PX_PER_TILE; sy++){
                            int rowCol = sy <= 1 ? sh0 : (sy == 2 ? sh1 : col);
                            for(int sx = 0; sx < PX_PER_TILE; sx++){
                                raw.set(basePx + sx, basePy + sy, rowCol);
                            }
                        }
                    }else{
                        if(liquidShore){
                            col = mulRgba(col, 0.84f, 0.84f, 0.9f);
                        }
                        for(int sy = 0; sy < PX_PER_TILE; sy++){
                            for(int sx = 0; sx < PX_PER_TILE; sx++){
                                raw.set(basePx + sx, basePy + sy, col);
                            }
                        }
                    }
                    continue;
                }

                // Synthetic building tile
                if(tileColorOverrides[idx] != 0){
                    int col = tileColorOverrides[idx] | 0xff;
                    for(int sy = 0; sy < PX_PER_TILE; sy++){
                        for(int sx = 0; sx < PX_PER_TILE; sx++){
                            raw.set(basePx + sx, basePy + sy, col);
                        }
                    }
                    continue;
                }

                int baseFloor = MapIO.colorFor(Blocks.air, floor, overlay, Team.derelict);
                int teamRgba = team.color.rgba8888();
                int size = Math.max(1, wall.size);

                int centerPacked = buildCenterPos[idx];
                int cx = centerPacked != -1 ? Point2.x(centerPacked) : tx;
                int cy = centerPacked != -1 ? Point2.y(centerPacked) : ty;
                int rot = rotations[idx] & 3;

                boolean sameN = isSameTeamSyntheticArray(width, height, wallIds, teamIds, tx, ty + 1, teamId);
                boolean sameS = isSameTeamSyntheticArray(width, height, wallIds, teamIds, tx, ty - 1, teamId);
                boolean sameE = isSameTeamSyntheticArray(width, height, wallIds, teamIds, tx + 1, ty, teamId);
                boolean sameW = isSameTeamSyntheticArray(width, height, wallIds, teamIds, tx - 1, ty, teamId);
                boolean sameNE = isSameTeamSyntheticArray(width, height, wallIds, teamIds, tx + 1, ty + 1, teamId);
                boolean sameNW = isSameTeamSyntheticArray(width, height, wallIds, teamIds, tx - 1, ty + 1, teamId);
                boolean sameSE = isSameTeamSyntheticArray(width, height, wallIds, teamIds, tx + 1, ty - 1, teamId);
                boolean sameSW = isSameTeamSyntheticArray(width, height, wallIds, teamIds, tx - 1, ty - 1, teamId);

                int blockFillRgba = resolveBlockFill(wall, null, teamRgba);
                BlockStamp stamp = stamps.get(wall.id);
                if(stamp != null && stamp.dim != size * PX_PER_TILE){
                    stamp = null;
                }

                int originX = cx - (size - 1) / 2;
                int originY = cy - (size - 1) / 2;
                int localX = Mathf.clamp(tx - originX, 0, size - 1);
                int localY = Mathf.clamp(ty - originY, 0, size - 1);
                int stampTileX = localX;
                int stampTileY = (size - 1) - localY;
                boolean rotate = wall.rotate;

                for(int sy = 0; sy < PX_PER_TILE; sy++){
                    for(int sx = 0; sx < PX_PER_TILE; sx++){
                        int finalRgba;
                        if(isOutlinePixel(sx, sy, sameN, sameS, sameE, sameW, sameNE, sameNW, sameSE, sameSW)){
                            finalRgba = teamRgba;
                        }else if(stamp != null){
                            int px = stampTileX * PX_PER_TILE + sx;
                            int py = stampTileY * PX_PER_TILE + sy;
                            int sc = sampleStamp(stamp, px, py, rotate, rot, team);
                            finalRgba = blendOver(sc, baseFloor);
                        }else{
                            finalRgba = blockFillRgba;
                        }
                        raw.set(basePx + sx, basePy + sy, finalRgba);
                    }
                }
            }
        }
        return capPixmap(raw, maxDim);
    }

    /**
     * Caps a pixmap's longest edge to {@code maxDim} using area-averaged downsampling.
     * If already within {@code maxDim}, returns {@code src} unchanged.
     * Otherwise returns a newly allocated pixmap and disposes {@code src}.
     */
    public static Pixmap capPixmap(@Nullable Pixmap src, int maxDim){
        if(src == null) return null;
        if(maxDim <= 0 || (src.width <= maxDim && src.height <= maxDim)){
            return src;
        }
        Pixmap dst = downsamplePixmap(src, maxDim);
        src.dispose();
        return dst;
    }

    /**
     * Copies {@code src} while capping its longest edge to {@code maxDim}.
     * Never disposes {@code src}.
     */
    public static @Nullable Pixmap copyAndCap(@Nullable Pixmap src, int maxDim){
        if(src == null || src.isDisposed()) return null;
        if(maxDim <= 0 || (src.width <= maxDim && src.height <= maxDim)){
            return src.copy();
        }
        return downsamplePixmap(src, maxDim);
    }

    private static Pixmap downsamplePixmap(Pixmap src, int maxDim){
        float scale = (float)maxDim / Math.max(src.width, src.height);
        int dstW = Math.max(1, Math.round(src.width * scale));
        int dstH = Math.max(1, Math.round(src.height * scale));
        Pixmap dst = new Pixmap(dstW, dstH);

        int sw = src.width, sh = src.height;
        for(int dy = 0; dy < dstH; dy++){
            int y0 = dy * sh / dstH;
            int y1 = Math.max(y0 + 1, ((dy + 1) * sh) / dstH);
            if(y1 > sh) y1 = sh;
            for(int dx = 0; dx < dstW; dx++){
                int x0 = dx * sw / dstW;
                int x1 = Math.max(x0 + 1, ((dx + 1) * sw) / dstW);
                if(x1 > sw) x1 = sw;

                long rSum = 0, gSum = 0, bSum = 0, aSum = 0;
                int count = 0;
                for(int sy = y0; sy < y1; sy++){
                    for(int sx = x0; sx < x1; sx++){
                        int c = src.get(sx, sy);
                        int a = c & 0xff;
                        if(a > 0){
                            rSum += (long)((c >>> 24) & 0xff) * a;
                            gSum += (long)((c >>> 16) & 0xff) * a;
                            bSum += (long)((c >>> 8) & 0xff) * a;
                            aSum += a;
                        }
                        count++;
                    }
                }
                int outA = count > 0 ? (int)((aSum + (count >> 1)) / count) : 0;
                if(outA <= 0 || aSum <= 0){
                    dst.set(dx, dy, 0);
                }else{
                    int outR = clampByte((int)((rSum + (aSum >> 1)) / aSum));
                    int outG = clampByte((int)((gSum + (aSum >> 1)) / aSum));
                    int outB = clampByte((int)((bSum + (aSum >> 1)) / aSum));
                    dst.set(dx, dy, packRgba(outR, outG, outB, clampByte(outA)));
                }
            }
        }
        return dst;
    }

    private static boolean isOutlinePixel(
        int sx, int sy,
        boolean sameN, boolean sameS, boolean sameE, boolean sameW,
        boolean sameNE, boolean sameNW, boolean sameSE, boolean sameSW
    ){
        if((!sameN && sy == 0) || (!sameS && sy == 3) || (!sameW && sx == 0) || (!sameE && sx == 3)){
            return true;
        }
        return (sameN && sameE && !sameNE && sx == 3 && sy == 0)
            || (sameN && sameW && !sameNW && sx == 0 && sy == 0)
            || (sameS && sameE && !sameSE && sx == 3 && sy == 3)
            || (sameS && sameW && !sameSW && sx == 0 && sy == 3);
    }

    public static int sampleStamp(BlockStamp stamp, int px, int py, boolean rotate, int rot, @Nullable Team team){
        int dim = stamp.dim;
        int sx = px, sy = py;
        if(rotate){
            int r = rot & 3;
            if(r == 1){
                sx = dim - 1 - py;
                sy = px;
            }else if(r == 2){
                sx = dim - 1 - px;
                sy = dim - 1 - py;
            }else if(r == 3){
                sx = py;
                sy = dim - 1 - px;
            }
        }
        sx = Mathf.clamp(sx, 0, dim - 1);
        sy = Mathf.clamp(sy, 0, dim - 1);
        int idx = sy * dim + sx;
        int base = stamp.rgba[idx];
        if(stamp.teamW0 == null || team == null) return base;

        int w0 = stamp.teamW0[idx] & 0xff;
        int w1 = stamp.teamW1[idx] & 0xff;
        int w2 = stamp.teamW2[idx] & 0xff;
        int tw = w0 + w1 + w2;
        if(tw <= 0) return base;

        int p0 = team.palettei[0];
        int p1 = team.palettei[1];
        int p2 = team.palettei[2];
        long rSum = (long)((p0 >>> 24) & 0xff) * w0 + (long)((p1 >>> 24) & 0xff) * w1 + (long)((p2 >>> 24) & 0xff) * w2;
        long gSum = (long)((p0 >>> 16) & 0xff) * w0 + (long)((p1 >>> 16) & 0xff) * w1 + (long)((p2 >>> 16) & 0xff) * w2;
        long bSum = (long)((p0 >>> 8) & 0xff) * w0 + (long)((p1 >>> 8) & 0xff) * w1 + (long)((p2 >>> 8) & 0xff) * w2;

        int baseA = base & 0xff;
        if(baseA > 0){
            rSum += (long)((base >>> 24) & 0xff) * baseA;
            gSum += (long)((base >>> 16) & 0xff) * baseA;
            bSum += (long)((base >>> 8) & 0xff) * baseA;
        }
        int totalW = tw + baseA;
        if(totalW <= 0) return 0;

        int outR = clampByte((int)((rSum + (totalW >> 1)) / totalW));
        int outG = clampByte((int)((gSum + (totalW >> 1)) / totalW));
        int outB = clampByte((int)((bSum + (totalW >> 1)) / totalW));
        return packRgba(outR, outG, outB, clampByte(totalW));
    }

    private static int resolveBlockFill(Block block, @Nullable Tile tile, int teamRgba){
        if(tile != null){
            int bc = block.minimapColor(tile);
            if(bc != 0) return bc;
        }
        if(block.hasColor){
            int mc = block.mapColor.rgba();
            if((mc & ~0xff) != 0) return mc | 0xff;
        }
        return mulRgba(teamRgba, 0.72f, 0.72f, 0.72f);
    }

    private static Block realBlock(Tile tile, boolean useFog){
        return tile.build == null ? tile.block() : (useFog && state != null && state.rules != null && state.rules.fog && !tile.build.wasVisible) ? Blocks.air : tile.block();
    }

    private static boolean isSameTeamSynthetic(Tiles tiles, int x, int y, int teamId, boolean useFog){
        if(x < 0 || y < 0 || x >= tiles.width || y >= tiles.height) return false;
        Tile n = tiles.getn(x, y);
        return realBlock(n, useFog).synthetic() && n.team().id == teamId;
    }

    private static int neighborCenterPos(Tiles tiles, int x, int y){
        if(x < 0 || y < 0 || x >= tiles.width || y >= tiles.height) return -1;
        Tile n = tiles.getn(x, y);
        return n.build != null ? n.build.pos() : n.pos();
    }

    private static boolean isSameTeamSyntheticArray(int width, int height, short[] wallIds, byte[] teamIds, int x, int y, int teamId){
        if(x < 0 || y < 0 || x >= width || y >= height) return false;
        int idx = x + y * width;
        return safeBlock(wallIds[idx]).synthetic() && (teamIds[idx] & 0xff) == teamId;
    }

    private static Block safeBlock(short id){
        if(content == null) return Blocks.air;
        Block b = content.block(id & 0xffff);
        return b == null ? Blocks.air : b;
    }

    private static int mulRgba(int rgba, float mr, float mg, float mb){
        int r = clampByte(Math.round(((rgba >>> 24) & 0xff) * mr));
        int g = clampByte(Math.round(((rgba >>> 16) & 0xff) * mg));
        int b = clampByte(Math.round(((rgba >>> 8) & 0xff) * mb));
        return packRgba(r, g, b, rgba & 0xff);
    }

    private static int blendOver(int srcRgba, int dstRgba){
        int sa = srcRgba & 0xff;
        if(sa >= 255) return srcRgba;
        if(sa <= 0) return dstRgba | 0xff;
        int invA = 255 - sa;
        int r = (((srcRgba >>> 24) & 0xff) * sa + ((dstRgba >>> 24) & 0xff) * invA) / 255;
        int g = (((srcRgba >>> 16) & 0xff) * sa + ((dstRgba >>> 16) & 0xff) * invA) / 255;
        int b = (((srcRgba >>> 8) & 0xff) * sa + ((dstRgba >>> 8) & 0xff) * invA) / 255;
        return packRgba(clampByte(r), clampByte(g), clampByte(b), 255);
    }

    private static int blendOverAlpha(int srcRgba, int dstRgba){
        int sa = srcRgba & 0xff;
        if(sa >= 255) return srcRgba;
        if(sa <= 0) return dstRgba;
        int da = dstRgba & 0xff;
        int outA = sa + (da * (255 - sa)) / 255;
        if(outA <= 0) return 0;
        int r = (((srcRgba >>> 24) & 0xff) * sa + ((dstRgba >>> 24) & 0xff) * da * (255 - sa) / 255) / outA;
        int g = (((srcRgba >>> 16) & 0xff) * sa + ((dstRgba >>> 16) & 0xff) * da * (255 - sa) / 255) / outA;
        int b = (((srcRgba >>> 8) & 0xff) * sa + ((dstRgba >>> 8) & 0xff) * da * (255 - sa) / 255) / outA;
        return packRgba(clampByte(r), clampByte(g), clampByte(b), clampByte(outA));
    }

    private static int packRgba(int r, int g, int b, int a){
        return (r << 24) | (g << 16) | (b << 8) | a;
    }

    private static int clampByte(int v){
        return v < 0 ? 0 : (Math.min(v, 255));
    }
}
