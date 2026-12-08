package mindustry.graphics;

import arc.func.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.world.*;

import java.util.*;

import static mindustry.Vars.*;

/**
 * Flat chunked spatial index replacing recursive {@link QuadTree}s inside {@link BlockRenderer}.
 * Tiles are bucketed by 16x16 map chunks for O(1) insert/remove and cache-friendly camera panning queries,
 * with oversized clip regions stored in a small overflow list.
 */
@SuppressWarnings("unchecked")
public final class TileSpatialIndex{
    public static final int MODE_BLOCK = 0, MODE_BLOCK_LIGHT = 1, MODE_OVERLAY = 2, MODE_FLOOR = 3;

    private static final int chunkShift = 4; // 16x16 tiles per chunk
    private static final float maxNormalHalfSize = 128f;
    private static final float maxBlockOffsetPad = 32f;

    private final int width, height, chunksX, chunksY, mode;
    private final Seq<Tile>[] chunks;
    private final Seq<Tile> large = new Seq<>(false, 16, Tile.class);
    private final int[] slot;
    private float maxNormalHalf = 0f;
    private int totalCount = 0;

    public TileSpatialIndex(int worldWidth, int worldHeight, int mode){
        this.width = Math.max(1, worldWidth);
        this.height = Math.max(1, worldHeight);
        this.chunksX = Math.max(1, (this.width + (1 << chunkShift) - 1) >> chunkShift);
        this.chunksY = Math.max(1, (this.height + (1 << chunkShift) - 1) >> chunkShift);
        this.mode = mode;
        this.chunks = new Seq[this.chunksX * this.chunksY];
        this.slot = new int[this.width * this.height];
        Arrays.fill(this.slot, -1);
    }

    public int size(){
        return totalCount;
    }

    private float clipSize(Tile tile){
        return switch(mode){
            case MODE_BLOCK -> tile.block().clipSize;
            case MODE_BLOCK_LIGHT -> tile.block().lightClipSize;
            case MODE_OVERLAY -> tile.overlay().lightClipSize;
            default -> tile.floor().lightClipSize;
        };
    }

    private float offset(Tile tile){
        return (mode == MODE_BLOCK || mode == MODE_BLOCK_LIGHT) ? tile.block().offset : 0f;
    }

    public void insert(@Nullable Tile tile){
        if(tile == null) return;
        int arrIdx = tile.array();
        if(arrIdx < 0 || arrIdx >= slot.length || slot[arrIdx] != -1) return;

        float half = clipSize(tile) * 0.5f;
        if(half > maxNormalHalfSize){
            int idx = large.size;
            large.add(tile);
            slot[arrIdx] = -(idx + 2);
        }else{
            if(half > maxNormalHalf) maxNormalHalf = half;
            int cx = Math.max(0, Math.min(chunksX - 1, tile.x >> chunkShift));
            int cy = Math.max(0, Math.min(chunksY - 1, tile.y >> chunkShift));
            int c = cy * chunksX + cx;
            Seq<Tile> list = chunks[c];
            if(list == null){
                list = chunks[c] = new Seq<>(false, 32, Tile.class);
            }
            slot[arrIdx] = list.size;
            list.add(tile);
        }
        totalCount++;
    }

    public boolean remove(@Nullable Tile tile){
        if(tile == null) return false;
        int arrIdx = tile.array();
        if(arrIdx < 0 || arrIdx >= slot.length) return false;

        int s = slot[arrIdx];
        if(s == -1) return false;
        slot[arrIdx] = -1;
        totalCount--;

        if(s <= -2){
            int idx = -(s + 2);
            int lastIdx = large.size - 1;
            Tile[] items = large.items;
            if(idx != lastIdx){
                Tile moved = items[lastIdx];
                items[idx] = moved;
                slot[moved.array()] = -(idx + 2);
            }
            items[lastIdx] = null;
            large.size = lastIdx;
        }else{
            int cx = Math.max(0, Math.min(chunksX - 1, tile.x >> chunkShift));
            int cy = Math.max(0, Math.min(chunksY - 1, tile.y >> chunkShift));
            Seq<Tile> list = chunks[cy * chunksX + cx];
            if(list != null && s < list.size){
                int lastIdx = list.size - 1;
                Tile[] items = list.items;
                if(s != lastIdx){
                    Tile moved = items[lastIdx];
                    items[s] = moved;
                    slot[moved.array()] = s;
                }
                items[lastIdx] = null;
                list.size = lastIdx;
            }
        }
        return true;
    }

    public void intersect(Rect bounds, Cons<Tile> out){
        intersect(bounds.x, bounds.y, bounds.width, bounds.height, out);
    }

    public void intersect(float x, float y, float w, float h, Cons<Tile> out){
        if(totalCount == 0) return;

        float qx1 = x, qy1 = y, qx2 = x + w, qy2 = y + h;
        boolean useBlockOffset = (mode == MODE_BLOCK || mode == MODE_BLOCK_LIGHT);

        if(large.size > 0){
            Tile[] largeItems = large.items;
            for(int i = 0, n = large.size; i < n; i++){
                Tile t = largeItems[i];
                float off = useBlockOffset ? t.block().offset : 0f;
                float cx = t.x * tilesize + off;
                float cy = t.y * tilesize + off;
                float half = clipSize(t) * 0.5f;
                if(cx - half < qx2 && cx + half > qx1 && cy - half < qy2 && cy + half > qy1){
                    out.get(t);
                }
            }
        }

        float pad = maxNormalHalf + (useBlockOffset ? maxBlockOffsetPad : 0f);
        int cx1 = Math.max(0, Mathf.floor((qx1 - pad) / tilesize) >> chunkShift);
        int cx2 = Math.min(chunksX - 1, Mathf.floor((qx2 + pad) / tilesize) >> chunkShift);
        int cy1 = Math.max(0, Mathf.floor((qy1 - pad) / tilesize) >> chunkShift);
        int cy2 = Math.min(chunksY - 1, Mathf.floor((qy2 + pad) / tilesize) >> chunkShift);
        if(cx2 < cx1 || cy2 < cy1) return;

        int cw = this.chunksX;
        float chunkWorld = (1 << chunkShift) * tilesize;
        float interiorMargin = pad;

        for(int cy = cy1; cy <= cy2; cy++){
            int rowBase = cy * cw;
            float chunkMinY = cy * chunkWorld;
            float chunkMaxY = chunkMinY + chunkWorld - tilesize;
            boolean yInside = (chunkMinY - interiorMargin >= qy1) && (chunkMaxY + interiorMargin <= qy2);

            for(int cx = cx1; cx <= cx2; cx++){
                Seq<Tile> list = chunks[rowBase + cx];
                if(list == null || list.size == 0) continue;

                Tile[] items = list.items;
                int size = list.size;
                float chunkMinX = cx * chunkWorld;
                float chunkMaxX = chunkMinX + chunkWorld - tilesize;

                if(yInside && (chunkMinX - interiorMargin >= qx1) && (chunkMaxX + interiorMargin <= qx2)){
                    for(int i = 0; i < size; i++){
                        out.get(items[i]);
                    }
                }else{
                    for(int i = 0; i < size; i++){
                        Tile t = items[i];
                        float off = useBlockOffset ? t.block().offset : 0f;
                        float tx = t.x * tilesize + off;
                        float ty = t.y * tilesize + off;
                        float half = clipSize(t) * 0.5f;
                        if(tx - half < qx2 && tx + half > qx1 && ty - half < qy2 && ty + half > qy1){
                            out.get(t);
                        }
                    }
                }
            }
        }
    }
}
