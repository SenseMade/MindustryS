import arc.*;
import arc.struct.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.core.GameState.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.watcher.*;
import mindustry.world.*;
import mindustry.world.modules.*;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * First-principles invariant tests for the Stage 1 {@code mindustry.watcher} engine:
 * pause freeze, WatcherGroups, zero-orphan reconciliation, TamperDetector,
 * one-time discrete CoreItemEmptyDetector, UnitMetricsEvaluator ("Any" per-unit),
 * and liveVersion/timelineVersion separation.
 */
public class WatcherEngineTests{

    @BeforeAll
    static void initApplication(){
        ApplicationTests.launchApplication(false);
    }

    @Test
    void testWatcherClockAndPauseFreezeInvariants(){
        WatcherClock clock = new WatcherClock();
        long start = clock.simNowMs();

        // Paused ticks must return 0 and freeze simulation time completely
        assertEquals(0f, clock.advance(0.10f, true), 1e-6f);
        assertEquals(0f, clock.advance(1.00f, true), 1e-6f);
        assertEquals(start, clock.simNowMs());

        // Unpaused ticks advance cleanly and clamp large spikes
        float dt = clock.advance(0.10f, false);
        assertEquals(0.10f, dt, 1e-4f);
        assertEquals(start + 100L, clock.simNowMs());
        assertEquals(0.25f, clock.advance(2.5f, false), 1e-4f);
        assertEquals(start + 350L, clock.simNowMs());

        // Full SidebarAlerts pause freeze: collapsed countdown, ping expiry, core item empty polling
        State prevState = Vars.state.getState();
        try{
            mindustry.world.Tiles tiles = Vars.world.resize(12, 12);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 12; x++){
                for(int y = 0; y < 12; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            if(Vars.player == null) Vars.player = Player.create();
            Vars.player.team(Team.sharded);

            SidebarAlerts alerts = new SidebarAlerts();
            alerts.rules.load();
            alerts.recordPlayerPing("Alice", 32f, 32f, "check");
            assertEquals(1, alerts.entries.size);
            float initialRemaining = alerts.entries.first().collapsedRemainingSec;
            long simBeforePause = alerts.clock.simNowMs();

            // Pause game and simulate 120 seconds of frames — NOTHING may expire or count down
            Vars.state.set(State.paused);
            for(int i = 0; i < 600; i++){
                alerts.update(0.20f);
            }
            assertEquals(simBeforePause, alerts.clock.simNowMs(), "Simulation clock must freeze on pause");
            assertEquals(1, alerts.entries.size, "Ping must not expire while paused");
            assertEquals(initialRemaining, alerts.entries.first().collapsedRemainingSec, 1e-5f,
                "Collapsed alert fade timer must freeze on pause");

            // Unpause and advance past collapsed lifetime (10s) -> collapsed remaining hits 0
            Vars.state.set(State.playing);
            for(int i = 0; i < 60; i++){
                alerts.update(0.20f);
            }
            assertTrue(alerts.clock.simNowMs() > simBeforePause);
            assertEquals(0f, alerts.entries.first().collapsedRemainingSec, 1e-5f);
            assertFalse(alerts.entries.first().isVisibleInCollapsed());

            // Advance past 60s sim time -> stale ping prunes cleanly
            alerts.clock.advanceSimMillis(SidebarAlerts.PING_EXPIRE_MS + 1000L);
            alerts.update(0.20f);
            alerts.update(0.20f);
            assertEquals(0, alerts.entries.size, "Stale ping should prune after unpaused sim time passes");
        }finally{
            Vars.state.set(prevState);
        }
    }

    @Test
    void testSnapshotAutoTimerFreezesOnPause(){
        State prevState = Vars.state.getState();
        float prevDelta = arc.util.Time.delta;
        try{
            Vars.state.set(State.paused);
            arc.util.Time.delta = 60f; // 1 second per tick
            SnapshotManager sm = new SnapshotManager();
            float before = sm.secondsUntilNextAuto();
            for(int i = 0; i < 30; i++){
                sm.update();
            }
            float after = sm.secondsUntilNextAuto();
            assertEquals(before, after, 1e-4f, "Auto-snapshot timer must not tick while paused");
        }finally{
            arc.util.Time.delta = prevDelta;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testWatcherGroupsNonDestructiveSwitchCustomGroupsAndZeroOrphans(){
        String prevRules = Core.settings != null ? Core.settings.getString(WatcherRules.SETTINGS_KEY, "") : "";
        String prevGroups = Core.settings != null ? Core.settings.getString(WatcherGroup.SETTINGS_KEY, "") : "";
        try{
            if(Core.settings != null){
                Core.settings.remove(WatcherGroup.SETTINGS_KEY);
            }
            SidebarAlerts alerts = new SidebarAlerts();
            alerts.rules.load();

            // Fixed groups exist with System collapsed by default
            WatcherGroup bi = alerts.rules.getGroup(WatcherGroup.ID_BUILTIN);
            WatcherGroup cu = alerts.rules.getGroup(WatcherGroup.ID_CUSTOM);
            WatcherGroup sy = alerts.rules.getGroup(WatcherGroup.ID_SYSTEM);
            assertNotNull(bi);
            assertNotNull(cu);
            assertNotNull(sy);
            assertFalse(bi.collapsed);
            assertFalse(cu.collapsed);
            assertTrue(sy.collapsed);

            // Create custom group, assign a custom rule, fire both a persistent alert and a discrete event
            WatcherGroup ops = alerts.rules.createCustomGroup("Logistics");
            assertFalse(ops.builtInGroup);
            assertTrue(ops.enabled);

            WatcherRules.WatcherRule r1 = WatcherRules.createPreset("silicon");
            r1.id = "custom.logi.si";
            r1.groupId = ops.id;
            r1.defaultEnabled = true;
            r1.enabled = true;
            alerts.rules.upsertRule(r1, alerts);

            WatcherRules.WatcherRule r2 = WatcherRules.createPreset("silicon");
            r2.id = "custom.logi.off";
            r2.groupId = ops.id;
            r2.defaultEnabled = false;
            r2.enabled = false;
            alerts.rules.upsertRule(r2, alerts);

            alerts.upsertCustomStateAlert(r1.id, SidebarAlerts.Severity.warning, "Low Si", "100", null, false, 0f, 0f);
            alerts.recordCustomEventAlert(r1.id, SidebarAlerts.Severity.info, "Low Si Ev", "100", null, false, 0f, 0f);
            assertEquals(2, alerts.entries.size);
            assertTrue(alerts.rules.isRuleEffectivelyEnabled(r1));
            assertFalse(alerts.rules.isRuleEffectivelyEnabled(r2));

            // Mute group -> silences all rules, immediately purges alerts, WITHOUT altering individual rule toggles
            alerts.rules.setGroupEnabled(ops.id, false, alerts);
            assertFalse(ops.enabled);
            assertFalse(alerts.rules.isRuleEffectivelyEnabled(r1));
            assertTrue(r1.enabled, "Muting group must be non-destructive to individual rule.enabled");
            assertFalse(r2.enabled, "Muting group must preserve disabled individual rule.enabled");
            assertEquals(0, alerts.entries.size, "Muting group must immediately purge active & discrete alerts");

            // Unmute group -> individual states restored intact
            alerts.rules.setGroupEnabled(ops.id, true, alerts);
            assertTrue(alerts.rules.isRuleEffectivelyEnabled(r1));
            assertFalse(alerts.rules.isRuleEffectivelyEnabled(r2));

            // Deleting a rule immediately purges its persistent & discrete alerts (zero orphans!)
            alerts.upsertCustomStateAlert(r1.id, SidebarAlerts.Severity.warning, "Low Si", "50", null, false, 0f, 0f);
            alerts.recordCustomEventAlert(r1.id, SidebarAlerts.Severity.info, "Low Si Ev", "50", null, false, 0f, 0f);
            assertEquals(2, alerts.entries.size);
            alerts.rules.removeRule(r1.id, alerts);
            assertEquals(0, alerts.entries.size, "Deleting a watcher must immediately purge all of its alerts");

            // Disabling a built-in rule via group mute silences built-in triggers & purges active built-in alerts
            alerts.recordPlayerPing("Bob", 16f, 16f, "here");
            assertEquals(1, alerts.entries.size);
            alerts.rules.setGroupEnabled(WatcherGroup.ID_BUILTIN, false, alerts);
            assertEquals(0, alerts.entries.size, "Muting Built-in group must purge built-in alerts");
            alerts.recordPlayerPing("Bob", 32f, 32f, "ignored");
            assertEquals(0, alerts.entries.size, "Muted Built-in group must reject new built-in alerts");
            alerts.rules.setGroupEnabled(WatcherGroup.ID_BUILTIN, true, alerts);

            // Rename & JSON round-trip persistence & delete custom group reassigns rules to Custom
            alerts.rules.renameCustomGroup(ops.id, "Factory Ops");
            String groupJson = WatcherGroup.toJson(alerts.rules.groups);
            Seq<WatcherGroup> reloaded = WatcherGroup.fromJson(groupJson);
            WatcherGroup foundOps = WatcherGroup.findById(reloaded, ops.id);
            assertNotNull(foundOps);
            assertEquals("Factory Ops", foundOps.name);

            alerts.rules.deleteCustomGroup(ops.id, alerts);
            assertNull(alerts.rules.getGroup(ops.id));
            assertEquals(WatcherGroup.ID_CUSTOM, r2.resolveGroupId());
        }finally{
            if(Core.settings != null){
                Core.settings.put(WatcherRules.SETTINGS_KEY, prevRules);
                Core.settings.put(WatcherGroup.SETTINGS_KEY, prevGroups);
            }
        }
    }

    @Test
    void testTamperDetectorIgnoredListDistinctTilesAndSelfBuiltGrace(){
        TamperDetector td = new TamperDetector();

        // 1. Default Ignored List: harmless interactive / cosmetic / sandbox blocks are ignored
        assertTrue(TamperDetector.isIgnoredConfigBlock(Blocks.switchBlock));
        assertTrue(TamperDetector.isIgnoredConfigBlock(Blocks.illuminator));
        assertTrue(TamperDetector.isIgnoredConfigBlock(Blocks.message));
        assertTrue(TamperDetector.isIgnoredConfigBlock(Blocks.canvas));
        assertTrue(TamperDetector.isIgnoredConfigBlock(Blocks.itemSource));
        assertTrue(TamperDetector.isIgnoredConfigBlock(Blocks.liquidSource));
        assertTrue(TamperDetector.isIgnoredConfigBlock(Blocks.payloadSource));
        assertTrue(TamperDetector.isIgnoredConfigBlock(Blocks.copperWall)); // non-configurable

        // 2. Real Serpulo + Erekir configurable blocks are NOT ignored
        assertFalse(TamperDetector.isIgnoredConfigBlock(Blocks.sorter));
        assertFalse(TamperDetector.isIgnoredConfigBlock(Blocks.unloader));
        assertFalse(TamperDetector.isIgnoredConfigBlock(Blocks.microProcessor));
        assertFalse(TamperDetector.isIgnoredConfigBlock(Blocks.ductRouter));
        assertFalse(TamperDetector.isIgnoredConfigBlock(Blocks.ductUnloader));
        assertFalse(TamperDetector.isIgnoredConfigBlock(Blocks.payloadRouter));
        assertFalse(TamperDetector.isIgnoredConfigBlock(Blocks.constructor));
        assertFalse(TamperDetector.isIgnoredConfigBlock(Blocks.itemBridge));
        assertFalse(TamperDetector.isIgnoredConfigBlock(Blocks.massDriver));
        assertTrue(WatcherRules.isSensitiveConfigBlock(Blocks.ductRouter));
        assertFalse(WatcherRules.isSensitiveConfigBlock(Blocks.switchBlock));

        // 3. Toggling a SwitchBlock 20 times NEVER counts toward tampering
        long now = 1_000_000L;
        for(int i = 0; i < 20; i++){
            assertEquals(0, td.recordConfigEdit("PlayerA", Blocks.switchBlock, i, now + i * 100L, 10_000L));
        }

        // 4. Repeatedly clicking the SAME sorter tile 20 times counts as ONLY 1 distinct tile
        for(int i = 0; i < 20; i++){
            assertEquals(1, td.recordConfigEdit("PlayerA", Blocks.sorter, 42, now + i * 100L, 10_000L));
        }

        // 5. Editing 5 DISTINCT tiles by PlayerB within 10s reaches 5
        td.reset();
        for(int i = 1; i <= 5; i++){
            assertEquals(i, td.recordConfigEdit("PlayerB", Blocks.ductRouter, 100 + i, now + i * 500L, 10_000L));
        }

        // 6. 30-second self-built grace period: player placing & configuring their own 5 sorters is ignored
        td.reset();
        for(int i = 1; i <= 5; i++){
            td.recordPlayerBuild("Builder", 200 + i, now);
            assertEquals(0, td.recordConfigEdit("Builder", Blocks.sorter, 200 + i, now + 5_000L, 10_000L),
                "Configuring own freshly-placed block within 30s must be ignored");
        }
        // After 30s simulation time expires, configuring those tiles counts normally
        long afterGrace = now + TamperDetector.SELF_BUILT_GRACE_MS + 100L;
        assertEquals(1, td.recordConfigEdit("Builder", Blocks.sorter, 201, afterGrace, 10_000L));
    }

    @Test
    void testTamperDetectorDirectionalChangesAndMixedConfigWindow(){
        TamperDetector td = new TamperDetector();

        // Rotatable non-configurable blocks (conveyors, conduits, ducts) must be covered by rotation tamper!
        assertFalse(TamperDetector.isIgnoredRotateBlock(Blocks.conveyor));
        assertFalse(TamperDetector.isIgnoredRotateBlock(Blocks.titaniumConveyor));
        assertFalse(TamperDetector.isIgnoredRotateBlock(Blocks.conduit));
        assertFalse(TamperDetector.isIgnoredRotateBlock(Blocks.pulseConduit));
        assertFalse(TamperDetector.isIgnoredRotateBlock(Blocks.duct));
        assertFalse(TamperDetector.isIgnoredRotateBlock(Blocks.ductUnloader));
        // Non-rotatable & harmless sandbox blocks are ignored
        assertTrue(TamperDetector.isIgnoredRotateBlock(Blocks.copperWall));
        assertTrue(TamperDetector.isIgnoredRotateBlock(Blocks.switchBlock));
        assertTrue(TamperDetector.isIgnoredRotateBlock(Blocks.itemSource));

        long now = 2_000_000L;
        // Spinning the same conveyor 10 times only counts as 1 distinct tile
        for(int i = 0; i < 10; i++){
            assertEquals(1, td.recordRotateEdit("Griefer", Blocks.conveyor, 50, now + i * 100L, 10_000L));
        }
        // Mixed directional rotations (conveyors/conduits) + config edit (sorter) share the distinct-tile window
        assertEquals(2, td.recordRotateEdit("Griefer", Blocks.conduit, 51, now + 1_100L, 10_000L));
        assertEquals(3, td.recordConfigEdit("Griefer", Blocks.sorter, 52, now + 1_200L, 10_000L));

        // Self-built 30s grace applies to rotating freshly-built conveyors too
        td.recordPlayerBuild("Builder", 99, now);
        assertEquals(0, td.recordRotateEdit("Builder", Blocks.conveyor, 99, now + 4_000L, 10_000L));
        assertEquals(1, td.recordRotateEdit("Builder", Blocks.conveyor, 99, now + TamperDetector.SELF_BUILT_GRACE_MS + 100L, 10_000L));
    }

    @Test
    void testTamperDetectorSkipsTotalUpgradesOnlyWhenExactConfigDirectionAndLinksMatch(){
        // 1. Non-destructive same-family upgrades across Serpulo & Erekir block families
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.conveyor, Blocks.titaniumConveyor));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.conveyor, Blocks.armoredConveyor));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.titaniumConveyor, Blocks.armoredConveyor));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.conveyor, Blocks.plastaniumConveyor));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.titaniumConveyor, Blocks.plastaniumConveyor));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.armoredConveyor, Blocks.plastaniumConveyor));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.duct, Blocks.armoredDuct));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.duct, Blocks.surgeConveyor));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.armoredDuct, Blocks.surgeConveyor));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.plastaniumConveyor, Blocks.surgeConveyor));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.conduit, Blocks.pulseConduit));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.conduit, Blocks.platedConduit));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.pulseConduit, Blocks.platedConduit));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.liquidRouter, Blocks.liquidContainer));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.liquidContainer, Blocks.liquidTank));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.copperWall, Blocks.titaniumWall));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.copperWall, Blocks.copperWallLarge));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.mechanicalDrill, Blocks.pneumaticDrill));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.pneumaticDrill, Blocks.laserDrill));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.laserDrill, Blocks.blastDrill));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.mechanicalPump, Blocks.rotaryPump));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.rotaryPump, Blocks.impulsePump));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.coreShard, Blocks.coreFoundation));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.powerNode, Blocks.powerNodeLarge));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.beamNode, Blocks.beamTower));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.battery, Blocks.batteryLarge));
        assertTrue(TamperDetector.isTotalUpgradeBlock(Blocks.container, Blocks.vault));

        // Downgrades, unrelated block replacements, link-incompatible bridges, and special-wall trait losses are NOT upgrades
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.titaniumConveyor, Blocks.conveyor));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.armoredConveyor, Blocks.titaniumConveyor));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.armoredConveyor, Blocks.conveyor));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.plastaniumConveyor, Blocks.titaniumConveyor));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.armoredDuct, Blocks.duct));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.surgeConveyor, Blocks.duct));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.pulseConduit, Blocks.conduit));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.platedConduit, Blocks.pulseConduit));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.conveyor, Blocks.junction));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.itemBridge, Blocks.phaseConveyor));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.plastaniumWall, Blocks.thoriumWall));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.phaseWall, Blocks.thoriumWall));
        assertFalse(TamperDetector.isTotalUpgradeBlock(Blocks.powerNode, Blocks.surgeTower));

        // 2. End-to-end overwrite evaluation on live world tiles
        State prevState = Vars.state.getState();
        try{
            mindustry.world.Tiles tiles = Vars.world.resize(16, 16);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 16; x++){
                for(int y = 0; y < 16; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            TamperDetector td = new TamperDetector();
            long now = 5_000_000L;

            // Conveyor -> Titanium Conveyor with EXACT same rotation -> skipped (0)
            Tile convTile = Vars.world.tile(2, 2);
            convTile.setBlock(Blocks.conveyor, Team.sharded, 1);
            assertEquals(0, td.evaluateOverwriteAtBegin("Alice", convTile.pos(), Blocks.titaniumConveyor, 1,
                Seq.with(convTile.build), Team.sharded, now));

            // Conveyor -> Titanium Conveyor with DIFFERENT rotation -> flagged (1)
            assertEquals(1, td.evaluateOverwriteAtBegin("Alice", convTile.pos(), Blocks.titaniumConveyor, 3,
                Seq.with(convTile.build), Team.sharded, now));

            // Conduit -> Pulse Conduit with EXACT same rotation -> skipped (0)
            Tile condTile = Vars.world.tile(4, 2);
            condTile.setBlock(Blocks.conduit, Team.sharded, 2);
            assertEquals(0, td.evaluateOverwriteAtBegin("Alice", condTile.pos(), Blocks.pulseConduit, 2,
                Seq.with(condTile.build), Team.sharded, now));

            // Conduit -> Pulse Conduit with DIFFERENT rotation -> flagged (1)
            assertEquals(1, td.evaluateOverwriteAtBegin("Alice", condTile.pos(), Blocks.pulseConduit, 0,
                Seq.with(condTile.build), Team.sharded, now));

            // Same rotatable block overwritten with different rotation -> flagged (1)
            assertEquals(1, td.evaluateOverwriteAtBegin("Alice", convTile.pos(), Blocks.conveyor, 2,
                Seq.with(convTile.build), Team.sharded, now));

            // Linked PowerNode -> PowerNodeLarge deferred check: exact same power links -> skipped; altered links -> flagged!
            Tile nodeTile = Vars.world.tile(8, 8);
            Tile targetA = Vars.world.tile(10, 8);
            Tile targetB = Vars.world.tile(8, 10);
            targetA.setBlock(Blocks.battery, Team.sharded, 0);
            targetB.setBlock(Blocks.battery, Team.sharded, 0);
            nodeTile.setBlock(Blocks.powerNode, Team.sharded, 0);
            nodeTile.build.power.links.add(targetA.pos());
            nodeTile.build.power.links.add(targetB.pos());

            // Begin upgrade defers decision to BlockBuildEndEvent (returns 0 immediately, queues pending)
            assertEquals(0, td.evaluateOverwriteAtBegin("Bob", nodeTile.pos(), Blocks.powerNodeLarge, 0,
                Seq.with(nodeTile.build), Team.sharded, now));
            assertTrue(td.hasPendingUpgrade(nodeTile.pos()));

            // Finish with EXACT same links (even in reverse order!) -> skipped (returns null)
            nodeTile.setBlock(Blocks.powerNodeLarge, Team.sharded, 0);
            nodeTile.build.power.links.clear();
            nodeTile.build.power.links.add(targetB.pos());
            nodeTile.build.power.links.add(targetA.pos());
            assertNull(td.resolvePendingUpgrade(nodeTile.pos(), nodeTile.build, false),
                "Upgrade preserving exact power links must be skipped");

            // Now repeat but drop one link when upgrading -> must return failed PendingUpgrade so it counts as tamper!
            nodeTile.setBlock(Blocks.powerNode, Team.sharded, 0);
            nodeTile.build.power.links.clear();
            nodeTile.build.power.links.add(targetA.pos());
            nodeTile.build.power.links.add(targetB.pos());
            assertEquals(0, td.evaluateOverwriteAtBegin("Bob", nodeTile.pos(), Blocks.powerNodeLarge, 0,
                Seq.with(nodeTile.build), Team.sharded, now + 1000L));
            nodeTile.setBlock(Blocks.powerNodeLarge, Team.sharded, 0);
            nodeTile.build.power.links.clear();
            nodeTile.build.power.links.add(targetA.pos()); // missing targetB!
            assertNotNull(td.resolvePendingUpgrade(nodeTile.pos(), nodeTile.build, false),
                "Upgrade that dropped a power link must NOT be skipped");

            // Config equality helper handles Point2 and Point2[] link sets accurately
            assertTrue(TamperDetector.configsExactlyEqual(new arc.math.geom.Point2(2, -1), new arc.math.geom.Point2(2, -1)));
            assertFalse(TamperDetector.configsExactlyEqual(new arc.math.geom.Point2(2, -1), new arc.math.geom.Point2(2, 0)));
            assertTrue(TamperDetector.configsExactlyEqual(
                new arc.math.geom.Point2[]{new arc.math.geom.Point2(1, 0), new arc.math.geom.Point2(0, 2)},
                new arc.math.geom.Point2[]{new arc.math.geom.Point2(0, 2), new arc.math.geom.Point2(1, 0)}
            ));
            assertFalse(TamperDetector.configsExactlyEqual(
                new arc.math.geom.Point2[]{new arc.math.geom.Point2(1, 0)},
                new arc.math.geom.Point2[]{new arc.math.geom.Point2(1, 1)}
            ));
        }finally{
            Vars.state.set(prevState);
        }
    }

    @Test
    void testCoreItemEmptyHysteresisAndRefreshingSingleRow(){
        // 1. Re-arm threshold formula: max(25, 2% of core capacity)
        assertEquals(25, CoreItemEmptyDetector.rearmStockThreshold(0));
        assertEquals(25, CoreItemEmptyDetector.rearmStockThreshold(1000));
        assertEquals(80, CoreItemEmptyDetector.rearmStockThreshold(4000));
        assertEquals(260, CoreItemEmptyDetector.rearmStockThreshold(13000));

        SidebarAlerts alerts = new SidebarAlerts();
        alerts.rules.load();
        ItemModule items = new ItemModule();

        // Stock copper and silicon (> 0) with core capacity 4000 (re-arm stock threshold = 80)
        items.set(Items.copper, 100);
        items.set(Items.silicon, 50);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        assertEquals(0, alerts.entries.size, "Stocked items must not fire Core Empty");

        // Copper drops to 0 -> ONE non-persistent entry with natural icon spacing
        items.set(Items.copper, 0);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        assertEquals(1, alerts.entries.size);
        SidebarAlerts.AlertEntry entry = alerts.entries.first();
        assertEquals(SidebarAlerts.AlertKind.coreItemEmpty, entry.kind);
        assertFalse(entry.persistentState, "Core Item Empty must be non-persistent so it fades off Collapsed HUD");
        assertFalse(entry.equalWidthIcons, "Core Item Empty must use natural compact icon spacing");
        assertEquals(1, entry.items.size);
        assertEquals(Items.copper, entry.items.first());
        assertEquals(0L, entry.flashMillis);

        // 0 -> 1 -> 0 trickle oscillation (below threshold 80 and < 15s) must NOT re-fire or flash!
        for(int i = 0; i < 10; i++){
            alerts.clock.advanceSimMillis(1000L);
            items.set(Items.copper, 5);
            alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
            alerts.clock.advanceSimMillis(1000L);
            items.set(Items.copper, 0);
            alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        }
        assertEquals(1, alerts.entries.size);
        assertEquals(0L, entry.flashMillis, "0 -> 5 -> 0 trickle must not re-trigger or flash");

        // Silicon empties while Copper alert is still visible on Collapsed HUD -> refreshes SAME row in-place & merges icons!
        items.set(Items.silicon, 0);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        assertEquals(1, alerts.entries.size, "Default CombineMode.always keeps at most 1 Core Empty row in Chat");
        assertSame(entry, alerts.entries.first());
        assertEquals(2, entry.items.size);
        assertTrue(entry.items.contains(Items.copper, true));
        assertTrue(entry.items.contains(Items.silicon, true));
        assertTrue(entry.flashMillis > 0L, "Refreshing row must trigger flash sweep");
        assertEquals(SidebarAlerts.EVENT_COLLAPSED_OVERWRITE_LIFETIME_SEC, entry.collapsedRemainingSec, 0.01f);

        // Fade alert off Collapsed HUD, then Lead empties -> refreshes SAME row, REPLACES stale Copper/Silicon with Lead!
        alerts.tickCollapsedEventAlerts(20f);
        assertFalse(entry.isVisibleInCollapsed());
        items.set(Items.lead, 20);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        items.set(Items.lead, 0);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        assertEquals(1, alerts.entries.size, "Still only 1 Core Empty row in Chat");
        assertEquals(1, entry.items.size, "Stale faded icons must be replaced by what just emptied");
        assertEquals(Items.lead, entry.items.first());
        assertTrue(entry.isVisibleInCollapsed(), "Refreshed row must reappear on Collapsed HUD for 15s");

        // Re-arm via stock threshold (>= 80 for cap 4000): 79 does NOT immediately re-arm, 80 DOES
        alerts.tickCollapsedEventAlerts(20f);
        items.set(Items.copper, 79);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        items.set(Items.copper, 0);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        assertEquals(Items.lead, entry.items.first(), "79 < 80 must not immediately re-arm");

        items.set(Items.copper, 80);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        items.set(Items.copper, 0);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        assertEquals(Items.copper, entry.items.first(), "80 >= 2% of 4000 must re-arm immediately");

        // Re-arm via 15s continuous >0 simulation time (even below stock threshold)
        alerts.tickCollapsedEventAlerts(20f);
        items.set(Items.silicon, 5);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        alerts.clock.advanceSimMillis(CoreItemEmptyDetector.REARM_HOLD_MS);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        items.set(Items.silicon, 0);
        alerts.updateCoreItemsState(items, 80f, 80f, null, 4000);
        assertEquals(Items.silicon, entry.items.first(), "15s continuous >0 sim time must re-arm");
    }

    @Test
    void testUnitMetricsEvaluatorAnyModeShowsEveryPresentUnitSortedByTier(){
        State prevState = Vars.state.getState();
        try{
            mindustry.world.Tiles tiles = Vars.world.resize(16, 16);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 16; x++){
                for(int y = 0; y < 16; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();
            Vars.state.set(State.playing);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            Vars.world.tile(12, 12).setBlock(Blocks.coreShard, Team.crux);

            Unit u1 = UnitTypes.dagger.spawn(Team.sharded, 32f, 32f);
            Unit u2 = UnitTypes.mega.spawn(Team.sharded, 40f, 32f);
            Unit u3 = UnitTypes.mega.spawn(Team.sharded, 48f, 32f);
            Unit u4 = UnitTypes.reign.spawn(Team.sharded, 56f, 32f);
            Unit e1 = UnitTypes.flare.spawn(Team.crux, 96f, 96f);
            Unit e2 = UnitTypes.antumbra.spawn(Team.crux, 104f, 96f);
            Unit d1 = UnitTypes.mono.spawn(Team.derelict, 80f, 80f);
            Groups.updatePooling();

            UnitMetricsEvaluator eval = new UnitMetricsEvaluator();

            // Ally Any: Reign (T5: 1), Mega (T3: 2), Dagger (T1: 1) — sorted high tier to low tier
            int[] allyCounts = eval.countUnitsByType(Team.sharded, false);
            assertEquals(4, eval.totalCount(allyCounts));
            Seq<SidebarAlerts.MetricChip> allyChips = eval.buildAnyUnitChips(allyCounts, Vars.content.units(), 2, false);
            assertEquals(3, allyChips.size);
            assertEquals("1", allyChips.get(0).text); // Reign T5
            assertEquals(UnitTypes.reign.uiIcon, allyChips.get(0).icon);
            assertFalse(allyChips.get(0).atCap);
            assertEquals("2", allyChips.get(1).text); // Mega T3 (at cap 2!)
            assertEquals(UnitTypes.mega.uiIcon, allyChips.get(1).icon);
            assertTrue(allyChips.get(1).atCap);
            assertEquals("1", allyChips.get(2).text); // Dagger T1
            assertEquals(UnitTypes.dagger.uiIcon, allyChips.get(2).icon);

            // Enemy Any: Antumbra (T4: 1), Flare (T1: 1) — excludes allies & derelict
            int[] enemyCounts = eval.countUnitsByType(Team.sharded, true);
            assertEquals(2, eval.totalCount(enemyCounts));
            Seq<SidebarAlerts.MetricChip> enemyChips = eval.buildAnyUnitChips(enemyCounts, Vars.content.units(), 1, true);
            assertEquals(2, enemyChips.size);
            assertEquals(UnitTypes.antumbra.uiIcon, enemyChips.get(0).icon);
            assertFalse(enemyChips.get(0).atCap, "Enemy chips must never mark player cap");
            assertEquals(UnitTypes.flare.uiIcon, enemyChips.get(1).icon);

            // Cleanup spawned units
            u1.remove();
            u2.remove();
            u3.remove();
            u4.remove();
            e1.remove();
            e2.remove();
            d1.remove();
            Groups.updatePooling();
        }finally{
            Vars.state.set(prevState);
        }
    }

    @Test
    void testTrackerUpdatesDoNotBumpTimelineVersion(){
        SidebarAlerts alerts = new SidebarAlerts();
        alerts.rules.load();

        int tlBefore = alerts.timelineVersion();
        int liveBefore = alerts.liveVersion();

        // Tracker-only update bumps liveVersion ONLY, never timelineVersion (prevents Chat twitching)
        alerts.upsertCustomStateAlert("custom.tracker", SidebarAlerts.Severity.info, "Units", "5", null, false, 0f, 0f,
            Seq.with(new SidebarAlerts.MetricChip(null, "5", false)), true);
        assertTrue(alerts.liveVersion() > liveBefore);
        assertEquals(tlBefore, alerts.timelineVersion(), "Tracker-only updates must NOT invalidate Chat timeline");
        assertTrue(alerts.entries.first().equalWidthIcons, "Live numeric trackers must enable equal-width icons");

        // Discrete event bumps BOTH liveVersion and timelineVersion
        alerts.recordCustomEventAlert("custom.ev", SidebarAlerts.Severity.warning, "Event", "hit", null, false, 0f, 0f);
        assertTrue(alerts.timelineVersion() > tlBefore);
    }

    @Test
    void testChatFeedReconcilerAppendsAndUpdatesInPlaceWithoutFullRebuild(){
        arc.scene.ui.layout.Table list = new arc.scene.ui.layout.Table();
        mindustry.ui.sidebar.ChatFeedReconciler rec = new mindustry.ui.sidebar.ChatFeedReconciler();
        int[] popCount = {0};

        // 1. Initial 2 rows append cleanly with 0 full rebuilds
        Seq<mindustry.ui.sidebar.ChatFeedReconciler.RowSpec> specs = Seq.with(
            new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("chat:1", "hello", 280f, 2f, t -> popCount[0]++),
            new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("alert:10", "destroyed:1", 280f, 2f, t -> popCount[0]++)
        );
        var r1 = rec.reconcile(list, specs);
        assertEquals(2, r1.appended);
        assertFalse(r1.fullRebuild);
        assertEquals(0, rec.totalFullRebuilds());
        assertEquals(2, popCount[0]);
        arc.scene.Element originalChatContainer = list.getChildren().get(0);
        arc.scene.Element originalAlertContainer = list.getChildren().get(1);

        // 2. Appending a new chat message leaves existing containers untouched (zero twitching / zero rebuild!)
        specs.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("chat:2", "world", 280f, 2f, t -> popCount[0]++));
        var r2 = rec.reconcile(list, specs);
        assertEquals(1, r2.appended);
        assertEquals(0, r2.updated);
        assertFalse(r2.fullRebuild);
        assertEquals(0, rec.totalFullRebuilds());
        assertEquals(3, popCount[0]);
        assertSame(originalChatContainer, list.getChildren().get(0), "Existing chat container must stay identical on append");
        assertSame(originalAlertContainer, list.getChildren().get(1), "Existing alert container must stay identical on append");

        // 3. Updating an alert in-place repopulates ONLY that alert slot (zero full rebuild!)
        specs.set(1, new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("alert:10", "destroyed:2", 280f, 2f, t -> popCount[0]++));
        var r3 = rec.reconcile(list, specs);
        assertEquals(0, r3.appended);
        assertEquals(1, r3.updated);
        assertFalse(r3.fullRebuild);
        assertEquals(0, rec.totalFullRebuilds());
        assertEquals(4, popCount[0]);
        assertSame(originalAlertContainer, list.getChildren().get(1), "Alert update must mutate its container in-place");

        // 4. Removing alert:10 preserves surviving chat containers without recreating them!
        specs.remove(1);
        var r4 = rec.reconcile(list, specs);
        assertEquals(1, r4.removed);
        assertEquals(0, r4.updated);
        assertEquals(0, r4.appended);
        assertEquals(4, popCount[0], "Surviving chat rows must NOT be re-populated when an alert is removed");
        assertEquals(2, list.getChildren().size);
        assertSame(originalChatContainer, list.getChildren().get(0));
    }

    @Test
    void testProcessorControlledUnitStickerClearsWhenProcessorDies(){
        State prevState = Vars.state.getState();
        try{
            mindustry.world.Tiles tiles = Vars.world.resize(12, 12);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 12; x++){
                for(int y = 0; y < 12; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();
            Vars.state.set(State.playing);
            Vars.world.tile(2, 2).setBlock(Blocks.coreShard, Team.sharded);
            Vars.world.tile(6, 6).setBlock(Blocks.microProcessor, Team.sharded);
            Building proc = Vars.world.tile(6, 6).build;
            assertNotNull(proc);

            Unit unit = UnitTypes.dagger.spawn(Team.sharded, 48f, 48f);
            Groups.updatePooling();

            // Initially uncontrolled -> activeProcessorController is null
            assertNull(UnitType.activeProcessorController(unit));

            // Processor takes control via LogicAI -> activeProcessorController returns processor
            mindustry.ai.types.LogicAI ai = new mindustry.ai.types.LogicAI();
            ai.controller = proc;
            unit.controller(ai);
            assertSame(proc, UnitType.activeProcessorController(unit));

            // Build reactive processor-control section while processor is alive
            arc.scene.ui.layout.Table controlHolder = UnitType.buildProcessorControlSection(
                unit,
                (holder, ctrl) -> holder.add(new arc.scene.ui.layout.Table()),
                (holder, cmd) -> holder.add(new arc.scene.ui.layout.Table())
            );
            assertTrue(controlHolder.getChildren().size > 0, "Processor-controlled unit sticker must show processor section");

            // Destroy the processor -> activeProcessorController immediately becomes null & section clears on act()!
            Vars.world.tile(6, 6).setAir();
            assertNull(UnitType.activeProcessorController(unit), "Dead processor must no longer report as active controller");
            controlHolder.act(0.05f);
            assertEquals(0, controlHolder.getChildren().size, "Sticker must immediately hide Processor Controlled section when processor dies");

            // Re-acquiring control from a new processor dynamically shows the section again!
            Vars.world.tile(8, 6).setBlock(Blocks.microProcessor, Team.sharded);
            Building proc2 = Vars.world.tile(8, 6).build;
            mindustry.ai.types.LogicAI ai2 = new mindustry.ai.types.LogicAI();
            ai2.controller = proc2;
            unit.controller(ai2);
            assertSame(proc2, UnitType.activeProcessorController(unit));
            controlHolder.act(0.05f);
            assertTrue(controlHolder.getChildren().size > 0, "Sticker must dynamically re-show processor section if unit becomes controlled again");

            unit.remove();
            Groups.updatePooling();
        }finally{
            Vars.state.set(prevState);
        }
    }

    @Test
    void testFlipAnimationSynchronizedTimingAndMonotonicRefreshToBottom(){
        // 1. Unified fade timing: refreshed alerts match normal chat lifetime (10s, 1s fade) & bump triggeredMillis to bottom
        assertEquals(mindustry.ui.fragments.LeftSidebarFragment.CollapsedChatEntry.LIFETIME_SEC, SidebarAlerts.EVENT_COLLAPSED_LIFETIME_SEC, 1e-4f);
        assertEquals(mindustry.ui.fragments.LeftSidebarFragment.CollapsedChatEntry.LIFETIME_SEC, SidebarAlerts.EVENT_COLLAPSED_OVERWRITE_LIFETIME_SEC, 1e-4f);
        assertEquals(mindustry.ui.fragments.LeftSidebarFragment.CollapsedChatEntry.FADE_SEC, SidebarAlerts.EVENT_COLLAPSED_FADE_SEC, 1e-4f);

        SidebarAlerts alerts = new SidebarAlerts();
        alerts.rules.load();
        alerts.recordPlayerPing("Alice", 32f, 32f, "north");
        alerts.recordPlayerPing("Bob", 64f, 64f, "south");
        assertEquals(2, alerts.entries.size);
        SidebarAlerts.AlertEntry alice = alerts.entries.get(0);
        SidebarAlerts.AlertEntry bob = alerts.entries.get(1);
        assertTrue(bob.triggeredMillis > alice.triggeredMillis);

        // Alice pings again -> single combined card bumps triggeredMillis past Bob (moves to bottom) and resets to 10s
        alice.collapsedRemainingSec = 3.0f;
        alerts.recordPlayerPing("Alice", 48f, 48f, "north2");
        assertEquals(2, alerts.entries.size);
        assertTrue(alice.triggeredMillis > bob.triggeredMillis, "Refreshed alert must move past newer entries to the bottom");
        assertEquals(SidebarAlerts.EVENT_COLLAPSED_LIFETIME_SEC, alice.collapsedRemainingSec, 1e-4f);

        // 2. Synchronized FLIP animation: passive chat rows glide UP in front, active refreshed alert glides DOWN behind
        mindustry.ui.sidebar.ChatFeedReconciler rec = new mindustry.ui.sidebar.ChatFeedReconciler();
        mindustry.ui.sidebar.ChatFeedReconciler.FlipFeedTable list = new mindustry.ui.sidebar.ChatFeedReconciler.FlipFeedTable();
        Seq<mindustry.ui.sidebar.ChatFeedReconciler.RowSpec> specs = new Seq<>();
        specs.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("alert:1", "v1", 260f, 2f, t -> t.add().height(24f)));
        specs.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("chat:1", "c1", 260f, 2f, t -> t.add().height(24f)));
        specs.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("chat:2", "c2", 260f, 2f, t -> t.add().height(24f)));
        rec.reconcile(list, specs, true, true, -1f);
        list.pack();
        list.layout();

        // Move alert:1 from top (index 0) to bottom (index 2)
        Seq<mindustry.ui.sidebar.ChatFeedReconciler.RowSpec> moved = new Seq<>();
        moved.add(specs.get(1));
        moved.add(specs.get(2));
        moved.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("alert:1", "v2", 260f, 2f, t -> t.add().height(24f)));
        var res = rec.reconcile(list, moved, true, true, -1f);
        assertEquals(1, res.movedToBottom);

        var chat1Slot = (mindustry.ui.sidebar.ChatFeedReconciler.FlipSlotTable)list.getChildren().get(0);
        var chat2Slot = (mindustry.ui.sidebar.ChatFeedReconciler.FlipSlotTable)list.getChildren().get(1);
        var alertSlot = (mindustry.ui.sidebar.ChatFeedReconciler.FlipSlotTable)list.getChildren().get(2);

        // Passive chat rows glide UP (negative offset -> 0, NOT activeMover -> drawn in front)
        assertTrue(chat1Slot.isFlipActive());
        assertFalse(chat1Slot.isActiveMover());
        assertTrue(chat1Slot.currentFlipOffsetY() < -10f);
        assertTrue(chat2Slot.isFlipActive());
        assertFalse(chat2Slot.isActiveMover());
        assertTrue(chat2Slot.currentFlipOffsetY() < -10f);

        // Active refreshed alert glides DOWN (positive offset -> 0, activeMover == true -> drawn in the back!)
        assertTrue(alertSlot.isFlipActive());
        assertTrue(alertSlot.isActiveMover(), "Refreshed alert moving to bottom must draw behind passive chat");
        assertTrue(alertSlot.currentFlipOffsetY() > 20f);

        // Halfway through FLIP_DURATION_SEC: all 3 are still animating synchronously
        float prevDelta = arc.util.Time.delta;
        try{
            arc.util.Time.delta = 0f;
            float half = mindustry.ui.sidebar.ChatFeedReconciler.FLIP_DURATION_SEC * 0.5f;
            list.act(half);
            assertTrue(chat1Slot.isFlipActive());
            assertTrue(alertSlot.isFlipActive());

            // At FLIP_DURATION_SEC: passive chat and active alert finish at the exact same time
            list.act(half + 0.01f);
            assertFalse(chat1Slot.isFlipActive());
            assertFalse(chat2Slot.isFlipActive());
            assertFalse(alertSlot.isFlipActive());
            assertFalse(alertSlot.isActiveMover());
            assertEquals(0f, chat1Slot.translation.y, 1e-4f);
            assertEquals(0f, alertSlot.translation.y, 1e-4f);
        }finally{
            arc.util.Time.delta = prevDelta;
        }

        // 3. Regression: short chat inside a tall ScrollPane must NOT make stationary rows above the moved alert jump!
        mindustry.ui.sidebar.ChatFeedReconciler scrollRec = new mindustry.ui.sidebar.ChatFeedReconciler();
        mindustry.ui.sidebar.ChatFeedReconciler.FlipFeedTable scrollList = new mindustry.ui.sidebar.ChatFeedReconciler.FlipFeedTable();
        scrollList.top().left();
        arc.scene.ui.ScrollPane pane = new arc.scene.ui.ScrollPane(scrollList, new arc.scene.ui.ScrollPane.ScrollPaneStyle());
        pane.setSize(280f, 500f);

        Seq<mindustry.ui.sidebar.ChatFeedReconciler.RowSpec> s1 = new Seq<>();
        s1.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("chat:0", "c0", 260f, 2f, t -> t.add().height(24f)));
        s1.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("alert:ping", "p1", 260f, 2f, t -> t.add().height(24f)));
        s1.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("chat:1", "c1", 260f, 2f, t -> t.add().height(24f)));
        scrollRec.reconcile(scrollList, s1, true, true, -1f, pane::layout);
        pane.layout();
        scrollList.layout();

        // Move alert:ping from index 1 to index 2; chat:0 above it must stay 100% stationary!
        Seq<mindustry.ui.sidebar.ChatFeedReconciler.RowSpec> s2 = new Seq<>();
        s2.add(s1.get(0));
        s2.add(s1.get(2));
        s2.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("alert:ping", "p2", 260f, 2f, t -> t.add().height(24f)));
        scrollRec.reconcile(scrollList, s2, true, true, -1f, pane::layout);

        var topChat = (mindustry.ui.sidebar.ChatFeedReconciler.FlipSlotTable)scrollList.getChildren().get(0);
        var risingChat = (mindustry.ui.sidebar.ChatFeedReconciler.FlipSlotTable)scrollList.getChildren().get(1);
        var movingPing = (mindustry.ui.sidebar.ChatFeedReconciler.FlipSlotTable)scrollList.getChildren().get(2);
        assertFalse(topChat.isFlipActive(), "Chat rows above a moved alert must NOT jump or drop");
        assertEquals(0f, topChat.translation.y, 1e-4f);
        assertTrue(risingChat.isFlipActive() && !risingChat.isActiveMover());
        assertTrue(movingPing.isFlipActive() && movingPing.isActiveMover());

        // 4. Hidden Chat tab: reorder settles immediately with zero pending/frozen FLIP animation
        scrollRec.cancelAnimations();
        assertFalse(risingChat.isFlipActive());
        assertFalse(movingPing.isFlipActive());
        Seq<mindustry.ui.sidebar.ChatFeedReconciler.RowSpec> s3 = new Seq<>();
        s3.add(s2.get(1));
        s3.add(s2.get(2));
        s3.add(new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("chat:0", "c0-moved", 260f, 2f, t -> t.add().height(24f)));
        scrollRec.reconcile(scrollList, s3, false, true, -1f, pane::layout);
        for(int i = 0; i < scrollList.getChildren().size; i++){
            var slot = (mindustry.ui.sidebar.ChatFeedReconciler.FlipSlotTable)scrollList.getChildren().get(i);
            assertFalse(slot.isFlipActive(), "Hidden Chat tab must not queue frozen FLIP animations");
            assertEquals(0f, slot.translation.y, 1e-4f);
        }
    }

    @Test
    void testWatcherNotifColorPresetsCustomHexPersistenceAndLiveSync(){
        assertEquals("ff3838", mindustry.ui.sidebar.SidebarTheme.normalizeHex6("#FF3838"));
        assertEquals("34ab99", mindustry.ui.sidebar.SidebarTheme.normalizeHex6("34ab99ff"));
        assertNull(mindustry.ui.sidebar.SidebarTheme.normalizeHex6("not-a-color"));
        assertTrue(mindustry.ui.sidebar.SidebarTheme.isPresetNotifHex("ffd37f"));
        assertFalse(mindustry.ui.sidebar.SidebarTheme.isPresetNotifHex("123456"));

        SidebarAlerts alerts = new SidebarAlerts();
        alerts.rules.load();
        WatcherRules.WatcherRule custom = new WatcherRules.WatcherRule();
        custom.id = "custom.color.test";
        custom.name = "Low Silicon";
        custom.triggerType = WatcherRules.TriggerType.coreItemAmount;
        custom.notifyColor = "34ab99";
        alerts.rules.upsertRule(custom, alerts);

        // JSON round-trip preserves custom notifyColor
        String json = alerts.rules.toJson();
        WatcherRules reloaded = new WatcherRules();
        reloaded.loadFromJson(json);
        WatcherRules.WatcherRule found = reloaded.findRuleById("custom.color.test");
        assertNotNull(found);
        assertEquals("34ab99", found.notifyColor);
        assertEquals(arc.graphics.Color.valueOf("34ab99").rgba8888(), found.resolveNotifColor().rgba8888());

        // Live alert reflects rule color immediately and updates fingerprint when rule color is edited
        alerts.recordCustomEventAlert(custom.id, SidebarAlerts.Severity.warning, "Low Si", "100", null, false, 0f, 0f);
        SidebarAlerts.AlertEntry entry = alerts.entries.find(e -> custom.id.equals(e.ruleId));
        assertNotNull(entry);
        assertEquals(arc.graphics.Color.valueOf("34ab99").rgba8888(),
            mindustry.ui.sidebar.AlertRowView.resolveAlertAccentColor(alerts, entry).rgba8888());
        String fpBefore = mindustry.ui.sidebar.AlertRowView.fingerprint(alerts, entry);

        WatcherRules.WatcherRule edited = custom.copy();
        edited.notifyColor = "c49bff";
        assertFalse(custom.contentEquals(edited), "Changing notifyColor must mark watcher rule dirty");
        alerts.rules.upsertRule(edited, alerts);
        assertEquals(arc.graphics.Color.valueOf("c49bff").rgba8888(),
            mindustry.ui.sidebar.AlertRowView.resolveAlertAccentColor(alerts, entry).rgba8888());
        assertNotEquals(fpBefore, mindustry.ui.sidebar.AlertRowView.fingerprint(alerts, entry));
    }

    @Test
    void testCollapsedHudPanelAtomicClearAndLiveFadingSeparation(){
        SidebarAlerts alerts = new SidebarAlerts();
        alerts.rules.load();
        mindustry.ui.sidebar.CollapsedHudPanel panel = new mindustry.ui.sidebar.CollapsedHudPanel(
            alerts,
            new mindustry.ui.sidebar.CollapsedHudPanel.ChatRowHost(){
                @Override public String chatMessageFingerprint(String rawMsg, String targetLang){ return rawMsg; }
                @Override public void populateChatMessageContent(arc.scene.ui.layout.Table c, String r, String t, float w, arc.func.Floatp a){}
                @Override public void onCollapsedChatClicked(String rawMsg, String targetLang){}
            },
            () -> true
        );

        // 1. Live persistent tracker stays excluded from fading chronological feed (lives in liveHost strip)
        alerts.upsertCustomStateAlert("always.mega", SidebarAlerts.Severity.info, "Ally Mega", "3", null, false, 0f, 0f);
        alerts.recordCustomEventAlert("evt.ping", SidebarAlerts.Severity.warning, "Ping", "A", null, false, 0f, 0f);
        panel.addCollapsedChat("hello", 100L);

        Seq<Object> fading = panel.buildFadingFeedChronological();
        assertEquals(2, fading.size, "Fading feed must contain discrete event + chat, excluding persistent [Always] tracker");
        assertTrue(fading.contains(o -> o instanceof SidebarAlerts.AlertEntry ae && "evt.ping".equals(ae.ruleId)));
        assertTrue(fading.contains(o -> o instanceof mindustry.ui.fragments.LeftSidebarFragment.CollapsedChatEntry));
        assertFalse(fading.contains(o -> o instanceof SidebarAlerts.AlertEntry ae && "always.mega".equals(ae.ruleId)));

        Seq<Object> merged = panel.buildMergedFeedChronological();
        assertEquals(3, merged.size, "Merged feed snapshot includes persistent tracker + discrete event + chat");

        // 2. Atomic clearCollapsedChats() clears BOTH liveReconciler and fadingReconciler alongside their tables
        Seq<mindustry.ui.sidebar.ChatFeedReconciler.RowSpec> liveSpecs = Seq.with(
            new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("clive:1", "v1", 260f, 2f, t -> t.add().height(20f))
        );
        Seq<mindustry.ui.sidebar.ChatFeedReconciler.RowSpec> fadeSpecs = Seq.with(
            new mindustry.ui.sidebar.ChatFeedReconciler.RowSpec("cchat:1", "v1", 260f, 0f, t -> t.add().height(20f))
        );
        panel.liveReconciler().reconcile(panel.liveHost(), liveSpecs);
        panel.fadingReconciler().reconcile(panel.fadingHost(), fadeSpecs);
        assertEquals(1, panel.liveReconciler().slotCount());
        assertEquals(1, panel.fadingReconciler().slotCount());
        assertEquals(1, panel.liveHost().getChildren().size);
        assertEquals(1, panel.fadingHost().getChildren().size);

        panel.clearCollapsedChats();
        assertEquals(0, panel.getCollapsedChats().size);
        assertEquals(0, panel.liveReconciler().slotCount(), "clearCollapsedChats must clear liveReconciler atomically");
        assertEquals(0, panel.fadingReconciler().slotCount(), "clearCollapsedChats must clear fadingReconciler atomically");
        assertEquals(0, panel.liveHost().getChildren().size);
        assertEquals(0, panel.fadingHost().getChildren().size);

        // 3. Server overlay refresh grace window prevents 1-frame vanish on jitter
        panel.putServerOverlay("TPS 60", "tps", 1.0f, arc.util.Align.topLeft, 10, 10, 0, 0);
        panel.tickServerOverlays(1.20f); // slightly past 1.0s nominal duration, within 0.45s grace
        assertEquals(1, panel.getServerOverlays().size, "Overlay should survive brief jitter inside refresh grace");
        panel.tickServerOverlays(0.40f); // now past 1.0 + 0.45s grace -> expires cleanly
        assertEquals(0, panel.getServerOverlays().size);
    }
}
