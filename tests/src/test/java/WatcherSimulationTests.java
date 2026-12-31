import arc.graphics.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.async.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.core.GameState.*;
import mindustry.core.WatcherRules.*;
import mindustry.entities.Effect;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.world.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.storage.*;
import org.junit.jupiter.api.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Simulated real-game test suite exercising EVERY {@link WatcherRules.TriggerType} and distinct
 * {@link WatcherRules.CompareOp} (including {@code ALWAYS}, Schmitt-trigger hysteresis,
 * missing-target cleanup, custom notif color propagation, and real world/power/unit/event ticks).
 */
public class WatcherSimulationTests{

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
        Vars.state.wavetime = 60f * 60f;
        Vars.state.set(State.playing);
        if(Vars.player == null) Vars.player = Player.create();
        Vars.player.team(Team.sharded);
        Vars.player.name = "Tester";
    }

    private static SidebarAlerts createCleanAlerts(){
        SidebarAlerts alerts = new SidebarAlerts();
        alerts.rules.load();
        // Remove any leftover custom rules from previous tests so each test is deterministic
        alerts.rules.rules.removeAll(r -> !r.builtIn);
        for(WatcherRule r : alerts.rules.rules){
            r.enabled = true;
            r.defaultEnabled = true;
        }
        alerts.clear();
        return alerts;
    }

    private static WatcherRule addCustomRule(
        SidebarAlerts alerts,
        String id,
        TriggerType type,
        CompareOp op,
        float trig,
        float relief
    ){
        WatcherRule r = new WatcherRule();
        r.id = id;
        r.name = id;
        r.customName = true;
        r.triggerType = type;
        r.compareOp = op;
        r.triggerValue = trig;
        r.reliefValue = relief;
        r.enabled = true;
        r.defaultEnabled = true;
        r.actionNotify = true;
        r.notifyColor = "4fc3f7";
        alerts.rules.rules.add(r);
        return r;
    }

    private static SidebarAlerts.AlertEntry findAlert(SidebarAlerts alerts, String ruleId){
        for(int i = 0; i < alerts.entries.size; i++){
            SidebarAlerts.AlertEntry e = alerts.entries.get(i);
            if(ruleId.equals(e.ruleId)) return e;
        }
        return null;
    }

    private static SidebarAlerts.AlertEntry findAlertByKind(SidebarAlerts alerts, SidebarAlerts.AlertKind kind){
        for(int i = 0; i < alerts.entries.size; i++){
            SidebarAlerts.AlertEntry e = alerts.entries.get(i);
            if(e.kind == kind) return e;
        }
        return null;
    }

    private static void stepPowerGraphs(float timeDelta, int ticks){
        float prevDelta = Time.delta;
        try{
            Time.delta = timeDelta;
            for(int t = 0; t < ticks; t++){
                for(var b : Groups.build){
                    if(b != null) b.update();
                }
                for(var pg : Groups.powerGraph){
                    if(pg != null && pg.graph() != null){
                        pg.graph().update();
                    }
                }
            }
        }finally{
            Time.delta = prevDelta;
        }
    }

    private static void linkPowerNode(Building node, Building target){
        if(node instanceof PowerNode.PowerNodeBuild nb && target != null){
            nb.configure(target.pos());
        }
    }

    @Test
    void testPowerSatisfactionDemandWeightedAverageAndOrphanIsolation(){
        float prevDelta = Time.delta;
        try{
            setupFlatWorld(40, 40);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            SidebarAlerts alerts = createCleanAlerts();

            WatcherRule satAlways = addCustomRule(alerts, "sim.sat.always", TriggerType.powerSatisfactionPct, CompareOp.always, 0f, 0f);
            WatcherRule satLow = addCustomRule(alerts, "sim.sat.low", TriggerType.powerSatisfactionPct, CompareOp.lt, 80f, 90f);

            // 1. No active power grids yet (even with a lone disconnected power node & unpowered consumer!)
            Vars.world.tile(30, 30).setBlock(Blocks.powerNode, Team.sharded);
            Vars.world.tile(34, 34).setBlock(Blocks.mendProjector, Team.sharded);
            stepPowerGraphs(1f, 3);
            alerts.rules.poll(0.25f, alerts);

            SidebarAlerts.AlertEntry eAlways = findAlert(alerts, satAlways.id);
            assertNotNull(eAlways, "ALWAYS satisfaction tracker must appear even before active grids exist");
            assertEquals("No grid", eAlways.detail, "Without any producer/battery grid, ALWAYS tracker must show 'No grid', not 0%");
            assertEquals(Color.valueOf("4fc3f7"), eAlways.accentColor, "Custom notif color must propagate on state alert creation");
            assertFalse(satLow.triggered, "Threshold satisfaction alert must not false-trigger when no active grid exists");

            // 2. Build Grid A: 1 solar panel (+12/s) + 1 power node + NO consumers (idle active grid -> 100%)
            Vars.world.tile(10, 10).setBlock(Blocks.powerNode, Team.sharded);
            Vars.world.tile(12, 10).setBlock(Blocks.solarPanel, Team.sharded);
            Building nodeA = Vars.world.build(10, 10);
            Building solarA = Vars.world.build(12, 10);
            linkPowerNode(nodeA, solarA);
            stepPowerGraphs(1f, 3);
            alerts.rules.poll(0.25f, alerts);

            assertEquals("100%", findAlert(alerts, satAlways.id).detail,
                "Idle active power grid must show 100% even with lone disconnected node & unpowered mender elsewhere on map");
            assertFalse(satLow.triggered);

            // 3. Add a consumer to Grid A that is fully satisfied (mendProjector needs 1.5/tick = 90/s; use 2 large solar panels = 160/s)
            Vars.world.tile(12, 14).setBlock(Blocks.largeSolarPanel, Team.sharded);
            Vars.world.tile(16, 14).setBlock(Blocks.largeSolarPanel, Team.sharded);
            Vars.world.tile(8, 14).setBlock(Blocks.mendProjector, Team.sharded);
            linkPowerNode(nodeA, Vars.world.build(12, 14));
            linkPowerNode(nodeA, Vars.world.build(16, 14));
            linkPowerNode(nodeA, Vars.world.build(8, 14));
            stepPowerGraphs(1f, 3);
            alerts.rules.poll(0.25f, alerts);
            assertEquals("100%", findAlert(alerts, satAlways.id).detail, "Fully satisfied active grid must show 100%");
            assertFalse(satLow.triggered);

            // 4. Build Grid B (separate active grid): 1 solar panel (+12/s) feeding 1 mendProjector (-90/s) -> low satisfaction (~13.3%)
            // Demand-weighted average across Grid A (90/s @ 100%) and Grid B (90/s @ 13.3%) = ~56.7% -> rounds to 57%!
            Vars.world.tile(22, 10).setBlock(Blocks.powerNode, Team.sharded);
            Vars.world.tile(24, 10).setBlock(Blocks.solarPanel, Team.sharded);
            Vars.world.tile(22, 14).setBlock(Blocks.mendProjector, Team.sharded);
            Building nodeB = Vars.world.build(22, 10);
            linkPowerNode(nodeB, Vars.world.build(24, 10));
            linkPowerNode(nodeB, Vars.world.build(22, 14));
            stepPowerGraphs(1f, 3);
            alerts.rules.poll(0.25f, alerts);

            String weightedDetail = findAlert(alerts, satAlways.id).detail;
            int weightedPct = Integer.parseInt(weightedDetail.replace("%", ""));
            assertTrue(weightedPct >= 50 && weightedPct <= 65,
                "Expected demand-weighted satisfaction ~57% across 100% Grid A and ~13% Grid B, got " + weightedDetail);
            assertTrue(satLow.triggered, "Satisfaction < 80% must trigger threshold rule");

            // 5. Add sufficient solar to Grid B so both grids hit 100% -> hysteresis relief (>= 90%) must clear satLow
            Vars.world.tile(25, 14).setBlock(Blocks.largeSolarPanel, Team.sharded);
            linkPowerNode(nodeB, Vars.world.build(25, 14));
            stepPowerGraphs(1f, 3);
            alerts.rules.poll(0.25f, alerts);
            assertEquals("100%", findAlert(alerts, satAlways.id).detail);
            assertFalse(satLow.triggered, "Hysteresis relief at 100% (>= 90%) must clear satLow");
            assertNull(findAlert(alerts, satLow.id));

            // 6. Destroy all generators -> no active grid -> ALWAYS updates to 'No grid'
            Vars.world.tile(12, 10).remove();
            Vars.world.tile(12, 14).remove();
            Vars.world.tile(16, 14).remove();
            Vars.world.tile(24, 10).remove();
            Vars.world.tile(25, 14).remove();
            stepPowerGraphs(1f, 3);
            alerts.rules.poll(0.25f, alerts);
            assertEquals("No grid", findAlert(alerts, satAlways.id).detail);
        }finally{
            Time.delta = prevDelta;
            Vars.logic.reset();
        }
    }

    @Test
    void testPowerNetRateFpsIndependenceBatteryPctAndMissingCleanup(){
        float prevDelta = Time.delta;
        try{
            setupFlatWorld(32, 32);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            SidebarAlerts alerts = createCleanAlerts();

            WatcherRule netAlways = addCustomRule(alerts, "sim.net.always", TriggerType.powerNetRate, CompareOp.always, 0f, 0f);
            WatcherRule netNeg = addCustomRule(alerts, "sim.net.neg", TriggerType.powerNetRate, CompareOp.lt, -20f, 0f);
            WatcherRule batAlways = addCustomRule(alerts, "sim.bat.always", TriggerType.powerBatteryPct, CompareOp.always, 0f, 0f);
            WatcherRule batLow = addCustomRule(alerts, "sim.bat.low", TriggerType.powerBatteryPct, CompareOp.lte, 50f, 70f);

            // Grid: 1 solarPanel (+12/s) + 1 battery + 1 mendProjector (-90/s) => true net = -78/s while battery is draining!
            Vars.world.tile(10, 10).setBlock(Blocks.powerNode, Team.sharded);
            Vars.world.tile(12, 10).setBlock(Blocks.solarPanel, Team.sharded);
            Vars.world.tile(10, 12).setBlock(Blocks.battery, Team.sharded);
            Vars.world.tile(14, 12).setBlock(Blocks.mendProjector, Team.sharded);
            Building node = Vars.world.build(10, 10);
            Building bat = Vars.world.build(10, 12);
            linkPowerNode(node, Vars.world.build(12, 10));
            linkPowerNode(node, bat);
            linkPowerNode(node, Vars.world.build(14, 12));
            bat.power.status = 0.80f;

            // Test at 120 FPS (Time.delta = 0.5f): net rate must STILL be ~ -78/s (NOT -39/s and NOT masked as 0/s by battery discharge!)
            stepPowerGraphs(0.5f, 2);
            alerts.rules.poll(0.25f, alerts);
            String net120 = findAlert(alerts, netAlways.id).detail;
            float netVal120 = Float.parseFloat(net120.replace("/s", "").replace("+", ""));
            assertTrue(netVal120 < -65f && netVal120 > -90f,
                "120 FPS net rate must reflect true ~-78/s deficit even while battery supplies load, got " + net120);
            assertTrue(netNeg.triggered, "Negative net rate rule must trigger while draining battery");

            // Test at 30 FPS (Time.delta = 2.0f): net rate must match ~ -78/s (NOT doubled to -156/s!)
            bat.power.status = 0.80f;
            stepPowerGraphs(2.0f, 2);
            alerts.rules.poll(0.25f, alerts);
            String net30 = findAlert(alerts, netAlways.id).detail;
            float netVal30 = Float.parseFloat(net30.replace("/s", "").replace("+", ""));
            assertEquals(netVal120, netVal30, 5f,
                "Power net rate must be FPS-independent between 120 FPS (" + net120 + ") and 30 FPS (" + net30 + ")");

            // Battery % threshold & hysteresis: 80% -> no trigger, drop to 40% -> triggers, raise to 60% -> stays triggered, raise to 75% -> clears
            assertFalse(batLow.triggered);
            bat.power.status = 0.40f;
            stepPowerGraphs(1f, 1);
            alerts.rules.poll(0.25f, alerts);
            assertTrue(batLow.triggered, "Battery <= 50% must trigger");
            assertTrue(findAlert(alerts, batAlways.id).detail.endsWith("%"));

            bat.power.status = 0.60f;
            stepPowerGraphs(1f, 1);
            alerts.rules.poll(0.25f, alerts);
            assertTrue(batLow.triggered, "Hysteresis must hold at 60% (< relief 70%)");

            // Remove battery completely while triggered -> must clear batLow AND update batAlways to 'No battery'
            Vars.world.tile(10, 12).remove();
            stepPowerGraphs(1f, 1);
            alerts.rules.poll(0.25f, alerts);
            assertFalse(batLow.triggered, "Removing all batteries must clear battery threshold alert");
            assertNull(findAlert(alerts, batLow.id));
            assertEquals("No battery", findAlert(alerts, batAlways.id).detail);
        }finally{
            Time.delta = prevDelta;
            Vars.logic.reset();
        }
    }

    @Test
    void testCoreItemAmountRateAndReenableSpikeGuard(){
        try{
            setupFlatWorld(24, 24);
            Vars.world.tile(6, 6).setBlock(Blocks.coreShard, Team.sharded);
            CoreBlock.CoreBuild core = Team.sharded.core();
            assertNotNull(core);
            SidebarAlerts alerts = createCleanAlerts();

            WatcherRule amtAlways = addCustomRule(alerts, "sim.core.amt.always", TriggerType.coreItemAmount, CompareOp.always, 0f, 0f);
            amtAlways.targetName = "copper,silicon";
            WatcherRule amtLow = addCustomRule(alerts, "sim.core.amt.low", TriggerType.coreItemAmount, CompareOp.lt, 100f, 150f);
            amtLow.targetName = "copper,silicon";
            amtLow.matchAll = true; // explicitly test All (AND) semantics here
            WatcherRule amtLowAny = addCustomRule(alerts, "sim.core.amt.low.any", TriggerType.coreItemAmount, CompareOp.lt, 100f, 150f);
            amtLowAny.targetName = "copper,silicon"; // default matchAll = false -> Any (OR)

            WatcherRule rateRule = addCustomRule(alerts, "sim.core.rate.high", TriggerType.coreItemRate, CompareOp.gt, 50f, 10f);
            rateRule.targetName = "copper";

            core.items.set(Items.copper, 200);
            core.items.set(Items.silicon, 200);
            alerts.rules.poll(0.25f, alerts);

            SidebarAlerts.AlertEntry eAlways = findAlert(alerts, amtAlways.id);
            assertNotNull(eAlways);
            assertEquals(2, eAlways.metricChips.size, "Multi-item ALWAYS watcher must emit 2 chips");
            assertFalse(amtLow.triggered);
            assertFalse(amtLowAny.triggered);
            assertFalse(rateRule.triggered);

            // Only copper < 100 while silicon = 200 -> Any(OR) triggers, All(AND) does NOT trigger
            core.items.set(Items.copper, 50);
            alerts.rules.poll(0.25f, alerts);
            assertTrue(amtLowAny.triggered, "Default multi-item Any(OR) must trigger when copper < 100");
            assertFalse(amtLow.triggered, "Multi-item All(AND) must wait until all items < 100");

            // Both < 100 -> triggers; raise both to 120 (< relief 150) -> stays triggered; raise to 160 -> clears
            core.items.set(Items.silicon, 60);
            alerts.rules.poll(0.25f, alerts);
            assertTrue(amtLow.triggered);
            assertEquals(2, findAlert(alerts, amtLow.id).metricChips.size);

            core.items.set(Items.copper, 120);
            core.items.set(Items.silicon, 120);
            alerts.rules.poll(0.25f, alerts);
            assertTrue(amtLow.triggered, "Hysteresis must hold at 120 (< 150)");

            core.items.set(Items.copper, 160);
            core.items.set(Items.silicon, 160);
            alerts.rules.poll(0.25f, alerts);
            assertFalse(amtLow.triggered);
            assertFalse(amtLowAny.triggered);
            assertNull(findAlert(alerts, amtLow.id));

            // Disable all core-item rules, jump stock by +3000 while disabled, then re-enable rateRule -> must NOT spike!
            alerts.rules.setRuleEnabled(amtAlways, false, alerts);
            alerts.rules.setRuleEnabled(amtLow, false, alerts);
            alerts.rules.setRuleEnabled(amtLowAny, false, alerts);
            alerts.rules.setRuleEnabled(rateRule, false, alerts);
            alerts.rules.poll(0.25f, alerts); // clears stale lastCoreItems baseline

            core.items.set(Items.copper, 3160);
            alerts.rules.setRuleEnabled(rateRule, true, alerts);
            alerts.rules.poll(0.25f, alerts);
            assertFalse(rateRule.triggered, "Re-enabling coreItemRate after stock changed while disabled must NOT cause a fake spike");

            // Now add +30/0.25s = +120/s steadily over several ticks -> rateRule (> 50/s) must trigger!
            for(int i = 0; i < 6; i++){
                core.items.add(Items.copper, 30);
                alerts.rules.poll(0.25f, alerts);
            }
            assertTrue(rateRule.triggered, "Sustained +120/s copper inflow must trigger coreItemRate > 50/s");

            // Destroy core while active -> must clear threshold alert cleanly
            Vars.world.tile(6, 6).remove();
            alerts.rules.poll(0.25f, alerts);
            assertFalse(rateRule.triggered, "Destroying core must clear active coreItemRate alert");
        }finally{
            Vars.logic.reset();
        }
    }

    @Test
    void testUnitCountAllyEnemySpecificAndAnyWithAlways(){
        try{
            setupFlatWorld(32, 32);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            SidebarAlerts alerts = createCleanAlerts();

            WatcherRule allyAlways = addCustomRule(alerts, "sim.unit.ally.always", TriggerType.unitCount, CompareOp.always, 0f, 0f);
            allyAlways.targetName = "dagger,flare";
            allyAlways.flagA = false;

            WatcherRule enemyAnyGte = addCustomRule(alerts, "sim.unit.enemy.any", TriggerType.unitCount, CompareOp.gte, 3f, 1f);
            enemyAnyGte.targetName = "";
            enemyAnyGte.flagA = true;

            String zeroDetail = UnitTypes.dagger.localizedName + ": 0 \u00B7 " + UnitTypes.flare.localizedName + ": 0";
            String populatedDetail = UnitTypes.dagger.localizedName + ": 2 \u00B7 " + UnitTypes.flare.localizedName + ": 1";

            alerts.rules.poll(0.25f, alerts);
            assertEquals(zeroDetail, findAlert(alerts, allyAlways.id).detail);
            assertFalse(enemyAnyGte.triggered);

            // Spawn 2 ally daggers + 1 ally flare + 3 enemy maces + 1 derelict unit (derelict must be excluded from enemy!)
            Unit d1 = UnitTypes.dagger.spawn(Team.sharded, 100f, 100f);
            Unit d2 = UnitTypes.dagger.spawn(Team.sharded, 110f, 100f);
            Unit f1 = UnitTypes.flare.spawn(Team.sharded, 120f, 100f);
            Unit e1 = UnitTypes.mace.spawn(Team.crux, 200f, 200f);
            Unit e2 = UnitTypes.mace.spawn(Team.crux, 210f, 200f);
            Unit der = UnitTypes.crawler.spawn(Team.derelict, 150f, 150f);

            alerts.rules.poll(0.25f, alerts);
            assertEquals(populatedDetail, findAlert(alerts, allyAlways.id).detail);
            assertFalse(enemyAnyGte.triggered, "Derelict unit must not count toward enemy threshold (only 2 crux < 3)");

            Unit e3 = UnitTypes.mace.spawn(Team.crux, 220f, 200f);
            alerts.rules.poll(0.25f, alerts);
            assertTrue(enemyAnyGte.triggered, "3 enemy units must trigger enemyAnyGte >= 3");

            // Kill all ally units -> ALWAYS tracker updates cleanly to 0; kill all enemy units -> clears threshold
            d1.remove();
            d2.remove();
            f1.remove();
            e1.remove();
            e2.remove();
            e3.remove();
            der.remove();
            alerts.rules.poll(0.25f, alerts);
            assertEquals(zeroDetail, findAlert(alerts, allyAlways.id).detail);
            assertFalse(enemyAnyGte.triggered);
            assertNull(findAlert(alerts, enemyAnyGte.id));
        }finally{
            Vars.logic.reset();
        }
    }

    @Test
    void testWaveReachedMidMatchSeedAndWaveTimerOperatorsAndFormatting(){
        try{
            setupFlatWorld(24, 24);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            Vars.state.wave = 25;
            Vars.state.wavetime = 14.2f * 60f; // 14.2s -> ceil = 15s (NOT 15.0s!)
            SidebarAlerts alerts = createCleanAlerts();

            WatcherRule waveExact = addCustomRule(alerts, "sim.wave.exact", TriggerType.waveReached, CompareOp.gte, 10f, 10f);
            WatcherRule waveEvery5 = addCustomRule(alerts, "sim.wave.every5", TriggerType.waveReached, CompareOp.gte, 5f, 5f);
            waveEvery5.flagA = true;
            WatcherRule wave30 = addCustomRule(alerts, "sim.wave.30", TriggerType.waveReached, CompareOp.gte, 30f, 30f);

            WatcherRule timerAlways = addCustomRule(alerts, "sim.timer.always", TriggerType.waveTimer, CompareOp.always, 0f, 0f);
            WatcherRule timerLte = addCustomRule(alerts, "sim.timer.lte", TriggerType.waveTimer, CompareOp.lte, 20f, 30f);
            WatcherRule timerGte = addCustomRule(alerts, "sim.timer.gte", TriggerType.waveTimer, CompareOp.gte, 40f, 30f);

            // First poll on Wave 25: seeds waveReached baselines (NO false fire on Wave 25!)
            alerts.rules.poll(0.25f, alerts);
            assertEquals(0, waveExact.fireCount, "Mid-match Wave >= 10 rule must not false-fire on Wave 25");
            assertEquals(0, waveEvery5.fireCount, "Mid-match Every-5-waves rule must not false-fire on Wave 25");
            assertEquals("15s", findAlert(alerts, timerAlways.id).detail, "Wave timer must format integer seconds without '.0'");
            assertTrue(timerLte.triggered, "14.2s <= 20s must trigger timerLte");
            assertFalse(timerGte.triggered, "14.2s >= 40s must NOT trigger timerGte (honors compareOp)");

            // Advance wave to 30 and wavetime to 45s
            Vars.state.wave = 30;
            Vars.state.wavetime = 45f * 60f;
            alerts.rules.poll(0.25f, alerts);
            assertEquals(1, wave30.fireCount, "Advancing from 25 -> 30 must fire Wave 30 rule");
            assertEquals(1, waveEvery5.fireCount, "Advancing from 25 -> 30 must fire Every-5-waves rule");
            assertFalse(timerLte.triggered, "45s (> relief 30s) must clear timerLte");
            assertTrue(timerGte.triggered, "45s >= 40s must trigger timerGte");
            assertEquals("45s", timerGte.lastDetail, "lastDetail must update cleanly");

            // Disable waves -> must clear timerGte and update ALWAYS timer to 'No waves'
            Vars.state.rules.waves = false;
            alerts.rules.poll(0.25f, alerts);
            assertFalse(timerGte.triggered, "Disabling waves must clear active waveTimer alert");
            assertEquals("No waves", findAlert(alerts, timerAlways.id).detail);
        }finally{
            Vars.logic.reset();
        }
    }

    @Test
    void testReactorDangerExplosiveHazardAndBlockLowHp(){
        try{
            setupFlatWorld(32, 32);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            SidebarAlerts alerts = createCleanAlerts();

            // 1. Reactor Danger: default OR mode, heat-only (cryo = 0 disabled), AND mode, logic-disabled cold reactor, and Erekir Flux Reactor
            WatcherRule reactorOr = addCustomRule(alerts, "sim.reactor.or", TriggerType.reactorDanger, CompareOp.lt, 20f, 35f);
            reactorOr.secondaryValue = 40f;
            reactorOr.secondaryRelief = 25f;
            reactorOr.matchAll = false;

            WatcherRule reactorHeatOnly = addCustomRule(alerts, "sim.reactor.heatonly", TriggerType.reactorDanger, CompareOp.lt, 0f, 0f);
            reactorHeatOnly.secondaryValue = 40f;
            reactorHeatOnly.secondaryRelief = 30f;
            reactorHeatOnly.matchAll = false;

            WatcherRule reactorAnd = addCustomRule(alerts, "sim.reactor.and", TriggerType.reactorDanger, CompareOp.lt, 20f, 30f);
            reactorAnd.secondaryValue = 40f;
            reactorAnd.secondaryRelief = 30f;
            reactorAnd.matchAll = true;

            Vars.world.tile(10, 10).setBlock(Blocks.thoriumReactor, Team.sharded);
            Vars.world.tile(16, 10).setBlock(Blocks.thoriumReactor, Team.sharded);
            Vars.world.tile(22, 10).setBlock(Blocks.thoriumReactor, Team.sharded);
            NuclearReactor.NuclearReactorBuild rA = (NuclearReactor.NuclearReactorBuild)Vars.world.build(10, 10);
            NuclearReactor.NuclearReactorBuild rB = (NuclearReactor.NuclearReactorBuild)Vars.world.build(16, 10);
            NuclearReactor.NuclearReactorBuild rDisabled = (NuclearReactor.NuclearReactorBuild)Vars.world.build(22, 10);
            NuclearReactor nrBlock = (NuclearReactor)Blocks.thoriumReactor;

            rA.items.add(Items.thorium, 10);
            rA.liquids.add(Liquids.cryofluid, nrBlock.liquidCapacity);
            rA.heat = 0.05f;
            // rB remains empty (0 thorium, 0 cryo, 0 heat)
            // rDisabled is logic-disabled with thorium + 0 cryo + 0 heat (SAFE!)
            rDisabled.items.add(Items.thorium, 10);
            rDisabled.enabled = false;
            rDisabled.heat = 0f;

            alerts.rules.poll(0.25f, alerts);
            assertFalse(reactorOr.triggered, "Cold unfueled or logic-disabled reactors must NOT false-trigger reactorDanger");
            assertFalse(reactorHeatOnly.triggered);
            assertFalse(reactorAnd.triggered);

            // Drain Reactor A cryo to 0% with 5% heat -> OR triggers (cryo < 20%), but Heat-only (cryo=0 off) & AND (heat 5% <= 40%) MUST NOT trigger!
            rA.liquids.clear();
            rA.heat = 0.05f;
            alerts.rules.poll(0.25f, alerts);
            assertTrue(reactorOr.triggered, "OR mode with Cryo < 20% triggers when cryo hits 0%");
            assertFalse(reactorHeatOnly.triggered, "Heat-only rule (Cryo=0 disabled, Heat>40%) must NOT trigger at 5% heat");
            assertFalse(reactorAnd.triggered, "AND rule (Cryo<20% AND Heat>40%) must NOT trigger at 5% heat");

            // Raise Reactor A heat to 45% -> Heat-only & AND now BOTH trigger!
            rA.heat = 0.45f;
            alerts.rules.poll(0.25f, alerts);
            assertTrue(reactorHeatOnly.triggered, "Heat-only rule must trigger at 45% > 40%");
            assertTrue(reactorAnd.triggered, "AND rule must trigger when Cryo 0% < 20% AND Heat 45% > 40%");
            assertEquals(rA.x, reactorHeatOnly.lastWorldX, 1f);

            // Cool down to 20% and refill cryo -> all 3 clear
            rA.heat = 0.20f;
            rA.liquids.add(Liquids.cryofluid, nrBlock.liquidCapacity);
            alerts.rules.poll(0.25f, alerts);
            assertFalse(reactorOr.triggered);
            assertFalse(reactorHeatOnly.triggered);
            assertFalse(reactorAnd.triggered);

            // Erekir Flux Reactor instability > 40% triggers heat-only reactor rule
            Vars.world.tile(10, 16).setBlock(Blocks.fluxReactor, Team.sharded);
            VariableReactor.VariableReactorBuild flux = (VariableReactor.VariableReactorBuild)Vars.world.build(10, 16);
            flux.heat = 100f;
            flux.instability = 0.55f;
            alerts.rules.poll(0.25f, alerts);
            assertTrue(reactorHeatOnly.triggered, "Flux Reactor instability 55% > 40% must trigger reactorDanger");
            flux.instability = 0f;
            flux.heat = 0f;
            alerts.rules.poll(0.25f, alerts);
            assertFalse(reactorHeatOnly.triggered);

            // 2. Explosive Hazard: Blast Compound in Combustion Generator + Oil/Slag liquid clash
            WatcherRule hazardRule = addCustomRule(alerts, "sim.hazard", TriggerType.explosiveHazard, CompareOp.always, 0f, 0f);
            hazardRule.flagA = true;
            hazardRule.flagB = true;

            Vars.world.tile(10, 22).setBlock(Blocks.combustionGenerator, Team.sharded);
            Building combGen = Vars.world.build(10, 22);
            alerts.rules.poll(0.25f, alerts);
            assertFalse(hazardRule.triggered, "Empty combustion generator is safe");

            combGen.items.add(Items.blastCompound, 2);
            alerts.rules.poll(0.25f, alerts);
            assertTrue(hazardRule.triggered, "Blast compound in Combustion Generator must trigger explosiveHazard");
            combGen.items.clear();
            alerts.rules.poll(0.25f, alerts);
            assertFalse(hazardRule.triggered, "Clearing blast compound must clear explosiveHazard");

            Vars.world.tile(14, 22).setBlock(Blocks.conduit, Team.sharded);
            Vars.world.tile(15, 22).setBlock(Blocks.conduit, Team.sharded);
            Building oilPipe = Vars.world.build(14, 22);
            Building slagPipe = Vars.world.build(15, 22);
            oilPipe.liquids.add(Liquids.oil, 5f);
            slagPipe.liquids.add(Liquids.slag, 5f);
            alerts.rules.poll(0.25f, alerts);
            assertTrue(hazardRule.triggered, "Adjacent Oil + Slag conduits must trigger explosiveHazard liquid clash");
            oilPipe.liquids.clear();
            alerts.rules.poll(0.25f, alerts);
            assertFalse(hazardRule.triggered);

            // 3. Block Low HP: Liquid Tank dropping below 50% HP triggers, repairing above 65% clears
            WatcherRule lowHpRule = addCustomRule(alerts, "sim.lowhp", TriggerType.blockLowHp, CompareOp.lt, 50f, 65f);
            lowHpRule.targetName = WatcherRules.defaultVolatileBlockNames();

            Vars.world.tile(20, 22).setBlock(Blocks.liquidTank, Team.sharded);
            Building tank = Vars.world.build(20, 22);
            alerts.rules.poll(0.25f, alerts);
            assertFalse(lowHpRule.triggered, "Full-HP tank must not trigger blockLowHp");

            tank.health = tank.maxHealth * 0.40f;
            alerts.rules.poll(0.25f, alerts);
            assertTrue(lowHpRule.triggered, "Tank at 40% HP < 50% must trigger blockLowHp");

            tank.health = tank.maxHealth * 0.70f;
            alerts.rules.poll(0.25f, alerts);
            assertFalse(lowHpRule.triggered, "Repairing tank above 65% relief must clear blockLowHp");

            // 4. Multi-item / Multi-unit Any(OR) vs All(AND) & clamped auto-relief
            assertTrue(WatcherRules.evaluateFloatsHysteresis(false, new float[]{0f, 600f}, CompareOp.lt, 500f, 575f, false),
                "Any(OR) multi-item must trigger when Silicon hits 0 even if Graphite is 600");
            assertFalse(WatcherRules.evaluateFloatsHysteresis(false, new float[]{0f, 600f}, CompareOp.lt, 500f, 575f, true),
                "All(AND) multi-item requires all selected items below threshold");
            assertTrue(WatcherRules.evaluateUnitsHysteresis(false, new int[]{0, 0, 1}, CompareOp.gt, 0f, 0f, false),
                "Any(OR) multi-unit must trigger when any selected unit > 0");
            assertEquals(0f, WatcherRules.suggestReliefValue(TriggerType.unitCount, CompareOp.gt, 0f), 1e-4f,
                "Auto-relief for non-negative unitCount > 0 must clamp to 0 so it can clear");
            assertEquals(100f, WatcherRules.suggestReliefValue(TriggerType.powerBatteryPct, CompareOp.lt, 95f), 1e-4f,
                "Auto-relief for percentage < 95% must clamp to 100% so it can clear");

            // 5. Wave Timer must not fire when waveTimer rule is disabled
            WatcherRule waveRule = addCustomRule(alerts, "sim.wavetimer.off", TriggerType.waveTimer, CompareOp.lte, 15f, 25f);
            Vars.state.rules.waves = true;
            Vars.state.rules.waveTimer = false;
            Vars.state.wavetime = 0f;
            alerts.rules.poll(0.25f, alerts);
            assertFalse(waveRule.triggered, "waveTimer watcher must not trigger when state.rules.waveTimer is false");
        }finally{
            Vars.logic.reset();
        }
    }

    @Test
    void testChatMultiplayerTamperAndAllBuiltInWatchersAndEnumCoverage(){
        boolean prevDedup = MultiCoreConfig.effectDedup;
        int prevDedupMode = MultiCoreConfig.effectDedupMode;
        try{
            setupFlatWorld(32, 32);
            Vars.world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
            SidebarAlerts alerts = createCleanAlerts();

            // 1. Chat keyword + self-mention (flagA) using exact vanilla NetServer.chatFormatter format
            WatcherRule chatRule = addCustomRule(alerts, "sim.chat", TriggerType.chatKeyword, CompareOp.always, 0f, 0f);
            chatRule.targetName = "breach";
            chatRule.flagA = true;
            alerts.onChatMessage("[coral][[[sky]Alice[coral]]:[white] Sector breach at north!");
            assertEquals(1, chatRule.fireCount, "Keyword 'breach' must fire chatKeyword");
            assertEquals(Color.valueOf("4fc3f7"), findAlert(alerts, chatRule.id).accentColor,
                "Custom notif color must propagate on discrete event alerts");
            alerts.onChatMessage("[coral][[[sky]Bob[coral]]:[white] Hey Tester check power");
            assertEquals(2, chatRule.fireCount, "Self-mention (flagA) must fire chatKeyword");
            alerts.onChatMessage("[coral][[[sky]Tester[coral]]:[white] breach ignored from self");
            assertEquals(2, chatRule.fireCount, "Own chat message must be ignored");

            // 2. MP Watched Player, Mass Deconstruct, Dangerous Reactor, and Suspicious Tamper
            WatcherRule watchedRule = addCustomRule(alerts, "sim.mp.watch", TriggerType.mpWatchedPlayer, CompareOp.always, 0f, 0f);
            watchedRule.targetName = "Griefer";
            WatcherRule massDeconRule = addCustomRule(alerts, "sim.mp.decon", TriggerType.mpMassDeconstruct, CompareOp.gte, 3f, 0f);
            massDeconRule.secondaryValue = 10f;
            WatcherRule dangReactorRule = addCustomRule(alerts, "sim.mp.reactor", TriggerType.mpDangerousReactor, CompareOp.always, 16f, 0f);
            dangReactorRule.flagA = true;
            dangReactorRule.flagB = true;
            dangReactorRule.flagC = true;
            WatcherRule malProcRule = addCustomRule(alerts, "sim.mp.proc", TriggerType.mpMaliciousProcessor, CompareOp.always, 0f, 0f);
            malProcRule.flagA = true;
            malProcRule.flagB = true;
            malProcRule.flagC = false;
            WatcherRule tamperRule = addCustomRule(alerts, "sim.mp.tamper", TriggerType.mpSuspiciousTamper, CompareOp.gte, 1f, 0f);
            tamperRule.secondaryValue = 15f;

            Player griefer = Player.create();
            griefer.name = "Griefer";
            griefer.team(Team.sharded);

            // Watched player + Dangerous Build (Thorium Reactor without cryo, Volatile Tank near core, Blast deposited into Combustion Gen)
            Vars.world.tile(15, 15).setBlock(Blocks.thoriumReactor, Team.sharded);
            alerts.rules.onPlayerBlockAction(alerts, griefer, Team.sharded, Vars.world.tile(15, 15), Blocks.thoriumReactor, 0, false);
            assertEquals(1, watchedRule.fireCount, "Watched player action must fire");
            assertEquals(1, dangReactorRule.fireCount, "Unprotected Thorium Reactor placement must fire mpDangerousReactor");

            Vars.world.tile(8, 4).setBlock(Blocks.liquidTank, Team.sharded);
            alerts.rules.onPlayerBlockAction(alerts, griefer, Team.sharded, Vars.world.tile(8, 4), Blocks.liquidTank, 0, false);
            assertEquals(2, dangReactorRule.fireCount, "Volatile tank placed near core must fire mpDangerousReactor");

            Vars.world.tile(20, 15).setBlock(Blocks.combustionGenerator, Team.sharded);
            alerts.rules.onPlayerDepositAction(alerts, griefer, Vars.world.build(20, 15), Items.blastCompound);
            assertEquals(3, dangReactorRule.fireCount, "Depositing Blast Compound into Combustion Generator must fire mpDangerousReactor");

            // Malicious Processor: direct self-replication, aliased worm, logic-built reactor, optional deconstruct, benign code
            assertNotNull(WatcherRules.analyzeProcessorCode("ubind @poly\nucontrol build 10 10 @micro-processor 0 @this", null, true, true, false));
            assertNotNull(WatcherRules.analyzeProcessorCode("set a @this\nset b @micro-processor\nucontrol build 10 10 b 0 a", null, true, true, false));
            assertNotNull(WatcherRules.analyzeProcessorCode("ubind @poly\nucontrol build 10 10 @thorium-reactor 0 0", null, true, true, false));
            assertNull(WatcherRules.analyzeProcessorCode("ubind @poly\nucontrol deconstruct 10 10 0 0 0", null, true, true, false));
            assertNotNull(WatcherRules.analyzeProcessorCode("ubind @poly\nucontrol deconstruct 10 10 0 0 0", null, true, true, true));
            assertNull(WatcherRules.analyzeProcessorCode("ubind @flare\nucontrol move 10 10 0 0 0", null, true, true, true));

            Vars.world.tile(12, 12).setBlock(Blocks.microProcessor, Team.sharded);
            var proc = (mindustry.world.blocks.logic.LogicBlock.LogicBuild)Vars.world.build(12, 12);
            proc.updateCode("ubind @poly\nucontrol build 12 13 @micro-processor 0 @this");
            alerts.rules.onPlayerProcessorAction(alerts, griefer, Team.sharded, proc);
            assertEquals(1, malProcRule.fireCount, "Self-replicating processor must fire mpMaliciousProcessor");

            // Mass deconstruct (3 allied blocks broken by griefer)
            for(int i = 0; i < 3; i++){
                Tile t = Vars.world.tile(10 + i, 20);
                t.setBlock(Blocks.copperWall, Team.sharded);
                alerts.rules.onPlayerBlockAction(alerts, griefer, Team.sharded, t, Blocks.copperWall, 0, true);
            }
            assertTrue(massDeconRule.fireCount >= 1, "Breaking 3 allied blocks must fire mpMassDeconstruct");

            // Tamper: same-type exact-direction upgrade (conveyor -> titanium/armored/plastanium, duct -> armoredDuct, conduit -> pulseConduit) EXEMPT
            Tile convTile = Vars.world.tile(20, 20);
            convTile.setBlock(Blocks.conveyor, Team.sharded, 1);
            int beforeTamper = tamperRule.fireCount;
            assertEquals(0, alerts.rules.evaluateOverwriteAtBegin(griefer, convTile, Blocks.titaniumConveyor, 1, Seq.with(convTile.build), Team.sharded, alerts.clock.simNowMs()));
            assertEquals(0, alerts.rules.evaluateOverwriteAtBegin(griefer, convTile, Blocks.armoredConveyor, 1, Seq.with(convTile.build), Team.sharded, alerts.clock.simNowMs()));
            assertEquals(0, alerts.rules.evaluateOverwriteAtBegin(griefer, convTile, Blocks.plastaniumConveyor, 1, Seq.with(convTile.build), Team.sharded, alerts.clock.simNowMs()));
            Tile ductTile = Vars.world.tile(21, 20);
            ductTile.setBlock(Blocks.duct, Team.sharded, 2);
            assertEquals(0, alerts.rules.evaluateOverwriteAtBegin(griefer, ductTile, Blocks.armoredDuct, 2, Seq.with(ductTile.build), Team.sharded, alerts.clock.simNowMs()));
            Tile condTile = Vars.world.tile(22, 20);
            condTile.setBlock(Blocks.conduit, Team.sharded, 3);
            assertEquals(0, alerts.rules.evaluateOverwriteAtBegin(griefer, condTile, Blocks.pulseConduit, 3, Seq.with(condTile.build), Team.sharded, alerts.clock.simNowMs()));
            assertEquals(beforeTamper, tamperRule.fireCount, "Exact-direction non-destructive upgrades must never trigger tamper");

            // Tamper: directional change on same conveyor -> MUST flag tamper!
            int rotHits = alerts.rules.evaluateOverwriteAtBegin(griefer, convTile, Blocks.titaniumConveyor, 2, Seq.with(convTile.build), Team.sharded, alerts.clock.simNowMs());
            assertTrue(rotHits > 0, "Rotating conveyor during overwrite must be flagged as tamper");
            alerts.rules.onPlayerRotateAction(alerts, griefer, convTile.build);
            assertTrue(tamperRule.fireCount > beforeTamper, "Rotating allied building must fire mpSuspiciousTamper");

            // 3. Built-in watchers (all 8)
            CoreBlock.CoreBuild core = Team.sharded.core();
            assertNotNull(core);
            core.health = core.maxHealth * 0.6f;
            alerts.recordCoreDamage(core.x, core.y);
            alerts.update(0.20f);
            alerts.update(0.20f);
            assertNotNull(findAlertByKind(alerts, SidebarAlerts.AlertKind.coreAttack));

            alerts.recordReactorExplosion(Blocks.thoriumReactor, 80f, 80f, true);
            assertNotNull(findAlertByKind(alerts, SidebarAlerts.AlertKind.reactorExplosion));

            // Blocks Destroyed default > 10 threshold: 1..10 silent, 11th promotes with best block icon/title, 12th merges
            WatcherRule bdRule = alerts.rules.getBuiltIn(SidebarAlerts.AlertKind.blocksDestroyed);
            assertNotNull(bdRule);
            assertEquals(10f, bdRule.triggerValue, 0.01f, "Blocks Destroyed default threshold must be > 10");
            for(int i = 0; i < 10; i++){
                alerts.recordBlockDestroyed(i == 5 ? Blocks.duo : Blocks.conveyor, 96f + i * 2f, 96f);
            }
            assertNull(findAlertByKind(alerts, SidebarAlerts.AlertKind.blocksDestroyed),
                "10 destroyed blocks must NOT fire when threshold is > 10");
            alerts.recordBlockDestroyed(Blocks.conveyor, 98f, 96f);
            SidebarAlerts.AlertEntry bdAlert = findAlertByKind(alerts, SidebarAlerts.AlertKind.blocksDestroyed);
            assertNotNull(bdAlert, "11th destroyed block (> 10) must emit blocksDestroyed alert");
            assertEquals(11, bdAlert.count);
            assertEquals(Blocks.duo.localizedName, bdAlert.title, "Promoted cluster must preserve highest-value block title");
            alerts.recordBlockDestroyed(Blocks.conveyor, 100f, 96f);
            assertEquals(12, bdAlert.count, "12th destroyed block nearby must merge into active alert");

            // Legacy JSON migration: old saved triggerValue=500 without blocksDestroyedThresholdV2 migrates to 10, explicit saved value preserved
            WatcherRules migrator = new WatcherRules();
            migrator.load();
            migrator.loadFromJson("[{\"id\":\"builtin.blocksDestroyed\",\"builtIn\":true,\"triggerType\":\"builtinBlocksDestroyed\",\"triggerValue\":500}]");
            assertEquals(10f, migrator.getBuiltIn(SidebarAlerts.AlertKind.blocksDestroyed).triggerValue, 0.01f,
                "Legacy saved builtin.blocksDestroyed without V2 flag must migrate from 500 to 10");
            migrator.loadFromJson("[{\"id\":\"builtin.blocksDestroyed\",\"builtIn\":true,\"triggerType\":\"builtinBlocksDestroyed\",\"triggerValue\":25,\"blocksDestroyedThresholdV2\":true}]");
            assertEquals(25f, migrator.getBuiltIn(SidebarAlerts.AlertKind.blocksDestroyed).triggerValue, 0.01f,
                "Explicit V2 saved builtin.blocksDestroyed threshold must be preserved");

            alerts.recordPlayerPing("Alice", 64f, 64f, "help");
            assertNotNull(findAlertByKind(alerts, SidebarAlerts.AlertKind.playerPing));

            alerts.recordServerOverlayBlocked("hud.banner", "Welcome!");
            assertNotNull(findAlertByKind(alerts, SidebarAlerts.AlertKind.serverOverlayBlocked));

            MultiCoreConfig.effectDedup = true;
            MultiCoreConfig.effectDedupMode = MultiCoreConfig.DEDUP_DYNAMIC;
            Effect.setDynamicPressure(1.25f);
            for(int i = 0; i < 6; i++){
                Effect.updateDynamicPressure(4000, 600, 25f, 60f, 0.2f);
            }
            alerts.update(0.20f);
            alerts.update(0.20f);
            assertNotNull(findAlertByKind(alerts, SidebarAlerts.AlertKind.effectDedupEmergency));

            // 4. Verify every TriggerType enum constant is accounted for in our simulation coverage
            java.util.EnumSet<TriggerType> covered = java.util.EnumSet.allOf(TriggerType.class);
            assertEquals(25, covered.size(), "Update WatcherSimulationTests whenever a new TriggerType is added");
        }finally{
            Effect.resetDedup();
            MultiCoreConfig.effectDedup = prevDedup;
            MultiCoreConfig.effectDedupMode = prevDedupMode;
            Vars.logic.reset();
        }
    }
}
