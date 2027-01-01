package mindustry.core;

import arc.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;

/**
 * Cross-tick pipelined time-sliced simulation pacer with a strict {@code >= 60 TPS} floor.
 *
 * <p>When {@link ForkQoL#simTickCap} is {@code 0} (Uncapped, default), this pacer is completely inert
 * and vanilla 1:1 frame-locked simulation runs untouched.
 *
 * <p>When capped (e.g. 60 / 75 / 90 / 120 TPS) and real frame rate exceeds the cap with enough
 * headroom to fit at least 2 draws + 1 simulation tick inside a single tick interval, each frame
 * receives an identical steady simulation slice budget ({@code emaSimMs / framesPerTick}). When
 * Tick N finishes with leftover slice budget on a frame, Tick N+1 immediately begins in the same
 * frame (cross-tick pipelining), eliminating both uneven 0ms-sim tail frames on non-integer
 * refresh rates (144/165 Hz) and integer-multiplier FPS steps on Unlimited FPS.
 *
 * <p>If a heavy wave cannot maintain the target TPS floor ({@code sim + 2*draw > tickMs}), slicing
 * cleanly falls back to vanilla 1:1 (1 sim per 1 frame, {@code alpha = 1.0}).
 * Strictly enforces {@code FPS >= TPS} (at most 1 completed tick per rendered frame).
 */
public final class SimTickPacer{
    public static final int TPS_UNCAPPED = 0;
    public static final int MIN_CAP_TPS = 60;
    public static final int MAX_CAP_TPS = 240;
    public static final int SLIDER_STEP_TPS = 15;
    public static final int SLIDER_UNCAPPED_VALUE = MAX_CAP_TPS + SLIDER_STEP_TPS;
    public static final int[] TPS_OPTIONS = {60, 75, 90, 105, 120, 135, 150, 165, 180, 195, 210, 225, 240, TPS_UNCAPPED};

    /** Callback executing a single resumable slice of the active simulation tick. */
    public interface TickStepper{
        /**
         * Advances the current simulation tick up to {@code budgetNs} (or to completion if {@code finishNow}).
         * When {@code allowCommit} is {@code false} (cross-tick pipelining on a frame that already completed
         * a tick), the stepper must stop before committing the final stage so at most 1 tick completes per frame.
         * @return {@code true} if the tick has completed its final stage; {@code false} if paused mid-tick.
         */
        boolean stepSlice(float simDelta60, long budgetNs, boolean finishNow, boolean allowCommit);

        /** Called atomically when a simulation tick completes (e.g. to publish render snapshots). */
        void onTickCompleted(float simDelta60);
    }

    private static final float MAX_SIM_DELTA_60 = 3f; // matches vanilla maxDeltaClient (20 TPS floor)
    private static final int WARMUP_REQUIRED_FRAMES = 4;

    private boolean tickInFlight = false;
    private float inFlightDelta60 = 1f;
    private long inFlightStartSimNs = 0L;
    private long inFlightAccumSimNs = 0L;

    // Wall-clock tracking & rolling EMAs (ms)
    private long lastFrameNs = 0L;
    private long lastPublishNs = 0L;
    private double simAccumulatorMs = 0.0;
    private double emaFrameMs = 16.667;
    private double emaDrawMs = 2.5;
    private double emaSimMs = 2.5;
    private int warmupFrames = 0;
    private boolean slicingActive = false;

    // Live 1-second TPS counter for HUD ("240 FPS · 60 TPS")
    private long tpsWindowStartNs = 0L;
    private int tpsWindowCount = 0;
    private int measuredTps = 60;

    // Deferred mid-slice player actions (applied atomically right after the in-flight tick completes)
    private final Seq<Runnable> deferredActions = new Seq<>(false, 8);
    private @Nullable TickStepper lastStepper;

    public boolean isCapped(){
        return ForkQoL.simTickCap >= MIN_CAP_TPS;
    }

    public int targetTps(){
        return ForkQoL.simTickCap >= MIN_CAP_TPS ? ForkQoL.simTickCap : TPS_UNCAPPED;
    }

    public boolean isTickInFlight(){
        return tickInFlight;
    }

    public boolean isSlicingActive(){
        return slicingActive;
    }

    public int measuredTps(){
        return measuredTps;
    }

    public double emaSimMs(){
        return emaSimMs;
    }

    public double emaDrawMs(){
        return emaDrawMs;
    }

    public double emaFrameMs(){
        return emaFrameMs;
    }

    public float currentTickDelta60(){
        return inFlightDelta60;
    }

    /** Resets all timing/slicing state cleanly on world load, reset, editor entry, pause, or rewind. */
    public void reset(){
        tickInFlight = false;
        inFlightDelta60 = 1f;
        inFlightAccumSimNs = 0L;
        lastFrameNs = 0L;
        lastPublishNs = 0L;
        simAccumulatorMs = 0.0;
        warmupFrames = 0;
        slicingActive = false;
        tpsWindowStartNs = 0L;
        tpsWindowCount = 0;
        measuredTps = targetTps() > 0 ? targetTps() : 60;
        drainDeferred();
    }

    /**
     * Immediately completes any in-flight sliced tick (used on Pause, World Load, Reset, Rewind, or
     * cap disabled) so the world is guaranteed 100% consistent before state transitions.
     */
    public void flushInFlight(){
        if(!tickInFlight || lastStepper == null){
            drainDeferred();
            return;
        }
        long t0 = System.nanoTime();
        lastStepper.stepSlice(inFlightDelta60, Long.MAX_VALUE / 4L, true, true);
        long elapsed = Math.max(0L, System.nanoTime() - t0);
        finishTick(lastStepper, inFlightAccumSimNs + elapsed, System.nanoTime());
    }

    /**
     * Runs {@code action} immediately if no tick slice is currently in flight; otherwise queues it
     * to execute atomically the instant the current tick finishes (~3–8 ms later, zero click FPS dip).
     */
    public void deferOrRun(Runnable action){
        if(action == null) return;
        if(!tickInFlight){
            action.run();
        }else{
            deferredActions.add(action);
        }
    }

    private void drainDeferred(){
        if(deferredActions.isEmpty()) return;
        for(int i = 0; i < deferredActions.size; i++){
            Runnable r = deferredActions.get(i);
            if(r != null) r.run();
        }
        deferredActions.clear();
    }

    /** Records measured main-thread draw + UI time (nanoseconds) for adaptive slice budgeting. */
    public void recordDrawTimeNs(long drawNs){
        if(drawNs <= 0L) return;
        double ms = Math.min(100.0, drawNs / 1_000_000.0);
        if(warmupFrames <= 1){
            emaDrawMs = ms;
        }else{
            emaDrawMs = emaDrawMs * 0.80 + ms * 0.20;
        }
    }

    /**
     * Computes the exact steady simulation slice budget (ms) for the current frame under Cross-Tick Pipelining.
     * Exposed package-public for unit tests.
     */
    public double computeUnifiedSliceBudgetMs(double tickMs){
        double frameMs = Math.max(0.5, emaFrameMs);
        double framesPerTick = Mathf.clamp((float)(tickMs / frameMs), 1.2f, 20f);
        double steady = emaSimMs / framesPerTick;
        double maxSafe = Math.max(0.35, tickMs - emaDrawMs);
        return Math.max(0.20, Math.min(steady, maxSafe));
    }

    /**
     * Executes this frame's simulation work according to the active Simulation Tick Cap.
     *
     * @param nowNs          current monotonic wall-clock timestamp (nanoseconds)
     * @param fallbackDelta60 vanilla 60Hz-normalized frame delta (used for 1:1 fallback)
     * @param stepper        resumable tick stage driver
     * @return {@code true} if a simulation tick completed during this frame
     */
    public boolean updateFrame(long nowNs, float fallbackDelta60, TickStepper stepper){
        this.lastStepper = stepper;
        int cap = targetTps();

        // Update real wall-clock frame interval & rolling EMA
        double realDtMs;
        if(lastFrameNs == 0L){
            realDtMs = (fallbackDelta60 / 60.0) * 1000.0;
        }else{
            realDtMs = Math.max(0.1, Math.min(100.0, (nowNs - lastFrameNs) / 1_000_000.0));
        }
        lastFrameNs = nowNs;

        if(warmupFrames == 0){
            emaFrameMs = realDtMs;
            lastPublishNs = nowNs;
            tpsWindowStartNs = nowNs;
        }else{
            emaFrameMs = emaFrameMs * 0.80 + realDtMs * 0.20;
        }
        warmupFrames++;

        // Uncapped -> complete any leftover in-flight slice once, then run pure vanilla 1:1
        if(cap <= 0){
            slicingActive = false;
            if(tickInFlight){
                flushInFlight();
                return true;
            }
            return runFullVanillaTick(fallbackDelta60, nowNs, stepper);
        }

        double tickMs = 1000.0 / cap;
        float fixedDelta60 = 60f / cap;

        // Strict >= Target TPS floor: only slice when we have warmup samples AND 1 sim + 2 draws fit inside 1 tick
        // AND real render rate is actually faster than the target TPS cap.
        boolean canSlice = warmupFrames >= WARMUP_REQUIRED_FRAMES
            && (emaSimMs + 2.0 * emaDrawMs) <= (tickMs + 0.05)
            && emaFrameMs < tickMs * 0.96;

        if(!canSlice){
            slicingActive = false;
            if(tickInFlight){
                // Finish in-flight tick cleanly without running a second tick in the same frame (FPS >= TPS invariant!)
                flushInFlight();
                simAccumulatorMs = tickMs;
                return true;
            }
            simAccumulatorMs = tickMs;
            return runFullVanillaTick(fallbackDelta60, nowNs, stepper);
        }

        slicingActive = true;
        simAccumulatorMs = Math.min(2.0 * tickMs, simAccumulatorMs + realDtMs);

        // Compute unified steady slice budget for this frame (Cross-Tick Pipelining)
        double budgetMs = computeUnifiedSliceBudgetMs(tickMs);
        long budgetNs = (long)(budgetMs * 1_000_000.0);
        long frameSimStartNs = nowNs;
        boolean completedThisFrame = false;

        // Phase A: If a tick is already in flight, advance it.
        // If our tick deadline arrived (simAccumulatorMs >= tickMs), finish it on this frame so TPS stays locked!
        if(tickInFlight){
            boolean mustFinishNow = simAccumulatorMs >= tickMs;
            long t0 = System.nanoTime();
            boolean done = stepper.stepSlice(inFlightDelta60, budgetNs, mustFinishNow, mustFinishNow);
            long elapsed = Math.max(0L, System.nanoTime() - t0);
            inFlightAccumSimNs += elapsed;

            if(done){
                finishTick(stepper, inFlightAccumSimNs, System.nanoTime());
                simAccumulatorMs = Math.max(0.0, simAccumulatorMs - tickMs);
                completedThisFrame = true;
            }

            // Cross-tick pipelining: if Tick N just finished with leftover slice budget on THIS frame,
            // immediately start Tick N+1's first slice (allowCommit=false guarantees <= 1 tick/frame!).
            long spentNs = Math.max(0L, System.nanoTime() - frameSimStartNs);
            long leftoverNs = budgetNs - spentNs;
            if(done && leftoverNs >= 150_000L && !tickInFlight){
                startAndSliceNext(fixedDelta60, leftoverNs, stepper);
            }
            return completedThisFrame;
        }

        // Phase B: No tick in flight yet -> start Tick N+1 and slice within this frame's steady budget.
        boolean mustFinishNow = simAccumulatorMs >= tickMs;
        inFlightDelta60 = fixedDelta60;
        inFlightAccumSimNs = 0L;
        inFlightStartSimNs = System.nanoTime();
        tickInFlight = true;

        long t0 = System.nanoTime();
        boolean done = stepper.stepSlice(inFlightDelta60, budgetNs, mustFinishNow, mustFinishNow);
        long elapsed = Math.max(0L, System.nanoTime() - t0);
        inFlightAccumSimNs += elapsed;

        if(done){
            finishTick(stepper, inFlightAccumSimNs, System.nanoTime());
            simAccumulatorMs = Math.max(0.0, simAccumulatorMs - tickMs);
            completedThisFrame = true;

            long spentNs = Math.max(0L, System.nanoTime() - frameSimStartNs);
            long leftoverNs = budgetNs - spentNs;
            if(leftoverNs >= 150_000L && !tickInFlight){
                startAndSliceNext(fixedDelta60, leftoverNs, stepper);
            }
        }
        return completedThisFrame;
    }

    /** Starts the next pipelined tick using leftover slice budget without ever completing a 2nd tick on the same frame. */
    private void startAndSliceNext(float fixedDelta60, long leftoverNs, TickStepper stepper){
        inFlightDelta60 = fixedDelta60;
        inFlightAccumSimNs = 0L;
        inFlightStartSimNs = System.nanoTime();
        tickInFlight = true;

        long t0 = System.nanoTime();
        stepper.stepSlice(inFlightDelta60, leftoverNs, false, false);
        long elapsed = Math.max(0L, System.nanoTime() - t0);
        inFlightAccumSimNs += elapsed;
    }

    private boolean runFullVanillaTick(float delta60, long nowNs, TickStepper stepper){
        float clamped = Mathf.clamp(Float.isNaN(delta60) || Float.isInfinite(delta60) ? 1f : delta60, 0.0001f, MAX_SIM_DELTA_60);
        inFlightDelta60 = clamped;
        long t0 = System.nanoTime();
        stepper.stepSlice(clamped, Long.MAX_VALUE / 4L, true, true);
        long elapsed = Math.max(0L, System.nanoTime() - t0);
        finishTick(stepper, elapsed, System.nanoTime());
        return true;
    }

    private void finishTick(TickStepper stepper, long totalSimNs, long nowNs){
        tickInFlight = false;
        double simMs = Math.min(100.0, totalSimNs / 1_000_000.0);
        if(warmupFrames <= 2){
            emaSimMs = simMs;
        }else{
            emaSimMs = emaSimMs * 0.78 + simMs * 0.22;
        }

        stepper.onTickCompleted(inFlightDelta60);
        lastPublishNs = nowNs;
        recordCompletedTickTps(nowNs);
        drainDeferred();
    }

    private void recordCompletedTickTps(long nowNs){
        if(tpsWindowStartNs == 0L){
            tpsWindowStartNs = nowNs;
            tpsWindowCount = 1;
            return;
        }
        tpsWindowCount++;
        long spanNs = nowNs - tpsWindowStartNs;
        if(spanNs >= 500_000_000L){
            measuredTps = Math.max(1, (int)Math.round(tpsWindowCount * (1_000_000_000.0 / spanNs)));
            tpsWindowStartNs = nowNs;
            tpsWindowCount = 0;
        }
    }

    /**
     * Computes real-clock render interpolation blend factor in {@code [0, 1]} right before drawing
     * (after simulation slices have finished), guaranteeing visual motion matches true wall-clock time.
     */
    public float computeRenderAlpha(long nowNs){
        if(!slicingActive || !isCapped() || lastPublishNs == 0L){
            return 1f;
        }
        double tickNs = 1_000_000_000.0 / targetTps();
        double elapsedNs = Math.max(0.0, nowNs - lastPublishNs);
        return Mathf.clamp((float)(elapsedNs / tickNs), 0f, 1f);
    }

    /** Formats the HUD FPS string: vanilla FPS when Uncapped, or {@code "<FPS> FPS · <TPS> TPS"} when capped. */
    public CharSequence formatHudFps(CharSequence vanillaFpsText){
        if(!isCapped()){
            return vanillaFpsText;
        }
        return vanillaFpsText + " \u00B7 " + measuredTps + " TPS";
    }
}
