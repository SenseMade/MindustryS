package mindustry.async;

import arc.math.*;
import arc.struct.*;
import mindustry.*;
import mindustry.entities.*;
import mindustry.entities.abilities.*;
import mindustry.gen.*;
import mindustry.type.*;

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
            boolean modUnit = (u.type != null && u.type.minfo.mod != null)
                || mindustry.mod.ModFaultQuarantine.isModObject(u)
                || (u.controller() != null && mindustry.mod.ModFaultQuarantine.isModObject(u.controller()));
            if(modUnit || u instanceof Segmentc || (u instanceof Payloadc p && p.hasPayload())){
                tail.add(u);
            }else{
                snapshot.add(u);
            }
        }

        if(snapshot.size > 0){
            int count = snapshot.size;
            Unit[] items = snapshot.items;
            // Target ~200 units per worker thread to keep synchronization overhead far below compute savings
            ParallelContext.forEachRange(count, 200, true, (slice, start, end) -> {
                for(int i = start; i < end; i++){
                    Unit u = items[i];
                    if(u != null){
                        mindustry.mod.ModFaultQuarantine.runUnitUpdate(u);
                    }
                }
            });

            // Deterministic zero-allocation sequential post-pass for unit loop sounds and abilities
            boolean runSounds = !Vars.headless;
            for(int i = 0; i < count; i++){
                Unit u = items[i];
                items[i] = null;
                if(u == null || Float.isNaN(u.x) || Float.isNaN(u.y)) continue;
                if(runSounds){
                    UnitType type = u.type;
                    Vars.control.sound.loop(type.loopSound, u, type.loopSoundVolume);
                    if(type.moveSound != Sounds.none){
                        float progress = Mathf.clamp(u.vel.len() / type.speed);
                        float pitch = Mathf.lerp(type.moveSoundPitchMin, type.moveSoundPitchMax, progress);
                        Vars.control.sound.loop(type.moveSound, u, type.moveSoundVolume * progress, pitch);
                    }
                }
                Ability[] abilities = u.abilities;
                if(abilities != null && abilities.length > 0){
                    for(int j = 0, an = abilities.length; j < an; j++){
                        abilities[j].update(u);
                    }
                }
            }
            snapshot.size = 0;
        }

        if(tail.size > 0){
            Unit[] tailItems = tail.items;
            int tailSize = tail.size;
            for(int i = 0; i < tailSize; i++){
                Unit u = tailItems[i];
                if(u != null){
                    mindustry.mod.ModFaultQuarantine.runUnitUpdate(u);
                    tailItems[i] = null;
                }
            }
            tail.size = 0;
        }
    }
}
