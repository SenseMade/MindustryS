package mindustry.graphics;

import arc.struct.*;
import arc.util.*;
import mindustry.async.*;
import mindustry.world.*;

import java.util.*;

/** Opt-in, zero-overhead-when-disabled render stage profiler. */
public final class RenderProfiler{
    public static final int
        S_MINIMAP = 0, S_PROC = 1, S_BLK_MAIN = 2, S_BLK_ST = 3, S_BLK_LT = 4,
        S_UNIT = 5, S_BULLET = 6, S_FX = 7, S_OTH_DRAW = 8,
        S_FLUSH = 9, S_INST = 10, S_FLOOR = 11, S_POST = 12, S_GLERR = 13,
        S_COUNT = 14;

    public static final int
        C_VIS_BLK = 0, C_REBUILDS = 1, C_UNITS = 2, C_BULLETS = 3, C_FX = 4, C_SB = 5, C_RUN = 6,
        C_COUNT = 7;

    private static final int uiWindowFrames = 30, logWindowFrames = 300;
    private static final long[] curNs = new long[S_COUNT], uiNs = new long[S_COUNT], logNs = new long[S_COUNT];
    private static final long[] curCnt = new long[C_COUNT], uiCnt = new long[C_COUNT], logCnt = new long[C_COUNT];

    private static int uiFrames, logFrames;
    private static long uiTotalNs, logTotalNs;
    private static final ObjectIntMap<Block> logBlockSb = new ObjectIntMap<>();
    private static final Seq<ObjectIntMap.Entry<Block>> logSbSort = new Seq<>();

    private static volatile String cachedLine1 = "rprof: collecting...", cachedLine2 = "", cachedLine3 = "";
    private static volatile float lastAvgTotalMs, lastAvgBlocksMs, lastAvgFlushMs, lastAvgSpriteFlushMs, lastAvgInstancedMs;
    private static volatile int lastVisibleBlocks, lastSpriteDraws;

    private RenderProfiler(){
    }

    public static void beginFrame(){
        Arrays.fill(curNs, 0L);
        Arrays.fill(curCnt, 0L);
    }

    public static void add(int stage, long ns){
        curNs[stage] += ns;
    }

    public static void count(int metric, int delta){
        curCnt[metric] += delta;
    }

    public static void setCount(int metric, int value){
        curCnt[metric] = value;
    }

    public static void addBlockSb(Block block, int quads){
        if(quads > 0 && block != null){
            logBlockSb.increment(block, quads);
        }
    }

    public static void time(int stage, Runnable r){
        if(MultiCoreConfig.profileRender){
            long t = System.nanoTime();
            r.run();
            curNs[stage] += System.nanoTime() - t;
        }else{
            r.run();
        }
    }

    public static void endFrame(long totalNs){
        uiFrames++;
        uiTotalNs += totalNs;
        logFrames++;
        logTotalNs += totalNs;
        for(int i = 0; i < S_COUNT; i++){
            uiNs[i] += curNs[i];
            logNs[i] += curNs[i];
        }
        for(int i = 0; i < C_COUNT; i++){
            uiCnt[i] += curCnt[i];
            logCnt[i] += curCnt[i];
        }

        if(uiFrames >= uiWindowFrames){
            double inv = 1.0 / (uiFrames * 1_000_000.0);
            float tot = (float)(uiTotalNs * inv), proc = (float)(uiNs[S_PROC] * inv);
            float blkSt = (float)(uiNs[S_BLK_ST] * inv), blkLt = (float)(uiNs[S_BLK_LT] * inv);
            float blkTot = (float)(uiNs[S_BLK_MAIN] * inv) + blkSt + blkLt;
            float u = (float)(uiNs[S_UNIT] * inv), b = (float)(uiNs[S_BULLET] * inv), fx = (float)(uiNs[S_FX] * inv);
            float grpTot = u + b + fx + (float)(uiNs[S_OTH_DRAW] * inv);
            float flushTot = (float)(uiNs[S_FLUSH] * inv), inst = (float)(uiNs[S_INST] * inv);
            float flr = (float)(uiNs[S_FLOOR] * inv), post = (float)(uiNs[S_POST] * inv);
            float sb = (float)(Math.max(0L, uiNs[S_FLUSH] - uiNs[S_INST] - uiNs[S_FLOOR] - uiNs[S_POST]) * inv);
            float glErr = (float)(uiNs[S_GLERR] * inv);

            lastAvgTotalMs = tot;
            lastAvgBlocksMs = blkTot;
            lastAvgFlushMs = flushTot;
            lastAvgSpriteFlushMs = sb;
            lastAvgInstancedMs = inst;
            lastVisibleBlocks = (int)(uiCnt[C_VIS_BLK] / uiFrames);
            lastSpriteDraws = (int)(uiCnt[C_SB] / uiFrames);

            cachedLine1 = "rprof: tot=" + Strings.fixed(tot, 2) + "ms visBlk=" + lastVisibleBlocks
                + " sb=" + lastSpriteDraws + " (run=" + (uiCnt[C_RUN] / uiFrames) + ")";
            cachedLine2 = "  proc=" + Strings.fixed(proc, 2)
                + " blk=" + Strings.fixed(blkTot, 2) + "(st=" + Strings.fixed(blkSt, 2) + " lt=" + Strings.fixed(blkLt, 2) + ")"
                + " grp=" + Strings.fixed(grpTot, 2) + "(u=" + Strings.fixed(u, 2) + " b=" + Strings.fixed(b, 2) + " fx=" + Strings.fixed(fx, 2) + ")";
            cachedLine3 = "  flush=" + Strings.fixed(flushTot, 2)
                + "(sb=" + Strings.fixed(sb, 2) + " inst=" + Strings.fixed(inst, 2) + " flr=" + Strings.fixed(flr, 2) + " post=" + Strings.fixed(post, 2) + ")"
                + " glErr=" + Strings.fixed(glErr, 2);

            uiFrames = 0;
            uiTotalNs = 0L;
            Arrays.fill(uiNs, 0L);
            Arrays.fill(uiCnt, 0L);
        }

        if(logFrames >= logWindowFrames){
            double inv = 1.0 / (logFrames * 1_000_000.0);
            long sbNs = Math.max(0L, logNs[S_FLUSH] - logNs[S_INST] - logNs[S_FLOOR] - logNs[S_POST]);
            long accounted = 0L;
            for(int i = 0; i < S_COUNT; i++){
                if(i != S_INST && i != S_FLOOR && i != S_POST) accounted += logNs[i];
            }
            long restNs = Math.max(0L, logTotalNs - accounted);

            Log.info(
                "[RenderProfiler] avgMs(tot=@, proc=@, blk=[main=@, st=@, lt=@], grp=[u=@, b=@, fx=@, oth=@], flush=[tot=@, sb=@, inst=@, flr=@, post=@], map=@, glErr=@, rest=@) avgCounts(visBlk=@, rebuilds=@, u=@, b=@, fx=@, sb=@, run=@) topSb=[@]",
                Strings.fixed((float)(logTotalNs * inv), 3), Strings.fixed((float)(logNs[S_PROC] * inv), 3),
                Strings.fixed((float)(logNs[S_BLK_MAIN] * inv), 3), Strings.fixed((float)(logNs[S_BLK_ST] * inv), 3), Strings.fixed((float)(logNs[S_BLK_LT] * inv), 3),
                Strings.fixed((float)(logNs[S_UNIT] * inv), 3), Strings.fixed((float)(logNs[S_BULLET] * inv), 3), Strings.fixed((float)(logNs[S_FX] * inv), 3), Strings.fixed((float)(logNs[S_OTH_DRAW] * inv), 3),
                Strings.fixed((float)(logNs[S_FLUSH] * inv), 3), Strings.fixed((float)(sbNs * inv), 3), Strings.fixed((float)(logNs[S_INST] * inv), 3), Strings.fixed((float)(logNs[S_FLOOR] * inv), 3), Strings.fixed((float)(logNs[S_POST] * inv), 3),
                Strings.fixed((float)(logNs[S_MINIMAP] * inv), 3), Strings.fixed((float)(logNs[S_GLERR] * inv), 3), Strings.fixed((float)(restNs * inv), 3),
                logCnt[C_VIS_BLK] / logFrames, logCnt[C_REBUILDS], logCnt[C_UNITS] / logFrames,
                logCnt[C_BULLETS] / logFrames, logCnt[C_FX] / logFrames, logCnt[C_SB] / logFrames, logCnt[C_RUN] / logFrames,
                formatTopSb(logFrames)
            );

            logFrames = 0;
            logTotalNs = 0L;
            Arrays.fill(logNs, 0L);
            Arrays.fill(logCnt, 0L);
            logBlockSb.clear();
        }
    }

    private static String formatTopSb(int frames){
        if(logBlockSb.isEmpty()) return "-";
        logSbSort.clear();
        for(var entry : logBlockSb.entries()){
            var copy = new ObjectIntMap.Entry<Block>();
            copy.key = entry.key;
            copy.value = entry.value;
            logSbSort.add(copy);
        }
        logSbSort.sort((a, b) -> Integer.compare(b.value, a.value));
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(5, logSbSort.size);
        for(int i = 0; i < limit; i++){
            if(i > 0) sb.append(", ");
            var e = logSbSort.get(i);
            sb.append(e.key.name).append('=').append(e.value / Math.max(1, frames));
        }
        return sb.toString();
    }

    public static void reset(){
        beginFrame();
        uiFrames = logFrames = 0;
        uiTotalNs = logTotalNs = 0L;
        Arrays.fill(uiNs, 0L);
        Arrays.fill(logNs, 0L);
        Arrays.fill(uiCnt, 0L);
        Arrays.fill(logCnt, 0L);
        logBlockSb.clear();
        logSbSort.clear();
        cachedLine1 = "rprof: collecting...";
        cachedLine2 = cachedLine3 = "";
        lastAvgTotalMs = lastAvgBlocksMs = lastAvgFlushMs = lastAvgSpriteFlushMs = lastAvgInstancedMs = 0f;
        lastVisibleBlocks = lastSpriteDraws = 0;
    }

    public static String line1(){ return cachedLine1; }
    public static String line2(){ return cachedLine2; }
    public static String line3(){ return cachedLine3; }
    public static float lastAvgTotalMs(){ return lastAvgTotalMs; }
    public static float lastAvgBlocksMs(){ return lastAvgBlocksMs; }
    public static float lastAvgFlushMs(){ return lastAvgFlushMs; }
    public static float lastAvgSpriteFlushMs(){ return lastAvgSpriteFlushMs; }
    public static float lastAvgInstancedMs(){ return lastAvgInstancedMs; }
    public static int lastVisibleBlocks(){ return lastVisibleBlocks; }
    public static int lastSpriteDraws(){ return lastSpriteDraws; }
}
