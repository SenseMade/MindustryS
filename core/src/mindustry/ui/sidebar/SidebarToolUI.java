package mindustry.ui.sidebar;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;

/**
 * Shared dark-glass UI component builders so built-in and third-party {@link SidebarTool} pages
 * match the MindustryS Left Command Sidebar visual style effortlessly.
 */
public final class SidebarToolUI{
    private SidebarToolUI(){}

    /**
     * Standard page wrapper that adds top padding below the chamfered sidebar header
     * and returns the inner content table.
     */
    public static Table pageBody(Table pageRoot, @Nullable SidebarToolContext ctx){
        float headerH = ctx != null ? ctx.headerHeight() : SidebarTheme.HEADER_HEIGHT;
        pageRoot.top().left();
        Table body = new Table();
        body.top().left().margin(headerH + 8f, 8f, 8f, 8f);
        pageRoot.add(body).grow().top().left();
        return body;
    }

    /** Creates a translucent dark-glass card container with a subtle light border. */
    public static Table card(Table parent, Cons<Table> content){
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float stroke = Scl.scl(1f);
                Draw.color(1f, 1f, 1f, 0.05f * parentAlpha);
                Fill.crect(x, y, width, height);
                Draw.color(1f, 1f, 1f, 0.14f * parentAlpha);
                Lines.stroke(stroke);
                Lines.rect(x + stroke * 0.5f, y + stroke * 0.5f, width - stroke, height - stroke);
                Draw.reset();
            }
        };
        card.top().left().margin(8f);
        if(content != null) content.get(card);
        parent.add(card).growX().top().left().padBottom(6f).row();
        return card;
    }

    /** Adds a gold-accented compact section header with a subtle divider rule. */
    public static void sectionHeader(Table parent, String title){
        Table hdr = new Table();
        hdr.left();
        hdr.add(title, Styles.outlineLabel).color(Pal.accent).left().padRight(6f);
        hdr.image().color(SidebarTheme.DIVIDER_COLOR).height(1f).growX();
        parent.add(hdr).growX().padTop(4f).padBottom(4f).row();
    }

    /** Wraps content in a vertical ScrollPane pre-wired with the sidebar's safe scroll focus guard. */
    public static ScrollPane scrollPane(Table content, @Nullable SidebarToolContext ctx){
        ScrollPane pane = new ScrollPane(content, Styles.noBarPane != null ? Styles.noBarPane : new ScrollPane.ScrollPaneStyle());
        pane.setScrollingDisabled(true, false);
        pane.setFadeScrollBars(true);
        pane.setOverscroll(false, false);
        if(ctx != null) ctx.guardScrollFocus(pane);
        return pane;
    }

    /** Adds a compact key/value readout row inside a card or table. */
    public static void metricRow(Table parent, String label, Prov<String> valueProv, @Nullable Color valueColor){
        Table row = new Table();
        row.left();
        row.add(label, Styles.smallOutlineLabel).color(Color.lightGray).left().growX().minWidth(0f);
        Label val = row.label(() -> valueProv != null ? valueProv.get() : "").style(Styles.smallOutlineLabel).right().get();
        if(valueColor != null) val.setColor(valueColor);
        parent.add(row).growX().padBottom(2f).row();
    }

    /** Creates a compact dark-glass action button suitable for tool pages or header action bars. */
    public static TextButton actionButton(String text, Runnable onClick){
        TextButton btn = new TextButton(text, Styles.flatt);
        btn.getLabel().setStyle(Styles.smallOutlineLabel);
        btn.clicked(onClick);
        return btn;
    }

    /** Creates a compact dark-glass icon button with an optional tooltip. */
    public static ImageButton iconButton(Drawable icon, @Nullable String tooltip, Runnable onClick){
        ImageButton btn = new ImageButton(icon, Styles.clearNonei);
        btn.clicked(onClick);
        if(tooltip != null && !tooltip.isEmpty()){
            btn.addListener(new Tooltip(t -> t.background(Tex.button).add(tooltip, Styles.smallOutlineLabel)));
        }
        return btn;
    }

    /** Creates a styled search field wired into the sidebar's text input handling. */
    public static TextField searchField(String placeholder, Cons<String> onChanged){
        TextField field = new TextField("");
        field.setMessageText(placeholder == null ? "" : placeholder);
        field.changed(() -> {
            if(onChanged != null) onChanged.get(field.getText());
        });
        return field;
    }

    /** Renders the per-tool crash isolation card inside a faulted tool's drawer tab. */
    public static void buildErrorCard(Table pageRoot, String toolName, String stage, @Nullable Throwable error,
                                      Runnable onDisable, Runnable onRetry, Runnable onManage){
        pageRoot.clearChildren();
        Table body = pageBody(pageRoot, null);

        Table box = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float stroke = Scl.scl(1.5f);
                Draw.color(Pal.health.r, Pal.health.g, Pal.health.b, 0.14f * parentAlpha);
                Fill.crect(x, y, width, height);
                Draw.color(Pal.health.r, Pal.health.g, Pal.health.b, 0.65f * parentAlpha);
                Lines.stroke(stroke);
                Lines.rect(x + stroke * 0.5f, y + stroke * 0.5f, width - stroke, height - stroke);
                Draw.reset();
            }
        };
        box.top().left().margin(10f);

        box.table(hdr -> {
            hdr.left();
            hdr.image(Icon.warning).color(Pal.health).size(20f).padRight(6f);
            hdr.add(Core.bundle != null ? Core.bundle.get("sidebar.tools.error.title", "Sidebar tool error") : "Sidebar tool error",
                Styles.outlineLabel).color(Pal.health).left().wrap().growX();
        }).growX().padBottom(6f).row();

        String desc = Core.bundle != null
            ? Core.bundle.format("sidebar.tools.error.body", toolName, stage)
            : (toolName + " failed during " + stage + ". Other sidebar tabs are unaffected.");
        box.add(desc, Styles.smallOutlineLabel).color(Color.lightGray).wrap().growX().left().padBottom(6f).row();

        if(error != null){
            String msg = error.getClass().getSimpleName() + (error.getMessage() != null ? ": " + error.getMessage() : "");
            if(msg.length() > 160) msg = msg.substring(0, 159) + "\u2026";
            String finalMsg = msg;
            box.table(Styles.black6, errBox -> {
                errBox.margin(6f).left();
                errBox.add(finalMsg, Styles.smallOutlineLabel).color(Color.white).wrap().growX().left();
            }).growX().padBottom(8f).row();
        }

        box.table(btns -> {
            btns.left().defaults().height(30f).padRight(4f);
            btns.button(Core.bundle != null ? Core.bundle.get("sidebar.tools.error.disable", "Disable") : "Disable",
                Styles.flatt, onDisable).growX();
            btns.button(Core.bundle != null ? Core.bundle.get("sidebar.tools.error.retry", "Retry") : "Retry",
                Styles.flatt, onRetry).growX();
            btns.button(Core.bundle != null ? Core.bundle.get("sidebar.tools.manage.short", "Manage") : "Manage",
                Styles.flatt, onManage).growX();
        }).growX().row();

        body.add(box).growX().top().left();
    }
}
