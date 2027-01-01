package mindustry.net;

import arc.*;
import arc.math.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.*;

/**
 * Zero-GC multiplayer client telemetry &amp; adaptive remote-entity motion smoothing.
 * <p>
 * Tracks real-time RTT jitter, UDP entity-snapshot cadence, estimated snapshot packet loss,
 * and server TPS stability without sending any extra network packets or altering protocol format.
 * Provides C1-continuous, jitter-buffered interpolation with damped soft extrapolation for remote
 * entities (zero added local input lag).
 */
public final class NetTelemetry{
    public enum HealthGrade{
        good,
        jitter,
        loss,
        serverLag
    }

    private static final int LOSS_WINDOW = 40;
    private static final int CADENCE_WINDOW = 25;
    private static final int TPS_WINDOW = 12;

    // Ping & RTT jitter (RFC 3550 EWMA)
    private static long lastPingMs = 0L;
    private static float smoothedPingMs = 0f;
    private static float pingJitterMs = 0f;
    private static boolean hasPingSample = false;

    // Entity snapshot cadence & jitter (jitter-immune percentile baseline + sliding window loss)
    private static long lastEntitySnapMs = 0L;
    private static float snapshotIntervalMs = 50f;
    private static float snapshotJitterMs = 0f;
    private static int snapshotSampleCount = 0;

    private static final float[] cadenceDts = new float[CADENCE_WINDOW];
    private static final float[] cadenceSortScratch = new float[CADENCE_WINDOW];
    private static int cadenceIdx = 0;
    private static int cadenceFilled = 0;

    // Sliding window of inter-arrival durations for jitter-immune loss estimation
    private static final float[] windowDtMs = new float[LOSS_WINDOW];
    private static int windowIdx = 0;
    private static int windowFilled = 0;
    private static float windowTotalMs = 0f;
    private static float estimatedLossPct = 0f;

    // Server TPS stability ring
    private static final int[] tpsHistory = new int[TPS_WINDOW];
    private static int tpsIdx = 0;
    private static int tpsFilled = 0;
    private static int latestServerTps = 60;
    private static int minServerTps = 60;
    private static float avgServerTps = 60f;

    private NetTelemetry(){
    }

    public static void reset(){
        lastPingMs = 0L;
        smoothedPingMs = 0f;
        pingJitterMs = 0f;
        hasPingSample = false;

        lastEntitySnapMs = 0L;
        snapshotIntervalMs = 50f;
        snapshotJitterMs = 0f;
        snapshotSampleCount = 0;

        for(int i = 0; i < CADENCE_WINDOW; i++){
            cadenceDts[i] = 50f;
        }
        cadenceIdx = 0;
        cadenceFilled = 0;

        for(int i = 0; i < LOSS_WINDOW; i++){
            windowDtMs[i] = 0f;
        }
        windowIdx = 0;
        windowFilled = 0;
        windowTotalMs = 0f;
        estimatedLossPct = 0f;

        for(int i = 0; i < TPS_WINDOW; i++){
            tpsHistory[i] = 60;
        }
        tpsIdx = 0;
        tpsFilled = 0;
        latestServerTps = 60;
        minServerTps = 60;
        avgServerTps = 60f;
    }

    public static void recordPingSample(long rttMs){
        long clamped = Math.max(0L, Math.min(rttMs, 10_000L));
        if(!hasPingSample){
            hasPingSample = true;
            lastPingMs = clamped;
            smoothedPingMs = clamped;
            pingJitterMs = 0f;
            return;
        }
        float diff = Math.abs(clamped - lastPingMs);
        lastPingMs = clamped;
        smoothedPingMs += (clamped - smoothedPingMs) * 0.25f;
        pingJitterMs += (diff - pingJitterMs) * 0.20f;
    }

    public static void recordEntitySnapshot(long nowMs){
        if(Vars.state != null && Vars.state.isPaused()){
            lastEntitySnapMs = nowMs;
            return;
        }
        if(lastEntitySnapMs > 0L){
            long dt = nowMs - lastEntitySnapMs;
            if(dt > 0L && dt < 5000L){
                float dtFloat = (float)dt;

                // 1. Update sliding wall-clock window (jitter cancels across consecutive intervals!)
                windowTotalMs -= windowDtMs[windowIdx];
                windowDtMs[windowIdx] = dtFloat;
                windowTotalMs += dtFloat;
                windowIdx = (windowIdx + 1) % LOSS_WINDOW;
                if(windowFilled < LOSS_WINDOW) windowFilled++;

                // 2. Track robust baseline cadence using 45th-percentile of inter-arrival times
                //    (resists both bunched 6ms bursts AND large multi-packet drop gaps, while supporting low-rate servers up to 1500ms)
                cadenceDts[cadenceIdx] = Mathf.clamp(dtFloat, 16f, 1500f);
                cadenceIdx = (cadenceIdx + 1) % CADENCE_WINDOW;
                if(cadenceFilled < CADENCE_WINDOW) cadenceFilled++;

                if(cadenceFilled >= 3){
                    System.arraycopy(cadenceDts, 0, cadenceSortScratch, 0, cadenceFilled);
                    java.util.Arrays.sort(cadenceSortScratch, 0, cadenceFilled);
                    // Estimate server send interval from robust lower-median (45th percentile), clamped to realistic server tick rates
                    int pIdx = Math.max(0, Math.min(cadenceFilled - 1, (int)(cadenceFilled * 0.45f)));
                    float robustBase = Mathf.clamp(cadenceSortScratch[pIdx], 20f, 1500f);
                    if(snapshotSampleCount < 3){
                        snapshotIntervalMs = robustBase;
                    }else{
                        snapshotIntervalMs += (robustBase - snapshotIntervalMs) * 0.18f;
                    }
                }else{
                    snapshotIntervalMs = Mathf.clamp(dtFloat, 20f, 1500f);
                }

                // 3. RFC-style inter-arrival jitter around the robust baseline
                float dev = Math.min(200f, Math.abs(dtFloat - snapshotIntervalMs));
                if(snapshotSampleCount == 0){
                    snapshotJitterMs = 0f;
                }else{
                    snapshotJitterMs += (dev - snapshotJitterMs) * 0.16f;
                }

                // 4. Jitter-immune loss estimation: compare received count vs. expected packets in windowTotalMs
                if(windowFilled >= 4 && snapshotIntervalMs > 1f){
                    float expected = windowTotalMs / snapshotIntervalMs;
                    if(expected > windowFilled + 0.35f){
                        estimatedLossPct = Mathf.clamp((1f - (windowFilled / expected)) * 100f, 0f, 99f);
                    }else{
                        estimatedLossPct = 0f;
                    }
                }else{
                    estimatedLossPct = 0f;
                }

                snapshotSampleCount++;
            }
        }
        lastEntitySnapMs = nowMs;
    }

    public static void recordStateSnapshot(int serverTps){
        int clamped = Mathf.clamp(serverTps, 0, 240);
        latestServerTps = clamped;
        tpsHistory[tpsIdx] = clamped;
        tpsIdx = (tpsIdx + 1) % TPS_WINDOW;
        if(tpsFilled < TPS_WINDOW) tpsFilled++;

        int min = Integer.MAX_VALUE;
        int sum = 0;
        for(int i = 0; i < tpsFilled; i++){
            int v = tpsHistory[i];
            if(v < min) min = v;
            sum += v;
        }
        minServerTps = min == Integer.MAX_VALUE ? clamped : min;
        avgServerTps = tpsFilled > 0 ? (float)sum / tpsFilled : clamped;
    }

    public static float smoothedPingMs(){
        return smoothedPingMs;
    }

    public static float pingJitterMs(){
        return pingJitterMs;
    }

    public static float snapshotIntervalMs(){
        return snapshotIntervalMs;
    }

    public static float snapshotJitterMs(){
        return snapshotJitterMs;
    }

    public static float snapshotHz(){
        return snapshotSampleCount > 0 ? (1000f / Math.max(10f, snapshotIntervalMs)) : 0f;
    }

    public static float estimatedLossPct(){
        return estimatedLossPct;
    }

    public static int latestServerTps(){
        return latestServerTps;
    }

    public static int minServerTps(){
        return minServerTps;
    }

    public static float avgServerTps(){
        return avgServerTps;
    }

    public static HealthGrade healthGrade(){
        if(tpsFilled >= 2 && (latestServerTps < 50 || minServerTps < 45)){
            return HealthGrade.serverLag;
        }
        if(estimatedLossPct >= 5f){
            return HealthGrade.loss;
        }
        if(pingJitterMs >= 25f || snapshotJitterMs >= 28f){
            return HealthGrade.jitter;
        }
        return HealthGrade.good;
    }

    /**
     * Runtime entry point invoked by generated {@code SyncComp.interpolate()} methods.
     * Falls back to exact vanilla interpolation when disabled or outside multiplayer client sessions.
     */
    public static float computeSyncAlpha(long lastUpdated, long updateSpacing){
        if(lastUpdated == 0L || updateSpacing <= 0L) return 1f;
        float timeSinceUpdate = Time.timeSinceMillis(lastUpdated);
        if(!ForkQoL.mpMotionSmoothing || Vars.net == null || !Vars.net.client()){
            return Math.min(timeSinceUpdate / updateSpacing, 2f);
        }
        return computeSmoothedAlpha(timeSinceUpdate, updateSpacing, snapshotIntervalMs, snapshotJitterMs, estimatedLossPct);
    }

    /**
     * Pure, deterministic high-ping smoothing transfer function:
     * <ul>
     *   <li>Blends jittered per-entity spacing with the jitter-buffered snapshot baseline so packet bunching
     *       (e.g. a 5ms back-to-back burst after a delay) never launches entities 2x past their target.</li>
     *   <li>Linearly interpolates {@code [0, 1]} at full responsiveness when snapshots arrive on schedule.</li>
     *   <li>Uses C1-continuous damped asymptotic extrapolation beyond {@code 1.0} (capped at {@code +0.14..+0.35})
     *       so dropped packets glide smoothly into a soft stop instead of rubber-banding through walls.</li>
     * </ul>
     */
    public static float computeSmoothedAlpha(
        float timeSinceUpdateMs,
        float rawSpacingMs,
        float baselineIntervalMs,
        float jitterMs,
        float lossPct
    ){
        if(timeSinceUpdateMs <= 0f) return 0f;
        float base = Mathf.clamp(baselineIntervalMs > 1f ? baselineIntervalMs : 50f, 20f, 300f);
        float jitterBuf = Mathf.clamp(jitterMs * 0.75f, 0f, 140f);
        float bufferedBase = Mathf.clamp(base + jitterBuf, 28f, 360f);

        float minRaw = Math.max(20f, base * 0.55f);
        float maxRaw = Math.min(450f, base * 2.25f);
        float clampedRaw = Mathf.clamp(rawSpacingMs > 0f ? rawSpacingMs : base, minRaw, maxRaw);

        float effectiveSpacing = clampedRaw * 0.35f + bufferedBase * 0.65f;
        float u = timeSinceUpdateMs / Math.max(1f, effectiveSpacing);
        if(u <= 1f){
            return u;
        }

        float instability = Mathf.clamp((Math.max(0f, jitterMs) / 60f) * 0.6f + (Math.max(0f, lossPct) / 15f) * 0.4f, 0f, 1f);
        float maxOvershoot = Mathf.lerp(0.35f, 0.14f, instability);
        float excess = u - 1f;
        return 1f + maxOvershoot * (1f - 1f / (1f + excess / maxOvershoot));
    }

    /** Plain top-right HUD ping readout (no extra inline telemetry or color). */
    public static String formatCompactPingHud(int pingMs){
        return (Core.bundle != null && Core.bundle.has("ping")) ? Core.bundle.format("ping", pingMs) : (pingMs + " ms");
    }

    /** Plain top-right HUD server TPS readout (no extra color). */
    public static String formatCompactTpsHud(int srvTps){
        int shown = srvTps < 0 ? 60 : srvTps;
        return (Core.bundle != null && Core.bundle.has("tps")) ? Core.bundle.format("tps", shown) : (shown + " TPS");
    }

    /** True only when measurable jitter or packet loss is occurring and warrants the extra top-right HUD row. */
    public static boolean hasNotableTelemetry(){
        int jitter = Math.round(Math.max(pingJitterMs, snapshotJitterMs * 0.5f));
        int loss = Math.round(estimatedLossPct);
        return jitter >= 18 || loss >= 1;
    }

    /** Plain compact telemetry row displayed below ping in top-right HUD only during jitter or loss. */
    public static String formatTelemetryRowHud(){
        int jitter = Math.round(Math.max(pingJitterMs, snapshotJitterMs * 0.5f));
        int loss = Math.round(estimatedLossPct);
        boolean showJitter = jitter >= 18;
        boolean showLoss = loss >= 1;
        if(!showJitter && !showLoss) return "";
        if(showJitter && showLoss) return "±" + jitter + "ms " + loss + "%";
        return showJitter ? ("±" + jitter + "ms") : (loss + "%");
    }

    /** Detailed network line for the bottom-left Performance Metrics panel during MP client sessions. */
    public static String formatPerfMetricsLine(int pingMs){
        int jitter = Math.round(pingJitterMs);
        int hz = Math.round(snapshotHz());
        int loss = Math.round(estimatedLossPct);
        String status = switch(healthGrade()){
            case serverLag -> "[scarlet]SRV-LAG[]";
            case loss -> "[scarlet]LOSS[]";
            case jitter -> "[accent]JITTER[]";
            default -> "[#84f491]OK[]";
        };
        return "net: " + pingMs + "ms (±" + jitter + "ms) | " + hz + "Hz | loss " + loss + "% | srvTps "
            + latestServerTps + " (min " + minServerTps + ") | " + status
            + (ForkQoL.mpMotionSmoothing ? " [accent][smooth][]" : " [lightgray][vanilla][]");
    }
}
