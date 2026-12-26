package mindustry.entities;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.async.*;
import mindustry.content.*;
import mindustry.entities.effect.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.world.*;

import static mindustry.Vars.*;

public class Effect{
    private static final float shakeFalloff = 10000f;
    private static final EffectContainer container = new EffectContainer();

    public static final int DEDUP_WAYS = EffectDeduplicator.WAYS;
    public static final int DEDUP_MIN_SIZE = EffectDeduplicator.MIN_SIZE;
    public static final int DEDUP_MAX_SIZE = EffectDeduplicator.MAX_SIZE;
    public static final int DEDUP_ANGLE_BUCKETS = EffectDeduplicator.ANGLE_BUCKETS;
    public static final float DEDUP_RING_CELL_SIZE = EffectDeduplicator.RING_CELL_SIZE;
    public static final float DEDUP_EMPTY_TICK = EffectDeduplicator.EMPTY_TICK;
    public static final float DEDUP_EXPIRE_THRESHOLD = EffectDeduplicator.EXPIRE_THRESHOLD;
    public static final int DEDUP_MAX_AREA_CAP = EffectDeduplicator.MAX_AREA_CAP;
    public static final float DEDUP_MAX_VISUAL_CELL = EffectDeduplicator.MAX_VISUAL_CELL;
    public static final int DEDUP_DEFAULT_CAP_CONS = EffectDeduplicator.DEFAULT_CAP_CONS;
    public static final int DEDUP_DEFAULT_CAP_BAL = EffectDeduplicator.DEFAULT_CAP_BAL;
    public static final int DEDUP_DEFAULT_CAP_AGG = EffectDeduplicator.DEFAULT_CAP_AGG;
    public static final float DEDUP_DYNAMIC_MAX_PRESSURE = EffectDeduplicator.DYNAMIC_MAX_PRESSURE;

    private static @Nullable String[] fxNames;

    public enum DedupGroup{
        NONE, EXPLOSION, SHOOT, HIT, AMBIENT
    }

    public enum DedupSizeKind{
        UNPROBED, ROUND_FIXED, DYNAMIC_SIZE, DIRECTIONAL, FALLBACK
    }

    public static final Seq<Effect> all = new Seq<>();

    private transient boolean initialized;

    public final int id;

    public Cons<EffectContainer> renderer = e -> {};
    public float lifetime = 50f;
    /** Clip size. */
    public float clip;
    /** Time delay before the effect starts */
    public float startDelay;
    /** Amount added to rotation */
    public float baseRotation;
    /** If true, parent unit is data are followed. */
    public boolean followParent = true;
    /** If this and followParent are true, the effect will offset and rotate with the parent's rotation. */
    public boolean rotWithParent;

    public float layer = Layer.effect;
    public float layerDuration;
    public boolean allowDeduplicate = true;
    public DedupGroup dedupGroup = DedupGroup.HIT;
    private boolean dedupGroupAssigned = false;
    private boolean dedupGroupLocked = false;
    public DedupSizeKind dedupSizeKind = DedupSizeKind.UNPROBED;
    public boolean hollowRing = false;
    public float visualRadius = 0f, visualRadiusBase = 0f, visualRadiusScale = 0f;
    public int dedupAreaCapConservative = 0, dedupAreaCapBalanced = 0, dedupAreaCapAggressive = 0;
    public int dedupPointCapConservative = 0, dedupPointCapBalanced = 0, dedupPointCapAggressive = 0;
    public float dedupSingleCoverage = 0f;

    public Effect(float life, float clipsize, Cons<EffectContainer> renderer){
        this.id = all.size;
        this.lifetime = life;
        this.renderer = renderer;
        this.clip = clipsize;
        this.dedupGroup = clipsize >= 60f ? DedupGroup.EXPLOSION : DedupGroup.HIT;
        all.add(this);
    }

    public Effect(float life, Cons<EffectContainer> renderer){
        this(life, 50f, renderer);
    }

    //for custom implementations
    public Effect(){
        this.id = all.size;
        all.add(this);
    }

    public Effect startDelay(float d){
        startDelay = d;
        return this;
    }

    public void init(){}

    public Effect followParent(boolean follow){
        followParent = follow;
        return this;
    }

    public Effect rotWithParent(boolean follow){
        rotWithParent = follow;
        return this;
    }

    public Effect layer(float l){
        layer = l;
        return this;
    }

    public Effect baseRotation(float d){
        baseRotation = d;
        return this;
    }

    public Effect layer(float l, float duration){
        layer = l;
        this.layerDuration = duration;
        return this;
    }

    public Effect allowDeduplicate(boolean allow){
        return dedupGroup(allow ? (clip >= 60f ? DedupGroup.EXPLOSION : DedupGroup.HIT) : DedupGroup.NONE);
    }

    public Effect dedupGroup(DedupGroup group){
        if(group == null) return this;
        this.dedupGroup = group;
        this.dedupGroupAssigned = true;
        this.dedupGroupLocked = true;
        this.allowDeduplicate = (group != DedupGroup.NONE);
        return this;
    }

    /**
     * Assigns a deduplication group during content {@code init()}, keeping the lower (safer) ordinal
     * when the same {@link Effect} instance is shared across multiple roles.
     */
    public void assignDedupGroup(DedupGroup candidate){
        if(this == Fx.none || candidate == null) return;
        if(this instanceof MultiEffect multi){
            if(multi.effects != null){
                for(Effect child : multi.effects){
                    if(child != null) child.assignDedupGroup(candidate);
                }
            }
        }else if(this instanceof WrapEffect wrap && wrap.effect != null && wrap.effect != this){
            wrap.effect.assignDedupGroup(candidate);
        }
        if(dedupGroupLocked) return;
        if(!dedupGroupAssigned){
            this.dedupGroup = candidate;
            this.dedupGroupAssigned = true;
        }else if(candidate.ordinal() < this.dedupGroup.ordinal()){
            this.dedupGroup = candidate;
        }
        this.allowDeduplicate = (this.dedupGroup != DedupGroup.NONE);
    }

    public WrapEffect wrap(Color color){
        return new WrapEffect(this, color);
    }

    public WrapEffect wrap(Color color, float rotation){
        return new WrapEffect(this, color, rotation);
    }

    public void at(Position pos){
        create(pos.getX(), pos.getY(), 0, Color.white, null);
    }

    public void at(Position pos, boolean parentize){
        create(pos.getX(), pos.getY(), 0, Color.white, parentize ? pos : null);
    }

    public void at(Position pos, float rotation){
        create(pos.getX(), pos.getY(), rotation, Color.white, null);
    }

    public void at(float x, float y){
        create(x, y, 0, Color.white, null);
    }

    public void at(float x, float y, float rotation){
        create(x, y, rotation, Color.white, null);
    }

    public void at(float x, float y, float rotation, Color color){
        create(x, y, rotation, color, null);
    }

    public void at(float x, float y, Color color){
        create(x, y, 0, color, null);
    }

    public void at(float x, float y, float rotation, Color color, Object data){
        create(x, y, rotation, color, data);
    }

    public void at(float x, float y, float rotation, Object data){
        create(x, y, rotation, Color.white, data);
    }

    public boolean shouldCreate(){
        return !headless && this != Fx.none && Vars.renderer.enableEffects;
    }

    public void create(float x, float y, float rotation, Color color, Object data){
        if(!shouldCreate()) return;

        var scratch = ParallelContext.scratch();
        if(Core.camera.bounds(scratch.r1).overlaps(scratch.r2.setCentered(x, y, clip))){
            if(ParallelContext.tryDeferEffect(this, x, y, rotation, color, data)){
                return;
            }

            if(shouldDeduplicate(x, y, rotation, data, Time.time, currentDedupCellSize(MultiCoreConfig.effectDedupMode))){
                return;
            }

            ensureInitialized();

            if(startDelay <= 0f){
                add(x, y, rotation, color, data);
            }else{
                Time.run(startDelay, () -> add(x, y, rotation, color, data));
            }
        }
    }

    public static void beginFrame(){ EffectDeduplicator.beginFrame(); }
    public static void resetDedup(){ EffectDeduplicator.reset(); }
    public static void updateDynamicPressure(int activeEffects, int frameSpawns, float rawFrameMs, float targetFps, float dtSec){
        EffectDeduplicator.updateDynamicPressure(activeEffects, frameSpawns, rawFrameMs, targetFps, dtSec);
    }
    public static float dynamicPressure(){ return EffectDeduplicator.dynamicPressure(); }
    public static boolean isDynamicEmergency(){ return EffectDeduplicator.isDynamicEmergency(); }
    public static boolean isDynamicEmergencySustained(){ return EffectDeduplicator.isDynamicEmergencySustained(); }
    public static void setDynamicPressure(float pressure){ EffectDeduplicator.setDynamicPressure(pressure); }
    public static String dedupModeStatusLabel(){ return EffectDeduplicator.modeStatusLabel(); }
    public static int lastFrameDeduped(){ return EffectDeduplicator.lastFrameDeduped(); }
    public static int lastFrameLookups(){ return EffectDeduplicator.lastFrameLookups(); }
    public static int lastFrameLiveEvictions(){ return EffectDeduplicator.lastFrameLiveEvictions(); }
    public static int dedupActiveSize(){ return EffectDeduplicator.activeSize(); }
    public static String dedupActiveSizeLabel(){ return EffectDeduplicator.activeSizeLabel(); }

    public String dedupGroupShortTag(){
        if(dedupGroup == null) return "NONE";
        return switch(dedupGroup){
            case EXPLOSION -> "EXP";
            case SHOOT -> "SHOOT";
            case HIT -> "HIT";
            case AMBIENT -> "AMB";
            default -> "NONE";
        };
    }

    public static float currentDedupCellSize(int mode){
        return EffectDeduplicator.currentCellSize(mode);
    }

    public static int defaultMaxInstances(int mode){
        return EffectDeduplicator.defaultMaxInstances(mode);
    }

    public float effectiveAreaInstances(int mode){
        if(mode <= MultiCoreConfig.DEDUP_OFF || !allowDeduplicate || dedupGroup == null || dedupGroup == DedupGroup.NONE || layer >= Layer.overlayUI){
            return 0f;
        }
        if(hollowRing) return 1f;
        if(mode == MultiCoreConfig.DEDUP_DYNAMIC){
            if(dedupAreaCapBalanced > 0){
                float cons = dedupAreaCapConservative > 0 ? dedupAreaCapConservative : dedupAreaCapBalanced;
                float bal = dedupAreaCapBalanced;
                float agg = dedupAreaCapAggressive > 0 ? dedupAreaCapAggressive : bal;
                float emrg = Math.max(1f, agg * 0.45f);
                return Math.max(1f, EffectDeduplicator.lerpModeValue(cons, bal, agg, emrg, EffectDeduplicator.dynamicPressure()));
            }
            return Math.max(1f, EffectDeduplicator.lerpModeValue(DEDUP_DEFAULT_CAP_CONS, DEDUP_DEFAULT_CAP_BAL, DEDUP_DEFAULT_CAP_AGG, 1f, EffectDeduplicator.dynamicPressure()));
        }
        int probed = switch(mode){
            case MultiCoreConfig.DEDUP_CONSERVATIVE -> dedupAreaCapConservative;
            case MultiCoreConfig.DEDUP_AGGRESSIVE -> dedupAreaCapAggressive;
            default -> dedupAreaCapBalanced;
        };
        return probed > 0 ? probed : defaultMaxInstances(mode);
    }

    public int maxAreaInstances(int mode){
        return Math.round(effectiveAreaInstances(mode));
    }

    public float spawnIntervalTicks(int mode){
        if(mode <= MultiCoreConfig.DEDUP_OFF || !allowDeduplicate || dedupGroup == null || dedupGroup == DedupGroup.NONE || layer >= Layer.overlayUI){
            return 0f;
        }
        if(hollowRing){
            float rate = switch(mode){
                case MultiCoreConfig.DEDUP_CONSERVATIVE -> EffectDeduplicator.HOLLOW_RING_RATE_CONS;
                case MultiCoreConfig.DEDUP_AGGRESSIVE -> EffectDeduplicator.HOLLOW_RING_RATE_AGG;
                case MultiCoreConfig.DEDUP_DYNAMIC -> EffectDeduplicator.lerpModeValue(
                    EffectDeduplicator.HOLLOW_RING_RATE_CONS, EffectDeduplicator.HOLLOW_RING_RATE_BAL, EffectDeduplicator.HOLLOW_RING_RATE_AGG, 1f, EffectDeduplicator.dynamicPressure());
                default -> EffectDeduplicator.HOLLOW_RING_RATE_BAL;
            };
            return Math.max(1f, this.lifetime) / rate;
        }
        float areaCap = effectiveAreaInstances(mode);
        return areaCap <= 0f ? 0f : Math.max(1f, this.lifetime) / areaCap;
    }

    public float effectivePointInstances(int mode){
        if(mode <= MultiCoreConfig.DEDUP_OFF || !allowDeduplicate || dedupGroup == null || dedupGroup == DedupGroup.NONE || layer >= Layer.overlayUI){
            return 0f;
        }
        if(hollowRing) return 1f;
        if(mode == MultiCoreConfig.DEDUP_DYNAMIC){
            if(dedupPointCapBalanced <= 0) return 0f;
            float cons = dedupPointCapConservative > 0 ? dedupPointCapConservative : dedupPointCapBalanced;
            float bal = dedupPointCapBalanced;
            float agg = dedupPointCapAggressive > 0 ? dedupPointCapAggressive : bal;
            float emrg = Math.max(1f, agg * 0.45f);
            return Math.max(1f, EffectDeduplicator.lerpModeValue(cons, bal, agg, emrg, EffectDeduplicator.dynamicPressure()));
        }
        return switch(mode){
            case MultiCoreConfig.DEDUP_CONSERVATIVE -> dedupPointCapConservative;
            case MultiCoreConfig.DEDUP_AGGRESSIVE -> dedupPointCapAggressive;
            default -> dedupPointCapBalanced;
        };
    }

    public int maxPointInstances(int mode){
        return Math.round(effectivePointInstances(mode));
    }

    public float sameCellCooldownTicks(int mode){
        float areaCap = effectiveAreaInstances(mode);
        float spawnInterval = spawnIntervalTicks(mode);
        if(areaCap <= 0f || spawnInterval <= 0f) return 0f;
        if(areaCap <= 1.01f) return spawnInterval;
        float safeLifetime = Math.max(1f, this.lifetime);
        float pointCap = effectivePointInstances(mode);
        if(pointCap > 0f){
            return Math.min(safeLifetime, Math.max(0.5f, safeLifetime / pointCap));
        }
        return Math.min(safeLifetime, Math.max(0.5f, 0.5f * spawnInterval));
    }

    void ensureInitialized(){
        if(!initialized){
            initialized = true;
            init();
        }
    }

    public static float visualCellSize(int mode, float radius){
        return EffectDeduplicator.visualCellSize(mode, radius);
    }

    public int dedupDynamicRoundedRadius(float rotation){
        float effRot = baseRotation + rotation;
        if(!Float.isFinite(effRot)) effRot = 0f;
        return Mathf.clamp(Math.round(Math.max(0f, visualRadiusBase + Math.abs(effRot) * visualRadiusScale)), 0, 255);
    }

    public int dedupAngleBucket(float rotation){
        float effRot = baseRotation + rotation;
        if(!Float.isFinite(effRot)) effRot = 0f;
        return Mathf.floor(Mathf.mod(effRot, 360f) * (DEDUP_ANGLE_BUCKETS / 360f)) & 0x7F;
    }

    public float resolveDedupCellSize(int mode, float rotation, float screenCell){
        return switch(dedupSizeKind){
            case ROUND_FIXED -> hollowRing
                ? DEDUP_RING_CELL_SIZE
                : Math.max(screenCell, visualCellSize(mode, visualRadius));
            case DYNAMIC_SIZE -> hollowRing
                ? DEDUP_RING_CELL_SIZE
                : Math.max(screenCell, visualCellSize(mode, dedupDynamicRoundedRadius(rotation)));
            default -> screenCell;
        };
    }

    public boolean shouldDeduplicate(float x, float y, @Nullable Object data, float tick, float cellSize){
        return shouldDeduplicate(x, y, 0f, data, tick, cellSize);
    }

    public boolean shouldDeduplicate(float x, float y, float rotation, @Nullable Object data, float tick, float screenCell){
        return EffectDeduplicator.shouldDeduplicate(this, x, y, rotation, data, tick, screenCell);
    }

    public static String debugName(@Nullable Effect fx){
        if(fx == null) return "null";
        if(fxNames == null || fx.id >= fxNames.length){
            int cap = Math.max(all.size + 16, fx.id + 16);
            String[] names = fxNames == null ? new String[cap] : java.util.Arrays.copyOf(fxNames, cap);
            if(fxNames == null){
                try{
                    for(var field : Fx.class.getFields()){
                        if(Effect.class.isAssignableFrom(field.getType())){
                            Object val = field.get(null);
                            if(val instanceof Effect e && e.id >= 0 && e.id < names.length && names[e.id] == null){
                                names[e.id] = field.getName();
                            }
                        }
                    }
                }catch(Throwable ignored){
                }
            }
            fxNames = names;
        }
        String cached = (fx.id >= 0 && fx.id < fxNames.length) ? fxNames[fx.id] : null;
        if(cached != null) return cached;

        Class<?> cls = fx.getClass();
        String simple = cls.getSimpleName();
        if(simple.isEmpty() && cls.getSuperclass() != null){
            simple = cls.getSuperclass().getSimpleName();
        }
        return (simple.isEmpty() ? "Effect" : simple) + "#" + fx.id;
    }

    public static String formatTopEffects(int[] counts, @Nullable int[] dataCounts, int maxEntries){
        if(counts == null || counts.length == 0 || maxEntries <= 0) return "-";

        int limit = Math.min(maxEntries, 8);
        int[] bestIds = new int[limit];
        int[] bestCounts = new int[limit];
        int found = selectTopEffectIds(counts, bestIds, bestCounts, limit);
        if(found == 0) return "-";

        StringBuilder sb = new StringBuilder();
        int mode = MultiCoreConfig.effectDedupMode;
        for(int i = 0; i < found; i++){
            if(i > 0) sb.append(", ");
            formatTopEffectEntry(bestIds[i], bestCounts[i], dataCounts, mode, sb);
        }
        return sb.toString();
    }

    public static void formatTopEffectLines(int[] counts, @Nullable int[] dataCounts, String[] outLines){
        if(outLines == null || outLines.length == 0) return;
        java.util.Arrays.fill(outLines, "-");
        if(counts == null || counts.length == 0) return;

        int limit = Math.min(outLines.length, 8);
        int[] bestIds = new int[limit];
        int[] bestCounts = new int[limit];
        int found = selectTopEffectIds(counts, bestIds, bestCounts, limit);
        if(found == 0) return;

        StringBuilder sb = new StringBuilder();
        int mode = MultiCoreConfig.effectDedupMode;
        for(int i = 0; i < found; i++){
            sb.setLength(0);
            formatTopEffectEntry(bestIds[i], bestCounts[i], dataCounts, mode, sb);
            outLines[i] = sb.toString();
        }
    }

    private static int selectTopEffectIds(int[] counts, int[] bestIds, int[] bestCounts, int limit){
        int found = 0;
        for(int id = 0; id < counts.length; id++){
            int c = counts[id];
            if(c <= 0) continue;
            if(found < limit || c > bestCounts[found - 1]){
                int pos = found < limit ? found++ : limit - 1;
                while(pos > 0 && bestCounts[pos - 1] < c){
                    bestCounts[pos] = bestCounts[pos - 1];
                    bestIds[pos] = bestIds[pos - 1];
                    pos--;
                }
                bestCounts[pos] = c;
                bestIds[pos] = id;
            }
        }
        return found;
    }

    private static void formatTopEffectEntry(int id, int count, @Nullable int[] dataCounts, int mode, StringBuilder sb){
        Effect fx = id >= 0 && id < all.size ? all.get(id) : null;
        sb.append(debugName(fx));
        if(fx != null){
            sb.append(" (").append(Math.round(fx.lifetime)).append("t)");
        }
        sb.append(' ').append(count);
        if(fx != null){
            sb.append(" [").append(fx.dedupGroupShortTag());
            int areaCap = fx.maxAreaInstances(mode);
            float spawnInterval = fx.spawnIntervalTicks(mode);
            if(areaCap > 0 && spawnInterval > 0f){
                sb.append(" max").append(areaCap).append('/').append(Math.max(1, Math.round(spawnInterval))).append('t');
                int pointCap = fx.maxPointInstances(mode);
                if(pointCap > 0 && pointCap < areaCap){
                    sb.append(" p").append(pointCap);
                }
            }
            if(dataCounts != null && id < dataCounts.length && dataCounts[id] > 0 && dataCounts[id] * 2 >= count){
                sb.append("+data");
            }
            switch(fx.dedupSizeKind){
                case ROUND_FIXED -> {
                    if(fx.hollowRing){
                        sb.append(" ring");
                    }else{
                        sb.append(" r").append(Math.round(fx.visualRadius));
                    }
                }
                case DYNAMIC_SIZE -> sb.append(fx.hollowRing ? " dyn-ring" : " dyn");
                case DIRECTIONAL -> sb.append(" dir");
                default -> {}
            }
            sb.append(']');
        }
    }

    protected void add(float x, float y, float rotation, Color color, Object data){
        var entity = EffectState.create();
        entity.effect = this;
        entity.rotation = baseRotation + rotation;
        entity.data = data;
        entity.lifetime = lifetime;
        entity.set(x, y);
        entity.color.set(color);
        if(followParent && data instanceof Posc p){
            entity.parent = p;
            entity.rotWithParent = rotWithParent;
        }
        entity.add();
    }

    public float render(int id, Color color, float life, float lifetime, float rotation, float x, float y, Object data){
        container.set(id, color, life, lifetime, rotation, x, y, data);
        Draw.z(layer);
        Draw.reset();
        render(container);
        Draw.reset();

        return container.lifetime;
    }

    public void render(EffectContainer e){
        renderer.get(e);
    }

    public static @Nullable Effect get(int id){
        return id >= all.size || id < 0 ? null : all.get(id);
    }

    private static void shake(float intensity, float duration){
        if(!headless){
            if(ParallelContext.isInParallelPass()){
                ParallelContext.defer(() -> Vars.renderer.shake(intensity, duration));
            }else{
                Vars.renderer.shake(intensity, duration);
            }
        }
    }

    public static void shake(float intensity, float duration, float x, float y){
        if(Core.camera == null) return;

        float distance = Core.camera.position.dst(x, y);
        if(distance < 1) distance = 1;

        shake(Mathf.clamp(1f / (distance * distance / shakeFalloff)) * intensity, duration);
    }

    public static void shake(float intensity, float duration, Position loc){
        shake(intensity, duration, loc.getX(), loc.getY());
    }

    public static void floorDust(float x, float y, float size){
        Tile tile = world.tileWorld(x, y);
        if(tile != null){
            Color color = tile.getFloorColor();
            Fx.unitLand.at(x, y, size, color);
        }
    }

    public static void floorDustAngle(Effect effect, float x, float y, float angle){
        Tile tile = world.tileWorld(x, y);
        if(tile != null){
            Color color = tile.getFloorColor();
            effect.at(x, y, angle, color);
        }
    }

    public static void decal(TextureRegion region, float x, float y, float rotation){
        decal(region, x, y, rotation, 3600f, Pal.rubble);
    }

    public static void decal(TextureRegion region, float x, float y, float rotation, float lifetime, Color color){
        if(headless || region == null || !Core.atlas.isFound(region)) return;

        Tile tile = world.tileWorld(x, y);
        if(tile == null || !tile.floor().hasSurface()) return;

        if(ParallelContext.isInParallelPass()){
            float cr = color.r, cg = color.g, cb = color.b, ca = color.a;
            ParallelContext.defer(() -> {
                Decal decal = Decal.create();
                decal.set(x, y);
                decal.rotation = rotation;
                decal.lifetime = lifetime;
                decal.color.set(cr, cg, cb, ca);
                decal.region = region;
                decal.add();
            });
            return;
        }

        Decal decal = Decal.create();
        decal.set(x, y);
        decal.rotation = rotation;
        decal.lifetime = lifetime;
        decal.color.set(color);
        decal.region = region;
        decal.add();
    }

    public static void scorch(float x, float y, int size){
        if(headless) return;

        size = Mathf.clamp(size, 0, 9);

        TextureRegion region = Core.atlas.find("scorch-" + size + "-" + Mathf.random(2));
        decal(region, x, y, Mathf.random(4) * 90, 3600, Pal.rubble);
    }

    public static void rubble(float x, float y, int blockSize){
        if(headless) return;

        TextureRegion region = Core.atlas.find("rubble-" + blockSize + "-" + (Core.atlas.has("rubble-" + blockSize + "-1") ? Mathf.random(0, 1) : "0"));
        decal(region, x, y, Mathf.random(4) * 90, 3600, Pal.rubble);
    }

    public static void shockwaveDust(float x, float y, float rad){
        shockwaveDust(x, y, rad, 1f);
    }

    public static void shockwaveDust(float x, float y, float rad, float density){
        if(ParallelContext.isInParallelPass()){
            ParallelContext.defer(() -> shockwaveDust(x, y, rad, density));
            return;
        }
        float spacing = 12f;
        int waves = Math.max(1, Mathf.ceil(rad / spacing));
        for(int i = 0; i < waves; i++){
            int fi = i;
            Time.run(i * 3.5f, () -> {
                float radius = 1 + spacing * fi;
                int rays = Mathf.ceil(radius * Mathf.PI * 2f / 6f * density);
                for(int r = 0; r < rays; r++){
                    if(Mathf.chance(0.7f - fi  * 0.02f)){
                        float angle = r * 360f / (float)rays;
                        float ox = Angles.trnsx(angle, radius), oy = Angles.trnsy(angle, radius);
                        Tile t = world.tileWorld(x + ox, y + oy);
                        if(t != null){
                            Fx.podLandDust.at(t.worldx(), t.worldy(), angle + Mathf.range(30f), Tmp.c1.set(t.getFloorColor()).mul(1.7f + Mathf.range(0.15f)));
                        }
                    }
                }
            });
        }
    }

    public static class EffectContainer implements Scaled{
        public float x, y, time, lifetime, rotation;
        public Color color;
        public int id;
        public Object data;
        private EffectContainer innerContainer;

        public void set(int id, Color color, float life, float lifetime, float rotation, float x, float y, Object data){
            this.x = x;
            this.y = y;
            this.color = color;
            this.time = life;
            this.lifetime = lifetime;
            this.id = id;
            this.rotation = rotation;
            this.data = data;
        }

        public <T> T data(){
            return (T)data;
        }

        public EffectContainer inner(){
            return innerContainer == null ? (innerContainer = new EffectContainer()) : innerContainer;
        }

        public void scaled(float lifetime, Cons<EffectContainer> cons){
            if(innerContainer == null) innerContainer = new EffectContainer();
            if(time <= lifetime){
                innerContainer.set(id, color, time, lifetime, rotation, x, y, data);
                cons.get(innerContainer);
            }
        }

        @Override
        public float fin(){
            return time / lifetime;
        }
    }

}
