package mindustry.ui.sidebar;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;
import mindustry.ui.fragments.LeftSidebarFragment.*;

import static mindustry.Vars.*;

/**
 * Self-contained owner of the Collapsed HUD stack:
 * <ol>
 *   <li>Captured left-side server overlays ({@code serverHost}) with jitter grace, stable ordering, and height-shrink hold.</li>
 *   <li>Top fixed live tracker strip ({@code liveHost}) for persistent {@code [Always]} counters and active Power Deficit,
 *       with the matching {@code 0.50 * chatopacity} dark backdrop plate.</li>
 *   <li>Fading chronological chat + combined event watchers ({@code fadingHost}) with synchronized FLIP slide animations
 *       and active-behind-passive draw order.</li>
 * </ol>
 *
 * Centralizes reconciler and table lifecycles so {@link ChatFeedReconciler} slots and UI children can never drift out of sync.
 */
public final class CollapsedHudPanel{
    public static final int MAX_COLLAPSED_CHATS = 120;

    public interface ChatRowHost{
        String chatMessageFingerprint(String rawMsg, String targetLang);
        void populateChatMessageContent(Table container, String rawMsg, String targetLang, float maxWidth, @Nullable Floatp alphaSupplier);
        void onCollapsedChatClicked(String rawMsg, String targetLang);
        default void onCollapsedToolPillClicked(String toolId, @Nullable Runnable customAction){
            if(customAction != null) customAction.run();
        }
    }

    private final SidebarAlerts alerts;
    private final ChatRowHost chatHost;

    private final Table root;
    private final Table serverHost;
    private final Table liveHost;
    private final Table toolPillsHost;
    private final ChatFeedReconciler liveReconciler = new ChatFeedReconciler();
    private final ChatFeedReconciler.FlipFeedTable fadingHost;
    private final ChatFeedReconciler fadingReconciler = new ChatFeedReconciler();

    private final Seq<SidebarTools.ResolvedPill> activeToolPills = new Seq<>();
    private final StringBuilder pillFingerprintBuf = new StringBuilder();
    private String lastToolPillsFingerprint = "";
    private int toolPillsVersion = 1;
    private float lastRenderedPillsH = -1f;

    private final Seq<ServerOverlayEntry> serverOverlays = new Seq<>();
    private final ObjectMap<String, Long> serverOverlayOrderByKey = new ObjectMap<>();
    private long nextServerOverlayOrder = 1L;
    private int serverOverlaysVersion = 1;
    private int lastRenderedServerVersion = -1;

    private final Seq<CollapsedChatEntry> collapsedChats = new Seq<>();
    private final Seq<Object> renderedFeedItems = new Seq<>();
    private long nextChatSeq = 1L;
    private int collapsedFeedVersion = 1;

    private int lastRenderedFeedChatVersion = -1;
    private int lastRenderedFeedAlertsVersion = -1;
    private int lastRenderedLiveAlertsVersion = -1;
    private int lastRenderedFeedServerVersion = -1;
    private float lastRenderedBodyH = -1f;
    private float lastRenderedLiveH = -1f;
    private float lastFeedAvailHeight = -1f;

    public CollapsedHudPanel(SidebarAlerts alerts, ChatRowHost chatHost, Boolp visibleCond){
        this.alerts = alerts;
        this.chatHost = chatHost;

        root = new Table();
        root.touchable = Touchable.childrenOnly;
        root.top().left();
        root.margin(6f, 8f, 0f, 0f);

        serverHost = new Table();
        serverHost.touchable = Touchable.disabled;
        serverHost.top().left();
        root.add(serverHost).top().left().row();

        // Persistent live trackers share the exact same 0.50 * chatopacity dark backdrop plate as fading chat/events,
        // bounded strictly to the rendered child rows (never painting over trailing cell padBottom).
        liveHost = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                SnapshotSeq<Element> kids = getChildren();
                if(kids.size == 0) return;
                float opacity = Core.settings.getInt("chatopacity", 100) / 100f;
                if(opacity <= 0.01f) return;
                float minBot = Float.POSITIVE_INFINITY;
                float maxTop = Float.NEGATIVE_INFINITY;
                for(int i = 0; i < kids.size; i++){
                    Element child = kids.get(i);
                    float bot = Math.round(y + child.y + child.translation.y);
                    float top = Math.round(y + child.y + child.translation.y + child.getHeight());
                    if(bot < minBot) minBot = bot;
                    if(top > maxTop) maxTop = top;
                }
                int x0 = Math.round(x);
                int w0 = Math.round(x + width) - x0;
                if(w0 > 0 && maxTop > minBot){
                    Draw.color(0f, 0f, 0f, 0.50f * opacity * parentAlpha);
                    Fill.crect(x0, minBot, w0, maxTop - minBot);
                    Draw.reset();
                }
            }
        };
        liveHost.touchable = Touchable.childrenOnly;
        liveHost.top().left();
        root.add(liveHost).top().left().row();

        // Compact structured status pills supplied by registered SidebarTools.
        toolPillsHost = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                SnapshotSeq<Element> kids = getChildren();
                if(kids.size == 0) return;
                float opacity = Core.settings.getInt("chatopacity", 100) / 100f;
                if(opacity <= 0.01f) return;
                int x0 = Math.round(x);
                int w0 = Math.round(x + width) - x0;
                int y0 = Math.round(y);
                int h0 = Math.round(y + height) - y0;
                if(w0 > 0 && h0 > 0){
                    Draw.color(0f, 0f, 0f, 0.50f * opacity * parentAlpha);
                    Fill.crect(x0, y0, w0, h0);
                    Draw.reset();
                }
            }
        };
        toolPillsHost.touchable = Touchable.childrenOnly;
        toolPillsHost.top().left();
        root.add(toolPillsHost).top().left().padBottom(2f).row();

        fadingHost = new ChatFeedReconciler.FlipFeedTable(){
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
                    Element child = kids.get(k);
                    if(child instanceof ChatFeedReconciler.FlipSlotTable fs && fs.isActiveMover()){
                        continue;
                    }
                    Object item = renderedFeedItems.get(k);
                    float alpha = item instanceof CollapsedChatEntry chat
                        ? chat.alpha()
                        : ((SidebarAlerts.AlertEntry)item).collapsedAlpha();
                    float visY = child.y + child.translation.y;
                    float bot = Math.round(y + visY);
                    float top = Float.isNaN(prevBot) ? Math.round(y + visY + child.getHeight()) : Math.max(bot, prevBot);
                    prevBot = bot;
                    if(runAlpha < 0f){
                        runTop = top;
                        runBot = bot;
                        runAlpha = alpha;
                    }else if(Math.abs(alpha - runAlpha) < 0.005f){
                        runBot = Math.min(runBot, bot);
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
        fadingHost.touchable = Touchable.childrenOnly;
        fadingHost.top().left();
        root.add(fadingHost).top().left();

        root.visible(() -> visibleCond.get()
            && (!serverOverlays.isEmpty()
                || alerts.hasVisibleCollapsed()
                || !activeToolPills.isEmpty()
                || !collapsedChats.isEmpty()));
    }

    public Table root(){ return root; }
    public Table liveHost(){ return liveHost; }
    public Table toolPillsHost(){ return toolPillsHost; }
    public Table fadingHost(){ return fadingHost; }
    public Seq<SidebarTools.ResolvedPill> activeToolPills(){ return activeToolPills; }

    public void invalidateToolPills(){
        toolPillsVersion++;
        lastToolPillsFingerprint = "";
    }
    public ChatFeedReconciler liveReconciler(){ return liveReconciler; }
    public ChatFeedReconciler fadingReconciler(){ return fadingReconciler; }
    public float lastFeedAvailHeight(){ return lastFeedAvailHeight; }

    // ---- Server overlays ----

    public Seq<ServerOverlayEntry> getServerOverlays(){
        return serverOverlays;
    }

    public boolean hasServerOverlays(){
        return !serverOverlays.isEmpty();
    }

    public void putServerOverlay(String info, @Nullable String id, float duration, int align, int top, int left, int bottom, int right){
        String key = mindustry.ui.fragments.LeftSidebarFragment.serverOverlayKey(id, align, top, left, bottom, right);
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
        long stableOrder = serverOverlayOrderByKey.get(key, () -> nextServerOverlayOrder++);
        serverOverlays.add(new ServerOverlayEntry(key, id, align, top, left, bottom, right, stableOrder, info, duration));
        serverOverlays.sort((a, b) -> {
            int cmp = Integer.compare(a.top, b.top);
            if(cmp != 0) return cmp;
            cmp = Integer.compare(a.left, b.left);
            if(cmp != 0) return cmp;
            cmp = Long.compare(a.order, b.order);
            if(cmp != 0) return cmp;
            return a.key.compareTo(b.key);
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
        serverOverlayOrderByKey.clear();
        if(!serverOverlays.isEmpty()){
            serverOverlays.clear();
            serverOverlaysVersion++;
        }
        serverHost.clearChildren();
        lastRenderedServerVersion = -1;
    }

    public void tickServerOverlays(float dt){
        if(serverOverlays.isEmpty()) return;
        boolean changed = false;
        for(int i = serverOverlays.size - 1; i >= 0; i--){
            ServerOverlayEntry e = serverOverlays.get(i);
            if(!e.infinite){
                e.remainingSec -= dt;
                if(e.remainingSec <= -ServerOverlayEntry.REFRESH_GRACE_SEC){
                    serverOverlays.remove(i);
                    changed = true;
                }
            }
        }
        if(changed){
            serverOverlaysVersion++;
        }
    }

    // ---- Collapsed fading chats ----

    public Seq<CollapsedChatEntry> getCollapsedChats(){
        return collapsedChats;
    }

    public boolean hasCollapsedChats(){
        return !collapsedChats.isEmpty();
    }

    public long nextChatSeq(){
        return nextChatSeq++;
    }

    public void addCollapsedChat(CollapsedChatEntry entry){
        if(entry == null) return;
        collapsedChats.add(entry);
        while(collapsedChats.size > MAX_COLLAPSED_CHATS){
            collapsedChats.remove(0);
        }
        collapsedFeedVersion++;
    }

    public void addCollapsedChat(String message, long timestampMillis){
        if(message == null) return;
        addCollapsedChat(new CollapsedChatEntry(nextChatSeq++, timestampMillis, message));
    }

    public void tickCollapsedChats(float dt){
        if(collapsedChats.isEmpty()) return;
        boolean changed = false;
        for(int i = collapsedChats.size - 1; i >= 0; i--){
            CollapsedChatEntry e = collapsedChats.get(i);
            e.remainingSec -= dt;
            if(e.remainingSec <= 0f){
                collapsedChats.remove(i);
                changed = true;
            }
        }
        if(changed){
            collapsedFeedVersion++;
        }
    }

    public void clearCollapsedChats(){
        collapsedChats.clear();
        renderedFeedItems.clear();
        // Always clear reconcilers atomically alongside their host tables (zero detached Slot leaks).
        liveReconciler.clear(liveHost);
        fadingReconciler.clear(fadingHost);
        collapsedFeedVersion++;
        lastRenderedFeedChatVersion = -1;
        lastRenderedFeedAlertsVersion = -1;
        lastRenderedLiveAlertsVersion = -1;
        lastRenderedFeedServerVersion = -1;
        lastRenderedLiveH = -1f;
    }

    public void bumpFeedVersion(){
        collapsedFeedVersion++;
    }

    public void invalidateAlerts(){
        collapsedFeedVersion++;
        lastRenderedFeedAlertsVersion = -1;
        lastRenderedLiveAlertsVersion = -1;
    }

    public Seq<Object> buildMergedFeedChronological(){
        Seq<Object> merged = new Seq<>();
        for(int i = 0; i < alerts.entries.size; i++){
            SidebarAlerts.AlertEntry ae = alerts.entries.get(i);
            if(ae.isVisibleInCollapsed()){
                merged.add(ae);
            }
        }
        for(int i = 0; i < collapsedChats.size; i++){
            merged.add(collapsedChats.get(i));
        }
        sortChronological(merged);
        return merged;
    }

    public Seq<Object> buildFadingFeedChronological(){
        Seq<Object> merged = new Seq<>();
        for(int i = 0; i < alerts.entries.size; i++){
            SidebarAlerts.AlertEntry ae = alerts.entries.get(i);
            if(!ae.persistentState && ae.isVisibleInCollapsed()){
                merged.add(ae);
            }
        }
        for(int i = 0; i < collapsedChats.size; i++){
            merged.add(collapsedChats.get(i));
        }
        sortChronological(merged);
        return merged;
    }

    private static void sortChronological(Seq<Object> items){
        items.sort((a, b) -> {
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
    }

    // ---- Sync / Render ----

    public void sync(boolean sidebarClosed, float bodyH){
        syncServerHost(sidebarClosed);
        syncFeedHosts(sidebarClosed, bodyH);
    }

    private void syncServerHost(boolean sidebarClosed){
        if(!sidebarClosed || serverOverlays.isEmpty()){
            if(lastRenderedServerVersion != 0){
                lastRenderedServerVersion = 0;
                for(int i = 0; i < serverOverlays.size; i++){
                    serverOverlays.get(i).label = null;
                }
                serverHost.clearChildren();
            }
            return;
        }

        if(lastRenderedServerVersion == serverOverlaysVersion) return;
        lastRenderedServerVersion = serverOverlaysVersion;
        serverHost.clearChildren();

        float rowW = SidebarTheme.DRAWER_WIDTH - 4f;
        for(int i = 0; i < serverOverlays.size; i++){
            final ServerOverlayEntry e = serverOverlays.get(i);
            Table card = new Table(){
                @Override
                public float getPrefHeight(){
                    float natural = super.getPrefHeight();
                    if(natural > e.heldMinHeight){
                        e.heldMinHeight = natural;
                        e.shrinkHoldSec = 0f;
                    }
                    return Math.max(natural, e.heldMinHeight);
                }

                @Override
                public void act(float delta){
                    super.act(delta);
                    float natural = super.getPrefHeight();
                    if(natural >= e.heldMinHeight - 0.5f){
                        e.heldMinHeight = Math.max(e.heldMinHeight, natural);
                        e.shrinkHoldSec = 0f;
                    }else{
                        e.shrinkHoldSec += Time.delta / 60f;
                        if(e.shrinkHoldSec >= ServerOverlayEntry.SHRINK_HOLD_SEC){
                            e.heldMinHeight = natural;
                            e.shrinkHoldSec = 0f;
                            invalidateHierarchy();
                        }
                    }
                }

                @Override
                protected void drawBackground(float x, float y){
                    Draw.color(0f, 0f, 0f, 0.56f * parentAlpha);
                    Fill.crect(x, y, width, height);
                    Draw.color(0.78f, 0.86f, 0.96f, 0.80f * parentAlpha);
                    Tex.sideline.draw(x, y, Scl.scl(5f), height);
                    Draw.reset();
                }
            };
            card.top().left().margin(4f, 10f, 4f, 6f);
            Label lbl = card.add(e.text, Styles.smallOutlineLabel).wrap().width(SidebarTheme.DRAWER_WIDTH - 20f).top().left().get();
            e.label = lbl;
            serverHost.add(card).width(rowW).left().padBottom(3f).row();
        }
    }

    private void syncFeedHosts(boolean sidebarClosed, float bodyH){
        if(!sidebarClosed || (!alerts.hasVisibleCollapsed() && collapsedChats.isEmpty())){
            if(lastRenderedFeedChatVersion != 0 || lastRenderedFeedAlertsVersion != 0 || lastRenderedLiveAlertsVersion != 0){
                lastRenderedFeedChatVersion = 0;
                lastRenderedFeedAlertsVersion = 0;
                lastRenderedLiveAlertsVersion = 0;
                lastRenderedFeedServerVersion = -1;
                lastRenderedLiveH = -1f;
                renderedFeedItems.clear();
                liveReconciler.clear(liveHost);
                fadingReconciler.clear(fadingHost);
            }
            return;
        }

        float rowW = SidebarTheme.DRAWER_WIDTH - 4f;

        // 1. Top live strip (persistent trackers: [Always] counters, active Power Deficit) - updated in-place.
        int alertsLiveVer = alerts.liveVersion();
        if(lastRenderedLiveAlertsVersion != alertsLiveVer){
            lastRenderedLiveAlertsVersion = alertsLiveVer;
            Seq<ChatFeedReconciler.RowSpec> liveSpecs = new Seq<>();
            for(int i = 0; i < alerts.entries.size; i++){
                SidebarAlerts.AlertEntry ae = alerts.entries.get(i);
                if(ae.persistentState && ae.isVisibleInCollapsed()){
                    liveSpecs.add(new ChatFeedReconciler.RowSpec(
                        "clive:" + ae.id,
                        AlertRowView.fingerprint(alerts, ae),
                        rowW,
                        2f,
                        slot -> slot.add(AlertRowView.build(alerts, ae, false, rowW)).width(rowW).left()
                    ));
                }
            }
            liveReconciler.reconcile(liveHost, liveSpecs);
        }

        // 1b. Registered SidebarTool collapsed-edge status pills (structured, capped, user-togglable).
        syncToolPills(rowW);

        float serverH = serverHost.getPrefHeight();
        float liveH = liveHost.getPrefHeight();
        float pillsH = toolPillsHost.getPrefHeight();
        boolean liveHeightChanged = lastRenderedLiveH < 0f || Math.abs(liveH - lastRenderedLiveH) > 1f
            || lastRenderedPillsH < 0f || Math.abs(pillsH - lastRenderedPillsH) > 1f;

        // 2. Fading chronological chat + combined event watchers - height-gated so live number ticks don't rebuild chat.
        int alertsColVer = alerts.collapsedVersion();
        if(!liveHeightChanged
            && lastRenderedFeedChatVersion == collapsedFeedVersion
            && lastRenderedFeedAlertsVersion == alertsColVer
            && lastRenderedFeedServerVersion == serverOverlaysVersion
            && Math.abs(bodyH - lastRenderedBodyH) <= 4f){
            return;
        }

        float availPx = Math.max(Scl.scl(80f), bodyH - Scl.scl(18f) - serverH - liveH - pillsH);
        lastRenderedFeedChatVersion = collapsedFeedVersion;
        lastRenderedFeedAlertsVersion = alertsColVer;
        lastRenderedFeedServerVersion = serverOverlaysVersion;
        lastRenderedBodyH = bodyH;
        lastRenderedLiveH = liveH;
        lastRenderedPillsH = pillsH;
        lastFeedAvailHeight = availPx;

        String targetLang = ChatTranslator.resolveTargetLanguage();
        Seq<Object> merged = buildFadingFeedChronological();
        Seq<Object> keptItems = new Seq<>();
        Seq<Table> keptWidgets = new Seq<>();
        FloatSeq keptHeights = new FloatSeq();
        float usedPx = 0f;

        for(int i = merged.size - 1; i >= 0; i--){
            Object item = merged.get(i);
            Table widget;
            float itemH;
            if(item instanceof SidebarAlerts.AlertEntry ae){
                widget = AlertRowView.build(alerts, ae, false, rowW);
                widget.setWidth(Scl.scl(rowW));
                itemH = widget.getPrefHeight() + Scl.scl(2f);
            }else{
                widget = buildCollapsedChatRow((CollapsedChatEntry)item, targetLang);
                widget.setWidth(Scl.scl(rowW));
                itemH = widget.getPrefHeight();
            }

            if(keptItems.isEmpty()){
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

        renderedFeedItems.clear();
        Seq<ChatFeedReconciler.RowSpec> specs = new Seq<>(keptItems.size);
        for(int i = keptItems.size - 1; i >= 0; i--){
            Object item = keptItems.get(i);
            final Table prebuilt = keptWidgets.get(i);
            renderedFeedItems.add(item);
            if(item instanceof SidebarAlerts.AlertEntry ae){
                specs.add(new ChatFeedReconciler.RowSpec(
                    "calert:" + ae.id,
                    AlertRowView.fingerprint(alerts, ae),
                    rowW,
                    2f,
                    slot -> slot.add(prebuilt).width(rowW).left()
                ));
            }else{
                CollapsedChatEntry chat = (CollapsedChatEntry)item;
                specs.add(new ChatFeedReconciler.RowSpec(
                    "cchat:" + chat.seq,
                    chatHost.chatMessageFingerprint(chat.message, targetLang),
                    rowW,
                    0f,
                    slot -> slot.add(prebuilt).width(rowW).left()
                ));
            }
        }
        fadingReconciler.reconcile(fadingHost, specs, true, true, -1f);
    }

    private Table buildCollapsedChatRow(CollapsedChatEntry chat, String targetLang){
        float opacity = Core.settings.getInt("chatopacity", 100) / 100f;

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
                chatHost.onCollapsedChatClicked(chat.message, targetLang);
            }
        };
        clickRef[0] = click;
        line.addListener(click);

        chatHost.populateChatMessageContent(line, chat.message, targetLang, SidebarTheme.DRAWER_WIDTH - 16f, () -> opacity * chat.alpha());
        return line;
    }

    private void syncToolPills(float rowW){
        SidebarTools.collectActivePills(activeToolPills);
        pillFingerprintBuf.setLength(0);
        pillFingerprintBuf.append(toolPillsVersion).append('|');
        for(int i = 0; i < activeToolPills.size; i++){
            SidebarTools.ResolvedPill rp = activeToolPills.get(i);
            pillFingerprintBuf.append(rp.tool.id).append('=')
                .append(rp.pill.sanitizedText()).append('#')
                .append(rp.pill.accentColor != null ? rp.pill.accentColor.rgba() : 0).append('|');
            if(rp.pill.subtitle != null) pillFingerprintBuf.append(rp.pill.subtitle).append('|');
        }
        String fp = pillFingerprintBuf.toString();
        if(fp.equals(lastToolPillsFingerprint)) return;
        lastToolPillsFingerprint = fp;

        toolPillsHost.clearChildren();
        for(int i = 0; i < activeToolPills.size; i++){
            SidebarTools.ResolvedPill rp = activeToolPills.get(i);
            toolPillsHost.add(buildToolPillRow(rp, rowW)).width(rowW).left().row();
        }
    }

    private Table buildToolPillRow(SidebarTools.ResolvedPill rp, float rowW){
        float opacity = Core.settings.getInt("chatopacity", 100) / 100f;
        Color accent = rp.pill.accentColor != null ? rp.pill.accentColor : Pal.accent;
        final ClickListener[] clickRef = new ClickListener[1];

        Table row = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                ClickListener cl = clickRef[0];
                if(cl == null || opacity <= 0.01f) return;
                if(cl.isPressed()){
                    Draw.color(accent, 0.24f * opacity);
                    Fill.crect(x, y, width, height);
                }else if(cl.isOver()){
                    Draw.color(1f, 1f, 1f, 0.12f * opacity);
                    Fill.crect(x, y, width, height);
                }
                Draw.color(accent, 0.90f * opacity);
                Fill.crect(x, y + Scl.scl(2f), Scl.scl(3f), Math.max(0f, height - Scl.scl(4f)));
                Draw.reset();
            }
        };
        row.touchable = Touchable.enabled;
        row.left().margin(3f, 8f, 3f, 6f);

        ClickListener click = new ClickListener(){
            @Override
            public void clicked(InputEvent event, float x, float y){
                chatHost.onCollapsedToolPillClicked(rp.tool.id, rp.pill.onClick);
            }
        };
        clickRef[0] = click;
        row.addListener(click);

        arc.scene.style.Drawable icon = rp.pill.icon != null ? rp.pill.icon : rp.tool.resolveIcon();
        if(icon != null){
            row.image(icon).scaling(Scaling.fit).size(14f).color(accent).padRight(6f);
        }
        Label textLbl = row.add(rp.pill.sanitizedText(), Styles.smallOutlineLabel)
            .color(Color.white).left().growX().minWidth(0f).get();
        textLbl.setEllipsis(true);

        String sub = rp.pill.subtitle != null ? rp.pill.subtitle : rp.tool.resolveTitle();
        if(sub != null && !sub.isEmpty()){
            Label subLbl = row.add(sub, Styles.smallOutlineLabel).color(Color.lightGray).right().padLeft(6f).get();
            subLbl.setFontScale(0.85f);
        }
        return row;
    }
}
