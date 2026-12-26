package mindustry.async;

import arc.struct.*;
import mindustry.entities.*;
import mindustry.gen.*;

/**
 * Parallelizes {@code Groups.effect.update()} and safe {@code Groups.all} entity updates
 * ({@link Decal} and {@link Fire}) across worker threads with deferred expiration/damage/spread actions.
 */
public final class ParallelMiscUpdater{
    private final Seq<EffectState> effectSnap = new Seq<>(false, 256, EffectState.class);
    private final Seq<Entityc> parallelAll = new Seq<>(false, 256, Entityc.class);
    private final Seq<Entityc> tailAll = new Seq<>(false, 64, Entityc.class);

    public void updateEffects(EntityGroup<EffectState> group){
        var seq = group.rawSeq();
        int total = seq.size;
        if(!MultiCoreConfig.useParallelMisc(total)){
            group.update();
            return;
        }

        effectSnap.size = 0;
        effectSnap.ensureCapacity(total);
        System.arraycopy(seq.items, 0, effectSnap.items, 0, total);
        effectSnap.size = total;

        EffectState[] items = effectSnap.items;
        ParallelContext.forEachRange(total, 128, true, (slice, start, end) -> {
            for(int i = start; i < end; i++){
                EffectState e = items[i];
                if(e != null){
                    e.update();
                    items[i] = null;
                }
            }
        });
        effectSnap.size = 0;
    }

    public void updateAll(EntityGroup<Entityc> group){
        var seq = group.rawSeq();
        int total = seq.size;
        if(!MultiCoreConfig.useParallelMisc(total)){
            group.update();
            return;
        }

        // Fast pre-check: avoid copying Groups.all into parallelAll/tailAll unless enough parallelizable entities exist
        Entityc[] raw = seq.items;
        int parallelEligible = 0;
        for(int i = 0; i < total; i++){
            Entityc e = raw[i];
            if(e instanceof Decal || e instanceof Fire){
                parallelEligible++;
            }
        }
        if(!MultiCoreConfig.useParallelMisc(parallelEligible)){
            group.update();
            return;
        }

        parallelAll.size = 0;
        tailAll.size = 0;
        for(int i = 0; i < total; i++){
            Entityc e = raw[i];
            if(e == null) continue;
            if(e instanceof Decal || e instanceof Fire){
                parallelAll.add(e);
            }else{
                tailAll.add(e);
            }
        }

        if(parallelAll.size > 0){
            Entityc[] items = parallelAll.items;
            ParallelContext.forEachRange(parallelAll.size, 128, true, (slice, start, end) -> {
                for(int i = start; i < end; i++){
                    Entityc e = items[i];
                    if(e != null){
                        e.update();
                        items[i] = null;
                    }
                }
            });
            parallelAll.size = 0;
        }

        if(tailAll.size > 0){
            Entityc[] items = tailAll.items;
            for(int i = 0, n = tailAll.size; i < n; i++){
                Entityc e = items[i];
                if(e != null && e.isAdded()){
                    e.update();
                }
                items[i] = null;
            }
            tailAll.size = 0;
        }
    }
}
