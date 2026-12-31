package mindustry.ui.sidebar;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.game.SnapshotManager.*;
import mindustry.gen.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;

import static mindustry.Vars.*;

/**
 * Self-contained owner of the Sidebar Rewind / Snapshots tab:
 * live current-timeline card, expandable snapshot cards, scroll preservation, and snapshot footer bar.
 */
public final class SnapshotsPanel{
    public interface Host{
        void guardScrollFocus(ScrollPane pane);
        Table createScrollBottomOverlay(ScrollPane pane, Boolp pausedAutoScroll, Intp pendingCount, Runnable onJump);
        boolean isAtBottom(@Nullable ScrollPane pane);
        void scrollToBottom(@Nullable ScrollPane pane);
        void scrollToBottomInstant(@Nullable ScrollPane pane);
    }

    private final Host host;
    private final Table page;
    private final Table list;
    private final ScrollPane scroll;

    private int lastSnapshotsVersion = -1;
    private int lastSnapshotsCount = -1;
    private int scrollTaskSeq = 0;
    private boolean lastTabVisible = false;
    private boolean pendingSnapToBottom = false;
    private @Nullable String expandedSnapshotId = null;
    private final ObjectFloatMap<String> snapshotExpandAnims = new ObjectFloatMap<>();

    public SnapshotsPanel(Host host){
        this.host = host;

        page = new Table();
        page.top().left();

        list = new Table();
        list.top().left().margin(SidebarTheme.HEADER_HEIGHT + 4f, 6f, 6f, 6f);

        scroll = new ScrollPane(list, Styles.noBarPane);
        scroll.setScrollingDisabled(true, false);
        scroll.setFadeScrollBars(true);
        host.guardScrollFocus(scroll);

        Table snapshotsJump = host.createScrollBottomOverlay(scroll, () -> !host.isAtBottom(scroll), () -> 0, () -> host.scrollToBottom(scroll));
        page.stack(scroll, snapshotsJump).width(SidebarTheme.DRAWER_WIDTH).growY().top().left().row();

        Table footer = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.28f * parentAlpha);
                SidebarTheme.fillBottomRightChamferedRect(x, y, width, height, Scl.scl(12f - SidebarTheme.FRAME_BORDER));
                Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                Fill.crect(x, y + height - Scl.scl(1f), width, Scl.scl(1f));
                Draw.reset();
            }
        };
        footer.left().margin(4f, 8f, 4f, 12f);

        TextButton.TextButtonStyle snapBtnStyle = new TextButton.TextButtonStyle(Styles.flatt);
        snapBtnStyle.font = Fonts.small;
        TextButton snapBtn = footer.button("@sidebar.snapshots.take", Icon.save, snapBtnStyle, () -> {
            if(control != null && control.snapshots != null){
                control.snapshots.takeSnapshot(true);
            }
        }).height(26f).padRight(8f).get();
        snapBtn.getLabel().setStyle(Styles.smallLabel);
        snapBtn.update(() -> snapBtn.setDisabled(control == null || control.snapshots == null || !control.snapshots.canTakeSnapshot()));

        footer.label(() -> {
            if(control == null || control.snapshots == null) return "";
            if(state != null && state.gameOver) return "[scarlet]" + Core.bundle.get("sidebar.snapshots.gameover", "Game Over") + "[]";
            if(state != null && state.isPaused()) return "[lightgray]" + Core.bundle.get("sidebar.snapshots.paused", "Paused") + "[]";
            return "[lightgray]" + Core.bundle.format("sidebar.snapshots.next", SnapshotsDialog.formatCountdown(control.snapshots.secondsUntilNextAuto())) + "[]";
        }).style(Styles.smallLabel).right().growX().get().setAlignment(Align.right);

        page.add(footer).width(SidebarTheme.DRAWER_WIDTH).height(34f).left();
    }

    public Table page(){ return page; }

    public void resetOnMenuExit(){
        expandedSnapshotId = null;
        lastSnapshotsCount = -1;
        lastSnapshotsVersion = -1;
        pendingSnapToBottom = false;
        scrollTaskSeq++;
        snapshotExpandAnims.clear();
    }

    public void snapVisualScroll(){
        scrollTaskSeq++;
        scroll.layout();
        if(pendingSnapToBottom){
            pendingSnapToBottom = false;
            host.scrollToBottomInstant(scroll);
        }else{
            scroll.updateVisualScroll();
        }
    }

    public void sync(boolean snapshotsTabVisible){
        lastTabVisible = snapshotsTabVisible;
        if(!snapshotsTabVisible){
            if(!snapshotExpandAnims.isEmpty()){
                for(ObjectFloatMap.Entry<String> e : snapshotExpandAnims.entries()){
                    float goal = e.key != null && e.key.equals(expandedSnapshotId) ? 1f : 0f;
                    if(Math.abs(e.value - goal) > 1e-4f){
                        snapshotExpandAnims.put(e.key, goal);
                    }
                }
            }
            if(Math.abs(scroll.getVisualScrollY() - scroll.getScrollY()) > 0.5f){
                scroll.updateVisualScroll();
            }
        }
        rebuild(false, true, snapshotsTabVisible);
    }

    public void rebuild(boolean force, boolean allowAutoFollow, boolean tabVisible){
        if(control == null || control.snapshots == null) return;
        int curVersion = control.snapshots.version();
        if(!force && lastSnapshotsVersion == curVersion) return;
        lastSnapshotsVersion = curVersion;

        Seq<SnapshotEntry> entries = control.snapshots.getEntries();
        boolean countChanged = entries.size != lastSnapshotsCount;
        lastSnapshotsCount = entries.size;
        if(expandedSnapshotId != null && !entries.contains(e -> expandedSnapshotId.equals(e.id))){
            expandedSnapshotId = null;
        }

        boolean follow = allowAutoFollow && countChanged && (host.isAtBottom(scroll) || pendingSnapToBottom);
        float prevScrollY = scroll.getScrollY();
        list.clearChildren();

        int liveIdx = control.snapshots.getCurrentInsertionIndex();
        TextureRegion def = Core.atlas.find("nomap");

        for(int i = 0; i <= entries.size; i++){
            if(i == liveIdx){
                list.add(buildLiveSnapshotCard(def)).width(SidebarTheme.DRAWER_WIDTH - 18f).left().padBottom(5f).row();
            }
            if(i >= entries.size) break;
            SnapshotEntry entry = entries.get(i);
            SnapshotsDialog.ExpandableSnapshotCard card = new SnapshotsDialog.ExpandableSnapshotCard(
                true,
                entry,
                def,
                () -> expandedSnapshotId,
                id -> expandedSnapshotId = id.equals(expandedSnapshotId) ? null : id,
                snapshotExpandAnims,
                scroll,
                () -> {
                    if(entry.id.equals(expandedSnapshotId)){
                        expandedSnapshotId = null;
                    }
                    snapshotExpandAnims.remove(entry.id, 0f);
                }
            );
            list.add(card).width(SidebarTheme.DRAWER_WIDTH - 18f).left().padBottom(5f).row();
        }
        if(entries.isEmpty()){
            list.add("[lightgray]" + Core.bundle.get("sidebar.snapshots.empty", "No saved snapshots yet.\nUse Take Snapshot below or wait for auto-save.") + "[]", Styles.smallLabel)
                .wrap().width(SidebarTheme.DRAWER_WIDTH - 24f).pad(8f).left().row();
        }
        if(follow){
            if(tabVisible){
                pendingSnapToBottom = false;
                int seq = ++scrollTaskSeq;
                Time.runTask(0f, () -> {
                    if(seq != scrollTaskSeq) return;
                    if(lastTabVisible){
                        host.scrollToBottom(scroll);
                    }else{
                        host.scrollToBottomInstant(scroll);
                    }
                });
            }else{
                scrollTaskSeq++;
                host.scrollToBottomInstant(scroll);
                pendingSnapToBottom = scroll.getHeight() <= 1f;
            }
        }else{
            scrollTaskSeq++;
            scroll.layout();
            scroll.setScrollY(Mathf.clamp(prevScrollY, 0f, scroll.getMaxY()));
            scroll.updateVisualScroll();
            if(scroll.getHeight() <= 1f){
                int seq = scrollTaskSeq;
                Time.runTask(0f, () -> {
                    if(seq != scrollTaskSeq) return;
                    scroll.layout();
                    scroll.setScrollY(Mathf.clamp(prevScrollY, 0f, scroll.getMaxY()));
                    scroll.updateVisualScroll();
                });
            }
        }
    }

    private Table buildLiveSnapshotCard(TextureRegion fallbackTex){
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                SnapshotsDialog.drawLiveCardBackground(x, y, width, height, Scl.scl(6f), parentAlpha, state != null && state.gameOver);
            }
        };
        card.left().margin(8f, 8f, 8f, 8f);

        Texture liveTex = (!headless && renderer != null && renderer.minimap != null) ? renderer.minimap.getTexture() : null;
        TextureRegion initReg = (liveTex != null && !liveTex.isDisposed()) ? new TextureRegion(liveTex) : fallbackTex;
        BorderImage liveImg = new BorderImage(initReg, 2f);
        liveImg.setScaling(Scaling.fit);
        card.add(liveImg).update(im -> {
            TextureRegionDrawable draw = (TextureRegionDrawable)im.getDrawable();
            Texture tex = (!headless && renderer != null && renderer.minimap != null) ? renderer.minimap.getTexture() : null;
            if(tex != null && !tex.isDisposed()){
                if(draw.getRegion() == fallbackTex || draw.getRegion().texture != tex){
                    draw.setRegion(new TextureRegion(tex));
                }
            }else if(draw.getRegion().texture.isDisposed()){
                draw.setRegion(fallbackTex);
            }
        }).size(64f).padRight(8f).left();

        Table right = new Table();
        right.top().left();

        right.table(topRow -> {
            topRow.left();
            topRow.label(() -> "[accent]W" + (state != null ? state.wave : 1) + "[]")
                .style(Styles.smallOutlineLabel).padRight(5f).left();
            topRow.label(() -> Strings.formatMillis(control != null && control.snapshots != null ? control.snapshots.getCurrentPlaytimeMs() : 0L))
                .style(Styles.smallLabel).color(Color.lightGray).growX().left();
            topRow.label(() -> (state != null && state.gameOver) ? "[scarlet]\u25cf LIVE[]" : "[#52f2a8]\u25cf LIVE[]")
                .style(Styles.smallOutlineLabel).right().padLeft(4f);
        }).height(22f).growX().left().row();

        right.table(bottomRow -> {
            bottomRow.left();
            bottomRow.label(() -> {
                if(state != null && state.gameOver) return "[scarlet]" + Core.bundle.get("sidebar.snapshots.gameoverpaused", "Game Over \u2014 Paused") + "[]";
                SnapshotEntry anchor = control != null && control.snapshots != null ? control.snapshots.getCurrentAnchorEntry() : null;
                String prefix = anchor != null ? ("[lightgray]" + Core.bundle.format("sidebar.snapshots.fromwave", anchor.wave) + " \u2022 ") : "[lightgray]";
                if(state != null && state.isPaused()){
                    return prefix + Core.bundle.get("sidebar.snapshots.paused", "Paused") + "[]";
                }
                float sec = control != null && control.snapshots != null ? control.snapshots.secondsUntilNextAuto() : 0f;
                return prefix + Core.bundle.format("sidebar.snapshots.next", SnapshotsDialog.formatCountdown(sec)) + "[]";
            }).style(Styles.smallLabel).growX().left();

            bottomRow.add(SnapshotsDialog.createSnapshotIconButton(
                () -> Icon.save,
                34f, 20f,
                () -> Color.white,
                () -> Color.white,
                () -> false,
                () -> control == null || control.snapshots == null || !control.snapshots.canTakeSnapshot(),
                () -> Core.bundle.get("sidebar.snapshots.takenow", "Take Snapshot Now"),
                () -> {
                    if(control != null && control.snapshots != null){
                        control.snapshots.takeSnapshot(true);
                    }
                }
            )).size(34f).padLeft(4f).right();
        }).height(36f).growX().left().padTop(6f);

        card.add(right).growX().minWidth(0f).minHeight(64f).left();
        return card;
    }
}
