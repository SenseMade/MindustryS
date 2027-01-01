package mindustry.async;

import arc.struct.*;
import mindustry.*;
import mindustry.entities.*;
import mindustry.entities.bullet.*;
import mindustry.gen.*;

/**
 * Parallelizes {@code Groups.bullet.update()} across worker threads for standard kinetic/homing/artillery
 * bullets (with deferred removals, trail effects, and building-tile impacts), falling back to a sequential
 * main-thread pass for custom movers or complex bullet subclasses.
 */
public final class ParallelBulletUpdater{
    private final Seq<Bullet> parallel = new Seq<>(false, 256, Bullet.class);
    private final Seq<Bullet> tail = new Seq<>(false, 64, Bullet.class);
    private final Seq<Bullet> residualCollide = new Seq<>(false, 64, Bullet.class);
    private int broadphaseStamp = 1;

    public void updateAndCollide(EntityGroup<Bullet> group){
        var seq = group.rawSeq();
        int total = seq.size;
        if(!MultiCoreConfig.useParallelBulletUpdates(total) || !MultiCoreConfig.useParallelCollisions(total)){
            update(group);
            group.collide();
            return;
        }

        partition(seq);

        if(MultiCoreConfig.useParallelBulletUpdates(parallel.size) && MultiCoreConfig.useParallelCollisions(parallel.size)){
            int stamp = ++broadphaseStamp;
            if(stamp == 0) stamp = ++broadphaseStamp;

            Vars.collisions.resetCollectedHits();
            Bullet[] items = parallel.items;
            int parallelCount = parallel.size;
            final int activeStamp = stamp;
            ParallelContext.forEachRange(parallelCount, 64, true, (slice, start, end) -> {
                for(int i = start; i < end; i++){
                    Bullet b = items[i];
                    if(b != null){
                        b.fusedBroadphaseId = activeStamp;
                        mindustry.mod.ModFaultQuarantine.runBulletUpdate(b);
                        if(b.fusedBroadphaseId == activeStamp){
                            Vars.collisions.collectBulletCollisions(b, slice);
                        }
                        items[i] = null;
                    }
                }
            });
            parallel.size = 0;

            updateSeq(tail);

            // Apply hits collected during the parallel worker pass (already-removed bullets are skipped)
            Vars.collisions.applyCollectedHits();

            // Collide tail bullets, newly spawned frag/interval bullets, and bullets whose tileRaycast snapped/deferred
            residualCollide.size = 0;
            Bullet[] afterRaw = seq.items;
            int afterTotal = seq.size;
            for(int i = 0; i < afterTotal; i++){
                Bullet b = afterRaw[i];
                if(b != null && b.isAdded() && b.fusedBroadphaseId != activeStamp){
                    residualCollide.add(b);
                }
            }

            if(residualCollide.size > 0){
                Bullet[] resItems = residualCollide.items;
                for(int i = 0, n = residualCollide.size; i < n; i++){
                    Bullet b = resItems[i];
                    if(b != null && b.isAdded()){
                        Vars.collisions.updateCollision(b);
                    }
                    resItems[i] = null;
                }
                residualCollide.size = 0;
            }
        }else{
            updateSeq(parallel);
            updateSeq(tail);
            group.collide();
        }
    }

    public void update(EntityGroup<Bullet> group){
        var seq = group.rawSeq();
        int total = seq.size;
        if(!MultiCoreConfig.useParallelBulletUpdates(total)){
            group.update();
            return;
        }

        partition(seq);

        if(parallel.size > 0){
            if(MultiCoreConfig.useParallelBulletUpdates(parallel.size)){
                Bullet[] items = parallel.items;
                ParallelContext.forEachRange(parallel.size, 64, true, (slice, start, end) -> {
                    for(int i = start; i < end; i++){
                        Bullet b = items[i];
                        if(b != null){
                            mindustry.mod.ModFaultQuarantine.runBulletUpdate(b);
                            items[i] = null;
                        }
                    }
                });
                parallel.size = 0;
            }else{
                updateSeq(parallel);
            }
        }

        updateSeq(tail);
    }

    private void partition(Seq<Bullet> seq){
        // Ensure per-team QuadTrees exist before workers run updateHoming() & collision broadphase queries
        var present = Vars.state.teams.present;
        for(int i = 0; i < present.size; i++){
            present.items[i].tree();
        }

        parallel.size = 0;
        tail.size = 0;
        int total = seq.size;
        Bullet[] raw = seq.items;
        for(int i = 0; i < total; i++){
            Bullet b = raw[i];
            if(b == null) continue;
            if(b.mover == null && isParallelSafe(b.type)){
                parallel.add(b);
            }else{
                tail.add(b);
            }
        }
    }

    private static void updateSeq(Seq<Bullet> list){
        if(list.size == 0) return;
        Bullet[] items = list.items;
        for(int i = 0, n = list.size; i < n; i++){
            Bullet b = items[i];
            if(b != null && b.isAdded()){
                mindustry.mod.ModFaultQuarantine.runBulletUpdate(b);
            }
            items[i] = null;
        }
        list.size = 0;
    }

    private static boolean isParallelSafe(BulletType type){
        byte safe = type.parallelUpdateSafe;
        if(safe == -1){
            Class<?> c = type.getClass();
            safe = type.parallelUpdateSafe = (byte)(
                c == BulletType.class ||
                c == BasicBulletType.class ||
                c == MissileBulletType.class ||
                c == BombBulletType.class ||
                c == ArtilleryBulletType.class ||
                c == FlakBulletType.class ||
                c == LiquidBulletType.class ? 1 : 0
            );
        }
        return safe == 1;
    }
}
