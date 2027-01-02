package mindustry.ui.fragments;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.actions.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.world.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.logic.*;
import mindustry.world.blocks.payloads.*;
import mindustry.world.blocks.power.*;

import static mindustry.Vars.*;

public class BlockConfigFragment{
    public static final float PRESS_RELEASE_JITTER_PX = 5f;

    public enum LinkPreviewKind{
        none,
        link,
        unlink
    }

    Table table = new Table(){
        @Override
        public void draw(){
            super.draw();
            drawPressReleaseMenuHover();
        }
    };
    Building selected;
    private @Nullable Building pressReleaseBuild;
    private float pressStartX, pressStartY;

    public void build(Group parent){
        table.visible = false;
        parent.addChild(table);

        Events.on(ResetEvent.class, e -> forceHide());
    }

    public void forceHide(){
        cancelPressRelease();
        table.visible = false;
        selected = null;
    }

    public boolean isShown(){
        return table.visible && selected != null;
    }

    public Building getSelected(){
        return selected;
    }

    public void beginPressRelease(Building build, float stageX, float stageY){
        if(build == null || !ForkQoL.pressReleaseConfig){
            pressReleaseBuild = null;
            return;
        }
        pressReleaseBuild = build;
        pressStartX = stageX;
        pressStartY = stageY;
    }

    public void cancelPressRelease(){
        pressReleaseBuild = null;
    }

    public boolean isPressReleaseActive(){
        return pressReleaseBuild != null && isShown() && selected == pressReleaseBuild;
    }

    public @Nullable Element hitConfigElement(float stageX, float stageY){
        if(!isShown() || !table.visible || !table.hasChildren()) return null;
        float prevScaleX = table.scaleX, prevScaleY = table.scaleY;
        try{
            if(prevScaleX < 0.99f) table.scaleX = 1f;
            if(prevScaleY < 0.99f) table.scaleY = 1f;
            Vec2 local = table.stageToLocalCoordinates(Tmp.v1.set(stageX, stageY));
            return table.hit(local.x, local.y, true);
        }finally{
            table.scaleX = prevScaleX;
            table.scaleY = prevScaleY;
        }
    }

    public static @Nullable Button findClickableButton(@Nullable Element hit, @Nullable Element stopAt){
        Element cur = hit;
        while(cur != null && cur != stopAt){
            if(cur instanceof Button btn) return btn;
            cur = cur.parent;
        }
        return null;
    }

    public static @Nullable TextField findTextField(@Nullable Element hit, @Nullable Element stopAt){
        Element cur = hit;
        while(cur != null && cur != stopAt){
            if(cur instanceof TextField tf) return tf;
            cur = cur.parent;
        }
        return null;
    }

    /** Resolves the interactive popup menu target (enabled button or text field) under the given stage coordinates. */
    public @Nullable Element findHoveredMenuTarget(float stageX, float stageY){
        Element hit = hitConfigElement(stageX, stageY);
        if(hit == null) return null;
        TextField tf = findTextField(hit, table);
        if(tf != null){
            return tf.isDisabled() ? null : tf;
        }
        Button btn = findClickableButton(hit, table);
        if(btn != null){
            return btn.isDisabled() ? null : btn;
        }
        return null;
    }

    private void playConfigSound(@Nullable Building origin){
        if(headless || origin == null || origin.block == null || origin.block.configureSound == null) return;
        if(control != null && control.sound != null){
            origin.block.configureSound.at(origin.x, origin.y, 1f, 1f, control.sound.uiBus);
        }
    }

    /**
     * Completes a press-and-release building config gesture on mouse release.
     * - Quick click (released on the same building, or micro-jitter off an unrelated tile) stays open like vanilla.
     * - Releasing on a popup button triggers it, plays the building's config sound, and closes the popup.
     * - Releasing on a popup text field focuses it and keeps the popup open.
     * - Releasing on a valid world link target links/unlinks/reverses, plays the config sound, and closes selection.
     * - Dragging onto empty ground or an unrelated building cancels silently and closes selection cleanly.
     */
    public boolean finishPressRelease(float stageX, float stageY, float worldX, float worldY, @Nullable Building releaseBuild){
        Building origin = pressReleaseBuild;
        pressReleaseBuild = null;
        if(origin == null || !ForkQoL.pressReleaseConfig || !isShown() || selected != origin || !origin.isValid()){
            return false;
        }

        // 1. Popup UI hit takes priority over world tiles behind it.
        Element hit = hitConfigElement(stageX, stageY);
        if(hit != null){
            TextField tf = findTextField(hit, table);
            if(tf != null){
                if(!tf.isDisabled() && Core.scene != null){
                    Core.scene.setKeyboardFocus(tf);
                }
                return true;
            }
            Button btn = findClickableButton(hit, table);
            if(btn != null){
                if(!btn.isDisabled()){
                    playConfigSound(origin);
                    btn.fireClick();
                    if(isShown() && selected == origin){
                        hideConfig();
                    }
                }
                return true;
            }
            // Released on scrollbar / padding inside popup: keep open.
            return true;
        }

        // 2. Quick click back on the same building: keep open like vanilla.
        if(releaseBuild == origin){
            return false;
        }

        float dragDist = Mathf.dst(stageX, stageY, pressStartX, pressStartY);

        // 3. Coordinate-based world configure hook (e.g. mods).
        if(origin.onConfigureTapped(worldX, worldY)){
            playConfigSound(origin);
            if(isShown() && selected == origin){
                hideConfig();
            }
            return true;
        }

        // 4. Released on another building (or snapped along a tight drag cone for any linkable block): apply link/unlink/reverse if valid.
        Building linkTarget = releaseBuild;
        if(isDragLinkableOrigin(origin)
            && dragDist >= PRESS_RELEASE_JITTER_PX
            && (Core.scene == null || !Core.scene.hasMouse())){
            Building snapped = findBestDragLinkTarget(origin, worldX, worldY, releaseBuild);
            if(snapped != null){
                linkTarget = snapped;
            }
        }
        if(linkTarget != null){
            int prevBridgeLink = origin instanceof ItemBridge.ItemBridgeBuild b ? b.link : Integer.MIN_VALUE;
            boolean allowSwitch = origin.onConfigureBuildTapped(linkTarget);
            boolean bridgeReversed = origin instanceof ItemBridge.ItemBridgeBuild b && b.link != prevBridgeLink;
            boolean changed = !allowSwitch || bridgeReversed;

            if(changed){
                playConfigSound(origin);
                if(isShown() && selected == origin){
                    hideConfig();
                }
                return true;
            }

            if(dragDist >= PRESS_RELEASE_JITTER_PX){
                if(isShown() && selected == origin){
                    hideConfig();
                }
                return true;
            }
            return false;
        }

        // 5. Released on empty ground or another HUD panel: cancel & close if intentionally dragged away.
        if(dragDist >= PRESS_RELEASE_JITTER_PX){
            hideConfig();
            return true;
        }
        return false;
    }

    /** Classifies the press-and-release link preview state; returns none unless hovering a valid target. */
    public static LinkPreviewKind classifyPressReleaseTarget(@Nullable Building origin, @Nullable Building hover){
        if(origin == null || !origin.isValid() || hover == null || hover == origin) return LinkPreviewKind.none;

        if(origin instanceof ItemBridge.ItemBridgeBuild b){
            ItemBridge block = (ItemBridge)b.block;
            boolean reverse = hover instanceof ItemBridge.ItemBridgeBuild ob && ob.link == b.pos()
                && block.linkValid(b.tile, hover.tile, false);
            if(reverse) return LinkPreviewKind.link;
            if(block.linkValid(b.tile, hover.tile)){
                return b.link == hover.pos() ? LinkPreviewKind.unlink : LinkPreviewKind.link;
            }
            return LinkPreviewKind.none;
        }

        if(origin instanceof PowerNode.PowerNodeBuild p){
            PowerNode block = (PowerNode)p.block;
            if(block.linkValid(p, hover)){
                boolean linked = p.power != null && p.power.links.contains(hover.pos());
                return linked ? LinkPreviewKind.unlink : LinkPreviewKind.link;
            }
            return LinkPreviewKind.none;
        }

        if(origin instanceof MassDriver.MassDriverBuild m){
            MassDriver block = (MassDriver)m.block;
            if(hover.block == block && hover.dst(m.tile) <= block.range && hover.team == m.team){
                return m.link == hover.pos() ? LinkPreviewKind.unlink : LinkPreviewKind.link;
            }
            return LinkPreviewKind.none;
        }

        if(origin instanceof PayloadMassDriver.PayloadDriverBuild pm){
            PayloadMassDriver block = (PayloadMassDriver)pm.block;
            if(hover.block instanceof PayloadMassDriver && hover.dst(pm.tile) <= block.range && hover.team == pm.team){
                return pm.link == hover.pos() ? LinkPreviewKind.unlink : LinkPreviewKind.link;
            }
            return LinkPreviewKind.none;
        }

        if(origin instanceof LogicBlock.LogicBuild l){
            if(l.validLink(hover)){
                boolean linked = l.links.contains(link -> world.build(link.x, link.y) == hover);
                return linked ? LinkPreviewKind.unlink : LinkPreviewKind.link;
            }
            return LinkPreviewKind.none;
        }

        return LinkPreviewKind.none;
    }

    /**
     * Draws a crisp, distinct white/light-gray hover selection box around the popup menu button
     * currently under the cursor while holding and dragging.
     */
    private void drawPressReleaseMenuHover(){
        if(!isPressReleaseActive() || !ForkQoL.pressReleaseConfig || Core.input == null) return;
        Element target = findHoveredMenuTarget(Core.input.mouseX(), Core.input.mouseY());
        if(target == null) return;

        Vec2 bl = target.localToStageCoordinates(Tmp.v1.set(0f, 0f));
        Vec2 tr = target.localToStageCoordinates(Tmp.v2.set(target.getWidth(), target.getHeight()));
        float x1 = Math.min(bl.x, tr.x), y1 = Math.min(bl.y, tr.y);
        float x2 = Math.max(bl.x, tr.x), y2 = Math.max(bl.y, tr.y);

        // Clamp to enclosing ScrollPane viewport if inside a scrollable item/unit grid.
        Element cur = target.parent;
        while(cur != null && cur != table){
            if(cur instanceof ScrollPane sp){
                Vec2 sbl = sp.localToStageCoordinates(Tmp.v1.set(0f, 0f));
                Vec2 str = sp.localToStageCoordinates(Tmp.v2.set(sp.getWidth(), sp.getHeight()));
                x1 = Math.max(x1, Math.min(sbl.x, str.x));
                y1 = Math.max(y1, Math.min(sbl.y, str.y));
                x2 = Math.min(x2, Math.max(sbl.x, str.x));
                y2 = Math.min(y2, Math.max(sbl.y, str.y));
                break;
            }
            cur = cur.parent;
        }

        float w = x2 - x1, h = y2 - y1;
        if(w <= 2f || h <= 2f) return;

        float pad = Scl.scl(1f);
        float rx = x1 + pad, ry = y1 + pad, rw = w - pad * 2f, rh = h - pad * 2f;

        // Soft bright wash + dark contrast backing + crisp cool-white frame (distinct from yellow checked highlight).
        Draw.color(Color.white, 0.14f);
        Fill.rect(rx + rw / 2f, ry + rh / 2f, rw, rh);

        Draw.color(Pal.gray, 0.78f);
        Lines.stroke(Scl.scl(3.4f));
        Lines.rect(rx, ry, rw, rh);

        Draw.color(Tmp.c1.set(1f, 1f, 1f, 0.95f));
        Lines.stroke(Scl.scl(1.8f));
        Lines.rect(rx, ry, rw, rh);
        Draw.reset();
    }

    /** Maximum angular divergence (degrees) allowed when snapping a link drag onto a nearby valid target. */
    public static final float DRAG_LINK_MAX_ANGLE_DEG = 18f;
    /** Alias preserved for tests/callers. */
    public static final float BRIDGE_DRAG_MAX_ANGLE_DEG = DRAG_LINK_MAX_ANGLE_DEG;

    /** True if {@code origin} supports press-and-release world link dragging. */
    public static boolean isDragLinkableOrigin(@Nullable Building origin){
        return origin instanceof ItemBridge.ItemBridgeBuild
            || origin instanceof PowerNode.PowerNodeBuild
            || origin instanceof MassDriver.MassDriverBuild
            || origin instanceof PayloadMassDriver.PayloadDriverBuild
            || origin instanceof LogicBlock.LogicBuild;
    }

    /** Backwards-compatible alias delegating to {@link #findBestDragLinkTarget}. */
    public static @Nullable Building findBestBridgeDragTarget(
        @Nullable ItemBridge.ItemBridgeBuild origin,
        float worldX,
        float worldY,
        @Nullable Building directHover
    ){
        return findBestDragLinkTarget(origin, worldX, worldY, directHover);
    }

    /**
     * Resolves the best valid link target while press-dragging from any drag-linkable building
     * (bridges, power nodes, mass drivers, payload mass drivers, and logic processors):
     * exact hover always wins; otherwise snaps to the nearest valid target along the drag ray
     * within a tight angle cone ({@link #DRAG_LINK_MAX_ANGLE_DEG}) while allowing generous distance divergence.
     */
    public static @Nullable Building findBestDragLinkTarget(
        @Nullable Building origin,
        float worldX,
        float worldY,
        @Nullable Building directHover
    ){
        if(origin == null || !origin.isValid() || origin.tile == null || !isDragLinkableOrigin(origin)) return null;
        if(directHover != null && classifyPressReleaseTarget(origin, directHover) != LinkPreviewKind.none){
            return directHover;
        }

        float dx = worldX - origin.x;
        float dy = worldY - origin.y;
        float dragDist = Mathf.len(dx, dy);
        float minDrag = Math.max(tilesize * 0.65f, origin.block.size * tilesize * 0.5f + tilesize * 0.15f);
        if(dragDist < minDrag) return null;

        float dragAngle = Mathf.angle(dx, dy);
        Building[] best = {null};
        float[] bestScore = {Float.MAX_VALUE};

        arc.func.Cons<Building> evaluate = cand -> {
            if(cand == null || cand == origin || !cand.isValid()) return;
            if(classifyPressReleaseTarget(origin, cand) == LinkPreviewKind.none) return;

            float cx = cand.x - origin.x;
            float cy = cand.y - origin.y;
            float candDist = Mathf.len(cx, cy);
            if(candDist <= 0.01f) return;
            float candAngle = Mathf.angle(cx, cy);
            float angleDiff = Angles.angleDist(dragAngle, candAngle);
            if(angleDiff > DRAG_LINK_MAX_ANGLE_DEG) return;

            // Tight angle cone + generous-but-bounded distance near the target (never infinite reach)
            float maxDistError = Math.max(tilesize * 3.0f, Math.min(tilesize * 5.5f, candDist * 0.45f))
                + cand.block.size * tilesize * 0.5f;
            float distError = Math.abs(dragDist - candDist);
            if(distError > maxDistError) return;

            float anglePenalty = (angleDiff / DRAG_LINK_MAX_ANGLE_DEG) * (tilesize * 6f);
            float score = distError + anglePenalty;
            if(score < bestScore[0]){
                bestScore[0] = score;
                best[0] = cand;
            }
        };

        if(origin instanceof ItemBridge.ItemBridgeBuild b && b.block instanceof ItemBridge block){
            for(int dir = 0; dir < 4; dir++){
                int gx = Geometry.d4[dir].x;
                int gy = Geometry.d4[dir].y;
                for(int dist = 1; dist <= block.range; dist++){
                    Tile otherTile = origin.tile.nearby(gx * dist, gy * dist);
                    if(otherTile != null && otherTile.build != null){
                        evaluate.get(otherTile.build);
                    }
                }
            }
            return best[0];
        }

        if(origin instanceof MassDriver.MassDriverBuild m && m.block instanceof MassDriver block){
            if(origin.team != null){
                Seq<Building> drivers = origin.team.data().getBuildings(block);
                for(int i = 0; i < drivers.size; i++){
                    evaluate.get(drivers.get(i));
                }
            }
            return best[0];
        }

        if(origin instanceof PayloadMassDriver.PayloadDriverBuild pm && pm.block instanceof PayloadMassDriver block){
            float searchRad = block.range + tilesize * 6f;
            scanCandidatesInRadius(origin.team, origin.x, origin.y, searchRad, evaluate);
            return best[0];
        }

        if(origin instanceof PowerNode.PowerNodeBuild p && p.block instanceof PowerNode block){
            // Include Surge Tower / long-range node reverse-range links cleanly
            float searchRad = Math.max(block.laserRange * tilesize, 45f * tilesize) + tilesize * 6f;
            scanCandidatesInRadius(origin.team, origin.x, origin.y, searchRad, evaluate);
            return best[0];
        }

        if(origin instanceof LogicBlock.LogicBuild l && l.block instanceof LogicBlock block){
            float searchRad = block.range + tilesize * 8f;
            if(block.privileged){
                if(Groups.build != null){
                    for(Building b : Groups.build){
                        if(b != null && b.within(origin, searchRad)){
                            evaluate.get(b);
                        }
                    }
                }
            }else{
                scanCandidatesInRadius(origin.team, origin.x, origin.y, searchRad, evaluate);
            }
            return best[0];
        }

        return best[0];
    }

    private static void scanCandidatesInRadius(@Nullable mindustry.game.Team team, float cx, float cy, float radius, arc.func.Cons<Building> consumer){
        if(team == null) return;
        if(indexer != null){
            indexer.eachBlock(team, cx, cy, radius, b -> true, consumer);
        }else{
            Seq<Building> all = team.data().buildings;
            for(int i = 0; i < all.size; i++){
                Building b = all.get(i);
                if(b != null && b.within(cx, cy, radius)){
                    consumer.get(b);
                }
            }
        }
    }

    /** Returns the hovered target building currently being previewed during an active press-and-release link drag, or null. */
    public @Nullable Building getPressReleasePreviewTarget(@Nullable Building origin){
        if(!isPressReleaseActive() || !ForkQoL.pressReleaseConfig || selected != origin || origin == null || !origin.isValid()) return null;
        if(Core.input == null || world == null) return null;
        if(Core.scene != null && (hitConfigElement(Core.input.mouseX(), Core.input.mouseY()) != null || Core.scene.hasMouse())) return null;
        float wx = Core.input.mouseWorldX(), wy = Core.input.mouseWorldY();
        Building hover = world.buildWorld(wx, wy);
        if(isDragLinkableOrigin(origin)){
            return findBestDragLinkTarget(origin, wx, wy, hover);
        }
        return classifyPressReleaseTarget(origin, hover) != LinkPreviewKind.none ? hover : null;
    }

    /**
     * Draws vanilla-styled pending/plan linkage previews only when hovering a valid target while press-dragging:
     * - Bridges: native build-plan bridge sprite + directional arrow + tight vanilla corner brackets
     * - Power Nodes: pulsing ghost-white power laser (new link) or pulsing red laser (unlink)
     * - Mass Drivers / Payload Mass Drivers: pulsing cool-white plan flowing dashed line + chevron (new link) or pulsing red (unlink)
     * - Logic Processors: pulsing cool-white square + "+name" label (new link) or pulsing red square + red label (unlink)
     */
    public void drawPressReleaseAid(){
        Building hover = getPressReleasePreviewTarget(selected);
        if(hover == null || selected == null) return;
        LinkPreviewKind kind = classifyPressReleaseTarget(selected, hover);
        if(kind == LinkPreviewKind.none) return;

        boolean unlink = kind == LinkPreviewKind.unlink;
        Color previewCol = unlink
            ? Tmp.c2.set(Pal.remove).a(0.92f)
            : Tmp.c2.set(1f, 1f, 1f, 0.92f);

        if(selected instanceof ItemBridge.ItemBridgeBuild b){
            ItemBridge block = (ItemBridge)b.block;
            float sx = b.x, sy = b.y, ox = hover.x, oy = hover.y;

            if(unlink){
                Draw.mixcol(Pal.remove, 0.55f + Mathf.absin(Time.globalTime, 6f, 0.2f));
            }else{
                Draw.mixcol(Color.white, 0.24f + Mathf.absin(Time.globalTime, 6f, 0.28f));
            }
            Draw.alpha(0.85f);
            Lines.stroke(block.bridgeWidth);

            Tmp.v1.set(ox, oy).sub(sx, sy);
            if(Tmp.v1.len() > tilesize){
                Tmp.v1.setLength(tilesize / 2f);
                Lines.line(block.bridgeRegion, sx + Tmp.v1.x, sy + Tmp.v1.y, ox - Tmp.v1.x, oy - Tmp.v1.y, false);
            }

            Draw.rect(block.arrowRegion, (sx + ox) / 2f, (sy + oy) / 2f, Angles.angle(sx, sy, ox, oy));
            Draw.reset();

            Drawf.selected(hover, unlink ? Pal.remove : Color.white);
            Draw.reset();
            return;
        }

        if(selected instanceof PowerNode.PowerNodeBuild p){
            PowerNode block = (PowerNode)p.block;
            Draw.color(previewCol);
            block.drawLaser(p.x, p.y, hover.x, hover.y, block.size, hover.block.size, false);
            Drawf.square(hover.x, hover.y, hover.block.size * tilesize / 2f + 1f, previewCol);
            Draw.reset();
            return;
        }

        if(selected instanceof MassDriver.MassDriverBuild || selected instanceof PayloadMassDriver.PayloadDriverBuild){
            float selfPad = selected.block.size * tilesize / 2f + 2f;
            float hoverPad = hover.block.size * tilesize / 2f + 2f;
            Drawf.circles(hover.x, hover.y, (hover.block.size / 2f + 1) * tilesize - 1.5f, previewCol);
            Drawf.flowingDashLine(previewCol, selected.x, selected.y, hover.x, hover.y, selfPad, hoverPad, 5f, 5f, 14f, 3.4f);
            Draw.reset();
            return;
        }

        if(selected instanceof LogicBlock.LogicBuild l){
            Drawf.square(hover.x, hover.y, hover.block.size * tilesize / 2f + 1f, previewCol);
            String label;
            if(unlink){
                LogicBlock.LogicLink existing = l.links.find(link -> world.build(link.x, link.y) == hover);
                label = existing != null ? existing.name : null;
            }else{
                label = "+" + l.findLinkName(hover.block);
            }
            if(label != null && !label.isEmpty()){
                hover.block.drawPlaceText(label, hover.tileX(), hover.tileY(), !unlink);
            }
            Draw.reset();
        }
    }

    public void showConfig(Building tile){
        cancelPressRelease();
        if(selected != null) selected.onConfigureClosed();
        if(tile.configTapped()){
            selected = tile;

            table.visible = true;
            table.clear();
            table.background(null);
            tile.buildConfiguration(table);
            table.pack();
            table.setTransform(true);
            table.actions(Actions.scaleTo(0f, 1f), Actions.visible(true),
            Actions.scaleTo(1f, 1f, 0.07f, Interp.pow3Out));

            table.update(() -> {
                if(selected != null && selected.shouldHideConfigure(player)){
                    hideConfig();
                    return;
                }

                table.setOrigin(Align.center);
                if(selected == null || selected.block == Blocks.air || !selected.isValid()){
                    hideConfig();
                }else{
                    selected.updateTableAlign(table);
                }
            });
        }
    }

    public boolean hasConfigMouse(){
        Element e = Core.scene.getHoverElement();
        return e != null && (e == table || e.isDescendantOf(table));
    }

    public void hideConfig(){
        cancelPressRelease();
        if(selected != null) selected.onConfigureClosed();
        selected = null;
        table.actions(Actions.scaleTo(0f, 1f, 0.06f, Interp.pow3Out), Actions.visible(false));
    }
}
