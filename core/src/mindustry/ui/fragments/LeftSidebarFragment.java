package mindustry.ui.fragments;

import arc.*;
import arc.Input.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.GameState.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;
import mindustry.ui.sidebar.*;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Collapsible dark-glass Left Command Sidebar containing Chat, Alerts, Console, and Stickers Watchlist.
 * Controlled by {@link ForkQoL#leftSidebar}; when disabled, vanilla ChatFragment and ConsoleFragment take over.
 */
public class LeftSidebarFragment extends Table{
    public static final float RAIL_WIDTH = 46f;
    public static final float DIVIDER_WIDTH = 2f;
    public static final float DRAWER_WIDTH = 300f;
    public static final float FRAME_BORDER = 2f;
    public static final float TOTAL_WIDTH = RAIL_WIDTH + DIVIDER_WIDTH + DRAWER_WIDTH + FRAME_BORDER;
    private static final Color dividerColor = new Color(0.86f, 0.88f, 0.92f, 0.45f);
    public static final float EDGE_TRIGGER_WIDTH = 10f;
    public static final float HEADER_HEIGHT = 62f;
    public static final float HEADER_RIGHT_GAP = 38f;
    public static final float JUMP_BOTTOM_MIN_SIZE = 42f;
    public static final float HOVER_DWELL_SEC = 0.14f;
    public static final float STICKER_DWELL_SEC = 0.04f;
    public static final float LEAVE_GRACE_SEC = 0.25f;

    public enum TabId{
        chat("Chat"),
        alerts("Watcher"),
        console("Console"),
        stickers("Stickers"),
        snapshots("Rewind"),
        schematics("Schematics");

        public final String title;

        TabId(String title){
            this.title = title;
        }
    }

    private static class SidebarTab{
        final TabId id;
        final Drawable icon;
        final Boolp visible;
        final Intp badgeCount;
        final Boolp badgeCritical;
        final Table page;

        SidebarTab(TabId id, Drawable icon, Boolp visible, Intp badgeCount, Boolp badgeCritical, Table page){
            this.id = id;
            this.icon = icon;
            this.visible = visible;
            this.badgeCount = badgeCount;
            this.badgeCritical = badgeCritical;
            this.page = page;
        }
    }

    public static class ServerOverlayEntry{
        public static final float REFRESH_GRACE_SEC = 0.45f;
        public static final float SHRINK_HOLD_SEC = 2.0f;

        public final String key;
        public final @Nullable String id;
        public final int align, top, left, bottom, right;
        public final long order;
        public String text;
        public float remainingSec;
        public boolean infinite;
        public @Nullable Label label;
        public float heldMinHeight = 0f;
        public float shrinkHoldSec = 0f;

        public ServerOverlayEntry(String key, @Nullable String id, int align, int top, int left, int bottom, int right, long order, String text, float duration){
            this.key = key;
            this.id = id;
            this.align = align;
            this.top = top;
            this.left = left;
            this.bottom = bottom;
            this.right = right;
            this.order = order;
            this.text = text;
            this.remainingSec = duration;
            this.infinite = !Float.isFinite(duration) || duration >= 1e7f;
        }
    }

    public static class CollapsedChatEntry{
        public static final float LIFETIME_SEC = 10.0f;
        public static final float FADE_SEC = 1.0f;

        public final long seq;
        public final long createdMillis;
        public final String message;
        public float remainingSec = LIFETIME_SEC;

        public CollapsedChatEntry(long seq, long createdMillis, String message){
            this.seq = seq;
            this.createdMillis = createdMillis;
            this.message = message;
        }

        public float alpha(){
            return remainingSec >= FADE_SEC ? 1f : Mathf.clamp(remainingSec / FADE_SEC);
        }
    }

    public final SidebarAlerts alerts = new SidebarAlerts();

    private final Seq<SidebarTab> tabs = new Seq<>();

    private TabId activeTab = TabId.chat;
    private boolean expanded = false;
    private boolean pinned = false;
    private boolean openedByEnter = false;
    private boolean enterSessionHovered = false;
    private boolean lastTouched = false;
    private boolean lastFrameHasDialog = false;
    private float openAnim = 0f;
    private float dwellTimer = 0f;
    private float leaveTimer = 0f;
    private boolean lastFrameHadOtherFocus = false;

    private Table rootBox;
    private Table railTable;
    private Table drawerWrap;
    private Cell<Table> drawerCell;
    private Table drawerInner;
    private Table headerTable;
    private Label headerTitleLabel;
    private Drawable activeHeaderIcon = Icon.chat;
    private Table pageHost;
    private static final float TOP_INSET_STABLE_SEC = 0.18f;
    private @Nullable Cell<Table> topSpacerCell;
    private float lastTopInset = -1f;
    private float pendingTopInset = -1f;
    private float pendingTopInsetStableSec = 0f;
    private float topInsetCheckTimer = 1f;
    private float lastDrawerWidth = -1f;
    private Table bodyRow;
    private Element stickerEdgeHint;
    private @Nullable Element stickerDropOverlay;
    private @Nullable Element stickerDragOverlay;

    // Modular sidebar panels
    private final CollapsedHudPanel collapsedHudPanel;
    private final SchematicsPanel schematicsPanel;
    private final StickersPanel stickersPanel;
    private @Nullable ChatPanel chatPanel;
    private @Nullable WatchersPanel watchersPanel;
    private @Nullable ConsolePanel consolePanel;
    private @Nullable SnapshotsPanel snapshotsPanel;

    public LeftSidebarFragment(){
        alerts.registerEvents();
        collapsedHudPanel = new CollapsedHudPanel(
            alerts,
            new CollapsedHudPanel.ChatRowHost(){
                @Override
                public String chatMessageFingerprint(String rawMsg, String targetLang){
                    return chatPanel != null ? chatPanel.chatMessageFingerprint(rawMsg, targetLang) : rawMsg;
                }

                @Override
                public void populateChatMessageContent(Table container, String rawMsg, String targetLang, float maxWidth, @Nullable Floatp alphaSupplier){
                    if(chatPanel != null){
                        chatPanel.populateChatMessageContent(container, rawMsg, targetLang, maxWidth, alphaSupplier);
                    }
                }

                @Override
                public void onCollapsedChatClicked(String rawMsg, String targetLang){
                    if(chatPanel != null){
                        chatPanel.onCollapsedChatClicked(rawMsg, targetLang);
                    }
                }
            },
            () -> !expanded && openAnim < 0.05f && !isHoldingExternalSticker()
        );
        schematicsPanel = new SchematicsPanel(new SchematicsPanel.Host(){
            @Override
            public boolean isRailButtonHovered(Element btn){
                return LeftSidebarFragment.this.isRailButtonHovered(btn);
            }

            @Override
            public void drawRailButtonBg(float x, float y, float width, float height, boolean lit, float hoverAnim, float pressAnim, boolean pulseAccent, float parentAlpha){
                LeftSidebarFragment.this.drawRailButtonBg(x, y, width, height, lit, hoverAnim, pressAnim, pulseAccent, parentAlpha);
            }

            @Override
            public boolean isTagActive(String tag){
                return expanded && activeTab == TabId.schematics && tag.equals(schematicsPanel.activeTag());
            }

            @Override public boolean isPinned(){ return pinned; }
            @Override public void setPinned(boolean value){ pinned = value; }
            @Override public void clearOpenedByEnter(){ openedByEnter = false; }

            @Override
            public void guardScrollFocus(ScrollPane pane){
                LeftSidebarFragment.this.guardScrollFocus(pane);
            }

            @Override
            public void openSchematicsTabForTag(String tag){
                openSchematicTag(tag);
            }

            @Override
            public void updateSchematicsHeaderTitle(String strippedTitle){
                if(headerTitleLabel != null) headerTitleLabel.setText(strippedTitle);
            }

            @Override
            public void fallbackToChatTab(){
                switchTabContent(TabId.chat);
            }

            @Override
            public void blurSidebarInputs(){
                LeftSidebarFragment.this.blurSidebarInputs();
            }

            @Override
            public void collapseSidebar(){
                LeftSidebarFragment.this.collapseSidebar();
            }
        });
        stickersPanel = new StickersPanel(new StickersPanel.Host(){
            @Override
            public void guardScrollFocus(ScrollPane pane){
                LeftSidebarFragment.this.guardScrollFocus(pane);
            }

            @Override
            public void scrollToBottom(@Nullable ScrollPane pane){
                LeftSidebarFragment.this.scrollToBottom(pane);
            }

            @Override
            public boolean isPointOverSidebar(float stageX, float stageY){
                return LeftSidebarFragment.this.isPointOverSidebar(stageX, stageY);
            }

            @Override
            public void openStickersTab(){
                openTab(TabId.stickers, false);
            }
        });

        Events.on(WorldLoadEvent.class, e -> {
            topInsetCheckTimer = 1f;
            lastTopInset = -1f;
            pendingTopInset = -1f;
            pendingTopInsetStableSec = 0f;
            clearWatchlist();
            clearServerOverlays();
            clearCollapsedChats();
            if((net == null || !net.active()) && ui != null && ui.chatfrag != null) ui.chatfrag.clearMessages();
        });
        Events.on(ResetEvent.class, e -> {
            topInsetCheckTimer = 1f;
            lastTopInset = -1f;
            pendingTopInset = -1f;
            pendingTopInsetStableSec = 0f;
            clearWatchlist();
            clearServerOverlays();
            clearCollapsedChats();
            if((net == null || !net.active()) && ui != null && ui.chatfrag != null) ui.chatfrag.clearMessages();
        });
        Events.on(StateChangeEvent.class, e -> {
            if(e.to == State.menu){
                if(snapshotsPanel != null) snapshotsPanel.resetOnMenuExit();
                clearWatchlist();
                clearServerOverlays();
                clearCollapsedChats();
                onDisabled();
            }
        });
    }

    public void build(Group parent){
        setFillParent(true);
        touchable = Touchable.childrenOnly;
        top().left();

        visible(() -> state != null && state.isGame() && !state.isEditor() && ui != null && ui.hudfrag != null && ui.hudfrag.shown() && ForkQoL.isLeftSidebarActive());

        Table topHolder = new Table();
        topHolder.touchable = Touchable.disabled;
        topSpacerCell = add(topHolder).height(132f).left();
        row();

        bodyRow = new Table();
        bodyRow.touchable = Touchable.childrenOnly;
        bodyRow.top().left();

        buildPages();
        buildRail();
        buildDrawer();

        stickerEdgeHint = new Element(){
            @Override
            public void draw(){
                float pulse = 0.65f + 0.35f * Mathf.absin(Time.time, 5f, 1f);
                Draw.color(1f, 1f, 1f, pulse * parentAlpha);
                Tex.sidelineOver.draw(x, y, Scl.scl(7f), height);
                Draw.reset();
            }
        };
        stickerEdgeHint.touchable = Touchable.disabled;
        stickerEdgeHint.visible(() -> false);

        rootBox = new Table();
        rootBox.touchable = Touchable.childrenOnly;
        rootBox.top().left();
        drawerCell = rootBox.add(drawerWrap).width(0f).growY().top().left();

        Stack overlayStack = new Stack(rootBox, collapsedHudPanel.root(), stickerEdgeHint);
        overlayStack.touchable = Touchable.childrenOnly;
        bodyRow.add(overlayStack).growY().top().left().padBottom(6f);

        add(bodyRow).growY().top().left();

        update(this::updateSidebar);
        parent.addChild(this);

        stickerDropOverlay = new Element(){
            {
                touchable = Touchable.disabled;
                setFillParent(true);
            }

            @Override
            public void draw(){
                if(!LeftSidebarFragment.this.visible || !isHoldingExternalSticker() || bodyRow == null) return;
                Vec2 origin = bodyRow.localToStageCoordinates(Tmp.v1.set(0f, 0f));
                float bx = 0f, by = origin.y, bw = Scl.scl(TOTAL_WIDTH), bh = bodyRow.getHeight();
                if(bh <= Scl.scl(20f)) return;

                boolean dropGlow = isPointOverSidebarArea(Core.input.mouseX(), Core.input.mouseY());
                float pulse = 0.5f + 0.5f * Mathf.sin(Time.globalTime * 0.25f);
                float outerCut = Scl.scl(12f);

                Draw.color(0.02f, 0.025f, 0.035f, (dropGlow ? 0.80f : 0.68f) * parentAlpha);
                fillBottomRightChamferedRect(bx, by, bw, bh, outerCut);

                Draw.color(Pal.accent, (dropGlow ? 0.18f : 0.06f) * parentAlpha);
                fillBottomRightChamferedRect(bx, by, bw, bh, outerCut);

                float pad = Scl.scl(7f);
                float sx = bx + pad, sy = by + pad, sw = bw - pad * 2f, sh = bh - pad * 2f;
                Draw.color(Color.white, (dropGlow ? (0.85f + 0.15f * pulse) : 0.62f) * parentAlpha);
                drawBottomRightChamferedDashedOutline(sx, sy, sw, sh, Scl.scl(8f), Scl.scl(2f), Scl.scl(8f), Scl.scl(5f));

                float cx = sx + sw * 0.5f, cy = sy + sh * 0.5f;
                float iconSize = Scl.scl(32f) * (dropGlow ? (1.06f + 0.06f * pulse) : 1f);
                Draw.color(0f, 0f, 0f, (dropGlow ? 0.58f : 0.40f) * parentAlpha);
                Fill.circle(cx, cy, iconSize * 0.72f);
                Draw.color(dropGlow ? Pal.accent : Color.white, (dropGlow ? 0.96f : 0.78f) * parentAlpha);
                Icon.download.draw(cx - iconSize * 0.5f, cy - iconSize * 0.5f, iconSize, iconSize);
                Draw.reset();
            }
        };
        parent.addChild(stickerDropOverlay);

        stickerDragOverlay = stickersPanel.createDragOverlay();
        parent.addChild(stickerDragOverlay);
    }

    private void buildPages(){
        tabs.clear();
        tabs.add(new SidebarTab(TabId.chat, Icon.chat, () -> true, () -> chatPanel != null ? chatPanel.unreadCount() : 0, () -> false, buildChatPage()));
        tabs.add(new SidebarTab(TabId.alerts, Icon.eye, () -> true, alerts::alertBadgeCount, alerts::hasCritical, buildAlertsPage()));
        tabs.add(new SidebarTab(TabId.console, Icon.terminal, () -> Core.settings.getBool("console", false), () -> 0, () -> false, buildConsolePage()));
        tabs.add(new SidebarTab(TabId.stickers, SnapshotsDialog.getStickersIcon(), () -> true, stickersPanel::count, () -> false, stickersPanel.buildPage()));
        tabs.add(new SidebarTab(TabId.snapshots, SnapshotsDialog.getRewindIcon(), () -> ForkQoL.autoSnapshots && (net == null || !net.client()) && (state == null || !state.isEditor()), () -> control != null && control.snapshots != null ? control.snapshots.getEntries().size : 0, () -> false, buildSnapshotsPage()));
        tabs.add(new SidebarTab(TabId.schematics, Icon.paste, () -> true, () -> 0, () -> false, schematicsPanel.buildPage()));
    }

    private Element createShadowedIcon(Prov<Drawable> iconProv, float iconSize){
        return createShadowedIcon(iconProv, iconSize, () -> 1f, () -> 0f);
    }

    private Element createShadowedIcon(Prov<Drawable> iconProv, float iconSize, Floatp scaleProv){
        return createShadowedIcon(iconProv, iconSize, scaleProv, () -> 0f);
    }

    private Element createShadowedIcon(Prov<Drawable> iconProv, float iconSize, Floatp scaleProv, Floatp yOffsetProv){
        Element el = new Element(){
            @Override
            public void draw(){
                Drawable icon = iconProv.get();
                if(icon == null) return;
                float off = Scl.scl(1.3f);
                if(icon instanceof TransformDrawable td){
                    float nat = Math.max(1f, icon.getMinWidth());
                    float sc = (iconSize > 0f ? (Scl.scl(iconSize) / nat) : 1f) * scaleProv.get();
                    float cx = x + width * 0.5f;
                    float cy = y + height * 0.5f + Scl.scl(yOffsetProv.get());
                    Draw.color(0f, 0f, 0f, 0.58f * parentAlpha);
                    td.draw(cx + off, cy - off, 0f, 0f, 0f, 0f, sc, sc, 0f);
                    Draw.color(1f, 1f, 1f, parentAlpha);
                    td.draw(cx, cy, 0f, 0f, 0f, 0f, sc, sc, 0f);
                }else{
                    float sz = Scl.scl(iconSize) * scaleProv.get();
                    float ix = x + (width - sz) * 0.5f;
                    float iy = y + (height - sz) * 0.5f + Scl.scl(yOffsetProv.get());
                    Draw.color(0f, 0f, 0f, 0.58f * parentAlpha);
                    icon.draw(ix + off, iy - off, sz, sz);
                    Draw.color(1f, 1f, 1f, parentAlpha);
                    icon.draw(ix, iy, sz, sz);
                }
                Draw.reset();
            }
        };
        el.touchable = Touchable.disabled;
        return el;
    }

    private static void fillBottomRightChamferedRect(float x, float y, float w, float h, float cut){
        if(w <= 0f || h <= 0f) return;
        float c = Math.min(Math.max(0f, cut), Math.min(w, h));
        Fill.crect(x, y + c, w, h - c);
        Fill.crect(x, y, w - c, c);
        if(c > 0f){
            Fill.tri(x + w - c, y, x + w - c, y + c, x + w, y + c);
        }
    }

    private static void strokeBottomRightChamferedEdges(float x, float y, float w, float h, float cut, float stroke, boolean closeTop){
        if(w <= stroke || h <= stroke) return;
        float half = stroke * 0.5f;
        float y0 = y + half, x1 = x + w - half;
        float y1 = closeTop ? y + h - half : y + h;
        float c = Math.min(Math.max(0f, cut), Math.min(w - stroke, h - stroke));
        Lines.stroke(stroke);
        Lines.beginLine();
        Lines.linePoint(x, y0);
        Lines.linePoint(x1 - c, y0);
        Lines.linePoint(x1, y0 + c);
        Lines.linePoint(x1, y1);
        if(closeTop){
            Lines.linePoint(x, y1);
        }
        Lines.endLine(false);
    }

    private static void fillOctagonRect(float x, float y, float w, float h, float cut){
        if(w <= 0f || h <= 0f) return;
        float c = Math.min(Math.max(0f, cut), Math.min(w, h) * 0.45f);
        Fill.crect(x + c, y, w - c * 2f, h);
        Fill.crect(x, y + c, c, h - c * 2f);
        Fill.crect(x + w - c, y + c, c, h - c * 2f);
        if(c > 0f){
            Fill.tri(x, y + c, x + c, y + c, x + c, y);
            Fill.tri(x + w - c, y, x + w - c, y + c, x + w, y + c);
            Fill.tri(x + w - c, y + h, x + w - c, y + h - c, x + w, y + h - c);
            Fill.tri(x, y + h - c, x + c, y + h - c, x + c, y + h);
        }
    }

    private static void strokeOctagonRect(float x, float y, float w, float h, float cut, float stroke){
        if(w <= stroke || h <= stroke) return;
        float half = stroke * 0.5f;
        float x0 = x + half, y0 = y + half, x1 = x + w - half, y1 = y + h - half;
        float c = Math.min(Math.max(0f, cut), Math.min(x1 - x0, y1 - y0) * 0.45f);
        Lines.stroke(stroke);
        Lines.beginLine();
        Lines.linePoint(x0 + c, y0);
        Lines.linePoint(x1 - c, y0);
        Lines.linePoint(x1, y0 + c);
        Lines.linePoint(x1, y1 - c);
        Lines.linePoint(x1 - c, y1);
        Lines.linePoint(x0 + c, y1);
        Lines.linePoint(x0, y1 - c);
        Lines.linePoint(x0, y0 + c);
        Lines.endLine(true);
    }

    private static void drawBottomRightChamferedDashedOutline(float x, float y, float w, float h, float cut, float stroke, float dashLen, float gapLen){
        if(w <= stroke || h <= stroke) return;
        float half = stroke * 0.5f;
        float x0 = x + half, y0 = y + half, x1 = x + w - half, y1 = y + h - half;
        float c = Math.min(Math.max(0f, cut), Math.min(x1 - x0, y1 - y0));
        Lines.stroke(stroke);

        float[] px = {x0, x1 - c, x1, x1, x0, x0};
        float[] py = {y0, y0, y0 + c, y1, y1, y0};
        float cycle = dashLen + gapLen;
        float phase = 0f;

        for(int i = 0; i < 5; i++){
            float ax = px[i], ay = py[i], bx = px[i + 1], by = py[i + 1];
            float dx = bx - ax, dy = by - ay;
            float segLen = Mathf.len(dx, dy);
            if(segLen <= 0.001f) continue;
            float nx = dx / segLen, ny = dy / segLen;
            float pos = 0f;
            while(pos < segLen){
                float inCycle = phase % cycle;
                if(inCycle < dashLen){
                    float step = Math.min(dashLen - inCycle, segLen - pos);
                    Lines.line(ax + nx * pos, ay + ny * pos, ax + nx * (pos + step), ay + ny * (pos + step), false);
                    pos += step;
                    phase += step;
                }else{
                    float step = Math.min(cycle - inCycle, segLen - pos);
                    pos += step;
                    phase += step;
                }
            }
        }
    }

    private void drawRailButtonBg(float x, float y, float width, float height, boolean lit, float hoverAnim, float pressAnim, boolean pulseAccent, float parentAlpha){
        float targetSq = Mathf.lerp(Scl.scl(34f), Scl.scl(39f), hoverAnim) - Scl.scl(4f) * pressAnim;
        float sq = Math.min(targetSq, Math.min(width, height) - Scl.scl(4f));
        float sx = x + (width - sq) * 0.5f;
        float sy = y + (height - sq) * 0.5f;
        float alpha;
        if(lit){
            alpha = Mathf.clamp(Mathf.lerp(0.38f, 0.48f, hoverAnim) + 0.14f * pressAnim, 0f, 0.65f);
        }else if(pulseAccent){
            float pulse = 0.5f + 0.5f * Mathf.absin(Time.time, 5f, 1f);
            alpha = 0.20f + 0.24f * pulse + 0.14f * pressAnim;
        }else{
            alpha = Mathf.clamp(Mathf.lerp(0.12f, 0.26f, hoverAnim) + 0.16f * pressAnim, 0f, 0.52f);
        }
        Draw.color(1f, 1f, 1f, alpha * parentAlpha);
        Fill.crect(sx, sy, sq, sq);
        Draw.reset();
    }

    private boolean isRailButtonHovered(Element btn){
        if(!expanded || openAnim <= 0.6f || Core.scene.hasDialog()) return false;
        float mx = Core.input.mouseX(), my = Core.input.mouseY();
        if(mx < 0f || my < 0f || mx > Core.graphics.getWidth() || my > Core.graphics.getHeight()) return false;
        return isPointOverActor(btn, mx, my);
    }

    private void buildRail(){
        railTable = new Table(Styles.black8);
        railTable.top().margin(4f, 0f, 4f, 0f);
        railTable.touchable = Touchable.enabled;
        railTable.addCaptureListener(new InputListener(){
            @Override
            public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                if(!expanded || openAnim < 0.9f || Core.scene.hasDialog() || RangeViewerOverlay.isConsumingScroll()) return false;
                if(Math.abs(amountY) <= 0.001f) return false;
                stepSidebarToolSlot(amountY > 0f ? 1 : -1);
                event.stop();
                return true;
            }
        });
        railTable.update(() -> {
            if(!expanded || openAnim < 0.9f || Core.scene.hasDialog()){
                if(Core.scene.getScrollFocus() == railTable){
                    Core.scene.setScrollFocus(null);
                }
                return;
            }
            Element res = Core.scene.getHoverElement();
            if(res != null && res.isDescendantOf(railTable)){
                if(Core.scene.getScrollFocus() != railTable){
                    Core.scene.setScrollFocus(railTable);
                }
            }else if(Core.scene.getScrollFocus() == railTable){
                Core.scene.setScrollFocus(null);
            }
        });

        for(int i = 0; i < tabs.size; i++){
            SidebarTab tab = tabs.get(i);
            if(tab.id == TabId.schematics) continue;
            final boolean[] pressed = {false};
            final float[] hoverAnim = {0f};
            final float[] pressAnim = {0f};

            Table btn = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    boolean isActive = expanded && activeTab == tab.id;
                    boolean stickerDropHint = tab.id == TabId.stickers && isHoldingExternalSticker();
                    drawRailButtonBg(x, y, width, height, isActive, hoverAnim[0], pressAnim[0], stickerDropHint, parentAlpha);
                }
            };
            btn.touchable = Touchable.enabled;
            btn.addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        pressed[0] = true;
                    }
                    return false;
                }
            });
            btn.update(() -> {
                boolean over = isRailButtonHovered(btn);
                if(!over || !Core.input.isTouched()){
                    pressed[0] = false;
                }
                hoverAnim[0] = Mathf.lerpDelta(hoverAnim[0], over ? 1f : 0f, 0.28f);
                pressAnim[0] = Mathf.lerpDelta(pressAnim[0], pressed[0] ? 1f : 0f, 0.45f);
            });
            btn.add(createShadowedIcon(() -> tab.icon, 22f, () -> 1f + 0.22f * hoverAnim[0] - 0.18f * pressAnim[0], () -> -1.2f * pressAnim[0])).size(RAIL_WIDTH, 44f);
            btn.clicked(() -> {
                if(!tab.visible.get()) return;
                openedByEnter = false;
                if(expanded && activeTab == tab.id && pinned){
                    pinned = false;
                    collapseSidebar();
                }else{
                    openTab(tab.id, false);
                }
            });

            btn.visible(tab.visible);
            railTable.collapser(c -> c.add(btn).size(RAIL_WIDTH, 44f), tab.visible).width(RAIL_WIDTH).row();
        }

        railTable.image().color(dividerColor).height(2f).growX().padTop(3f).padBottom(3f).row();

        Table schematicRailList = schematicsPanel.buildRailList();
        ScrollPane railTagScroll = new ScrollPane(schematicRailList, Styles.noBarPane);
        railTagScroll.setScrollingDisabled(true, false);
        railTagScroll.setFadeScrollBars(false);
        railTagScroll.setOverscroll(false, false);
        guardScrollFocus(railTagScroll);
        railTable.add(railTagScroll).width(RAIL_WIDTH).growY().top().row();

        final boolean[] addTagPressed = {false};
        final float[] addTagHoverAnim = {0f};
        final float[] addTagPressAnim = {0f};
        Table addTagBtn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                drawRailButtonBg(x, y, width, height, false, addTagHoverAnim[0], addTagPressAnim[0], false, parentAlpha);
            }
        };
        addTagBtn.touchable = Touchable.enabled;
        addTagBtn.addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseLeft && pointer == 0){
                    addTagPressed[0] = true;
                }
                return false;
            }
        });
        addTagBtn.update(() -> {
            boolean over = isRailButtonHovered(addTagBtn);
            if(!over || !Core.input.isTouched()){
                addTagPressed[0] = false;
            }
            addTagHoverAnim[0] = Mathf.lerpDelta(addTagHoverAnim[0], over ? 1f : 0f, 0.28f);
            addTagPressAnim[0] = Mathf.lerpDelta(addTagPressAnim[0], addTagPressed[0] ? 1f : 0f, 0.45f);
        });
        addTagBtn.add(createShadowedIcon(() -> Icon.addSmall, 16f, () -> 1f + 0.25f * addTagHoverAnim[0] - 0.20f * addTagPressAnim[0], () -> -1.2f * addTagPressAnim[0])).size(RAIL_WIDTH, 38f);
        addTagBtn.clicked(() -> {
            openedByEnter = false;
            schematicsPanel.showManageTagsDialog(this::onSchematicTagsChanged);
        });
        addTagBtn.addListener(new Tooltip(t -> t.label(() -> "Manage Sidebar Schematic Tags").style(Styles.outlineLabel)));
        railTable.add(addTagBtn).size(RAIL_WIDTH, 38f).row();

        railTable.image().color(dividerColor).height(2f).growX().padTop(2f).padBottom(2f).row();

        final boolean[] pinPressed = {false};
        final float[] pinHoverAnim = {0f};
        final float[] pinPressAnim = {0f};
        Table pinBtn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                drawRailButtonBg(x, y, width, height, pinned, pinHoverAnim[0], pinPressAnim[0], false, parentAlpha);
            }
        };
        pinBtn.touchable = Touchable.enabled;
        pinBtn.addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseLeft && pointer == 0){
                    pinPressed[0] = true;
                }
                return false;
            }
        });
        pinBtn.update(() -> {
            boolean over = isRailButtonHovered(pinBtn);
            if(!over || !Core.input.isTouched()){
                pinPressed[0] = false;
            }
            pinHoverAnim[0] = Mathf.lerpDelta(pinHoverAnim[0], over ? 1f : 0f, 0.28f);
            pinPressAnim[0] = Mathf.lerpDelta(pinPressAnim[0], pinPressed[0] ? 1f : 0f, 0.45f);
        });
        Drawable pinChevron = SnapshotsDialog.createChevronDrawable(() -> pinned ? 0 : 1);
        pinBtn.add(createShadowedIcon(() -> pinChevron, 14f, () -> 1f + 0.35f * pinHoverAnim[0] - 0.30f * pinPressAnim[0], () -> -1.2f * pinPressAnim[0])).size(RAIL_WIDTH, 44f);
        pinBtn.clicked(() -> {
            openedByEnter = false;
            pinned = !pinned;
            if(pinned && !expanded){
                openTab(activeTab, false);
            }
        });
        pinBtn.addListener(new Tooltip(t -> t.label(() -> pinned ? "Always Show (Click to Auto-Collapse)" : "Auto-Collapse (Click to Always Show)").style(Styles.outlineLabel)));
        railTable.add(pinBtn).size(RAIL_WIDTH, 44f).row();
    }

    public float getCurrentVisibleWidth(){
        if(!visible || openAnim <= 0.01f) return 0f;
        return lastDrawerWidth > 0f ? lastDrawerWidth : TOTAL_WIDTH * openAnim;
    }

    private void buildDrawer(){
        drawerWrap = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                if(width <= 2f) return;
                float stroke = Scl.scl(2f);
                float half = stroke * 0.5f;
                float cut = Scl.scl(12f);
                float c = Math.min(cut, Math.min(width - stroke, height - stroke));
                Draw.color(0.02f, 0.025f, 0.035f, 0.78f * parentAlpha);
                fillBottomRightChamferedRect(x, y + half, width - half, height - half, c);

                boolean dragRemove = stickersPanel.isDragRemovingOutside();
                if(dragRemove){
                    Draw.color(Color.scarlet, 0.26f * parentAlpha);
                    fillBottomRightChamferedRect(x, y + half, width - half, height - half, c);
                    Draw.color(Color.scarlet, 0.90f * parentAlpha);
                }else{
                    Draw.color(0.88f, 0.90f, 0.94f, 0.72f * parentAlpha);
                }
                strokeBottomRightChamferedEdges(x, y, width, height, cut, stroke, false);
                Draw.reset();
            }
        };
        drawerWrap.top().left().margin(0f, 0f, FRAME_BORDER, FRAME_BORDER);
        drawerWrap.setClip(true);
        drawerWrap.touchable = Touchable.disabled;

        drawerInner = new Table();
        drawerInner.top().left();

        // Top-and-left connected chamfered nameplate with a clear gap on the right
        Table header = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float stroke = Scl.scl(2f);
                float half = stroke * 0.5f;
                float cut = Scl.scl(10f);
                float c = Math.min(cut, Math.min(width - stroke, height - stroke));
                Draw.color(0.04f, 0.045f, 0.06f, 0.86f * parentAlpha);
                fillBottomRightChamferedRect(x, y + half, width - half, height - half, c);
                if(activeHeaderIcon instanceof TextureRegionDrawable trd){
                    float pad = Scl.scl(2f);
                    if(clipBegin(x, y + pad, width - pad, height - pad)){
                        float wmSz = height * 1.28f;
                        float cx = x + width - wmSz * 0.24f;
                        float cy = y + height - wmSz * 0.14f;
                        float off = Scl.scl(2.5f);
                        TextureRegion reg = trd.getRegion();
                        Draw.color(0f, 0f, 0f, 0.50f * parentAlpha);
                        Draw.rect(reg, cx + off, cy - off, wmSz, wmSz, -12f);
                        Draw.color(0.70f, 0.74f, 0.82f, 0.16f * parentAlpha);
                        Draw.rect(reg, cx, cy, wmSz, wmSz, -12f);
                        Draw.reset();
                        clipEnd();
                    }
                }
                Draw.color(0.92f, 0.94f, 0.97f, 0.82f * parentAlpha);
                strokeBottomRightChamferedEdges(x, y, width, height, cut, stroke, false);
                Draw.reset();
            }
        };
        headerTable = header;
        header.left().margin(0f, 12f, 2f, 12f);
        headerTitleLabel = header.add("", Styles.outlineLabel).left().growX().minWidth(0f).color(Color.white).get();
        headerTitleLabel.setEllipsis(true);
        headerTitleLabel.setFontScale(1.30f);
        header.touchable = Touchable.disabled;

        Table headerOverlay = new Table();
        headerOverlay.top().left();
        headerOverlay.touchable = Touchable.disabled;
        headerOverlay.add(header).width(DRAWER_WIDTH - HEADER_RIGHT_GAP).height(HEADER_HEIGHT).top().left();

        pageHost = new Table();
        pageHost.top().left();
        drawerInner.stack(pageHost, headerOverlay).width(DRAWER_WIDTH).growY().top().left();

        drawerWrap.add(railTable).width(RAIL_WIDTH).growY().top().left();
        drawerWrap.image().color(dividerColor).width(DIVIDER_WIDTH).growY();
        drawerWrap.add(drawerInner).width(DRAWER_WIDTH).growY().top().left();
        switchTabContent(activeTab);
    }

    private Table buildChatPage(){
        chatPanel = new ChatPanel(alerts, new ChatPanel.Host(){
            @Override
            public boolean isButtonHovered(Element btn){
                return isRailButtonHovered(btn);
            }

            @Override
            public boolean isPointOverActor(@Nullable Element elem, float stageX, float stageY){
                return LeftSidebarFragment.this.isPointOverActor(elem, stageX, stageY);
            }

            @Override
            public void guardScrollFocus(ScrollPane pane){
                LeftSidebarFragment.this.guardScrollFocus(pane);
            }

            @Override
            public Table createScrollBottomOverlay(ScrollPane pane, Boolp pausedAutoScroll, Intp pendingCount, Runnable onJump){
                return LeftSidebarFragment.this.createScrollBottomOverlay(pane, pausedAutoScroll, pendingCount, onJump);
            }

            @Override
            public boolean isAtBottom(@Nullable ScrollPane pane){
                return LeftSidebarFragment.this.isAtBottom(pane);
            }

            @Override
            public void scrollToBottom(@Nullable ScrollPane pane){
                LeftSidebarFragment.this.scrollToBottom(pane);
            }

            @Override
            public void onTranslationChanged(){
                collapsedHudPanel.bumpFeedVersion();
            }
        });
        return chatPanel.page();
    }

    private Table buildAlertsPage(){
        watchersPanel = new WatchersPanel(alerts, () -> {
            if(chatPanel != null) chatPanel.bumpVersion();
            collapsedHudPanel.bumpFeedVersion();
        });
        return watchersPanel.build(
            this::guardScrollFocus,
            pane -> createScrollBottomOverlay(pane, () -> !isAtBottom(pane), () -> 0, () -> scrollToBottom(pane))
        );
    }

    private Table buildConsolePage(){
        consolePanel = new ConsolePanel(new ConsolePanel.Host(){
            @Override public void guardScrollFocus(ScrollPane pane){ LeftSidebarFragment.this.guardScrollFocus(pane); }
            @Override public Table createScrollBottomOverlay(ScrollPane pane, Boolp pausedAutoScroll, Intp pendingCount, Runnable onJump){
                return LeftSidebarFragment.this.createScrollBottomOverlay(pane, pausedAutoScroll, pendingCount, onJump);
            }
            @Override public boolean isAtBottom(@Nullable ScrollPane pane){ return LeftSidebarFragment.this.isAtBottom(pane); }
            @Override public void scrollToBottom(@Nullable ScrollPane pane){ LeftSidebarFragment.this.scrollToBottom(pane); }
        });
        return consolePanel.page();
    }

    private Table buildSnapshotsPage(){
        snapshotsPanel = new SnapshotsPanel(new SnapshotsPanel.Host(){
            @Override public void guardScrollFocus(ScrollPane pane){ LeftSidebarFragment.this.guardScrollFocus(pane); }
            @Override public Table createScrollBottomOverlay(ScrollPane pane, Boolp pausedAutoScroll, Intp pendingCount, Runnable onJump){
                return LeftSidebarFragment.this.createScrollBottomOverlay(pane, pausedAutoScroll, pendingCount, onJump);
            }
            @Override public boolean isAtBottom(@Nullable ScrollPane pane){ return LeftSidebarFragment.this.isAtBottom(pane); }
            @Override public void scrollToBottom(@Nullable ScrollPane pane){ LeftSidebarFragment.this.scrollToBottom(pane); }
        });
        return snapshotsPanel.page();
    }

    private void guardScrollFocus(ScrollPane pane){
        pane.update(() -> {
            if(!expanded || openAnim < 0.9f){
                if(Core.scene.getScrollFocus() == pane){
                    Core.scene.setScrollFocus(null);
                }
                return;
            }
            if(pane.hasScroll()){
                Element res = Core.scene.getHoverElement();
                if(res == null || !res.isDescendantOf(pane)){
                    if(Core.scene.getScrollFocus() == pane){
                        Core.scene.setScrollFocus(null);
                    }
                }
            }
        });
    }

    private void switchTabContent(TabId id){
        if(id != TabId.chat && chatPanel != null){
            chatPanel.closeSendLangPopover();
        }
        if(activeTab == TabId.schematics && id != TabId.schematics){
            saveCurrentSchematicScroll();
        }
        activeTab = id;
        SidebarTab found = null;
        for(int i = 0; i < tabs.size; i++){
            if(tabs.get(i).id == id){
                found = tabs.get(i);
                break;
            }
        }
        if(found == null) found = tabs.first();

        if(id == TabId.chat && chatPanel != null){
            chatPanel.clearUnreadAndFollow();
        }else if(id == TabId.console && consolePanel != null){
            if(consolePanel.autoScroll()){
                consolePanel.scheduleScrollBottom();
            }
        }

        activeHeaderIcon = (id == TabId.schematics) ? Icon.paste : found.icon;
        String activeTag = schematicsPanel.activeTag();
        if(id == TabId.schematics && activeTag != null){
            headerTitleLabel.setText(Strings.stripColors(activeTag));
        }else{
            headerTitleLabel.setText(found.id.title);
        }
        if(headerTable != null) headerTable.invalidateHierarchy();

        pageHost.clearChildren();
        pageHost.add(found.page).width(DRAWER_WIDTH).growY().top().left();
    }

    public void onSchematicTagsChanged(){
        schematicsPanel.onTagsChanged(activeTab == TabId.schematics);
    }

    void saveCurrentSchematicScroll(){
        schematicsPanel.saveCurrentScroll();
    }

    public float getSavedSchematicTagScroll(@Nullable String tag){
        return schematicsPanel.getSavedTagScroll(tag);
    }

    public void setSavedSchematicTagScroll(@Nullable String tag, float scrollY){
        schematicsPanel.setSavedTagScroll(tag, scrollY);
    }

    public void openSchematicTag(String tag){
        if(tag == null || tag.isEmpty()) return;
        schematicsPanel.selectTag(tag);
        expanded = true;
        leaveTimer = 0f;
        switchTabContent(TabId.schematics);
        blurSidebarInputs();
    }

    private void updateSidebar(){
        if(!ForkQoL.isLeftSidebarActive() || !visible){
            return;
        }

        float dtSec = Time.delta / 60f;
        alerts.update(dtSec);
        tickServerOverlays(dtSec);
        tickCollapsedChats(dtSec);

        if(ui != null && ui.hudfrag != null){
            topInsetCheckTimer += dtSec;
            if(lastTopInset < 0f || topInsetCheckTimer >= 0.10f){
                float stepDt = topInsetCheckTimer;
                topInsetCheckTimer = 0f;
                float inset = ui.hudfrag.leftHudBottomInset();
                if(lastTopInset < 0f){
                    applyTopInset(inset);
                    pendingTopInset = -1f;
                    pendingTopInsetStableSec = 0f;
                }else if(Math.abs(inset - lastTopInset) <= 1.5f){
                    pendingTopInset = -1f;
                    pendingTopInsetStableSec = 0f;
                }else if(pendingTopInset >= 0f && Math.abs(inset - pendingTopInset) <= 1.0f){
                    pendingTopInsetStableSec += stepDt;
                    if(pendingTopInsetStableSec >= TOP_INSET_STABLE_SEC){
                        applyTopInset(inset);
                        pendingTopInset = -1f;
                        pendingTopInsetStableSec = 0f;
                    }
                }else{
                    pendingTopInset = inset;
                    pendingTopInsetStableSec = 0f;
                }
            }
        }

        if(!Core.settings.getBool("console", false) && activeTab == TabId.console){
            switchTabContent(TabId.chat);
        }
        if((!ForkQoL.autoSnapshots || (net != null && net.client()) || (state != null && state.isEditor())) && activeTab == TabId.snapshots){
            switchTabContent(TabId.chat);
        }

        updateShortcutsAndInput();
        updateHoverAndAutoCollapse();
        stickersPanel.updateFrame();
        updateDrawerAnimation();

        boolean sidebarClosed = !expanded && openAnim < 0.05f;
        if(sidebarClosed && ui != null && ui.chatfrag != null){
            ui.chatfrag.decayFadeTime(Time.delta);
        }
        boolean chatTabVisible = expanded && openAnim > 0.05f && activeTab == TabId.chat;
        if(chatPanel != null){
            chatPanel.sync(chatTabVisible);
        }
        float bodyH = bodyRow != null && bodyRow.getHeight() > 1f ? bodyRow.getHeight() : Core.graphics.getHeight() * 0.75f;
        collapsedHudPanel.sync(sidebarClosed, bodyH);

        boolean drawerShowing = expanded && openAnim > 0.01f;
        if(watchersPanel != null && drawerShowing && activeTab == TabId.alerts) watchersPanel.sync();
        if(consolePanel != null && drawerShowing && activeTab == TabId.console) consolePanel.sync();
        if(snapshotsPanel != null && drawerShowing && activeTab == TabId.snapshots) snapshotsPanel.sync();
        schematicsPanel.sync(drawerShowing && activeTab == TabId.schematics);

        boolean chatVisible = expanded && openAnim > 0.9f && activeTab == TabId.chat;
        if(chatPanel != null){
            chatPanel.updateAutoScrollState(chatVisible);
        }

        boolean consoleVisible = expanded && openAnim > 0.9f && activeTab == TabId.console;
        if(consolePanel != null){
            consolePanel.updateAutoScrollState(consoleVisible);
        }
    }

    private boolean isAtBottom(@Nullable ScrollPane pane){
        return pane == null || pane.getMaxY() <= 2f || (pane.getMaxY() - pane.getScrollY()) <= Scl.scl(18f);
    }

    private void scrollToBottom(@Nullable ScrollPane pane){
        if(pane == null) return;
        pane.layout();
        pane.setScrollPercentY(1f);
    }

    private Table createScrollBottomOverlay(ScrollPane pane, Boolp pausedAutoScroll, Intp pendingCount, Runnable onJump){
        Table wrap = new Table(){
            @Override public float getPrefWidth(){ return 0f; }
            @Override public float getPrefHeight(){ return 0f; }
            @Override public float getMinWidth(){ return 0f; }
            @Override public float getMinHeight(){ return 0f; }
        };
        wrap.touchable = Touchable.childrenOnly;
        wrap.bottom().right().marginBottom(8f).marginRight(10f);

        final boolean[] hovered = {false};
        final boolean[] pressed = {false};
        final float[] hoverAnim = {0f};
        final float[] pressAnim = {0f};
        final int[] lastPending = {-1};

        Table btn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                boolean hasNew = pendingCount.get() > 0;
                float cut = Scl.scl(6f);
                Draw.color(0.02f, 0.025f, 0.035f, Mathf.lerp(0.80f, 0.94f, hoverAnim[0]) * parentAlpha);
                fillOctagonRect(x, y, width, height, cut);
                if(pressAnim[0] > 0.01f){
                    Draw.color(hasNew ? Pal.accent : Color.white, 0.16f * pressAnim[0] * parentAlpha);
                    fillOctagonRect(x, y, width, height, cut);
                }
                Color border = hasNew ? Pal.accent : Color.white;
                Draw.color(border, Mathf.lerp(0.68f, 1.0f, hoverAnim[0]) * parentAlpha);
                strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.8f));
                Draw.reset();
            }
        };
        btn.touchable = Touchable.enabled;
        btn.center().margin(6f, 10f, 6f, 10f);

        Drawable downChevron = SnapshotsDialog.createChevronDrawable(() -> 2);
        Image arrow = btn.image(downChevron).scaling(Scaling.fit).size(15f).get();
        Label lbl = new Label("", Styles.smallOutlineLabel){
            @Override
            public float getPrefWidth(){
                return getText().length() == 0 ? 0f : super.getPrefWidth();
            }

            @Override
            public float getMinWidth(){
                return getText().length() == 0 ? 0f : super.getMinWidth();
            }
        };
        Cell<Label> lblCell = btn.add(lbl).padLeft(0f);

        btn.update(() -> {
            if(!hovered[0] || !Core.input.isTouched()){
                pressed[0] = false;
            }
            hoverAnim[0] = Mathf.lerpDelta(hoverAnim[0], hovered[0] ? 1f : 0f, 0.30f);
            pressAnim[0] = Mathf.lerpDelta(pressAnim[0], pressed[0] ? 1f : 0f, 0.45f);

            int n = pendingCount.get();
            boolean hasNew = n > 0;
            Color c = hasNew ? Pal.accent : Color.white;
            arrow.color.set(c);
            lbl.setColor(c);
            if(n != lastPending[0]){
                lastPending[0] = n;
                lbl.setText(n > 0 ? "+" + n : "");
                lblCell.padLeft(n > 0 ? 5f : 0f);
                btn.invalidateHierarchy();
                wrap.invalidateHierarchy();
            }
        });
        btn.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1) hovered[0] = true;
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                if(pointer == -1){
                    hovered[0] = false;
                    pressed[0] = false;
                }
            }

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseLeft && pointer == 0){
                    pressed[0] = true;
                }
                return false;
            }
        });
        btn.clicked(onJump);
        btn.visible(() -> pausedAutoScroll.get() && pane.getMaxY() > 2f);

        wrap.add(btn).minSize(JUMP_BOTTOM_MIN_SIZE, JUMP_BOTTOM_MIN_SIZE);
        return wrap;
    }

    public static final KeyBind[] SIDEBAR_TOOL_BINDS = {
        Binding.sidebarTool01,
        Binding.sidebarTool02,
        Binding.sidebarTool03,
        Binding.sidebarTool04,
        Binding.sidebarTool05,
        Binding.sidebarTool06,
        Binding.sidebarTool07,
        Binding.sidebarTool08,
        Binding.sidebarTool09,
        Binding.sidebarTool10
    };

    private static final KeyBind[] BLOCK_SELECT_NUMBER_BINDS = {
        Binding.blockSelect01,
        Binding.blockSelect02,
        Binding.blockSelect03,
        Binding.blockSelect04,
        Binding.blockSelect05,
        Binding.blockSelect06,
        Binding.blockSelect07,
        Binding.blockSelect08,
        Binding.blockSelect09,
        Binding.blockSelect10
    };

    public boolean isSchematicsSearchFocused(){
        return schematicsPanel.isSearchFocused();
    }

    public boolean isSidebarToolShortcutActive(){
        if(!ForkQoL.isLeftSidebarActive() || !visible || scene == null || scene.hasDialog() || isAnyInputFocused() || scene.hasKeyboard()){
            return false;
        }
        return (expanded && openAnim > 0.05f) || (Core.input != null && isPointOverSidebar(Core.input.mouseX(), Core.input.mouseY()));
    }

    public int visibleSidebarToolCount(){
        int count = 0;
        for(int i = 0; i < tabs.size; i++){
            SidebarTab tab = tabs.get(i);
            if(tab.id != TabId.schematics && tab.visible.get()){
                count++;
            }
        }
        count += ForkQoL.getSidebarSchematicTags().size;
        return count;
    }

    public boolean consumesBlockSelectKey(@Nullable KeyCode key){
        if(key == null || key == KeyCode.unset || !isSidebarToolShortcutActive()) return false;
        int toolCount = visibleSidebarToolCount();
        for(int i = 0; i < SIDEBAR_TOOL_BINDS.length && i < toolCount; i++){
            if(SIDEBAR_TOOL_BINDS[i].value.key == key){
                return true;
            }
        }
        return false;
    }

    private static boolean collidesWithBlockSelect(@Nullable KeyCode key){
        if(key == null || key == KeyCode.unset) return false;
        for(int i = 0; i < BLOCK_SELECT_NUMBER_BINDS.length; i++){
            if(BLOCK_SELECT_NUMBER_BINDS[i].value.key == key){
                return true;
            }
        }
        return false;
    }

    public boolean triggerSidebarToolSlot(int index){
        if(index < 0) return false;
        int cursor = 0;
        for(int i = 0; i < tabs.size; i++){
            SidebarTab tab = tabs.get(i);
            if(tab.id == TabId.schematics || !tab.visible.get()) continue;
            if(cursor == index){
                openedByEnter = false;
                openTab(tab.id, false);
                return true;
            }
            cursor++;
        }
        Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
        int tagIdx = index - cursor;
        if(tagIdx >= 0 && tagIdx < pinnedTags.size){
            openedByEnter = false;
            openSchematicTag(pinnedTags.get(tagIdx));
            return true;
        }
        return false;
    }

    public boolean stepSidebarToolSlot(int delta){
        if(delta == 0) return false;
        int curIdx = -1;
        int total = 0;
        for(int i = 0; i < tabs.size; i++){
            SidebarTab tab = tabs.get(i);
            if(tab.id == TabId.schematics || !tab.visible.get()) continue;
            if(activeTab == tab.id) curIdx = total;
            total++;
        }
        Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
        for(int i = 0; i < pinnedTags.size; i++){
            if(activeTab == TabId.schematics && pinnedTags.get(i).equals(schematicsPanel.activeTag())){
                curIdx = total;
            }
            total++;
        }
        if(total <= 1) return false;
        if(curIdx < 0) curIdx = 0;
        int next = Mathf.clamp(curIdx + delta, 0, total - 1);
        if(next == curIdx) return false;
        return triggerSidebarToolSlot(next);
    }

    private boolean isActiveTabTypeable(){
        return activeTab == TabId.chat
            || (activeTab == TabId.console && Core.settings.getBool("console", false))
            || (activeTab == TabId.schematics && schematicsPanel.isTypeable());
    }

    private void updateShortcutsAndInput(){
        boolean chatFocused = isChatFocused();
        boolean consoleFocused = isConsoleFocused();
        boolean schematicsFocused = isSchematicsSearchFocused();
        boolean hasOtherFocus = (scene.getKeyboardFocus() != null && !chatFocused && !consoleFocused && !schematicsFocused)
            && !(ui.minimapfrag.shown() && !(scene.getKeyboardFocus() instanceof TextField));

        // Enter (Binding.chat): when sidebar is open, focus active tab's prompt if any (else jump to chat);
        // when collapsed, always open chat.
        if(input.keyTap(Binding.chat) && !hasOtherFocus && !lastFrameHadOtherFocus && !Core.scene.hasDialog()){
            if(consoleFocused){
                toggleConsoleInput();
            }else if(chatFocused){
                toggleChatInput();
            }else if(schematicsFocused){
                // Handled by schematicsSearchField Enter listener
            }else if(expanded && isActiveTabTypeable()){
                openTab(activeTab, true);
            }else{
                openTabByEnter(TabId.chat);
            }
        }

        // Sidebar tool shortcuts #1-#10 (compete with vanilla Block Select 0-9 while sidebar is open/hovered)
        if(!isAnyInputFocused() && !hasOtherFocus && !Core.scene.hasDialog()){
            for(int i = 0; i < SIDEBAR_TOOL_BINDS.length; i++){
                KeyBind bind = SIDEBAR_TOOL_BINDS[i];
                KeyCode boundKey = bind.value.key;
                if(boundKey == KeyCode.unset || !input.keyTap(bind)) continue;
                if(collidesWithBlockSelect(boundKey) && !isSidebarToolShortcutActive()) continue;
                if(triggerSidebarToolSlot(i)) break;
            }
        }

        // F8 (Binding.console)
        if(input.keyTap(Binding.console) && (settings.getBool("console", false) || isConsoleOpen()) && !hasOtherFocus && !chatFocused && !Core.scene.hasDialog()){
            toggleConsoleInput();
        }

        if(chatFocused && chatPanel != null && ui != null && ui.chatfrag != null){
            TextField chatField = chatPanel.inputField();
            if(input.keyTap(Binding.chatHistoryPrev)){
                chatField.setText(ui.chatfrag.historyPrev(chatField.getText()));
                chatField.setCursorPosition(chatField.getText().length());
            }
            if(input.keyTap(Binding.chatHistoryNext)){
                chatField.setText(ui.chatfrag.historyNext());
                chatField.setCursorPosition(chatField.getText().length());
            }
            if(input.keyTap(Binding.chatMode)){
                chatField.setText(ui.chatfrag.cycleChatMode(chatField.getText()));
                chatField.setCursorPosition(chatField.getText().length());
            }
        }else if(consoleFocused && consolePanel != null && ui != null && ui.consolefrag != null){
            TextField consoleField = consolePanel.inputField();
            if(input.keyTap(Binding.chatHistoryPrev)){
                consoleField.setText(ui.consolefrag.historyPrev(consoleField.getText()));
                consoleField.setCursorPosition(consoleField.getText().length());
            }
            if(input.keyTap(Binding.chatHistoryNext)){
                consoleField.setText(ui.consolefrag.historyNext());
                consoleField.setCursorPosition(consoleField.getText().length());
            }
        }

        lastFrameHadOtherFocus = hasOtherFocus;
    }

    private void updateHoverAndAutoCollapse(){
        boolean holding = isHoldingExternalSticker();

        float dt = Time.delta / 60f;
        float mx = Core.input.mouseX();
        float my = Core.input.mouseY();
        boolean inWindow = mx >= 0f && my >= 0f && mx <= Core.graphics.getWidth() && my <= Core.graphics.getHeight();
        boolean hasDialog = Core.scene.hasDialog();
        boolean justClosedDialog = lastFrameHasDialog && !hasDialog;
        lastFrameHasDialog = hasDialog;
        boolean suppressed = hasDialog || (!holding && (Core.input.isTouched() || (control != null && control.input != null && control.input.block != null)));

        boolean overLeftEdge = inWindow && isPointOverLeftEdge(mx, my);
        boolean overSidebar = expanded && inWindow && isPointOverActor(drawerWrap, mx, my);
        boolean touchedNow = Core.input.isTouched();
        boolean freshClick = touchedNow && !lastTouched && inWindow && !hasDialog;
        if(freshClick && chatPanel != null){
            chatPanel.handleOutsideClickForPopover(mx, my);
        }
        boolean freshOutsideClick = touchedNow && !lastTouched && inWindow && !overSidebar && !overLeftEdge && !hasDialog && !justClosedDialog;
        lastTouched = touchedNow;

        if(!expanded){
            if(!suppressed && !holding && overLeftEdge){
                leaveTimer = 0f;
                dwellTimer += dt;
                if(dwellTimer >= HOVER_DWELL_SEC){
                    openTab(activeTab, false);
                }
            }else{
                dwellTimer = 0f;
            }
        }else{
            dwellTimer = 0f;
            if(hasDialog){
                leaveTimer = 0f;
                openedByEnter = true;
                enterSessionHovered = false;
            }else if(overSidebar || overLeftEdge){
                leaveTimer = 0f;
                if(openedByEnter) enterSessionHovered = true;
            }else if(pinned || holding || stickersPanel.isPressedOrDragging()){
                leaveTimer = 0f;
            }else if(openedByEnter){
                if(freshOutsideClick){
                    collapseSidebar();
                }else if(isAnyInputFocused()){
                    leaveTimer = 0f;
                }else if(enterSessionHovered){
                    leaveTimer += dt;
                    if(leaveTimer >= LEAVE_GRACE_SEC){
                        collapseSidebar();
                    }
                }else{
                    leaveTimer = 0f;
                }
            }else if(isAnyInputFocused()){
                leaveTimer = 0f;
            }else{
                leaveTimer += dt;
                if(leaveTimer >= LEAVE_GRACE_SEC){
                    collapseSidebar();
                }
            }
        }
    }

    private void updateDrawerAnimation(){
        boolean wasReady = openAnim > 0.9f && expanded;
        float target = expanded ? 1f : 0f;
        openAnim = Mathf.lerpDelta(openAnim, target, 0.28f);
        if(Math.abs(openAnim - target) < 0.01f) openAnim = target;

        boolean nowReady = openAnim > 0.9f && expanded;
        if(nowReady && !wasReady){
            if(activeTab == TabId.chat && chatPanel != null && chatPanel.autoScroll()){
                chatPanel.scheduleScrollBottom();
            }else if(activeTab == TabId.console && consolePanel != null && consolePanel.autoScroll()){
                consolePanel.scheduleScrollBottom();
            }
        }

        applyDrawerWidth();
    }

    private void applyDrawerWidth(){
        if(drawerCell != null){
            float w = TOTAL_WIDTH * openAnim;
            drawerWrap.touchable = expanded && openAnim > 0.6f ? Touchable.enabled : Touchable.disabled;
            drawerWrap.visible = openAnim > 0.01f;
            if(Math.abs(w - lastDrawerWidth) > 0.05f){
                lastDrawerWidth = w;
                drawerCell.width(w);
                rootBox.invalidateHierarchy();
            }
        }
    }

    public CollapsedHudPanel collapsedHudPanel(){
        return collapsedHudPanel;
    }

    public @Nullable ChatPanel chatPanel(){
        return chatPanel;
    }

    public static boolean shouldCaptureServerOverlay(int align, int left){
        return (align & Align.left) != 0 && (align & Align.right) == 0 && left < TOTAL_WIDTH;
    }

    public static String serverOverlayKey(@Nullable String id, int align, int top, int left, int bottom, int right){
        return id != null ? "id:" + id : "pos:" + align + ":" + top + ":" + left + ":" + bottom + ":" + right;
    }

    public Seq<ServerOverlayEntry> getServerOverlays(){
        return collapsedHudPanel.getServerOverlays();
    }

    public void putServerOverlay(String info, @Nullable String id, float duration, int align, int top, int left, int bottom, int right){
        collapsedHudPanel.putServerOverlay(info, id, duration, align, top, left, bottom, right);
    }

    public void removeServerOverlay(@Nullable String id){
        collapsedHudPanel.removeServerOverlay(id);
    }

    public void clearServerOverlays(){
        collapsedHudPanel.clearServerOverlays();
    }

    public void tickServerOverlays(float dt){
        collapsedHudPanel.tickServerOverlays(dt);
    }

    public Seq<CollapsedChatEntry> getCollapsedChats(){
        return collapsedHudPanel.getCollapsedChats();
    }

    public void addCollapsedChat(String message, long timestampMillis){
        collapsedHudPanel.addCollapsedChat(message, timestampMillis);
    }

    public void tickCollapsedChats(float dt){
        collapsedHudPanel.tickCollapsedChats(dt);
    }

    public void clearCollapsedChats(){
        collapsedHudPanel.clearCollapsedChats();
    }

    public Seq<Object> buildMergedFeedChronological(){
        return collapsedHudPanel.buildMergedFeedChronological();
    }

    public static Touchable collapsedAlertTouchable(boolean hasLocation){
        return AlertRowView.collapsedAlertTouchable(hasLocation);
    }

    public static boolean usesSpriteAlertIcon(@Nullable SidebarAlerts.AlertEntry entry){
        return AlertRowView.usesSpriteAlertIcon(entry);
    }

    public static final Drawable PING_DIAMOND_ICON = SidebarTheme.PING_DIAMOND_ICON;

    public static @Nullable Drawable resolveAlertFallbackIcon(@Nullable SidebarAlerts.AlertEntry entry){
        return AlertRowView.resolveAlertFallbackIcon(entry);
    }

    public void invalidateAlertRendering(){
        if(chatPanel != null) chatPanel.invalidate();
        collapsedHudPanel.invalidateAlerts();
        if(watchersPanel != null) watchersPanel.invalidate();
    }

    public static int computeEqualGridColumns(int itemCount, float maxItemWidthPx, float availWidthPx){
        return AlertRowView.computeEqualGridColumns(itemCount, maxItemWidthPx, availWidthPx);
    }

    public static Color resolveAlertTitleColor(@Nullable SidebarAlerts.AlertEntry entry, Color sevColor){
        return AlertRowView.resolveAlertTitleColor(entry, sevColor);
    }

    public static int countUnclosedColorTags(@Nullable String s){
        return AlertRowView.countUnclosedColorTags(s);
    }

    public static Seq<String> packAlertLines(String title, @Nullable String detail, String sevHex, float maxWidthPx, Floatf<String> measurer){
        return AlertRowView.packAlertLines(title, detail, sevHex, maxWidthPx, measurer);
    }

    boolean isInStickersList(@Nullable Element elem){
        return stickersPanel.isInStickersList(elem);
    }

    void setPendingStickerClick(@Nullable Runnable action){
        stickersPanel.setPendingStickerClick(action);
    }

    boolean isStickerPressedNotDragging(){
        return stickersPanel.isPressedNotDragging();
    }

    public void addWatchlistTarget(@Nullable Displayable target, int unitId){
        stickersPanel.addTarget(target, unitId);
    }

    public void clearWatchlist(){
        stickersPanel.clear();
    }

    public boolean isWatchlistTargetActive(@Nullable Displayable target){
        return stickersPanel.isTargetActive(target);
    }

    public boolean hasAnyActiveWatchlistTarget(){
        return stickersPanel.hasAnyActiveTarget();
    }

    public boolean isPointOverSidebar(float stageX, float stageY){
        if(!visible) return false;
        if(isHoldingExternalSticker()){
            return isPointOverSidebarArea(stageX, stageY);
        }
        return (expanded && isPointOverActor(drawerWrap, stageX, stageY)) || isPointOverLeftEdge(stageX, stageY);
    }

    private void applyTopInset(float inset){
        lastTopInset = inset;
        if(topSpacerCell != null) topSpacerCell.height(inset);
        invalidateHierarchy();
    }

    private boolean isPointOverSidebarArea(float stageX, float stageY){
        if(bodyRow == null || !visible) return false;
        float totalW = Scl.scl(TOTAL_WIDTH);
        if(stageX < 0f || stageX > totalW) return false;
        Vec2 local = bodyRow.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY));
        return local.y >= 0f && local.y <= bodyRow.getHeight();
    }

    private boolean isHoldingExternalSticker(){
        return ui != null && ui.hudfrag != null && ui.hudfrag.blockfrag != null && ui.hudfrag.blockfrag.isCarryingExternalSticker();
    }

    private boolean isPointOverLeftEdge(float stageX, float stageY){
        if(bodyRow == null || !visible) return false;
        if(stageX < 0f || stageX > Scl.scl(EDGE_TRIGGER_WIDTH)) return false;
        Vec2 local = bodyRow.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY));
        return local.y >= 0f && local.y <= bodyRow.getHeight();
    }

    private boolean isPointOverActor(@Nullable Element elem, float stageX, float stageY){
        if(elem == null || !elem.visible) return false;
        Vec2 local = elem.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY));
        return local.x >= 0f && local.y >= 0f && local.x <= elem.getWidth() && local.y <= elem.getHeight();
    }

    public void openTab(TabId id, boolean focusInput){
        expanded = true;
        leaveTimer = 0f;
        switchTabContent(id);
        if(!focusInput){
            blurSidebarInputs();
            return;
        }
        if(id == TabId.chat && chatPanel != null){
            TextField chatField = chatPanel.inputField();
            if(ui != null && ui.chatfrag != null){
                chatField.setText(ui.chatfrag.getModePrefix());
                chatField.setCursorPosition(chatField.getText().length());
            }
            scene.setKeyboardFocus(chatField);
            chatField.fireClick();
        }else if(id == TabId.console && consolePanel != null && Core.settings.getBool("console", false)){
            Events.fire(Trigger.openConsole);
            TextField consoleField = consolePanel.inputField();
            scene.setKeyboardFocus(consoleField);
            consoleField.fireClick();
        }else if(id == TabId.schematics && schematicsPanel.searchField() != null){
            TextField sf = schematicsPanel.searchField();
            scene.setKeyboardFocus(sf);
            sf.setCursorPosition(sf.getText().length());
            sf.fireClick();
        }
    }

    private void openTabByEnter(TabId id){
        openedByEnter = true;
        enterSessionHovered = false;
        openTab(id, true);
    }

    public void collapseSidebar(){
        if(chatPanel != null) chatPanel.closeSendLangPopover();
        stickersPanel.resetDragState();
        expanded = false;
        openedByEnter = false;
        enterSessionHovered = false;
        dwellTimer = 0f;
        leaveTimer = 0f;
        blurSidebarInputs();
    }

    private void blurSidebarInputs(){
        if(scene == null) return;
        Element focus = scene.getKeyboardFocus();
        TextField chatField = chatPanel != null ? chatPanel.inputField() : null;
        TextField consoleField = consolePanel != null ? consolePanel.inputField() : null;
        TextField schematicsField = schematicsPanel.searchField();
        if(focus != null && (focus == chatField || focus == consoleField || focus == schematicsField)){
            scene.setKeyboardFocus(null);
            scene.setScrollFocus(null);
        }
    }

    public boolean isChatFocused(){
        return chatPanel != null && scene != null && scene.getKeyboardFocus() == chatPanel.inputField();
    }

    public boolean isConsoleFocused(){
        return consolePanel != null && scene != null && scene.getKeyboardFocus() == consolePanel.inputField();
    }

    public boolean isConsoleOpen(){
        return expanded && activeTab == TabId.console;
    }

    public boolean isAnyInputFocused(){
        return isChatFocused() || isConsoleFocused() || schematicsPanel.isSearchFocused();
    }

    public void toggleChatInput(){
        if(!isChatFocused()){
            if(!expanded){
                openTabByEnter(TabId.chat);
            }else{
                openTab(TabId.chat, true);
            }
        }else if(chatPanel != null){
            TextField chatField = chatPanel.inputField();
            String text = chatField.getText();
            String prefix = (ui != null && ui.chatfrag != null) ? ui.chatfrag.getModePrefix() : "";
            boolean empty = isSubmittedChatEmpty(text, prefix);
            chatField.setText("");
            if(ui != null && ui.chatfrag != null){
                ui.chatfrag.resetHistoryNav();
            }
            blurSidebarInputs();
            chatPanel.resetAutoScrollToBottom();
            if(!empty && ui != null && ui.chatfrag != null){
                Time.runTask(2f, () -> ui.chatfrag.submitExternalMessage(text));
            }
            if(empty && openedByEnter && !pinned){
                collapseSidebar();
            }
        }
    }

    public static boolean isSubmittedChatEmpty(@Nullable String text, @Nullable String modePrefix){
        if(text == null) return true;
        String trimmed = text.trim();
        if(trimmed.isEmpty()) return true;
        if(modePrefix != null && !modePrefix.isEmpty()){
            String trimmedPrefix = modePrefix.trim();
            if(!trimmedPrefix.isEmpty() && trimmed.equals(trimmedPrefix)){
                return true;
            }
        }
        return false;
    }

    public void closeChatInput(){
        if(chatPanel != null){
            chatPanel.inputField().setText("");
        }
        if(ui != null && ui.chatfrag != null){
            ui.chatfrag.resetHistoryNav();
        }
        blurSidebarInputs();
        if(!pinned){
            collapseSidebar();
        }
    }

    public void toggleConsoleInput(){
        if(!isConsoleFocused()){
            openTab(TabId.console, true);
        }else if(consolePanel != null){
            boolean empty = consolePanel.submitInput();
            blurSidebarInputs();
            if(empty && openedByEnter && !pinned){
                collapseSidebar();
            }
        }
    }

    public void closeConsole(){
        if(consolePanel != null){
            consolePanel.clearInput();
        }
        blurSidebarInputs();
        if(!pinned && expanded && activeTab == TabId.console){
            collapseSidebar();
        }
    }

    public boolean handleEscape(){
        if(!ForkQoL.isLeftSidebarActive()) return false;
        if(chatPanel != null && chatPanel.isSendLangPopoverOpen()){
            chatPanel.closeSendLangPopover();
            return true;
        }
        if(isChatFocused()){
            closeChatInput();
            return true;
        }
        if(isConsoleFocused()){
            closeConsole();
            return true;
        }
        if(schematicsPanel.isSearchFocused()){
            blurSidebarInputs();
            return true;
        }
        if(expanded && !pinned){
            collapseSidebar();
            return true;
        }
        return false;
    }

    public void onDisabled(){
        stickersPanel.resetDragState();
        clearServerOverlays();
        clearCollapsedChats();
        if(chatPanel != null){
            chatPanel.closeSendLangPopover();
            chatPanel.cancelAnimations();
        }
        pinned = false;
        collapseSidebar();
        openAnim = 0f;
        applyDrawerWidth();
    }

    public void onChatMessageAdded(String message){
        long now = Time.millis();
        long seq = collapsedHudPanel.nextChatSeq();
        if(chatPanel != null){
            chatPanel.addMessage(new CollapsedChatEntry(seq, now, message), expanded && activeTab == TabId.chat);
        }
        collapsedHudPanel.addCollapsedChat(new CollapsedChatEntry(seq, now, message));
        alerts.onChatMessage(message);
        if(ForkQoL.chatAutoTranslate){
            String target = ChatTranslator.resolveTargetLanguage();
            if(ChatTranslator.shouldAutoTranslate(message, target)){
                ChatTranslator.translateIncomingAsync(message, target, true, res -> {
                    if(chatPanel != null) chatPanel.bumpVersion();
                    collapsedHudPanel.bumpFeedVersion();
                });
            }
        }
    }

    public void onChatCleared(){
        if(chatPanel != null){
            chatPanel.clearAll();
        }
        clearCollapsedChats();
    }

    public void onConsoleChanged(){
        if(consolePanel != null){
            consolePanel.onConsoleChanged();
        }
    }
}
