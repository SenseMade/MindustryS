package mindustry.ui.sidebar;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.TextField.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.graphics.*;
import mindustry.ui.*;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Self-contained owner of the Sidebar JS Console tab:
 * message log, auto-scroll / jump-to-bottom tracking, and command input bar.
 */
public final class ConsolePanel{
    public interface Host{
        void guardScrollFocus(ScrollPane pane);
        Table createScrollBottomOverlay(ScrollPane pane, Boolp pausedAutoScroll, Intp pendingCount, Runnable onJump);
        boolean isAtBottom(@Nullable ScrollPane pane);
        void scrollToBottom(@Nullable ScrollPane pane);
        void scrollToBottomInstant(@Nullable ScrollPane pane);
    }

    private final Host host;
    private final Table page;
    private final Table messagesList;
    private final ScrollPane scroll;
    private final TextField inputField;

    private int pendingBelow = 0;
    private boolean autoScroll = true;
    private boolean scrollPendingLayout = false;
    private int scrollTaskSeq = 0;
    private boolean lastTabVisible = false;
    private int consoleVersion = 1;
    private int lastRenderedVersion = -1;
    private int renderedCount = 0;
    private boolean showingPlaceholder = false;
    private boolean forceRebuild = false;

    public ConsolePanel(Host host){
        this.host = host;

        page = new Table();
        page.top().left();

        messagesList = new Table();
        messagesList.top().left().margin(SidebarTheme.HEADER_HEIGHT + 4f, 8f, 4f, 8f);

        scroll = new ScrollPane(messagesList, Styles.noBarPane);
        scroll.setScrollingDisabled(true, false);
        scroll.setFadeScrollBars(true);
        host.guardScrollFocus(scroll);
        scroll.addCaptureListener(new InputListener(){
            @Override
            public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                // Scrolling up immediately disengages auto-scroll and cancels any queued snap-to-bottom
                // so rapid profiler output can never yank the viewport back down.
                if(amountY < 0f){
                    disengageAutoScroll();
                }
                return false;
            }

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button == KeyCode.mouseLeft){
                    scrollTaskSeq++;
                    scrollPendingLayout = false;
                }
                return false;
            }
        });

        Table consoleJump = host.createScrollBottomOverlay(scroll, () -> !autoScroll, () -> pendingBelow, () -> {
            pendingBelow = 0;
            autoScroll = true;
            scheduleScrollBottom();
        });
        page.stack(scroll, consoleJump).width(SidebarTheme.DRAWER_WIDTH).growY().top().left().row();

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
        Label prompt = inputBar.add(">").color(Pal.accent).padRight(5f).get();
        prompt.setFontScale(0.9f);

        inputField = new TextField("", new TextFieldStyle(scene.getStyle(TextFieldStyle.class)));
        inputField.getStyle().background = null;
        inputField.getStyle().fontColor = Color.white;
        inputField.setStyle(inputField.getStyle());
        inputField.setMessageText(Core.bundle.get("sidebar.console.placeholder", "JS expression or 'clear'..."));
        inputBar.add(inputField).growX().height(26f);

        page.add(inputBar).width(SidebarTheme.DRAWER_WIDTH).height(30f).left();
    }

    public Table page(){ return page; }
    public TextField inputField(){ return inputField; }
    public boolean autoScroll(){ return autoScroll; }
    public int pendingBelow(){ return pendingBelow; }

    private void disengageAutoScroll(){
        autoScroll = false;
        scrollPendingLayout = false;
        scrollTaskSeq++;
    }

    public void snapScrollBottom(){
        scrollTaskSeq++;
        scrollPendingLayout = false;
        host.scrollToBottomInstant(scroll);
    }

    public void snapVisualScroll(){
        scrollTaskSeq++;
        scrollPendingLayout = false;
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

    public void updateAutoScrollState(boolean consoleVisible){
        if(consoleVisible && !scrollPendingLayout){
            if(autoScroll && !host.isAtBottom(scroll)){
                autoScroll = false;
            }else if(!autoScroll && host.isAtBottom(scroll)){
                autoScroll = true;
                pendingBelow = 0;
            }
        }
    }

    public void sync(boolean consoleTabVisible){
        lastTabVisible = consoleTabVisible;
        if(!consoleTabVisible && !scrollPendingLayout && Math.abs(scroll.getVisualScrollY() - scroll.getScrollY()) > 0.5f){
            scroll.updateVisualScroll();
        }
        if(lastRenderedVersion == consoleVersion || ui == null || ui.consolefrag == null) return;
        lastRenderedVersion = consoleVersion;

        boolean follow = autoScroll;
        Seq<String> msgs = ui.consolefrag.getMessages();

        if(msgs.isEmpty()){
            messagesList.clearChildren();
            renderedCount = 0;
            showingPlaceholder = true;
            forceRebuild = false;
            messagesList.add("[lightgray]" + Core.bundle.get("sidebar.console.ready", "JS Console ready. Type an expression below.") + "[]", Styles.smallLabel)
                .wrap().width(SidebarTheme.DRAWER_WIDTH - 24f).left();
            if(!consoleTabVisible){
                snapScrollBottom();
            }
            return;
        }

        boolean needsFullRebuild = forceRebuild || showingPlaceholder || msgs.size < renderedCount;
        int startNewestIdx = computeAppendStartIndex(msgs.size, renderedCount, needsFullRebuild);
        if(needsFullRebuild){
            messagesList.clearChildren();
            renderedCount = 0;
            showingPlaceholder = false;
            forceRebuild = false;
        }

        int appended = 0;
        for(int i = startNewestIdx; i >= 0; i--){
            messagesList.add(msgs.get(i), Styles.smallLabel)
                .wrap().width(SidebarTheme.DRAWER_WIDTH - 24f).left().padBottom(3f);
            messagesList.row();
            appended++;
        }
        renderedCount = msgs.size;

        if(follow){
            pendingBelow = 0;
            if(appended > 0 || needsFullRebuild){
                if(consoleTabVisible){
                    scheduleScrollBottom();
                }else{
                    snapScrollBottom();
                }
            }
        }else if(needsFullRebuild){
            scrollTaskSeq++;
            scroll.layout();
            scroll.updateVisualScroll();
        }
        // When !follow and we incrementally appended at the bottom, existing rows at top remain untouched
        // so scrollY and visualScrollY keep the exact lines in view with zero jump and intact wheel momentum.
    }

    /**
     * Computes the starting index in {@code ConsoleFragment}'s newest-first message list to append to the bottom
     * of {@code messagesList} in chronological order (oldest -> newest). Returns {@code -1} when nothing to append.
     */
    public static int computeAppendStartIndex(int totalMessages, int alreadyRendered, boolean fullRebuild){
        if(totalMessages <= 0) return -1;
        if(fullRebuild || alreadyRendered <= 0 || totalMessages < alreadyRendered){
            return totalMessages - 1;
        }
        int delta = totalMessages - alreadyRendered;
        return delta > 0 ? delta - 1 : -1;
    }

    public void onConsoleChanged(){
        consoleVersion++;
        if(ui != null && ui.consolefrag != null && ui.consolefrag.getMessages().isEmpty()){
            forceRebuild = true;
            pendingBelow = 0;
            autoScroll = true;
        }else if(!autoScroll){
            pendingBelow++;
        }
    }

    /** Submits current input text if non-empty and resets scroll to bottom. Returns {@code true} if the input was empty. */
    public boolean submitInput(){
        ImeInputGuard.clearImeState(inputField, false);
        String cmd = inputField.getText();
        boolean empty = cmd == null || cmd.trim().isEmpty();
        inputField.setText("");
        autoScroll = true;
        pendingBelow = 0;
        scheduleScrollBottom();
        if(!empty && ui != null && ui.consolefrag != null){
            ui.consolefrag.resetHistoryNav();
            ui.consolefrag.submitExternalCommand(cmd);
        }
        return empty;
    }

    public void clearInput(){
        ImeInputGuard.clearImeState(inputField, false);
        inputField.setText("");
        if(ui != null && ui.consolefrag != null){
            ui.consolefrag.resetHistoryNav();
        }
    }
}
