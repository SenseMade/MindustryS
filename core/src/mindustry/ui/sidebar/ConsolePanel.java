package mindustry.ui.sidebar;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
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
    }

    private final Host host;
    private final Table page;
    private final Table messagesList;
    private final ScrollPane scroll;
    private final TextField inputField;

    private int pendingBelow = 0;
    private boolean autoScroll = true;
    private boolean scrollPendingLayout = false;
    private int consoleVersion = 1;
    private int lastRenderedVersion = -1;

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
        inputField.setMessageText("JS expression or 'clear'...");
        inputBar.add(inputField).growX().height(26f);

        page.add(inputBar).width(SidebarTheme.DRAWER_WIDTH).height(30f).left();
    }

    public Table page(){ return page; }
    public TextField inputField(){ return inputField; }
    public boolean autoScroll(){ return autoScroll; }
    public int pendingBelow(){ return pendingBelow; }

    public void scheduleScrollBottom(){
        scrollPendingLayout = true;
        Time.runTask(0f, () -> {
            scrollPendingLayout = false;
            host.scrollToBottom(scroll);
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

    public void sync(){
        if(lastRenderedVersion == consoleVersion || ui == null || ui.consolefrag == null) return;
        lastRenderedVersion = consoleVersion;

        boolean follow = autoScroll;
        float prevScrollY = scroll.getScrollY();

        messagesList.clearChildren();
        Seq<String> msgs = ui.consolefrag.getMessages();
        if(msgs.isEmpty()){
            messagesList.add("[lightgray]JS Console ready. Type an expression below.[]", Styles.smallLabel)
                .wrap().width(SidebarTheme.DRAWER_WIDTH - 24f).left();
            return;
        }

        for(int i = msgs.size - 1; i >= 0; i--){
            messagesList.add(msgs.get(i), Styles.smallLabel)
                .wrap().width(SidebarTheme.DRAWER_WIDTH - 24f).left().padBottom(3f);
            messagesList.row();
        }
        if(follow){
            pendingBelow = 0;
            scheduleScrollBottom();
        }else{
            Time.runTask(0f, () -> {
                scroll.layout();
                scroll.setScrollY(prevScrollY);
                scroll.updateVisualScroll();
            });
        }
    }

    public void onConsoleChanged(){
        consoleVersion++;
        if(ui != null && ui.consolefrag != null && ui.consolefrag.getMessages().isEmpty()){
            pendingBelow = 0;
            autoScroll = true;
        }else if(!autoScroll){
            pendingBelow++;
        }
    }

    /** Submits current input text if non-empty and resets scroll to bottom. Returns {@code true} if the input was empty. */
    public boolean submitInput(){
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
        inputField.setText("");
        if(ui != null && ui.consolefrag != null){
            ui.consolefrag.resetHistoryNav();
        }
    }
}
