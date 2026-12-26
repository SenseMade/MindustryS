package mindustry.entities;

import arc.*;
import arc.files.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.content.*;
import mindustry.entities.Effect.*;
import mindustry.entities.EffectProbeStore.*;
import mindustry.entities.effect.*;
import mindustry.graphics.*;

import java.io.*;
import java.util.*;

/**
 * Probes registered {@link Effect} instances (with zero GL calls) to classify each effect's
 * spatial footprint and visual saturation caps at a shared {@code 64x64} raster resolution.
 * <p>
 * At runtime startup, loads the bundled high-precision vanilla pre-bake merged with the
 * cumulative user cache ({@link EffectProbeStore}) in a few milliseconds, then runs any
 * brand-new mod effects and progressive rolling refinement in small main-thread frame slices
 * between frames so startup never freezes.
 */
public final class EffectSizeProber{
    private static final float[] PROBE_PROGRESS = {0.03f, 0.15f, 0.35f, 0.50f, 0.75f, 0.95f};
    private static final float[] BAKE_PROGRESS = {0.02f, 0.08f, 0.16f, 0.25f, 0.35f, 0.44f, 0.50f, 0.58f, 0.68f, 0.78f, 0.88f, 0.96f};
    private static final int SYNC_GEOM_SEEDS = 10;
    private static final int SYNC_VIEW_TRIALS = 2;
    private static final int INITIAL_NEW_GEOM_SEEDS = 6;
    private static final int REFINE_GEOM_SEEDS_STEP = 2;
    private static final int MID_STEP_INDEX = 3; // fin == 0.50f in PROBE_PROGRESS
    private static final int BAKE_MID_STEP_INDEX = 6; // fin == 0.50f in BAKE_PROGRESS
    private static final float MAX_VALID_COORD = 4000f;

    public static final int STAMP_SIZE = EffectProbeStore.STAMP_SIZE; // 64
    private static final int STAMP_MASK = STAMP_SIZE - 1;
    private static final int STAMP_CELLS = STAMP_SIZE * STAMP_SIZE;
    private static final float[] STAMP_FINS = {0.05f, 0.20f, 0.36f, 0.52f, 0.68f, 0.85f};
    private static final int STAMPS_PER_TRIAL = STAMP_FINS.length; // 6
    private static final int MAX_SIMULATED_INSTANCES = EffectProbeStore.MAX_SIMULATED_INSTANCES;
    private static final float R2_A1 = 0.75487767f;
    private static final float R2_A2 = 0.56984029f;
    private static final float PIXEL_OBSCURED_VISIBILITY = 0.40f;

    // Physical point-jitter scaled proportionally with STAMP_SIZE (same +-1/32 of 2R as +-1 at 32x32)
    private static final int JITTER_SCALE = STAMP_SIZE / 32;
    private static final int[] POINT_JITTER_X = {0, 1, -1, 0, 0, 1, -1, 1, -1, 0, 1, -1};
    private static final int[] POINT_JITTER_Y = {0, 0, 1, -1, 1, -1, 0, 1, -1, 0, -1, 1};

    // Post-launch two-tier progressive refinement budgets (ms total per launch)
    public static final double CATCHUP_BUDGET_MS = 80.0;
    public static final double STEADY_BUDGET_MS = 15.0;
    public static final float DEFAULT_SLICE_BUDGET_MS = 4.5f;

    private static final long STATUS_HOLD_MS = 250L;
    private static final long STATUS_FADE_MS = 600L;

    private static volatile boolean probing = false;

    // Active post-launch frame-sliced session state (main thread only)
    private static @Nullable SessionState session;

    private EffectSizeProber(){
    }

    public static boolean isProbing(){
        return probing;
    }

    public static boolean hasPendingSessionWork(){
        return session != null && session.active;
    }

    public static boolean isPreparingNewEffects(){
        return session != null && session.newTotal > 0 && session.newDone < session.newTotal;
    }

    public static int preparingNewEffectsPercent(){
        SessionState s = session;
        if(s == null || s.newTotal <= 0) return 100;
        if(s.newDone >= s.newTotal) return 100;
        return Mathf.clamp((s.newDone * 100) / s.newTotal, 0, 99);
    }

    /**
     * Plain-text status shown directly under the Main Menu version line while preparing
     * brand-new (0-sample) mod effects, then smoothly fading out at 100%.
     * Returns {@code null} when silent (including during normal rolling refinement).
     */
    public static @Nullable String menuStatusText(){
        SessionState s = session;
        if(s == null || s.newTotal <= 0) return null;
        if(s.newDone < s.newTotal){
            int pct = preparingNewEffectsPercent();
            return Core.bundle != null && Core.bundle.has("effectdedup.preparing")
                ? Core.bundle.format("effectdedup.preparing", pct)
                : ("Preparing effect dedup... " + pct + "%");
        }
        long elapsed = Time.millis() - s.newFinishedMs;
        if(elapsed > STATUS_HOLD_MS + STATUS_FADE_MS) return null;
        return Core.bundle != null && Core.bundle.has("effectdedup.ready")
            ? Core.bundle.get("effectdedup.ready")
            : "Effect dedup ready";
    }

    public static float menuStatusAlpha(){
        SessionState s = session;
        if(s == null || s.newTotal <= 0) return 0f;
        if(s.newDone < s.newTotal) return 1f;
        long elapsed = Time.millis() - s.newFinishedMs;
        if(elapsed <= STATUS_HOLD_MS) return 1f;
        if(elapsed >= STATUS_HOLD_MS + STATUS_FADE_MS) return 0f;
        return 1f - (float)(elapsed - STATUS_HOLD_MS) / STATUS_FADE_MS;
    }

    /**
     * Fast startup hook called from {@link mindustry.ClientLauncher} right after mods finish loading.
     * Loads the bundled pre-bake merged with the cumulative disk file (~2-4 ms), applies all cached
     * effects immediately, and queues any 0-sample effects + progressive rolling refinement to run
     * in small frame slices after the title screen opens.
     */
    public static void beginStartupSession(){
        Fi bakedAsset = Core.files != null ? Core.files.internal(EffectProbeStore.BAKED_ASSET_PATH) : null;
        Fi diskFile = Core.settings != null && Core.settings.getDataDirectory() != null
            ? Core.settings.getDataDirectory().child(EffectProbeStore.CACHE_FILE_NAME)
            : null;
        beginStartupSession(bakedAsset, diskFile, Effect.all);
    }

    public static void beginStartupSession(@Nullable Fi bakedAsset, @Nullable Fi diskFile, Seq<Effect> effects){
        long t0 = System.nanoTime();
        boolean diskExisted = diskFile != null && diskFile.exists();
        EffectProbeStore store = EffectProbeStore.loadMerged(bakedAsset, diskFile);
        String[] keys = EffectProbeStore.computeKeys(effects);

        LinkedHashMap<String, ProbeTarget> newMap = new LinkedHashMap<>();
        LinkedHashMap<String, ProbeTarget> refineMap = new LinkedHashMap<>();
        int cachedApplied = 0;

        for(int i = 0; i < effects.size; i++){
            Effect fx = effects.get(i);
            String key = keys[i];
            if(fx == null || key == null) continue;

            Entry existing = store.entries.get(key);
            if(existing != null && existing.kind() != DedupSizeKind.UNPROBED && (!existing.needsViewability() || existing.areaTrials > 0)){
                existing.applyTo(fx);
                cachedApplied++;
                if(existing.needsViewability()){
                    ProbeTarget target = refineMap.get(key);
                    if(target == null){
                        target = new ProbeTarget(key, existing);
                        refineMap.put(key, target);
                    }
                    target.effects.add(fx);
                }
            }else{
                ProbeTarget target = newMap.get(key);
                if(target == null){
                    target = new ProbeTarget(key, existing);
                    newMap.put(key, target);
                }
                target.effects.add(fx);
            }
        }

        SessionState st = new SessionState(store, diskFile, !diskExisted && !store.entries.isEmpty());
        for(ProbeTarget t : newMap.values()){
            st.newTargets.add(t);
        }
        st.newTotal = st.newTargets.size;

        boolean hasUnderCeiling = st.newTotal > 0;
        for(ProbeTarget t : refineMap.values()){
            st.refineHeap.add(t);
            if(t.entry != null && t.entry.areaTrials < EffectProbeStore.ROLLING_CEILING){
                hasUnderCeiling = true;
            }
        }

        st.phase2BudgetMs = hasUnderCeiling ? CATCHUP_BUDGET_MS : STEADY_BUDGET_MS;
        st.active = st.newTotal > 0 || !st.refineHeap.isEmpty() || st.dirty;
        session = st;

        double loadMs = (System.nanoTime() - t0) / 1_000_000.0;
        Log.info("[EffectSizeProber] Loaded @ cached effects in @ms (new=@, refinePool=@, budget=@ms)",
            cachedApplied, Strings.fixed((float)loadMs, 1), st.newTotal, st.refineHeap.size(),
            Strings.fixed((float)st.phase2BudgetMs, 0));
    }

    /**
     * Executes up to {@code maxFrameMs} of post-launch probing safely on the main thread between frames.
     * Phase 1 finishes all 0-sample effects first; Phase 2 refines {@code <64}-trial effects before
     * rolling-refreshing the least-recently-refreshed {@code 64}-trial effects.
     */
    public static void stepFrameSlice(float maxFrameMs){
        SessionState s = session;
        if(s == null || !s.active) return;

        long sliceStartNs = System.nanoTime();
        long sliceLimitNs = sliceStartNs + (long)(Math.max(0.5f, maxFrameMs) * 1_000_000.0);

        Batch prevBatch = Core.batch;
        TextureAtlas prevAtlas = Core.atlas;
        float prevScl = Draw.scl;
        Texture stubTexture = null;

        probing = true;
        try{
            Core.batch = s.probeBatch;
            if(Core.atlas == null){
                stubTexture = new StubTexture();
                TextureAtlas.AtlasRegion stubRegion = new TextureAtlas.AtlasRegion(stubTexture, 0, 0, 16, 16);
                stubRegion.name = "white";
                Core.atlas = new StubAtlas(stubRegion);
            }

            // Phase 1: Brand-new 0-sample effects (runs to 100% completion across frames)
            while(s.newDone < s.newTotal){
                ProbeTarget target = s.newTargets.get(s.newDone);
                Effect rep = target.effects.first();
                Entry entry = new Entry(target.key, EffectProbeStore.SOURCE_LIVE);
                classifyGeometryIntoEntry(rep, entry, INITIAL_NEW_GEOM_SEEDS, PROBE_PROGRESS, s.probeBatch, s.container, s.midStats);
                if(entry.needsViewability()){
                    runOneViewTrialIntoEntry(rep, entry, s.probeBatch, s.container, s.workspace);
                    if(entry.areaTrials == 0 && entry.needsViewability()){
                        runOneViewTrialIntoEntry(rep, entry, s.probeBatch, s.container, s.workspace);
                    }
                }
                entry.lastRefreshSeq = s.store.nextRefreshSeq++;
                s.store.entries.put(target.key, entry);
                target.entry = entry;
                target.applyAll();
                if(entry.needsViewability() && entry.areaTrials > 0){
                    s.refineHeap.add(target);
                }
                s.newDone++;
                s.dirty = true;

                if(s.newDone >= s.newTotal){
                    s.newFinishedMs = Time.millis();
                }
                if(System.nanoTime() >= sliceLimitNs){
                    return;
                }
            }

            // Phase 2: Progressive refinement (<64 first, then oldest 64-trial effects) within phase2BudgetMs
            while(!s.refineHeap.isEmpty() && s.phase2SpentMs < s.phase2BudgetMs){
                long itemStartNs = System.nanoTime();
                ProbeTarget target = s.refineHeap.poll();
                Entry entry = target.entry;
                Effect rep = target.effects.first();

                if(entry != null && rep != null){
                    if(!entry.geomStructured && entry.geomSeeds < EffectProbeStore.ROLLING_CEILING){
                        addGeometrySeedsIntoEntry(rep, entry, REFINE_GEOM_SEEDS_STEP, PROBE_PROGRESS, s.probeBatch, s.container, s.midStats);
                    }
                    if(entry.needsViewability()){
                        runOneViewTrialIntoEntry(rep, entry, s.probeBatch, s.container, s.workspace);
                    }
                    entry.lastRefreshSeq = s.store.nextRefreshSeq++;
                    target.applyAll();
                    s.refinedTrials++;
                    s.dirty = true;
                    if(entry.needsViewability()){
                        s.refineHeap.add(target);
                    }
                }

                long nowNs = System.nanoTime();
                s.phase2SpentMs += (nowNs - itemStartNs) / 1_000_000.0;
                if(nowNs >= sliceLimitNs){
                    return;
                }
            }

            // Both Phase 1 and Phase 2 finished for this launch
            s.active = false;
            if(s.dirty && s.cacheFile != null){
                s.store.saveAsync(s.cacheFile);
            }
            Log.info("[EffectSizeProber] Post-launch pass complete: new=@, refined=@ trials in @ms (cache entries=@)",
                s.newTotal, s.refinedTrials, Strings.fixed((float)s.phase2SpentMs, 1), s.store.entries.size());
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

    /** Clears any active post-launch session (for unit tests). */
    public static void clearSessionForTests(){
        session = null;
    }

    /**
     * Generates a high-precision offline pre-bake file ({@code 64x64}, {@code geomSeeds}, {@code viewTrials})
     * using real sprite region dimensions parsed from {@code sprites.aatls} (zero GL calls required).
     */
    public static EffectProbeStore bakeVanillaFromAatls(Fi aatlsFile, Fi outputFile, int geomSeeds, int viewTrials) throws IOException{
        TextureAtlas prevAtlas = Core.atlas;
        StubTexture stubTex = new StubTexture();
        try{
            if(aatlsFile != null && aatlsFile.exists()){
                Core.atlas = buildHeadlessAtlasFromAatls(aatlsFile, stubTex);
            }
            return bakeAllToFile(outputFile, geomSeeds, viewTrials);
        }finally{
            Core.atlas = prevAtlas;
            try{
                stubTex.dispose();
            }catch(Throwable ignored){
            }
        }
    }

    private static TextureAtlas buildHeadlessAtlasFromAatls(Fi aatlsFile, Texture stubTex){
        TextureAtlas.TextureAtlasData data = new TextureAtlas.TextureAtlasData(aatlsFile, aatlsFile.parent(), false);
        ObjectMap<String, TextureAtlas.AtlasRegion> byName = new ObjectMap<>(data.getRegions().size * 2);
        TextureAtlas.AtlasRegion fallback = new TextureAtlas.AtlasRegion(stubTex, 0, 0, 16, 16);
        fallback.name = "white";

        for(var reg : data.getRegions()){
            TextureAtlas.AtlasRegion ar = new TextureAtlas.AtlasRegion(stubTex, reg.left, reg.top, reg.width, reg.height);
            ar.name = reg.name;
            ar.offsetX = reg.offsetX;
            ar.offsetY = reg.offsetY;
            ar.originalWidth = reg.originalWidth;
            ar.originalHeight = reg.originalHeight;
            byName.put(reg.name, ar);
        }
        TextureAtlas.AtlasRegion whiteRegion = byName.get("white", fallback);
        TextureAtlas atlas = new TextureAtlas(){
            {
                this.white = whiteRegion;
                this.error = whiteRegion;
            }

            @Override
            public AtlasRegion white(){
                return whiteRegion;
            }

            @Override
            public AtlasRegion find(String name){
                AtlasRegion r = byName.get(name);
                return r != null ? r : whiteRegion;
            }

            @Override
            public TextureRegion find(String name, String def){
                AtlasRegion r = byName.get(name);
                if(r != null) return r;
                AtlasRegion d = byName.get(def);
                return d != null ? d : whiteRegion;
            }

            @Override
            public TextureRegion find(String name, TextureRegion def){
                AtlasRegion r = byName.get(name);
                return r != null ? r : def;
            }

            @Override
            public boolean has(String s){
                return byName.containsKey(s);
            }
        };
        return atlas;
    }

    /**
     * Generates a high-precision offline pre-bake file ({@code 64x64}, {@code geomSeeds}, {@code viewTrials})
     * for all currently registered effects in {@code Effect.all}.
     */
    public static EffectProbeStore bakeAllToFile(Fi outputFile, int geomSeeds, int viewTrials) throws IOException{
        long startNs = System.nanoTime();
        EffectProbeStore store = new EffectProbeStore();
        store.bakedVersion = EffectProbeStore.BAKED_VERSION;

        Batch prevBatch = Core.batch;
        TextureAtlas prevAtlas = Core.atlas;
        float prevScl = Draw.scl;
        Texture stubTexture = null;

        ProbeBoundsBatch probeBatch = new ProbeBoundsBatch();
        EffectContainer container = new EffectContainer();
        MidStats midStats = new MidStats();
        StampWorkspace workspace = new StampWorkspace();

        String[] keys = EffectProbeStore.computeKeys(Effect.all);

        probing = true;
        try{
            Core.batch = probeBatch;
            if(Core.atlas == null){
                stubTexture = new StubTexture();
                TextureAtlas.AtlasRegion stubRegion = new TextureAtlas.AtlasRegion(stubTexture, 0, 0, 16, 16);
                stubRegion.name = "white";
                Core.atlas = new StubAtlas(stubRegion);
            }

            for(int i = 0; i < Effect.all.size; i++){
                Effect fx = Effect.all.get(i);
                String key = keys[i];
                if(fx == null || key == null) continue;

                Entry existing = store.entries.get(key);
                if(existing != null){
                    existing.applyTo(fx);
                    continue;
                }

                Entry entry = new Entry(key, EffectProbeStore.SOURCE_BAKED);
                classifyGeometryIntoEntry(fx, entry, geomSeeds, BAKE_PROGRESS, probeBatch, container, midStats);
                if(entry.needsViewability()){
                    for(int t = 0; t < viewTrials && entry.needsViewability(); t++){
                        runOneViewTrialIntoEntry(fx, entry, probeBatch, container, workspace);
                    }
                }
                entry.lastRefreshSeq = store.nextRefreshSeq++;
                store.entries.put(key, entry);
                entry.applyTo(fx);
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

        store.saveSync(outputFile);
        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        Log.info("[EffectSizeProber] Baked @ unique entries (@ effects) at @x@ (@ seeds / @ trials) in @ms -> @",
            store.entries.size(), Effect.all.size, STAMP_SIZE, STAMP_SIZE, geomSeeds, viewTrials,
            Strings.fixed((float)elapsedMs, 1), outputFile.absolutePath());
        return store;
    }

    /** Synchronous full probe (kept for tests and explicit full re-probes). */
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

    private static void probeSingle(Effect fx, ProbeBoundsBatch batch, EffectContainer container, MidStats midStats, StampWorkspace ws){
        Entry entry = new Entry("sync", EffectProbeStore.SOURCE_LIVE);
        classifyGeometryIntoEntry(fx, entry, SYNC_GEOM_SEEDS, PROBE_PROGRESS, batch, container, midStats);
        if(entry.needsViewability()){
            for(int t = 0; t < SYNC_VIEW_TRIALS; t++){
                runOneViewTrialIntoEntry(fx, entry, batch, container, ws);
            }
        }
        entry.applyTo(fx);
    }

    private static void classifyGeometryIntoEntry(
        Effect fx,
        Entry entry,
        int geomSeeds,
        float[] progressSteps,
        ProbeBoundsBatch batch,
        EffectContainer container,
        MidStats midStats
    ){
        if(fx == Fx.none || !fx.allowDeduplicate || fx.dedupGroup == DedupGroup.NONE || fx.layer >= Layer.overlayUI){
            entry.setStructuredGeometry(DedupSizeKind.FALLBACK, false, 0f, 0f, 0f);
            return;
        }

        if(fx instanceof MultiEffect || fx instanceof WrapEffect || fx instanceof RadialEffect
            || fx instanceof SoundEffect || fx instanceof NoiseEffect){
            entry.setStructuredGeometry(DedupSizeKind.FALLBACK, false, 0f, 0f, 0f);
            return;
        }

        if(fx instanceof WaveEffect w){
            fx.ensureInitialized();
            if(Math.abs(w.offsetX) < 1f && Math.abs(w.offsetY) < 1f){
                float r = Math.max(0f, Math.max(w.sizeFrom, w.sizeTo) + Math.max(w.strokeFrom, w.strokeTo) * 0.5f);
                entry.setStructuredGeometry(DedupSizeKind.ROUND_FIXED, true, r, 0f, 0f);
            }else{
                float r = Math.max(0f, (float)Math.hypot(w.offsetX, w.offsetY) + Math.max(w.sizeFrom, w.sizeTo));
                entry.setStructuredGeometry(DedupSizeKind.DIRECTIONAL, false, r, 0f, 0f);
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
            float r = Math.max(0f, p.baseLength + p.length + maxParticle);
            entry.setStructuredGeometry(directional ? DedupSizeKind.DIRECTIONAL : DedupSizeKind.ROUND_FIXED, false, r, 0f, 0f);
            return;
        }

        if(fx instanceof ExplosionEffect ex){
            fx.ensureInitialized();
            float rWave = ex.waveRadBase + ex.waveRad + ex.waveStroke * 0.5f;
            float rSmoke = ex.smokeSize > 0f ? (2f + ex.smokeRad + ex.smokeSize + ex.smokeSizeBase) : 0f;
            float rSpark = 1f + ex.sparkRad + 1f + ex.sparkLen;
            float r = Math.max(rWave, Math.max(rSmoke, rSpark));
            entry.setStructuredGeometry(DedupSizeKind.ROUND_FIXED, false, r, 0f, 0f);
            return;
        }

        if(fx instanceof TriangleEffect tr){
            fx.ensureInitialized();
            float maxOffset = Math.max((float)Math.hypot(tr.startX, tr.startY), (float)Math.hypot(tr.endX, tr.endY));
            float maxShape = Math.max(Math.max(Math.abs(tr.widthFrom), Math.abs(tr.widthTo)),
                Math.max(Math.abs(tr.heightFrom), Math.abs(tr.heightTo)));
            float r = Math.max(0f, maxOffset + maxShape);
            entry.setStructuredGeometry(DedupSizeKind.DIRECTIONAL, false, r, 0f, 0f);
            return;
        }

        addGeometrySeedsIntoEntry(fx, entry, geomSeeds, progressSteps, batch, container, midStats);
    }

    private static void addGeometrySeedsIntoEntry(
        Effect fx,
        Entry entry,
        int addedSeeds,
        float[] progressSteps,
        ProbeBoundsBatch batch,
        EffectContainer container,
        MidStats midStats
    ){
        if(addedSeeds <= 0) return;
        float savedScl = Draw.scl;
        try{
            fx.ensureInitialized();
            float defaultLife = Math.max(1f, fx.lifetime);
            int seedStart = entry.geomSeeds + 1;
            int seedEnd = entry.geomSeeds + addedSeeds;
            boolean captureMid1 = !entry.midCaptured1;
            boolean captureMid5 = !entry.midCaptured5;

            ProbeResult resA = runDryProbeRange(fx, batch, container, 1f, defaultLife, seedStart, seedEnd, progressSteps, captureMid1 ? midStats : null);
            boolean hollow1 = captureMid1 && isHollowRing(resA.regionDrawCount, midStats);

            MidStats midStatsB = captureMid5 ? new MidStats() : null;
            ProbeResult resB = runDryProbeRange(fx, batch, container, 5f, defaultLife, seedStart, seedEnd, progressSteps, midStatsB);
            boolean hollow5 = captureMid5 && isHollowRing(resB.regionDrawCount, midStatsB);

            boolean likelyDynamic = (Math.max(entry.maxR1, resA.maxR) < 0.25f && Math.max(entry.maxR5, resB.maxR) > 0.5f)
                || (Math.max(entry.maxR5, resB.maxR) - Math.max(entry.maxR1, resA.maxR)
                    > Math.max(1.0f, Math.max(entry.maxR1, resA.maxR) * 0.02f));

            ProbeResult resC = likelyDynamic
                ? new ProbeResult(0, 0, 0f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)
                : runDryProbeRange(fx, batch, container, 90f, defaultLife, seedStart, seedEnd, progressSteps, null);

            entry.mergeGeometryBatch(
                addedSeeds,
                resA.vertexCount, resA.regionDrawCount, resA.maxR, resA.minX, resA.maxX, resA.minY, resA.maxY, captureMid1, hollow1,
                resB.vertexCount, resB.regionDrawCount, resB.maxR, captureMid5, hollow5,
                resC.vertexCount, resC.maxR, resC.minX, resC.maxX, resC.minY, resC.maxY
            );
        }catch(Throwable t){
            Log.debug("[EffectSizeProber] Geometry probe fallback for @: @", Effect.debugName(fx), t);
            if(entry.geomSeeds == 0){
                entry.setStructuredGeometry(DedupSizeKind.FALLBACK, false, 0f, 0f, 0f);
            }
        }finally{
            try{
                Draw.reset();
            }catch(Throwable ignored){
            }
            Draw.scl = savedScl;
        }
    }

    /**
     * Runs exactly 1 fresh 64x64 viewability trial (6 fresh stamps -> Phase 2A area saturation
     * + Phase 2B point stacking) using non-repeating deterministic seeds derived from {@code entry.seedCursor},
     * then merges the result into {@code entry}.
     */
    private static void runOneViewTrialIntoEntry(
        Effect fx,
        Entry entry,
        ProbeBoundsBatch batch,
        EffectContainer container,
        StampWorkspace ws
    ){
        float probeR = entry.expectedViewProbeR();
        if(probeR <= 0.5f) return;
        float rot = entry.expectedViewProbeRot();

        float savedScl = Draw.scl;
        float defaultLife = Math.max(1f, fx.lifetime);
        int trialIdx = entry.seedCursor;
        int activeCount = 0;
        float inkSum = 0f;

        try{
            batch.reset(null);
            batch.setActiveStamp(null);
            int baseSeed = 1 + trialIdx * STAMPS_PER_TRIAL;
            float seed0Life = sampleEffectiveLifetime(fx, batch, container, baseSeed, rot, defaultLife);
            boolean perSeedLife = Math.abs(seed0Life - fx.lifetime) > 0.01f;

            for(int i = 0; i < STAMPS_PER_TRIAL; i++){
                int seed = baseSeed + i;
                float fin = STAMP_FINS[(i + trialIdx) % STAMPS_PER_TRIAL];
                float effLife = (i == 0)
                    ? seed0Life
                    : (perSeedLife ? sampleEffectiveLifetime(fx, batch, container, seed, rot, defaultLife) : seed0Life);
                Stamp stamp = ws.stamps[i];
                stamp.reset(probeR);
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
            entry.seedCursor++;
            if(entry.areaTrials == 0){
                entry.viewEmpty = true;
            }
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
            entry.seedCursor++;
            if(entry.areaTrials == 0 && entry.seedCursor >= 2){
                entry.viewEmpty = true;
            }
            return;
        }

        float trialCoverage = Mathf.clamp(inkSum / (STAMPS_PER_TRIAL * STAMP_CELLS), 0f, 1f);
        CompositeCanvas canvas = ws.canvas;

        // Deterministic permutation of the 6 stamps for this trial index
        int stride = ((trialIdx & 1) == 0) ? 1 : 5;
        int start = (trialIdx * 3) % STAMPS_PER_TRIAL;

        // Phase 2A: Distributed toroidal 2R x 2R saturation test
        float[] trialObscured = ws.trialObscured;
        canvas.reset();
        for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
            int sIdx = (start + (k - 1) * stride) % STAMPS_PER_TRIAL;
            Stamp stamp = ws.stamps[sIdx];
            int idx = k + trialIdx * 29;
            int ox = (int)(((0.5f + idx * R2_A1) % 1f) * STAMP_SIZE) & STAMP_MASK;
            int oy = (int)(((0.5f + idx * R2_A2) % 1f) * STAMP_SIZE) & STAMP_MASK;
            canvas.composite(stamp, ox, oy, true);
            trialObscured[k] = canvas.obscuredAreaFraction();
        }

        // Phase 2B: Point-source stacking around (0, 0) using non-empty stamps
        float[] trialVis = ws.trialVis;
        boolean[] trialVisValid = ws.trialVisValid;
        Arrays.fill(trialVisValid, false);
        int nonEmptyCount = 0;
        for(int i = 0; i < STAMPS_PER_TRIAL; i++){
            int sIdx = (start + i * stride) % STAMPS_PER_TRIAL;
            Stamp candidate = ws.stamps[sIdx];
            if(candidate.totalInk > 0.001f){
                ws.activeStamps[nonEmptyCount++] = candidate;
            }
        }

        boolean hasPoint = false;
        if(nonEmptyCount > 0){
            canvas.reset();
            for(int k = 1; k <= MAX_SIMULATED_INSTANCES; k++){
                Stamp stamp = ws.activeStamps[(k - 1) % nonEmptyCount];
                int jIdx = (k - 1 + trialIdx * 5) % POINT_JITTER_X.length;
                float visibility = canvas.composite(
                    stamp,
                    POINT_JITTER_X[jIdx] * JITTER_SCALE,
                    POINT_JITTER_Y[jIdx] * JITTER_SCALE,
                    false
                );
                if(visibility >= 0f){
                    trialVis[k] = visibility;
                    trialVisValid[k] = true;
                    hasPoint = true;
                }
            }
        }

        entry.mergeViewTrial(probeR, trialCoverage, trialObscured, hasPoint, trialVis, trialVisValid);
    }

    private static float sampleEffectiveLifetime(Effect fx, ProbeBoundsBatch batch, EffectContainer container, int seed, float rot, float fallbackLife){
        batch.reset(null);
        container.set(seed, Color.white, fallbackLife * 0.5f, fallbackLife, rot, 0f, 0f, null);
        Draw.reset();
        fx.render(container);
        float eff = container.lifetime;
        return (!Float.isFinite(eff) || eff <= 0.001f) ? fallbackLife : eff;
    }

    private static ProbeResult runDryProbeRange(
        Effect fx,
        ProbeBoundsBatch batch,
        EffectContainer container,
        float rot,
        float defaultLife,
        int seedStart,
        int seedEnd,
        float[] progressSteps,
        @Nullable MidStats midStats
    ){
        float firstLife = sampleEffectiveLifetime(fx, batch, container, seedStart, rot, defaultLife);
        boolean perSeedLife = Math.abs(firstLife - fx.lifetime) > 0.01f;
        int midStep = progressSteps == BAKE_PROGRESS ? BAKE_MID_STEP_INDEX : MID_STEP_INDEX;

        batch.reset(null);
        if(midStats != null) midStats.reset();

        for(int seed = seedStart; seed <= seedEnd; seed++){
            float effLife = (seed == seedStart)
                ? firstLife
                : (perSeedLife ? sampleEffectiveLifetime(fx, batch, container, seed, rot, defaultLife) : firstLife);
            batch.setActiveMidStats(null);
            for(int s = 0; s < progressSteps.length; s++){
                float p = progressSteps[s];
                boolean captureMid = (midStats != null && seed == seedStart && s == midStep);
                batch.setActiveMidStats(captureMid ? midStats : null);
                container.set(seed, Color.white, effLife * p, effLife, rot, 0f, 0f, null);
                Draw.reset();
                fx.render(container);
            }
        }
        batch.setActiveMidStats(null);
        return batch.snapshot();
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

    private static final class ProbeTarget{
        final String key;
        @Nullable Entry entry;
        final Seq<Effect> effects = new Seq<>(false, 2, Effect.class);

        ProbeTarget(String key, @Nullable Entry entry){
            this.key = key;
            this.entry = entry;
        }

        void applyAll(){
            if(entry == null) return;
            for(int i = 0; i < effects.size; i++){
                entry.applyTo(effects.get(i));
            }
        }
    }

    /**
     * Strictly prioritizes effects with {@code areaTrials < ROLLING_CEILING} (lowest trials first),
     * then once all are at {@code ROLLING_CEILING} prioritizes the least-recently-refreshed entries.
     */
    private static final Comparator<ProbeTarget> REFINE_ORDER = (a, b) -> {
        int ta = a.entry != null ? a.entry.areaTrials : 0;
        int tb = b.entry != null ? b.entry.areaTrials : 0;
        boolean aUnder = ta < EffectProbeStore.ROLLING_CEILING;
        boolean bUnder = tb < EffectProbeStore.ROLLING_CEILING;
        if(aUnder != bUnder) return aUnder ? -1 : 1;
        if(aUnder && ta != tb) return Integer.compare(ta, tb);
        long sa = a.entry != null ? a.entry.lastRefreshSeq : 0L;
        long sb = b.entry != null ? b.entry.lastRefreshSeq : 0L;
        return Long.compare(sa, sb);
    };

    private static final class SessionState{
        final EffectProbeStore store;
        final @Nullable Fi cacheFile;
        final Seq<ProbeTarget> newTargets = new Seq<>(false, 16, ProbeTarget.class);
        final PriorityQueue<ProbeTarget> refineHeap = new PriorityQueue<>(64, REFINE_ORDER);
        final ProbeBoundsBatch probeBatch = new ProbeBoundsBatch();
        final EffectContainer container = new EffectContainer();
        final MidStats midStats = new MidStats();
        final StampWorkspace workspace = new StampWorkspace();

        int newTotal;
        int newDone;
        long newFinishedMs;
        double phase2BudgetMs;
        double phase2SpentMs;
        int refinedTrials;
        boolean dirty;
        boolean active;

        SessionState(EffectProbeStore store, @Nullable Fi cacheFile, boolean initiallyDirty){
            this.store = store;
            this.cacheFile = cacheFile;
            this.dirty = initiallyDirty;
        }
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
        final Stamp[] stamps = new Stamp[STAMPS_PER_TRIAL];
        final Stamp[] activeStamps = new Stamp[STAMPS_PER_TRIAL];
        final CompositeCanvas canvas = new CompositeCanvas();
        final float[] trialObscured = new float[MAX_SIMULATED_INSTANCES + 1];
        final float[] trialVis = new float[MAX_SIMULATED_INSTANCES + 1];
        final boolean[] trialVisValid = new boolean[MAX_SIMULATED_INSTANCES + 1];

        StampWorkspace(){
            for(int i = 0; i < STAMPS_PER_TRIAL; i++){
                stamps[i] = new Stamp();
            }
        }
    }

    private static final class CompositeCanvas{
        final float[] trans = new float[STAMP_CELLS];
        final float[] addBright = new float[STAMP_CELLS];

        void reset(){
            Arrays.fill(trans, 1f);
            Arrays.fill(addBright, 0f);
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
            Arrays.fill(trans, 1f);
            Arrays.fill(addBright, 0f);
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
        StubTexture(){
            this.width = 4096;
            this.height = 4096;
        }

        @Override
        public boolean isDisposed(){
            return false;
        }

        @Override
        public void dispose(){
        }
    }

    private static final class StubAtlas extends TextureAtlas{
        private final AtlasRegion whiteRegion;

        StubAtlas(AtlasRegion white){
            this.whiteRegion = white;
            this.white = white;
            this.error = white;
        }

        @Override
        public AtlasRegion white(){
            return whiteRegion;
        }

        @Override
        public AtlasRegion find(String name){
            return whiteRegion;
        }

        @Override
        public TextureRegion find(String name, String def){
            return whiteRegion;
        }

        @Override
        public TextureRegion find(String name, TextureRegion def){
            return whiteRegion;
        }

        @Override
        public boolean has(String s){
            return true;
        }
    }
}
