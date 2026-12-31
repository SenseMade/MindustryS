package mindustry.core;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.core.GameState.*;
import mindustry.entities.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.watcher.*;
import mindustry.world.*;
import mindustry.world.blocks.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.modules.*;

import static mindustry.Vars.*;

/**
 * Live active-issue alert tracker for the Left Command Sidebar.
 * Persistent state alerts auto-clear when resolved; incident alerts cluster nearby triggers and persist until dismissed.
 */
public class SidebarAlerts{
    public static final float CLUSTER_RADIUS = 14f * Vars.tilesize;
    public static final float CLUSTER_RADIUS_SQ = CLUSTER_RADIUS * CLUSTER_RADIUS;
    public static final float POWER_CLUSTER_RADIUS = 30f * Vars.tilesize;
    public static final float POWER_CLUSTER_RADIUS_SQ = POWER_CLUSTER_RADIUS * POWER_CLUSTER_RADIUS;
    public static final float POWER_MIN_RATIO_OF_MAIN = 0.05f;
    public static final float POWER_MIN_ABS_PER_SEC = 15f;
    public static final int MAX_POWER_ALERTS = 3;
    public static final float POWER_DRAIN_WINDOW_SEC = 10f;
    public static final float POWER_MIN_HISTORY_SEC = 1.0f;
    public static final float POWER_RECOVERY_HOLD_SEC = 3.0f;
    public static final float POWER_HYSTERESIS_MULT = 1.15f;
    public static final float EVENT_COLLAPSED_LIFETIME_SEC = 10.0f;
    public static final float EVENT_COLLAPSED_OVERWRITE_LIFETIME_SEC = EVENT_COLLAPSED_LIFETIME_SEC;
    public static final float EVENT_COLLAPSED_FADE_SEC = 1.0f;
    public static final float FLASH_DURATION_SEC = 0.45f;
    public static final long PING_EXPIRE_MS = 60_000L;
    public static final long NEARBY_COMBINE_WINDOW_MS = 30_000L;

    public enum AlertKind{
        coreAttack,
        powerDeficit,
        coreItemEmpty,
        reactorExplosion,
        blocksDestroyed,
        serverOverlayBlocked,
        gameOver,
        playerPing,
        effectDedupEmergency,
        customWatcher
    }

    public enum Severity{
        critical,
        warning,
        info
    }

    /** Compact icon + value chip for zero-text metric notifications (e.g. [Mega] 24, [Silicon] 340). */
    public static class MetricChip{
        public final @Nullable TextureRegion icon;
        public final String text;
        public final boolean atCap;

        public MetricChip(@Nullable TextureRegion icon, String text, boolean atCap){
            this.icon = icon;
            this.text = text;
            this.atCap = atCap;
        }

        public boolean sameAs(@Nullable MetricChip other){
            return other != null
                && this.icon == other.icon
                && this.atCap == other.atCap
                && this.text.equals(other.text);
        }
    }

    public static class AlertEntry{
        public final int id;
        public final AlertKind kind;
        public Severity severity;
        public final boolean persistentState;
        public boolean trackerOnly = false;
        public boolean equalWidthIcons = false;
        public float scale = 1.0f;
        public boolean hasLocation;
        public float worldX, worldY;
        public int count;
        public String title = "";
        public String detail = "";
        public @Nullable TextureRegion icon;
        public @Nullable Color iconTint;
        public @Nullable Color accentColor;
        public static final int MAX_CLUSTER_POINTS = 128;
        public static final float CLUSTER_POINT_DEDUP_SQ = (2f * Vars.tilesize) * (2f * Vars.tilesize);

        public final Seq<Item> items = new Seq<>();
        public final Seq<MetricChip> metricChips = new Seq<>();
        public final FloatSeq clusterPoints = new FloatSeq();
        public float clusterMinX, clusterMinY, clusterMaxX, clusterMaxY;
        public boolean hasClusterBounds;
        public @Nullable String actorName;
        public @Nullable String ruleId;
        public int bestBlockScore;
        public long triggeredMillis;
        public long updatedMillis;
        public long flashMillis;
        public float collapsedRemainingSec;

        public AlertEntry(int id, AlertKind kind, Severity severity, boolean persistentState){
            this(id, kind, severity, persistentState, Time.millis());
        }

        public AlertEntry(int id, AlertKind kind, Severity severity, boolean persistentState, long simNowMs){
            this.id = id;
            this.kind = kind;
            this.severity = severity;
            this.persistentState = persistentState;
            this.updatedMillis = simNowMs;
            this.triggeredMillis = Time.millis();
            this.collapsedRemainingSec = persistentState ? Float.POSITIVE_INFINITY : EVENT_COLLAPSED_LIFETIME_SEC;
        }

        public boolean isVisibleInCollapsed(){
            return persistentState || collapsedRemainingSec > 0f;
        }

        public float collapsedAlpha(){
            if(persistentState || collapsedRemainingSec >= EVENT_COLLAPSED_FADE_SEC) return 1f;
            if(collapsedRemainingSec <= 0f) return 0f;
            return Mathf.clamp(collapsedRemainingSec / EVENT_COLLAPSED_FADE_SEC);
        }

        public void triggerFlash(long nowMillis){
            this.flashMillis = nowMillis;
        }

        public float flashProgress(long nowMillis){
            if(flashMillis <= 0L) return -1f;
            float sec = (nowMillis - flashMillis) / 1000f;
            if(sec < 0f || sec >= FLASH_DURATION_SEC) return -1f;
            return sec / FLASH_DURATION_SEC;
        }

        /** Adds a block location for single-linkage clustering with O(1) bbox & 2-tile point dedup. */
        public void addClusterPoint(float x, float y){
            if(!hasClusterBounds){
                hasClusterBounds = true;
                clusterMinX = clusterMaxX = x;
                clusterMinY = clusterMaxY = y;
            }else{
                if(x < clusterMinX) clusterMinX = x;
                if(x > clusterMaxX) clusterMaxX = x;
                if(y < clusterMinY) clusterMinY = y;
                if(y > clusterMaxY) clusterMaxY = y;
            }
            if(clusterPoints.size >= MAX_CLUSTER_POINTS * 2) return;
            for(int i = 0; i < clusterPoints.size; i += 2){
                if(Mathf.dst2(clusterPoints.get(i), clusterPoints.get(i + 1), x, y) <= CLUSTER_POINT_DEDUP_SQ){
                    return;
                }
            }
            clusterPoints.add(x, y);
        }

        public boolean isWithinClusterRadius(float x, float y, float radPx, float radSq){
            if(!hasLocation) return false;
            if(hasClusterBounds){
                if(x < clusterMinX - radPx || x > clusterMaxX + radPx || y < clusterMinY - radPx || y > clusterMaxY + radPx){
                    return false;
                }
            }
            if(clusterPoints.isEmpty()){
                return Mathf.dst2(worldX, worldY, x, y) <= radSq;
            }
            for(int i = 0; i < clusterPoints.size; i += 2){
                if(Mathf.dst2(clusterPoints.get(i), clusterPoints.get(i + 1), x, y) <= radSq){
                    return true;
                }
            }
            return false;
        }
    }

    public final Seq<AlertEntry> entries = new Seq<>();
    public final WatcherRules rules = new WatcherRules();
    public final WatcherClock clock = new WatcherClock();

    private final CoreItemEmptyDetector coreEmptyDetector = new CoreItemEmptyDetector();
    private final Seq<Item> emptiedItemsScratch = new Seq<>();

    private int nextId = 1;
    private long lastTriggerMillis = 0L;
    private int liveVersion = 1;
    private int timelineVersion = 1;
    private int collapsedVersion = 1;

    private long nextTriggerMillis(){
        long now = Time.millis();
        if(now <= lastTriggerMillis){
            now = lastTriggerMillis + 1L;
        }
        lastTriggerMillis = now;
        return now;
    }

    private void refreshEventEntryToBottom(AlertEntry e, long simNowMs){
        e.updatedMillis = simNowMs;
        e.triggeredMillis = nextTriggerMillis();
        e.collapsedRemainingSec = EVENT_COLLAPSED_LIFETIME_SEC;
        e.triggerFlash(clock.uiNowMs());
    }
    private boolean eventsRegistered;
    private float pollTimer;
    private float coreDamageTimer;
    private float lastCoreAttackX, lastCoreAttackY;
    private boolean hasCoreAttackPos;

    public static class PowerNetworkSample{
        public final float scalePerSec;
        public final float drainPerSec;
        public final float downSec;
        public final boolean blackout;
        public final boolean stabilizing;
        public final float worldX, worldY;
        public final @Nullable TextureRegion icon;

        public PowerNetworkSample(float scalePerSec, float drainPerSec, float downSec, boolean blackout, boolean stabilizing, float worldX, float worldY, @Nullable TextureRegion icon){
            this.scalePerSec = scalePerSec;
            this.drainPerSec = drainPerSec;
            this.downSec = downSec;
            this.blackout = blackout;
            this.stabilizing = stabilizing;
            this.worldX = worldX;
            this.worldY = worldY;
            this.icon = icon;
        }
    }

    private static class PowerCluster{
        int gridCount;
        float totalScale;
        float totalDrainPerSec;
        float minDownSec;
        boolean blackout;
        boolean allStabilizing;
        float worldX, worldY;
        @Nullable TextureRegion icon;
    }

    public static class PowerGraphTracker{
        private static final int CAP = 36;
        private final float[] dtBuf = new float[CAP];
        private final float[] deltaEnergyBuf = new float[CAP];
        private int head = 0;
        private int count = 0;
        private boolean initialized = false;
        private float prevStored = 0f;
        private float prevCapacity = 0f;
        private boolean alerting = false;
        private float recoverySec = 0f;
        int lastSeenGen = 0;

        public @Nullable PowerNetworkSample updateAndEvaluate(
            float dt,
            float stored,
            float capacity,
            float scaledInPerSec,
            float scaledOutPerSec,
            float satisfaction,
            int warnSec,
            float worldX,
            float worldY,
            @Nullable TextureRegion icon
        ){
            float stepDelta = 0f;
            boolean stepValid = false;
            if(!initialized){
                initialized = true;
                prevStored = stored;
                prevCapacity = capacity;
            }else{
                if(capacity > 1f && Math.abs(capacity - prevCapacity) <= 1f){
                    stepDelta = stored - prevStored;
                    stepValid = true;
                    dtBuf[head] = dt;
                    deltaEnergyBuf[head] = stepDelta;
                    head = (head + 1) % CAP;
                    if(count < CAP) count++;
                }else if(capacity <= 1f){
                    count = 0;
                    head = 0;
                }
                prevStored = stored;
                prevCapacity = capacity;
            }

            float windowDt = 0f;
            float windowDelta = 0f;
            for(int i = 0; i < count; i++){
                int idx = (head - 1 - i + CAP) % CAP;
                windowDt += dtBuf[idx];
                windowDelta += deltaEnergyBuf[idx];
                if(windowDt >= POWER_DRAIN_WINDOW_SEC){
                    break;
                }
            }

            float avgDrainPerSec = windowDt >= POWER_MIN_HISTORY_SEC ? (-windowDelta / windowDt) : 0f;
            float instantNetPerSec = scaledInPerSec - scaledOutPerSec;
            float scalePerSec = Math.max(scaledInPerSec, scaledOutPerSec);

            boolean isBlackout = satisfaction < 0.05f && scaledOutPerSec > 0.5f;
            boolean isBrownout = !isBlackout && stored <= 1f && ((satisfaction < 0.99f && scaledOutPerSec > 0.5f) || instantNetPerSec < -1f);
            boolean hasRealBatteryDrain = stored > 1f && avgDrainPerSec > 1f;
            float downSec = (isBlackout || isBrownout) ? 0f : (hasRealBatteryDrain ? stored / avgDrainPerSec : Float.POSITIVE_INFINITY);

            boolean stepNotDraining = capacity <= 1f || !stepValid || stepDelta >= -0.5f;
            boolean healthyNow = !isBlackout && !isBrownout && satisfaction >= 0.99f && instantNetPerSec >= -1f && stepNotDraining;

            if(!alerting){
                boolean trigger = isBlackout || isBrownout
                    || (hasRealBatteryDrain && (warnSec >= ForkQoL.POWER_ALERT_ALWAYS || (warnSec > 0 && downSec <= warnSec)));
                if(trigger){
                    alerting = true;
                    recoverySec = 0f;
                }
            }else{
                boolean safeNow;
                if(isBlackout || isBrownout){
                    safeNow = false;
                }else if(warnSec >= ForkQoL.POWER_ALERT_ALWAYS || warnSec <= 0){
                    safeNow = healthyNow;
                }else{
                    safeNow = healthyNow
                        || (avgDrainPerSec <= 1f && instantNetPerSec >= -1f)
                        || (hasRealBatteryDrain && downSec > warnSec * POWER_HYSTERESIS_MULT);
                }

                if(safeNow){
                    recoverySec += dt;
                    if(recoverySec >= POWER_RECOVERY_HOLD_SEC){
                        alerting = false;
                        recoverySec = 0f;
                    }
                }else{
                    recoverySec = 0f;
                }
            }

            if(!alerting) return null;

            float displayDrain = (isBlackout || isBrownout) ? Math.max(0f, -instantNetPerSec) : Math.max(0f, avgDrainPerSec);
            boolean stabilizing = !isBlackout && !isBrownout && !hasRealBatteryDrain;
            return new PowerNetworkSample(scalePerSec, displayDrain, downSec, isBlackout, stabilizing, worldX, worldY, icon);
        }
    }

    private final ObjectSet<String> activeBlockedOverlayKeys = new ObjectSet<>();
    private final ObjectSet<String> dismissedBlockedOverlayKeys = new ObjectSet<>();

    private final IntMap<PowerGraphTracker> powerTrackers = new IntMap<>();
    private final IntSeq staleTrackerIds = new IntSeq();
    private int powerPollGen = 0;
    private final Seq<PowerNetworkSample> powerCandidates = new Seq<>();
    private final Seq<PowerNetworkSample> powerQualified = new Seq<>();
    private final Seq<PowerCluster> powerClusters = new Seq<>();
    private final Seq<AlertEntry> existingPowerEntries = new Seq<>();
    private final int[] recentDestroyedBuildIds = new int[32];
    private int recentDestroyedIdx = 0;
    private final Seq<AlertEntry> pendingDestroyedClusters = new Seq<>();

    public SidebarAlerts(){
        java.util.Arrays.fill(recentDestroyedBuildIds, -1);
    }

    private boolean markDestroyedBuildSeen(int buildId){
        if(buildId <= 0) return true;
        for(int i = 0; i < recentDestroyedBuildIds.length; i++){
            if(recentDestroyedBuildIds[i] == buildId) return false;
        }
        recentDestroyedBuildIds[recentDestroyedIdx] = buildId;
        recentDestroyedIdx = (recentDestroyedIdx + 1) % recentDestroyedBuildIds.length;
        return true;
    }

    private void bumpLive(){
        liveVersion++;
    }

    private void bumpTimelineAndLive(){
        liveVersion++;
        timelineVersion++;
    }

    private void bumpForEntry(@Nullable AlertEntry e){
        if(e != null && e.trackerOnly){
            liveVersion++;
        }else{
            liveVersion++;
            timelineVersion++;
        }
    }

    public int liveVersion(){
        return liveVersion;
    }

    public int timelineVersion(){
        return timelineVersion;
    }

    public int version(){
        return liveVersion + timelineVersion;
    }

    public int collapsedVersion(){
        return liveVersion + collapsedVersion;
    }

    private static @Nullable String builtInRuleId(@Nullable AlertKind kind){
        if(kind == null) return null;
        return switch(kind){
            case coreAttack -> "builtin.coreAttack";
            case powerDeficit -> "builtin.powerDeficit";
            case coreItemEmpty -> "builtin.coreItemEmpty";
            case reactorExplosion -> "builtin.reactorExplosion";
            case blocksDestroyed -> "builtin.blocksDestroyed";
            case playerPing -> "builtin.playerPing";
            case serverOverlayBlocked -> "builtin.serverOverlayBlocked";
            case effectDedupEmergency -> "builtin.effectDedupEmergency";
            default -> null;
        };
    }

    public boolean hasVisibleCollapsed(){
        for(int i = 0; i < entries.size; i++){
            if(entries.get(i).isVisibleInCollapsed()) return true;
        }
        return false;
    }

    public void registerEvents(){
        if(eventsRegistered) return;
        eventsRegistered = true;
        rules.ensureLoaded();

        Events.on(WorldLoadEvent.class, e -> clear());
        Events.on(ResetEvent.class, e -> clear());
        Events.on(StateChangeEvent.class, e -> {
            if(e.to == State.menu){
                clear();
            }
        });

        Events.on(BuildDamageEvent.class, e -> {
            if(!ForkQoL.isLeftSidebarActive() || state == null || !state.isGame() || player == null) return;
            if(e.build instanceof CoreBlock.CoreBuild core && core.team == player.team()){
                recordCoreDamage(core.x, core.y);
                WatcherRules.WatcherRule r = rules.getBuiltIn(AlertKind.coreAttack);
                if(r == null || (rules.isRuleEffectivelyEnabled(r) && !r.triggered)){
                    updateCoreAttackState(player.team());
                }
            }
        });

        Events.on(BlockBuildBeginEvent.class, e -> {
            if(!ForkQoL.isLeftSidebarActive() || state == null || !state.isGame() || player == null || e.tile == null) return;
            Player actor = (e.unit != null && e.unit.isPlayer()) ? e.unit.getPlayer() : null;
            Block placed = null;
            int overwritten = 0;
            if(e.tile.build instanceof ConstructBlock.ConstructBuild cb){
                placed = cb.current;
                if(!e.breaking && cb.prevBuild != null){
                    overwritten = rules.evaluateOverwriteAtBegin(actor, e.tile, cb.current, cb.rotation, cb.prevBuild, e.team, clock.simNowMs());
                }
            }else if(!e.breaking){
                placed = e.tile.block();
            }
            rules.onPlayerBlockAction(this, actor, e.team, e.tile, placed, overwritten, e.breaking);
        });

        Events.on(BlockBuildEndEvent.class, e -> {
            if(!ForkQoL.isLeftSidebarActive() || state == null || !state.isGame() || player == null || e.tile == null) return;
            Player actor = (e.unit != null && e.unit.isPlayer()) ? e.unit.getPlayer() : null;
            rules.onPlayerPendingUpgradeResolved(this, actor, e.team, e.tile, e.breaking);
            if(e.breaking) return;
            rules.onPlayerBlockPlaced(actor, e.team, e.tile, clock.simNowMs());
            Block placed = e.tile.block();
            if(placed != null && placed.instantBuild){
                rules.onPlayerBlockAction(this, actor, e.team, e.tile, placed, 0, false);
            }
            if(e.tile.build instanceof mindustry.world.blocks.logic.LogicBlock.LogicBuild lb){
                rules.onPlayerProcessorAction(this, actor, e.team, lb);
            }
        });

        Events.on(DepositEvent.class, e -> {
            if(!ForkQoL.isLeftSidebarActive() || state == null || !state.isGame() || player == null || e.tile == null) return;
            rules.onPlayerDepositAction(this, e.player, e.tile, e.item);
        });

        Events.on(BuildRotateEvent.class, e -> {
            if(!ForkQoL.isLeftSidebarActive() || state == null || !state.isGame() || player == null || e.build == null) return;
            if(e.build.rotation == e.previous) return;
            Player actor = (e.unit != null && e.unit.isPlayer()) ? e.unit.getPlayer() : null;
            rules.onPlayerRotateAction(this, actor, e.build);
        });

        Events.on(ConfigEvent.class, e -> {
            if(!ForkQoL.isLeftSidebarActive() || state == null || !state.isGame() || player == null || e.tile == null) return;
            rules.onPlayerConfigAction(this, e.player, e.tile);
        });

        Events.on(BlockDestroyEvent.class, e -> {
            if(!ForkQoL.isLeftSidebarActive() || state == null || !state.isGame() || player == null || e.tile == null) return;
            Building build = e.tile.build;
            if(build == null || build.block instanceof ConstructBlock) return;

            if(build instanceof PowerGenerator.GeneratorBuild gb && state.rules.reactorExplosions && gb.shouldExplode()
                && build.block instanceof PowerGenerator pg && pg.explosionDamage > 0){
                boolean visible = build.team == player.team() || !build.inFogTo(player.team());
                if(visible){
                    recordReactorExplosion(build.block, build.x, build.y, build.team == player.team());
                }
                return;
            }

            if(build.team == player.team() && markDestroyedBuildSeen(build.id)){
                recordBlockDestroyed(build.block, build.x, build.y);
            }
        });

        Events.on(GeneratorPressureExplodeEvent.class, e -> {
            if(!ForkQoL.isLeftSidebarActive() || state == null || !state.isGame() || player == null || e.build == null) return;
            Building build = e.build;
            if(build.team == player.team() || !build.inFogTo(player.team())){
                recordReactorExplosion(build.block, build.x, build.y, build.team == player.team());
            }
        });
    }

    public void clear(){
        entries.clear();
        clock.reset();
        coreEmptyDetector.reset();
        coreDamageTimer = 0f;
        hasCoreAttackPos = false;
        activeBlockedOverlayKeys.clear();
        dismissedBlockedOverlayKeys.clear();
        powerTrackers.clear();
        powerPollGen = 0;
        pollTimer = 0f;
        java.util.Arrays.fill(recentDestroyedBuildIds, -1);
        recentDestroyedIdx = 0;
        pendingDestroyedClusters.clear();
        rules.onWorldReset();
        bumpTimelineAndLive();
    }

    public void onChatMessage(String rawMessage){
        rules.onChatMessage(rawMessage, this);
    }

    public AlertEntry upsertCustomStateAlert(String ruleId, Severity severity, String title, String detail, @Nullable TextureRegion icon, boolean hasLoc, float x, float y){
        return upsertCustomStateAlert(ruleId, severity, title, detail, icon, hasLoc, x, y, null, false);
    }

    public AlertEntry upsertCustomStateAlert(
        String ruleId,
        Severity severity,
        String title,
        String detail,
        @Nullable TextureRegion icon,
        boolean hasLoc,
        float x,
        float y,
        @Nullable Seq<MetricChip> chips,
        boolean trackerOnly
    ){
        WatcherRules.WatcherRule rule = rules.rules.find(r -> ruleId.equals(r.id));
        float entryScale = rule != null ? rule.scale() : 1.0f;
        Color entryColor = rule != null ? rule.resolveNotifColor() : null;
        for(int i = 0; i < entries.size; i++){
            AlertEntry e = entries.get(i);
            if(e.kind == AlertKind.customWatcher && e.persistentState && ruleId.equals(e.ruleId)){
                boolean chipsChanged = !sameChips(e.metricChips, chips);
                boolean colorChanged = (entryColor == null) != (e.accentColor == null)
                    || (entryColor != null && !entryColor.equals(e.accentColor));
                boolean changed = e.severity != severity || !title.equals(e.title) || !detail.equals(e.detail)
                    || e.icon != icon || e.hasLocation != hasLoc || e.trackerOnly != trackerOnly
                    || Math.abs(e.scale - entryScale) > 0.001f || chipsChanged || colorChanged;
                e.severity = severity;
                e.title = title;
                e.detail = detail;
                e.icon = icon;
                e.hasLocation = hasLoc;
                e.worldX = x;
                e.worldY = y;
                e.trackerOnly = trackerOnly;
                e.equalWidthIcons = chips != null && !chips.isEmpty();
                e.scale = entryScale;
                e.accentColor = entryColor;
                e.metricChips.clear();
                if(chips != null && !chips.isEmpty()) e.metricChips.addAll(chips);
                if(changed){
                    e.updatedMillis = clock.simNowMs();
                    bumpForEntry(e);
                }
                return e;
            }
        }
        AlertEntry e = new AlertEntry(nextId++, AlertKind.customWatcher, severity, true, clock.simNowMs());
        e.ruleId = ruleId;
        e.title = title;
        e.detail = detail;
        e.icon = icon;
        e.hasLocation = hasLoc;
        e.worldX = x;
        e.worldY = y;
        e.trackerOnly = trackerOnly;
        e.equalWidthIcons = chips != null && !chips.isEmpty();
        e.scale = entryScale;
        e.accentColor = entryColor;
        if(chips != null && !chips.isEmpty()) e.metricChips.addAll(chips);
        entries.add(e);
        bumpForEntry(e);
        return e;
    }

    private static boolean sameChips(Seq<MetricChip> a, @Nullable Seq<MetricChip> b){
        int bs = b == null ? 0 : b.size;
        if(a.size != bs) return false;
        for(int i = 0; i < a.size; i++){
            if(!a.get(i).sameAs(b.get(i))) return false;
        }
        return true;
    }

    public void removeCustomStateAlert(String ruleId){
        removeAlertsForRuleId(ruleId);
    }

    /** Removes every alert (persistent, tracker, or discrete) owned by {@code ruleId}. */
    public void removeAlertsForRuleId(@Nullable String ruleId){
        if(ruleId == null || ruleId.isEmpty()) return;
        boolean removedAny = false;
        boolean removedTimeline = false;
        for(int i = entries.size - 1; i >= 0; i--){
            AlertEntry e = entries.get(i);
            if(ruleId.equals(e.ruleId)){
                if(!e.trackerOnly) removedTimeline = true;
                entries.remove(i);
                removedAny = true;
            }
        }
        if(removedAny){
            if(removedTimeline) bumpTimelineAndLive();
            else bumpLive();
            collapsedVersion++;
        }
    }

    /**
     * Authoritative reconciliation: purges every active alert whose owning watcher rule
     * has been deleted, disabled, or muted via its parent group.
     */
    public void purgeOrphanedAndDisabledRules(WatcherRules ruleStore){
        if(ruleStore == null || entries.isEmpty()) return;
        boolean removedAny = false;
        boolean removedTimeline = false;
        for(int i = entries.size - 1; i >= 0; i--){
            AlertEntry e = entries.get(i);
            String rid = e.ruleId != null ? e.ruleId : builtInRuleId(e.kind);
            if(rid == null || rid.startsWith("test.")) continue;
            WatcherRules.WatcherRule owner = ruleStore.findRuleById(rid);
            boolean orphanOrDisabled = owner == null || !ruleStore.isRuleEffectivelyEnabled(owner)
                || (e.persistentState && !owner.actionNotify && !owner.isAlwaysTracker());
            if(orphanOrDisabled){
                if(!e.trackerOnly) removedTimeline = true;
                if(e.kind == AlertKind.powerDeficit) powerTrackers.clear();
                if(e.kind == AlertKind.serverOverlayBlocked) activeBlockedOverlayKeys.clear();
                entries.remove(i);
                removedAny = true;
            }
        }
        if(removedAny){
            if(removedTimeline) bumpTimelineAndLive();
            else bumpLive();
            collapsedVersion++;
        }
    }

    public void recordCustomEventAlert(String ruleId, Severity severity, String title, String detail, @Nullable TextureRegion icon, boolean hasLoc, float x, float y){
        recordCustomEventAlert(ruleId, severity, title, detail, icon, hasLoc, x, y, WatcherRules.CombineMode.always, 60f, null);
    }

    /** Propagates edited visual settings (color, scale) from a saved rule to any live entries it owns. */
    public void syncRuleVisuals(@Nullable WatcherRules.WatcherRule rule){
        if(rule == null || rule.id == null || rule.id.isEmpty()) return;
        float sc = rule.scale();
        Color col = rule.resolveNotifColor();
        boolean touchedLive = false;
        boolean touchedTimeline = false;
        for(int i = 0; i < entries.size; i++){
            AlertEntry e = entries.get(i);
            if(rule.id.equals(e.ruleId)){
                e.scale = sc;
                e.accentColor = col;
                if(e.persistentState) touchedLive = true;
                else touchedTimeline = true;
            }
        }
        if(touchedLive || touchedTimeline){
            if(touchedTimeline) bumpTimelineAndLive();
            else{
                liveVersion++;
                collapsedVersion++;
            }
        }
    }

    public void recordCustomEventAlert(
        String ruleId,
        Severity severity,
        String title,
        String detail,
        @Nullable TextureRegion icon,
        boolean hasLoc,
        float x,
        float y,
        WatcherRules.CombineMode combineMode,
        float combineParam,
        @Nullable String sourceKey
    ){
        recordCustomEventAlert(ruleId, severity, title, detail, icon, hasLoc, x, y, combineMode, combineParam, sourceKey, null);
    }

    public void recordCustomEventAlert(
        String ruleId,
        Severity severity,
        String title,
        String detail,
        @Nullable TextureRegion icon,
        boolean hasLoc,
        float x,
        float y,
        WatcherRules.CombineMode combineMode,
        float combineParam,
        @Nullable String sourceKey,
        @Nullable Color overrideAccentColor
    ){
        WatcherRules.WatcherRule rule = rules.rules.find(r -> ruleId.equals(r.id));
        float entryScale = rule != null ? rule.scale() : 1.0f;
        Color entryAccent = overrideAccentColor != null ? overrideAccentColor : (rule != null ? rule.resolveNotifColor() : null);
        long now = clock.simNowMs();
        AlertEntry existing = findCombinableAlert(AlertKind.customWatcher, ruleId, combineMode, combineParam, sourceKey, hasLoc, x, y, now);
        if(existing != null){
            existing.count++;
            existing.title = existing.count > 1 ? title + " \u00D7" + existing.count : title;
            existing.detail = detail;
            existing.severity = severity;
            existing.accentColor = entryAccent;
            existing.scale = entryScale;
            if(icon != null) existing.icon = icon;
            if(hasLoc){
                existing.hasLocation = true;
                existing.worldX = x;
                existing.worldY = y;
            }
            if(sourceKey != null && !sourceKey.isEmpty()){
                existing.actorName = sourceKey;
            }
            refreshEventEntryToBottom(existing, now);
            bumpTimelineAndLive();
            return;
        }
        AlertEntry e = new AlertEntry(nextId++, AlertKind.customWatcher, severity, false, now);
        e.triggeredMillis = nextTriggerMillis();
        e.ruleId = ruleId;
        e.accentColor = entryAccent;
        e.count = 1;
        e.actorName = sourceKey;
        e.title = title;
        e.detail = detail;
        e.icon = icon;
        e.scale = entryScale;
        e.hasLocation = hasLoc;
        e.worldX = x;
        e.worldY = y;
        entries.add(e);
        bumpTimelineAndLive();
    }

    private @Nullable AlertEntry findCombinableAlert(
        AlertKind kind,
        @Nullable String ruleId,
        WatcherRules.CombineMode mode,
        float param,
        @Nullable String sourceKey,
        boolean hasLoc,
        float x,
        float y,
        long nowMillis
    ){
        if(mode == WatcherRules.CombineMode.never) return null;
        float radTiles = param > 0f ? param : 14f;
        float radSq = (radTiles * Vars.tilesize) * (radTiles * Vars.tilesize);
        long windowMs = (long)(Math.max(1f, param) * 1000f);

        for(int i = entries.size - 1; i >= 0; i--){
            AlertEntry e = entries.get(i);
            if(e.persistentState || e.kind != kind) continue;
            if(ruleId != null && !ruleId.equals(e.ruleId)) continue;
            boolean match = switch(mode){
                case never -> false;
                case always -> true;
                case sameSource -> (sourceKey != null && !sourceKey.isEmpty()) ? sourceKey.equals(e.actorName) : true;
                case nearby -> hasLoc && (nowMillis - e.updatedMillis <= NEARBY_COMBINE_WINDOW_MS)
                    && e.isWithinClusterRadius(x, y, radTiles * Vars.tilesize, radSq);
                case withinTime -> nowMillis - e.updatedMillis <= windowMs;
            };
            if(match) return e;
        }
        return null;
    }

    private void fireBuiltInExtraActions(AlertKind kind, String title, String detail, @Nullable TextureRegion icon, boolean hasLoc, float x, float y){
        WatcherRules.WatcherRule r = rules.getBuiltIn(kind);
        if(r == null) return;
        rules.executeActions(r, this, title, detail, icon, false, hasLoc, x, y, null);
    }

    private Severity resolveBuiltInSeverity(AlertKind kind, Severity fallback){
        WatcherRules.WatcherRule r = rules.getBuiltIn(kind);
        if(r != null && !r.triggerType.isSystemOnly() && r.notifySeverity != null){
            return r.notifySeverity;
        }
        return fallback;
    }

    private String resolveBuiltInTitle(AlertKind kind, String defaultName, String contextualTitle){
        WatcherRules.WatcherRule r = rules.getBuiltIn(kind);
        if(r != null && !r.triggerType.isSystemOnly() && r.name != null){
            String trimmed = r.name.trim();
            if(!trimmed.isEmpty() && !trimmed.equals(defaultName)){
                return trimmed;
            }
        }
        return contextualTitle;
    }

    public void removeAlertsForKind(@Nullable AlertKind kind){
        if(kind == null) return;
        boolean removed = false;
        for(int i = entries.size - 1; i >= 0; i--){
            if(entries.get(i).kind == kind){
                entries.remove(i);
                removed = true;
            }
        }
        if(kind == AlertKind.powerDeficit){
            powerTrackers.clear();
        }else if(kind == AlertKind.serverOverlayBlocked){
            activeBlockedOverlayKeys.clear();
        }
        WatcherRules.WatcherRule r = rules.getBuiltIn(kind);
        if(r != null && r.triggered){
            r.triggered = false;
            rules.bumpVersion();
        }
        if(removed){
            bumpTimelineAndLive();
            collapsedVersion++;
        }
    }

    public int activeCount(){
        return entries.size;
    }

    public int alertBadgeCount(){
        int count = 0;
        for(int i = 0; i < entries.size; i++){
            if(!entries.get(i).trackerOnly) count++;
        }
        return count;
    }

    public boolean hasCritical(){
        for(int i = 0; i < entries.size; i++){
            AlertEntry e = entries.get(i);
            if(!e.trackerOnly && e.severity == Severity.critical) return true;
        }
        return false;
    }

    public int dismissibleCount(){
        int n = 0;
        for(int i = 0; i < entries.size; i++){
            if(!entries.get(i).persistentState || entries.get(i).kind == AlertKind.coreItemEmpty){
                n++;
            }
        }
        return n;
    }

    public void dismiss(int id){
        for(int i = 0; i < entries.size; i++){
            AlertEntry e = entries.get(i);
            if(e.id == id){
                if(e.kind == AlertKind.serverOverlayBlocked){
                    dismissedBlockedOverlayKeys.addAll(activeBlockedOverlayKeys);
                    activeBlockedOverlayKeys.clear();
                }
                entries.remove(i);
                bumpForEntry(e);
                return;
            }
        }
    }

    public void clearDismissible(){
        boolean changed = false;
        for(int i = entries.size - 1; i >= 0; i--){
            AlertEntry e = entries.get(i);
            if(!e.persistentState || e.kind == AlertKind.coreItemEmpty){
                if(e.kind == AlertKind.serverOverlayBlocked){
                    dismissedBlockedOverlayKeys.addAll(activeBlockedOverlayKeys);
                    activeBlockedOverlayKeys.clear();
                }
                entries.remove(i);
                changed = true;
            }
        }
        if(changed) bumpTimelineAndLive();
    }

    public static boolean isHighValueBlock(@Nullable Block block){
        if(block == null) return false;
        if(block instanceof CoreBlock || block instanceof PowerGenerator) return true;
        if(block instanceof Turret && block.size >= 3) return true;
        return block.size >= 3;
    }

    public static int blockImportance(@Nullable Block block){
        if(block == null) return 0;
        if(block instanceof CoreBlock) return 100;
        if(block instanceof PowerGenerator pg && pg.explosionDamage > 0) return 90;
        if(block instanceof PowerGenerator) return 60;
        if(block instanceof Turret) return 40 + block.size * 5;
        return 10 + block.size * 5;
    }

    public void recordCoreDamage(float x, float y){
        coreDamageTimer = 8f;
        lastCoreAttackX = x;
        lastCoreAttackY = y;
        hasCoreAttackPos = true;
    }

    public void recordBlockDestroyed(@Nullable Block block, float x, float y){
        WatcherRules.WatcherRule rule = rules.getBuiltIn(AlertKind.blocksDestroyed);
        if(rule != null && !rules.isRuleEffectivelyEnabled(rule)) return;
        int score = blockImportance(block);
        Severity sev = resolveBuiltInSeverity(AlertKind.blocksDestroyed, Severity.warning);
        String defaultTitle = block != null ? block.localizedName : "Block";
        String title = resolveBuiltInTitle(AlertKind.blocksDestroyed, "Blocks Destroyed", defaultTitle);
        TextureRegion icon = block != null ? block.uiIcon : null;
        WatcherRules.CombineMode mode = rule != null ? rule.combineMode : WatcherRules.CombineMode.nearby;
        float param = rule != null ? rule.combineParam : 14f;
        int gtThreshold = rule != null ? Math.max(0, Math.round(rule.triggerValue)) : 10;
        long now = clock.simNowMs();

        if(rule == null || rule.actionNotify){
            AlertEntry cluster = findCombinableAlert(AlertKind.blocksDestroyed, null, mode, param, null, true, x, y, now);
            if(cluster != null){
                cluster.count++;
                cluster.severity = sev;
                cluster.worldX = (cluster.worldX * (cluster.count - 1) + x) / cluster.count;
                cluster.worldY = (cluster.worldY * (cluster.count - 1) + y) / cluster.count;
                cluster.addClusterPoint(x, y);
                if(score >= cluster.bestBlockScore){
                    cluster.bestBlockScore = score;
                    cluster.icon = icon != null ? icon : cluster.icon;
                    cluster.title = resolveBuiltInTitle(AlertKind.blocksDestroyed, "Blocks Destroyed", block != null ? block.localizedName : "Blocks");
                }
                cluster.detail = cluster.count + " destroyed";
                refreshEventEntryToBottom(cluster, now);
                bumpTimelineAndLive();
                return;
            }
        }

        // Accumulate destroyed blocks in a pending cluster until count > gtThreshold
        AlertEntry promoted = null;
        if(gtThreshold > 0){
            long expireMs = mode == WatcherRules.CombineMode.withinTime
                ? (long)(Math.max(1f, param) * 1000f)
                : NEARBY_COMBINE_WINDOW_MS;
            float radPx = (param > 0f ? param : 14f) * Vars.tilesize;
            float radSq = radPx * radPx;

            AlertEntry pending = null;
            for(int i = pendingDestroyedClusters.size - 1; i >= 0; i--){
                AlertEntry p = pendingDestroyedClusters.get(i);
                if(now - p.updatedMillis > expireMs){
                    pendingDestroyedClusters.remove(i);
                    continue;
                }
                boolean matches = switch(mode){
                    case always -> true;
                    case withinTime -> true;
                    case nearby -> p.isWithinClusterRadius(x, y, radPx, radSq);
                    case sameSource -> true;
                    case never -> true;
                };
                if(matches){
                    pending = p;
                    break;
                }
            }

            if(pending == null){
                pending = new AlertEntry(0, AlertKind.blocksDestroyed, sev, false, now);
                pending.hasLocation = true;
                pending.worldX = x;
                pending.worldY = y;
                pending.addClusterPoint(x, y);
                pending.count = 1;
                pending.bestBlockScore = score;
                pending.icon = icon;
                pending.title = title;
                pendingDestroyedClusters.add(pending);
            }else{
                pending.count++;
                pending.updatedMillis = now;
                pending.worldX = (pending.worldX * (pending.count - 1) + x) / pending.count;
                pending.worldY = (pending.worldY * (pending.count - 1) + y) / pending.count;
                pending.addClusterPoint(x, y);
                if(score >= pending.bestBlockScore){
                    pending.bestBlockScore = score;
                    pending.icon = icon != null ? icon : pending.icon;
                    pending.title = resolveBuiltInTitle(AlertKind.blocksDestroyed, "Blocks Destroyed", block != null ? block.localizedName : "Blocks");
                }
            }

            if(pending.count <= gtThreshold){
                return;
            }
            pendingDestroyedClusters.remove(pending, true);
            promoted = pending;
        }

        int finalCount = promoted != null ? promoted.count : 1;
        String finalTitle = promoted != null ? promoted.title : title;
        TextureRegion finalIcon = promoted != null ? promoted.icon : icon;
        float finalX = promoted != null ? promoted.worldX : x;
        float finalY = promoted != null ? promoted.worldY : y;
        String finalDetail = finalCount > 1 ? (finalCount + " destroyed") : "Destroyed";

        if(rule != null && !rule.actionNotify){
            fireBuiltInExtraActions(AlertKind.blocksDestroyed, finalTitle, finalDetail, finalIcon, true, finalX, finalY);
            return;
        }

        AlertEntry e = new AlertEntry(nextId++, AlertKind.blocksDestroyed, sev, false, now);
        e.triggeredMillis = nextTriggerMillis();
        e.ruleId = builtInRuleId(AlertKind.blocksDestroyed);
        e.scale = rule != null ? rule.scale() : 1.0f;
        e.hasLocation = true;
        e.worldX = finalX;
        e.worldY = finalY;
        if(promoted != null && !promoted.clusterPoints.isEmpty()){
            for(int i = 0; i < promoted.clusterPoints.size; i += 2){
                e.addClusterPoint(promoted.clusterPoints.get(i), promoted.clusterPoints.get(i + 1));
            }
        }else{
            e.addClusterPoint(x, y);
        }
        e.count = finalCount;
        e.bestBlockScore = promoted != null ? promoted.bestBlockScore : score;
        e.icon = finalIcon;
        e.title = finalTitle;
        e.detail = finalDetail;
        entries.add(e);
        bumpTimelineAndLive();
        fireBuiltInExtraActions(AlertKind.blocksDestroyed, e.title, e.detail, e.icon, true, finalX, finalY);
    }

    public void recordReactorExplosion(@Nullable Block block, float x, float y, boolean allied){
        WatcherRules.WatcherRule rule = rules.getBuiltIn(AlertKind.reactorExplosion);
        if(rule != null && !rules.isRuleEffectivelyEnabled(rule)) return;
        Severity sev = resolveBuiltInSeverity(AlertKind.reactorExplosion, Severity.critical);
        String defaultTitle = block != null ? block.localizedName : "Reactor";
        String title = resolveBuiltInTitle(AlertKind.reactorExplosion, "Reactor Explosion", defaultTitle);
        String detail = allied ? "Exploded" : "Enemy exploded";
        TextureRegion icon = block != null ? block.uiIcon : null;
        if(rule != null && !rule.actionNotify){
            fireBuiltInExtraActions(AlertKind.reactorExplosion, title, detail, icon, true, x, y);
            return;
        }
        WatcherRules.CombineMode mode = rule != null ? rule.combineMode : WatcherRules.CombineMode.nearby;
        float param = rule != null ? rule.combineParam : 14f;
        long now = clock.simNowMs();
        AlertEntry cluster = findCombinableAlert(AlertKind.reactorExplosion, null, mode, param, null, true, x, y, now);
        if(cluster != null){
            cluster.count++;
            cluster.severity = sev;
            cluster.worldX = (cluster.worldX * (cluster.count - 1) + x) / cluster.count;
            cluster.worldY = (cluster.worldY * (cluster.count - 1) + y) / cluster.count;
            cluster.addClusterPoint(x, y);
            cluster.title = resolveBuiltInTitle(AlertKind.reactorExplosion, "Reactor Explosion", "Reactor") + " \u00D7" + cluster.count;
            cluster.detail = detail;
            refreshEventEntryToBottom(cluster, now);
            bumpTimelineAndLive();
            return;
        }

        AlertEntry e = new AlertEntry(nextId++, AlertKind.reactorExplosion, sev, false, now);
        e.triggeredMillis = nextTriggerMillis();
        e.ruleId = builtInRuleId(AlertKind.reactorExplosion);
        e.scale = rule != null ? rule.scale() : 1.0f;
        e.hasLocation = true;
        e.worldX = x;
        e.worldY = y;
        e.addClusterPoint(x, y);
        e.count = 1;
        e.bestBlockScore = blockImportance(block);
        e.icon = icon;
        e.title = title;
        e.detail = detail;
        entries.add(e);
        bumpTimelineAndLive();
        fireBuiltInExtraActions(AlertKind.reactorExplosion, e.title, e.detail, e.icon, true, x, y);
    }

    public void tickCollapsedEventAlerts(float dt){
        if(entries.isEmpty()) return;
        boolean expiredAny = false;
        for(int i = 0; i < entries.size; i++){
            AlertEntry e = entries.get(i);
            if(!e.persistentState && e.collapsedRemainingSec > 0f){
                e.collapsedRemainingSec -= dt;
                if(e.collapsedRemainingSec <= 0f){
                    e.collapsedRemainingSec = 0f;
                    expiredAny = true;
                }
            }
        }
        if(expiredAny){
            collapsedVersion++;
        }
    }

    public void pruneStalePings(long nowMillis){
        if(entries.isEmpty()) return;
        boolean removed = false;
        for(int i = entries.size - 1; i >= 0; i--){
            AlertEntry e = entries.get(i);
            if(e.kind == AlertKind.playerPing && nowMillis - e.updatedMillis >= PING_EXPIRE_MS){
                entries.remove(i);
                removed = true;
            }
        }
        if(removed){
            bumpTimelineAndLive();
            collapsedVersion++;
        }
    }

    public void updateEffectDedupState(boolean emergencyActive, int pressurePct){
        WatcherRules.WatcherRule r = rules.getBuiltIn(AlertKind.effectDedupEmergency);
        boolean enabled = r == null || rules.isRuleEffectivelyEnabled(r);
        if(emergencyActive && enabled){
            if(r != null && !r.triggered){
                r.triggered = true;
                rules.bumpVersion();
            }
            upsertStateEntry(AlertKind.effectDedupEmergency, Severity.warning, "Effect Dedup", "Emergency \u00B7 " + Math.max(0, pressurePct) + "%", null, false, 0f, 0f);
        }else{
            if(r != null && r.triggered){
                r.triggered = false;
                rules.bumpVersion();
            }
            removeStateEntry(AlertKind.effectDedupEmergency);
        }
    }

    public void pruneExpiredHistory(long nowMillis, int retentionMinutes){
        if(entries.isEmpty() || retentionMinutes <= 0 || retentionMinutes >= ForkQoL.ALERT_HISTORY_FOREVER) return;
        long maxAgeMs = retentionMinutes * 60_000L;
        boolean removed = false;
        for(int i = entries.size - 1; i >= 0; i--){
            AlertEntry e = entries.get(i);
            if(!e.persistentState && nowMillis - e.updatedMillis > maxAgeMs){
                if(e.kind == AlertKind.serverOverlayBlocked){
                    activeBlockedOverlayKeys.clear();
                }
                entries.remove(i);
                removed = true;
            }
        }
        if(removed){
            bumpTimelineAndLive();
        }
    }

    public void update(float deltaSeconds){
        if(state == null || !state.isGame() || player == null || player.team() == null) return;
        float dt = clock.advance(deltaSeconds, state.isPaused());
        if(dt <= 0f) return;

        if(coreDamageTimer > 0f){
            coreDamageTimer = Math.max(0f, coreDamageTimer - dt);
        }
        tickCollapsedEventAlerts(dt);
        pollTimer += dt;
        if(pollTimer < 0.35f) return;
        float pollDt = Mathf.clamp(pollTimer, 0.05f, 2.0f);
        pollTimer = 0f;

        Team team = player.team();
        long simNow = clock.simNowMs();
        pruneStalePings(simNow);
        updateEffectDedupState(Effect.isDynamicEmergencySustained(), Math.round(Effect.dynamicPressure() * 100f));
        updateCoreAttackState(team);
        updatePowerState(team, pollDt);

        CoreBlock.CoreBuild core = team.core();
        if(core != null && core.items != null){
            updateCoreItemsState(core.items, core.x, core.y, core.block != null ? core.block.uiIcon : null, core.storageCapacity);
        }

        rules.poll(pollDt, this);
        pruneExpiredHistory(simNow, ForkQoL.alertHistoryMin);
    }

    private void updateCoreAttackState(Team team){
        WatcherRules.WatcherRule r = rules.getBuiltIn(AlertKind.coreAttack);
        if(r != null && !rules.isRuleEffectivelyEnabled(r)){
            if(r.triggered){
                r.triggered = false;
                rules.bumpVersion();
            }
            removeStateEntry(AlertKind.coreAttack);
            return;
        }
        boolean threatened = coreDamageTimer > 0f;
        float tx = lastCoreAttackX, ty = lastCoreAttackY;
        boolean hasLoc = hasCoreAttackPos;
        CoreBlock.CoreBuild refCore = team.core();

        if(!threatened && team.cores() != null){
            float threatRad = 24f * Vars.tilesize;
            for(int i = 0; i < team.cores().size; i++){
                CoreBlock.CoreBuild c = team.cores().get(i);
                if(c == null || !c.isValid()) continue;
                Unit enemy = Units.closestEnemy(team, c.x, c.y, threatRad, u -> true);
                if(enemy != null){
                    threatened = true;
                    tx = c.x;
                    ty = c.y;
                    hasLoc = true;
                    refCore = c;
                    break;
                }
            }
        }

        if(threatened && refCore != null){
            boolean rising = r != null && !r.triggered;
            if(r != null && !r.triggered){
                r.triggered = true;
                rules.bumpVersion();
            }
            Severity sev = resolveBuiltInSeverity(AlertKind.coreAttack, Severity.critical);
            String title = resolveBuiltInTitle(AlertKind.coreAttack, "Core Under Attack", "Under Attack");
            String hp = Math.round(refCore.health) + "/" + Math.round(refCore.maxHealth) + " HP";
            if(r == null || r.actionNotify){
                upsertStateEntry(AlertKind.coreAttack, sev, title, hp, refCore.block.uiIcon, hasLoc, tx, ty);
            }else{
                removeStateEntry(AlertKind.coreAttack);
            }
            if(rising){
                fireBuiltInExtraActions(AlertKind.coreAttack, title, hp, refCore.block.uiIcon, hasLoc, tx, ty);
            }
        }else{
            if(r != null && r.triggered){
                r.triggered = false;
                rules.bumpVersion();
            }
            removeStateEntry(AlertKind.coreAttack);
        }
    }

    private void updatePowerState(Team team, float pollDt){
        WatcherRules.WatcherRule r = rules.getBuiltIn(AlertKind.powerDeficit);
        if(r != null && !rules.isRuleEffectivelyEnabled(r)){
            powerTrackers.clear();
            if(r.triggered){
                r.triggered = false;
                rules.bumpVersion();
            }
            removeStateEntry(AlertKind.powerDeficit);
            return;
        }
        powerCandidates.clear();
        if(Groups.powerGraph == null){
            powerTrackers.clear();
            updatePowerClusters(powerCandidates, 0f);
            return;
        }

        powerPollGen++;
        float largestScale = 0f;
        for(var up : Groups.powerGraph){
            PowerGraph g = up.graph();
            if(g == null || g.all.size <= 1) continue;
            Building first = g.all.first();
            if(first == null || first.team != team) continue;

            float scaledInPerSec = g.getLastScaledPowerIn() * 60f;
            float scaledOutPerSec = g.getLastScaledPowerOut() * 60f;
            float scale = Math.max(scaledInPerSec, scaledOutPerSec);
            if(scale > largestScale) largestScale = scale;

            int gid = g.getID();
            PowerGraphTracker tracker = powerTrackers.get(gid);
            if(tracker == null){
                tracker = new PowerGraphTracker();
                powerTrackers.put(gid, tracker);
            }
            tracker.lastSeenGen = powerPollGen;

            Building anchor = !g.consumers.isEmpty() ? g.consumers.first()
                : (!g.producers.isEmpty() ? g.producers.first() : first);
            if(anchor == null) continue;

            PowerNetworkSample sample = tracker.updateAndEvaluate(
                pollDt,
                g.getLastPowerStored(),
                g.getLastCapacity(),
                scaledInPerSec,
                scaledOutPerSec,
                g.getSatisfaction(),
                ForkQoL.powerAlertWarnSec,
                anchor.x,
                anchor.y,
                anchor.block != null ? anchor.block.uiIcon : null
            );
            if(sample != null){
                powerCandidates.add(sample);
            }
        }

        staleTrackerIds.clear();
        for(var entry : powerTrackers.entries()){
            if(entry.value.lastSeenGen != powerPollGen){
                staleTrackerIds.add(entry.key);
            }
        }
        for(int i = 0; i < staleTrackerIds.size; i++){
            powerTrackers.remove(staleTrackerIds.get(i));
        }

        updatePowerClusters(powerCandidates, largestScale);
    }

    public void updatePowerClusters(Seq<PowerNetworkSample> candidates, float largestScale){
        powerQualified.clear();
        powerClusters.clear();

        float minScale = Math.max(POWER_MIN_ABS_PER_SEC, largestScale * POWER_MIN_RATIO_OF_MAIN);
        for(int i = 0; i < candidates.size; i++){
            PowerNetworkSample s = candidates.get(i);
            if(s != null && s.scalePerSec >= minScale){
                powerQualified.add(s);
            }
        }

        powerQualified.sort((a, b) -> {
            int cmp = Float.compare(b.scalePerSec, a.scalePerSec);
            if(cmp != 0) return cmp;
            if(a.blackout != b.blackout) return a.blackout ? -1 : 1;
            return Float.compare(a.downSec, b.downSec);
        });

        for(int i = 0; i < powerQualified.size; i++){
            PowerNetworkSample s = powerQualified.get(i);
            PowerCluster target = null;
            for(int j = 0; j < powerClusters.size; j++){
                PowerCluster c = powerClusters.get(j);
                if(Mathf.dst2(c.worldX, c.worldY, s.worldX, s.worldY) <= POWER_CLUSTER_RADIUS_SQ){
                    target = c;
                    break;
                }
            }
            if(target != null){
                target.gridCount++;
                target.totalScale += s.scalePerSec;
                target.totalDrainPerSec += Math.max(0f, s.drainPerSec);
                target.minDownSec = Math.min(target.minDownSec, s.downSec);
                target.blackout |= s.blackout;
                target.allStabilizing &= s.stabilizing;
            }else{
                PowerCluster c = new PowerCluster();
                c.gridCount = 1;
                c.totalScale = s.scalePerSec;
                c.totalDrainPerSec = Math.max(0f, s.drainPerSec);
                c.minDownSec = s.downSec;
                c.blackout = s.blackout;
                c.allStabilizing = s.stabilizing;
                c.worldX = s.worldX;
                c.worldY = s.worldY;
                c.icon = s.icon;
                powerClusters.add(c);
            }
        }

        powerClusters.sort((a, b) -> {
            int cmp = Float.compare(b.totalScale, a.totalScale);
            if(cmp != 0) return cmp;
            if(a.blackout != b.blackout) return a.blackout ? -1 : 1;
            return Float.compare(a.minDownSec, b.minDownSec);
        });

        if(powerClusters.size > MAX_POWER_ALERTS){
            powerClusters.truncate(MAX_POWER_ALERTS);
        }

        WatcherRules.WatcherRule pwrRule = rules.getBuiltIn(AlertKind.powerDeficit);
        boolean hasClusters = !powerClusters.isEmpty();
        boolean pwrRising = pwrRule != null && !pwrRule.triggered && hasClusters;
        if(pwrRule != null && pwrRule.triggered != hasClusters){
            pwrRule.triggered = hasClusters;
            rules.bumpVersion();
        }
        boolean notifyPower = pwrRule == null || pwrRule.actionNotify;

        existingPowerEntries.clear();
        for(int i = 0; i < entries.size; i++){
            AlertEntry e = entries.get(i);
            if(e.kind == AlertKind.powerDeficit){
                existingPowerEntries.add(e);
            }
        }

        boolean changed = false;
        String primaryTitle = "";
        String primaryDetail = "";
        if(notifyPower){
            for(int i = 0; i < powerClusters.size; i++){
                PowerCluster c = powerClusters.get(i);
                Severity sev = (pwrRule != null && pwrRule.notifySeverity != Severity.warning)
                    ? pwrRule.notifySeverity
                    : (c.blackout ? Severity.critical : Severity.warning);
                String defaultTitle = (c.blackout ? "Blackout" : "Deficit")
                    + (c.gridCount > 1 ? " \u00D7" + c.gridCount : "");
                String title = resolveBuiltInTitle(AlertKind.powerDeficit, "Power Deficit", defaultTitle);
                String detail;
                if(c.blackout){
                    detail = (c.totalDrainPerSec > 0.5f ? "-" + formatPowerRate(c.totalDrainPerSec) : "0") + "/s";
                }else if(c.minDownSec <= 0.5f){
                    detail = "Down" + (c.totalDrainPerSec > 0.5f ? " \u00B7 -" + formatPowerRate(c.totalDrainPerSec) + "/s" : "");
                }else if(Float.isFinite(c.minDownSec)){
                    detail = "Down " + formatDuration(c.minDownSec)
                        + (c.totalDrainPerSec > 0.5f ? " \u00B7 -" + formatPowerRate(c.totalDrainPerSec) + "/s" : "");
                }else{
                    detail = "Stabilizing";
                }
                if(i == 0){
                    primaryTitle = title;
                    primaryDetail = detail;
                }

                if(i < existingPowerEntries.size){
                    AlertEntry e = existingPowerEntries.get(i);
                    boolean escalated = (sev == Severity.critical && e.severity != Severity.critical) || c.gridCount > e.count;
                    if(e.severity != sev || !title.equals(e.title) || !detail.equals(e.detail) || e.icon != c.icon || !e.hasLocation){
                        changed = true;
                        e.updatedMillis = clock.simNowMs();
                    }
                    if(escalated){
                        e.triggerFlash(clock.uiNowMs());
                    }
                    e.severity = sev;
                    e.title = title;
                    e.detail = detail;
                    e.icon = c.icon;
                    e.hasLocation = true;
                    e.worldX = c.worldX;
                    e.worldY = c.worldY;
                    e.count = c.gridCount;
                    e.ruleId = builtInRuleId(AlertKind.powerDeficit);
                    e.scale = pwrRule != null ? pwrRule.scale() : 1.0f;
                }else{
                    AlertEntry e = new AlertEntry(nextId++, AlertKind.powerDeficit, sev, true, clock.simNowMs());
                    e.ruleId = builtInRuleId(AlertKind.powerDeficit);
                    e.scale = pwrRule != null ? pwrRule.scale() : 1.0f;
                    e.title = title;
                    e.detail = detail;
                    e.icon = c.icon;
                    e.hasLocation = true;
                    e.worldX = c.worldX;
                    e.worldY = c.worldY;
                    e.count = c.gridCount;
                    entries.add(e);
                    changed = true;
                }
            }

            for(int i = existingPowerEntries.size - 1; i >= powerClusters.size; i--){
                entries.remove(existingPowerEntries.get(i), true);
                changed = true;
            }
        }else if(!existingPowerEntries.isEmpty()){
            for(int i = existingPowerEntries.size - 1; i >= 0; i--){
                entries.remove(existingPowerEntries.get(i), true);
                changed = true;
            }
        }

        if(changed){
            bumpTimelineAndLive();
        }
        if(pwrRising && hasClusters){
            PowerCluster first = powerClusters.first();
            String t = primaryTitle.isEmpty() ? resolveBuiltInTitle(AlertKind.powerDeficit, "Power Deficit", first.blackout ? "Blackout" : "Deficit") : primaryTitle;
            String d = primaryDetail.isEmpty() ? (first.totalDrainPerSec > 0.5f ? "-" + formatPowerRate(first.totalDrainPerSec) + "/s" : "Deficit") : primaryDetail;
            fireBuiltInExtraActions(AlertKind.powerDeficit, t, d, first.icon, true, first.worldX, first.worldY);
        }
    }

    public static String formatAgo(long elapsedMillis){
        long sec = Math.max(0L, elapsedMillis / 1000L);
        if(sec < 60L) return sec + "s ago";
        long mins = sec / 60L;
        if(mins < 60L) return mins + "m ago";
        long hours = mins / 60L;
        return hours + "h ago";
    }

    public static String formatDuration(float seconds){
        int total = Math.max(0, Math.round(seconds));
        if(total < 60) return total + "s";
        int mins = total / 60;
        int secs = total % 60;
        if(mins < 60){
            return secs > 0 ? mins + "m " + secs + "s" : mins + "m";
        }
        int hours = mins / 60;
        int remMins = mins % 60;
        return remMins > 0 ? hours + "h " + remMins + "m" : hours + "h";
    }

    private static String formatPowerRate(float perSec){
        if(perSec >= 1000f){
            return Strings.autoFixed(perSec / 1000f, 1) + "k";
        }
        return Strings.autoFixed(perSec, 0);
    }

    public void updateCoreItemsState(ItemModule items, float coreX, float coreY){
        updateCoreItemsState(items, coreX, coreY, null, 0);
    }

    public void updateCoreItemsState(ItemModule items, float coreX, float coreY, @Nullable TextureRegion coreIcon){
        updateCoreItemsState(items, coreX, coreY, coreIcon, 0);
    }

    public void updateCoreItemsState(ItemModule items, float coreX, float coreY, @Nullable TextureRegion coreIcon, int coreCapacity){
        if(items == null || content == null) return;

        long now = clock.simNowMs();
        coreEmptyDetector.pollEmptied(items, coreCapacity, now, emptiedItemsScratch);
        if(emptiedItemsScratch.isEmpty()) return;

        WatcherRules.WatcherRule emptyRule = rules.getBuiltIn(AlertKind.coreItemEmpty);
        if(emptyRule != null && !rules.isRuleEffectivelyEnabled(emptyRule)) return;

        Severity sev = resolveBuiltInSeverity(AlertKind.coreItemEmpty, Severity.warning);
        String title = resolveBuiltInTitle(AlertKind.coreItemEmpty, "Core Item Empty", "Empty");
        String newDetail = formatItemListDetail(emptiedItemsScratch);
        TextureRegion icon = coreIcon != null ? coreIcon : (mindustry.content.Blocks.coreShard != null ? mindustry.content.Blocks.coreShard.uiIcon : null);

        if(emptyRule == null || emptyRule.actionNotify){
            WatcherRules.CombineMode mode = emptyRule != null ? emptyRule.combineMode : WatcherRules.CombineMode.always;
            float param = emptyRule != null ? emptyRule.combineParam : 60f;
            AlertEntry existing = findCombinableAlert(AlertKind.coreItemEmpty, null, mode, param, null, true, coreX, coreY, now);
            if(existing != null){
                if(existing.collapsedRemainingSec > 0f){
                    // Still active on Collapsed HUD: merge newly emptied items in-place (deduplicated)
                    for(int i = 0; i < emptiedItemsScratch.size; i++){
                        Item it = emptiedItemsScratch.get(i);
                        if(!existing.items.contains(it, true)){
                            existing.items.add(it);
                        }
                    }
                }else{
                    // Already faded off Collapsed HUD: replace stale icons with what just emptied
                    existing.items.set(emptiedItemsScratch);
                }
                existing.severity = sev;
                existing.scale = emptyRule != null ? emptyRule.scale() : 1.0f;
                existing.equalWidthIcons = false;
                existing.title = title;
                existing.detail = formatItemListDetail(existing.items);
                existing.icon = icon;
                existing.worldX = coreX;
                existing.worldY = coreY;
                refreshEventEntryToBottom(existing, now);
                bumpTimelineAndLive();
                fireBuiltInExtraActions(AlertKind.coreItemEmpty, title, newDetail, icon, true, coreX, coreY);
                return;
            }

            AlertEntry e = new AlertEntry(nextId++, AlertKind.coreItemEmpty, sev, false, now);
            e.triggeredMillis = nextTriggerMillis();
            e.ruleId = builtInRuleId(AlertKind.coreItemEmpty);
            e.equalWidthIcons = false;
            e.scale = emptyRule != null ? emptyRule.scale() : 1.0f;
            e.title = title;
            e.detail = newDetail;
            e.icon = icon;
            e.hasLocation = true;
            e.worldX = coreX;
            e.worldY = coreY;
            e.items.addAll(emptiedItemsScratch);
            entries.add(e);
            bumpTimelineAndLive();
        }
        fireBuiltInExtraActions(AlertKind.coreItemEmpty, title, newDetail, icon, true, coreX, coreY);
    }

    private static String formatItemListDetail(Seq<Item> list){
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < list.size; i++){
            if(i > 0) sb.append(", ");
            if(i < 4) sb.append(list.get(i).localizedName);
        }
        if(list.size > 4){
            sb.append(" +").append(list.size - 4);
        }
        return sb.toString();
    }

    public void recordPlayerPing(@Nullable String playerName, float x, float y, @Nullable String pingText){
        recordPlayerPing(playerName, x, y, pingText, null);
    }

    public void recordPlayerPing(@Nullable String playerName, float x, float y, @Nullable String pingText, @Nullable Color playerColor){
        WatcherRules.WatcherRule rule = rules.getBuiltIn(AlertKind.playerPing);
        if(rule != null && !rules.isRuleEffectivelyEnabled(rule)) return;
        String rawName = (playerName == null || playerName.trim().isEmpty()) ? "Player" : playerName.trim();
        String cleanText = pingText == null ? "" : pingText.trim();
        Severity sev = resolveBuiltInSeverity(AlertKind.playerPing, Severity.info);
        String title = resolveBuiltInTitle(AlertKind.playerPing, "Player Pings", rawName + "[]");
        String detail = !cleanText.isEmpty() ? cleanText : ("(" + World.toTile(x) + ", " + World.toTile(y) + ")");

        if(rule != null && !rule.actionNotify){
            fireBuiltInExtraActions(AlertKind.playerPing, title, detail, null, true, x, y);
            return;
        }

        WatcherRules.CombineMode mode = rule != null ? rule.combineMode : WatcherRules.CombineMode.sameSource;
        float param = rule != null ? rule.combineParam : 60f;
        long now = clock.simNowMs();
        AlertEntry existing = findCombinableAlert(AlertKind.playerPing, null, mode, param, rawName, true, x, y, now);
        if(existing != null){
            existing.severity = sev;
            existing.worldX = x;
            existing.worldY = y;
            existing.title = title;
            existing.detail = detail;
            existing.actorName = rawName;
            existing.iconTint = playerColor != null ? new Color(playerColor) : null;
            refreshEventEntryToBottom(existing, now);
            bumpTimelineAndLive();
            return;
        }

        AlertEntry e = new AlertEntry(nextId++, AlertKind.playerPing, sev, false, now);
        e.triggeredMillis = nextTriggerMillis();
        e.ruleId = builtInRuleId(AlertKind.playerPing);
        e.scale = rule != null ? rule.scale() : 1.0f;
        e.hasLocation = true;
        e.worldX = x;
        e.worldY = y;
        e.count = 1;
        e.actorName = rawName;
        e.title = title;
        e.detail = detail;
        e.iconTint = playerColor != null ? new Color(playerColor) : null;
        entries.add(e);
        bumpTimelineAndLive();
        fireBuiltInExtraActions(AlertKind.playerPing, e.title, e.detail, null, true, x, y);
    }

    public void recordGameOver(@Nullable String sectorName){
        recordGameOver(sectorName, false, false, null);
    }

    public void recordGameOver(@Nullable String sectorName, boolean isClient, boolean won, @Nullable String pvpWinnerName){
        String title;
        if(pvpWinnerName != null && !pvpWinnerName.isEmpty()){
            title = Strings.stripColors(pvpWinnerName) + " Won";
        }else if(won){
            title = "Victory";
        }else if(sectorName != null){
            title = "Sector Lost: " + sectorName;
        }else{
            title = "Game Over";
        }
        String detail = isClient
            ? "Waiting for host \u00B7 Esc"
            : "Paused \u00B7 Rewind / Esc";
        Severity severity = won ? Severity.info : Severity.critical;

        AlertEntry existing = entries.find(e -> e.kind == AlertKind.gameOver);
        if(existing != null){
            boolean stateChanged = !title.equals(existing.title) || existing.severity != severity;
            existing.title = title;
            existing.detail = detail;
            existing.severity = severity;
            existing.updatedMillis = clock.simNowMs();
            if(stateChanged){
                existing.triggerFlash(clock.uiNowMs());
            }
            bumpTimelineAndLive();
            return;
        }
        AlertEntry e = new AlertEntry(nextId++, AlertKind.gameOver, severity, true, clock.simNowMs());
        e.title = title;
        e.detail = detail;
        entries.add(e);
        bumpTimelineAndLive();
    }

    public void clearBlockedOverlayAlert(){
        activeBlockedOverlayKeys.clear();
        dismissedBlockedOverlayKeys.clear();
        removeStateEntry(AlertKind.serverOverlayBlocked);
    }

    public void recordServerOverlayBlocked(String key, @Nullable String previewText){
        if(!rules.isBuiltInEnabled(AlertKind.serverOverlayBlocked)) return;
        if(key == null || dismissedBlockedOverlayKeys.contains(key)) return;
        activeBlockedOverlayKeys.add(key);

        String clean = "";
        if(previewText != null){
            String stripped = Strings.stripColors(previewText).replaceAll("\\[[#a-zA-Z0-9_-]*\\]", "").replace('\r', ' ').replace('\n', ' ').trim();
            if(stripped.length() > 42) stripped = stripped.substring(0, 42) + "...";
            clean = stripped;
        }
        String title = activeBlockedOverlayKeys.size <= 1
            ? "Overlay Blocked"
            : "Overlay Blocked \u00D7" + activeBlockedOverlayKeys.size;
        String detail = clean;
        TextureRegion icon = null;

        for(int i = 0; i < entries.size; i++){
            AlertEntry e = entries.get(i);
            if(e.kind == AlertKind.serverOverlayBlocked){
                boolean newKeyAdded = e.count != activeBlockedOverlayKeys.size;
                boolean changed = newKeyAdded
                    || !title.equals(e.title)
                    || !detail.equals(e.detail)
                    || e.icon != icon;
                e.count = activeBlockedOverlayKeys.size;
                e.title = title;
                e.detail = detail;
                e.icon = icon;
                if(changed){
                    if(newKeyAdded){
                        refreshEventEntryToBottom(e, clock.simNowMs());
                    }else{
                        e.updatedMillis = clock.simNowMs();
                    }
                    bumpTimelineAndLive();
                }
                return;
            }
        }

        AlertEntry e = new AlertEntry(nextId++, AlertKind.serverOverlayBlocked, Severity.info, false, clock.simNowMs());
        e.triggeredMillis = nextTriggerMillis();
        e.ruleId = builtInRuleId(AlertKind.serverOverlayBlocked);
        e.count = activeBlockedOverlayKeys.size;
        e.title = title;
        e.detail = detail;
        e.icon = icon;
        e.hasLocation = false;
        entries.add(e);
        bumpTimelineAndLive();
    }

    private @Nullable AlertEntry findCluster(AlertKind kind, @Nullable String actorName, float x, float y){
        for(int i = 0; i < entries.size; i++){
            AlertEntry e = entries.get(i);
            if(e.kind != kind) continue;
            if(actorName != null && !actorName.equals(e.actorName)) continue;
            if(e.hasLocation && Mathf.dst2(e.worldX, e.worldY, x, y) <= CLUSTER_RADIUS_SQ){
                return e;
            }
        }
        return null;
    }

    private AlertEntry upsertStateEntry(AlertKind kind, Severity severity, String title, String detail, @Nullable TextureRegion icon, boolean hasLoc, float x, float y){
        WatcherRules.WatcherRule rule = rules.getBuiltIn(kind);
        float entryScale = rule != null ? rule.scale() : 1.0f;
        for(int i = 0; i < entries.size; i++){
            AlertEntry e = entries.get(i);
            if(e.kind == kind){
                boolean changed = e.severity != severity || !title.equals(e.title) || !detail.equals(e.detail)
                    || e.icon != icon || e.hasLocation != hasLoc || Math.abs(e.scale - entryScale) > 0.001f;
                e.severity = severity;
                e.title = title;
                e.detail = detail;
                e.icon = icon;
                e.scale = entryScale;
                e.hasLocation = hasLoc;
                e.worldX = x;
                e.worldY = y;
                e.ruleId = builtInRuleId(kind);
                if(changed){
                    e.updatedMillis = clock.simNowMs();
                    bumpTimelineAndLive();
                }
                return e;
            }
        }
        AlertEntry e = new AlertEntry(nextId++, kind, severity, true, clock.simNowMs());
        e.ruleId = builtInRuleId(kind);
        e.title = title;
        e.detail = detail;
        e.icon = icon;
        e.scale = entryScale;
        e.hasLocation = hasLoc;
        e.worldX = x;
        e.worldY = y;
        entries.add(e);
        bumpTimelineAndLive();
        return e;
    }

    private void removeStateEntry(AlertKind kind){
        boolean removed = false;
        for(int i = entries.size - 1; i >= 0; i--){
            if(entries.get(i).kind == kind){
                entries.remove(i);
                removed = true;
            }
        }
        if(removed){
            bumpTimelineAndLive();
        }
    }
}
