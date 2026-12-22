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

    public static final int DEDUP_WAYS = 4;
    public static final int DEDUP_MIN_SIZE = 4096;
    public static final int DEDUP_MAX_SIZE = 32768;
    public static final int DEDUP_ANGLE_BUCKETS = 128;
    public static final float DEDUP_RING_CELL_SIZE = 1f;
    public static final float DEDUP_EMPTY_TICK = Float.NEGATIVE_INFINITY;
    public static final float DEDUP_EXPIRE_THRESHOLD = 0.05f;
    public static final int DEDUP_MAX_AREA_CAP = 12;
    public static final float DEDUP_MAX_VISUAL_CELL = 256f;
    public static final int DEDUP_DEFAULT_CAP_CONS = 6, DEDUP_DEFAULT_CAP_BAL = 4, DEDUP_DEFAULT_CAP_AGG = 2;
    private static final int HOLLOW_RING_RATE_CONS = 6, HOLLOW_RING_RATE_BAL = 4, HOLLOW_RING_RATE_AGG = 2;
    private static final int DEDUP_GROW_EVICTIONS = 2;
    private static final int DEDUP_SHRINK_CALM_FRAMES = 300;
    public static final float DEDUP_DYNAMIC_MAX_PRESSURE = 1.5f;
    private static final float DYN_ACTIVE_CALM = 600f, DYN_ACTIVE_HIGH = 3600f;
    private static final float DYN_SPAWN_CALM = 90f, DYN_SPAWN_HIGH = 500f;
    private static final float DYN_FPS_GATE_START = 100f, DYN_FPS_GATE_FULL = 400f;
    private static final float DYN_FPS_TOLERANCE_MS = 1.5f, DYN_FPS_MAX_EXCESS_MS = 10.0f;
    private static final float DYN_FPS_BOOST_MAX = 0.5f;
    private static final float DYN_FRAME_EMA_TAU = 0.15f, DYN_ATTACK_TAU = 0.35f, DYN_RELEASE_TAU = 2.0f;
    private static final float DYN_EMRG_THRESHOLD = 1.05f, DYN_EMRG_TOAST_DELAY_SEC = 0.5f;
    private static final long DYN_EMRG_TOAST_COOLDOWN_MS = 30_000L;

    private static final long[] dedupKeys = new long[DEDUP_MAX_SIZE];
    private static final float[] dedupSpawnTick = new float[DEDUP_MAX_SIZE];
    private static final float[] dedupActiveCount = new float[DEDUP_MAX_SIZE];
    private static int dedupActiveSize = DEDUP_MIN_SIZE;
    private static int dedupBucketMask = (DEDUP_MIN_SIZE / DEDUP_WAYS) - 1;
    private static int frameDeduped = 0, lastFrameDeduped = 0;
    private static int frameLookups = 0, lastFrameLookups = 0;
    private static int frameLiveEvictions = 0, lastFrameLiveEvictions = 0;
    private static int calmFrames = 0;
    private static volatile float dynamicPressure = 0f;
    private static float smoothedFrameMs = 16.67f;
    private static float baselineFrameMs = 16.67f;
    private static float emergencySustainedSec = 0f;
    private static long lastEmergencyToastMs = -60_000L;
    private static @Nullable String[] fxNames;

    static{
        java.util.Arrays.fill(dedupSpawnTick, DEDUP_EMPTY_TICK);
    }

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

    public static void beginFrame(){
        lastFrameDeduped = frameDeduped;
        lastFrameLookups = frameLookups;
        lastFrameLiveEvictions = frameLiveEvictions;

        if(MultiCoreConfig.enabled && MultiCoreConfig.effectDedup && MultiCoreConfig.effectDedupMode == MultiCoreConfig.DEDUP_DYNAMIC){
            float dtSec = Core.graphics != null ? Core.graphics.getDeltaTime() : (1f / 60f);
            int activeEffects = Groups.effect != null ? Groups.effect.size() : 0;
            updateDynamicPressure(activeEffects, frameLookups, dtSec * 1000f, resolveTargetFps(), dtSec);
        }

        if(frameLiveEvictions >= DEDUP_GROW_EVICTIONS && dedupActiveSize < DEDUP_MAX_SIZE){
            int oldSize = dedupActiveSize;
            int newSize = Math.min(DEDUP_MAX_SIZE, oldSize << 1);
            java.util.Arrays.fill(dedupSpawnTick, oldSize, newSize, DEDUP_EMPTY_TICK);
            java.util.Arrays.fill(dedupActiveCount, oldSize, newSize, 0f);
            dedupActiveSize = newSize;
            dedupBucketMask = (newSize / DEDUP_WAYS) - 1;
            calmFrames = 0;
        }else if(frameLiveEvictions == 0 && frameLookups < (dedupActiveSize >> 3) && dedupActiveSize > DEDUP_MIN_SIZE){
            calmFrames++;
            if(calmFrames >= DEDUP_SHRINK_CALM_FRAMES){
                int newSize = Math.max(DEDUP_MIN_SIZE, dedupActiveSize >> 1);
                dedupActiveSize = newSize;
                dedupBucketMask = (newSize / DEDUP_WAYS) - 1;
                calmFrames = 0;
            }
        }else{
            calmFrames = 0;
        }

        frameDeduped = 0;
        frameLookups = 0;
        frameLiveEvictions = 0;
    }

    public static void resetDedup(){
        java.util.Arrays.fill(dedupSpawnTick, 0, dedupActiveSize, DEDUP_EMPTY_TICK);
        java.util.Arrays.fill(dedupActiveCount, 0, dedupActiveSize, 0f);
        dedupActiveSize = DEDUP_MIN_SIZE;
        dedupBucketMask = (DEDUP_MIN_SIZE / DEDUP_WAYS) - 1;
        frameDeduped = 0;
        lastFrameDeduped = 0;
        frameLookups = 0;
        lastFrameLookups = 0;
        frameLiveEvictions = 0;
        lastFrameLiveEvictions = 0;
        calmFrames = 0;
        dynamicPressure = 0f;
        smoothedFrameMs = 16.67f;
        baselineFrameMs = 16.67f;
        emergencySustainedSec = 0f;
    }

    private static float resolveTargetFps(){
        int fpsCap = Core.settings != null ? Core.settings.getInt("fpscap", 240) : 240;
        boolean vsync = Core.settings == null || Core.settings.getBool("vsync", true);
        if(!vsync && fpsCap > 0 && fpsCap <= 240){
            return Mathf.clamp(fpsCap, 15f, 240f);
        }
        float capMs = (fpsCap > 0 && fpsCap <= 240) ? (1000f / fpsCap) : (1000f / 240f);
        float targetMs = Math.max(capMs, Mathf.clamp(baselineFrameMs, 1000f / 240f, 1000f / 60f));
        return Mathf.clamp(1000f / targetMs, 15f, 240f);
    }

    public static void updateDynamicPressure(int activeEffects, int frameSpawns, float rawFrameMs, float targetFps, float dtSec){
        float dt = Float.isFinite(dtSec) ? Mathf.clamp(dtSec, 0.001f, 0.25f) : (1f / 60f);
        if(Float.isFinite(rawFrameMs) && rawFrameMs > 0.5f && rawFrameMs <= 250f){
            float frameAlpha = 1f - (float)Math.exp(-dt / DYN_FRAME_EMA_TAU);
            smoothedFrameMs += (rawFrameMs - smoothedFrameMs) * frameAlpha;
            if(activeEffects < 150 && smoothedFrameMs <= 20f){
                float baseAlpha = 1f - (float)Math.exp(-dt / 1.0f);
                baselineFrameMs += (smoothedFrameMs - baselineFrameMs) * baseAlpha;
            }
        }

        float activeNorm = Mathf.clamp((activeEffects - DYN_ACTIVE_CALM) / (DYN_ACTIVE_HIGH - DYN_ACTIVE_CALM), 0f, 1f);
        float spawnNorm = Mathf.clamp((frameSpawns - DYN_SPAWN_CALM) / (DYN_SPAWN_HIGH - DYN_SPAWN_CALM), 0f, 1f);
        float baseLoad = Math.max(activeNorm, spawnNorm);

        float targetFrameMs = 1000f / Mathf.clamp(targetFps, 15f, 240f);
        float excessMs = smoothedFrameMs - targetFrameMs;
        float fpsNorm = Mathf.clamp((excessMs - DYN_FPS_TOLERANCE_MS) / (DYN_FPS_MAX_EXCESS_MS - DYN_FPS_TOLERANCE_MS), 0f, 1f);
        float fpsGate = Mathf.clamp((activeEffects - DYN_FPS_GATE_START) / (DYN_FPS_GATE_FULL - DYN_FPS_GATE_START), 0f, 1f);

        float targetPressure = Mathf.clamp(baseLoad + fpsNorm * fpsGate * DYN_FPS_BOOST_MAX, 0f, DEDUP_DYNAMIC_MAX_PRESSURE);
        float tau = targetPressure >= dynamicPressure ? DYN_ATTACK_TAU : DYN_RELEASE_TAU;
        float alpha = 1f - (float)Math.exp(-dt / tau);
        dynamicPressure = Mathf.clamp(dynamicPressure + (targetPressure - dynamicPressure) * alpha, 0f, DEDUP_DYNAMIC_MAX_PRESSURE);

        if(dynamicPressure > DYN_EMRG_THRESHOLD){
            emergencySustainedSec += dt;
            if(emergencySustainedSec >= DYN_EMRG_TOAST_DELAY_SEC && !headless && Vars.ui != null && Vars.state != null && Vars.state.isGame()){
                if(!mindustry.core.ForkQoL.isLeftSidebarActive()){
                    long now = Time.millis();
                    if(now - lastEmergencyToastMs >= DYN_EMRG_TOAST_COOLDOWN_MS){
                        lastEmergencyToastMs = now;
                        Vars.ui.showInfoToast(Core.bundle.get("effectdedup.emergency", "[orange]Effect Deduplication: Emergency mode active[]"), 3f);
                    }
                }
            }
        }else{
            emergencySustainedSec = 0f;
        }
    }

    public static float dynamicPressure(){
        return dynamicPressure;
    }

    public static boolean isDynamicEmergency(){
        return MultiCoreConfig.effectDedupMode == MultiCoreConfig.DEDUP_DYNAMIC && dynamicPressure > DYN_EMRG_THRESHOLD;
    }

    public static boolean isDynamicEmergencySustained(){
        return isDynamicEmergency() && emergencySustainedSec >= DYN_EMRG_TOAST_DELAY_SEC;
    }

    public static void setDynamicPressure(float pressure){
        dynamicPressure = Float.isFinite(pressure) ? Mathf.clamp(pressure, 0f, DEDUP_DYNAMIC_MAX_PRESSURE) : 0f;
        emergencySustainedSec = 0f;
    }

    public static String dedupModeStatusLabel(){
        if(MultiCoreConfig.effectDedupMode == MultiCoreConfig.DEDUP_DYNAMIC){
            int pct = Math.round(dynamicPressure * 100f);
            return dynamicPressure > DYN_EMRG_THRESHOLD
                ? "[scarlet]DYN EMRG " + pct + "%[]"
                : "DYN " + pct + "%";
        }
        return MultiCoreConfig.effectDedupLabel();
    }

    private static float lerpModeValue(float cons, float bal, float agg, float emrg, float p){
        if(p <= 0.5f) return Mathf.lerp(cons, bal, Math.max(0f, p) * 2f);
        if(p <= 1.0f) return Mathf.lerp(bal, agg, (p - 0.5f) * 2f);
        return Mathf.lerp(agg, emrg, Math.min(1f, (p - 1.0f) * 2f));
    }

    public static int lastFrameDeduped(){
        return lastFrameDeduped;
    }

    public static int lastFrameLookups(){
        return lastFrameLookups;
    }

    public static int lastFrameLiveEvictions(){
        return lastFrameLiveEvictions;
    }

    public static int dedupActiveSize(){
        return dedupActiveSize;
    }

    public static String dedupActiveSizeLabel(){
        return (dedupActiveSize >> 10) + "k";
    }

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
        float scale = (Core.graphics == null || Core.camera == null || Core.camera.width <= 0f)
            ? 1.5f
            : Math.max(0.25f, Core.graphics.getWidth() / Core.camera.width);
        return switch(mode){
            case MultiCoreConfig.DEDUP_CONSERVATIVE -> Mathf.clamp(8f / scale, 3f, 16f);
            case MultiCoreConfig.DEDUP_AGGRESSIVE -> Mathf.clamp(18f / scale, 6f, 32f);
            case MultiCoreConfig.DEDUP_BALANCED -> Mathf.clamp(12f / scale, 4f, 24f);
            case MultiCoreConfig.DEDUP_DYNAMIC -> {
                float p = dynamicPressure;
                float px = lerpModeValue(8f, 12f, 18f, 26f, p);
                float minWorld = lerpModeValue(3f, 4f, 6f, 8f, p);
                float maxWorld = lerpModeValue(16f, 24f, 32f, 44f, p);
                yield Mathf.clamp(px / scale, minWorld, maxWorld);
            }
            default -> 8f;
        };
    }

    public static int defaultMaxInstances(int mode){
        if(mode <= MultiCoreConfig.DEDUP_OFF) return 0;
        return switch(mode){
            case MultiCoreConfig.DEDUP_CONSERVATIVE -> DEDUP_DEFAULT_CAP_CONS;
            case MultiCoreConfig.DEDUP_AGGRESSIVE -> DEDUP_DEFAULT_CAP_AGG;
            case MultiCoreConfig.DEDUP_DYNAMIC -> Math.max(1, Math.round(lerpModeValue(
                DEDUP_DEFAULT_CAP_CONS, DEDUP_DEFAULT_CAP_BAL, DEDUP_DEFAULT_CAP_AGG, 1f, dynamicPressure)));
            default -> DEDUP_DEFAULT_CAP_BAL;
        };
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
                return Math.max(1f, lerpModeValue(cons, bal, agg, emrg, dynamicPressure));
            }
            return Math.max(1f, lerpModeValue(DEDUP_DEFAULT_CAP_CONS, DEDUP_DEFAULT_CAP_BAL, DEDUP_DEFAULT_CAP_AGG, 1f, dynamicPressure));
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
                case MultiCoreConfig.DEDUP_CONSERVATIVE -> HOLLOW_RING_RATE_CONS;
                case MultiCoreConfig.DEDUP_AGGRESSIVE -> HOLLOW_RING_RATE_AGG;
                case MultiCoreConfig.DEDUP_DYNAMIC -> lerpModeValue(HOLLOW_RING_RATE_CONS, HOLLOW_RING_RATE_BAL, HOLLOW_RING_RATE_AGG, 1f, dynamicPressure);
                default -> HOLLOW_RING_RATE_BAL;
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
            return Math.max(1f, lerpModeValue(cons, bal, agg, emrg, dynamicPressure));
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

    private static float invLogDecayRatio(float maxInstances){
        if(maxInstances <= 1.01f) return 0f;
        int exact = Math.round(maxInstances);
        if(Math.abs(maxInstances - exact) < 1e-4f){
            return switch(exact){
                case 2 -> 1.44269504f;
                case 3 -> 2.46630346f;
                case 4 -> 3.47605950f;
                case 5 -> 4.48142012f;
                case 6 -> 5.48481495f;
                case 7 -> 6.48715883f;
                case 8 -> 7.48887660f;
                case 9 -> 8.49022638f;
                case 10 -> 9.49122158f;
                case 11 -> 10.49203582f;
                case 12 -> 11.49271436f;
                default -> 1f / (float)Math.log((double)exact / (exact - 1));
            };
        }
        return 1f / (float)Math.log((double)maxInstances / (maxInstances - 1.0));
    }

    private static float expDecay(float u){
        return u >= 6f ? 0f : (float)Math.exp(-u);
    }

    private static long packDedupKey(int extraBucket, int effectId, int cellX, int cellY){
        return ((long)(extraBucket & 0xFF) << 56)
            | ((long)(effectId & 0xFFFF) << 40)
            | ((long)(cellX & 0xFFFFF) << 20)
            | (cellY & 0xFFFFFL);
    }

    private static int dedupBucketBase(long key){
        long h = key * 0x9E3779B97F4A7C15L;
        return ((int)(h ^ (h >>> 32)) & dedupBucketMask) << 2;
    }

    private static float slotActiveCount(long slotKey, float spawnTick, float rawCount, float tick, int mode){
        if(spawnTick == DEDUP_EMPTY_TICK || rawCount <= 0f || tick < spawnTick) return 0f;
        int slotId = (int)((slotKey >>> 40) & 0xFFFFL);
        Effect slotFx = (slotId >= 0 && slotId < all.size) ? all.get(slotId) : null;
        if(slotFx == null) return 0f;
        float slotAreaCap = slotFx.effectiveAreaInstances(mode);
        if(slotAreaCap <= 0f) return 0f;
        float slotInterval = slotFx.spawnIntervalTicks(mode);
        if(slotInterval <= 0f) return 0f;
        float elapsed = tick - spawnTick;
        if(slotAreaCap <= 1.01f){
            return elapsed < slotInterval ? 1f : 0f;
        }
        float decayed = rawCount * expDecay(elapsed / (slotInterval * invLogDecayRatio(slotAreaCap)));
        return decayed < DEDUP_EXPIRE_THRESHOLD ? 0f : decayed;
    }

    void ensureInitialized(){
        if(!initialized){
            initialized = true;
            init();
        }
    }

    public static float visualCellSize(int mode, float radius){
        if(mode <= MultiCoreConfig.DEDUP_OFF || !Float.isFinite(radius) || radius <= 0f){
            return 0f;
        }
        return Math.min(DEDUP_MAX_VISUAL_CELL, radius);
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
        if(!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(tick)){
            return false;
        }
        if(!MultiCoreConfig.useEffectDedup() || !allowDeduplicate || dedupGroup == DedupGroup.NONE || layer >= Layer.overlayUI){
            return false;
        }
        if(data != null){
            boolean parentAttached = followParent && data instanceof Posc
                && (dedupGroup == DedupGroup.SHOOT || dedupGroup == DedupGroup.AMBIENT);
            if(!parentAttached){
                return false;
            }
        }

        int mode = MultiCoreConfig.effectDedupMode;
        float areaCap = effectiveAreaInstances(mode);
        float spawnInterval = spawnIntervalTicks(mode);
        if(areaCap <= 0f || spawnInterval <= 0f || screenCell <= 0f) return false;
        boolean singleCap = areaCap <= 1.01f;

        int extraBucket = 0;
        float cellSize = screenCell;
        switch(dedupSizeKind){
            case ROUND_FIXED -> cellSize = hollowRing
                ? DEDUP_RING_CELL_SIZE
                : Math.max(screenCell, visualCellSize(mode, visualRadius));
            case DYNAMIC_SIZE -> {
                int roundedRadius = dedupDynamicRoundedRadius(rotation);
                extraBucket = roundedRadius;
                cellSize = hollowRing
                    ? DEDUP_RING_CELL_SIZE
                    : Math.max(screenCell, visualCellSize(mode, roundedRadius));
            }
            case DIRECTIONAL -> extraBucket = dedupAngleBucket(rotation);
            default -> {}
        }
        if(cellSize <= 0f) return false;

        float sameCellCooldown = sameCellCooldownTicks(mode);
        float decayTau = !singleCap ? spawnInterval * invLogDecayRatio(areaCap) : 0f;
        float maxExistingCount = (areaCap - 1f) + 1e-4f;

        float scaledX = x / cellSize;
        float scaledY = y / cellSize;
        int regionX = Mathf.floor(scaledX);
        int regionY = Mathf.floor(scaledY);
        int primaryCellX = (scaledX - regionX < 0.5f) ? regionX : regionX + 1;
        int primaryCellY = (scaledY - regionY < 0.5f) ? regionY : regionY + 1;

        long primaryKey = packDedupKey(extraBucket, id, primaryCellX, primaryCellY);
        int primaryBucket = dedupBucketBase(primaryKey);

        frameLookups++;
        int matchingSlot = -1;
        float primaryDecayedCount = 0f;

        // Step 1: probe primary cell bucket in staggered 2x2 cell grid
        for(int i = primaryBucket; i < primaryBucket + DEDUP_WAYS; i++){
            if(dedupKeys[i] == primaryKey){
                float st = dedupSpawnTick[i];
                if(st == DEDUP_EMPTY_TICK){
                    if(matchingSlot == -1) matchingSlot = i;
                    continue;
                }
                matchingSlot = i;
                float raw = dedupActiveCount[i];
                if(raw > 0f && tick >= st){
                    float elapsed = tick - st;
                    if(elapsed < sameCellCooldown){
                        frameDeduped++;
                        return true;
                    }
                    if(!singleCap){
                        float decayed = raw * expDecay(elapsed / decayTau);
                        if(decayed >= DEDUP_EXPIRE_THRESHOLD){
                            primaryDecayedCount = decayed;
                        }
                    }
                }
                break;
            }
        }
        if(primaryDecayedCount > maxExistingCount){
            frameDeduped++;
            return true;
        }

        // Step 2: probe remaining 3 adjacent cells of this 2x2 region
        float neighborhoodCount = primaryDecayedCount;
        for(int ox = 0; ox <= 1; ox++){
            int neighborX = regionX + ox;
            for(int oy = 0; oy <= 1; oy++){
                int neighborY = regionY + oy;
                if(neighborX == primaryCellX && neighborY == primaryCellY) continue;
                long neighborKey = packDedupKey(extraBucket, id, neighborX, neighborY);
                int neighborBucket = dedupBucketBase(neighborKey);
                for(int i = neighborBucket; i < neighborBucket + DEDUP_WAYS; i++){
                    if(dedupKeys[i] == neighborKey){
                        float st = dedupSpawnTick[i];
                        if(st == DEDUP_EMPTY_TICK) continue;
                        float raw = dedupActiveCount[i];
                        if(raw > 0f && tick >= st){
                            float elapsed = tick - st;
                            if(singleCap){
                                if(elapsed < spawnInterval){
                                    frameDeduped++;
                                    return true;
                                }
                            }else{
                                float decayed = raw * expDecay(elapsed / decayTau);
                                if(decayed >= DEDUP_EXPIRE_THRESHOLD){
                                    neighborhoodCount += decayed;
                                    if(neighborhoodCount > maxExistingCount){
                                        frameDeduped++;
                                        return true;
                                    }
                                }
                            }
                        }
                        break;
                    }
                }
            }
        }

        // Step 3: accept and write into primary cell
        int replaceSlot = primaryBucket;
        if(matchingSlot != -1){
            replaceSlot = matchingSlot;
        }else{
            boolean foundExpired = false;
            float lowestActiveCount = Float.POSITIVE_INFINITY;
            for(int i = primaryBucket; i < primaryBucket + DEDUP_WAYS; i++){
                float rem = slotActiveCount(dedupKeys[i], dedupSpawnTick[i], dedupActiveCount[i], tick, mode);
                if(rem <= 0f){
                    replaceSlot = i;
                    foundExpired = true;
                    break;
                }
                if(rem < lowestActiveCount){
                    lowestActiveCount = rem;
                    replaceSlot = i;
                }
            }
            if(!foundExpired){
                frameLiveEvictions++;
            }
        }

        dedupKeys[replaceSlot] = primaryKey;
        dedupSpawnTick[replaceSlot] = tick;
        dedupActiveCount[replaceSlot] = singleCap ? 1f : (primaryDecayedCount + 1f);
        return false;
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
