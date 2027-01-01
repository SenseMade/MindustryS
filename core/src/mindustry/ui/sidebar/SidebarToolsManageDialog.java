package mindustry.ui.sidebar;

import arc.*;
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
import mindustry.core.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;

import static mindustry.Vars.*;

/**
 * MindustryS Sidebar Management dialog styled in the authentic Mindustry + MindustryS aesthetic:
 * standard {@link BaseDialog} framing, 45°-chamfered octagonal section cards and item cards
 * (matching {@link WatcherRuleDialog}, {@link WatchersPanel}, and {@link SnapshotsDialog}),
 * animated chamfered buttons, smooth drag-to-reorder rows, and an authentic translucent-glass
 * Live Sidebar Preview mirroring the exact real sidebar rail 1-to-1 with sticky zero-flash
 * hover-to-preview lighting across every manager item.
 */
public class SidebarToolsManageDialog extends BaseDialog{
    private static final float ROW_GAP = 6f;
    private static final float DRAG_START_PX = 6f;
    private static final Color CARD_BG = new Color(0.03f, 0.03f, 0.03f, 0.86f);
    private static final Color CARD_BORDER = new Color(0.50f, 0.50f, 0.50f, 0.42f);
    private static final Color ROW_BG = new Color(0.04f, 0.04f, 0.04f, 0.82f);
    private static final Color ROW_HOVER_BG = new Color(0.16f, 0.16f, 0.16f, 0.92f);

    private enum PreviewKind{
        tool, tag, floating
    }

    private final @Nullable Runnable onSchematicTagsChanged;
    private Table contentTable;
    private ScrollPane scrollPane;
    private @Nullable Table previewPane;
    private final DragController drag = new DragController();

    // Sticky preview target — updates smoothly on hover/click and NEVER jumps back on gaps or while scrolling
    private PreviewKind previewKind = PreviewKind.tool;
    private @Nullable String previewToolId;
    private @Nullable String previewTag;
    private boolean previewTagPinned;
    private @Nullable String previewPanelKey;
    private boolean previewWholeGroup;
    private @Nullable String previewFloatingTitle;
    private @Nullable Drawable previewFloatingIcon;
    private boolean previewFromHover;

    private final Runnable modHudChangeListener = () -> {
        if(isShown()) rebuildList();
    };

    public SidebarToolsManageDialog(){
        this(null);
    }

    public SidebarToolsManageDialog(@Nullable Runnable onSchematicTagsChanged){
        super("@sidebar.tools.manage.title");
        this.onSchematicTagsChanged = onSchematicTagsChanged;

        addCloseButton();
        buttons.button("@schematics", Icon.paste, () -> {
            hide();
            if(ui != null && ui.schematics != null) ui.schematics.show();
        }).size(200f, 64f);
        buttons.button("@sidebar.tools.manage.reset", Icon.refresh, () -> {
            drag.cancel();
            resetPreviewTarget();
            SidebarTools.resetUserPreferences();
            rebuildList();
        }).size(210f, 64f);

        setupLayout();

        // Floating dragged-row overlay rendered above the scroll pane while dragging.
        Element dragOverlay = new Element(){
            {
                touchable = Touchable.disabled;
                setFillParent(true);
            }

            @Override
            public void draw(){
                drag.drawFloating(SidebarToolsManageDialog.this, parentAlpha);
            }
        };
        addChild(dragOverlay);

        update(drag::update);
        onResize(() -> {
            setupLayout();
            rebuildList();
        });
        shown(() -> {
            ModHudMerger.addChangeListener(modHudChangeListener);
            setupLayout();
            rebuildList();
        });
        hidden(() -> {
            ModHudMerger.removeChangeListener(modHudChangeListener);
            drag.cancel();
            previewFromHover = false;
        });
    }

    private static boolean strEq(@Nullable String a, @Nullable String b){
        return a == null ? b == null : a.equals(b);
    }

    private void resetPreviewTarget(){
        previewKind = PreviewKind.tool;
        previewToolId = null;
        previewTag = null;
        previewTagPinned = false;
        previewPanelKey = null;
        previewWholeGroup = false;
        previewFloatingTitle = null;
        previewFloatingIcon = null;
        previewFromHover = false;
    }

    /** Updates the sticky preview target smoothly without ever snapping back on empty space or scroll gaps. */
    private void focusPreview(
        PreviewKind kind,
        @Nullable String toolId,
        @Nullable String tag,
        boolean tagPinned,
        @Nullable String panelKey,
        boolean wholeGroup,
        @Nullable String floatingTitle,
        @Nullable Drawable floatingIcon,
        boolean fromHover
    ){
        boolean changed = previewKind != kind
            || !strEq(previewToolId, toolId)
            || !strEq(previewTag, tag)
            || previewTagPinned != tagPinned
            || !strEq(previewPanelKey, panelKey)
            || previewWholeGroup != wholeGroup
            || !strEq(previewFloatingTitle, floatingTitle)
            || previewFloatingIcon != floatingIcon
            || previewFromHover != fromHover;
        if(!changed) return;
        previewKind = kind;
        previewToolId = toolId;
        previewTag = tag;
        previewTagPinned = tagPinned;
        previewPanelKey = panelKey;
        previewWholeGroup = wholeGroup;
        previewFloatingTitle = floatingTitle;
        previewFloatingIcon = floatingIcon;
        previewFromHover = fromHover;
        rebuildPreviewPane();
    }

    /**
     * Attaches sticky hover-to-preview on any manager row/card.
     * Entering smoothly highlights that item in the preview; leaving onto empty space or scrolling across
     * row gaps keeps the preview steady instead of flashing back to another tab.
     */
    private void attachHoverPreview(
        Element el,
        PreviewKind kind,
        @Nullable String toolId,
        @Nullable String tag,
        boolean tagPinned,
        @Nullable String panelKey,
        boolean wholeGroup,
        @Nullable String floatingTitle,
        @Nullable Drawable floatingIcon
    ){
        el.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1 && !drag.dragging){
                    focusPreview(kind, toolId, tag, tagPinned, panelKey, wholeGroup, floatingTitle, floatingIcon, true);
                }
            }
        });
    }

    private void setupLayout(){
        cont.clear();
        float screenW = Core.graphics != null && Core.graphics.getWidth() > 0
            ? Core.graphics.getWidth() / Math.max(0.01f, Scl.scl(1f))
            : 1280f;
        float availW = Math.max(420f, Math.min(1040f, screenW * 0.94f));
        boolean showSidePreview = availW >= 820f;
        float previewW = 352f;
        float leftW = showSidePreview ? Math.min(670f, availW - previewW - 18f) : Math.min(680f, availW);

        contentTable = new Table();
        contentTable.top().left().defaults().growX();
        scrollPane = new ScrollPane(contentTable, Styles.noBarPane != null ? Styles.noBarPane : new ScrollPane.ScrollPaneStyle());
        scrollPane.setScrollingDisabled(true, false);
        scrollPane.setFadeScrollBars(true);
        scrollPane.setOverscroll(false, false);

        if(showSidePreview){
            previewPane = new Table();
            previewPane.top().left();

            cont.table(split -> {
                split.top().left();
                split.add(scrollPane).width(leftW).growY().top().padRight(14f);
                split.add(previewPane).width(previewW).growY().top();
            }).growY().padTop(4f).padBottom(4f);
        }else{
            previewPane = null;
            cont.add(scrollPane).width(leftW).growY().top().padTop(4f).padBottom(4f);
        }
    }

    private void notifySchematicTagsChanged(){
        if(onSchematicTagsChanged != null){
            onSchematicTagsChanged.run();
        }else if(ui != null && ui.sidebarfrag != null){
            ui.sidebarfrag.onSchematicTagsChanged();
        }
    }

    /**
     * Computes the exact ordered list of tool IDs shown in the real sidebar rail (top section only,
     * mirroring {@code LeftSidebarFragment.rebuildRailTools()} 1-to-1).
     */
    public static Seq<String> computeTopRailToolIds(){
        Seq<SidebarTools.ToolRecord> all = SidebarTools.allRecords();
        Seq<String> out = new Seq<>(all.size);
        for(int i = 0; i < all.size; i++){
            SidebarTools.ToolRecord rec = all.get(i);
            if(!rec.tool.showInRail) continue;
            if(SidebarTools.isHiddenByUser(rec.tool.id)) continue;
            if(!SidebarTools.isToolCurrentlyVisible(rec)) continue;
            out.add(rec.tool.id);
        }
        return out;
    }

    public void rebuildList(){
        if(contentTable == null) return;
        float savedScroll = scrollPane != null ? scrollPane.getScrollY() : 0f;
        drag.clearGroups();
        contentTable.clearChildren();

        // Collect only top-rail reorderable tools (Schematics has no rail button or toggle; pinned tags control it)
        Seq<SidebarTools.ToolRecord> allRecords = SidebarTools.allRecords();
        Seq<SidebarTools.ToolRecord> topRailRecords = new Seq<>(allRecords.size);
        for(int i = 0; i < allRecords.size; i++){
            SidebarTools.ToolRecord r = allRecords.get(i);
            if(r.tool.showInRail && !SidebarTools.ID_SCHEMATICS.equals(r.tool.id) && !SidebarTools.ID_TEMP_INFO.equals(r.tool.id)){
                topRailRecords.add(r);
            }
        }

        // ---- Card 1: Sidebar Tools (top rail order & visibility) ----
        Table toolsCard = createSectionCard(
            Core.bundle != null ? Core.bundle.get("sidebar.tools.section.tools", "Sidebar Tools") : "Sidebar Tools",
            null,
            Core.bundle != null ? Core.bundle.get("sidebar.tools.manage.hint", "Drag rows to reorder. Configure visibility, schematic tags, and mod HUD layouts.")
                : "Drag rows to reorder. Configure visibility, schematic tags, and mod HUD layouts."
        );

        if(topRailRecords.isEmpty()){
            toolsCard.add(Core.bundle != null ? Core.bundle.get("sidebar.tools.manage.empty", "No sidebar tools registered.") : "No sidebar tools registered.",
                Styles.smallLabel).color(Color.lightGray).pad(8f).left().row();
        }else{
            DragGroup<SidebarTools.ToolRecord> toolGroup = drag.createGroup((rec, dropIdx) -> {
                if(SidebarTools.reorderRailTool(rec.tool.id, dropIdx)){
                    rebuildList();
                }
            });
            for(int i = 0; i < topRailRecords.size; i++){
                SidebarTools.ToolRecord rec = topRailRecords.get(i);
                DragRow<SidebarTools.ToolRecord> row = buildToolRow(toolGroup, rec);
                toolGroup.add(row);
                toolsCard.add(row).growX().padBottom(i + 1 < topRailRecords.size ? ROW_GAP : 0f).row();
            }
        }
        contentTable.add(toolsCard).growX().padBottom(10f).row();

        // ---- Card 2: Mod HUD Merger (manages mod tabs in the top rail — placed above Schematic Tags!) ----
        Table modCard = createSectionCard(
            Core.bundle != null ? Core.bundle.get("sidebar.modhud.section", "Mod HUD Merger") : "Mod HUD Merger",
            null,
            null
        );

        Group hud = ui != null ? ui.hudGroup : null;
        Seq<ModHudMerger.DetectedPanel> detectedMods = ModHudMerger.detectPanels(hud);
        Seq<ModHudMerger.TabGroupSummary> modGroups = ModHudMerger.getTabGroupSummaries();

        modCard.table(bar -> {
            bar.left();
            bar.add(Core.bundle != null
                ? Core.bundle.get("sidebar.modhud.hint", "Pick any floating mod HUD panel to dock it into the sidebar. Configure layout mode and grouping here.")
                : "Pick any floating mod HUD panel to dock it into the sidebar. Configure layout mode and grouping here.",
                Styles.smallLabel).color(Color.lightGray).wrap().growX().left().padRight(10f);

            String pickLbl = Core.bundle != null ? Core.bundle.get("sidebar.modhud.pick.btn", "Pick on Screen") : "Pick on Screen";
            boolean canPick = hud != null && state != null && state.isGame();
            Table pickBtn = createChamferLabeledButton(Icon.eyeSmall, pickLbl, canPick ? Pal.accent : Color.gray, canPick, () -> {
                if(!canPick) return;
                hide(null);
                Time.runTask(2f, () -> ModHudMerger.beginScreenPick(hud, null));
            });
            bar.add(pickBtn).height(30f);
        }).growX().padBottom(modGroups.any() || detectedMods.any() ? 8f : 0f).row();

        Seq<ModHudMerger.DetectedPanel> floatingPanels = new Seq<>();
        for(int i = 0; i < detectedMods.size; i++){
            if(!detectedMods.get(i).docked) floatingPanels.add(detectedMods.get(i));
        }

        if(modGroups.any()){
            for(int gi = 0; gi < modGroups.size; gi++){
                final ModHudMerger.TabGroupSummary grp = modGroups.get(gi);
                final boolean isSelectedGrp = previewKind == PreviewKind.tool && grp.toolId.equals(previewToolId);
                final boolean isMulti = grp.panels.size > 1;
                final boolean isLastGroup = gi + 1 == modGroups.size && floatingPanels.isEmpty();

                Table grpCard = createChamferGroupCard(isSelectedGrp);
                Table grpHdr = new Table(){
                    @Override
                    protected void drawBackground(float x, float y){
                        float cut = Scl.scl(5f);
                        float pad = Scl.scl(1.2f);
                        Draw.color(1f, 1f, 1f, (hasMouse() ? 0.08f : 0.04f) * parentAlpha);
                        SidebarTheme.fillOctagonRect(x + pad, y, width - pad * 2f, height - pad, Math.max(2f, cut - pad));
                        Draw.color(1f, 1f, 1f, 0.09f * parentAlpha);
                        Fill.crect(x + Scl.scl(6f), y, Math.max(0f, width - Scl.scl(12f)), Scl.scl(1f));
                        Draw.reset();
                    }
                };
                grpHdr.left().margin(7f, 10f, 7f, 10f);
                grpHdr.touchable = Touchable.enabled;
                grpHdr.clicked(() -> {
                    if(Sounds.uiButton != null) Sounds.uiButton.play();
                    focusPreview(PreviewKind.tool, grp.toolId, null, false, null, true, null, null, false);
                });
                attachHoverPreview(grpHdr, PreviewKind.tool, grp.toolId, null, false, null, true, null, null);

                grpHdr.add(createScaledIcon(grp.icon, 22f, grp.hasCustomIcon ? Color.white : Pal.accent)).size(22f).padRight(8f);
                grpHdr.add(grp.title, Styles.outlineLabel).color(Color.white).ellipsis(true).growX().minWidth(0f).left().padRight(8f);

                String countPill = isMulti
                    ? (Core.bundle != null ? Core.bundle.format("sidebar.modhud.manage.stacked", grp.panels.size) : grp.panels.size + " stacked")
                    : (Core.bundle != null ? Core.bundle.get("sidebar.modhud.manage.solo", "Solo tab") : "Solo tab");
                grpHdr.add(createChamferBadge(countPill, isMulti ? Color.valueOf(SidebarTheme.NOTIF_COLOR_SKY) : Color.lightGray, null)).height(20f);
                grpCard.add(grpHdr).growX().row();

                Table panelsBox = new Table();
                panelsBox.top().left().margin(7f, 8f, 8f, 8f);
                for(int pi = 0; pi < grp.panels.size; pi++){
                    final ModHudMerger.PanelSummary p = grp.panels.get(pi);
                    Table prow = buildDockedModPanelCard(grp, p, modGroups.size);
                    panelsBox.add(prow).growX().padBottom(pi + 1 < grp.panels.size ? 6f : 0f).row();
                }
                grpCard.add(panelsBox).growX().row();
                modCard.add(grpCard).growX().padBottom(isLastGroup ? 0f : 8f).row();
            }
        }

        if(floatingPanels.isEmpty() && modGroups.isEmpty()){
            modCard.add(Core.bundle != null
                ? Core.bundle.get("sidebar.modhud.empty", "No third-party mod HUD panels detected.")
                : "No third-party mod HUD panels detected.",
                Styles.smallLabel).color(Color.lightGray).pad(4f).left().row();
        }else if(floatingPanels.any()){
            String floatHdr = Core.bundle != null ? Core.bundle.get("sidebar.modhud.manage.floating", "Detected on Screen") : "Detected on Screen";
            modCard.add(floatHdr, Styles.smallOutlineLabel).color(Color.lightGray).left().padTop(2f).padBottom(5f).row();

            for(int i = 0; i < floatingPanels.size; i++){
                final ModHudMerger.DetectedPanel panel = floatingPanels.get(i);
                final Drawable pIcon = panel.resolveIcon();
                Table row = createChamferRowCard(Color.gray, false, false);
                row.left().margin(6f, 10f, 6f, 10f);
                row.add(createScaledIcon(pIcon, 20f, panel.hasModIcon() ? Color.white : Color.lightGray)).size(20f).padRight(8f);
                row.table(info -> {
                    info.left();
                    info.add(panel.title, Styles.outlineLabel).color(Color.white).left().row();
                    String status = Core.bundle != null ? Core.bundle.get("sidebar.modhud.status.floating", "Floating on HUD") : "Floating on HUD";
                    info.add(status, Styles.smallLabel).color(Color.lightGray).left();
                }).growX().minWidth(0f).left().padRight(8f);

                String dockLbl = Core.bundle != null ? Core.bundle.get("sidebar.modhud.dock.short", "Dock") : "Dock";
                row.add(createChamferLabeledButton(Icon.addSmall, dockLbl, Pal.accent, true, () -> {
                    if(ModHudMerger.dock(panel)){
                        focusPreview(PreviewKind.tool, ModHudMerger.getToolIdForPanel(panel.key), null, false, panel.key, false, null, null, false);
                    }
                    rebuildList();
                })).height(26f);
                attachHoverPreview(row, PreviewKind.floating, null, null, false, null, false, panel.title, pIcon);
                modCard.add(row).growX().padBottom(i + 1 < floatingPanels.size ? ROW_GAP : 0f).row();
            }
        }
        contentTable.add(modCard).growX().padBottom(10f).row();

        // ---- Card 3: Sidebar Schematic Tags (lower rail section — no redundant Schematics toggle!) ----
        Table tagsCard = createSectionCard(
            Core.bundle != null ? Core.bundle.get("sidebar.schematics.tags.title", "Sidebar Schematic Tags") : "Sidebar Schematic Tags",
            null,
            null
        );

        Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();
        Seq<String> allTags = new Seq<>();
        if(ui != null && ui.schematics != null){
            allTags.addAll(ui.schematics.getAllTags());
        }
        for(int i = 0; i < pinnedTags.size; i++){
            String pt = pinnedTags.get(i);
            if(!allTags.contains(pt)) allTags.add(pt);
        }

        Seq<String> unpinnedTags = new Seq<>();
        for(int i = 0; i < allTags.size; i++){
            if(!pinnedTags.contains(allTags.get(i))){
                unpinnedTags.add(allTags.get(i));
            }
        }

        if(allTags.isEmpty()){
            tagsCard.add(Core.bundle != null ? Core.bundle.get("sidebar.schematics.tags.empty", "No schematic tags yet.") : "No schematic tags yet.",
                Styles.smallLabel).color(Color.lightGray).pad(4f).left().row();
        }else{
            if(pinnedTags.any()){
                DragGroup<String> tagGroup = drag.createGroup((tag, dropIdx) -> {
                    if(ForkQoL.reorderSidebarSchematicTag(tag, dropIdx)){
                        notifySchematicTagsChanged();
                        rebuildList();
                    }
                });
                for(int i = 0; i < pinnedTags.size; i++){
                    String tag = pinnedTags.get(i);
                    DragRow<String> row = buildPinnedTagRow(tagGroup, tag);
                    tagGroup.add(row);
                    boolean lastInCard = i + 1 == pinnedTags.size && unpinnedTags.isEmpty();
                    tagsCard.add(row).growX().padBottom(lastInCard ? 0f : ROW_GAP).row();
                }
            }

            if(pinnedTags.any() && unpinnedTags.any()){
                tagsCard.image().color(CARD_BORDER).height(1f).growX().padTop(2f).padBottom(6f).row();
            }

            for(int i = 0; i < unpinnedTags.size; i++){
                final String tag = unpinnedTags.get(i);
                int count = schematics != null ? schematics.all().count(s -> s.labels.contains(tag)) : 0;
                Table row = createChamferRowCard(Color.gray, false, false);
                row.left().margin(6f, 11f, 6f, 10f);
                // Spacer matching drag-grip width so tag names align vertically with pinned tag rows
                row.add().size(14f, 22f).padRight(8f);
                row.add(tag + " [lightgray](" + count + ")[]", Styles.outlineLabel).left().growX().padRight(8f);
                // '+' button on the RIGHT at the exact same horizontal position as '-' on pinned rows
                row.add(createPlusMinusButton(true, "@sidebar.schematics.tags.add", () -> {
                    ForkQoL.toggleSidebarSchematicTag(tag);
                    focusPreview(PreviewKind.tag, SidebarTools.ID_SCHEMATICS, tag, true, null, false, null, null, false);
                    notifySchematicTagsChanged();
                    rebuildList();
                })).size(26f);
                attachHoverPreview(row, PreviewKind.tag, SidebarTools.ID_SCHEMATICS, tag, false, null, false, null, null);
                tagsCard.add(row).growX().padBottom(i + 1 < unpinnedTags.size ? ROW_GAP : 0f).row();
            }
        }
        contentTable.add(tagsCard).growX().padBottom(6f).row();

        ensureValidPreviewTarget(modGroups, pinnedTags);
        rebuildPreviewPane();

        if(scrollPane != null && savedScroll > 0.5f){
            Time.runTask(0f, () -> {
                scrollPane.layout();
                scrollPane.setScrollYForce(Mathf.clamp(savedScroll, 0f, scrollPane.getMaxY()));
                scrollPane.updateVisualScroll();
            });
        }
    }

    /** Clean 2-line 45°-chamfered card for a docked mod panel matching WatchersPanel cards. */
    private Table buildDockedModPanelCard(ModHudMerger.TabGroupSummary grp, ModHudMerger.PanelSummary p, int totalModGroups){
        final Color sizeCol = p.compact ? SidebarTheme.ON_GREEN_COLOR : Pal.accent;
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                boolean hl = (previewKind == PreviewKind.tool && p.key.equals(previewPanelKey)) || hasMouse();
                Draw.color(hl ? ROW_HOVER_BG : ROW_BG, (hl ? 0.92f : 0.84f) * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);

                // Left status stripe (clipped inside the chamfer corners, matching WatchersPanel)
                Draw.color(sizeCol, 0.92f * parentAlpha);
                Fill.crect(x, y + cut * 0.5f, Scl.scl(3f), Math.max(0f, height - cut));

                Draw.color(hl ? Pal.accent : CARD_BORDER, (hl ? 0.78f : 0.42f) * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        card.left().margin(7f, 11f, 7f, 9f);
        attachHoverPreview(card, PreviewKind.tool, grp.toolId, null, false, p.key, false, null, null);

        card.table(inner -> {
            inner.top().left();

            // Row 1: Panel title + compact/tall pill + Split/Merge + Undock
            inner.table(topRow -> {
                topRow.left();
                topRow.add(p.title, Styles.outlineLabel).color(Color.white).ellipsis(true).left().padRight(6f);
                String sizeLbl = p.compact
                    ? (Core.bundle != null ? Core.bundle.get("sidebar.modhud.manage.compact", "Compact") : "Compact")
                    : (Core.bundle != null ? Core.bundle.get("sidebar.modhud.manage.tall", "Tall") : "Tall");
                topRow.add(createChamferBadge(sizeLbl, sizeCol, null)).height(18f).padRight(6f);
                topRow.add().growX();

                if(grp.panels.size > 1){
                    String splitLbl = Core.bundle != null ? Core.bundle.get("sidebar.modhud.group.split", "Split") : "Split";
                    topRow.add(WatcherRuleDialog.createChamferButton(splitLbl, Color.lightGray, null, () -> {
                        ModHudMerger.splitToOwnTab(p.key);
                        focusPreview(PreviewKind.tool, ModHudMerger.getToolIdForPanel(p.key), null, false, p.key, false, null, null, false);
                        rebuildList();
                    })).height(24f).padRight(5f);
                }else if(totalModGroups >= 2){
                    String mergeLbl = Core.bundle != null ? Core.bundle.get("sidebar.modhud.group.merge", "Merge") : "Merge";
                    topRow.add(WatcherRuleDialog.createChamferButton(mergeLbl, Color.lightGray, null, () -> {
                        ModHudMerger.showMergeDialog(p.key);
                    })).height(24f).padRight(5f);
                }

                String undockTip = Core.bundle != null ? Core.bundle.get("sidebar.modhud.undock", "Undock back to HUD") : "Undock back to HUD";
                topRow.add(createChamferIconButton(Icon.exportSmall, 14f, Color.valueOf("ff9494"), Pal.remove, false, undockTip, () -> {
                    ModHudMerger.undock(p.key);
                    rebuildList();
                })).size(24f);
            }).growX().padBottom(6f).row();

            // Row 2: Mod name + animated 45°-chamfered Reflow | Fit | 100% buttons
            inner.table(botRow -> {
                botRow.left();
                botRow.add(p.modName, Styles.smallLabel).color(Color.lightGray).ellipsis(true).growX().minWidth(0f).left().padRight(8f);

                Table modeSeg = new Table();
                modeSeg.left();
                for(ModHudMerger.LayoutMode m : ModHudMerger.LayoutMode.values()){
                    final boolean active = p.layoutMode == m;
                    Table btn = createChamferModeButton(m, active, () -> {
                        ModHudMerger.setLayoutMode(p.key, m);
                        focusPreview(PreviewKind.tool, grp.toolId, null, false, p.key, false, null, null, false);
                        rebuildList();
                    });
                    btn.addListener(new Tooltip(t -> {
                        t.name = "__tooltip__";
                        t.background(Styles.black8).margin(4f).add(m.tooltipText(), Styles.smallOutlineLabel);
                    }));
                    modeSeg.add(btn).height(24f).padRight(4f);
                }
                botRow.add(modeSeg).right();
            }).growX();
        }).growX().minWidth(0f);

        return card;
    }

    private void ensureValidPreviewTarget(Seq<ModHudMerger.TabGroupSummary> modGroups, Seq<String> pinnedTags){
        if(previewKind == PreviewKind.floating && previewFloatingTitle != null){
            return;
        }
        if(previewKind == PreviewKind.tag && previewTag != null){
            if(!previewTagPinned || pinnedTags.contains(previewTag)){
                return;
            }
        }
        if(previewKind == PreviewKind.tool && previewToolId != null){
            SidebarTools.ToolRecord rec = SidebarTools.getRecord(previewToolId);
            if(rec != null && rec.tool.showInRail && !SidebarTools.isHiddenByUser(rec.tool.id)){
                return;
            }
        }
        // Default initial target when dialog opens (never snapped back during hover!)
        previewKind = PreviewKind.tool;
        previewTag = null;
        previewTagPinned = false;
        previewPanelKey = null;
        previewWholeGroup = false;
        previewFloatingTitle = null;
        previewFloatingIcon = null;
        previewFromHover = false;

        if(modGroups.any()){
            previewToolId = modGroups.first().toolId;
            return;
        }
        Seq<String> topIds = computeTopRailToolIds();
        previewToolId = topIds.any() ? topIds.first() : SidebarTools.ID_CHAT;
    }

    /** Rebuilds the right-hand Live Sidebar Preview inside a 45°-chamfered section card mirroring LeftSidebarFragment 1-to-1. */
    private void rebuildPreviewPane(){
        if(previewPane == null) return;
        previewPane.clearChildren();

        String previewTitle = Core.bundle != null ? Core.bundle.get("sidebar.manage.preview.title", "Live Sidebar Preview") : "Live Sidebar Preview";
        String previewHint = Core.bundle != null ? Core.bundle.get("sidebar.manage.preview.hint", "Click or hover") : "Click or hover";
        Table previewCard = createSectionCard(previewTitle, previewHint, null);

        Seq<String> topRailIds = computeTopRailToolIds();
        Seq<String> pinnedTags = ForkQoL.getSidebarSchematicTags();

        final String resolvedToolId = previewKind == PreviewKind.tool ? previewToolId : null;
        SidebarTools.ToolRecord effectiveRec = resolvedToolId != null ? SidebarTools.getRecord(resolvedToolId) : null;
        if(previewKind == PreviewKind.tool && effectiveRec == null && topRailIds.any()){
            effectiveRec = SidebarTools.getRecord(topRailIds.first());
        }
        final String activeToolId = effectiveRec != null ? effectiveRec.tool.id : resolvedToolId;
        ModHudMerger.TabGroupSummary activeModGrp = (previewKind == PreviewKind.tool && activeToolId != null)
            ? ModHudMerger.getTabGroupSummaryByToolId(activeToolId) : null;

        // Authentic miniature LeftSidebarFragment shell (translucent glass + bottom-right 12dp chamfer + crisp slate edge)
        Table stage = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float stroke = Scl.scl(2f);
                float half = stroke * 0.5f;
                float cut = Scl.scl(12f);
                Draw.color(0.03f, 0.03f, 0.03f, 0.84f * parentAlpha);
                SidebarTheme.fillBottomRightChamferedRect(x + half, y + half, width - stroke, height - stroke, cut);
                strokeBottomRightChamferedRect(x, y, width, height, cut, stroke, new Color(0.90f, 0.90f, 0.90f, 0.72f), parentAlpha);
                Draw.reset();
            }
        };
        stage.top().left();

        // 1. Authentic Mini Rail — EXACT 1-to-1 with LeftSidebarFragment (no phantom Schematics icon, no extra split line!)
        Table miniRail = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                Draw.color(0f, 0f, 0f, 0.76f * parentAlpha);
                Fill.crect(x + Scl.scl(2f), y + Scl.scl(2f), width - Scl.scl(2f), height - Scl.scl(4f));
                Draw.color(SidebarTheme.DIVIDER_COLOR, parentAlpha);
                Fill.crect(x + width - Scl.scl(2f), y + Scl.scl(2f), Scl.scl(2f), height - Scl.scl(4f));
                Draw.reset();
            }
        };
        miniRail.top().marginTop(6f).marginBottom(6f);

        for(int i = 0; i < topRailIds.size; i++){
            final SidebarTools.ToolRecord rec = SidebarTools.getRecord(topRailIds.get(i));
            if(rec == null) continue;
            final SidebarTool t = rec.tool;
            boolean isActive = previewKind == PreviewKind.tool && t.id.equals(activeToolId);
            boolean isGoldLit = isActive && previewFromHover;
            miniRail.add(buildMiniRailButton(t.id, t.resolveTitle(), t.resolveIcon(), t.preserveIconColor, isActive, isGoldLit))
                .size(34f, 34f).padBottom(2f).row();
        }

        // When previewing an undocked floating mod panel, light up a ghost slot showing where it will dock!
        if(previewKind == PreviewKind.floating && previewFloatingTitle != null){
            Table ghostSlot = new Table(){
                @Override
                protected void drawBackground(float x, float y){
                    float sq = Math.min(Scl.scl(28f), Math.min(width, height) - Scl.scl(3f));
                    float sx = x + (width - sq) * 0.5f;
                    float sy = y + (height - sq) * 0.5f;
                    Draw.color(Pal.accent, 0.30f * parentAlpha);
                    Fill.crect(sx, sy, sq, sq);
                    Draw.color(Pal.accent, 0.95f * parentAlpha);
                    Fill.crect(x + Scl.scl(2f), sy, Scl.scl(2.5f), sq);
                    Draw.reset();
                }
            };
            ghostSlot.add(createScaledIcon(previewFloatingIcon != null ? previewFloatingIcon : Icon.addSmall, 16f, Pal.accent)).size(22f);
            miniRail.add(ghostSlot).size(34f, 34f).padBottom(2f).row();
        }

        // Lower scrollable pinned schematic tags section (ONLY shown with divider when tags exist or previewing an unpinned tag!)
        boolean showUnpinnedGhost = previewKind == PreviewKind.tag && previewTag != null && !previewTagPinned && !pinnedTags.contains(previewTag);
        boolean showTagDivider = pinnedTags.any() || showUnpinnedGhost;

        Table tagRailHost = new Table();
        tagRailHost.top();
        for(int ti = 0; ti < pinnedTags.size; ti++){
            String rawTag = pinnedTags.get(ti);
            boolean tagActive = previewKind == PreviewKind.tag && rawTag.equals(previewTag);
            tagRailHost.add(buildMiniRailTagTile(rawTag, tagActive, tagActive && previewFromHover, false))
                .size(34f, 34f).padBottom(2f).row();
        }
        if(showUnpinnedGhost){
            tagRailHost.add(buildMiniRailTagTile(previewTag, true, true, true))
                .size(34f, 34f).padBottom(2f).row();
        }

        ScrollPane tagRailScroll = new ScrollPane(tagRailHost, Styles.noBarPane != null ? Styles.noBarPane : new ScrollPane.ScrollPaneStyle());
        tagRailScroll.setScrollingDisabled(true, false);
        tagRailScroll.setFadeScrollBars(false);
        tagRailScroll.setOverscroll(false, false);

        if(showTagDivider){
            miniRail.image().color(SidebarTheme.DIVIDER_COLOR).width(32f).height(2f).pad(3f, 0f, 4f, 0f).row();
        }
        miniRail.add(tagRailScroll).width(38f).growY().top().row();

        // Bottom rail footer matching real LeftSidebarFragment (Settings + real Pin chevron inside rail tiles!)
        miniRail.image().color(SidebarTheme.DIVIDER_COLOR).width(32f).height(2f).pad(2f, 0f, 4f, 0f).row();
        miniRail.add(buildMiniRailFooterGlyph(Icon.settingsSmall, 14f, Color.lightGray)).size(34f, 28f).padBottom(2f).row();
        Drawable pinChevron = SnapshotsDialog.createChevronDrawable(() -> 1);
        miniRail.add(buildMiniRailFooterGlyph(pinChevron, 12f, Color.white)).size(34f, 28f);

        stage.add(miniRail).width(42f).growY().top();

        // 2. Authentic Mini Drawer (Chamfered nameplate with clipped tilted watermark + 45°-chamfered cards)
        Table miniDrawer = new Table();
        miniDrawer.top().left();

        final String drawerTitle;
        final Drawable wmIcon;
        final boolean wmPreserve;
        if(previewKind == PreviewKind.floating && previewFloatingTitle != null){
            drawerTitle = previewFloatingTitle;
            wmIcon = previewFloatingIcon != null ? previewFloatingIcon : Icon.book;
            wmPreserve = previewFloatingIcon instanceof TextureRegionDrawable;
        }else if(previewKind == PreviewKind.tag && previewTag != null){
            drawerTitle = Strings.stripColors(previewTag);
            wmIcon = Icon.paste;
            wmPreserve = false;
        }else{
            drawerTitle = effectiveRec != null ? effectiveRec.tool.resolveTitle() : "Chat";
            wmIcon = effectiveRec != null ? effectiveRec.tool.resolveIcon() : Icon.chat;
            wmPreserve = effectiveRec != null && effectiveRec.tool.preserveIconColor;
        }

        final boolean headerGlow = previewFromHover;
        Table nameplate = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(10f);
                float stroke = Scl.scl(2f);
                float half = stroke * 0.5f;
                Draw.color(0.05f, 0.05f, 0.05f, 0.88f * parentAlpha);
                SidebarTheme.fillBottomRightChamferedRect(x, y + half, width - half, height - half, cut);
                if(wmIcon instanceof TextureRegionDrawable trd && trd.getRegion() != null){
                    float pad = Scl.scl(2f);
                    if(clipBegin(x, y + pad, width - pad, height - pad)){
                        float wmSz = height * 1.18f;
                        float cx = x + width - wmSz * 0.24f;
                        float cy = y + height - wmSz * 0.14f;
                        Draw.color(wmPreserve ? Color.white : new Color(0.75f, 0.75f, 0.75f, 1f), 0.16f * parentAlpha);
                        Draw.rect(trd.getRegion(), cx, cy, wmSz, wmSz, -12f);
                        Draw.reset();
                        clipEnd();
                    }
                }
                Color edgeCol = headerGlow ? Pal.accent : new Color(0.94f, 0.94f, 0.94f, 0.82f);
                strokeBottomRightChamferedCorner(x, y, width, height, cut, stroke, edgeCol, parentAlpha);
                Draw.reset();
            }
        };
        nameplate.left().margin(0f, 10f, 2f, 10f);
        Label npLbl = nameplate.add(drawerTitle, Styles.outlineLabel).color(Color.white).ellipsis(true).growX().minWidth(0f).left().get();
        npLbl.setFontScale(1.06f);
        miniDrawer.add(nameplate).growX().height(42f).padRight(22f).padTop(2f).top().left().row();

        Table miniBody = new Table();
        miniBody.top().left().margin(8f, 7f, 8f, 7f);

        String caption;
        if(previewKind == PreviewKind.floating && previewFloatingTitle != null){
            miniBody.add(buildMiniFloatingPreviewCard(previewFloatingTitle)).growX().top().left();
            caption = Core.bundle != null
                ? Core.bundle.format("sidebar.manage.preview.cap.floating", previewFloatingTitle)
                : previewFloatingTitle + ": click Dock to move this floating HUD panel into the sidebar.";
        }else if(activeModGrp != null){
            boolean isSoloTall = activeModGrp.panels.size == 1 && !activeModGrp.panels.first().compact;
            for(int i = 0; i < activeModGrp.panels.size; i++){
                final ModHudMerger.PanelSummary p = activeModGrp.panels.get(i);
                final boolean hl = p.key.equals(previewPanelKey)
                    || (previewWholeGroup && previewFromHover)
                    || (previewPanelKey == null && previewFromHover);
                Table wireCard = buildMiniPreviewCard(p, activeModGrp.panels.size > 1, isSoloTall, hl);
                if(isSoloTall){
                    miniBody.add(wireCard).grow().top().left().row();
                }else{
                    miniBody.add(wireCard).growX().top().left().padBottom(6f).row();
                }
            }
            if(activeModGrp.panels.size > 1){
                caption = Core.bundle != null
                    ? Core.bundle.format("sidebar.manage.preview.cap.stacked", activeModGrp.title, activeModGrp.panels.size)
                    : activeModGrp.title + ": stacks " + activeModGrp.panels.size + " clean collapsible cards with zero management buttons in-game.";
            }else if(isSoloTall){
                caption = Core.bundle != null
                    ? Core.bundle.format("sidebar.manage.preview.cap.tall", activeModGrp.title)
                    : activeModGrp.title + ": fills the full drawer height with zero header clutter.";
            }else{
                caption = Core.bundle != null
                    ? Core.bundle.format("sidebar.manage.preview.cap.solo", activeModGrp.title)
                    : activeModGrp.title + ": centered inside a clean dark-glass frame.";
            }
        }else if(previewKind == PreviewKind.tag && previewTag != null){
            miniBody.add(createBuiltInPreview(SidebarTools.ID_SCHEMATICS, previewFromHover)).grow().top().left();
            String cleanTag = Strings.stripColors(previewTag);
            if(previewTagPinned){
                caption = Core.bundle != null
                    ? Core.bundle.format("sidebar.manage.preview.cap.tag.pinned", cleanTag)
                    : cleanTag + ": pinned schematic tag shortcut in the lower rail.";
            }else{
                caption = Core.bundle != null
                    ? Core.bundle.format("sidebar.manage.preview.cap.tag.unpinned", cleanTag)
                    : cleanTag + ": click + to pin this tag shortcut into the lower rail.";
            }
        }else{
            miniBody.add(createBuiltInPreview(activeToolId, previewFromHover)).grow().top().left();
            if(effectiveRec != null && !SidebarTools.isToolCurrentlyVisible(effectiveRec) && !SidebarTools.isHiddenByUser(effectiveRec.tool.id)){
                if(SidebarTools.ID_CONSOLE.equals(effectiveRec.tool.id)){
                    caption = Core.bundle != null
                        ? Core.bundle.get("sidebar.tools.console.disabled", "Disabled in Game Settings (Settings -> Graphics -> Console).")
                        : "Disabled in Game Settings (Settings -> Graphics -> Console).";
                }else{
                    caption = Core.bundle != null
                        ? Core.bundle.format("sidebar.manage.preview.cap.inactive", drawerTitle)
                        : drawerTitle + ": currently inactive in this mode or settings.";
                }
            }else{
                caption = Core.bundle != null
                    ? Core.bundle.format("sidebar.manage.preview.cap.builtin", drawerTitle)
                    : drawerTitle + ": built-in sidebar tool. Drag rows on the left to change rail order.";
            }
        }

        miniDrawer.add(miniBody).grow().top().left();
        stage.add(miniDrawer).grow().top().left();

        previewCard.add(stage).growX().minHeight(350f).growY().padBottom(8f).row();

        // Soft chamfered caption pill matching WatchersPanel aesthetic
        Table capBox = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                Draw.color(ROW_BG, 0.80f * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(headerGlow ? Pal.accent : SidebarTheme.ON_GREEN_COLOR, 0.85f * parentAlpha);
                Fill.crect(x, y + cut * 0.5f, Scl.scl(3f), Math.max(0f, height - cut));
                Draw.color(headerGlow ? Pal.accent : CARD_BORDER, (headerGlow ? 0.55f : 0.36f) * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.2f));
                Draw.reset();
            }
        };
        capBox.left().margin(7f, 11f, 7f, 9f);
        capBox.add(caption, Styles.smallLabel).color(Color.lightGray).wrap().growX().left();
        previewCard.add(capBox).growX();

        previewPane.add(previewCard).grow().top().left();
    }

    /** Borderless soft-white glowing rail button mirroring {@code LeftSidebarFragment.drawRailButtonBg}, with gold glow when hovered from manager. */
    private Table buildMiniRailButton(String toolId, String title, Drawable icon, boolean preserveColor, boolean isActive, boolean isGoldLit){
        final float[] hoverAnim = {0f};
        Table rbtn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float h = hoverAnim[0];
                float targetSq = Mathf.lerp(Scl.scl(26f), Scl.scl(30f), isGoldLit ? 1f : h);
                float sq = Math.min(targetSq, Math.min(width, height) - Scl.scl(3f));
                float sx = x + (width - sq) * 0.5f;
                float sy = y + (height - sq) * 0.5f;
                if(isGoldLit){
                    Draw.color(Pal.accent, 0.34f * parentAlpha);
                    Fill.crect(sx, sy, sq, sq);
                    Draw.color(Pal.accent, 0.96f * parentAlpha);
                    Fill.crect(x + Scl.scl(2f), sy, Scl.scl(2.5f), sq);
                }else{
                    float alpha = isActive
                        ? Mathf.lerp(0.38f, 0.48f, h)
                        : Mathf.lerp(0.12f, 0.26f, h);
                    Draw.color(1f, 1f, 1f, alpha * parentAlpha);
                    Fill.crect(sx, sy, sq, sq);
                }
                Draw.reset();
            }
        };
        rbtn.touchable = Touchable.enabled;
        rbtn.update(() -> hoverAnim[0] = Mathf.lerpDelta(hoverAnim[0], rbtn.hasMouse() ? 1f : 0f, 0.28f));
        rbtn.add(createScaledIcon(icon, preserveColor ? 19f : 16f, (!preserveColor && isGoldLit) ? Pal.accent : Color.white)).size(24f);
        rbtn.clicked(() -> {
            if(Sounds.uiButton != null) Sounds.uiButton.play();
            focusPreview(PreviewKind.tool, toolId, null, false, null, false, null, null, false);
        });
        rbtn.addListener(new Tooltip(tt -> {
            tt.name = "__tooltip__";
            tt.background(Styles.black8).margin(4f).add(title, Styles.smallOutlineLabel);
        }));
        return rbtn;
    }

    /** Full square pinned schematic tag tile using the exact real sidebar glyph formatter (`SchematicsPanel.drawTagGlyph`). */
    private Table buildMiniRailTagTile(String rawTag, boolean isActive, boolean isGoldLit, boolean ghostAdd){
        final float[] hoverAnim = {0f};
        final String cleanTitle = Strings.stripColors(rawTag);
        Table tagBtn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float h = hoverAnim[0];
                float targetSq = Mathf.lerp(Scl.scl(26f), Scl.scl(30f), isGoldLit ? 1f : h);
                float sq = Math.min(targetSq, Math.min(width, height) - Scl.scl(3f));
                float sx = x + (width - sq) * 0.5f;
                float sy = y + (height - sq) * 0.5f;
                if(isGoldLit || ghostAdd){
                    Color c = ghostAdd ? SidebarTheme.ON_GREEN_COLOR : Pal.accent;
                    Draw.color(c, 0.34f * parentAlpha);
                    Fill.crect(sx, sy, sq, sq);
                    Draw.color(c, 0.96f * parentAlpha);
                    Fill.crect(x + Scl.scl(2f), sy, Scl.scl(2.5f), sq);
                }else{
                    float alpha = isActive
                        ? Mathf.lerp(0.38f, 0.48f, h)
                        : Mathf.lerp(0.12f, 0.26f, h);
                    Draw.color(1f, 1f, 1f, alpha * parentAlpha);
                    Fill.crect(sx, sy, sq, sq);
                }
                Draw.reset();
            }
        };
        tagBtn.touchable = Touchable.enabled;
        tagBtn.update(() -> hoverAnim[0] = Mathf.lerpDelta(hoverAnim[0], tagBtn.hasMouse() ? 1f : 0f, 0.28f));
        Element glyph = new Element(){
            @Override
            public void draw(){
                Color tint = ghostAdd ? SidebarTheme.ON_GREEN_COLOR : (isGoldLit ? Pal.accent : Color.white);
                SchematicsPanel.drawTagGlyph(rawTag, x, y, width, height, 17f, 1f + 0.14f * hoverAnim[0], 0f, tint, parentAlpha);
            }
        };
        glyph.touchable = Touchable.disabled;
        tagBtn.add(glyph).size(34f, 34f);
        tagBtn.clicked(() -> {
            if(Sounds.uiButton != null) Sounds.uiButton.play();
            focusPreview(PreviewKind.tag, SidebarTools.ID_SCHEMATICS, rawTag, !ghostAdd, null, false, null, null, false);
        });
        tagBtn.addListener(new Tooltip(tt -> {
            tt.name = "__tooltip__";
            tt.background(Styles.black8).margin(4f).add(cleanTitle, Styles.smallOutlineLabel);
        }));
        return tagBtn;
    }

    /** Subtle rail square for the bottom Settings & Pin footer icons matching the real sidebar. */
    private static Table buildMiniRailFooterGlyph(Drawable icon, float iconDp, Color tint){
        Table tile = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float sq = Math.min(Scl.scl(24f), Math.min(width, height) - Scl.scl(4f));
                float sx = x + (width - sq) * 0.5f;
                float sy = y + (height - sq) * 0.5f;
                Draw.color(1f, 1f, 1f, 0.10f * parentAlpha);
                Fill.crect(sx, sy, sq, sq);
                Draw.reset();
            }
        };
        tile.add(createScaledIcon(icon, iconDp, tint)).size(iconDp + 4f);
        return tile;
    }

    private static Table buildMiniFloatingPreviewCard(String title){
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                Draw.color(ROW_HOVER_BG, 0.88f * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(Pal.accent, 0.85f * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.4f));
                Draw.reset();
            }
        };
        card.top().left().margin(8f, 10f, 8f, 10f);
        card.add(title, Styles.smallOutlineLabel).color(Pal.accent).ellipsis(true).growX().minWidth(0f).left().padBottom(4f).row();
        String body = Core.bundle != null
            ? Core.bundle.get("sidebar.manage.preview.floating.body", "Dock to host inside sidebar")
            : "Dock to host inside sidebar";
        card.add(body, Styles.smallLabel).color(Color.lightGray).wrap().growX().left();
        return card;
    }

    /** 45°-chamfered mini card mirroring the actual in-game mod tab card style. */
    private static Table buildMiniPreviewCard(ModHudMerger.PanelSummary p, boolean stacked, boolean soloTall, boolean highlighted){
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                Draw.color(highlighted ? ROW_HOVER_BG : ROW_BG, (highlighted ? 0.90f : 0.78f) * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(highlighted ? Pal.accent : CARD_BORDER, (highlighted ? 0.90f : 0.45f) * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(highlighted ? 1.5f : 1.2f));
                Draw.reset();
            }
        };
        card.top().left();

        Table hdr = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(4f);
                float pad = Scl.scl(1.2f);
                Draw.color(highlighted ? Pal.accent : Color.white, (highlighted ? 0.14f : 0.05f) * parentAlpha);
                SidebarTheme.fillOctagonRect(x + pad, y, width - pad * 2f, height - pad, cut);
                Draw.color(highlighted ? Pal.accent : new Color(0.60f, 0.60f, 0.60f, 1f), (highlighted ? 0.45f : 0.22f) * parentAlpha);
                Fill.crect(x + Scl.scl(5f), y, Math.max(0f, width - Scl.scl(10f)), Scl.scl(1f));
                Draw.reset();
            }
        };
        hdr.left().margin(4f, 7f, 4f, 7f);
        if(stacked && Icon.downOpenSmall != null){
            hdr.image(Icon.downOpenSmall).size(9f).color(Pal.accent).padRight(4f);
        }
        hdr.add(p.title, Styles.smallOutlineLabel).color(Color.white).ellipsis(true).growX().minWidth(0f).left().padRight(4f);
        hdr.add(p.layoutMode.shortLabel(), Styles.smallLabel)
            .color(p.layoutMode == ModHudMerger.LayoutMode.reflow ? Pal.accent : Color.valueOf(SidebarTheme.NOTIF_COLOR_SKY));
        card.add(hdr).growX().row();

        Element wire = new Element(){
            @Override
            public void draw(){
                float pad = Scl.scl(6f);
                float bx = x + pad, by = y + pad;
                float bw = Math.max(8f, width - pad * 2f);
                float bh = Math.max(8f, height - pad * 2f);
                Color tileFill = highlighted ? Pal.accent : Color.valueOf(SidebarTheme.NOTIF_COLOR_SKY);
                float tCut = Scl.scl(2.5f);

                if(soloTall){
                    float barH = Math.min(Scl.scl(12f), bh * 0.12f);
                    Draw.color(1f, 1f, 1f, 0.10f * parentAlpha);
                    SidebarTheme.fillOctagonRect(bx, by + bh - barH, bw, barH, tCut);

                    float gridTop = by + bh - barH - Scl.scl(5f);
                    float gridH = Math.max(8f, gridTop - by);
                    int cols = p.layoutMode == ModHudMerger.LayoutMode.reflow ? 5 : 6;
                    float gap = Scl.scl(3f);
                    float cw = (bw - gap * (cols - 1)) / cols;
                    float ch = Math.min(cw, Scl.scl(18f));
                    int rows = Math.max(2, Math.min(8, (int)((gridH + gap) / (ch + gap))));
                    for(int r = 0; r < rows; r++){
                        float ry = gridTop - ch - r * (ch + gap);
                        if(ry < by) break;
                        for(int c = 0; c < cols; c++){
                            float rx = bx + c * (cw + gap);
                            Draw.color(tileFill, 0.24f * parentAlpha);
                            SidebarTheme.fillOctagonRect(rx, ry, cw, ch, Scl.scl(2f));
                        }
                    }
                }else if(p.layoutMode == ModHudMerger.LayoutMode.reflow){
                    int cols = 3, rows = 2;
                    float gap = Scl.scl(4f);
                    float cw = (bw - gap * (cols - 1)) / cols;
                    float ch = Math.min(Scl.scl(16f), (bh - gap) * 0.5f);
                    for(int r = 0; r < rows; r++){
                        float ry = by + bh - ch - r * (ch + gap);
                        for(int c = 0; c < cols; c++){
                            float rx = bx + c * (cw + gap);
                            Draw.color(tileFill, 0.24f * parentAlpha);
                            SidebarTheme.fillOctagonRect(rx, ry, cw, ch, tCut);
                        }
                    }
                }else if(p.layoutMode == ModHudMerger.LayoutMode.fitScale){
                    float scl = 0.82f;
                    float fw = bw * scl, fh = bh * scl;
                    float fx = bx + (bw - fw) * 0.5f, fy = by + (bh - fh) * 0.5f;
                    Draw.color(Pal.accent, 0.45f * parentAlpha);
                    SidebarTheme.strokeOctagonRect(fx - Scl.scl(2f), fy - Scl.scl(2f), fw + Scl.scl(4f), fh + Scl.scl(4f), Scl.scl(3f), Scl.scl(1.1f));
                    int cols = 4;
                    float gap = Scl.scl(3f);
                    float cw = (fw - gap * (cols - 1)) / cols;
                    float ch = Math.min(Scl.scl(14f), fh * 0.45f);
                    for(int r = 0; r < 2; r++){
                        float ry = fy + fh - ch - r * (ch + gap);
                        for(int c = 0; c < cols; c++){
                            Draw.color(Pal.accent, 0.26f * parentAlpha);
                            SidebarTheme.fillOctagonRect(fx + c * (cw + gap), ry, cw, ch, Scl.scl(2f));
                        }
                    }
                }else{
                    int cols = 4;
                    float gap = Scl.scl(4f);
                    float cw = bw * 0.30f;
                    float ch = Math.min(Scl.scl(16f), (bh - gap) * 0.5f);
                    for(int r = 0; r < 2; r++){
                        float ry = by + bh - ch - r * (ch + gap);
                        for(int c = 0; c < cols; c++){
                            float rx = bx + c * (cw + gap);
                            float visW = Math.min(cw, (bx + bw) - rx);
                            if(visW <= 2f) break;
                            Draw.color(tileFill, 0.22f * parentAlpha);
                            SidebarTheme.fillOctagonRect(rx, ry, visW, ch, Scl.scl(2f));
                        }
                    }
                    Draw.color(Pal.accent, 0.85f * parentAlpha);
                    Lines.stroke(Scl.scl(1.4f));
                    float cy = by + bh * 0.5f;
                    Lines.line(bx + bw - Scl.scl(16f), cy, bx + bw - Scl.scl(3f), cy);
                    Lines.line(bx + bw - Scl.scl(8f), cy + Scl.scl(4f), bx + bw - Scl.scl(3f), cy);
                    Lines.line(bx + bw - Scl.scl(8f), cy - Scl.scl(4f), bx + bw - Scl.scl(3f), cy);
                }
                Draw.reset();
            }
        };
        wire.touchable = Touchable.disabled;
        if(soloTall){
            card.add(wire).grow();
        }else{
            card.add(wire).growX().height(p.layoutMode == ModHudMerger.LayoutMode.reflow ? 56f : 48f);
        }
        return card;
    }

    private static Element createBuiltInPreview(@Nullable String toolId, boolean highlighted){
        Element el = new Element(){
            @Override
            public void draw(){
                float pad = Scl.scl(4f);
                float bx = x + pad, by = y + pad;
                float bw = Math.max(10f, width - pad * 2f), bh = Math.max(10f, height - pad * 2f);
                Color sky = Color.valueOf(SidebarTheme.NOTIF_COLOR_SKY);
                Color strokeCol = highlighted ? Pal.accent : CARD_BORDER;
                float strokeA = highlighted ? 0.72f : 0.42f;

                if(SidebarTools.ID_SCHEMATICS.equals(toolId)){
                    float searchH = Scl.scl(22f);
                    Draw.color(ROW_BG, 0.84f * parentAlpha);
                    SidebarTheme.fillOctagonRect(bx, by + bh - searchH, bw, searchH, Scl.scl(4f));
                    Draw.color(strokeCol, strokeA * parentAlpha);
                    SidebarTheme.strokeOctagonRect(bx, by + bh - searchH, bw, searchH, Scl.scl(4f), Scl.scl(1.1f));

                    int cols = 2;
                    float gap = Scl.scl(6f);
                    float cw = (bw - gap) * 0.5f;
                    float ch = Scl.scl(46f);
                    float topY = by + bh - searchH - Scl.scl(8f);
                    for(int r = 0; r < 4; r++){
                        float ry = topY - ch - r * (ch + gap);
                        if(ry < by) break;
                        for(int c = 0; c < cols; c++){
                            Draw.color(highlighted ? ROW_HOVER_BG : ROW_BG, 0.80f * parentAlpha);
                            SidebarTheme.fillOctagonRect(bx + c * (cw + gap), ry, cw, ch, Scl.scl(4f));
                            Draw.color(strokeCol, strokeA * parentAlpha);
                            SidebarTheme.strokeOctagonRect(bx + c * (cw + gap), ry, cw, ch, Scl.scl(4f), Scl.scl(1.1f));
                        }
                    }
                }else if(SidebarTools.ID_ALERTS.equals(toolId)){
                    float ch = Scl.scl(44f), gap = Scl.scl(7f);
                    float cut = Scl.scl(5f);
                    for(int r = 0; r < 3; r++){
                        float ry = by + bh - ch - r * (ch + gap);
                        if(ry < by) break;
                        Color stripe = r == 0 ? Pal.accent : SidebarTheme.ON_GREEN_COLOR;
                        Draw.color(highlighted ? ROW_HOVER_BG : ROW_BG, 0.84f * parentAlpha);
                        SidebarTheme.fillOctagonRect(bx, ry, bw, ch, cut);
                        Draw.color(stripe, 0.92f * parentAlpha);
                        Fill.crect(bx, ry + cut * 0.5f, Scl.scl(3f), Math.max(0f, ch - cut));
                        Draw.color(highlighted ? Pal.accent : stripe, (highlighted ? 0.72f : 0.42f) * parentAlpha);
                        SidebarTheme.strokeOctagonRect(bx, ry, bw, ch, cut, Scl.scl(1.2f));
                        Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                        Fill.crect(bx + Scl.scl(10f), ry + ch - Scl.scl(15f), bw * 0.55f, Scl.scl(6f));
                        Fill.crect(bx + Scl.scl(10f), ry + Scl.scl(10f), bw * 0.72f, Scl.scl(5f));
                    }
                }else if(SidebarTools.ID_STICKERS.equals(toolId)){
                    float ch = Scl.scl(54f), gap = Scl.scl(7f), cut = Scl.scl(5f);
                    for(int r = 0; r < 3; r++){
                        float ry = by + bh - ch - r * (ch + gap);
                        if(ry < by) break;
                        Draw.color(highlighted ? ROW_HOVER_BG : ROW_BG, 0.84f * parentAlpha);
                        SidebarTheme.fillOctagonRect(bx, ry, bw, ch, cut);
                        Draw.color(strokeCol, strokeA * parentAlpha);
                        SidebarTheme.strokeOctagonRect(bx, ry, bw, ch, cut, Scl.scl(1.2f));
                        Draw.color(sky, 0.25f * parentAlpha);
                        SidebarTheme.fillOctagonRect(bx + Scl.scl(8f), ry + Scl.scl(9f), Scl.scl(36f), ch - Scl.scl(18f), Scl.scl(3f));
                        Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                        Fill.crect(bx + Scl.scl(52f), ry + ch - Scl.scl(18f), bw * 0.42f, Scl.scl(6f));
                        Fill.crect(bx + Scl.scl(52f), ry + Scl.scl(14f), bw * 0.55f, Scl.scl(5f));
                    }
                }else if(SidebarTools.ID_SNAPSHOTS.equals(toolId)){
                    float ch = Scl.scl(46f), gap = Scl.scl(7f), cut = Scl.scl(5f);
                    for(int r = 0; r < 4; r++){
                        float ry = by + bh - ch - r * (ch + gap);
                        if(ry < by) break;
                        Color accent = r == 0 ? Pal.accent : sky;
                        Draw.color(highlighted ? ROW_HOVER_BG : ROW_BG, 0.84f * parentAlpha);
                        SidebarTheme.fillOctagonRect(bx, ry, bw, ch, cut);
                        Draw.color(accent, 0.88f * parentAlpha);
                        Fill.crect(bx, ry + cut * 0.5f, Scl.scl(3f), Math.max(0f, ch - cut));
                        Draw.color(highlighted ? Pal.accent : accent, (highlighted ? 0.72f : 0.36f) * parentAlpha);
                        SidebarTheme.strokeOctagonRect(bx, ry, bw, ch, cut, Scl.scl(1.2f));
                        Draw.color(1f, 1f, 1f, 0.16f * parentAlpha);
                        Fill.crect(bx + Scl.scl(10f), ry + ch - Scl.scl(16f), bw * 0.48f, Scl.scl(6f));
                        Fill.crect(bx + Scl.scl(10f), ry + Scl.scl(10f), bw * 0.66f, Scl.scl(5f));
                    }
                }else if(SidebarTools.ID_CONSOLE.equals(toolId)){
                    float inputH = Scl.scl(24f);
                    Draw.color(ROW_BG, 0.86f * parentAlpha);
                    SidebarTheme.fillOctagonRect(bx, by, bw, inputH, Scl.scl(4f));
                    Draw.color(strokeCol, strokeA * parentAlpha);
                    SidebarTheme.strokeOctagonRect(bx, by, bw, inputH, Scl.scl(4f), Scl.scl(1.2f));

                    float[] widths = {0.82f, 0.64f, 0.90f, 0.52f, 0.78f, 0.68f, 0.85f};
                    for(int i = 0; i < widths.length; i++){
                        float ry = by + inputH + Scl.scl(10f) + i * Scl.scl(17f);
                        if(ry + Scl.scl(8f) > by + bh) break;
                        Draw.color(i == 0 ? Pal.accent : SidebarTheme.ON_GREEN_COLOR, (highlighted ? 0.34f : 0.22f) * parentAlpha);
                        SidebarTheme.fillOctagonRect(bx, ry, bw * widths[i], Scl.scl(8f), Scl.scl(2f));
                    }
                }else{
                    float inputH = Scl.scl(24f);
                    Draw.color(ROW_BG, 0.84f * parentAlpha);
                    SidebarTheme.fillOctagonRect(bx, by, bw, inputH, Scl.scl(4f));
                    Draw.color(strokeCol, strokeA * parentAlpha);
                    SidebarTheme.strokeOctagonRect(bx, by, bw, inputH, Scl.scl(4f), Scl.scl(1.1f));

                    float[] widths = {0.72f, 0.88f, 0.56f, 0.82f, 0.64f};
                    for(int i = 0; i < widths.length; i++){
                        float ry = by + inputH + Scl.scl(10f) + i * Scl.scl(22f);
                        if(ry + Scl.scl(12f) > by + bh) break;
                        Draw.color(i == 1 || highlighted ? Pal.accent : sky, (highlighted ? 0.28f : 0.22f) * parentAlpha);
                        SidebarTheme.fillOctagonRect(bx, ry, bw * widths[i], Scl.scl(12f), Scl.scl(3f));
                    }
                }
                Draw.reset();
            }
        };
        el.touchable = Touchable.disabled;
        return el;
    }

    private DragRow<SidebarTools.ToolRecord> buildToolRow(DragGroup<SidebarTools.ToolRecord> group, SidebarTools.ToolRecord rec){
        SidebarTool tool = rec.tool;
        boolean hidden = SidebarTools.isHiddenByUser(tool.id);
        boolean runtimeVisible = SidebarTools.isToolCurrentlyVisible(rec);
        boolean inactiveBySetting = !hidden && !runtimeVisible;
        boolean effectiveActive = !hidden && runtimeVisible;
        boolean pillOn = SidebarTools.isPillEnabledByUser(tool.id);
        boolean isSel = previewKind == PreviewKind.tool && tool.id.equals(previewToolId);
        Color stripeCol = rec.faulted ? Pal.health
            : (!effectiveActive ? Color.gray : (tool.core ? Pal.accent : (tool.builtIn ? SidebarTheme.ON_GREEN_COLOR : Color.valueOf(SidebarTheme.NOTIF_COLOR_SKY))));

        DragRow<SidebarTools.ToolRecord> row = new DragRow<>(drag, group, rec, stripeCol, isSel, effectiveActive, () -> {
            focusPreview(PreviewKind.tool, tool.id, null, false, null, false, null, null, false);
        });
        row.left().margin(7f, 11f, 7f, 10f);
        attachHoverPreview(row, PreviewKind.tool, tool.id, null, false, null, false, null, null);

        row.add(createDragGrip()).size(14f, 22f).padRight(8f);

        row.add(createScaledIcon(tool.resolveIcon(), tool.preserveIconColor ? 22f : 19f,
            rec.faulted ? Pal.health : (!effectiveActive ? Color.gray : Color.white))).size(24f).padRight(9f);

        row.table(info -> {
            info.left();
            info.table(topLine -> {
                topLine.left();
                topLine.add(tool.resolveTitle(), Styles.outlineLabel)
                    .color(!effectiveActive ? Color.gray : Color.white).left().padRight(7f);

                String srcText = rec.faulted
                    ? (Core.bundle != null ? Core.bundle.get("sidebar.tools.source.error", "ERROR") : "ERROR")
                    : tool.resolveSourceLabel();
                Color srcColor = rec.faulted ? Pal.health
                    : (!effectiveActive ? Color.gray
                        : (tool.core ? Pal.accent : (tool.builtIn ? Color.lightGray : Color.valueOf(SidebarTheme.NOTIF_COLOR_SKY))));
                topLine.add(createChamferBadge(srcText, srcColor, null)).height(18f);
            }).left().row();

            if(SidebarTools.ID_CONSOLE.equals(tool.id)){
                String hint;
                Color hintCol;
                if(inactiveBySetting){
                    hint = Core.bundle != null
                        ? Core.bundle.get("sidebar.tools.console.disabled", "Off in Game Settings (Settings -> Graphics -> Console)")
                        : "Off in Game Settings (Settings -> Graphics -> Console)";
                    hintCol = Color.gray;
                }else if(hidden){
                    hint = Core.bundle != null
                        ? Core.bundle.get("sidebar.tools.console.vanilla", "Hidden — vanilla F8 Console active")
                        : "Hidden — vanilla F8 Console active";
                    hintCol = Color.gray;
                }else{
                    hint = Core.bundle != null
                        ? Core.bundle.get("sidebar.tools.console.sidebar", "Hosted in sidebar (hide to restore vanilla F8 Console)")
                        : "Hosted in sidebar (hide to restore vanilla F8 Console)";
                    hintCol = Color.valueOf(SidebarTheme.NOTIF_COLOR_SKY);
                }
                info.add(hint, Styles.smallLabel).color(hintCol).left().wrap().growX().padTop(2f);
            }else if(rec.faulted && rec.lastError != null){
                String errText = rec.lastError.getClass().getSimpleName() + (rec.faultStage != null ? " (" + rec.faultStage + ")" : "");
                info.add(errText, Styles.smallLabel).color(Pal.health).left().wrap().growX().padTop(2f);
            }
        }).growX().minWidth(0f).left().padRight(8f);

        if(rec.faulted){
            String retryLbl = Core.bundle != null ? Core.bundle.get("sidebar.tools.error.retry", "Retry") : "Retry";
            row.add(WatcherRuleDialog.createChamferButton(retryLbl, Pal.accent, () -> true, () -> {
                SidebarTools.retryTool(tool.id);
                rebuildList();
            })).height(26f).padRight(5f);
        }

        if(tool.supportsPill()){
            String pillLabel = pillOn
                ? (Core.bundle != null ? Core.bundle.get("sidebar.tools.pill.on", "Pill: ON") : "Pill: ON")
                : (Core.bundle != null ? Core.bundle.get("sidebar.tools.pill.off", "Pill: OFF") : "Pill: OFF");
            row.add(WatcherRuleDialog.createChamferButton(pillLabel, SidebarTheme.ON_GREEN_COLOR, () -> pillOn, () -> {
                SidebarTools.setPillEnabledByUser(tool.id, !pillOn);
                rebuildList();
            })).height(26f).minWidth(68f).padRight(5f);
        }

        if(tool.core){
            row.add(createChamferBadge(
                Core.bundle != null ? Core.bundle.get("sidebar.tools.source.core", "Core") : "Core",
                Pal.accent, Icon.lockSmall
            )).height(26f).minWidth(68f);
        }else if(inactiveBySetting){
            String offLabel = SidebarTools.ID_CONSOLE.equals(tool.id)
                ? (Core.bundle != null ? Core.bundle.get("sidebar.tools.offsettings", "Off") : "Off")
                : (Core.bundle != null ? Core.bundle.get("sidebar.tools.inactive", "Inactive") : "Inactive");
            row.add(createChamferBadge(offLabel, Color.gray, null)).height(26f).minWidth(68f);
        }else{
            String visLabel = hidden
                ? (Core.bundle != null ? Core.bundle.get("sidebar.tools.hidden", "Hidden") : "Hidden")
                : (Core.bundle != null ? Core.bundle.get("sidebar.tools.shown", "Shown") : "Shown");
            row.add(WatcherRuleDialog.createChamferButton(visLabel, SidebarTheme.ON_GREEN_COLOR, () -> !hidden, () -> {
                SidebarTools.setHiddenByUser(tool.id, !hidden);
                rebuildList();
            })).height(26f).minWidth(68f);
        }

        return row;
    }

    private DragRow<String> buildPinnedTagRow(DragGroup<String> group, String tag){
        int count = schematics != null ? schematics.all().count(s -> s.labels.contains(tag)) : 0;

        DragRow<String> row = new DragRow<>(drag, group, tag, Pal.accent, previewKind == PreviewKind.tag && tag.equals(previewTag), true, () -> {
            focusPreview(PreviewKind.tag, SidebarTools.ID_SCHEMATICS, tag, true, null, false, null, null, false);
        });
        row.left().margin(6f, 11f, 6f, 10f);
        attachHoverPreview(row, PreviewKind.tag, SidebarTools.ID_SCHEMATICS, tag, true, null, false, null, null);

        row.add(createDragGrip()).size(14f, 22f).padRight(8f);
        row.add(tag + " [lightgray](" + count + ")[]", Styles.outlineLabel).left().growX().padRight(8f);

        // '−' button on the RIGHT at the exact same horizontal position as '+' on unpinned rows
        row.add(createPlusMinusButton(false, "@sidebar.schematics.tags.remove", () -> {
            ForkQoL.toggleSidebarSchematicTag(tag);
            notifySchematicTagsChanged();
            rebuildList();
        })).size(26f);

        return row;
    }

    // ---- Authentic MindustryS 45°-Chamfered UI Primitives (matching WatcherRuleDialog & WatchersPanel) ----

    /** 45°-chamfered octagonal section card matching {@link WatcherRuleDialog}'s section cards. */
    private static Table createSectionCard(String heading, @Nullable String rightHint, @Nullable String subtitle){
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(7f);
                Draw.color(CARD_BG, CARD_BG.a * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(CARD_BORDER, CARD_BORDER.a * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        card.top().left().margin(12f, 15f, 12f, 15f);
        if(rightHint != null && !rightHint.isEmpty()){
            card.table(hdr -> {
                hdr.left();
                hdr.add(heading, Styles.outlineLabel).color(Pal.accent).ellipsis(true).minWidth(0f).left().growX().padRight(10f);
                hdr.add(rightHint, Styles.smallLabel).color(Color.gray).right();
            }).growX().padBottom(4f).row();
        }else{
            card.add(heading, Styles.outlineLabel).color(Pal.accent).left().padBottom(4f).row();
        }
        card.image().color(Pal.accent).height(1.5f).growX().padBottom(subtitle != null ? 5f : 9f).row();
        if(subtitle != null && !subtitle.isEmpty()){
            card.add(subtitle, Styles.smallLabel).color(Color.lightGray).wrap().growX().left().padBottom(8f).row();
        }
        return card;
    }

    private static Table createChamferRowCard(Color stripeCol, boolean selected, boolean active){
        return new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                boolean hov = hasMouse();
                Draw.color(hov ? ROW_HOVER_BG : ROW_BG, (hov ? 0.92f : (active ? 0.82f : 0.56f)) * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(stripeCol, (active ? 0.90f : 0.35f) * parentAlpha);
                Fill.crect(x, y + cut * 0.5f, Scl.scl(3f), Math.max(0f, height - cut));
                Draw.color(selected ? Pal.accent : (hov ? Color.lightGray : CARD_BORDER),
                    (selected ? 0.82f : (hov ? 0.55f : 0.38f)) * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
    }

    private static Table createChamferGroupCard(boolean selected){
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(6f);
                Draw.color(0.025f, 0.025f, 0.025f, 0.82f * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(selected ? Pal.accent : CARD_BORDER, (selected ? 0.82f : 0.44f) * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(selected ? 1.5f : 1.3f));
                Draw.reset();
            }
        };
        card.top().left();
        return card;
    }

    /** Soft 45°-chamfered pill badge (subtle tint fill, gentle border, zero sharp rectangular boxes). */
    private static Table createChamferBadge(String text, Color tint, @Nullable Drawable icon){
        Table badge = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Math.min(Scl.scl(3.5f), Math.min(width, height) * 0.30f);
                Draw.color(tint, 0.14f * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(tint, 0.42f * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.1f));
                Draw.reset();
            }
        };
        badge.center().margin(1f, 7f, 1f, 7f);
        if(icon != null){
            badge.add(createScaledIcon(icon, 11f, tint)).size(12f).padRight(4f);
        }
        badge.add(text, Styles.smallOutlineLabel).color(tint);
        return badge;
    }

    /** Animated 45°-chamfered '+' (add tag) or '−' (remove tag) button with matched vector stroke. */
    private static Table createPlusMinusButton(boolean plus, @Nullable String tooltip, Runnable onClick){
        final boolean[] st = {false, false};
        final float[] hoverAnim = {0f};
        final float[] pressAnim = {0f};
        final Color accent = plus ? SidebarTheme.ON_GREEN_COLOR : Pal.remove;
        final Color glyphCol = plus ? SidebarTheme.ON_GREEN_COLOR : Color.valueOf("ff9494");

        Table btn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Math.min(Scl.scl(4.5f), Math.min(width, height) * 0.28f);
                float h = hoverAnim[0];
                float p = pressAnim[0];
                Draw.color(0.04f, 0.04f, 0.04f, (0.80f + 0.14f * h) * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                if(h > 0.01f){
                    Draw.color(accent, 0.18f * h * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }
                if(p > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.18f * p * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }
                Color border = h > 0.05f ? accent : Color.white;
                Draw.color(border, Mathf.lerp(0.38f, 0.92f, h) * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        btn.name = "chamfer-btn";
        btn.userObject = st;
        btn.touchable = Touchable.enabled;
        btn.center();

        Element glyph = new Element(){
            @Override
            public void draw(){
                float cx = x + width * 0.5f;
                float cy = y + height * 0.5f;
                float arm = Scl.scl(10f);
                float thick = Scl.scl(2f);
                Draw.color(glyphCol, parentAlpha);
                Fill.rect(cx, cy, arm, thick);
                if(plus){
                    Fill.rect(cx, cy, thick, arm);
                }
                Draw.reset();
            }
        };
        glyph.touchable = Touchable.disabled;
        btn.add(glyph).size(14f);

        attachChamferInteraction(btn, st, hoverAnim, pressAnim, onClick);
        if(tooltip != null && !tooltip.isEmpty()){
            String tipText = tooltip.startsWith("@") && Core.bundle != null ? Core.bundle.get(tooltip.substring(1), tooltip) : tooltip;
            btn.addListener(new Tooltip(t -> {
                t.name = "__tooltip__";
                t.background(Styles.black8).margin(4f).add(tipText, Styles.smallOutlineLabel);
            }));
        }
        return btn;
    }

    /** Animated 45°-chamfered icon+text button matching {@link WatcherRuleDialog#createChamferButton}. */
    private static Table createChamferLabeledButton(@Nullable Drawable icon, String text, Color accent, boolean checked, Runnable onClick){
        final boolean[] st = {false, false};
        final float[] hoverAnim = {0f};
        final float[] pressAnim = {0f};

        Table btn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Math.min(Scl.scl(5f), Math.min(width, height) * 0.28f);
                float h = hoverAnim[0];
                float p = pressAnim[0];
                Draw.color(0.04f, 0.04f, 0.04f, (0.80f + 0.14f * h) * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                if(checked){
                    Draw.color(accent, (0.18f + 0.08f * h) * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }else if(h > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.08f * h * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }
                if(p > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.18f * p * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }
                Color border = checked ? accent : Color.white;
                float bAlpha = checked ? Mathf.lerp(0.85f, 1.0f, h) : Mathf.lerp(0.40f, 0.95f, h);
                Draw.color(border, bAlpha * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        btn.name = "chamfer-btn";
        btn.userObject = st;
        btn.touchable = Touchable.enabled;
        btn.center().margin(3f, 10f, 3f, 10f);

        if(icon != null){
            btn.add(createScaledIcon(icon, 13f, checked ? accent : Color.lightGray)).size(14f).padRight(5f);
        }
        Label lbl = btn.add(text, Styles.smallOutlineLabel).color(checked ? Color.white : Color.lightGray).get();
        lbl.setWrap(false);
        lbl.touchable = Touchable.disabled;

        attachChamferInteraction(btn, st, hoverAnim, pressAnim, onClick);
        return btn;
    }

    /** Animated 45°-chamfered icon button matching {@link SnapshotsDialog} & {@link WatcherRuleDialog}. */
    private static Table createChamferIconButton(Drawable icon, float iconDp, Color iconTint, Color accent, boolean checked, @Nullable String tooltip, Runnable onClick){
        final boolean[] st = {false, false};
        final float[] hoverAnim = {0f};
        final float[] pressAnim = {0f};

        Table btn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Math.min(Scl.scl(4.5f), Math.min(width, height) * 0.28f);
                float h = hoverAnim[0];
                float p = pressAnim[0];
                Draw.color(0.04f, 0.04f, 0.04f, (0.80f + 0.14f * h) * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                if(checked){
                    Draw.color(accent, (0.18f + 0.08f * h) * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }else if(h > 0.01f){
                    Draw.color(accent, 0.14f * h * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }
                if(p > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.18f * p * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }
                Color border = (checked || h > 0.05f) ? accent : Color.white;
                float bAlpha = checked ? Mathf.lerp(0.85f, 1.0f, h) : Mathf.lerp(0.36f, 0.90f, h);
                Draw.color(border, bAlpha * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        btn.name = "chamfer-btn";
        btn.userObject = st;
        btn.touchable = Touchable.enabled;
        btn.center();
        btn.add(createScaledIcon(icon, iconDp, iconTint)).size(iconDp + 4f);

        attachChamferInteraction(btn, st, hoverAnim, pressAnim, onClick);
        if(tooltip != null && !tooltip.isEmpty()){
            String tipText = tooltip.startsWith("@") && Core.bundle != null ? Core.bundle.get(tooltip.substring(1), tooltip) : tooltip;
            btn.addListener(new Tooltip(t -> {
                t.name = "__tooltip__";
                t.background(Styles.black8).margin(4f).add(tipText, Styles.smallOutlineLabel);
            }));
        }
        return btn;
    }

    /** Animated 45°-chamfered mode chip for Reflow / Fit / 100%. */
    private static Table createChamferModeButton(ModHudMerger.LayoutMode mode, boolean active, Runnable onClick){
        final boolean[] st = {false, false};
        final float[] hoverAnim = {0f};
        final float[] pressAnim = {0f};

        Table btn = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Math.min(Scl.scl(4.5f), Math.min(width, height) * 0.28f);
                float h = hoverAnim[0];
                float p = pressAnim[0];
                Draw.color(0.04f, 0.04f, 0.04f, (0.80f + 0.14f * h) * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                if(active){
                    Draw.color(Pal.accent, (0.20f + 0.08f * h) * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }else if(h > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.08f * h * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }
                if(p > 0.01f){
                    Draw.color(1f, 1f, 1f, 0.18f * p * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }
                Color border = active ? Pal.accent : Color.white;
                float bAlpha = active ? Mathf.lerp(0.88f, 1.0f, h) : Mathf.lerp(0.36f, 0.88f, h);
                Draw.color(border, bAlpha * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        btn.name = "chamfer-btn";
        btn.userObject = st;
        btn.touchable = Touchable.enabled;
        btn.center().margin(2f, 7f, 2f, 7f);
        btn.add(createLayoutModeGlyph(mode, active ? Pal.accent : Color.lightGray)).size(12f).padRight(4f);
        Label lbl = btn.add(mode.shortLabel(), Styles.smallOutlineLabel).color(active ? Color.white : Color.lightGray).get();
        lbl.setWrap(false);
        lbl.touchable = Touchable.disabled;

        attachChamferInteraction(btn, st, hoverAnim, pressAnim, onClick);
        return btn;
    }

    private static void attachChamferInteraction(Table btn, boolean[] st, float[] hoverAnim, float[] pressAnim, Runnable onClick){
        btn.update(() -> {
            if(!st[0] || !Core.input.isTouched()){
                st[1] = false;
            }
            hoverAnim[0] = Mathf.lerpDelta(hoverAnim[0], st[0] ? 1f : 0f, 0.30f);
            pressAnim[0] = Mathf.lerpDelta(pressAnim[0], st[1] ? 1f : 0f, 0.45f);
        });
        btn.addListener(new InputListener(){
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Element fromActor){
                if(pointer == -1) st[0] = true;
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Element toActor){
                if(pointer == -1){
                    st[0] = false;
                    st[1] = false;
                }
            }

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(pointer == 0 && button == KeyCode.mouseLeft){
                    st[1] = true;
                    return true;
                }
                return false;
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(pointer == 0){
                    boolean wasPressed = st[1];
                    st[1] = false;
                    if(wasPressed && x >= 0f && y >= 0f && x <= btn.getWidth() && y <= btn.getHeight()){
                        if(Sounds.uiButton != null) Sounds.uiButton.play();
                        if(onClick != null) onClick.run();
                    }
                }
            }
        });
    }

    private static void strokeBottomRightChamferedRect(float x, float y, float w, float h, float cut, float stroke, Color col, float alpha){
        float half = stroke * 0.5f;
        float x0 = x + half, y0 = y + half, x1 = x + w - half, y1 = y + h - half;
        float c = Math.min(Math.max(0f, cut), Math.min(x1 - x0, y1 - y0));
        Draw.color(col, col.a * alpha);
        Lines.stroke(stroke);
        Lines.beginLine();
        Lines.linePoint(x0, y0);
        Lines.linePoint(x1 - c, y0);
        Lines.linePoint(x1, y0 + c);
        Lines.linePoint(x1, y1);
        Lines.linePoint(x0, y1);
        Lines.endLine(true);
    }

    private static void strokeBottomRightChamferedCorner(float x, float y, float w, float h, float cut, float stroke, Color col, float alpha){
        float half = stroke * 0.5f;
        float x0 = x, y0 = y + half, x1 = x + w - half, y1 = y + h;
        float c = Math.min(Math.max(0f, cut), Math.min(x1 - x0, y1 - y0));
        Draw.color(col, col.a * alpha);
        Lines.stroke(stroke);
        Lines.beginLine();
        Lines.linePoint(x0, y0);
        Lines.linePoint(x1 - c, y0);
        Lines.linePoint(x1, y0 + c);
        Lines.linePoint(x1, y1);
        Lines.endLine(false);
    }

    /** Crisp custom-drawn mini layout glyph (Reflow 2x2 wrap / Fit arrows / 100% pan). */
    private static Element createLayoutModeGlyph(ModHudMerger.LayoutMode mode, Color col){
        Element el = new Element(){
            @Override
            public void draw(){
                Draw.color(col, 0.92f * parentAlpha);
                float pad = Scl.scl(1f);
                float bx = x + pad, by = y + pad;
                float bw = Math.max(4f, width - pad * 2f), bh = Math.max(4f, height - pad * 2f);
                if(mode == ModHudMerger.LayoutMode.reflow){
                    float gap = Math.max(1.5f, bw * 0.16f);
                    float cw = (bw - gap) * 0.5f, ch = (bh - gap) * 0.5f;
                    Fill.crect(bx, by + ch + gap, cw, ch);
                    Fill.crect(bx + cw + gap, by + ch + gap, cw, ch);
                    Fill.crect(bx, by, cw, ch);
                    Fill.crect(bx + cw + gap, by, cw, ch);
                }else if(mode == ModHudMerger.LayoutMode.fitScale){
                    Lines.stroke(Scl.scl(1.2f));
                    Lines.rect(bx, by + bh * 0.1f, bw, bh * 0.8f);
                    float cy = by + bh * 0.5f;
                    Lines.line(bx + bw * 0.22f, cy, bx + bw * 0.78f, cy);
                    Fill.crect(bx + bw * 0.20f, cy - Scl.scl(1.6f), Scl.scl(1.6f), Scl.scl(3.2f));
                    Fill.crect(bx + bw * 0.80f - Scl.scl(1.6f), cy - Scl.scl(1.6f), Scl.scl(1.6f), Scl.scl(3.2f));
                }else{
                    Lines.stroke(Scl.scl(1.2f));
                    Lines.rect(bx, by + bh * 0.1f, bw * 0.65f, bh * 0.8f);
                    float cy = by + bh * 0.5f;
                    Lines.line(bx + bw * 0.55f, cy, bx + bw, cy);
                    Lines.line(bx + bw * 0.78f, cy + bh * 0.2f, bx + bw, cy);
                    Lines.line(bx + bw * 0.78f, cy - bh * 0.2f, bx + bw, cy);
                }
                Draw.reset();
            }
        };
        el.touchable = Touchable.disabled;
        return el;
    }

    /** Draws any Drawable (both Icon.* FontGlyphs and TextureRegionDrawables/Collages) at exact target dp size. */
    private static Element createScaledIcon(Drawable icon, float sizeDp, Color tint){
        Element el = new Element(){
            @Override
            public void draw(){
                if(icon == null) return;
                float drawSize = Scl.scl(sizeDp);
                float cx = x + width * 0.5f;
                float cy = y + height * 0.5f;
                Draw.color(tint, tint.a * parentAlpha);
                if(icon instanceof TextureRegionDrawable trd && trd.getRegion() != null){
                    TextureRegion reg = trd.getRegion();
                    float rw = Math.max(1f, reg.width);
                    float rh = Math.max(1f, reg.height);
                    float aspect = rw / rh;
                    float dw = aspect >= 1f ? drawSize : drawSize * aspect;
                    float dh = aspect >= 1f ? drawSize / aspect : drawSize;
                    Draw.rect(reg, cx, cy, dw, dh);
                }else{
                    icon.draw(cx - drawSize * 0.5f, cy - drawSize * 0.5f, drawSize, drawSize);
                }
                Draw.reset();
            }
        };
        el.touchable = Touchable.disabled;
        return el;
    }

    /** Crisp 6-dot vertical drag grip icon. */
    private static Element createDragGrip(){
        Element grip = new Element(){
            @Override
            public void draw(){
                Draw.color(Color.lightGray, 0.55f * parentAlpha);
                float dot = Scl.scl(2.2f);
                float dx = Scl.scl(4.2f);
                float dy = Scl.scl(4.8f);
                float cx = x + width * 0.5f;
                float cy = y + height * 0.5f;
                for(int r = -1; r <= 1; r++){
                    Fill.rect(cx - dx * 0.5f, cy + r * dy, dot, dot);
                    Fill.rect(cx + dx * 0.5f, cy + r * dy, dot, dot);
                }
                Draw.reset();
            }
        };
        grip.touchable = Touchable.disabled;
        return grip;
    }

    private static boolean isInsideButton(@Nullable Element target, Element stopAt){
        Element cur = target;
        while(cur != null && cur != stopAt){
            if(cur instanceof Button || cur.userObject instanceof boolean[] || "chamfer-btn".equals(cur.name)){
                return true;
            }
            cur = cur.parent;
        }
        return false;
    }

    // ---- Smooth drag-to-reorder engine (shared by Sidebar Tools & Pinned Schematic Tags) ----

    private static final class DragGroup<T>{
        final Seq<DragRow<T>> rows = new Seq<>();
        final Cons2<T, Integer> onReorder;

        DragGroup(Cons2<T, Integer> onReorder){
            this.onReorder = onReorder;
        }

        void add(DragRow<T> row){
            rows.add(row);
        }

        int indexOf(DragRow<?> row){
            for(int i = 0; i < rows.size; i++){
                if(rows.get(i) == row) return i;
            }
            return -1;
        }

        int computeDropIndex(DragRow<?> dragged, float dragCenterStageY){
            int slot = 0;
            for(int i = 0; i < rows.size; i++){
                DragRow<T> r = rows.get(i);
                if(r == dragged) continue;
                float midY = r.localToStageCoordinates(Tmp.v1.set(0f, r.getHeight() * 0.5f)).y;
                if(dragCenterStageY > midY){
                    return slot;
                }
                slot++;
            }
            return slot;
        }

        @SuppressWarnings("unchecked")
        void commit(DragRow<?> dragged, int dropSlot){
            int oldIdx = indexOf(dragged);
            if(oldIdx < 0) return;
            int clamped = Mathf.clamp(dropSlot, 0, rows.size - 1);
            if(clamped == oldIdx) return;
            onReorder.get((T)dragged.item, clamped);
        }
    }

    private final class DragController{
        final Seq<DragGroup<?>> groups = new Seq<>();
        @Nullable DragGroup<?> activeGroup;
        @Nullable DragRow<?> activeRow;
        boolean pressed = false;
        boolean dragging = false;
        float pressStageX, pressStageY;
        float dragStageX, dragStageY;
        float grabOffsetX, grabOffsetY;

        <T> DragGroup<T> createGroup(Cons2<T, Integer> onReorder){
            DragGroup<T> g = new DragGroup<>(onReorder);
            groups.add(g);
            return g;
        }

        void clearGroups(){
            cancel();
            groups.clear();
        }

        void cancel(){
            pressed = false;
            dragging = false;
            activeGroup = null;
            activeRow = null;
        }

        boolean beginPress(DragGroup<?> group, DragRow<?> row){
            pressed = true;
            dragging = false;
            activeGroup = group;
            activeRow = row;
            pressStageX = dragStageX = Core.input.mouseX();
            pressStageY = dragStageY = Core.input.mouseY();
            Vec2 rowOrigin = row.localToStageCoordinates(Tmp.v1.set(0f, 0f));
            grabOffsetX = pressStageX - rowOrigin.x;
            grabOffsetY = pressStageY - rowOrigin.y;
            return true;
        }

        void updateDrag(DragRow<?> row){
            if(!pressed || activeRow != row || activeGroup == null || activeGroup.rows.size <= 1) return;
            dragStageX = Core.input.mouseX();
            dragStageY = Core.input.mouseY();
            if(!dragging && Mathf.dst(dragStageX, dragStageY, pressStageX, pressStageY) >= Scl.scl(DRAG_START_PX)){
                dragging = true;
                if(scrollPane != null){
                    scrollPane.cancel();
                }
            }
        }

        void endPress(DragRow<?> row){
            if(!pressed || activeRow != row) return;
            boolean wasDragging = dragging;
            DragGroup<?> group = activeGroup;
            float releaseCenterY = Core.input.mouseY() - grabOffsetY + row.getHeight() * 0.5f;
            cancel();
            if(wasDragging && group != null){
                int dropSlot = group.computeDropIndex(row, releaseCenterY);
                group.commit(row, dropSlot);
            }else if(row.onTap != null){
                if(Sounds.uiButton != null) Sounds.uiButton.play();
                row.onTap.run();
            }
        }

        void update(){
            if(pressed && !Core.input.isTouched()){
                if(activeRow != null){
                    endPress(activeRow);
                }else{
                    cancel();
                }
            }

            for(int g = 0; g < groups.size; g++){
                DragGroup<?> group = groups.get(g);
                int oldIdx = (dragging && activeGroup == group && activeRow != null) ? group.indexOf(activeRow) : -1;
                if(oldIdx >= 0 && activeRow != null){
                    float dragH = activeRow.getHeight() + Scl.scl(ROW_GAP);
                    float dragCenterY = dragStageY - grabOffsetY + activeRow.getHeight() * 0.5f;
                    int dropSlot = group.computeDropIndex(activeRow, dragCenterY);

                    float slotTarget = (oldIdx - dropSlot) * dragH;
                    activeRow.placeholderOffsetY = Mathf.lerpDelta(activeRow.placeholderOffsetY, slotTarget, 0.35f);
                    if(Math.abs(activeRow.placeholderOffsetY - slotTarget) < 0.25f) activeRow.placeholderOffsetY = slotTarget;

                    for(int i = 0; i < group.rows.size; i++){
                        DragRow<?> r = group.rows.get(i);
                        float target = 0f;
                        if(i != oldIdx){
                            if(dropSlot < oldIdx && i >= dropSlot && i < oldIdx){
                                target = -dragH;
                            }else if(dropSlot > oldIdx && i > oldIdx && i <= dropSlot){
                                target = dragH;
                            }
                        }
                        r.visualOffsetY = Mathf.lerpDelta(r.visualOffsetY, target, 0.30f);
                        if(Math.abs(r.visualOffsetY - target) < 0.25f) r.visualOffsetY = target;
                    }
                }else{
                    for(int i = 0; i < group.rows.size; i++){
                        DragRow<?> r = group.rows.get(i);
                        r.placeholderOffsetY = 0f;
                        if(Math.abs(r.visualOffsetY) > 0.05f){
                            r.visualOffsetY = Mathf.lerpDelta(r.visualOffsetY, 0f, 0.30f);
                            if(Math.abs(r.visualOffsetY) < 0.25f) r.visualOffsetY = 0f;
                        }
                    }
                }
            }
        }

        void drawFloating(Element dialogRoot, float parentAlpha){
            if(!dragging || activeRow == null) return;
            Vec2 rowOrigin = activeRow.localToStageCoordinates(Tmp.v1.set(0f, 0f));
            float stageX = rowOrigin.x;
            float stageY = dragStageY - grabOffsetY;
            if(scrollPane != null){
                Vec2 spOrigin = scrollPane.localToStageCoordinates(Tmp.v2.set(0f, 0f));
                float minY = spOrigin.y;
                float maxY = spOrigin.y + Math.max(0f, scrollPane.getHeight() - activeRow.getHeight());
                stageY = Mathf.clamp(stageY, minY, maxY);
            }

            Vec2 local = dialogRoot.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY));
            activeRow.drawFloatingAt(local.x, local.y, 0.96f * parentAlpha);
        }
    }

    private static final class DragRow<T> extends Table{
        final DragController controller;
        final DragGroup<T> group;
        final T item;
        final Color stripeCol;
        final boolean selected;
        final boolean active;
        final @Nullable Runnable onTap;
        float visualOffsetY = 0f;
        float placeholderOffsetY = 0f;
        private boolean drawingFloating = false;

        DragRow(DragController controller, DragGroup<T> group, T item, Color stripeCol, boolean selected, boolean active, @Nullable Runnable onTap){
            this.controller = controller;
            this.group = group;
            this.item = item;
            this.stripeCol = stripeCol;
            this.selected = selected;
            this.active = active;
            this.onTap = onTap;
            touchable = Touchable.enabled;

            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button != KeyCode.mouseLeft || pointer != 0) return false;
                    if(isInsideButton(event.targetActor, DragRow.this)) return false;
                    return controller.beginPress(group, DragRow.this);
                }

                @Override
                public void touchDragged(InputEvent event, float x, float y, int pointer){
                    if(pointer != 0) return;
                    controller.updateDrag(DragRow.this);
                }

                @Override
                public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(pointer != 0) return;
                    controller.endPress(DragRow.this);
                }
            });
        }

        @Override
        protected void drawBackground(float x, float y){
            float cut = Scl.scl(5f);
            boolean hov = !drawingFloating && hasMouse();
            if(drawingFloating){
                Draw.color(0.07f, 0.07f, 0.07f, 0.96f * parentAlpha);
                SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                Draw.color(stripeCol, 0.95f * parentAlpha);
                Fill.crect(x, y + cut * 0.5f, Scl.scl(3f), Math.max(0f, height - cut));
                Draw.color(Pal.accent, 0.92f * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.6f));
                Draw.reset();
                return;
            }
            Draw.color(hov ? ROW_HOVER_BG : ROW_BG, (hov ? 0.92f : (active ? 0.82f : 0.48f)) * parentAlpha);
            SidebarTheme.fillOctagonRect(x, y, width, height, cut);
            Draw.color(stripeCol, (active ? 0.92f : 0.35f) * parentAlpha);
            Fill.crect(x, y + cut * 0.5f, Scl.scl(3f), Math.max(0f, height - cut));
            Draw.color(selected ? Pal.accent : (hov ? Tmp.c2.set(stripeCol).lerp(Color.white, 0.35f) : stripeCol),
                (selected ? 0.88f : (active ? 0.45f : 0.20f)) * parentAlpha);
            SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.4f));
            Draw.reset();
        }

        @Override
        public void draw(){
            if(controller.dragging && controller.activeRow == this && !drawingFloating){
                float py = y + placeholderOffsetY;
                float cut = Scl.scl(5f);
                Draw.color(Pal.accent, 0.14f * parentAlpha);
                SidebarTheme.fillOctagonRect(x, py, width, height, cut);
                Draw.color(Pal.accent, 0.55f * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, py, width, height, cut, Scl.scl(1.4f));
                Draw.reset();
                return;
            }
            if(Math.abs(visualOffsetY) > 0.05f && !drawingFloating){
                float oldY = y;
                y += visualOffsetY;
                try{
                    super.draw();
                }finally{
                    y = oldY;
                }
            }else{
                super.draw();
            }
        }

        void drawFloatingAt(float localX, float localY, float alpha){
            float oldX = x, oldY = y, oldA = color.a;
            Rect oldCull = getCullingArea();
            drawingFloating = true;
            x = localX;
            y = localY;
            color.a = alpha;
            setCullingArea(null);
            try{
                super.draw();
            }finally{
                x = oldX;
                y = oldY;
                color.a = oldA;
                setCullingArea(oldCull);
                drawingFloating = false;
            }
        }
    }
}
