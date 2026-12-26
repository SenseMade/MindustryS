package mindustry.entities;

import arc.*;
import arc.math.*;
import arc.util.*;
import mindustry.*;
import mindustry.async.*;
import mindustry.gen.*;
import mindustry.graphics.*;

import java.util.*;

import static mindustry.Vars.*;

/**
 * Spatial-temporal effect deduplication cache and dynamic load pressure controller.
 * Uses a 4-way set-associative staggered 2x2 cell table with exponential decay to prevent
 * overlapping particle storms from overwhelming SpriteBatch without losing distinct visuals.
 */
public final class EffectDeduplicator{
    public static final int WAYS = 4;
    public static final int MIN_SIZE = 4096;
    public static final int MAX_SIZE = 32768;
    public static final int ANGLE_BUCKETS = 128;
    public static final float RING_CELL_SIZE = 1f;
    public static final float EMPTY_TICK = Float.NEGATIVE_INFINITY;
    public static final float EXPIRE_THRESHOLD = 0.05f;
    public static final int MAX_AREA_CAP = 12;
    public static final float MAX_VISUAL_CELL = 256f;
    public static final int DEFAULT_CAP_CONS = 6, DEFAULT_CAP_BAL = 4, DEFAULT_CAP_AGG = 2;
    static final int HOLLOW_RING_RATE_CONS = 6, HOLLOW_RING_RATE_BAL = 4, HOLLOW_RING_RATE_AGG = 2;

    private static final int GROW_EVICTIONS = 2;
    private static final int SHRINK_CALM_FRAMES = 300;
    public static final float DYNAMIC_MAX_PRESSURE = 1.5f;
    private static final float DYN_ACTIVE_CALM = 600f, DYN_ACTIVE_HIGH = 3600f;
    private static final float DYN_SPAWN_CALM = 90f, DYN_SPAWN_HIGH = 500f;
    private static final float DYN_FPS_GATE_START = 100f, DYN_FPS_GATE_FULL = 400f;
    private static final float DYN_FPS_TOLERANCE_MS = 1.5f, DYN_FPS_MAX_EXCESS_MS = 10.0f;
    private static final float DYN_FPS_BOOST_MAX = 0.5f;
    private static final float DYN_FRAME_EMA_TAU = 0.15f, DYN_ATTACK_TAU = 0.35f, DYN_RELEASE_TAU = 2.0f;
    private static final float DYN_EMRG_THRESHOLD = 1.05f, DYN_EMRG_TOAST_DELAY_SEC = 0.5f;
    private static final long DYN_EMRG_TOAST_COOLDOWN_MS = 30_000L;

    private static final long[] keys = new long[MAX_SIZE];
    private static final float[] spawnTick = new float[MAX_SIZE];
    private static final float[] activeCount = new float[MAX_SIZE];
    private static int activeSize = MIN_SIZE;
    private static int bucketMask = (MIN_SIZE / WAYS) - 1;
    private static int frameDeduped = 0, lastFrameDeduped = 0;
    private static int frameLookups = 0, lastFrameLookups = 0;
    private static int frameLiveEvictions = 0, lastFrameLiveEvictions = 0;
    private static int calmFrames = 0;
    private static volatile float dynamicPressure = 0f;
    private static float smoothedFrameMs = 16.67f;
    private static float baselineFrameMs = 16.67f;
    private static float emergencySustainedSec = 0f;
    private static long lastEmergencyToastMs = -60_000L;

    // Cached display settings so beginFrame() doesn't query Core.settings ObjectMap every single frame
    private static int settingsRefreshCountdown = 0;
    private static int cachedFpsCap = 240;
    private static boolean cachedVsync = true;

    static{
        Arrays.fill(spawnTick, EMPTY_TICK);
    }

    private EffectDeduplicator(){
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

        if(frameLiveEvictions >= GROW_EVICTIONS && activeSize < MAX_SIZE){
            int oldSize = activeSize;
            int newSize = Math.min(MAX_SIZE, oldSize << 1);
            Arrays.fill(spawnTick, oldSize, newSize, EMPTY_TICK);
            Arrays.fill(activeCount, oldSize, newSize, 0f);
            activeSize = newSize;
            bucketMask = (newSize / WAYS) - 1;
            calmFrames = 0;
        }else if(frameLiveEvictions == 0 && frameLookups < (activeSize >> 3) && activeSize > MIN_SIZE){
            calmFrames++;
            if(calmFrames >= SHRINK_CALM_FRAMES){
                int newSize = Math.max(MIN_SIZE, activeSize >> 1);
                activeSize = newSize;
                bucketMask = (newSize / WAYS) - 1;
                calmFrames = 0;
            }
        }else{
            calmFrames = 0;
        }

        frameDeduped = 0;
        frameLookups = 0;
        frameLiveEvictions = 0;
    }

    public static void reset(){
        Arrays.fill(spawnTick, 0, activeSize, EMPTY_TICK);
        Arrays.fill(activeCount, 0, activeSize, 0f);
        activeSize = MIN_SIZE;
        bucketMask = (MIN_SIZE / WAYS) - 1;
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
        settingsRefreshCountdown = 0;
    }

    private static float resolveTargetFps(){
        if(settingsRefreshCountdown-- <= 0){
            settingsRefreshCountdown = 60;
            if(Core.settings != null){
                cachedFpsCap = Core.settings.getInt("fpscap", 240);
                cachedVsync = Core.settings.getBool("vsync", true);
            }
        }
        int fpsCap = cachedFpsCap;
        if(!cachedVsync && fpsCap > 0 && fpsCap <= 240){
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

        float targetPressure = Mathf.clamp(baseLoad + fpsNorm * fpsGate * DYN_FPS_BOOST_MAX, 0f, DYNAMIC_MAX_PRESSURE);
        float tau = targetPressure >= dynamicPressure ? DYN_ATTACK_TAU : DYN_RELEASE_TAU;
        float alpha = 1f - (float)Math.exp(-dt / tau);
        dynamicPressure = Mathf.clamp(dynamicPressure + (targetPressure - dynamicPressure) * alpha, 0f, DYNAMIC_MAX_PRESSURE);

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
        dynamicPressure = Float.isFinite(pressure) ? Mathf.clamp(pressure, 0f, DYNAMIC_MAX_PRESSURE) : 0f;
        emergencySustainedSec = 0f;
    }

    public static String modeStatusLabel(){
        if(MultiCoreConfig.effectDedupMode == MultiCoreConfig.DEDUP_DYNAMIC){
            int pct = Math.round(dynamicPressure * 100f);
            return dynamicPressure > DYN_EMRG_THRESHOLD
                ? "[scarlet]DYN EMRG " + pct + "%[]"
                : "DYN " + pct + "%";
        }
        return MultiCoreConfig.effectDedupLabel();
    }

    static float lerpModeValue(float cons, float bal, float agg, float emrg, float p){
        if(p <= 0.5f) return Mathf.lerp(cons, bal, Math.max(0f, p) * 2f);
        if(p <= 1.0f) return Mathf.lerp(bal, agg, (p - 0.5f) * 2f);
        return Mathf.lerp(agg, emrg, Math.min(1f, (p - 1.0f) * 2f));
    }

    public static int lastFrameDeduped(){ return lastFrameDeduped; }
    public static int lastFrameLookups(){ return lastFrameLookups; }
    public static int lastFrameLiveEvictions(){ return lastFrameLiveEvictions; }
    public static int activeSize(){ return activeSize; }
    public static String activeSizeLabel(){ return (activeSize >> 10) + "k"; }

    public static float currentCellSize(int mode){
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
            case MultiCoreConfig.DEDUP_CONSERVATIVE -> DEFAULT_CAP_CONS;
            case MultiCoreConfig.DEDUP_AGGRESSIVE -> DEFAULT_CAP_AGG;
            case MultiCoreConfig.DEDUP_DYNAMIC -> Math.max(1, Math.round(lerpModeValue(
                DEFAULT_CAP_CONS, DEFAULT_CAP_BAL, DEFAULT_CAP_AGG, 1f, dynamicPressure)));
            default -> DEFAULT_CAP_BAL;
        };
    }

    public static float visualCellSize(int mode, float radius){
        if(mode <= MultiCoreConfig.DEDUP_OFF || !Float.isFinite(radius) || radius <= 0f){
            return 0f;
        }
        return Math.min(MAX_VISUAL_CELL, radius);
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

    private static long packKey(int extraBucket, int effectId, int cellX, int cellY){
        return ((long)(extraBucket & 0xFF) << 56)
            | ((long)(effectId & 0xFFFF) << 40)
            | ((long)(cellX & 0xFFFFF) << 20)
            | (cellY & 0xFFFFFL);
    }

    private static int bucketBase(long key){
        long h = key * 0x9E3779B97F4A7C15L;
        return ((int)(h ^ (h >>> 32)) & bucketMask) << 2;
    }

    private static float slotActiveCount(long slotKey, float st, float rawCount, float tick, int mode){
        if(st == EMPTY_TICK || rawCount <= 0f || tick < st) return 0f;
        int slotId = (int)((slotKey >>> 40) & 0xFFFFL);
        Effect slotFx = (slotId >= 0 && slotId < Effect.all.size) ? Effect.all.get(slotId) : null;
        if(slotFx == null) return 0f;
        float slotAreaCap = slotFx.effectiveAreaInstances(mode);
        if(slotAreaCap <= 0f) return 0f;
        float slotInterval = slotFx.spawnIntervalTicks(mode);
        if(slotInterval <= 0f) return 0f;
        float elapsed = tick - st;
        if(slotAreaCap <= 1.01f){
            return elapsed < slotInterval ? 1f : 0f;
        }
        float decayed = rawCount * expDecay(elapsed / (slotInterval * invLogDecayRatio(slotAreaCap)));
        return decayed < EXPIRE_THRESHOLD ? 0f : decayed;
    }

    public static boolean shouldDeduplicate(Effect fx, float x, float y, float rotation, @Nullable Object data, float tick, float screenCell){
        if(!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(tick)){
            return false;
        }
        if(!MultiCoreConfig.useEffectDedup() || !fx.allowDeduplicate || fx.dedupGroup == Effect.DedupGroup.NONE || fx.layer >= Layer.overlayUI){
            return false;
        }
        if(data != null){
            boolean parentAttached = fx.followParent && data instanceof Posc
                && (fx.dedupGroup == Effect.DedupGroup.SHOOT || fx.dedupGroup == Effect.DedupGroup.AMBIENT);
            if(!parentAttached){
                return false;
            }
        }

        int mode = MultiCoreConfig.effectDedupMode;
        float areaCap = fx.effectiveAreaInstances(mode);
        float spawnInterval = fx.spawnIntervalTicks(mode);
        if(areaCap <= 0f || spawnInterval <= 0f || screenCell <= 0f) return false;
        boolean singleCap = areaCap <= 1.01f;

        int extraBucket = 0;
        float cellSize = screenCell;
        switch(fx.dedupSizeKind){
            case ROUND_FIXED -> cellSize = fx.hollowRing
                ? RING_CELL_SIZE
                : Math.max(screenCell, visualCellSize(mode, fx.visualRadius));
            case DYNAMIC_SIZE -> {
                int roundedRadius = fx.dedupDynamicRoundedRadius(rotation);
                extraBucket = roundedRadius;
                cellSize = fx.hollowRing
                    ? RING_CELL_SIZE
                    : Math.max(screenCell, visualCellSize(mode, roundedRadius));
            }
            case DIRECTIONAL -> extraBucket = fx.dedupAngleBucket(rotation);
            default -> {}
        }
        if(cellSize <= 0f) return false;

        float sameCellCooldown = fx.sameCellCooldownTicks(mode);
        float invDecayTau = !singleCap ? 1f / (spawnInterval * invLogDecayRatio(areaCap)) : 0f;
        float maxExistingCount = (areaCap - 1f) + 1e-4f;

        float invCellSize = 1f / cellSize;
        float scaledX = x * invCellSize;
        float scaledY = y * invCellSize;
        int regionX = Mathf.floor(scaledX);
        int regionY = Mathf.floor(scaledY);
        int primaryCellX = (scaledX - regionX < 0.5f) ? regionX : regionX + 1;
        int primaryCellY = (scaledY - regionY < 0.5f) ? regionY : regionY + 1;

        long primaryKey = packKey(extraBucket, fx.id, primaryCellX, primaryCellY);
        int primaryBucket = bucketBase(primaryKey);

        frameLookups++;
        int matchingSlot = -1;
        float primaryDecayedCount = 0f;

        // Step 1: probe primary cell bucket in staggered 2x2 cell grid
        for(int i = primaryBucket; i < primaryBucket + WAYS; i++){
            if(keys[i] == primaryKey){
                float st = spawnTick[i];
                if(st == EMPTY_TICK){
                    if(matchingSlot == -1) matchingSlot = i;
                    continue;
                }
                matchingSlot = i;
                float raw = activeCount[i];
                if(raw > 0f && tick >= st){
                    float elapsed = tick - st;
                    if(elapsed < sameCellCooldown){
                        frameDeduped++;
                        return true;
                    }
                    if(!singleCap){
                        float decayed = raw * expDecay(elapsed * invDecayTau);
                        if(decayed >= EXPIRE_THRESHOLD){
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
                long neighborKey = packKey(extraBucket, fx.id, neighborX, neighborY);
                int neighborBucket = bucketBase(neighborKey);
                for(int i = neighborBucket; i < neighborBucket + WAYS; i++){
                    if(keys[i] == neighborKey){
                        float st = spawnTick[i];
                        if(st == EMPTY_TICK) continue;
                        float raw = activeCount[i];
                        if(raw > 0f && tick >= st){
                            float elapsed = tick - st;
                            if(singleCap){
                                if(elapsed < spawnInterval){
                                    frameDeduped++;
                                    return true;
                                }
                            }else{
                                float decayed = raw * expDecay(elapsed * invDecayTau);
                                if(decayed >= EXPIRE_THRESHOLD){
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
            for(int i = primaryBucket; i < primaryBucket + WAYS; i++){
                float rem = slotActiveCount(keys[i], spawnTick[i], activeCount[i], tick, mode);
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

        keys[replaceSlot] = primaryKey;
        spawnTick[replaceSlot] = tick;
        activeCount[replaceSlot] = singleCap ? 1f : (primaryDecayedCount + 1f);
        return false;
    }
}
