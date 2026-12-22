package mindustry.ui.fragments;

import arc.*;
import arc.Input.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.input.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.TextField.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.GameState.*;
import mindustry.core.*;
import mindustry.game.EventType.*;
import mindustry.game.SnapshotManager.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;

import java.util.regex.*;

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
    private static final Color infoAlertColor = Color.valueOf("6ee7b7");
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

    private static class WatchlistEntry{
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

    public static class ServerOverlayEntry{
        public final String key;
        public final @Nullable String id;
        public final int align, top, left, bottom, right;
        public final long order;
        public String text;
        public float remainingSec;
        public boolean infinite;
        @Nullable Label label;

        ServerOverlayEntry(String key, @Nullable String id, int align, int top, int left, int bottom, int right, long order, String text, float duration){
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

        CollapsedChatEntry(long seq, long createdMillis, String message){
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
    private final Seq<WatchlistEntry> watchlist = new Seq<>();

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
    private @Nullable TabId dwellTab = null;
    private boolean lastFrameHadOtherFocus = false;
    private boolean systemWatchersExpanded = false;

    private Table rootBox;
    private Table railTable;
    private Table drawerWrap;
    private Cell<Table> drawerCell;
    private Table drawerInner;
    private Table headerTable;
    private Label headerTitleLabel;
    private Drawable activeHeaderIcon = Icon.chat;
    private Table pageHost;
    private static final int MAX_COLLAPSED_CHATS = 120;
    private Table collapsedPreviewTable;
    private Table collapsedServerHost;
    private Table collapsedFeedHost;
    private Cell<Table> topSpacerCell;
    private float lastTopInset = -1f;
    private final Seq<ServerOverlayEntry> serverOverlays = new Seq<>();
    private long nextServerOverlayOrder = 1L;
    private int serverOverlaysVersion = 1;
    private int lastCollapsedServerVersion = -1;

    // Chat page state
    private enum ChatFeedFilter{
        all("All"),
        chatOnly("Chat"),
        watchersOnly("Watchers");
        final String label;
        ChatFeedFilter(String label){ this.label = label; }
    }
    private Table chatMessagesList;
    private Table chatStickyAlertsBox;
    private ScrollPane chatScroll;
    private TextField chatField;
    private boolean sendLangPopoverOpen = false;
    private @Nullable Table sendLangPopoverCard;
    private @Nullable Table sendTrBtnRef;
    private int unreadChatCount = 0;
    private ChatFeedFilter chatFeedFilter = ChatFeedFilter.all;
    private final ObjectSet<String> hiddenTranslationKeys = new ObjectSet<>();
    private final Seq<CollapsedChatEntry> chatLogEntries = new Seq<>();
    private int chatPendingBelow = 0;
    private boolean chatAutoScroll = true;
    private boolean chatScrollPendingLayout = false;
    private int lastChatVersion = -1;
    private int lastChatAlertsVersion = -1;
    private int chatVersion = 1;
    private final Seq<CollapsedChatEntry> collapsedChats = new Seq<>();
    private final Seq<Object> renderedFeedItems = new Seq<>();
    private long nextChatSeq = 1L;
    private int collapsedFeedVersion = 1;
    private int lastRenderedFeedChatVersion = -1;
    private int lastRenderedFeedAlertsVersion = -1;
    private int lastRenderedFeedServerVersion = -1;
    private float lastRenderedBodyH = -1f;
    private float lastFeedAvailHeight = -1f;
    private float topInsetCheckTimer = 1f;

    // Alerts / Active Watchers page state
    private Table alertsList;
    private ScrollPane alertsScroll;
    private int lastAlertsVersion = -1;
    private int lastAlertsRulesVersion = -1;

    // Console page state
    private Table consoleMessagesList;
    private ScrollPane consoleScroll;
    private TextField consoleField;
    private int consolePendingBelow = 0;
    private boolean consoleAutoScroll = true;
    private boolean consoleScrollPendingLayout = false;
    private int lastConsoleVersion = -1;
    private int consoleVersion = 1;

    // Stickers watchlist page state
    private Table stickersList;
    private ScrollPane stickersScroll;
    // Snapshots page state
    private Table snapshotsList;
    private ScrollPane snapshotsScroll;
    private int lastSnapshotsVersion = -1;
    private int lastSnapshotsCount = -1;
    private @Nullable String expandedSnapshotId = null;
    private final ObjectFloatMap<String> snapshotExpandAnims = new ObjectFloatMap<>();
    // Schematic tags rail & drawer state
    private @Nullable String activeSchematicTag = null;
    private Table schematicRailList;
    private Table schematicsPage;
    private Table schematicsGrid;
    private ScrollPane schematicsScroll;
    private final ObjectFloatMap<String> schematicTagScrollY = new ObjectFloatMap<>();
    private TextField schematicsSearchField;
    private String schematicsSearch = "";
    private @Nullable Schematic firstMatchingSchematic = null;
    private int schematicsVersion = 1;
    private int lastRenderedSchematicsVersion = -1;
    private int lastSchematicsCount = -1;
    private @Nullable String lastRenderedSchematicTag = null;
    private String lastRenderedSchematicSearch = "";
    private final Pattern schematicIgnoreSymbols = Pattern.compile("[`~!@#$%^&*()\\-_=+{}|;:'\",<.>/?]");
    private float lastDrawerWidth = -1f;
    private Table bodyRow;
    private Element stickerEdgeHint;
    private boolean stickerPressed = false;
    private boolean draggingSticker = false;
    private @Nullable WatchlistEntry draggedEntry;
    private float stickerPressStageX, stickerPressStageY, stickerDragStageX, stickerDragStageY;
    private float stickerGrabOffsetX, stickerGrabOffsetY;
    private @Nullable Runnable stickerClickAction;
    private @Nullable Element stickerDropOverlay;
    private @Nullable Element stickerDragOverlay;

    public LeftSidebarFragment(){
        alerts.registerEvents();

        Events.on(WorldLoadEvent.class, e -> {
            topInsetCheckTimer = 1f;
            clearWatchlist();
            clearServerOverlays();
            clearCollapsedChats();
            if((net == null || !net.active()) && ui != null && ui.chatfrag != null) ui.chatfrag.clearMessages();
        });
        Events.on(ResetEvent.class, e -> {
            topInsetCheckTimer = 1f;
            clearWatchlist();
            clearServerOverlays();
            clearCollapsedChats();
            if((net == null || !net.active()) && ui != null && ui.chatfrag != null) ui.chatfrag.clearMessages();
        });
        Events.on(StateChangeEvent.class, e -> {
            if(e.to == State.menu){
                expandedSnapshotId = null;
                lastSnapshotsCount = -1;
                snapshotExpandAnims.clear();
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
        buildCollapsedPreview();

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

        Stack overlayStack = new Stack(rootBox, collapsedPreviewTable, stickerEdgeHint);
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

        stickerDragOverlay = new Element(){
            {
                touchable = Touchable.disabled;
                setFillParent(true);
            }

            @Override
            public void draw(){
                if(draggingSticker && draggedEntry != null && draggedEntry.card != null){
                    boolean inside = isPointOverSidebar(stickerDragStageX, stickerDragStageY);
                    draggedEntry.card.drawFloating(
                        stickerDragStageX - stickerGrabOffsetX,
                        stickerDragStageY - stickerGrabOffsetY,
                        inside ? 1f : 0.62f
                    );
                }
            }
        };
        parent.addChild(stickerDragOverlay);
    }

    private void buildPages(){
        tabs.clear();
        tabs.add(new SidebarTab(TabId.chat, Icon.chat, () -> true, () -> unreadChatCount, () -> false, buildChatPage()));
        tabs.add(new SidebarTab(TabId.alerts, Icon.eye, () -> true, alerts::alertBadgeCount, alerts::hasCritical, buildAlertsPage()));
        tabs.add(new SidebarTab(TabId.console, Icon.terminal, () -> Core.settings.getBool("console", false), () -> 0, () -> false, buildConsolePage()));
        tabs.add(new SidebarTab(TabId.stickers, SnapshotsDialog.getStickersIcon(), () -> true, () -> watchlist.size, () -> false, buildStickersPage()));
        tabs.add(new SidebarTab(TabId.snapshots, SnapshotsDialog.getRewindIcon(), () -> ForkQoL.autoSnapshots && (net == null || !net.client()) && (state == null || !state.isEditor()), () -> control != null && control.snapshots != null ? control.snapshots.getEntries().size : 0, () -> false, buildSnapshotsPage()));
        tabs.add(new SidebarTab(TabId.schematics, Icon.paste, () -> true, () -> 0, () -> false, buildSchematicsPage()));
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
                if(!expanded || openAnim < 0.9f || Core.scene.hasDialog()) return false;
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

        schematicRailList = new Table();
        schematicRailList.top();
        ScrollPane railTagScroll = new ScrollPane(schematicRailList, Styles.noBarPane);
        railTagScroll.setScrollingDisabled(true, false);
        railTagScroll.setFadeScrollBars(false);
        railTagScroll.setOverscroll(false, false);
        guardScrollFocus(railTagScroll);
        railTable.add(railTagScroll).width(RAIL_WIDTH).growY().top().row();
        rebuildSchematicRail();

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
            showManageSchematicTagsDialog();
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

                boolean dragRemove = draggingSticker && draggedEntry != null && !isPointOverSidebar(stickerDragStageX, stickerDragStageY);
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
        Table page = new Table();
        page.top().left();

        Table topStack = new Table();
        topStack.top().left().margin(HEADER_HEIGHT + 4f, 6f, 2f, 6f);

        Table filterBar = new Table();
        filterBar.left();
        for(ChatFeedFilter f : ChatFeedFilter.values()){
            Table fb = WatcherRuleDialog.createChamferButton(f.label, Pal.accent, () -> chatFeedFilter == f, () -> {
                if(chatFeedFilter != f){
                    chatFeedFilter = f;
                    chatVersion++;
                }
            });
            filterBar.add(fb).height(24f).padRight(4f);
        }
        topStack.add(filterBar).left().row();

        chatStickyAlertsBox = new Table();
        chatStickyAlertsBox.top().left();
        topStack.add(chatStickyAlertsBox).width(DRAWER_WIDTH - 12f).left().padTop(3f);
        page.add(topStack).width(DRAWER_WIDTH).top().left().row();

        chatMessagesList = new Table();
        chatMessagesList.top().left().margin(4f, 8f, 4f, 8f);

        chatScroll = new ScrollPane(chatMessagesList, Styles.noBarPane);
        chatScroll.setScrollingDisabled(true, false);
        chatScroll.setFadeScrollBars(true);
        guardScrollFocus(chatScroll);

        Table chatJump = createScrollBottomOverlay(chatScroll, () -> !chatAutoScroll, () -> chatPendingBelow, () -> {
            chatPendingBelow = 0;
            chatAutoScroll = true;
            scheduleChatScrollBottom();
        });

        Table sendLangPopoverWrap = new Table();
        sendLangPopoverWrap.bottom().right().margin(0f, 0f, 4f, 6f);
        sendLangPopoverWrap.visible(() -> sendLangPopoverOpen);

        sendLangPopoverCard = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(8f);
                Draw.color(0.082f, 0.098f, 0.133f, 0.96f * parentAlpha);
                fillOctagonRect(x, y, width, height, cut);
                Draw.color(Pal.accent, 0.55f * parentAlpha);
                strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.2f));
                Draw.reset();
            }
        };
        sendLangPopoverCard.touchable = Touchable.enabled;
        sendLangPopoverCard.top().left().margin(4f, 4f, 4f, 4f);

        Table popHeader = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(1f, 1f, 1f, 0.14f * parentAlpha);
                Fill.crect(x, y, width, Scl.scl(1f));
                Draw.reset();
            }
        };
        popHeader.left().margin(2f, 6f, 4f, 6f);
        popHeader.add("[accent]SEND AS[]", Styles.smallLabel).left().growX();
        popHeader.add("[lightgray]" + ChatTranslator.LANGUAGES.length + "[]", Styles.smallLabel).right();
        sendLangPopoverCard.add(popHeader).width(156f).left().row();

        Table langList = new Table();
        langList.top().left().margin(2f, 0f, 2f, 0f);
        for(int i = 0; i < ChatTranslator.LANGUAGES.length; i++){
            final ChatTranslator.LanguageOption opt = ChatTranslator.LANGUAGES[i];
            final String badge = ChatTranslator.getShortBadgeCode(opt.code);
            Table langRow = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    boolean sel = opt.code.equalsIgnoreCase(ForkQoL.chatSendTranslateLang);
                    boolean over = isRailButtonHovered(this);
                    if(sel){
                        Draw.color(Pal.accent, 0.22f * parentAlpha);
                        Fill.crect(x, y, width, height);
                        Draw.reset();
                    }else if(over){
                        Draw.color(1f, 1f, 1f, 0.11f * parentAlpha);
                        Fill.crect(x, y, width, height);
                        Draw.reset();
                    }
                }
            };
            langRow.touchable = Touchable.enabled;
            langRow.left().margin(2f, 6f, 2f, 6f);
            Label codeLbl = langRow.add(badge).style(Styles.smallLabel).width(28f).left().get();
            codeLbl.setFontScale(0.84f);
            Label nameLbl = langRow.add(opt.displayName).style(Styles.smallLabel).left().growX().get();
            nameLbl.setFontScale(0.86f);
            nameLbl.setEllipsis(true);
            langRow.update(() -> {
                boolean sel = opt.code.equalsIgnoreCase(ForkQoL.chatSendTranslateLang);
                codeLbl.setColor(sel ? Pal.accent : Color.lightGray);
                nameLbl.setColor(sel ? Pal.accent : Color.white);
            });
            langRow.clicked(() -> {
                ForkQoL.setChatSendTranslateLang(opt.code);
                sendLangPopoverOpen = false;
                if(Sounds.uiButton != null) Sounds.uiButton.play();
            });
            langList.add(langRow).width(156f).height(24f).left().row();
        }

        ScrollPane langScroll = new ScrollPane(langList, Styles.noBarPane);
        langScroll.setScrollingDisabled(true, false);
        langScroll.setFadeScrollBars(false);
        guardScrollFocus(langScroll);
        sendLangPopoverCard.add(langScroll).width(156f).maxHeight(210f).top().left();

        sendLangPopoverWrap.add(sendLangPopoverCard).width(164f);
        page.stack(chatScroll, chatJump, sendLangPopoverWrap).width(DRAWER_WIDTH).growY().top().left().row();

        Table inputBar = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.28f * parentAlpha);
                fillBottomRightChamferedRect(x, y, width, height, Scl.scl(12f - FRAME_BORDER));
                Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                Fill.crect(x, y + height - Scl.scl(1f), width, Scl.scl(1f));
                Draw.reset();
            }
        };
        inputBar.left().margin(2f, 6f, 2f, 12f);

        Label prompt = inputBar.add(">").color(Color.white).padRight(5f).get();
        prompt.setFontScale(0.9f);

        chatField = new TextField("", new TextFieldStyle(scene.getStyle(TextFieldStyle.class)));
        chatField.setMaxLength(maxTextLength);
        chatField.getStyle().background = null;
        chatField.getStyle().fontColor = Color.white;
        chatField.setStyle(chatField.getStyle());
        chatField.setMessageText("Message or /command...");
        final String[] lastPlaceholder = {"Message or /command..."};
        chatField.update(() -> {
            String nextPh;
            if(ForkQoL.chatSendTranslateLang != null && !ForkQoL.chatSendTranslateLang.isEmpty()){
                ChatTranslator.LanguageOption opt = ChatTranslator.getLanguageOption(ForkQoL.chatSendTranslateLang);
                nextPh = "Translate -> " + (opt != null ? opt.displayName : ForkQoL.chatSendTranslateLang) + "...";
            }else{
                nextPh = "Message or /command...";
            }
            if(!nextPh.equals(lastPlaceholder[0])){
                lastPlaceholder[0] = nextPh;
                chatField.setMessageText(nextPh);
            }
        });
        chatField.typed(c -> {
            if(ui != null && ui.chatfrag != null){
                ui.chatfrag.expandEmojiInField(chatField, c);
            }
        });
        inputBar.add(chatField).growX().minWidth(40f).height(26f);

        Table sendTrBtn = new Table();
        sendTrBtnRef = sendTrBtn;
        sendTrBtn.touchable = Touchable.enabled;
        final Color trIconDim = new Color(0.75f, 0.79f, 0.85f, 0.75f);
        Image sendTrIcon = sendTrBtn.image(Icon.planetSmall).size(18f).get();
        sendTrIcon.setColor(trIconDim);
        Label sendTrCode = sendTrBtn.add("").style(Styles.smallLabel).color(Pal.accent).padLeft(2f).get();
        sendTrCode.setFontScale(0.76f);
        final String[] lastBadgeCode = {""};
        sendTrBtn.update(() -> {
            boolean active = ForkQoL.chatSendTranslateLang != null && !ForkQoL.chatSendTranslateLang.isEmpty();
            boolean over = isRailButtonHovered(sendTrBtn);
            sendTrIcon.setColor(active ? Pal.accent : (over ? Color.white : trIconDim));
            String code = active ? ChatTranslator.getShortBadgeCode(ForkQoL.chatSendTranslateLang) : "";
            if(!code.equals(lastBadgeCode[0])){
                lastBadgeCode[0] = code;
                sendTrCode.setText(code);
                sendTrCode.visible = !code.isEmpty();
                sendTrBtn.invalidateHierarchy();
            }
        });
        sendTrCode.visible = false;
        sendTrBtn.addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseRight){
                    sendLangPopoverOpen = !sendLangPopoverOpen;
                    if(Sounds.uiButton != null) Sounds.uiButton.play();
                    return true;
                }
                return false;
            }
        });
        sendTrBtn.clicked(() -> {
            if(ForkQoL.chatSendTranslateLang != null && !ForkQoL.chatSendTranslateLang.isEmpty()){
                ForkQoL.setChatSendTranslateLang("");
                sendLangPopoverOpen = false;
            }else{
                sendLangPopoverOpen = !sendLangPopoverOpen;
            }
            if(Sounds.uiButton != null) Sounds.uiButton.play();
        });
        sendTrBtn.addListener(new Tooltip(t -> {
            t.background(Tex.button).margin(6f);
            t.label(() -> {
                String sendLang = ForkQoL.chatSendTranslateLang;
                if(sendLang != null && !sendLang.isEmpty()){
                    ChatTranslator.LanguageOption opt = ChatTranslator.getLanguageOption(sendLang);
                    return "[accent]Send Translate: " + (opt != null ? opt.displayName + " (" + opt.code + ")" : sendLang) + "[]"
                        + "\n[lightgray]Left-click: Turn off \u00B7 Right-click: Switch language[]";
                }
                return "[lightgray]Send Translate: OFF[]"
                    + "\n[lightgray]Left-click: Select language[]";
            }).style(Styles.smallLabel);
        }));
        inputBar.add(sendTrBtn).height(24f).padLeft(4f).right();

        page.add(inputBar).width(DRAWER_WIDTH).height(30f).left();
        return page;
    }

    private Table buildAlertsPage(){
        Table page = new Table();
        page.top().left();

        alertsList = new Table();
        alertsList.top().left().margin(HEADER_HEIGHT + 4f, 6f, 6f, 6f);

        alertsScroll = new ScrollPane(alertsList, Styles.noBarPane);
        alertsScroll.setScrollingDisabled(true, false);
        alertsScroll.setFadeScrollBars(true);
        guardScrollFocus(alertsScroll);

        Table alertsJump = createScrollBottomOverlay(alertsScroll, () -> !isAtBottom(alertsScroll), () -> 0, () -> scrollToBottom(alertsScroll));
        page.stack(alertsScroll, alertsJump).width(DRAWER_WIDTH).growY().top().left().row();

        Table bottomBar = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.28f * parentAlpha);
                fillBottomRightChamferedRect(x, y, width, height, Scl.scl(12f - FRAME_BORDER));
                Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                Fill.crect(x, y + height - Scl.scl(1f), width, Scl.scl(1f));
                Draw.reset();
            }
        };
        bottomBar.left().margin(4f, 10f, 4f, 10f);
        Table addBtn = WatcherRuleDialog.createChamferButton("+ New Watcher", Pal.accent, null, () -> {
            new WatcherRuleDialog(alerts.rules, alerts, null, () -> {
                lastAlertsRulesVersion = -1;
                chatVersion++;
            }).show();
        });
        bottomBar.add(addBtn).height(26f).left();
        bottomBar.label(() -> {
            int armed = alerts.rules.enabledCount();
            int active = alerts.rules.triggeredCount();
            return "[lightgray]" + armed + " armed" + (active > 0 ? " \u00B7 [accent]" + active + " active[]" : "[]");
        }).style(Styles.smallLabel).right().growX().get().setAlignment(Align.right);
        page.add(bottomBar).width(DRAWER_WIDTH).height(36f).left();
        return page;
    }

    private Table buildConsolePage(){
        Table page = new Table();
        page.top().left();

        consoleMessagesList = new Table();
        consoleMessagesList.top().left().margin(HEADER_HEIGHT + 4f, 8f, 4f, 8f);

        consoleScroll = new ScrollPane(consoleMessagesList, Styles.noBarPane);
        consoleScroll.setScrollingDisabled(true, false);
        consoleScroll.setFadeScrollBars(true);
        guardScrollFocus(consoleScroll);

        Table consoleJump = createScrollBottomOverlay(consoleScroll, () -> !consoleAutoScroll, () -> consolePendingBelow, () -> {
            consolePendingBelow = 0;
            consoleAutoScroll = true;
            scheduleConsoleScrollBottom();
        });
        page.stack(consoleScroll, consoleJump).width(DRAWER_WIDTH).growY().top().left().row();

        Table inputBar = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.28f * parentAlpha);
                fillBottomRightChamferedRect(x, y, width, height, Scl.scl(12f - FRAME_BORDER));
                Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                Fill.crect(x, y + height - Scl.scl(1f), width, Scl.scl(1f));
                Draw.reset();
            }
        };
        inputBar.left().margin(2f, 6f, 2f, 12f);
        Label prompt = inputBar.add(">").color(Pal.accent).padRight(5f).get();
        prompt.setFontScale(0.9f);

        consoleField = new TextField("", new TextFieldStyle(scene.getStyle(TextFieldStyle.class)));
        consoleField.getStyle().background = null;
        consoleField.getStyle().fontColor = Color.white;
        consoleField.setStyle(consoleField.getStyle());
        consoleField.setMessageText("JS expression or 'clear'...");
        inputBar.add(consoleField).growX().height(26f);

        page.add(inputBar).width(DRAWER_WIDTH).height(30f).left();
        return page;
    }

    private Table buildStickersPage(){
        Table page = new Table();
        page.top().left();

        stickersList = new Table();
        stickersList.top().left().margin(HEADER_HEIGHT + 4f, 6f, 6f, 6f);

        stickersScroll = new ScrollPane(stickersList, Styles.noBarPane);
        stickersScroll.setScrollingDisabled(true, false);
        stickersScroll.setFadeScrollBars(true);
        stickersScroll.setFlickScroll(false);
        stickersScroll.setCancelTouchFocus(false);
        guardScrollFocus(stickersScroll);

        page.add(stickersScroll).width(DRAWER_WIDTH).growY().top().left();
        rebuildStickersList();
        return page;
    }

    private Table buildSnapshotsPage(){
        Table page = new Table();
        page.top().left();

        snapshotsList = new Table();
        snapshotsList.top().left().margin(HEADER_HEIGHT + 4f, 6f, 6f, 6f);

        snapshotsScroll = new ScrollPane(snapshotsList, Styles.noBarPane);
        snapshotsScroll.setScrollingDisabled(true, false);
        snapshotsScroll.setFadeScrollBars(true);
        guardScrollFocus(snapshotsScroll);

        Table snapshotsJump = createScrollBottomOverlay(snapshotsScroll, () -> !isAtBottom(snapshotsScroll), () -> 0, () -> scrollToBottom(snapshotsScroll));
        page.stack(snapshotsScroll, snapshotsJump).width(DRAWER_WIDTH).growY().top().left().row();

        Table footer = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.28f * parentAlpha);
                fillBottomRightChamferedRect(x, y, width, height, Scl.scl(12f - FRAME_BORDER));
                Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                Fill.crect(x, y + height - Scl.scl(1f), width, Scl.scl(1f));
                Draw.reset();
            }
        };
        footer.left().margin(4f, 8f, 4f, 12f);

        TextButton.TextButtonStyle snapBtnStyle = new TextButton.TextButtonStyle(Styles.flatt);
        snapBtnStyle.font = Fonts.small;
        TextButton snapBtn = footer.button("Take Snapshot", Icon.save, snapBtnStyle, () -> {
            if(control != null && control.snapshots != null){
                control.snapshots.takeSnapshot(true);
            }
        }).height(26f).padRight(8f).get();
        snapBtn.getLabel().setStyle(Styles.smallLabel);
        snapBtn.update(() -> snapBtn.setDisabled(control == null || control.snapshots == null || !control.snapshots.canTakeSnapshot()));

        footer.label(() -> {
            if(control == null || control.snapshots == null) return "";
            if(state != null && state.gameOver) return "[scarlet]Game Over[]";
            if(state != null && state.isPaused()) return "[lightgray]Paused[]";
            return "[lightgray]Next " + SnapshotsDialog.formatCountdown(control.snapshots.secondsUntilNextAuto()) + "[]";
        }).style(Styles.smallLabel).right().growX().get().setAlignment(Align.right);

        page.add(footer).width(DRAWER_WIDTH).height(34f).left();
        return page;
    }

    private void buildCollapsedPreview(){
        collapsedPreviewTable = new Table();
        collapsedPreviewTable.touchable = Touchable.childrenOnly;
        collapsedPreviewTable.top().left();
        collapsedPreviewTable.margin(6f, 8f, 0f, 0f);

        collapsedServerHost = new Table();
        collapsedServerHost.touchable = Touchable.disabled;
        collapsedServerHost.top().left();
        collapsedPreviewTable.add(collapsedServerHost).top().left().row();

        collapsedFeedHost = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                SnapshotSeq<Element> kids = getChildren();
                int count = Math.min(kids.size, renderedFeedItems.size);
                if(count == 0) return;
                float opacity = Core.settings.getInt("chatopacity", 100) / 100f;
                int x0 = Math.round(x);
                int w0 = Math.round(x + width) - x0;
                float prevBot = Float.NaN;
                float runTop = 0f, runBot = 0f, runAlpha = -1f;
                for(int k = 0; k < count; k++){
                    Object item = renderedFeedItems.get(k);
                    float alpha = item instanceof CollapsedChatEntry chat
                        ? chat.alpha()
                        : ((SidebarAlerts.AlertEntry)item).collapsedAlpha();
                    Element child = kids.get(k);
                    float bot = Math.round(y + child.y);
                    float top = Float.isNaN(prevBot) ? Math.round(y + child.y + child.getHeight()) : prevBot;
                    prevBot = bot;
                    if(runAlpha < 0f){
                        runTop = top;
                        runBot = bot;
                        runAlpha = alpha;
                    }else if(Math.abs(alpha - runAlpha) < 0.005f){
                        runBot = bot;
                    }else{
                        if(runAlpha > 0.01f && runTop > runBot){
                            Draw.color(0f, 0f, 0f, 0.50f * opacity * runAlpha);
                            Fill.crect(x0, runBot, w0, runTop - runBot);
                        }
                        runTop = top;
                        runBot = bot;
                        runAlpha = alpha;
                    }
                }
                if(runAlpha > 0.01f && runTop > runBot){
                    Draw.color(0f, 0f, 0f, 0.50f * opacity * runAlpha);
                    Fill.crect(x0, runBot, w0, runTop - runBot);
                }
                Draw.reset();
            }
        };
        collapsedFeedHost.touchable = Touchable.childrenOnly;
        collapsedFeedHost.top().left();
        collapsedPreviewTable.add(collapsedFeedHost).top().left();

        collapsedPreviewTable.visible(() ->
            !expanded && openAnim < 0.05f && !isHoldingExternalSticker()
            && (!serverOverlays.isEmpty()
                || alerts.hasVisibleCollapsed()
                || !collapsedChats.isEmpty())
        );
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
        if(id != TabId.chat){
            sendLangPopoverOpen = false;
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

        if(id == TabId.chat){
            unreadChatCount = 0;
            if(chatAutoScroll){
                scheduleChatScrollBottom();
            }
        }else if(id == TabId.console){
            if(consoleAutoScroll){
                scheduleConsoleScrollBottom();
            }
        }

        activeHeaderIcon = (id == TabId.schematics) ? Icon.paste : found.icon;
        if(id == TabId.schematics && activeSchematicTag != null){
            headerTitleLabel.setText(Strings.stripColors(activeSchematicTag));
        }else{
            headerTitleLabel.setText(found.id.title);
        }
        if(headerTable != null) headerTable.invalidateHierarchy();

        pageHost.clearChildren();
        pageHost.add(found.page).width(DRAWER_WIDTH).growY().top().left();
    }

    public void onSchematicTagsChanged(){
        schematicsVersion++;
        if(schematicRailList != null){
            rebuildSchematicRail();
        }
        if(activeTab == TabId.schematics){
            Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
            if(activeSchematicTag == null || !pinnedTags.contains(activeSchematicTag)){
                if(pinnedTags.any()){
                    activeSchematicTag = pinnedTags.first();
                    headerTitleLabel.setText(Strings.stripColors(activeSchematicTag));
                }else{
                    activeSchematicTag = null;
                    switchTabContent(TabId.chat);
                }
            }
        }
    }

    void saveCurrentSchematicScroll(){
        if(activeSchematicTag != null && schematicsScroll != null){
            schematicTagScrollY.put(activeSchematicTag, schematicsScroll.getScrollY());
        }
    }

    public float getSavedSchematicTagScroll(@Nullable String tag){
        return tag == null ? 0f : schematicTagScrollY.get(tag, 0f);
    }

    public void setSavedSchematicTagScroll(@Nullable String tag, float scrollY){
        if(tag != null){
            schematicTagScrollY.put(tag, Math.max(0f, scrollY));
        }
    }

    public void openSchematicTag(String tag){
        if(tag == null || tag.isEmpty()) return;
        saveCurrentSchematicScroll();
        activeSchematicTag = tag;
        schematicsVersion++;
        expanded = true;
        leaveTimer = 0f;
        switchTabContent(TabId.schematics);
        blurSidebarInputs();
    }

    private float measureTagWidth(Font font, String text){
        GlyphLayout layout = arc.util.pooling.Pools.obtain(GlyphLayout.class, GlyphLayout::new);
        try{
            layout.setText(font, text);
            return layout.width;
        }finally{
            arc.util.pooling.Pools.free(layout);
        }
    }

    private void drawTagGlyph(String tag, float x, float y, float width, float height, float baseSize, float scl, float offsetY, float alpha){
        Font font = Fonts.outline != null ? Fonts.outline : Fonts.def;
        if(font == null) return;
        float maxW = Scl.scl(baseSize + 4f);
        float maxH = Scl.scl(baseSize);
        String label = ForkQoL.formatRailTagText(tag, maxW, s -> measureTagWidth(font, s));
        int cp = label.codePointAt(0);
        boolean isIcon = label.length() == Character.charCount(cp) && cp >= 0xE000 && cp <= 0xF8FF;

        GlyphLayout layout = arc.util.pooling.Pools.obtain(GlyphLayout.class, GlyphLayout::new);
        float prevSX = font.getData().scaleX, prevSY = font.getData().scaleY;
        boolean prevInt = font.usesIntegerPositions();
        try{
            font.setUseIntegerPositions(false);
            layout.setText(font, label);
            float baseW = Math.max(1f, layout.width);
            float baseH = Math.max(1f, layout.height);
            float fit = isIcon
                ? Math.min(Scl.scl(baseSize * 0.95f) / baseW, Scl.scl(baseSize * 0.95f) / baseH)
                : Math.min(1.0f, Math.min(maxW / baseW, maxH / baseH));
            float finalScale = Math.max(0.4f, fit * scl);
            font.getData().setScale(prevSX * finalScale, prevSY * finalScale);
            layout.setText(font, label);
            float tx = x + (width - layout.width) * 0.5f;
            float ty = y + (height + layout.height) * 0.5f + Scl.scl(offsetY);
            float off = Scl.scl(1.5f);
            font.setColor(0f, 0f, 0f, 0.65f * alpha);
            font.draw(label, tx + off, ty - off);
            font.setColor(1f, 1f, 1f, alpha);
            font.draw(label, tx, ty);
        }finally{
            font.getData().setScale(prevSX, prevSY);
            font.setUseIntegerPositions(prevInt);
            font.setColor(Color.white);
            arc.util.pooling.Pools.free(layout);
        }
    }

    private void rebuildSchematicRail(){
        if(schematicRailList == null) return;
        schematicRailList.clearChildren();
        Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
        for(int i = 0; i < pinnedTags.size; i++){
            final String tag = pinnedTags.get(i);
            final boolean[] pressed = {false};
            final float[] hoverAnim = {0f};
            final float[] pressAnim = {0f};

            Table btn = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    boolean isActive = expanded && activeTab == TabId.schematics && tag.equals(activeSchematicTag);
                    drawRailButtonBg(x, y, width, height, isActive, hoverAnim[0], pressAnim[0], false, parentAlpha);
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
            Element visual = new Element(){
                @Override
                public void draw(){
                    drawTagGlyph(tag, x, y, width, height, 22f, 1f + 0.18f * hoverAnim[0] - 0.16f * pressAnim[0], -1.2f * pressAnim[0], parentAlpha);
                }
            };
            visual.touchable = Touchable.disabled;
            btn.add(visual).size(RAIL_WIDTH, 44f);
            btn.clicked(() -> {
                openedByEnter = false;
                if(expanded && activeTab == TabId.schematics && tag.equals(activeSchematicTag) && pinned){
                    pinned = false;
                    collapseSidebar();
                }else{
                    openSchematicTag(tag);
                }
            });
            btn.addListener(new Tooltip(t -> t.label(() -> {
                int count = schematics != null ? schematics.all().count(s -> s.labels.contains(tag)) : 0;
                return tag + " (" + count + ")";
            }).style(Styles.outlineLabel)));
            schematicRailList.add(btn).size(RAIL_WIDTH, 44f).row();
        }
    }

    private void showManageSchematicTagsDialog(){
        BaseDialog dialog = new BaseDialog("Sidebar Schematic Tags");
        dialog.addCloseButton();
        dialog.buttons.button("@schematics", Icon.paste, () -> {
            dialog.hide();
            if(ui != null && ui.schematics != null){
                ui.schematics.show();
            }
        }).size(210f, 64f);

        Runnable[] rebuild = {null};
        dialog.cont.pane(p -> {
            p.top().margin(10f);
            rebuild[0] = () -> {
                p.clearChildren();
                p.top().left().defaults().growX().left().padBottom(4f);

                Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
                Seq<String> allTags = new Seq<>();
                if(ui != null && ui.schematics != null){
                    allTags.addAll(ui.schematics.getAllTags());
                }
                for(int i = 0; i < pinnedTags.size; i++){
                    String pt = pinnedTags.get(i);
                    if(!allTags.contains(pt)) allTags.add(pt);
                }

                if(allTags.isEmpty()){
                    p.add("No schematic tags found. Create tags in the Schematics dialog.").color(Color.lightGray).pad(12f).row();
                    return;
                }

                for(int i = 0; i < pinnedTags.size; i++){
                    final String tag = pinnedTags.get(i);
                    final int idx = i;
                    int count = schematics != null ? schematics.all().count(s -> s.labels.contains(tag)) : 0;
                    p.table(Styles.black6, row -> {
                        row.left().margin(4f, 8f, 4f, 8f);
                        row.button(Icon.ok, Styles.emptyi, () -> {
                            ForkQoL.toggleSidebarSchematicTag(tag);
                            onSchematicTagsChanged();
                            rebuild[0].run();
                        }).size(34f).with(b -> b.getImage().setColor(Pal.accent)).tooltip("Remove from Sidebar Rail").padRight(8f);
                        row.add(tag + " [lightgray](" + count + ")[]", Styles.outlineLabel).left().growX();
                        row.button(Icon.upOpen, Styles.emptyi, () -> {
                            if(ForkQoL.moveSidebarSchematicTag(tag, -1)){
                                onSchematicTagsChanged();
                                rebuild[0].run();
                            }
                        }).size(30f).disabled(idx == 0).tooltip("@editor.moveup");
                        row.button(Icon.downOpen, Styles.emptyi, () -> {
                            if(ForkQoL.moveSidebarSchematicTag(tag, 1)){
                                onSchematicTagsChanged();
                                rebuild[0].run();
                            }
                        }).size(30f).disabled(idx >= pinnedTags.size - 1).tooltip("@editor.movedown");
                    }).minWidth(360f).row();
                }

                boolean hasUnpinned = false;
                for(int i = 0; i < allTags.size; i++){
                    if(!pinnedTags.contains(allTags.get(i))){
                        hasUnpinned = true;
                        break;
                    }
                }
                if(pinnedTags.any() && hasUnpinned){
                    p.image().color(dividerColor).height(2f).growX().padTop(4f).padBottom(6f).row();
                }

                for(int i = 0; i < allTags.size; i++){
                    final String tag = allTags.get(i);
                    if(pinnedTags.contains(tag)) continue;
                    int count = schematics != null ? schematics.all().count(s -> s.labels.contains(tag)) : 0;
                    p.table(Styles.black3, row -> {
                        row.left().margin(4f, 8f, 4f, 8f);
                        row.button(Icon.addSmall, Styles.emptyi, () -> {
                            ForkQoL.toggleSidebarSchematicTag(tag);
                            onSchematicTagsChanged();
                            rebuild[0].run();
                        }).size(34f).with(b -> b.getImage().setColor(Color.lightGray)).tooltip("Show in Sidebar Rail").padRight(8f);
                        row.add(tag + " [lightgray](" + count + ")[]", Styles.outlineLabel).left().growX();
                    }).minWidth(360f).row();
                }
            };
            rebuild[0].run();
        }).minWidth(400f).maxHeight(520f);
        dialog.show();
    }

    private Table buildSchematicsPage(){
        schematicsPage = new Table();
        schematicsPage.top().left();

        schematicsGrid = new Table();
        schematicsGrid.top().left().margin(HEADER_HEIGHT + 4f, 8f, 6f, 8f);

        schematicsScroll = new ScrollPane(schematicsGrid, Styles.noBarPane);
        schematicsScroll.setScrollingDisabled(true, false);
        schematicsScroll.setFadeScrollBars(false);
        schematicsScroll.setOverscroll(false, false);
        guardScrollFocus(schematicsScroll);

        schematicsPage.add(schematicsScroll).width(DRAWER_WIDTH).growY().top().left().row();

        Table inputBar = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.35f * parentAlpha);
                fillBottomRightChamferedRect(x, y, width, height, Scl.scl(12f - FRAME_BORDER));
                Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                Fill.crect(x, y + height - Scl.scl(1f), width, Scl.scl(1f));
                Draw.reset();
            }
        };
        inputBar.left().margin(2f, 8f, 2f, 8f);
        schematicsSearchField = new TextField("", new TextFieldStyle(scene.getStyle(TextFieldStyle.class)));
        schematicsSearchField.getStyle().background = null;
        schematicsSearchField.getStyle().fontColor = Color.white;
        schematicsSearchField.setStyle(schematicsSearchField.getStyle());
        schematicsSearchField.setMessageText("Search...");
        schematicsSearchField.changed(() -> {
            schematicsSearch = schematicsSearchField.getText();
            schematicsVersion++;
        });
        schematicsSearchField.keyDown(KeyCode.enter, () -> {
            if(firstMatchingSchematic != null){
                if(state != null && state.rules != null && !state.rules.schematicsAllowed){
                    ui.showInfo("@schematic.disabled");
                }else{
                    control.input.useSchematic(firstMatchingSchematic);
                    blurSidebarInputs();
                    if(!pinned) collapseSidebar();
                }
            }else{
                blurSidebarInputs();
            }
        });
        inputBar.add(schematicsSearchField).growX().height(26f);
        inputBar.button(Icon.cancelSmall, Styles.emptyi, () -> {
            schematicsSearchField.setText("");
            schematicsSearch = "";
            schematicsVersion++;
        }).size(22f).visible(() -> !schematicsSearch.isEmpty()).padLeft(4f);

        schematicsPage.add(inputBar).width(DRAWER_WIDTH).height(34f).left();
        return schematicsPage;
    }

    private void syncSchematicsContent(){
        if(activeTab != TabId.schematics || schematicsGrid == null) return;
        int curCount = schematics != null ? schematics.all().size : 0;
        if(schematicsVersion == lastRenderedSchematicsVersion
            && java.util.Objects.equals(activeSchematicTag, lastRenderedSchematicTag)
            && schematicsSearch.equals(lastRenderedSchematicSearch)
            && curCount == lastSchematicsCount){
            return;
        }
        boolean tagChanged = !java.util.Objects.equals(activeSchematicTag, lastRenderedSchematicTag);
        boolean searchChanged = !schematicsSearch.equals(lastRenderedSchematicSearch);
        lastRenderedSchematicsVersion = schematicsVersion;
        lastRenderedSchematicTag = activeSchematicTag;
        lastRenderedSchematicSearch = schematicsSearch;
        lastSchematicsCount = curCount;

        schematicsGrid.clearChildren();
        firstMatchingSchematic = null;

        if(activeSchematicTag == null || schematics == null){
            schematicsGrid.add("No tag selected.").color(Color.lightGray).pad(12f).left();
            return;
        }

        String searchNorm = schematicIgnoreSymbols.matcher(schematicsSearch.toLowerCase()).replaceAll("");
        Seq<Schematic> all = schematics.all();
        float cardSize = 136f;
        float gap = 6f;
        int col = 0;

        for(int i = 0; i < all.size; i++){
            final Schematic s = all.get(i);
            if(!s.labels.contains(activeSchematicTag)) continue;
            if(!searchNorm.isEmpty() && !schematicIgnoreSymbols.matcher(s.name().toLowerCase()).replaceAll("").contains(searchNorm)) continue;
            if(firstMatchingSchematic == null) firstMatchingSchematic = s;

            final boolean[] hovered = {false};
            final boolean[] pressed = {false};
            final boolean[] infoClicked = {false};

            Table card = new Table(Tex.pane){
                @Override
                public void draw(){
                    super.draw();
                    if(pressed[0]){
                        Draw.color(1f, 1f, 1f, 0.20f * parentAlpha);
                        Fill.crect(x, y, width, height);
                        Draw.reset();
                    }else if(hovered[0]){
                        Draw.color(1f, 1f, 1f, 0.10f * parentAlpha);
                        Fill.crect(x, y, width, height);
                        Draw.reset();
                    }
                }
            };
            card.touchable = Touchable.enabled;
            card.setClip(true);
            card.margin(2f);

            float innerSize = cardSize - 4f;
            SchematicsDialog.SchematicImage preview = new SchematicsDialog.SchematicImage(s);
            preview.setScaling(Scaling.fit);
            preview.thickness = 2.5f;

            Table infoOverlay = new Table();
            infoOverlay.bottom().right().margin(3f);
            ImageButton infoBtn = infoOverlay.button(Icon.infoSmall, Styles.emptyi, () -> {
                infoClicked[0] = true;
                if(ui != null && ui.schematics != null){
                    ui.schematics.showInfo(s);
                }
            }).size(26f).tooltip("@info.title").get();
            infoBtn.visible(() -> hovered[0]);

            Table nameOverlay = new Table();
            nameOverlay.top();
            nameOverlay.table(Styles.black3, c -> {
                c.margin(1f, 3f, 1f, 3f);
                Label lbl = c.add(s.name(), Styles.smallOutlineLabel).color(Color.white).growX().maxWidth(cardSize - 12f).get();
                lbl.setEllipsis(true);
                lbl.setAlignment(Align.center);
            }).growX().pad(2f);

            card.stack(preview, nameOverlay, infoOverlay).size(innerSize, innerSize);

            card.addListener(new InputListener(){
                @Override
                public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                    hovered[0] = true;
                }

                @Override
                public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                    hovered[0] = false;
                    pressed[0] = false;
                }

                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseRight){
                        if(ui != null && ui.schematics != null){
                            ui.schematics.showInfo(s);
                        }
                        return true;
                    }
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        if(infoBtn.isPressed() || infoBtn.hasMouse()){
                            return false;
                        }
                        pressed[0] = true;
                        return true;
                    }
                    return false;
                }

                @Override
                public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        boolean wasPressed = pressed[0];
                        pressed[0] = false;
                        if(infoClicked[0]){
                            infoClicked[0] = false;
                            return;
                        }
                        if(wasPressed && x >= 0f && y >= 0f && x <= card.getWidth() && y <= card.getHeight()){
                            if(state != null && state.rules != null && !state.rules.schematicsAllowed){
                                ui.showInfo("@schematic.disabled");
                            }else{
                                control.input.useSchematic(s);
                                blurSidebarInputs();
                                if(!pinned) collapseSidebar();
                            }
                        }
                    }
                }
            });

            schematicsGrid.add(card).size(cardSize, cardSize).padRight(col == 0 ? gap : 0f).padBottom(gap).top().left();
            col++;
            if(col >= 2){
                schematicsGrid.row();
                col = 0;
            }
        }

        if(firstMatchingSchematic == null){
            schematicsGrid.add(searchNorm.isEmpty() ? "No schematics with this tag." : "@none.found").color(Color.lightGray).colspan(2).pad(12f).left();
        }

        if(schematicsScroll != null && (tagChanged || searchChanged)){
            float targetY = searchChanged ? 0f : getSavedSchematicTagScroll(activeSchematicTag);
            schematicsScroll.layout();
            schematicsScroll.setScrollYForce(targetY);
            Core.app.post(() -> {
                if(schematicsScroll != null){
                    schematicsScroll.layout();
                    schematicsScroll.setScrollYForce(targetY);
                }
            });
        }
    }

    private void updateSidebar(){
        if(!ForkQoL.isLeftSidebarActive() || !visible){
            return;
        }

        alerts.update(Time.delta / 60f);
        tickServerOverlays(Time.delta / 60f);
        tickCollapsedChats(Time.delta / 60f);

        if(ui != null && ui.hudfrag != null && topSpacerCell != null){
            topInsetCheckTimer += Time.delta / 60f;
            if(lastTopInset < 0f || topInsetCheckTimer >= 0.12f){
                topInsetCheckTimer = 0f;
                float inset = ui.hudfrag.leftHudBottomInset();
                if(Math.abs(inset - lastTopInset) > 0.5f){
                    lastTopInset = inset;
                    topSpacerCell.height(inset);
                    invalidateHierarchy();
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
        if((stickerPressed || draggingSticker) && !Core.input.isTouched()){
            resetStickerDragState();
        }
        if(draggingSticker && draggedEntry != null && stickersScroll != null && isPointOverSidebar(stickerDragStageX, stickerDragStageY)){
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
        updateStickerDragOffsets();
        updateDrawerAnimation();
        syncChatContent();
        syncCollapsedServerPreview();
        syncCollapsedFeedPreview();
        syncAlertsContent();
        syncConsoleContent();
        syncSnapshotsContent();
        syncSchematicsContent();
        updateWatchlist();

        boolean chatVisible = expanded && openAnim > 0.9f && activeTab == TabId.chat;
        if(chatVisible && chatScroll != null && !chatScrollPendingLayout){
            if(chatAutoScroll && !isAtBottom(chatScroll)){
                chatAutoScroll = false;
            }else if(!chatAutoScroll && isAtBottom(chatScroll)){
                chatAutoScroll = true;
                chatPendingBelow = 0;
            }
        }

        boolean consoleVisible = expanded && openAnim > 0.9f && activeTab == TabId.console;
        if(consoleVisible && consoleScroll != null && !consoleScrollPendingLayout){
            if(consoleAutoScroll && !isAtBottom(consoleScroll)){
                consoleAutoScroll = false;
            }else if(!consoleAutoScroll && isAtBottom(consoleScroll)){
                consoleAutoScroll = true;
                consolePendingBelow = 0;
            }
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

    private void scheduleChatScrollBottom(){
        if(chatScroll == null) return;
        chatScrollPendingLayout = true;
        Time.runTask(0f, () -> {
            chatScrollPendingLayout = false;
            scrollToBottom(chatScroll);
        });
    }

    private void scheduleConsoleScrollBottom(){
        if(consoleScroll == null) return;
        consoleScrollPendingLayout = true;
        Time.runTask(0f, () -> {
            consoleScrollPendingLayout = false;
            scrollToBottom(consoleScroll);
        });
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
        return schematicsSearchField != null && scene != null && scene.getKeyboardFocus() == schematicsSearchField;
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
            if(activeTab == TabId.schematics && pinnedTags.get(i).equals(activeSchematicTag)){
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
            || (activeTab == TabId.schematics && schematicsSearchField != null && activeSchematicTag != null);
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

        if(chatFocused && ui != null && ui.chatfrag != null){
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
        }else if(consoleFocused && ui != null && ui.consolefrag != null){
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
        if(sendLangPopoverOpen && freshClick){
            boolean overPopover = sendLangPopoverCard != null && isPointOverActor(sendLangPopoverCard, mx, my);
            boolean overBtn = sendTrBtnRef != null && isPointOverActor(sendTrBtnRef, mx, my);
            if(!overPopover && !overBtn){
                sendLangPopoverOpen = false;
            }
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
            }else if(pinned || holding || stickerPressed || draggingSticker){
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
            if(activeTab == TabId.chat && chatAutoScroll){
                scheduleChatScrollBottom();
            }else if(activeTab == TabId.console && consoleAutoScroll){
                scheduleConsoleScrollBottom();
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

    private void populateChatMessageContent(Table container, String rawMsg, String targetLang, float maxWidth, @Nullable Floatp alphaSupplier){
        String cacheKey = ChatTranslator.cacheKeyForIncoming(rawMsg, targetLang);
        ChatTranslator.TranslationRecord rec = ChatTranslator.getCachedIncoming(rawMsg, targetLang);
        boolean inFlight = ChatTranslator.isInFlightIncoming(rawMsg, targetLang);
        boolean hidden = hiddenTranslationKeys.contains(cacheKey);

        if(rec != null && !rec.error && !rec.isRedundant && !hidden){
            Image earth = container.image(Icon.planetSmall).scaling(Scaling.fit).size(13f).color(Color.white).top().padTop(2f).padRight(4f).get();
            earth.touchable = Touchable.disabled;
            Label msgLabel = container.add(ChatTranslator.formatInlineTranslatedMessage(rawMsg, rec), Styles.smallLabel)
                .wrap().width(maxWidth - 18f).left().get();
            msgLabel.touchable = Touchable.disabled;
            if(alphaSupplier != null){
                earth.update(() -> earth.color.a = alphaSupplier.get());
                msgLabel.update(() -> msgLabel.color.a = alphaSupplier.get());
            }
        }else{
            String display = rawMsg;
            if(inFlight){
                display = rawMsg + " [lightgray](translating...)[]";
            }else if(rec != null && rec.error && !hidden){
                display = rawMsg + " [scarlet](" + rec.displayText + ")[]";
            }
            Label msgLabel = container.add(display, Styles.smallLabel).wrap().width(maxWidth).left().get();
            msgLabel.touchable = Touchable.disabled;
            if(alphaSupplier != null){
                msgLabel.update(() -> msgLabel.color.a = alphaSupplier.get());
            }
        }
    }

    private void syncChatStickyAlerts(){
        if(chatStickyAlertsBox == null) return;
        chatStickyAlertsBox.clearChildren();
        if(chatFeedFilter == ChatFeedFilter.chatOnly) return;

        int added = 0;
        for(int i = 0; i < alerts.entries.size; i++){
            SidebarAlerts.AlertEntry ae = alerts.entries.get(i);
            if(!ae.persistentState) continue;
            Table row = buildChatAlertRow(ae, true, DRAWER_WIDTH - 14f);
            chatStickyAlertsBox.add(row).width(DRAWER_WIDTH - 14f).left().padBottom(2f).row();
            added++;
        }
        if(added > 0){
            chatStickyAlertsBox.image().color(new Color(1f, 1f, 1f, 0.14f)).height(1f).width(DRAWER_WIDTH - 14f).padTop(2f).padBottom(2f).row();
        }
    }

    private void syncChatContent(){
        int alertsVer = alerts.version();
        if((lastChatVersion == chatVersion && lastChatAlertsVersion == alertsVer) || chatMessagesList == null || ui == null || ui.chatfrag == null) return;
        lastChatVersion = chatVersion;
        lastChatAlertsVersion = alertsVer;

        syncChatStickyAlerts();

        boolean follow = chatAutoScroll;
        float prevScrollY = chatScroll != null ? chatScroll.getScrollY() : 0f;

        chatMessagesList.clearChildren();
        String targetLang = ChatTranslator.resolveTargetLanguage();

        Seq<Object> items = new Seq<>();
        if(chatFeedFilter != ChatFeedFilter.watchersOnly){
            for(int i = 0; i < chatLogEntries.size; i++){
                items.add(chatLogEntries.get(i));
            }
        }
        if(chatFeedFilter != ChatFeedFilter.chatOnly){
            for(int i = 0; i < alerts.entries.size; i++){
                SidebarAlerts.AlertEntry ae = alerts.entries.get(i);
                if(!ae.persistentState){
                    items.add(ae);
                }
            }
        }
        items.sort((a, b) -> {
            long ta = a instanceof SidebarAlerts.AlertEntry ae ? ae.triggeredMillis : ((CollapsedChatEntry)a).createdMillis;
            long tb = b instanceof SidebarAlerts.AlertEntry be ? be.triggeredMillis : ((CollapsedChatEntry)b).createdMillis;
            int cmp = Long.compare(ta, tb);
            if(cmp != 0) return cmp;
            boolean aa = a instanceof SidebarAlerts.AlertEntry;
            boolean ab = b instanceof SidebarAlerts.AlertEntry;
            if(aa != ab) return aa ? -1 : 1;
            if(aa) return Integer.compare(((SidebarAlerts.AlertEntry)a).id, ((SidebarAlerts.AlertEntry)b).id);
            return Long.compare(((CollapsedChatEntry)a).seq, ((CollapsedChatEntry)b).seq);
        });

        if(items.isEmpty()){
            String emptyMsg = switch(chatFeedFilter){
                case all -> "[lightgray]Press Enter to chat or type /commands.[]";
                case chatOnly -> "[lightgray]No chat messages yet.[]";
                case watchersOnly -> "[lightgray]No watcher events yet.[]";
            };
            chatMessagesList.add(emptyMsg, Styles.smallLabel).wrap().width(DRAWER_WIDTH - 24f).left();
            chatMessagesList.row();
        }

        for(int i = 0; i < items.size; i++){
            Object item = items.get(i);
            if(item instanceof SidebarAlerts.AlertEntry ae){
                Table row = buildChatAlertRow(ae, true, DRAWER_WIDTH - 16f);
                chatMessagesList.add(row).width(DRAWER_WIDTH - 16f).left().padBottom(2f).row();
                continue;
            }
            CollapsedChatEntry entry = (CollapsedChatEntry)item;
            String rawMsg = entry.message;

            final ClickListener[] clickRef = new ClickListener[1];
            Table msgRow = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    ClickListener cl = clickRef[0];
                    if(cl == null) return;
                    if(cl.isPressed()){
                        Draw.color(Pal.accent, 0.22f * parentAlpha);
                        Fill.crect(x, y, width, height);
                        Draw.color(Pal.accent, 0.90f * parentAlpha);
                        Fill.crect(x, y, Scl.scl(2f), height);
                        Draw.reset();
                    }else if(cl.isOver()){
                        Draw.color(1f, 1f, 1f, 0.09f * parentAlpha);
                        Fill.crect(x, y, width, height);
                        Draw.color(1f, 1f, 1f, 0.35f * parentAlpha);
                        Fill.crect(x, y, Scl.scl(2f), height);
                        Draw.reset();
                    }
                }
            };
            msgRow.touchable = Touchable.enabled;
            msgRow.left().margin(2f, 4f, 2f, 4f);

            ClickListener click = new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    toggleOrTranslateChatMessage(rawMsg, targetLang);
                }
            };
            clickRef[0] = click;
            msgRow.addListener(click);

            populateChatMessageContent(msgRow, rawMsg, targetLang, DRAWER_WIDTH - 24f, null);

            chatMessagesList.add(msgRow).width(DRAWER_WIDTH - 16f).left().padBottom(2f);
            chatMessagesList.row();
        }
        if(follow){
            chatPendingBelow = 0;
            scheduleChatScrollBottom();
        }else if(chatScroll != null){
            Time.runTask(0f, () -> {
                if(chatScroll != null){
                    chatScroll.layout();
                    chatScroll.setScrollY(prevScrollY);
                    chatScroll.updateVisualScroll();
                }
            });
        }
    }

    public static boolean shouldCaptureServerOverlay(int align, int left){
        return (align & Align.left) != 0 && (align & Align.right) == 0 && left < TOTAL_WIDTH;
    }

    public static String serverOverlayKey(@Nullable String id, int align, int top, int left, int bottom, int right){
        return id != null ? "id:" + id : "pos:" + align + ":" + top + ":" + left + ":" + bottom + ":" + right;
    }

    public Seq<ServerOverlayEntry> getServerOverlays(){
        return serverOverlays;
    }

    public void putServerOverlay(String info, @Nullable String id, float duration, int align, int top, int left, int bottom, int right){
        String key = serverOverlayKey(id, align, top, left, bottom, right);
        if(duration <= 0f){
            removeServerOverlayByKey(key);
            return;
        }
        for(int i = 0; i < serverOverlays.size; i++){
            ServerOverlayEntry e = serverOverlays.get(i);
            if(e.key.equals(key)){
                e.remainingSec = duration;
                e.infinite = !Float.isFinite(duration) || duration >= 1e7f;
                if(!info.equals(e.text)){
                    e.text = info;
                    if(e.label != null){
                        e.label.setText(info);
                    }
                }
                return;
            }
        }
        serverOverlays.add(new ServerOverlayEntry(key, id, align, top, left, bottom, right, nextServerOverlayOrder++, info, duration));
        serverOverlays.sort((a, b) -> {
            int cmp = Integer.compare(a.top, b.top);
            if(cmp != 0) return cmp;
            cmp = Integer.compare(a.left, b.left);
            if(cmp != 0) return cmp;
            return Long.compare(a.order, b.order);
        });
        serverOverlaysVersion++;
    }

    public void removeServerOverlay(@Nullable String id){
        if(id == null) return;
        removeServerOverlayByKey("id:" + id);
    }

    private void removeServerOverlayByKey(String key){
        for(int i = serverOverlays.size - 1; i >= 0; i--){
            if(serverOverlays.get(i).key.equals(key)){
                serverOverlays.remove(i);
                serverOverlaysVersion++;
                return;
            }
        }
    }

    public void clearServerOverlays(){
        if(!serverOverlays.isEmpty()){
            serverOverlays.clear();
            serverOverlaysVersion++;
        }
        if(collapsedServerHost != null){
            collapsedServerHost.clearChildren();
        }
        lastCollapsedServerVersion = -1;
    }

    public void tickServerOverlays(float dt){
        if(serverOverlays.isEmpty()) return;
        boolean changed = false;
        for(int i = serverOverlays.size - 1; i >= 0; i--){
            ServerOverlayEntry e = serverOverlays.get(i);
            if(!e.infinite){
                e.remainingSec -= dt;
                if(e.remainingSec <= 0f){
                    serverOverlays.remove(i);
                    changed = true;
                }
            }
        }
        if(changed){
            serverOverlaysVersion++;
        }
    }

    private void syncCollapsedServerPreview(){
        if(collapsedServerHost == null) return;
        if(expanded || openAnim >= 0.05f || serverOverlays.isEmpty()){
            if(lastCollapsedServerVersion != 0){
                lastCollapsedServerVersion = 0;
                for(int i = 0; i < serverOverlays.size; i++){
                    serverOverlays.get(i).label = null;
                }
                collapsedServerHost.clearChildren();
            }
            return;
        }

        if(lastCollapsedServerVersion == serverOverlaysVersion) return;
        lastCollapsedServerVersion = serverOverlaysVersion;
        collapsedServerHost.clearChildren();

        for(int i = 0; i < serverOverlays.size; i++){
            ServerOverlayEntry e = serverOverlays.get(i);
            Table card = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    Draw.color(0f, 0f, 0f, 0.56f * parentAlpha);
                    Fill.crect(x, y, width, height);
                    Draw.color(0.78f, 0.86f, 0.96f, 0.80f * parentAlpha);
                    Tex.sideline.draw(x, y, Scl.scl(5f), height);
                    Draw.reset();
                }
            };
            card.left().margin(4f, 10f, 4f, 6f);
            Label lbl = card.add(e.text, Styles.smallOutlineLabel).wrap().width(DRAWER_WIDTH - 20f).left().get();
            e.label = lbl;
            collapsedServerHost.add(card).width(DRAWER_WIDTH - 4f).left().padBottom(3f).row();
        }
    }

    private static Color alertSeverityColor(SidebarAlerts.Severity severity){
        return severity == SidebarAlerts.Severity.critical ? Pal.health
            : severity == SidebarAlerts.Severity.warning ? Pal.accent : infoAlertColor;
    }

    public Seq<CollapsedChatEntry> getCollapsedChats(){
        return collapsedChats;
    }

    public void addCollapsedChat(String message, long timestampMillis){
        if(message == null) return;
        collapsedChats.add(new CollapsedChatEntry(nextChatSeq++, timestampMillis, message));
        while(collapsedChats.size > MAX_COLLAPSED_CHATS){
            collapsedChats.remove(0);
        }
        collapsedFeedVersion++;
    }

    public void tickCollapsedChats(float dt){
        if(collapsedChats.isEmpty()) return;
        boolean changed = false;
        for(int i = collapsedChats.size - 1; i >= 0; i--){
            CollapsedChatEntry c = collapsedChats.get(i);
            c.remainingSec -= dt;
            if(c.remainingSec <= 0f){
                collapsedChats.remove(i);
                changed = true;
            }
        }
        if(changed){
            collapsedFeedVersion++;
        }
    }

    public void clearCollapsedChats(){
        if(!collapsedChats.isEmpty()){
            collapsedChats.clear();
            collapsedFeedVersion++;
        }
        renderedFeedItems.clear();
        if(collapsedFeedHost != null){
            collapsedFeedHost.clearChildren();
        }
        lastRenderedFeedChatVersion = -1;
        lastRenderedFeedAlertsVersion = -1;
    }

    public Seq<Object> buildMergedFeedChronological(){
        Seq<Object> merged = new Seq<>(alerts.entries.size + collapsedChats.size);
        for(int i = 0; i < alerts.entries.size; i++){
            SidebarAlerts.AlertEntry ae = alerts.entries.get(i);
            if(ae.isVisibleInCollapsed()){
                merged.add(ae);
            }
        }
        for(int i = 0; i < collapsedChats.size; i++){
            merged.add(collapsedChats.get(i));
        }
        merged.sort((a, b) -> {
            long ta = a instanceof SidebarAlerts.AlertEntry ae ? ae.triggeredMillis : ((CollapsedChatEntry)a).createdMillis;
            long tb = b instanceof SidebarAlerts.AlertEntry be ? be.triggeredMillis : ((CollapsedChatEntry)b).createdMillis;
            int cmp = Long.compare(ta, tb);
            if(cmp != 0) return cmp;
            boolean aa = a instanceof SidebarAlerts.AlertEntry;
            boolean ab = b instanceof SidebarAlerts.AlertEntry;
            if(aa != ab) return aa ? -1 : 1;
            if(aa){
                return Integer.compare(((SidebarAlerts.AlertEntry)a).id, ((SidebarAlerts.AlertEntry)b).id);
            }
            return Long.compare(((CollapsedChatEntry)a).seq, ((CollapsedChatEntry)b).seq);
        });
        return merged;
    }

    public static Touchable collapsedAlertTouchable(boolean hasLocation){
        return hasLocation ? Touchable.enabled : Touchable.disabled;
    }

    public static boolean usesSpriteAlertIcon(@Nullable SidebarAlerts.AlertEntry entry){
        if(entry == null || entry.icon == null || !entry.icon.found()) return false;
        return switch(entry.kind){
            case coreAttack, coreItemEmpty, reactorExplosion, blocksDestroyed, customWatcher -> true;
            default -> false;
        };
    }

    /** Centered diamond-only ping icon (no top pointer triangle), scaled to fill the icon slot. */
    public static final Drawable PING_DIAMOND_ICON = new BaseDrawable(){
        {
            setMinWidth(32f);
            setMinHeight(32f);
        }

        @Override
        public void draw(float x, float y, float width, float height){
            Color fg = Tmp.c2.set(Draw.getColor());
            float cx = x + width * 0.5f;
            float cy = y + height * 0.5f;
            float sz = Math.min(width, height);
            float rad = sz * 0.44f;

            Draw.color(Tmp.c1.set(fg).mul(0.26f, 0.26f, 0.26f, 1f));
            Lines.stroke(Math.max(Scl.scl(2.8f), sz * 0.24f));
            Lines.poly(cx, cy, 4, rad, 0f);

            Draw.color(fg);
            Lines.stroke(Math.max(Scl.scl(1.5f), sz * 0.13f));
            Lines.poly(cx, cy, 4, rad, 0f);
            Draw.color(fg);
        }
    };

    private static void drawAlertFlashSweep(float x, float y, float w, float h, Color sevColor, float progress, float alpha){
        float t = Interp.pow2Out.apply(progress);
        float env = Mathf.sin(progress * Mathf.PI);
        if(env <= 0.005f || w <= 1f || h <= 1f) return;

        float bandW = w * 0.44f;
        float skew = Math.min(Scl.scl(12f), h * 0.35f);
        float cx = Mathf.lerp(x - bandW * 0.5f, x + w + bandW * 0.5f, t);
        Color sweepCol = Tmp.c1.set(sevColor).lerp(Color.white, 0.55f);

        float[] scales = {1.0f, 0.55f, 0.22f};
        float[] alphas = {0.10f, 0.16f, 0.24f};
        for(int i = 0; i < scales.length; i++){
            float hw = bandW * scales[i] * 0.5f;
            float lx = cx - hw;
            float rx = cx + hw;
            Draw.color(sweepCol, alphas[i] * env * alpha);
            Fill.quad(lx, y, rx, y, rx + skew, y + h, lx + skew, y + h);
        }
    }

    public static @Nullable Drawable resolveAlertFallbackIcon(@Nullable SidebarAlerts.AlertEntry entry){
        if(entry == null) return Icon.warning;
        return switch(entry.kind){
            case coreAttack -> Icon.home;
            case powerDeficit -> Icon.power;
            case coreItemEmpty -> Icon.box;
            case reactorExplosion -> Icon.warning;
            case blocksDestroyed -> Icon.defense;
            case serverOverlayBlocked -> Icon.eyeOff;
            case gameOver -> entry.severity == SidebarAlerts.Severity.info ? Icon.star : Icon.cancel;
            case playerPing -> PING_DIAMOND_ICON;
            case effectDedupEmergency -> Icon.warning;
            case customWatcher -> Icon.eye;
        };
    }

    /** Exact-fit icon element that bypasses TextureRegionDrawable double-scaling so icons never exceed cards. */
    private static Element createFittedIconElement(@Nullable TextureRegion sprite, @Nullable Drawable fallback, Color tint, float iconSize){
        Element el = new Element(){
            @Override
            public void draw(){
                float maxSz = Math.min(Scl.scl(iconSize), Math.min(width, height));
                if(maxSz <= 0.5f) return;
                float cx = x + width * 0.5f;
                float cy = y + height * 0.5f;
                Draw.color(tint.r, tint.g, tint.b, tint.a * parentAlpha);
                TextureRegion reg = (sprite != null && sprite.found()) ? sprite
                    : (fallback instanceof TextureRegionDrawable trd && trd.getRegion() != null && trd.getRegion().found() ? trd.getRegion() : null);
                if(reg != null){
                    float rw = Math.max(1f, reg.width);
                    float rh = Math.max(1f, reg.height);
                    float sc = maxSz / Math.max(rw, rh);
                    Draw.rect(reg, cx, cy, rw * sc, rh * sc);
                }else if(fallback != null){
                    fallback.draw(cx - maxSz * 0.5f, cy - maxSz * 0.5f, maxSz, maxSz);
                }
                Draw.reset();
            }
        };
        el.touchable = Touchable.disabled;
        return el;
    }

    private static final GlyphLayout alertMeasureLayout = new GlyphLayout();

    public void invalidateAlertRendering(){
        chatVersion++;
        collapsedFeedVersion++;
        lastChatAlertsVersion = -1;
        lastRenderedFeedAlertsVersion = -1;
        lastAlertsRulesVersion = -1;
    }

    private static float measureSmallTextWidth(String markup){
        return measureSmallTextWidth(markup, 1f);
    }

    private static float measureSmallTextWidth(String markup, float fontScale){
        if(Styles.smallOutlineLabel == null || Styles.smallOutlineLabel.font == null) return markup.length() * 6f * fontScale;
        alertMeasureLayout.setText(Styles.smallOutlineLabel.font, markup);
        return alertMeasureLayout.width * fontScale;
    }

    /** Computes the number of equal-width columns that fit inside {@code availWidthPx}. */
    public static int computeEqualGridColumns(int itemCount, float maxItemWidthPx, float availWidthPx){
        if(itemCount <= 1) return 1;
        int fit = Math.max(1, (int)Math.floor(availWidthPx / Math.max(1f, maxItemWidthPx)));
        return Math.min(itemCount, fit);
    }

    public static Color resolveAlertTitleColor(@Nullable SidebarAlerts.AlertEntry entry, Color sevColor){
        if(entry != null && entry.kind == SidebarAlerts.AlertKind.playerPing){
            if(entry.iconTint != null){
                float lum = 0.299f * entry.iconTint.r + 0.587f * entry.iconTint.g + 0.114f * entry.iconTint.b;
                return lum < 0.25f ? new Color(entry.iconTint).lerp(Color.white, 0.35f) : entry.iconTint;
            }
            return Color.white;
        }
        return sevColor;
    }

    public static int countUnclosedColorTags(@Nullable String s){
        if(s == null || s.isEmpty()) return 0;
        int depth = 0;
        int len = s.length();
        for(int i = 0; i < len; i++){
            if(s.charAt(i) != '[') continue;
            if(i + 1 < len && s.charAt(i + 1) == '['){
                i++;
                continue;
            }
            int end = s.indexOf(']', i + 1);
            if(end == -1) break;
            if(end == i + 1){
                if(depth > 0) depth--;
            }else{
                depth++;
            }
            i = end;
        }
        return depth;
    }

    /**
     * Packs an alert title + " · "-separated detail pieces into lines so every complete piece
     * stays unbroken on a single line while overflowing cleanly onto extra rows when needed.
     */
    public static Seq<String> packAlertLines(String title, @Nullable String detail, String sevHex, float maxWidthPx, Floatf<String> measurer){
        Seq<String> lines = new Seq<>();
        int extraClose = countUnclosedColorTags(title);
        StringBuilder tb = new StringBuilder(title.length() + 16 + extraClose * 2);
        tb.append("[#").append(sevHex).append(']').append(title);
        for(int i = 0; i < extraClose; i++) tb.append("[]");
        tb.append("[]");
        String titleMarkup = tb.toString();
        Seq<String> pieces = new Seq<>();
        if(detail != null && !detail.isEmpty()){
            String[] split = detail.split(" \u00B7 ");
            for(String s : split){
                String trimmed = s.trim();
                if(!trimmed.isEmpty()) pieces.add(trimmed);
            }
        }
        if(pieces.isEmpty()){
            lines.add(titleMarkup);
            return lines;
        }

        StringBuilder oneLine = new StringBuilder(titleMarkup);
        for(int i = 0; i < pieces.size; i++){
            oneLine.append(" [gray]\u00B7[] [lightgray]").append(pieces.get(i)).append("[]");
        }
        String single = oneLine.toString();
        if(measurer.get(single) <= maxWidthPx){
            lines.add(single);
            return lines;
        }

        lines.add(titleMarkup);
        StringBuilder cur = new StringBuilder("[lightgray]").append(pieces.get(0)).append("[]");
        for(int i = 1; i < pieces.size; i++){
            String next = pieces.get(i);
            String candidate = cur + " [gray]\u00B7[] [lightgray]" + next + "[]";
            if(measurer.get(candidate) <= maxWidthPx){
                cur.append(" [gray]\u00B7[] [lightgray]").append(next).append("[]");
            }else{
                lines.add(cur.toString());
                cur.setLength(0);
                cur.append("[lightgray]").append(next).append("[]");
            }
        }
        lines.add(cur.toString());
        return lines;
    }

    /** Borderless chat-height slim accent row for unified Chat + Watcher timeline and collapsed HUD. */
    private Table buildChatAlertRow(SidebarAlerts.AlertEntry entry){
        return buildChatAlertRow(entry, true, DRAWER_WIDTH - 16f);
    }

    private Table buildChatAlertRow(SidebarAlerts.AlertEntry entry, boolean interactive){
        return buildChatAlertRow(entry, interactive, DRAWER_WIDTH - 16f);
    }

    private Table buildChatAlertRow(SidebarAlerts.AlertEntry entry, boolean interactive, float rowWidth){
        final ClickListener[] rowClickRef = new ClickListener[1];
        final ImageButton[] closeBtnRef = new ImageButton[1];
        boolean clickableLocation = entry.hasLocation;
        Color sevColor = alertSeverityColor(entry.severity);
        boolean hasChips = !entry.metricChips.isEmpty();
        boolean chipsHaveIcons = hasChips && entry.metricChips.contains(c -> c != null && c.icon != null && c.icon.found());
        boolean hasClose = interactive && (!entry.persistentState || entry.kind == SidebarAlerts.AlertKind.coreItemEmpty);
        float wScale = entry.scale > 0.1f ? entry.scale : 1.0f;
        float availW = Math.max(80f, rowWidth - 14f - (chipsHaveIcons ? 0f : 22f * wScale) - (hasClose ? 22f : 0f) - 4f);

        Table row = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float flashP = entry.flashProgress(Time.millis());
                ClickListener cl = rowClickRef[0];
                ImageButton cb = closeBtnRef[0];
                boolean closeActive = cb != null && (cb.isOver() || cb.isPressed());
                boolean hovered = clickableLocation && cl != null && cl.isOver() && !closeActive;
                boolean pressed = clickableLocation && cl != null && cl.isPressed() && !closeActive;

                // B · Fade Ribbon: smooth left-to-right gradient glow fading to transparent (no blocky plate)
                float leftAlpha = (pressed ? 0.40f : (hovered ? 0.32f : 0.24f)) * parentAlpha;
                float ribbonW = Math.max(1f, width * 0.92f);
                float cL = Color.toFloatBits(sevColor.r, sevColor.g, sevColor.b, leftAlpha);
                float cR = Color.toFloatBits(sevColor.r, sevColor.g, sevColor.b, 0f);
                Fill.quad(x, y, cL, x + ribbonW, y, cR, x + ribbonW, y + height, cR, x, y + height, cL);

                if(flashP >= 0f){
                    if(clipBegin(x, y, width, height)){
                        drawAlertFlashSweep(x, y, width, height, sevColor, flashP, parentAlpha);
                        clipEnd();
                    }
                }
                Draw.color(sevColor, (pressed || hovered ? 1f : 0.95f) * parentAlpha);
                Fill.crect(x, y, Scl.scl(2.5f), height);
                Draw.reset();
            }
        };
        if(!interactive){
            row.update(() -> row.color.a = entry.collapsedAlpha());
        }
        row.touchable = interactive ? Touchable.enabled : collapsedAlertTouchable(clickableLocation);
        row.left().margin(3f, 8f, 3f, 6f);

        if(!chipsHaveIcons){
            TextureRegion spriteIcon = usesSpriteAlertIcon(entry) ? entry.icon : null;
            Drawable fallbackIcon = spriteIcon == null ? resolveAlertFallbackIcon(entry) : null;
            Color iconTint = spriteIcon != null ? Color.white : (entry.iconTint != null ? entry.iconTint : sevColor);
            row.add(createFittedIconElement(spriteIcon, fallbackIcon != null ? fallbackIcon : Icon.warning, iconTint, 14f * wScale))
                .size(16f * wScale).top().padTop(1f).padRight(6f);
        }

        boolean showItemIcons = false;
        if(!hasChips && entry.kind == SidebarAlerts.AlertKind.coreItemEmpty && !entry.items.isEmpty()){
            for(int i = 0; i < entry.items.size; i++){
                mindustry.type.Item it = entry.items.get(i);
                if(it != null && it.uiIcon != null && it.uiIcon.found()){
                    showItemIcons = true;
                    break;
                }
            }
        }

        if(hasChips){
            float maxPx = Scl.scl(availW);
            float maxChipPx = 0f;
            float iconSlot = 16f * wScale;
            float iconGap = 3f * wScale;
            for(int i = 0; i < entry.metricChips.size; i++){
                SidebarAlerts.MetricChip chip = entry.metricChips.get(i);
                if(chip == null) continue;
                boolean hasIco = chip.icon != null && chip.icon.found();
                float chipPx = (hasIco ? Scl.scl(iconSlot + iconGap) : 0f) + measureSmallTextWidth(chip.text, wScale) + Scl.scl(8f);
                if(chipPx > maxChipPx) maxChipPx = chipPx;
            }

            boolean hasTitle = entry.title != null && !entry.title.isEmpty();
            float titlePx = hasTitle ? measureSmallTextWidth(entry.title, wScale) + Scl.scl(8f) : 0f;

            Table contentCol = new Table();
            contentCol.left();
            if(hasTitle && entry.metricChips.size == 1 && titlePx + maxChipPx <= maxPx){
                Table inline = new Table();
                inline.left();
                Label tLbl = inline.add("[#" + sevColor + "]" + entry.title + "[]", Styles.smallOutlineLabel).left().padRight(8f).get();
                tLbl.setFontScale(wScale);
                tLbl.touchable = Touchable.disabled;

                SidebarAlerts.MetricChip chip = entry.metricChips.first();
                if(chip.icon != null && chip.icon.found()){
                    inline.add(createFittedIconElement(chip.icon, null, Color.white, 15f * wScale)).size(iconSlot).padRight(iconGap);
                }
                Label valLbl = inline.add(chip.text, Styles.smallOutlineLabel).color(chip.atCap ? Pal.accent : Color.white).left().get();
                valLbl.setFontScale(wScale);
                valLbl.touchable = Touchable.disabled;
                contentCol.add(inline).left();
            }else{
                if(hasTitle){
                    Label tLbl = contentCol.add("[#" + sevColor + "]" + entry.title + "[]", Styles.smallOutlineLabel).left().padBottom(2f).get();
                    tLbl.setFontScale(wScale);
                    tLbl.touchable = Touchable.disabled;
                    contentCol.row();
                }
                int cols = computeEqualGridColumns(entry.metricChips.size, maxChipPx, maxPx);
                float colW = availW / cols;
                Table grid = new Table();
                grid.left();
                for(int i = 0; i < entry.metricChips.size; i++){
                    SidebarAlerts.MetricChip chip = entry.metricChips.get(i);
                    if(chip == null) continue;
                    Table chipTbl = new Table();
                    chipTbl.left();
                    if(chip.icon != null && chip.icon.found()){
                        chipTbl.add(createFittedIconElement(chip.icon, null, Color.white, 15f * wScale)).size(iconSlot).padRight(iconGap);
                    }
                    Label valLbl = chipTbl.add(chip.text, Styles.smallOutlineLabel).color(chip.atCap ? Pal.accent : Color.white).left().get();
                    valLbl.setFontScale(wScale);
                    valLbl.touchable = Touchable.disabled;
                    grid.add(chipTbl).width(colW).left().padBottom(i + cols < entry.metricChips.size ? 2f : 0f);
                    if((i + 1) % cols == 0 && i < entry.metricChips.size - 1){
                        grid.row();
                    }
                }
                contentCol.add(grid).width(availW).left();
            }
            row.add(contentCol).growX().minWidth(0f).left();
        }else if(showItemIcons){
            Seq<mindustry.type.Item> validItems = new Seq<>();
            for(int i = 0; i < entry.items.size; i++){
                mindustry.type.Item it = entry.items.get(i);
                if(it != null && it.uiIcon != null && it.uiIcon.found()) validItems.add(it);
            }
            float maxPx = Scl.scl(availW);
            float iconSlot = 14f * wScale;
            float cellPx = Scl.scl(iconSlot + 4f);
            float iconsNeedPx = validItems.size * cellPx + Scl.scl(6f);
            boolean fitsOneLine = validItems.size <= 1 && measureSmallTextWidth(entry.title, wScale) + iconsNeedPx <= maxPx;
            Table col = new Table();
            col.left();
            if(fitsOneLine){
                Table inline = new Table();
                inline.left();
                Label tLbl = inline.add(entry.title, Styles.smallOutlineLabel).color(sevColor).left().padRight(6f).get();
                tLbl.setFontScale(wScale);
                tLbl.touchable = Touchable.disabled;
                for(int i = 0; i < validItems.size; i++){
                    inline.add(createFittedIconElement(validItems.get(i).uiIcon, null, Color.white, 13f * wScale)).size(iconSlot);
                }
                col.add(inline).left();
            }else{
                Label tLbl = col.add(entry.title, Styles.smallOutlineLabel).color(sevColor).left().padBottom(2f).get();
                tLbl.setFontScale(wScale);
                tLbl.touchable = Touchable.disabled;
                col.row();
                int cols = computeEqualGridColumns(validItems.size, cellPx, maxPx);
                float colW = availW / cols;
                Table grid = new Table();
                grid.left();
                for(int i = 0; i < validItems.size; i++){
                    grid.add(createFittedIconElement(validItems.get(i).uiIcon, null, Color.white, 13f * wScale))
                        .size(iconSlot).width(colW).left().padBottom(i + cols < validItems.size ? 2f : 0f);
                    if((i + 1) % cols == 0 && i < validItems.size - 1){
                        grid.row();
                    }
                }
                col.add(grid).width(availW).left();
            }
            row.add(col).growX().minWidth(0f).left();
        }else{
            Color titleColor = resolveAlertTitleColor(entry, sevColor);
            Seq<String> packed = packAlertLines(entry.title, entry.detail, titleColor.toString(), Scl.scl(availW), s -> measureSmallTextWidth(s, wScale));
            Table textCol = new Table();
            textCol.left();
            for(int i = 0; i < packed.size; i++){
                Label lbl = textCol.add(packed.get(i), Styles.smallOutlineLabel).wrap().width(availW).left().get();
                lbl.setFontScale(wScale);
                lbl.touchable = Touchable.disabled;
                if(i < packed.size - 1){
                    textCol.row();
                }
            }
            row.add(textCol).growX().minWidth(0f).left();
        }

        if(hasClose){
            ImageButton.ImageButtonStyle closeStyle = new ImageButton.ImageButtonStyle();
            closeStyle.imageUp = Icon.cancelSmall;
            closeStyle.imageUpColor = new Color(0.75f, 0.78f, 0.84f, 0.55f);
            closeStyle.imageOverColor = Color.scarlet;
            closeStyle.imageDownColor = Color.white;
            ImageButton closeBtn = new ImageButton(closeStyle);
            closeBtn.resizeImage(12f);
            closeBtn.clicked(() -> {
                if(Sounds.uiButton != null) Sounds.uiButton.play();
                alerts.dismiss(entry.id);
            });
            closeBtnRef[0] = closeBtn;
            row.add(closeBtn).size(18f).top().padLeft(4f).right();
        }

        if(interactive || clickableLocation){
            ClickListener click = new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    ImageButton cb = closeBtnRef[0];
                    if(cb != null && event.targetActor != null && event.targetActor.isDescendantOf(cb)) return;
                    if(entry.hasLocation && control != null && control.input != null){
                        if(Sounds.uiButton != null) Sounds.uiButton.play();
                        control.input.panCamera(Tmp.v1.set(entry.worldX, entry.worldY));
                    }
                }
            };
            rowClickRef[0] = click;
            row.addListener(click);
        }
        return row;
    }

    private Table buildAlertCard(SidebarAlerts.AlertEntry entry, boolean interactive){
        final ClickListener[] cardClickRef = new ClickListener[1];
        final ImageButton[] closeBtnRef = new ImageButton[1];
        boolean clickableLocation = entry.hasLocation;
        Color sevColor = alertSeverityColor(entry.severity);

        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(6f);
                float flashP = entry.flashProgress(Time.millis());
                ClickListener cl = cardClickRef[0];
                ImageButton cb = closeBtnRef[0];
                boolean closeActive = cb != null && (cb.isOver() || cb.isPressed());
                boolean hovered = clickableLocation && cl != null && cl.isOver() && !closeActive;
                boolean pressed = clickableLocation && cl != null && cl.isPressed() && !closeActive;

                Color borderCol = flashP >= 0f
                    ? Tmp.c2.set(sevColor).lerp(Color.white, 0.45f * Mathf.sin(flashP * Mathf.PI))
                    : Tmp.c2.set(sevColor);
                if(pressed){
                    borderCol = Tmp.c3.set(borderCol).lerp(Color.white, 0.60f);
                }else if(hovered){
                    borderCol = Tmp.c3.set(borderCol).lerp(Color.white, 0.32f);
                }

                if(interactive){
                    if(pressed){
                        Draw.color(Tmp.c4.set(sevColor).lerp(Color.white, 0.25f), 0.28f * parentAlpha);
                    }else if(hovered){
                        Draw.color(0.14f, 0.17f, 0.23f, 0.94f * parentAlpha);
                    }else{
                        Draw.color(0.02f, 0.025f, 0.035f, 0.80f * parentAlpha);
                    }
                    fillOctagonRect(x, y, width, height, cut);
                    if(flashP >= 0f){
                        float inset = Scl.scl(1.5f);
                        if(clipBegin(x + inset, y + inset, width - inset * 2f, height - inset * 2f)){
                            drawAlertFlashSweep(x + inset, y + inset, width - inset * 2f, height - inset * 2f, sevColor, flashP, parentAlpha);
                            clipEnd();
                        }
                    }
                    Draw.color(borderCol, (pressed || hovered ? 1f : 0.92f) * parentAlpha);
                    strokeOctagonRect(x, y, width, height, cut, Scl.scl(2f));
                }else{
                    float pad = Scl.scl(2f);
                    if(pressed){
                        Draw.color(Tmp.c4.set(sevColor).lerp(Color.white, 0.25f), 0.32f * parentAlpha);
                        fillOctagonRect(x + pad, y + pad, width - pad * 2f, height - pad * 2f, cut);
                    }else if(hovered){
                        Draw.color(0.20f, 0.24f, 0.32f, 0.62f * parentAlpha);
                        fillOctagonRect(x + pad, y + pad, width - pad * 2f, height - pad * 2f, cut);
                    }
                    if(flashP >= 0f){
                        float inset = Scl.scl(3f);
                        if(clipBegin(x + inset, y + inset, width - inset * 2f, height - inset * 2f)){
                            drawAlertFlashSweep(x + inset, y + inset, width - inset * 2f, height - inset * 2f, sevColor, flashP, parentAlpha);
                            clipEnd();
                        }
                    }
                    Draw.color(borderCol, (pressed || hovered ? 1f : 0.92f) * parentAlpha);
                    strokeOctagonRect(x + pad, y + pad, width - pad * 2f, height - pad * 2f, cut, Scl.scl(2f));
                }
                Draw.reset();
            }
        };
        if(!interactive){
            card.update(() -> card.color.a = entry.collapsedAlpha());
        }
        card.touchable = interactive ? Touchable.enabled : collapsedAlertTouchable(clickableLocation);
        card.left().margin(6f, 10f, 6f, 8f);

        if(usesSpriteAlertIcon(entry)){
            card.image(entry.icon).scaling(Scaling.fit).size(20f).padRight(7f);
        }else{
            Drawable icon = resolveAlertFallbackIcon(entry);
            Color tint = entry.iconTint != null ? entry.iconTint : sevColor;
            card.image(icon != null ? icon : Icon.warning).color(tint).scaling(Scaling.fit).size(18f).padRight(7f);
        }

        boolean showItemIcons = false;
        if(entry.kind == SidebarAlerts.AlertKind.coreItemEmpty && !entry.items.isEmpty()){
            for(int i = 0; i < entry.items.size; i++){
                mindustry.type.Item it = entry.items.get(i);
                if(it != null && it.uiIcon != null && it.uiIcon.found()){
                    showItemIcons = true;
                    break;
                }
            }
        }
        boolean hasDetailText = entry.detail != null && !entry.detail.isEmpty();

        Table textCol = new Table();
        textCol.left();
        var headerCell = textCol.table(headerRow -> {
            headerRow.left();
            headerRow.add(entry.title, Styles.smallOutlineLabel)
                .color(sevColor)
                .left().ellipsis(true).growX().minWidth(0f);
            headerRow.label(() -> SidebarAlerts.formatAgo(Time.timeSinceMillis(entry.triggeredMillis)))
                .style(Styles.smallLabel).color(Color.lightGray).right().padLeft(6f);
        }).growX().left();
        if(showItemIcons){
            headerCell.row();
            textCol.table(iconsRow -> {
                iconsRow.left();
                int shown = 0;
                for(int i = 0; i < entry.items.size && shown < 8; i++){
                    mindustry.type.Item it = entry.items.get(i);
                    if(it != null && it.uiIcon != null && it.uiIcon.found()){
                        iconsRow.image(it.uiIcon).scaling(Scaling.fit).size(15f).padRight(3f);
                        shown++;
                    }
                }
                int remaining = entry.items.size - shown;
                if(remaining > 0){
                    iconsRow.add("+" + remaining, Styles.smallLabel).color(Color.lightGray).left().padLeft(1f);
                }
            }).left().padTop(2f);
        }else if(hasDetailText){
            headerCell.row();
            textCol.add(entry.detail, Styles.smallLabel).color(Color.lightGray).left().ellipsis(true).growX().minWidth(0f);
        }
        card.add(textCol).growX().minWidth(0f).left();

        if(interactive){
            if(!entry.persistentState || entry.kind == SidebarAlerts.AlertKind.coreItemEmpty){
                ImageButton.ImageButtonStyle closeStyle = new ImageButton.ImageButtonStyle();
                closeStyle.imageUp = Icon.cancelSmall;
                closeStyle.imageUpColor = Color.lightGray;
                closeStyle.imageOverColor = Color.white;
                closeStyle.imageDownColor = Pal.accent;
                ImageButton closeBtn = new ImageButton(closeStyle);
                closeBtn.resizeImage(14f);
                closeBtn.clicked(() -> {
                    if(Sounds.uiButton != null) Sounds.uiButton.play();
                    alerts.dismiss(entry.id);
                });
                closeBtnRef[0] = closeBtn;
                card.add(closeBtn).size(20f).padLeft(4f).right();
            }
        }

        if(interactive || clickableLocation){
            ClickListener click = new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    ImageButton cb = closeBtnRef[0];
                    if(cb != null && event.targetActor != null && event.targetActor.isDescendantOf(cb)) return;
                    if(entry.hasLocation && control != null && control.input != null){
                        if(Sounds.uiButton != null) Sounds.uiButton.play();
                        control.input.panCamera(Tmp.v1.set(entry.worldX, entry.worldY));
                    }
                }
            };
            cardClickRef[0] = click;
            card.addListener(click);
        }
        return card;
    }

    private Table buildTranslationSubBlock(String text, Color barColor, Color iconColor, float maxWidth, @Nullable Floatp alphaSupplier){
        Table sub = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float a = alphaSupplier != null ? alphaSupplier.get() : parentAlpha;
                Draw.color(barColor.r, barColor.g, barColor.b, 0.11f * a);
                Fill.crect(x, y, width, height);
                Draw.color(barColor, 0.90f * a);
                Fill.crect(x, y, Scl.scl(2f), height);
                Draw.reset();
            }
        };
        sub.touchable = Touchable.disabled;
        sub.left().margin(2f, 7f, 2f, 5f);

        Image earth = sub.image(Icon.planetSmall).scaling(Scaling.fit).size(13f).color(iconColor).top().padTop(2f).padRight(5f).get();
        Label lbl = sub.add(text, Styles.smallLabel).wrap().width(maxWidth - 26f).left().get();
        if(alphaSupplier != null){
            sub.update(() -> {
                float a = alphaSupplier.get();
                earth.color.a = a;
                lbl.color.a = a;
            });
        }
        return sub;
    }

    private void toggleOrTranslateChatMessage(String rawMsg, String targetLang){
        if(Sounds.uiButton != null) Sounds.uiButton.play();
        String cacheKey = ChatTranslator.cacheKeyForIncoming(rawMsg, targetLang);
        ChatTranslator.TranslationRecord existing = ChatTranslator.getCachedIncoming(rawMsg, targetLang);
        if(existing != null && !existing.error){
            if(hiddenTranslationKeys.contains(cacheKey)){
                hiddenTranslationKeys.remove(cacheKey);
            }else{
                hiddenTranslationKeys.add(cacheKey);
            }
            chatVersion++;
            collapsedFeedVersion++;
        }else{
            hiddenTranslationKeys.remove(cacheKey);
            ChatTranslator.translateIncomingAsync(rawMsg, targetLang, false, res -> {
                chatVersion++;
                collapsedFeedVersion++;
            });
            chatVersion++;
            collapsedFeedVersion++;
        }
    }

    private Table buildCollapsedChatRow(CollapsedChatEntry chat){
        float opacity = Core.settings.getInt("chatopacity", 100) / 100f;
        String targetLang = ChatTranslator.resolveTargetLanguage();

        final ClickListener[] clickRef = new ClickListener[1];
        Table line = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                ClickListener cl = clickRef[0];
                if(cl == null) return;
                float a = opacity * chat.alpha();
                if(a <= 0.01f) return;
                if(cl.isPressed()){
                    Draw.color(Pal.accent, 0.24f * a);
                    Fill.crect(x, y, width, height);
                    Draw.color(Pal.accent, 0.92f * a);
                    Fill.crect(x, y, Scl.scl(2f), height);
                    Draw.reset();
                }else if(cl.isOver()){
                    Draw.color(1f, 1f, 1f, 0.12f * a);
                    Fill.crect(x, y, width, height);
                    Draw.color(1f, 1f, 1f, 0.40f * a);
                    Fill.crect(x, y, Scl.scl(2f), height);
                    Draw.reset();
                }
            }
        };
        line.touchable = chat.alpha() > 0.05f ? Touchable.enabled : Touchable.disabled;
        line.update(() -> line.touchable = chat.alpha() > 0.05f ? Touchable.enabled : Touchable.disabled);
        line.margin(2f, 6f, 2f, 6f).left();

        ClickListener click = new ClickListener(){
            @Override
            public void clicked(InputEvent event, float x, float y){
                chat.remainingSec = Math.max(chat.remainingSec, 6f);
                toggleOrTranslateChatMessage(chat.message, targetLang);
            }
        };
        clickRef[0] = click;
        line.addListener(click);

        populateChatMessageContent(line, chat.message, targetLang, DRAWER_WIDTH - 16f, () -> opacity * chat.alpha());
        return line;
    }

    private void syncCollapsedFeedPreview(){
        if(ui != null && ui.chatfrag != null && !expanded && openAnim < 0.05f){
            ui.chatfrag.decayFadeTime(Time.delta);
        }
        if(collapsedFeedHost == null) return;

        if(expanded || openAnim >= 0.05f || (!alerts.hasVisibleCollapsed() && collapsedChats.isEmpty())){
            if(lastRenderedFeedChatVersion != 0 || lastRenderedFeedAlertsVersion != 0){
                lastRenderedFeedChatVersion = 0;
                lastRenderedFeedAlertsVersion = 0;
                lastRenderedFeedServerVersion = -1;
                renderedFeedItems.clear();
                collapsedFeedHost.clearChildren();
            }
            return;
        }

        float bodyH = bodyRow != null && bodyRow.getHeight() > 1f ? bodyRow.getHeight() : Core.graphics.getHeight() * 0.75f;
        int alertsColVer = alerts.collapsedVersion();
        if(lastRenderedFeedChatVersion == collapsedFeedVersion
            && lastRenderedFeedAlertsVersion == alertsColVer
            && lastRenderedFeedServerVersion == serverOverlaysVersion
            && Math.abs(bodyH - lastRenderedBodyH) <= 4f){
            return;
        }

        float serverH = collapsedServerHost != null ? collapsedServerHost.getPrefHeight() : 0f;
        float availPx = Math.max(Scl.scl(80f), bodyH - Scl.scl(18f) - serverH);
        lastRenderedFeedChatVersion = collapsedFeedVersion;
        lastRenderedFeedAlertsVersion = alertsColVer;
        lastRenderedFeedServerVersion = serverOverlaysVersion;
        lastRenderedBodyH = bodyH;
        lastFeedAvailHeight = availPx;

        Seq<Object> merged = buildMergedFeedChronological();
        Seq<Object> keptItems = new Seq<>();
        Seq<Table> keptWidgets = new Seq<>();
        FloatSeq keptHeights = new FloatSeq();
        float usedPx = 0f;

        for(int i = merged.size - 1; i >= 0; i--){
            Object item = merged.get(i);
            Table widget;
            float itemH;
            if(item instanceof SidebarAlerts.AlertEntry ae){
                widget = buildChatAlertRow(ae, false, DRAWER_WIDTH - 4f);
                widget.setWidth(Scl.scl(DRAWER_WIDTH - 4f));
                itemH = widget.getPrefHeight() + Scl.scl(2f);
            }else{
                widget = buildCollapsedChatRow((CollapsedChatEntry)item);
                widget.setWidth(Scl.scl(DRAWER_WIDTH - 4f));
                itemH = widget.getPrefHeight();
            }

            if(keptItems.isEmpty()){
                // Always keep the newest item visible on screen
                keptItems.add(item);
                keptWidgets.add(widget);
                keptHeights.add(itemH);
                usedPx += itemH;
            }else if(usedPx + itemH <= availPx){
                keptItems.add(item);
                keptWidgets.add(widget);
                keptHeights.add(itemH);
                usedPx += itemH;
            }else if(item instanceof SidebarAlerts.AlertEntry){
                // Evict oldest kept chat (except the very latest item) if needed to keep active alerts visible
                boolean evicted = false;
                while(usedPx + itemH > availPx){
                    int oldestChatIdx = -1;
                    for(int j = keptItems.size - 1; j >= 1; j--){
                        if(keptItems.get(j) instanceof CollapsedChatEntry){
                            oldestChatIdx = j;
                            break;
                        }
                    }
                    if(oldestChatIdx == -1) break;
                    usedPx -= keptHeights.get(oldestChatIdx);
                    keptItems.remove(oldestChatIdx);
                    keptWidgets.remove(oldestChatIdx);
                    keptHeights.removeIndex(oldestChatIdx);
                    evicted = true;
                }
                if(evicted && usedPx + itemH <= availPx){
                    keptItems.add(item);
                    keptWidgets.add(widget);
                    keptHeights.add(itemH);
                    usedPx += itemH;
                }
            }else{
                break;
            }
        }

        collapsedFeedHost.clearChildren();
        renderedFeedItems.clear();
        for(int i = keptItems.size - 1; i >= 0; i--){
            Object item = keptItems.get(i);
            Table widget = keptWidgets.get(i);
            renderedFeedItems.add(item);
            collapsedFeedHost.add(widget).width(DRAWER_WIDTH - 4f).left().padBottom(item instanceof SidebarAlerts.AlertEntry ? 2f : 0f).row();
        }
    }

    private static @Nullable SidebarAlerts.AlertKind builtInAlertKind(WatcherRules.TriggerType tt){
        return switch(tt){
            case builtinCoreAttack -> SidebarAlerts.AlertKind.coreAttack;
            case builtinPowerDeficit -> SidebarAlerts.AlertKind.powerDeficit;
            case builtinCoreItemEmpty -> SidebarAlerts.AlertKind.coreItemEmpty;
            case builtinReactorExplosion -> SidebarAlerts.AlertKind.reactorExplosion;
            case builtinBlocksDestroyed -> SidebarAlerts.AlertKind.blocksDestroyed;
            case builtinPlayerPing -> SidebarAlerts.AlertKind.playerPing;
            case builtinServerOverlayBlocked -> SidebarAlerts.AlertKind.serverOverlayBlocked;
            case builtinEffectDedupEmergency -> SidebarAlerts.AlertKind.effectDedupEmergency;
            default -> null;
        };
    }

    private static Drawable resolveRuleFallbackIcon(WatcherRules.TriggerType tt){
        return switch(tt){
            case builtinCoreAttack -> Icon.home;
            case unitCount -> Icon.units;
            case builtinPowerDeficit, powerBatteryPct, powerNetRate, powerSatisfactionPct -> Icon.power;
            case builtinCoreItemEmpty, coreItemAmount, coreItemRate -> Icon.box;
            case builtinReactorExplosion, reactorDanger, mpDangerousReactor, builtinEffectDedupEmergency -> Icon.warning;
            case builtinBlocksDestroyed, turretNoAmmo, mpMassDeconstruct -> Icon.defense;
            case builtinPlayerPing -> PING_DIAMOND_ICON;
            case builtinServerOverlayBlocked -> Icon.eyeOff;
            case chatKeyword -> Icon.chat;
            case waveReached, waveTimer -> Icon.play;
            case mpWatchedPlayer, mpSuspiciousTamper -> Icon.eye;
        };
    }

    private Table buildWatcherRuleCard(WatcherRules.WatcherRule rule){
        final ClickListener[] clickRef = new ClickListener[1];
        final Element[] btnRefs = new Element[1];
        boolean systemOnly = rule.triggerType.isSystemOnly();
        boolean isTracker = rule.isAlwaysTracker();
        boolean isActive = !isTracker && rule.enabled && rule.triggered && !rule.triggerType.discreteEvent;
        Color sevCol = alertSeverityColor(rule.notifySeverity);
        Color stripeCol = !rule.enabled ? Color.gray : (isTracker ? infoAlertColor : (isActive ? sevCol : new Color(0.45f, 0.82f, 0.56f, 1f)));

        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                ClickListener cl = clickRef[0];
                boolean onBtn = WatcherRuleDialog.isChamferButtonHot(btnRefs[0]);
                boolean hovered = !systemOnly && cl != null && cl.isOver() && !onBtn;
                boolean pressed = !systemOnly && cl != null && cl.isPressed() && !onBtn;

                if(pressed){
                    Draw.color(Tmp.c1.set(stripeCol).lerp(Color.white, 0.25f), 0.26f * parentAlpha);
                }else if(hovered){
                    Draw.color(0.14f, 0.17f, 0.23f, 0.92f * parentAlpha);
                }else{
                    Draw.color(0.03f, 0.035f, 0.05f, (rule.enabled ? 0.82f : 0.52f) * parentAlpha);
                }
                fillOctagonRect(x, y, width, height, cut);
                Draw.color(stripeCol, (rule.enabled ? 0.95f : 0.45f) * parentAlpha);
                Fill.crect(x, y + cut * 0.5f, Scl.scl(3f), Math.max(0f, height - cut));
                Draw.color(pressed ? Color.white : (hovered ? Tmp.c2.set(stripeCol).lerp(Color.white, 0.35f) : stripeCol),
                    (isActive ? 0.95f : (rule.enabled ? 0.45f : 0.22f)) * parentAlpha);
                strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.5f));
                Draw.reset();
            }
        };
        card.touchable = Touchable.enabled;
        card.left().margin(systemOnly ? 4f : 6f, 8f, systemOnly ? 4f : 6f, 10f);

        if(!systemOnly){
            TextureRegion sprite = rule.resolveSpriteIcon();
            if(sprite != null && sprite.found()){
                card.add(createFittedIconElement(sprite, null, new Color(1f, 1f, 1f, rule.enabled ? 1f : 0.48f), 18f)).size(20f).padRight(8f);
            }else{
                Drawable fallback = resolveRuleFallbackIcon(rule.triggerType);
                Color tint = !rule.enabled ? Color.gray : (isActive ? sevCol : Color.lightGray);
                card.add(createFittedIconElement(null, fallback, tint, 17f)).size(20f).padRight(8f);
            }
        }

        Table textCol = new Table();
        textCol.left();
        String baseName = rule.name == null || rule.name.isEmpty() ? rule.triggerType.label : rule.name;
        boolean overridden = !systemOnly && rule.enabled != rule.defaultEnabled;
        String overrideTag = overridden ? (" [lightgray](def " + (rule.defaultEnabled ? "ON" : "OFF") + ")[]") : "";
        String nameLabel = (rule.enabled ? "" : "[gray]") + baseName
            + (rule.sessionOnly ? " [lightgray](session)[]" : "")
            + overrideTag
            + (rule.enabled && isTracker ? " [#6ee7b7]LIVE[]" : (isActive ? " [#" + sevCol + "]ACTIVE[]" : ""));
        textCol.add(nameLabel, systemOnly ? Styles.smallLabel : Styles.smallOutlineLabel).left().ellipsis(true).growX().minWidth(0f).row();
        if(!systemOnly){
            textCol.add("[lightgray]" + rule.conditionSummaryText() + "[]", Styles.smallLabel).left().ellipsis(true).growX().minWidth(0f);
        }
        card.add(textCol).growX().minWidth(0f).left();

        Color onGreen = new Color(0.42f, 0.84f, 0.56f, 1f);
        Color toggleAccent = overridden ? Pal.accent : onGreen;
        Table toggleBtn = WatcherRuleDialog.createChamferButton(
            () -> (rule.enabled ? "ON" : "OFF") + (!systemOnly && rule.enabled != rule.defaultEnabled ? "*" : ""),
            toggleAccent,
            () -> rule.enabled || (!systemOnly && rule.enabled != rule.defaultEnabled),
            () -> {
                rule.enabled = !rule.enabled;
                if(!rule.enabled){
                    if(rule.builtIn){
                        alerts.removeAlertsForKind(builtInAlertKind(rule.triggerType));
                    }else{
                        rule.triggered = false;
                        alerts.removeCustomStateAlert(rule.id);
                    }
                }
                if(systemOnly){
                    rule.defaultEnabled = rule.enabled;
                    alerts.rules.save();
                }else{
                    alerts.rules.bumpVersion();
                }
                lastAlertsRulesVersion = -1;
                chatVersion++;
            }
        );
        toggleBtn.addListener(new Tooltip(t -> t.label(() -> systemOnly
            ? "Toggle system watcher"
            : ("This match only (Default: " + (rule.defaultEnabled ? "ON" : "OFF") + ")")
        ).style(Styles.outlineLabel)));
        btnRefs[0] = toggleBtn;
        card.add(toggleBtn).height(systemOnly ? 22f : 24f).minWidth(46f).padLeft(6f).right();

        if(!systemOnly){
            ClickListener click = new ClickListener(){
                @Override
                public void clicked(InputEvent event, float x, float y){
                    if(btnRefs[0] != null && event.targetActor != null && event.targetActor.isDescendantOf(btnRefs[0])){
                        return;
                    }
                    if(Sounds.uiButton != null) Sounds.uiButton.play();
                    new WatcherRuleDialog(alerts.rules, alerts, rule, () -> {
                        lastAlertsRulesVersion = -1;
                        chatVersion++;
                    }).show();
                }
            };
            clickRef[0] = click;
            card.addListener(click);
        }
        return card;
    }

    private void syncAlertsContent(){
        alerts.rules.ensureLoaded();
        int rVer = alerts.rules.version();
        int aVer = alerts.version();
        if((lastAlertsRulesVersion == rVer && lastAlertsVersion == aVer) || alertsList == null) return;
        lastAlertsRulesVersion = rVer;
        lastAlertsVersion = aVer;

        float prevScrollY = alertsScroll != null ? alertsScroll.getScrollY() : 0f;
        alertsList.clearChildren();

        Seq<WatcherRules.WatcherRule> allRules = alerts.rules.rules;
        boolean hasCustom = allRules.contains(r -> !r.builtIn);
        if(hasCustom){
            alertsList.add("[accent]Custom Watchers[]", Styles.smallOutlineLabel).left().padTop(2f).padBottom(3f).row();
            for(int i = 0; i < allRules.size; i++){
                WatcherRules.WatcherRule r = allRules.get(i);
                if(!r.builtIn){
                    alertsList.add(buildWatcherRuleCard(r)).width(DRAWER_WIDTH - 16f).left().padBottom(4f).row();
                }
            }
        }

        alertsList.add("[lightgray]Built-in Watchers[]", Styles.smallOutlineLabel).left().padTop(hasCustom ? 6f : 2f).padBottom(3f).row();
        int sysCount = 0;
        for(int i = 0; i < allRules.size; i++){
            WatcherRules.WatcherRule r = allRules.get(i);
            if(r.builtIn){
                if(r.triggerType.isSystemOnly()){
                    sysCount++;
                }else{
                    alertsList.add(buildWatcherRuleCard(r)).width(DRAWER_WIDTH - 16f).left().padBottom(4f).row();
                }
            }
        }

        if(sysCount > 0){
            final int totalSys = sysCount;
            Table sysHeader = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    if(hasMouse()){
                        Draw.color(1f, 1f, 1f, 0.06f * parentAlpha);
                        Fill.crect(x, y, width, height);
                        Draw.reset();
                    }
                }
            };
            sysHeader.touchable = Touchable.enabled;
            sysHeader.left().margin(4f, 4f, 4f, 4f);
            String arrow = systemWatchersExpanded ? "\u25BE" : "\u25B8";
            sysHeader.add("[lightgray]" + arrow + " System (" + totalSys + ")[]", Styles.smallOutlineLabel).left().growX();
            sysHeader.add("[gray]toggle only[]", Styles.smallLabel).right();
            sysHeader.clicked(() -> {
                if(Sounds.uiButton != null) Sounds.uiButton.play();
                systemWatchersExpanded = !systemWatchersExpanded;
                lastAlertsRulesVersion = -1;
            });
            alertsList.add(sysHeader).width(DRAWER_WIDTH - 16f).left().padTop(6f).padBottom(2f).row();

            if(systemWatchersExpanded){
                for(int i = 0; i < allRules.size; i++){
                    WatcherRules.WatcherRule r = allRules.get(i);
                    if(r.builtIn && r.triggerType.isSystemOnly()){
                        alertsList.add(buildWatcherRuleCard(r)).width(DRAWER_WIDTH - 16f).left().padBottom(3f).row();
                    }
                }
            }
        }

        if(alertsScroll != null){
            Time.runTask(0f, () -> {
                if(alertsScroll != null){
                    alertsScroll.layout();
                    alertsScroll.setScrollY(prevScrollY);
                    alertsScroll.updateVisualScroll();
                }
            });
        }
    }

    private void syncSnapshotsContent(){
        rebuildSnapshotsList(false, true);
    }

    private void rebuildSnapshotsList(boolean force, boolean allowAutoFollow){
        if(snapshotsList == null || control == null || control.snapshots == null) return;
        int curVersion = control.snapshots.version();
        if(!force && lastSnapshotsVersion == curVersion) return;
        lastSnapshotsVersion = curVersion;

        Seq<SnapshotEntry> entries = control.snapshots.getEntries();
        boolean countChanged = entries.size != lastSnapshotsCount;
        lastSnapshotsCount = entries.size;
        if(expandedSnapshotId != null && !entries.contains(e -> expandedSnapshotId.equals(e.id))){
            expandedSnapshotId = null;
        }

        boolean follow = allowAutoFollow && countChanged && isAtBottom(snapshotsScroll);
        float prevScrollY = snapshotsScroll != null ? snapshotsScroll.getScrollY() : 0f;
        snapshotsList.clearChildren();

        int liveIdx = control.snapshots.getCurrentInsertionIndex();
        TextureRegion def = Core.atlas.find("nomap");

        for(int i = 0; i <= entries.size; i++){
            if(i == liveIdx){
                snapshotsList.add(buildLiveSnapshotCard(def)).width(DRAWER_WIDTH - 18f).left().padBottom(5f).row();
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
                snapshotsScroll,
                () -> {
                    if(entry.id.equals(expandedSnapshotId)){
                        expandedSnapshotId = null;
                    }
                    snapshotExpandAnims.remove(entry.id, 0f);
                }
            );
            snapshotsList.add(card).width(DRAWER_WIDTH - 18f).left().padBottom(5f).row();
        }
        if(entries.isEmpty()){
            snapshotsList.add("[lightgray]No saved snapshots yet.\nUse Take Snapshot below or wait for auto-save.[]", Styles.smallLabel)
                .wrap().width(DRAWER_WIDTH - 24f).pad(8f).left().row();
        }
        if(follow && snapshotsScroll != null){
            Time.runTask(0f, () -> scrollToBottom(snapshotsScroll));
        }else if(snapshotsScroll != null){
            Time.runTask(0f, () -> {
                if(snapshotsScroll != null){
                    snapshotsScroll.layout();
                    snapshotsScroll.setScrollY(Mathf.clamp(prevScrollY, 0f, snapshotsScroll.getMaxY()));
                    snapshotsScroll.updateVisualScroll();
                }
            });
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
                if(state != null && state.gameOver) return "[scarlet]Game Over \u2014 Paused[]";
                SnapshotEntry anchor = control != null && control.snapshots != null ? control.snapshots.getCurrentAnchorEntry() : null;
                String prefix = anchor != null ? ("[lightgray]From W" + anchor.wave + " \u2022 ") : "[lightgray]";
                if(state != null && state.isPaused()){
                    return prefix + "Paused[]";
                }
                float sec = control != null && control.snapshots != null ? control.snapshots.secondsUntilNextAuto() : 0f;
                return prefix + "Next " + SnapshotsDialog.formatCountdown(sec) + "[]";
            }).style(Styles.smallLabel).growX().left();

            bottomRow.add(SnapshotsDialog.createSnapshotIconButton(
                () -> Icon.save,
                34f, 20f,
                () -> Color.white,
                () -> Color.white,
                () -> false,
                () -> control == null || control.snapshots == null || !control.snapshots.canTakeSnapshot(),
                () -> "Take Snapshot Now",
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

    private void syncConsoleContent(){
        if(lastConsoleVersion == consoleVersion || consoleMessagesList == null || ui == null || ui.consolefrag == null) return;
        lastConsoleVersion = consoleVersion;

        boolean follow = consoleAutoScroll;
        float prevScrollY = consoleScroll != null ? consoleScroll.getScrollY() : 0f;

        consoleMessagesList.clearChildren();
        Seq<String> msgs = ui.consolefrag.getMessages();
        if(msgs.isEmpty()){
            consoleMessagesList.add("[lightgray]JS Console ready. Type an expression below.[]", Styles.smallLabel).wrap().width(DRAWER_WIDTH - 24f).left();
            return;
        }

        for(int i = msgs.size - 1; i >= 0; i--){
            consoleMessagesList.add(msgs.get(i), Styles.smallLabel).wrap().width(DRAWER_WIDTH - 24f).left().padBottom(3f);
            consoleMessagesList.row();
        }
        if(follow){
            consolePendingBelow = 0;
            scheduleConsoleScrollBottom();
        }else if(consoleScroll != null){
            Time.runTask(0f, () -> {
                if(consoleScroll != null){
                    consoleScroll.layout();
                    consoleScroll.setScrollY(prevScrollY);
                    consoleScroll.updateVisualScroll();
                }
            });
        }
    }

    private void updateWatchlist(){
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

    private void rebuildStickersList(){
        if(stickersList == null) return;
        stickersList.clearChildren();

        if(watchlist.isEmpty()){
            stickersList.add("[lightgray]Drag Alt+LMB onto the left sidebar to pin buildings or units. Drag stickers to rearrange or drag outside to remove.[]", Styles.smallLabel)
                .wrap().width(DRAWER_WIDTH - 24f).pad(8f).left();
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

            stickersList.add(card).width(DRAWER_WIDTH - 18f).left().padBottom(6f).row();
        }
    }

    boolean isInStickersList(@Nullable Element elem){
        return elem != null && stickersList != null && elem.isDescendantOf(stickersList);
    }

    void setPendingStickerClick(@Nullable Runnable action){
        stickerClickAction = action;
    }

    boolean isStickerPressedNotDragging(){
        return stickerPressed && !draggingSticker;
    }

    private void resetStickerDragState(){
        stickerPressed = false;
        draggingSticker = false;
        draggedEntry = null;
        stickerClickAction = null;
    }

    private int computeStickerDropIndex(WatchlistEntry dragged, float stageY){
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

    private void updateStickerDragOffsets(){
        int oldIdx = (draggingSticker && draggedEntry != null) ? watchlist.indexOf(draggedEntry, true) : -1;
        if(oldIdx >= 0 && draggedEntry.card != null){
            float dragH = draggedEntry.card.getHeight() + Scl.scl(6f);
            boolean inside = isPointOverSidebar(stickerDragStageX, stickerDragStageY);
            int dropSlot = inside ? computeStickerDropIndex(draggedEntry, stickerDragStageY) : -1;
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

    private void reorderWatchlistEntry(WatchlistEntry entry, int dropSlot){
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
        rebuildStickersList();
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

    private class SidebarStickerCard extends Table{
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
                    resetStickerDragState();
                    if(wasDragging){
                        if(!isPointOverSidebar(releaseX, releaseY)){
                            removeWatchlistEntry(entry);
                        }else{
                            int dropSlot = computeStickerDropIndex(entry, releaseY);
                            reorderWatchlistEntry(entry, dropSlot);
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

    public void addWatchlistTarget(@Nullable Displayable target, int unitId){
        if(!PlacementFragment.isLockableTarget(target)) return;
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry existing = watchlist.get(i);
            if(existing.target == target && existing.unitId == unitId){
                openTab(TabId.stickers, false);
                return;
            }
        }
        watchlist.add(new WatchlistEntry(target, unitId));
        rebuildStickersList();
        openTab(TabId.stickers, false);
        Time.runTask(0f, () -> scrollToBottom(stickersScroll));
    }

    private void removeWatchlistEntry(WatchlistEntry entry){
        if(draggedEntry == entry){
            resetStickerDragState();
        }
        if(control != null && control.input != null && control.input.spectating == entry.target){
            control.input.spectating = null;
        }
        watchlist.remove(entry, true);
        for(int i = 0; i < watchlist.size; i++){
            watchlist.get(i).visualOffsetY = 0f;
        }
        rebuildStickersList();
    }

    public void clearWatchlist(){
        resetStickerDragState();
        if(control != null && control.input != null && control.input.spectating != null){
            for(int i = 0; i < watchlist.size; i++){
                if(watchlist.get(i).target == control.input.spectating){
                    control.input.spectating = null;
                    break;
                }
            }
        }
        watchlist.clear();
        rebuildStickersList();
    }

    public boolean isWatchlistTargetActive(@Nullable Displayable target){
        if(target == null) return false;
        for(int i = 0; i < watchlist.size; i++){
            WatchlistEntry e = watchlist.get(i);
            if(e.target == target && !e.lost) return true;
        }
        return false;
    }

    public boolean hasAnyActiveWatchlistTarget(){
        for(int i = 0; i < watchlist.size; i++){
            if(!watchlist.get(i).lost) return true;
        }
        return false;
    }

    public boolean isPointOverSidebar(float stageX, float stageY){
        if(!visible) return false;
        if(isHoldingExternalSticker()){
            return isPointOverSidebarArea(stageX, stageY);
        }
        return (expanded && isPointOverActor(drawerWrap, stageX, stageY)) || isPointOverLeftEdge(stageX, stageY);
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
        if(id == TabId.chat && chatField != null){
            if(ui != null && ui.chatfrag != null){
                chatField.setText(ui.chatfrag.getModePrefix());
                chatField.setCursorPosition(chatField.getText().length());
            }
            scene.setKeyboardFocus(chatField);
            chatField.fireClick();
        }else if(id == TabId.console && consoleField != null && Core.settings.getBool("console", false)){
            Events.fire(Trigger.openConsole);
            scene.setKeyboardFocus(consoleField);
            consoleField.fireClick();
        }else if(id == TabId.schematics && schematicsSearchField != null){
            scene.setKeyboardFocus(schematicsSearchField);
            schematicsSearchField.setCursorPosition(schematicsSearchField.getText().length());
            schematicsSearchField.fireClick();
        }
    }

    private void openTabByEnter(TabId id){
        openedByEnter = true;
        enterSessionHovered = false;
        openTab(id, true);
    }

    public void collapseSidebar(){
        sendLangPopoverOpen = false;
        resetStickerDragState();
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
        if(focus != null && (focus == chatField || focus == consoleField || focus == schematicsSearchField)){
            scene.setKeyboardFocus(null);
            scene.setScrollFocus(null);
        }
    }

    public boolean isChatFocused(){
        return chatField != null && scene.getKeyboardFocus() == chatField;
    }

    public boolean isConsoleFocused(){
        return consoleField != null && scene.getKeyboardFocus() == consoleField;
    }

    public boolean isConsoleOpen(){
        return expanded && activeTab == TabId.console;
    }

    public boolean isAnyInputFocused(){
        return isChatFocused() || isConsoleFocused() || (schematicsSearchField != null && scene != null && scene.getKeyboardFocus() == schematicsSearchField);
    }

    public void toggleChatInput(){
        if(!isChatFocused()){
            if(!expanded){
                openTabByEnter(TabId.chat);
            }else{
                openTab(TabId.chat, true);
            }
        }else{
            String text = chatField.getText();
            String prefix = (ui != null && ui.chatfrag != null) ? ui.chatfrag.getModePrefix() : "";
            boolean empty = isSubmittedChatEmpty(text, prefix);
            chatField.setText("");
            if(ui != null && ui.chatfrag != null){
                ui.chatfrag.resetHistoryNav();
            }
            blurSidebarInputs();
            chatAutoScroll = true;
            chatPendingBelow = 0;
            scheduleChatScrollBottom();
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
        if(chatField != null){
            chatField.setText("");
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
        }else{
            String cmd = consoleField.getText();
            boolean empty = cmd == null || cmd.trim().isEmpty();
            consoleField.setText("");
            consoleAutoScroll = true;
            consolePendingBelow = 0;
            scheduleConsoleScrollBottom();
            if(!empty && ui != null && ui.consolefrag != null){
                ui.consolefrag.resetHistoryNav();
                ui.consolefrag.submitExternalCommand(cmd);
            }
            blurSidebarInputs();
            if(empty && openedByEnter && !pinned){
                collapseSidebar();
            }
        }
    }

    public void closeConsole(){
        if(consoleField != null){
            consoleField.setText("");
        }
        if(ui != null && ui.consolefrag != null){
            ui.consolefrag.resetHistoryNav();
        }
        blurSidebarInputs();
        if(!pinned && expanded && activeTab == TabId.console){
            collapseSidebar();
        }
    }

    public boolean handleEscape(){
        if(!ForkQoL.isLeftSidebarActive()) return false;
        if(sendLangPopoverOpen){
            sendLangPopoverOpen = false;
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
        if(schematicsSearchField != null && scene != null && scene.getKeyboardFocus() == schematicsSearchField){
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
        resetStickerDragState();
        clearServerOverlays();
        clearCollapsedChats();
        pinned = false;
        collapseSidebar();
        openAnim = 0f;
        applyDrawerWidth();
    }

    public void onChatMessageAdded(String message){
        long now = Time.millis();
        chatLogEntries.add(new CollapsedChatEntry(nextChatSeq++, now, message));
        chatVersion++;
        addCollapsedChat(message, now);
        if(!(expanded && activeTab == TabId.chat)){
            unreadChatCount++;
        }
        if(!chatAutoScroll){
            chatPendingBelow++;
        }
        alerts.onChatMessage(message);
        if(ForkQoL.chatAutoTranslate){
            String target = ChatTranslator.resolveTargetLanguage();
            if(ChatTranslator.shouldAutoTranslate(message, target)){
                ChatTranslator.translateIncomingAsync(message, target, true, res -> {
                    chatVersion++;
                    collapsedFeedVersion++;
                });
            }
        }
    }

    public void onChatCleared(){
        chatVersion++;
        unreadChatCount = 0;
        chatPendingBelow = 0;
        chatAutoScroll = true;
        hiddenTranslationKeys.clear();
        chatLogEntries.clear();
        clearCollapsedChats();
    }

    public void onConsoleChanged(){
        consoleVersion++;
        if(ui != null && ui.consolefrag != null && ui.consolefrag.getMessages().isEmpty()){
            consolePendingBelow = 0;
            consoleAutoScroll = true;
        }else if(!consoleAutoScroll){
            consolePendingBelow++;
        }
    }
}
