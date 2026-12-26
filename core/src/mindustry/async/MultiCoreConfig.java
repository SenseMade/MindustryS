package mindustry.async;

/**
 * Runtime toggles and thresholds for multi-core engine optimizations.
 */
public final class MultiCoreConfig{
    /** Master switch for all multi-core optimizations. Set false for vanilla single-core parity/benchmarking. */
    public static volatile boolean enabled = true;

    public static volatile boolean parallelUnits = true;
    public static volatile boolean parallelBuildings = true;
    public static volatile boolean parallelTurrets = true;
    public static volatile boolean parallelPower = true;
    public static volatile boolean parallelCollisions = true;
    public static volatile boolean parallelBulletUpdates = true;
    public static volatile boolean parallelMisc = true;
    public static volatile boolean parallelPhysics = true;
    public static volatile boolean parallelAvoidance = true;
    public static volatile boolean parallelQuadTrees = true;
    public static volatile boolean spatialGrid = true;

    public static volatile boolean profileBuildings = false;
    public static volatile boolean profileRender = false;
    public static volatile boolean gpuInstancing = true;
    public static volatile boolean effectDedup = true;

    public static final int DEDUP_OFF = 0, DEDUP_CONSERVATIVE = 1, DEDUP_BALANCED = 2, DEDUP_AGGRESSIVE = 3, DEDUP_DYNAMIC = 4;
    public static volatile int effectDedupMode = DEDUP_DYNAMIC;

    public static final int workerThreads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors() - 1));

    public static volatile int minUnitsForParallel = 160;
    public static volatile int minBuildingsForParallel = 600;
    public static volatile int minColorBuildingsForParallel = 128;
    public static volatile int minTurretsForParallel = 96;
    public static volatile int minBulletsForParallel = 256;
    public static volatile int minBulletsForUpdateParallel = 256;
    public static volatile int minMiscForParallel = 256;
    public static volatile int minPhysicsBodiesForParallel = 256;
    public static volatile int minPowerGraphsForParallel = 512;
    public static volatile int minQuadTreeEntitiesForParallel = 256;

    private MultiCoreConfig(){
    }

    public static boolean useParallelUnits(int count){
        return enabled && parallelUnits && count >= minUnitsForParallel;
    }

    public static boolean useParallelBuildings(int count){
        return enabled && parallelBuildings && count >= minBuildingsForParallel;
    }

    public static boolean useParallelTurrets(int count){
        return enabled && parallelTurrets && count >= minTurretsForParallel;
    }

    public static boolean useParallelPower(int count){
        return enabled && parallelPower && count >= minPowerGraphsForParallel;
    }

    public static boolean useParallelCollisions(int count){
        return enabled && parallelCollisions && count >= minBulletsForParallel;
    }

    public static boolean useParallelBulletUpdates(int count){
        return enabled && parallelBulletUpdates && count >= minBulletsForUpdateParallel;
    }

    public static boolean useParallelMisc(int count){
        return enabled && parallelMisc && count >= minMiscForParallel;
    }

    public static boolean useParallelPhysics(int count){
        return enabled && parallelPhysics && count >= minPhysicsBodiesForParallel;
    }

    public static boolean useParallelQuadTrees(){
        return enabled && parallelQuadTrees;
    }

    public static boolean useSpatialGrid(){
        return enabled && spatialGrid;
    }

    public static boolean useGpuInstancing(){
        return enabled && gpuInstancing;
    }

    public static void setEffectDedupMode(int mode){
        int clamped = Math.max(DEDUP_OFF, Math.min(DEDUP_DYNAMIC, mode));
        effectDedupMode = clamped;
        effectDedup = (clamped != DEDUP_OFF);
    }

    public static String effectDedupLabel(){
        return switch(effectDedupMode){
            case DEDUP_OFF -> "OFF";
            case DEDUP_CONSERVATIVE -> "CONS";
            case DEDUP_BALANCED -> "BAL";
            case DEDUP_AGGRESSIVE -> "AGGR";
            case DEDUP_DYNAMIC -> "DYN";
            default -> "DYN";
        };
    }

    public static boolean useEffectDedup(){
        return enabled && effectDedup && effectDedupMode != DEDUP_OFF;
    }
}
