import arc.files.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.core.GameState.*;
import mindustry.core.WatcherRules.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.io.*;
import mindustry.ui.dialogs.*;
import mindustry.world.*;
import mindustry.world.blocks.campaign.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.storage.*;
import org.junit.jupiter.api.*;

import java.io.*;
import java.nio.file.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Simulated real-game test suite for Part 3 MindustryS subsystems:
 * <ul>
 *   <li>{@link DamagePopupRenderer} multi-threaded heavy-battle overflow &amp; ring-buffer recovery</li>
 *   <li>{@link RangeViewerOverlay} live world turret/unit/ammo-range/deadzone/non-combat filtering</li>
 *   <li>{@link SnapshotManager} real world save → mutate → rewind round-trip</li>
 *   <li>Campaign-only buildings ({@link LandingPad}) + {@link PausedDialog} mid-game rules save/load</li>
 *   <li>Render optimizations ({@link BlockRenderer} overscan, {@link InstancedSpriteBucket}, {@link TrackedSpriteBatch})</li>
 *   <li>Sidebar alert lifecycle (ALWAYS tracker live update, group mute/unmute, delete zero-orphan)</li>
 * </ul>
 */
public class MindustrySSimulationTests{

    @BeforeAll
    static void initApplication(){
        ApplicationTests.launchApplication(false);
    }

    private static void setupFlatWorld(int width, int height){
        Vars.logic.reset();
        Vars.world.beginMapLoad();
        Tiles tiles = Vars.world.resize(width, height);
        tiles.fill();
        for(int x = 0; x < width; x++){
            for(int y = 0; y < height; y++){
                tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
            }
        }
        Vars.world.endMapLoad();
        Vars.state.rules = new Rules();
        Vars.state.rules.waves = true;
        Vars.state.wave = 1;
        Vars.state.set(State.playing);
        if(Vars.player == null) Vars.player = Player.create();
        Vars.player.team(Team.sharded);
    }

    @Test
    void testDamagePopupMultiThreadOverflowNeverStallsAndAggregatesCleanly() throws Exception{
        boolean prevHeadless = Vars.headless;
        boolean prevEnabled = ForkQoL.damagePopup;
        float prevMin = ForkQoL.damagePopupMin;
        try{
            Vars.headless = false;
            ForkQoL.damagePopup = true;
            ForkQoL.damagePopupMin = 10;
            DamagePopupRenderer.clear();

            // 1. Blast 1,200 concurrent hits (> 2x RING_CAPACITY=512!) from 8 worker threads in a single burst
            ExecutorService pool = Executors.newFixedThreadPool(8);
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(8);
            for(int t = 0; t < 8; t++){
                final int tid = t;
                pool.submit(() -> {
                    try{
                        start.await();
                        for(int i = 0; i < 150; i++){
                            // Spread across 120 distinct positions so ring fills completely & exercises overflow drops
                            float x = ((tid * 150 + i) % 120) * 40f;
                            float y = ((tid * 150 + i) / 120) * 40f;
                            DamagePopupRenderer.record(x, y, 25f, false, Team.crux);
                        }
                    }catch(Throwable ignored){
                    }finally{
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            pool.shutdownNow();

            // Drain burst — must not stall or exceed MAX_ACTIVE
            DamagePopupRenderer.drainPending();
            int afterBurst = DamagePopupRenderer.activeCount();
            assertTrue(afterBurst > 0 && afterBurst <= DamagePopupRenderer.MAX_ACTIVE,
                "Expected active popups in (0.." + DamagePopupRenderer.MAX_ACTIVE + "], got " + afterBurst);

            // 2. CRITICAL REGRESSION TEST: record brand-new hits AFTER a ring overflow!
            // Previously, skipping a sequence number on overflow permanently stalled drainPending().
            DamagePopupRenderer.clear();
            for(int i = 0; i < 700; i++){
                DamagePopupRenderer.record(i * 40f, 0f, 15f, false, Team.crux);
            }
            DamagePopupRenderer.drainPending();
            assertEquals(DamagePopupRenderer.MAX_ACTIVE, DamagePopupRenderer.activeCount());

            // Now clear active pool via new distinct high-value heal popup at far coordinates
            DamagePopupRenderer.clear();
            DamagePopupRenderer.record(5000f, 5000f, 800f, true, Team.sharded);
            DamagePopupRenderer.record(5004f, 5003f, 700f, true, Team.sharded); // within MERGE_RADIUS2 -> merges to +1.5k!
            DamagePopupRenderer.record(5000f, 5000f, 5f, false, Team.crux);    // below min threshold (10) -> ignored!
            DamagePopupRenderer.drainPending();

            assertEquals(1, DamagePopupRenderer.activeCount(), "Post-overflow hits must still drain & spatially merge");
            assertEquals(1500f, DamagePopupRenderer.activeAmount(0), 0.1f);
            assertTrue(DamagePopupRenderer.activeIsHeal(0));
            assertEquals("+1.5k", DamagePopupRenderer.activeText(0));
        }finally{
            DamagePopupRenderer.clear();
            Vars.headless = prevHeadless;
            ForkQoL.damagePopup = prevEnabled;
            ForkQoL.damagePopupMin = prevMin;
        }
    }

    @Test
    void testRangeViewerLiveWorldTurretUnitDeadzoneAndAmmoBonus(){
        try{
            setupFlatWorld(60, 60);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);

            // Place ally Duo at (10,10), ally Ripple (has minRange=50f deadzone!) at (20,20), ally BuildTower (non-combat!) at (12,10)
            Vars.world.tile(10, 10).setBlock(Blocks.duo, Team.sharded);
            Vars.world.tile(20, 20).setBlock(Blocks.ripple, Team.sharded);
            Vars.world.tile(12, 10).setBlock(Blocks.buildTower, Team.sharded);

            // Place enemy Salvo at (40, 20) and feed it Thorium (+rangeChange!)
            Vars.world.tile(40, 20).setBlock(Blocks.salvo, Team.crux);
            ItemTurret.ItemTurretBuild salvo = (ItemTurret.ItemTurretBuild)Vars.world.build(40, 20);
            float baseSalvoRange = salvo.range();
            salvo.handleStack(Items.thorium, 10, null);
            salvo.update();
            float boostedSalvoRange = salvo.range();

            // Spawn live weaponed enemy Dagger near (10, 14) + non-weaponed Mono right at (10, 10)
            Unit enemyDagger = UnitTypes.dagger.spawn(Team.crux, 10f * Vars.tilesize, 14f * Vars.tilesize);
            Unit allyMono = UnitTypes.mono.spawn(Team.sharded, 10f * Vars.tilesize, 10f * Vars.tilesize);

            // 1. Query at (10, 10) with 2-tile probe radius: should hit Duo + Dagger, NEVER BuildTurret or Mono!
            int hits = RangeViewerOverlay.queryThreats(10f * Vars.tilesize, 10f * Vars.tilesize, 2f * Vars.tilesize, Team.sharded, false);
            boolean sawDuo = false, sawDagger = false, sawBuildTurret = false, sawMono = false;
            for(int i = 0; i < hits; i++){
                String name = RangeViewerOverlay.lastQueryHitName(i);
                if(name.equals(Blocks.duo.localizedName)) sawDuo = true;
                if(name.equals(UnitTypes.dagger.localizedName) && RangeViewerOverlay.lastQueryHitIsUnit(i)) sawDagger = true;
                if(name.equals(Blocks.buildTower.localizedName)) sawBuildTurret = true;
                if(name.equals(UnitTypes.mono.localizedName)) sawMono = true;
            }
            assertTrue(sawDuo, "Query at (10,10) must include Duo turret");
            assertTrue(sawDagger, "Query at (10,10) must include weaponed enemy Dagger");
            assertFalse(sawBuildTurret, "Non-combat BuildTurret must be excluded");
            assertFalse(sawMono, "Non-weaponed Mono must be excluded");

            // 2. Query directly on top of Ripple (20, 20) with 0-radius probe: strictly inside Ripple's minRange deadzone -> must NOT hit Ripple!
            Building ripple = Vars.world.build(20, 20);
            assertTrue(((Turret)Blocks.ripple).minRange > 0f, "Ripple must have a positive minRange deadzone");
            int deadzoneHits = RangeViewerOverlay.queryThreats(ripple.x, ripple.y, 0f, Team.sharded, false);
            boolean sawRippleDeadzone = false;
            for(int i = 0; i < deadzoneHits; i++){
                if(RangeViewerOverlay.lastQueryHitName(i).equals(Blocks.ripple.localizedName)) sawRippleDeadzone = true;
            }
            assertFalse(sawRippleDeadzone, "Probe strictly inside Ripple minRange deadzone must not match Ripple");

            // 3. Query at mid-range from Ripple (12 tiles away) -> MUST hit Ripple!
            int midHits = RangeViewerOverlay.queryThreats(ripple.x + 12f * Vars.tilesize, ripple.y, 2f * Vars.tilesize, Team.sharded, false);
            boolean sawRippleMid = false;
            for(int i = 0; i < midHits; i++){
                if(RangeViewerOverlay.lastQueryHitName(i).equals(Blocks.ripple.localizedName)) sawRippleMid = true;
            }
            assertTrue(sawRippleMid, "Probe at 12 tiles from Ripple must match Ripple");

            // 4. Verify enemy Salvo range + team color at outer edge of its effective range
            float probeX = salvo.x + Math.max(baseSalvoRange, boostedSalvoRange) - 4f;
            int salvoHits = RangeViewerOverlay.queryThreats(probeX, salvo.y, 0f, Team.sharded, false);
            boolean sawSalvoCrux = false;
            for(int i = 0; i < salvoHits; i++){
                if(RangeViewerOverlay.lastQueryHitName(i).equals(Blocks.salvo.localizedName)
                    && Team.crux.color.equals(RangeViewerOverlay.lastQueryHitColor(i))){
                    sawSalvoCrux = true;
                }
            }
            assertTrue(sawSalvoCrux, "Enemy Salvo must be detected at its effective range with Team.crux color");

            enemyDagger.remove();
            allyMono.remove();
        }finally{
            Vars.logic.reset();
        }
    }

    @Test
    void testCampaignRulesMidGameToggleAndSaveLoadRoundTripWithLandingPad() throws Exception{
        try{
            setupFlatWorld(32, 32);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            Vars.state.rules.allowCampaignBlocks = false;
            assertTrue(PausedDialog.canShowInGameRulesButton(),
                "Custom non-campaign game must allow opening the in-game rules editor");

            // Simulate mid-game rule toggle -> allowCampaignBlocks = true
            Vars.state.rules.allowCampaignBlocks = true;
            Vars.world.tile(12, 12).setBlock(Blocks.landingPad, Team.sharded);
            LandingPad.LandingPadBuild pad = (LandingPad.LandingPadBuild)Vars.world.build(12, 12);
            assertNotNull(pad);
            assertTrue(pad.accessible(), "LandingPad must be configurable when allowCampaignBlocks is enabled");
            pad.configure(Items.plastanium);

            // Round-trip the entire world through SaveIO (simulates saving/reloading or snapshot rewind!)
            java.nio.file.Path tmpSave = Files.createTempFile("mdts-landingpad-roundtrip", ".msav");
            try{
                Fi saveFile = new Fi(tmpSave.toFile());
                SaveIO.write(saveFile);

                // Mutate/destroy state completely
                Vars.state.rules.allowCampaignBlocks = false;
                Vars.world.tile(12, 12).remove();
                assertNull(Vars.world.build(12, 12));

                // Reload from saved file
                SaveIO.load(saveFile);
            }finally{
                Files.deleteIfExists(tmpSave);
            }
            assertTrue(Vars.state.rules.allowCampaignBlocks, "allowCampaignBlocks rule must persist across save/load");
            Building restored = Vars.world.build(12, 12);
            assertTrue(restored instanceof LandingPad.LandingPadBuild, "LandingPad must restore cleanly");
            LandingPad.LandingPadBuild restoredPad = (LandingPad.LandingPadBuild)restored;
            assertEquals(Items.plastanium, restoredPad.config(), "LandingPad item config must persist across save/load");

            // Supply water and tick -> must receive infinite plastanium supply in custom game!
            restoredPad.liquids.add(Liquids.water, Blocks.landingPad.liquidCapacity);
            float prevDelta = Time.delta;
            try{
                Time.delta = 1f;
                for(int i = 0; i < 600; i++){
                    restoredPad.liquids.add(Liquids.water, 2f);
                    restoredPad.update();
                    if(restoredPad.items.get(Items.plastanium) > 0) break;
                }
            }finally{
                Time.delta = prevDelta;
            }
            assertTrue(restoredPad.items.get(Items.plastanium) > 0,
                "Water-supplied LandingPad must deliver infinite configured items after save/load round-trip");
        }finally{
            Vars.logic.reset();
        }
    }

    @Test
    void testSnapshotManagerRealWorldCaptureAndRewindRestore() throws Exception{
        java.nio.file.Path tmpDir = Files.createTempDirectory("mdts-snapshot-sim");
        Fi prevSnapDir = Vars.snapshotDirectory;
        boolean prevAuto = ForkQoL.autoSnapshots;
        try{
            Vars.snapshotDirectory = new Fi(tmpDir.toFile());
            ForkQoL.autoSnapshots = true;
            setupFlatWorld(28, 28);
            Vars.world.tile(6, 6).setBlock(Blocks.coreShard, Team.sharded);
            Vars.world.tile(14, 14).setBlock(Blocks.duo, Team.sharded);
            Team.sharded.core().items.set(Items.copper, 777);
            Vars.state.wave = 7;

            SnapshotManager mgr = new SnapshotManager();
            try{
                assertTrue(mgr.takeSnapshot(true), "Manual snapshot capture must succeed in active custom game");
                // Wait briefly for async writer thread to flush .msav to disk
                SnapshotManager.SnapshotEntry entry = mgr.getEntries().first();
                assertNotNull(entry);
                long deadline = System.currentTimeMillis() + 5000L;
                while(!entry.file.exists() && System.currentTimeMillis() < deadline){
                    Thread.sleep(20L);
                }
                assertTrue(entry.file.exists() && entry.file.length() > 0L, "Snapshot .msav must be written to disk");

                // Mutate world dramatically: destroy Duo, wipe Copper, jump to Wave 20
                Vars.world.tile(14, 14).remove();
                Team.sharded.core().items.set(Items.copper, 0);
                Vars.state.wave = 20;
                assertNull(Vars.world.build(14, 14));

                // Rewind via SaveIO.load on the captured snapshot file -> exact state restored!
                SaveIO.load(entry.file);
                assertNotNull(Vars.world.build(14, 14), "Rewinding snapshot must restore destroyed Duo turret");
                assertEquals(Blocks.duo, Vars.world.build(14, 14).block);
                assertEquals(777, Team.sharded.core().items.get(Items.copper), "Rewinding snapshot must restore exact core stock");
                assertEquals(7, Vars.state.wave, "Rewinding snapshot must restore exact wave number");
            }finally{
                mgr.dispose();
            }
        }finally{
            Vars.snapshotDirectory = prevSnapDir;
            ForkQoL.autoSnapshots = prevAuto;
            Vars.logic.reset();
            try(var walk = Files.walk(tmpDir)){
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    void testRenderOptimizationInvariantsOverscanInstancedRunsAndLayerGuards(){
        // 1. BlockRenderer overscan hysteresis: panning inside bounds = cached; crossing edge or >2x zoom-in = rebuild
        assertTrue(BlockRenderer.isCoveredByOverscan(100f, 100f, 300f, 300f, 68f, 68f, 332f, 332f));
        assertFalse(BlockRenderer.isCoveredByOverscan(60f, 100f, 260f, 300f, 68f, 68f, 332f, 332f),
            "Panning past overscan edge must trigger rebuild");
        assertFalse(BlockRenderer.isCoveredByOverscan(180f, 180f, 220f, 220f, 0f, 0f, 600f, 600f),
            "Zooming in >2x inside huge cached overscan must trigger rebuild to avoid overdraw");

        // 2. InstancedSpriteBucket: lazy buffer allocation, automatic growth, ordered texture runs, corner math
        Texture texA = new Texture(){ @Override public void dispose(){} };
        Texture texB = new Texture(){ @Override public void dispose(){} };
        TextureRegion regA = new TextureRegion(texA);
        TextureRegion regB = new TextureRegion(texB);

        InstancedSpriteBucket bucket = new InstancedSpriteBucket(16, 128, true);
        assertFalse(bucket.isAllocated(), "Bucket must defer native buffer allocation until first tryAdd");
        for(int i = 0; i < 20; i++){
            assertTrue(bucket.tryAdd(i < 10 ? regA : regB, i * 8f, 0f, 8f, 8f, 90f));
        }
        assertTrue(bucket.isAllocated());
        assertEquals(20, bucket.count());
        assertTrue(bucket.capacity() >= 32, "Bucket must grow past initial capacity 16");
        assertEquals(2, bucket.runCount(), "Ordered bucket must preserve 2 contiguous texture runs");
        assertSame(texA, bucket.runTexture(0));
        assertEquals(10, bucket.runLength(0));
        assertSame(texB, bucket.runTexture(1));
        assertEquals(10, bucket.runLength(1));

        Vec2 corner = new Vec2();
        InstancedSpriteBucket.computeCorner(10f, 20f, 8f, 4f, Mathf.halfPi, 0.5f, 0.5f, corner);
        // local=(+4, +2) rotated +90 deg -> (-2, +4) => world=(8, 24)
        assertEquals(8f, corner.x, 1e-3f);
        assertEquals(24f, corner.y, 1e-3f);
        bucket.clear();
        assertEquals(0, bucket.count());
        assertEquals(0, bucket.runCount());

        // 3. TrackedSpriteBatch exact layer bands (excluding drawRange +-0.001 wrapper runnables!)
        assertTrue(TrackedSpriteBatch.isShieldLayer(Layer.shields));
        assertFalse(TrackedSpriteBatch.isShieldLayer(Layer.block));
        assertTrue(TrackedSpriteBatch.isBuildBeamLayer(Layer.buildBeam));
        assertTrue(TrackedSpriteBatch.isBlockBuildLayer(Layer.blockBuilding));
        assertFalse(TrackedSpriteBatch.isBlockBuildLayer(Layer.blockBuilding - 0.001f),
            "drawRange wrapper runnable at Layer.blockBuilding - 0.001 must not trigger hasBlockBuildDraw");
        assertFalse(TrackedSpriteBatch.isBlockBuildLayer(Layer.blockBuilding + 0.001f),
            "drawRange wrapper runnable at Layer.blockBuilding + 0.001 must not trigger hasBlockBuildDraw");
    }

    @Test
    void testSidebarAlwaysTrackerGroupMuteAndZeroOrphanLifecycle(){
        try{
            setupFlatWorld(24, 24);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            Team.sharded.core().items.set(Items.copper, 500);

            SidebarAlerts alerts = new SidebarAlerts();
            alerts.rules.load();
            alerts.rules.rules.removeAll(r -> !r.builtIn);
            alerts.clear();

            mindustry.watcher.WatcherGroup grp = alerts.rules.createCustomGroup("SimGroup");
            WatcherRule tracker = new WatcherRule();
            tracker.id = "sim.lifecycle.always";
            tracker.groupId = grp.id;
            tracker.name = "Copper Live";
            tracker.customName = true;
            tracker.triggerType = TriggerType.coreItemAmount;
            tracker.compareOp = CompareOp.always;
            tracker.targetName = "copper";
            tracker.enabled = true;
            tracker.defaultEnabled = true;
            tracker.actionNotify = true;
            alerts.rules.rules.add(tracker);

            int timelineBefore = alerts.timelineVersion();
            alerts.rules.poll(0.25f, alerts);
            assertEquals(1, alerts.entries.size);
            assertTrue(alerts.entries.first().trackerOnly);
            assertEquals(timelineBefore, alerts.timelineVersion(),
                "ALWAYS tracker must bump liveVersion only without churning timelineVersion");

            // Live value updates must NOT churn timelineVersion
            Team.sharded.core().items.set(Items.copper, 900);
            int liveBefore = alerts.liveVersion();
            alerts.rules.poll(0.25f, alerts);
            assertTrue(alerts.liveVersion() > liveBefore);
            assertEquals(timelineBefore, alerts.timelineVersion());

            // Mute parent group -> ALWAYS tracker must purge immediately AND bump collapsedVersion
            int collapsedBefore = alerts.collapsedVersion();
            alerts.rules.setGroupEnabled(grp.id, false, alerts);
            assertEquals(0, alerts.entries.size, "Muting parent group must purge ALWAYS tracker with zero orphans");
            assertTrue(alerts.collapsedVersion() > collapsedBefore, "Purging ALWAYS tracker must bump collapsedVersion");

            // Re-enable group -> tracker returns on next poll; delete rule -> purged cleanly
            alerts.rules.setGroupEnabled(grp.id, true, alerts);
            alerts.rules.poll(0.25f, alerts);
            assertEquals(1, alerts.entries.size);

            alerts.rules.rules.remove(tracker, true);
            alerts.rules.reconcileActiveAlerts(alerts);
            assertEquals(0, alerts.entries.size, "Deleting rule must purge its ALWAYS alert immediately");
        }finally{
            Vars.logic.reset();
        }
    }
}
