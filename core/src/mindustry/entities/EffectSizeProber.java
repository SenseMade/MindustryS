package mindustry.entities;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.util.*;
import mindustry.content.*;
import mindustry.entities.Effect.*;
import mindustry.entities.effect.*;
import mindustry.graphics.*;

/**
 * Probes registered {@link Effect} instances once at startup (with zero GL calls) to classify each effect's
 * spatial footprint: fixed round, dynamic size, hollow ring, directional, or fallback.
 */
public final class EffectSizeProber{
    private static final float[] PROBE_PROGRESS = {0.03f, 0.15f, 0.35f, 0.50f, 0.75f, 0.95f};
    private static final int PROBE_SEEDS = 10;
    private static final int MID_STEP_INDEX = 3; // fin == 0.50f
    private static final float MAX_VALID_COORD = 4000f;

    private static final int STAMP_SIZE = 32;
    private static final int STAMP_MASK = STAMP_SIZE - 1;
    private static final int STAMP_CELLS = STAMP_SIZE * STAMP_SIZE;
    private static final float[] STAMP_FINS = {0.04f, 0.20f, 0.40f, 0.62f, 0.84f};
    private static final int STAMP_COUNT = 10;
    private static final int MAX_SIMULATED_INSTANCES = Effect.DEDUP_MAX_AREA_CAP;
    private static final int VIEW_TRIALS = 2;
    private static final float R2_A1 = 0.75487767f;
    private static final float R2_A2 = 0.56984029f;
    private static final float PIXEL_OBSCURED_VISIBILITY = 0.40f;
    private static final float AREA_SATURATION_AGG = 0.20f;
    private static final float AREA_SATURATION_BAL = 0.35f;
    private static final float AREA_SATURATION_CONS = 0.55f;
    private static final float POINT_VISIBILITY_AGG = 0.50f;
    private static final float POINT_VISIBILITY_BAL = 0.28f;
    private static final float POINT_VISIBILITY_CONS = 0.15f;
    private static final int[][] TRIAL_ORDERS = {
        {2, 1, 3, 0, 4, 7, 6, 8, 5, 9},
        {8, 9, 5, 7, 6, 3, 4, 0, 2, 1}
    };
    private static final int[] POINT_JITTER_X = {0, 1, -1, 0, 0, 1, -1, 1, -1, 0, 1, -1};
    private static final int[] POINT_JITTER_Y = {0, 0, 1, -1, 1, -1, 0, 1, -1, 0, -1, 1};

    private static volatile boolean probing = false;

    private EffectSizeProber(){
    }

    public static boolean isProbing(){
        return probing;
    }

    public static void probeAll(){
        probeAll(false);
    }

    public static void probeAll(boolean force){
        long startNs = System.nanoTime();
        int roundCount = 0, ringCount = 0, dynamicCount = 0, dirCount = 0, fallbackCount = 0;

        Batch prevBatch = Core.batch;
        TextureAtlas prevAtlas = Core.atlas;
        float prevScl = Draw.scl;
        Texture stubTexture = null;

        ProbeBoundsBatch probeBatch = new ProbeBoundsBatch();
        EffectContainer container = new EffectContainer();
        MidStats midStats = new MidStats();
        StampWorkspace workspace = new StampWorkspace();

        int viewProbed = 0;
        int areaMinBal = Integer.MAX_VALUE, areaMaxBal = 0, areaSumBal = 0;
        int ptMinBal = Integer.MAX_VALUE, ptMaxBal = 0, ptSumBal = 0;

        probing = true;
        try{
            Core.batch = probeBatch;
            if(Core.atlas == null){
                stubTexture = new StubTexture();
                TextureAtlas.AtlasRegion stubRegion = new TextureAtlas.AtlasRegion(stubTexture, 0, 0, 16, 16);
                stubRegion.name = "white";
                Core.atlas = new StubAtlas(stubRegion);
            }

            var effects = Effect.all;
            for(int i = 0; i < effects.size; i++){
                Effect fx = effects.get(i);
                if(fx == null) continue;
                if(!force && fx.dedupSizeKind != DedupSizeKind.UNPROBED) continue;

                probeSingle(fx, probeBatch, container, midStats, workspace);
                switch(fx.dedupSizeKind){
                    case ROUND_FIXED -> {
                        roundCount++;
                        if(fx.hollowRing) ringCount++;
                    }
                    case DYNAMIC_SIZE -> {
                        dynamicCount++;
                        if(fx.hollowRing) ringCount++;
                    }
                    case DIRECTIONAL -> dirCount++;
                    default -> fallbackCount++;
                }
                if(fx.dedupAreaCapBalanced > 0){
                    viewProbed++;
                    if(fx.dedupAreaCapBalanced < areaMinBal) areaMinBal = fx.dedupAreaCapBalanced;
                    if(fx.dedupAreaCapBalanced > areaMaxBal) areaMaxBal = fx.dedupAreaCapBalanced;
                    areaSumBal += fx.dedupAreaCapBalanced;
                    if(fx.dedupPointCapBalanced > 0){
                        if(fx.dedupPointCapBalanced < ptMinBal) ptMinBal = fx.dedupPointCapBalanced;
                        if(fx.dedupPointCapBalanced > ptMaxBal) ptMaxBal = fx.dedupPointCapBalanced;
                        ptSumBal += fx.dedupPointCapBalanced;
                    }
                }
            }
        }finally{
            try{
                Draw.reset();
            }catch(Throwable ignored){
            }
            Draw.scl = prevScl;
            Core.batch = prevBatch;
            Core.atlas = prevAtlas;
            if(stubTexture != null){
                try{
                    stubTexture.dispose();
                }catch(Throwable ignored){
                }
            }
            probing = false;
        }

        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        String avgAreaStr = viewProbed > 0 ? Strings.fixed((float)areaSumBal / viewProbed, 1) : "-";
        String areaRangeStr = viewProbed > 0 ? (areaMinBal + ".." + areaMaxBal) : "-";
        String avgPtStr = viewProbed > 0 ? Strings.fixed((float)ptSumBal / viewProbed, 1) : "-";
        String ptRangeStr = viewProbed > 0 ? (ptMinBal + ".." + ptMaxBal) : "-";
        Log.info("[EffectSizeProber] Probed @ effects in @ms (round=@, dynamic=@, ring=@, dir=@, fallback=@, viewProbed=@, areaCap=[@ avg=@], pointCap=[@ avg=@])",
            Effect.all.size, Strings.fixed((float)elapsedMs, 1), roundCount, dynamicCount, ringCount, dirCount, fallbackCount,
            viewProbed, areaRangeStr, avgAreaStr, ptRangeStr, avgPtStr);
        if(viewProbed > 0){
            Log.info("[EffectSizeProber] Samples: hitBulletSmall=@ smokeCloud=@ fireballsmoke=@ massiveExplosion=@ blastExplosion=@ shootSmall=@",
                formatSample(Fx.hitBulletSmall), formatSample(Fx.smokeCloud), formatSample(Fx.fireballsmoke),
                formatSample(Fx.massiveExplosion), formatSample(Fx.blastExplosion), formatSample(Fx.shootSmall));
        }
    }

    private static String formatSample(@Nullable Effect fx){
        if(fx == null) return "-";
        return "(r" + Math.round(fx.visualRadius)
            + " area=" + fx.dedupAreaCapAggressive + "/" + fx.dedupAreaCapBalanced + "/" + fx.dedupAreaCapConservative
            + " point=" + fx.dedupPointCapAggressive + "/" + fx.dedupPointCapBalanced + "/" + fx.dedupPointCapConservative + ")";
    }

    public static void probe(Effect effect){
        if(effect == null) return;

        Batch prevBatch = Core.batch;
        TextureAtlas prevAtlas = Core.atlas;
        float prevScl = Draw.scl;
        Texture stubTexture = null;

        ProbeBoundsBatch probeBatch = new ProbeBoundsBatch();
        EffectContainer container = new EffectContainer();
        MidStats midStats = new MidStats();
        StampWorkspace workspace = new StampWorkspace();

        probing = true;
        try{
            Core.batch = probeBatch;
            if(Core.atlas == null){
                stubTexture = new StubTexture();
                TextureAtlas.AtlasRegion stubRegion = new TextureAtlas.AtlasRegion(stubTexture, 0, 0, 16, 16);
                stubRegion.name = "white";
                Core.atlas = new StubAtlas(stubRegion);
            }
            probeSingle(effect, probeBatch, container, midStats, workspace);
        }finally{
            try{
                Draw.reset();
            }catch(Throwable ignored){
            }
            Draw.scl = prevScl;
            Core.batch = prevBatch;
            Core.atlas = prevAtlas;
            if(stubTexture != null){
                try{
                    stubTexture.dispose();
                }catch(Throwable ignored){
                }
            }
            probing = false;
        }
    }

    private static void resetProbeFields(Effect fx){
        fx.dedupSizeKind = DedupSizeKind.UNPROBED;
        fx.hollowRing = false;
        fx.visualRadius = 0f;
        fx.visualRadiusBase = 0f;
        fx.visualRadiusScale = 0f;
        fx.dedupAreaCapConservative = 0;
        fx.dedupAreaCapBalanced = 0;
        fx.dedupAreaCapAggressive = 0;
        fx.dedupPointCapConservative = 0;
        fx.dedupPointCapBalanced = 0;
        fx.dedupPointCapAggressive = 0;
        fx.dedupSingleCoverage = 0f;
    }

    private static void probeSingle(Effect fx, ProbeBoundsBatch batch, EffectContainer container, MidStats midStats, StampWorkspace ws){
        resetProbeFields(fx);
        classifySize(fx, batch, container, midStats);

        if(fx.dedupSizeKind != DedupSizeKind.FALLBACK && !fx.hollowRing){
            float probeRot = fx.dedupSizeKind == DedupSizeKind.DYNAMIC_SIZE ? 5f : 0f;
            float probeR = fx.dedupSizeKind == DedupSizeKind.DYNAMIC_SIZE
                ? Math.max(0.5f, fx.visualRadiusBase + 5f * fx.visualRadiusScale)
                : fx.visualRadius;
            if(probeR > 0.5f){
                probeViewability(fx, batch, container, ws, probeRot, probeR);
            }
        }
    }

    private static void classifySize(Effect fx, ProbeBoundsBatch batch, EffectContainer container, MidStats midStats){
        if(fx == Fx.none || !fx.allowDeduplicate || fx.dedupGroup == DedupGroup.NONE || fx.layer >= Layer.overlayUI){
            fx.dedupSizeKind = DedupSizeKind.FALLBACK;
            return;
        }

        if(fx instanceof MultiEffect || fx instanceof WrapEffect || fx instanceof RadialEffect
            || fx instanceof SoundEffect || fx instanceof NoiseEffect){
            fx.dedupSizeKind = DedupSizeKind.FALLBACK;
            return;
        }

        if(fx instanceof WaveEffect w){
            fx.ensureInitialized();
            if(Math.abs(w.offsetX) < 1f && Math.abs(w.offsetY) < 1f){
                fx.dedupSizeKind = DedupSizeKind.ROUND_FIXED;
                fx.hollowRing = true;
                fx.visualRadius = Math.max(0f, Math.max(w.sizeFrom, w.sizeTo) + Math.max(w.strokeFrom, w.strokeTo) * 0.5f);
            }else{
                fx.dedupSizeKind = DedupSizeKind.DIRECTIONAL;
                fx.hollowRing = false;
                fx.visualRadius = Math.max(0f, (float)Math.hypot(w.offsetX, w.offsetY) + Math.max(w.sizeFrom, w.sizeTo));
            }
            return;
        }

        if(fx instanceof ParticleEffect p){
            fx.ensureInitialized();
            boolean elongatedSprite = !p.line && p.spin == 0f
                && (Math.abs(p.widthFrom - p.heightFrom) > 0.25f || Math.abs(p.widthTo - p.heightTo) > 0.25f);
            boolean directional = p.useRotation && (
                p.casingFlip
                    || Math.abs(p.offsetX) >= 1f
                    || Math.abs(p.offsetY) >= 1f
                    || ((p.length > 0f || p.baseLength > 0f) && p.cone < 160f)
                    || elongatedSprite
            );
            float maxParticle = p.line
                ? Math.max(p.lenFrom, p.lenTo)
                : Math.max(p.sizeFrom, p.sizeTo) * Math.max(Math.max(p.widthFrom, p.widthTo), Math.max(p.heightFrom, p.heightTo));
            fx.visualRadius = Math.max(0f, p.baseLength + p.length + maxParticle);
            fx.hollowRing = false;
            fx.dedupSizeKind = directional ? DedupSizeKind.DIRECTIONAL : DedupSizeKind.ROUND_FIXED;
            return;
        }

        if(fx instanceof ExplosionEffect ex){
            fx.ensureInitialized();
            float rWave = ex.waveRadBase + ex.waveRad + ex.waveStroke * 0.5f;
            float rSmoke = ex.smokeSize > 0f ? (2f + ex.smokeRad + ex.smokeSize + ex.smokeSizeBase) : 0f;
            float rSpark = 1f + ex.sparkRad + 1f + ex.sparkLen;
            fx.visualRadius = Math.max(rWave, Math.max(rSmoke, rSpark));
            fx.hollowRing = false;
            fx.dedupSizeKind = DedupSizeKind.ROUND_FIXED;
            return;
        }

        if(fx instanceof TriangleEffect tr){
            fx.ensureInitialized();
            float maxOffset = Math.max((float)Math.hypot(tr.startX, tr.startY), (float)Math.hypot(tr.endX, tr.endY));
            float maxShape = Math.max(Math.max(Math.abs(tr.widthFrom), Math.abs(tr.widthTo)),
                Math.max(Math.abs(tr.heightFrom), Math.abs(tr.heightTo)));
            fx.visualRadius = Math.max(0f, maxOffset + maxShape);
            fx.hollowRing = false;
            fx.dedupSizeKind = DedupSizeKind.DIRECTIONAL;
            return;
        }

        float savedScl = Draw.scl;
        try{
            fx.ensureInitialized();

            float defaultLife = Math.max(1f, fx.lifetime);

            // Probe A: rot = 1f (captures midStats on seed 1, fin = 0.50f)
            ProbeResult resA = runDryProbe(fx, batch, container, 1f, defaultLife, midStats);
            // Probe B: rot = 5f (captures midStats on seed 1, fin = 0.50f for dynamic rings)
            MidStats midStatsB = new MidStats();
            ProbeResult resB = runDryProbe(fx, batch, container, 5f, defaultLife, midStatsB);

            if(resA.vertexCount == 0 && resB.vertexCount == 0){
                fx.dedupSizeKind = DedupSizeKind.FALLBACK;
                return;
            }

            float r1 = resA.maxR;
            float r5 = resB.maxR;
            if((r1 < 0.25f && r5 > 0.5f) || (r5 - r1 > Math.max(1.0f, r1 * 0.02f))){
                float scale = Math.max(0.01f, (r5 - r1) / 4f);
                float base = Math.max(0f, r1 - scale);
                fx.dedupSizeKind = DedupSizeKind.DYNAMIC_SIZE;
                fx.visualRadiusBase = base;
                fx.visualRadiusScale = scale;
                fx.visualRadius = r5;
                fx.hollowRing = isHollowRing(resB.regionDrawCount, midStatsB);
                return;
            }

            // Probe C: rot = 90f (detect directional asymmetry without touching dynamic effects)
            ProbeResult resC = runDryProbe(fx, batch, container, 90f, defaultLife, null);
            boolean directional = isDirectional(resA, resC);

            if(directional){
                fx.dedupSizeKind = DedupSizeKind.DIRECTIONAL;
                fx.hollowRing = false;
                fx.visualRadius = Math.max(r1, resC.maxR);
            }else{
                fx.dedupSizeKind = DedupSizeKind.ROUND_FIXED;
                fx.visualRadius = Math.max(r1, resC.maxR);
                fx.hollowRing = isHollowRing(resA.regionDrawCount, midStats);
            }
        }catch(Throwable ignored){
            fx.dedupSizeKind = DedupSizeKind.FALLBACK;
            fx.hollowRing = false;
            fx.visualRadius = 0f;
            fx.visualRadiusBase = 0f;
            fx.visualRadiusScale = 0f;
        }finally{
            try{
                Draw.reset();
            }catch(Throwable ignored){
            }
            Draw.scl = savedScl;
        }
    }

    private static void probeViewability(Effect fx, ProbeBoundsBatch batch, EffectContainer container, StampWorkspace ws, float rot, float r){
        float savedScl = Draw.scl;
        float defaultLife = Math.max(1f, fx.lifetime);
        int activeCount = 0;
        float inkSum = 0f;

        try{
            batch.reset(null);
            batch.setActiveStamp(null);
            float seed1Life = sampleEffectiveLifetime(fx, batch, container, 1, rot, defaultLife);
            boolean perSeedLife = Math.abs(seed1Life - fx.lifetime) > 0.01f;

            for(int i = 0; i < STAMP_COUNT; i++){
                int seed = i + 1;
                float fin = STAMP_FINS[i % STAMP_FINS.length];
                float effLife = (seed == 1)
                    ? seed1Life
                    : (perSeedLife ? sampleEffectiveLifetime(fx, batch, container, seed, rot, defaultLife) : seed1Life);
                Stamp stamp = ws.stamps[i];
                stamp.reset(r);
                batch.reset(null);
                batch.setActiveStamp(stamp);
                container.set(seed, Color.white, effLife * fin, effLife, rot, 0f, 0f, null);
                Draw.reset();
                fx.render(container);
                stamp.finalizeStamp();
                inkSum += stamp.totalInk;
                if(stamp.totalInk > 0.001f){
                    activeCount++;
                }
            }
        }catch(Throwable ignored){
            return;
        }finally{
            batch.setActiveStamp(null);
            try{
                Draw.reset();
            }catch(Throwable ignored){
            }
            Draw.scl = savedScl;
        }

        if(activeCount == 0){
            return;
        }

        fx.dedupSingleCoverage = Mathf.clamp(inkSum / (STAMP_COUNT * STAMP_CELLS), 0f, 1f);

        // Phase 2A: Distributed toroidal 2R x 2R saturation test
        float[] sumObscured = new float[MAX_SIMULATED_INSTANCES + 1];
        CompositeCanvas canvas = ws.canvas;
        for(int trial = 0; trial < VIEW_TRIALS; trial++){
            canvas.reset();
            int[] order = TRIAL_ORDERS[trial % TRIAL_ORDERS.length];
            for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
                Stamp stamp = ws.stamps[order[(k - 1) % STAMP_COUNT]];
                int idx = k + trial * 17;
                int ox = (int)(((0.5f + idx * R2_A1) % 1f) * STAMP_SIZE) & STAMP_MASK;
                int oy = (int)(((0.5f + idx * R2_A2) % 1f) * STAMP_SIZE) & STAMP_MASK;
                canvas.composite(stamp, ox, oy, true);
                sumObscured[k] += canvas.obscuredAreaFraction();
            }
        }

        int areaCapAgg = MAX_SIMULATED_INSTANCES, areaCapBal = MAX_SIMULATED_INSTANCES, areaCapCons = MAX_SIMULATED_INSTANCES;
        boolean foundAreaAgg = false, foundAreaBal = false, foundAreaCons = false;
        for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
            float obscured = sumObscured[k] / VIEW_TRIALS;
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

        // Phase 2B: Point-source stacking around (0, 0) using non-empty stamps
        float[] sumVisibility = new float[MAX_SIMULATED_INSTANCES + 1];
        int[] visibilityCount = new int[MAX_SIMULATED_INSTANCES + 1];
        for(int trial = 0; trial < VIEW_TRIALS; trial++){
            canvas.reset();
            int[] order = TRIAL_ORDERS[trial % TRIAL_ORDERS.length];
            int nonEmptyCount = 0;
            for(int s = 0; s < STAMP_COUNT; s++){
                Stamp candidate = ws.stamps[order[s]];
                if(candidate.totalInk > 0.001f){
                    ws.activeStamps[nonEmptyCount++] = candidate;
                }
            }
            if(nonEmptyCount == 0) break;

            for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
                Stamp stamp = ws.activeStamps[(k - 1) % nonEmptyCount];
                int jIdx = (k - 1 + trial * 5) % POINT_JITTER_X.length;
                float visibility = canvas.composite(stamp, POINT_JITTER_X[jIdx], POINT_JITTER_Y[jIdx], false);
                if(visibility >= 0f){
                    sumVisibility[k] += visibility;
                    visibilityCount[k]++;
                }
            }
        }

        int pointCapAgg = MAX_SIMULATED_INSTANCES, pointCapBal = MAX_SIMULATED_INSTANCES, pointCapCons = MAX_SIMULATED_INSTANCES;
        boolean foundPtAgg = false, foundPtBal = false, foundPtCons = false;
        for(int k = 2; k <= MAX_SIMULATED_INSTANCES; k++){
            if(visibilityCount[k] == 0) continue;
            float visibility = sumVisibility[k] / visibilityCount[k];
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

    private static float sampleEffectiveLifetime(Effect fx, ProbeBoundsBatch batch, EffectContainer container, int seed, float rot, float fallbackLife){
        batch.reset(null);
        container.set(seed, Color.white, fallbackLife * 0.5f, fallbackLife, rot, 0f, 0f, null);
        Draw.reset();
        fx.render(container);
        float eff = container.lifetime;
        return (!Float.isFinite(eff) || eff <= 0.001f) ? fallbackLife : eff;
    }

    private static ProbeResult runDryProbe(
        Effect fx,
        ProbeBoundsBatch batch,
        EffectContainer container,
        float rot,
        float defaultLife,
        @Nullable MidStats midStats
    ){
        float seed1Life = sampleEffectiveLifetime(fx, batch, container, 1, rot, defaultLife);
        boolean perSeedLife = Math.abs(seed1Life - fx.lifetime) > 0.01f;

        batch.reset(null);
        if(midStats != null) midStats.reset();

        for(int seed = 1; seed <= PROBE_SEEDS; seed++){
            float effLife = (seed == 1)
                ? seed1Life
                : (perSeedLife ? sampleEffectiveLifetime(fx, batch, container, seed, rot, defaultLife) : seed1Life);
            batch.setActiveMidStats(null);
            for(int s = 0; s < PROBE_PROGRESS.length; s++){
                float p = PROBE_PROGRESS[s];
                boolean captureMid = (midStats != null && seed == 1 && s == MID_STEP_INDEX);
                batch.setActiveMidStats(captureMid ? midStats : null);
                container.set(seed, Color.white, effLife * p, effLife, rot, 0f, 0f, null);
                Draw.reset();
                fx.render(container);
            }
        }
        batch.setActiveMidStats(null);
        return batch.snapshot();
    }

    private static boolean isDirectional(ProbeResult a, ProbeResult c){
        float r = Math.max(a.maxR, c.maxR);
        float cxA = (a.minX + a.maxX) * 0.5f;
        float cyA = (a.minY + a.maxY) * 0.5f;
        float cxC = (c.minX + c.maxX) * 0.5f;
        float cyC = (c.minY + c.maxY) * 0.5f;
        float centroidShift = (float)Math.hypot(cxC - cxA, cyC - cyA);
        if(centroidShift > Math.max(2f, r * 0.25f)){
            return true;
        }
        float edgeShift = Math.max(
            Math.max(Math.abs(c.minX - a.minX), Math.abs(c.maxX - a.maxX)),
            Math.max(Math.abs(c.minY - a.minY), Math.abs(c.maxY - a.maxY))
        );
        return edgeShift > Math.max(3f, r * 0.30f);
    }

    private static boolean isHollowRing(int totalRegionDraws, MidStats mid){
        if(totalRegionDraws > 0) return false;
        if(mid.anyQuadCoversOrigin) return false;
        if(mid.quadCount < 4) return false;

        float midMaxR = (float)Math.sqrt(mid.maxR2);
        if(midMaxR <= 2.5f) return false;

        float minQuadCenterDist = (float)Math.sqrt(mid.minQuadCenterDist2);
        if(minQuadCenterDist < midMaxR * 0.65f) return false;

        return mid.minX < -0.5f * midMaxR
            && mid.maxX > 0.5f * midMaxR
            && mid.minY < -0.5f * midMaxR
            && mid.maxY > 0.5f * midMaxR;
    }

    private static final class MidStats{
        int quadCount;
        boolean anyQuadCoversOrigin;
        float minQuadCenterDist2;
        float maxR2;
        float minX, maxX, minY, maxY;

        void reset(){
            quadCount = 0;
            anyQuadCoversOrigin = false;
            minQuadCenterDist2 = Float.POSITIVE_INFINITY;
            maxR2 = 0f;
            minX = minY = Float.POSITIVE_INFINITY;
            maxX = maxY = Float.NEGATIVE_INFINITY;
        }
    }

    private record ProbeResult(
        int vertexCount,
        int regionDrawCount,
        float maxR,
        float minX,
        float maxX,
        float minY,
        float maxY
    ){}

    private static final class StampWorkspace{
        final Stamp[] stamps = new Stamp[STAMP_COUNT];
        final Stamp[] activeStamps = new Stamp[STAMP_COUNT];
        final CompositeCanvas canvas = new CompositeCanvas();

        StampWorkspace(){
            for(int i = 0; i < STAMP_COUNT; i++){
                stamps[i] = new Stamp();
            }
        }
    }

    private static final class CompositeCanvas{
        final float[] trans = new float[STAMP_CELLS];
        final float[] addBright = new float[STAMP_CELLS];

        void reset(){
            java.util.Arrays.fill(trans, 1f);
            java.util.Arrays.fill(addBright, 0f);
        }

        float composite(Stamp s, int ox, int oy, boolean wrap){
            if(s.totalInk <= 0.001f || s.maxX < s.minX) return -1f;

            float visWeight = 0f, totWeight = 0f;
            for(int sy = s.minY; sy <= s.maxY; sy++){
                int dy = sy + oy;
                if(wrap){
                    dy &= STAMP_MASK;
                }else if(dy < 0 || dy >= STAMP_SIZE){
                    continue;
                }
                int sRow = sy * STAMP_SIZE;
                int dRow = dy * STAMP_SIZE;
                for(int sx = s.minX; sx <= s.maxX; sx++){
                    int sIdx = sRow + sx;
                    float a = s.alpha[sIdx];
                    float b = s.addBright[sIdx];
                    float w = Math.min(1f, a + b);
                    if(w <= 0.001f) continue;

                    int dx = sx + ox;
                    if(wrap){
                        dx &= STAMP_MASK;
                    }else if(dx < 0 || dx >= STAMP_SIZE){
                        continue;
                    }
                    int dIdx = dRow + dx;
                    float vBefore = trans[dIdx] * Mathf.clamp(1f - addBright[dIdx], 0f, 1f);
                    visWeight += w * vBefore;
                    totWeight += w;

                    trans[dIdx] *= (1f - a);
                    addBright[dIdx] += b;
                }
            }
            return totWeight > 0.001f ? (visWeight / totWeight) : -1f;
        }

        float obscuredAreaFraction(){
            int obscured = 0;
            for(int i = 0; i < STAMP_CELLS; i++){
                float v = trans[i] * Mathf.clamp(1f - addBright[i], 0f, 1f);
                if(v <= PIXEL_OBSCURED_VISIBILITY){
                    obscured++;
                }
            }
            return obscured / (float)STAMP_CELLS;
        }
    }

    private static final class Stamp{
        final float[] trans = new float[STAMP_CELLS];
        final float[] alpha = new float[STAMP_CELLS];
        final float[] addBright = new float[STAMP_CELLS];
        int minX, maxX, minY, maxY;
        float totalInk;
        float halfExtent;
        float cellStep;

        void reset(float halfExtent){
            this.halfExtent = Math.max(0.5f, halfExtent);
            this.cellStep = (2f * this.halfExtent) / STAMP_SIZE;
            java.util.Arrays.fill(trans, 1f);
            java.util.Arrays.fill(addBright, 0f);
            minX = STAMP_SIZE;
            minY = STAMP_SIZE;
            maxX = -1;
            maxY = -1;
            totalInk = 0f;
        }

        void finalizeStamp(){
            if(maxX < minX || maxY < minY){
                totalInk = 0f;
                return;
            }
            float sum = 0f;
            for(int y = minY; y <= maxY; y++){
                int row = y * STAMP_SIZE;
                for(int x = minX; x <= maxX; x++){
                    int idx = row + x;
                    float a = 1f - trans[idx];
                    alpha[idx] = a;
                    sum += Math.min(1f, a + addBright[idx]);
                }
            }
            totalInk = sum;
        }

        void rasterizeQuad(
            float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3,
            float qMinX, float qMaxX, float qMinY, float qMaxY,
            float quadAlpha, boolean additive
        ){
            if(qMaxX < -halfExtent || qMinX > halfExtent || qMaxY < -halfExtent || qMinY > halfExtent) return;

            float area = 0.5f * (
                Math.abs((x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0))
                + Math.abs((x2 - x0) * (y3 - y0) - (x3 - x0) * (y2 - y0))
            );
            float maxL2 = Math.max(
                Math.max(dist2(x0, y0, x1, y1), dist2(x1, y1, x2, y2)),
                Math.max(dist2(x2, y2, x3, y3), dist2(x3, y3, x0, y0))
            );
            maxL2 = Math.max(maxL2, Math.max(dist2(x0, y0, x2, y2), dist2(x1, y1, x3, y3)));
            float maxL = (float)Math.sqrt(maxL2);
            float thick = maxL > 1e-4f ? area / maxL : 0f;
            boolean thin = thick < cellStep;
            float pad = thin ? 0.5f * cellStep : 0f;
            float pad2 = pad * pad;
            float effAlpha = thin ? quadAlpha * Mathf.clamp(thick / cellStep, 0.05f, 1f) : quadAlpha;
            if(effAlpha <= 0.002f) return;

            int ix0 = Math.max(0, Mathf.floor(((qMinX - pad) + halfExtent) / cellStep));
            int ix1 = Math.min(STAMP_SIZE - 1, Mathf.floor(((qMaxX + pad) + halfExtent) / cellStep));
            int iy0 = Math.max(0, Mathf.floor(((qMinY - pad) + halfExtent) / cellStep));
            int iy1 = Math.min(STAMP_SIZE - 1, Mathf.floor(((qMaxY + pad) + halfExtent) / cellStep));

            for(int iy = iy0; iy <= iy1; iy++){
                float py = -halfExtent + (iy + 0.5f) * cellStep;
                int row = iy * STAMP_SIZE;
                for(int ix = ix0; ix <= ix1; ix++){
                    float px = -halfExtent + (ix + 0.5f) * cellStep;
                    boolean hit = pointInTri(px, py, x0, y0, x1, y1, x2, y2)
                        || pointInTri(px, py, x0, y0, x2, y2, x3, y3)
                        || (thin && distToQuadEdges2(px, py, x0, y0, x1, y1, x2, y2, x3, y3) <= pad2);
                    if(hit){
                        int idx = row + ix;
                        if(additive){
                            addBright[idx] += effAlpha;
                        }else{
                            trans[idx] *= (1f - effAlpha);
                        }
                        if(ix < minX) minX = ix;
                        if(ix > maxX) maxX = ix;
                        if(iy < minY) minY = iy;
                        if(iy > maxY) maxY = iy;
                    }
                }
            }
        }

        void rasterizeEllipse(
            float cx, float cy, float width, float height, float cos, float sin,
            float qMinX, float qMaxX, float qMinY, float qMaxY,
            float quadAlpha, boolean additive
        ){
            if(qMaxX < -halfExtent || qMinX > halfExtent || qMaxY < -halfExtent || qMinY > halfExtent) return;

            float aw = Math.abs(width), ah = Math.abs(height);
            float hx = Math.max(0.5f * aw, 0.5f * cellStep);
            float hy = Math.max(0.5f * ah, 0.5f * cellStep);
            float invHx2 = 1f / (hx * hx), invHy2 = 1f / (hy * hy);
            float sub = Mathf.clamp(aw / cellStep, 0.05f, 1f) * Mathf.clamp(ah / cellStep, 0.05f, 1f);
            float effAlpha = Mathf.clamp(quadAlpha * 0.75f * sub, 0f, 1f);
            if(effAlpha <= 0.002f) return;

            float pad = 0.5f * cellStep;
            int ix0 = Math.max(0, Mathf.floor(((qMinX - pad) + halfExtent) / cellStep));
            int ix1 = Math.min(STAMP_SIZE - 1, Mathf.floor(((qMaxX + pad) + halfExtent) / cellStep));
            int iy0 = Math.max(0, Mathf.floor(((qMinY - pad) + halfExtent) / cellStep));
            int iy1 = Math.min(STAMP_SIZE - 1, Mathf.floor(((qMaxY + pad) + halfExtent) / cellStep));

            for(int iy = iy0; iy <= iy1; iy++){
                float py = -halfExtent + (iy + 0.5f) * cellStep;
                float dy = py - cy;
                int row = iy * STAMP_SIZE;
                for(int ix = ix0; ix <= ix1; ix++){
                    float px = -halfExtent + (ix + 0.5f) * cellStep;
                    float dx = px - cx;
                    float lx = cos * dx + sin * dy;
                    float ly = -sin * dx + cos * dy;
                    if(lx * lx * invHx2 + ly * ly * invHy2 <= 1f){
                        int idx = row + ix;
                        if(additive){
                            addBright[idx] += effAlpha;
                        }else{
                            trans[idx] *= (1f - effAlpha);
                        }
                        if(ix < minX) minX = ix;
                        if(ix > maxX) maxX = ix;
                        if(iy < minY) minY = iy;
                        if(iy > maxY) maxY = iy;
                    }
                }
            }
        }

        private static float dist2(float ax, float ay, float bx, float by){
            float dx = bx - ax, dy = by - ay;
            return dx * dx + dy * dy;
        }

        private static boolean pointInTri(float px, float py, float ax, float ay, float bx, float by, float cx, float cy){
            float triArea2 = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
            if(Math.abs(triArea2) <= 1e-6f) return false;
            float c1 = (bx - ax) * (py - ay) - (by - ay) * (px - ax);
            float c2 = (cx - bx) * (py - by) - (cy - by) * (px - bx);
            float c3 = (ax - cx) * (py - cy) - (ay - cy) * (px - cx);
            return (c1 >= -1e-5f && c2 >= -1e-5f && c3 >= -1e-5f)
                || (c1 <= 1e-5f && c2 <= 1e-5f && c3 <= 1e-5f);
        }

        private static float distToSeg2(float px, float py, float ax, float ay, float bx, float by){
            float vx = bx - ax, vy = by - ay;
            float len2 = vx * vx + vy * vy;
            if(len2 <= 1e-8f) return dist2(px, py, ax, ay);
            float t = Mathf.clamp(((px - ax) * vx + (py - ay) * vy) / len2, 0f, 1f);
            float cx = ax + t * vx, cy = ay + t * vy;
            return dist2(px, py, cx, cy);
        }

        private static float distToQuadEdges2(float px, float py, float x0, float y0, float x1, float y1, float x2, float y2, float x3, float y3){
            float d = Math.min(distToSeg2(px, py, x0, y0, x1, y1), distToSeg2(px, py, x1, y1, x2, y2));
            d = Math.min(d, distToSeg2(px, py, x2, y2, x3, y3));
            return Math.min(d, distToSeg2(px, py, x3, y3, x0, y0));
        }
    }

    private static final class ProbeBoundsBatch extends Batch{
        private int vertexCount;
        private int regionDrawCount;
        private float maxR2;
        private float minX, maxX, minY, maxY;
        private @Nullable MidStats activeMid;
        private @Nullable Stamp activeStamp;
        private Blending activeBlending = Blending.normal;

        void reset(@Nullable MidStats mid){
            vertexCount = 0;
            regionDrawCount = 0;
            maxR2 = 0f;
            minX = minY = Float.POSITIVE_INFINITY;
            maxX = maxY = Float.NEGATIVE_INFINITY;
            activeMid = mid;
            activeBlending = Blending.normal;
        }

        void setActiveMidStats(@Nullable MidStats mid){
            activeMid = mid;
        }

        void setActiveStamp(@Nullable Stamp stamp){
            activeStamp = stamp;
        }

        ProbeResult snapshot(){
            if(vertexCount == 0){
                return new ProbeResult(0, regionDrawCount, 0f, 0f, 0f, 0f, 0f);
            }
            return new ProbeResult(vertexCount, regionDrawCount, (float)Math.sqrt(maxR2), minX, maxX, minY, maxY);
        }

        private static boolean validCoord(float x, float y){
            return Float.isFinite(x) && Float.isFinite(y)
                && Math.abs(x) <= MAX_VALID_COORD && Math.abs(y) <= MAX_VALID_COORD;
        }

        private void recordPoint(float px, float py){
            if(px < minX) minX = px;
            if(px > maxX) maxX = px;
            if(py < minY) minY = py;
            if(py > maxY) maxY = py;
            float r2 = px * px + py * py;
            if(r2 > maxR2) maxR2 = r2;
        }

        @Override
        protected void draw(Texture texture, float[] spriteVertices, int offset, int count){
            if(spriteVertices == null || count <= 0) return;
            int start = Math.max(0, offset);
            int end = Math.min(spriteVertices.length, start + count);
            int stride = SpriteBatch.VERTEX_SIZE;
            int quadStride = stride * 4;

            int i = start;
            for(; i + quadStride <= end; i += quadStride){
                float x0 = spriteVertices[i], y0 = spriteVertices[i + 1];
                float x1 = spriteVertices[i + stride], y1 = spriteVertices[i + stride + 1];
                float x2 = spriteVertices[i + stride * 2], y2 = spriteVertices[i + stride * 2 + 1];
                float x3 = spriteVertices[i + stride * 3], y3 = spriteVertices[i + stride * 3 + 1];

                if(!validCoord(x0, y0) || !validCoord(x1, y1) || !validCoord(x2, y2) || !validCoord(x3, y3)){
                    continue;
                }

                float qMinX = Math.min(Math.min(x0, x1), Math.min(x2, x3));
                float qMaxX = Math.max(Math.max(x0, x1), Math.max(x2, x3));
                float qMinY = Math.min(Math.min(y0, y1), Math.min(y2, y3));
                float qMaxY = Math.max(Math.max(y0, y1), Math.max(y2, y3));
                if(qMaxX - qMinX <= 1e-4f && qMaxY - qMinY <= 1e-4f){
                    continue;
                }

                vertexCount += 4;
                if(activeStamp != null){
                    float a0 = ((Float.floatToRawIntBits(spriteVertices[i + 2]) >>> 24) & 0xFF) / 254f;
                    float a1 = ((Float.floatToRawIntBits(spriteVertices[i + stride + 2]) >>> 24) & 0xFF) / 254f;
                    float a2 = ((Float.floatToRawIntBits(spriteVertices[i + stride * 2 + 2]) >>> 24) & 0xFF) / 254f;
                    float a3 = ((Float.floatToRawIntBits(spriteVertices[i + stride * 3 + 2]) >>> 24) & 0xFF) / 254f;
                    float alpha = Mathf.clamp((a0 + a1 + a2 + a3) * 0.25f, 0f, 1f);
                    if(alpha > 0.004f){
                        activeStamp.rasterizeQuad(
                            x0, y0, x1, y1, x2, y2, x3, y3,
                            qMinX, qMaxX, qMinY, qMaxY,
                            alpha, activeBlending == Blending.additive
                        );
                    }
                    continue;
                }
                recordPoint(x0, y0);
                recordPoint(x1, y1);
                recordPoint(x2, y2);
                recordPoint(x3, y3);

                if(activeMid != null){
                    activeMid.quadCount++;
                    if(qMinX < activeMid.minX) activeMid.minX = qMinX;
                    if(qMaxX > activeMid.maxX) activeMid.maxX = qMaxX;
                    if(qMinY < activeMid.minY) activeMid.minY = qMinY;
                    if(qMaxY > activeMid.maxY) activeMid.maxY = qMaxY;

                    float qr2 = Math.max(
                        Math.max(x0 * x0 + y0 * y0, x1 * x1 + y1 * y1),
                        Math.max(x2 * x2 + y2 * y2, x3 * x3 + y3 * y3)
                    );
                    if(qr2 > activeMid.maxR2) activeMid.maxR2 = qr2;

                    if(qMinX <= 0f && qMaxX >= 0f && qMinY <= 0f && qMaxY >= 0f){
                        activeMid.anyQuadCoversOrigin = true;
                    }
                    float qcx = (x0 + x1 + x2 + x3) * 0.25f;
                    float qcy = (y0 + y1 + y2 + y3) * 0.25f;
                    float d2 = qcx * qcx + qcy * qcy;
                    if(d2 < activeMid.minQuadCenterDist2) activeMid.minQuadCenterDist2 = d2;
                }
            }

            for(; i + 1 < end; i += stride){
                float px = spriteVertices[i], py = spriteVertices[i + 1];
                if(validCoord(px, py)){
                    vertexCount++;
                    recordPoint(px, py);
                }
            }
        }

        @Override
        protected void draw(TextureRegion region, float x, float y, float originX, float originY, float width, float height, float rotation){
            if(!Float.isFinite(width) || !Float.isFinite(height) || Math.abs(width) <= 1e-4f || Math.abs(height) <= 1e-4f){
                return;
            }
            float worldOriginX = x + originX;
            float worldOriginY = y + originY;
            float fx = -originX;
            float fy = -originY;
            float fx2 = width - originX;
            float fy2 = height - originY;
            float cos = Mathf.cosDeg(rotation);
            float sin = Mathf.sinDeg(rotation);

            float x1 = cos * fx - sin * fy + worldOriginX;
            float y1 = sin * fx + cos * fy + worldOriginY;
            float x2 = cos * fx - sin * fy2 + worldOriginX;
            float y2 = sin * fx + cos * fy2 + worldOriginY;
            float x3 = cos * fx2 - sin * fy2 + worldOriginX;
            float y3 = sin * fx2 + cos * fy2 + worldOriginY;
            float x4 = x1 + (x3 - x2);
            float y4 = y3 - (y2 - y1);

            if(!validCoord(x1, y1) || !validCoord(x2, y2) || !validCoord(x3, y3) || !validCoord(x4, y4)){
                return;
            }

            regionDrawCount++;
            vertexCount += 4;

            float qMinX = Math.min(Math.min(x1, x2), Math.min(x3, x4));
            float qMaxX = Math.max(Math.max(x1, x2), Math.max(x3, x4));
            float qMinY = Math.min(Math.min(y1, y2), Math.min(y3, y4));
            float qMaxY = Math.max(Math.max(y1, y2), Math.max(y3, y4));

            float cx = 0.5f * (x1 + x3);
            float cy = 0.5f * (y1 + y3);
            if(activeStamp != null){
                float alpha = Mathf.clamp(Draw.getColor().a, 0f, 1f);
                if(alpha > 0.004f){
                    activeStamp.rasterizeEllipse(
                        cx, cy, width, height, cos, sin,
                        qMinX, qMaxX, qMinY, qMaxY,
                        alpha, activeBlending == Blending.additive
                    );
                }
                return;
            }

            if(qMinX < minX) minX = qMinX; if(qMaxX > maxX) maxX = qMaxX;
            if(qMinY < minY) minY = qMinY; if(qMaxY > maxY) maxY = qMaxY;

            float r = (float)Math.hypot(cx, cy) + 0.5f * Math.max(Math.abs(width), Math.abs(height));
            float r2 = r * r;
            if(r2 > maxR2) maxR2 = r2;
        }

        @Override
        protected void draw(Runnable request){
            // No-op during dry probing
        }

        @Override
        protected void flush(){
        }

        @Override
        protected void setShader(Shader shader, boolean apply){
        }

        @Override
        protected void setBlending(Blending blending){
            this.activeBlending = blending == null ? Blending.normal : blending;
        }

        @Override
        protected void setupMatrices(){
        }

        @Override
        protected void switchTexture(Texture texture){
        }
    }

    private static final class StubTexture extends Texture{
        @Override
        public boolean isDisposed(){
            return false;
        }

        @Override
        public void dispose(){
        }
    }

    private static final class StubAtlas extends TextureAtlas{
        private final AtlasRegion white;

        StubAtlas(AtlasRegion white){
            this.white = white;
        }

        @Override
        public AtlasRegion white(){
            return white;
        }

        @Override
        public AtlasRegion find(String name){
            return white;
        }

        @Override
        public TextureRegion find(String name, String def){
            return white;
        }

        @Override
        public TextureRegion find(String name, TextureRegion def){
            return white;
        }

        @Override
        public boolean has(String s){
            return true;
        }
    }
}
