package mindustry.core;

import arc.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.ai.*;
import mindustry.annotations.Annotations.*;
import mindustry.async.*;
import mindustry.content.*;
import mindustry.core.GameState.*;
import mindustry.ctype.*;
import mindustry.entities.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.game.Teams.*;
import mindustry.gen.*;
import mindustry.maps.*;
import mindustry.type.*;
import mindustry.type.Weather.*;
import mindustry.world.*;
import mindustry.world.blocks.environment.*;
import mindustry.world.blocks.storage.*;
import mindustry.world.blocks.storage.CoreBlock.*;

import java.util.*;

import static mindustry.Vars.*;

/**
 * Logic module.
 * Handles all logic for entities and waves.
 * Handles game state events.
 * Does not store any game state itself.
 * <p>
 * This class should <i>not</i> call any outside methods to change state of modules, but instead fire events.
 */
public class Logic implements ApplicationListener{
    private final ParallelUnitUpdater parallelUnits = new ParallelUnitUpdater();
    private final ParallelBuildingUpdater parallelBuildings = new ParallelBuildingUpdater();
    private final ParallelBulletUpdater parallelBullets = new ParallelBulletUpdater();
    private final ParallelMiscUpdater parallelMisc = new ParallelMiscUpdater();

    public final SimTickPacer tickPacer = new SimTickPacer();
    public final RenderInterpolator renderInterpolator = new RenderInterpolator();

    // Resumable cross-tick slicer state (used only when ForkQoL.simTickCap >= 60)
    private int sliceStage = 0;
    private final ParallelBuildingUpdater.SliceCursor buildingSliceCursor = new ParallelBuildingUpdater.SliceCursor();
    private final Seq<Unit> unitSliceSnap = new Seq<>(false, 256, Unit.class);
    private int unitSliceIndex = 0;
    private boolean lastUpdateWasPaused = false;
    private boolean runStateCheckInTick = false;
    private boolean executingSimSlice = false;

    public boolean isExecutingSimSlice(){
        return executingSimSlice;
    }

    public ParallelBuildingUpdater parallelBuildings(){
        return parallelBuildings;
    }

    public void resetTimeSlicing(){
        tickPacer.reset();
        renderInterpolator.reset();
        sliceStage = 0;
        buildingSliceCursor.reset();
        unitSliceSnap.size = 0;
        unitSliceIndex = 0;
    }

    public void flushTimeSlicing(){
        if(tickPacer.isTickInFlight()){
            tickPacer.flushInFlight();
        }
        sliceStage = 0;
        buildingSliceCursor.reset();
        unitSliceSnap.size = 0;
        unitSliceIndex = 0;
    }

    public void onBuildingProximityChanged(Building b){
        parallelBuildings.onBuildingProximityChanged(b);
    }

    public Logic(){

        Events.on(WorldLoadEvent.class, e -> resetTimeSlicing());
        Events.on(ResetEvent.class, e -> resetTimeSlicing());
        Events.on(StateChangeEvent.class, e -> {
            if(e.to != State.playing){
                flushTimeSlicing();
                renderInterpolator.reset();
            }
        });

        Events.on(BlockDestroyEvent.class, event -> {
            //skip if rule is off
            if(!state.rules.ghostBlocks) return;

            //blocks that get broken are appended to the team's broken block queue
            Tile tile = event.tile;
            //skip null entities or un-rebuildables, for obvious reasons
            if(tile.build == null || !tile.block().rebuildable) return;

            tile.build.addPlan(true);
        });

        Events.on(BlockBuildEndEvent.class, event -> {
            if(!event.breaking){
                checkOverlappingPlans(event.team, event.tile);

                if(event.team == state.rules.defaultTeam){
                    state.stats.placedBlockCount.increment(event.tile.block());
                }
            }
        });

        Events.on(PayloadDropEvent.class, e -> {
            if(e.build != null){
                checkOverlappingPlans(e.build.team, e.build.tile);
            }
        });

        //when loading a 'damaged' sector, propagate the damage
        Events.on(SaveLoadEvent.class, e -> {
            if(state.isCampaign()){
                state.rules.coreIncinerates = true;
                state.rules.canGameOver = true;
                state.rules.allowEditRules = false;

                //fresh map has no sector info
                if(!e.isMap){
                    SectorInfo info = state.rules.sector.info;
                    if(SnapshotManager.isRewinding()){
                        // Snapshot .msav is the source of truth on rewind: sync sector.info FROM rewound state
                        // instead of overwriting state.wave / rules / core items from stale sector.info.
                        info.prepare(state.rules.sector);
                        info.hasCore = state.rules.defaultTeam.core() != null;
                        info.wasCaptured = !state.rules.waves && !state.rules.attackMode;
                        state.getSector().planet.applyRules(state.rules);
                        state.rules.sector.saveInfo();
                    }else{
                        info.write();

                        state.getSector().planet.applyRules(state.rules);

                        info.hasCore = true;

                        state.rules.sector.saveInfo();
                    }
                }
            }
        });

        Events.on(PlayEvent.class, e -> {
            //reset weather on play
            var randomWeather = state.rules.weather.copy().shuffle();
            float sum = 0f;
            for(var weather : randomWeather){
                weather.cooldown = sum + Mathf.random(weather.maxFrequency);
                sum += weather.cooldown;
            }
            //tick resets on new save play
            state.tick = 0f;
        });

        Events.on(WorldLoadEvent.class, e -> {

            if(state.isCampaign()){
                //enable building AI on campaign unless the preset disables it
                state.rules.coreIncinerates = true;
                state.rules.infiniteResources = false;
                state.rules.allowEditRules = false;
                state.rules.allowEditWorldProcessors = false;
                state.rules.worldProcessorPlayerLink = false;

                if(state.getPlanet().enemyInfiniteItems){
                    state.rules.waveTeam.rules().infiniteResources = true;
                    state.rules.waveTeam.rules().fillItems = true;
                }
                state.rules.waveTeam.rules().buildSpeedMultiplier *= state.getPlanet().enemyBuildSpeedMultiplier;

                if(state.getPlanet().enemyFactoryActivationDelay > 0f && state.rules.waveTeam.rules().unitFactoryActivationDelay == 0f){
                    state.rules.waveTeam.rules().unitFactoryActivationDelay = state.getPlanet().enemyFactoryActivationDelay;
                }
            }

            //save settings
            Core.settings.manualSave();
        });

        //sync research
        Events.on(UnlockEvent.class, e -> {
            if(net.server()){
                Call.researched(e.content);
            }
        });

        Events.on(SectorCaptureEvent.class, e -> {
            if(!net.client() && e.sector == state.getSector() && e.sector.isBeingPlayed()){
                state.rules.waveTeam.data().destroyToDerelict();
            }

            if(e.sector.planet.sectorCaptureReplacements.size > 0){
                boolean any = false;
                //faster mapping, avoids objectmap per-tile
                Floor[] map = new Floor[content.blocks().size];
                for(var entry : e.sector.planet.sectorCaptureReplacements){
                    if(indexer.isBlockPresent(entry.key)){
                        map[entry.key.id] = entry.value.asFloor();
                        any = true;
                    }
                }
                if(any){
                    world.tiles.eachTile(t -> {
                        Floor result = map[t.floor().id];
                        if(result != null){
                            t.setFloor(result);
                        }
                    });
                }
            }

            if(!net.client() && e.sector.planet.generator != null){
                e.sector.planet.generator.onSectorCaptured(e.sector);
            }

            if(checkCampaignStats()){
                state.getPlanet().stats().sectorsCaptured ++;
            }
        });

        Events.on(SectorLoseEvent.class, e -> {
            if(!net.client() && e.sector.planet.generator != null){
                e.sector.planet.generator.onSectorLost(e.sector);
            }
        });

        Events.on(BlockDestroyEvent.class, e -> {
            if(e.tile.build instanceof CoreBuild core && core.team.isAI() && state.rules.coreDestroyClear){
                Core.app.post(() -> core.team.data().timeDestroy(core.x, core.y, state.rules.enemyCoreBuildRadius));
            }
        });

        //listen to core changes; if all cores have been destroyed, set to derelict.
        Events.on(CoreChangeEvent.class, e -> Core.app.post(() -> {
            if(state.rules.cleanupDeadTeams && state.rules.pvp && !e.core.isAdded() && e.core.team != Team.derelict && e.core.team.cores().isEmpty()){
                e.core.team.data().destroyToDerelict();
            }
        }));

        Events.on(BlockBuildEndEvent.class, e -> {

            if((e.team == state.rules.defaultTeam || e.unit != null && e.unit.team == state.rules.defaultTeam)){
                if(e.breaking){
                    state.stats.buildingsDeconstructed++;
                }else{
                    state.stats.buildingsBuilt++;
                }

                if(checkCampaignStats()){
                    (e.breaking ? state.getPlanet().stats().buildingsDeconstructed : state.getPlanet().stats().buildingsBuilt).increment(e.tile.block());
                }
            }
        });

        Events.on(BlockDestroyEvent.class, e -> {
            if(e.tile.team() == state.rules.defaultTeam){
                state.stats.buildingsDestroyed ++;

                if(checkCampaignStats()){
                    state.getPlanet().stats().buildingsDestroyed.increment(e.tile.block());
                }
            }else{ //...should derelict blocks count as 'destroyed'? technically, they could be destroyed by the enemy, but that is very rare
                state.stats.destroyedBlockCount.increment(e.tile.block());

                if(checkCampaignStats()){
                    state.getPlanet().stats().enemyBuildingsDestroyed.increment(e.tile.block());
                }
            }
        });

        Events.on(UnitDestroyEvent.class, e -> {
            if(e.unit.team != state.rules.defaultTeam){
                state.stats.enemyUnitsDestroyed ++;
            }

            if(checkCampaignStats()){
                (e.unit.team != state.rules.defaultTeam ? state.getPlanet().stats().enemyUnitsDestroyed : state.getPlanet().stats().unitsDestroyed).increment(e.unit.type);
            }
        });

        Events.on(UnitCreateEvent.class, e -> {
            if(e.unit.team == state.rules.defaultTeam){
                state.stats.unitsCreated++;

                if(checkCampaignStats()){
                    state.getPlanet().stats().unitsProduced.increment(e.unit.type);
                }
            }
        });

        Events.on(WaveEvent.class, e -> {
            if(checkCampaignStats()){
                state.getPlanet().stats().wavesLasted ++;
            }
        });

        Events.on(GameOverEvent.class, e -> {
            if(checkCampaignStats()){
                state.getPlanet().stats().sectorsLost ++;
            }
        });
    }

    private boolean checkCampaignStats(){
        return state.isCampaign() && !net.client();
    }

    private void checkOverlappingPlans(Team team, Tile tile){
        TeamData data = team.data();
        Iterator<BlockPlan> it = data.plans.iterator();
        var bounds = tile.block().bounds(tile.x, tile.y, Tmp.r1);
        while(it.hasNext()){
            BlockPlan b = it.next();
            if(bounds.overlaps(b.block.bounds(b.x, b.y, Tmp.r2))){
                b.removed = true;
                it.remove();
            }
        }
    }

    /** Adds starting items, resets wave time, and sets state to playing. */
    public void play(){
        state.set(State.playing);
        //grace period of 2x wave time before game starts
        state.wavetime = (state.rules.initialWaveSpacing <= 0 ? state.rules.waveSpacing * 2 : state.rules.initialWaveSpacing) * (state.isCampaign() ? state.getPlanet().campaignRules.difficulty.waveTimeMultiplier : 1f);
        state.stats = new GameStats();
        Events.fire(new PlayEvent());

        //add starting items
        if(!state.isCampaign() || !state.rules.sector.planet.allowLaunchLoadout || (state.rules.sector.preset != null && state.rules.sector.preset.addStartingItems)){
            for(TeamData team : state.teams.getActive()){
                if(team.hasCore()){
                    CoreBuild entity = team.core();
                    entity.items.clear();

                    for(ItemStack stack : state.rules.loadout){
                        //make sure to cap storage
                        entity.items.add(stack.item, Math.min(stack.amount, entity.storageCapacity - entity.items.get(stack.item)));
                    }
                }
            }
        }

        //heal all cores on game start
        for(TeamData team : state.teams.getActive()){
            for(var entity : team.cores){
                entity.heal();
            }
        }
    }

    public void reset(){
        Groups.clear();
        Time.clear();
        Events.fire(new ResetEvent());
        world.tiles = new Tiles(0, 0);

        state.data.unload();
        State prev = state.getState();
        //recreate gamestate - sets state to menu
        state = new GameState();
        //fire change event, since it was technically changed
        Events.fire(new StateChangeEvent(prev, State.menu));

        Core.settings.manualSave();
    }

    public void skipWave(){
        runWave();
    }

    public void runWave(){
        spawner.spawnEnemies();
        state.wave++;
        state.wavetime = state.rules.waveSpacing * (state.isCampaign() ? state.getPlanet().campaignRules.difficulty.waveTimeMultiplier : 1f);

        Events.fire(new WaveEvent());
    }

    private void checkGameState(){
        //campaign maps do not have a 'win' state!
        if(state.isCampaign()){
            //gameover only when cores are dead
            if(state.teams.playerCores().size == 0 && !state.gameOver){
                state.gameOver = true;
                Events.fire(new GameOverEvent(state.rules.waveTeam));
            }

            //check if there are no enemy spawns
            if(state.rules.waves && spawner.countSpawns() + state.teams.cores(state.rules.waveTeam).size <= 0){
                //if yes, waves get disabled
                state.rules.waves = false;
            }

            //if there's a "win" wave and no enemies are present, win automatically
            if(state.rules.waves && (state.enemies == 0 && state.rules.winWave > 0 && state.wave >= state.rules.winWave && !spawner.isSpawning()) ||
                (state.rules.attackMode && !state.rules.waveTeam.isAlive())){

                if(state.rules.sector.preset != null && state.rules.sector.preset.attackAfterWaves && !state.rules.attackMode){
                    //activate attack mode to destroy cores after waves are done.
                    state.rules.attackMode = true;
                    state.rules.waves = false;
                    Call.setRules(state.rules);
                }else{
                    Call.sectorCapture();
                }
            }
        }else{
            if(!state.rules.attackMode && state.teams.playerCores().size == 0 && !state.gameOver){
                state.gameOver = true;
                Events.fire(new GameOverEvent(state.rules.waveTeam));
            }else if(state.rules.attackMode){
                //count # of teams alive
                int countAlive = state.teams.getActive().count(t -> t.isAlive() && t.team != Team.derelict);

                if((countAlive <= 1 || (!state.rules.pvp && state.rules.defaultTeam.core() == null)) && !state.gameOver){
                    //find team that won
                    TeamData left = state.teams.getActive().find(t -> t.isAlive() && t.team != Team.derelict);
                    Events.fire(new GameOverEvent(left == null ? Team.derelict : left.team));
                    state.gameOver = true;
                }
            }else if(!state.gameOver && state.rules.waves && (state.enemies == 0 && state.rules.winWave > 0 && state.wave >= state.rules.winWave && !spawner.isSpawning())){
                state.gameOver = true;
                Events.fire(new GameOverEvent(state.rules.defaultTeam));
            }
        }
    }

    protected void updateWeather(){
        state.rules.weather.removeAll(w -> w.weather == null);

        for(WeatherEntry entry : state.rules.weather){
            //update cooldown
            entry.cooldown -= Time.delta;

            //create new event when not active
            if((entry.cooldown < 0 || entry.always) && !entry.weather.isActive()){
                float duration = entry.always ? Float.POSITIVE_INFINITY : Mathf.random(entry.minDuration, entry.maxDuration);
                entry.cooldown = duration + Mathf.random(entry.minFrequency, entry.maxFrequency);
                Tmp.v1.setToRandomDirection();
                Call.createWeather(entry.weather, entry.intensity, duration, Tmp.v1.x, Tmp.v1.y);
            }
        }
    }

    @Remote(called = Loc.server)
    public static void sectorCapture(){
        //the sector has been conquered - waves get disabled
        state.rules.waves = false;

        if(state.rules.sector == null){
            //disable attack mode
            state.rules.attackMode = false;
            return;
        }

        boolean initial = !state.rules.sector.info.wasCaptured;

        state.rules.sector.info.wasCaptured = true;

        //fire capture event
        Events.fire(new SectorCaptureEvent(state.rules.sector, initial));

        //disable attack mode
        state.rules.attackMode = false;

        //map is over, no more world processor objective stuff
        state.rules.disableWorldProcessors = true;
        state.markers.clear(); //TODO: should this optional?

        Call.clearObjectives();

        //save, just in case
        if(!headless && !net.client()){
            control.saves.saveSector(state.rules.sector);
        }
    }

    @Remote(called = Loc.both)
    public static void updateGameOver(Team winner){
        state.gameOver = true;
        if(!headless){
            state.won = player.team() == winner;
        }
    }

    @Remote(called = Loc.both)
    public static void gameOver(Team winner){
        state.stats.wavesLasted = state.wave;
        state.won = player.team() == winner;
        boolean isClient = net != null && net.client();
        if(!headless && ForkQoL.shouldSuppressGameOverDialog(isClient, state.won, state.isEditor())){
            Time.run(60f * 3f, () -> {
                boolean stillClient = net != null && net.client();
                if(state.isGame() && state.gameOver && ForkQoL.shouldSuppressGameOverDialog(stillClient, state.won, state.isEditor())){
                    state.afterGameOver = true;
                    if(!stillClient){
                        state.set(State.paused);
                    }
                    Events.fire(state.won ? new WinEvent() : new LoseEvent());
                    if(ui != null && ui.sidebarfrag != null && ForkQoL.isLeftSidebarActive()){
                        String sectorName = state.isCampaign() && state.getSector() != null ? state.getSector().name() : null;
                        String pvpWinner = state.rules.pvp && winner != null ? winner.coloredName() : null;
                        ui.sidebarfrag.alerts.recordGameOver(sectorName, stillClient, state.won, pvpWinner);
                    }
                }
            });
        }else{
            Time.run(60f * 3f, () -> ui.restart.show(winner));
        }
        netClient.setQuiet();
    }

    //called when the remote server researches something
    @Remote
    public static void researched(Content content){
        if(!(content instanceof UnlockableContent u)) return;

        boolean was = u.unlockedNowHost();
        state.rules.researched.add(u);

        if(!was){
            Events.fire(new UnlockEvent(u));
        }
    }

    @Override
    public void dispose(){
        //save the settings before quitting
        if(netServer != null){
            netServer.admins.forceSave();
        }
        Core.settings.manualSave();
    }

    private void updatePhysicsQuadTrees(){
        if(MultiCoreConfig.useParallelQuadTrees() && Groups.bullet.size() >= MultiCoreConfig.minQuadTreeEntitiesForParallel && Groups.unit.size() >= MultiCoreConfig.minQuadTreeEntitiesForParallel){
            ParallelContext.runDual(Groups.bullet::updatePhysics, Groups.unit::updatePhysics);
        }else{
            Groups.bullet.updatePhysics();
            Groups.unit.updatePhysics();
        }
    }

    private void updatePowerGraphs(){
        int pgCount = Groups.powerGraph.size();
        if(MultiCoreConfig.useParallelPower(pgCount)){
            var pgItems = Groups.powerGraph.rawSeq().items;
            ParallelContext.forEachRange(pgCount, 1, (start, end) -> {
                for(int i = start; i < end; i++){
                    pgItems[i].update();
                }
            });
        }else{
            Groups.powerGraph.update();
        }
    }

    protected void updateEntities(){
        boolean editor = state.isEditor();

        PerfCounter.entityUpdate.begin();

        PerfCounter.entityMisc.begin();
        Groups.updatePooling();
        updatePhysicsQuadTrees();
        Groups.player.update();
        parallelMisc.updateEffects(Groups.effect);
        if(!editor) parallelMisc.updateAll(Groups.all);
        PerfCounter.entityMisc.end();

        PerfCounter.unitUpdate.begin();
        if(editor){
            Groups.unit.update(u -> u.isPlayer() || u.spawnedByCore);
        }else{
            parallelUnits.update(Groups.unit);
        }
        PerfCounter.unitUpdate.end();

        PerfCounter.powerUpdate.begin();
        if(!editor){
            updatePowerGraphs();
        }
        PerfCounter.powerUpdate.end();

        PerfCounter.buildingUpdate.begin();
        if(!editor) parallelBuildings.update(Groups.build);
        PerfCounter.buildingUpdate.end();

        PerfCounter.bulletUpdate.begin();
        if(!editor) parallelBullets.updateAndCollide(Groups.bullet);
        PerfCounter.bulletUpdate.end();

        Groups.draw.invalidateDrawGrid();
        PerfCounter.entityUpdate.end();
    }

    private final SimTickPacer.TickStepper tickStepper = new SimTickPacer.TickStepper(){
        @Override
        public boolean stepSlice(float simDelta60, long budgetNs, boolean finishNow, boolean allowCommit){
            boolean editor = state.isEditor();
            long deadlineNs = finishNow ? Long.MAX_VALUE : (System.nanoTime() + budgetNs);

            // Preserve real render delta for Control/Renderer/UI; bind exact simulation delta during slice execution
            float prevDelta = Time.delta;
            executingSimSlice = true;
            Time.delta = simDelta60;
            PerfCounter.entityUpdate.beginPart();
            try{
                // Stage 0: Tick preamble (events, Time.update, weather, AI, wave timer, pooling, quadtrees)
                if(sliceStage == 0){
                    Events.fire(Trigger.beforeGameUpdate);

                    state.tick += simDelta60;
                    state.updateId++;
                    state.teams.updateTeamStats();
                    MapPreviewLoader.checkPreviews();

                    if(state.rules.fog){
                        fogControl.update();
                    }
                    if(state.isCampaign()){
                        state.rules.sector.info.update();
                        universe.update();
                    }
                    // Advance Time.time, Time.globalTime, and Time.run(...) timers by exact simDelta60
                    Time.update();
                    Time.delta = simDelta60;

                    logicVars.update();

                    if(!net.client() && !editor){
                        updateWeather();
                        updateTeamAiAndRules();
                    }
                    if(!editor){
                        state.rules.objectives.update();
                    }
                    if(state.rules.waves && state.rules.waveTimer && !state.gameOver){
                        if(!isWaitingWave()){
                            state.wavetime = Math.max(state.wavetime - Time.delta, 0);
                        }
                    }
                    if(!net.client() && state.wavetime <= 0 && state.rules.waves){
                        runWave();
                    }

                    state.envAttrs.clear();
                    state.envAttrs.add(state.rules.attributes);
                    Groups.weather.each(w -> state.envAttrs.add(w.weather.attrs, w.opacity));

                    PerfCounter.entityMisc.beginPart();
                    Groups.updatePooling();
                    updatePhysicsQuadTrees();
                    Groups.player.update();
                    PerfCounter.entityMisc.endPart();

                    buildingSliceCursor.reset();
                    unitSliceSnap.size = 0;
                    unitSliceIndex = 0;
                    sliceStage = 1;
                    if(!finishNow && System.nanoTime() >= deadlineNs){
                        return false;
                    }
                }

                // Stage 1: Units (matches vanilla order: Units -> Power -> Buildings -> Bullets)
                if(sliceStage == 1){
                    PerfCounter.unitUpdate.beginPart();
                    boolean uDone = stepUnitsSliced(editor, deadlineNs, finishNow);
                    PerfCounter.unitUpdate.endPart();
                    if(!uDone){
                        return false;
                    }
                    sliceStage = 2;
                    if(!finishNow && System.nanoTime() >= deadlineNs){
                        return false;
                    }
                }

                // Stage 2: Power graphs
                if(sliceStage == 2){
                    PerfCounter.powerUpdate.beginPart();
                    if(!editor){
                        updatePowerGraphs();
                    }
                    PerfCounter.powerUpdate.endPart();
                    sliceStage = 3;
                    if(!finishNow && System.nanoTime() >= deadlineNs){
                        return false;
                    }
                }

                // Stage 3: Buildings (resumable across spatial chunks, turrets, and logic tail)
                if(sliceStage == 3){
                    PerfCounter.buildingUpdate.beginPart();
                    boolean bDone = editor || parallelBuildings.stepSliced(Groups.build, buildingSliceCursor, deadlineNs, finishNow);
                    PerfCounter.buildingUpdate.endPart();
                    if(!bDone){
                        return false;
                    }
                    sliceStage = 4;
                    if(!finishNow && System.nanoTime() >= deadlineNs){
                        return false;
                    }
                }

                // Stage 4: Bullets + Collisions
                if(sliceStage == 4){
                    PerfCounter.bulletUpdate.beginPart();
                    if(!editor) parallelBullets.updateAndCollide(Groups.bullet);
                    PerfCounter.bulletUpdate.endPart();
                    sliceStage = 5;
                    if(!finishNow && System.nanoTime() >= deadlineNs){
                        return false;
                    }
                }

                // Stage 5: Final commit (effects, misc entities, afterGameUpdate, game state check)
                // If allowCommit is false (cross-tick start on a frame that already finished a tick), pause right here!
                if(!allowCommit){
                    return false;
                }

                PerfCounter.entityMisc.beginPart();
                parallelMisc.updateEffects(Groups.effect);
                if(!editor) parallelMisc.updateAll(Groups.all);
                PerfCounter.entityMisc.endPart();

                Events.fire(Trigger.afterGameUpdate);
                if(runStateCheckInTick){
                    checkGameState();
                }

                sliceStage = 0;
                buildingSliceCursor.reset();
                unitSliceSnap.size = 0;
                unitSliceIndex = 0;
                return true;
            }finally{
                Groups.draw.invalidateDrawGrid();
                PerfCounter.entityUpdate.endPart();
                executingSimSlice = false;
                Time.delta = prevDelta;
            }
        }

        @Override
        public void onTickCompleted(float simDelta60){
            renderInterpolator.captureCompletedTick(Time.time);
        }
    };

    private boolean stepUnitsSliced(boolean editor, long deadlineNs, boolean finishNow){
        if(editor){
            Groups.unit.update(u -> u.isPlayer() || u.spawnedByCore);
            return true;
        }
        var seq = Groups.unit.rawSeq();
        int total = seq.size;
        if(finishNow || (unitSliceIndex == 0 && MultiCoreConfig.useParallelUnits(total))){
            parallelUnits.update(Groups.unit);
            return true;
        }
        if(unitSliceIndex == 0){
            unitSliceSnap.size = 0;
            unitSliceSnap.ensureCapacity(total);
            System.arraycopy(seq.items, 0, unitSliceSnap.items, 0, total);
            unitSliceSnap.size = total;
        }
        Unit[] items = unitSliceSnap.items;
        int n = unitSliceSnap.size;
        while(unitSliceIndex < n){
            int end = Math.min(n, unitSliceIndex + 64);
            for(int i = unitSliceIndex; i < end; i++){
                Unit u = items[i];
                if(u != null && u.isAdded()){
                    mindustry.mod.ModFaultQuarantine.runUnitUpdate(u);
                }
                items[i] = null;
            }
            unitSliceIndex = end;
            if(!finishNow && unitSliceIndex < n && System.nanoTime() >= deadlineNs){
                return false;
            }
        }
        unitSliceSnap.size = 0;
        unitSliceIndex = 0;
        return true;
    }

    private void updateTeamAiAndRules(){
        for(TeamData data : state.teams.getActive()){
            var rules = data.team.rules();
            if(rules.fillItems && data.cores.size > 0){
                var core = data.cores.first();
                content.items().each(i -> {
                    if(i.isOnPlanet(Vars.state.getPlanet()) && !i.isHidden()){
                        core.items.set(i, core.getMaximumAccepted(i));
                    }
                });
            }
            if(rules.buildAi && !state.rules.pvp){
                if(data.buildAi == null) data.buildAi = new BaseBuilderAI(data);
                data.buildAi.update();
            }
            if(rules.rtsAi){
                if(data.rtsAi == null) data.rtsAi = new RtsAI(data);
                data.rtsAi.update();
            }
            if(rules.prebuildAi && !state.isEditor()){
                for(var core : data.cores){
                    var units = data.getUnits(((CoreBlock)core.block).unitType);
                    if(units == null || !units.contains(u -> u.flag == core.pos())){
                        Unit unit = ((CoreBlock)core.block).unitType.spawn(core, data.team);
                        unit.flag = core.pos();
                        unit.add();
                        Units.notifyUnitSpawn(unit);
                        Fx.spawn.at(unit);
                    }
                }
            }
        }
    }

    @Override
    public void update(){
        PerfCounter.frame.end();
        PerfCounter.frame.begin();

        PerfCounter.stateUpdate.begin();

        Events.fire(Trigger.update);
        universe.updateGlobal();

        if(Core.settings.modified() && !state.isPlaying()){
            netServer.admins.forceSave();
            Core.settings.forceSave();
        }

        boolean runStateCheck = !net.client() && !world.isInvalidMap() && !state.isEditor() && state.rules.canGameOver;

        if(state.isGame()){
            if(!net.client()){
                state.enemies = Groups.unit.count(u -> u.team() == state.rules.waveTeam && u.isEnemy());
            }

            if(!state.isPaused()){
                if(lastUpdateWasPaused){
                    lastUpdateWasPaused = false;
                    // Fresh frame clock after unpause so we don't accumulate paused wall-clock time
                    tickPacer.reset();
                    renderInterpolator.captureCompletedTick(Time.time);
                }

                if(!headless && !state.isEditor() && !net.active() && tickPacer.isCapped()){
                    // Keep Time.delta fresh for Control / Renderer / UI at true native render FPS while slicing
                    float rawDelta = Core.graphics.getDeltaTime();
                    float frameDelta60 = (Float.isNaN(rawDelta) || Float.isInfinite(rawDelta)) ? 1f : Mathf.clamp(rawDelta * 60f, 0.0001f, maxDeltaClient);
                    Time.delta = frameDelta60;

                    runStateCheckInTick = runStateCheck;
                    tickPacer.updateFrame(System.nanoTime(), frameDelta60, tickStepper);
                    // Commit exactly one per-frame sample for each sliced stage counter (0 if that stage didn't run on this frame)
                    PerfCounter.entityUpdate.finishParts();
                    PerfCounter.entityMisc.finishParts();
                    PerfCounter.unitUpdate.finishParts();
                    PerfCounter.powerUpdate.finishParts();
                    PerfCounter.buildingUpdate.finishParts();
                    PerfCounter.bulletUpdate.finishParts();
                }else{
                    // Uncapped (default), headless, editor, or multiplayer -> exact untouched vanilla 1:1 path
                    if(tickPacer.isTickInFlight()){
                        flushTimeSlicing();
                    }
                    Events.fire(Trigger.beforeGameUpdate);

                    float delta = Core.graphics.getDeltaTime();
                    state.tick += Float.isNaN(delta) || Float.isInfinite(delta) ? 0f : delta * 60f;
                    state.updateId ++;
                    state.teams.updateTeamStats();
                    MapPreviewLoader.checkPreviews();

                    if(state.rules.fog){
                        fogControl.update();
                    }

                    if(state.isCampaign()){
                        state.rules.sector.info.update();
                    }

                    if(state.isCampaign()){
                        universe.update();
                    }
                    Time.update();

                    logicVars.update();

                    //weather is serverside
                    if(!net.client() && !state.isEditor()){
                        updateWeather();
                        updateTeamAiAndRules();
                    }

                    if(!state.isEditor()){
                        state.rules.objectives.update();
                    }

                    if(state.rules.waves && state.rules.waveTimer && !state.gameOver){
                        if(!isWaitingWave()){
                            state.wavetime = Math.max(state.wavetime - Time.delta, 0);
                        }
                    }

                    if(!net.client() && state.wavetime <= 0 && state.rules.waves){
                        runWave();
                    }

                    //apply weather attributes
                    state.envAttrs.clear();
                    state.envAttrs.add(state.rules.attributes);
                    Groups.weather.each(w -> state.envAttrs.add(w.weather.attrs, w.opacity));

                    updateEntities();

                    Events.fire(Trigger.afterGameUpdate);
                    if(runStateCheck){
                        checkGameState();
                    }
                }
            }else{
                if(!lastUpdateWasPaused){
                    lastUpdateWasPaused = true;
                    flushTimeSlicing();
                    renderInterpolator.captureCompletedTick(Time.time);
                }
                if(runStateCheck){
                    checkGameState();
                }
            }
        }else if(netServer.isWaitingForPlayers() && runStateCheck){
            checkGameState();
        }

        PerfCounter.stateUpdate.end(PerfCounter.entityUpdate.currentFrameValueNs());
    }

    /** @return whether the wave timer is paused due to enemies */
    public boolean isWaitingWave(){
        return (state.rules.waitEnemies || (state.wave >= state.rules.winWave && state.rules.winWave > 0)) && state.enemies > 0;
    }
}
