package mindustry.graphics;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.ctype.*;
import mindustry.entities.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.world.blocks.defense.turrets.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.logic.*;
import mindustry.world.blocks.payloads.*;
import mindustry.world.blocks.production.*;
import mindustry.world.blocks.units.*;

/**
 * Core-integrated battlefield overlays rendered at {@code Layer.overlayUI - 1f}:
 * unit HP/shield bars & status timers, turret ranges & production progress bars,
 * and hovered logic processor link/unit inspector.
 */
public final class ForkOverlayRenderer{
    private static final String[] SEC_STRINGS = new String[121];
    static{
        for(int i = 0; i < SEC_STRINGS.length; i++){
            SEC_STRINGS[i] = i + "s";
        }
    }

    private static Team curPlayerTeam = Team.sharded;
    private static boolean curShowAllUnitBars;
    private static boolean curUseFog;
    private static final Seq<mindustry.world.Block> cachedDriverBlocks = new Seq<>();
    private static int cachedDriverBlockCount = -1;

    // Deferred status timer text queue to avoid atlas <-> font SpriteBatch texture flushes per unit
    private static String[] statusLabelText = new String[128];
    private static float[] statusLabelX = new float[128];
    private static float[] statusLabelY = new float[128];
    private static int statusLabelCount = 0;

    private static void queueStatusLabel(String text, float x, float y){
        if(statusLabelCount >= statusLabelText.length){
            int next = statusLabelText.length * 2;
            statusLabelText = java.util.Arrays.copyOf(statusLabelText, next);
            statusLabelX = java.util.Arrays.copyOf(statusLabelX, next);
            statusLabelY = java.util.Arrays.copyOf(statusLabelY, next);
        }
        statusLabelText[statusLabelCount] = text;
        statusLabelX[statusLabelCount] = x;
        statusLabelY[statusLabelCount] = y;
        statusLabelCount++;
    }

    private static void flushStatusLabels(){
        if(statusLabelCount == 0) return;
        Font font = Fonts.outline;
        if(font != null){
            Font.FontData data = font.getData();
            boolean prevInt = font.usesIntegerPositions();
            float prevScaleX = data.scaleX;
            float prevScaleY = data.scaleY;

            font.setUseIntegerPositions(false);
            data.setScale(0.16f);
            font.setColor(Pal.lightishGray);
            for(int i = 0; i < statusLabelCount; i++){
                font.draw(statusLabelText[i], statusLabelX[i], statusLabelY[i], 0f, Align.center, false);
                statusLabelText[i] = null;
            }

            data.setScale(prevScaleX, prevScaleY);
            font.setUseIntegerPositions(prevInt);
            font.setColor(Color.white);
        }else{
            for(int i = 0; i < statusLabelCount; i++){
                statusLabelText[i] = null;
            }
        }
        statusLabelCount = 0;
    }

    private static final Cons<Unit> unitOverlayDrawer = u -> {
        if(u == null || !u.isValid()) return;
        float pad = Math.max(8f, u.hitSize);
        if(!Tmp.r1.overlaps(u.x - pad, u.y - pad, pad * 2f, pad * 2f)) return;
        if(curUseFog && u.inFogTo(curPlayerTeam)) return;

        if(ForkQoL.unitBars && (curShowAllUnitBars || u.damaged() || u.shield > 0.1f)){
            float bw = Math.max(12f, u.hitSize * 1.15f);
            float bh = 2.2f;
            float bx = u.x;
            float by = u.y + u.hitSize * 0.65f + 4f;

            Draw.color(0f, 0f, 0f, 0.55f);
            Fill.rect(bx, by, bw + 1.5f, bh + 1.5f);

            float hpFrac = Mathf.clamp(u.healthf());
            Draw.color(u.team.color);
            Fill.rect(bx - (bw * (1f - hpFrac)) * 0.5f, by, bw * hpFrac, bh);

            if(u.shield > 0.1f){
                float sFrac = Mathf.clamp(u.shield / Math.max(1f, u.maxHealth));
                float sy = by + bh + 1.4f;
                Draw.color(0f, 0f, 0f, 0.45f);
                Fill.rect(bx, sy, bw + 1f, 2f);
                Draw.color(Pal.shield);
                Fill.rect(bx - (bw * (1f - sFrac)) * 0.5f, sy, bw * sFrac, 1.4f);
            }
        }

        if(ForkQoL.unitStatusTimers){
            Bits bits = u.statusBits();
            if(bits != null && !bits.isEmpty()){
                float baseY = u.y + u.hitSize * 0.65f + (ForkQoL.unitBars ? 10f : 4f);
                float curX = u.x - Math.min(18f, u.hitSize * 0.5f);
                int shown = 0;

                for(int id = bits.nextSetBit(0); id >= 0 && shown < 5; id = bits.nextSetBit(id + 1)){
                    StatusEffect fx = Vars.content.getByID(ContentType.status, id);
                    if(fx == null || fx == StatusEffects.none || !fx.show) continue;
                    float dur = u.getDuration(fx);
                    if(dur <= 0f) continue;

                    Draw.color();
                    if(fx.uiIcon != null){
                        Draw.rect(fx.uiIcon, curX, baseY, 6f, 6f);
                    }
                    if(dur < 360000f && Fonts.outline != null){
                        int sec = Mathf.ceil(dur / 60f);
                        String label = (sec >= 0 && sec < SEC_STRINGS.length) ? SEC_STRINGS[sec] : sec + "s";
                        queueStatusLabel(label, curX, baseY - 3.5f);
                    }
                    curX += 8.5f;
                    shown++;
                }
            }
        }
    };

    private static final Cons<Building> turretOverlayDrawer = b -> {
        if(!(b instanceof BaseTurret.BaseTurretBuild tb)) return;
        float range = tb.range();
        if(range <= 0f || !Tmp.r1.overlaps(tb.x - range, tb.y - range, range * 2f, range * 2f)) return;
        if(curUseFog && tb.inFogTo(curPlayerTeam)) return;
        float op = ForkQoL.rangeOpacity;
        Lines.stroke(2.4f);
        Draw.color(Pal.gray, 0.24f * op);
        Lines.dashCircle(tb.x, tb.y, range);
        Lines.stroke(1.1f);
        Draw.color(tb.team.color, 0.55f * op);
        Lines.dashCircle(tb.x, tb.y, range);
    };

    private static final Cons<Building> progressOverlayDrawer = b -> {
        if(b == null || !Tmp.r1.contains(b.x, b.y)) return;
        if(curUseFog && b.inFogTo(curPlayerTeam)) return;
        float prog = -1f;
        if(b instanceof GenericCrafter.GenericCrafterBuild gc){
            prog = gc.progress();
        }else if(b instanceof UnitFactory.UnitFactoryBuild uf){
            prog = uf.fraction();
        }else if(b instanceof Reconstructor.ReconstructorBuild rb){
            prog = rb.fraction();
        }

        if(prog > 0.001f && prog < 0.999f){
            float bw = Math.max(8f, b.block.size * Vars.tilesize * 0.78f);
            float bh = 1.8f;
            float by = b.y - b.block.size * Vars.tilesize * 0.40f;
            Draw.color(0f, 0f, 0f, 0.5f);
            Fill.rect(b.x, by, bw + 1.2f, bh + 1.2f);
            Draw.color(Pal.accent, 0.9f);
            Fill.rect(b.x - (bw * (1f - prog)) * 0.5f, by, bw * prog, bh);
        }
    };

    private ForkOverlayRenderer(){
    }

    public static void draw(){
        if(Vars.headless || !Vars.state.isGame() || !ForkQoL.hasAnyWorldOverlay()) return;
        if(Core.camera == null) return;

        Core.camera.bounds(Tmp.r1);
        Team playerTeam = Vars.player != null ? Vars.player.team() : Team.sharded;
        curPlayerTeam = playerTeam;
        curShowAllUnitBars = Vars.renderer != null && Vars.renderer.camerascale >= 2.5f;
        curUseFog = Vars.state.rules != null && Vars.state.rules.fog;
        boolean showBuildProgress = ForkQoL.buildProgress && Vars.renderer != null && Vars.renderer.camerascale >= 2.0f;

        if(ForkQoL.unitBars || ForkQoL.unitStatusTimers){
            statusLabelCount = 0;
            Units.nearby(Tmp.r1.x - 48f, Tmp.r1.y - 48f, Tmp.r1.width + 96f, Tmp.r1.height + 96f, unitOverlayDrawer);
            flushStatusLabels();
        }

        if(ForkQoL.turretRanges || ForkQoL.enemyTurretRanges || showBuildProgress){
            drawBuildingOverlays(playerTeam, showBuildProgress);
        }

        if(ForkQoL.driverLines){
            drawAlwaysOnDriverLines(playerTeam);
        }

        if(ForkQoL.logicLinks){
            drawHoveredLogicLinks(playerTeam);
        }

        if(RangeViewerOverlay.isActive()){
            RangeViewerOverlay.draw(playerTeam, curUseFog);
        }

        Draw.reset();
    }

    private static void drawBuildingOverlays(Team playerTeam, boolean showBuildProgress){
        var present = Vars.state.teams.present;
        for(int t = 0; t < present.size; t++){
            var td = present.get(t);
            if(td == null || td.buildings.isEmpty()) continue;

            boolean isAlly = td.team == playerTeam;
            boolean wantTurret = isAlly ? ForkQoL.turretRanges : ForkQoL.enemyTurretRanges;
            if(!wantTurret && !showBuildProgress) continue;

            if(wantTurret){
                if(td.turretTree != null){
                    float pad = RangeViewerOverlay.maxKnownTurretRange();
                    td.turretTree.intersect(Tmp.r1.x - pad, Tmp.r1.y - pad, Tmp.r1.width + pad * 2f, Tmp.r1.height + pad * 2f, turretOverlayDrawer);
                }else{
                    var builds = td.buildings;
                    for(int i = 0; i < builds.size; i++){
                        turretOverlayDrawer.get(builds.get(i));
                    }
                }
            }

            if(showBuildProgress){
                if(td.buildingTree != null){
                    td.buildingTree.intersect(Tmp.r1.x, Tmp.r1.y, Tmp.r1.width, Tmp.r1.height, progressOverlayDrawer);
                }else{
                    var builds = td.buildings;
                    for(int i = 0; i < builds.size; i++){
                        progressOverlayDrawer.get(builds.get(i));
                    }
                }
            }
        }
    }

    private static void ensureDriverBlocksCached(){
        if(Vars.content == null) return;
        Seq<mindustry.world.Block> all = Vars.content.blocks();
        if(all.size == cachedDriverBlockCount) return;
        cachedDriverBlockCount = all.size;
        cachedDriverBlocks.clear();
        for(int i = 0; i < all.size; i++){
            mindustry.world.Block b = all.get(i);
            if(b instanceof MassDriver || b instanceof PayloadMassDriver){
                cachedDriverBlocks.add(b);
            }
        }
    }

    private static void drawAlwaysOnDriverLines(Team playerTeam){
        ensureDriverBlocksCached();
        if(cachedDriverBlocks.isEmpty() || Vars.state == null || Vars.state.teams == null) return;

        Building configured = (Vars.control != null && Vars.control.input != null && Vars.control.input.config.isShown())
            ? Vars.control.input.config.getSelected()
            : null;
        float alpha = Mathf.clamp(0.72f * ForkQoL.rangeOpacity, 0.15f, 1f);

        var present = Vars.state.teams.present;
        for(int t = 0; t < present.size; t++){
            var td = present.get(t);
            if(td == null || td.buildings.isEmpty()) continue;

            for(int bi = 0; bi < cachedDriverBlocks.size; bi++){
                var drivers = td.getBuildings(cachedDriverBlocks.get(bi));
                if(drivers == null || drivers.isEmpty()) continue;

                for(int i = 0; i < drivers.size; i++){
                    Building driver = drivers.get(i);
                    if(driver == null || !driver.isValid()) continue;

                    Building target = null;
                    if(driver instanceof MassDriver.MassDriverBuild md){
                        target = md.linkedBuilding();
                    }else if(driver instanceof PayloadMassDriver.PayloadDriverBuild pmd){
                        target = pmd.linkedBuilding();
                    }
                    if(target == null || !target.isValid()) continue;
                    if(driver == configured || target == configured) continue;
                    if(curUseFog && driver.inFogTo(playerTeam) && target.inFogTo(playerTeam)) continue;

                    float minX = Math.min(driver.x, target.x) - 8f;
                    float minY = Math.min(driver.y, target.y) - 8f;
                    float maxX = Math.max(driver.x, target.x) + 8f;
                    float maxY = Math.max(driver.y, target.y) + 8f;
                    if(!Tmp.r1.overlaps(minX, minY, maxX - minX, maxY - minY)) continue;

                    float padStart = driver.block.size * Vars.tilesize * 0.5f + 2f;
                    float padEnd = target.block.size * Vars.tilesize * 0.5f + 2f;
                    Color base = driver.team == playerTeam ? Pal.accent : driver.team.color;
                    Color lineCol = Tmp.c2.set(base).a(alpha);
                    Drawf.flowingDashLine(lineCol, driver.x, driver.y, target.x, target.y, padStart, padEnd, 5f, 5f, 14f, 3.4f);
                }
            }
        }
    }

    private static void drawHoveredLogicLinks(Team playerTeam){
        if(Vars.world == null || Core.input == null) return;
        Building hovered = Vars.world.buildWorld(Core.input.mouseWorldX(), Core.input.mouseWorldY());
        if(!(hovered instanceof LogicBlock.LogicBuild lb) || lb.inFogTo(playerTeam)) return;

        Draw.color(Pal.logicBlocks, 0.5f);
        Lines.stroke(1.2f);
        Lines.dashCircle(lb.x, lb.y, lb.range());

        for(int i = 0; i < lb.links.size; i++){
            LogicBlock.LogicLink link = lb.links.get(i);
            if(link == null || !link.valid) continue;
            Building target = Vars.world.build(link.x, link.y);
            if(target == null || target.inFogTo(playerTeam)) continue;

            Draw.color(Pal.logicBlocks, 0.85f);
            Lines.stroke(1.2f);
            Lines.dashLine(lb.x, lb.y, target.x, target.y, Math.max(4, (int)(Mathf.dst(lb.x, lb.y, target.x, target.y) / 10f)));
            Drawf.square(target.x, target.y, target.hitSize() * 0.55f, Pal.logicBlocks);

            if(link.name != null && !link.name.isEmpty() && Fonts.outline != null){
                drawTinyText(link.name, target.x, target.y + target.hitSize() * 0.55f + 4f, Pal.logicBlocks, 0.22f);
            }
        }

        if(lb.executor != null && lb.executor.unit != null && lb.executor.unit.obj() instanceof Unit bound
            && bound.isValid() && !bound.inFogTo(playerTeam)){
            float pulse = 0.5f + 0.5f * Mathf.absin(Time.time, 6f, 1f);
            Draw.color(Pal.logicUnits, pulse);
            Lines.stroke(1.4f);
            Lines.line(lb.x, lb.y, bound.x, bound.y);
            Drawf.circles(bound.x, bound.y, Math.max(6f, bound.hitSize * 0.75f), Pal.logicUnits);
        }
    }

    private static void drawTinyText(String text, float x, float y, Color color, float scale){
        Font font = Fonts.outline;
        Font.FontData data = font.getData();
        boolean prevInt = font.usesIntegerPositions();
        float prevScaleX = data.scaleX;
        float prevScaleY = data.scaleY;

        font.setUseIntegerPositions(false);
        data.setScale(scale);
        font.setColor(color);
        font.draw(text, x, y, 0f, Align.center, false);

        data.setScale(prevScaleX, prevScaleY);
        font.setUseIntegerPositions(prevInt);
        font.setColor(Color.white);
    }
}
