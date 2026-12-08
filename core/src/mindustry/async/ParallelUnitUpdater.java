package mindustry.async;

import arc.struct.*;
import mindustry.*;
import mindustry.entities.*;
import mindustry.gen.*;

/**
 * Runs {@code Groups.unit.update()} across worker threads with thread-local query/scratch state
 * and deterministic main-thread flushing of buffered spawns, effects, sounds, abilities, and tile interactions.
 */
public final class ParallelUnitUpdater{
    private final Seq<Unit> snapshot = new Seq<>(false, 256, Unit.class);
    private final Seq<Unit> tail = new Seq<>(false, 32, Unit.class);

    public void update(EntityGroup<Unit> group){
        var seq = group.rawSeq();
        int total = seq.size;
        if(!MultiCoreConfig.useParallelUnits(total)){
            group.update();
            return;
        }

        // Ensure per-team QuadTrees exist before workers issue concurrent read queries
        var present = Vars.state.teams.present;
        for(int i = 0; i < present.size; i++){
            present.items[i].tree();
        }

        snapshot.size = 0;
        tail.size = 0;
        Unit[] raw = seq.items;
        for(int i = 0; i < total; i++){
            Unit u = raw[i];
            if(u == null) continue;
            if(u instanceof Segmentc || (u instanceof Payloadc p && p.hasPayload())){
                tail.add(u);
            }else{
                snapshot.add(u);
            }
        }

        if(snapshot.size > 0){
            Unit[] items = snapshot.items;
            // Target ~200 units per worker thread to keep synchronization overhead far below compute savings
            ParallelContext.forEachRange(snapshot.size, 200, true, (slice, start, end) -> {
                for(int i = start; i < end; i++){
                    Unit u = items[i];
                    if(u != null){
                        u.update();
                        items[i] = null;
                    }
                }
            });
            snapshot.size = 0;
        }

        if(tail.size > 0){
            Unit[] tailItems = tail.items;
            int tailSize = tail.size;
            for(int i = 0; i < tailSize; i++){
                Unit u = tailItems[i];
                if(u != null){
                    u.update();
                    tailItems[i] = null;
                }
            }
            tail.size = 0;
        }
    }
}
