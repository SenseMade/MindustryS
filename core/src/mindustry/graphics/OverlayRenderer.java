package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.ai.types.*;
import mindustry.core.*;
import mindustry.entities.*;
import mindustry.game.EventType.*;
import mindustry.game.*;
import mindustry.game.Teams.*;
import mindustry.gen.*;
import mindustry.input.*;
import mindustry.ui.*;
import mindustry.world.*;
import mindustry.world.blocks.storage.CoreBlock.*;

import static mindustry.Vars.*;

public class OverlayRenderer{
    private static final float indicatorLength = 14f;
    private static final float spawnerMargin = tilesize*11f;
    private static final Rect rect = new Rect();

    private float buildFade, unitFade;
    private Sized lastSelect;
    private Seq<CoreEdge> cedges = new Seq<>();
    private boolean updatedCores;

    public OverlayRenderer(){
        Events.on(WorldLoadEvent.class, e -> {
            updatedCores = true;
        });

        Events.on(CoreChangeEvent.class, e -> {
            updatedCores = true;
        });
    }

    private void updateCoreEdges(){
        if(!updatedCores){
            return;
        }

        updatedCores = false;
        cedges.clear();

        Seq<Vec2> pos = new Seq<>();
        Seq<CoreBuild> teams = new Seq<>();
        for(TeamData data : state.teams.active){
            if(!data.team.rules().protectCores){
                continue;
            }

            for(CoreBuild b : data.cores){
                teams.add(b);
                pos.add(new Vec2(b.x, b.y));
            }
        }

        if(pos.isEmpty()){
            return;
        }

        //if this is laggy, it could be shoved in another thread.
        var result = Voronoi.generate(pos.toArray(Vec2.class), 0, world.unitWidth(), 0, world.unitHeight());
        for(var edge : result){
            cedges.add(new CoreEdge(edge.x1, edge.y1, edge.x2, edge.y2, teams.get(edge.site1).team, teams.get(edge.site2).team));
        }
    }

    public void drawStampSpectatedHighlight(){
        Displayable target = ui != null && ui.hudfrag != null && ui.hudfrag.blockfrag != null
            ? ui.hudfrag.blockfrag.stampSpectatedTarget() : null;
        if(!mindustry.ui.fragments.PlacementFragment.shouldHighlightSpectated(target)) return;

        float pulse = 0.5f + 0.5f * Mathf.sin(Time.globalTime * 0.25f);
        Draw.reset();

        if(target instanceof Building b){
            float half = b.block.size * tilesize / 2f;
            float x0 = b.x - half, x1 = b.x + half;
            float y0 = b.y - half, y1 = b.y + half;
            float glow = 2.6f + 0.8f * pulse;

            Draw.z(Layer.overlayUI);
            Draw.blend(Blending.additive);
            drawOutwardHalo(x0, y0, x1, y1, glow, 0.32f + 0.12f * pulse);
            drawOutwardHalo(x0, y0, x1, y1, glow * 0.45f, 0.28f + 0.10f * pulse);
            Draw.blend();

            float rim = 0.75f;
            float r = half + rim * 0.5f;
            Lines.stroke(rim);
            Draw.color(Pal.accent, 0.85f + 0.15f * pulse);
            Lines.rect(b.x - r, b.y - r, r * 2f, r * 2f);
            Draw.reset();
        }else if(target instanceof Unit u){
            TextureRegion icon = u.type.fullIcon.found() ? u.type.fullIcon : u.type.region;
            if(icon == null || !icon.found()) return;

            float baseZ = u.elevation > 0.5f ? u.type.flyingLayer : u.type.groundLayer;
            float rot = u.rotation - 90f;
            Draw.z(baseZ - 0.009f);

            // Outer soft additive silhouette glow
            float outerOff = 2.0f + pulse * 0.7f;
            Draw.blend(Blending.additive);
            Draw.mixcol(Pal.accent, 1f);
            Draw.color(Pal.accent, 0.18f + 0.10f * pulse);
            for(int i = 0; i < 8; i++){
                float ang = i * 45f;
                Draw.rect(icon, u.x + Angles.trnsx(ang, outerOff), u.y + Angles.trnsy(ang, outerOff), rot);
            }

            // Crisp bright inner silhouette outline
            float innerOff = 1.15f;
            Draw.blend();
            Draw.mixcol(Pal.accent, 1f);
            Draw.color(Pal.accent, 0.80f + 0.20f * pulse);
            for(int i = 0; i < 8; i++){
                float ang = i * 45f;
                Draw.rect(icon, u.x + Angles.trnsx(ang, innerOff), u.y + Angles.trnsy(ang, innerOff), rot);
            }
            Draw.reset();
        }
    }

    private static void drawOutwardHalo(float x0, float y0, float x1, float y1, float spread, float innerAlpha){
        float innerCol = Tmp.c1.set(Pal.accent).a(innerAlpha).toFloatBits();
        float outerCol = Tmp.c2.set(Pal.accent).a(0f).toFloatBits();
        float ox0 = x0 - spread, ox1 = x1 + spread, oy0 = y0 - spread, oy1 = y1 + spread;

        Fill.quad(x0, y0, innerCol, x1, y0, innerCol, ox1, oy0, outerCol, ox0, oy0, outerCol);
        Fill.quad(x1, y0, innerCol, x1, y1, innerCol, ox1, oy1, outerCol, ox1, oy0, outerCol);
        Fill.quad(x1, y1, innerCol, x0, y1, innerCol, ox0, oy1, outerCol, ox1, oy1, outerCol);
        Fill.quad(x0, y1, innerCol, x0, y0, innerCol, ox0, oy0, outerCol, ox0, oy1, outerCol);
    }

    public void drawBottom(){
        InputHandler input = control.input;

        if(renderer.showOtherBuildPlans){
            input.drawOtherBuildPlans();
        }

        if(player.dead()) return;

        if(player.isBuilder()){
            input.drawBuildPlans();
        }

        input.drawBottom();
    }

    public void drawTop(){

        if(!player.dead() && ui.hudfrag.shown()){
            if(Core.settings.getBool("playerindicators")){
                for(Player player : Groups.player){
                    if(Vars.player != player && Vars.player.team() == player.team()){
                        if(!rect.setSize(Core.camera.width * 0.9f, Core.camera.height * 0.9f)
                        .setCenter(Core.camera.position.x, Core.camera.position.y).contains(player.x, player.y)){

                            Tmp.v1.set(player).sub(Vars.player).setLength(indicatorLength);

                            Lines.stroke(2f, Vars.player.team().color);
                            Lines.lineAngle(Vars.player.x + Tmp.v1.x, Vars.player.y + Tmp.v1.y, Tmp.v1.angle(), 4f);
                            Draw.reset();
                        }
                    }
                }
            }

            if(Core.settings.getBool("indicators") && !state.rules.fog){
                Groups.unit.each(unit -> {
                    if(!unit.isLocal() && unit.team != player.team() && !rect.setSize(Core.camera.width * 0.9f, Core.camera.height * 0.9f)
                    .setCenter(Core.camera.position.x, Core.camera.position.y).contains(unit.x, unit.y)){
                        Tmp.v1.set(unit.x, unit.y).sub(player).setLength(indicatorLength);

                        Lines.stroke(1f, unit.team().color);
                        Lines.lineAngle(player.x + Tmp.v1.x, player.y + Tmp.v1.y, Tmp.v1.angle(), 3f);
                        Draw.reset();
                    }
                });
            }
        }

        InputHandler input = control.input;

        Sized select = input.selectedUnit();
        if(select == null) select = input.selectedControlBuild();
        if(!Core.input.keyDown(Binding.control) || !state.rules.possessionAllowed) select = null;

        unitFade = Mathf.lerpDelta(unitFade, Mathf.num(select != null), 0.1f);

        if(select != null) lastSelect = select;
        if(select == null) select = lastSelect;
        if(select != null && (!(select instanceof Unitc u) || u.isAI())){
            Draw.mixcol(Pal.accent, 1f);
            Draw.alpha(unitFade);
            Building build = (select instanceof BlockUnitc b ? b.tile() : select instanceof Building b ? b : null);
            TextureRegion region = build != null ? build.block.fullIcon : Core.atlas.white();

            if(select instanceof BlockUnitc){
                Draw.rect(region, select.getX(), select.getY());
            }

            for(int i = 0; i < 4; i++){
                float rot = i * 90f + 45f + (-Time.time) % 360f;
                float length = select.hitSize() * 1.5f + (unitFade * 2.5f);
                Draw.rect("select-arrow", select.getX() + Angles.trnsx(rot, length), select.getY() + Angles.trnsy(rot, length), length / 1.9f, length / 1.9f, rot - 135f);
            }

            Draw.reset();
        }

        //draw config selected block
        if(input.config.isShown()){
            Building tile = input.config.getSelected();
            tile.drawConfigure();
        }

        if(!player.dead()) input.drawTop();
        input.drawUnitSelection();

        if(player.dead()) return; //dead players don't draw

        buildFade = Mathf.lerpDelta(buildFade, input.isPlacing() || input.isUsingSchematic() ? 1f : 0f, 0.06f);

        Draw.reset();
        Lines.stroke(buildFade * 2f);

        if(buildFade > 0.005f){
            if(state.rules.polygonCoreProtection){
                updateCoreEdges();
                Draw.color(Pal.accent);

                for(int i = 0; i < 2; i++){
                    float offset = (i == 0 ? -2f : 0f);
                    for(CoreEdge edge : cedges){
                        Team displayed = edge.displayed();
                        if(displayed != null){
                            Draw.color(i == 0 ? Color.darkGray : Tmp.c1.set(displayed.color).lerp(Pal.accent, Mathf.absin(Time.time, 10f, 0.2f)));
                            Lines.line(edge.x1, edge.y1 + offset, edge.x2, edge.y2 + offset);
                        }
                    }
                }

                Draw.color();
            }else{
                state.teams.eachEnemyCore(player.team(), core -> {
                    //it must be clear that there is a core here.
                    float br = state.rules.buildRadius(core.team);
                    if(/*core.wasVisible && */br > 0f && Core.camera.bounds(Tmp.r1).overlaps(Tmp.r2.setCentered(core.x, core.y, br * 2f))){
                        Draw.color(Color.darkGray);
                        Lines.circle(core.x, core.y - 2,br);
                        Draw.color(Pal.accent, core.team.color, 0.5f + Mathf.absin(Time.time, 10f, 0.5f));
                        Lines.circle(core.x, core.y, br);
                    }
                });
            }
        }

        Lines.stroke(2f);
        Draw.color(Color.gray, Color.lightGray, Mathf.absin(Time.time, 8f, 1f));

        if(state.hasSpawns()){
            for(Tile tile : spawner.getSpawns()){
                if(tile.within(player.x, player.y, state.rules.dropZoneRadius + spawnerMargin)){
                    Draw.alpha(Mathf.clamp(1f - (player.dst(tile) - state.rules.dropZoneRadius) / spawnerMargin));
                    Lines.dashCircle(tile.worldx(), tile.worldy(), state.rules.dropZoneRadius);
                }
            }
        }

        Draw.reset();

        boolean hoveringUnit = ui != null && ui.hudfrag != null && ui.hudfrag.blockfrag != null && ui.hudfrag.blockfrag.hover() instanceof Unit;

        //draw selected block
        if(input.block == null && !Core.scene.hasMouse()){
            Vec2 vec = Core.input.mouseWorld(input.getMouseX(), input.getMouseY());
            Building build = world.buildWorld(vec.x, vec.y);
            boolean isAlly = build != null && build.team == player.team();
            boolean showEnemySelect = ForkQoL.shouldDrawEnemySelect(build, player.team(), hoveringUnit);

            if(isAlly || showEnemySelect){
                build.drawSelect();
                if(!build.enabled && build.block.drawDisabled){
                   build.drawDisabled();
                }

                if(isAlly && Core.input.keyDown(Binding.rotatePlaced) && build.block.rotate && build.block.quickRotate && build.interactable(player.team())){
                    control.input.drawArrow(build.block, build.tileX(), build.tileY(), build.rotation, true);
                    Draw.color(Pal.accent, 0.3f + Mathf.absin(4f, 0.2f));
                    Fill.square(build.x, build.y, build.block.size * tilesize/2f);
                    Draw.color();
                }
            }
        }

        input.drawOverSelect();

        if(hoveringUnit && ui.hudfrag.blockfrag.hover() instanceof Unit unit){
            if(ForkQoL.shouldDrawEnemyUnitRange(unit, player.team())){
                Drawf.dashCircle(unit.x, unit.y, unit.range(), unit.team.color);
            }
            if(unit.controller() instanceof LogicAI ai && ai.controller != null && ai.controller.isValid() && (state.isEditor() || !ai.controller.block.privileged)){
                var build = ai.controller;
                Drawf.square(build.x, build.y, build.block.size * tilesize/2f + 2f);
                if(!unit.within(build, unit.hitSize * 2f)){
                    Drawf.arrow(unit.x, unit.y, build.x, build.y, unit.hitSize *2f, 4f);
                }
            }
        }

        //draw selection overlay when dropping item
        if(input.isDroppingItem()){
            Vec2 v = Core.input.mouseWorld(input.getMouseX(), input.getMouseY());
            float size = 8;
            Draw.rect(player.unit().item().fullIcon, v.x, v.y, size, size);
            Draw.color(Pal.accent);
            Lines.circle(v.x, v.y, 6 + Mathf.absin(Time.time, 5f, 1f));
            Draw.reset();

            Building build = world.buildWorld(v.x, v.y);
            if(input.canDropItem() && build != null && build.interactable(player.team()) && build.acceptStack(player.unit().item(), player.unit().stack.amount, player.unit()) > 0 && player.within(build, itemTransferRange) &&
                input.canDepositItem(build)){

                boolean invalid = !build.allowDeposit();

                Lines.stroke(3f, Pal.gray);
                Lines.square(build.x, build.y, build.block.size * tilesize / 2f + 3 + Mathf.absin(Time.time, 5f, 1f));
                Lines.stroke(1f, invalid ? Pal.remove : Pal.place);
                Lines.square(build.x, build.y, build.block.size * tilesize / 2f + 2 + Mathf.absin(Time.time, 5f, 1f));
                Draw.reset();

                if(invalid){
                    build.block.drawPlaceText(Core.bundle.get("bar.onlycoredeposit"), build.tileX(), build.tileY(), false);
                }
            }
        }
    }

    public void checkApplySelection(Unit u){
        if(unitFade > 0.001f && lastSelect == u){
            Color prev = Draw.getMixColor();
            Draw.mixcol(prev.a > 0.001f ? prev.lerp(Pal.accent, unitFade) : Pal.accent, Math.max(unitFade, prev.a));
        }
    }

    private static class CoreEdge{
        float x1, y1, x2, y2;
        Team t1, t2;

        public CoreEdge(float x1, float y1, float x2, float y2, Team t1, Team t2){
            this.x1 = x1;
            this.y1 = y1;
            this.x2 = x2;
            this.y2 = y2;
            this.t1 = t1;
            this.t2 = t2;
        }

        @Nullable
        Team displayed(){
            return
                t1 == t2 ? null :
                t1 == player.team() ? t2 :
                t2 == player.team() ? t1 :
                t2.id == 0 ? t1 :
                t1.id < t2.id && t1.id != 0 ? t1 : t2;
        }
    }
}
