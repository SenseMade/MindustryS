package mindustry.core;

import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.entities.units.*;
import mindustry.gen.*;
import mindustry.world.blocks.defense.turrets.*;

/**
 * Zero-GC 3-slot snapshot-swap render interpolator for Units (position, body &amp; weapon mount angles),
 * Bullets (position &amp; angle), Turret barrel rotations, Effects, and {@link Time#time} (water/shields/weather).
 *
 * <p>On every completed simulation tick, {@link #captureCompletedTick(float)} shifts Completed Tick N
 * into {@code prev} and captures the newly completed world into {@code curr} (snapping newly spawned
 * or teleported entities cleanly without streaking).
 *
 * <p>Right before drawing a frame, {@link #beginRender(float)} temporarily swaps live transforms to
 * {@code lerp(prev, curr, alpha)} and restores every live value in {@link #endRender()} immediately
 * after drawing — keeping simulation state 100% untouched even while Tick N+1 is halfway sliced.
 */
public final class RenderInterpolator{
    /** Distance squared beyond which a 1-tick jump is treated as a teleport and snapped cleanly (16 tiles). */
    public static final float TELEPORT_DIST_SQ = 128f * 128f;

    private static final class UnitSnap{
        int stamp;
        float prevX, prevY, prevRot;
        float currX, currY, currRot;
        float[] prevMountRot = new float[0];
        float[] currMountRot = new float[0];
        int mountCount;
        // Live restore slot during draw
        float savedX, savedY, savedRot;
        float[] savedMountRot = new float[0];
        boolean swapped;
    }

    private static final class BulletSnap{
        int stamp;
        float prevX, prevY, prevRot;
        float currX, currY, currRot;
        float savedX, savedY, savedVelX, savedVelY;
        boolean swapped;
    }

    private static final class TurretSnap{
        int stamp;
        float prevRot, currRot;
        float savedRot;
        boolean swapped;
    }

    private static final class EffectSnap{
        int stamp;
        float prevTime, currTime;
        float savedTime;
        boolean swapped;
    }

    private final IntMap<UnitSnap> unitSnaps = new IntMap<>(256);
    private final IntMap<BulletSnap> bulletSnaps = new IntMap<>(512);
    private final IntMap<TurretSnap> turretSnaps = new IntMap<>(256);
    private final IntMap<EffectSnap> effectSnaps = new IntMap<>(256);

    private final Seq<Unit> swappedUnits = new Seq<>(false, 256, Unit.class);
    private final Seq<UnitSnap> swappedUnitSnaps = new Seq<>(false, 256, UnitSnap.class);
    private final Seq<Bullet> swappedBullets = new Seq<>(false, 512, Bullet.class);
    private final Seq<BulletSnap> swappedBulletSnaps = new Seq<>(false, 512, BulletSnap.class);
    private final Seq<BaseTurret.BaseTurretBuild> swappedTurrets = new Seq<>(false, 256, BaseTurret.BaseTurretBuild.class);
    private final Seq<TurretSnap> swappedTurretSnaps = new Seq<>(false, 256, TurretSnap.class);
    private final Seq<EffectState> swappedEffects = new Seq<>(false, 256, EffectState.class);
    private final Seq<EffectSnap> swappedEffectSnaps = new Seq<>(false, 256, EffectSnap.class);

    private final IntSeq pruneKeys = new IntSeq(64);

    private int captureStamp = 0;
    private boolean hasSnapshot = false;
    private boolean inRenderSwap = false;
    private float prevTickTime = 0f;
    private float currTickTime = 0f;
    private float savedLiveTime = 0f;
    private float lastAlpha = 1f;

    public boolean hasSnapshot(){
        return hasSnapshot;
    }

    public float lastAlpha(){
        return lastAlpha;
    }

    public void reset(){
        if(inRenderSwap) endRender();
        unitSnaps.clear();
        bulletSnaps.clear();
        turretSnaps.clear();
        effectSnaps.clear();
        captureStamp = 0;
        hasSnapshot = false;
        prevTickTime = Time.time;
        currTickTime = Time.time;
        lastAlpha = 1f;
    }

    /** Captures a consistent completed simulation tick into the {@code prev -> curr} snapshot pair. */
    public void captureCompletedTick(float tickTime){
        if(inRenderSwap) endRender();
        int stamp = ++captureStamp;
        if(stamp == 0) stamp = ++captureStamp;

        if(!hasSnapshot){
            prevTickTime = tickTime;
            currTickTime = tickTime;
        }else{
            prevTickTime = currTickTime;
            currTickTime = tickTime;
        }

        // 1. Units (position, body angle, weapon mount angles)
        if(Groups.unit != null){
            var uSeq = Groups.unit.rawSeq();
            Unit[] items = uSeq.items;
            for(int i = 0, n = uSeq.size; i < n; i++){
                Unit u = items[i];
                if(u == null) continue;
                captureUnit(u, stamp);
            }
        }

        // 2. Bullets (position, angle)
        if(Groups.bullet != null){
            var bSeq = Groups.bullet.rawSeq();
            Bullet[] items = bSeq.items;
            for(int i = 0, n = bSeq.size; i < n; i++){
                Bullet b = items[i];
                if(b == null) continue;
                captureBullet(b, stamp);
            }
        }

        // 3. Turrets (barrel rotation)
        if(Groups.build != null){
            var blSeq = Groups.build.rawSeq();
            Building[] items = blSeq.items;
            for(int i = 0, n = blSeq.size; i < n; i++){
                Building b = items[i];
                if(b instanceof BaseTurret.BaseTurretBuild tb){
                    captureTurret(tb, stamp);
                }
            }
        }

        // 4. Effects (smooth lifetime progression)
        if(Groups.effect != null){
            var eSeq = Groups.effect.rawSeq();
            EffectState[] items = eSeq.items;
            for(int i = 0, n = eSeq.size; i < n; i++){
                EffectState e = items[i];
                if(e == null) continue;
                captureEffect(e, stamp);
            }
        }

        // Periodically prune dead entity IDs every 16 ticks to keep memory tightly bounded
        if((stamp & 15) == 0){
            pruneStale(unitSnaps, stamp);
            pruneStaleBullets(stamp);
            pruneStaleTurrets(stamp);
            pruneStaleEffects(stamp);
        }

        hasSnapshot = true;
    }

    private void captureUnit(Unit u, int stamp){
        int id = u.id();
        UnitSnap s = unitSnaps.get(id);
        float x = u.x, y = u.y, rot = u.rotation;
        WeaponMount[] mounts = u.mounts;
        int mc = mounts != null ? mounts.length : 0;

        if(s == null){
            s = new UnitSnap();
            unitSnaps.put(id, s);
            s.prevX = s.currX = x;
            s.prevY = s.currY = y;
            s.prevRot = s.currRot = rot;
            ensureMountCap(s, mc);
            for(int m = 0; m < mc; m++){
                float mr = mounts[m].rotation;
                s.prevMountRot[m] = s.currMountRot[m] = mr;
            }
        }else{
            float dx = x - s.currX;
            float dy = y - s.currY;
            boolean teleport = (dx * dx + dy * dy) > TELEPORT_DIST_SQ || (stamp - s.stamp) > 2;
            if(teleport){
                s.prevX = s.currX = x;
                s.prevY = s.currY = y;
                s.prevRot = s.currRot = rot;
            }else{
                s.prevX = s.currX;
                s.prevY = s.currY;
                s.prevRot = s.currRot;
                s.currX = x;
                s.currY = y;
                s.currRot = rot;
            }
            ensureMountCap(s, mc);
            for(int m = 0; m < mc; m++){
                float mr = mounts[m].rotation;
                if(teleport){
                    s.prevMountRot[m] = s.currMountRot[m] = mr;
                }else{
                    s.prevMountRot[m] = s.currMountRot[m];
                    s.currMountRot[m] = mr;
                }
            }
        }
        s.mountCount = mc;
        s.stamp = stamp;
    }

    private static void ensureMountCap(UnitSnap s, int mc){
        if(s.prevMountRot.length < mc){
            s.prevMountRot = new float[mc];
            s.currMountRot = new float[mc];
            s.savedMountRot = new float[mc];
        }
    }

    private void captureBullet(Bullet b, int stamp){
        int id = b.id();
        BulletSnap s = bulletSnaps.get(id);
        float x = b.x, y = b.y, rot = b.rotation();
        if(s == null){
            s = new BulletSnap();
            bulletSnaps.put(id, s);
            s.prevX = s.currX = x;
            s.prevY = s.currY = y;
            s.prevRot = s.currRot = rot;
        }else{
            float dx = x - s.currX;
            float dy = y - s.currY;
            if((dx * dx + dy * dy) > TELEPORT_DIST_SQ || (stamp - s.stamp) > 2){
                s.prevX = s.currX = x;
                s.prevY = s.currY = y;
                s.prevRot = s.currRot = rot;
            }else{
                s.prevX = s.currX;
                s.prevY = s.currY;
                s.prevRot = s.currRot;
                s.currX = x;
                s.currY = y;
                s.currRot = rot;
            }
        }
        s.stamp = stamp;
    }

    private void captureTurret(BaseTurret.BaseTurretBuild tb, int stamp){
        int pos = tb.pos();
        TurretSnap s = turretSnaps.get(pos);
        float rot = tb.rotation;
        if(s == null){
            s = new TurretSnap();
            turretSnaps.put(pos, s);
            s.prevRot = s.currRot = rot;
        }else if((stamp - s.stamp) > 2){
            s.prevRot = s.currRot = rot;
        }else{
            s.prevRot = s.currRot;
            s.currRot = rot;
        }
        s.stamp = stamp;
    }

    private void captureEffect(EffectState e, int stamp){
        int id = e.id();
        EffectSnap s = effectSnaps.get(id);
        float t = e.time;
        if(s == null){
            s = new EffectSnap();
            effectSnaps.put(id, s);
            s.prevTime = s.currTime = t;
        }else if(t < s.currTime || (stamp - s.stamp) > 2){
            s.prevTime = s.currTime = t;
        }else{
            s.prevTime = s.currTime;
            s.currTime = t;
        }
        s.stamp = stamp;
    }

    /**
     * Resolves the smoothly interpolated world position of a unit (used for Camera Follow so the
     * player's ship stays rock-solid dead-center with zero jitter).
     */
    public boolean resolveInterpolatedUnitPos(@Nullable Unit u, float alpha, Vec2 out){
        if(u == null || out == null) return false;
        if(!hasSnapshot){
            out.set(u.x, u.y);
            return false;
        }
        UnitSnap s = unitSnaps.get(u.id());
        if(s == null || s.stamp != captureStamp){
            out.set(u.x, u.y);
            return false;
        }
        float a = Mathf.clamp(alpha, 0f, 1f);
        out.set(
            Mathf.lerp(s.prevX, s.currX, a),
            Mathf.lerp(s.prevY, s.currY, a)
        );
        return true;
    }

    /**
     * Temporarily swaps live entity/turret/effect/time values to {@code lerp(prev, curr, alpha)}
     * right before rendering. MUST be paired with {@link #endRender()} in a {@code finally} block.
     */
    public void beginRender(float alpha){
        lastAlpha = Mathf.clamp(alpha, 0f, 1f);
        if(!hasSnapshot || inRenderSwap) return;
        // Note: even when alpha == 1.0, if Tick N+1 is halfway sliced we MUST still swap to curr (Tick N)
        // so half-updated Tick N+1 entities don't tear against Tick N entities!
        inRenderSwap = true;
        float a = lastAlpha;

        savedLiveTime = Time.time;
        Time.time = Mathf.lerp(prevTickTime, currTickTime, a);

        swappedUnits.size = 0;
        swappedUnitSnaps.size = 0;
        if(Groups.unit != null){
            var uSeq = Groups.unit.rawSeq();
            Unit[] items = uSeq.items;
            for(int i = 0, n = uSeq.size; i < n; i++){
                Unit u = items[i];
                if(u == null) continue;
                UnitSnap s = unitSnaps.get(u.id());
                if(s == null || s.stamp != captureStamp) continue;

                s.savedX = u.x;
                s.savedY = u.y;
                s.savedRot = u.rotation;
                u.x = Mathf.lerp(s.prevX, s.currX, a);
                u.y = Mathf.lerp(s.prevY, s.currY, a);
                u.rotation = slerpAngle(s.prevRot, s.currRot, a);

                WeaponMount[] mounts = u.mounts;
                if(mounts != null && s.mountCount > 0){
                    int mc = Math.min(mounts.length, s.mountCount);
                    for(int m = 0; m < mc; m++){
                        s.savedMountRot[m] = mounts[m].rotation;
                        mounts[m].rotation = slerpAngle(s.prevMountRot[m], s.currMountRot[m], a);
                    }
                }
                s.swapped = true;
                swappedUnits.add(u);
                swappedUnitSnaps.add(s);
            }
        }

        swappedBullets.size = 0;
        swappedBulletSnaps.size = 0;
        if(Groups.bullet != null){
            var bSeq = Groups.bullet.rawSeq();
            Bullet[] items = bSeq.items;
            for(int i = 0, n = bSeq.size; i < n; i++){
                Bullet b = items[i];
                if(b == null) continue;
                BulletSnap s = bulletSnaps.get(b.id());
                if(s == null || s.stamp != captureStamp) continue;

                s.savedX = b.x;
                s.savedY = b.y;
                s.savedVelX = b.vel.x;
                s.savedVelY = b.vel.y;
                b.x = Mathf.lerp(s.prevX, s.currX, a);
                b.y = Mathf.lerp(s.prevY, s.currY, a);
                // Only adjust velocity angle when bullet actually turned and has non-zero velocity
                if(!b.vel.isZero(0.0001f) && Angles.angleDist(s.prevRot, s.currRot) > 0.01f){
                    float blendedRot = slerpAngle(s.prevRot, s.currRot, a);
                    if(!Float.isNaN(blendedRot)){
                        b.rotation(blendedRot);
                    }
                }
                s.swapped = true;
                swappedBullets.add(b);
                swappedBulletSnaps.add(s);
            }
        }

        swappedTurrets.size = 0;
        swappedTurretSnaps.size = 0;
        if(Groups.build != null){
            var blSeq = Groups.build.rawSeq();
            Building[] items = blSeq.items;
            for(int i = 0, n = blSeq.size; i < n; i++){
                Building b = items[i];
                if(!(b instanceof BaseTurret.BaseTurretBuild tb)) continue;
                TurretSnap s = turretSnaps.get(tb.pos());
                if(s == null || s.stamp != captureStamp) continue;

                s.savedRot = tb.rotation;
                tb.rotation = slerpAngle(s.prevRot, s.currRot, a);
                s.swapped = true;
                swappedTurrets.add(tb);
                swappedTurretSnaps.add(s);
            }
        }

        swappedEffects.size = 0;
        swappedEffectSnaps.size = 0;
        if(Groups.effect != null){
            var eSeq = Groups.effect.rawSeq();
            EffectState[] items = eSeq.items;
            for(int i = 0, n = eSeq.size; i < n; i++){
                EffectState e = items[i];
                if(e == null) continue;
                EffectSnap s = effectSnaps.get(e.id());
                if(s == null || s.stamp != captureStamp) continue;

                s.savedTime = e.time;
                e.time = Mathf.lerp(s.prevTime, s.currTime, a);
                s.swapped = true;
                swappedEffects.add(e);
                swappedEffectSnaps.add(s);
            }
        }
    }

    /** Restores every swapped live simulation value bit-exactly right after rendering completes. */
    public void endRender(){
        if(!inRenderSwap) return;
        inRenderSwap = false;
        Time.time = savedLiveTime;

        Unit[] uItems = swappedUnits.items;
        UnitSnap[] usItems = swappedUnitSnaps.items;
        for(int i = 0, n = swappedUnits.size; i < n; i++){
            Unit u = uItems[i];
            UnitSnap s = usItems[i];
            if(u != null && s != null && s.swapped){
                u.x = s.savedX;
                u.y = s.savedY;
                u.rotation = s.savedRot;
                WeaponMount[] mounts = u.mounts;
                if(mounts != null && s.mountCount > 0){
                    int mc = Math.min(mounts.length, s.mountCount);
                    for(int m = 0; m < mc; m++){
                        mounts[m].rotation = s.savedMountRot[m];
                    }
                }
                s.swapped = false;
            }
            uItems[i] = null;
            usItems[i] = null;
        }
        swappedUnits.size = 0;
        swappedUnitSnaps.size = 0;

        Bullet[] bItems = swappedBullets.items;
        BulletSnap[] bsItems = swappedBulletSnaps.items;
        for(int i = 0, n = swappedBullets.size; i < n; i++){
            Bullet b = bItems[i];
            BulletSnap s = bsItems[i];
            if(b != null && s != null && s.swapped){
                b.x = s.savedX;
                b.y = s.savedY;
                b.vel.set(s.savedVelX, s.savedVelY);
                s.swapped = false;
            }
            bItems[i] = null;
            bsItems[i] = null;
        }
        swappedBullets.size = 0;
        swappedBulletSnaps.size = 0;

        BaseTurret.BaseTurretBuild[] tItems = swappedTurrets.items;
        TurretSnap[] tsItems = swappedTurretSnaps.items;
        for(int i = 0, n = swappedTurrets.size; i < n; i++){
            BaseTurret.BaseTurretBuild tb = tItems[i];
            TurretSnap s = tsItems[i];
            if(tb != null && s != null && s.swapped){
                tb.rotation = s.savedRot;
                s.swapped = false;
            }
            tItems[i] = null;
            tsItems[i] = null;
        }
        swappedTurrets.size = 0;
        swappedTurretSnaps.size = 0;

        EffectState[] eItems = swappedEffects.items;
        EffectSnap[] esItems = swappedEffectSnaps.items;
        for(int i = 0, n = swappedEffects.size; i < n; i++){
            EffectState e = eItems[i];
            EffectSnap s = esItems[i];
            if(e != null && s != null && s.swapped){
                e.time = s.savedTime;
                s.swapped = false;
            }
            eItems[i] = null;
            esItems[i] = null;
        }
        swappedEffects.size = 0;
        swappedEffectSnaps.size = 0;
    }

    /** Shortest-path angle interpolation in degrees (handles negative, >360°, and 359° <-> 1° wrap cleanly). */
    public static float slerpAngle(float fromDeg, float toDeg, float alpha){
        float diff = Angles.angleDist(fromDeg, toDeg);
        if(diff < 0.0001f) return Mathf.mod(toDeg, 360f);
        float delta = Mathf.mod(toDeg - fromDeg + 180f, 360f) - 180f;
        return Mathf.mod(fromDeg + delta * alpha, 360f);
    }

    private void pruneStale(IntMap<UnitSnap> map, int curStamp){
        pruneKeys.clear();
        for(var e : map.entries()){
            if(e.value.stamp != curStamp) pruneKeys.add(e.key);
        }
        for(int i = 0; i < pruneKeys.size; i++) map.remove(pruneKeys.get(i));
    }

    private void pruneStaleBullets(int curStamp){
        pruneKeys.clear();
        for(var e : bulletSnaps.entries()){
            if(e.value.stamp != curStamp) pruneKeys.add(e.key);
        }
        for(int i = 0; i < pruneKeys.size; i++) bulletSnaps.remove(pruneKeys.get(i));
    }

    private void pruneStaleTurrets(int curStamp){
        pruneKeys.clear();
        for(var e : turretSnaps.entries()){
            if(e.value.stamp != curStamp) pruneKeys.add(e.key);
        }
        for(int i = 0; i < pruneKeys.size; i++) turretSnaps.remove(pruneKeys.get(i));
    }

    private void pruneStaleEffects(int curStamp){
        pruneKeys.clear();
        for(var e : effectSnaps.entries()){
            if(e.value.stamp != curStamp) pruneKeys.add(e.key);
        }
        for(int i = 0; i < pruneKeys.size; i++) effectSnaps.remove(pruneKeys.get(i));
    }
}
