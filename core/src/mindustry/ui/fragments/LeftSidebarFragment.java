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
    private static final Color dividerColor = new Color(0.88f, 0.88f, 0.88f, 0.45f);
    public static final float EDGE_TRIGGER_WIDTH = 10f;
    public static final float HEADER_HEIGHT = 62f;
    public static final float HEADER_RIGHT_GAP = 38f;
    public static final float JUMP_BOTTOM_MIN_SIZE = 42f;
    public static final float HOVER_DWELL_SEC = 0.14f;
    public static final float STICKER_DWELL_SEC = 0.04f;
    public static final float LEAVE_GRACE_SEC = 0.25f;

    public enum TabId{
        chat("Chat", SidebarTools.ID_CHAT),
        alerts("Watcher", SidebarTools.ID_ALERTS),
        console("Console", SidebarTools.ID_CONSOLE),
        stickers("Stickers", SidebarTools.ID_STICKERS),
        snapshots("Rewind", SidebarTools.ID_SNAPSHOTS),
        schematics("Schematics", SidebarTools.ID_SCHEMATICS);

        public final String title;
        public final String toolId;

        TabId(String title, String toolId){
            this.title = title;
            this.toolId = toolId;
        }

        public String toolId(){
            return toolId;
        }

        public String localizedTitle(){
            return Core.bundle != null ? Core.bundle.get("sidebar.tab." + name(), title) : title;
        }

        public static @Nullable TabId fromToolId(@Nullable String id){
            if(id == null) return null;
            for(TabId t : values()){
                if(t.toolId.equals(id)) return t;
            }
            return null;
        }
    }

    private final class ToolHostEntry{
        final SidebarTools.ToolRecord record;
        final SidebarToolContext context;
        final Table page = new Table();
        boolean pageBuilt = false;
        boolean showingError = false;

        ToolHostEntry(SidebarTools.ToolRecord record){
            this.record = record;
            this.page.top().left();
            this.context = createToolContext(record.tool.id);
        }

        void ensureBuilt(){
            if(record.faulted){
                showErrorCard();
                return;
            }
            if(pageBuilt) return;
            pageBuilt = true;
            showingError = false;
            page.clearChildren();
            if(record.tool.pageBuilder != null){
                boolean ok = SidebarTools.runIsolated(record, "build", () -> record.tool.pageBuilder.get(page, context));
                if(!ok){
                    showErrorCard();
                }
            }
        }

        void showErrorCard(){
            if(showingError) return;
            showingError = true;
            SidebarToolUI.buildErrorCard(
                page,
                record.tool.resolveTitle(),
                record.faultStage != null ? record.faultStage : "runtime",
                record.lastError,
                () -> {
                    SidebarTools.setHiddenByUser(record.tool.id, true);
                    if(record.tool.id.equals(activeToolId)){
                        switchToolContent(SidebarTools.ID_CHAT);
                    }
                },
                () -> {
                    pageBuilt = false;
                    showingError = false;
                    SidebarTools.retryTool(record.tool.id);
                    ensureBuilt();
                    if(record.tool.id.equals(activeToolId)){
                        switchToolContent(record.tool.id);
                    }
                },
                LeftSidebarFragment.this::showManageToolsDialog
            );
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

    private final ObjectMap<String, ToolHostEntry> toolHosts = new ObjectMap<>();

    private String activeToolId = SidebarTools.ID_CHAT;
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
    private Table railToolsHost;
    private Table drawerWrap;
    private Cell<Table> drawerCell;
    private Table drawerInner;
    private Table headerTable;
    private Label headerTitleLabel;
    private Table headerActionsHost;
    private Drawable activeHeaderIcon = Icon.chat;
    private Table pageHost;
    private @Nullable SidebarToolsManageDialog manageToolsDialog;
    private boolean built = false;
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
    private final TempInfoPanel tempInfoPanel;
    private boolean tempInfoAutoActive = false;
    private boolean tempInfoPrevExpanded = false;
    private @Nullable String tempInfoPrevToolId = null;
    private @Nullable String pendingTempInfoRestoreToolId = null;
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

                @Override
                public void onCollapsedToolPillClicked(String toolId, @Nullable Runnable customAction){
                    SidebarTools.ToolRecord rec = SidebarTools.getRecord(toolId);
                    if(customAction != null && rec != null){
                        SidebarTools.runIsolated(rec, "pillClick", customAction);
                    }else{
                        openedByEnter = false;
                        openTool(toolId, false);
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
                return expanded && SidebarTools.ID_SCHEMATICS.equals(activeToolId) && tag.equals(schematicsPanel.activeTag());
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
                setFittedHeaderTitle(strippedTitle);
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
            public void scrollToBottomInstant(@Nullable ScrollPane pane){
                LeftSidebarFragment.this.scrollToBottomInstant(pane);
            }

            @Override
            public boolean isStickersTabVisible(){
                return expanded && openAnim > 0.05f && SidebarTools.ID_STICKERS.equals(activeToolId);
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
        tempInfoPanel = new TempInfoPanel(new TempInfoPanel.Host(){
            @Override
            public void guardScrollFocus(ScrollPane pane){
                LeftSidebarFragment.this.guardScrollFocus(pane);
            }

            @Override
            public void onHeaderTitleChanged(String title){
                if(SidebarTools.ID_TEMP_INFO.equals(activeToolId)){
                    setFittedHeaderTitle(title);
                }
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
            notifyToolsWorldLoad();
            if(ui != null) ModHudMerger.resyncSavedDocked(ui.hudGroup);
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
            notifyToolsReset();
        });
        SidebarTools.addChangeListener(this::onToolsRegistryChanged);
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
        built = true;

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

                Draw.color(0.03f, 0.03f, 0.03f, (dropGlow ? 0.80f : 0.68f) * parentAlpha);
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
        stickerDropOverlay.name = "__sidebar_overlay__";
        parent.addChild(stickerDropOverlay);

        stickerDragOverlay = stickersPanel.createDragOverlay();
        stickerDragOverlay.name = "__sidebar_overlay__";
        parent.addChild(stickerDragOverlay);
    }

    private SidebarToolContext createToolContext(String toolId){
        return new SidebarToolContext(){
            @Override public String id(){ return toolId; }
            @Override public boolean isExpanded(){ return expanded; }
            @Override public boolean isActive(){ return toolId.equals(activeToolId); }
            @Override public boolean isVisibleInDrawer(){ return expanded && openAnim > 0.01f && toolId.equals(activeToolId); }
            @Override public void open(boolean focusInput){
                openedByEnter = false;
                openTool(toolId, focusInput);
            }
            @Override public void close(){
                if(!pinned) collapseSidebar();
            }
            @Override public void setPinned(boolean value){
                pinned = value;
                if(pinned && !expanded) openTool(activeToolId, false);
            }
            @Override public boolean isPinned(){ return pinned; }
            @Override public void focusField(@Nullable TextField field){
                if(field != null && scene != null){
                    ImeInputGuard.clearImeState(field, false);
                    scene.setKeyboardFocus(field);
                    field.fireClick();
                }
            }
            @Override public void blurInputs(){ blurSidebarInputs(); }
            @Override public void snapScrollBottom(@Nullable ScrollPane pane){ scrollToBottomInstant(pane); }
            @Override public void scrollToBottom(@Nullable ScrollPane pane){ LeftSidebarFragment.this.scrollToBottom(pane); }
            @Override public void guardScrollFocus(@Nullable ScrollPane pane){
                if(pane != null) LeftSidebarFragment.this.guardScrollFocus(pane);
            }
            @Override public void refreshHeader(){
                if(toolId.equals(activeToolId)){
                    updateDrawerHeaderForActiveTool();
                }
            }
            @Override public void refreshPills(){
                collapsedHudPanel.invalidateToolPills();
            }
            @Override public @Nullable SidebarAlerts alerts(){ return alerts; }
        };
    }

    private ToolHostEntry ensureHost(SidebarTools.ToolRecord rec){
        ToolHostEntry host = toolHosts.get(rec.tool.id);
        if(host == null || host.record != rec){
            host = new ToolHostEntry(rec);
            toolHosts.put(rec.tool.id, host);
        }
        return host;
    }

    private void onToolsRegistryChanged(){
        collapsedHudPanel.invalidateToolPills();
        if(!built) return;
        rebuildRailTools();

        // If the active tool was unregistered or hidden (e.g. Console hidden to restore vanilla F8 Console), fall back to Chat.
        SidebarTools.ToolRecord activeRec = SidebarTools.getRecord(activeToolId);
        if(activeRec == null || !SidebarTools.isToolCurrentlyVisible(activeRec)){
            if(SidebarTools.ID_CONSOLE.equals(activeToolId)){
                blurSidebarInputs();
            }
            switchToolContent(SidebarTools.ID_CHAT);
        }else{
            ToolHostEntry host = ensureHost(activeRec);
            if(activeRec.faulted){
                host.showErrorCard();
            }
            updateDrawerHeaderForActiveTool();
        }
    }

    private void notifyToolsWorldLoad(){
        Seq<SidebarTools.ToolRecord> recs = SidebarTools.allRecords();
        for(int i = 0; i < recs.size; i++){
            SidebarTools.ToolRecord rec = recs.get(i);
            if(!rec.faulted && rec.tool.onWorldLoad != null){
                ToolHostEntry host = ensureHost(rec);
                SidebarTools.runIsolated(rec, "worldLoad", () -> rec.tool.onWorldLoad.get(host.context));
            }
        }
    }

    private void notifyToolsReset(){
        Seq<SidebarTools.ToolRecord> recs = SidebarTools.allRecords();
        for(int i = 0; i < recs.size; i++){
            SidebarTools.ToolRecord rec = recs.get(i);
            if(!rec.faulted && rec.tool.onReset != null){
                ToolHostEntry host = ensureHost(rec);
                SidebarTools.runIsolated(rec, "reset", () -> rec.tool.onReset.get(host.context));
            }
        }
    }

    private void buildPages(){
        toolHosts.clear();
        registerBuiltInTools();

        // Eagerly build built-in pages so Chat/Watchers/Console/Stickers/Snapshots/Schematics are immediately ready
        // to receive events and settle scroll while the sidebar is closed.
        Seq<SidebarTools.ToolRecord> recs = SidebarTools.allRecords();
        for(int i = 0; i < recs.size; i++){
            SidebarTools.ToolRecord rec = recs.get(i);
            ToolHostEntry host = ensureHost(rec);
            if(rec.tool.builtIn){
                host.ensureBuilt();
            }
        }
    }

    private void registerBuiltInTools(){
        SidebarTool chatTool = new SidebarTool(SidebarTools.ID_CHAT)
            .titleKey("sidebar.tab.chat", "Chat")
            .icon(Icon.chat)
            .order(10)
            .page((root, ctx) -> root.add(buildChatPage()).grow())
            .badge(() -> chatPanel != null ? chatPanel.unreadCount() : 0, () -> false)
            .onReveal(ctx -> {
                if(chatPanel != null){
                    chatPanel.clearUnreadAndFollow();
                    chatPanel.sync(false);
                    chatPanel.snapVisualScroll();
                }
            })
            .onHide(ctx -> {
                if(chatPanel != null) chatPanel.closeSendLangPopover();
            })
            .onUpdate((vis, ctx) -> {
                if(chatPanel != null){
                    chatPanel.updateAutoScrollState(expanded && openAnim > 0.9f && ctx.isActive());
                    chatPanel.sync(expanded && openAnim > 0.05f && ctx.isActive());
                }
            })
            .onFocusInput(
                () -> true,
                ctx -> {
                    if(chatPanel == null) return;
                    TextField chatField = chatPanel.inputField();
                    if(ui != null && ui.chatfrag != null){
                        chatField.setText(ui.chatfrag.getModePrefix());
                        chatField.setCursorPosition(chatField.getText().length());
                    }
                    ctx.focusField(chatField);
                },
                this::isChatFocused,
                ctx -> blurSidebarInputs()
            )
            .onEscape(() -> {
                if(chatPanel != null && chatPanel.isSendLangPopoverOpen()){
                    chatPanel.closeSendLangPopover();
                    return true;
                }
                if(isChatFocused()){
                    closeChatInput();
                    return true;
                }
                return false;
            });
        chatTool.builtIn = true;
        chatTool.core = true;
        chatTool.onDrawerReady = () -> {
            if(chatPanel != null && chatPanel.autoScroll()) chatPanel.snapScrollBottom();
        };
        SidebarTools.register(chatTool);

        SidebarTool alertsTool = new SidebarTool(SidebarTools.ID_ALERTS)
            .titleKey("sidebar.tab.alerts", "Watcher")
            .icon(Icon.eye)
            .order(20)
            .page((root, ctx) -> root.add(buildAlertsPage()).grow())
            .onReveal(ctx -> {
                if(watchersPanel != null){
                    watchersPanel.sync();
                    watchersPanel.snapVisualScroll();
                }
            })
            .onUpdate((vis, ctx) -> {
                if(watchersPanel != null) watchersPanel.sync();
            });
        alertsTool.builtIn = true;
        alertsTool.core = true;
        SidebarTools.register(alertsTool);

        SidebarTool consoleTool = new SidebarTool(SidebarTools.ID_CONSOLE)
            .titleKey("sidebar.tab.console", "Console")
            .icon(Icon.terminal)
            .order(30)
            .visible(() -> Core.settings.getBool("console", false))
            .page((root, ctx) -> root.add(buildConsolePage()).grow())
            .onReveal(ctx -> {
                if(consolePanel != null){
                    consolePanel.sync(false);
                    consolePanel.snapVisualScroll();
                }
            })
            .onUpdate((vis, ctx) -> {
                if(consolePanel != null){
                    consolePanel.updateAutoScrollState(expanded && openAnim > 0.9f && ctx.isActive());
                    consolePanel.sync(vis);
                }
            })
            .onFocusInput(
                () -> Core.settings.getBool("console", false) && SidebarTools.isConsoleHostedInSidebar(),
                ctx -> {
                    if(consolePanel == null || !Core.settings.getBool("console", false)) return;
                    Events.fire(Trigger.openConsole);
                    ctx.focusField(consolePanel.inputField());
                },
                this::isConsoleFocused,
                ctx -> blurSidebarInputs()
            )
            .onEscape(() -> {
                if(isConsoleFocused()){
                    closeConsole();
                    return true;
                }
                return false;
            });
        consoleTool.builtIn = true;
        consoleTool.onDrawerReady = () -> {
            if(consolePanel != null && consolePanel.autoScroll()) consolePanel.snapScrollBottom();
        };
        SidebarTools.register(consoleTool);

        SidebarTool stickersTool = new SidebarTool(SidebarTools.ID_STICKERS)
            .titleKey("sidebar.tab.stickers", "Stickers")
            .icon(SnapshotsDialog.getStickersIcon())
            .order(40)
            .page((root, ctx) -> root.add(stickersPanel.buildPage()).grow())
            .onReveal(ctx -> stickersPanel.snapVisualScroll())
            .onUpdate((vis, ctx) -> stickersPanel.updateFrame())
            .keepOpen(stickersPanel::isPressedOrDragging);
        stickersTool.builtIn = true;
        stickersTool.railDropHintCondition = this::isHoldingExternalSticker;
        SidebarTools.register(stickersTool);

        SidebarTool tempInfoTool = new SidebarTool(SidebarTools.ID_TEMP_INFO)
            .titleKey("sidebar.tools.tempinfo", "Info")
            .headerTitleSupplier(tempInfoPanel::getHeaderTitle)
            .icon(Icon.infoSmall)
            .order(999)
            .visible(() -> tempInfoPanel.hasActiveContext() || (pendingTempInfoRestoreToolId != null && openAnim > 0.01f))
            .page((root, ctx) -> root.add(tempInfoPanel.buildPage()).grow())
            .keepOpen(() -> tempInfoAutoActive && tempInfoPanel.hasActiveContext());
        tempInfoTool.builtIn = true;
        SidebarTools.register(tempInfoTool);

        SidebarTool snapshotsTool = new SidebarTool(SidebarTools.ID_SNAPSHOTS)
            .titleKey("sidebar.tab.snapshots", "Rewind")
            .icon(SnapshotsDialog.getRewindIcon())
            .order(50)
            .visible(() -> ForkQoL.autoSnapshots && (net == null || !net.client()) && (state == null || !state.isEditor()))
            .page((root, ctx) -> root.add(buildSnapshotsPage()).grow())
            .onReveal(ctx -> {
                if(snapshotsPanel != null){
                    snapshotsPanel.sync(false);
                    snapshotsPanel.snapVisualScroll();
                }
            })
            .onUpdate((vis, ctx) -> {
                if(snapshotsPanel != null && ForkQoL.autoSnapshots && (net == null || !net.client()) && (state == null || !state.isEditor())){
                    snapshotsPanel.sync(vis);
                }
            });
        snapshotsTool.builtIn = true;
        SidebarTools.register(snapshotsTool);

        SidebarTool schematicsTool = new SidebarTool(SidebarTools.ID_SCHEMATICS)
            .titleKey("sidebar.tab.schematics", "Schematics")
            .headerTitleSupplier(() -> {
                String activeTag = schematicsPanel.activeTag();
                if(activeTag != null && !activeTag.isEmpty()) return Strings.stripColors(activeTag);
                return Core.bundle != null ? Core.bundle.get("sidebar.tab.schematics", "Schematics") : "Schematics";
            })
            .icon(Icon.paste)
            .order(60)
            .page((root, ctx) -> root.add(schematicsPanel.buildPage()).grow())
            .onReveal(ctx -> {
                schematicsPanel.sync(true);
                schematicsPanel.snapVisualScroll();
            })
            .onHide(ctx -> saveCurrentSchematicScroll())
            .onUpdate((vis, ctx) -> schematicsPanel.sync(vis))
            .onFocusInput(
                schematicsPanel::isTypeable,
                ctx -> {
                    TextField sf = schematicsPanel.searchField();
                    if(sf != null){
                        sf.setCursorPosition(sf.getText().length());
                        ctx.focusField(sf);
                    }
                },
                this::isSchematicsSearchFocused,
                ctx -> blurSidebarInputs()
            )
            .onEscape(() -> {
                if(schematicsPanel.isSearchFocused()){
                    blurSidebarInputs();
                    return true;
                }
                return false;
            });
        schematicsTool.builtIn = true;
        schematicsTool.showInRail = false;
        SidebarTools.register(schematicsTool);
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
                float cx = x + width * 0.5f;
                float cy = y + height * 0.5f + Scl.scl(yOffsetProv.get());
                if(icon instanceof TextureRegionDrawable trd && trd.getRegion() != null && trd.getRegion().texture != null){
                    TextureRegion reg = trd.getRegion();
                    float rw = Math.max(1f, reg.width);
                    float rh = Math.max(1f, reg.height);
                    float maxR = Math.max(rw, rh);
                    float targetSz = (iconSize > 0f ? Scl.scl(iconSize) : maxR) * scaleProv.get();
                    float drawW = targetSz * (rw / maxR);
                    float drawH = targetSz * (rh / maxR);
                    Draw.color(0f, 0f, 0f, 0.58f * parentAlpha);
                    Draw.rect(reg, cx + off, cy - off, drawW, drawH);
                    Draw.color(1f, 1f, 1f, parentAlpha);
                    Draw.rect(reg, cx, cy, drawW, drawH);
                }else{
                    float natW = Math.max(1f, icon.getMinWidth());
                    float natH = Math.max(1f, icon.getMinHeight());
                    float maxNat = Math.max(natW, natH);
                    float targetSz = (iconSize > 0f ? Scl.scl(iconSize) : maxNat) * scaleProv.get();
                    float drawW = targetSz * (natW / maxNat);
                    float drawH = targetSz * (natH / maxNat);
                    float ix = cx - drawW * 0.5f;
                    float iy = cy - drawH * 0.5f;
                    Draw.color(0f, 0f, 0f, 0.58f * parentAlpha);
                    icon.draw(ix + off, iy - off, drawW, drawH);
                    Draw.color(1f, 1f, 1f, parentAlpha);
                    icon.draw(ix, iy, drawW, drawH);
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

        railToolsHost = new Table();
        railToolsHost.top().left();
        railTable.add(railToolsHost).width(RAIL_WIDTH).top().row();
        rebuildRailTools();

        Boolp hasPinnedSchematicTags = () -> ForkQoL.getSidebarSchematicTags().any();

        Table schematicRailList = schematicsPanel.buildRailList();
        ScrollPane railTagScroll = new ScrollPane(schematicRailList, Styles.noBarPane);
        railTagScroll.setScrollingDisabled(true, false);
        railTagScroll.setFadeScrollBars(false);
        railTagScroll.setOverscroll(false, false);
        guardScrollFocus(railTagScroll);

        Table schemSection = new Table();
        schemSection.top().left();
        schemSection.image().color(dividerColor).height(2f).growX().padTop(3f).padBottom(3f).visible(hasPinnedSchematicTags).row();
        schemSection.add(railTagScroll).width(RAIL_WIDTH).growY().top().row();
        railTable.add(schemSection).width(RAIL_WIDTH).growY().top().row();

        railTable.image().color(dividerColor).height(2f).growX().padTop(2f).padBottom(2f).row();

        // Subtle Manage Sidebar Tools button at bottom of rail
        final boolean[] managePressed = {false};
        final float[] manageHoverAnim = {0f};
        final float[] managePressAnim = {0f};
        Table manageBtn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                drawRailButtonBg(x, y, width, height, false, manageHoverAnim[0], managePressAnim[0], false, parentAlpha);
            }
        };
        manageBtn.touchable = Touchable.enabled;
        manageBtn.addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseLeft && pointer == 0){
                    managePressed[0] = true;
                }
                return false;
            }
        });
        manageBtn.update(() -> {
            boolean over = isRailButtonHovered(manageBtn);
            if(!over || !Core.input.isTouched()){
                managePressed[0] = false;
            }
            manageHoverAnim[0] = Mathf.lerpDelta(manageHoverAnim[0], over ? 1f : 0f, 0.28f);
            managePressAnim[0] = Mathf.lerpDelta(managePressAnim[0], managePressed[0] ? 1f : 0f, 0.45f);
        });
        manageBtn.add(createShadowedIcon(() -> Icon.settingsSmall, 16f, () -> 1f + 0.25f * manageHoverAnim[0] - 0.20f * managePressAnim[0], () -> -1.2f * managePressAnim[0])).size(RAIL_WIDTH, 36f);
        manageBtn.clicked(() -> {
            openedByEnter = false;
            showManageToolsDialog();
        });
        manageBtn.addListener(new Tooltip(t -> t.label(() -> Core.bundle.get("sidebar.tools.manage.title", "Manage Sidebar Tools")).style(Styles.outlineLabel)));
        railTable.add(manageBtn).size(RAIL_WIDTH, 36f).row();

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
                openTool(activeToolId, false);
            }
        });
        pinBtn.addListener(new Tooltip(t -> t.label(() -> pinned
            ? Core.bundle.get("sidebar.pin.on", "Always Show (Click to Auto-Collapse)")
            : Core.bundle.get("sidebar.pin.off", "Auto-Collapse (Click to Always Show)")).style(Styles.outlineLabel)));
        railTable.add(pinBtn).size(RAIL_WIDTH, 44f).row();
    }

    private void rebuildRailTools(){
        if(railToolsHost == null) return;
        railToolsHost.clearChildren();

        Seq<SidebarTools.ToolRecord> recs = SidebarTools.allRecords();

        for(int i = 0; i < recs.size; i++){
            SidebarTools.ToolRecord rec = recs.get(i);
            SidebarTool tool = rec.tool;
            if(!tool.showInRail || SidebarTools.isHiddenByUser(tool.id)) continue;

            final boolean[] pressed = {false};
            final float[] hoverAnim = {0f};
            final float[] pressAnim = {0f};
            Boolp visCond = () -> SidebarTools.isToolCurrentlyVisible(rec);

            Table btn = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    boolean isActive = expanded && tool.id.equals(activeToolId);
                    boolean dropHint = !rec.faulted && tool.railDropHintCondition != null
                        && SidebarTools.callIsolated(rec, "railDropHint", tool.railDropHintCondition::get, false);
                    drawRailButtonBg(x, y, width, height, isActive, hoverAnim[0], pressAnim[0], dropHint, parentAlpha);
                }

                @Override
                public void draw(){
                    super.draw();
                    drawRailToolBadge(rec, x, y, width, height, parentAlpha);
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
            btn.add(createShadowedIcon(
                () -> rec.faulted ? Icon.warning : tool.resolveIcon(),
                tool.preserveIconColor ? 25f : 22f,
                () -> 1f + 0.22f * hoverAnim[0] - 0.18f * pressAnim[0],
                () -> -1.2f * pressAnim[0]
            )).size(RAIL_WIDTH, 44f);
            btn.clicked(() -> {
                if(!visCond.get()) return;
                openedByEnter = false;
                if(expanded && tool.id.equals(activeToolId) && pinned){
                    pinned = false;
                    collapseSidebar();
                }else{
                    openTool(tool.id, false);
                }
            });
            btn.addListener(new Tooltip(t -> t.label(() -> rec.faulted
                ? tool.resolveTitle() + " (" + Core.bundle.get("sidebar.tools.source.error", "ERROR") + ")"
                : tool.resolveTitle()).style(Styles.outlineLabel)));

            btn.visible(visCond);
            railToolsHost.collapser(c -> c.add(btn).size(RAIL_WIDTH, 44f), visCond).width(RAIL_WIDTH).row();
        }
        railTable.invalidateHierarchy();
    }

    private void drawRailToolBadge(SidebarTools.ToolRecord rec, float x, float y, float w, float h, float alpha){
        if(alpha <= 0.01f) return;
        if(rec.faulted){
            float r = Scl.scl(4f);
            Draw.color(Pal.health, alpha);
            Fill.circle(x + w - Scl.scl(8f), y + h - Scl.scl(8f), r);
            Draw.reset();
            return;
        }
        if(rec.tool.badgeCount == null) return;
        int count = SidebarTools.callIsolated(rec, "badgeCount", () -> rec.tool.badgeCount.get(), 0);
        if(count <= 0) return;

        boolean critical = rec.tool.badgeCritical != null
            && SidebarTools.callIsolated(rec, "badgeCritical", rec.tool.badgeCritical::get, false);
        float pulse = critical ? (0.78f + 0.22f * Mathf.absin(Time.globalTime, 6f, 1f)) : 1f;
        String txt = count > 99 ? "99+" : String.valueOf(count);

        Font font = Fonts.outline;
        float textW = Scl.scl(8f);
        float textH = Scl.scl(10f);
        float prevSx = 1f, prevSy = 1f;
        if(font != null){
            Font.FontData data = font.getData();
            prevSx = data.scaleX;
            prevSy = data.scaleY;
            data.setScale(prevSx * 0.74f, prevSy * 0.74f);
            GlyphLayout layout = arc.util.pooling.Pools.obtain(GlyphLayout.class, GlyphLayout::new);
            layout.setText(font, txt);
            textW = layout.width;
            textH = layout.height;
            arc.util.pooling.Pools.free(layout);
        }

        float pillH = Math.max(Scl.scl(15f), textH + Scl.scl(5f));
        float rad = pillH * 0.5f;
        float pillW = Math.max(pillH, textW + Scl.scl(8f));
        float rightEdge = x + w - Scl.scl(2.5f);
        float topEdge = y + h - Scl.scl(2.5f);
        float bx = rightEdge - pillW * 0.5f;
        float by = topEdge - rad;

        // Crisp dark outer rim so the badge separates cleanly from bright rail icons underneath
        float rim = Scl.scl(1.3f);
        Draw.color(0f, 0f, 0f, 0.85f * alpha);
        drawBadgeCapsule(bx, by, pillW + rim * 2f, pillH + rim * 2f);

        // High-contrast badge fill: vivid crimson for critical alerts, rich warm amber-gold for normal counts
        if(critical){
            Draw.color(0.88f, 0.23f, 0.25f, pulse * alpha);
        }else{
            Draw.color(0.86f, 0.55f, 0.10f, alpha);
        }
        drawBadgeCapsule(bx, by, pillW, pillH);

        if(font != null){
            font.setColor(1f, 1f, 1f, alpha);
            font.draw(txt, bx, by + textH * 0.5f + Scl.scl(0.5f), 0f, Align.center, false);
            font.getData().setScale(prevSx, prevSy);
            font.setColor(Color.white);
        }
        Draw.reset();
    }

    private static void drawBadgeCapsule(float cx, float cy, float w, float h){
        float r = h * 0.5f;
        float midW = Math.max(0f, w - h);
        if(midW <= 0.5f){
            Fill.circle(cx, cy, r);
        }else{
            float halfMid = midW * 0.5f;
            Fill.crect(cx - halfMid, cy - r, midW, h);
            Fill.circle(cx - halfMid, cy, r);
            Fill.circle(cx + halfMid, cy, r);
        }
    }

    public void showManageToolsDialog(){
        if(manageToolsDialog == null){
            manageToolsDialog = new SidebarToolsManageDialog(this::onSchematicTagsChanged);
        }
        manageToolsDialog.show();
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
                Draw.color(0.03f, 0.03f, 0.03f, 0.78f * parentAlpha);
                fillBottomRightChamferedRect(x, y + half, width - half, height - half, c);

                boolean dragRemove = stickersPanel.isDragRemovingOutside();
                if(dragRemove){
                    Draw.color(Color.scarlet, 0.26f * parentAlpha);
                    fillBottomRightChamferedRect(x, y + half, width - half, height - half, c);
                    Draw.color(Color.scarlet, 0.90f * parentAlpha);
                }else{
                    Draw.color(0.90f, 0.90f, 0.90f, 0.72f * parentAlpha);
                }
                strokeBottomRightChamferedEdges(x, y, width, height, cut, stroke, false);
                Draw.reset();
            }
        };
        drawerWrap.top().left().margin(0f, 0f, FRAME_BORDER, FRAME_BORDER);
        drawerWrap.setClip(true);
        drawerWrap.touchable = Touchable.disabled;
        drawerWrap.addCaptureListener(new InputListener(){
            @Override
            public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                if(!isAltTabScrollModifierDown()) return false;
                if(!expanded || openAnim < 0.9f || Core.scene.hasDialog() || RangeViewerOverlay.isConsumingScroll()) return false;
                if(!isPointOverActor(pageHost, Core.input.mouseX(), Core.input.mouseY())) return false;
                if(Math.abs(amountY) <= 0.001f) return false;
                ScrollPane outerPane = findOutermostScrollPane(pageHost);
                if(outerPane != null){
                    float maxY = outerPane.getMaxY();
                    if(maxY > 0.01f){
                        float areaH = Math.max(1f, outerPane.getHeight());
                        float step = Math.max(Scl.scl(40f), Math.min(areaH, Math.max(areaH * 0.9f, maxY * 0.1f) / 4f));
                        outerPane.setScrollY(Mathf.clamp(outerPane.getScrollY() + step * amountY, 0f, maxY));
                    }
                    event.stop();
                    return true;
                }
                return false;
            }
        });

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
                Draw.color(0.05f, 0.05f, 0.05f, 0.86f * parentAlpha);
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
                        Draw.color(0.75f, 0.75f, 0.75f, 0.16f * parentAlpha);
                        Draw.rect(reg, cx, cy, wmSz, wmSz, -12f);
                        Draw.reset();
                        clipEnd();
                    }
                }
                Draw.color(0.94f, 0.94f, 0.94f, 0.82f * parentAlpha);
                strokeBottomRightChamferedEdges(x, y, width, height, cut, stroke, false);
                Draw.reset();
            }
        };
        headerTable = header;
        header.left().margin(0f, 12f, 2f, 10f);
        headerTitleLabel = header.add("", Styles.outlineLabel).left().growX().minWidth(0f).color(Color.white).get();
        headerTitleLabel.setEllipsis(true);
        headerTitleLabel.setFontScale(1.30f);
        headerActionsHost = new Table();
        headerActionsHost.right();
        headerActionsHost.touchable = Touchable.childrenOnly;
        header.add(headerActionsHost).right().padLeft(4f);
        header.touchable = Touchable.childrenOnly;

        Table headerOverlay = new Table();
        headerOverlay.top().left();
        headerOverlay.touchable = Touchable.childrenOnly;
        headerOverlay.add(header).width(DRAWER_WIDTH - HEADER_RIGHT_GAP).height(HEADER_HEIGHT).top().left();

        pageHost = new Table();
        pageHost.top().left();
        drawerInner.stack(pageHost, headerOverlay).width(DRAWER_WIDTH).growY().top().left();

        drawerWrap.add(railTable).width(RAIL_WIDTH).growY().top().left();
        drawerWrap.image().color(dividerColor).width(DIVIDER_WIDTH).growY();
        drawerWrap.add(drawerInner).width(DRAWER_WIDTH).growY().top().left();
        switchToolContent(activeToolId);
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
            public void scrollToBottomInstant(@Nullable ScrollPane pane){
                LeftSidebarFragment.this.scrollToBottomInstant(pane);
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
            @Override public void scrollToBottomInstant(@Nullable ScrollPane pane){ LeftSidebarFragment.this.scrollToBottomInstant(pane); }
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
            @Override public void scrollToBottomInstant(@Nullable ScrollPane pane){ LeftSidebarFragment.this.scrollToBottomInstant(pane); }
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
        switchToolContent(id != null ? id.toolId() : SidebarTools.ID_CHAT);
    }

    private void switchToolContent(String toolId){
        SidebarTools.ToolRecord targetRec = SidebarTools.getRecord(toolId);
        if(targetRec == null || !SidebarTools.isToolCurrentlyVisible(targetRec)){
            targetRec = SidebarTools.getRecord(SidebarTools.ID_CHAT);
        }
        if(targetRec == null) return;

        String prevId = activeToolId;
        if(prevId != null && !prevId.equals(targetRec.tool.id)){
            SidebarTools.ToolRecord prevRec = SidebarTools.getRecord(prevId);
            if(prevRec != null && !prevRec.faulted && prevRec.tool.onHide != null){
                ToolHostEntry prevHost = ensureHost(prevRec);
                SidebarTools.runIsolated(prevRec, "onHide", () -> prevRec.tool.onHide.get(prevHost.context));
            }
        }

        activeToolId = targetRec.tool.id;
        TabId mapped = TabId.fromToolId(activeToolId);
        activeTab = mapped != null ? mapped : TabId.chat;

        ToolHostEntry host = ensureHost(targetRec);
        host.ensureBuilt();
        if(targetRec.faulted){
            host.showErrorCard();
        }

        updateDrawerHeaderForActiveTool();

        if(pageHost != null){
            pageHost.clearChildren();
            pageHost.add(host.page).width(DRAWER_WIDTH).growY().top().left();
        }

        if(SidebarTools.ID_CHAT.equals(activeToolId) && chatPanel != null){
            chatPanel.clearUnreadAndFollow();
        }
        if(drawerWrap != null && drawerWrap.visible){
            prepareActiveTabForReveal();
        }
    }

    private static final float HEADER_TITLE_MAX_SCALE = 1.30f;
    private static final float HEADER_TITLE_MIN_SCALE = 0.88f;

    /**
     * Applies the 3-tier MindustryS text-fitting policy to the sidebar header title:
     * concise copy at 1.30x -> auto-shrink smoothly down to 0.88x -> ellipsis fallback.
     */
    private void setFittedHeaderTitle(@Nullable String text){
        if(headerTitleLabel == null) return;
        String safe = text != null ? text : "";
        headerTitleLabel.setText(safe);
        float scale = HEADER_TITLE_MAX_SCALE;
        if(!safe.isEmpty() && headerTitleLabel.getStyle() != null && headerTitleLabel.getStyle().font != null){
            arc.graphics.g2d.Font font = headerTitleLabel.getStyle().font;
            float prevScaleX = font.getScaleX();
            float prevScaleY = font.getScaleY();
            arc.graphics.g2d.GlyphLayout layout = arc.util.pooling.Pools.obtain(arc.graphics.g2d.GlyphLayout.class, arc.graphics.g2d.GlyphLayout::new);
            try{
                font.getData().setScale(HEADER_TITLE_MAX_SCALE);
                layout.setText(font, safe);
                float actionsW = (headerActionsHost != null && headerActionsHost.getChildren().size > 0)
                    ? (headerActionsHost.getPrefWidth() / Math.max(0.01f, Scl.scl(1f)) + 6f) : 0f;
                float availW = Math.max(80f, (DRAWER_WIDTH - HEADER_RIGHT_GAP - 24f - actionsW) * Scl.scl(1f));
                if(layout.width > availW && layout.width > 1f){
                    scale = Mathf.clamp(HEADER_TITLE_MAX_SCALE * (availW / layout.width), HEADER_TITLE_MIN_SCALE, HEADER_TITLE_MAX_SCALE);
                }
            }finally{
                font.getData().setScale(prevScaleX, prevScaleY);
                arc.util.pooling.Pools.free(layout);
            }
        }
        headerTitleLabel.setFontScale(scale);
    }

    private void updateDrawerHeaderForActiveTool(){
        SidebarTools.ToolRecord rec = SidebarTools.getRecord(activeToolId);
        if(rec == null) return;
        activeHeaderIcon = rec.faulted ? Icon.warning : rec.tool.resolveIcon();
        if(headerActionsHost != null){
            headerActionsHost.clearChildren();
            if(!rec.faulted && rec.tool.headerActionsBuilder != null){
                ToolHostEntry host = ensureHost(rec);
                SidebarTools.runIsolated(rec, "headerActions", () -> rec.tool.headerActionsBuilder.get(headerActionsHost, host.context));
                if(rec.faulted){
                    headerActionsHost.clearChildren();
                    host.showErrorCard();
                }
            }
        }
        setFittedHeaderTitle(rec.tool.resolveHeaderTitle());
        if(headerTable != null) headerTable.invalidateHierarchy();
    }

    private void prepareActiveTabForReveal(){
        if(bodyRow != null){
            bodyRow.validate();
        }else if(pageHost != null){
            pageHost.validate();
        }
        SidebarTools.ToolRecord rec = SidebarTools.getRecord(activeToolId);
        if(rec == null || rec.faulted) return;
        if(rec.tool.onReveal != null){
            ToolHostEntry host = ensureHost(rec);
            SidebarTools.runIsolated(rec, "onReveal", () -> rec.tool.onReveal.get(host.context));
            if(rec.faulted) host.showErrorCard();
        }
    }

    public void onSchematicTagsChanged(){
        schematicsPanel.onTagsChanged(SidebarTools.ID_SCHEMATICS.equals(activeToolId));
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
        if(tag == null || tag.isEmpty() || SidebarTools.isHiddenByUser(SidebarTools.ID_SCHEMATICS)) return;
        schematicsPanel.selectTag(tag);
        expanded = true;
        leaveTimer = 0f;
        switchToolContent(SidebarTools.ID_SCHEMATICS);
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
        if(ui != null) ModHudMerger.updatePeriodicSync(dtSec, ui.hudGroup);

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

        SidebarTools.ToolRecord activeRec = SidebarTools.getRecord(activeToolId);
        if(activeRec == null || !SidebarTools.isToolCurrentlyVisible(activeRec)){
            switchToolContent(SidebarTools.ID_CHAT);
        }

        updateShortcutsAndInput();
        updateTempInfoContext();
        updateHoverAndAutoCollapse();
        updateDrawerAnimation();

        boolean sidebarClosed = !expanded && openAnim < 0.05f;
        if(sidebarClosed && ui != null && ui.chatfrag != null){
            ui.chatfrag.decayFadeTime(Time.delta);
        }

        boolean drawerShowing = expanded && openAnim > 0.01f;
        Seq<SidebarTools.ToolRecord> recs = SidebarTools.allRecords();
        for(int i = 0; i < recs.size; i++){
            SidebarTools.ToolRecord rec = recs.get(i);
            if(rec.faulted || rec.tool.onUpdate == null) continue;
            if(!rec.tool.builtIn && !SidebarTools.isToolCurrentlyVisible(rec)) continue;
            ToolHostEntry host = ensureHost(rec);
            boolean visInDrawer = drawerShowing && rec.tool.id.equals(activeToolId);
            SidebarTools.runIsolated(rec, "onUpdate", () -> rec.tool.onUpdate.get(visInDrawer, host.context));
            if(rec.faulted && rec.tool.id.equals(activeToolId)){
                host.showErrorCard();
            }
        }

        float bodyH = bodyRow != null && bodyRow.getHeight() > 1f ? bodyRow.getHeight() : Core.graphics.getHeight() * 0.75f;
        collapsedHudPanel.sync(sidebarClosed, bodyH);
    }

    private boolean isAtBottom(@Nullable ScrollPane pane){
        return pane == null || pane.getMaxY() <= 2f || (pane.getMaxY() - pane.getScrollY()) <= Scl.scl(18f);
    }

    private void scrollToBottom(@Nullable ScrollPane pane){
        if(pane == null) return;
        pane.layout();
        pane.setScrollPercentY(1f);
    }

    private void scrollToBottomInstant(@Nullable ScrollPane pane){
        if(pane == null) return;
        pane.layout();
        pane.setScrollPercentY(1f);
        pane.updateVisualScroll();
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
                Draw.color(0.03f, 0.03f, 0.03f, Mathf.lerp(0.80f, 0.94f, hoverAnim[0]) * parentAlpha);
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
        Seq<SidebarTools.ToolRecord> recs = SidebarTools.allRecords();
        for(int i = 0; i < recs.size; i++){
            SidebarTools.ToolRecord rec = recs.get(i);
            if(rec.tool.showInRail && SidebarTools.isToolCurrentlyVisible(rec)){
                count++;
            }
        }
        if(!SidebarTools.isHiddenByUser(SidebarTools.ID_SCHEMATICS)){
            count += ForkQoL.getSidebarSchematicTags().size;
        }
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
        return triggerSidebarToolSlot(index, true);
    }

    private boolean triggerSidebarToolSlot(int index, boolean fromKeyboard){
        if(index < 0) return false;
        int cursor = 0;
        Seq<SidebarTools.ToolRecord> recs = SidebarTools.allRecords();
        for(int i = 0; i < recs.size; i++){
            SidebarTools.ToolRecord rec = recs.get(i);
            if(!rec.tool.showInRail || !SidebarTools.isToolCurrentlyVisible(rec)) continue;
            if(cursor == index){
                if(fromKeyboard){
                    if(expanded && openedByEnter && !pinned && rec.tool.id.equals(activeToolId)){
                        collapseSidebar();
                        return true;
                    }
                    enterKeyboardSessionIfNeeded();
                }else{
                    openedByEnter = false;
                }
                openTool(rec.tool.id, false);
                return true;
            }
            cursor++;
        }
        if(!SidebarTools.isHiddenByUser(SidebarTools.ID_SCHEMATICS)){
            Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
            int tagIdx = index - cursor;
            if(tagIdx >= 0 && tagIdx < pinnedTags.size){
                String tag = pinnedTags.get(tagIdx);
                if(fromKeyboard){
                    if(expanded && openedByEnter && !pinned
                        && SidebarTools.ID_SCHEMATICS.equals(activeToolId)
                        && tag.equals(schematicsPanel.activeTag())){
                        collapseSidebar();
                        return true;
                    }
                    enterKeyboardSessionIfNeeded();
                }else{
                    openedByEnter = false;
                }
                openSchematicTag(tag);
                return true;
            }
        }
        return false;
    }

    public boolean stepSidebarToolSlot(int delta){
        if(delta == 0) return false;
        int curIdx = -1;
        int total = 0;
        Seq<SidebarTools.ToolRecord> recs = SidebarTools.allRecords();
        for(int i = 0; i < recs.size; i++){
            SidebarTools.ToolRecord rec = recs.get(i);
            if(!rec.tool.showInRail || !SidebarTools.isToolCurrentlyVisible(rec)) continue;
            if(rec.tool.id.equals(activeToolId)) curIdx = total;
            total++;
        }
        if(!SidebarTools.isHiddenByUser(SidebarTools.ID_SCHEMATICS)){
            Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
            for(int i = 0; i < pinnedTags.size; i++){
                if(SidebarTools.ID_SCHEMATICS.equals(activeToolId) && pinnedTags.get(i).equals(schematicsPanel.activeTag())){
                    curIdx = total;
                }
                total++;
            }
        }
        if(total <= 1) return false;
        if(curIdx < 0) curIdx = 0;
        int next = Mathf.clamp(curIdx + delta, 0, total - 1);
        if(next == curIdx) return false;
        return triggerSidebarToolSlot(next, false);
    }

    private boolean isActiveTabTypeable(){
        SidebarTools.ToolRecord rec = SidebarTools.getRecord(activeToolId);
        if(rec == null || rec.faulted || rec.tool.typeableCondition == null) return false;
        return SidebarTools.callIsolated(rec, "typeable", rec.tool.typeableCondition::get, false);
    }

    private void updateShortcutsAndInput(){
        boolean chatFocused = isChatFocused();
        boolean consoleFocused = isConsoleFocused();
        boolean anySidebarFocus = isAnyInputFocused();
        boolean hasOtherFocus = (scene.getKeyboardFocus() != null && !anySidebarFocus)
            && !(ui.minimapfrag.shown() && !(scene.getKeyboardFocus() instanceof TextField));

        // Enter (Binding.chat): when sidebar is open, focus active tab's prompt if any (else jump to chat);
        // when collapsed, always open chat (unless vanilla F8 Console is currently open).
        boolean vanillaConsoleShowing = !SidebarTools.isConsoleHostedInSidebar() && ui != null && ui.consolefrag != null && ui.consolefrag.shown();
        TextField activePromptField = consoleFocused && consolePanel != null ? consolePanel.inputField()
            : (chatFocused && chatPanel != null ? chatPanel.inputField() : null);
        if(input.keyTap(Binding.chat) && !ImeInputGuard.isEnterBlockedByIme(activePromptField) && !vanillaConsoleShowing && !hasOtherFocus && !lastFrameHadOtherFocus && !Core.scene.hasDialog()){
            if(consoleFocused){
                toggleConsoleInput();
            }else if(chatFocused){
                toggleChatInput();
            }else if(anySidebarFocus){
                // Active tool's own input field (e.g. Schematics search or mod search box) handles Enter itself.
            }else if(expanded && isActiveTabTypeable()){
                enterKeyboardSessionIfNeeded();
                openTool(activeToolId, true);
            }else{
                openTabByEnter(TabId.chat);
            }
        }

        // Sidebar tool shortcuts #1-#10 (compete with vanilla Block Select 0-9 while sidebar is open/hovered)
        if(!anySidebarFocus && !hasOtherFocus && !Core.scene.hasDialog()){
            for(int i = 0; i < SIDEBAR_TOOL_BINDS.length; i++){
                KeyBind bind = SIDEBAR_TOOL_BINDS[i];
                KeyCode boundKey = bind.value.key;
                if(boundKey == KeyCode.unset || !input.keyTap(bind)) continue;
                if(collidesWithBlockSelect(boundKey) && !isSidebarToolShortcutActive()) continue;
                if(triggerSidebarToolSlot(i)) break;
            }
        }

        // F8 (Binding.console): only handled by sidebar when Console is hosted in sidebar (not hidden for vanilla fallback)
        if(SidebarTools.isConsoleHostedInSidebar()
            && input.keyTap(Binding.console)
            && (settings.getBool("console", false) || isConsoleOpen())
            && !hasOtherFocus && !chatFocused && !Core.scene.hasDialog()){
            toggleConsoleInput();
        }

        if(chatFocused && chatPanel != null && ui != null && ui.chatfrag != null){
            TextField chatField = chatPanel.inputField();
            if(input.keyTap(Binding.chatHistoryPrev)){
                ImeInputGuard.clearImeState(chatField, false);
                chatField.setText(ui.chatfrag.historyPrev(chatField.getText()));
                chatField.setCursorPosition(chatField.getText().length());
            }
            if(input.keyTap(Binding.chatHistoryNext)){
                ImeInputGuard.clearImeState(chatField, false);
                chatField.setText(ui.chatfrag.historyNext());
                chatField.setCursorPosition(chatField.getText().length());
            }
            if(input.keyTap(Binding.chatMode)){
                ImeInputGuard.clearImeState(chatField, false);
                chatField.setText(ui.chatfrag.cycleChatMode(chatField.getText()));
                chatField.setCursorPosition(chatField.getText().length());
            }
        }else if(consoleFocused && consolePanel != null && ui != null && ui.consolefrag != null){
            TextField consoleField = consolePanel.inputField();
            if(input.keyTap(Binding.chatHistoryPrev)){
                ImeInputGuard.clearImeState(consoleField, false);
                consoleField.setText(ui.consolefrag.historyPrev(consoleField.getText()));
                consoleField.setCursorPosition(consoleField.getText().length());
            }
            if(input.keyTap(Binding.chatHistoryNext)){
                ImeInputGuard.clearImeState(consoleField, false);
                consoleField.setText(ui.consolefrag.historyNext());
                consoleField.setCursorPosition(consoleField.getText().length());
            }
        }

        lastFrameHadOtherFocus = hasOtherFocus;
    }

    private void updateTempInfoContext(){
        tempInfoPanel.pollContext(isHoldingExternalSticker());
        boolean hasCtx = tempInfoPanel.hasActiveContext();
        if(hasCtx){
            if(!tempInfoAutoActive && !Core.scene.hasDialog() && !isAnyInputFocused() && !stickersPanel.isPressedOrDragging()){
                if(pendingTempInfoRestoreToolId != null){
                    // Context re-activated mid slide-out: preserve the original pre-temp restore target
                    tempInfoPrevToolId = pendingTempInfoRestoreToolId;
                    tempInfoPrevExpanded = false;
                    pendingTempInfoRestoreToolId = null;
                }else{
                    tempInfoPrevExpanded = expanded;
                    tempInfoPrevToolId = SidebarTools.ID_TEMP_INFO.equals(activeToolId) ? SidebarTools.ID_CHAT : activeToolId;
                }
                tempInfoAutoActive = true;
                switchToolContent(SidebarTools.ID_TEMP_INFO);
                expanded = true;
                openedByEnter = false;
                leaveTimer = 0f;
            }
            if(tempInfoAutoActive && SidebarTools.ID_TEMP_INFO.equals(activeToolId)){
                setFittedHeaderTitle(tempInfoPanel.getHeaderTitle());
            }
        }else if(tempInfoAutoActive){
            tempInfoAutoActive = false;
            if(SidebarTools.ID_TEMP_INFO.equals(activeToolId)){
                String restore = (tempInfoPrevToolId != null && !SidebarTools.ID_TEMP_INFO.equals(tempInfoPrevToolId))
                    ? tempInfoPrevToolId : SidebarTools.ID_CHAT;
                if(!tempInfoPrevExpanded && !pinned){
                    // Keep showing Temp Info while the drawer slides closed; restore only once fully off-screen
                    pendingTempInfoRestoreToolId = restore;
                    collapseSidebar();
                }else{
                    pendingTempInfoRestoreToolId = null;
                    switchToolContent(restore);
                    tempInfoPanel.clearRenderedContent();
                }
            }else{
                tempInfoPanel.clearRenderedContent();
            }
            tempInfoPrevToolId = null;
        }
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
                    openTool(activeToolId, false);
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
            }else if(pinned || holding || isAnyToolKeepingOpen()){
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
        boolean wasVisible = drawerWrap != null && drawerWrap.visible;
        boolean wasReady = openAnim > 0.9f && expanded;
        float target = expanded ? 1f : 0f;
        openAnim = Mathf.lerpDelta(openAnim, target, 0.28f);
        if(Math.abs(openAnim - target) < 0.01f) openAnim = target;

        applyDrawerWidth();

        if(pendingTempInfoRestoreToolId != null && !expanded && openAnim <= 0.01f){
            String restore = pendingTempInfoRestoreToolId;
            pendingTempInfoRestoreToolId = null;
            if(SidebarTools.ID_TEMP_INFO.equals(activeToolId)){
                switchToolContent(restore);
            }
            tempInfoPanel.clearRenderedContent();
        }

        boolean nowVisible = drawerWrap != null && drawerWrap.visible;
        if(nowVisible && !wasVisible){
            prepareActiveTabForReveal();
        }

        boolean nowReady = openAnim > 0.9f && expanded;
        if(nowReady && !wasReady){
            SidebarTools.ToolRecord rec = SidebarTools.getRecord(activeToolId);
            if(rec != null && !rec.faulted && rec.tool.onDrawerReady != null){
                SidebarTools.runIsolated(rec, "drawerReady", rec.tool.onDrawerReady);
            }
        }
    }

    private boolean isAnyToolKeepingOpen(){
        Seq<SidebarTools.ToolRecord> recs = SidebarTools.allRecords();
        for(int i = 0; i < recs.size; i++){
            SidebarTools.ToolRecord rec = recs.get(i);
            if(!rec.faulted && rec.tool.keepOpenCondition != null
                && SidebarTools.callIsolated(rec, "keepOpen", rec.tool.keepOpenCondition::get, false)){
                return true;
            }
        }
        return false;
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

    public boolean drawStickerWorldHighlights(OverlayRenderer overlays){
        return stickersPanel.drawWorldHighlights(overlays);
    }

    public void drawStickerMinimapHighlights(float scaleFactor){
        stickersPanel.drawMinimapHighlights(scaleFactor);
    }

    public void renderVisibleStickerViewports(Renderer worldRenderer){
        stickersPanel.renderVisibleViewports(worldRenderer);
    }

    public void disposeStickerViewports(){
        stickersPanel.disposeViewports();
    }

    /** Finds the top-level (outermost) visible vertical ScrollPane inside the active sidebar tab page. */
    private static @Nullable ScrollPane findOutermostScrollPane(@Nullable Group root){
        if(root == null) return null;
        Seq<Group> queue = new Seq<>(16);
        queue.add(root);
        for(int i = 0; i < queue.size; i++){
            Group g = queue.get(i);
            SnapshotSeq<Element> children = g.getChildren();
            for(int c = 0; c < children.size; c++){
                Element el = children.get(c);
                if(el == null || !el.visible) continue;
                if(el instanceof ScrollPane sp && !sp.isScrollingDisabledY()){
                    return sp;
                }
                if(el instanceof Group cg){
                    queue.add(cg);
                }
            }
        }
        return null;
    }

    private boolean isAltTabScrollModifierDown(){
        return Core.input.keyDown(KeyCode.altLeft) || Core.input.keyDown(KeyCode.altRight);
    }

    /** True while Alt is held over the active sidebar tab content so wheel scrolling scrolls the tab cleanly without zooming/rotating the world. */
    public boolean isConsumingAltTabScroll(){
        return ForkQoL.isLeftSidebarActive()
            && expanded && openAnim >= 0.9f
            && !Core.scene.hasDialog()
            && !RangeViewerOverlay.isConsumingScroll()
            && isAltTabScrollModifierDown()
            && isPointOverActor(pageHost, Core.input.mouseX(), Core.input.mouseY());
    }

    public boolean isMouseOverStickerViewport(){
        return stickersPanel.isMouseOverViewport();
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

    public String activeToolId(){
        return activeToolId;
    }

    public void openTab(TabId id, boolean focusInput){
        openTool(id != null ? id.toolId() : SidebarTools.ID_CHAT, focusInput);
    }

    public void openTool(String toolId, boolean focusInput){
        expanded = true;
        leaveTimer = 0f;
        switchToolContent(toolId);
        if(!focusInput){
            blurSidebarInputs();
            return;
        }
        SidebarTools.ToolRecord rec = SidebarTools.getRecord(activeToolId);
        if(rec != null && !rec.faulted && rec.tool.onFocusInput != null){
            ToolHostEntry host = ensureHost(rec);
            SidebarTools.runIsolated(rec, "focusInput", () -> rec.tool.onFocusInput.get(host.context));
        }
    }

    private void enterKeyboardSessionIfNeeded(){
        boolean hoveringExpanded = expanded && Core.input != null && isPointOverSidebar(Core.input.mouseX(), Core.input.mouseY());
        if(!expanded || openedByEnter || !hoveringExpanded){
            openedByEnter = true;
            enterSessionHovered = false;
        }
        if(tempInfoAutoActive){
            tempInfoAutoActive = false;
            pendingTempInfoRestoreToolId = null;
        }
    }

    private void openTabByEnter(TabId id){
        openedByEnter = true;
        enterSessionHovered = false;
        if(tempInfoAutoActive){
            tempInfoAutoActive = false;
            pendingTempInfoRestoreToolId = null;
        }
        openTab(id, true);
    }

    public boolean isExpanded(){
        return expanded;
    }

    public boolean isKeyboardSessionOpen(){
        return expanded && openedByEnter;
    }

    public void collapseSidebar(){
        SidebarTools.ToolRecord rec = SidebarTools.getRecord(activeToolId);
        if(rec != null && !rec.faulted && rec.tool.onHide != null){
            ToolHostEntry host = ensureHost(rec);
            SidebarTools.runIsolated(rec, "onHide", () -> rec.tool.onHide.get(host.context));
        }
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
        if(focus == null) return;
        TextField chatField = chatPanel != null ? chatPanel.inputField() : null;
        TextField consoleField = consolePanel != null ? consolePanel.inputField() : null;
        TextField schematicsField = schematicsPanel.searchField();
        boolean inPageHost = pageHost != null && focus.isDescendantOf(pageHost);
        if(focus == chatField || focus == consoleField || focus == schematicsField || inPageHost){
            if(focus instanceof TextField tf){
                ImeInputGuard.clearImeState(tf, true);
            }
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
        return expanded && SidebarTools.ID_CONSOLE.equals(activeToolId) && SidebarTools.isConsoleHostedInSidebar();
    }

    public boolean isAnyInputFocused(){
        if(isChatFocused() || isConsoleFocused() || schematicsPanel.isSearchFocused()) return true;
        if(scene != null && pageHost != null && scene.getKeyboardFocus() instanceof TextField tf && tf.isDescendantOf(pageHost)){
            return true;
        }
        SidebarTools.ToolRecord rec = SidebarTools.getRecord(activeToolId);
        if(rec != null && !rec.faulted && rec.tool.inputFocusedCheck != null){
            return SidebarTools.callIsolated(rec, "inputFocused", rec.tool.inputFocusedCheck::get, false);
        }
        return false;
    }

    public void toggleChatInput(){
        if(!isChatFocused()){
            enterKeyboardSessionIfNeeded();
            openTab(TabId.chat, true);
        }else if(chatPanel != null){
            TextField chatField = chatPanel.inputField();
            ImeInputGuard.clearImeState(chatField, false);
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
            ImeInputGuard.clearImeState(chatPanel.inputField(), false);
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
            enterKeyboardSessionIfNeeded();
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
        if(!pinned && expanded && SidebarTools.ID_CONSOLE.equals(activeToolId)){
            collapseSidebar();
        }
    }

    public boolean handleEscape(){
        if(ImeInputGuard.wasEscapeConsumedByIme()){
            return true;
        }
        if(ModHudMerger.isScreenPicking()){
            ModHudMerger.cancelScreenPick();
            return true;
        }
        if(!ForkQoL.isLeftSidebarActive()) return false;
        SidebarTools.ToolRecord rec = SidebarTools.getRecord(activeToolId);
        if(rec != null && !rec.faulted && rec.tool.escapeHandler != null){
            if(SidebarTools.callIsolated(rec, "escape", rec.tool.escapeHandler::get, false)){
                return true;
            }
        }
        if(isAnyInputFocused()){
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

        if(pendingTempInfoRestoreToolId != null && !expanded && openAnim <= 0.01f){
            String restore = pendingTempInfoRestoreToolId;
            pendingTempInfoRestoreToolId = null;
            if(SidebarTools.ID_TEMP_INFO.equals(activeToolId)){
                switchToolContent(restore);
            }
            tempInfoPanel.clearRenderedContent();
        }
    }

    public void onChatMessageAdded(String message){
        long now = Time.millis();
        long seq = collapsedHudPanel.nextChatSeq();
        if(chatPanel != null){
            chatPanel.addMessage(new CollapsedChatEntry(seq, now, message), expanded && SidebarTools.ID_CHAT.equals(activeToolId));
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
