package mindustry.async;

import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.entities.*;
import mindustry.gen.*;
import mindustry.world.*;
import mindustry.world.blocks.defense.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.liquid.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.production.*;
import mindustry.world.blocks.sandbox.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.blocks.units.*;

import java.util.*;

/**
 * Maintains O(1) persistent spatial chunks and pass buckets across {@code Groups.build} lifecycle
 * events, executing active buildings across three deterministic, race-free passes:
 * 1) 4-color 26x26 spatial chunks for local-neighbor blocks (conveyors, ducts, routers, bridges including phase bridges, non-core unloaders, conduits, drills, crafters, etc.).
 * 2) Parallel turret & projector update pass (read-only world/unit queries + buffered bullet/effect/sound/pulse deferrals).
 * 3) Sequential main-thread tail pass for long-range/global blocks (logic processors, core unloaders, heat conductors, payload conveyors, mass drivers, factories, cores, etc.).
 */
public final class ParallelBuildingUpdater implements EntityGroup.GroupListener<Building>{
    private static final int chunkSize = 26;
    private static final int BUCKET_NONE = -1, BUCKET_TURRET_PASS = -2, BUCKET_TAIL = -3;

    public static final byte GROUP_UNCLASSIFIED = -1;
    public static final byte GROUP_LOCAL = 0;
    public static final byte GROUP_TURRET = 1;
    public static final byte GROUP_TAIL = 2;
    public static final byte GROUP_UNLOADER = 3;
    public static final byte GROUP_PROJECTOR = 4;

    private int chunkW, chunkH;
    private Seq<Building>[] chunks = new Seq[0];
    private int[] chunkColorIndex = new int[0];
    private final IntSeq[] activeColors = {new IntSeq(), new IntSeq(), new IntSeq(), new IntSeq()};
    private final int[] colorBuildingCounts = new int[4];
    private final Seq<Building> turrets = new Seq<>(false, 128, Building.class);
    private final Seq<Building> tail = new Seq<>(false, 128, Building.class);
    private final Seq<Building> seqSnapshot = new Seq<>(false, 128, Building.class);

    private int localCount = 0;
    private int colorOrderDirtyMask = 0;
    private boolean synced = false;
    private @Nullable EntityGroup<Building> attachedGroup;

    // Opt-in profiler state (zero work when MultiCoreConfig.profileBuildings == false)
    private int profTicks = 0;
    private long profLocalNs = 0, profTurretNs = 0, profTailNs = 0;
    private int profLocalCount = 0, profTurretCount = 0, profTailCount = 0;
    private final ObjectIntMap<Block> profTailBlocks = new ObjectIntMap<>();
    private final Seq<ObjectIntMap.Entry<Block>> profSort = new Seq<>();

    public boolean isSynced(){
        return synced;
    }

    public int localCount(){
        return localCount;
    }

    public int turretCount(){
        return turrets.size;
    }

    public int tailCount(){
        return tail.size;
    }

    public IntSeq activeColorChunks(int color){
        return activeColors[color];
    }

    public int chunkBuildingCount(int chunkId){
        Seq<Building> bucket = chunkId >= 0 && chunkId < chunks.length ? chunks[chunkId] : null;
        return bucket == null ? 0 : bucket.size;
    }

    @Override
    public void onAdd(Building b){
        if(!synced || b == null) return;
        if(b instanceof CoreBlock.CoreBuild){
            resetBuckets();
            return;
        }
        trackAdd(b);
    }

    @Override
    public void onRemove(Building b){
        if(!synced || b == null) return;
        if(b instanceof CoreBlock.CoreBuild){
            resetBuckets();
            return;
        }
        trackRemove(b);
    }

    @Override
    public void onClear(){
        resetBuckets();
    }

    public void onBuildingProximityChanged(Building b){
        if(!synced || b == null || b.parallelBucket == BUCKET_NONE) return;
        trackRemove(b);
        trackAdd(b);
    }

    public void update(EntityGroup<Building> group){
        if(attachedGroup != group){
            if(attachedGroup != null){
                attachedGroup.setListener(null);
            }
            resetBuckets();
            attachedGroup = group;
            group.setListener(this);
        }

        var seq = group.rawSeq();
        int total = seq.size;
        if(!MultiCoreConfig.enabled || (!MultiCoreConfig.parallelBuildings && !MultiCoreConfig.parallelTurrets)
            || total < MultiCoreConfig.minTurretsForParallel
            || Vars.world == null || Vars.world.width() <= 0 || Vars.world.height() <= 0){
            if(synced){
                resetBuckets();
            }
            group.update();
            return;
        }

        ensureChunkGrid();

        if(!synced){
            Building[] items = seq.items;
            for(int i = 0; i < total; i++){
                Building b = items[i];
                if(b != null){
                    trackAdd(b);
                }
            }
            synced = true;
        }

        boolean profile = MultiCoreConfig.profileBuildings;
        long t0 = profile ? System.nanoTime() : 0L;

        // Pass 1: 4-color spatial checkerboard for local-neighborhood blocks
        if(localCount > 0){
            if(localCount < MultiCoreConfig.minBuildingsForParallel){
                for(int color = 0; color < 4; color++){
                    IntSeq colorChunks = activeColors[color];
                    // Iterate via snapshot index bounds safely; updateSequentialSafe snapshots per bucket
                    int chunkCount = colorChunks.size;
                    for(int i = 0; i < chunkCount && i < colorChunks.size; i++){
                        updateSequentialSafe(chunks[colorChunks.items[i]]);
                    }
                }
            }else{
                for(int color = 0; color < 4; color++){
                    IntSeq colorChunks = activeColors[color];
                    int chunkCount = colorChunks.size;
                    if(chunkCount == 0) continue;

                    int[] chunkIds = colorChunks.items;
                    if(chunkCount <= 2 || colorBuildingCounts[color] < MultiCoreConfig.minColorBuildingsForParallel){
                        for(int i = 0; i < chunkCount && i < colorChunks.size; i++){
                            updateSequentialSafe(chunks[chunkIds[i]]);
                        }
                    }else{
                        if((colorOrderDirtyMask & (1 << color)) != 0){
                            sortColorDescending(color);
                            colorOrderDirtyMask &= ~(1 << color);
                        }
                        ParallelContext.runTasks(chunkCount, true, taskIdx -> {
                            Seq<Building> bucket = chunks[chunkIds[taskIdx]];
                            Building[] bItems = bucket.items;
                            int bSize = bucket.size;
                            for(int j = 0; j < bSize; j++){
                                mindustry.mod.ModFaultQuarantine.runBuildingUpdate(bItems[j]);
                            }
                        });
                    }
                }
            }
        }

        long t1 = profile ? System.nanoTime() : 0L;

        // Pass 2: Parallel turret & projector updates
        int turretCount = turrets.size;
        if(turretCount > 0){
            if(MultiCoreConfig.useParallelTurrets(turretCount)){
                // Ensure per-team QuadTrees are initialized before parallel read queries
                var present = Vars.state.teams.present;
                for(int i = 0; i < present.size; i++){
                    present.items[i].tree();
                }

                Building[] tItems = turrets.items;
                ParallelContext.forEachRange(turretCount, 64, true, (slice, start, end) -> {
                    for(int i = start; i < end; i++){
                        Building b = tItems[i];
                        if(b instanceof Turret.TurretBuild tb && tb.controlled()){
                            ParallelContext.defer(() -> {
                                if(tb.isAdded()) mindustry.mod.ModFaultQuarantine.runBuildingUpdate(tb);
                            });
                        }else{
                            mindustry.mod.ModFaultQuarantine.runBuildingUpdate(b);
                        }
                    }
                });
            }else{
                updateSequentialSafe(turrets);
            }
        }

        long t2 = profile ? System.nanoTime() : 0L;
        int tailCount = tail.size;

        if(profile){
            profLocalNs += (t1 - t0);
            profTurretNs += (t2 - t1);
            profLocalCount = localCount;
            profTurretCount = turrets.size;
            profTailCount = tailCount;
            if((profTicks + 1) >= 300){
                profTailBlocks.clear();
                Building[] tailItems = tail.items;
                for(int i = 0; i < tailCount; i++){
                    profTailBlocks.increment(tailItems[i].block, 1);
                }
            }
        }

        // Pass 3: Sequential tail for long-range / global blocks (logic processors, core unloaders, mass drivers, factories, etc.)
        if(tailCount > 0){
            updateSequentialSafe(tail);
        }

        if(profile){
            profTailNs += (System.nanoTime() - t2);
            profTicks++;
            if(profTicks >= 300){
                profSort.clear();
                for(var entry : profTailBlocks.entries()){
                    var copy = new ObjectIntMap.Entry<Block>();
                    copy.key = entry.key;
                    copy.value = entry.value;
                    profSort.add(copy);
                }
                profSort.sort((a, b) -> Integer.compare(b.value, a.value));
                StringBuilder top = new StringBuilder();
                int limit = Math.min(3, profSort.size);
                for(int i = 0; i < limit; i++){
                    if(i > 0) top.append(", ");
                    top.append(profSort.get(i).key.name).append('=').append(profSort.get(i).value);
                }
                Log.info(
                    "[ParallelBuildingUpdater] counts(local=@, turret=@, tail=@) avgMs(local=@, turret=@, tail=@) topTail=[@]",
                    profLocalCount, profTurretCount, profTailCount,
                    Strings.fixed(profLocalNs / (profTicks * 1_000_000f), 3),
                    Strings.fixed(profTurretNs / (profTicks * 1_000_000f), 3),
                    Strings.fixed(profTailNs / (profTicks * 1_000_000f), 3),
                    top.toString()
                );
                profTicks = 0;
                profLocalNs = profTurretNs = profTailNs = 0;
            }
        }
    }

    /** Resumable cursor for time-sliced building updates across multiple frames. */
    public static final class SliceCursor{
        public int stage = 0; // 0..3 = spatial colors, 4 = turrets, 5 = tail, 6 = fallback flat list, 7 = done
        public int index = 0;
        public final Seq<Building> flatSnap = new Seq<>(false, 256, Building.class);

        public void reset(){
            stage = 0;
            index = 0;
            flatSnap.size = 0;
        }
    }

    /**
     * Resumable time-sliced variant of {@link #update(EntityGroup)} that yields cleanly once
     * {@code System.nanoTime() >= deadlineNs} (unless {@code finishNow} is true).
     * @return {@code true} when all building passes for this tick are complete.
     */
    public boolean stepSliced(EntityGroup<Building> group, SliceCursor cursor, long deadlineNs, boolean finishNow){
        if(finishNow && cursor.stage == 0 && cursor.index == 0){
            update(group);
            cursor.stage = 7;
            return true;
        }

        if(attachedGroup != group){
            if(attachedGroup != null){
                attachedGroup.setListener(null);
            }
            resetBuckets();
            attachedGroup = group;
            group.setListener(this);
        }

        var seq = group.rawSeq();
        int total = seq.size;
        boolean useSpatial = MultiCoreConfig.enabled
            && (MultiCoreConfig.parallelBuildings || MultiCoreConfig.parallelTurrets)
            && total >= MultiCoreConfig.minTurretsForParallel
            && Vars.world != null && Vars.world.width() > 0 && Vars.world.height() > 0;

        // Non-multicore / small-world flat sliced fallback (chunks of 64 buildings)
        if(!useSpatial && cursor.stage == 0 && cursor.index == 0){
            if(synced) resetBuckets();
            cursor.flatSnap.size = 0;
            cursor.flatSnap.ensureCapacity(total);
            System.arraycopy(seq.items, 0, cursor.flatSnap.items, 0, total);
            cursor.flatSnap.size = total;
            cursor.stage = 6;
            cursor.index = 0;
        }

        if(cursor.stage == 6){
            Building[] items = cursor.flatSnap.items;
            int n = cursor.flatSnap.size;
            while(cursor.index < n){
                int end = Math.min(n, cursor.index + 64);
                for(int i = cursor.index; i < end; i++){
                    Building b = items[i];
                    if(b != null && b.isAdded()){
                        mindustry.mod.ModFaultQuarantine.runBuildingUpdate(b);
                    }
                    items[i] = null;
                }
                cursor.index = end;
                if(!finishNow && cursor.index < n && System.nanoTime() >= deadlineNs){
                    return false;
                }
            }
            cursor.flatSnap.size = 0;
            cursor.stage = 7;
            return true;
        }

        ensureChunkGrid();
        if(!synced){
            Building[] items = seq.items;
            for(int i = 0; i < total; i++){
                Building b = items[i];
                if(b != null) trackAdd(b);
            }
            synced = true;
        }

        // Stages 0..3: 4 spatial checkerboard colors
        while(cursor.stage <= 3){
            int color = cursor.stage;
            IntSeq colorChunks = activeColors[color];
            int chunkCount = colorChunks.size;
            if(chunkCount > 0){
                int[] chunkIds = colorChunks.items;
                boolean parallelColor = localCount >= MultiCoreConfig.minBuildingsForParallel
                    && chunkCount > 2
                    && colorBuildingCounts[color] >= MultiCoreConfig.minColorBuildingsForParallel;
                if(parallelColor && cursor.index == 0){
                    if((colorOrderDirtyMask & (1 << color)) != 0){
                        sortColorDescending(color);
                        colorOrderDirtyMask &= ~(1 << color);
                    }
                    ParallelContext.runTasks(chunkCount, true, taskIdx -> {
                        Seq<Building> bucket = chunks[chunkIds[taskIdx]];
                        Building[] bItems = bucket.items;
                        int bSize = bucket.size;
                        for(int j = 0; j < bSize; j++){
                            Building b = bItems[j];
                            if(b != null && b.isAdded()) mindustry.mod.ModFaultQuarantine.runBuildingUpdate(b);
                        }
                    });
                    cursor.index = chunkCount;
                }else{
                    while(cursor.index < chunkCount && cursor.index < colorChunks.size){
                        updateSequentialSafe(chunks[chunkIds[cursor.index++]]);
                        if(!finishNow && cursor.index < chunkCount && System.nanoTime() >= deadlineNs){
                            return false;
                        }
                    }
                }
            }
            cursor.stage++;
            cursor.index = 0;
            if(!finishNow && System.nanoTime() >= deadlineNs){
                return false;
            }
        }

        // Stage 4: Turrets & projectors
        if(cursor.stage == 4){
            int turretCount = turrets.size;
            if(turretCount > 0){
                if(MultiCoreConfig.useParallelTurrets(turretCount) && cursor.index == 0){
                    var present = Vars.state.teams.present;
                    for(int i = 0; i < present.size; i++) present.items[i].tree();
                    Building[] tItems = turrets.items;
                    ParallelContext.forEachRange(turretCount, 64, true, (slice, start, end) -> {
                        for(int i = start; i < end; i++){
                            Building b = tItems[i];
                            if(b == null || !b.isAdded()) continue;
                            if(b instanceof Turret.TurretBuild tb && tb.controlled()){
                                ParallelContext.defer(() -> {
                                    if(tb.isAdded()) mindustry.mod.ModFaultQuarantine.runBuildingUpdate(tb);
                                });
                            }else{
                                mindustry.mod.ModFaultQuarantine.runBuildingUpdate(b);
                            }
                        }
                    });
                    cursor.index = turretCount;
                }else{
                    if(cursor.index == 0){
                        cursor.flatSnap.size = 0;
                        cursor.flatSnap.ensureCapacity(turretCount);
                        System.arraycopy(turrets.items, 0, cursor.flatSnap.items, 0, turretCount);
                        cursor.flatSnap.size = turretCount;
                    }
                    Building[] items = cursor.flatSnap.items;
                    int n = cursor.flatSnap.size;
                    while(cursor.index < n){
                        int end = Math.min(n, cursor.index + 64);
                        for(int i = cursor.index; i < end; i++){
                            Building b = items[i];
                            if(b != null && b.isAdded()) mindustry.mod.ModFaultQuarantine.runBuildingUpdate(b);
                            items[i] = null;
                        }
                        cursor.index = end;
                        if(!finishNow && cursor.index < n && System.nanoTime() >= deadlineNs){
                            return false;
                        }
                    }
                    cursor.flatSnap.size = 0;
                }
            }
            cursor.stage = 5;
            cursor.index = 0;
            if(!finishNow && System.nanoTime() >= deadlineNs){
                return false;
            }
        }

        // Stage 5: Sequential tail (logic processors, factories, cores, mass drivers, etc.) in batches of 32
        if(cursor.stage == 5){
            int tailCount = tail.size;
            if(tailCount > 0){
                if(cursor.index == 0){
                    cursor.flatSnap.size = 0;
                    cursor.flatSnap.ensureCapacity(tailCount);
                    System.arraycopy(tail.items, 0, cursor.flatSnap.items, 0, tailCount);
                    cursor.flatSnap.size = tailCount;
                }
                Building[] items = cursor.flatSnap.items;
                int n = cursor.flatSnap.size;
                while(cursor.index < n){
                    int end = Math.min(n, cursor.index + 32);
                    for(int i = cursor.index; i < end; i++){
                        Building b = items[i];
                        if(b != null && b.isAdded()) mindustry.mod.ModFaultQuarantine.runBuildingUpdate(b);
                        items[i] = null;
                    }
                    cursor.index = end;
                    if(!finishNow && cursor.index < n && System.nanoTime() >= deadlineNs){
                        return false;
                    }
                }
                cursor.flatSnap.size = 0;
            }
            cursor.stage = 7;
            cursor.index = 0;
        }

        return true;
    }

    private void trackAdd(Building b){
        if(b.parallelBucket != BUCKET_NONE) return;

        byte groupType = b.block.parallelGroup;
        if(groupType == GROUP_UNCLASSIFIED){
            groupType = b.block.parallelGroup = classify(b);
        }

        if(groupType == GROUP_LOCAL || (groupType == GROUP_UNLOADER && !hasCoreLinkedNeighbor(b))){
            int cx = Math.max(0, Math.min(chunkW - 1, b.tile.x / chunkSize));
            int cy = Math.max(0, Math.min(chunkH - 1, b.tile.y / chunkSize));
            int idx = cx + cy * chunkW;
            Seq<Building> bucket = chunks[idx];
            if(bucket == null){
                bucket = chunks[idx] = new Seq<>(false, 16, Building.class);
            }
            int color = (cx & 1) | ((cy & 1) << 1);
            if(bucket.size == 0){
                chunkColorIndex[idx] = activeColors[color].size;
                activeColors[color].add(idx);
            }
            colorOrderDirtyMask |= (1 << color);
            b.parallelBucket = idx;
            b.parallelIndex = bucket.size;
            bucket.add(b);
            colorBuildingCounts[color]++;
            localCount++;
        }else if(groupType == GROUP_TURRET || groupType == GROUP_PROJECTOR){
            b.parallelBucket = BUCKET_TURRET_PASS;
            b.parallelIndex = turrets.size;
            turrets.add(b);
        }else{
            b.parallelBucket = BUCKET_TAIL;
            b.parallelIndex = tail.size;
            tail.add(b);
        }
    }

    private void trackRemove(Building b){
        int bucketId = b.parallelBucket;
        if(bucketId == BUCKET_NONE) return;

        int pos = b.parallelIndex;
        Seq<Building> list = bucketId >= 0 ? chunks[bucketId] : (bucketId == BUCKET_TURRET_PASS ? turrets : tail);
        if(list == null || pos < 0 || pos >= list.size || list.items[pos] != b){
            resetBuckets();
            return;
        }

        int last = list.size - 1;
        Building[] arr = list.items;
        if(pos != last){
            Building moved = arr[last];
            arr[pos] = moved;
            moved.parallelIndex = pos;
        }
        arr[last] = null;
        list.size = last;
        b.parallelBucket = BUCKET_NONE;
        b.parallelIndex = -1;

        if(bucketId >= 0){
            localCount--;
            int cx = bucketId % chunkW;
            int cy = bucketId / chunkW;
            int color = (cx & 1) | ((cy & 1) << 1);
            colorBuildingCounts[color]--;
            colorOrderDirtyMask |= (1 << color);
            if(last == 0){
                IntSeq active = activeColors[color];
                int colorPos = chunkColorIndex[bucketId];
                if(colorPos >= 0 && colorPos < active.size && active.items[colorPos] == bucketId){
                    int activeLast = active.size - 1;
                    if(colorPos != activeLast){
                        int movedChunk = active.items[activeLast];
                        active.items[colorPos] = movedChunk;
                        chunkColorIndex[movedChunk] = colorPos;
                    }
                    active.size = activeLast;
                }
                chunkColorIndex[bucketId] = -1;
            }
        }
    }

    private void sortColorDescending(int color){
        IntSeq active = activeColors[color];
        int n = active.size;
        if(n <= 1) return;
        int[] ids = active.items;
        boolean moved = false;

        for(int i = 1; i < n; i++){
            int keyId = ids[i];
            int keySize = chunks[keyId].size;
            int j = i - 1;
            if(chunks[ids[j]].size >= keySize) continue;

            moved = true;
            while(j >= 0 && chunks[ids[j]].size < keySize){
                ids[j + 1] = ids[j];
                j--;
            }
            ids[j + 1] = keyId;
        }

        if(moved){
            for(int i = 0; i < n; i++){
                chunkColorIndex[ids[i]] = i;
            }
        }
    }

    private void resetBuckets(){
        for(int color = 0; color < 4; color++){
            IntSeq active = activeColors[color];
            int[] activeIds = active.items;
            for(int i = 0, n = active.size; i < n; i++){
                Seq<Building> bucket = chunks[activeIds[i]];
                clearBucketList(bucket);
                chunkColorIndex[activeIds[i]] = -1;
            }
            active.clear();
            colorBuildingCounts[color] = 0;
        }
        clearBucketList(turrets);
        clearBucketList(tail);
        localCount = 0;
        colorOrderDirtyMask = 0;
        synced = false;
    }

    private static void clearBucketList(@Nullable Seq<Building> list){
        if(list == null || list.size == 0) return;
        Building[] items = list.items;
        for(int i = 0, n = list.size; i < n; i++){
            Building b = items[i];
            if(b != null){
                b.parallelBucket = BUCKET_NONE;
                b.parallelIndex = -1;
                items[i] = null;
            }
        }
        list.size = 0;
    }

    private void ensureChunkGrid(){
        int w = Math.max(1, (Vars.world.width() + chunkSize - 1) / chunkSize);
        int h = Math.max(1, (Vars.world.height() + chunkSize - 1) / chunkSize);
        int needed = w * h;
        if(w != chunkW || h != chunkH || chunks.length < needed){
            if(synced){
                resetBuckets();
            }
            chunkW = w;
            chunkH = h;
            if(chunks.length < needed){
                @SuppressWarnings("unchecked")
                Seq<Building>[] next = new Seq[needed];
                System.arraycopy(chunks, 0, next, 0, chunks.length);
                chunks = next;

                int[] nextColorIdx = new int[needed];
                System.arraycopy(chunkColorIndex, 0, nextColorIdx, 0, chunkColorIndex.length);
                Arrays.fill(nextColorIdx, chunkColorIndex.length, needed, -1);
                chunkColorIndex = nextColorIdx;
            }
        }
    }

    private void updateSequentialSafe(Seq<Building> list){
        int size = list.size;
        if(size == 0) return;

        seqSnapshot.size = 0;
        seqSnapshot.ensureCapacity(size);
        System.arraycopy(list.items, 0, seqSnapshot.items, 0, size);
        seqSnapshot.size = size;

        Building[] snap = seqSnapshot.items;
        for(int i = 0; i < size; i++){
            Building b = snap[i];
            snap[i] = null;
            if(b != null && b.isAdded()){
                mindustry.mod.ModFaultQuarantine.runBuildingUpdate(b);
            }
        }
        seqSnapshot.size = 0;
    }

    private static boolean hasCoreLinkedNeighbor(Building b){
        Seq<Building> prox = b.proximity;
        Building[] proxItems = prox.items;
        for(int i = 0, n = prox.size; i < n; i++){
            Building other = proxItems[i];
            if(other instanceof CoreBlock.CoreBuild || (other instanceof StorageBlock.StorageBuild sb && sb.linkedCore != null)){
                return true;
            }
        }
        return false;
    }

    private static byte classify(Building b){
        // Never run modded building subclasses on worker threads: custom updateTile() overrides may mutate
        // global state, Groups, Events, or distant tiles unsafely. Route them to the main-thread tail pass.
        if(b == null || b.block == null || b.block.minfo.mod != null || mindustry.mod.ModFaultQuarantine.isModObject(b)){
            return GROUP_TAIL;
        }
        if(isLocalSafe(b)) return GROUP_LOCAL;
        if(b instanceof Turret.TurretBuild) return GROUP_TURRET;
        if(b instanceof Unloader.UnloaderBuild || b instanceof DirectionalUnloader.DirectionalUnloaderBuild) return GROUP_UNLOADER;
        if(b instanceof MendProjector.MendBuild ||
           b instanceof OverdriveProjector.OverdriveBuild ||
           b instanceof ForceProjector.ForceBuild ||
           b instanceof PointDefenseTurret.PointDefenseBuild ||
           b instanceof TractorBeamTurret.TractorBeamBuild ||
           b instanceof ShockwaveTower.ShockwaveTowerBuild ||
           b instanceof RepairTurret.RepairPointBuild ||
           b instanceof RepairTower.RepairTowerBuild) return GROUP_PROJECTOR;
        return GROUP_TAIL;
    }

    private static boolean isLocalSafe(Building b){
        // Purely local-neighbor or short-range (< chunkSize / 2) blocks safe for 4-color 26x26 checkerboard chunks
        return
            b instanceof Conveyor.ConveyorBuild ||
            b instanceof StackConveyor.StackConveyorBuild ||
            b instanceof Duct.DuctBuild ||
            b instanceof Router.RouterBuild ||
            b instanceof Junction.JunctionBuild ||
            b instanceof OverflowGate.OverflowGateBuild ||
            b instanceof Sorter.SorterBuild ||
            b instanceof OverflowDuct.OverflowDuctBuild ||
            b instanceof StackRouter.StackRouterBuild ||
            b instanceof DuctRouter.DuctRouterBuild ||
            b instanceof DuctJunction.DuctJunctionBuild ||
            b instanceof Conduit.ConduitBuild ||
            b instanceof LiquidRouter.LiquidRouterBuild ||
            b instanceof LiquidJunction.LiquidJunctionBuild ||
            (b instanceof DirectionBridge.DirectionBridgeBuild && ((DirectionBridge)b.block).range * 2 < chunkSize) ||
            (b instanceof ItemBridge.ItemBridgeBuild && ((ItemBridge)b.block).range * 2 < chunkSize) ||
            b instanceof Pump.PumpBuild ||
            b instanceof Drill.DrillBuild ||
            (b instanceof BeamDrill.BeamDrillBuild && ((BeamDrill)b.block).range * 2 < chunkSize) ||
            b instanceof WallCrafter.WallCrafterBuild ||
            b instanceof GenericCrafter.GenericCrafterBuild ||
            b instanceof Separator.SeparatorBuild ||
            b instanceof Incinerator.IncineratorBuild ||
            b instanceof ItemIncinerator.ItemIncineratorBuild ||
            b instanceof ThermalGenerator.ThermalGeneratorBuild ||
            b instanceof SolarGenerator.SolarGeneratorBuild ||
            b instanceof ConsumeGenerator.ConsumeGeneratorBuild ||
            b instanceof Battery.BatteryBuild ||
            b instanceof LightBlock.LightBuild ||
            b instanceof ItemSource.ItemSourceBuild ||
            b instanceof ItemVoid.ItemVoidBuild ||
            b instanceof LiquidSource.LiquidSourceBuild ||
            b instanceof LiquidVoid.LiquidVoidBuild ||
            b instanceof Wall.WallBuild ||
            b instanceof Door.DoorBuild;
    }
}
