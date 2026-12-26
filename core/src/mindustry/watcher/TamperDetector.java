package mindustry.watcher;

import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.gen.*;
import mindustry.world.*;
import mindustry.world.blocks.campaign.*;
import mindustry.world.blocks.defense.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.blocks.liquid.*;
import mindustry.world.blocks.logic.*;
import mindustry.world.blocks.payloads.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.production.*;
import mindustry.world.blocks.sandbox.*;
import mindustry.world.blocks.storage.*;

import java.util.*;

/**
 * Identity-deduplicated multiplayer grief &amp; tampering detector.
 *
 * Design principles:
 * <ul>
 *   <li>Uses an <b>ignored list</b> by default (harmless interactive, cosmetic, and sandbox blocks
 *       are ignored; all real Serpulo, Erekir, and modded configurable or rotatable factory/logistics/power/logic
 *       blocks are automatically covered).</li>
 *   <li>Counts <b>distinct tile positions</b> per actor within the sliding simulation window for
 *       both config edits and directional rotations, so repeated clicks on a single block never false-positive.</li>
 *   <li>Ignores config and rotation edits on tiles placed by the same actor within {@link #SELF_BUILT_GRACE_MS}
 *       (30s simulation time) so normal building &amp; initial setup never trigger tampering.</li>
 *   <li>Skips strict <b>total upgrades</b> (e.g. Copper Conveyor &rarr; Titanium Conveyor, Conduit &rarr; Pulse Conduit,
 *       Copper Wall &rarr; Titanium Wall, Mechanical Drill &rarr; Pneumatic Drill) <b>only</b> when direction, config,
 *       and all links match identically. Any directional change, downgrade, side-input regression (e.g. armored belts),
 *       newly added power/resource requirement, or altered config/link still counts as tampering.</li>
 * </ul>
 */
public final class TamperDetector{
    public static final long SELF_BUILT_GRACE_MS = 30_000L;
    public static final long PENDING_UPGRADE_TTL_MS = 60_000L;
    private static final int MAX_SELF_BUILT_PER_ACTOR = 96;

    /** Snapshot captured at {@code BlockBuildBeginEvent} for a configurable/linked upgrade candidate. */
    public static final class PendingUpgrade{
        public final String actorKey;
        public final int tilePos;
        public final Block prevBlock;
        public final Block newBlock;
        public final int prevRotation;
        public final @Nullable Object prevConfig;
        public final @Nullable IntSeq prevPowerLinks;
        public final int prevBridgeLink;
        public final long createdSimMs;

        public PendingUpgrade(
            String actorKey,
            int tilePos,
            Block prevBlock,
            Block newBlock,
            int prevRotation,
            @Nullable Object prevConfig,
            @Nullable IntSeq prevPowerLinks,
            int prevBridgeLink,
            long createdSimMs
        ){
            this.actorKey = actorKey;
            this.tilePos = tilePos;
            this.prevBlock = prevBlock;
            this.newBlock = newBlock;
            this.prevRotation = prevRotation;
            this.prevConfig = copyConfigValue(prevConfig);
            this.prevPowerLinks = prevPowerLinks != null ? new IntSeq(prevPowerLinks) : null;
            this.prevBridgeLink = prevBridgeLink;
            this.createdSimMs = createdSimMs;
        }
    }

    private final ObjectMap<String, IntMap<Long>> configTilesByActor = new ObjectMap<>();
    private final ObjectMap<String, IntMap<Long>> selfBuiltByActor = new ObjectMap<>();
    private final ObjectMap<String, LongSeq> breakTimesByActor = new ObjectMap<>();
    private final ObjectMap<String, LongSeq> overwriteTimesByActor = new ObjectMap<>();
    private final IntMap<PendingUpgrade> pendingUpgrades = new IntMap<>();
    private final IntSeq scratchPruneKeys = new IntSeq();

    /** Harmless interactive, cosmetic, or sandbox blocks ignored for both config and rotation tamper checks. */
    public static boolean isHarmlessInteractiveOrSandboxBlock(@Nullable Block block){
        if(block == null) return true;
        return block instanceof SwitchBlock
            || block instanceof LightBlock
            || block instanceof MessageBlock
            || block instanceof CanvasBlock
            || block instanceof ColoredFloor
            || block instanceof ColoredWall
            || block instanceof CharacterOverlay
            || block instanceof RuneOverlay
            || block instanceof TargetDummy
            || block instanceof Accelerator
            || block instanceof ItemSource
            || block instanceof LiquidSource
            || block instanceof PayloadSource;
    }

    /**
     * Returns {@code true} if configuring {@code block} is harmless/cosmetic/sandbox
     * and should NOT count toward config tampering by default.
     */
    public static boolean isIgnoredConfigBlock(@Nullable Block block){
        if(block == null || !block.configurable) return true;
        return isHarmlessInteractiveOrSandboxBlock(block);
    }

    /**
     * Returns {@code true} if rotating {@code block} should NOT count toward directional tampering.
     * Covers all rotatable gameplay blocks (conveyors, conduits, ducts, unloaders, bridges, turrets, factories, etc.)
     * regardless of whether {@code block.configurable} is true.
     */
    public static boolean isIgnoredRotateBlock(@Nullable Block block){
        if(block == null || !block.rotate) return true;
        return isHarmlessInteractiveOrSandboxBlock(block);
    }

    /**
     * Returns {@code true} if {@code next} is a non-destructive same-family upgrade over {@code prev}
     * (never smaller, never a downgrade, never loses special wall traits, and never replaces an unrelated block type).
     * Exact direction, config, and link preservation are enforced separately by
     * {@link #evaluateOverwriteAtBegin} and {@link #resolvePendingUpgrade}.
     */
    public static boolean isTotalUpgradeBlock(@Nullable Block prev, @Nullable Block next){
        if(prev == null || next == null || prev == next) return false;
        if(next.size < prev.size) return false;

        // 1. Item Belts: Conveyor -> Titanium/Armored Conveyor, Conveyor/Duct -> StackConveyor (Plastanium/Surge),
        //    Duct -> Armored Duct, StackConveyor -> faster/stronger StackConveyor.
        if(prev instanceof Conveyor pc && next instanceof Conveyor nc){
            if(nc.size != pc.size || nc.health < pc.health) return false;
            if((pc instanceof ArmoredConveyor) && !(nc instanceof ArmoredConveyor)) return false;
            boolean gainedArmor = (nc instanceof ArmoredConveyor) && !(pc instanceof ArmoredConveyor);
            return nc.speed >= pc.speed && (nc.speed > pc.speed || nc.health > pc.health || gainedArmor);
        }
        if((prev instanceof Conveyor || prev instanceof Duct) && next instanceof StackConveyor ns){
            return ns.size == prev.size;
        }
        if(prev instanceof StackConveyor ps && next instanceof StackConveyor ns){
            if(ns.size != ps.size || ns.health < ps.health) return false;
            return ns.speed >= ps.speed && ns.itemCapacity >= ps.itemCapacity
                && (ns.speed > ps.speed || ns.itemCapacity > ps.itemCapacity || ns.health > ps.health);
        }
        if(prev instanceof Duct pd && next instanceof Duct nd){
            if(nd.size != pd.size || nd.health < pd.health) return false;
            if(pd.armored && !nd.armored) return false;
            boolean gainedArmor = nd.armored && !pd.armored;
            return nd.speed <= pd.speed && (nd.speed < pd.speed || nd.health > pd.health || gainedArmor);
        }

        // 2. Conduits: Conduit -> Pulse Conduit -> Plated Conduit (ArmoredConduit).
        if(prev instanceof Conduit pc && next instanceof Conduit nc){
            if(nc.size != pc.size || nc.health < pc.health) return false;
            if((pc instanceof ArmoredConduit) && !(nc instanceof ArmoredConduit)) return false;
            if(!pc.leaks && nc.leaks) return false;
            boolean gainedArmor = (nc instanceof ArmoredConduit) && !(pc instanceof ArmoredConduit);
            return nc.liquidCapacity >= pc.liquidCapacity
                && (nc.liquidCapacity > pc.liquidCapacity || nc.health > pc.health || (pc.leaks && !nc.leaks) || gainedArmor);
        }

        // 3. Liquid Routers / Containers / Tanks
        if(prev instanceof LiquidRouter pl && next instanceof LiquidRouter nl){
            if(nl.health < pl.health) return false;
            return nl.liquidCapacity >= pl.liquidCapacity
                && (nl.liquidCapacity > pl.liquidCapacity || nl.health > pl.health || nl.size > pl.size);
        }

        // 4. Liquid Bridges (only when cross-type linking won't break existing partner links)
        if(prev instanceof LiquidBridge pb && next instanceof LiquidBridge nb){
            if(nb.size != pb.size || nb.health < pb.health) return false;
            if(pb.linkSameType || nb.linkSameType) return false;
            return nb.range >= pb.range && nb.liquidCapacity >= pb.liquidCapacity
                && (nb.range > pb.range || nb.liquidCapacity > pb.liquidCapacity || nb.health > pb.health);
        }

        // 5. Item Bridges
        if(prev instanceof ItemBridge pb && next instanceof ItemBridge nb
            && !(prev instanceof LiquidBridge) && !(next instanceof LiquidBridge)){
            if(nb.size != pb.size || nb.health < pb.health) return false;
            if(pb.linkSameType || nb.linkSameType) return false;
            return nb.range >= pb.range && nb.transportTime <= pb.transportTime && nb.itemCapacity >= pb.itemCapacity
                && (nb.range > pb.range || nb.transportTime < pb.transportTime || nb.itemCapacity > pb.itemCapacity || nb.health > pb.health);
        }

        // 6. Walls (preserves insulated, absorbLasers, deflect, lightning)
        if(prev instanceof Wall pw && next instanceof Wall nw){
            if(nw.health < pw.health) return false;
            if(pw.insulated && !nw.insulated) return false;
            if(pw.absorbLasers && !nw.absorbLasers) return false;
            if(pw.chanceDeflect > 0f && nw.chanceDeflect < pw.chanceDeflect) return false;
            if(pw.lightningChance > 0f && nw.lightningChance < pw.lightningChance) return false;
            return nw.health > pw.health || nw.size > pw.size
                || (!pw.insulated && nw.insulated)
                || (!pw.absorbLasers && nw.absorbLasers)
                || nw.chanceDeflect > pw.chanceDeflect
                || nw.lightningChance > pw.lightningChance;
        }

        // 7. Drills (e.g. Mechanical -> Pneumatic -> Laser -> Airblast)
        if(prev instanceof Drill pd && next instanceof Drill nd){
            if(nd.health < pd.health) return false;
            return nd.tier >= pd.tier && nd.drillTime <= pd.drillTime
                && (nd.tier > pd.tier || nd.drillTime < pd.drillTime || nd.health > pd.health || nd.size > pd.size);
        }

        // 8. Pumps (e.g. Mechanical -> Rotary -> Impulse)
        if(prev instanceof Pump pp && next instanceof Pump np){
            if(np.health < pp.health) return false;
            return np.pumpAmount >= pp.pumpAmount && np.liquidCapacity >= pp.liquidCapacity
                && (np.pumpAmount > pp.pumpAmount || np.liquidCapacity > pp.liquidCapacity || np.health > pp.health || np.size > pp.size);
        }

        // 9. Power Nodes (links verified at build finish!) & Beam Nodes (e.g. Beam Node -> Beam Tower)
        if(prev instanceof PowerNode pn && next instanceof PowerNode nn){
            if(nn.health < pn.health) return false;
            return nn.laserRange >= pn.laserRange && nn.maxNodes >= pn.maxNodes
                && (nn.laserRange > pn.laserRange || nn.maxNodes > pn.maxNodes || nn.health > pn.health || nn.size > pn.size);
        }
        if(prev instanceof BeamNode pb && next instanceof BeamNode nb){
            if(nb.health < pb.health) return false;
            return nb.range >= pb.range
                && (nb.range > pb.range || nb.health > pb.health || nb.size > pb.size);
        }

        // 10. Batteries
        if(prev instanceof Battery pb && next instanceof Battery nb){
            if(nb.health < pb.health) return false;
            float pCap = pb.consPower != null ? pb.consPower.capacity : 0f;
            float nCap = nb.consPower != null ? nb.consPower.capacity : 0f;
            return nCap >= pCap && (nCap > pCap || nb.health > pb.health || nb.size > pb.size);
        }

        // 11. Core Blocks (e.g. Core: Shard -> Foundation -> Nucleus, Bastion -> Citadel -> Acropolis)
        if(prev instanceof CoreBlock pc && next instanceof CoreBlock nc){
            if(nc.health < pc.health) return false;
            return nc.itemCapacity >= pc.itemCapacity
                && (nc.itemCapacity > pc.itemCapacity || nc.health > pc.health || nc.size > pc.size);
        }

        // 12. Storage Blocks (e.g. Container -> Vault, Reinforced Container -> Vault)
        if(prev instanceof StorageBlock ps && next instanceof StorageBlock ns
            && !(prev instanceof CoreBlock) && !(next instanceof CoreBlock)){
            if(ns.health < ps.health) return false;
            return ns.itemCapacity >= ps.itemCapacity
                && (ns.itemCapacity > ps.itemCapacity || ns.health > ps.health || ns.size > ps.size);
        }

        return false;
    }

    /** Returns {@code true} if {@code build} or {@code nextBlock} carries configs or links that must be verified at build finish. */
    public static boolean requiresPostBuildConfigCheck(@Nullable Building prev, @Nullable Block nextBlock){
        if(prev == null || nextBlock == null) return false;
        if(prev.block.configurable || nextBlock.configurable) return true;
        if(prev instanceof ItemBridge.ItemBridgeBuild || nextBlock instanceof ItemBridge) return true;
        if(prev instanceof PowerNode.PowerNodeBuild || nextBlock instanceof PowerNode) return true;
        if(prev.power != null && prev.power.links != null && prev.power.links.size > 0) return true;
        return prev.config() != null;
    }

    /**
     * Evaluates an allied block overwrite at {@code BlockBuildBeginEvent}.
     *
     * @return number of overwritten allied buildings to count immediately as tampering.
     *         Returns {@code 0} when every overwritten allied building is an exact-direction total upgrade
     *         (and queues a {@link PendingUpgrade} if config/link equality must be verified at {@code BlockBuildEndEvent}).
     */
    public int evaluateOverwriteAtBegin(
        @Nullable String actorKey,
        int tilePos,
        @Nullable Block newBlock,
        int newRotation,
        @Nullable Seq<Building> prevBuilds,
        mindustry.game.Team team,
        long simNowMs
    ){
        if(newBlock == null || prevBuilds == null || prevBuilds.isEmpty()) return 0;

        // Gather relevant allied previous buildings (excluding alwaysReplace props).
        int alliedCount = 0;
        Building singlePrev = null;
        boolean allWallsUpgrade = newBlock instanceof Wall;
        int sameBlockRotated = 0;

        for(int i = 0; i < prevBuilds.size; i++){
            Building prev = prevBuilds.get(i);
            if(prev == null || prev.team != team || prev.block == null || prev.block.alwaysReplace) continue;

            if(prev.block == newBlock){
                // Non-quickRotate same-block overwrite with a different rotation is a directional tamper!
                if(newBlock.rotate && Mathf.mod(newRotation, 4) != Mathf.mod(prev.rotation, 4)){
                    sameBlockRotated++;
                }
                continue;
            }

            alliedCount++;
            singlePrev = prev;
            if(!(prev.block instanceof Wall) || !isTotalUpgradeBlock(prev.block, newBlock)){
                allWallsUpgrade = false;
            }
        }

        if(sameBlockRotated > 0){
            return sameBlockRotated + alliedCount;
        }
        if(alliedCount == 0) return 0;

        // Multi-tile pure wall upgrade (e.g. four 1x1 Copper Walls -> one 2x2 Titanium Wall): no rotation/config/links.
        if(alliedCount > 1){
            return allWallsUpgrade ? 0 : alliedCount;
        }

        // Single allied building replaced by a different block: check total-upgrade & exact direction.
        if(singlePrev == null || !isTotalUpgradeBlock(singlePrev.block, newBlock)){
            return 1;
        }
        if((singlePrev.block.rotate || newBlock.rotate)
            && Mathf.mod(newRotation, 4) != Mathf.mod(singlePrev.rotation, 4)){
            return 1;
        }

        // If neither block has config or links (e.g. Conveyor -> Titanium Conveyor, Conduit -> Pulse Conduit,
        // Copper Wall -> Titanium Wall, Mechanical Drill -> Pneumatic Drill), it is already a verified total upgrade!
        if(!requiresPostBuildConfigCheck(singlePrev, newBlock)){
            return 0;
        }

        // Configurable or linked upgrade candidate (e.g. PowerNode / Bridge / modded configurable block):
        // snapshot old state and verify exact config + links + direction on BlockBuildEndEvent.
        if(actorKey != null && !actorKey.isEmpty()){
            prunePendingUpgrades(simNowMs - PENDING_UPGRADE_TTL_MS);
            int prevBridgeLink = singlePrev instanceof ItemBridge.ItemBridgeBuild ib ? ib.link : -1;
            IntSeq prevLinks = (singlePrev.power != null && singlePrev.power.links != null) ? singlePrev.power.links : null;
            pendingUpgrades.put(tilePos, new PendingUpgrade(
                actorKey,
                tilePos,
                singlePrev.block,
                newBlock,
                Mathf.mod(singlePrev.rotation, 4),
                singlePrev.config(),
                prevLinks,
                prevBridgeLink,
                simNowMs
            ));
        }
        return 0;
    }

    /**
     * Resolves a deferred configurable/linked upgrade candidate at {@code BlockBuildEndEvent}.
     *
     * @return the {@link PendingUpgrade} if the completed building FAILED exact config/direction/link matching
     *         (meaning it must be counted as an overwrite tamper), or {@code null} if no pending upgrade existed
     *         or the completed upgrade matched identically and should be skipped.
     */
    public @Nullable PendingUpgrade resolvePendingUpgrade(int tilePos, @Nullable Building finishedBuild, boolean breaking){
        PendingUpgrade snap = pendingUpgrades.remove(tilePos);
        if(snap == null) return null;
        if(breaking || finishedBuild == null || finishedBuild.block != snap.newBlock){
            return snap;
        }
        if((snap.prevBlock.rotate || snap.newBlock.rotate)
            && Mathf.mod(finishedBuild.rotation, 4) != snap.prevRotation){
            return snap;
        }
        if(!configsExactlyEqual(snap.prevConfig, finishedBuild.config())){
            return snap;
        }
        int newBridgeLink = finishedBuild instanceof ItemBridge.ItemBridgeBuild ib ? ib.link : -1;
        if(snap.prevBridgeLink != newBridgeLink){
            return snap;
        }
        IntSeq newLinks = (finishedBuild.power != null && finishedBuild.power.links != null) ? finishedBuild.power.links : null;
        if(!powerLinksExactlyEqual(snap.prevPowerLinks, newLinks)){
            return snap;
        }
        return null; // Total upgrade with 100% identical direction, config, and links -> skip!
    }

    public boolean hasPendingUpgrade(int tilePos){
        return pendingUpgrades.containsKey(tilePos);
    }

    public static boolean configsExactlyEqual(@Nullable Object a, @Nullable Object b){
        if(a == b) return true;
        if(a == null || b == null) return false;
        if(a instanceof Point2 pa && b instanceof Point2 pb){
            return pa.x == pb.x && pa.y == pb.y;
        }
        if(a instanceof Point2[] pa && b instanceof Point2[] pb){
            if(pa.length != pb.length) return false;
            // Compare as a multiset of coordinates (order of power/logic links can differ after re-linking).
            boolean[] matched = new boolean[pb.length];
            for(int i = 0; i < pa.length; i++){
                Point2 p1 = pa[i];
                boolean found = false;
                for(int j = 0; j < pb.length; j++){
                    if(matched[j]) continue;
                    Point2 p2 = pb[j];
                    if((p1 == null && p2 == null) || (p1 != null && p2 != null && p1.x == p2.x && p1.y == p2.y)){
                        matched[j] = true;
                        found = true;
                        break;
                    }
                }
                if(!found) return false;
            }
            return true;
        }
        if(a instanceof int[] ia && b instanceof int[] ib){
            return Arrays.equals(ia, ib);
        }
        if(a instanceof byte[] ba && b instanceof byte[] bb){
            return Arrays.equals(ba, bb);
        }
        if(a instanceof Object[] oa && b instanceof Object[] ob){
            if(oa.length != ob.length) return false;
            for(int i = 0; i < oa.length; i++){
                if(!configsExactlyEqual(oa[i], ob[i])) return false;
            }
            return true;
        }
        return Objects.equals(a, b);
    }

    public static boolean powerLinksExactlyEqual(@Nullable IntSeq a, @Nullable IntSeq b){
        int sizeA = a == null ? 0 : a.size;
        int sizeB = b == null ? 0 : b.size;
        if(sizeA == 0 && sizeB == 0) return true;
        if(sizeA != sizeB) return false;
        for(int i = 0; i < sizeA; i++){
            if(!b.contains(a.get(i))) return false;
        }
        return true;
    }

    private static @Nullable Object copyConfigValue(@Nullable Object val){
        if(val == null) return null;
        if(val instanceof Point2 p) return new Point2(p.x, p.y);
        if(val instanceof Point2[] arr){
            Point2[] copy = new Point2[arr.length];
            for(int i = 0; i < arr.length; i++){
                copy[i] = arr[i] != null ? new Point2(arr[i].x, arr[i].y) : null;
            }
            return copy;
        }
        if(val instanceof int[] arr) return arr.clone();
        if(val instanceof byte[] arr) return arr.clone();
        return val;
    }

    /** Records a block placement by {@code actorKey} so configuring/rotating their own freshly-built block is ignored for 30s. */
    public void recordPlayerBuild(@Nullable String actorKey, int tilePos, long simNowMs){
        if(actorKey == null || actorKey.isEmpty()) return;
        IntMap<Long> built = selfBuiltByActor.get(actorKey);
        if(built == null){
            built = new IntMap<>(16);
            selfBuiltByActor.put(actorKey, built);
        }
        pruneIntMap(built, simNowMs - SELF_BUILT_GRACE_MS);
        built.put(tilePos, simNowMs);
        if(built.size > MAX_SELF_BUILT_PER_ACTOR){
            evictOldest(built);
        }
    }

    public boolean wasRecentlyBuiltBy(@Nullable String actorKey, int tilePos, long simNowMs){
        if(actorKey == null || actorKey.isEmpty()) return false;
        IntMap<Long> built = selfBuiltByActor.get(actorKey);
        if(built == null) return false;
        Long placedAt = built.get(tilePos);
        if(placedAt == null) return false;
        if(simNowMs - placedAt > SELF_BUILT_GRACE_MS){
            built.remove(tilePos);
            return false;
        }
        return true;
    }

    /**
     * Records a config action on {@code block} at {@code tilePos} by {@code actorKey}.
     * Returns the number of <b>distinct</b> non-ignored, non-self-built tiles edited or rotated by
     * {@code actorKey} within {@code windowMs}, or {@code 0} if this edit was ignored.
     */
    public int recordConfigEdit(@Nullable String actorKey, @Nullable Block block, int tilePos, long simNowMs, long windowMs){
        if(actorKey == null || actorKey.isEmpty()) return 0;
        if(isIgnoredConfigBlock(block)) return 0;
        return recordDistinctTileTamper(actorKey, tilePos, simNowMs, windowMs);
    }

    /**
     * Records a directional rotation on {@code block} at {@code tilePos} by {@code actorKey}.
     * Shares the distinct-tile tamper window with config edits so mixed rotate + config griefing is caught,
     * while spinning a single block multiple times still counts as only 1 tile.
     */
    public int recordRotateEdit(@Nullable String actorKey, @Nullable Block block, int tilePos, long simNowMs, long windowMs){
        if(actorKey == null || actorKey.isEmpty()) return 0;
        if(isIgnoredRotateBlock(block)) return 0;
        return recordDistinctTileTamper(actorKey, tilePos, simNowMs, windowMs);
    }

    private int recordDistinctTileTamper(String actorKey, int tilePos, long simNowMs, long windowMs){
        if(wasRecentlyBuiltBy(actorKey, tilePos, simNowMs)) return 0;

        IntMap<Long> edited = configTilesByActor.get(actorKey);
        if(edited == null){
            edited = new IntMap<>(16);
            configTilesByActor.put(actorKey, edited);
        }
        long cutoff = simNowMs - Math.max(1_000L, windowMs);
        pruneIntMap(edited, cutoff);
        edited.put(tilePos, simNowMs);
        return edited.size;
    }

    public void clearConfigWindow(@Nullable String actorKey){
        if(actorKey != null) configTilesByActor.remove(actorKey);
    }

    public int recordDeconstruct(@Nullable String actorKey, long simNowMs, long windowMs){
        return recordWindowTimestamp(breakTimesByActor, actorKey, simNowMs, windowMs);
    }

    public void clearDeconstructWindow(@Nullable String actorKey){
        if(actorKey != null) breakTimesByActor.remove(actorKey);
    }

    public int recordOverwrite(@Nullable String actorKey, int count, long simNowMs, long windowMs){
        int total = 0;
        for(int i = 0; i < count; i++){
            total = recordWindowTimestamp(overwriteTimesByActor, actorKey, simNowMs, windowMs);
        }
        return total;
    }

    public void clearOverwriteWindow(@Nullable String actorKey){
        if(actorKey != null) overwriteTimesByActor.remove(actorKey);
    }

    public void reset(){
        configTilesByActor.clear();
        selfBuiltByActor.clear();
        breakTimesByActor.clear();
        overwriteTimesByActor.clear();
        pendingUpgrades.clear();
    }

    private void prunePendingUpgrades(long cutoffMs){
        scratchPruneKeys.clear();
        for(IntMap.Entry<PendingUpgrade> e : pendingUpgrades.entries()){
            if(e.value == null || e.value.createdSimMs < cutoffMs){
                scratchPruneKeys.add(e.key);
            }
        }
        for(int i = 0; i < scratchPruneKeys.size; i++){
            pendingUpgrades.remove(scratchPruneKeys.get(i));
        }
    }

    private int recordWindowTimestamp(ObjectMap<String, LongSeq> map, @Nullable String key, long simNowMs, long windowMs){
        if(key == null || key.isEmpty()) return 0;
        LongSeq seq = map.get(key);
        if(seq == null){
            seq = new LongSeq(8);
            map.put(key, seq);
        }
        seq.add(simNowMs);
        long cutoff = simNowMs - Math.max(1_000L, windowMs);
        int write = 0;
        for(int i = 0; i < seq.size; i++){
            long t = seq.get(i);
            if(t >= cutoff){
                seq.set(write++, t);
            }
        }
        seq.size = write;
        return seq.size;
    }

    private void pruneIntMap(IntMap<Long> map, long cutoffMs){
        scratchPruneKeys.clear();
        for(IntMap.Entry<Long> e : map.entries()){
            if(e.value == null || e.value < cutoffMs){
                scratchPruneKeys.add(e.key);
            }
        }
        for(int i = 0; i < scratchPruneKeys.size; i++){
            map.remove(scratchPruneKeys.get(i));
        }
    }

    private void evictOldest(IntMap<Long> map){
        int oldestKey = Integer.MIN_VALUE;
        long oldestVal = Long.MAX_VALUE;
        for(IntMap.Entry<Long> e : map.entries()){
            long v = e.value != null ? e.value : 0L;
            if(v < oldestVal){
                oldestVal = v;
                oldestKey = e.key;
            }
        }
        if(oldestKey != Integer.MIN_VALUE){
            map.remove(oldestKey);
        }
    }
}
