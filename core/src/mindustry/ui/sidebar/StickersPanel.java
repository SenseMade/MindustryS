package mindustry.ui.sidebar;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.input.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.ui.*;
import mindustry.ui.fragments.*;
import mindustry.world.*;

import static mindustry.Vars.*;

/**
 * Self-contained owner of the Sidebar Stickers Watchlist tab:
 * pinned building/unit cards, live alive/fog freeze state, drag-to-reorder &amp; drag-outside-to-remove,
 * and floating drag card overlay.
 */
public final class StickersPanel{
    public interface Host{
        void guardScrollFocus(ScrollPane pane);
        void scrollToBottom(@Nullable ScrollPane pane);
        void scrollToBottomInstant(@Nullable ScrollPane pane);
        boolean isStickersTabVisible();
        boolean isPointOverSidebar(float stageX, float stageY);
        void openStickersTab();
    }

    private static final int VIEWPORT_FBO_W = 320;
    private static final int VIEWPORT_FBO_H = 286;
    private static final float VIEWPORT_DISPLAY_HEIGHT = 238f;
    private static final long VIEWPORT_FRAME_INTERVAL_MS = 33L; // ~30 FPS live update for viewable viewports only
    private static final float VIEWPORT_MIN_ZOOM = 0.45f;
    private static final float VIEWPORT_MAX_ZOOM = 2.80f;

    private static boolean isAltModifierDown(){
        return Core.input != null && (Core.input.keyDown(KeyCode.altLeft) || Core.input.keyDown(KeyCode.altRight));
    }

    private static String resolvePlayerDisplayName(@Nullable Player p){
        if(p == null) return "";
        String colored = p.coloredName();
        if(colored != null && !Strings.stripColors(colored).trim().isEmpty()) return colored;
        return p.name != null ? p.name : "";
    }

    /**
     * Picks the next hue in {@code [0, 360)} at the midpoint of the largest empty angular gap
     * around the hue circle, guaranteeing existing stickers never change color while freed colors
     * are automatically reclaimed when stickers are deleted.
     */
    public static float pickNextHue(FloatSeq usedHues){
        if(usedHues == null || usedHues.isEmpty()) return 8f;
        if(usedHues.size == 1) return Mathf.mod(usedHues.get(0) + 180f, 360f);
        FloatSeq sorted = new FloatSeq(usedHues.size);
        for(int i = 0; i < usedHues.size; i++){
            sorted.add(Mathf.mod(usedHues.get(i), 360f));
        }
        sorted.sort();
        float bestGap = -1f;
        float bestHue = 8f;
        for(int i = 0; i < sorted.size; i++){
            float a = sorted.get(i);
            float b = (i + 1 < sorted.size) ? sorted.get(i + 1) : (sorted.get(0) + 360f);
            float gap = b - a;
            if(gap > bestGap){
                bestGap = gap;
                bestHue = Mathf.mod(a + gap * 0.5f, 360f);
            }
        }
        return bestHue;
    }

    /** Converts a spectrum hue to a bright, dark-background-legible accent color. */
    public static Color hueToColor(float hueDeg, Color out){
        float h = Mathf.mod(hueDeg, 360f);
        Color.HSVtoRGB(h, 82f, 98f, out);
        // Lift deep blues slightly so they pop cleanly on dark terrain and dark sidebar glass
        if(h >= 210f && h <= 275f){
            out.lerp(Color.white, 0.24f);
        }
        out.a = 1f;
        return out;
    }

    private static final class WatchlistEntry{
        Displayable target;
        int unitId;
        final int trackedPlayerId;
        @Nullable Player trackedPlayer;
        String lastPlayerName;
        @Nullable TextureRegion lastIcon;
        String lastName = "";
        float lastHpFrac = 1f;
        final float hueDeg;
        final Color spectrumColor;
        boolean permanentlyLost;
        boolean lost;
        boolean viewportOpen = false;
        float viewportZoom = 1.15f;
        @Nullable FrameBuffer viewportFbo;
        @Nullable TextureRegion viewportRegion;
        long lastViewportRenderMs = 0L;
        @Nullable Element viewportWidget;
        SidebarStickerCard card;
        Table inner;
        float visualOffsetY = 0f;

        WatchlistEntry(Displayable target, int unitId, @Nullable Player trackedPlayer, float hueDeg){
            this.target = target;
            this.unitId = unitId;
            this.trackedPlayer = trackedPlayer;
            this.trackedPlayerId = trackedPlayer != null ? trackedPlayer.id : -1;
            this.lastPlayerName = resolvePlayerDisplayName(trackedPlayer);
            this.hueDeg = hueDeg;
            this.spectrumColor = hueToColor(hueDeg, new Color());
            captureIdentitySnapshot();
        }

        void captureIdentitySnapshot(){
            if(target instanceof Building b && b.block != null){
                lastIcon = b.block.uiIcon;
                lastName = b.block.localizedName;
                if(b.isAdded() && !b.dead){
                    lastHpFrac = Mathf.clamp(b.healthf());
                }
            }else if(target instanceof Unit u && u.type != null){
                lastIcon = u.type.uiIcon;
                lastName = u.type.localizedName;
                if(u.isAdded() && !u.dead){
                    lastHpFrac = Mathf.clamp(u.healthf());
                }
            }
        }

        void disposeViewport(){
            if(viewportFbo != null){
                try{
                    viewportFbo.dispose();
                }catch(Throwable ignored){
                }
                viewportFbo = null;
                viewportRegion = null;
            }
            lastViewportRenderMs = 0L;
        }
    }

    private final Host host;
    private final Seq<WatchlistEntry> watchlist = new Seq<>();

    private @Nullable Table stickersList;
    private @Nullable ScrollPane stickersScroll;

    private boolean stickerPressed = false;
    private boolean draggingSticker = false;
    private @Nullable WatchlistEntry draggedEntry;
    private float stickerPressStageX, stickerPressStageY, stickerDragStageX, stickerDragStageY;
    private float stickerGrabOffsetX, stickerGrabOffsetY;
    private @Nullable Runnable stickerClickAction;

    public StickersPanel(Host host){
        this.host = host;
    }

    public int count(){ return watchlist.size; }
    public boolean isPressedOrDragging(){ return stickerPressed || draggingSticker; }
    public boolean isPressedNotDragging(){ return stickerPressed && !draggingSticker; }

    public boolean isDragRemovingOutside(){
        return draggingSticker && draggedEntry != null && !host.isPointOverSidebar(stickerDragStageX, stickerDragStageY);
    }

    public boolean isInStickersList(@Nullable Element elem){
        return elem != null && stickersList != null && elem.isDescendantOf(stickersList);
    }

    public void setPendingStickerClick(@Nullable Runnable action){
        stickerClickAction = action;
    }

    public void resetDragState(){
        stickerPressed = false;
        draggingSticker = false;
        draggedEntry = null;
        stickerClickAction = null;
    }

    public Table buildPage(){
        Table page = new Table();
        page.top().left();

        stickersList = new Table();
        stickersList.top().left().margin(SidebarTheme.HEADER_HEIGHT + 4f, 6f, 6f, 6f);

        stickersScroll = new ScrollPane(stickersList, Styles.noBarPane);
        stickersScroll.setScrollingDisabled(true, false);
        stickersScroll.setFadeScrollBars(true);
        stickersScroll.setFlickScroll(false);
        stickersScroll.setCancelTouchFocus(false);
        // Prevent list scroll whenever the mouse wheel is rolling over an open live sticker viewport
        // (unless Alt is held, in which case Alt+Scroll passes through to outer tab scrolling).
        stickersScroll.addCaptureListener(new InputListener(){
            @Override
            public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                if(isAltModifierDown()) return false;
                WatchlistEntry hovered = findHoveredViewportEntry();
                if(hovered != null && Math.abs(amountY) > 0.001f){
                    hovered.viewportZoom = Mathf.clamp(hovered.viewportZoom + (amountY < 0f ? 0.2f : -0.2f), VIEWPORT_MIN_ZOOM, VIEWPORT_MAX_ZOOM);
                    hovered.lastViewportRenderMs = 0L;
                    viewportWheelConsumedFrame = Core.graphics.getFrameId();
                    event.stop();
                    return true;
                }
                return false;
            }
        });
        host.guardScrollFocus(stickersScroll);

        page.add(stickersScroll).width(SidebarTheme.DRAWER_WIDTH).growY().top().left();
        rebuildList();
        return page;
    }

    public Element createDragOverlay(){
        return new Element(){
            {
                touchable = Touchable.disabled;
                setFillParent(true);
            }

            @Override
            public void draw(){
                if(draggingSticker && draggedEntry != null && draggedEntry.card != null){
                    boolean inside = host.isPointOverSidebar(stickerDragStageX, stickerDragStageY);
                    draggedEntry.card.drawFloating(
                        stickerDragStageX - stickerGrabOffsetX,
                        stickerDragStageY - stickerGrabOffsetY,
                        inside ? 1f : 0.62f
                    );
                }
            }
        };
    }

    private long viewportWheelConsumedFrame = -1L;

    /** Returns the open visible sticker entry whose live viewport is currently under the mouse cursor, or null. */
    private @Nullable WatchlistEntry findHoveredViewportEntry(){
        if(watchlist.isEmpty() || !host.isStickersTabVisible() || stickersScroll == null) return null;
        float mx = Core.input.mouseX();
        float my = Core.input.mouseY();
        Vec2 scrollOrigin = stickersScroll.localToStageCoordinates(Tmp.v3.set(0f, 0f));
        if(mx < scrollOrigin.x || mx > scrollOrigin.x + stickersScroll.getWidth()
            || my < scrollOrigin.y || my > scrollOrigin.y + stickersScroll.getHeight()){
            return null;
        }
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry e = watchlist.get(i);
            if(!e.viewportOpen || e.viewportWidget == null || !e.viewportWidget.hasParent()) continue;
            Vec2 o = e.viewportWidget.localToStageCoordinates(Tmp.v4.set(0f, 0f));
            if(mx >= o.x && mx <= o.x + e.viewportWidget.getWidth()
                && my >= o.y && my <= o.y + e.viewportWidget.getHeight()){
                return e;
            }
        }
        return null;
    }

    /** True when the mouse cursor is hovering over an open live sticker viewport (blocks main camera zoom). */
    public boolean isMouseOverViewport(){
        return !isAltModifierDown() && findHoveredViewportEntry() != null;
    }

    private void toggleViewport(WatchlistEntry entry){
        entry.viewportOpen = !entry.viewportOpen;
        if(!entry.viewportOpen){
            entry.disposeViewport();
        }else{
            entry.lastViewportRenderMs = 0L;
        }
        if(Core.settings != null && !Core.settings.getBool("qol.sticker.viewport.seen", false)){
            Core.settings.put("qol.sticker.viewport.seen", true);
        }
        rebuildList();
    }

    public void updateFrame(){
        if((stickerPressed || draggingSticker) && !Core.input.isTouched()){
            resetDragState();
        }
        // Fallback direct wheel zoom when Stickers list is short (not scrollable) so main camera never steals zoom
        WatchlistEntry hoveredVp = findHoveredViewportEntry();
        if(hoveredVp != null && !isAltModifierDown() && Core.graphics.getFrameId() != viewportWheelConsumedFrame){
            float wheel = Core.input.axisTap(Binding.zoom);
            if(Math.abs(wheel) > 0.001f){
                hoveredVp.viewportZoom = Mathf.clamp(hoveredVp.viewportZoom + (wheel > 0f ? 0.2f : -0.2f), VIEWPORT_MIN_ZOOM, VIEWPORT_MAX_ZOOM);
                hoveredVp.lastViewportRenderMs = 0L;
                viewportWheelConsumedFrame = Core.graphics.getFrameId();
            }
        }
        if(draggingSticker && draggedEntry != null && stickersScroll != null && host.isPointOverSidebar(stickerDragStageX, stickerDragStageY)){
            Vec2 scrollOrigin = stickersScroll.localToStageCoordinates(Tmp.v1.set(0f, 0f));
            float sy0 = scrollOrigin.y;
            float sy1 = sy0 + stickersScroll.getHeight();
            float edge = Scl.scl(28f);
            float scrollSpeed = Scl.scl(260f) * (Time.delta / 60f);
            if(stickerDragStageY > sy1 - edge){
                stickersScroll.setScrollY(stickersScroll.getScrollY() - scrollSpeed);
            }else if(stickerDragStageY < sy0 + edge){
                stickersScroll.setScrollY(stickersScroll.getScrollY() + scrollSpeed);
            }
        }
        updateDragOffsets();
        updateWatchlistState();
    }

    public void addTarget(@Nullable Displayable target, int unitId){
        if(!PlacementFragment.isLockableTarget(target)) return;
        Player tracked = (target instanceof Unit u && u.isPlayer()) ? u.getPlayer() : null;
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry existing = watchlist.get(i);
            if(tracked != null && existing.trackedPlayerId == tracked.id){
                host.openStickersTab();
                return;
            }
            if(tracked == null && existing.trackedPlayerId < 0 && existing.target == target && existing.unitId == unitId){
                host.openStickersTab();
                return;
            }
        }
        boolean wasVisible = host.isStickersTabVisible();
        FloatSeq used = new FloatSeq(watchlist.size);
        for(int i = 0; i < watchlist.size; i++){
            used.add(watchlist.get(i).hueDeg);
        }
        float nextHue = pickNextHue(used);
        watchlist.add(new WatchlistEntry(target, unitId, tracked, nextHue));
        rebuildList();
        host.openStickersTab();
        if(wasVisible){
            Time.runTask(0f, () -> host.scrollToBottom(stickersScroll));
        }else{
            host.scrollToBottomInstant(stickersScroll);
            Time.runTask(0f, () -> host.scrollToBottomInstant(stickersScroll));
        }
    }

    public void snapVisualScroll(){
        if(stickersScroll != null){
            stickersScroll.layout();
            stickersScroll.updateVisualScroll();
        }
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry entry = watchlist.get(i);
            if(!entry.lost && entry.inner != null){
                snapBarsRecursive(entry.inner);
            }
        }
    }

    private static void snapBarsRecursive(Element elem){
        if(elem instanceof Bar bar){
            if(!bar.isFrozen()){
                bar.snap();
            }
        }else if(elem instanceof Group group){
            SnapshotSeq<Element> kids = group.getChildren();
            for(int i = 0; i < kids.size; i++){
                snapBarsRecursive(kids.get(i));
            }
        }
    }

    public void clear(){
        resetDragState();
        if(control != null && control.input != null && control.input.spectating != null){
            for(int i = 0; i < watchlist.size; i++){
                if(watchlist.get(i).target == control.input.spectating){
                    control.input.spectating = null;
                    break;
                }
            }
        }
        for(int i = 0; i < watchlist.size; i++){
            watchlist.get(i).disposeViewport();
        }
        watchlist.clear();
        rebuildList();
    }

    public void disposeViewports(){
        for(int i = 0; i < watchlist.size; i++){
            watchlist.get(i).disposeViewport();
        }
    }

    /** Resolves target world center and highlight radius; returns false if target is dead/unpositioned. */
    private static boolean resolveTargetWorld(WatchlistEntry entry, Vec2 outPos, float[] outRad){
        if(entry == null || entry.lost || entry.target == null) return false;
        Displayable t = entry.target;
        if(t instanceof Building b){
            if(!b.isAdded() || b.dead) return false;
            outPos.set(b.x, b.y);
            outRad[0] = Math.max(tilesize * 0.55f, b.block.size * tilesize * 0.5f);
            return true;
        }
        if(t instanceof Unit u){
            if(!u.isAdded() || u.dead) return false;
            outPos.set(u.x, u.y);
            outRad[0] = Math.max(tilesize * 0.75f, u.hitSize * 0.65f);
            return true;
        }
        if(t instanceof Tile tile){
            if(tile.build != null && tile.build.isAdded()){
                outPos.set(tile.build.x, tile.build.y);
                outRad[0] = Math.max(tilesize * 0.55f, tile.build.block.size * tilesize * 0.5f);
                return true;
            }
            outPos.set(tile.worldx(), tile.worldy());
            outRad[0] = tilesize * 0.6f;
            return true;
        }
        return false;
    }

    private final Vec2 tmpTargetPos = new Vec2();
    private final float[] tmpTargetRad = {8f};

    /** Always-Highlight: reuses the existing glowing building halo & GPU unit silhouette highlight with each sticker's spectrum color. */
    public boolean drawWorldHighlights(OverlayRenderer overlays){
        if(watchlist.isEmpty() || overlays == null) return false;
        boolean drew = false;
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry entry = watchlist.get(i);
            if(entry == null || entry.lost || entry.target == null) continue;
            if(overlays.drawStickerTargetHighlight(entry.target, entry.spectrumColor)){
                drew = true;
            }
        }
        return drew;
    }

    /** Always-Highlight: draws a compact, screen-scaled spectrum dot on the minimap matching unit/ping scale. */
    public void drawMinimapHighlights(float scaleFactor){
        if(watchlist.isEmpty() || scaleFactor <= 0f) return;
        float dotRad = Scl.scl(scaleFactor * 3.0f);
        float rimRad = dotRad + Scl.scl(scaleFactor * 1.1f);

        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry entry = watchlist.get(i);
            if(!resolveTargetWorld(entry, tmpTargetPos, tmpTargetRad)) continue;
            float cx = tmpTargetPos.x, cy = tmpTargetPos.y;

            Draw.color(0f, 0f, 0f, 0.72f);
            Fill.circle(cx, cy, rimRad);

            Draw.color(entry.spectrumColor, 0.98f);
            Fill.circle(cx, cy, dotRad);
        }
        Draw.reset();
    }

    /**
     * Renders live mini-viewports ONLY for stickers whose viewport is open AND currently visible
     * inside the Stickers ScrollPane (viewable-only culling, ~30 FPS).
     */
    public void renderVisibleViewports(Renderer worldRenderer){
        if(watchlist.isEmpty() || !host.isStickersTabVisible() || stickersScroll == null) return;
        // Ensure newly opened/rebuilt viewport widgets have laid-out bounds before stage-bounds culling
        boolean anyUnlaid = stickersScroll.needsLayout();
        if(!anyUnlaid){
            for(int i = 0; i < watchlist.size; i++){
                WatchlistEntry e = watchlist.get(i);
                if(e.viewportOpen && e.viewportWidget != null && e.viewportWidget.hasParent() && e.viewportWidget.getHeight() <= 1f){
                    anyUnlaid = true;
                    break;
                }
            }
        }
        if(anyUnlaid){
            stickersScroll.validate();
        }

        Vec2 scrollOrigin = stickersScroll.localToStageCoordinates(Tmp.v3.set(0f, 0f));
        float visMinY = scrollOrigin.y;
        float visMaxY = visMinY + stickersScroll.getHeight();
        long nowMs = Time.millis();

        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry entry = watchlist.get(i);
            if(!entry.viewportOpen || entry.lost || entry.viewportWidget == null) continue;
            if(!entry.viewportWidget.hasParent()) continue;

            // Strict viewable-only check against the Stickers ScrollPane stage bounds
            float vpH = entry.viewportWidget.getHeight();
            if(vpH > 1f){
                Vec2 vpOrigin = entry.viewportWidget.localToStageCoordinates(Tmp.v4.set(0f, 0f));
                float vpMinY = vpOrigin.y;
                float vpMaxY = vpMinY + vpH;
                if(vpMaxY < visMinY || vpMinY > visMaxY) continue;
            }

            boolean needsRecreate = entry.viewportFbo == null
                || entry.viewportFbo.getWidth() != VIEWPORT_FBO_W
                || entry.viewportFbo.getHeight() != VIEWPORT_FBO_H;
            if(!needsRecreate && (nowMs - entry.lastViewportRenderMs) < VIEWPORT_FRAME_INTERVAL_MS){
                continue;
            }
            if(!resolveTargetWorld(entry, tmpTargetPos, tmpTargetRad)) continue;

            if(needsRecreate){
                entry.disposeViewport();
                entry.viewportFbo = new FrameBuffer(VIEWPORT_FBO_W, VIEWPORT_FBO_H);
                entry.viewportRegion = new TextureRegion(entry.viewportFbo.getTexture());
                entry.viewportRegion.flip(false, true);
            }
            try{
                worldRenderer.renderStickerViewport(entry.viewportFbo, entry.target, tmpTargetPos.x, tmpTargetPos.y, entry.viewportZoom, entry.spectrumColor);
                entry.lastViewportRenderMs = nowMs;
            }catch(Throwable t){
                Log.err("Failed to render sticker viewport", t);
                entry.lastViewportRenderMs = nowMs;
            }
        }
    }

    private void jumpCameraToEntry(WatchlistEntry entry){
        if(!resolveTargetWorld(entry, tmpTargetPos, tmpTargetRad)) return;
        if(control != null && control.input instanceof DesktopInput di){
            di.panning = true;
            di.spectating = null;
        }
        Core.camera.position.set(tmpTargetPos.x, tmpTargetPos.y);
    }

    public boolean isTargetActive(@Nullable Displayable target){
        if(target == null) return false;
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry e = watchlist.get(i);
            if(e.target == target && !e.lost) return true;
        }
        return false;
    }

    public boolean hasAnyActiveTarget(){
        for(int i = 0; i < watchlist.size; i++){
            if(!watchlist.get(i).lost) return true;
        }
        return false;
    }

    private void updateWatchlistState(){
        if(watchlist.isEmpty() || player == null) return;
        Team team = player.team();
        boolean needsRebuild = false;
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry entry = watchlist.get(i);
            boolean nowLost;
            if(entry.trackedPlayerId >= 0){
                Player live = (entry.trackedPlayer != null && entry.trackedPlayer.isAdded())
                    ? entry.trackedPlayer
                    : (Groups.player != null ? Groups.player.getByID(entry.trackedPlayerId) : null);
                if(live != null && live.isAdded()){
                    entry.trackedPlayer = live;
                    entry.permanentlyLost = false;
                    String curName = resolvePlayerDisplayName(live);
                    if(!curName.equals(entry.lastPlayerName)){
                        entry.lastPlayerName = curName;
                        if(entry.viewportOpen) needsRebuild = true;
                    }
                    Unit curUnit = live.unit();
                    if(!live.dead() && curUnit != null && curUnit.isAdded() && !curUnit.dead){
                        if(entry.target != curUnit || entry.unitId != curUnit.id){
                            if(control != null && control.input != null && control.input.spectating == entry.target){
                                control.input.spectating = curUnit;
                            }
                            entry.target = curUnit;
                            entry.unitId = curUnit.id;
                            entry.lastViewportRenderMs = 0L;
                            needsRebuild = true;
                        }
                        nowLost = !PlacementFragment.isTargetVisibleToTeam(curUnit, curUnit.id, team, ForkQoL.enemyHoverInfo);
                    }else{
                        // Player is dead/respawning: freeze temporarily without permanently killing the sticker
                        nowLost = true;
                    }
                }else{
                    // Player left the match / disconnected
                    entry.permanentlyLost = true;
                    nowLost = true;
                }
            }else{
                if(!entry.permanentlyLost && !PlacementFragment.isTargetAlive(entry.target, entry.unitId)){
                    entry.permanentlyLost = true;
                }
                nowLost = entry.permanentlyLost || !PlacementFragment.isTargetVisibleToTeam(entry.target, entry.unitId, team, ForkQoL.enemyHoverInfo);
            }
            if(!nowLost){
                entry.captureIdentitySnapshot();
            }
            if(nowLost != entry.lost){
                entry.lost = nowLost;
                if(entry.inner != null){
                    PlacementFragment.setBarsFrozen(entry.inner, nowLost);
                }
            }
        }
        if(needsRebuild){
            rebuildList();
        }
    }

    private void rebuildList(){
        if(stickersList == null) return;
        stickersList.clearChildren();

        if(watchlist.isEmpty()){
            stickersList.add("[lightgray]" + Core.bundle.get("sidebar.stickers.empty", "Drag Alt+LMB onto the left sidebar to pin buildings or units. Drag stickers to rearrange or drag outside to remove.") + "[]", Styles.smallLabel)
                .wrap().width(SidebarTheme.DRAWER_WIDTH - 24f).pad(8f).left();
            return;
        }

        boolean viewportHintNeeded = Core.settings == null || !Core.settings.getBool("qol.sticker.viewport.seen", false);
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry entry = watchlist.get(i);
            SidebarStickerCard card = new SidebarStickerCard(entry);
            entry.viewportWidget = null;

            if(entry.viewportOpen){
                // Camera View (Option 1): slim 1-row identity/HP header + live viewport (flips with full stats on Right-Click)
                Table header = buildCompactViewportHeader(entry);
                card.add(header).growX().padBottom(4f).row();

                StickerViewportWidget vp = new StickerViewportWidget(entry);
                entry.viewportWidget = vp;
                card.add(vp).growX().height(VIEWPORT_DISPLAY_HEIGHT).row();

                entry.inner = null;
            }else{
                Table inner;
                if(PlacementFragment.isTargetAlive(entry.target, entry.unitId)){
                    inner = new Table(){
                        @Override
                        public void act(float delta){
                            if(!entry.lost){
                                super.act(delta);
                            }
                        }
                    };
                    inner.top().left().margin(5f);
                    entry.target.display(inner);
                    if(entry.lost){
                        PlacementFragment.setBarsFrozen(inner, true);
                    }
                }else if(entry.inner != null && entry.inner.hasChildren()){
                    // Preserve the frozen last-known stats table across list rebuilds so dead stickers never turn blank
                    inner = entry.inner;
                    inner.remove();
                    PlacementFragment.setBarsFrozen(inner, true);
                }else{
                    // Fallback frozen identity card (e.g. flipped back from viewport mode after target died)
                    inner = buildFrozenFallbackStats(entry);
                }

                card.add(inner).growX().row();
                if(viewportHintNeeded){
                    attachHoverTooltip(card, "@sidebar.stickers.viewport.hint");
                }
                entry.inner = inner;
            }

            entry.card = card;

            stickersList.add(card).width(SidebarTheme.DRAWER_WIDTH - 18f).left().padBottom(6f).row();
        }
    }

    private Table buildFrozenFallbackStats(WatchlistEntry entry){
        Table inner = new Table();
        inner.top().left().margin(5f);

        Table row = new Table();
        row.left();
        TextureRegion iconReg = entry.lastIcon;
        if(iconReg != null){
            row.image(iconReg).size(24f).padRight(6f).left();
        }else{
            row.image(Icon.eyeSmall).size(20f).color(Color.lightGray).padRight(6f).left();
        }

        String displayName = (entry.trackedPlayerId >= 0 && entry.lastPlayerName != null && !entry.lastPlayerName.isEmpty())
            ? entry.lastPlayerName
            : (entry.lastName != null && !entry.lastName.isEmpty() ? entry.lastName : "—");
        Label nameLbl = row.add(displayName, Styles.outlineLabel).left().minWidth(0f).growX().get();
        nameLbl.setFontScale(0.92f);
        nameLbl.setEllipsis(true);
        inner.add(row).growX().padBottom(4f).row();

        String statusText = (entry.trackedPlayerId >= 0 && !entry.permanentlyLost)
            ? Core.bundle.get("sidebar.stickers.respawning", "Respawning...")
            : Core.bundle.get("sidebar.stickers.lost", "Lost");
        inner.add("[lightgray]" + statusText + "[]", Styles.smallLabel).left().row();
        return inner;
    }

    private Table buildCompactViewportHeader(WatchlistEntry entry){
        Table header = new Table();
        header.left().margin(1f, 2f, 1f, 2f);

        TextureRegion iconReg = entry.lastIcon;
        String nameText = entry.lastName != null ? entry.lastName : "";
        if(entry.target instanceof Building b && b.block != null){
            iconReg = b.block.uiIcon;
            nameText = b.block.localizedName;
        }else if(entry.target instanceof Unit u && u.type != null){
            iconReg = u.type.uiIcon;
            nameText = u.type.localizedName;
        }
        if(entry.trackedPlayerId >= 0 && entry.lastPlayerName != null && !entry.lastPlayerName.isEmpty()){
            nameText = entry.lastPlayerName;
        }

        if(iconReg != null){
            header.image(iconReg).size(18f).padRight(5f).left();
        }else{
            header.image(Icon.eyeSmall).size(16f).color(entry.spectrumColor).padRight(5f).left();
        }

        Label title = header.add(nameText, Styles.outlineLabel).left().minWidth(0f).growX().padRight(6f).get();
        title.setFontScale(0.86f);
        title.setEllipsis(true);

        // Compact live HP pill on the right edge of the slim header
        Element hpPill = new Element(){
            @Override
            public void draw(){
                float a = color.a * parentAlpha;
                float frac = 0f;
                if(!entry.lost){
                    if(entry.target instanceof Building b){
                        frac = Mathf.clamp(b.healthf());
                    }else if(entry.target instanceof Unit u){
                        frac = Mathf.clamp(u.healthf());
                    }
                }
                Draw.color(0.07f, 0.07f, 0.07f, 0.90f * a);
                Fill.crect(x, y, width, height);
                if(frac > 0f){
                    Color barCol = frac < 0.35f ? Pal.remove : Pal.health;
                    Draw.color(barCol, 0.92f * a);
                    Fill.crect(x + 1f, y + 1f, Math.max(1f, (width - 2f) * frac), Math.max(1f, height - 2f));
                }
                Draw.color(entry.lost ? Color.gray : entry.spectrumColor, 0.70f * a);
                Lines.stroke(1f);
                Lines.rect(x, y, width, height);
                Draw.reset();
            }
        };
        header.add(hpPill).size(42f, 8f).right();
        return header;
    }

    private int computeDropIndex(WatchlistEntry dragged, float stageY){
        int slot = 0;
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry e = watchlist.get(i);
            if(e == dragged) continue;
            if(e.card != null){
                float midY = e.card.localToStageCoordinates(Tmp.v1.set(0f, e.card.getHeight() * 0.5f)).y;
                if(stageY > midY){
                    return slot;
                }
            }
            slot++;
        }
        return slot;
    }

    private void updateDragOffsets(){
        int oldIdx = (draggingSticker && draggedEntry != null) ? watchlist.indexOf(draggedEntry, true) : -1;
        if(oldIdx >= 0 && draggedEntry.card != null){
            float dragH = draggedEntry.card.getHeight() + Scl.scl(6f);
            boolean inside = host.isPointOverSidebar(stickerDragStageX, stickerDragStageY);
            int dropSlot = inside ? computeDropIndex(draggedEntry, stickerDragStageY) : -1;
            for(int i = 0; i < watchlist.size; i++){
                WatchlistEntry e = watchlist.get(i);
                float target = 0f;
                if(i != oldIdx){
                    if(!inside){
                        if(i > oldIdx){
                            target = dragH;
                        }
                    }else if(dropSlot < oldIdx){
                        if(i >= dropSlot && i < oldIdx){
                            target = -dragH;
                        }
                    }else if(dropSlot > oldIdx){
                        if(i > oldIdx && i <= dropSlot){
                            target = dragH;
                        }
                    }
                }
                e.visualOffsetY = Mathf.lerpDelta(e.visualOffsetY, target, 0.30f);
                if(Math.abs(e.visualOffsetY - target) < 0.25f) e.visualOffsetY = target;
            }
        }else{
            for(int i = 0; i < watchlist.size; i++){
                WatchlistEntry e = watchlist.get(i);
                if(Math.abs(e.visualOffsetY) > 0.05f){
                    e.visualOffsetY = Mathf.lerpDelta(e.visualOffsetY, 0f, 0.30f);
                    if(Math.abs(e.visualOffsetY) < 0.25f) e.visualOffsetY = 0f;
                }
            }
        }
    }

    private void reorderEntry(WatchlistEntry entry, int dropSlot){
        int oldIdx = watchlist.indexOf(entry, true);
        if(oldIdx < 0) return;
        float prevScrollY = stickersScroll != null ? stickersScroll.getScrollY() : 0f;
        watchlist.remove(oldIdx);
        int targetIdx = Mathf.clamp(dropSlot, 0, watchlist.size);
        if(targetIdx == oldIdx){
            watchlist.insert(oldIdx, entry);
            return;
        }
        watchlist.insert(targetIdx, entry);
        for(int i = 0; i < watchlist.size; i++){
            watchlist.get(i).visualOffsetY = 0f;
        }
        rebuildList();
        if(stickersScroll != null){
            Time.runTask(0f, () -> {
                if(stickersScroll != null){
                    stickersScroll.layout();
                    stickersScroll.setScrollY(prevScrollY);
                    stickersScroll.updateVisualScroll();
                }
            });
        }
    }

    private void removeEntry(WatchlistEntry entry){
        if(draggedEntry == entry){
            resetDragState();
        }
        if(control != null && control.input != null && control.input.spectating == entry.target){
            control.input.spectating = null;
        }
        entry.disposeViewport();
        watchlist.remove(entry, true);
        for(int i = 0; i < watchlist.size; i++){
            watchlist.get(i).visualOffsetY = 0f;
        }
        rebuildList();
    }

    private final class SidebarStickerCard extends Table{
        final WatchlistEntry entry;

        SidebarStickerCard(WatchlistEntry entry){
            this.entry = entry;
            margin(8f, 8f, 10f, 8f);
            touchable = Touchable.enabled;
            cullable = false;

            addCaptureListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseRight && pointer == 0){
                        // Handle Right-Click in capture phase so interactive child rows/buttons never swallow viewport flip
                        Core.app.post(() -> toggleViewport(entry));
                        event.stop();
                        return true;
                    }
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        stickerClickAction = null;
                    }
                    return false;
                }
            });

            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseRight && pointer == 0){
                        Core.app.post(() -> toggleViewport(entry));
                        event.stop();
                        return true;
                    }
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        if(isInteractiveViewportControl(event.targetActor)) return false;
                        stickerPressed = true;
                        draggingSticker = false;
                        draggedEntry = entry;
                        stickerPressStageX = stickerDragStageX = Core.input.mouseX();
                        stickerPressStageY = stickerDragStageY = Core.input.mouseY();
                        Vec2 origin = localToStageCoordinates(Tmp.v1.set(0f, 0f));
                        stickerGrabOffsetX = stickerPressStageX - origin.x;
                        stickerGrabOffsetY = stickerPressStageY - origin.y;
                        event.stop();
                        return true;
                    }
                    return false;
                }

                @Override
                public void touchDragged(InputEvent event, float x, float y, int pointer){
                    if(!stickerPressed || draggedEntry != entry || pointer != 0) return;
                    stickerDragStageX = Core.input.mouseX();
                    stickerDragStageY = Core.input.mouseY();
                    if(!draggingSticker && Mathf.dst(stickerDragStageX, stickerDragStageY, stickerPressStageX, stickerPressStageY) >= Scl.scl(8f)){
                        draggingSticker = true;
                    }
                }

                @Override
                public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(!stickerPressed || draggedEntry != entry || pointer != 0) return;
                    boolean wasDragging = draggingSticker;
                    Runnable click = stickerClickAction;
                    float releaseX = Core.input.mouseX();
                    float releaseY = Core.input.mouseY();
                    resetDragState();
                    if(wasDragging){
                        if(!host.isPointOverSidebar(releaseX, releaseY)){
                            removeEntry(entry);
                        }else{
                            int dropSlot = computeDropIndex(entry, releaseY);
                            reorderEntry(entry, dropSlot);
                        }
                    }else if(click != null){
                        click.run();
                    }else if(entry.viewportOpen){
                        jumpCameraToEntry(entry);
                    }
                }
            });
        }

        @Override
        public void draw(){
            if(draggingSticker && draggedEntry == entry) return;
            float off = entry.visualOffsetY;
            if(Math.abs(off) > 0.05f){
                float oldY = y;
                y += off;
                try{
                    drawCardInternal(color.a * parentAlpha);
                }finally{
                    y = oldY;
                }
            }else{
                drawCardInternal(color.a * parentAlpha);
            }
        }

        void drawFloating(float stageX, float stageY, float alpha){
            float oldX = x, oldY = y, oldA = color.a;
            Rect oldCull = getCullingArea();
            x = stageX;
            y = stageY;
            color.a = alpha;
            setCullingArea(null);
            try{
                drawCardInternal(alpha);
            }finally{
                x = oldX;
                y = oldY;
                color.a = oldA;
                setCullingArea(oldCull);
            }
        }

        private void drawCardInternal(float alpha){
            Shader gs = entry.lost ? PlacementFragment.getGrayscaleShader() : null;
            if(gs != null){
                Draw.flush();
                Draw.shader(gs);
            }
            try{
                float cut = Scl.scl(PlacementFragment.stickerChamferCut);
                Draw.color(0f, 0f, 0f, 0.72f * alpha);
                PlacementFragment.fillChamferedRect(x, y, width, height, cut);
                Draw.reset();

                super.draw();

                Draw.color(entry.spectrumColor, (entry.lost ? 0.50f : 0.95f) * alpha);
                PlacementFragment.drawChamferedDashedOutline(x, y, width, height, cut, Scl.scl(2.2f), Scl.scl(8f), Scl.scl(5f));
                Draw.reset();
            }finally{
                if(gs != null){
                    Draw.flush();
                    Draw.shader();
                }
            }
        }
    }

    private static boolean isInteractiveViewportControl(@Nullable Element target){
        Element cur = target;
        while(cur != null){
            if("__sticker_vp_btn__".equals(cur.name) || cur instanceof StickerViewportWidget){
                return true;
            }
            cur = cur.parent;
        }
        return false;
    }

    private static void attachHoverTooltip(Element elem, String text){
        elem.addListener(new Tooltip(tt -> {
            tt.background(Styles.black8).margin(4f);
            tt.add(text, Styles.smallLabel);
        }));
    }

    /** In-sticker live camera viewport with scroll-to-zoom, +/- buttons, and click-to-jump. */
    private final class StickerViewportWidget extends Table{
        final WatchlistEntry entry;

        StickerViewportWidget(WatchlistEntry entry){
            this.entry = entry;
            touchable = Touchable.enabled;
            attachHoverTooltip(this, "@sidebar.stickers.viewport.controls");

            // Zoom overlay controls in bottom-right corner
            bottom().right();
            table(Styles.black6, bar -> {
                bar.margin(1f, 3f, 1f, 3f);
                TextButton outBtn = bar.button("-", Styles.cleart, () -> adjustZoom(-0.25f)).size(20f, 18f).get();
                outBtn.getLabel().setFontScale(0.85f);
                outBtn.name = "__sticker_vp_btn__";
                bar.label(() -> Strings.fixed(entry.viewportZoom, 1) + "x").style(Styles.outlineLabel).fontScale(0.76f).padLeft(3f).padRight(3f);
                TextButton inBtn = bar.button("+", Styles.cleart, () -> adjustZoom(0.25f)).size(20f, 18f).get();
                inBtn.getLabel().setFontScale(0.85f);
                inBtn.name = "__sticker_vp_btn__";
            }).pad(3f);

            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseRight && pointer == 0){
                        // Defer rebuildList() past touchDown so Arc's addTouchFocus never sees getScene() == null
                        Core.app.post(() -> toggleViewport(entry));
                        event.stop();
                        return true;
                    }
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        if(event.targetActor != null && "__sticker_vp_btn__".equals(event.targetActor.name)) return false;
                        if(event.targetActor != null && event.targetActor.parent != null && "__sticker_vp_btn__".equals(event.targetActor.parent.name)) return false;
                        jumpCameraToEntry(entry);
                        event.stop();
                        return true;
                    }
                    return false;
                }

                @Override
                public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                    if(isAltModifierDown()) return false;
                    if(Math.abs(amountY) > 0.001f){
                        adjustZoom(amountY < 0f ? 0.2f : -0.2f);
                        viewportWheelConsumedFrame = Core.graphics.getFrameId();
                        event.stop();
                        return true;
                    }
                    return false;
                }
            });
        }

        private void adjustZoom(float delta){
            entry.viewportZoom = Mathf.clamp(entry.viewportZoom + delta, VIEWPORT_MIN_ZOOM, VIEWPORT_MAX_ZOOM);
            entry.lastViewportRenderMs = 0L; // refresh immediately on zoom
        }

        @Override
        public void draw(){
            float a = color.a * parentAlpha;
            Draw.color(0.07f, 0.07f, 0.07f, 0.92f * a);
            Fill.crect(x, y, width, height);

            if(entry.viewportRegion != null && entry.viewportFbo != null){
                Draw.color(Color.white, a);
                Draw.rect(entry.viewportRegion, x + width * 0.5f, y + height * 0.5f, width, height);
            }

            Draw.color(entry.spectrumColor, 0.85f * a);
            Lines.stroke(Scl.scl(1.5f));
            Lines.rect(x, y, width, height);
            Draw.reset();

            super.draw();
        }
    }
}
