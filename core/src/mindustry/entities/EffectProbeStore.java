package mindustry.entities;

import arc.*;
import arc.files.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.content.*;
import mindustry.entities.Effect.*;
import mindustry.entities.effect.*;
import mindustry.graphics.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Persistent statistically-cumulative store for {@link EffectSizeProber}.
 * <p>
 * Combines a bundled high-sample vanilla pre-bake ({@value #BAKED_ASSET_PATH}) with a cumulative
 * user file ({@value #CACHE_FILE_NAME}). Entries hold raw additive probe statistics so each launch
 * can merge fresh trials into the running mean (up to {@value #ROLLING_CEILING} trials, after which
 * new trials replace old data via a capped-weight rolling average of {@code 63/64}).
 */
public final class EffectProbeStore{
    public static final int MAGIC = 0x4D534550; // "MSEP"
    public static final int FORMAT_VERSION = 1;
    public static final int BAKED_VERSION = 1;
    public static final int STAMP_SIZE = 64;
    public static final int PREBAKE_GEOM_SEEDS = 32;
    public static final int PREBAKE_VIEW_TRIALS = 32;
    public static final int ROLLING_CEILING = 64;
    public static final int MAX_SIMULATED_INSTANCES = Effect.DEDUP_MAX_AREA_CAP;

    public static final String BAKED_ASSET_PATH = "dedup-probe-baked.bin";
    public static final String CACHE_FILE_NAME = "effect-dedup-cache.bin";

    public static final byte SOURCE_BAKED = 1;
    public static final byte SOURCE_LIVE = 2;

    static final float AREA_SATURATION_AGG = 0.20f;
    static final float AREA_SATURATION_BAL = 0.35f;
    static final float AREA_SATURATION_CONS = 0.55f;
    static final float POINT_VISIBILITY_AGG = 0.50f;
    static final float POINT_VISIBILITY_BAL = 0.28f;
    static final float POINT_VISIBILITY_CONS = 0.15f;

    public int bakedVersion = 0;
    public long nextRefreshSeq = 1L;
    public final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    public static final class Entry{
        public final String key;
        public byte source;

        // Geometry classification accumulators
        public boolean geomStructured;
        public int geomSeeds;
        public int totalVertexCount;
        public int totalRegionDraws;
        public float maxR1, maxR5, maxR90;
        public float minX1 = Float.POSITIVE_INFINITY, maxX1 = Float.NEGATIVE_INFINITY;
        public float minY1 = Float.POSITIVE_INFINITY, maxY1 = Float.NEGATIVE_INFINITY;
        public float minX90 = Float.POSITIVE_INFINITY, maxX90 = Float.NEGATIVE_INFINITY;
        public float minY90 = Float.POSITIVE_INFINITY, maxY90 = Float.NEGATIVE_INFINITY;
        public boolean midCaptured1, midHollow1;
        public boolean midCaptured5, midHollow5;

        // Derived geometry fields
        public byte derivedKind = (byte)DedupSizeKind.UNPROBED.ordinal();
        public boolean derivedHollowRing;
        public float derivedVisualRadius;
        public float derivedVisualRadiusBase;
        public float derivedVisualRadiusScale;

        // Viewability cumulative accumulators (rolling window capped at ROLLING_CEILING)
        public boolean viewEmpty;
        public float viewProbeR;
        public int areaTrials;
        public float sumCoverage;
        public final float[] sumObscured = new float[MAX_SIMULATED_INSTANCES + 1];

        public int pointTrials;
        public final float[] sumVisibility = new float[MAX_SIMULATED_INSTANCES + 1];
        public final float[] visWeight = new float[MAX_SIMULATED_INSTANCES + 1];

        public int seedCursor;
        public long lastRefreshSeq;

        public Entry(String key, byte source){
            this.key = key;
            this.source = source;
        }

        public Entry copy(){
            Entry c = new Entry(key, source);
            c.geomStructured = geomStructured;
            c.geomSeeds = geomSeeds;
            c.totalVertexCount = totalVertexCount;
            c.totalRegionDraws = totalRegionDraws;
            c.maxR1 = maxR1;
            c.maxR5 = maxR5;
            c.maxR90 = maxR90;
            c.minX1 = minX1;
            c.maxX1 = maxX1;
            c.minY1 = minY1;
            c.maxY1 = maxY1;
            c.minX90 = minX90;
            c.maxX90 = maxX90;
            c.minY90 = minY90;
            c.maxY90 = maxY90;
            c.midCaptured1 = midCaptured1;
            c.midHollow1 = midHollow1;
            c.midCaptured5 = midCaptured5;
            c.midHollow5 = midHollow5;
            c.derivedKind = derivedKind;
            c.derivedHollowRing = derivedHollowRing;
            c.derivedVisualRadius = derivedVisualRadius;
            c.derivedVisualRadiusBase = derivedVisualRadiusBase;
            c.derivedVisualRadiusScale = derivedVisualRadiusScale;
            c.viewEmpty = viewEmpty;
            c.viewProbeR = viewProbeR;
            c.areaTrials = areaTrials;
            c.sumCoverage = sumCoverage;
            System.arraycopy(sumObscured, 0, c.sumObscured, 0, sumObscured.length);
            c.pointTrials = pointTrials;
            System.arraycopy(sumVisibility, 0, c.sumVisibility, 0, sumVisibility.length);
            System.arraycopy(visWeight, 0, c.visWeight, 0, visWeight.length);
            c.seedCursor = seedCursor;
            c.lastRefreshSeq = lastRefreshSeq;
            return c;
        }

        public DedupSizeKind kind(){
            DedupSizeKind[] vals = DedupSizeKind.values();
            return (derivedKind >= 0 && derivedKind < vals.length) ? vals[derivedKind] : DedupSizeKind.UNPROBED;
        }

        public void setStructuredGeometry(DedupSizeKind kind, boolean hollowRing, float visualRadius, float base, float scale){
            this.geomStructured = true;
            this.derivedKind = (byte)kind.ordinal();
            this.derivedHollowRing = hollowRing;
            this.derivedVisualRadius = visualRadius;
            this.derivedVisualRadiusBase = base;
            this.derivedVisualRadiusScale = scale;
        }

        public boolean needsViewability(){
            DedupSizeKind k = kind();
            if(viewEmpty || k == DedupSizeKind.UNPROBED || k == DedupSizeKind.FALLBACK || derivedHollowRing){
                return false;
            }
            return expectedViewProbeR() > 0.5f;
        }

        public float expectedViewProbeR(){
            if(kind() == DedupSizeKind.DYNAMIC_SIZE){
                return Math.max(0.5f, derivedVisualRadiusBase + 5f * derivedVisualRadiusScale);
            }
            return derivedVisualRadius;
        }

        public float expectedViewProbeRot(){
            return kind() == DedupSizeKind.DYNAMIC_SIZE ? 5f : 0f;
        }

        public void resetViewability(float newProbeR){
            this.viewEmpty = false;
            this.viewProbeR = newProbeR;
            this.areaTrials = 0;
            this.sumCoverage = 0f;
            Arrays.fill(this.sumObscured, 0f);
            this.pointTrials = 0;
            Arrays.fill(this.sumVisibility, 0f);
            Arrays.fill(this.visWeight, 0f);
        }

        /**
         * Merges one fresh geometry batch (rot=1, rot=5, rot=90) into the cumulative bounds and
         * recomputes derived classification fields.
         */
        public void mergeGeometryBatch(
            int addedSeeds,
            int vertsA, int regionsA, float r1, float aMinX, float aMaxX, float aMinY, float aMaxY, boolean hasMid1, boolean hollow1,
            int vertsB, int regionsB, float r5, boolean hasMid5, boolean hollow5,
            int vertsC, float r90, float cMinX, float cMaxX, float cMinY, float cMaxY
        ){
            this.geomStructured = false;
            this.geomSeeds += addedSeeds;
            this.totalVertexCount += vertsA + vertsB + vertsC;
            this.totalRegionDraws += regionsA + regionsB;

            if(vertsA > 0){
                if(r1 > this.maxR1) this.maxR1 = r1;
                if(aMinX < this.minX1) this.minX1 = aMinX;
                if(aMaxX > this.maxX1) this.maxX1 = aMaxX;
                if(aMinY < this.minY1) this.minY1 = aMinY;
                if(aMaxY > this.maxY1) this.maxY1 = aMaxY;
            }
            if(vertsB > 0 && r5 > this.maxR5){
                this.maxR5 = r5;
            }
            if(vertsC > 0){
                if(r90 > this.maxR90) this.maxR90 = r90;
                if(cMinX < this.minX90) this.minX90 = cMinX;
                if(cMaxX > this.maxX90) this.maxX90 = cMaxX;
                if(cMinY < this.minY90) this.minY90 = cMinY;
                if(cMaxY > this.maxY90) this.maxY90 = cMaxY;
            }
            if(hasMid1 && !this.midCaptured1){
                this.midCaptured1 = true;
                this.midHollow1 = hollow1;
            }
            if(hasMid5 && !this.midCaptured5){
                this.midCaptured5 = true;
                this.midHollow5 = hollow5;
            }
            recomputeDerivedGeometry();
        }

        public void recomputeDerivedGeometry(){
            if(geomStructured) return;

            if(totalVertexCount == 0 || (maxR1 <= 0f && maxR5 <= 0f)){
                derivedKind = (byte)DedupSizeKind.FALLBACK.ordinal();
                derivedHollowRing = false;
                derivedVisualRadius = 0f;
                derivedVisualRadiusBase = 0f;
                derivedVisualRadiusScale = 0f;
                return;
            }

            if((maxR1 < 0.25f && maxR5 > 0.5f) || (maxR5 - maxR1 > Math.max(1.0f, maxR1 * 0.02f))){
                float scale = Math.max(0.01f, (maxR5 - maxR1) / 4f);
                float base = Math.max(0f, maxR1 - scale);
                derivedKind = (byte)DedupSizeKind.DYNAMIC_SIZE.ordinal();
                derivedVisualRadiusBase = base;
                derivedVisualRadiusScale = scale;
                derivedVisualRadius = maxR5;
                derivedHollowRing = totalRegionDraws == 0 && midCaptured5 && midHollow5;
                return;
            }

            boolean directional = false;
            if(Float.isFinite(minX1) && Float.isFinite(minX90)){
                float r = Math.max(maxR1, maxR90);
                float cxA = (minX1 + maxX1) * 0.5f;
                float cyA = (minY1 + maxY1) * 0.5f;
                float cxC = (minX90 + maxX90) * 0.5f;
                float cyC = (minY90 + maxY90) * 0.5f;
                float centroidShift = (float)Math.hypot(cxC - cxA, cyC - cyA);
                if(centroidShift > Math.max(2f, r * 0.25f)){
                    directional = true;
                }else{
                    float edgeShift = Math.max(
                        Math.max(Math.abs(minX90 - minX1), Math.abs(maxX90 - maxX1)),
                        Math.max(Math.abs(minY90 - minY1), Math.abs(maxY90 - maxY1))
                    );
                    directional = edgeShift > Math.max(3f, r * 0.30f);
                }
            }

            derivedVisualRadiusBase = 0f;
            derivedVisualRadiusScale = 0f;
            derivedVisualRadius = Math.max(maxR1, maxR90);
            if(directional){
                derivedKind = (byte)DedupSizeKind.DIRECTIONAL.ordinal();
                derivedHollowRing = false;
            }else{
                derivedKind = (byte)DedupSizeKind.ROUND_FIXED.ordinal();
                derivedHollowRing = totalRegionDraws == 0 && midCaptured1 && midHollow1;
            }
        }

        /**
         * Merges one fresh 64x64 viewability trial into the cumulative accumulators.
         * Uses exact arithmetic mean for trials 1..63, then capped-weight rolling replacement
         * ({@code 63/64} decay + fresh sample) once at {@link #ROLLING_CEILING} (64).
         */
        public void mergeViewTrial(
            float probeR,
            float trialCoverage,
            float[] trialObscured,
            boolean hasPointSample,
            float[] trialVisibility,
            boolean[] trialVisValid
        ){
            if(areaTrials > 0 && viewProbeR > 0f && Math.abs(probeR - viewProbeR) > Math.max(0.5f, viewProbeR * 0.05f)){
                // Geometry bounds drifted significantly (>5%); reset viewability to keep scale consistent
                resetViewability(probeR);
            }else if(viewProbeR <= 0f){
                viewProbeR = probeR;
            }

            if(areaTrials < ROLLING_CEILING){
                areaTrials++;
                sumCoverage += trialCoverage;
                for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
                    sumObscured[k] += trialObscured[k];
                }
            }else{
                float decay = (ROLLING_CEILING - 1f) / ROLLING_CEILING;
                sumCoverage = sumCoverage * decay + trialCoverage;
                for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
                    sumObscured[k] = sumObscured[k] * decay + trialObscured[k];
                }
            }

            if(hasPointSample){
                if(pointTrials < ROLLING_CEILING){
                    pointTrials++;
                    for(int k = 2; k <= MAX_SIMULATED_INSTANCES; k++){
                        if(trialVisValid[k]){
                            sumVisibility[k] += trialVisibility[k];
                            visWeight[k] += 1f;
                        }
                    }
                }else{
                    float decay = (ROLLING_CEILING - 1f) / ROLLING_CEILING;
                    for(int k = 2; k <= MAX_SIMULATED_INSTANCES; k++){
                        sumVisibility[k] *= decay;
                        visWeight[k] *= decay;
                        if(trialVisValid[k]){
                            sumVisibility[k] += trialVisibility[k];
                            visWeight[k] += 1f;
                        }
                    }
                }
            }

            seedCursor++;
        }

        /** Recomputes derived caps from the current cumulative totals and writes all fields onto {@code fx}. */
        public void applyTo(Effect fx){
            fx.dedupSizeKind = kind();
            fx.hollowRing = derivedHollowRing;
            fx.visualRadius = derivedVisualRadius;
            fx.visualRadiusBase = derivedVisualRadiusBase;
            fx.visualRadiusScale = derivedVisualRadiusScale;

            if(areaTrials <= 0 || fx.dedupSizeKind == DedupSizeKind.FALLBACK || fx.hollowRing){
                fx.dedupSingleCoverage = 0f;
                fx.dedupAreaCapAggressive = 0;
                fx.dedupAreaCapBalanced = 0;
                fx.dedupAreaCapConservative = 0;
                fx.dedupPointCapAggressive = 0;
                fx.dedupPointCapBalanced = 0;
                fx.dedupPointCapConservative = 0;
                return;
            }

            float invArea = 1f / areaTrials;
            fx.dedupSingleCoverage = Mathf.clamp(sumCoverage * invArea, 0f, 1f);

            int areaCapAgg = MAX_SIMULATED_INSTANCES, areaCapBal = MAX_SIMULATED_INSTANCES, areaCapCons = MAX_SIMULATED_INSTANCES;
            boolean foundAreaAgg = false, foundAreaBal = false, foundAreaCons = false;
            for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
                float obscured = sumObscured[k] * invArea;
                if(!foundAreaAgg && obscured >= AREA_SATURATION_AGG){
                    areaCapAgg = k;
                    foundAreaAgg = true;
                }
                if(!foundAreaBal && obscured >= AREA_SATURATION_BAL){
                    areaCapBal = k;
                    foundAreaBal = true;
                }
                if(!foundAreaCons && obscured >= AREA_SATURATION_CONS){
                    areaCapCons = k;
                    foundAreaCons = true;
                }
            }

            int pointCapAgg = MAX_SIMULATED_INSTANCES, pointCapBal = MAX_SIMULATED_INSTANCES, pointCapCons = MAX_SIMULATED_INSTANCES;
            boolean foundPtAgg = false, foundPtBal = false, foundPtCons = false;
            for(int k = 2; k <= MAX_SIMULATED_INSTANCES; k++){
                if(visWeight[k] <= 1e-5f) continue;
                float visibility = sumVisibility[k] / visWeight[k];
                if(!foundPtAgg && visibility <= POINT_VISIBILITY_AGG){
                    pointCapAgg = k - 1;
                    foundPtAgg = true;
                }
                if(!foundPtBal && visibility <= POINT_VISIBILITY_BAL){
                    pointCapBal = k - 1;
                    foundPtBal = true;
                }
                if(!foundPtCons && visibility <= POINT_VISIBILITY_CONS){
                    pointCapCons = k - 1;
                    foundPtCons = true;
                }
            }

            areaCapAgg = Mathf.clamp(areaCapAgg, 1, MAX_SIMULATED_INSTANCES);
            areaCapBal = Mathf.clamp(Math.max(areaCapAgg, areaCapBal), 1, MAX_SIMULATED_INSTANCES);
            areaCapCons = Mathf.clamp(Math.max(areaCapBal, areaCapCons), 1, MAX_SIMULATED_INSTANCES);

            pointCapAgg = Mathf.clamp(Math.min(pointCapAgg, areaCapAgg), 1, MAX_SIMULATED_INSTANCES);
            pointCapBal = Mathf.clamp(Math.min(Math.max(pointCapAgg, pointCapBal), areaCapBal), 1, MAX_SIMULATED_INSTANCES);
            pointCapCons = Mathf.clamp(Math.min(Math.max(pointCapBal, pointCapCons), areaCapCons), 1, MAX_SIMULATED_INSTANCES);

            fx.dedupAreaCapAggressive = areaCapAgg;
            fx.dedupAreaCapBalanced = areaCapBal;
            fx.dedupAreaCapConservative = areaCapCons;
            fx.dedupPointCapAggressive = pointCapAgg;
            fx.dedupPointCapBalanced = pointCapBal;
            fx.dedupPointCapConservative = pointCapCons;
        }
    }

    /** Computes deterministic, mod-order-independent keys for every effect in {@code effects}. */
    public static String[] computeKeys(Seq<Effect> effects){
        IdentityHashMap<Effect, String> fxNames = buildFxFieldMap();
        ObjectIntMap<String> dynCounts = new ObjectIntMap<>();
        String[] keys = new String[effects.size];

        for(int i = 0; i < effects.size; i++){
            Effect fx = effects.get(i);
            if(fx == null) continue;
            keys[i] = computeKey(fx, fxNames, dynCounts);
        }
        return keys;
    }

    public static String computeSingleKey(Effect fx){
        IdentityHashMap<Effect, String> fxNames = buildFxFieldMap();
        return computeKey(fx, fxNames, new ObjectIntMap<>());
    }

    private static IdentityHashMap<Effect, String> buildFxFieldMap(){
        IdentityHashMap<Effect, String> map = new IdentityHashMap<>(256);
        try{
            for(var field : Fx.class.getFields()){
                if(Effect.class.isAssignableFrom(field.getType())){
                    Object val = field.get(null);
                    if(val instanceof Effect e && !map.containsKey(e)){
                        map.put(e, field.getName());
                    }
                }
            }
        }catch(Throwable ignored){
        }
        return map;
    }

    private static String computeKey(Effect fx, IdentityHashMap<Effect, String> fxNames, ObjectIntMap<String> dynCounts){
        String fxName = fxNames.get(fx);
        if(fxName != null){
            long h = hashBasicMeta(fx);
            return "fx:" + fxName + ":" + Long.toHexString(h);
        }

        if(fx == Fx.none || !fx.allowDeduplicate || fx.dedupGroup == DedupGroup.NONE || fx.layer >= Layer.overlayUI){
            return "fb:none";
        }
        if(fx instanceof MultiEffect || fx instanceof WrapEffect || fx instanceof RadialEffect
            || fx instanceof SoundEffect || fx instanceof NoiseEffect){
            return "fb:" + fx.getClass().getSimpleName();
        }

        if(fx instanceof ParticleEffect p){
            fx.ensureInitialized();
            return "pe:" + Long.toHexString(hashParticleEffect(p));
        }
        if(fx instanceof WaveEffect w){
            fx.ensureInitialized();
            return "we:" + Long.toHexString(hashWaveEffect(w));
        }
        if(fx instanceof ExplosionEffect ex){
            fx.ensureInitialized();
            return "ee:" + Long.toHexString(hashExplosionEffect(ex));
        }
        if(fx instanceof TriangleEffect tr){
            fx.ensureInitialized();
            return "te:" + Long.toHexString(hashTriangleEffect(tr));
        }

        String clsName = fx.getClass() == Effect.class && fx.renderer != null
            ? stableClassName(fx.renderer.getClass().getName())
            : stableClassName(fx.getClass().getName());
        long metaHash = hashBasicMeta(fx);
        String base = "dyn:" + clsName + ":" + Long.toHexString(metaHash);
        int occ = dynCounts.get(base, 0);
        dynCounts.put(base, occ + 1);
        return base + "#" + occ;
    }

    /** Strips JVM-ephemeral {@code $$Lambda$...} / {@code $$Lambda/...} suffixes so keys are identical across JVM launches. */
    private static String stableClassName(String rawName){
        int lambdaIdx = rawName.indexOf("$$Lambda");
        return lambdaIdx >= 0 ? rawName.substring(0, lambdaIdx) : rawName;
    }

    private static long mix(long h, long v){
        h ^= v;
        h *= 0x100000001b3L;
        return h;
    }

    private static long mixFloat(long h, float v){
        return mix(h, Float.floatToRawIntBits(v == 0f ? 0f : v));
    }

    private static long mixBool(long h, boolean v){
        return mix(h, v ? 1L : 0L);
    }

    private static long mixStr(long h, @Nullable String s){
        if(s == null) return mix(h, 0x9e3779b9L);
        h = mix(h, s.length());
        for(int i = 0; i < s.length(); i++){
            h = mix(h, s.charAt(i));
        }
        return h;
    }

    private static long mixInterp(long h, @Nullable Interp interp){
        if(interp == null) return mix(h, 0L);
        h = mixFloat(h, interp.apply(0.1f));
        h = mixFloat(h, interp.apply(0.3f));
        h = mixFloat(h, interp.apply(0.5f));
        h = mixFloat(h, interp.apply(0.7f));
        h = mixFloat(h, interp.apply(0.9f));
        return h;
    }

    private static long hashBasicMeta(Effect fx){
        long h = 0xcbf29ce484222325L;
        h = mixFloat(h, fx.lifetime);
        h = mixFloat(h, fx.clip);
        h = mixFloat(h, fx.layer);
        h = mixFloat(h, fx.startDelay);
        h = mixFloat(h, fx.baseRotation);
        h = mixBool(h, fx.allowDeduplicate);
        h = mix(h, fx.dedupGroup != null ? fx.dedupGroup.ordinal() : 0);
        return h;
    }

    private static long hashParticleEffect(ParticleEffect p){
        long h = hashBasicMeta(p);
        h = mix(h, p.particles);
        h = mixBool(h, p.randLength);
        h = mixBool(h, p.casingFlip);
        h = mixFloat(h, p.cone);
        h = mixFloat(h, p.length);
        h = mixFloat(h, p.baseLength);
        h = mixFloat(h, p.offsetX);
        h = mixFloat(h, p.offsetY);
        h = mixFloat(h, p.spin);
        h = mixFloat(h, p.sizeFrom);
        h = mixFloat(h, p.sizeTo);
        h = mixFloat(h, p.sizeChangeStart);
        h = mixFloat(h, p.widthChangeStart);
        h = mixFloat(h, p.heightChangeStart);
        h = mixBool(h, p.useRotation);
        h = mixFloat(h, p.offset);
        h = mixStr(h, p.region);
        h = mixFloat(h, p.widthFrom);
        h = mixFloat(h, p.widthTo);
        h = mixFloat(h, p.heightFrom);
        h = mixFloat(h, p.heightTo);
        h = mixBool(h, p.line);
        h = mixFloat(h, p.strokeFrom);
        h = mixFloat(h, p.strokeTo);
        h = mixFloat(h, p.lenFrom);
        h = mixFloat(h, p.lenTo);
        h = mixBool(h, p.cap);
        h = mix(h, p.colorFrom != null ? p.colorFrom.rgba8888() : 0);
        h = mix(h, p.colorTo != null ? p.colorTo.rgba8888() : 0);
        h = mixInterp(h, p.interp);
        h = mixInterp(h, p.sizeInterp);
        h = mixInterp(h, p.colorInterp);
        return h;
    }

    private static long hashWaveEffect(WaveEffect w){
        long h = hashBasicMeta(w);
        h = mixFloat(h, w.sizeFrom);
        h = mixFloat(h, w.sizeTo);
        h = mix(h, w.sides);
        h = mixFloat(h, w.rotation);
        h = mixFloat(h, w.strokeFrom);
        h = mixFloat(h, w.strokeTo);
        h = mixFloat(h, w.offsetX);
        h = mixFloat(h, w.offsetY);
        h = mix(h, w.colorFrom != null ? w.colorFrom.rgba8888() : 0);
        h = mix(h, w.colorTo != null ? w.colorTo.rgba8888() : 0);
        h = mixInterp(h, w.interp);
        return h;
    }

    private static long hashExplosionEffect(ExplosionEffect ex){
        long h = hashBasicMeta(ex);
        h = mixFloat(h, ex.waveLife);
        h = mixFloat(h, ex.waveStroke);
        h = mixFloat(h, ex.waveRad);
        h = mixFloat(h, ex.waveRadBase);
        h = mixFloat(h, ex.sparkStroke);
        h = mixFloat(h, ex.sparkRad);
        h = mixFloat(h, ex.sparkLen);
        h = mixFloat(h, ex.smokeSize);
        h = mixFloat(h, ex.smokeSizeBase);
        h = mixFloat(h, ex.smokeRad);
        h = mix(h, ex.smokes);
        h = mix(h, ex.sparks);
        h = mix(h, ex.waveColor != null ? ex.waveColor.rgba8888() : 0);
        h = mix(h, ex.smokeColor != null ? ex.smokeColor.rgba8888() : 0);
        h = mix(h, ex.sparkColor != null ? ex.sparkColor.rgba8888() : 0);
        return h;
    }

    private static long hashTriangleEffect(TriangleEffect tr){
        long h = hashBasicMeta(tr);
        h = mixBool(h, tr.flippable);
        h = mixFloat(h, tr.startX);
        h = mixFloat(h, tr.startY);
        h = mixFloat(h, tr.endX);
        h = mixFloat(h, tr.endY);
        h = mixFloat(h, tr.widthFrom);
        h = mixFloat(h, tr.widthTo);
        h = mixFloat(h, tr.heightFrom);
        h = mixFloat(h, tr.heightTo);
        h = mixBool(h, tr.useRotation);
        h = mix(h, tr.spin);
        h = mixFloat(h, tr.offset);
        h = mix(h, tr.colorFrom != null ? tr.colorFrom.rgba8888() : 0);
        h = mix(h, tr.colorTo != null ? tr.colorTo.rgba8888() : 0);
        h = mixInterp(h, tr.interp);
        h = mixInterp(h, tr.widthInterp);
        h = mixInterp(h, tr.heightInterp);
        return h;
    }

    /** Loads the bundled pre-bake (if present) and merges it with the cumulative disk file (if present). */
    public static EffectProbeStore loadMerged(@Nullable Fi bakedAsset, @Nullable Fi diskFile){
        EffectProbeStore baked = null;
        if(bakedAsset != null && bakedAsset.exists()){
            try(InputStream in = bakedAsset.read()){
                baked = readFromStream(in);
            }catch(Throwable t){
                Log.warn("[EffectProbeStore] Failed to read bundled pre-bake: @", t.getMessage());
            }
        }

        EffectProbeStore disk = null;
        if(diskFile != null && diskFile.exists()){
            try(InputStream in = diskFile.read()){
                disk = readFromStream(in);
            }catch(Throwable t){
                Log.warn("[EffectProbeStore] Failed to read cumulative cache (will rebuild from pre-bake): @", t.getMessage());
            }
        }

        EffectProbeStore merged = new EffectProbeStore();
        if(disk != null){
            merged.bakedVersion = disk.bakedVersion;
            merged.nextRefreshSeq = Math.max(1L, disk.nextRefreshSeq);
            for(Entry e : disk.entries.values()){
                merged.entries.put(e.key, e);
            }
            if(baked != null){
                boolean newerBake = baked.bakedVersion > disk.bakedVersion;
                for(Entry b : baked.entries.values()){
                    Entry existing = merged.entries.get(b.key);
                    if(existing == null || (newerBake && existing.source == SOURCE_BAKED)){
                        merged.entries.put(b.key, b.copy());
                    }
                }
                if(newerBake){
                    merged.bakedVersion = baked.bakedVersion;
                }
            }
        }else if(baked != null){
            merged.bakedVersion = baked.bakedVersion;
            merged.nextRefreshSeq = Math.max(1L, baked.nextRefreshSeq);
            for(Entry b : baked.entries.values()){
                merged.entries.put(b.key, b.copy());
            }
        }else{
            merged.bakedVersion = BAKED_VERSION;
        }
        return merged;
    }

    public static @Nullable EffectProbeStore readFromStream(InputStream rawIn) throws IOException{
        DataInputStream in = new DataInputStream(new BufferedInputStream(rawIn, 16384));
        int magic = in.readInt();
        if(magic != MAGIC) return null;
        int formatVer = in.readInt();
        int stampSize = in.readInt();
        if(formatVer != FORMAT_VERSION || stampSize != STAMP_SIZE) return null;

        EffectProbeStore store = new EffectProbeStore();
        store.bakedVersion = in.readInt();
        store.nextRefreshSeq = in.readLong();
        int count = in.readInt();
        if(count < 0 || count > 200_000) return null;

        for(int i = 0; i < count; i++){
            String key = in.readUTF();
            byte source = in.readByte();
            Entry e = new Entry(key, source);

            e.geomStructured = in.readBoolean();
            e.geomSeeds = in.readInt();
            e.totalVertexCount = in.readInt();
            e.totalRegionDraws = in.readInt();
            e.maxR1 = in.readFloat();
            e.maxR5 = in.readFloat();
            e.maxR90 = in.readFloat();
            e.minX1 = in.readFloat();
            e.maxX1 = in.readFloat();
            e.minY1 = in.readFloat();
            e.maxY1 = in.readFloat();
            e.minX90 = in.readFloat();
            e.maxX90 = in.readFloat();
            e.minY90 = in.readFloat();
            e.maxY90 = in.readFloat();
            e.midCaptured1 = in.readBoolean();
            e.midHollow1 = in.readBoolean();
            e.midCaptured5 = in.readBoolean();
            e.midHollow5 = in.readBoolean();

            e.derivedKind = in.readByte();
            e.derivedHollowRing = in.readBoolean();
            e.derivedVisualRadius = in.readFloat();
            e.derivedVisualRadiusBase = in.readFloat();
            e.derivedVisualRadiusScale = in.readFloat();

            e.viewEmpty = in.readBoolean();
            e.viewProbeR = in.readFloat();
            e.areaTrials = Math.max(0, Math.min(ROLLING_CEILING, in.readInt()));
            e.sumCoverage = in.readFloat();
            for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
                e.sumObscured[k] = in.readFloat();
            }

            e.pointTrials = Math.max(0, Math.min(ROLLING_CEILING, in.readInt()));
            for(int k = 2; k <= MAX_SIMULATED_INSTANCES; k++){
                e.sumVisibility[k] = in.readFloat();
                e.visWeight[k] = in.readFloat();
            }

            e.seedCursor = in.readInt();
            e.lastRefreshSeq = in.readLong();

            store.entries.put(key, e);
        }
        return store;
    }

    public byte[] toBytes() throws IOException{
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(4096, entries.size() * 192));
        writeToStream(baos);
        return baos.toByteArray();
    }

    public void writeToStream(OutputStream rawOut) throws IOException{
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(rawOut, 16384));
        out.writeInt(MAGIC);
        out.writeInt(FORMAT_VERSION);
        out.writeInt(STAMP_SIZE);
        out.writeInt(bakedVersion > 0 ? bakedVersion : BAKED_VERSION);
        out.writeLong(nextRefreshSeq);
        out.writeInt(entries.size());

        for(Entry e : entries.values()){
            out.writeUTF(e.key);
            out.writeByte(e.source);

            out.writeBoolean(e.geomStructured);
            out.writeInt(e.geomSeeds);
            out.writeInt(e.totalVertexCount);
            out.writeInt(e.totalRegionDraws);
            out.writeFloat(e.maxR1);
            out.writeFloat(e.maxR5);
            out.writeFloat(e.maxR90);
            out.writeFloat(e.minX1);
            out.writeFloat(e.maxX1);
            out.writeFloat(e.minY1);
            out.writeFloat(e.maxY1);
            out.writeFloat(e.minX90);
            out.writeFloat(e.maxX90);
            out.writeFloat(e.minY90);
            out.writeFloat(e.maxY90);
            out.writeBoolean(e.midCaptured1);
            out.writeBoolean(e.midHollow1);
            out.writeBoolean(e.midCaptured5);
            out.writeBoolean(e.midHollow5);

            out.writeByte(e.derivedKind);
            out.writeBoolean(e.derivedHollowRing);
            out.writeFloat(e.derivedVisualRadius);
            out.writeFloat(e.derivedVisualRadiusBase);
            out.writeFloat(e.derivedVisualRadiusScale);

            out.writeBoolean(e.viewEmpty);
            out.writeFloat(e.viewProbeR);
            out.writeInt(e.areaTrials);
            out.writeFloat(e.sumCoverage);
            for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
                out.writeFloat(e.sumObscured[k]);
            }

            out.writeInt(e.pointTrials);
            for(int k = 2; k <= MAX_SIMULATED_INSTANCES; k++){
                out.writeFloat(e.sumVisibility[k]);
                out.writeFloat(e.visWeight[k]);
            }

            out.writeInt(e.seedCursor);
            out.writeLong(e.lastRefreshSeq);
        }
        out.flush();
    }

    public void saveSync(Fi targetFile) throws IOException{
        byte[] data = toBytes();
        writeAtomicBytes(targetFile.file().toPath(), data);
    }

    public void saveAsync(@Nullable Fi targetFile){
        if(targetFile == null) return;
        final byte[] snapshot;
        try{
            snapshot = toBytes();
        }catch(Throwable t){
            Log.warn("[EffectProbeStore] Failed to serialize cumulative cache: @", t.getMessage());
            return;
        }
        final Path targetPath = targetFile.file().toPath();
        Thread ioThread = new Thread(() -> {
            try{
                writeAtomicBytes(targetPath, snapshot);
            }catch(Throwable t){
                Log.warn("[EffectProbeStore] Failed to write cumulative cache: @", t.getMessage());
            }
        }, "EffectProbeCache-Save");
        ioThread.setDaemon(true);
        ioThread.start();
    }

    private static void writeAtomicBytes(Path targetPath, byte[] data) throws IOException{
        Path parent = targetPath.getParent();
        if(parent != null){
            java.nio.file.Files.createDirectories(parent);
        }
        Path tmp = targetPath.resolveSibling(targetPath.getFileName().toString() + ".tmp");
        java.nio.file.Files.write(tmp, data);
        try{
            java.nio.file.Files.move(tmp, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }catch(AtomicMoveNotSupportedException | AccessDeniedException ex){
            java.nio.file.Files.move(tmp, targetPath, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
