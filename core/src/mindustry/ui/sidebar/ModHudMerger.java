package mindustry.ui.sidebar;

import arc.*;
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
import mindustry.mod.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;
import mindustry.ui.fragments.*;

import static mindustry.Vars.*;

/**
 * Manual-pick Mod HUD Merger built on top of the MindustryS {@link SidebarTools} API.
 * <ul>
 *   <li>Recursively snapshots built-in vanilla &amp; MindustryS elements across {@code Core.scene.root} and
 *       {@code ui.hudGroup} before mods load, while traversing common vanilla anchor containers
 *       ({@code overlaymarker}, {@code waves}, {@code minimap/position}, {@code coreinfo}, etc.) so mods
 *       attaching inside vanilla HUD tables, via {@code hudGroup.fill(...)}, via full-screen {@code WidgetGroup}
 *       layers, or directly onto {@code Core.scene.root} are all discovered reliably.</li>
 *   <li>Handles both single-child and multi-child {@code fillParent} mod tables as well as panels that
 *       temporarily hide themselves while a dialog ({@code Core.scene.hasDialog()}) is open.</li>
 *   <li>Never auto-docks anything unless the player explicitly picks it (via the Manage Sidebar list
 *       or the interactive on-screen picker), and remembers picked panels across restarts &amp; map reloads.</li>
 *   <li>Registers each docked mod panel as its own rail {@link SidebarTool} with 1-click Undock,
 *       dual-axis scroll overflow protection, per-tool crash isolation, and background ticking while collapsed.</li>
 * </ul>
 */
public final class ModHudMerger{
    public static final String TOOL_ID_PREFIX = "modhud.";
    public static final String GROUP_SHARED_TOOLS = "shared:modtools";
    public static final float MIN_FIT_SCALE = 0.65f;
    public static final float COMPACT_HEIGHT_FRACTION = 0.35f;
    public static final float COMPACT_MAX_DP = 230f;
    private static final String KEY_SAVED_KEYS = "qol.sidebartools.mergedhuds";
    private static final String KEY_LAYOUT_MODES = "qol.sidebartools.mergedhuds.modes";
    private static final String KEY_SAVED_GROUPS = "qol.sidebartools.mergedhuds.groups";
    private static final String KEY_COLLAPSED_CARDS = "qol.sidebartools.mergedhuds.collapsed";

    /** Layout adaptation mode for a docked mod HUD panel inside the narrow vertical sidebar drawer. */
    public enum LayoutMode{
        /** In-place non-destructive table reflow + gentle fit-to-width scale fallback for indivisible wide widgets. */
        reflow,
        /** Keep original mod table layout and scale proportionally to fit drawer width (down to {@link #MIN_FIT_SCALE}). */
        fitScale,
        /** Keep original mod table layout at 100% native scale with dual-axis scrollbars. */
        nativeSize;

        public LayoutMode next(){
            return switch(this){
                case reflow -> fitScale;
                case fitScale -> nativeSize;
                case nativeSize -> reflow;
            };
        }

        public String shortLabel(){
            return switch(this){
                case reflow -> Core.bundle != null ? Core.bundle.get("sidebar.modhud.mode.reflow", "Reflow") : "Reflow";
                case fitScale -> Core.bundle != null ? Core.bundle.get("sidebar.modhud.mode.fit", "Fit") : "Fit";
                case nativeSize -> Core.bundle != null ? Core.bundle.get("sidebar.modhud.mode.native", "100%") : "100%";
            };
        }

        public String tooltipText(){
            return switch(this){
                case reflow -> Core.bundle != null
                    ? Core.bundle.get("sidebar.modhud.mode.reflow.tip", "Layout: Auto Reflow — wraps wide rows to fit drawer width")
                    : "Layout: Auto Reflow — wraps wide rows to fit drawer width";
                case fitScale -> Core.bundle != null
                    ? Core.bundle.get("sidebar.modhud.mode.fit.tip", "Layout: Fit Scale — scales original layout proportionally to fit width")
                    : "Layout: Fit Scale — scales original layout proportionally to fit width";
                case nativeSize -> Core.bundle != null
                    ? Core.bundle.get("sidebar.modhud.mode.native.tip", "Layout: 100% Native — keeps original scale with dual-axis scrolling")
                    : "Layout: 100% Native — keeps original scale with dual-axis scrolling";
            };
        }
    }

    private static final ObjectSet<Element> builtInElements = new ObjectSet<>();
    private static final ObjectSet<Element> opaqueBuiltInSubtrees = new ObjectSet<>();
    private static final ObjectSet<String> savedDockedKeys = new ObjectSet<>();
    private static final ObjectMap<String, LayoutMode> savedLayoutModes = new ObjectMap<>();
    private static final ObjectMap<String, String> savedGroupByKey = new ObjectMap<>();
    private static final ObjectSet<String> collapsedCardKeys = new ObjectSet<>();
    private static final ObjectMap<String, DockedEntry> dockedByKey = new ObjectMap<>();
    private static final ObjectMap<String, DockedTabGroup> tabGroups = new ObjectMap<>();
    private static final ObjectMap<Mods.LoadedMod, TextureRegionDrawable> modIconCache = new ObjectMap<>();
    private static final Seq<DetectedPanel> lastDetected = new Seq<>();
    private static final Seq<Runnable> listeners = new Seq<>();
    private static boolean prefsLoaded = false;

    private static @Nullable PickerOverlay activePicker;
    private static float autoResyncTimer = 0f;

    /** A detected third-party mod HUD panel (either floating on the HUD or currently docked). */
    public static final class DetectedPanel{
        public final String key;
        public final String title;
        public final Element rootChild;
        public final Element target;
        public final boolean docked;
        public final @Nullable Mods.LoadedMod owningMod;
        public final @Nullable Drawable modIcon;

        public DetectedPanel(String key, String title, Element rootChild, Element target, boolean docked,
                             @Nullable Mods.LoadedMod owningMod, @Nullable Drawable modIcon){
            this.key = key;
            this.title = title;
            this.rootChild = rootChild;
            this.target = target;
            this.docked = docked;
            this.owningMod = owningMod;
            this.modIcon = modIcon;
        }

        public boolean hasModIcon(){
            return modIcon != null;
        }

        public Drawable resolveIcon(){
            return modIcon != null ? modIcon : Icon.book;
        }
    }

    /** Public read-only summary of a single docked mod HUD panel for the visual Manage Sidebar page. */
    public static final class PanelSummary{
        public final String key;
        public final String groupId;
        public final String title;
        public final String modName;
        public final @Nullable Drawable modIcon;
        public final boolean compact;
        public final LayoutMode layoutMode;
        public final float appliedScale;
        public final float prefWidth;
        public final float prefHeight;
        public final boolean collapsed;

        PanelSummary(String key, String groupId, String title, String modName, @Nullable Drawable modIcon,
                     boolean compact, LayoutMode layoutMode, float appliedScale,
                     float prefWidth, float prefHeight, boolean collapsed){
            this.key = key;
            this.groupId = groupId;
            this.title = title;
            this.modName = modName;
            this.modIcon = modIcon;
            this.compact = compact;
            this.layoutMode = layoutMode;
            this.appliedScale = appliedScale;
            this.prefWidth = prefWidth;
            this.prefHeight = prefHeight;
            this.collapsed = collapsed;
        }
    }

    /** Public read-only summary of a docked mod sidebar tab group for the visual Manage Sidebar page. */
    public static final class TabGroupSummary{
        public final String groupId;
        public final String toolId;
        public final String title;
        public final Drawable icon;
        public final boolean hasCustomIcon;
        public final Seq<PanelSummary> panels;

        TabGroupSummary(String groupId, String toolId, String title, Drawable icon, boolean hasCustomIcon, Seq<PanelSummary> panels){
            this.groupId = groupId;
            this.toolId = toolId;
            this.title = title;
            this.icon = icon;
            this.hasCustomIcon = hasCustomIcon;
            this.panels = panels;
        }
    }

    /** Saved restoration metadata so Undock returns a mod panel to its exact original HUD parent &amp; cell. */
    public static final class DockedEntry{
        public final String key;
        public String groupId;
        public String toolId;
        public final String title;
        public final Element rootChild;
        public final Element target;
        public final boolean compact;
        public final @Nullable Mods.LoadedMod owningMod;
        public final @Nullable Drawable modIcon;
        public final @Nullable Group originalParent;
        public final @Nullable Table originalTable;
        public final @Nullable Cell<?> originalCell;
        public final @Nullable Element cellPlaceholder;
        public final int originalZIndex;
        public final boolean wasFillParent;
        public final float origX, origY, origW, origH;
        public final boolean savedTableLayout;
        public final int origAlign;
        public final float origMarginTop, origMarginBottom, origMarginLeft, origMarginRight;
        @Nullable DockedHostGroup host;
        boolean mounted;

        DockedEntry(String key, String groupId, String toolId, String title, Element rootChild, Element target,
                    boolean compact,
                    @Nullable Mods.LoadedMod owningMod, @Nullable Drawable modIcon,
                    @Nullable Group originalParent, @Nullable Table originalTable,
                    @Nullable Cell<?> originalCell, @Nullable Element cellPlaceholder,
                    int originalZIndex, boolean wasFillParent,
                    float origX, float origY, float origW, float origH,
                    boolean savedTableLayout, int origAlign,
                    float origMarginTop, float origMarginBottom, float origMarginLeft, float origMarginRight){
            this.key = key;
            this.groupId = groupId;
            this.toolId = toolId;
            this.title = title;
            this.rootChild = rootChild;
            this.target = target;
            this.compact = compact;
            this.owningMod = owningMod;
            this.modIcon = modIcon;
            this.originalParent = originalParent;
            this.originalTable = originalTable;
            this.originalCell = originalCell;
            this.cellPlaceholder = cellPlaceholder;
            this.originalZIndex = originalZIndex;
            this.wasFillParent = wasFillParent;
            this.origX = origX;
            this.origY = origY;
            this.origW = origW;
            this.origH = origH;
            this.savedTableLayout = savedTableLayout;
            this.origAlign = origAlign;
            this.origMarginTop = origMarginTop;
            this.origMarginBottom = origMarginBottom;
            this.origMarginLeft = origMarginLeft;
            this.origMarginRight = origMarginRight;
        }

        DockedHostGroup ensureHost(@Nullable ScrollPane pane){
            if(host == null){
                host = new DockedHostGroup(this);
            }else if(target != null && target.parent != host){
                host.reattachTarget();
            }
            if(pane != null){
                host.attachScrollPane(pane);
            }
            mounted = true;
            return host;
        }
    }

    /** A sidebar rail tab that hosts either 1 solo docked mod panel or N stacked collapsible mod cards. */
    private static final class DockedTabGroup{
        final String groupId;
        final String toolId;
        final Seq<DockedEntry> entries = new Seq<>();
        @Nullable Table contentRoot;
        @Nullable ScrollPane scrollPane;
        @Nullable Table headerActionsBar;

        DockedTabGroup(String groupId){
            this.groupId = groupId;
            this.toolId = TOOL_ID_PREFIX + groupId;
        }

        @Nullable Mods.LoadedMod singleOwningMod(){
            Mods.LoadedMod mod = null;
            for(int i = 0; i < entries.size; i++){
                Mods.LoadedMod m = entries.get(i).owningMod;
                if(m == null) return null;
                if(mod == null) mod = m;
                else if(mod != m) return null;
            }
            return mod;
        }

        String resolveTitle(){
            if(entries.size == 1) return entries.first().title;
            Mods.LoadedMod same = singleOwningMod();
            if(same != null){
                String d = same.meta != null && same.meta.displayName != null && !same.meta.displayName.isEmpty()
                    ? Strings.stripColors(same.meta.displayName) : same.name;
                return d;
            }
            return Core.bundle != null ? Core.bundle.get("sidebar.modhud.group.tools", "Mod Tools") : "Mod Tools";
        }

        String resolveSource(){
            Mods.LoadedMod same = singleOwningMod();
            if(same != null){
                return same.meta != null && same.meta.displayName != null && !same.meta.displayName.isEmpty()
                    ? Strings.stripColors(same.meta.displayName) : same.name;
            }
            return Core.bundle != null ? Core.bundle.get("sidebar.modhud.source", "Mod HUD") : "Mod HUD";
        }

        Drawable resolveIcon(){
            Seq<TextureRegion> distinctRegions = new Seq<>();
            ObjectSet<Mods.LoadedMod> seenMods = new ObjectSet<>();
            Drawable singleCustom = null;
            for(int i = 0; i < entries.size; i++){
                DockedEntry e = entries.get(i);
                if(e.modIcon == null) continue;
                if(e.owningMod != null && !seenMods.add(e.owningMod)) continue;
                if(singleCustom == null) singleCustom = e.modIcon;
                if(e.modIcon instanceof TextureRegionDrawable trd && trd.getRegion() != null && trd.getRegion().texture != null){
                    distinctRegions.add(trd.getRegion());
                }
            }
            if(distinctRegions.size >= 2){
                return new CollageIconDrawable(distinctRegions);
            }
            return singleCustom != null ? singleCustom : Icon.book;
        }

        boolean hasCustomIcon(){
            for(int i = 0; i < entries.size; i++){
                if(entries.get(i).modIcon != null) return true;
            }
            return false;
        }

        void rebuildHeaderActions(){
            // Live in-game mod tabs keep the top chamfered nameplate 100% clean;
            // all layout mode, split/merge, and undock controls live in Manage Sidebar.
            if(headerActionsBar != null){
                headerActionsBar.clearChildren();
            }
        }

        void rebuildContent(){
            if(contentRoot == null) return;
            contentRoot.clearChildren();
            if(entries.isEmpty()) return;

            if(entries.size == 1){
                DockedEntry solo = entries.first();
                DockedHostGroup host = solo.ensureHost(scrollPane);
                boolean hasOwnBg = solo.target instanceof Table t && t.getBackground() != null;
                Table glass = createGlassCard(hasOwnBg);
                glass.add(host).top().center().pad(hasOwnBg ? 2f : 5f);
                contentRoot.add(glass).growX().top().left();
            }else{
                boolean mixedMods = singleOwningMod() == null;
                for(int i = 0; i < entries.size; i++){
                    final DockedEntry entry = entries.get(i);
                    final boolean collapsed = isCardCollapsed(entry.key);
                    Table card = createGlassCard(false);

                    if(Styles.smallOutlineLabel != null){
                        Table cardHdr = createGlassCardHeader(entry, collapsed, mixedMods, () -> {
                            toggleCardCollapsed(entry.key);
                            rebuildContent();
                        });
                        card.add(cardHdr).growX().top().left().row();
                    }
                    if(!collapsed){
                        DockedHostGroup host = entry.ensureHost(scrollPane);
                        card.add(host).top().center().pad(5f);
                    }else if(entry.host == null){
                        // Ensure host is created even if initially collapsed so background ticking & close detection stay active
                        entry.ensureHost(scrollPane);
                    }
                    contentRoot.add(card).growX().top().left().padBottom(6f).row();
                }
            }
            contentRoot.invalidateHierarchy();
            rebuildHeaderActions();
            syncScrollAxes(scrollPane, contentRoot);
        }
    }

    private static Table createGlassCard(boolean hairlineOnly){
        Table card = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                if(!hairlineOnly){
                    Draw.color(0.04f, 0.04f, 0.04f, 0.78f * parentAlpha);
                    SidebarTheme.fillOctagonRect(x, y, width, height, cut);
                }
                Draw.color(0.50f, 0.50f, 0.50f, (hairlineOnly ? 0.34f : 0.45f) * parentAlpha);
                SidebarTheme.strokeOctagonRect(x, y, width, height, cut, Scl.scl(1.3f));
                Draw.reset();
            }
        };
        card.top().left();
        return card;
    }

    private static Table createGlassCardHeader(DockedEntry entry, boolean collapsed, boolean showModBadge, Runnable onToggle){
        Table hdr = new Table(){
            @Override
            protected void drawBackground(float x, float y){
                float cut = Scl.scl(5f);
                float pad = Scl.scl(1.2f);
                if(hasMouse()){
                    Draw.color(0.16f, 0.16f, 0.16f, 0.75f * parentAlpha);
                    SidebarTheme.fillOctagonRect(x + pad, y + (collapsed ? pad : 0f), width - pad * 2f, height - (collapsed ? pad * 2f : pad), Math.max(2f, cut - pad));
                }else{
                    Draw.color(1f, 1f, 1f, 0.045f * parentAlpha);
                    SidebarTheme.fillOctagonRect(x + pad, y + (collapsed ? pad : 0f), width - pad * 2f, height - (collapsed ? pad * 2f : pad), Math.max(2f, cut - pad));
                }
                if(!collapsed){
                    Draw.color(0.60f, 0.60f, 0.60f, 0.24f * parentAlpha);
                    Fill.crect(x + Scl.scl(6f), y, Math.max(0f, width - Scl.scl(12f)), Scl.scl(1f));
                }
                Draw.reset();
            }
        };
        hdr.left().margin(5f, 8f, 5f, 8f);
        hdr.touchable = Touchable.enabled;

        Drawable arrowIcon = collapsed ? Icon.rightOpenSmall : Icon.downOpenSmall;
        if(arrowIcon != null){
            hdr.image(arrowIcon).scaling(Scaling.fit).size(11f).color(Pal.accent).padRight(5f);
        }
        if(showModBadge && entry.modIcon != null){
            hdr.image(entry.modIcon).scaling(Scaling.fit).size(15f).color(Color.white).padRight(5f);
        }
        hdr.add(entry.title, Styles.smallOutlineLabel).color(Color.white).ellipsis(true).growX().left();
        hdr.clicked(onToggle);
        String colTip = Core.bundle != null ? Core.bundle.get("sidebar.modhud.group.collapse.tip", "Click to collapse / expand panel") : "Click to collapse / expand panel";
        hdr.addListener(new Tooltip(t -> {
            t.name = "__tooltip__";
            t.background(Styles.black8).margin(4f).add(colTip, Styles.smallOutlineLabel);
        }));
        return hdr;
    }

    private static void syncScrollAxes(@Nullable ScrollPane pane, @Nullable Table holder){
        if(pane == null || holder == null) return;
        float pw = pane.getWidth();
        float ph = pane.getHeight();
        if(pw <= 1f || ph <= 1f) return;
        float cw = holder.getPrefWidth();
        float ch = holder.getPrefHeight();
        boolean needX = cw > pw + Scl.scl(2f);
        boolean needY = ch > ph + Scl.scl(2f);
        if(pane.isScrollingDisabledX() == needX || pane.isScrollingDisabledY() == needY){
            pane.setScrollingDisabled(!needX, !needY);
            if(!needX) pane.setScrollXForce(0f);
            if(!needY) pane.setScrollYForce(0f);
            pane.invalidate();
        }
    }

    private ModHudMerger(){}

    /** Recursively snapshots all current elements inside the given root groups as built-in (vanilla + MindustryS). */
    public static void snapshotBuiltIns(@Nullable Group... roots){
        if(roots == null) return;
        for(int i = 0; i < roots.length; i++){
            snapshotRecursive(roots[i]);
        }
    }

    private static void snapshotRecursive(@Nullable Element element){
        if(element == null) return;
        builtInElements.add(element);
        if(element instanceof Group g){
            SnapshotSeq<Element> kids = g.getChildren();
            for(int i = 0; i < kids.size; i++){
                snapshotRecursive(kids.get(i));
            }
        }
    }

    /** Explicitly marks a single element as built-in so it is never treated as a mod HUD. */
    public static void markBuiltIn(@Nullable Element element){
        if(element != null){
            builtInElements.add(element);
        }
    }

    /** Marks an element and its entire subtree (including future dynamic children) as an opaque built-in subtree. */
    public static void markBuiltInTree(@Nullable Element element){
        if(element == null) return;
        opaqueBuiltInSubtrees.add(element);
        snapshotRecursive(element);
    }

    private static boolean isFromModClassLoader(@Nullable Class<?> cls){
        if(cls == null) return false;
        ClassLoader cl = cls.getClassLoader();
        ClassLoader modMain = mods != null ? mods.mainLoader() : null;
        while(cl != null){
            if(cl == modMain || cl instanceof mindustry.mod.ModClassLoader) return true;
            if(matchClassLoaderToMod(cl) != null) return true;
            cl = cl.getParent();
        }
        return false;
    }

    public static boolean isBuiltIn(@Nullable Element element){
        if(element == null) return true;
        if(builtInElements.contains(element) || opaqueBuiltInSubtrees.contains(element)) return true;
        if(element instanceof Dialog || element instanceof PickerOverlay) return true;
        if(!isFromModClassLoader(element.getClass())){
            String cls = element.getClass().getName();
            if(cls.startsWith("mindustry.ui.fragments.") || cls.startsWith("mindustry.input.")){
                return true;
            }
        }
        String name = element.name;
        if(name != null){
            switch(name){
                case "overlaymarker":
                case "minimap/position":
                case "minimap":
                case "fps/ping":
                case "position":
                case "waves/editor":
                case "waves":
                case "editor":
                case "teams":
                case "coreinfo":
                case "placement":
                case "paused":
                case "pause-disabled":
                case "waiting":
                case "nearpoint":
                case "saving":
                case "boss":
                case "statustable":
                case "status":
                case "skip":
                case "infotable":
                case "inputTable":
                case "mobile buttons":
                case "__tooltip__":
                case "__toast__":
                    return true;
                default:
                    break;
            }
        }
        return false;
    }

    private static boolean isOpaqueBuiltIn(@Nullable Element element){
        if(element == null) return true;
        if(opaqueBuiltInSubtrees.contains(element)) return true;
        if(element instanceof Dialog || element instanceof PickerOverlay) return true;
        if(ui != null && ui.hudfrag != null && ui.hudfrag.blockfrag != null && ui.hudfrag.blockfrag.isPlacementRoot(element)){
            return true;
        }
        String name = element.name;
        if(name != null){
            switch(name){
                case "placement":
                case "__input_uigroup__":
                case "__input_group__":
                case "__sidebar_overlay__":
                case "__tooltip__":
                case "__toast__":
                    return true;
                default:
                    break;
            }
        }
        if(!isFromModClassLoader(element.getClass())){
            String cls = element.getClass().getName();
            if(cls.startsWith("mindustry.ui.fragments.") || cls.startsWith("mindustry.input.") || cls.startsWith("mindustry.ui.CoreItemsDisplay")){
                return true;
            }
        }
        return false;
    }

    /**
     * Built-in vanilla layout anchor containers that third-party mods commonly inject HUD panels into
     * (e.g. {@code ui.hudGroup.find("overlaymarker")}, {@code "waves"}, {@code "minimap/position"}).
     * We traverse into these containers while keeping all dynamic vanilla leaf subtrees opaque.
     */
    private static boolean isTransparentBuiltInContainer(@Nullable Element element){
        if(!(element instanceof Group) || isOpaqueBuiltIn(element)) return false;
        String name = element.name;
        if(name == null) return false;
        switch(name){
            case "overlaymarker":
            case "waves/editor":
            case "waves":
            case "statustable":
            case "infotable":
            case "minimap/position":
            case "coreinfo":
            case "editor":
                return true;
            default:
                return false;
        }
    }

    private static boolean isTransientScenePopup(@Nullable Element element){
        if(element == null) return true;
        if(element instanceof Dialog || element instanceof PickerOverlay) return true;
        if(ui != null && ui.isBuiltInScenePopup(element)) return true;
        if(element.name != null && (element.name.equals("__tooltip__") || element.name.equals("__toast__"))){
            return true;
        }
        for(Class<?> c = element.getClass(); c != null && c != Table.class && c != WidgetGroup.class && c != Group.class && c != Element.class && c != Object.class; c = c.getSuperclass()){
            String n = c.getName();
            if(n.startsWith("arc.scene.ui.Tooltip") || n.contains("Tooltip") || n.contains("Popup")){
                return true;
            }
        }
        // Non-interactive overlays (e.g. cursor-following hover cards, fading toasts/announcements) on Core.scene.root
        if(element.touchable == Touchable.disabled){
            return true;
        }
        return false;
    }

    /**
     * Scans {@code hudGroup} (and {@code Core.scene.root} when available) for third-party mod HUD panels,
     * including panels temporarily hidden while a dialog is open.
     */
    public static Seq<DetectedPanel> detectPanels(@Nullable Group hudGroup){
        Group sceneRoot = Core.scene != null ? Core.scene.root : null;
        return detectPanels(hudGroup, sceneRoot, true);
    }

    /**
     * Scans {@code hudGroup} (and optional {@code sceneRoot}) for third-party mod HUD panels
     * (plus any currently docked panels) and returns them in stable order.
     *
     * @param includeHidden if true, retains mod panels currently marked {@code visible == false}
     *                      (e.g. mods using {@code .visible(() -> !Core.scene.hasDialog())} while Manage Sidebar is open).
     */
    public static Seq<DetectedPanel> detectPanels(@Nullable Group hudGroup, @Nullable Group sceneRoot, boolean includeHidden){
        ensurePrefsLoaded();
        lastDetected.clear();

        // Include currently docked panels first (pruning any that the mod itself closed or relocated).
        Seq<String> staleDocked = null;
        for(var entry : dockedByKey.values()){
            if(entry.target == null || (entry.mounted && entry.target.parent != entry.host)){
                if(staleDocked == null) staleDocked = new Seq<>();
                staleDocked.add(entry.key);
                continue;
            }
            lastDetected.add(new DetectedPanel(entry.key, entry.title, entry.rootChild, entry.target, true, entry.owningMod, entry.modIcon));
        }
        if(staleDocked != null){
            for(int i = 0; i < staleDocked.size; i++){
                detachStaleEntry(staleDocked.get(i));
            }
        }

        if(hudGroup == null && sceneRoot == null) return lastDetected;

        float stageW = Core.graphics != null && Core.graphics.getWidth() > 0 ? Core.graphics.getWidth() : 1280f;
        float stageH = Core.graphics != null && Core.graphics.getHeight() > 0 ? Core.graphics.getHeight() : 720f;
        ObjectIntMap<String> classOrdinals = new ObjectIntMap<>();
        ObjectSet<Element> visited = new ObjectSet<>();
        ObjectSet<Element> addedTargets = new ObjectSet<>();

        if(hudGroup != null){
            scanContainer(hudGroup, hudGroup, false, includeHidden, stageW, stageH, classOrdinals, visited, addedTargets, 0);
        }
        if(sceneRoot != null && sceneRoot != hudGroup){
            scanContainer(sceneRoot, hudGroup, true, includeHidden, stageW, stageH, classOrdinals, visited, addedTargets, 0);
        }

        return lastDetected;
    }

    private static void scanContainer(
        Group container,
        @Nullable Group hudGroup,
        boolean fromSceneRoot,
        boolean includeHidden,
        float stageW,
        float stageH,
        ObjectIntMap<String> classOrdinals,
        ObjectSet<Element> visited,
        ObjectSet<Element> addedTargets,
        int depth
    ){
        if(container == null || depth > 8 || !visited.add(container)) return;

        SnapshotSeq<Element> kids = container.getChildren();
        for(int i = 0; i < kids.size; i++){
            Element child = kids.get(i);
            if(child == null || isDockedTargetOrRoot(child) || isOpaqueBuiltIn(child)) continue;

            if(fromSceneRoot){
                if(child == hudGroup || (ui != null && child == ui.menuGroup)) continue;
                if(isTransientScenePopup(child)) continue;
            }

            if(isBuiltIn(child)){
                if(isTransparentBuiltInContainer(child)){
                    scanContainer((Group)child, hudGroup, false, includeHidden, stageW, stageH, classOrdinals, visited, addedTargets, depth + 1);
                }
                continue;
            }

            // Third-party mod element!
            // If the mod created a full-screen transparent Group/WidgetGroup/Stack (not a Table) holding multiple
            // floating windows/panels, recurse into it so each individual window is discovered separately.
            if(isMultiChildTransparentModLayer(child, stageW, stageH, includeHidden)){
                scanContainer((Group)child, hudGroup, false, includeHidden, stageW, stageH, classOrdinals, visited, addedTargets, depth + 1);
                continue;
            }

            Element target = unwrapModPanel(child, stageW, stageH, includeHidden);
            if(target == null || isBuiltIn(target) || isDockedTargetOrRoot(target) || addedTargets.contains(target)) continue;
            if(!isDockablePanel(target, stageW, stageH, includeHidden)) continue;

            addedTargets.add(target);
            String clsKey = baseSignature(child, target);
            int ord = classOrdinals.get(clsKey, 0);
            classOrdinals.put(clsKey, ord + 1);
            String key = computeStableKey(child, target, ord);
            if(dockedByKey.containsKey(key)) continue;

            String title = resolveDisplayName(child, target, ord + 1);
            Mods.LoadedMod owner = findOwningMod(target);
            if(owner == null && child != target) owner = findOwningMod(child);
            Drawable modIcon = resolveModIcon(owner);
            lastDetected.add(new DetectedPanel(key, title, child, target, false, owner, modIcon));
        }
    }

    private static boolean isMultiChildTransparentModLayer(Element el, float stageW, float stageH, boolean includeHidden){
        if(!(el instanceof Group g)) return false;
        // Only traverse interactive childrenOnly layout layers; never recurse into Touchable.disabled world-overlay layers
        // (e.g. world-projected inventory badges or health-bar layers).
        if(el.touchable != Touchable.childrenOnly) return false;
        boolean fullSize = el.fillParent || (el.getWidth() >= stageW * 0.85f && el.getHeight() >= stageH * 0.85f);
        if(!fullSize) return false;

        boolean isTableLayer = el instanceof Table;
        if(isTableLayer && ((Table)el).getBackground() != null) return false;

        int meaningful = 0;
        int distinctPanelGroups = 0;
        SnapshotSeq<Element> kids = g.getChildren();
        for(int i = 0; i < kids.size; i++){
            Element c = kids.get(i);
            if(c == null || isBuiltIn(c) || isEmptySpacer(c)) continue;
            if(!includeHidden && !c.visible) continue;
            meaningful++;
            if(c instanceof Group && !(c instanceof Button)){
                distinctPanelGroups++;
            }
            if(!isTableLayer && meaningful >= 2) return true;
        }
        // For fillParent Tables without a background, recurse only when holding 2+ distinct container sub-panels
        // (so compact multi-button toolbars inside hudGroup.fill(t -> { t.button(...); t.button(...); }) stay dockable as one panel).
        return isTableLayer && distinctPanelGroups >= 2 && distinctPanelGroups == meaningful;
    }

    /**
     * Periodically called from the sidebar update loop to automatically re-dock panels that the player
     * previously chose to dock (e.g. after a restart or when a mod recreates its HUD on map load).
     */
    public static void updatePeriodicSync(float dtSec, @Nullable Group hudGroup){
        if(hudGroup == null || !ForkQoL.isLeftSidebarActive()) return;
        ensurePrefsLoaded();
        if(savedDockedKeys.isEmpty()) return;

        autoResyncTimer += dtSec;
        if(autoResyncTimer < 1.0f) return;
        autoResyncTimer = 0f;

        resyncSavedDocked(hudGroup);
    }

    /** Immediately checks {@code hudGroup} and {@code Core.scene.root} and re-docks any panels matching saved keys. */
    public static void resyncSavedDocked(@Nullable Group hudGroup){
        ensurePrefsLoaded();
        if(hudGroup == null || savedDockedKeys.isEmpty()) return;
        Seq<DetectedPanel> panels = detectPanels(hudGroup);
        for(int i = 0; i < panels.size; i++){
            DetectedPanel p = panels.get(i);
            if(!p.docked && savedDockedKeys.contains(p.key)){
                dock(p, false);
            }
        }
    }

    /** Docks a detected mod HUD panel into its own Sidebar Tool on the rail and saves the choice. */
    public static boolean dock(DetectedPanel panel){
        return dock(panel, true);
    }

    @SuppressWarnings("unchecked")
    private static boolean dock(DetectedPanel panel, boolean persistChoice){
        if(panel == null || panel.target == null || panel.docked || dockedByKey.containsKey(panel.key)){
            return false;
        }
        ensurePrefsLoaded();

        Element target = panel.target;
        Group origParent = target.parent;
        Table origTable = origParent instanceof Table t ? t : null;
        Cell<?> origCell = origTable != null ? origTable.getCell(target) : null;
        int origZ = origParent != null ? origParent.getChildren().indexOf(target, true) : -1;
        boolean wasFill = target.fillParent;
        float ox = target.x, oy = target.y, ow = target.getWidth(), oh = target.getHeight();

        boolean savedTableLayout = false;
        int origAlign = Align.center;
        float origMTop = 0f, origMBottom = 0f, origMLeft = 0f, origMRight = 0f;
        if(wasFill && target instanceof Table tbl){
            savedTableLayout = true;
            origAlign = tbl.getAlign();
            origMTop = tbl.getMarginTop();
            origMBottom = tbl.getMarginBottom();
            origMLeft = tbl.getMarginLeft();
            origMRight = tbl.getMarginRight();
        }

        Element placeholder = null;
        if(origCell != null){
            placeholder = new Element();
            placeholder.visible = false;
            placeholder.touchable = Touchable.disabled;
            ((Cell<Element>)origCell).setElement(placeholder);
            if(origTable != null) origTable.invalidateHierarchy();
        }else{
            target.remove();
        }
        target.fillParent = false;
        if(savedTableLayout && target instanceof Table tbl){
            tbl.top().left().margin(4f);
            tbl.invalidateHierarchy();
            tbl.pack();
        }else if(wasFill){
            target.pack();
        }

        Mods.LoadedMod owner = panel.owningMod != null ? panel.owningMod : findOwningMod(target);
        Drawable modIcon = panel.modIcon != null ? panel.modIcon : resolveModIcon(owner);
        boolean compact = isCompactPanel(target);
        String groupId = resolveSmartGroupId(panel.key, owner, compact);
        String toolId = TOOL_ID_PREFIX + groupId;

        DockedEntry entry = new DockedEntry(
            panel.key, groupId, toolId, panel.title, panel.rootChild, target,
            compact,
            owner, modIcon,
            origParent, origTable, origCell, placeholder,
            origZ, wasFill, ox, oy, ow, oh,
            savedTableLayout, origAlign, origMTop, origMBottom, origMLeft, origMRight
        );
        dockedByKey.put(panel.key, entry);

        if(persistChoice){
            savedDockedKeys.add(panel.key);
            savePrefs();
        }

        attachEntryToGroup(entry, groupId);
        refreshAllGroupHeaders();
        notifyChanged();
        return true;
    }

    /** Measures whether a mod panel is compact enough to stack with other small panels in a shared tab. */
    public static boolean isCompactPanel(@Nullable Element target){
        if(target == null) return false;
        float drawerH = Core.graphics != null && Core.graphics.getHeight() > 0
            ? Math.max(Scl.scl(400f), Core.graphics.getHeight() - Scl.scl(160f))
            : Scl.scl(600f);
        float sy = Math.max(0.05f, Math.abs(target.scaleY));
        float panelH = Math.max(target.getPrefHeight(), target.getHeight()) * sy;
        return panelH <= Math.min(drawerH * COMPACT_HEIGHT_FRACTION, Scl.scl(COMPACT_MAX_DP));
    }

    /**
     * Option 1 (Smart Hybrid) grouping decision:
     * <ol>
     *   <li>Respects any explicit user Split/Merge group saved for this panel.</li>
     *   <li>Tall panels (&gt; 35% drawer height) get their own dedicated solo tab.</li>
     *   <li>Compact panels from the same mod stack together under one tab for that mod.</li>
     *   <li>Compact lone panels from different mods auto-group into a shared {@code Mod Tools} tab (with a 2x2 icon).</li>
     * </ol>
     */
    private static String resolveSmartGroupId(String key, @Nullable Mods.LoadedMod owner, boolean compact){
        String saved = savedGroupByKey.get(key);
        if(saved != null && !saved.isEmpty()){
            return saved;
        }
        if(!compact){
            return "solo:" + key;
        }

        // Priority 1: Same-mod compact tab already exists
        if(owner != null){
            String modGroupId = "mod:" + owner.name;
            if(tabGroups.containsKey(modGroupId)){
                return modGroupId;
            }
            for(var grp : tabGroups.values()){
                if(grp.entries.any() && grp.singleOwningMod() == owner && allCompact(grp)){
                    return grp.groupId;
                }
            }
        }

        // Priority 2: Shared "Mod Tools" tab already exists for cross-mod compact panels
        if(tabGroups.containsKey(GROUP_SHARED_TOOLS)){
            return GROUP_SHARED_TOOLS;
        }

        // Priority 3: Another lone auto-assigned compact panel from a different mod exists -> upgrade both into Mod Tools!
        DockedEntry loneOther = null;
        for(var grp : tabGroups.values()){
            if(grp.entries.size != 1) continue;
            DockedEntry candidate = grp.entries.first();
            if(!candidate.compact) continue;
            if(candidate.groupId.startsWith("solo:")) continue; // User explicitly split it solo
            if(owner != null && candidate.owningMod == owner) continue;
            loneOther = candidate;
            break;
        }
        if(loneOther != null){
            moveEntryToGroupInternal(loneOther, GROUP_SHARED_TOOLS, false);
            return GROUP_SHARED_TOOLS;
        }

        return owner != null ? "mod:" + owner.name : "auto:" + key;
    }

    private static boolean allCompact(DockedTabGroup grp){
        for(int i = 0; i < grp.entries.size; i++){
            if(!grp.entries.get(i).compact) return false;
        }
        return true;
    }

    private static void attachEntryToGroup(DockedEntry entry, String groupId){
        DockedTabGroup group = tabGroups.get(groupId);
        boolean isNewGroup = group == null;
        if(isNewGroup){
            group = new DockedTabGroup(groupId);
            tabGroups.put(groupId, group);
        }
        entry.groupId = groupId;
        entry.toolId = group.toolId;
        if(!group.entries.contains(entry, true)){
            group.entries.add(entry);
        }
        syncGroupSidebarTool(group);
        group.rebuildContent();
    }

    private static void removeEntryFromItsGroup(DockedEntry entry){
        DockedTabGroup group = tabGroups.get(entry.groupId);
        if(group == null) return;
        group.entries.remove(entry, true);
        if(group.entries.isEmpty()){
            tabGroups.remove(group.groupId);
            SidebarTools.unregister(group.toolId);
        }else{
            syncGroupSidebarTool(group);
            group.rebuildContent();
        }
    }

    private static void syncGroupSidebarTool(DockedTabGroup group){
        final DockedTabGroup grp = group;
        SidebarTool tool = new SidebarTool(grp.toolId)
            .title(grp.resolveTitle())
            .titleSupplier(grp::resolveTitle)
            .source(grp.resolveSource())
            .icon(grp.resolveIcon())
            .iconSupplier(grp::resolveIcon)
            .preserveIconColor(grp.hasCustomIcon())
            .order(200)
            .page((root, ctx) -> {
                float headerH = ctx != null ? ctx.headerHeight() : SidebarTheme.HEADER_HEIGHT;
                root.top().left();
                // Keep ScrollPane strictly below the chamfered top nameplate so scrolled content never peeks into HEADER_RIGHT_GAP.
                root.add().height(headerH + 6f).row();

                Table holder = new Table();
                holder.top().left();
                grp.contentRoot = holder;

                ScrollPane.ScrollPaneStyle paneStyle = Styles.noBarPane != null ? Styles.noBarPane : new ScrollPane.ScrollPaneStyle();
                ModTabScrollPane pane = new ModTabScrollPane(holder, paneStyle);
                pane.setScrollingDisabled(true, true);
                pane.setFadeScrollBars(true);
                pane.setOverscroll(false, false);
                pane.setFlickScroll(mobile);
                pane.update(() -> syncScrollAxes(pane, holder));
                grp.scrollPane = pane;

                grp.rebuildContent();
                if(ctx != null) ctx.guardScrollFocus(pane);
                root.add(pane).grow().pad(0f, 8f, 8f, 8f).top().left();
            })
            .onUpdate((visibleInDrawer, ctx) -> {
                Seq<String> stale = null;
                float dt = Core.graphics != null && Core.graphics.getDeltaTime() > 0f
                    ? Core.graphics.getDeltaTime()
                    : (Time.delta / 60f);

                for(int i = 0; i < grp.entries.size; i++){
                    DockedEntry e = grp.entries.get(i);
                    Element t = e.target;
                    if(e.mounted && t.parent != e.host){
                        if(stale == null) stale = new Seq<>();
                        stale.add(e.key);
                        continue;
                    }
                    // Keep docked mod HUD widgets ticking in the background while collapsed or on another tab
                    if((!visibleInDrawer || isCardCollapsed(e.key)) && t.getScene() == null){
                        try{
                            t.act(dt);
                        }catch(Throwable err){
                            if(mindustry.mod.ModFaultQuarantine.isFatalJvmError(err)) throw (Error)err;
                            Log.err("[ModHudMerger] Ignored background act() error in docked panel '" + e.key + "'", err);
                        }
                        if(e.host != null && t.parent == e.host){
                            e.host.pinTarget();
                            e.host.applyLayoutModeNow();
                        }
                    }
                }
                if(stale != null){
                    for(int i = 0; i < stale.size; i++){
                        detachStaleEntry(stale.get(i));
                    }
                }
            });

        SidebarTools.register(tool);
    }

    private static void refreshAllGroupHeaders(){
        for(var grp : tabGroups.values()){
            grp.rebuildHeaderActions();
        }
    }

    private static boolean moveEntryToGroupInternal(DockedEntry entry, String targetGroupId, boolean persist){
        if(entry == null || targetGroupId == null || targetGroupId.isEmpty()) return false;
        if(targetGroupId.equals(entry.groupId)) return false;

        removeEntryFromItsGroup(entry);
        attachEntryToGroup(entry, targetGroupId);
        if(persist){
            savedGroupByKey.put(entry.key, targetGroupId);
            savePrefs();
        }
        refreshAllGroupHeaders();
        notifyChanged();
        return true;
    }

    /** Pops a panel out of a shared tab into its own dedicated rail tab and saves the override. */
    public static boolean splitToOwnTab(@Nullable String key){
        DockedEntry entry = key != null ? dockedByKey.get(key) : null;
        if(entry == null) return false;
        String soloId = "solo:" + entry.key;
        if(!moveEntryToGroupInternal(entry, soloId, true)) return false;
        if(ui != null && ui.sidebarfrag != null){
            ui.sidebarfrag.openTool(entry.toolId, false);
        }
        return true;
    }

    /** Merges a docked panel into another existing docked mod tab group and saves the override. */
    public static boolean mergeIntoGroup(@Nullable String key, @Nullable String targetGroupId){
        DockedEntry entry = key != null ? dockedByKey.get(key) : null;
        if(entry == null || targetGroupId == null || !tabGroups.containsKey(targetGroupId)) return false;
        if(!moveEntryToGroupInternal(entry, targetGroupId, true)) return false;
        if(ui != null && ui.sidebarfrag != null){
            ui.sidebarfrag.openTool(entry.toolId, false);
        }
        return true;
    }

    /** Opens a compact selector to merge {@code panelKey} into another mod tab (or merges directly if only 1 exists). */
    public static void showMergeDialog(String panelKey){
        DockedEntry entry = dockedByKey.get(panelKey);
        if(entry == null) return;
        Seq<DockedTabGroup> others = new Seq<>();
        for(var grp : tabGroups.values()){
            if(!grp.groupId.equals(entry.groupId) && grp.entries.any()){
                others.add(grp);
            }
        }
        if(others.isEmpty()) return;
        if(others.size == 1){
            mergeIntoGroup(panelKey, others.first().groupId);
            return;
        }
        String title = Core.bundle != null ? Core.bundle.get("sidebar.modhud.group.merge.title", "Merge Into Tab") : "Merge Into Tab";
        BaseDialog dlg = new BaseDialog(title);
        dlg.addCloseButton();
        dlg.cont.margin(12f);
        for(int i = 0; i < others.size; i++){
            final DockedTabGroup target = others.get(i);
            dlg.cont.button(b -> {
                b.left().margin(6f, 10f, 6f, 10f);
                b.image(target.resolveIcon()).scaling(Scaling.fit).size(22f)
                    .color(target.hasCustomIcon() ? Color.white : Pal.accent).padRight(8f);
                b.add(target.resolveTitle(), Styles.outlineLabel).left().growX();
            }, Styles.flatt, () -> {
                dlg.hide();
                mergeIntoGroup(panelKey, target.groupId);
            }).width(280f).height(42f).padBottom(6f).row();
        }
        dlg.show();
    }

    public static @Nullable String getGroupIdForPanel(@Nullable String key){
        DockedEntry entry = key != null ? dockedByKey.get(key) : null;
        return entry != null ? entry.groupId : null;
    }

    public static @Nullable String getToolIdForPanel(@Nullable String key){
        DockedEntry entry = key != null ? dockedByKey.get(key) : null;
        return entry != null ? entry.toolId : null;
    }

    public static int groupCount(){
        return tabGroups.size;
    }

    public static int groupSize(@Nullable String groupId){
        DockedTabGroup grp = groupId != null ? tabGroups.get(groupId) : null;
        return grp != null ? grp.entries.size : 0;
    }

    public static @Nullable String getGroupTitle(@Nullable String groupId){
        DockedTabGroup grp = groupId != null ? tabGroups.get(groupId) : null;
        return grp != null ? grp.resolveTitle() : null;
    }

    public static @Nullable TabGroupSummary getTabGroupSummaryByToolId(@Nullable String toolId){
        if(toolId == null || !toolId.startsWith(TOOL_ID_PREFIX)) return null;
        String gid = toolId.substring(TOOL_ID_PREFIX.length());
        DockedTabGroup grp = tabGroups.get(gid);
        return grp != null ? buildGroupSummary(grp) : null;
    }

    /** Returns live summaries of all docked mod tab groups (for the visual Manage Sidebar page). */
    public static Seq<TabGroupSummary> getTabGroupSummaries(){
        Seq<TabGroupSummary> out = new Seq<>();
        for(var grp : tabGroups.values()){
            if(grp.entries.any()){
                out.add(buildGroupSummary(grp));
            }
        }
        return out;
    }

    private static TabGroupSummary buildGroupSummary(DockedTabGroup grp){
        Seq<PanelSummary> panels = new Seq<>(grp.entries.size);
        for(int i = 0; i < grp.entries.size; i++){
            DockedEntry e = grp.entries.get(i);
            String modName = e.owningMod != null
                ? (e.owningMod.meta != null && e.owningMod.meta.displayName != null && !e.owningMod.meta.displayName.isEmpty()
                    ? Strings.stripColors(e.owningMod.meta.displayName) : e.owningMod.name)
                : (Core.bundle != null ? Core.bundle.get("sidebar.modhud.source", "Mod HUD") : "Mod HUD");
            float pw = e.host != null ? e.host.getPrefWidth() : (e.target != null ? Math.max(e.target.getPrefWidth(), e.target.getWidth()) : 0f);
            float ph = e.host != null ? e.host.getPrefHeight() : (e.target != null ? Math.max(e.target.getPrefHeight(), e.target.getHeight()) : 0f);
            panels.add(new PanelSummary(
                e.key, e.groupId, e.title, modName, e.modIcon,
                e.compact, getLayoutMode(e.key), getHostScale(e.key),
                pw, ph, isCardCollapsed(e.key)
            ));
        }
        return new TabGroupSummary(grp.groupId, grp.toolId, grp.resolveTitle(), grp.resolveIcon(), grp.hasCustomIcon(), panels);
    }

    public static boolean isCardCollapsed(@Nullable String key){
        ensurePrefsLoaded();
        return key != null && collapsedCardKeys.contains(key);
    }

    public static boolean toggleCardCollapsed(@Nullable String key){
        if(key == null) return false;
        ensurePrefsLoaded();
        boolean nowCollapsed;
        if(collapsedCardKeys.contains(key)){
            collapsedCardKeys.remove(key);
            nowCollapsed = false;
        }else{
            collapsedCardKeys.add(key);
            nowCollapsed = true;
        }
        savePrefs();
        return nowCollapsed;
    }

    public static LayoutMode getLayoutMode(@Nullable String key){
        ensurePrefsLoaded();
        if(key == null) return LayoutMode.reflow;
        return savedLayoutModes.get(key, LayoutMode.reflow);
    }

    public static void setLayoutMode(@Nullable String key, LayoutMode mode){
        if(key == null || mode == null) return;
        ensurePrefsLoaded();
        savedLayoutModes.put(key, mode);
        savePrefs();
        DockedEntry entry = dockedByKey.get(key);
        if(entry != null && entry.host != null){
            entry.host.applyLayoutModeNow();
        }
    }

    public static LayoutMode cycleLayoutMode(@Nullable String key){
        LayoutMode next = getLayoutMode(key).next();
        setLayoutMode(key, next);
        return next;
    }

    public static float getHostScale(@Nullable String key){
        DockedEntry entry = key != null ? dockedByKey.get(key) : null;
        return entry != null && entry.host != null ? entry.host.appliedHostScale : 1f;
    }

    public static @Nullable ModHudReflow.ReflowStats getReflowStats(@Nullable String key){
        DockedEntry entry = key != null ? dockedByKey.get(key) : null;
        return entry != null && entry.host != null ? entry.host.reflow.stats() : null;
    }

    /** Undocks a previously docked mod HUD panel back to its original HUD parent and removes it from saved prefs. */
    public static boolean undock(String key){
        return undockInternal(key, true);
    }

    /** Retires a docked entry whose target was closed or moved by the mod itself, without resurrecting it on HUD. */
    private static void detachStaleEntry(String key){
        DockedEntry entry = dockedByKey.remove(key);
        if(entry == null) return;
        if(entry.host != null){
            entry.host.reflow.restoreAll();
            entry.host = null;
        }
        entry.mounted = false;
        removeEntryFromItsGroup(entry);
        refreshAllGroupHeaders();
        notifyChanged();
    }

    @SuppressWarnings("unchecked")
    private static boolean undockInternal(String key, boolean forgetPreference){
        if(key == null) return false;
        ensurePrefsLoaded();
        DockedEntry entry = dockedByKey.remove(key);
        boolean removedSaved = false;
        if(forgetPreference){
            removedSaved = savedDockedKeys.remove(key);
            savedGroupByKey.remove(key);
            collapsedCardKeys.remove(key);
            if(removedSaved) savePrefs();
        }
        if(entry == null){
            if(removedSaved) notifyChanged();
            return removedSaved;
        }

        if(entry.host != null){
            entry.host.reflow.restoreAll();
            entry.host = null;
        }
        entry.mounted = false;
        removeEntryFromItsGroup(entry);
        refreshAllGroupHeaders();

        Element target = entry.target;
        if(target != null){
            target.remove();
            target.fillParent = entry.wasFillParent;
            if(entry.savedTableLayout && target instanceof Table tbl){
                float scl = Math.max(0.01f, Scl.scl(1f));
                tbl.align(entry.origAlign);
                tbl.marginTop(entry.origMarginTop / scl);
                tbl.marginBottom(entry.origMarginBottom / scl);
                tbl.marginLeft(entry.origMarginLeft / scl);
                tbl.marginRight(entry.origMarginRight / scl);
            }
            if(entry.originalCell != null && entry.originalTable != null && entry.originalTable.getCells().contains(entry.originalCell, true)){
                ((Cell<Element>)entry.originalCell).setElement(target);
                entry.originalTable.invalidateHierarchy();
            }else if(entry.originalParent != null){
                float sw = Core.scene != null && Core.scene.getWidth() > 0f ? Core.scene.getWidth()
                    : (Core.graphics != null && Core.graphics.getWidth() > 0 ? Core.graphics.getWidth() : 1280f);
                float sh = Core.scene != null && Core.scene.getHeight() > 0f ? Core.scene.getHeight()
                    : (Core.graphics != null && Core.graphics.getHeight() > 0 ? Core.graphics.getHeight() : 720f);
                float rw = entry.origW > 1f ? Math.min(entry.origW, sw) : entry.origW;
                float rh = entry.origH > 1f ? Math.min(entry.origH, sh) : entry.origH;
                float rx = Mathf.clamp(entry.origX, 0f, Math.max(0f, sw - Math.max(rw, Scl.scl(40f))));
                float ry = Mathf.clamp(entry.origY, 0f, Math.max(0f, sh - Math.max(rh, Scl.scl(40f))));
                target.setBounds(rx, ry, rw, rh);
                int idx = entry.originalZIndex >= 0
                    ? Math.min(entry.originalZIndex, entry.originalParent.getChildren().size)
                    : entry.originalParent.getChildren().size;
                entry.originalParent.addChildAt(idx, target);
                target.invalidateHierarchy();
                entry.originalParent.invalidateHierarchy();
            }
        }
        notifyChanged();
        return true;
    }

    public static boolean isDocked(@Nullable String key){
        return key != null && dockedByKey.containsKey(key);
    }

    public static boolean isSavedForDocking(@Nullable String key){
        ensurePrefsLoaded();
        return key != null && savedDockedKeys.contains(key);
    }

    public static int dockedCount(){
        return dockedByKey.size;
    }

    /** Starts interactive on-screen picking so the player can point at any floating mod HUD panel and click to dock it. */
    public static void beginScreenPick(@Nullable Group hudGroup, @Nullable Runnable onComplete){
        cancelScreenPick();
        Group sceneRoot = Core.scene != null ? Core.scene.root : null;
        if(hudGroup == null && sceneRoot == null) return;

        Seq<DetectedPanel> candidates = new Seq<>();
        Seq<DetectedPanel> all = detectPanels(hudGroup, sceneRoot, false);
        for(int i = 0; i < all.size; i++){
            if(!all.get(i).docked) candidates.add(all.get(i));
        }
        if(candidates.isEmpty()){
            if(ui != null){
                ui.showInfoFade(Core.bundle != null
                    ? Core.bundle.get("sidebar.modhud.pick.none", "No floating mod HUD panels detected on screen.")
                    : "No floating mod HUD panels detected on screen.");
            }
            if(onComplete != null) onComplete.run();
            return;
        }

        Group host = sceneRoot != null ? sceneRoot : hudGroup;
        PickerOverlay overlay = new PickerOverlay(host, candidates, picked -> {
            cancelScreenPick();
            if(picked != null && dock(picked)){
                if(ui != null && ui.sidebarfrag != null){
                    String openId = getToolIdForPanel(picked.key);
                    if(openId != null) ui.sidebarfrag.openTool(openId, false);
                }
            }
            if(onComplete != null) onComplete.run();
        });
        activePicker = overlay;
        host.addChild(overlay);
        overlay.toFront();
    }

    public static void cancelScreenPick(){
        if(activePicker != null){
            activePicker.remove();
            activePicker = null;
        }
    }

    public static boolean isScreenPicking(){
        return activePicker != null && activePicker.hasParent();
    }

    // ---- Unwrapping & naming heuristics ----

    /** Unwraps nested single-child full-screen alignment wrappers (like {@code hudGroup.fill(...)}) to find the real panel. */
    public static @Nullable Element unwrapModPanel(@Nullable Element root, float stageW, float stageH){
        return unwrapModPanel(root, stageW, stageH, true);
    }

    public static @Nullable Element unwrapModPanel(@Nullable Element root, float stageW, float stageH, boolean includeHidden){
        Element cur = root;
        for(int depth = 0; depth < 4 && cur instanceof Group g; depth++){
            boolean isFullWrapper = cur.fillParent || (cur.getWidth() >= stageW * 0.85f && cur.getHeight() >= stageH * 0.85f);
            if(!isFullWrapper) break;

            Element sole = findSoleMeaningfulChild(g, false);
            if(sole == null && includeHidden){
                sole = findSoleMeaningfulChild(g, true);
            }
            if(sole != null && !isBuiltIn(sole)){
                cur = sole;
            }else{
                break;
            }
        }
        return cur;
    }

    private static @Nullable Element findSoleMeaningfulChild(Group g, boolean includeHidden){
        Element sole = null;
        int count = 0;
        SnapshotSeq<Element> kids = g.getChildren();
        for(int i = 0; i < kids.size; i++){
            Element c = kids.get(i);
            if(c == null || isEmptySpacer(c)) continue;
            if(!includeHidden && !c.visible) continue;
            sole = c;
            count++;
            if(count > 1) return null;
        }
        return count == 1 ? sole : null;
    }

    private static boolean isEmptySpacer(@Nullable Element e){
        if(e == null) return true;
        if(e.name != null && !e.name.isEmpty()) return false;
        if(e.getClass() == Element.class){
            return e.getWidth() <= 2f && e.getHeight() <= 2f && e.getPrefWidth() <= 2f && e.getPrefHeight() <= 2f;
        }
        if(e.getClass() == Table.class){
            Table t = (Table)e;
            return !t.hasChildren() && t.getBackground() == null
                && t.getWidth() <= 2f && t.getHeight() <= 2f
                && t.getPrefWidth() <= 2f && t.getPrefHeight() <= 2f;
        }
        return false;
    }

    /** Filters out full-screen overlays/canvases and zero-size invisible tick-only elements. */
    public static boolean isDockablePanel(@Nullable Element target, float stageW, float stageH){
        return isDockablePanel(target, stageW, stageH, true);
    }

    public static boolean isDockablePanel(@Nullable Element target, float stageW, float stageH, boolean includeHidden){
        if(target == null) return false;
        if(!includeHidden && !target.visible) return false;
        if(target instanceof Dialog || target instanceof PickerOverlay) return false;
        // Touchable.disabled roots cannot receive any clicks anywhere in their subtree — they are non-interactive
        // world/cursor overlays (e.g. hover tooltips, world-projected badges), not dockable tool panels.
        if(target.touchable == Touchable.disabled) return false;

        float w = Math.max(target.getWidth(), target.getPrefWidth());
        float h = Math.max(target.getHeight(), target.getPrefHeight());
        boolean hasChildren = target instanceof Group g && g.hasChildren();
        if(w <= 2f && h <= 2f){
            // Only allow 0x0 elements when they are legitimately collapsed Collapsers; reject 0x0 canvas WidgetGroups.
            if(!(target instanceof Collapser) || !hasChildren) return false;
        }
        if(!hasChildren && w <= 8f && h <= 8f){
            // Reject empty tables whose only size is a tiny 9-patch background minimum (e.g. 3x3).
            return false;
        }

        // Full-screen canvas / overlay filter:
        // Reject raw full-screen non-group Elements (e.g. custom full-screen Draw overlays) and full-screen Groups
        // whose *content* (preferred size) also spans >= 85% of both screen dimensions.
        // Multi-child fillParent Tables with compact preferred size (e.g. hudGroup.fill(t -> { t.button(...); t.button(...); }))
        // ARE accepted as dockable mod toolbars!
        boolean stretchedFull = target.fillParent || (target.getWidth() >= stageW * 0.85f && target.getHeight() >= stageH * 0.85f);
        if(stretchedFull){
            if(!hasChildren) return false;
            float contentW = target.getPrefWidth();
            float contentH = target.getPrefHeight();
            if(contentW >= stageW * 0.85f && contentH >= stageH * 0.85f){
                return false;
            }
            // If preferred size is uncomputed (0,0) on a non-Table Group, check children union bounds.
            if(contentW <= 1f && contentH <= 1f && target instanceof Group g){
                Rect bounds = Tmp.r1;
                if(!computeChildrenUnionBounds(g, includeHidden, bounds)){
                    return false;
                }
                if(bounds.width >= stageW * 0.85f && bounds.height >= stageH * 0.85f){
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean computeChildrenUnionBounds(Group g, boolean includeHidden, Rect out){
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        boolean found = false;
        SnapshotSeq<Element> kids = g.getChildren();
        for(int i = 0; i < kids.size; i++){
            Element c = kids.get(i);
            if(c == null || isEmptySpacer(c)) continue;
            if(!includeHidden && !c.visible) continue;
            float cw = Math.max(c.getWidth(), c.getPrefWidth());
            float ch = Math.max(c.getHeight(), c.getPrefHeight());
            if(cw <= 1f && ch <= 1f) continue;
            Vec2 bl = c.localToStageCoordinates(Tmp.v1.set(0f, 0f));
            Vec2 tr = c.localToStageCoordinates(Tmp.v2.set(cw, ch));
            minX = Math.min(minX, Math.min(bl.x, tr.x));
            minY = Math.min(minY, Math.min(bl.y, tr.y));
            maxX = Math.max(maxX, Math.max(bl.x, tr.x));
            maxY = Math.max(maxY, Math.max(bl.y, tr.y));
            found = true;
        }
        if(!found) return false;
        out.set(minX, minY, maxX - minX, maxY - minY);
        return out.width > 1f && out.height > 1f;
    }

    private static boolean computeVisualBounds(Element t, float stageW, float stageH, Rect out){
        if(t == null || !t.hasParent()) return false;
        boolean stretchedFull = t.fillParent || (t.getWidth() >= stageW * 0.85f && t.getHeight() >= stageH * 0.85f);
        if(stretchedFull && t instanceof Group g){
            if(computeChildrenUnionBounds(g, false, out)){
                return true;
            }
        }
        float tw = t.getWidth() > 1f ? t.getWidth() : t.getPrefWidth();
        float th = t.getHeight() > 1f ? t.getHeight() : t.getPrefHeight();
        if(tw <= 1f || th <= 1f) return false;
        Vec2 bl = t.localToStageCoordinates(Tmp.v1.set(0f, 0f));
        Vec2 tr = t.localToStageCoordinates(Tmp.v2.set(tw, th));
        float x1 = Math.min(bl.x, tr.x), y1 = Math.min(bl.y, tr.y);
        float w = Math.max(bl.x, tr.x) - x1, h = Math.max(bl.y, tr.y) - y1;
        if(w <= 1f || h <= 1f) return false;
        out.set(x1, y1, w, h);
        return true;
    }

    private static boolean isDockedTargetOrRoot(Element e){
        for(var entry : dockedByKey.values()){
            if(entry.target == e || entry.rootChild == e) return true;
        }
        return false;
    }

    private static String baseSignature(Element root, Element target){
        String rawName = target.name != null && !target.name.trim().isEmpty() ? target.name.trim()
            : (root.name != null && !root.name.trim().isEmpty() ? root.name.trim() : null);
        if(rawName != null) return "name:" + rawName;
        String modId = findOwningModName(target, true);
        if(modId != null) return "mod:" + modId + ":" + target.getClass().getSimpleName();
        String labelHint = findFirstLabelText(target, 3);
        if(labelHint != null && !labelHint.isEmpty()){
            String norm = labelHint.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9\\u4e00-\\u9fff\\u0400-\\u04ff]+", "_");
            if(norm.length() > 24) norm = norm.substring(0, 24);
            if(!norm.isEmpty()) return "lbl:" + norm;
        }
        return "cls:" + target.getClass().getName();
    }

    public static String computeStableKey(Element root, Element target, int ordinal){
        String base = baseSignature(root, target);
        return ordinal <= 0 ? base : base + "#" + ordinal;
    }

    public static String resolveDisplayName(Element root, Element target, int fallbackNum){
        String rawName = target.name != null && !target.name.trim().isEmpty() ? target.name.trim()
            : (root.name != null && !root.name.trim().isEmpty() ? root.name.trim() : null);
        if(rawName != null){
            return humanizeName(rawName);
        }
        String labelHint = findFirstLabelText(target, 3);
        if(labelHint != null){
            return labelHint;
        }
        String modDisplay = findOwningModName(target, false);
        if(modDisplay != null){
            return humanizeName(modDisplay);
        }
        String simple = target.getClass().getSimpleName();
        if(simple != null && !simple.isEmpty() && !simple.equals("Table") && !simple.equals("WidgetGroup") && !simple.equals("Group") && !simple.startsWith("$")){
            return humanizeName(simple);
        }
        return (Core.bundle != null ? Core.bundle.get("sidebar.modhud.defaultname", "Mod Panel") : "Mod Panel") + " #" + fallbackNum;
    }

    private static @Nullable String findOwningModName(@Nullable Element elem, boolean internalId){
        Mods.LoadedMod mod = findOwningMod(elem);
        if(mod == null) return null;
        if(internalId) return mod.name;
        return mod.meta != null && mod.meta.displayName != null && !mod.meta.displayName.isEmpty()
            ? mod.meta.displayName
            : mod.name;
    }

    /** Identifies the loaded JAR mod that owns {@code elem} (via element, listener, or child classloader). */
    public static @Nullable Mods.LoadedMod findOwningMod(@Nullable Element elem){
        if(elem == null || mods == null) return null;
        return findOwningModRecursive(elem, 3);
    }

    private static @Nullable Mods.LoadedMod findOwningModRecursive(@Nullable Element elem, int depth){
        if(elem == null || depth < 0) return null;
        Mods.LoadedMod direct = matchClassLoaderToMod(elem.getClass().getClassLoader());
        if(direct != null) return direct;

        // Match explicit element name prefix (covers JS mods & standard Arc Table panels named "<modname>-...")
        Mods.LoadedMod byName = matchNamePrefixToMod(elem.name);
        if(byName != null) return byName;

        // Match mod-owned atlas TextureRegion prefix on Images/ImageButtons (e.g. "<modname>-icon")
        if(elem instanceof Image img && img.getDrawable() instanceof TextureRegionDrawable trd){
            Mods.LoadedMod byTex = matchAtlasRegionToMod(trd.getRegion());
            if(byTex != null) return byTex;
        }

        Seq<EventListener> elListeners = elem.getListeners();
        for(int i = 0; i < elListeners.size; i++){
            EventListener l = elListeners.get(i);
            if(l == null) continue;
            Mods.LoadedMod found = matchClassLoaderToMod(l.getClass().getClassLoader());
            if(found != null) return found;
            // Inspect captured outer fields inside Arc ClickListener/InputListener lambdas
            Mods.LoadedMod captured = matchListenerCapturedMod(l);
            if(captured != null) return captured;
        }

        if(elem instanceof Group g){
            SnapshotSeq<Element> kids = g.getChildren();
            for(int i = 0; i < kids.size; i++){
                Mods.LoadedMod found = findOwningModRecursive(kids.get(i), depth - 1);
                if(found != null) return found;
            }
        }
        return null;
    }

    private static @Nullable Mods.LoadedMod matchNamePrefixToMod(@Nullable String rawName){
        if(rawName == null || rawName.isEmpty() || mods == null) return null;
        String lower = rawName.toLowerCase(java.util.Locale.ROOT);
        Seq<Mods.LoadedMod> list = mods.list();
        for(int i = 0; i < list.size; i++){
            Mods.LoadedMod mod = list.get(i);
            if(mod == null || mod.name == null || mod.name.length() < 2) continue;
            String mn = mod.name.toLowerCase(java.util.Locale.ROOT);
            if(lower.equals(mn) || lower.startsWith(mn + "-") || lower.startsWith(mn + "_") || lower.startsWith(mn + ".") || lower.startsWith(mn + ":")){
                return mod;
            }
        }
        return null;
    }

    private static @Nullable Mods.LoadedMod matchAtlasRegionToMod(@Nullable TextureRegion reg){
        if(!(reg instanceof TextureAtlas.AtlasRegion ar) || ar.name == null) return null;
        return matchNamePrefixToMod(ar.name);
    }

    private static @Nullable Mods.LoadedMod matchListenerCapturedMod(EventListener listener){
        try{
            var fields = listener.getClass().getDeclaredFields();
            for(int i = 0; i < fields.length && i < 6; i++){
                var f = fields[i];
                if(java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                Object val = f.get(listener);
                if(val == null || val == listener) continue;
                Mods.LoadedMod found = matchClassLoaderToMod(val.getClass().getClassLoader());
                if(found != null) return found;
            }
        }catch(Throwable ignored){
        }
        return null;
    }

    private static @Nullable Mods.LoadedMod matchClassLoaderToMod(@Nullable ClassLoader loader){
        if(loader == null || mods == null) return null;
        Seq<Mods.LoadedMod> list = mods.list();
        ClassLoader cur = loader;
        while(cur != null){
            for(int i = 0; i < list.size; i++){
                Mods.LoadedMod mod = list.get(i);
                if(mod != null && mod.loader != null && mod.loader == cur){
                    return mod;
                }
            }
            cur = cur.getParent();
        }
        return null;
    }

    /** Returns a cached {@link TextureRegionDrawable} for a mod's {@code icon.png}, or {@code null} if unavailable. */
    public static @Nullable Drawable resolveModIcon(@Nullable Mods.LoadedMod mod){
        if(mod == null || mod.iconTexture == null) return null;
        TextureRegionDrawable cached = modIconCache.get(mod);
        if(cached != null && cached.getRegion() != null && cached.getRegion().texture == mod.iconTexture){
            return cached;
        }
        TextureRegionDrawable fresh = new TextureRegionDrawable(new TextureRegion(mod.iconTexture));
        modIconCache.put(mod, fresh);
        return fresh;
    }

    /** Resolves a mod's icon for a tool registered via the {@link SidebarTools} API when no custom icon was provided. */
    public static @Nullable Drawable resolveModIconForTool(@Nullable SidebarTool tool){
        if(tool == null || mods == null) return null;
        Mods.LoadedMod owner = null;
        if(tool.pageBuilder != null){
            owner = matchClassLoaderToMod(tool.pageBuilder.getClass().getClassLoader());
        }
        if(owner == null){
            owner = matchClassLoaderToMod(tool.getClass().getClassLoader());
        }
        if(owner == null && tool.id != null){
            String lower = tool.id.toLowerCase();
            Seq<Mods.LoadedMod> list = mods.list();
            for(int i = 0; i < list.size; i++){
                Mods.LoadedMod m = list.get(i);
                if(m == null || m.name == null || m.name.isEmpty()) continue;
                String mLow = m.name.toLowerCase();
                if(lower.startsWith(mLow + ".") || lower.startsWith(mLow + ":") || lower.startsWith(mLow + "-") || lower.equals(mLow)){
                    owner = m;
                    break;
                }
            }
        }
        return resolveModIcon(owner);
    }

    private static String humanizeName(String raw){
        String clean = Strings.stripColors(raw).replace('_', ' ').replace('-', ' ').trim();
        if(clean.isEmpty()) return raw;
        StringBuilder sb = new StringBuilder(clean.length());
        boolean capNext = true;
        for(int i = 0; i < clean.length(); i++){
            char c = clean.charAt(i);
            if(Character.isWhitespace(c)){
                sb.append(' ');
                capNext = true;
            }else if(capNext){
                sb.append(Character.toUpperCase(c));
                capNext = false;
            }else{
                sb.append(c);
            }
        }
        String out = sb.toString().trim();
        return out.length() > 24 ? out.substring(0, 23) + "\u2026" : out;
    }

    private static @Nullable String findFirstLabelText(Element elem, int depth){
        if(elem == null || depth < 0) return null;
        if(elem instanceof Label lbl){
            String s = Strings.stripColors(lbl.getText().toString()).replace('\n', ' ').trim();
            if(s.length() >= 2 && s.length() <= 24) return s;
        }
        if(elem instanceof Group g){
            SnapshotSeq<Element> kids = g.getChildren();
            for(int i = 0; i < kids.size; i++){
                String found = findFirstLabelText(kids.get(i), depth - 1);
                if(found != null) return found;
            }
        }
        return null;
    }

    // ---- Listeners, persistence & test reset ----

    public static void addChangeListener(Runnable listener){
        if(listener != null && !listeners.contains(listener, true)){
            listeners.add(listener);
        }
    }

    public static void removeChangeListener(Runnable listener){
        if(listener != null){
            listeners.remove(listener, true);
        }
    }

    private static void notifyChanged(){
        for(int i = 0; i < listeners.size; i++){
            listeners.get(i).run();
        }
    }

    public static void resetAllForTests(){
        cancelScreenPick();
        Seq<String> keys = new Seq<>();
        for(String k : dockedByKey.keys()) keys.add(k);
        for(int i = 0; i < keys.size; i++){
            undockInternal(keys.get(i), true);
        }
        dockedByKey.clear();
        tabGroups.clear();
        savedDockedKeys.clear();
        savedLayoutModes.clear();
        savedGroupByKey.clear();
        collapsedCardKeys.clear();
        modIconCache.clear();
        builtInElements.clear();
        opaqueBuiltInSubtrees.clear();
        lastDetected.clear();
        prefsLoaded = false;
    }

    @SuppressWarnings("unchecked")
    private static void ensurePrefsLoaded(){
        if(prefsLoaded) return;
        prefsLoaded = true;
        if(Core.settings == null) return;
        Seq<String> raw = Core.settings.getJson(KEY_SAVED_KEYS, Seq.class, String.class, Seq::new);
        if(raw != null){
            for(int i = 0; i < raw.size; i++){
                String k = raw.get(i);
                if(k != null && !k.isEmpty()) savedDockedKeys.add(k);
            }
        }
        ObjectMap<String, String> rawModes = Core.settings.getJson(KEY_LAYOUT_MODES, ObjectMap.class, String.class, ObjectMap::new);
        if(rawModes != null){
            for(var entry : rawModes.entries()){
                if(entry.key == null || entry.value == null) continue;
                try{
                    savedLayoutModes.put(entry.key, LayoutMode.valueOf(entry.value));
                }catch(IllegalArgumentException ignored){
                }
            }
        }
        ObjectMap<String, String> rawGroups = Core.settings.getJson(KEY_SAVED_GROUPS, ObjectMap.class, String.class, ObjectMap::new);
        if(rawGroups != null){
            for(var entry : rawGroups.entries()){
                if(entry.key != null && !entry.key.isEmpty() && entry.value != null && !entry.value.isEmpty()){
                    savedGroupByKey.put(entry.key, entry.value);
                }
            }
        }
        Seq<String> rawCollapsed = Core.settings.getJson(KEY_COLLAPSED_CARDS, Seq.class, String.class, Seq::new);
        if(rawCollapsed != null){
            for(int i = 0; i < rawCollapsed.size; i++){
                String k = rawCollapsed.get(i);
                if(k != null && !k.isEmpty()) collapsedCardKeys.add(k);
            }
        }
    }

    private static void savePrefs(){
        if(Core.settings == null) return;
        Seq<String> list = new Seq<>(savedDockedKeys.size);
        for(String k : savedDockedKeys){
            list.add(k);
        }
        Core.settings.putJson(KEY_SAVED_KEYS, String.class, list);

        ObjectMap<String, String> modeOut = new ObjectMap<>(savedLayoutModes.size);
        for(var entry : savedLayoutModes.entries()){
            if(entry.key != null && entry.value != null){
                modeOut.put(entry.key, entry.value.name());
            }
        }
        Core.settings.putJson(KEY_LAYOUT_MODES, String.class, modeOut);

        ObjectMap<String, String> grpOut = new ObjectMap<>(savedGroupByKey.size);
        for(var entry : savedGroupByKey.entries()){
            if(entry.key != null && entry.value != null){
                grpOut.put(entry.key, entry.value);
            }
        }
        Core.settings.putJson(KEY_SAVED_GROUPS, String.class, grpOut);

        Seq<String> colOut = new Seq<>(collapsedCardKeys.size);
        for(String k : collapsedCardKeys){
            colOut.add(k);
        }
        Core.settings.putJson(KEY_COLLAPSED_CARDS, String.class, colOut);
    }

    /** Crisp 2x2 mini-collage icon for a shared tab hosting panels from multiple distinct mods. */
    private static final class CollageIconDrawable extends BaseDrawable{
        final Seq<TextureRegion> regions;

        CollageIconDrawable(Seq<TextureRegion> regions){
            this.regions = new Seq<>(Math.min(4, regions.size));
            for(int i = 0; i < regions.size && i < 4; i++){
                this.regions.add(regions.get(i));
            }
            setMinWidth(28f);
            setMinHeight(28f);
        }

        @Override
        public void draw(float x, float y, float width, float height){
            float pad = Math.max(1f, Math.min(width, height) * 0.06f);
            float ix = x + pad, iy = y + pad;
            float iw = Math.max(2f, width - pad * 2f);
            float ih = Math.max(2f, height - pad * 2f);
            float gap = Math.max(1.2f, Math.min(iw, ih) * 0.09f);
            float tw = (iw - gap) * 0.5f;
            float th = (ih - gap) * 0.5f;
            Color tint = Tmp.c1.set(Draw.getColor());
            float[] xs = {ix, ix + tw + gap, ix, ix + tw + gap};
            float[] ys = {iy + th + gap, iy + th + gap, iy, iy};

            for(int slot = 0; slot < 4; slot++){
                if(slot < regions.size){
                    TextureRegion reg = regions.get(slot);
                    if(reg != null && reg.texture != null){
                        Draw.color(tint);
                        Draw.rect(reg, xs[slot] + tw * 0.5f, ys[slot] + th * 0.5f, tw, th);
                    }
                }else{
                    Draw.color(tint.r * 0.25f, tint.g * 0.25f, tint.b * 0.30f, tint.a * 0.35f);
                    Fill.crect(xs[slot], ys[slot], tw, th);
                }
            }
            Draw.color(tint);
        }
    }

    /**
     * Outer mod-tab {@link ScrollPane} with airtight nested-scroll isolation:
     * <ul>
     *   <li>Never steals {@code scrollFocus} from an inner scrollable mod {@link ScrollPane} when {@code enter} bubbles up.</li>
     *   <li>Synchronizes {@code scrollFocus} smoothly between inner mod scroll panes and the outer drawer on hover.</li>
     *   <li>Redirects any stray wheel event targeting the outer pane while hovering an inner scrollable mod pane straight
     *       to that inner pane and stops bubbling so scrolling inside a mod interface NEVER scrolls the whole tab page.</li>
     * </ul>
     */
    private static final class ModTabScrollPane extends ScrollPane{
        private boolean forwardingToInner = false;

        ModTabScrollPane(Element widget, ScrollPaneStyle style){
            super(widget, style);

            // Capture listener runs before ScrollPane's own wheel listener so stray wheel ticks over an inner
            // scrollable mod pane are routed exclusively to that inner pane.
            addCaptureListener(new InputListener(){
                @Override
                public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                    if(forwardingToInner) return false;
                    Element hovered = Core.scene != null ? Core.scene.getHoverElement() : null;
                    ScrollPane inner = findInnerScrollablePane(hovered, ModTabScrollPane.this, amountX, amountY);
                    if(inner == null) return false;

                    // If the event already originated inside `inner`, let it reach `inner` during capture;
                    // DockedHostGroup's bubble listener will stop it on the way back up before reaching `this`.
                    if(event.targetActor != null && (event.targetActor == inner || event.targetActor.isDescendantOf(inner))){
                        return false;
                    }

                    // Event targeted `this` directly (e.g., scrollFocus lagged behind cursor): forward to `inner` and stop!
                    forwardingToInner = true;
                    try{
                        InputEvent fwd = new InputEvent();
                        fwd.type = InputEvent.InputEventType.scrolled;
                        fwd.scrollAmountX = amountX;
                        fwd.scrollAmountY = amountY;
                        fwd.stageX = event.stageX;
                        fwd.stageY = event.stageY;
                        inner.fire(fwd);
                    }finally{
                        forwardingToInner = false;
                    }
                    event.handle();
                    event.stop();
                    return true;
                }
            });
        }

        @Override
        public void requestScroll(){
            Element hovered = Core.scene != null ? Core.scene.getHoverElement() : null;
            ScrollPane inner = findInnerScrollablePane(hovered, this, 0f, 0f);
            if(inner != null){
                inner.requestScroll();
                return;
            }
            super.requestScroll();
        }

        @Override
        public void act(float delta){
            super.act(delta);
            if(Core.scene == null) return;
            Element hovered = Core.scene.getHoverElement();
            if(hovered != null && (hovered == this || hovered.isDescendantOf(this))){
                ScrollPane inner = findInnerScrollablePane(hovered, this, 0f, 0f);
                if(inner != null){
                    if(Core.scene.getScrollFocus() != inner){
                        Core.scene.setScrollFocus(inner);
                    }
                }else if(hasScroll()){
                    Element curFocus = Core.scene.getScrollFocus();
                    if(curFocus == null || (curFocus != this && curFocus.isDescendantOf(this))){
                        Core.scene.setScrollFocus(this);
                    }
                }
            }
        }
    }

    /**
     * Walks up from {@code start} (stopping before {@code outerBoundary}) to find the deepest nested
     * {@link ScrollPane} that can actually scroll (either on the given wheel delta axis, or on any axis when deltas are 0).
     */
    private static @Nullable ScrollPane findInnerScrollablePane(@Nullable Element start, @Nullable Element outerBoundary, float amountX, float amountY){
        boolean checkAxis = Math.abs(amountX) > 0.001f || Math.abs(amountY) > 0.001f;
        Element cur = start;
        while(cur != null && cur != outerBoundary){
            if(cur instanceof ScrollPane sp){
                boolean canY = !sp.isScrollingDisabledY() && sp.getMaxY() > 0.5f;
                boolean canX = !sp.isScrollingDisabledX() && sp.getMaxX() > 0.5f;
                if(checkAxis){
                    if((Math.abs(amountY) > 0.001f && canY) || (Math.abs(amountX) > 0.001f && canX)){
                        return sp;
                    }
                }else if(canY || canX){
                    return sp;
                }
            }
            cur = cur.parent;
        }
        return null;
    }

    // ---- Smart dock host container (pins self-positioning / scaled mod windows & forwards spawned child windows) ----

    /**
     * Hosts a docked third-party mod panel inside the sidebar's {@link ScrollPane}.
     * <ul>
     *   <li>Pins {@code target} at local {@code (0, 0)} after every {@code act()}, {@code layout()}, and before
     *       {@code draw()}, neutralizing self-positioning floating windows (e.g. MI2U {@code Mindow2.act()} calling
     *       {@code setPosition(curx, cury)} and {@code keepInStage()}).</li>
     *   <li>Reports scale-aware preferred dimensions and invalidates the enclosing {@link ScrollPane} whenever
     *       a mod panel dynamically expands, collapses, minimizes, or rescales.</li>
     *   <li>Forwards any secondary sibling windows added via {@code child.addTo(this.parent)} (e.g. MI2UI opening
     *       AI / WaveInfo / WorldFinder windows) back to {@code entry.originalParent} instead of trapping them
     *       inside this scroll pane.</li>
     * </ul>
     */
    private static final class DockedHostGroup extends WidgetGroup{
        final DockedEntry entry;
        final Element target;
        final ModHudReflow reflow = new ModHudReflow();
        @Nullable ScrollPane ownerPane;
        float appliedHostScale = 1f;
        private LayoutMode lastMode = null;
        private float lastPrefW = -1f, lastPrefH = -1f;

        DockedHostGroup(DockedEntry entry){
            this.entry = entry;
            this.target = entry.target;
            touchable = Touchable.childrenOnly;
            super.addChild(target);
            // Bubble-phase nested scroll barrier: in Arc, ScrollPane$3.scrolled() returns true (handled) without calling
            // event.stop(), so wheel events bubble up to ancestor ScrollPanes and scroll both panes simultaneously.
            // Stopping the event right at the DockedHostGroup boundary keeps inner mod scrolling 100% isolated.
            addListener(new InputListener(){
                @Override
                public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                    if(event.handled){
                        event.stop();
                        return true;
                    }
                    ScrollPane inner = findInnerScrollablePane(event.targetActor, DockedHostGroup.this, amountX, amountY);
                    if(inner != null){
                        event.handle();
                        event.stop();
                        return true;
                    }
                    return false;
                }
            });
            pinTarget();
            applyLayoutModeNow();
        }

        void attachScrollPane(ScrollPane pane){
            this.ownerPane = pane;
            applyLayoutModeNow();
        }

        void reattachTarget(){
            if(target != null && target.parent != this){
                target.remove();
                super.addChild(target);
                pinTarget();
            }
        }

        @Override
        public void addChild(Element actor){
            if(actor != null && actor != target){
                Group forward = entry.originalParent != null ? entry.originalParent
                    : (Core.scene != null ? Core.scene.root : (ui != null ? ui.hudGroup : null));
                if(forward != null && forward != this){
                    forward.addChild(actor);
                    return;
                }
            }
            super.addChild(actor);
        }

        void pinTarget(){
            if(target == null || target.parent != this) return;
            float sx = target.scaleX;
            float sy = target.scaleY;
            target.x = Math.abs(sx - 1f) > 0.001f ? -target.originX * (1f - sx) : 0f;
            target.y = Math.abs(sy - 1f) > 0.001f ? -target.originY * (1f - sy) : 0f;
        }

        private float resolveAvailableWidth(){
            boolean stacked = groupSize(entry.groupId) > 1;
            float padAllowance = Scl.scl(stacked ? 14f : 8f);
            float minDrawerW = Scl.scl(LeftSidebarFragment.DRAWER_WIDTH - 16f) - padAllowance;
            // Arc ScrollPane initializes to default width 150f before layout; ignore until laid out past 75% drawer width.
            if(ownerPane != null && ownerPane.getWidth() > minDrawerW * 0.75f){
                return Math.max(Scl.scl(80f), ownerPane.getWidth() - padAllowance);
            }
            return Math.max(Scl.scl(80f), minDrawerW);
        }

        private float resolveSoloFillHeight(){
            if(groupSize(entry.groupId) != 1 || entry.compact) return 0f;
            if(ownerPane != null && ownerPane.getHeight() > Scl.scl(200f)){
                return Math.max(0f, ownerPane.getHeight() - Scl.scl(10f));
            }
            return 0f;
        }

        private void safePackTarget(){
            if(target instanceof Table){
                float pw = target.getPrefWidth();
                float ph = target.getPrefHeight();
                if(pw > 1f && ph > 1f){
                    target.pack();
                }
            }
        }

        private float computeRawTargetWidth(){
            if(target == null || target.parent != this) return 0f;
            float sx = Math.max(0.05f, Math.abs(target.scaleX));
            float tw = target.getPrefWidth() > 1f ? target.getPrefWidth() : target.getWidth();
            return tw * sx;
        }

        private float computeRawTargetHeight(){
            if(target == null || target.parent != this) return 0f;
            float sy = Math.max(0.05f, Math.abs(target.scaleY));
            float th = target.getPrefHeight() > 1f ? target.getPrefHeight() : target.getHeight();
            return th * sy;
        }

        void applyLayoutModeNow(){
            if(target == null || target.parent != this) return;
            LayoutMode mode = getLayoutMode(entry.key);
            float availW = resolveAvailableWidth();
            float targetScale = Math.max(0.05f, Math.abs(target.scaleX));
            float reflowBudget = availW / targetScale;
            float soloFillH = resolveSoloFillHeight() / Math.max(0.05f, Math.abs(target.scaleY));

            boolean changed = false;
            if(mode == LayoutMode.reflow){
                changed |= reflow.sync(target, reflowBudget, soloFillH);
                if(changed){
                    target.invalidateHierarchy();
                    safePackTarget();
                }
            }else if(lastMode == LayoutMode.reflow || lastMode == null){
                reflow.restoreAll();
                target.invalidateHierarchy();
                safePackTarget();
                changed = true;
            }
            lastMode = mode;

            float rawW = computeRawTargetWidth();
            float desiredScale = 1f;
            if(mode != LayoutMode.nativeSize && rawW > availW + Scl.scl(2f)){
                desiredScale = Mathf.clamp(availW / rawW, MIN_FIT_SCALE, 1f);
            }

            if(Math.abs(desiredScale - appliedHostScale) > 0.005f){
                appliedHostScale = desiredScale;
                setScale(desiredScale);
                setTransform(desiredScale < 0.999f);
                changed = true;
            }

            pinTarget();
            float pw = getPrefWidth();
            float ph = getPrefHeight();
            if(changed || Math.abs(pw - lastPrefW) > 0.5f || Math.abs(ph - lastPrefH) > 0.5f){
                lastPrefW = pw;
                lastPrefH = ph;
                invalidateHierarchy();
            }

            DockedTabGroup grp = tabGroups.get(entry.groupId);
            if(grp != null){
                syncScrollAxes(grp.scrollPane, grp.contentRoot);
            }
        }

        @Override
        public float getPrefWidth(){
            return computeRawTargetWidth() * appliedHostScale;
        }

        @Override
        public float getPrefHeight(){
            return computeRawTargetHeight() * appliedHostScale;
        }

        @Override
        public void layout(){
            if(target != null && target.parent == this){
                float tw = target.getPrefWidth() > 1f ? target.getPrefWidth() : target.getWidth();
                float th = target.getPrefHeight() > 1f ? target.getPrefHeight() : target.getHeight();
                if(tw > 1f && th > 1f){
                    target.setSize(tw, th);
                    target.validate();
                }
                pinTarget();
            }
        }

        @Override
        public void act(float delta){
            super.act(delta);
            applyLayoutModeNow();
        }

        @Override
        public void draw(){
            pinTarget();
            super.draw();
        }
    }

    // ---- Interactive on-screen picker overlay ----

    private static final class PickerOverlay extends Element{
        final Group hostGroup;
        final Seq<DetectedPanel> candidates;
        final arc.func.Cons<DetectedPanel> onDone;
        @Nullable DetectedPanel hovered;

        PickerOverlay(Group hostGroup, Seq<DetectedPanel> candidates, arc.func.Cons<DetectedPanel> onDone){
            this.hostGroup = hostGroup;
            this.candidates = candidates;
            this.onDone = onDone;
            setFillParent(true);
            touchable = Touchable.enabled;

            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(button == KeyCode.mouseRight){
                        onDone.get(null);
                        return true;
                    }
                    if(button == KeyCode.mouseLeft && pointer == 0){
                        Vec2 pos = Core.scene != null
                            ? Core.scene.screenToStageCoordinates(Tmp.v3.set(Core.input.mouseX(), Core.input.mouseY()))
                            : Tmp.v3.set(Core.input.mouseX(), Core.input.mouseY());
                        DetectedPanel hit = findPanelAt(pos.x, pos.y);
                        onDone.get(hit);
                        return true;
                    }
                    return true;
                }
            });
        }

        private @Nullable DetectedPanel findPanelAt(float stageX, float stageY){
            float stageW = Core.graphics != null && Core.graphics.getWidth() > 0 ? Core.graphics.getWidth() : 1280f;
            float stageH = Core.graphics != null && Core.graphics.getHeight() > 0 ? Core.graphics.getHeight() : 720f;
            DetectedPanel best = null;
            float bestArea = Float.POSITIVE_INFINITY;
            Rect r = new Rect();
            for(int i = 0; i < candidates.size; i++){
                DetectedPanel p = candidates.get(i);
                Element t = p.target;
                if(t == null || !t.visible || !t.hasParent()) continue;
                if(!computeVisualBounds(t, stageW, stageH, r)) continue;
                if(stageX >= r.x && stageX <= r.x + r.width && stageY >= r.y && stageY <= r.y + r.height){
                    float area = r.width * r.height;
                    if(area < bestArea){
                        bestArea = area;
                        best = p;
                    }
                }
            }
            return best;
        }

        @Override
        public void act(float delta){
            super.act(delta);
            if(Core.input.keyTap(KeyCode.escape) || Core.input.keyTap(KeyCode.back)){
                onDone.get(null);
                return;
            }
            hovered = findPanelAt(Core.input.mouseX(), Core.input.mouseY());
        }

        @Override
        public void draw(){
            // Subtle dim scrim over the viewport while picking
            Draw.color(0f, 0f, 0f, 0.28f * parentAlpha);
            Fill.crect(x, y, width, height);

            float stageW = Core.graphics != null && Core.graphics.getWidth() > 0 ? Core.graphics.getWidth() : 1280f;
            float stageH = Core.graphics != null && Core.graphics.getHeight() > 0 ? Core.graphics.getHeight() : 720f;
            float pulse = 0.65f + 0.35f * Mathf.absin(Time.globalTime, 6f, 1f);
            Rect r = new Rect();

            // Highlight all candidate mod panels subtly, and strongly highlight the hovered one.
            for(int i = 0; i < candidates.size; i++){
                DetectedPanel p = candidates.get(i);
                Element t = p.target;
                if(t == null || !t.visible || !t.hasParent()) continue;
                if(!computeVisualBounds(t, stageW, stageH, r)) continue;
                boolean isHov = p == hovered;

                Draw.color(isHov ? Pal.accent : Color.white, (isHov ? 0.22f : 0.08f) * parentAlpha);
                Fill.crect(r.x, r.y, r.width, r.height);
                Draw.color(isHov ? Pal.accent : Color.lightGray, (isHov ? pulse : 0.55f) * parentAlpha);
                Lines.stroke(Scl.scl(isHov ? 2.4f : 1.2f));
                Lines.rect(r.x, r.y, r.width, r.height);

                if(isHov && Fonts.outline != null){
                    Fonts.outline.setColor(Pal.accent);
                    Fonts.outline.draw(p.title, r.x + r.width * 0.5f, r.y + r.height + Scl.scl(18f), 0f, Align.center, false);
                    Fonts.outline.setColor(Color.white);
                }
            }

            // Top instruction banner
            if(Fonts.outline != null){
                String msg = Core.bundle != null
                    ? Core.bundle.get("sidebar.modhud.pick.banner", "Click a highlighted mod HUD panel to dock it into the sidebar (Right-click / Esc to cancel)")
                    : "Click a highlighted mod HUD panel to dock it into the sidebar (Right-click / Esc to cancel)";
                float bw = Math.min(width - Scl.scl(40f), Scl.scl(620f));
                float bh = Scl.scl(36f);
                float bx = x + (width - bw) * 0.5f;
                float by = y + height - bh - Scl.scl(22f);
                Draw.color(0.05f, 0.05f, 0.05f, 0.90f * parentAlpha);
                Fill.crect(bx, by, bw, bh);
                Draw.color(Pal.accent, 0.85f * parentAlpha);
                Lines.stroke(Scl.scl(1.5f));
                Lines.rect(bx, by, bw, bh);
                Fonts.outline.setColor(Color.white);
                Fonts.outline.draw(msg, bx + bw * 0.5f, by + bh * 0.5f + Fonts.outline.getCapHeight() * 0.5f, 0f, Align.center, false);
            }
            Draw.reset();
        }
    }
}
