package mindustry.ui.sidebar;

import arc.*;
import arc.Input.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.TextField.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;
import mindustry.ui.fragments.LeftSidebarFragment.*;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Self-contained owner of the Expanded Chat tab:
 * <ul>
 *   <li>Filter bar ({@code All / Chat / Watchers})</li>
 *   <li>Top live tracker strip ({@code liveHost}) reconciled in-place with scroll-anchor compensation</li>
 *   <li>Chronological scrolling feed ({@code messagesList}) with synchronized FLIP animations (skipped when hidden)</li>
 *   <li>Chat input bar, send-language selector popover, and shared translation rendering for {@link CollapsedHudPanel}</li>
 * </ul>
 */
public final class ChatPanel implements CollapsedHudPanel.ChatRowHost{
    public enum ChatFeedFilter{
        all("All"),
        chatOnly("Chat"),
        watchersOnly("Watchers");
        public final String label;
        ChatFeedFilter(String label){ this.label = label; }
        public String localizedLabel(){
            return Core.bundle != null ? Core.bundle.get("sidebar.chat.filter." + name(), label) : label;
        }
    }

    public interface Host{
        boolean isButtonHovered(Element btn);
        boolean isPointOverActor(@Nullable Element elem, float stageX, float stageY);
        void guardScrollFocus(ScrollPane pane);
        Table createScrollBottomOverlay(ScrollPane pane, Boolp pausedAutoScroll, Intp pendingCount, Runnable onJump);
        boolean isAtBottom(@Nullable ScrollPane pane);
        void scrollToBottom(@Nullable ScrollPane pane);
        void scrollToBottomInstant(@Nullable ScrollPane pane);
        void onTranslationChanged();
    }

    private final SidebarAlerts alerts;
    private final Host host;

    private final Table page;
    private final Table liveHost;
    private final ChatFeedReconciler liveReconciler = new ChatFeedReconciler();
    private final ChatFeedReconciler.FlipFeedTable messagesList;
    private final ChatFeedReconciler feedReconciler = new ChatFeedReconciler();
    private final ScrollPane scroll;
    private final TextField inputField;
    private @Nullable Table sendLangPopoverCard;
    private @Nullable Table sendTrBtnRef;

    private ChatFeedFilter feedFilter = ChatFeedFilter.all;
    private ChatFeedFilter lastLiveFilter = ChatFeedFilter.all;
    private boolean sendLangPopoverOpen = false;
    private int unreadCount = 0;
    private int pendingBelow = 0;
    private boolean autoScroll = true;
    private boolean scrollPendingLayout = false;
    private int scrollTaskSeq = 0;
    private boolean lastTabVisible = false;

    private final ObjectSet<String> hiddenTranslationKeys = new ObjectSet<>();
    private final Seq<CollapsedChatEntry> logEntries = new Seq<>();

    private int chatVersion = 1;
    private int lastChatVersion = -1;
    private int lastTimelineAlertsVersion = -1;
    private int lastLiveAlertsVersion = -1;

    public ChatPanel(SidebarAlerts alerts, Host host){
        this.alerts = alerts;
        this.host = host;

        page = new Table();
        page.top().left();

        Table topStack = new Table();
        topStack.top().left().margin(SidebarTheme.HEADER_HEIGHT + 4f, 6f, 2f, 6f);

        Table filterBar = new Table();
        filterBar.left();
        for(ChatFeedFilter f : ChatFeedFilter.values()){
            Table fb = WatcherRuleDialog.createChamferButton(f.localizedLabel(), Pal.accent, () -> feedFilter == f, () -> {
                if(feedFilter != f){
                    feedFilter = f;
                    chatVersion++;
                }
            });
            filterBar.add(fb).height(24f).padRight(4f);
        }
        topStack.add(filterBar).left().row();

        liveHost = new Table();
        liveHost.top().left();
        topStack.add(liveHost).width(SidebarTheme.DRAWER_WIDTH - 16f).left().padTop(2f).row();

        page.add(topStack).width(SidebarTheme.DRAWER_WIDTH).top().left().row();

        messagesList = new ChatFeedReconciler.FlipFeedTable();
        messagesList.top().left().margin(4f, 8f, 4f, 8f);

        scroll = new ScrollPane(messagesList, Styles.noBarPane);
        scroll.setScrollingDisabled(true, false);
        scroll.setFadeScrollBars(true);
        host.guardScrollFocus(scroll);

        Table chatJump = host.createScrollBottomOverlay(scroll, () -> !autoScroll, () -> pendingBelow, () -> {
            pendingBelow = 0;
            autoScroll = true;
            scheduleScrollBottom();
        });

        Table sendLangPopoverWrap = buildSendLangPopover();
        page.stack(scroll, chatJump, sendLangPopoverWrap).width(SidebarTheme.DRAWER_WIDTH).growY().top().left().row();

        inputField = new TextField("", new TextFieldStyle(scene.getStyle(TextFieldStyle.class)));
        Table inputBar = buildInputBar(inputField);
        page.add(inputBar).width(SidebarTheme.DRAWER_WIDTH).height(30f).left();
    }

    private Table buildSendLangPopover(){
        Table wrap = new Table();
        wrap.bottom().right().margin(0f, 0f, 4f, 6f);
        wrap.visible(() -> sendLangPopoverOpen);

        sendLangPopoverCard = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(8f);
                Draw.color(0.082f, 0.098f, 0.133f, 0.96f * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(Pal.accent, 0.55f * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.2f));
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
        popHeader.add("[accent]" + Core.bundle.get("sidebar.chat.sendas", "SEND AS") + "[]", Styles.smallLabel).left().growX();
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
                    boolean over = host.isButtonHovered(this);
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
        host.guardScrollFocus(langScroll);
        sendLangPopoverCard.add(langScroll).width(156f).maxHeight(210f).top().left();

        wrap.add(sendLangPopoverCard).width(164f);
        return wrap;
    }

    private Table buildInputBar(TextField field){
        Table inputBar = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.28f * parentAlpha);
                SidebarTheme.fillBottomRightChamferedRect(x, y, width, height, Scl.scl(12f - SidebarTheme.FRAME_BORDER));
                Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                Fill.crect(x, y + height - Scl.scl(1f), width, Scl.scl(1f));
                Draw.reset();
            }
        };
        inputBar.left().margin(2f, 6f, 2f, 12f);

        Label prompt = inputBar.add(">").color(Color.white).padRight(5f).get();
        prompt.setFontScale(0.9f);

        field.setMaxLength(maxTextLength);
        field.getStyle().background = null;
        field.getStyle().fontColor = Color.white;
        field.setStyle(field.getStyle());
        String defaultPh = Core.bundle.get("sidebar.chat.placeholder", "Message or /command...");
        field.setMessageText(defaultPh);
        final String[] lastPlaceholder = {defaultPh};
        field.update(() -> {
            String nextPh;
            if(ForkQoL.chatSendTranslateLang != null && !ForkQoL.chatSendTranslateLang.isEmpty()){
                ChatTranslator.LanguageOption opt = ChatTranslator.getLanguageOption(ForkQoL.chatSendTranslateLang);
                String langName = opt != null ? opt.displayName : ForkQoL.chatSendTranslateLang;
                nextPh = Core.bundle.format("sidebar.chat.translateplaceholder", langName);
            }else{
                nextPh = Core.bundle.get("sidebar.chat.placeholder", "Message or /command...");
            }
            if(!nextPh.equals(lastPlaceholder[0])){
                lastPlaceholder[0] = nextPh;
                field.setMessageText(nextPh);
            }
        });
        field.typed(c -> {
            if(ui != null && ui.chatfrag != null){
                ui.chatfrag.expandEmojiInField(field, c);
            }
        });
        inputBar.add(field).growX().minWidth(40f).height(26f);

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
            boolean over = host.isButtonHovered(sendTrBtn);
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
                    String langDisp = opt != null ? opt.displayName + " (" + opt.code + ")" : sendLang;
                    return Core.bundle.format("sidebar.chat.sendtranslate.on", langDisp);
                }
                return Core.bundle.get("sidebar.chat.sendtranslate.off", "[lightgray]Send Translate: OFF[]\n[lightgray]Left-click: Select language[]");
            }).style(Styles.smallLabel);
        }));
        inputBar.add(sendTrBtn).height(24f).padLeft(4f).right();
        return inputBar;
    }

    public Table page(){ return page; }
    public TextField inputField(){ return inputField; }
    public ScrollPane scroll(){ return scroll; }
    public int unreadCount(){ return unreadCount; }
    public boolean autoScroll(){ return autoScroll; }
    public boolean isSendLangPopoverOpen(){ return sendLangPopoverOpen; }

    public void closeSendLangPopover(){
        sendLangPopoverOpen = false;
    }

    public void handleOutsideClickForPopover(float mx, float my){
        if(!sendLangPopoverOpen) return;
        boolean overPopover = sendLangPopoverCard != null && host.isPointOverActor(sendLangPopoverCard, mx, my);
        boolean overBtn = sendTrBtnRef != null && host.isPointOverActor(sendTrBtnRef, mx, my);
        if(!overPopover && !overBtn){
            sendLangPopoverOpen = false;
        }
    }

    public void clearUnreadAndFollow(){
        unreadCount = 0;
        feedReconciler.cancelAnimations();
        if(autoScroll){
            snapScrollBottom();
        }else{
            snapVisualScroll();
        }
    }

    public void resetAutoScrollToBottom(){
        autoScroll = true;
        pendingBelow = 0;
        if(lastTabVisible){
            scheduleScrollBottom();
        }else{
            snapScrollBottom();
        }
    }

    public void snapScrollBottom(){
        scrollTaskSeq++;
        scrollPendingLayout = false;
        host.scrollToBottomInstant(scroll);
    }

    public void snapVisualScroll(){
        scrollTaskSeq++;
        scrollPendingLayout = false;
        feedReconciler.cancelAnimations();
        scroll.layout();
        if(autoScroll){
            host.scrollToBottomInstant(scroll);
        }else{
            scroll.updateVisualScroll();
        }
    }

    public void scheduleScrollBottom(){
        scrollPendingLayout = true;
        int seq = ++scrollTaskSeq;
        Time.runTask(0f, () -> {
            if(seq != scrollTaskSeq) return;
            scrollPendingLayout = false;
            if(lastTabVisible){
                host.scrollToBottom(scroll);
            }else{
                host.scrollToBottomInstant(scroll);
            }
        });
    }

    public void updateAutoScrollState(boolean chatFullyVisible){
        if(chatFullyVisible && !scrollPendingLayout){
            if(autoScroll && !host.isAtBottom(scroll)){
                autoScroll = false;
            }else if(!autoScroll && host.isAtBottom(scroll)){
                autoScroll = true;
                pendingBelow = 0;
            }
        }
    }

    public void cancelAnimations(){
        feedReconciler.cancelAnimations();
    }

    public void invalidate(){
        chatVersion++;
        lastTimelineAlertsVersion = -1;
        lastLiveAlertsVersion = -1;
    }

    public void bumpVersion(){
        chatVersion++;
    }

    public void addMessage(CollapsedChatEntry entry, boolean chatCurrentlyActive){
        logEntries.add(entry);
        chatVersion++;
        if(!chatCurrentlyActive){
            unreadCount++;
        }
        if(!autoScroll){
            pendingBelow++;
        }
    }

    public void clearAll(){
        chatVersion++;
        unreadCount = 0;
        pendingBelow = 0;
        autoScroll = true;
        sendLangPopoverOpen = false;
        hiddenTranslationKeys.clear();
        logEntries.clear();
        // Always clear both reconcilers atomically alongside their host tables.
        liveReconciler.clear(liveHost);
        feedReconciler.clear(messagesList);
        lastChatVersion = -1;
        lastTimelineAlertsVersion = -1;
        lastLiveAlertsVersion = -1;
    }

    // ---- Shared ChatRowHost implementation (used by both ChatPanel and CollapsedHudPanel) ----

    @Override
    public void populateChatMessageContent(Table container, String rawMsg, String targetLang, float maxWidth, @Nullable Floatp alphaSupplier){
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
                display = rawMsg + " [lightgray](" + Core.bundle.get("sidebar.chat.translating", "translating...") + ")[]";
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

    @Override
    public String chatMessageFingerprint(String rawMsg, String targetLang){
        String cacheKey = ChatTranslator.cacheKeyForIncoming(rawMsg, targetLang);
        ChatTranslator.TranslationRecord rec = ChatTranslator.getCachedIncoming(rawMsg, targetLang);
        boolean inFlight = ChatTranslator.isInFlightIncoming(rawMsg, targetLang);
        boolean hidden = hiddenTranslationKeys.contains(cacheKey);
        return targetLang
            + "|" + (inFlight ? '1' : '0')
            + "|" + (hidden ? '1' : '0')
            + "|" + (rec != null ? (rec.error ? "E:" + rec.displayText : "T:" + rec.plainText) : "N");
    }

    @Override
    public void onCollapsedChatClicked(String rawMsg, String targetLang){
        toggleOrTranslateChatMessage(rawMsg, targetLang);
    }

    public void toggleOrTranslateChatMessage(String rawMsg, String targetLang){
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
            host.onTranslationChanged();
        }else{
            hiddenTranslationKeys.remove(cacheKey);
            ChatTranslator.translateIncomingAsync(rawMsg, targetLang, false, res -> {
                chatVersion++;
                host.onTranslationChanged();
            });
            chatVersion++;
            host.onTranslationChanged();
        }
    }

    private Table buildChatMessageRow(String rawMsg, String targetLang){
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

        populateChatMessageContent(msgRow, rawMsg, targetLang, SidebarTheme.DRAWER_WIDTH - 24f, null);
        return msgRow;
    }

    // ---- Sync ----

    public void sync(boolean chatTabVisible){
        lastTabVisible = chatTabVisible;
        syncLiveTrackers(chatTabVisible);
        if(!chatTabVisible){
            feedReconciler.cancelAnimations();
            if(!scrollPendingLayout && Math.abs(scroll.getVisualScrollY() - scroll.getScrollY()) > 0.5f){
                scroll.updateVisualScroll();
            }
        }

        int alertsTimelineVer = alerts.timelineVersion();
        if((lastChatVersion == chatVersion && lastTimelineAlertsVersion == alertsTimelineVer) || ui == null || ui.chatfrag == null) return;
        lastChatVersion = chatVersion;
        lastTimelineAlertsVersion = alertsTimelineVer;

        boolean follow = autoScroll;
        float prevScrollY = scroll.getScrollY();
        String targetLang = ChatTranslator.resolveTargetLanguage();

        Seq<Object> items = new Seq<>();
        if(feedFilter != ChatFeedFilter.watchersOnly){
            for(int i = 0; i < logEntries.size; i++){
                items.add(logEntries.get(i));
            }
        }
        if(feedFilter != ChatFeedFilter.chatOnly){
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

        float rowW = SidebarTheme.DRAWER_WIDTH - 16f;
        Seq<ChatFeedReconciler.RowSpec> specs = new Seq<>(Math.max(1, items.size));
        if(items.isEmpty()){
            String emptyMsg = switch(feedFilter){
                case all -> "[lightgray]" + Core.bundle.get("sidebar.chat.empty.all", "Press Enter to chat or type /commands.") + "[]";
                case chatOnly -> "[lightgray]" + Core.bundle.get("sidebar.chat.empty.chat", "No chat messages yet.") + "[]";
                case watchersOnly -> "[lightgray]" + Core.bundle.get("sidebar.chat.empty.watchers", "No watcher events yet.") + "[]";
            };
            specs.add(new ChatFeedReconciler.RowSpec("empty:" + feedFilter.ordinal(), emptyMsg, SidebarTheme.DRAWER_WIDTH - 24f, 2f,
                slot -> slot.add(emptyMsg, Styles.smallLabel).wrap().width(SidebarTheme.DRAWER_WIDTH - 24f).left()));
        }else{
            for(int i = 0; i < items.size; i++){
                Object item = items.get(i);
                if(item instanceof SidebarAlerts.AlertEntry ae){
                    specs.add(new ChatFeedReconciler.RowSpec(
                        "alert:" + ae.id,
                        AlertRowView.fingerprint(alerts, ae),
                        rowW,
                        2f,
                        slot -> slot.add(AlertRowView.build(alerts, ae, true, rowW)).width(rowW).left()
                    ));
                }else{
                    CollapsedChatEntry entry = (CollapsedChatEntry)item;
                    String rawMsg = entry.message;
                    specs.add(new ChatFeedReconciler.RowSpec(
                        "chat:" + entry.seq,
                        chatMessageFingerprint(rawMsg, targetLang),
                        rowW,
                        2f,
                        slot -> slot.add(buildChatMessageRow(rawMsg, targetLang)).width(rowW).left()
                    ));
                }
            }
        }

        boolean listTopAnchored = !follow || scroll.getMaxY() <= 1f;
        ChatFeedReconciler.ReconcileResult result = feedReconciler.reconcile(
            messagesList, specs, chatTabVisible, listTopAnchored, follow ? -1f : prevScrollY, scroll::layout
        );
        if(!chatTabVisible){
            feedReconciler.cancelAnimations();
        }
        if(follow){
            pendingBelow = 0;
            if(result.fullRebuild || !chatTabVisible){
                snapScrollBottom();
            }else if(result.appended > 0 || result.updated > 0){
                scheduleScrollBottom();
            }
        }else{
            if(result.movedToBottom > 0){
                pendingBelow += result.movedToBottom;
            }
            if(result.fullRebuild){
                scroll.layout();
                scroll.setScrollYForce(Math.max(0f, prevScrollY - result.movedAboveHeight));
            }
            if(!chatTabVisible){
                scroll.updateVisualScroll();
            }
        }
    }

    private void syncLiveTrackers(boolean chatTabVisible){
        int liveVer = alerts.liveVersion();
        if(lastLiveAlertsVersion == liveVer && lastLiveFilter == feedFilter) return;
        lastLiveAlertsVersion = liveVer;
        lastLiveFilter = feedFilter;

        float oldLiveH = liveHost.getPrefHeight();
        float rowW = SidebarTheme.DRAWER_WIDTH - 16f;
        Seq<ChatFeedReconciler.RowSpec> liveSpecs = new Seq<>();
        if(feedFilter != ChatFeedFilter.chatOnly){
            for(int i = 0; i < alerts.entries.size; i++){
                SidebarAlerts.AlertEntry ae = alerts.entries.get(i);
                if(ae.persistentState){
                    liveSpecs.add(new ChatFeedReconciler.RowSpec(
                        "live:" + ae.id,
                        AlertRowView.fingerprint(alerts, ae),
                        rowW,
                        2f,
                        slot -> slot.add(AlertRowView.build(alerts, ae, true, rowW)).width(rowW).left()
                    ));
                }
            }
        }
        liveReconciler.reconcile(liveHost, liveSpecs);

        liveHost.invalidateHierarchy();
        float newLiveH = liveHost.getPrefHeight();
        float deltaH = newLiveH - oldLiveH;
        if(Math.abs(deltaH) > 0.5f){
            if(!autoScroll){
                float prevY = scroll.getScrollY();
                scroll.layout();
                scroll.setScrollYForce(Math.max(0f, prevY + deltaH));
            }else if(chatTabVisible){
                scheduleScrollBottom();
            }else{
                snapScrollBottom();
            }
        }
    }
}
