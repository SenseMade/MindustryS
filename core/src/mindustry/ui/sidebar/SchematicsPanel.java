package mindustry.ui.sidebar;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.TextField.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;

import java.util.regex.*;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Self-contained owner of the Sidebar Schematics tab and pinned tag rail:
 * per-tag scroll persistence, search filtering, two-column schematic card grid,
 * rail tag glyph buttons, and the Manage Sidebar Schematic Tags dialog.
 */
public final class SchematicsPanel{
    public interface Host{
        boolean isRailButtonHovered(Element btn);
        void drawRailButtonBg(float x, float y, float width, float height, boolean lit, float hoverAnim, float pressAnim, boolean pulseAccent, float parentAlpha);
        boolean isTagActive(String tag);
        boolean isPinned();
        void setPinned(boolean pinned);
        void clearOpenedByEnter();
        void guardScrollFocus(ScrollPane pane);
        void openSchematicsTabForTag(String tag);
        void updateSchematicsHeaderTitle(String strippedTitle);
        void fallbackToChatTab();
        void blurSidebarInputs();
        void collapseSidebar();
    }

    private final Host host;
    private final ObjectFloatMap<String> tagScrollY = new ObjectFloatMap<>();
    private final Pattern ignoreSymbols = Pattern.compile("[`~!@#$%^&*()\\-_=+{}|;:'\",<.>/?]");

    private @Nullable String activeTag = null;
    private @Nullable Table railList;
    private @Nullable Table page;
    private @Nullable Table grid;
    private @Nullable ScrollPane scroll;
    private @Nullable TextField searchField;

    private String search = "";
    private @Nullable Schematic firstMatching = null;
    private int version = 1;
    private int lastRenderedVersion = -1;
    private int lastSchematicsCount = -1;
    private @Nullable String lastRenderedTag = null;
    private String lastRenderedSearch = "";

    public SchematicsPanel(Host host){
        this.host = host;
    }

    public @Nullable String activeTag(){ return activeTag; }
    public @Nullable TextField searchField(){ return searchField; }

    public boolean isSearchFocused(){
        return searchField != null && scene != null && scene.getKeyboardFocus() == searchField;
    }

    public boolean isTypeable(){
        return searchField != null && activeTag != null;
    }

    public void saveCurrentScroll(){
        if(activeTag != null && scroll != null){
            tagScrollY.put(activeTag, scroll.getScrollY());
        }
    }

    public void snapVisualScroll(){
        if(scroll != null){
            scroll.layout();
            scroll.updateVisualScroll();
        }
    }

    public float getSavedTagScroll(@Nullable String tag){
        return tag == null ? 0f : tagScrollY.get(tag, 0f);
    }

    public void setSavedTagScroll(@Nullable String tag, float scrollY){
        if(tag != null){
            tagScrollY.put(tag, Math.max(0f, scrollY));
        }
    }

    public void selectTag(String tag){
        if(tag == null || tag.isEmpty()) return;
        boolean switchingTag = !tag.equals(activeTag);
        saveCurrentScroll();
        activeTag = tag;
        if(switchingTag && !search.isEmpty()){
            search = "";
            if(searchField != null){
                searchField.setText("");
            }
        }
        version++;
    }

    public void onTagsChanged(boolean schematicsTabActive){
        version++;
        if(railList != null){
            rebuildRail();
        }
        if(schematicsTabActive){
            Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
            if(activeTag == null || !pinnedTags.contains(activeTag)){
                if(pinnedTags.any()){
                    activeTag = pinnedTags.first();
                    host.updateSchematicsHeaderTitle(Strings.stripColors(activeTag));
                }else{
                    activeTag = null;
                    host.fallbackToChatTab();
                }
            }
        }
    }

    public Table buildRailList(){
        railList = new Table();
        railList.top();
        rebuildRail();
        return railList;
    }

    public Table buildPage(){
        page = new Table();
        page.top().left();

        grid = new Table();
        grid.top().left().margin(SidebarTheme.HEADER_HEIGHT + 4f, 8f, 6f, 8f);

        scroll = new ScrollPane(grid, Styles.noBarPane);
        scroll.setScrollingDisabled(true, false);
        scroll.setFadeScrollBars(false);
        scroll.setOverscroll(false, false);
        host.guardScrollFocus(scroll);

        page.add(scroll).width(SidebarTheme.DRAWER_WIDTH).growY().top().left().row();

        Table inputBar = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.35f * parentAlpha);
                SidebarTheme.fillBottomRightChamferedRect(x, y, width, height, Scl.scl(12f - SidebarTheme.FRAME_BORDER));
                Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                Fill.crect(x, y + height - Scl.scl(1f), width, Scl.scl(1f));
                Draw.reset();
            }
        };
        inputBar.left().margin(2f, 8f, 2f, 8f);
        searchField = new TextField("", new TextFieldStyle(scene.getStyle(TextFieldStyle.class)));
        searchField.getStyle().background = null;
        searchField.getStyle().fontColor = Color.white;
        searchField.setStyle(searchField.getStyle());
        searchField.setMessageText(Core.bundle.get("sidebar.schematics.search", "Search..."));
        searchField.changed(() -> {
            search = searchField.getText();
            version++;
        });
        searchField.keyDown(KeyCode.enter, () -> {
            if(firstMatching != null){
                if(state != null && state.rules != null && !state.rules.schematicsAllowed){
                    ui.showInfo("@schematic.disabled");
                }else{
                    control.input.useSchematic(firstMatching);
                    host.blurSidebarInputs();
                    if(!host.isPinned()) host.collapseSidebar();
                }
            }else{
                host.blurSidebarInputs();
            }
        });
        inputBar.add(searchField).growX().height(26f);
        inputBar.button(Icon.cancelSmall, Styles.emptyi, () -> {
            searchField.setText("");
            search = "";
            version++;
        }).size(22f).visible(() -> !search.isEmpty()).padLeft(4f);

        page.add(inputBar).width(SidebarTheme.DRAWER_WIDTH).height(34f).left();
        return page;
    }

    public void rebuildRail(){
        if(railList == null) return;
        railList.clearChildren();
        Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
        for(int i = 0; i < pinnedTags.size; i++){
            final String tag = pinnedTags.get(i);
            final boolean[] pressed = {false};
            final float[] hoverAnim = {0f};
            final float[] pressAnim = {0f};

            Table btn = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    host.drawRailButtonBg(x, y, width, height, host.isTagActive(tag), hoverAnim[0], pressAnim[0], false, parentAlpha);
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
                boolean over = host.isRailButtonHovered(btn);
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
            btn.add(visual).size(SidebarTheme.RAIL_WIDTH, 44f);
            btn.clicked(() -> {
                host.clearOpenedByEnter();
                if(host.isTagActive(tag) && host.isPinned()){
                    host.setPinned(false);
                    host.collapseSidebar();
                }else{
                    host.openSchematicsTabForTag(tag);
                }
            });
            btn.addListener(new Tooltip(t -> t.label(() -> {
                int count = schematics != null ? schematics.all().count(s -> s.labels.contains(tag)) : 0;
                return tag + " (" + count + ")";
            }).style(Styles.outlineLabel)));
            railList.add(btn).size(SidebarTheme.RAIL_WIDTH, 44f).row();
        }
    }

    public void showManageTagsDialog(Runnable onChanged){
        BaseDialog dialog = new BaseDialog("@sidebar.schematics.tags.title");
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
                    p.add("@sidebar.schematics.tags.empty").color(Color.lightGray).pad(12f).row();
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
                            onChanged.run();
                            rebuild[0].run();
                        }).size(34f).with(b -> b.getImage().setColor(Pal.accent)).tooltip("@sidebar.schematics.tags.remove").padRight(8f);
                        row.add(tag + " [lightgray](" + count + ")[]", Styles.outlineLabel).left().growX();
                        row.button(Icon.upOpen, Styles.emptyi, () -> {
                            if(ForkQoL.moveSidebarSchematicTag(tag, -1)){
                                onChanged.run();
                                rebuild[0].run();
                            }
                        }).size(30f).disabled(idx == 0).tooltip("@editor.moveup");
                        row.button(Icon.downOpen, Styles.emptyi, () -> {
                            if(ForkQoL.moveSidebarSchematicTag(tag, 1)){
                                onChanged.run();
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
                    p.image().color(SidebarTheme.DIVIDER_COLOR).height(2f).growX().padTop(4f).padBottom(6f).row();
                }

                for(int i = 0; i < allTags.size; i++){
                    final String tag = allTags.get(i);
                    if(pinnedTags.contains(tag)) continue;
                    int count = schematics != null ? schematics.all().count(s -> s.labels.contains(tag)) : 0;
                    p.table(Styles.black3, row -> {
                        row.left().margin(4f, 8f, 4f, 8f);
                        row.button(Icon.addSmall, Styles.emptyi, () -> {
                            ForkQoL.toggleSidebarSchematicTag(tag);
                            onChanged.run();
                            rebuild[0].run();
                        }).size(34f).with(b -> b.getImage().setColor(Color.lightGray)).tooltip("@sidebar.schematics.tags.add").padRight(8f);
                        row.add(tag + " [lightgray](" + count + ")[]", Styles.outlineLabel).left().growX();
                    }).minWidth(360f).row();
                }
            };
            rebuild[0].run();
        }).minWidth(400f).maxHeight(520f);
        dialog.show();
    }

    public void sync(boolean tabActive){
        if(!tabActive || grid == null) return;
        int curCount = schematics != null ? schematics.all().size : 0;
        if(version == lastRenderedVersion
            && java.util.Objects.equals(activeTag, lastRenderedTag)
            && search.equals(lastRenderedSearch)
            && curCount == lastSchematicsCount){
            return;
        }
        boolean tagChanged = !java.util.Objects.equals(activeTag, lastRenderedTag);
        boolean searchChanged = !search.equals(lastRenderedSearch);
        lastRenderedVersion = version;
        lastRenderedTag = activeTag;
        lastRenderedSearch = search;
        lastSchematicsCount = curCount;

        grid.clearChildren();
        firstMatching = null;

        if(activeTag == null || schematics == null){
            grid.add("@sidebar.schematics.notag").color(Color.lightGray).pad(12f).left();
            return;
        }

        String searchNorm = ignoreSymbols.matcher(search.toLowerCase()).replaceAll("");
        Seq<Schematic> all = schematics.all();
        float cardSize = 136f;
        float gap = 6f;
        int col = 0;

        for(int i = 0; i < all.size; i++){
            final Schematic s = all.get(i);
            if(!s.labels.contains(activeTag)) continue;
            if(!searchNorm.isEmpty() && !ignoreSymbols.matcher(s.name().toLowerCase()).replaceAll("").contains(searchNorm)) continue;
            if(firstMatching == null) firstMatching = s;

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
                                host.blurSidebarInputs();
                                if(!host.isPinned()) host.collapseSidebar();
                            }
                        }
                    }
                }
            });

            grid.add(card).size(cardSize, cardSize).padRight(col == 0 ? gap : 0f).padBottom(gap).top().left();
            col++;
            if(col >= 2){
                grid.row();
                col = 0;
            }
        }

        if(firstMatching == null){
            grid.add(searchNorm.isEmpty() ? "@sidebar.schematics.empty" : "@none.found").color(Color.lightGray).colspan(2).pad(12f).left();
        }

        if(scroll != null && (tagChanged || searchChanged)){
            float targetY = searchChanged ? 0f : getSavedTagScroll(activeTag);
            scroll.layout();
            scroll.setScrollYForce(targetY);
            Core.app.post(() -> {
                if(scroll != null){
                    scroll.layout();
                    scroll.setScrollYForce(targetY);
                }
            });
        }
    }

    private static final ObjectMap<String, CachedRailGlyph> railGlyphCache = new ObjectMap<>();
    private static float cachedRailScl = -1f;
    private static Font cachedRailFont = null;

    private static final class CachedRailGlyph{
        String label;
        float fit;
        float baseW;
        float baseH;
        float baseSize;
    }

    private static float measureTagWidth(Font font, String text){
        GlyphLayout layout = arc.util.pooling.Pools.obtain(GlyphLayout.class, GlyphLayout::new);
        try{
            layout.setText(font, text);
            return layout.width;
        }finally{
            arc.util.pooling.Pools.free(layout);
        }
    }

    private static CachedRailGlyph resolveRailGlyph(Font font, String tag, float baseSize){
        float curScl = Scl.scl(1f);
        if(cachedRailFont != font || Math.abs(cachedRailScl - curScl) > 0.001f || railGlyphCache.size > 256){
            railGlyphCache.clear();
            cachedRailFont = font;
            cachedRailScl = curScl;
        }
        CachedRailGlyph cached = railGlyphCache.get(tag);
        if(cached != null && Math.abs(cached.baseSize - baseSize) < 0.01f){
            return cached;
        }

        float maxW = Scl.scl(baseSize + 4f);
        float maxH = Scl.scl(baseSize);
        String label = ForkQoL.formatRailTagText(tag, maxW, s -> measureTagWidth(font, s));
        int cp = label.codePointAt(0);
        boolean isIcon = label.length() == Character.charCount(cp) && cp >= 0xE000 && cp <= 0xF8FF;

        GlyphLayout layout = arc.util.pooling.Pools.obtain(GlyphLayout.class, GlyphLayout::new);
        try{
            layout.setText(font, label);
            float baseW = Math.max(1f, layout.width);
            float baseH = Math.max(1f, layout.height);
            float fit = isIcon
                ? Math.min(Scl.scl(baseSize * 0.95f) / baseW, Scl.scl(baseSize * 0.95f) / baseH)
                : Math.min(1.0f, Math.min(maxW / baseW, maxH / baseH));
            CachedRailGlyph entry = cached != null ? cached : new CachedRailGlyph();
            entry.label = label;
            entry.fit = fit;
            entry.baseW = baseW;
            entry.baseH = baseH;
            entry.baseSize = baseSize;
            railGlyphCache.put(tag, entry);
            return entry;
        }finally{
            arc.util.pooling.Pools.free(layout);
        }
    }

    public static void drawTagGlyph(String tag, float x, float y, float width, float height, float baseSize, float scl, float offsetY, float alpha){
        drawTagGlyph(tag, x, y, width, height, baseSize, scl, offsetY, Color.white, alpha);
    }

    public static void drawTagGlyph(String tag, float x, float y, float width, float height, float baseSize, float scl, float offsetY, Color tint, float alpha){
        Font font = Fonts.outline != null ? Fonts.outline : Fonts.def;
        if(font == null) return;

        float prevSX = font.getData().scaleX, prevSY = font.getData().scaleY;
        boolean prevInt = font.usesIntegerPositions();
        try{
            font.setUseIntegerPositions(false);
            CachedRailGlyph g = resolveRailGlyph(font, tag, baseSize);
            float finalScale = Math.max(0.4f, g.fit * scl);
            font.getData().setScale(prevSX * finalScale, prevSY * finalScale);
            float drawW = g.baseW * finalScale;
            float drawH = g.baseH * finalScale;
            float tx = x + (width - drawW) * 0.5f;
            float ty = y + (height + drawH) * 0.5f + Scl.scl(offsetY);
            float off = Scl.scl(1.5f);
            font.setColor(0f, 0f, 0f, 0.65f * alpha);
            font.draw(g.label, tx + off, ty - off);
            font.setColor(tint.r, tint.g, tint.b, tint.a * alpha);
            font.draw(g.label, tx, ty);
        }finally{
            font.getData().setScale(prevSX, prevSY);
            font.setUseIntegerPositions(prevInt);
            font.setColor(Color.white);
        }
    }
}
