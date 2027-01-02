package mindustry.entities;

import arc.*;
import arc.func.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import arc.util.Time.*;
import arc.util.pooling.*;
import mindustry.async.*;
import mindustry.gen.*;

import java.util.*;
import java.util.concurrent.atomic.*;

import static mindustry.Vars.*;

/** Represents a group of a certain type of entity.*/
@SuppressWarnings("unchecked")
public class EntityGroup<T extends Entityc> implements Iterable<T>{
    private static final AtomicInteger lastId = new AtomicInteger(0);

    private final Seq<T> array;
    private final ThreadLocal<Seq<T>> intersectArray = ThreadLocal.withInitial(Seq::new);
    private final Rect viewport = new Rect();
    private final EntityIndexer indexer;
    private @Nullable GroupListener<T> listener;
    private IntMap<T> map;
    private QuadTree tree;
    private boolean clearing;

    private int index;

    private double fixedCounter, timeCounter;
    private long lastTimeAccess = -1;
    private Seq<DelayRun> timeRuns = new Seq<>();

    // Coarse 16x16-tile (128px) spatial grid for Groups.draw viewport culling.
    // Built lazily at most once per simulation tick and reused across interpolated frames & sticker viewports.
    private static final int DRAW_GRID_THRESHOLD = 256;
    private static final float DRAW_CELL_SIZE = 128f;
    private static final int DRAW_MAX_DIM = 256;
    private static final float DRAW_OVERSIZED_CLIP = 160f;
    private static final float DRAW_QUERY_PAD = 160f;

    private float drawGridWorldW = -1f, drawGridWorldH = -1f;
    private int drawGridCols, drawGridRows;
    private int[] drawCellHead;
    private int[] drawDirtyCells;
    private int drawDirtyCount;
    private Drawc[] drawGridItems;
    private int[] drawGridNext;
    private int drawGridCount;
    private Drawc[] drawOversized;
    private int drawOversizedCount;
    private boolean drawGridDirty = true;
    private long drawGridUpdateId = Long.MIN_VALUE;
    private double drawGridTime = Double.NaN;
    private int lastDrawCandidates;
    private int drawGridRebuilds;

    public static int nextId(){
        int id = lastId.getAndIncrement();
        if(id >= Integer.MAX_VALUE - 2){
            lastId.compareAndSet(id + 1, 0);
        }
        return id;
    }

    /** Makes sure the next ID counter is higher than this number, so future entities cannot possibly use this ID. */
    public static void checkNextId(int id){
        lastId.accumulateAndGet(id + 1, Math::max);
    }

    public EntityGroup(Class<T> type, boolean spatial, boolean mapping){
        this(type, spatial, mapping, null);
    }

    public EntityGroup(Class<T> type, boolean spatial, boolean mapping, EntityIndexer indexer){
        array = new Seq<>(false, 32, type);

        if(spatial){
            tree = MultiCoreConfig.useSpatialGrid() ? new SpatialGridQuadTree<>(new Rect(0, 0, 0, 0)) : new QuadTree<>(new Rect(0, 0, 0, 0));
        }

        if(mapping){
            map = new IntMap<>();
        }

        this.indexer = indexer;
    }

    /** @return entities with colliding IDs, or an empty array. */
    public Seq<T> checkIDCollisions(){
        Seq<T> out = new Seq<>();
        IntSet ints = new IntSet();
        each(u -> {
            if(!ints.add(u.id())){
                out.add(u);
            }
        });
        return out;
    }

    public void sort(Comparator<? super T> comp){
        array.sort(comp);
    }

    public void collide(){
        collisions.collide((EntityGroup<? extends Hitboxc>)this);
    }

    public void updatePhysics(){
        collisions.updatePhysics((EntityGroup<? extends Hitboxc>)this);
    }

    public void update(){
        for(index = 0; index < array.size; index++){
            mindustry.mod.ModFaultQuarantine.runEntityUpdate(array.items[index]);
        }
    }

    public void update(Boolf<T> filter){
        for(index = 0; index < array.size; index++){
            var item = array.items[index];
            if(filter.get(item)) mindustry.mod.ModFaultQuarantine.runEntityUpdate(array.items[index]);
        }
    }

    /** Calls {@link #fixedUpdate(int, int)} with a maximum of 10 updates per frame. */
    public void fixedUpdate(int targetFps){
        fixedUpdate(targetFps, 10);
    }

    /**
     * Updates this entity group at a fixed rate and delta time, regardless of framerate.
     * If updates per frame exceed {@param maxUpdatesPerFrame}, they will be skipped - visually, the game will look like it is slowing down.
     * For example, a value of 60 targetUps and 10 maxUpdatesPerFrame will mean that the game only starts slowing down below (60 / 10) = 6 FPS.
     * */
    public void fixedUpdate(int targetUps, int maxUpdatesPerFrame){
        //if fixedUpdate isn't called, e.g. when the game is paused or map is reloaded, the time counter needs to 'sync' with the actual proper time
        if(lastTimeAccess != Core.graphics.getFrameId()){
            timeCounter = Time.getInternalTime();
        }

        double targetDelta = 1.0 / targetUps;
        float timeDelta = (float)targetDelta * 60f;
        float prevDelta = Time.delta;
        double prevTime = Time.getInternalTime();
        var oldRuns = Time.getRuns();

        //since some logic (incorrectly!) relies on Time.time, it has to be passed like this across several variables.
        Time.delta = timeDelta;
        Time.setInternalTime(timeCounter);
        Time.setRuns(timeRuns);
        int updates = 0;

        fixedCounter += Core.graphics.getDeltaTime();

        while(fixedCounter >= targetDelta && updates++ < maxUpdatesPerFrame){
            //this executes any pending tasks (manually reassigned), and increments internal time, which is local to this group
            Time.update();
            update();
            fixedCounter -= targetDelta;
        }

        timeCounter = Time.getInternalTime();

        Time.delta = prevDelta;
        Time.setInternalTime(prevTime);
        Time.setRuns(oldRuns);

        lastTimeAccess = Core.graphics.getFrameId();
    }

    public Seq<T> copy(){
        return copy(new Seq<>());
    }

    public Seq<T> copy(Seq<T> arr){
        arr.addAll(array);
        return arr;
    }

    public void each(Cons<T> cons){
        for(index = 0; index < array.size; index++){
            cons.get(array.items[index]);
        }
    }

    public void each(Boolf<T> filter, Cons<T> cons){
        for(index = 0; index < array.size; index++){
            if(filter.get(array.items[index])) cons.get(array.items[index]);
        }
    }

    public void invalidateDrawGrid(){
        drawGridDirty = true;
    }

    public int lastDrawCandidateCount(){
        return lastDrawCandidates;
    }

    public int drawGridRebuildCount(){
        return drawGridRebuilds;
    }

    private static int clampDrawCell(float coord, float invCell, int maxDim){
        float f = coord * invCell;
        if(f <= 0f) return 0;
        int c = (int)f;
        return c >= maxDim ? maxDim - 1 : c;
    }

    private void clearDrawGridRefs(){
        if(drawCellHead != null && drawDirtyCount > 0){
            for(int i = 0; i < drawDirtyCount; i++){
                drawCellHead[drawDirtyCells[i]] = -1;
            }
            drawDirtyCount = 0;
        }
        if(drawGridItems != null && drawGridCount > 0){
            Arrays.fill(drawGridItems, 0, drawGridCount, null);
            drawGridCount = 0;
        }
        if(drawOversized != null && drawOversizedCount > 0){
            Arrays.fill(drawOversized, 0, drawOversizedCount, null);
            drawOversizedCount = 0;
        }
        drawGridDirty = true;
    }

    private void rebuildDrawGrid(float worldW, float worldH, int cols, int rows, float invW, float invH, long curUpdateId, double curTime){
        int totalCells = cols * rows;
        if(drawCellHead == null || drawCellHead.length != totalCells){
            drawCellHead = new int[totalCells];
            Arrays.fill(drawCellHead, -1);
            drawDirtyCells = new int[Math.min(totalCells, 512)];
            drawDirtyCount = 0;
        }else if(drawDirtyCount > 0){
            int[] heads = drawCellHead;
            int[] dirty = drawDirtyCells;
            for(int i = 0, n = drawDirtyCount; i < n; i++){
                heads[dirty[i]] = -1;
            }
            drawDirtyCount = 0;
        }

        int total = array.size;
        if(drawGridItems == null || drawGridItems.length < total){
            int cap = Math.max(512, Integer.highestOneBit(Math.max(1, total) - 1) << 1);
            drawGridItems = new Drawc[cap];
            drawGridNext = new int[cap];
        }
        if(drawOversized == null){
            drawOversized = new Drawc[64];
        }

        int prevGridCount = drawGridCount;
        int prevOverCount = drawOversizedCount;

        int[] heads = drawCellHead;
        int[] dirty = drawDirtyCells;
        int dirtyCount = 0;
        Drawc[] gridItems = drawGridItems;
        int[] gridNext = drawGridNext;
        Drawc[] over = drawOversized;
        int gCount = 0;
        int overCount = 0;

        Object[] items = array.items;
        for(int i = 0; i < total; i++){
            Drawc draw = (Drawc)items[i];
            if(draw == null || !draw.isAdded() || (draw instanceof mindustry.gen.Bullet b && b.type == null)) continue;
            float dx = draw.x(), dy = draw.y();
            float clip = draw.clipSize();
            if(clip > DRAW_OVERSIZED_CLIP || !Float.isFinite(dx) || !Float.isFinite(dy)){
                if(overCount >= over.length){
                    over = drawOversized = Arrays.copyOf(over, over.length * 2);
                }
                over[overCount++] = draw;
            }else{
                int cx = clampDrawCell(dx, invW, cols);
                int cy = clampDrawCell(dy, invH, rows);
                int cell = cy * cols + cx;
                int prev = heads[cell];
                if(prev == -1){
                    if(dirtyCount >= dirty.length){
                        dirty = drawDirtyCells = Arrays.copyOf(dirty, dirty.length * 2);
                    }
                    dirty[dirtyCount++] = cell;
                }
                gridItems[gCount] = draw;
                gridNext[gCount] = prev;
                heads[cell] = gCount;
                gCount++;
            }
        }

        if(prevGridCount > gCount){
            Arrays.fill(gridItems, gCount, prevGridCount, null);
        }
        if(prevOverCount > overCount){
            Arrays.fill(over, overCount, prevOverCount, null);
        }

        drawGridWorldW = worldW;
        drawGridWorldH = worldH;
        drawGridCols = cols;
        drawGridRows = rows;
        drawDirtyCount = dirtyCount;
        drawGridCount = gCount;
        drawOversizedCount = overCount;
        drawGridDirty = false;
        drawGridUpdateId = curUpdateId;
        drawGridTime = curTime;
        drawGridRebuilds++;
    }

    private void drawFromSpatialGrid(Cons<T> cons, float vx, float vy, float vx2, float vy2, boolean drawTinyEffects, int cx1, int cx2, int cy1, int cy2){
        int[] heads = drawCellHead;
        Drawc[] gridItems = drawGridItems;
        int[] gridNext = drawGridNext;
        int cols = drawGridCols;
        int checked = 0;

        for(int cy = cy1; cy <= cy2; cy++){
            int rowBase = cy * cols;
            for(int cx = cx1; cx <= cx2; cx++){
                int idx = heads[rowBase + cx];
                while(idx != -1){
                    checked++;
                    Drawc draw = gridItems[idx];
                    idx = gridNext[idx];
                    if(draw == null || !draw.isAdded() || (draw instanceof mindustry.gen.Bullet b && b.type == null)) continue;
                    float clip = draw.clipSize();
                    if(!drawTinyEffects && clip < 24f && draw instanceof EffectState) continue;
                    float half = clip * 0.5f;
                    float dx = draw.x(), dy = draw.y();
                    if(dx + half > vx && dx - half < vx2 && dy + half > vy && dy - half < vy2){
                        cons.get((T)draw);
                    }
                }
            }
        }

        Drawc[] over = drawOversized;
        int overCount = drawOversizedCount;
        for(int i = 0; i < overCount; i++){
            checked++;
            Drawc draw = over[i];
            if(draw == null || !draw.isAdded() || (draw instanceof mindustry.gen.Bullet b && b.type == null)) continue;
            float clip = draw.clipSize();
            if(!drawTinyEffects && clip < 24f && draw instanceof EffectState) continue;
            float half = clip * 0.5f;
            float dx = draw.x(), dy = draw.y();
            if(dx + half > vx && dx - half < vx2 && dy + half > vy && dy - half < vy2){
                cons.get((T)draw);
            }
        }

        lastDrawCandidates = checked;
    }

    public void draw(Cons<T> cons){
        Core.camera.bounds(viewport);
        float vx = viewport.x, vy = viewport.y;
        float vx2 = vx + viewport.width, vy2 = vy + viewport.height;
        boolean drawTinyEffects = mindustry.graphics.Lod.l3;

        int total = array.size;
        if(total == 0){
            lastDrawCandidates = 0;
            return;
        }

        if(total >= DRAW_GRID_THRESHOLD && world != null && MultiCoreConfig.useSpatialGrid()){
            float worldW = world.unitWidth();
            float worldH = world.unitHeight();
            if(worldW > 0f && worldH > 0f){
                int cols = Math.max(1, Math.min(DRAW_MAX_DIM, Mathf.ceil(worldW / DRAW_CELL_SIZE)));
                int rows = Math.max(1, Math.min(DRAW_MAX_DIM, Mathf.ceil(worldH / DRAW_CELL_SIZE)));
                float invW = cols / worldW;
                float invH = rows / worldH;

                int cx1 = clampDrawCell(vx - DRAW_QUERY_PAD, invW, cols);
                int cx2 = clampDrawCell(vx2 + DRAW_QUERY_PAD, invW, cols);
                int cy1 = clampDrawCell(vy - DRAW_QUERY_PAD, invH, rows);
                int cy2 = clampDrawCell(vy2 + DRAW_QUERY_PAD, invH, rows);

                int visCells = (cx2 - cx1 + 1) * (cy2 - cy1 + 1);
                int totalCells = cols * rows;
                if(visCells * 4 < totalCells * 3){
                    long curUpdateId = state != null ? state.updateId : -1L;
                    double curTime = Time.time;
                    if(drawGridDirty
                        || drawCellHead == null
                        || drawGridCols != cols || drawGridRows != rows
                        || drawGridWorldW != worldW || drawGridWorldH != worldH
                        || drawGridUpdateId != curUpdateId
                        || drawGridTime != curTime){
                        rebuildDrawGrid(worldW, worldH, cols, rows, invW, invH, curUpdateId, curTime);
                    }
                    drawFromSpatialGrid(cons, vx, vy, vx2, vy2, drawTinyEffects, cx1, cx2, cy1, cy2);
                    return;
                }
            }
        }

        lastDrawCandidates = total;
        for(index = 0; index < array.size; index++){
            Drawc draw = (Drawc)array.items[index];
            if(draw == null || !draw.isAdded() || (draw instanceof mindustry.gen.Bullet b && b.type == null)) continue;
            float clip = draw.clipSize();
            if(!drawTinyEffects && clip < 24f && draw instanceof EffectState) continue;
            float half = clip * 0.5f;
            float dx = draw.x(), dy = draw.y();
            if(dx + half > vx && dx - half < vx2 && dy + half > vy && dy - half < vy2){
                cons.get((T)draw);
            }
        }
    }

    public boolean useTree(){
        return tree != null;
    }

    public boolean mappingEnabled(){
        return map != null;
    }

    @Nullable
    public T getByID(int id){
        if(map == null) throw new RuntimeException("Mapping is not enabled for group " + id + "!");
        return map.get(id);
    }

    public void removeByID(int id){
        if(map == null) throw new RuntimeException("Mapping is not enabled for group " + id + "!");
        T t = map.get(id);
        if(t != null){ //remove if present in map already
            t.remove();
        }
    }

    public void intersect(float x, float y, float width, float height, Cons<? super T> out){
        //don't waste time for empty groups
        if(isEmpty()) return;
        tree.intersect(x, y, width, height, out);
    }

    public boolean intersect(float x, float y, float width, float height, Boolf<? super T> out){
        //don't waste time for empty groups
        if(isEmpty()) return false;
        return tree.intersect(x, y, width, height, out);
    }

    public Seq<T> intersect(float x, float y, float width, float height){
        Seq<T> out = intersectArray.get();
        out.clear();
        //don't waste time for empty groups
        if(isEmpty()) return out;
        tree.intersect(x, y, width, height, out);
        return out;
    }

    public QuadTree tree(){
        if(tree == null) throw new RuntimeException("This group does not support quadtrees! Enable quadtrees when creating it.");
        return tree;
    }

    public Seq<T> rawSeq(){
        return array;
    }

    public void setListener(@Nullable GroupListener<T> listener){
        this.listener = listener;
    }

    public interface GroupListener<T>{
        void onAdd(T entity);
        void onRemove(T entity);
        void onClear();
    }

    /** Resizes the internal quadtree, if it is enabled.*/
    public void resize(float x, float y, float w, float h){
        if(tree != null){
            tree = MultiCoreConfig.useSpatialGrid() ? new SpatialGridQuadTree<>(new Rect(x, y, w, h)) : new QuadTree<>(new Rect(x, y, w, h));
        }
    }

    public boolean isEmpty(){
        return array.size == 0;
    }

    public T index(int i){
        return array.get(i);
    }

    public int size(){
        return array.size;
    }

    public boolean contains(Boolf<T> pred){
        return array.contains(pred);
    }

    public int count(Boolf<T> pred){
        return array.count(pred);
    }

    public void add(T type){
        if(type == null) throw new RuntimeException("Cannot add a null entity!");
        array.add(type);
        drawGridDirty = true;

        if(mappingEnabled()){
            map.put(type.id(), type);
        }

        if(listener != null){
            listener.onAdd(type);
        }
    }

    public int addIndex(T type){
        int index = array.size;
        add(type);
        return index;
    }

    public void remove(T type){
        if(clearing) return;
        if(type == null) throw new RuntimeException("Cannot remove a null entity!");
        int idx = array.indexOf(type, true);
        if(idx != -1){
            array.remove(idx);
            drawGridDirty = true;

            //fix incorrect HEAD index since it was swapped
            if(array.size > 0 && idx != array.size){
                var swapped = array.items[idx];
                if(indexer != null) indexer.change(swapped, idx);
            }

            if(map != null){
                map.remove(type.id());
            }

            //fix iteration index when removing
            if(index >= idx){
                index --;
            }

            if(listener != null){
                listener.onRemove(type);
            }
        }
    }

    public void removeIndex(T type, int position){
        if(clearing) return;
        if(type == null) throw new RuntimeException("Cannot remove a null entity!");
        if(position != -1){

            //rarely the entity index is wrong; fallback to slow implementation
            if(position >= array.size || array.items[position] != type){
                remove(type);
                return;
            }

            //swap head with current
            if(array.size > 1){
                var head = array.items[array.size - 1];
                if(indexer != null) indexer.change(head, position);
                array.items[position] = head;
            }

            array.size --;
            array.items[array.size] = null;
            drawGridDirty = true;

            if(map != null){
                map.remove(type.id());
            }

            //fix iteration index when removing
            if(index >= position){
                index --;
            }

            if(listener != null){
                listener.onRemove(type);
            }
        }
    }

    public void clear(){
        clearing = true;

        array.each(Entityc::remove);
        array.clear();
        clearDrawGridRefs();
        if(map != null) map.clear();
        Pools.freeAll(timeRuns, true);
        timeRuns.clear();

        clearing = false;

        if(listener != null){
            listener.onClear();
        }
    }

    @Nullable
    public T find(Boolf<T> pred){
        return array.find(pred);
    }

    @Nullable
    public T first(){
        return array.first();
    }

    @Override
    public Iterator<T> iterator(){
        return array.iterator();
    }

    @Override
    public String toString(){
        return array.toString();
    }
}
