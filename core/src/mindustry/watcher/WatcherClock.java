package mindustry.watcher;

import arc.util.*;

/**
 * Authoritative clock separating unpaused simulation time from UI animation wall-clock time.
 * While the game is paused, {@link #advance(float, boolean)} returns 0 and {@link #simNowMs()}
 * remains completely frozen so watcher polls, power drain buffers, EMA rates, damage timers,
 * ping expiry, and collapsed-event fade-outs halt cleanly.
 */
public final class WatcherClock{
    private static final float MAX_STEP_SEC = 0.25f;

    /** Starts at a non-zero positive base so age comparisons against 0L remain unambiguous. */
    private static final long INITIAL_SIM_MS = 1_000_000L;

    private long simElapsedMs = INITIAL_SIM_MS;

    public float advance(float frameDeltaSec, boolean paused){
        if(paused || frameDeltaSec <= 0f || !Float.isFinite(frameDeltaSec)){
            return 0f;
        }
        float dt = Math.min(frameDeltaSec, MAX_STEP_SEC);
        long deltaMs = Math.max(1L, Math.round(dt * 1000f));
        simElapsedMs += deltaMs;
        return dt;
    }

    /** Advances simulation time directly (intended for deterministic headless tests). */
    public void advanceSimMillis(long deltaMs){
        if(deltaMs > 0L){
            simElapsedMs += deltaMs;
        }
    }

    public long simNowMs(){
        return simElapsedMs;
    }

    /** Wall-clock timestamp strictly for visual UI animations (e.g. flash sweep). */
    public long uiNowMs(){
        return Time.millis();
    }

    public void reset(){
        simElapsedMs = INITIAL_SIM_MS;
    }
}
