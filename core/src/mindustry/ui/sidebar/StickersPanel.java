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
import mindustry.graphics.*;
import mindustry.ui.*;
import mindustry.ui.fragments.*;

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

    private static final class WatchlistEntry{
        final Displayable target;
        final int unitId;
        boolean permanentlyLost;
        boolean lost;
        SidebarStickerCard card;
        Table inner;
        float visualOffsetY = 0f;

        WatchlistEntry(Displayable target, int unitId){
            this.target = target;
            this.unitId = unitId;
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

    public void updateFrame(){
        if((stickerPressed || draggingSticker) && !Core.input.isTouched()){
            resetDragState();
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
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry existing = watchlist.get(i);
            if(existing.target == target && existing.unitId == unitId){
                host.openStickersTab();
                return;
            }
        }
        boolean wasVisible = host.isStickersTabVisible();
        watchlist.add(new WatchlistEntry(target, unitId));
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
        watchlist.clear();
        rebuildList();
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
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry entry = watchlist.get(i);
            if(!entry.permanentlyLost && !PlacementFragment.isTargetAlive(entry.target, entry.unitId)){
                entry.permanentlyLost = true;
            }
            boolean nowLost = entry.permanentlyLost || !PlacementFragment.isTargetVisibleToTeam(entry.target, entry.unitId, team, ForkQoL.enemyHoverInfo);
            if(nowLost != entry.lost){
                entry.lost = nowLost;
                PlacementFragment.setBarsFrozen(entry.inner, nowLost);
            }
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

        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry entry = watchlist.get(i);
            SidebarStickerCard card = new SidebarStickerCard(entry);

            Table inner = new Table(){
                @Override
                public void act(float delta){
                    if(!entry.lost){
                        super.act(delta);
                    }
                }
            };
            inner.top().left().margin(5f);
            if(PlacementFragment.isTargetAlive(entry.target, entry.unitId)){
                entry.target.display(inner);
                if(entry.lost){
                    PlacementFragment.setBarsFrozen(inner, true);
                }
            }

            card.add(inner).growX();
            entry.card = card;
            entry.inner = inner;

            stickersList.add(card).width(SidebarTheme.DRAWER_WIDTH - 18f).left().padBottom(6f).row();
        }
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
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        stickerClickAction = null;
                    }
                    return false;
                }
            });

            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseLeft && pointer == 0){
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

                Draw.color(Pal.accent, (entry.lost ? 0.65f : 0.95f) * alpha);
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
}
