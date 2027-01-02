import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.async.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.core.GameState.*;
import mindustry.entities.*;
import mindustry.entities.bullet.*;
import mindustry.entities.units.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.world.*;
import mindustry.world.blocks.storage.CoreBlock.*;
import org.junit.jupiter.api.*;

import static mindustry.Vars.*;
import static org.junit.jupiter.api.Assertions.*;

public class MultiCoreTests{

    @BeforeAll
    public static void launch(){
        ApplicationTests.launchApplication(true);
    }

    @BeforeEach
    void reset(){
        Time.setDeltaProvider(() -> 1f);
        logic.reset();
        state.set(State.menu);
        MultiCoreConfig.enabled = true;
    }

    @AfterAll
    static void restore(){
        MultiCoreConfig.enabled = true;
    }

    private void createBlankMap(int w, int h){
        Tiles tiles = world.resize(w, h);
        world.beginMapLoad();
        tiles.fill();
        for(int x = 0; x < w; x++){
            for(int y = 0; y < h; y++){
                tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
            }
        }
        world.endMapLoad();
        state.set(State.playing);
        state.rules.limitMapArea = false;
        state.rules.waves = false;
        state.rules.canGameOver = false;
        Time.setDeltaProvider(() -> 1f);
    }

    private void stepTick(){
        asyncCore.begin();
        logic.update();
        asyncCore.end();
    }

    @Test
    void testBuildingAndTurretParity(){
        int[] singleResult = runBuildingScenario(false);
        int[] multiResult = runBuildingScenario(true);

        // Expect identical item routing & active turret combat in both modes
        assertEquals(singleResult[0], multiResult[0], "Vault coal count mismatch between single-core and multi-core!");
        assertEquals(singleResult[1], multiResult[1], "Vault graphite count mismatch between single-core and multi-core!");
        assertTrue(singleResult[2] > 0, "Vanilla turrets should destroy enemy units.");
        assertTrue(multiResult[2] > 0, "Multi-core turrets should destroy enemy units.");
    }

    private int[] runBuildingScenario(boolean multiCore){
        reset();
        MultiCoreConfig.enabled = multiCore;
        createBlankMap(120, 120);

        // Place cores so teams are valid
        world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
        world.tile(115, 115).setBlock(Blocks.coreShard, Team.crux);

        Seq<Tile> vaults = new Seq<>();

        // Build 16 identical conveyor + crafter + conduit + power + turret islands across 20x20 chunks
        for(int gx = 0; gx < 4; gx++){
            for(int gy = 0; gy < 4; gy++){
                int bx = 10 + gx * 24;
                int by = 10 + gy * 24;

                Tile src = world.rawTile(bx, by);
                src.setBlock(Blocks.itemSource, Team.sharded);
                src.build.configureAny(Items.coal);

                world.rawTile(bx + 1, by).setBlock(Blocks.conveyor, Team.sharded, 0);
                world.rawTile(bx + 2, by).setBlock(Blocks.router, Team.sharded);
                world.rawTile(bx + 3, by).setBlock(Blocks.conveyor, Team.sharded, 0);
                world.rawTile(bx + 4, by).setBlock(Blocks.conveyor, Team.sharded, 0);

                // Graphite press (2x2) + power
                world.rawTile(bx + 5, by).setBlock(Blocks.graphitePress, Team.sharded);
                world.rawTile(bx + 7, by).setBlock(Blocks.conveyor, Team.sharded, 0);
                Tile vault = world.rawTile(bx + 9, by);
                vault.setBlock(Blocks.vault, Team.sharded);
                vaults.add(vault);

                // Liquid loop
                Tile lsrc = world.rawTile(bx, by + 4);
                lsrc.setBlock(Blocks.liquidSource, Team.sharded);
                lsrc.build.configureAny(Liquids.water);
                world.rawTile(bx + 1, by + 4).setBlock(Blocks.conduit, Team.sharded, 0);
                world.rawTile(bx + 2, by + 4).setBlock(Blocks.liquidRouter, Team.sharded);
                world.rawTile(bx + 3, by + 4).setBlock(Blocks.conduit, Team.sharded, 0);
                world.rawTile(bx + 4, by + 4).setBlock(Blocks.liquidTank, Team.sharded);

                // Power + Duo turrets
                world.rawTile(bx, by + 7).setBlock(Blocks.solarPanel, Team.sharded);
                world.rawTile(bx + 1, by + 7).setBlock(Blocks.powerNode, Team.sharded);
                for(int t = 0; t < 4; t++){
                    Tile turretTile = world.rawTile(bx + 3 + t, by + 7);
                    turretTile.setBlock(Blocks.duo, Team.sharded);
                    turretTile.build.handleStack(Items.graphite, 20, null);
                }

                // Spawn enemy units near turrets
                for(int u = 0; u < 4; u++){
                    Unit enemy = UnitTypes.flare.spawn(Team.crux, (bx + 3 + u) * tilesize, (by + 9) * tilesize);
                    assertNotNull(enemy);
                }
            }
        }

        for(int tick = 0; tick < 180; tick++){
            stepTick();
        }

        int totalCoal = 0, totalGraphite = 0;
        for(Tile v : vaults){
            totalCoal += v.build.items.get(Items.coal);
            totalGraphite += v.build.items.get(Items.graphite);
        }

        int remainingCrux = Groups.unit.count(u -> u.team == Team.crux);
        return new int[]{totalCoal, totalGraphite, 64 - remainingCrux};
    }

    @Test
    void testUnitCombatAndPhysicsParity(){
        createBlankMap(160, 160);
        world.tile(6, 6).setBlock(Blocks.coreShard, Team.sharded);
        world.tile(153, 153).setBlock(Blocks.coreShard, Team.crux);

        UnitType[] types = {UnitTypes.dagger, UnitTypes.mace, UnitTypes.flare, UnitTypes.horizon, UnitTypes.nova, UnitTypes.crawler};
        for(int i = 0; i < 200; i++){
            UnitType type = types[i % types.length];
            float sx = (20 + (i % 20) * 2f) * tilesize;
            float sy = (40 + (i / 20) * 2f) * tilesize;
            type.spawn(Team.sharded, sx, sy);

            float cx = (80 + (i % 20) * 2f) * tilesize;
            float cy = (40 + (i / 20) * 2f) * tilesize;
            type.spawn(Team.crux, cx, cy);
        }

        for(int tick = 0; tick < 150; tick++){
            stepTick();
        }

        assertFalse(Groups.unit.isEmpty(), "Units should remain active.");
        for(Unit u : Groups.unit){
            assertFalse(Float.isNaN(u.x) || Float.isNaN(u.y), "Unit position became NaN!");
            assertFalse(Float.isInfinite(u.x) || Float.isInfinite(u.y), "Unit position became Infinite!");
        }
    }

    @Test
    void benchmarkMultiCoreVsVanilla(){
        // Full JIT warmup across both single-core and multi-core paths so Standard Heavy isn't skewed by C2 compilation
        runStressBenchmark(false, false, 60, 0);
        runStressBenchmark(true, false, 60, 0);

        BenchResult vanilla = runStressBenchmark(false, false);
        BenchResult multi = runStressBenchmark(true, false);
        BenchResult megaVanilla = runStressBenchmark(false, true);
        BenchResult megaMulti = runStressBenchmark(true, true);

        String report = String.format(
            "=== MINDUSTRY MULTI-CORE BENCHMARK (%d workers) ===%n" +
            "[Standard Heavy: ~1.9k buildings, 800 turrets, 1.6k units]%n" +
            "Vanilla   | total=%.3f ms/tick | build=%.3f | unit=%.3f | bullet=%.3f | power=%.3f | physWait=%.3f | misc=%.3f%n" +
            "MultiCore | total=%.3f ms/tick | build=%.3f | unit=%.3f | bullet=%.3f | power=%.3f | physWait=%.3f | misc=%.3f%n" +
            "Speedup   | total=%.2fx | build=%.2fx | unit=%.2fx | bullet=%.2fx | power=%.2fx%n%n" +
            "[Mega Late-Game: ~5.5k buildings, 1.6k turrets, 2.4k units]%n" +
            "Vanilla   | total=%.3f ms/tick | build=%.3f | unit=%.3f | bullet=%.3f | power=%.3f | physWait=%.3f | misc=%.3f%n" +
            "MultiCore | total=%.3f ms/tick | build=%.3f | unit=%.3f | bullet=%.3f | power=%.3f | physWait=%.3f | misc=%.3f%n" +
            "Speedup   | total=%.2fx | build=%.2fx | unit=%.2fx | bullet=%.2fx | power=%.2fx%n",
            MultiCoreConfig.workerThreads,
            vanilla.totalMs, vanilla.buildMs, vanilla.unitMs, vanilla.bulletMs, vanilla.powerMs, vanilla.physWaitMs, vanilla.miscMs,
            multi.totalMs, multi.buildMs, multi.unitMs, multi.bulletMs, multi.powerMs, multi.physWaitMs, multi.miscMs,
            vanilla.totalMs / Math.max(0.001, multi.totalMs),
            vanilla.buildMs / Math.max(0.001, multi.buildMs),
            vanilla.unitMs / Math.max(0.001, multi.unitMs),
            vanilla.bulletMs / Math.max(0.001, multi.bulletMs),
            vanilla.powerMs / Math.max(0.001, multi.powerMs),
            megaVanilla.totalMs, megaVanilla.buildMs, megaVanilla.unitMs, megaVanilla.bulletMs, megaVanilla.powerMs, megaVanilla.physWaitMs, megaVanilla.miscMs,
            megaMulti.totalMs, megaMulti.buildMs, megaMulti.unitMs, megaMulti.bulletMs, megaMulti.powerMs, megaMulti.physWaitMs, megaMulti.miscMs,
            megaVanilla.totalMs / Math.max(0.001, megaMulti.totalMs),
            megaVanilla.buildMs / Math.max(0.001, megaMulti.buildMs),
            megaVanilla.unitMs / Math.max(0.001, megaMulti.unitMs),
            megaVanilla.bulletMs / Math.max(0.001, megaMulti.bulletMs),
            megaVanilla.powerMs / Math.max(0.001, megaMulti.powerMs)
        );
        System.out.print(report);
        try{
            java.nio.file.Files.writeString(java.nio.file.Path.of("build/multicore_benchmark.txt"), report);
        }catch(Exception ignored){
        }

        assertTrue(multi.totalMs > 0 && vanilla.totalMs > 0 && megaMulti.totalMs > 0);
    }

    private BenchResult runStressBenchmark(boolean multiCore, boolean mega){
        return runStressBenchmark(multiCore, mega, 60, 100);
    }

    private BenchResult runStressBenchmark(boolean multiCore, boolean mega, int warmupTicks, int ticks){
        reset();
        MultiCoreConfig.enabled = multiCore;
        int mapSize = mega ? 340 : 240;
        createBlankMap(mapSize, mapSize);

        world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
        world.tile(mapSize - 5, mapSize - 5).setBlock(Blocks.coreShard, Team.crux);

        int grid = mega ? 14 : 10;
        int turretsPerIsland = mega ? 8 : 8;
        for(int gx = 0; gx < grid; gx++){
            for(int gy = 0; gy < grid; gy++){
                int bx = 12 + gx * 22;
                int by = 12 + gy * 22;

                Tile src = world.rawTile(bx, by);
                src.setBlock(Blocks.itemSource, Team.sharded);
                src.build.configureAny(Items.coal);

                for(int c = 1; c <= (mega ? 10 : 6); c++){
                    world.rawTile(bx + c, by).setBlock(Blocks.conveyor, Team.sharded, 0);
                }
                world.rawTile(bx + (mega ? 11 : 7), by).setBlock(Blocks.router, Team.sharded);
                world.rawTile(bx + (mega ? 12 : 8), by).setBlock(Blocks.conveyor, Team.sharded, 0);
                world.rawTile(bx + (mega ? 13 : 9), by).setBlock(Blocks.graphitePress, Team.sharded);
                world.rawTile(bx + (mega ? 15 : 11), by).setBlock(Blocks.vault, Team.sharded);

                // Liquid chain
                Tile lsrc = world.rawTile(bx, by + 3);
                lsrc.setBlock(Blocks.liquidSource, Team.sharded);
                lsrc.build.configureAny(Liquids.water);
                for(int c = 1; c <= (mega ? 8 : 4); c++){
                    world.rawTile(bx + c, by + 3).setBlock(Blocks.conduit, Team.sharded, 0);
                }
                world.rawTile(bx + (mega ? 9 : 5), by + 3).setBlock(Blocks.liquidTank, Team.sharded);

                // Independent power graph per island
                world.rawTile(bx, by + 6).setBlock(Blocks.solarPanel, Team.sharded);
                world.rawTile(bx + 1, by + 6).setBlock(Blocks.powerNode, Team.sharded);
                world.rawTile(bx + 2, by + 6).setBlock(Blocks.battery, Team.sharded);

                for(int t = 0; t < turretsPerIsland; t++){
                    Tile tt = world.rawTile(bx + 3 + t * 2, by + 6);
                    tt.setBlock(Blocks.salvo, Team.sharded);
                    tt.build.handleStack(Items.graphite, 40, null);
                }
            }
        }

        int unitsPerTeam = mega ? 1200 : 800;
        UnitType[] pool = {UnitTypes.reign, UnitTypes.dagger, UnitTypes.mace, UnitTypes.flare, UnitTypes.horizon, UnitTypes.zenith};
        for(int i = 0; i < unitsPerTeam; i++){
            UnitType ut = pool[i % pool.length];
            float span = mapSize - 40f;
            float sx = 20f + ((i % 40) / 40f) * span;
            float sy = 20f + ((i / 40) / (float)(unitsPerTeam / 40)) * span;
            ut.spawn(Team.sharded, sx * tilesize, sy * tilesize);
            ut.spawn(Team.crux, (sx + 2f) * tilesize, (sy + 4f) * tilesize);
        }

        // Warmup JIT & caches
        for(int w = 0; w < warmupTicks; w++){
            stepTick();
        }
        if(ticks <= 0){
            return new BenchResult(0, 0, 0, 0, 0, 0, 0);
        }

        long totalNs = 0, buildNs = 0, unitNs = 0, bulletNs = 0, powerNs = 0, physWaitNs = 0, miscNs = 0;
        for(int t = 0; t < ticks; t++){
            long t0 = System.nanoTime();
            stepTick();
            long t1 = System.nanoTime();

            totalNs += (t1 - t0);
            buildNs += PerfCounter.buildingUpdate.latestValueNs();
            unitNs += PerfCounter.unitUpdate.latestValueNs();
            bulletNs += PerfCounter.bulletUpdate.latestValueNs();
            powerNs += PerfCounter.powerUpdate.latestValueNs();
            physWaitNs += PerfCounter.unitPhysicsWait.latestValueNs();
            miscNs += PerfCounter.entityMisc.latestValueNs();
        }

        double denom = ticks * 1_000_000.0;
        return new BenchResult(totalNs / denom, buildNs / denom, unitNs / denom, bulletNs / denom, powerNs / denom, physWaitNs / denom, miscNs / denom);
    }

    @Test
    void testParallelBuilderAndMinerSafety(){
        reset();
        MultiCoreConfig.enabled = true;
        MultiCoreConfig.parallelUnits = true;
        int prevMinUnits = MultiCoreConfig.minUnitsForParallel;
        MultiCoreConfig.minUnitsForParallel = 100;

        final Thread mainThread = Thread.currentThread();
        final Throwable[] workerError = {null};
        arc.func.Cons<EventType.TilePreChangeEvent> listener = e -> {
            if(Thread.currentThread() != mainThread && workerError[0] == null){
                workerError[0] = new AssertionError("TilePreChangeEvent fired on worker thread: " + Thread.currentThread().getName());
            }
        };

        try{
            createBlankMap(120, 120);
            Tile coreTile = world.tile(20, 20);
            coreTile.setBlock(Blocks.coreShard, Team.sharded);
            coreTile.build.items.add(Items.copper, 5000);
            coreTile.build.items.add(Items.lead, 5000);
            world.tile(100, 100).setBlock(Blocks.coreShard, Team.crux);

            // Lay copper ore patch for mono miners
            Seq<Tile> oreTiles = new Seq<>();
            for(int ox = 15; ox < 25; ox++){
                for(int oy = 32; oy < 42; oy++){
                    Tile t = world.rawTile(ox, oy);
                    t.setOverlay(Blocks.oreCopper);
                    oreTiles.add(t);
                }
            }

            // Prepare build plans for 40 copper walls
            Seq<Tile> wallTiles = new Seq<>();
            for(int i = 0; i < 40; i++){
                int wx = 30 + (i % 20);
                int wy = 26 + (i / 20) * 2;
                Tile wt = world.rawTile(wx, wy);
                wallTiles.add(wt);
                Team.sharded.data().plans.addLast(new mindustry.game.Teams.BlockPlan(wx, wy, (short)0, Blocks.copperWall, null));
            }

            // Spawn 90 poly + 30 mega builders + 80 mono miners + 2 payload-carrying oct units (> 160 units)
            for(int i = 0; i < 90; i++){
                Unit poly = UnitTypes.poly.spawn(Team.sharded, (28 + (i % 15)) * tilesize, (24 + (i / 15)) * tilesize);
                Tile wt = wallTiles.get(i % wallTiles.size);
                poly.addBuild(new BuildPlan(wt.x, wt.y, 0, Blocks.copperWall));
            }
            for(int i = 0; i < 30; i++){
                Unit mega = UnitTypes.mega.spawn(Team.sharded, (30 + (i % 10)) * tilesize, (30 + (i / 10)) * tilesize);
                Tile wt = wallTiles.get(i % wallTiles.size);
                mega.addBuild(new BuildPlan(wt.x, wt.y, 0, Blocks.copperWall));
            }
            for(int i = 0; i < 80; i++){
                Unit mono = UnitTypes.mono.spawn(Team.sharded, (15 + (i % 10)) * tilesize, (32 + (i / 10)) * tilesize);
                mono.mineTile(oreTiles.get(i % oreTiles.size));
            }
            state.rules.unitPayloadUpdate = true;
            for(int i = 0; i < 2; i++){
                Unit oct = UnitTypes.oct.spawn(Team.sharded, (22 + i * 4) * tilesize, 22 * tilesize);
                if(oct instanceof Payloadc pc){
                    pc.addPayload(new mindustry.world.blocks.payloads.BuildPayload(Blocks.solarPanel, Team.sharded));
                }
            }

            // Register listener AFTER map/core setup so setup tile changes don't interfere
            arc.Events.on(EventType.TilePreChangeEvent.class, listener);

            for(int tick = 0; tick < 180; tick++){
                stepTick();
                if(workerError[0] != null) break;
            }

            if(workerError[0] != null){
                fail(workerError[0]);
            }

            int builtWalls = 0;
            for(Tile wt : wallTiles){
                if(wt.block() == Blocks.copperWall) builtWalls++;
            }
            assertTrue(builtWalls > 0, "Expected parallel builders to complete queued copper walls.");
            assertTrue(coreTile.build.items.get(Items.copper) > 0, "Core should retain/receive copper from miners.");
        }finally{
            arc.Events.remove(EventType.TilePreChangeEvent.class, listener);
            MultiCoreConfig.minUnitsForParallel = prevMinUnits;
        }
    }

    @Test
    void testParallelSharedSeqIteratorSafety(){
        reset();
        MultiCoreConfig.enabled = true;
        MultiCoreConfig.parallelUnits = true;
        int prevMinUnits = MultiCoreConfig.minUnitsForParallel;
        MultiCoreConfig.minUnitsForParallel = 100;

        try{
            createBlankMap(120, 120);
            Tile shardedCore = world.tile(20, 20);
            shardedCore.setBlock(Blocks.coreShard, Team.sharded);
            Tile cruxCore = world.tile(100, 100);
            cruxCore.setBlock(Blocks.coreShard, Team.crux);

            // Enable wave spawn zones so non-waveTeam units execute spawner.getSpawns() in UnitComp.update()
            state.rules.waves = true;
            state.rules.attackMode = true;
            state.rules.waveTimer = false;
            state.rules.waveTeam = Team.crux;

            for(int i = 0; i < 8; i++){
                world.rawTile(45 + i * 3, 50).setOverlay(Blocks.spawn);
            }

            // Place flagged blocks so AIController.targetFlag / BlockIndexer.findClosestFlag iterate shared Seq lists
            for(int i = 0; i < 6; i++){
                world.rawTile(15 + i * 2, 15).setBlock(Blocks.solarPanel, Team.sharded);
                world.rawTile(15 + i * 2, 17).setBlock(Blocks.battery, Team.sharded);
                world.rawTile(90 + i * 2, 95).setBlock(Blocks.duo, Team.crux);
            }

            assertTrue(state.hasSpawns(), "Expected state.hasSpawns() to be active.");
            assertEquals(8, spawner.countSpawns(), "Expected 8 spawn overlay tiles.");

            // Spawn 180 non-waveTeam units near spawn zones and 100 waveTeam units (> minUnitsForParallel)
            UnitType[] types = {UnitTypes.flare, UnitTypes.horizon, UnitTypes.dagger, UnitTypes.mace, UnitTypes.nova};
            for(int i = 0; i < 180; i++){
                UnitType ut = types[i % types.length];
                float ux = (45 + (i % 15) * 1.5f) * tilesize;
                float uy = (45 + (i / 15) * 1.2f) * tilesize;
                ut.spawn(Team.sharded, ux, uy);
            }
            for(int i = 0; i < 100; i++){
                UnitType ut = types[i % types.length];
                float ux = (65 + (i % 10) * 1.5f) * tilesize;
                float uy = (65 + (i / 10) * 1.5f) * tilesize;
                ut.spawn(Team.crux, ux, uy);
            }

            for(int tick = 0; tick < 120; tick++){
                stepTick();
            }

            assertFalse(Groups.unit.isEmpty(), "Units should remain active after parallel spawn/flag queries.");
        }finally{
            MultiCoreConfig.minUnitsForParallel = prevMinUnits;
        }
    }

    @Test
    void testRenderOptimizationHelpers(){
        boolean prevDisable = mindustry.graphics.Lod.disable;
        float prevCamW = arc.Core.camera != null ? arc.Core.camera.width : 0f;
        try{
            // Verify TrackedSpriteBatch layer-band checks exclude Draw.drawRange callbacks (+/- 1f)
            assertTrue(mindustry.graphics.TrackedSpriteBatch.isShieldLayer(mindustry.graphics.Layer.shields));
            assertTrue(mindustry.graphics.TrackedSpriteBatch.isShieldLayer(mindustry.graphics.Layer.shields + 0.001f));
            assertFalse(mindustry.graphics.TrackedSpriteBatch.isShieldLayer(mindustry.graphics.Layer.shields - 1f));
            assertFalse(mindustry.graphics.TrackedSpriteBatch.isShieldLayer(mindustry.graphics.Layer.shields + 1f));

            assertTrue(mindustry.graphics.TrackedSpriteBatch.isBuildBeamLayer(mindustry.graphics.Layer.buildBeam));
            assertFalse(mindustry.graphics.TrackedSpriteBatch.isBuildBeamLayer(mindustry.graphics.Layer.buildBeam - 1f));
            assertFalse(mindustry.graphics.TrackedSpriteBatch.isBuildBeamLayer(mindustry.graphics.Layer.buildBeam + 1f));

            // Verify Lod.l3 / alpha3 updates cleanly
            mindustry.graphics.Lod.disable = true;
            mindustry.graphics.Lod.update();
            assertTrue(mindustry.graphics.Lod.l3);
            assertEquals(1f, mindustry.graphics.Lod.alpha3, 1e-4f);

            mindustry.graphics.Lod.disable = false;
            mindustry.graphics.Lod.updateScale(0.25f);
            assertFalse(mindustry.graphics.Lod.l3);
            assertFalse(mindustry.graphics.Lod.l2);

            mindustry.graphics.Lod.updateScale(2.0f);
            assertTrue(mindustry.graphics.Lod.l3);
            assertTrue(mindustry.graphics.Lod.l2);
            assertTrue(mindustry.graphics.Lod.l1);

            // Verify trig-free Conveyor item math matches Vec2.trns across all 4 rotations
            float half = tilesize / 2f;
            float[] sampleXs = {-0.75f, 0f, 0.65f};
            float[] sampleYs = {0.1f, 0.5f, 0.95f};
            for(int rot = 0; rot < 4; rot++){
                float dx = arc.math.geom.Geometry.d4x(rot);
                float dy = arc.math.geom.Geometry.d4y(rot);
                float v1x = dx * tilesize, v1y = dy * tilesize;
                for(float xsVal : sampleXs){
                    for(float ysVal : sampleYs){
                        Tmp.v1.trns(rot * 90, tilesize, 0);
                        Tmp.v2.trns(rot * 90, -half, xsVal * half);
                        float expectedX = Tmp.v1.x * ysVal + Tmp.v2.x;
                        float expectedY = Tmp.v1.y * ysVal + Tmp.v2.y;

                        float xsi = xsVal * half;
                        float actualX = v1x * ysVal + (-dx * half - dy * xsi);
                        float actualY = v1y * ysVal + (-dy * half + dx * xsi);

                        assertEquals(expectedX, actualX, 1e-4f);
                        assertEquals(expectedY, actualY, 1e-4f);
                    }
                }
            }
        }finally{
            mindustry.graphics.Lod.disable = prevDisable;
            if(arc.Core.camera != null && prevCamW > 0f){
                arc.Core.camera.width = prevCamW;
            }
            mindustry.graphics.Lod.update();
        }
    }

    @Test
    void testExpandedParallelBuildingParity(){
        int prevMinBuildings = MultiCoreConfig.minBuildingsForParallel;
        int prevMinTurrets = MultiCoreConfig.minTurretsForParallel;
        try{
            MultiCoreConfig.minBuildingsForParallel = 20;
            MultiCoreConfig.minTurretsForParallel = 20;

            float[] single = runExpandedBuildingScenario(false);
            float[] multi = runExpandedBuildingScenario(true);

            String[] labels = {"StackConveyor", "ItemBridge", "DuctBridge", "LiquidBridge", "DirectionLiquidBridge", "Unloader", "DirectionalUnloader", "CoreUnloader"};
            for(int i = 0; i < labels.length; i++){
                assertTrue(single[i] > 0f, labels[i] + " should transfer in single-core.");
                assertEquals(single[i], multi[i], 1e-2f, labels[i] + " parity mismatch between single-core and multi-core!");
            }
        }finally{
            MultiCoreConfig.minBuildingsForParallel = prevMinBuildings;
            MultiCoreConfig.minTurretsForParallel = prevMinTurrets;
        }
    }

    private float[] runExpandedBuildingScenario(boolean multiCore){
        reset();
        MultiCoreConfig.enabled = multiCore;
        createBlankMap(100, 100);

        Tile coreTile = world.tile(5, 5);
        coreTile.setBlock(Blocks.coreShard, Team.sharded);
        coreTile.build.items.add(Items.titanium, 500);

        // 1) Core-adjacent Unloader -> conveyor -> container (must stay sequential tail via hasCoreLinkedNeighbor)
        Tile coreUnloader = world.rawTile(7, 5);
        coreUnloader.setBlock(Blocks.unloader, Team.sharded);
        coreUnloader.build.configureAny(Items.titanium);
        world.rawTile(8, 5).setBlock(Blocks.conveyor, Team.sharded, 0);
        Tile coreDest = world.rawTile(9, 5); // 2x2 container occupies (9..10, 5..6)
        coreDest.setBlock(Blocks.container, Team.sharded);

        // 2) StackConveyor chain crossing 20x20 chunk boundary (x=17..23) -> container
        Tile stackSrc = world.rawTile(16, 10);
        stackSrc.setBlock(Blocks.itemSource, Team.sharded);
        stackSrc.build.configureAny(Items.silicon);
        for(int x = 17; x <= 23; x++){
            world.rawTile(x, 10).setBlock(Blocks.plastaniumConveyor, Team.sharded, 0);
        }
        Tile stackDest = world.rawTile(24, 10); // 2x2 occupies (24..25, 10..11)
        stackDest.setBlock(Blocks.container, Team.sharded);

        // 3) ItemBridge crossing chunk boundary (x=18 -> 22)
        Tile ibSrc = world.rawTile(17, 15);
        ibSrc.setBlock(Blocks.itemSource, Team.sharded);
        ibSrc.build.configureAny(Items.lead);
        Tile ibIn = world.rawTile(18, 15);
        ibIn.setBlock(Blocks.itemBridge, Team.sharded);
        Tile ibOut = world.rawTile(22, 15);
        ibOut.setBlock(Blocks.itemBridge, Team.sharded);
        ibIn.build.configure(ibOut.pos());
        Tile ibDest = world.rawTile(23, 15);
        ibDest.setBlock(Blocks.container, Team.sharded);

        // 4) DuctBridge crossing chunk boundary (x=18 -> 22)
        Tile dbSrc = world.rawTile(17, 20);
        dbSrc.setBlock(Blocks.itemSource, Team.sharded);
        dbSrc.build.configureAny(Items.graphite);
        world.rawTile(18, 20).setBlock(Blocks.ductBridge, Team.sharded, 0);
        world.rawTile(22, 20).setBlock(Blocks.ductBridge, Team.sharded, 0);
        Tile dbDest = world.rawTile(23, 20);
        dbDest.setBlock(Blocks.container, Team.sharded);

        // 5) LiquidBridge crossing chunk boundary (x=18 -> 22)
        Tile lbSrc = world.rawTile(17, 25);
        lbSrc.setBlock(Blocks.liquidSource, Team.sharded);
        lbSrc.build.configureAny(Liquids.water);
        Tile lbIn = world.rawTile(18, 25);
        lbIn.setBlock(Blocks.bridgeConduit, Team.sharded);
        Tile lbOut = world.rawTile(22, 25);
        lbOut.setBlock(Blocks.bridgeConduit, Team.sharded);
        lbIn.build.configure(lbOut.pos());
        Tile lbDest = world.rawTile(23, 25); // 3x3 liquidTank occupies (23..25, 24..26) -> wait, set at (24,25) so left edge is 23
        lbDest = world.rawTile(24, 25);
        lbDest.setBlock(Blocks.liquidTank, Team.sharded);

        // 6) DirectionLiquidBridge crossing chunk boundary (x=18 -> 22)
        Tile dlbSrc = world.rawTile(17, 30);
        dlbSrc.setBlock(Blocks.liquidSource, Team.sharded);
        dlbSrc.build.configureAny(Liquids.water);
        world.rawTile(18, 30).setBlock(Blocks.reinforcedBridgeConduit, Team.sharded, 0);
        world.rawTile(22, 30).setBlock(Blocks.reinforcedBridgeConduit, Team.sharded, 0);
        Tile dlbDest = world.rawTile(24, 30);
        dlbDest.setBlock(Blocks.liquidTank, Team.sharded);

        // 7) Non-core Unloader across chunk boundary (x=19 -> 20 -> 21)
        Tile uSrc = world.rawTile(17, 36); // 2x2 occupies (17..18, 36..37)
        uSrc.setBlock(Blocks.container, Team.sharded);
        uSrc.build.items.add(Items.copper, 300);
        Tile uBlock = world.rawTile(19, 36);
        uBlock.setBlock(Blocks.unloader, Team.sharded);
        uBlock.build.configureAny(Items.copper);
        world.rawTile(20, 36).setBlock(Blocks.conveyor, Team.sharded, 0);
        Tile uDest = world.rawTile(21, 36); // 2x2 occupies (21..22, 36..37)
        uDest.setBlock(Blocks.container, Team.sharded);

        // 8) Non-core DirectionalUnloader across chunk boundary (x=19 -> 20)
        Tile duSrc = world.rawTile(17, 42); // 2x2 occupies (17..18, 42..43)
        duSrc.setBlock(Blocks.container, Team.sharded);
        duSrc.build.items.add(Items.coal, 300);
        Tile duBlock = world.rawTile(19, 42);
        duBlock.setBlock(Blocks.ductUnloader, Team.sharded, 0);
        duBlock.build.configureAny(Items.coal);
        Tile duDest = world.rawTile(20, 42); // 2x2 occupies (20..21, 42..43)
        duDest.setBlock(Blocks.container, Team.sharded);

        // Populate extra chunks so 4-color chunk parallel tasks engage across > 2 chunks per color
        for(int cx = 0; cx < 4; cx++){
            for(int cy = 0; cy < 4; cy++){
                for(int k = 0; k < 3; k++){
                    int tx = cx * 20 + 2 + k;
                    int ty = cy * 20 + 2;
                    if(world.rawTile(tx, ty).block() == Blocks.air){
                        world.rawTile(tx, ty).setBlock(Blocks.conveyor, Team.sharded, 0);
                    }
                }
            }
        }

        for(int tick = 0; tick < 200; tick++){
            stepTick();
        }

        return new float[]{
            stackDest.build.items.get(Items.silicon),
            ibDest.build.items.get(Items.lead),
            dbDest.build.items.get(Items.graphite),
            lbDest.build.liquids.get(Liquids.water),
            dlbDest.build.liquids.get(Liquids.water),
            uDest.build.items.get(Items.copper),
            duDest.build.items.get(Items.coal),
            coreDest.build.items.get(Items.titanium)
        };
    }

    @Test
    void testParallelProjectorsAndPhaseConveyorParity(){
        int prevMinBuildings = MultiCoreConfig.minBuildingsForParallel;
        int prevMinTurrets = MultiCoreConfig.minTurretsForParallel;
        try{
            MultiCoreConfig.minBuildingsForParallel = 20;
            MultiCoreConfig.minTurretsForParallel = 20;

            float[] single = runProjectorAndPhaseScenario(false);
            float[] multi = runProjectorAndPhaseScenario(true);

            assertTrue(single[0] > 0f, "PhaseConveyor should deliver items in single-core.");
            assertEquals(single[0], multi[0], 1e-4f, "PhaseConveyor parity mismatch!");
            assertTrue(single[1] > 0f, "MendProjectors should heal damaged walls in single-core.");
            assertTrue(multi[1] > 0f, "MendProjectors should heal damaged walls in multi-core.");
            assertTrue(single[2] > 1.01f, "OverdriveProjectors should boost crafters in single-core.");
            assertTrue(multi[2] > 1.01f, "OverdriveProjectors should boost crafters in multi-core.");
            assertTrue(single[3] > 0f, "ForceProjectors should absorb enemy bullets in single-core.");
            assertTrue(multi[3] > 0f, "ForceProjectors should absorb enemy bullets in multi-core.");
        }finally{
            MultiCoreConfig.minBuildingsForParallel = prevMinBuildings;
            MultiCoreConfig.minTurretsForParallel = prevMinTurrets;
        }
    }

    private float[] runProjectorAndPhaseScenario(boolean multiCore){
        reset();
        MultiCoreConfig.enabled = multiCore;
        createBlankMap(120, 120);

        world.tile(5, 5).setBlock(Blocks.coreShard, Team.sharded);
        world.tile(114, 114).setBlock(Blocks.coreShard, Team.crux);

        // 1) PhaseConveyor crossing 26x26 chunk boundary (x = 22 -> 30)
        Tile phaseSrc = world.rawTile(21, 10);
        phaseSrc.setBlock(Blocks.itemSource, Team.sharded);
        phaseSrc.build.configureAny(Items.phaseFabric);
        Tile phaseIn = world.rawTile(22, 10);
        phaseIn.setBlock(Blocks.phaseConveyor, Team.sharded);
        Tile phaseOut = world.rawTile(30, 10);
        phaseOut.setBlock(Blocks.phaseConveyor, Team.sharded);
        phaseIn.build.configure(phaseOut.pos());
        Tile phaseDest = world.rawTile(31, 10);
        phaseDest.setBlock(Blocks.container, Team.sharded);
        world.rawTile(22, 11).setBlock(Blocks.powerSource, Team.sharded);
        world.rawTile(30, 11).setBlock(Blocks.powerSource, Team.sharded);

        // 2) 10 MendProjectors + damaged walls + 10 OverdriveProjectors + crafters + 10 ForceProjectors (>= 30 Pass 2 buildings)
        Seq<Building> damagedWalls = new Seq<>();
        Seq<Building> boostedCrafters = new Seq<>();
        Seq<Building> forceShields = new Seq<>();

        for(int i = 0; i < 10; i++){
            int mx = 10 + i * 6;
            world.rawTile(mx, 31).setBlock(Blocks.powerSource, Team.sharded);
            world.rawTile(mx, 32).setBlock(Blocks.mendProjector, Team.sharded);
            Tile wallTile = world.rawTile(mx + 2, 32);
            wallTile.setBlock(Blocks.copperWall, Team.sharded);
            wallTile.build.damage(100f);
            damagedWalls.add(wallTile.build);

            world.rawTile(mx, 45).setBlock(Blocks.powerSource, Team.sharded);
            world.rawTile(mx, 46).setBlock(Blocks.overdriveProjector, Team.sharded);
            Tile crafterTile = world.rawTile(mx + 3, 46);
            crafterTile.setBlock(Blocks.graphitePress, Team.sharded);
            boostedCrafters.add(crafterTile.build);

            int fx = 10 + i * 10;
            world.rawTile(fx, 63).setBlock(Blocks.powerSource, Team.sharded);
            Tile fpTile = world.rawTile(fx, 65);
            fpTile.setBlock(Blocks.forceProjector, Team.sharded);
            forceShields.add(fpTile.build);
        }

        // Populate extra 26x26 chunks so Pass 1 runs in parallel
        for(int cx = 0; cx < 4; cx++){
            for(int cy = 0; cy < 4; cy++){
                for(int k = 0; k < 3; k++){
                    int tx = cx * 26 + 2 + k;
                    int ty = cy * 26 + 2;
                    if(world.rawTile(tx, ty).block() == Blocks.air){
                        world.rawTile(tx, ty).setBlock(Blocks.conveyor, Team.sharded, 0);
                    }
                }
            }
        }

        float initialWallHp = damagedWalls.first().health;
        float maxBuildup = 0f;

        for(int tick = 0; tick < 280; tick++){
            if(tick == 80 || tick == 276){
                // Fire enemy bullets directly at each active ForceProjector shield
                var enemyBullet = UnitTypes.dagger.weapons.first().bullet;
                for(int i = 0; i < forceShields.size; i++){
                    Building fb = forceShields.get(i);
                    enemyBullet.create(null, Team.crux, fb.x, fb.y + 16f, 270f);
                    enemyBullet.create(null, Team.crux, fb.x + 16f, fb.y, 180f);
                }
            }
            stepTick();
            for(Building fb : forceShields){
                if(fb instanceof mindustry.world.blocks.defense.ForceProjector.ForceBuild f){
                    maxBuildup = Math.max(maxBuildup, f.buildup);
                }
            }
        }

        float healedDelta = 0f;
        for(Building w : damagedWalls){
            healedDelta += Math.max(0f, w.health - initialWallHp);
        }
        float maxBoost = 0f;
        for(Building c : boostedCrafters){
            maxBoost = Math.max(maxBoost, c.timeScale());
        }

        return new float[]{
            phaseDest.build.items.get(Items.phaseFabric),
            healedDelta,
            maxBoost,
            maxBuildup
        };
    }

    @Test
    void testInstancedSpriteBucketPackingAndMath(){
        var tex1 = new arc.graphics.Texture(){};
        var tex2 = new arc.graphics.Texture(){};
        {
            var reg1 = new arc.graphics.g2d.TextureRegion(tex1, 0f, 0.25f, 0.5f, 0.75f);
            var reg2 = new arc.graphics.g2d.TextureRegion(tex2, 0f, 0f, 1f, 1f);

            var bucket = new mindustry.graphics.InstancedSpriteBucket(16, 8192);
            var color = new arc.graphics.Color(0.25f, 0.5f, 0.75f, 1f);
            var mix = new arc.graphics.Color(1f, 0.2f, 0f, 0.4f);

            assertTrue(bucket.tryAdd(reg1, 120f, 240f, 8f, -8f, 90f, color, mix));
            assertEquals(1, bucket.count());

            // Alternate texture should be rejected cleanly for fallback
            assertFalse(bucket.tryAdd(reg2, 10f, 20f, 8f, 8f, 0f));
            assertEquals(1, bucket.count());

            // Verify 44-byte packed fields match exact inputs
            var buf = bucket.rawBuffer();
            assertEquals(120f, buf.getFloat(0), 1e-5f);
            assertEquals(240f, buf.getFloat(4), 1e-5f);
            assertEquals(8f, buf.getFloat(8), 1e-5f);
            assertEquals(-8f, buf.getFloat(12), 1e-5f);
            assertEquals(reg1.u, buf.getFloat(16), 1e-5f);
            assertEquals(reg1.v, buf.getFloat(20), 1e-5f);
            assertEquals(reg1.u2, buf.getFloat(24), 1e-5f);
            assertEquals(reg1.v2, buf.getFloat(28), 1e-5f);
            assertEquals(90f * arc.math.Mathf.degreesToRadians, buf.getFloat(32), 1e-5f);
            assertEquals(Math.round(0.25f * 255f), buf.get(36) & 0xFF);
            assertEquals(Math.round(0.5f * 255f), buf.get(37) & 0xFF);
            assertEquals(Math.round(0.75f * 255f), buf.get(38) & 0xFF);
            assertEquals(255, buf.get(39) & 0xFF);
            assertEquals(255, buf.get(40) & 0xFF);
            assertEquals(Math.round(0.2f * 255f), buf.get(41) & 0xFF);
            assertEquals(0, buf.get(42) & 0xFF);
            assertEquals(Math.round(0.4f * 255f), buf.get(43) & 0xFF);

            // Verify dynamic growth past initial capacity
            for(int i = 1; i < 5000; i++){
                assertTrue(bucket.tryAdd(reg1, i, i * 2f, 8f, 8f, i % 360));
            }
            assertEquals(5000, bucket.count());
            assertTrue(bucket.capacity() >= 5000);

            // Verify clear resets count and allows switching textures
            bucket.clear();
            assertEquals(0, bucket.count());
            assertTrue(bucket.tryAdd(reg2, 0f, 0f, 8f, 8f, 0f));

            // Verify quad corner shader transform matches Vec2 rotation across negative scales & angles
            float[] angles = {0f, 45f, 90f, 180f, 270f, 315f};
            float[][] sizes = {{8f, 8f}, {8f, -8f}, {-8f, 8f}, {12f, 20f}};
            float[][] corners = {{-0.5f, -0.5f}, {0.5f, -0.5f}, {-0.5f, 0.5f}, {0.5f, 0.5f}};
            var out = new arc.math.geom.Vec2();
            var ref = new arc.math.geom.Vec2();

            for(float deg : angles){
                for(float[] sz : sizes){
                    for(float[] c : corners){
                        mindustry.graphics.InstancedSpriteBucket.computeCorner(100f, 200f, sz[0], sz[1], deg * arc.math.Mathf.degreesToRadians, c[0], c[1], out);
                        ref.set(c[0] * sz[0], c[1] * sz[1]).rotate(deg).add(100f, 200f);
                        assertEquals(ref.x, out.x, 1e-4f);
                        assertEquals(ref.y, out.y, 1e-4f);
                    }
                }
            }

            // Headless safety: InstancedRenderer must stay inactive without GL30 context
            var ir = new mindustry.graphics.InstancedRenderer();
            ir.beginFrame();
            assertFalse(ir.isActive());
            ir.endFrame();
            ir.dispose();
        }
    }

    @Test
    void testPersistentBuildingBucketsLifecycle(){
        int prevMinBuildings = MultiCoreConfig.minBuildingsForParallel;
        int prevMinTurrets = MultiCoreConfig.minTurretsForParallel;
        try{
            MultiCoreConfig.minBuildingsForParallel = 10;
            MultiCoreConfig.minTurretsForParallel = 10;
            reset();
            createBlankMap(90, 90);

            // Core far from test unloaders initially
            world.tile(5, 5).setBlock(Blocks.coreShard, Team.sharded);

            // Populate conveyors across multiple chunks, plus turrets & projectors
            for(int i = 0; i < 30; i++){
                world.rawTile(10 + (i % 10), 10 + (i / 10) * 2).setBlock(Blocks.conveyor, Team.sharded, 0);
            }
            for(int i = 0; i < 8; i++){
                world.rawTile(30 + i * 2, 30).setBlock(Blocks.duo, Team.sharded);
            }
            world.rawTile(40, 40).setBlock(Blocks.mendProjector, Team.sharded);
            world.rawTile(44, 40).setBlock(Blocks.forceProjector, Team.sharded);

            // Non-core unloader adjacent to a non-core container (should route to Pass 1)
            Tile srcVault = world.rawTile(60, 60);
            srcVault.setBlock(Blocks.vault, Team.sharded); // 3x3 -> 59..61, 59..61
            Tile unloaderTile = world.rawTile(62, 60);
            unloaderTile.setBlock(Blocks.unloader, Team.sharded);
            Building trackedUnloader = unloaderTile.build;

            var pbu = logic.parallelBuildings();
            stepTick();

            assertTrue(pbu.isSynced(), "Persistent buckets should be synced after first tick.");
            assertEquals(Groups.build.size(), pbu.localCount() + pbu.turretCount() + pbu.tailCount());
            assertTrue(trackedUnloader.parallelBucket >= 0, "Non-core unloader should start in Pass 1 chunk bucket.");

            // Step long enough for empty conveyors to go to sleep() and verify bucket counts stay exact
            for(int t = 0; t < 180; t++){
                stepTick();
            }
            assertEquals(Groups.build.size(), pbu.localCount() + pbu.turretCount() + pbu.tailCount(), "Bucket totals must track sleeping conveyors.");

            // Place a CoreShard directly adjacent to unloaderTile (64, 60 covers 63..65, adjacent to 62, 60) so unloader becomes core-adjacent
            world.tile(64, 60).setBlock(Blocks.coreShard, Team.sharded);
            // Add more active buildings mid-run
            for(int i = 0; i < 6; i++){
                world.rawTile(10 + i, 20).setBlock(Blocks.conveyor, Team.sharded, 0);
                world.rawTile(30 + i * 2, 34).setBlock(Blocks.duo, Team.sharded);
            }
            stepTick();
            assertEquals(Groups.build.size(), pbu.localCount() + pbu.turretCount() + pbu.tailCount(), "Counts must match after CoreBuild add & new buildings.");
            assertEquals(-3, trackedUnloader.parallelBucket, "Core-adjacent unloader must route to sequential tail.");

            // Remove buildings & wake sleeping conveyors
            world.rawTile(30, 30).setBlock(Blocks.air);
            world.rawTile(40, 40).setBlock(Blocks.air);
            world.rawTile(10, 10).setBlock(Blocks.air);
            stepTick();
            assertEquals(Groups.build.size(), pbu.localCount() + pbu.turretCount() + pbu.tailCount(), "Counts must match after removals.");

            // Toggle MultiCoreConfig off and back on cleanly
            MultiCoreConfig.enabled = false;
            stepTick();
            assertFalse(pbu.isSynced(), "Buckets must reset when MultiCoreConfig.enabled becomes false.");

            MultiCoreConfig.enabled = true;
            stepTick();
            assertTrue(pbu.isSynced(), "Buckets must re-sync when MultiCoreConfig.enabled is re-enabled.");
            assertEquals(Groups.build.size(), pbu.localCount() + pbu.turretCount() + pbu.tailCount());

            // Verify logic.reset() clears all buckets cleanly
            logic.reset();
            assertFalse(pbu.isSynced());
            assertEquals(0, pbu.localCount() + pbu.turretCount() + pbu.tailCount());
        }finally{
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.minBuildingsForParallel = prevMinBuildings;
            MultiCoreConfig.minTurretsForParallel = prevMinTurrets;
        }
    }

    @Test
    void testLargestFirstChunkScheduling(){
        int prevMinBuildings = MultiCoreConfig.minBuildingsForParallel;
        int prevMinTurrets = MultiCoreConfig.minTurretsForParallel;
        try{
            MultiCoreConfig.minBuildingsForParallel = 20;
            MultiCoreConfig.minTurretsForParallel = 20;
            reset();
            createBlankMap(160, 160);

            // Place 4 color-0 chunks (chunkSize = 26): (0,0), (2,0), (4,0), (0,2)
            // Chunk (0, 0): 5 conveyors
            for(int i = 0; i < 5; i++){
                world.rawTile(2 + i, 2).setBlock(Blocks.conveyor, Team.sharded, 0);
            }
            // Chunk (2, 0) [x=52..77, y=0..25]: 60 conveyors
            Seq<Tile> chunk2Tiles = new Seq<>();
            for(int i = 0; i < 60; i++){
                Tile t = world.rawTile(54 + (i % 15), 2 + (i / 15));
                t.setBlock(Blocks.conveyor, Team.sharded, 0);
                chunk2Tiles.add(t);
            }
            // Chunk (4, 0) [x=104..129, y=0..25]: 20 conveyors
            for(int i = 0; i < 20; i++){
                world.rawTile(106 + (i % 10), 2 + (i / 10)).setBlock(Blocks.conveyor, Team.sharded, 0);
            }
            // Chunk (0, 2) [x=0..25, y=52..77]: 120 conveyors
            for(int i = 0; i < 120; i++){
                world.rawTile(2 + (i % 15), 54 + (i / 15)).setBlock(Blocks.conveyor, Team.sharded, 0);
            }

            var pbu = logic.parallelBuildings();
            stepTick();

            IntSeq color0 = pbu.activeColorChunks(0);
            assertEquals(4, color0.size);
            assertEquals(120, pbu.chunkBuildingCount(color0.get(0)));
            assertEquals(60, pbu.chunkBuildingCount(color0.get(1)));
            assertEquals(20, pbu.chunkBuildingCount(color0.get(2)));
            assertEquals(5, pbu.chunkBuildingCount(color0.get(3)));

            // Remove all 60 blocks from chunk (2, 0) to verify chunkColorIndex swap-remove after sorting
            for(Tile t : chunk2Tiles){
                t.setBlock(Blocks.air);
            }
            stepTick();

            assertTrue(pbu.isSynced());
            assertEquals(3, color0.size);
            assertEquals(120, pbu.chunkBuildingCount(color0.get(0)));
            assertEquals(20, pbu.chunkBuildingCount(color0.get(1)));
            assertEquals(5, pbu.chunkBuildingCount(color0.get(2)));

            // Add 30 more blocks to chunk (0, 0) (total 35) -> promotes ahead of 20-block chunk
            for(int i = 0; i < 30; i++){
                world.rawTile(2 + (i % 10), 6 + (i / 10)).setBlock(Blocks.conveyor, Team.sharded, 0);
            }
            stepTick();

            assertEquals(3, color0.size);
            assertEquals(120, pbu.chunkBuildingCount(color0.get(0)));
            assertEquals(35, pbu.chunkBuildingCount(color0.get(1)));
            assertEquals(20, pbu.chunkBuildingCount(color0.get(2)));
        }finally{
            MultiCoreConfig.minBuildingsForParallel = prevMinBuildings;
            MultiCoreConfig.minTurretsForParallel = prevMinTurrets;
        }
    }

    @Test
    void testParallelBulletAndMiscSafety(){
        reset();
        MultiCoreConfig.enabled = true;
        MultiCoreConfig.parallelBulletUpdates = true;
        MultiCoreConfig.parallelMisc = true;
        createBlankMap(120, 120);

        world.tile(5, 5).setBlock(Blocks.coreShard, Team.sharded);
        world.tile(114, 114).setBlock(Blocks.coreShard, Team.crux);

        // Place solid enemy walls within bullet range (x = 40) for tileRaycast & collide verification
        Seq<Tile> enemyWalls = new Seq<>();
        for(int y = 20; y < 80; y++){
            Tile wt = world.rawTile(40, y);
            wt.setBlock(Blocks.copperWall, Team.crux);
            enemyWalls.add(wt);
        }
        // Place dummy crux units for homing missiles
        for(int i = 0; i < 10; i++){
            UnitTypes.flare.spawn(Team.crux, 90f * tilesize, (25 + i * 5) * tilesize);
        }

        // Spawn 540+ bullets mixing BasicBulletType, homing missiles, artillery, flak, and liquid bullets
        var basic = UnitTypes.dagger.weapons.first().bullet;
        var missile = UnitTypes.zenith.weapons.first().bullet;
        var artillery = UnitTypes.reign.weapons.first().bullet;
        var flak = ((mindustry.world.blocks.defense.turrets.ItemTurret)Blocks.scatter).ammoTypes.get(Items.lead);
        var liquid = ((mindustry.world.blocks.defense.turrets.LiquidTurret)Blocks.wave).ammoTypes.get(Liquids.water);

        for(int i = 0; i < 550; i++){
            mindustry.entities.bullet.BulletType bt = switch(i % 5){
                case 0 -> basic;
                case 1 -> missile;
                case 2 -> artillery;
                case 3 -> flak;
                default -> liquid;
            };
            float bx = (20 + (i % 15)) * tilesize;
            float by = (20 + ((i * 2) % 60)) * tilesize;
            bt.create(null, Team.sharded, bx, by, 0f);
        }

        // Spawn 400+ EffectStates directly (Effect.at skips when headless)
        for(int i = 0; i < 400; i++){
            EffectState es = EffectState.create();
            es.effect = Fx.smoke;
            es.lifetime = 30f;
            es.set((30 + (i % 40)) * tilesize, (30 + (i / 40) * 3) * tilesize);
            es.add();
        }

        // Spawn 320+ Fire entities and Decals plus Puddles in Groups.all
        for(int i = 0; i < 320; i++){
            Tile t = world.rawTile(15 + (i % 32), 85 + (i / 32) * 2);
            mindustry.entities.Fires.create(t);
            Decal d = Decal.create();
            d.set(t);
            d.lifetime = 30f;
            d.add();
            mindustry.entities.Puddles.deposit(t, Liquids.water, 10f);
        }

        assertTrue(Groups.bullet.size() >= 400);
        assertTrue(Groups.effect.size() >= 350);
        assertTrue(Groups.all.size() >= 300);

        for(int tick = 0; tick < 120; tick++){
            stepTick();
            for(Bullet b : Groups.bullet){
                assertFalse(Float.isNaN(b.x) || Float.isNaN(b.y), "Bullet coordinate became NaN!");
            }
        }

        // Verify effects & fires expired/settled and some enemy walls took damage/broke
        assertTrue(Groups.effect.size() < 400, "EffectStates should expire via deferred TimedComp.remove().");
        boolean anyDamagedOrBroken = false;
        for(Tile wt : enemyWalls){
            if(wt.build == null || wt.build.health < wt.build.maxHealth){
                anyDamagedOrBroken = true;
                break;
            }
        }
        assertTrue(anyDamagedOrBroken, "Expected bullets to damage or destroy target enemy walls.");
    }

    @Test
    void testPhase2InstancedBucketsAndLayerOrdering(){
        boolean prevEnabled = MultiCoreConfig.enabled;
        boolean prevGpu = MultiCoreConfig.gpuInstancing;
        var ir = new mindustry.graphics.InstancedRenderer();
        try{
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.gpuInstancing = true;
            assertTrue(MultiCoreConfig.useGpuInstancing());
            MultiCoreConfig.enabled = false;
            assertFalse(MultiCoreConfig.useGpuInstancing());
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.gpuInstancing = false;
            assertFalse(MultiCoreConfig.useGpuInstancing());
            MultiCoreConfig.gpuInstancing = true;

            float[] layers = ir.bucketLayers();
            assertEquals(62, layers.length);
            for(int i = 1; i < layers.length; i++){
                assertTrue(layers[i] > layers[i - 1], "Layer buckets must stay strictly ascending at index " + i + ": " + layers[i - 1] + " vs " + layers[i]);
            }

            assertEquals(mindustry.graphics.InstancedRenderer.UNIT_GROUND, mindustry.graphics.InstancedRenderer.unitBandForZ(mindustry.graphics.Layer.groundUnit + 0.004f));
            assertEquals(mindustry.graphics.InstancedRenderer.UNIT_LEG, mindustry.graphics.InstancedRenderer.unitBandForZ(mindustry.graphics.Layer.legUnit));
            assertEquals(mindustry.graphics.InstancedRenderer.UNIT_FLYING_LOW, mindustry.graphics.InstancedRenderer.unitBandForZ(mindustry.graphics.Layer.flyingUnitLow));
            assertEquals(mindustry.graphics.InstancedRenderer.UNIT_FLYING, mindustry.graphics.InstancedRenderer.unitBandForZ(mindustry.graphics.Layer.flyingUnit));
            assertEquals(-1, mindustry.graphics.InstancedRenderer.unitBandForZ(mindustry.graphics.Layer.bullet));
            assertEquals(mindustry.graphics.Layer.flyingUnit - 0.006f, mindustry.graphics.InstancedRenderer.unitEngineZ(mindustry.graphics.InstancedRenderer.UNIT_FLYING), 1e-5f);

            var tex1 = new arc.graphics.Texture(){};
            var tex2 = new arc.graphics.Texture(){};
            var tex3 = new arc.graphics.Texture(){};
            var tex4 = new arc.graphics.Texture(){};
            var reg1 = new arc.graphics.g2d.TextureRegion(tex1, 0f, 0.25f, 0.5f, 0.75f);
            reg1.width = 32;
            reg1.height = 32;
            var reg2 = new arc.graphics.g2d.TextureRegion(tex2, 0f, 0f, 1f, 1f);
            reg2.width = 32;
            reg2.height = 32;
            var reg3 = new arc.graphics.g2d.TextureRegion(tex3, 0f, 0f, 1f, 1f);
            reg3.width = 32;
            reg3.height = 32;
            var reg4 = new arc.graphics.g2d.TextureRegion(tex4, 0f, 0f, 1f, 1f);
            reg4.width = 32;
            reg4.height = 32;

            // Multi-page atlas support: 4+ distinct texture pages all accepted on unordered buckets
            assertTrue(ir.addBlockUnder(reg1, 8f, 8f, 90f));
            assertTrue(ir.addBlockUnder(reg2, 8f, 8f, 90f));
            assertTrue(ir.addBlockUnder(reg3, 8f, 8f, 90f));
            assertTrue(ir.addBlockUnder(reg4, 8f, 8f, 90f));

            assertTrue(ir.addConduitUnderTop(reg1, 16f, 16f, 180f));
            assertTrue(ir.addConduitUnderTop(reg2, 16f, 16f, 180f));
            assertTrue(ir.addConduitUnderTop(reg3, 16f, 16f, 180f));
            assertTrue(ir.addConduitUnderTop(reg4, 16f, 16f, 180f));

            assertTrue(ir.addDuctItem(reg1, 24f, 24f, 5f, 5f));
            assertTrue(ir.addDuctItem(reg2, 24f, 24f, 5f, 5f));
            assertTrue(ir.addDuctItem(reg3, 24f, 24f, 5f, 5f));
            assertTrue(ir.addDuctItem(reg4, 24f, 24f, 5f, 5f));

            assertTrue(ir.addDuctTop(reg1, 32f, 32f, -1f, 1f, 90f));
            assertTrue(ir.addDuctTop(reg2, 32f, 32f, 1f, -1f, 90f));
            assertTrue(ir.addDuctTop(reg3, 32f, 32f, 1f, 1f, 90f));
            assertTrue(ir.addDuctTop(reg4, 32f, 32f, 1f, 1f, 90f));

            assertTrue(ir.addStackConveyorBase(reg1, 40f, 40f, 45f));

            // Ordered submission-run preservation on blockBases (tex1, tex1, tex2, tex3, tex1 -> 4 runs)
            assertTrue(ir.addBlockBase(reg1, 48f, 48f));
            assertTrue(ir.addBlockBase(reg1, 48f, 56f, 90f));
            assertTrue(ir.addBlockBase(reg2, 48f, 64f, 0f));
            assertTrue(ir.addBlockBase(reg3, 48f, 72f, 0f));
            assertTrue(ir.addBlockBase(reg1, 48f, 80f, 0f));
            assertEquals(4, ir.blockBaseRunCount());
            assertSame(tex1, ir.blockBaseRunTexture(0));
            assertSame(tex2, ir.blockBaseRunTexture(1));
            assertSame(tex3, ir.blockBaseRunTexture(2));
            assertSame(tex1, ir.blockBaseRunTexture(3));

            assertTrue(ir.addConduitTop(reg1, 56f, 56f, 1f, -1f, 270f));
            assertTrue(ir.addBlockOverlay(reg1, 60f, 60f, 0f, 1f, 1f, 1f, 0.5f));
            assertTrue(ir.addBlockOverlaySpin(reg1, 62f, 62f, 45f, 1f, 1f, 1f, 1f));
            assertTrue(ir.addBlockAfterCracks(reg1, 64f, 60f, 0f, 1f, 1f, 1f, 1f));
            assertTrue(ir.addBlockAfterCracksSpin(reg1, 66f, 60f, 135f, 1f, 1f, 1f, 1f));
            assertTrue(ir.addSurgeStackBase(reg1, 64f, 64f, 0f));
            assertTrue(ir.addSurgeStackItem(reg1, 72f, 72f, 5f, 5f));
            assertTrue(ir.addBlockOver(reg1, 76f, 76f, 15f, 1f, 1f, 1f, 1f));
            assertTrue(ir.addTurretShadow(reg1, 80f, 80f, 30f, mindustry.graphics.Pal.shadow));
            assertTrue(ir.addTurretOutline(reg1, 88f, 88f, 30f));
            assertTrue(ir.addTurretPartOutline(reg1, 90f, 90f, -1f, 1f, 30f));
            assertTrue(ir.canAcceptTurretParts(1, 1));
            assertTrue(ir.addTurretBody(reg1, 96f, 96f, 30f));
            assertTrue(ir.addTurretLiquid(reg1, 104f, 104f, 30f, 0.2f, 0.6f, 0.9f, 0.75f));
            assertTrue(ir.addTurretTop(reg1, 112f, 112f, 30f));
            assertTrue(ir.addGroundSoftShadow(reg1, 120f, 120f, 12f, 12f, 15f, 0.4f));
            assertTrue(ir.addLegSoftShadow(reg1, 122f, 122f, 12f, 12f, 15f, 0.4f));
            assertTrue(ir.addFlyingLowSoftShadow(reg1, 124f, 124f, 12f, 12f, 15f, 0.4f));
            assertTrue(ir.addPowerLaser(reg1, reg1, reg1, 0f, 0f, 64f, 0f, 1f, false, 1f, 1f, 1f, 0.8f));
            assertTrue(ir.addFlyingSoftShadow(reg1, 128f, 128f, 14f, 14f, 25f, 0.35f));

            var tint = new arc.graphics.Color(1f, 0.5f, 0.25f, 1f);
            var mix = new arc.graphics.Color(1f, 1f, 1f, 0.5f);
            assertTrue(ir.addTurretPartUnder(reg1, 92f, 92f, -1f, 1f, 30f, tint, mix));
            assertTrue(ir.addTurretPartOver(reg1, 114f, 114f, -1f, 1f, 30f, tint, mix));
            int flying = mindustry.graphics.InstancedRenderer.UNIT_FLYING;
            assertTrue(ir.addUnitOutline(flying, reg1, 140f, 140f, 1f, 1f, 45f, tint, mix));
            assertTrue(ir.addUnitBody(flying, reg1, 140f, 140f, 1f, 1f, 45f, tint, mix));
            assertTrue(ir.addUnitCell(flying, reg1, 140f, 140f, 1f, 1f, 45f, tint, mix));
            assertTrue(ir.addUnitWeaponOutline(flying, false, reg1, 142f, 142f, -1f, 1f, 60f, tint, mix));
            assertTrue(ir.addUnitWeaponOutline(flying, true, reg1, 142f, 142f, 1f, 1f, 60f, tint, mix));
            assertTrue(ir.addUnitWeapon(flying, reg1, 142f, 142f, -1f, 1f, 60f, tint, mix));
            assertTrue(ir.addUnitWeaponCell(flying, reg1, 142f, 142f, -1f, 1f, 60f, tint, mix));
            assertFalse(ir.addUnitBody(-1, reg1, 140f, 140f, 1f, 1f, 45f, tint, mix));

            // 4x4 multi-page + 1 stackBase + 5 blockBase + 20 single + 2x2 spin + 3 laser + 7 unit quads = 54 quads
            assertEquals(54, ir.totalQueuedInstances());

            // Verify ordered InstancedSpriteBucket run lengths directly
            var orderedBucket = new mindustry.graphics.InstancedSpriteBucket(8, 64, true);
            assertTrue(orderedBucket.isOrdered());
            assertTrue(orderedBucket.tryAdd(reg1, 0f, 0f, 8f, 8f, 0f));
            assertTrue(orderedBucket.tryAdd(reg1, 8f, 0f, 8f, 8f, 0f));
            assertTrue(orderedBucket.tryAdd(reg2, 16f, 0f, 8f, 8f, 0f));
            assertTrue(orderedBucket.tryAdd(reg3, 24f, 0f, 8f, 8f, 0f));
            assertTrue(orderedBucket.tryAdd(reg1, 32f, 0f, 8f, 8f, 0f));
            assertEquals(5, orderedBucket.count());
            assertEquals(4, orderedBucket.runCount());
            assertEquals(2, orderedBucket.runLength(0));
            assertEquals(1, orderedBucket.runLength(1));
            assertEquals(1, orderedBucket.runLength(2));
            assertEquals(1, orderedBucket.runLength(3));
            orderedBucket.clear();
            assertEquals(0, orderedBucket.runCount());
            orderedBucket.dispose();

            // Verify negative-scale quad flip parity matches Vec2 transform
            var out = new arc.math.geom.Vec2();
            var ref = new arc.math.geom.Vec2();
            float w = reg1.width * reg1.scl() * -1f;
            float h = reg1.height * reg1.scl() * 1f;
            mindustry.graphics.InstancedSpriteBucket.computeCorner(32f, 32f, w, h, 90f * arc.math.Mathf.degreesToRadians, -0.5f, 0.5f, out);
            ref.set(-0.5f * w, 0.5f * h).rotate(90f).add(32f, 32f);
            assertEquals(ref.x, out.x, 1e-4f);
            assertEquals(ref.y, out.y, 1e-4f);

            ir.beginFrame();
            assertFalse(ir.isActive());
            assertEquals(0, ir.totalQueuedInstances());
            assertTrue(ir.addBlockCrack(reg1, 10f, 10f, 90f, 0.2f, 0.2f, 0.2f, 0.5f));
            assertTrue(ir.addBlockAdditive(reg1, 20f, 20f, 0f, 1f, 0.5f, 0.2f, 0.8f));
            assertTrue(ir.addDirectionBridge(reg1, 30f, 30f, 24f, 8f, 0f, 1f, 1f, 1f, 0.75f));
            assertTrue(ir.addItemBridge(reg1, 40f, 40f, 32f, 6f, 90f, 1f, 1f, 1f, 0.75f));
            assertTrue(ir.addBlockStatusPair(reg1, 50f, 50f, 5f, 3f, tint, 1f));
            assertTrue(ir.addBlockOverlaySquare(reg1, 60f, 60f, 8f, 2f, 0.5f, 1f, 0.5f, 1f));
            assertTrue(ir.addBlockOverlaySquare(reg1, 60f, 60f, 8f, 0f, 0.5f, 1f, 0.5f, 1f));
            assertEquals(10, ir.totalQueuedInstances());
            ir.pushSuppress();
            assertFalse(ir.isActive());
            ir.popSuppress();
            ir.endFrame();
            assertEquals(0, ir.lastFrameInstances());
            assertEquals(0, ir.lastFrameDrawCalls());

            var safeMulti = new mindustry.world.draw.DrawMulti(
                new mindustry.world.draw.DrawRegion("-bottom"),
                new mindustry.world.draw.DrawLiquidTile(),
                new mindustry.world.draw.DrawDefault()
            );
            assertFalse(safeMulti.supportsInstancedBlockLayer(), "Generic DrawBlock/DrawMulti drawers must not intercept shared Layer.block.");

            var unsafeMulti = new mindustry.world.draw.DrawMulti(
                new mindustry.world.draw.DrawRegion("-bottom"),
                new mindustry.world.draw.DrawWeave(),
                new mindustry.world.draw.DrawDefault()
            );
            assertFalse(unsafeMulti.supportsInstancedBlockLayer());

            // Mod-compatible Z-order checks: shared-layer DrawBlock drawers stay on SpriteBatch; isolated turret & simple unit layers stay instanced
            assertFalse(new mindustry.world.draw.DrawDefault().supportsInstancedBlockLayer());
            assertFalse(new mindustry.world.draw.DrawRegion("-bottom").supportsInstancedBlockLayer());
            assertFalse(new mindustry.world.draw.DrawLiquidTile().supportsInstancedBlockLayer());
            assertFalse(new mindustry.world.draw.DrawPlasma().supportsInstancedBlockLayer());
            assertFalse(((mindustry.world.draw.DrawMulti)((mindustry.world.blocks.power.ImpactReactor)Blocks.impactReactor).drawer).supportsInstancedBlockLayer());
            assertFalse(new mindustry.world.draw.DrawGlowRegion(-1f).supportsInstancedBlockLayer());
            assertFalse(new mindustry.world.draw.DrawGlowRegion().supportsInstancedBlockLayer());
            assertFalse(new mindustry.world.draw.DrawHeatRegion().supportsInstancedBlockLayer());

            assertTrue(((mindustry.world.draw.DrawTurret)((mindustry.world.blocks.defense.turrets.Turret)Blocks.arc).drawer).usesInstancedTurretBody());
            assertTrue(((mindustry.world.draw.DrawTurret)((mindustry.world.blocks.defense.turrets.Turret)Blocks.duo).drawer).usesInstancedTurretBody());
            assertFalse(((mindustry.world.draw.DrawTurret)((mindustry.world.blocks.defense.turrets.Turret)Blocks.malign).drawer).usesInstancedTurretBody());

            assertTrue(UnitTypes.dagger.instancedUnitSafe);
            assertTrue(UnitTypes.flare.instancedUnitSafe);
            assertFalse(UnitTypes.cleroi.instancedUnitSafe);

            // TrackedSpriteBatch bulk-staging & maxBatchSprites checks
            assertEquals(8191, mindustry.graphics.TrackedSpriteBatch.maxBatchSprites);
            assertDoesNotThrow(() -> assertNotNull(mindustry.graphics.TrackedSpriteBatch.class.getMethod("isDefaultColorAndMix")));

            // All-or-nothing DrawMulti block-layer instancing eligibility & mod-safety checks
            assertTrue(safeMulti.canUseBlockLayerInstancing());
            assertFalse(unsafeMulti.canUseBlockLayerInstancing());
            assertTrue(((mindustry.world.draw.DrawMulti)((mindustry.world.blocks.power.Battery)Blocks.battery).drawer).canUseBlockLayerInstancing());
            assertTrue(((mindustry.world.draw.DrawMulti)((mindustry.world.blocks.power.Battery)Blocks.batteryLarge).drawer).canUseBlockLayerInstancing());
            assertTrue(((mindustry.world.draw.DrawMulti)((mindustry.world.blocks.production.GenericCrafter)Blocks.cryofluidMixer).drawer).canUseBlockLayerInstancing());
            assertTrue(((mindustry.world.draw.DrawMulti)((mindustry.world.blocks.power.ImpactReactor)Blocks.impactReactor).drawer).canUseBlockLayerInstancing());

            var layeredMulti = new mindustry.world.draw.DrawMulti(
                new mindustry.world.draw.DrawDefault(),
                new mindustry.world.draw.DrawRegion("-top"){{ layer = mindustry.graphics.Layer.blockOver; }}
            );
            assertFalse(layeredMulti.canUseBlockLayerInstancing(), "DrawRegion with custom layer must fall back to SpriteBatch.");

            var customSubMulti = new mindustry.world.draw.DrawMulti(
                new mindustry.world.draw.DrawDefault(),
                new mindustry.world.draw.DrawRegion("-top"){
                    @Override
                    public void draw(Building build){
                    }
                }
            );
            assertFalse(customSubMulti.canUseBlockLayerInstancing(), "Custom DrawBlock subclass overriding draw() must fall back to SpriteBatch.");

            // Exact runtime Building class checks for vanilla top-SpriteBatch blocks
            assertEquals(mindustry.world.blocks.power.Battery.BatteryBuild.class, Blocks.battery.newBuilding().getClass());
            assertEquals(mindustry.world.blocks.power.Battery.BatteryBuild.class, Blocks.batteryLarge.newBuilding().getClass());
            assertEquals(mindustry.world.blocks.production.GenericCrafter.GenericCrafterBuild.class, Blocks.cryofluidMixer.newBuilding().getClass());
            assertEquals(mindustry.world.blocks.production.SolidPump.SolidPumpBuild.class, Blocks.waterExtractor.newBuilding().getClass());
            assertEquals(mindustry.world.blocks.liquid.LiquidRouter.LiquidRouterBuild.class, Blocks.liquidRouter.newBuilding().getClass());
            assertEquals(mindustry.world.blocks.liquid.LiquidRouter.LiquidRouterBuild.class, Blocks.liquidContainer.newBuilding().getClass());
            assertEquals(mindustry.world.blocks.liquid.LiquidRouter.LiquidRouterBuild.class, Blocks.liquidTank.newBuilding().getClass());
        }finally{
            MultiCoreConfig.enabled = prevEnabled;
            MultiCoreConfig.gpuInstancing = prevGpu;
            ir.dispose();
        }
    }

    @Test
    void testParallelPointDefenseAndRepairBeamSafety(){
        int prevMinUnits = MultiCoreConfig.minUnitsForParallel;
        int prevMinBullets = MultiCoreConfig.minBulletsForUpdateParallel;
        try{
            MultiCoreConfig.minUnitsForParallel = 16;
            MultiCoreConfig.minBulletsForUpdateParallel = 16;
            reset();
            createBlankMap(120, 120);

            world.tile(5, 5).setBlock(Blocks.coreShard, Team.sharded);
            world.tile(114, 114).setBlock(Blocks.coreShard, Team.crux);

            // Spawn point-defense & repair-beam units running in ParallelUnitUpdater worker slices
            for(int i = 0; i < 32; i++){
                Unit oct = UnitTypes.oct.spawn(Team.sharded, (55 + (i % 8)) * tilesize, (55 + (i / 8)) * tilesize);
                oct.rotation = 0f;
            }
            for(int i = 0; i < 24; i++){
                Unit poly = UnitTypes.poly.spawn(Team.sharded, (48 + (i % 6)) * tilesize, (48 + (i / 6)) * tilesize);
                poly.health *= 0.5f;
            }

            var enemyBullet = UnitTypes.zenith.weapons.first().bullet;
            for(int i = 0; i < 300; i++){
                float angle = (i * 19f) % 360f;
                float dist = (10f + (i % 15)) * tilesize;
                float bx = 60f * tilesize + arc.math.Angles.trnsx(angle, dist);
                float by = 60f * tilesize + arc.math.Angles.trnsy(angle, dist);
                enemyBullet.create(null, Team.crux, bx, by, angle + 180f);
            }

            for(int tick = 0; tick < 90; tick++){
                if(tick % 15 == 0){
                    for(int i = 0; i < 40; i++){
                        float angle = (i * 23f + tick) % 360f;
                        float bx = 60f * tilesize + arc.math.Angles.trnsx(angle, 16f * tilesize);
                        float by = 60f * tilesize + arc.math.Angles.trnsy(angle, 16f * tilesize);
                        enemyBullet.create(null, Team.crux, bx, by, angle + 180f);
                    }
                }

                stepTick();

                var drawSeq = Groups.draw.rawSeq();
                for(int i = 0; i < drawSeq.size; i++){
                    Drawc d = drawSeq.items[i];
                    assertNotNull(d, "Groups.draw must not contain null entries.");
                    assertTrue(d.isAdded(), "Groups.draw must not retain unadded pooled entities after updatePooling.");
                    if(d instanceof Bullet b){
                        assertNotNull(b.type, "Bullet in Groups.draw must not have null type.");
                    }
                    assertTrue(d.clipSize() >= 0f);
                }
            }

            // Directly verify EntityGroup.removeIndex fallback when position >= array.size
            var testGroup = new mindustry.entities.EntityGroup<>(Bullet.class, false, false);
            Bullet stale = Bullet.create();
            testGroup.add(stale);
            assertEquals(1, testGroup.size());
            testGroup.removeIndex(stale, 9999);
            assertEquals(0, testGroup.size());
            arc.util.pooling.Pools.free(stale);
        }finally{
            MultiCoreConfig.minUnitsForParallel = prevMinUnits;
            MultiCoreConfig.minBulletsForUpdateParallel = prevMinBullets;
        }
    }

    @Test
    void testSpatialGridQuadTreeParityAndConcurrency(){
        final class TestObj implements arc.math.geom.QuadTree.QuadTreeObject{
            final int id;
            final float x, y, w, h;

            TestObj(int id, float x, float y, float w, float h){
                this.id = id;
                this.x = x;
                this.y = y;
                this.w = w;
                this.h = h;
            }

            @Override
            public void hitbox(arc.math.geom.Rect out){
                out.set(x, y, w, h);
            }
        }

        var bounds = new arc.math.geom.Rect(0f, 0f, 4000f, 4000f);
        var ref = new arc.math.geom.QuadTree<TestObj>(new arc.math.geom.Rect(bounds));
        var grid = new SpatialGridQuadTree<TestObj>(new arc.math.geom.Rect(bounds));

        var rand = new arc.math.Rand(42);
        Seq<TestObj> all = new Seq<>();
        Seq<TestObj> inBounds = new Seq<>();
        for(int i = 0; i < 500; i++){
            float size = (i % 25 == 0) ? 350f + rand.random(120f) : (i % 5 == 0 ? 70f + rand.random(50f) : 4f + rand.random(30f));
            float ox = -50f + rand.random(4050f);
            float oy = -50f + rand.random(4050f);
            TestObj o = new TestObj(i, ox, oy, size, size);
            all.add(o);
            if(ox >= 0f && oy >= 0f && ox + size <= 4000f && oy + size <= 4000f){
                inBounds.add(o);
            }
        }
        grid.fill(all);
        ref.fill(inBounds);

        assertEquals(all.size, grid.totalObjects);
        assertEquals(inBounds.size, ref.totalObjects);

        Seq<TestObj> qOut = new Seq<>();
        Seq<TestObj> gOut = new Seq<>();
        IntSet truthIds = new IntSet();
        IntSet gridIds = new IntSet();
        IntSet refIds = new IntSet();
        var qRect = new arc.math.geom.Rect();
        var tmpObjRect = new arc.math.geom.Rect();

        for(int i = 0; i < 200; i++){
            float qw = (i % 20 == 0) ? 0f : rand.random(500f);
            float qh = (i % 20 == 0) ? 0f : rand.random(500f);
            float qx = -80f + rand.random(4100f);
            float qy = -80f + rand.random(4100f);
            qRect.set(qx, qy, qw, qh);

            // 1. Verify SpatialGridQuadTree matches exact brute-force geometry (incl. out-of-bounds & zero-width)
            gOut.clear();
            grid.intersect(qRect, gOut);
            truthIds.clear();
            gridIds.clear();
            for(TestObj o : all){
                o.hitbox(tmpObjRect);
                if(tmpObjRect.overlaps(qx, qy, qw, qh)) truthIds.add(o.id);
            }
            for(TestObj o : gOut) assertTrue(gridIds.add(o.id), "SpatialGrid returned duplicate object id " + o.id);
            int qi = i;
            assertEquals(truthIds.size, gridIds.size, "Ground-truth size mismatch at query " + qi);
            truthIds.each(id -> assertTrue(gridIds.contains(id), "Missing id " + id + " at query " + qi));

            assertEquals(!truthIds.isEmpty(), grid.any(qx, qy, qw, qh));

            // 2. Verify QuadTree parity on strictly in-bounds subset
            qOut.clear();
            ref.intersect(qRect, qOut);
            refIds.clear();
            for(TestObj o : qOut) refIds.add(o.id);
            refIds.each(id -> assertTrue(gridIds.contains(id), "SpatialGrid missing QuadTree id " + id));
            TestObj foundRef = ref.find(qx, qy, qw, qh, o -> (o.id & 3) == 0);
            if(foundRef != null){
                assertNotNull(grid.find(qx, qy, qw, qh, o -> (o.id & 3) == 0));
                assertTrue(grid.intersect(qx, qy, qw, qh, o -> (o.id & 3) == 0));
            }

            Seq<TestObj> consOut = new Seq<>();
            grid.intersect(qx, qy, qw, qh, (arc.func.Cons<TestObj>)consOut::add);
            assertEquals(gOut.size, consOut.size);
        }

        // Remove half of inBounds objects from both ref and grid and confirm parity
        for(int i = 0; i < inBounds.size; i += 2){
            TestObj rem = inBounds.get(i);
            assertTrue(ref.remove(rem));
            assertTrue(grid.remove(rem));
        }
        assertEquals(inBounds.size - (inBounds.size + 1) / 2, ref.totalObjects);
        assertEquals(all.size - (inBounds.size + 1) / 2, grid.totalObjects);
        for(int i = 0; i < 40; i++){
            qRect.set(rand.random(3600f), rand.random(3600f), 400f, 400f);
            qOut.clear();
            gOut.clear();
            ref.intersect(qRect, qOut);
            grid.intersect(qRect, gOut);
            refIds.clear();
            gridIds.clear();
            for(TestObj o : qOut) refIds.add(o.id);
            for(TestObj o : gOut) gridIds.add(o.id);
            refIds.each(id -> assertTrue(gridIds.contains(id)));
        }

        // Concurrent worker-thread read queries must be lock-free and race-free
        ParallelContext.forEachRange(200, 16, (start, end) -> {
            Seq<TestObj> local = new Seq<>();
            for(int i = start; i < end; i++){
                float x = (i * 73f) % 3500f;
                float y = (i * 137f) % 3500f;
                local.clear();
                grid.intersect(x, y, 240f, 240f, local);
                for(int k = 0; k < local.size; k++){
                    assertNotNull(local.get(k));
                }
            }
        });
    }

    @Test
    void testFusedBulletUpdateAndCollideParity(){
        int prevMinUpdate = MultiCoreConfig.minBulletsForUpdateParallel;
        int prevMinCollide = MultiCoreConfig.minBulletsForParallel;
        try{
            MultiCoreConfig.minBulletsForUpdateParallel = 64;
            MultiCoreConfig.minBulletsForParallel = 64;

            float[] single = runFusedBulletScenario(false);
            float[] multi = runFusedBulletScenario(true);

            // [0] openEnemyHpSum, [1] behindWallUnitHp, [2] wallHp, [3] forceBuildup, [4] tailEnemyHp, [5] singleReignMax, [6] behindWallMax
            assertTrue(single[0] < single[5] * 6f, "Single-core bullets should damage open-lane enemies.");
            assertEquals(single[0], multi[0], 1e-2f, "Open-lane enemy damage parity mismatch in fused bullet pass!");
            assertEquals(single[1], multi[1], 1e-4f, "Shielded unit behind wall should match single-core.");
            assertEquals(single[6], multi[1], 1e-4f, "Non-piercing bullets stopped by wall must never hit unit behind wall.");
            assertTrue(single[2] < 320f, "Bullets hitting wall should damage wall.");
            assertEquals(single[2], multi[2], 1e-2f, "Wall damage parity mismatch!");
            assertTrue(single[3] > 0f && multi[3] > 0f, "ForceProjector should absorb parallel bullets.");
            assertEquals(single[3], multi[3], 1e-2f, "ForceProjector buildup parity mismatch!");
            assertTrue(single[4] < single[5], "Custom Mover (tail) bullets must still collide via residualCollide.");
            assertEquals(single[4], multi[4], 1e-2f, "Tail bullet damage parity mismatch!");
        }finally{
            MultiCoreConfig.minBulletsForUpdateParallel = prevMinUpdate;
            MultiCoreConfig.minBulletsForParallel = prevMinCollide;
        }
    }

    private float[] runFusedBulletScenario(boolean multiCore){
        reset();
        MultiCoreConfig.enabled = multiCore;
        createBlankMap(120, 120);

        world.tile(4, 4).setBlock(Blocks.coreShard, Team.sharded);
        world.tile(115, 115).setBlock(Blocks.coreShard, Team.crux);

        // Open-lane enemy reigns (frozen with no AI shooting interference via stationary spawn + short flight)
        Seq<Unit> openEnemies = new Seq<>();
        for(int i = 0; i < 6; i++){
            Unit u = UnitTypes.reign.spawn(Team.crux, (50 + i * 2) * tilesize, 40 * tilesize);
            openEnemies.add(u);
        }
        float singleReignMax = openEnemies.first().maxHealth;

        // Wall barrier at x = 30, y = 70..75 + enemy dagger directly behind it at (33, 72)
        for(int wy = 70; wy <= 75; wy++){
            world.rawTile(30, wy).setBlock(Blocks.copperWall, Team.crux);
        }
        Building targetWall = world.rawTile(30, 72).build;
        Unit behindWallUnit = UnitTypes.dagger.spawn(Team.crux, 33 * tilesize, 72 * tilesize);
        float behindWallMax = behindWallUnit.maxHealth;

        // Custom-Mover tail target at (50, 90)
        Unit tailEnemy = UnitTypes.reign.spawn(Team.crux, 50 * tilesize, 90 * tilesize);

        // Enemy ForceProjector powered at (80, 70)
        world.rawTile(80, 68).setBlock(Blocks.powerSource, Team.crux);
        Tile fpTile = world.rawTile(80, 70);
        fpTile.setBlock(Blocks.forceProjector, Team.crux);

        // Warm up ForceProjector shield radius before firing bullets
        for(int i = 0; i < 100; i++){
            stepTick();
        }
        behindWallUnit.set(33 * tilesize, 72 * tilesize);
        tailEnemy.set(50 * tilesize, 90 * tilesize);
        for(int i = 0; i < openEnemies.size; i++){
            openEnemies.get(i).set((50 + i * 2) * tilesize, 40 * tilesize);
        }

        // Parallel-safe bullet types (concrete classes, no anonymous subclasses)
        BasicBulletType basic = new BasicBulletType(4f, 18f);
        basic.lifetime = 60f;
        basic.fragBullets = 2;
        basic.fragRandomSpread = 0f;
        basic.fragSpread = 0f;
        BasicBulletType frag = new BasicBulletType(2.5f, 6f);
        frag.lifetime = 25f;
        basic.fragBullet = frag;

        BasicBulletType tailBullet = new BasicBulletType(4f, 18f);
        tailBullet.lifetime = 60f;

        MissileBulletType missile = new MissileBulletType(3.5f, 15f);
        missile.lifetime = 60f;
        missile.homingPower = 0.08f;

        ArtilleryBulletType artillery = new ArtilleryBulletType(3.5f, 20f);
        artillery.lifetime = 40f;
        artillery.splashDamage = 12f;
        artillery.splashDamageRadius = 24f;

        FlakBulletType flak = new FlakBulletType(4f, 14f);
        flak.lifetime = 45f;
        flak.collidesAir = true;
        flak.collidesGround = true;

        LiquidBulletType liquid = new LiquidBulletType(Liquids.water);
        liquid.lifetime = 45f;
        liquid.damage = 2f;

        // Fast non-piercing wall-test bullet (5 tiles/tick)
        BasicBulletType wallStop = new BasicBulletType(40f, 35f);
        wallStop.lifetime = 15f;

        // Spawn >= 320 mixed parallel bullets + 24 custom-mover tail bullets
        for(int i = 0; i < 40; i++){
            float yOff = ((i % 5) - 2) * 2f;
            basic.create(null, Team.sharded, 42 * tilesize, 40 * tilesize + yOff, 0f);
            missile.create(null, Team.sharded, 43 * tilesize, 40 * tilesize + yOff, 0f);
            artillery.create(null, Team.sharded, 46 * tilesize, 40 * tilesize + yOff, 0f);
            flak.create(null, Team.sharded, 44 * tilesize, 40 * tilesize + yOff, 0f);
            liquid.create(null, Team.sharded, 47 * tilesize, 40 * tilesize + yOff, 0f);
            // Dummy parallel bullets away from combat to stay well above parallel threshold
            basic.create(null, Team.sharded, 12 * tilesize + (i % 10), 12 * tilesize, 90f);
        }
        // Aim bullets directly at ForceProjector shield
        for(int i = 0; i < 16; i++){
            basic.create(null, Team.sharded, 72 * tilesize, 70 * tilesize, 0f);
        }
        // Fast bullets fired through wall at (30, 72) toward behindWallUnit at (33, 72)
        for(int i = 0; i < 6; i++){
            wallStop.create(null, Team.sharded, 27 * tilesize, 72 * tilesize, 0f);
        }
        // Custom Mover tail bullets
        Mover spinMover = b -> b.vel.rotate(0.5f);
        for(int i = 0; i < 24; i++){
            tailBullet.create(null, Team.sharded, 44 * tilesize, 90 * tilesize, 0f, -1f, 1f, 1f, null, spinMover);
        }

        float maxForceBuildup = 0f;
        for(int tick = 0; tick < 30; tick++){
            stepTick();
            if(fpTile.build instanceof mindustry.world.blocks.defense.ForceProjector.ForceBuild f){
                maxForceBuildup = Math.max(maxForceBuildup, f.buildup);
            }
        }

        float openHpSum = 0f;
        for(Unit u : openEnemies){
            if(u.isAdded()) openHpSum += u.health;
        }
        float tailHp = tailEnemy.isAdded() ? tailEnemy.health : 0f;
        float wallHp = targetWall.isAdded() ? targetWall.health : 0f;
        float behindHp = behindWallUnit.isAdded() ? behindWallUnit.health : 0f;

        return new float[]{
            openHpSum,
            behindHp,
            wallHp,
            maxForceBuildup,
            tailHp,
            singleReignMax,
            behindWallMax
        };
    }

    @Test
    void testTileSpatialIndexParityAndRemoval(){
        reset();
        createBlankMap(120, 120);

        // Mix glowing floors, standard blocks, multi-tile offset blocks, light blocks, and large-clip blocks (> 256px)
        for(int x = 10; x < 100; x += 9){
            for(int y = 10; y < 100; y += 9){
                world.rawTile(x, y).setFloor(Blocks.slag.asFloor());
            }
        }
        world.rawTile(15, 15).setBlock(Blocks.conveyor, Team.sharded, 0);
        world.rawTile(32, 32).setBlock(Blocks.copperWall, Team.sharded);
        world.rawTile(48, 48).setBlock(Blocks.graphitePress, Team.sharded); // 2x2 block with non-zero offset
        world.rawTile(64, 64).setBlock(Blocks.illuminator, Team.sharded);
        Tile forceTile = world.rawTile(40, 72);
        forceTile.setBlock(Blocks.forceProjector, Team.sharded); // large clipSize > 256
        Tile massTile = world.rawTile(82, 36);
        massTile.setBlock(Blocks.massDriver, Team.sharded);

        var blockIdx = new mindustry.graphics.TileSpatialIndex(world.width(), world.height(), mindustry.graphics.TileSpatialIndex.MODE_BLOCK);
        var lightIdx = new mindustry.graphics.TileSpatialIndex(world.width(), world.height(), mindustry.graphics.TileSpatialIndex.MODE_BLOCK_LIGHT);
        var floorIdx = new mindustry.graphics.TileSpatialIndex(world.width(), world.height(), mindustry.graphics.TileSpatialIndex.MODE_FLOOR);

        Seq<Tile> blockTiles = new Seq<>();
        Seq<Tile> lightTiles = new Seq<>();
        Seq<Tile> floorTiles = new Seq<>();

        for(Tile t : world.tiles){
            if(t.isCenter() && t.block() != Blocks.air && t.block().cacheLayer == mindustry.graphics.CacheLayer.normal){
                blockIdx.insert(t);
                blockTiles.add(t);
                if(t.block().emitLight){
                    lightIdx.insert(t);
                    lightTiles.add(t);
                }
            }
            if(!t.block().obstructsLight && t.floor().emitLight && world.getDarkness(t.x, t.y) < 3){
                floorIdx.insert(t);
                floorTiles.add(t);
            }
        }

        // Duplicate insert must be ignored cleanly
        int prevSize = blockIdx.size();
        blockIdx.insert(world.rawTile(15, 15));
        assertEquals(prevSize, blockIdx.size());

        var rand = new arc.math.Rand(99);
        var query = new arc.math.geom.Rect();
        var tmp = new arc.math.geom.Rect();
        IntSet truth = new IntSet();
        IntSet actual = new IntSet();

        for(int q = 0; q < 50; q++){
            float qw = (q % 5 == 0) ? 640f : 60f + rand.random(360f);
            float qh = (q % 5 == 0) ? 640f : 60f + rand.random(360f);
            float qx = -40f + rand.random(world.unitWidth());
            float qy = -40f + rand.random(world.unitHeight());
            query.set(qx, qy, qw, qh);

            assertTileIndexMatches(blockIdx, blockTiles, query, tmp, truth, actual, 0);
            assertTileIndexMatches(lightIdx, lightTiles, query, tmp, truth, actual, 1);
            assertTileIndexMatches(floorIdx, floorTiles, query, tmp, truth, actual, 3);
        }

        // Remove both a chunk-stored tile and a large-overflow tile and confirm O(1) swap-remove parity
        Tile smallTile = world.rawTile(15, 15);
        assertTrue(blockIdx.remove(smallTile));
        assertFalse(blockIdx.remove(smallTile));
        blockTiles.remove(smallTile);
        assertTrue(blockIdx.remove(forceTile));
        blockTiles.remove(forceTile);

        for(int q = 0; q < 20; q++){
            query.set(-20f + rand.random(world.unitWidth()), -20f + rand.random(world.unitHeight()), 240f, 240f);
            assertTileIndexMatches(blockIdx, blockTiles, query, tmp, truth, actual, 0);
        }
    }

    private static void assertTileIndexMatches(
        mindustry.graphics.TileSpatialIndex idx, Seq<Tile> source,
        arc.math.geom.Rect query, arc.math.geom.Rect tmp, IntSet truth, IntSet actual, int mode
    ){
        truth.clear();
        actual.clear();
        for(Tile t : source){
            float clip = mode == 0 ? t.block().clipSize : (mode == 1 ? t.block().lightClipSize : t.floor().lightClipSize);
            float off = (mode == 0 || mode == 1) ? t.block().offset : 0f;
            tmp.setCentered(t.worldx() + off, t.worldy() + off, clip, clip);
            if(tmp.overlaps(query)){
                truth.add(t.array());
            }
        }
        idx.intersect(query, t -> assertTrue(actual.add(t.array()), "TileSpatialIndex returned duplicate tile " + t));
        assertEquals(truth.size, actual.size, "TileSpatialIndex result count mismatch for query " + query + " mode=" + mode);
        truth.each(arr -> assertTrue(actual.contains(arr), "TileSpatialIndex missed tile array index " + arr + " mode=" + mode));
    }

    @Test
    void testEffectOverlapDeduplication(){
        boolean prevEnabled = MultiCoreConfig.enabled;
        int prevMode = MultiCoreConfig.effectDedupMode;
        int prevEffectCount = mindustry.entities.Effect.all.size;
        try{
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.setEffectDedupMode(MultiCoreConfig.DEDUP_BALANCED);
            mindustry.entities.Effect.resetDedup();

            var explosionFx = new mindustry.entities.Effect(20f, 80f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.EXPLOSION);
            var shootFx = new mindustry.entities.Effect(10f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.SHOOT);
            var hitFx1 = new mindustry.entities.Effect(10f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            var hitFx2 = new mindustry.entities.Effect(10f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            var ambientFx = new mindustry.entities.Effect(40f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.AMBIENT);
            var uiFx = new mindustry.entities.Effect(10f, 32f, e -> {})
                .layer(mindustry.graphics.Layer.overlayUI);
            var priorityFx = new mindustry.entities.Effect(10f, 32f, e -> {});

            float cell = 16f;
            float t = 10f;

            // 1. Single-square anti-stacking wait time under BALANCED:
            //    Unprobed default areaCap=4:
            //    explosionFx(20t) -> interval=5t, cooldown=2.5t
            //    shootFx(10t) -> interval=2.5t, cooldown=1.25t
            //    hitFx1(10t) -> interval=2.5t, cooldown=1.25t
            //    ambientFx(40t) -> interval=10t, cooldown=5t
            assertFalse(explosionFx.shouldDeduplicate(80f, 80f, null, t, cell));
            assertTrue(explosionFx.shouldDeduplicate(84f, 84f, null, t + 2.0f, cell));
            assertFalse(explosionFx.shouldDeduplicate(84f, 84f, null, t + 2.5f, cell));

            assertFalse(shootFx.shouldDeduplicate(20f, 20f, null, t, cell));
            assertTrue(shootFx.shouldDeduplicate(23f, 23f, null, t + 1.0f, cell));
            assertFalse(shootFx.shouldDeduplicate(23f, 23f, null, t + 1.25f, cell));

            assertFalse(hitFx1.shouldDeduplicate(20f, 20f, null, t, cell));
            assertTrue(hitFx1.shouldDeduplicate(23f, 23f, null, t + 1.0f, cell));
            assertFalse(hitFx1.shouldDeduplicate(23f, 23f, null, t + 1.25f, cell));
            // Different effect ID and adjacent non-overlapping cell pass independently
            assertFalse(hitFx2.shouldDeduplicate(23f, 23f, null, t + 1.25f, cell));
            assertFalse(hitFx1.shouldDeduplicate(40f, 23f, null, t + 1.25f, cell));

            assertFalse(ambientFx.shouldDeduplicate(20f, 20f, null, t, cell));
            assertTrue(ambientFx.shouldDeduplicate(23f, 23f, null, t + 4.5f, cell));
            assertFalse(ambientFx.shouldDeduplicate(23f, 23f, null, t + 5.0f, cell));

            // 2. Unprobed default area caps, hollow-ring spawnIntervalTicks, visualCellSize & DEDUP_OFF
            assertEquals("BAL", MultiCoreConfig.effectDedupLabel());
            assertEquals(4, hitFx1.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED));
            assertEquals(6, hitFx1.maxAreaInstances(MultiCoreConfig.DEDUP_CONSERVATIVE));
            assertEquals(2, hitFx1.maxAreaInstances(MultiCoreConfig.DEDUP_AGGRESSIVE));
            assertEquals(4, ambientFx.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED));
            assertEquals(4, explosionFx.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED));
            assertEquals(1, Fx.shieldWave.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED));

            assertEquals(2.0f, shootFx.spawnIntervalTicks(MultiCoreConfig.DEDUP_BALANCED) * 0.8f, 1e-4f);
            assertEquals(30f, Fx.shieldWave.spawnIntervalTicks(MultiCoreConfig.DEDUP_BALANCED) * 4f * (30f / Math.max(1f, Fx.shieldWave.lifetime)), 1e-3f);
            assertTrue(ambientFx.spawnIntervalTicks(MultiCoreConfig.DEDUP_CONSERVATIVE)
                < ambientFx.spawnIntervalTicks(MultiCoreConfig.DEDUP_BALANCED));
            assertTrue(ambientFx.spawnIntervalTicks(MultiCoreConfig.DEDUP_BALANCED)
                < ambientFx.spawnIntervalTicks(MultiCoreConfig.DEDUP_AGGRESSIVE));
            assertEquals(30f, mindustry.entities.Effect.visualCellSize(MultiCoreConfig.DEDUP_BALANCED, 30f), 1e-4f);
            assertEquals(mindustry.entities.Effect.DEDUP_MAX_VISUAL_CELL, mindustry.entities.Effect.visualCellSize(MultiCoreConfig.DEDUP_BALANCED, 500f), 1e-4f);
            assertTrue(mindustry.entities.Effect.currentDedupCellSize(MultiCoreConfig.DEDUP_CONSERVATIVE)
                < mindustry.entities.Effect.currentDedupCellSize(MultiCoreConfig.DEDUP_BALANCED));
            assertTrue(mindustry.entities.Effect.currentDedupCellSize(MultiCoreConfig.DEDUP_BALANCED)
                < mindustry.entities.Effect.currentDedupCellSize(MultiCoreConfig.DEDUP_AGGRESSIVE));

            // 3. Auto-tagging via content init() & monotonic safer-ordinal priority
            assertEquals(mindustry.entities.Effect.DedupGroup.NONE, Fx.placeBlock.dedupGroup);
            assertEquals(mindustry.entities.Effect.DedupGroup.NONE, Fx.pointBeam.dedupGroup);
            assertEquals(mindustry.entities.Effect.DedupGroup.NONE, Fx.chainLightning.dedupGroup);
            assertEquals(mindustry.entities.Effect.DedupGroup.SHOOT, Fx.shootSmall.dedupGroup);
            assertEquals(mindustry.entities.Effect.DedupGroup.HIT, Fx.hitBulletSmall.dedupGroup);
            assertEquals(mindustry.entities.Effect.DedupGroup.AMBIENT, Fx.shootSmallSmoke.dedupGroup);
            assertEquals(mindustry.entities.Effect.DedupGroup.AMBIENT, Fx.pulverizeSmall.dedupGroup);
            assertEquals(mindustry.entities.Effect.DedupGroup.AMBIENT, Fx.fireballsmoke.dedupGroup);
            assertEquals(mindustry.entities.Effect.DedupGroup.AMBIENT, Fx.ballfire.dedupGroup);
            assertEquals(mindustry.entities.Effect.DedupGroup.AMBIENT, Fx.missileTrail.dedupGroup);
            // Shared across craftEffect (SHOOT) & updateEffect (AMBIENT) -> keeps safer SHOOT
            assertEquals(mindustry.entities.Effect.DedupGroup.SHOOT, Fx.smeltsmoke.dedupGroup);

            priorityFx.assignDedupGroup(mindustry.entities.Effect.DedupGroup.AMBIENT);
            priorityFx.assignDedupGroup(mindustry.entities.Effect.DedupGroup.SHOOT);
            priorityFx.assignDedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            assertEquals(mindustry.entities.Effect.DedupGroup.SHOOT, priorityFx.dedupGroup);

            var lockedAmbient = new mindustry.entities.Effect(25f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.AMBIENT);
            lockedAmbient.assignDedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            lockedAmbient.assignDedupGroup(mindustry.entities.Effect.DedupGroup.EXPLOSION);
            assertEquals(mindustry.entities.Effect.DedupGroup.AMBIENT, lockedAmbient.dedupGroup);

            // 4. Parent-attached Posc on SHOOT/AMBIENT DOES deduplicate; non-Posc data, followParent=false, overlayUI & NONE never do
            Unit unitParent = UnitTypes.dagger.create(Team.sharded);
            float tParent = t + 20f;
            assertFalse(shootFx.shouldDeduplicate(20f, 20f, unitParent, tParent, cell));
            assertTrue(shootFx.shouldDeduplicate(23f, 23f, unitParent, tParent + 0.5f, cell));
            assertFalse(ambientFx.shouldDeduplicate(20f, 20f, unitParent, tParent, cell));
            assertTrue(ambientFx.shouldDeduplicate(23f, 23f, unitParent, tParent + 2f, cell));

            assertFalse(hitFx1.shouldDeduplicate(20f, 20f, unitParent, tParent, cell));
            assertFalse(hitFx1.shouldDeduplicate(20f, 20f, unitParent, tParent, cell));
            assertFalse(shootFx.shouldDeduplicate(20f, 20f, "custom-payload", tParent, cell));
            assertFalse(shootFx.shouldDeduplicate(20f, 20f, Blocks.duo, tParent, cell));
            shootFx.followParent(false);
            assertFalse(shootFx.shouldDeduplicate(20f, 20f, unitParent, tParent + 0.5f, cell));

            assertFalse(uiFx.shouldDeduplicate(20f, 20f, null, t, cell));
            assertFalse(uiFx.shouldDeduplicate(20f, 20f, null, t, cell));
            mindustry.entities.Effect[] discreteEffects = {
                Fx.placeBlock, Fx.breakBlock, Fx.rotateBlock, Fx.tapBlock, Fx.pointBeam, Fx.chainLightning
            };
            for(var fx : discreteEffects){
                assertFalse(fx.allowDeduplicate);
                assertFalse(fx.shouldDeduplicate(16f, 16f, null, t, 64f));
                assertFalse(fx.shouldDeduplicate(24f, 16f, null, t, 64f));
                assertFalse(fx.shouldDeduplicate(24f, 16f, unitParent, t + 1f, 64f));
            }

            // Snapshot check: 6 dedups occurred above (1 explosion, 2 shoot, 1 hit, 2 ambient)
            mindustry.entities.Effect.beginFrame();
            assertEquals(6, mindustry.entities.Effect.lastFrameDeduped());
            mindustry.entities.Effect.beginFrame();
            assertEquals(0, mindustry.entities.Effect.lastFrameDeduped());

            // 5. DEDUP_OFF and MultiCoreConfig.enabled=false bypass deduplication cleanly
            MultiCoreConfig.setEffectDedupMode(MultiCoreConfig.DEDUP_OFF);
            assertEquals("OFF", MultiCoreConfig.effectDedupLabel());
            assertFalse(hitFx1.shouldDeduplicate(20f, 20f, null, t + 4f, cell));
            assertFalse(hitFx1.shouldDeduplicate(20f, 20f, null, t + 4f, cell));

            MultiCoreConfig.setEffectDedupMode(MultiCoreConfig.DEDUP_BALANCED);
            MultiCoreConfig.enabled = false;
            assertFalse(hitFx1.shouldDeduplicate(20f, 20f, null, t + 4f, cell));
            assertFalse(hitFx1.shouldDeduplicate(20f, 20f, null, t + 4f, cell));
        }finally{
            mindustry.entities.Effect.all.size = prevEffectCount;
            mindustry.entities.Effect.resetDedup();
            MultiCoreConfig.enabled = prevEnabled;
            MultiCoreConfig.setEffectDedupMode(prevMode);
        }
    }

    @Test
    void testEffectDedupFourWayAndDynamicSizing(){
        boolean prevEnabled = MultiCoreConfig.enabled;
        int prevMode = MultiCoreConfig.effectDedupMode;
        int prevEffectCount = mindustry.entities.Effect.all.size;
        try{
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.setEffectDedupMode(MultiCoreConfig.DEDUP_BALANCED);
            mindustry.entities.Effect.resetDedup();
            assertEquals(mindustry.entities.Effect.DEDUP_MIN_SIZE, mindustry.entities.Effect.dedupActiveSize());
            assertEquals("4k", mindustry.entities.Effect.dedupActiveSizeLabel());

            var fx = new mindustry.entities.Effect(40f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.AMBIENT);
            fx.dedupAreaCapBalanced = 3;
            float cell = 16f;

            // Find 5 distinct non-adjacent cellX values that hash to the exact same 4-way bucket (bucket 0)
            int[] cx = new int[5];
            int found = 0;
            int mask = (mindustry.entities.Effect.dedupActiveSize() / mindustry.entities.Effect.DEDUP_WAYS) - 1;
            for(int x = 0; x < 100000 && found < 5; x++){
                if(found > 0 && x - cx[found - 1] <= 2) continue;
                long key = ((long)(fx.id & 0xFFFF) << 40) | ((long)(x & 0xFFFFF) << 20);
                long h = key * 0x9E3779B97F4A7C15L;
                int b = (int)(h ^ (h >>> 32)) & mask;
                if(b == 0) cx[found++] = x;
            }
            assertEquals(5, found, "Expected 5 colliding keys in bucket 0");

            // 1. 4 distinct colliding keys coexist with 0 live evictions
            assertFalse(fx.shouldDeduplicate(cx[0] * cell + 1f, 1f, null, 10f, cell)); // youngest/weakest after decay: t=10
            assertFalse(fx.shouldDeduplicate(cx[1] * cell + 1f, 1f, null, 12f, cell));
            assertFalse(fx.shouldDeduplicate(cx[2] * cell + 1f, 1f, null, 14f, cell));
            assertFalse(fx.shouldDeduplicate(cx[3] * cell + 1f, 1f, null, 16f, cell));
            for(int i = 0; i < 4; i++){
                assertTrue(fx.shouldDeduplicate(cx[i] * cell + 1f, 1f, null, 16.5f, cell));
            }
            mindustry.entities.Effect.beginFrame();
            assertEquals(0, mindustry.entities.Effect.lastFrameLiveEvictions());

            // 2. 5th live key evicts lowest-activity slot (cx[0], spawned at t=10) and preserves the other 3
            assertFalse(fx.shouldDeduplicate(cx[4] * cell + 1f, 1f, null, 16.5f, cell));
            assertTrue(fx.shouldDeduplicate(cx[1] * cell + 1f, 1f, null, 17.5f, cell));
            assertTrue(fx.shouldDeduplicate(cx[2] * cell + 1f, 1f, null, 17.5f, cell));
            assertTrue(fx.shouldDeduplicate(cx[3] * cell + 1f, 1f, null, 17.5f, cell));
            assertTrue(fx.shouldDeduplicate(cx[4] * cell + 1f, 1f, null, 17.5f, cell));

            // 3. Another live eviction in the same frame triggers growth (4k -> 8k) on beginFrame()
            assertFalse(fx.shouldDeduplicate(cx[0] * cell + 1f, 1f, null, 17.5f, cell)); // 2nd eviction
            mindustry.entities.Effect.beginFrame();
            assertEquals(2, mindustry.entities.Effect.lastFrameLiveEvictions());
            assertEquals(8192, mindustry.entities.Effect.dedupActiveSize());
            assertEquals("8k", mindustry.entities.Effect.dedupActiveSizeLabel());

            // 4. Expired slot reuse (< 0.05 active count after t=200f) produces 0 live evictions
            assertFalse(fx.shouldDeduplicate(cx[1] * cell + 1f, 1f, null, 200f, cell));
            mindustry.entities.Effect.beginFrame();
            assertEquals(0, mindustry.entities.Effect.lastFrameLiveEvictions());

            // 5. Calm frames shrink 8k -> 4k after 300 frames
            for(int f = 0; f < 300; f++){
                mindustry.entities.Effect.beginFrame();
            }
            assertEquals(4096, mindustry.entities.Effect.dedupActiveSize());

            // 6. Verify growth caps at 32k and resetDedup() restores 4k
            for(int step = 0; step < 5; step++){
                int curMask = (mindustry.entities.Effect.dedupActiveSize() / mindustry.entities.Effect.DEDUP_WAYS) - 1;
                int[] stepCx = new int[6];
                int stepFound = 0;
                for(int x = 0; x < 400000 && stepFound < 6; x++){
                    if(stepFound > 0 && x - stepCx[stepFound - 1] <= 2) continue;
                    long key = ((long)(fx.id & 0xFFFF) << 40) | ((long)(x & 0xFFFFF) << 20);
                    long h = key * 0x9E3779B97F4A7C15L;
                    int b = (int)(h ^ (h >>> 32)) & curMask;
                    if(b == 0) stepCx[stepFound++] = x;
                }
                float baseT = 500f + step * 250f;
                for(int i = 0; i < 6; i++){
                    fx.shouldDeduplicate(stepCx[i] * cell + 1f, 1f, null, baseT, cell);
                }
                mindustry.entities.Effect.beginFrame();
            }
            assertEquals(mindustry.entities.Effect.DEDUP_MAX_SIZE, mindustry.entities.Effect.dedupActiveSize());
            assertEquals("32k", mindustry.entities.Effect.dedupActiveSizeLabel());
            mindustry.entities.Effect.resetDedup();
            assertEquals(4096, mindustry.entities.Effect.dedupActiveSize());

            // 7. debugName & formatTopEffects ranking/tags
            assertEquals("smeltsmoke", mindustry.entities.Effect.debugName(Fx.smeltsmoke));
            int[] counts = new int[mindustry.entities.Effect.all.size];
            int[] dataCounts = new int[mindustry.entities.Effect.all.size];
            counts[Fx.smeltsmoke.id] = 400;
            counts[Fx.shootSmall.id] = 150;
            counts[Fx.hitBulletSmall.id] = 300;
            dataCounts[Fx.hitBulletSmall.id] = 200;
            counts[Fx.placeBlock.id] = 50;
            int smeltCap = Fx.smeltsmoke.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED);
            int hitCap = Fx.hitBulletSmall.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED);
            int shootCap = Fx.shootSmall.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED);
            String top = mindustry.entities.Effect.formatTopEffects(counts, dataCounts, 3);
            assertTrue(top.startsWith("smeltsmoke (" + Math.round(Fx.smeltsmoke.lifetime) + "t) 400 [SHOOT max" + smeltCap + "/"));
            assertTrue(top.contains("hitBulletSmall (" + Math.round(Fx.hitBulletSmall.lifetime) + "t) 300 [HIT max" + hitCap + "/"));
            assertTrue(top.contains("+data"));
            assertTrue(top.contains("shootSmall (" + Math.round(Fx.shootSmall.lifetime) + "t) 150 [SHOOT max" + shootCap + "/" + Math.max(1, Math.round(Fx.shootSmall.spawnIntervalTicks(MultiCoreConfig.DEDUP_BALANCED))) + "t"));
            assertFalse(top.contains("placeBlock"));
            assertEquals("-", mindustry.entities.Effect.formatTopEffects(new int[4], null, 3));

            String topWithNone = mindustry.entities.Effect.formatTopEffects(counts, dataCounts, 4);
            assertTrue(topWithNone.contains("placeBlock (" + Math.round(Fx.placeBlock.lifetime) + "t) 50 [NONE]"));

            String[] lines = new String[3];
            mindustry.entities.Effect.formatTopEffectLines(counts, dataCounts, lines);
            assertTrue(lines[0].startsWith("smeltsmoke (" + Math.round(Fx.smeltsmoke.lifetime) + "t) 400 [SHOOT max" + smeltCap + "/"));
            assertTrue(lines[1].startsWith("hitBulletSmall (" + Math.round(Fx.hitBulletSmall.lifetime) + "t) 300 [HIT max" + hitCap + "/"));
            assertTrue(lines[1].contains("+data"));
            assertTrue(lines[2].startsWith("shootSmall (" + Math.round(Fx.shootSmall.lifetime) + "t) 150 [SHOOT max" + shootCap + "/"));

            int[] singleCount = new int[mindustry.entities.Effect.all.size];
            singleCount[Fx.smeltsmoke.id] = 42;
            mindustry.entities.Effect.formatTopEffectLines(singleCount, null, lines);
            assertTrue(lines[0].startsWith("smeltsmoke (" + Math.round(Fx.smeltsmoke.lifetime) + "t) 42 [SHOOT max" + smeltCap + "/"));
            assertEquals("-", lines[1]);
            assertEquals("-", lines[2]);
        }finally{
            mindustry.entities.Effect.all.size = prevEffectCount;
            mindustry.entities.Effect.resetDedup();
            MultiCoreConfig.enabled = prevEnabled;
            MultiCoreConfig.setEffectDedupMode(prevMode);
        }
    }

    @Test
    void testEffectSizeProbingAndSizeAwareDedup(){
        boolean prevEnabled = MultiCoreConfig.enabled;
        int prevMode = MultiCoreConfig.effectDedupMode;
        int prevEffectCount = mindustry.entities.Effect.all.size;
        try{
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.setEffectDedupMode(MultiCoreConfig.DEDUP_BALANCED);
            mindustry.entities.Effect.resetDedup();

            // 1. Headless probeAll(true) + environment restoration + init-once + force reset
            var prevBatch = arc.Core.batch;
            var prevAtlas = arc.Core.atlas;
            float prevScl = arc.graphics.g2d.Draw.scl;
            int[] initCalls = {0};
            var initOnceFx = new mindustry.entities.Effect(20f, 32f, e -> arc.graphics.g2d.Fill.circle(e.x, e.y, 6f)){
                @Override
                public void init(){
                    initCalls[0]++;
                }
            };
            initOnceFx.dedupGroup(mindustry.entities.Effect.DedupGroup.AMBIENT);

            mindustry.entities.EffectSizeProber.probeAll(true);
            assertFalse(mindustry.entities.EffectSizeProber.isProbing());
            assertSame(prevBatch, arc.Core.batch);
            assertSame(prevAtlas, arc.Core.atlas);
            assertEquals(prevScl, arc.graphics.g2d.Draw.scl, 1e-5f);
            assertEquals(1, initCalls[0]);

            // Force re-probe resets fields cleanly and does not re-run init()
            initOnceFx.visualRadius = 999f;
            mindustry.entities.EffectSizeProber.probeAll(true);
            assertEquals(1, initCalls[0]);
            assertTrue(initOnceFx.visualRadius < 50f, "Expected force re-probe to reset stale radius");

            // 2. Representative vanilla & synthetic classifications + radius accuracy
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, Fx.fireballsmoke.dedupSizeKind);
            assertFalse(Fx.fireballsmoke.hollowRing);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, Fx.ballfire.dedupSizeKind);
            assertFalse(Fx.ballfire.hollowRing);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, Fx.smokeCloud.dedupSizeKind);
            assertFalse(Fx.smokeCloud.hollowRing);
            assertTrue(Fx.smokeCloud.visualRadius > 15f);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, Fx.massiveExplosion.dedupSizeKind);
            assertFalse(Fx.massiveExplosion.hollowRing);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, Fx.hitBulletSmall.dedupSizeKind);
            assertFalse(Fx.hitBulletSmall.hollowRing);

            assertEquals(mindustry.entities.Effect.DedupSizeKind.DYNAMIC_SIZE, Fx.missileTrail.dedupSizeKind);
            assertFalse(Fx.missileTrail.hollowRing);
            assertEquals(1.0f, Fx.missileTrail.visualRadiusScale, 0.25f);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DYNAMIC_SIZE, Fx.artilleryTrail.dedupSizeKind);
            assertFalse(Fx.artilleryTrail.hollowRing);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DYNAMIC_SIZE, Fx.bubble.dedupSizeKind);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DYNAMIC_SIZE, Fx.dynamicExplosion.dedupSizeKind);
            assertFalse(Fx.dynamicExplosion.hollowRing);

            // Hollow rings
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, Fx.shieldWave.dedupSizeKind);
            assertTrue(Fx.shieldWave.hollowRing);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, Fx.healWave.dedupSizeKind);
            assertTrue(Fx.healWave.hollowRing);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, Fx.absorb.dedupSizeKind);
            assertTrue(Fx.absorb.hollowRing);

            assertEquals(mindustry.entities.Effect.DedupSizeKind.DYNAMIC_SIZE, Fx.dynamicWave.dedupSizeKind);
            assertTrue(Fx.dynamicWave.hollowRing);
            assertEquals(4f, Fx.dynamicWave.visualRadiusBase, 1.5f);
            assertEquals(1f, Fx.dynamicWave.visualRadiusScale, 0.2f);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DYNAMIC_SIZE, Fx.healWaveDynamic.dedupSizeKind);
            assertTrue(Fx.healWaveDynamic.hollowRing);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DYNAMIC_SIZE, Fx.spawnShockwave.dedupSizeKind);
            assertTrue(Fx.spawnShockwave.hollowRing);
            assertEquals(50f, Fx.spawnShockwave.visualRadiusBase, 5f);
            assertEquals(1f, Fx.spawnShockwave.visualRadiusScale, 0.25f);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DYNAMIC_SIZE, Fx.ripple.dedupSizeKind);
            assertTrue(Fx.ripple.hollowRing);
            assertEquals(6f, Fx.ripple.visualRadiusScale, 1.2f);

            var customWave = new mindustry.entities.effect.WaveEffect(){{
                sizeFrom = 0f;
                sizeTo = 40f;
                strokeFrom = 2f;
                strokeTo = 0f;
            }};
            customWave.dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            mindustry.entities.EffectSizeProber.probe(customWave);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, customWave.dedupSizeKind);
            assertTrue(customWave.hollowRing);

            // Directional
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DIRECTIONAL, Fx.shootSmall.dedupSizeKind);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DIRECTIONAL, Fx.shootBigSmoke.dedupSizeKind);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DIRECTIONAL, Fx.casing1.dedupSizeKind);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DIRECTIONAL, Fx.railTrail.dedupSizeKind);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DIRECTIONAL, Fx.lancerLaserShoot.dedupSizeKind);

            var narrowParticle = new mindustry.entities.effect.ParticleEffect(){{
                cone = 30f;
                length = 25f;
                particles = 4;
            }};
            mindustry.entities.EffectSizeProber.probe(narrowParticle);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DIRECTIONAL, narrowParticle.dedupSizeKind);

            var elongatedParticle = new mindustry.entities.effect.ParticleEffect(){{
                cone = 180f;
                length = 0f;
                widthFrom = 2f;
                heightFrom = 8f;
                spin = 0f;
            }};
            mindustry.entities.EffectSizeProber.probe(elongatedParticle);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DIRECTIONAL, elongatedParticle.dedupSizeKind);

            // Fallback
            assertEquals(mindustry.entities.Effect.DedupSizeKind.FALLBACK, Fx.pointBeam.dedupSizeKind);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.FALLBACK, Fx.chainLightning.dedupSizeKind);
            var noiseFx = new mindustry.entities.effect.NoiseEffect();
            mindustry.entities.EffectSizeProber.probe(noiseFx);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.FALLBACK, noiseFx.dedupSizeKind);

            // Synthetic solid Fill.poly / Fill.square must NOT be flagged as hollow rings
            var solidPoly = new mindustry.entities.Effect(25f, 40f, e -> arc.graphics.g2d.Fill.poly(e.x, e.y, 6, 12f))
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            var solidSquare = new mindustry.entities.Effect(25f, 40f, e -> arc.graphics.g2d.Fill.square(e.x, e.y, 12f, 0f))
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            var dynSolidPoly = new mindustry.entities.Effect(25f, 80f, e -> arc.graphics.g2d.Fill.poly(e.x, e.y, 6, e.rotation))
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            mindustry.entities.EffectSizeProber.probe(solidPoly);
            mindustry.entities.EffectSizeProber.probe(solidSquare);
            mindustry.entities.EffectSizeProber.probe(dynSolidPoly);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, solidPoly.dedupSizeKind);
            assertFalse(solidPoly.hollowRing);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, solidSquare.dedupSizeKind);
            assertFalse(solidSquare.hollowRing);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.DYNAMIC_SIZE, dynSolidPoly.dedupSizeKind);
            assertFalse(dynSolidPoly.hollowRing);

            // Edge-case lambdas: early flash, zero-size draw, seed-randomized lifetime, zero-lifetime, throwing lambda
            var earlyFlash = new mindustry.entities.Effect(100f, 40f, e -> e.scaled(5f, s -> arc.graphics.g2d.Fill.circle(e.x, e.y, 14f)))
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            var zeroDraw = new mindustry.entities.Effect(20f, 32f, e -> arc.graphics.g2d.Fill.circle(e.x, e.y, 0f))
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            var seedLife = new mindustry.entities.Effect(20f, 40f, e -> {
                e.lifetime = 10f + (e.id % 5) * 4f;
                arc.graphics.g2d.Fill.circle(e.x, e.y, 9f * e.fin());
            }).dedupGroup(mindustry.entities.Effect.DedupGroup.AMBIENT);
            var zeroLife = new mindustry.entities.Effect(0f, 32f, e -> arc.graphics.g2d.Fill.circle(e.x, e.y, 8f))
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            var throwingFx = new mindustry.entities.Effect(20f, 32f, e -> {
                arc.graphics.g2d.Draw.scl = 99f;
                throw new NullPointerException("simulated null data");
            }).dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);

            mindustry.entities.EffectSizeProber.probe(earlyFlash);
            mindustry.entities.EffectSizeProber.probe(zeroDraw);
            mindustry.entities.EffectSizeProber.probe(seedLife);
            mindustry.entities.EffectSizeProber.probe(zeroLife);
            mindustry.entities.EffectSizeProber.probe(throwingFx);

            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, earlyFlash.dedupSizeKind);
            assertTrue(earlyFlash.visualRadius >= 12f);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.FALLBACK, zeroDraw.dedupSizeKind);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, seedLife.dedupSizeKind);
            assertTrue(seedLife.visualRadius >= 7f);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, zeroLife.dedupSizeKind);
            assertEquals(mindustry.entities.Effect.DedupSizeKind.FALLBACK, throwingFx.dedupSizeKind);
            assertEquals(prevScl, arc.graphics.g2d.Draw.scl, 1e-5f);

            // 3. Runtime dedup behavior
            mindustry.entities.Effect.resetDedup();
            float screenCell = 8f;
            float t = 50f;

            // Big solid ROUND_FIXED (smokeCloud) widens cell beyond screenCell and shares Black square across Red border
            float smokeCell = Fx.smokeCloud.resolveDedupCellSize(MultiCoreConfig.DEDUP_BALANCED, 0f, screenCell);
            assertTrue(smokeCell > screenCell + 2f, "Expected smokeCloud cell > screenCell + 2, got " + smokeCell);
            float smokeVertex = arc.math.Mathf.floor(100f / smokeCell) * smokeCell;
            float smokeHalfSpan = Math.min(0.45f * smokeCell, 0.5f * (screenCell + 2f));
            assertFalse(Fx.smokeCloud.shouldDeduplicate(smokeVertex - smokeHalfSpan, smokeVertex, 0f, null, t, screenCell));
            assertTrue(Fx.smokeCloud.shouldDeduplicate(smokeVertex + smokeHalfSpan, smokeVertex, 0f, null, t + 1f, screenCell));

            // Solid DYNAMIC_SIZE (missileTrail): different sizes never dedup, same size dedups over scaled cell
            assertFalse(Fx.missileTrail.shouldDeduplicate(200f, 200f, 2f, null, t, screenCell));
            assertFalse(Fx.missileTrail.shouldDeduplicate(200f, 200f, 10f, null, t + 0.5f, screenCell));
            assertTrue(Fx.missileTrail.shouldDeduplicate(201f, 201f, 2f, null, t + 0.5f, screenCell));

            // Hollow rings (shieldWave, dynamicWave): cellSize = 1f, dynamicWave separates by size
            assertEquals(1f, Fx.shieldWave.resolveDedupCellSize(MultiCoreConfig.DEDUP_BALANCED, 0f, screenCell), 1e-4f);
            assertFalse(Fx.shieldWave.shouldDeduplicate(100f, 100f, 0f, null, t, screenCell));
            assertTrue(Fx.shieldWave.shouldDeduplicate(100.4f, 100.4f, 0f, null, t + 0.5f, screenCell));
            assertFalse(Fx.shieldWave.shouldDeduplicate(102f, 100f, 0f, null, t + 0.5f, screenCell));

            assertFalse(Fx.dynamicWave.shouldDeduplicate(300f, 300f, 15f, null, t, screenCell));
            assertFalse(Fx.dynamicWave.shouldDeduplicate(300f, 300f, 60f, null, t + 0.5f, screenCell));
            assertTrue(Fx.dynamicWave.shouldDeduplicate(300.3f, 300.3f, 15f, null, t + 0.5f, screenCell));

            // DIRECTIONAL (shootSmall): tight screenCell, separates angles, 360-deg wraparound, NaN/Inf safe
            assertFalse(Fx.shootSmall.shouldDeduplicate(400f, 400f, 0f, null, t, screenCell));
            assertFalse(Fx.shootSmall.shouldDeduplicate(400f, 400f, 5f, null, t + 0.2f, screenCell));
            assertFalse(Fx.shootSmall.shouldDeduplicate(400f, 400f, 90f, null, t + 0.2f, screenCell));
            assertFalse(Fx.shootSmall.shouldDeduplicate(400f, 400f, 45f, null, t, screenCell));
            assertTrue(Fx.shootSmall.shouldDeduplicate(401f, 401f, 46f, null, t + 0.2f, screenCell));
            assertFalse(Fx.shootSmall.shouldDeduplicate(410f, 410f, -10f, null, t, screenCell));
            assertTrue(Fx.shootSmall.shouldDeduplicate(410f, 410f, 350f, null, t + 0.2f, screenCell));
            assertFalse(Fx.shootSmall.shouldDeduplicate(420f, 420f, Float.NaN, null, t, screenCell));
            assertTrue(Fx.shootSmall.shouldDeduplicate(420f, 420f, Float.POSITIVE_INFINITY, null, t + 0.2f, screenCell));

            // 4. F3 probe tags in formatTopEffects / formatTopEffectLines
            int[] counts = new int[mindustry.entities.Effect.all.size];
            counts[Fx.smokeCloud.id] = 500;
            counts[Fx.missileTrail.id] = 400;
            counts[Fx.shieldWave.id] = 300;
            counts[Fx.dynamicWave.id] = 200;
            counts[Fx.shootSmall.id] = 100;
            String[] lines = new String[5];
            mindustry.entities.Effect.formatTopEffectLines(counts, null, lines);
            assertTrue(lines[0].contains(" r" + Math.round(Fx.smokeCloud.visualRadius) + "]"));
            assertTrue(lines[1].contains(" dyn]"));
            assertTrue(lines[2].contains(" ring]"));
            assertTrue(lines[3].contains(" dyn-ring]"));
            assertTrue(lines[4].contains(" dir]"));
        }finally{
            mindustry.entities.Effect.all.size = prevEffectCount;
            mindustry.entities.Effect.resetDedup();
            MultiCoreConfig.enabled = prevEnabled;
            MultiCoreConfig.setEffectDedupMode(prevMode);
        }
    }

    @Test
    void testStaggeredDualGridFadingCounterDedup(){
        boolean prevEnabled = MultiCoreConfig.enabled;
        int prevMode = MultiCoreConfig.effectDedupMode;
        int prevEffectCount = mindustry.entities.Effect.all.size;
        try{
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.setEffectDedupMode(MultiCoreConfig.DEDUP_BALANCED);
            mindustry.entities.Effect.resetDedup();
            if(Fx.shieldWave.dedupSizeKind == mindustry.entities.Effect.DedupSizeKind.UNPROBED){
                mindustry.entities.EffectSizeProber.probe(Fx.shieldWave);
            }

            var fx = new mindustry.entities.Effect(30f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.AMBIENT); // BAL: areaCap=3, interval=10t, cooldown=5t
            fx.dedupAreaCapBalanced = 3;
            float cell = 16f;

            // 1. Cross-region seam sharing: 0.2 units apart across border x=16 hit same cell (1, 1)
            assertFalse(fx.shouldDeduplicate(15.9f, 8.0f, 0f, null, 10f, cell));
            assertTrue(fx.shouldDeduplicate(16.1f, 8.0f, 0f, null, 11f, cell));

            // 2. 4-cell neighborhood cap inside region (10, 10) = [160, 176) x [160, 176): 3 pass, 4th rejects
            assertFalse(fx.shouldDeduplicate(162f, 162f, 0f, null, 50f, cell)); // cell (10, 10)
            assertFalse(fx.shouldDeduplicate(174f, 162f, 0f, null, 50f, cell)); // cell (11, 10)
            assertFalse(fx.shouldDeduplicate(162f, 174f, 0f, null, 50f, cell)); // cell (10, 11)
            assertTrue(fx.shouldDeduplicate(174f, 174f, 0f, null, 50f, cell));  // cell (11, 11) blocked by 3 neighbor instances

            // 3. Smooth exponential decay + same-cell cooldown + expiration (< 0.05 active count, 0 live evictions)
            assertTrue(fx.shouldDeduplicate(174f, 174f, 0f, null, 59.5f, cell));
            assertFalse(fx.shouldDeduplicate(174f, 174f, 0f, null, 60.0f, cell));

            assertFalse(fx.shouldDeduplicate(482f, 482f, 0f, null, 50f, cell));
            assertTrue(fx.shouldDeduplicate(482f, 482f, 0f, null, 54.5f, cell));
            assertFalse(fx.shouldDeduplicate(482f, 482f, 0f, null, 55.0f, cell));

            int mask = (mindustry.entities.Effect.dedupActiveSize() / mindustry.entities.Effect.DEDUP_WAYS) - 1;
            int[] expCx = new int[5];
            int expFound = 0;
            for(int x = 100; x < 100000 && expFound < 5; x++){
                if(expFound > 0 && x - expCx[expFound - 1] <= 2) continue;
                long key = ((long)(fx.id & 0xFFFF) << 40) | ((long)(x & 0xFFFFF) << 20);
                long h = key * 0x9E3779B97F4A7C15L;
                int b = (int)(h ^ (h >>> 32)) & mask;
                if(b == 0) expCx[expFound++] = x;
            }
            assertEquals(5, expFound);
            for(int i = 0; i < 4; i++){
                assertFalse(fx.shouldDeduplicate(expCx[i] * cell + 1f, 1f, 0f, null, 100f, cell));
            }
            mindustry.entities.Effect.beginFrame();
            assertEquals(0, mindustry.entities.Effect.lastFrameLiveEvictions());
            // After 100 ticks (decayTau ~= 24.663f -> exp(-100/24.663) < 0.05), 5th key reuses expired slot cleanly
            assertFalse(fx.shouldDeduplicate(expCx[4] * cell + 1f, 1f, 0f, null, 200f, cell));
            mindustry.entities.Effect.beginFrame();
            assertEquals(0, mindustry.entities.Effect.lastFrameLiveEvictions());

            // 4. Late-game Time.time float precision (tick = 1_000_000f)
            float lateTick = 1_000_000f;
            assertFalse(fx.shouldDeduplicate(802f, 802f, 0f, null, lateTick, cell));
            assertTrue(fx.shouldDeduplicate(802f, 802f, 0f, null, lateTick, cell));
            assertFalse(fx.shouldDeduplicate(814f, 802f, 0f, null, lateTick, cell));
            assertFalse(fx.shouldDeduplicate(802f, 814f, 0f, null, lateTick, cell));
            assertTrue(fx.shouldDeduplicate(814f, 814f, 0f, null, lateTick, cell));
            assertFalse(fx.shouldDeduplicate(814f, 814f, 0f, null, lateTick + 10f, cell));

            // 5. Hollow-ring single-instance pulse window across all 4 tiny 1-unit cells
            float ringInterval = Fx.shieldWave.spawnIntervalTicks(MultiCoreConfig.DEDUP_BALANCED);
            assertFalse(Fx.shieldWave.shouldDeduplicate(100.4f, 100.4f, 0f, null, 50f, 8f));
            assertTrue(Fx.shieldWave.shouldDeduplicate(100.6f, 100.6f, 0f, null, 50.5f, 8f));
            assertFalse(Fx.shieldWave.shouldDeduplicate(102.0f, 100.4f, 0f, null, 50.5f, 8f));
            assertFalse(Fx.shieldWave.shouldDeduplicate(100.6f, 100.6f, 0f, null, 50f + ringInterval, 8f));

            // 6. Non-finite coordinates/tick guard
            assertFalse(fx.shouldDeduplicate(Float.NaN, 10f, 0f, null, 50f, cell));
            assertFalse(fx.shouldDeduplicate(10f, Float.POSITIVE_INFINITY, 0f, null, 50f, cell));
            assertFalse(fx.shouldDeduplicate(10f, 10f, 0f, null, Float.NaN, cell));
        }finally{
            mindustry.entities.Effect.all.size = prevEffectCount;
            mindustry.entities.Effect.resetDedup();
            MultiCoreConfig.enabled = prevEnabled;
            MultiCoreConfig.setEffectDedupMode(prevMode);
        }
    }

    @Test
    void testEffectViewabilityDuplicationProber(){
        boolean prevEnabled = MultiCoreConfig.enabled;
        int prevMode = MultiCoreConfig.effectDedupMode;
        int prevEffectCount = mindustry.entities.Effect.all.size;
        try{
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.setEffectDedupMode(MultiCoreConfig.DEDUP_BALANCED);
            mindustry.entities.Effect.resetDedup();

            // 1. Opaque solid disk vs sparse thin sparks vs translucent disk vs additive glow
            var opaqueDisk = new mindustry.entities.Effect(30f, 40f, e -> {
                arc.graphics.g2d.Draw.color(arc.graphics.Color.white);
                arc.graphics.g2d.Fill.circle(e.x, e.y, 20f);
            }).dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);

            var sparseSparks = new mindustry.entities.Effect(30f, 40f, e -> {
                arc.graphics.g2d.Draw.color(arc.graphics.Color.white);
                arc.graphics.g2d.Lines.stroke(1f);
                arc.math.Angles.randLenVectors(e.id, 2, 20f, (x, y) ->
                    arc.graphics.g2d.Lines.lineAngle(e.x + x * 0.3f, e.y + y * 0.3f, arc.math.Angles.angle(x, y), 4f));
            }).dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);

            var translucentDisk = new mindustry.entities.Effect(30f, 40f, e -> {
                arc.graphics.g2d.Draw.color(arc.graphics.Color.white);
                arc.graphics.g2d.Draw.alpha(0.3f);
                arc.graphics.g2d.Fill.circle(e.x, e.y, 20f);
            }).dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);

            var additiveGlow = new mindustry.entities.Effect(30f, 40f, e -> {
                arc.graphics.g2d.Draw.blend(arc.graphics.Blending.additive);
                arc.graphics.g2d.Draw.color(arc.graphics.Color.white);
                arc.graphics.g2d.Draw.alpha(0.8f);
                arc.graphics.g2d.Fill.circle(e.x, e.y, 20f);
                arc.graphics.g2d.Draw.blend();
            }).dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);

            var heavyBurst = new mindustry.entities.Effect(30f, 80f, e -> {
                arc.graphics.g2d.Draw.color(arc.graphics.Color.white);
                arc.graphics.g2d.Lines.stroke(1f);
                arc.math.Angles.randLenVectors(e.id, 80, 60f, (x, y) ->
                    arc.graphics.g2d.Lines.lineAngle(e.x + x, e.y + y, arc.math.Angles.angle(x, y), 2f));
            }).dedupGroup(mindustry.entities.Effect.DedupGroup.EXPLOSION);

            mindustry.entities.EffectSizeProber.probe(opaqueDisk);
            mindustry.entities.EffectSizeProber.probe(sparseSparks);
            mindustry.entities.EffectSizeProber.probe(translucentDisk);
            mindustry.entities.EffectSizeProber.probe(additiveGlow);
            mindustry.entities.EffectSizeProber.probe(heavyBurst);

            assertTrue(opaqueDisk.dedupAreaCapBalanced >= 1 && opaqueDisk.dedupAreaCapBalanced <= 3,
                "Expected opaqueDisk area bal <= 3, got " + opaqueDisk.dedupAreaCapBalanced);
            assertTrue(opaqueDisk.dedupPointCapBalanced == 1,
                "Expected opaqueDisk point bal == 1, got " + opaqueDisk.dedupPointCapBalanced);
            assertTrue(opaqueDisk.dedupSingleCoverage > 0.2f);
            assertTrue(sparseSparks.dedupAreaCapBalanced >= 7 && sparseSparks.dedupPointCapBalanced >= 7,
                "Expected sparseSparks area/point >= 7, got a=" + sparseSparks.dedupAreaCapBalanced + " p=" + sparseSparks.dedupPointCapBalanced);
            assertTrue(translucentDisk.dedupAreaCapBalanced > opaqueDisk.dedupAreaCapBalanced,
                "Expected translucentDisk area (" + translucentDisk.dedupAreaCapBalanced + ") > opaqueDisk area (" + opaqueDisk.dedupAreaCapBalanced + ")");
            assertTrue(translucentDisk.dedupPointCapBalanced > opaqueDisk.dedupPointCapBalanced,
                "Expected translucentDisk point (" + translucentDisk.dedupPointCapBalanced + ") > opaqueDisk point (" + opaqueDisk.dedupPointCapBalanced + ")");
            assertTrue(additiveGlow.dedupAreaCapBalanced < 12 && additiveGlow.dedupPointCapBalanced <= 2,
                "Expected additiveGlow to saturate (area < 12, pt <= 2), got a=" + additiveGlow.dedupAreaCapBalanced + " p=" + additiveGlow.dedupPointCapBalanced);
            assertTrue(heavyBurst.dedupAreaCapBalanced >= 6,
                "Expected heavyBurst NOT clamped by removed quad guardrail (bal >= 6), got " + heavyBurst.dedupAreaCapBalanced);

            // 1b. Deterministic muzzle flash: high area limit AND tight point-source limit + Option 1B runtime behavior
            var fixedTriFlash = new mindustry.entities.Effect(20f, 32f, e -> {
                arc.graphics.g2d.Draw.color(arc.graphics.Color.white);
                mindustry.graphics.Drawf.tri(e.x, e.y, 4f, 15f, e.rotation);
            }).dedupGroup(mindustry.entities.Effect.DedupGroup.SHOOT);
            mindustry.entities.EffectSizeProber.probe(fixedTriFlash);
            assertTrue(fixedTriFlash.dedupAreaCapBalanced >= 6,
                "Expected fixedTriFlash area bal >= 6, got " + fixedTriFlash.dedupAreaCapBalanced);
            assertTrue(fixedTriFlash.dedupPointCapBalanced <= 3,
                "Expected fixedTriFlash point bal <= 3, got " + fixedTriFlash.dedupPointCapBalanced);

            var opt1bFx = new mindustry.entities.Effect(20f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.SHOOT);
            opt1bFx.dedupAreaCapBalanced = 10;
            opt1bFx.dedupPointCapBalanced = 2; // same-spot cooldown = 20 / 2 = 10t
            float optCell = 16f;
            assertEquals(10f, opt1bFx.sameCellCooldownTicks(MultiCoreConfig.DEDUP_BALANCED), 1e-4f);
            // Same spot: 2nd spawn after 5t (< 10t) is deduped, after 10t passes
            assertFalse(opt1bFx.shouldDeduplicate(202f, 202f, 0f, null, 100f, optCell));
            assertTrue(opt1bFx.shouldDeduplicate(202f, 202f, 0f, null, 105f, optCell));
            assertFalse(opt1bFx.shouldDeduplicate(202f, 202f, 0f, null, 110f, optCell));
            // 4 distinct spots inside one 2x2 neighborhood: all 4 pass under area cap 10!
            assertFalse(opt1bFx.shouldDeduplicate(322f, 322f, 0f, null, 200f, optCell));
            assertFalse(opt1bFx.shouldDeduplicate(334f, 322f, 0f, null, 200f, optCell));
            assertFalse(opt1bFx.shouldDeduplicate(322f, 334f, 0f, null, 200f, optCell));
            assertFalse(opt1bFx.shouldDeduplicate(334f, 334f, 0f, null, 200f, optCell));

            // 2. ParticleEffect, ExplosionEffect, TriangleEffect run Stage 2; WaveEffect stays hollowRing=1
            var customParticle = new mindustry.entities.effect.ParticleEffect(){{
                particles = 4;
                length = 20f;
                sizeFrom = 2f;
                sizeTo = 0f;
            }};
            var customExplosion = new mindustry.entities.effect.ExplosionEffect(){{
                waveRad = 24f;
                smokeSize = 4f;
                sparks = 6;
            }};
            var customTriangle = new mindustry.entities.effect.TriangleEffect(){{
                widthFrom = 6f;
                heightFrom = 10f;
            }};
            var customWave = new mindustry.entities.effect.WaveEffect(){{
                sizeFrom = 0f;
                sizeTo = 30f;
                strokeFrom = 2f;
                strokeTo = 0f;
            }};
            mindustry.entities.EffectSizeProber.probe(customParticle);
            mindustry.entities.EffectSizeProber.probe(customExplosion);
            mindustry.entities.EffectSizeProber.probe(customTriangle);
            mindustry.entities.EffectSizeProber.probe(customWave);

            assertTrue(customParticle.dedupAreaCapBalanced > 0 && customParticle.dedupPointCapBalanced > 0);
            assertTrue(customExplosion.dedupAreaCapBalanced > 0 && customExplosion.dedupPointCapBalanced > 0);
            assertTrue(customTriangle.dedupAreaCapBalanced > 0 && customTriangle.dedupPointCapBalanced > 0);
            assertTrue(customWave.hollowRing);
            assertEquals(1, customWave.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED));

            // 3. No groupFactor: identical visualRadius in AMBIENT vs EXPLOSION gives identical cellSize == r
            var ambientCircle = new mindustry.entities.Effect(25f, 60f, e -> arc.graphics.g2d.Fill.circle(e.x, e.y, 30f))
                .dedupGroup(mindustry.entities.Effect.DedupGroup.AMBIENT);
            var explosionCircle = new mindustry.entities.Effect(25f, 60f, e -> arc.graphics.g2d.Fill.circle(e.x, e.y, 30f))
                .dedupGroup(mindustry.entities.Effect.DedupGroup.EXPLOSION);
            mindustry.entities.EffectSizeProber.probe(ambientCircle);
            mindustry.entities.EffectSizeProber.probe(explosionCircle);
            assertEquals(30f, ambientCircle.resolveDedupCellSize(MultiCoreConfig.DEDUP_BALANCED, 0f, 8f), 1.5f);
            assertEquals(ambientCircle.resolveDedupCellSize(MultiCoreConfig.DEDUP_BALANCED, 0f, 8f),
                explosionCircle.resolveDedupCellSize(MultiCoreConfig.DEDUP_BALANCED, 0f, 8f), 1e-4f);

            // 4. Full vanilla probeAll(true) invariants & relative ordering
            mindustry.entities.EffectSizeProber.probeAll(true);
            for(int i = 0; i < mindustry.entities.Effect.all.size; i++){
                var e = mindustry.entities.Effect.all.get(i);
                if(e != null && e.dedupAreaCapBalanced > 0){
                    assertTrue(e.dedupAreaCapAggressive >= 1 && e.dedupAreaCapAggressive <= e.dedupAreaCapBalanced);
                    assertTrue(e.dedupAreaCapBalanced <= e.dedupAreaCapConservative && e.dedupAreaCapConservative <= 12);
                    assertTrue(e.dedupPointCapAggressive >= 1 && e.dedupPointCapAggressive <= e.dedupPointCapBalanced);
                    assertTrue(e.dedupPointCapBalanced <= e.dedupPointCapConservative && e.dedupPointCapConservative <= e.dedupAreaCapConservative);
                    assertTrue(e.dedupPointCapBalanced <= e.dedupAreaCapBalanced);
                }
            }
            assertTrue(Fx.shootSmall.maxPointInstances(MultiCoreConfig.DEDUP_BALANCED) <= 4,
                "Expected Fx.shootSmall point bal <= 4, got " + Fx.shootSmall.maxPointInstances(MultiCoreConfig.DEDUP_BALANCED));
            assertTrue(Fx.shootSmall.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED) >= 8,
                "Expected Fx.shootSmall area bal >= 8, got " + Fx.shootSmall.maxAreaInstances(MultiCoreConfig.DEDUP_BALANCED));
        }finally{
            mindustry.entities.Effect.all.size = prevEffectCount;
            mindustry.entities.Effect.resetDedup();
            MultiCoreConfig.enabled = prevEnabled;
            MultiCoreConfig.setEffectDedupMode(prevMode);
        }
    }

    @Test
    void testDynamicAdaptiveEffectDedup(){
        boolean prevEnabled = MultiCoreConfig.enabled;
        int prevMode = MultiCoreConfig.effectDedupMode;
        int prevEffectCount = mindustry.entities.Effect.all.size;
        try{
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.setEffectDedupMode(MultiCoreConfig.DEDUP_DYNAMIC);
            assertTrue(MultiCoreConfig.effectDedup);
            assertEquals("DYN", MultiCoreConfig.effectDedupLabel());
            mindustry.entities.Effect.resetDedup();
            assertEquals(0f, mindustry.entities.Effect.dynamicPressure(), 1e-4f);

            // 1. Base load curve anchors (600 calm -> 0.0, 2100 mid -> ~0.5, 3600 high -> 1.0), never > 1.0 without FPS dip
            for(int s = 0; s < 150; s++){
                mindustry.entities.Effect.updateDynamicPressure(600, 0, 6.94f, 144f, 0.05f);
            }
            assertEquals(0f, mindustry.entities.Effect.dynamicPressure(), 0.02f);

            for(int s = 0; s < 150; s++){
                mindustry.entities.Effect.updateDynamicPressure(2100, 0, 6.94f, 144f, 0.05f);
            }
            assertEquals(0.5f, mindustry.entities.Effect.dynamicPressure(), 0.03f);

            for(int s = 0; s < 150; s++){
                mindustry.entities.Effect.updateDynamicPressure(3600, 0, 6.94f, 144f, 0.05f);
            }
            assertEquals(1.0f, mindustry.entities.Effect.dynamicPressure(), 0.03f);
            assertFalse(mindustry.entities.Effect.isDynamicEmergency());

            // 2. Spawn-rate burst ramps pressure even while active count is still low
            mindustry.entities.Effect.resetDedup();
            for(int s = 0; s < 100; s++){
                mindustry.entities.Effect.updateDynamicPressure(200, 500, 6.94f, 144f, 0.05f);
            }
            assertTrue(mindustry.entities.Effect.dynamicPressure() > 0.9f);

            // 3. Constant-ms FPS boost & gating
            // 3a. Gated off when activeEffects <= 100 (non-effect lag never wipes peaceful effects)
            mindustry.entities.Effect.resetDedup();
            for(int s = 0; s < 100; s++){
                mindustry.entities.Effect.updateDynamicPressure(50, 0, 40f, 144f, 0.05f);
            }
            assertEquals(0f, mindustry.entities.Effect.dynamicPressure(), 0.01f);

            // 3b. 144 FPS: +1.0ms excess (7.94ms) -> 0 boost; +10.0ms excess (16.94ms, ~59 FPS) -> full +0.5 boost
            mindustry.entities.Effect.resetDedup();
            for(int s = 0; s < 100; s++){
                mindustry.entities.Effect.updateDynamicPressure(600, 0, 7.94f, 144f, 0.05f);
            }
            assertEquals(0f, mindustry.entities.Effect.dynamicPressure(), 0.02f);

            mindustry.entities.Effect.resetDedup();
            for(int s = 0; s < 100; s++){
                mindustry.entities.Effect.updateDynamicPressure(600, 0, 16.94f, 144f, 0.05f);
            }
            assertEquals(0.5f, mindustry.entities.Effect.dynamicPressure(), 0.03f);

            // 3c. 60 FPS: +1.0ms excess (17.67ms) -> 0 boost; +10.0ms excess (26.67ms, ~37.5 FPS) -> full +0.5 boost
            mindustry.entities.Effect.resetDedup();
            for(int s = 0; s < 100; s++){
                mindustry.entities.Effect.updateDynamicPressure(600, 0, 17.67f, 60f, 0.05f);
            }
            assertEquals(0f, mindustry.entities.Effect.dynamicPressure(), 0.02f);

            mindustry.entities.Effect.resetDedup();
            for(int s = 0; s < 100; s++){
                mindustry.entities.Effect.updateDynamicPressure(600, 0, 26.67f, 60f, 0.05f);
            }
            assertEquals(0.5f, mindustry.entities.Effect.dynamicPressure(), 0.03f);

            // 3d. Emergency tail (> 1.05) triggers only when BOTH load is high AND FPS dips
            mindustry.entities.Effect.resetDedup();
            for(int s = 0; s < 100; s++){
                mindustry.entities.Effect.updateDynamicPressure(3600, 0, 20f, 144f, 0.05f);
            }
            assertTrue(mindustry.entities.Effect.dynamicPressure() > 1.3f);
            assertTrue(mindustry.entities.Effect.isDynamicEmergency());
            assertTrue(mindustry.entities.Effect.dedupModeStatusLabel().contains("EMRG"));

            // 4. Asymmetric EMA: fast attack > slow release for equal dt
            mindustry.entities.Effect.resetDedup();
            mindustry.entities.Effect.updateDynamicPressure(3600, 0, 6.94f, 144f, 0.1f);
            float attacked = mindustry.entities.Effect.dynamicPressure();
            mindustry.entities.Effect.setDynamicPressure(1.0f);
            mindustry.entities.Effect.updateDynamicPressure(0, 0, 6.94f, 144f, 0.1f);
            float releasedDrop = 1.0f - mindustry.entities.Effect.dynamicPressure();
            assertTrue(attacked > releasedDrop * 2f,
                "Expected fast attack (" + attacked + ") >> slow release (" + releasedDrop + ")");

            // 5. Continuous monotonic parameter interpolation across p = 0.0 .. 1.5
            var fx = new mindustry.entities.Effect(40f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            fx.dedupAreaCapConservative = 12;
            fx.dedupAreaCapBalanced = 8;
            fx.dedupAreaCapAggressive = 4;
            fx.dedupPointCapConservative = 8;
            fx.dedupPointCapBalanced = 4;
            fx.dedupPointCapAggressive = 2;

            float[] ps = {0f, 0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f};
            float prevArea = Float.POSITIVE_INFINITY, prevPt = Float.POSITIVE_INFINITY;
            float prevCell = 0f, prevInterval = 0f, prevCooldown = 0f;
            for(float p : ps){
                mindustry.entities.Effect.setDynamicPressure(p);
                float area = fx.effectiveAreaInstances(MultiCoreConfig.DEDUP_DYNAMIC);
                float pt = fx.effectivePointInstances(MultiCoreConfig.DEDUP_DYNAMIC);
                float cell = mindustry.entities.Effect.currentDedupCellSize(MultiCoreConfig.DEDUP_DYNAMIC);
                float interval = fx.spawnIntervalTicks(MultiCoreConfig.DEDUP_DYNAMIC);
                float cooldown = fx.sameCellCooldownTicks(MultiCoreConfig.DEDUP_DYNAMIC);
                assertTrue(area <= prevArea && area >= 1f);
                assertTrue(pt <= prevPt && pt >= 1f);
                assertTrue(cell >= prevCell);
                assertTrue(interval >= prevInterval);
                assertTrue(cooldown >= prevCooldown);
                prevArea = area;
                prevPt = pt;
                prevCell = cell;
                prevInterval = interval;
                prevCooldown = cooldown;
            }
            mindustry.entities.Effect.setDynamicPressure(0.25f);
            assertEquals(10f, fx.effectiveAreaInstances(MultiCoreConfig.DEDUP_DYNAMIC), 1e-4f);
            assertEquals(6f, fx.effectivePointInstances(MultiCoreConfig.DEDUP_DYNAMIC), 1e-4f);

            // Fractional area cap runtime dedup check (area = 2.5 at p = 0.625 on unprobed: bal=4, agg=2 -> 3.5; at p=0.875 -> 2.5)
            var fracFx = new mindustry.entities.Effect(25f, 32f, e -> {})
                .dedupGroup(mindustry.entities.Effect.DedupGroup.HIT);
            mindustry.entities.Effect.setDynamicPressure(0.875f); // unprobed: lerp(4, 2, 0.75) = 2.5
            assertEquals(2.5f, fracFx.effectiveAreaInstances(MultiCoreConfig.DEDUP_DYNAMIC), 1e-4f);
            assertFalse(fracFx.shouldDeduplicate(194f, 194f, 0f, null, 100f, 16f));
            assertFalse(fracFx.shouldDeduplicate(206f, 194f, 0f, null, 100f, 16f));
            assertTrue(fracFx.shouldDeduplicate(194f, 206f, 0f, null, 100f, 16f));
        }finally{
            mindustry.entities.Effect.all.size = prevEffectCount;
            mindustry.entities.Effect.resetDedup();
            MultiCoreConfig.enabled = prevEnabled;
            MultiCoreConfig.setEffectDedupMode(prevMode);
        }
    }

    @Test
    void testExpandedPass1AndPass2Classification(){
        int prevMinBuildings = MultiCoreConfig.minBuildingsForParallel;
        int prevMinTurrets = MultiCoreConfig.minTurretsForParallel;
        try{
            MultiCoreConfig.minBuildingsForParallel = 4;
            MultiCoreConfig.minTurretsForParallel = 4;
            reset();
            createBlankMap(120, 120);

            // Core at (10, 10) + core-adjacent unloader at (12, 10)
            world.tile(10, 10).setBlock(Blocks.coreShard, Team.sharded);
            Tile coreUnloaderTile = world.rawTile(12, 10);
            coreUnloaderTile.setBlock(Blocks.unloader, Team.sharded);

            // New Pass 1 local blocks
            Tile plasmaBoreTile = world.rawTile(20, 10);
            plasmaBoreTile.setBlock(Blocks.plasmaBore, Team.sharded, 0);
            Tile separatorTile = world.rawTile(26, 10);
            separatorTile.setBlock(Blocks.separator, Team.sharded);
            Tile incinTile = world.rawTile(30, 10);
            incinTile.setBlock(Blocks.incinerator, Team.sharded);
            Tile slagIncinTile = world.rawTile(33, 10);
            slagIncinTile.setBlock(Blocks.slagIncinerator, Team.sharded);
            Tile lightTile = world.rawTile(36, 10);
            lightTile.setBlock(Blocks.illuminator, Team.sharded);
            Tile itemSrcTile = world.rawTile(39, 10);
            itemSrcTile.setBlock(Blocks.itemSource, Team.sharded);
            Tile liqSrcTile = world.rawTile(42, 10);
            liqSrcTile.setBlock(Blocks.liquidSource, Team.sharded);
            Tile liqVoidTile = world.rawTile(45, 10);
            liqVoidTile.setBlock(Blocks.liquidVoid, Team.sharded);

            // New Pass 2 defense & repair blocks
            Tile segTile = world.rawTile(20, 30);
            segTile.setBlock(Blocks.segment, Team.sharded);
            Tile parallaxTile = world.rawTile(26, 30);
            parallaxTile.setBlock(Blocks.parallax, Team.sharded);
            Tile shockTile = world.rawTile(32, 30);
            shockTile.setBlock(Blocks.shockwaveTower, Team.sharded);
            Tile repPointTile = world.rawTile(38, 30);
            repPointTile.setBlock(Blocks.repairPoint, Team.sharded);
            Tile repTurretTile = world.rawTile(42, 30);
            repTurretTile.setBlock(Blocks.repairTurret, Team.sharded);
            Tile repTowerTile = world.rawTile(48, 30);
            repTowerTile.setBlock(Blocks.unitRepairTower, Team.sharded);

            // Tail-kept blocks
            Tile thoriumTile = world.rawTile(20, 50);
            thoriumTile.setBlock(Blocks.thoriumReactor, Team.sharded);
            Tile impactTile = world.rawTile(28, 50);
            impactTile.setBlock(Blocks.impactReactor, Team.sharded);
            Tile regenTile = world.rawTile(36, 50);
            regenTile.setBlock(Blocks.regenProjector, Team.sharded);

            var pbu = logic.parallelBuildings();
            stepTick();

            assertTrue(pbu.isSynced());
            assertEquals(Groups.build.size(), pbu.localCount() + pbu.turretCount() + pbu.tailCount());

            // Pass 1 (>= 0)
            assertTrue(plasmaBoreTile.build.parallelBucket >= 0, "BeamDrill should be in Pass 1");
            assertTrue(separatorTile.build.parallelBucket >= 0, "Separator should be in Pass 1");
            assertTrue(incinTile.build.parallelBucket >= 0, "Incinerator should be in Pass 1");
            assertTrue(slagIncinTile.build.parallelBucket >= 0, "ItemIncinerator should be in Pass 1");
            assertTrue(lightTile.build.parallelBucket >= 0, "LightBlock should be in Pass 1");
            assertTrue(itemSrcTile.build.parallelBucket >= 0, "ItemSource should be in Pass 1");
            assertTrue(liqSrcTile.build.parallelBucket >= 0, "LiquidSource should be in Pass 1");
            assertTrue(liqVoidTile.build.parallelBucket >= 0, "LiquidVoid should be in Pass 1");

            // Pass 2 (-2)
            assertEquals(-2, segTile.build.parallelBucket, "PointDefenseTurret (segment) should be in Pass 2");
            assertEquals(-2, parallaxTile.build.parallelBucket, "TractorBeamTurret (parallax) should be in Pass 2");
            assertEquals(-2, shockTile.build.parallelBucket, "ShockwaveTower should be in Pass 2");
            assertEquals(-2, repPointTile.build.parallelBucket, "RepairPoint should be in Pass 2");
            assertEquals(-2, repTurretTile.build.parallelBucket, "RepairTurret should be in Pass 2");
            assertEquals(-2, repTowerTile.build.parallelBucket, "RepairTower should be in Pass 2");

            // Tail (-3)
            assertEquals(-3, coreUnloaderTile.build.parallelBucket, "Core-adjacent unloader must stay in tail");
            assertEquals(-3, thoriumTile.build.parallelBucket, "NuclearReactor should stay in tail");
            assertEquals(-3, impactTile.build.parallelBucket, "ImpactReactor should stay in tail");
            assertEquals(-3, regenTile.build.parallelBucket, "RegenProjector should stay in tail");
        }finally{
            MultiCoreConfig.minBuildingsForParallel = prevMinBuildings;
            MultiCoreConfig.minTurretsForParallel = prevMinTurrets;
        }
    }

    @Test
    void testPass2DefenseAndRepairParallelExecution(){
        int prevMinBuildings = MultiCoreConfig.minBuildingsForParallel;
        int prevMinTurrets = MultiCoreConfig.minTurretsForParallel;
        try{
            MultiCoreConfig.minBuildingsForParallel = 4;
            MultiCoreConfig.minTurretsForParallel = 4;
            reset();
            createBlankMap(120, 120);

            world.tile(6, 6).setBlock(Blocks.coreShard, Team.sharded);
            world.tile(112, 112).setBlock(Blocks.coreShard, Team.crux);

            // 1. Overlapping segments smart-deferral: two adjacent powered segments aiming at one bullet
            world.rawTile(19, 22).setBlock(Blocks.powerSource, Team.sharded);
            Tile seg1Tile = world.rawTile(20, 20);
            seg1Tile.setBlock(Blocks.segment, Team.sharded);
            Tile seg2Tile = world.rawTile(20, 24);
            seg2Tile.setBlock(Blocks.segment, Team.sharded);
            var seg1 = (mindustry.world.blocks.defense.turrets.PointDefenseTurret.PointDefenseBuild)seg1Tile.build;
            var seg2 = (mindustry.world.blocks.defense.turrets.PointDefenseTurret.PointDefenseBuild)seg2Tile.build;
            var segBlock = (mindustry.world.blocks.defense.turrets.PointDefenseTurret)Blocks.segment;

            // Extra Pass 2 blocks to guarantee sliceCount >= 2 (real parallel Pass 2 execution)
            for(int i = 0; i < 130; i++){
                int tx = 10 + (i % 26) * 2;
                int ty = 80 + (i / 26) * 2;
                world.rawTile(tx, ty).setBlock(Blocks.duo, Team.sharded);
            }

            world.rawTile(50, 20).setBlock(Blocks.powerSource, Team.sharded);
            Tile shockTile = world.rawTile(52, 20);
            shockTile.setBlock(Blocks.shockwaveTower, Team.sharded);

            world.rawTile(81, 20).setBlock(Blocks.powerSource, Team.sharded);
            Tile parallaxTile = world.rawTile(82, 20);
            parallaxTile.setBlock(Blocks.parallax, Team.sharded);

            world.rawTile(21, 60).setBlock(Blocks.powerSource, Team.sharded);
            Tile repPointTile = world.rawTile(22, 60);
            repPointTile.setBlock(Blocks.repairPoint, Team.sharded);
            world.rawTile(25, 60).setBlock(Blocks.powerSource, Team.sharded);
            Tile repTowerTile = world.rawTile(26, 60);
            repTowerTile.setBlock(Blocks.unitRepairTower, Team.sharded);

            // Step once to build power graphs and bucket sync
            stepTick();

            // Spawn 1 low-HP enemy bullet equidistant from seg1 and seg2
            float bx = seg1.x + 24f;
            float by = (seg1.y + seg2.y) * 0.5f;
            Bullet singleBullet = UnitTypes.dagger.weapons.first().bullet.create(null, Team.crux, bx, by, 180f);
            singleBullet.damage = 1f;
            seg1.target = singleBullet;
            seg1.rotation = seg1.angleTo(singleBullet);
            seg1.reloadCounter = segBlock.reload;
            seg2.target = singleBullet;
            seg2.rotation = seg2.angleTo(singleBullet);
            seg2.reloadCounter = segBlock.reload;

            stepTick();

            assertFalse(singleBullet.isAdded(), "Single enemy bullet should be destroyed by segment.");
            boolean oneFiredOneSaved = (seg1.reloadCounter == 0f && seg2.reloadCounter >= segBlock.reload)
                || (seg2.reloadCounter == 0f && seg1.reloadCounter >= segBlock.reload);
            assertTrue(oneFiredOneSaved, "Exactly one overlapping segment should fire; the other must keep its reload (got " + seg1.reloadCounter + ", " + seg2.reloadCounter + ").");

            // 2. ShockwaveTower destroys enemy bullets in Pass 2
            shockTile.build.liquids.add(Liquids.cyanogen, Blocks.shockwaveTower.liquidCapacity);
            Bullet shockBullet = UnitTypes.dagger.weapons.first().bullet.create(null, Team.crux, shockTile.worldx() + 48f, shockTile.worldy(), 90f);
            shockBullet.damage = 1f;
            shockBullet.lifetime = 200f;
            var shockBuild = (mindustry.world.blocks.defense.ShockwaveTower.ShockwaveTowerBuild)shockTile.build;
            shockBuild.reloadCounter = ((mindustry.world.blocks.defense.ShockwaveTower)Blocks.shockwaveTower).reload;

            // 3. Parallax damages/pulls enemy unit in Pass 2
            Unit enemy = UnitTypes.flare.spawn(Team.crux, parallaxTile.worldx(), parallaxTile.worldy() + 32f);
            float initialEnemyHp = enemy.health;

            // 4. RepairPoint & RepairTower heal damaged friendly units in Pass 2
            repTowerTile.build.liquids.add(Liquids.ozone, Blocks.unitRepairTower.liquidCapacity);
            var repTowerBuild = (mindustry.world.blocks.units.RepairTower.RepairTowerBuild)repTowerTile.build;
            Unit ally1 = UnitTypes.flare.spawn(Team.sharded, repPointTile.worldx() + 16f, repPointTile.worldy());
            ally1.health = ally1.maxHealth * 0.25f;
            Unit ally2 = UnitTypes.flare.spawn(Team.sharded, repTowerTile.worldx() + 16f, repTowerTile.worldy());
            ally2.health = ally2.maxHealth * 0.25f;

            boolean shockDischarged = false;
            for(int t = 0; t < 30; t++){
                stepTick();
                if(shockBuild.heat > 0.01f) shockDischarged = true;
            }

            assertTrue(shockDischarged, "ShockwaveTower should discharge its wave in parallel Pass 2.");
            assertFalse(shockBullet.isAdded(), "ShockwaveTower should destroy enemy bullet in Pass 2.");
            assertTrue(enemy.dead() || enemy.health < initialEnemyHp, "Parallax should damage enemy unit in Pass 2.");
            assertTrue(ally1.health > ally1.maxHealth * 0.25f, "RepairPoint should heal damaged ally in Pass 2.");
            assertTrue(repTowerBuild.warmup > 0f && ally2.health > ally2.maxHealth * 0.25f, "RepairTower should heal damaged ally in parallel Pass 2.");
            assertFalse(Float.isNaN(enemy.x) || Float.isNaN(enemy.y));
        }finally{
            MultiCoreConfig.minBuildingsForParallel = prevMinBuildings;
            MultiCoreConfig.minTurretsForParallel = prevMinTurrets;
        }
    }

    @Test
    void testRenderProfilerBreakdownAndIndependence(){
        boolean prevProfBuildings = MultiCoreConfig.profileBuildings;
        boolean prevProfRender = MultiCoreConfig.profileRender;
        try{
            MultiCoreConfig.profileBuildings = false;
            MultiCoreConfig.profileRender = true;
            assertFalse(MultiCoreConfig.profileBuildings, "profileRender must stay independent of profileBuildings.");
            assertTrue(MultiCoreConfig.profileRender);

            mindustry.graphics.RenderProfiler.reset();
            for(int i = 0; i < 30; i++){
                mindustry.graphics.RenderProfiler.beginFrame();
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_PROC, 500_000L);
                if(i % 10 == 0) mindustry.graphics.RenderProfiler.count(mindustry.graphics.RenderProfiler.C_REBUILDS, 1);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_BLK_MAIN, 2_000_000L);
                mindustry.graphics.RenderProfiler.setCount(mindustry.graphics.RenderProfiler.C_VIS_BLK, 450);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_BLK_ST, 300_000L);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_BLK_LT, 200_000L);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_UNIT, 800_000L);
                mindustry.graphics.RenderProfiler.count(mindustry.graphics.RenderProfiler.C_UNITS, 120);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_BULLET, 400_000L);
                mindustry.graphics.RenderProfiler.count(mindustry.graphics.RenderProfiler.C_BULLETS, 200);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_FX, 600_000L);
                mindustry.graphics.RenderProfiler.count(mindustry.graphics.RenderProfiler.C_FX, 300);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_OTH_DRAW, 100_000L);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_INST, 1_000_000L);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_FLOOR, 500_000L);
                mindustry.graphics.RenderProfiler.time(mindustry.graphics.RenderProfiler.S_MINIMAP, () -> {});
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_POST, 400_000L);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_FLUSH, 3_500_000L);
                mindustry.graphics.RenderProfiler.setCount(mindustry.graphics.RenderProfiler.C_SB, 900);
                mindustry.graphics.RenderProfiler.setCount(mindustry.graphics.RenderProfiler.C_RUN, 35);
                mindustry.graphics.RenderProfiler.add(mindustry.graphics.RenderProfiler.S_GLERR, 100_000L);
                mindustry.graphics.RenderProfiler.endFrame(9_000_000L);
            }

            assertEquals(9.0f, mindustry.graphics.RenderProfiler.lastAvgTotalMs(), 1e-3f);
            assertEquals(2.5f, mindustry.graphics.RenderProfiler.lastAvgBlocksMs(), 1e-3f);
            assertEquals(3.5f, mindustry.graphics.RenderProfiler.lastAvgFlushMs(), 1e-3f);
            assertEquals(1.6f, mindustry.graphics.RenderProfiler.lastAvgSpriteFlushMs(), 1e-3f);
            assertEquals(1.0f, mindustry.graphics.RenderProfiler.lastAvgInstancedMs(), 1e-3f);
            assertEquals(450, mindustry.graphics.RenderProfiler.lastVisibleBlocks());
            assertEquals(900, mindustry.graphics.RenderProfiler.lastSpriteDraws());
            assertTrue(mindustry.graphics.RenderProfiler.line1().contains("rprof: tot=9.00ms"));
            assertTrue(mindustry.graphics.RenderProfiler.line2().contains("blk=2.50"));
            assertTrue(mindustry.graphics.RenderProfiler.line3().contains("flush=3.50(sb=1.60 inst=1.00 flr=0.50 post=0.40)"));

            mindustry.graphics.RenderProfiler.reset();
            assertEquals(0f, mindustry.graphics.RenderProfiler.lastAvgTotalMs(), 1e-5f);
            assertEquals("rprof: collecting...", mindustry.graphics.RenderProfiler.line1());
            assertEquals("", mindustry.graphics.RenderProfiler.line2());
            assertEquals("", mindustry.graphics.RenderProfiler.line3());
        }finally{
            mindustry.graphics.RenderProfiler.reset();
            MultiCoreConfig.profileBuildings = prevProfBuildings;
            MultiCoreConfig.profileRender = prevProfRender;
        }
    }

    @Test
    void testExpandedRenderInstancingAndCachingInvariants(){
        assertTrue(((mindustry.world.draw.DrawTurret)((mindustry.world.blocks.defense.turrets.Turret)Blocks.cyclone).drawer).usesInstancedTurretBody());
        assertTrue(((mindustry.world.draw.DrawTurret)((mindustry.world.blocks.defense.turrets.Turret)Blocks.salvo).drawer).usesInstancedTurretBody());
        assertTrue(((mindustry.world.draw.DrawTurret)((mindustry.world.blocks.defense.turrets.Turret)Blocks.duo).drawer).usesInstancedTurretBody());
        assertTrue(((mindustry.world.draw.DrawTurret)((mindustry.world.blocks.defense.turrets.Turret)Blocks.spectre).drawer).usesInstancedTurretBody());
        assertFalse(((mindustry.world.draw.DrawTurret)((mindustry.world.blocks.defense.turrets.Turret)Blocks.malign).drawer).usesInstancedTurretBody());

        assertTrue(((mindustry.world.draw.DrawMulti)((mindustry.world.blocks.production.Pump)Blocks.mechanicalPump).drawer).canUseBlockLayerInstancing());
        assertTrue(((mindustry.world.draw.DrawMulti)((mindustry.world.blocks.production.Pump)Blocks.rotaryPump).drawer).canUseBlockLayerInstancing());
        assertTrue(((mindustry.world.draw.DrawMulti)((mindustry.world.blocks.production.Pump)Blocks.impulsePump).drawer).canUseBlockLayerInstancing());
        assertTrue(((mindustry.world.draw.DrawMulti)((mindustry.world.blocks.production.Pump)Blocks.reinforcedPump).drawer).canUseBlockLayerInstancing());

        assertTrue(Blocks.itemBridge.drawCached);
        assertTrue(Blocks.phaseConveyor.drawCached);
        assertTrue(Blocks.bridgeConduit.drawCached);
        assertTrue(Blocks.phaseConduit.drawCached);
        assertTrue(Blocks.forceProjector.drawCached);
        assertTrue(Blocks.overdriveProjector.drawCached);
        assertTrue(Blocks.overdriveDome.drawCached);
        assertTrue(Blocks.solarPanel.drawCached);
        assertFalse(Blocks.solarPanel.drawDynamic);
        assertTrue(Blocks.largeSolarPanel.drawCached);
        assertFalse(Blocks.largeSolarPanel.drawDynamic);
        assertTrue(Blocks.segment.drawCached);
        assertTrue(Blocks.parallax.drawCached);

        Tile t1 = new Tile(0, 0);
        t1.setBlock(Blocks.duo);
        Tile t2 = new Tile(1, 0);
        t2.setBlock(Blocks.copperWall);
        Tile t3 = new Tile(2, 0);
        t3.setBlock(Blocks.duo);
        Tile t4 = new Tile(3, 0);
        t4.setBlock(Blocks.conveyor);
        Tile[] arr = {t1, t2, t3, t4};
        int maxId = Math.max(Math.max(Blocks.duo.id, Blocks.copperWall.id), Blocks.conveyor.id);
        int[] counts = new int[maxId + 1];
        Tile[] scratch = new Tile[arr.length];
        mindustry.graphics.BlockRenderer.sortTilesByBlockId(arr, arr.length, maxId + 1, counts, scratch);
        for(int i = 1; i < arr.length; i++){
            assertTrue(arr[i].block().id >= arr[i - 1].block().id);
        }
        var set = new arc.struct.ObjectSet<Tile>();
        set.addAll(arr);
        assertEquals(4, set.size);
        assertTrue(set.contains(t1) && set.contains(t2) && set.contains(t3) && set.contains(t4));
    }

    @Test
    void testInstancedActiveDefaultShaderGuard() throws Exception{
        var ir = new mindustry.graphics.InstancedRenderer();
        try{
            ir.beginFrame();
            assertFalse(ir.isActive(), "InstancedRenderer must stay inactive without GL / TrackedSpriteBatch.");
            assertNotNull(mindustry.graphics.TrackedSpriteBatch.class.getMethod("isDefaultShaderAndBlending"));
            ir.endFrame();
        }finally{
            ir.dispose();
        }
    }

    @Test
    void testRuntimeSteamPropertyOptIn(){
        String prevSteam = System.getProperty("mindustry.steam");
        String prevNoSteam = System.getProperty("mindustry.nosteam");
        String prevNoSteamShort = System.getProperty("nosteam");
        try{
            System.clearProperty("mindustry.steam");
            System.clearProperty("mindustry.nosteam");
            System.clearProperty("nosteam");
            mindustry.core.Version.init();
            assertFalse(mindustry.core.Version.isSteam);

            System.setProperty("mindustry.steam", "true");
            mindustry.core.Version.init();
            assertTrue(mindustry.core.Version.isSteam);

            System.setProperty("mindustry.nosteam", "true");
            mindustry.core.Version.init();
            assertFalse(mindustry.core.Version.isSteam);
        }finally{
            if(prevSteam == null) System.clearProperty("mindustry.steam"); else System.setProperty("mindustry.steam", prevSteam);
            if(prevNoSteam == null) System.clearProperty("mindustry.nosteam"); else System.setProperty("mindustry.nosteam", prevNoSteam);
            if(prevNoSteamShort == null) System.clearProperty("nosteam"); else System.setProperty("nosteam", prevNoSteamShort);
            mindustry.core.Version.init();
        }
    }

    @Test
    void testEffectProbeStoreCumulativeAndRollingReplacement() throws Exception{
        // 1. Stable content keys: independent of insertion order / id, sensitive to geometric field edits
        var peA1 = new mindustry.entities.effect.ParticleEffect(){{
            particles = 8;
            length = 24f;
            sizeFrom = 4f;
            sizeTo = 0f;
            lifetime = 30f;
        }};
        var peA2 = new mindustry.entities.effect.ParticleEffect(){{
            particles = 8;
            length = 24f;
            sizeFrom = 4f;
            sizeTo = 0f;
            lifetime = 30f;
        }};
        var peB = new mindustry.entities.effect.ParticleEffect(){{
            particles = 14;
            length = 40f;
            sizeFrom = 6f;
            sizeTo = 1f;
            lifetime = 30f;
        }};
        String keyA1 = mindustry.entities.EffectProbeStore.computeSingleKey(peA1);
        String keyA2 = mindustry.entities.EffectProbeStore.computeSingleKey(peA2);
        String keyB = mindustry.entities.EffectProbeStore.computeSingleKey(peB);
        assertEquals(keyA1, keyA2, "Identical ParticleEffects must produce the same stable key regardless of fx.id");
        assertNotEquals(keyA1, keyB, "Changed ParticleEffect parameters must invalidate key automatically");
        assertTrue(mindustry.entities.EffectProbeStore.computeSingleKey(Fx.blastExplosion).startsWith("fx:blastExplosion:"));

        // 2. Cumulative exact mean for 1..63 trials, then 63/64 rolling replacement once at ceiling (64)
        var entry = new mindustry.entities.EffectProbeStore.Entry("test:rolling", mindustry.entities.EffectProbeStore.SOURCE_LIVE);
        entry.setStructuredGeometry(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, false, 16f, 0f, 0f);

        float[] highObscured = new float[13];
        float[] lowObscured = new float[13];
        float[] highVis = new float[13];
        float[] lowVis = new float[13];
        boolean[] allValid = new boolean[13];
        for(int k = 1; k <= 12; k++){
            highObscured[k] = Math.min(1f, k * 0.15f); // saturates early (~k=2..4)
            lowObscured[k] = Math.min(1f, k * 0.03f);  // saturates late (~k=7..12)
            highVis[k] = Math.max(0.05f, 1f - k * 0.25f);
            lowVis[k] = Math.max(0.20f, 1f - k * 0.05f);
            allValid[k] = k >= 2;
        }

        // Fill exactly 64 trials with high-saturation data
        for(int t = 0; t < 64; t++){
            entry.mergeViewTrial(16f, 0.50f, highObscured, true, highVis, allValid);
        }
        assertEquals(64, entry.areaTrials);
        assertEquals(64, entry.seedCursor);
        assertEquals(0.50f, entry.sumCoverage / entry.areaTrials, 1e-4f);

        var dummyFx = new mindustry.entities.Effect(25f, 40f, e -> {});
        entry.applyTo(dummyFx);
        int initialBalArea = dummyFx.dedupAreaCapBalanced;
        assertTrue(initialBalArea <= 4, "High-saturation data should yield low balanced area cap, got " + initialBalArea);

        // Now feed 160 new low-saturation trials; ceiling stays pinned at 64 while old data gets replaced!
        for(int t = 0; t < 160; t++){
            entry.mergeViewTrial(16f, 0.08f, lowObscured, true, lowVis, allValid);
        }
        assertEquals(64, entry.areaTrials, "Effective window weight must remain capped at 64");
        assertEquals(224, entry.seedCursor, "seedCursor must advance monotonically past 64 for non-repeating seeds");
        assertTrue(entry.sumCoverage / entry.areaTrials < 0.14f, "Rolling EMA must phase out old coverage data");
        entry.applyTo(dummyFx);
        assertTrue(dummyFx.dedupAreaCapBalanced >= 9, "New low-saturation data must replace old caps, got " + dummyFx.dedupAreaCapBalanced);

        // 3. Binary serialization round-trip + game-update bakedVersion merge (preserves SOURCE_LIVE mod entries)
        java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("mdts-probe-store");
        try{
            arc.files.Fi bakedV1 = new arc.files.Fi(tmpDir.resolve("baked-v1.bin").toFile());
            arc.files.Fi bakedV2 = new arc.files.Fi(tmpDir.resolve("baked-v2.bin").toFile());
            arc.files.Fi diskFile = new arc.files.Fi(tmpDir.resolve("disk.bin").toFile());

            var sV1 = new mindustry.entities.EffectProbeStore();
            sV1.bakedVersion = 1;
            var b1 = entry.copy();
            b1.source = mindustry.entities.EffectProbeStore.SOURCE_BAKED;
            sV1.entries.put("fx:test:1", b1);
            sV1.saveSync(bakedV1);

            // Simulate user disk cache containing baked v1 + a custom mod LIVE entry
            var sDisk = mindustry.entities.EffectProbeStore.loadMerged(bakedV1, null);
            var modEntry = new mindustry.entities.EffectProbeStore.Entry("pe:modcustom", mindustry.entities.EffectProbeStore.SOURCE_LIVE);
            modEntry.setStructuredGeometry(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, false, 12f, 0f, 0f);
            modEntry.mergeViewTrial(12f, 0.2f, lowObscured, true, lowVis, allValid);
            sDisk.entries.put(modEntry.key, modEntry);
            sDisk.saveSync(diskFile);

            // Simulate game update with bakedVersion=2 updating fx:test:1
            var sV2 = new mindustry.entities.EffectProbeStore();
            sV2.bakedVersion = 2;
            var b2 = new mindustry.entities.EffectProbeStore.Entry("fx:test:1", mindustry.entities.EffectProbeStore.SOURCE_BAKED);
            b2.setStructuredGeometry(mindustry.entities.Effect.DedupSizeKind.ROUND_FIXED, false, 22f, 0f, 0f);
            b2.mergeViewTrial(22f, 0.4f, highObscured, true, highVis, allValid);
            sV2.entries.put(b2.key, b2);
            sV2.saveSync(bakedV2);

            var merged = mindustry.entities.EffectProbeStore.loadMerged(bakedV2, diskFile);
            assertEquals(2, merged.bakedVersion);
            assertEquals(22f, merged.entries.get("fx:test:1").derivedVisualRadius, 1e-4f, "Newer bakedVersion must refresh BAKED vanilla entry");
            assertNotNull(merged.entries.get("pe:modcustom"), "Game update must preserve accumulated LIVE mod entries");
            assertEquals(1, merged.entries.get("pe:modcustom").areaTrials);
        }finally{
            try(var walk = java.nio.file.Files.walk(tmpDir)){
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    void testBundledVanillaPreBakeAndFrameSlicedSession() throws Exception{
        arc.files.Fi bakedFile = new arc.files.Fi(mindustry.entities.EffectProbeStore.BAKED_ASSET_PATH);
        if(!bakedFile.exists()){
            arc.files.Fi alt = new arc.files.Fi("../core/assets/" + mindustry.entities.EffectProbeStore.BAKED_ASSET_PATH);
            if(alt.exists()) bakedFile = alt;
        }

        // Optional offline regeneration hook: -Dmindustry.bakeDedupProbe=true
        if(Boolean.getBoolean("mindustry.bakeDedupProbe")){
            arc.files.Fi aatls = new arc.files.Fi("sprites/sprites.aatls");
            if(!aatls.exists()) aatls = new arc.files.Fi("../core/assets/sprites/sprites.aatls");
            arc.files.Fi out = aatls.parent().parent().child(mindustry.entities.EffectProbeStore.BAKED_ASSET_PATH);
            mindustry.entities.EffectSizeProber.bakeVanillaFromAatls(
                aatls, out,
                mindustry.entities.EffectProbeStore.PREBAKE_GEOM_SEEDS,
                mindustry.entities.EffectProbeStore.PREBAKE_VIEW_TRIALS
            );
            bakedFile = out;
        }

        assertTrue(bakedFile.exists(), "Bundled vanilla pre-bake asset must exist at " + bakedFile.absolutePath());
        var loaded = mindustry.entities.EffectProbeStore.loadMerged(bakedFile, null);
        assertTrue(loaded.entries.size() >= 200, "Bundled pre-bake should contain vanilla effect entries, got " + loaded.entries.size());
        var blastEntry = loaded.entries.get(mindustry.entities.EffectProbeStore.computeSingleKey(Fx.blastExplosion));
        assertNotNull(blastEntry, "Bundled pre-bake must include Fx.blastExplosion");
        assertEquals(mindustry.entities.EffectProbeStore.PREBAKE_VIEW_TRIALS, blastEntry.areaTrials,
            "Bundled vanilla pre-bake must start at 32 trials");

        // Verify cross-JVM key stability: ALL vanilla Effect.all must hit the bundled pre-bake with ZERO misses!
        mindustry.entities.EffectSizeProber.beginStartupSession(bakedFile, null, mindustry.entities.Effect.all);
        assertFalse(mindustry.entities.EffectSizeProber.isPreparingNewEffects(),
            "All vanilla effects must hit the bundled pre-bake with 0 new misses across fresh JVM launches");
        mindustry.entities.EffectSizeProber.clearSessionForTests();

        // Test frame-sliced session with 1 brand-new 0-sample mod effect + bundled pre-bake
        int prevEffectCount = mindustry.entities.Effect.all.size;
        java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("mdts-probe-session");
        try{
            var customModFx = new mindustry.entities.effect.ParticleEffect(){{
                particles = 9;
                length = 27.5f;
                sizeFrom = 4.25f;
                sizeTo = 0.75f;
                lifetime = 33f;
                colorFrom = arc.graphics.Color.valueOf("ff9933");
                colorTo = arc.graphics.Color.valueOf("662200");
            }};
            arc.files.Fi diskCache = new arc.files.Fi(tmpDir.resolve("effect-dedup-cache.bin").toFile());

            mindustry.entities.EffectSizeProber.beginStartupSession(bakedFile, diskCache, mindustry.entities.Effect.all);
            assertTrue(mindustry.entities.EffectSizeProber.isPreparingNewEffects(), "Brand-new mod effect must trigger Phase 1");
            assertNotNull(mindustry.entities.EffectSizeProber.menuStatusText());
            assertTrue(mindustry.entities.EffectSizeProber.menuStatusAlpha() > 0.9f);

            // Step slices until session finishes
            int guard = 0;
            while(mindustry.entities.EffectSizeProber.hasPendingSessionWork() && guard++ < 200){
                mindustry.entities.EffectSizeProber.stepFrameSlice(8f);
            }
            assertFalse(mindustry.entities.EffectSizeProber.isPreparingNewEffects(), "Phase 1 must complete");
            assertFalse(mindustry.entities.EffectSizeProber.hasPendingSessionWork(), "Session must finish cleanly");
            assertTrue(customModFx.dedupAreaCapBalanced >= 1 && customModFx.dedupAreaCapBalanced <= 12);
            assertTrue(customModFx.dedupPointCapBalanced >= 1 && customModFx.dedupPointCapBalanced <= customModFx.dedupAreaCapBalanced);

            // Wait briefly for async save thread to flush cumulative disk cache
            long waitEnd = System.currentTimeMillis() + 3000L;
            while(!diskCache.exists() && System.currentTimeMillis() < waitEnd){
                Thread.sleep(20L);
            }
            assertTrue(diskCache.exists(), "Cumulative disk cache must be written asynchronously after session");

            var reloaded = mindustry.entities.EffectProbeStore.loadMerged(bakedFile, diskCache);
            var modSaved = reloaded.entries.get(mindustry.entities.EffectProbeStore.computeSingleKey(customModFx));
            assertNotNull(modSaved, "Custom mod effect must be saved into cumulative disk file");
            assertTrue(modSaved.areaTrials >= 2,
                "Phase 2 catch-up must prioritize lowest-trial new mod effect (<64) first, got trials=" + modSaved.areaTrials);
        }finally{
            mindustry.entities.EffectSizeProber.clearSessionForTests();
            mindustry.entities.Effect.all.size = prevEffectCount;
            try(var walk = java.nio.file.Files.walk(tmpDir)){
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    void testSpatialDrawGridExactParityAndReuse(){
        boolean prevEnabled = MultiCoreConfig.enabled;
        boolean prevGrid = MultiCoreConfig.spatialGrid;
        boolean prevLodL3 = mindustry.graphics.Lod.l3;
        arc.graphics.Camera prevCam = arc.Core.camera;
        int prevEffectCount = mindustry.entities.Effect.all.size;

        try{
            MultiCoreConfig.enabled = true;
            MultiCoreConfig.spatialGrid = true;
            mindustry.graphics.Lod.l3 = true;

            world.loadGenerator(200, 200, tiles -> {
                for(int x = 0; x < tiles.width; x++){
                    for(int y = 0; y < tiles.height; y++){
                        tiles.set(x, y, new mindustry.world.Tile(x, y, Blocks.stone, Blocks.air, Blocks.air));
                    }
                }
            });
            Groups.clear();
            state.updateId = 100L;
            arc.util.Time.time = 500f;

            var normalFx = new mindustry.entities.Effect(600f, 40f, e -> {});
            var bigFx = new mindustry.entities.Effect(600f, 420f, e -> {});

            // 600 off-screen entities clustered in top-right combat zone
            for(int i = 0; i < 600; i++){
                var e = EffectState.create();
                e.effect = normalFx;
                e.lifetime = 600f;
                e.x = 1100f + (i % 30) * 15f;
                e.y = 1100f + (i / 30) * 20f;
                e.add();
            }
            // 80 entities around bottom-left base + exact viewport edges
            for(int i = 0; i < 80; i++){
                var e = EffectState.create();
                e.effect = normalFx;
                e.lifetime = 600f;
                e.x = 60f + (i % 10) * 38f;
                e.y = 60f + (i / 10) * 38f;
                e.add();
            }
            // 100 mid-map scattered entities
            for(int i = 0; i < 100; i++){
                var e = EffectState.create();
                e.effect = normalFx;
                e.lifetime = 600f;
                e.x = 500f + (i % 10) * 60f;
                e.y = 500f + (i / 10) * 60f;
                e.add();
            }
            // 20 oversized entities (clip = 420f > 160f) spanning across viewport edges
            for(int i = 0; i < 20; i++){
                var e = EffectState.create();
                e.effect = bigFx;
                e.lifetime = 600f;
                e.x = 200f + i * 70f;
                e.y = 200f + (i % 4) * 180f;
                e.add();
            }
            assertEquals(800, Groups.draw.size());

            arc.graphics.Camera cam = new arc.graphics.Camera();
            arc.Core.camera = cam;

            float[][] cameras = {
                {240f, 240f, 320f, 200f},   // zoomed-in base
                {1300f, 1300f, 120f, 100f}, // tiny sticker viewport on combat
                {40f, 40f, 200f, 200f},     // map corner edge
                {800f, 800f, 1600f, 1600f}  // full-map zoom-out (automatic bypass)
            };

            for(float[] c : cameras){
                cam.position.set(c[0], c[1]);
                cam.width = c[2];
                cam.height = c[3];
                cam.update();

                arc.struct.IntSet linearIds = new arc.struct.IntSet();
                MultiCoreConfig.spatialGrid = false;
                Groups.draw.draw(d -> linearIds.add(d.id()));

                arc.struct.IntSet gridIds = new arc.struct.IntSet();
                MultiCoreConfig.spatialGrid = true;
                Groups.draw.draw(d -> gridIds.add(d.id()));

                assertEquals(linearIds.size, gridIds.size,
                    "Mismatch drawn count at cam=" + java.util.Arrays.toString(c));
                linearIds.each(id -> assertTrue(gridIds.contains(id),
                    "Spatial grid missed entity id=" + id + " at cam=" + java.util.Arrays.toString(c)));
            }

            // Verify dramatic candidate reduction on zoomed-in base camera
            cam.position.set(240f, 240f);
            cam.width = 320f;
            cam.height = 200f;
            cam.update();
            Groups.draw.invalidateDrawGrid();
            int rebuildsBefore = Groups.draw.drawGridRebuildCount();
            Groups.draw.draw(d -> {});
            assertEquals(rebuildsBefore + 1, Groups.draw.drawGridRebuildCount(), "Expected exactly 1 initial rebuild");
            assertTrue(Groups.draw.lastDrawCandidateCount() < 200,
                "Expected zoomed-in draw candidates < 200 out of 800, got " + Groups.draw.lastDrawCandidateCount());

            // Verify 0 rebuilds across 4 subsequent frames + sticker viewports on the same sim tick
            for(int i = 0; i < 4; i++){
                cam.position.set(240f + i * 250f, 240f + i * 250f);
                cam.width = 160f;
                cam.height = 140f;
                cam.update();
                Groups.draw.draw(d -> {});
            }
            assertEquals(rebuildsBefore + 1, Groups.draw.drawGridRebuildCount(),
                "Spatial draw grid must be reused with 0 rebuilds on the same sim tick");

            // Invalidation / next sim tick triggers exactly 1 rebuild
            Groups.draw.invalidateDrawGrid();
            Groups.draw.draw(d -> {});
            assertEquals(rebuildsBefore + 2, Groups.draw.drawGridRebuildCount(),
                "Invalidated spatial draw grid must rebuild once on next draw");
        }finally{
            Groups.clear();
            mindustry.entities.Effect.all.size = prevEffectCount;
            arc.Core.camera = prevCam;
            mindustry.graphics.Lod.l3 = prevLodL3;
            MultiCoreConfig.enabled = prevEnabled;
            MultiCoreConfig.spatialGrid = prevGrid;
        }
    }

    @Test
    void testLightingResolutionAndInstancedCirclePacking(){
        int prevLightRes = mindustry.core.ForkQoL.lightResolution;
        try{
            mindustry.core.ForkQoL.lightResolution = mindustry.core.ForkQoL.LIGHT_RES_HIGH;
            assertEquals(4, mindustry.core.ForkQoL.lightResolutionDivisor());
            mindustry.core.ForkQoL.lightResolution = mindustry.core.ForkQoL.LIGHT_RES_MEDIUM;
            assertEquals(6, mindustry.core.ForkQoL.lightResolutionDivisor());
            mindustry.core.ForkQoL.lightResolution = mindustry.core.ForkQoL.LIGHT_RES_LOW;
            assertEquals(8, mindustry.core.ForkQoL.lightResolutionDivisor());

            int packed = mindustry.graphics.InstancedSpriteBucket.packRgba(1f, 0.5f, 0.25f, 0.8f);
            arc.graphics.Texture dummyTex = new arc.graphics.Texture(){};
            arc.graphics.g2d.TextureRegion region = new arc.graphics.g2d.TextureRegion(dummyTex);
            region.set(0f, 0f, 1f, 1f);

            mindustry.graphics.InstancedSpriteBucket bucket = new mindustry.graphics.InstancedSpriteBucket(16, 64);
            assertTrue(bucket.tryAddPackedRgba(region, 128f, 256f, 64f, 64f, 0f, packed));
            assertEquals(1, bucket.count());
            java.nio.ByteBuffer buf = bucket.rawBuffer();
            assertEquals(128f, buf.getFloat(0), 1e-4f);
            assertEquals(256f, buf.getFloat(4), 1e-4f);
            assertEquals(64f, buf.getFloat(8), 1e-4f);
            assertEquals(64f, buf.getFloat(12), 1e-4f);
            assertEquals(packed, buf.getInt(36));
        }finally{
            mindustry.core.ForkQoL.lightResolution = prevLightRes;
        }
    }

    @Test
    void testStaticLogicBlocksDrawCached(){
        assertTrue(Blocks.memoryCell.drawCached && !Blocks.memoryCell.drawDynamic);
        assertTrue(Blocks.memoryBank.drawCached && !Blocks.memoryBank.drawDynamic);
        assertTrue(Blocks.message.drawCached && !Blocks.message.drawDynamic);
        assertTrue(Blocks.switchBlock.drawDynamic, "SwitchBlock toggles onRegion dynamically and must stay drawDynamic");
    }

    private record BenchResult(double totalMs, double buildMs, double unitMs, double bulletMs, double powerMs, double physWaitMs, double miscMs){}
}
