package mindustry.ui.sidebar;

import arc.*;
import arc.func.*;
import arc.scene.style.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.gen.*;
import mindustry.core.*;

/**
 * Global registry, user preference storage, and crash-isolation layer for the MindustryS Sidebar Tool API.
 * Safe to call from both Java and JavaScript mods at any time during mod init or gameplay,
 * even when the Left Sidebar is currently disabled in settings.
 */
public final class SidebarTools{
    public static final String ID_CHAT = "mindustrys.chat";
    public static final String ID_ALERTS = "mindustrys.alerts";
    public static final String ID_CONSOLE = "mindustrys.console";
    public static final String ID_STICKERS = "mindustrys.stickers";
    public static final String ID_SNAPSHOTS = "mindustrys.snapshots";
    public static final String ID_SCHEMATICS = "mindustrys.schematics";
    public static final String ID_TEMP_INFO = "mindustrys.tempinfo";

    public static final int MAX_VISIBLE_TOOL_PILLS = 5;

    private static final String KEY_ORDER = "qol.sidebartools.order";
    private static final String KEY_HIDDEN = "qol.sidebartools.hidden";
    private static final String KEY_PILLS_DISABLED = "qol.sidebartools.pillsdisabled";

    private static final Seq<ToolRecord> records = new Seq<>();
    private static final ObjectMap<String, ToolRecord> byId = new ObjectMap<>();
    private static final Seq<String> customOrder = new Seq<>();
    private static final ObjectSet<String> hiddenIds = new ObjectSet<>();
    private static final ObjectSet<String> disabledPillIds = new ObjectSet<>();
    private static final Seq<Runnable> listeners = new Seq<>();
    private static boolean prefsLoaded = false;

    /** Internal runtime record combining a registered tool with its crash-isolation state. */
    public static final class ToolRecord{
        public final SidebarTool tool;
        public boolean faulted;
        public @Nullable String faultStage;
        public @Nullable Throwable lastError;
        public boolean faultLogged;

        ToolRecord(SidebarTool tool){
            this.tool = tool;
        }

        public void recordFault(String stage, Throwable error){
            this.faulted = true;
            this.faultStage = stage;
            this.lastError = error;
            if(!faultLogged){
                faultLogged = true;
                Log.err("[SidebarTools] Tool '@' failed during @", tool.id, stage);
                Log.err(error);
            }
        }

        public void clearFault(){
            this.faulted = false;
            this.faultStage = null;
            this.lastError = null;
            this.faultLogged = false;
        }
    }

    /** Resolved collapsed-edge status pill ready for rendering in {@link CollapsedHudPanel}. */
    public static final class ResolvedPill{
        public final SidebarTool tool;
        public final SidebarToolPill pill;

        public ResolvedPill(SidebarTool tool, SidebarToolPill pill){
            this.tool = tool;
            this.pill = pill;
        }
    }

    private SidebarTools(){}

    /** Registers a {@link SidebarTool} (or replaces an existing tool with the same ID). */
    public static SidebarTool register(SidebarTool tool){
        if(tool == null) throw new IllegalArgumentException("SidebarTool must not be null.");
        ensurePrefsLoaded();
        if(!tool.builtIn && tool.iconSupplier == null && (tool.icon == null || tool.icon == Icon.info)){
            var modIcon = ModHudMerger.resolveModIconForTool(tool);
            if(modIcon != null){
                tool.icon = modIcon;
                tool.preserveIconColor = true;
            }
        }
        ToolRecord existing = byId.get(tool.id);
        if(existing != null){
            records.remove(existing, true);
        }
        ToolRecord rec = new ToolRecord(tool);
        records.add(rec);
        byId.put(tool.id, rec);
        notifyChanged();
        return tool;
    }

    /** Shorthand for Java and JavaScript mods to register a drawer tool in one call. */
    public static SidebarTool register(String id, String title, @Nullable Drawable icon, Cons2<Table, SidebarToolContext> pageBuilder){
        return register(new SidebarTool(id, title, icon, pageBuilder));
    }

    /** Unregisters a tool by ID. Built-in core tools cannot be unregistered externally. */
    public static boolean unregister(String id){
        if(id == null) return false;
        ToolRecord rec = byId.get(id);
        if(rec == null || rec.tool.core) return false;
        byId.remove(id);
        records.remove(rec, true);
        notifyChanged();
        return true;
    }

    public static @Nullable SidebarTool get(@Nullable String id){
        if(id == null) return null;
        ToolRecord rec = byId.get(id);
        return rec != null ? rec.tool : null;
    }

    public static @Nullable ToolRecord getRecord(@Nullable String id){
        return id == null ? null : byId.get(id);
    }

    public static boolean isRegistered(@Nullable String id){
        return id != null && byId.containsKey(id);
    }

    /** Returns all registered tools sorted by user custom order, then built-in flag, then default priority. */
    public static Seq<SidebarTool> all(){
        ensurePrefsLoaded();
        Seq<SidebarTool> out = new Seq<>(records.size);
        for(int i = 0; i < records.size; i++){
            out.add(records.get(i).tool);
        }
        sortTools(out);
        return out;
    }

    /** Returns all registered records in display order. */
    public static Seq<ToolRecord> allRecords(){
        ensurePrefsLoaded();
        Seq<ToolRecord> out = new Seq<>(records.size);
        for(int i = 0; i < records.size; i++){
            out.add(records.get(i));
        }
        out.sort((a, b) -> compareTools(a.tool, b.tool));
        return out;
    }

    private static void sortTools(Seq<SidebarTool> list){
        list.sort(SidebarTools::compareTools);
    }

    private static int compareTools(SidebarTool a, SidebarTool b){
        int ia = customOrder.indexOf(a.id);
        int ib = customOrder.indexOf(b.id);
        if(ia >= 0 && ib >= 0) return Integer.compare(ia, ib);
        if(ia >= 0) return -1;
        if(ib >= 0) return 1;
        if(a.builtIn != b.builtIn) return a.builtIn ? -1 : 1;
        int ord = Integer.compare(a.order, b.order);
        if(ord != 0) return ord;
        return a.id.compareTo(b.id);
    }

    // ---- User preferences (order, visibility, pill toggles) ----

    public static boolean isHiddenByUser(@Nullable String id){
        if(id == null) return false;
        ensurePrefsLoaded();
        ToolRecord rec = byId.get(id);
        if(rec != null && rec.tool.core) return false;
        if(ID_CHAT.equals(id) || ID_ALERTS.equals(id)) return false;
        return hiddenIds.contains(id);
    }

    public static void setHiddenByUser(String id, boolean hidden){
        if(id == null) return;
        ensurePrefsLoaded();
        ToolRecord rec = byId.get(id);
        if((rec != null && rec.tool.core) || ID_CHAT.equals(id) || ID_ALERTS.equals(id)){
            return;
        }
        boolean changed = hidden ? hiddenIds.add(id) : hiddenIds.remove(id);
        if(changed){
            saveHiddenPrefs();
            notifyChanged();
        }
    }

    public static boolean isPillEnabledByUser(@Nullable String id){
        if(id == null) return false;
        ensurePrefsLoaded();
        return !disabledPillIds.contains(id);
    }

    public static void setPillEnabledByUser(String id, boolean enabled){
        if(id == null) return;
        ensurePrefsLoaded();
        boolean changed = enabled ? disabledPillIds.remove(id) : disabledPillIds.add(id);
        if(changed){
            savePillPrefs();
            notifyChanged();
        }
    }

    /** Moves a tool up (-1) or down (+1) in the user's custom rail order. */
    public static boolean moveTool(String id, int delta){
        if(id == null || delta == 0) return false;
        ensurePrefsLoaded();
        Seq<SidebarTool> ordered = all();
        int idx = -1;
        for(int i = 0; i < ordered.size; i++){
            if(ordered.get(i).id.equals(id)){
                idx = i;
                break;
            }
        }
        return idx >= 0 && reorderTool(id, idx + delta);
    }

    /** Moves a tool directly to {@code targetIndex} in the user's custom rail order (used by drag-to-reorder). */
    public static boolean reorderTool(String id, int targetIndex){
        if(id == null) return false;
        ensurePrefsLoaded();
        Seq<SidebarTool> ordered = all();
        int idx = -1;
        for(int i = 0; i < ordered.size; i++){
            if(ordered.get(i).id.equals(id)){
                idx = i;
                break;
            }
        }
        if(idx < 0) return false;
        int clamped = arc.math.Mathf.clamp(targetIndex, 0, ordered.size - 1);
        if(clamped == idx) return false;
        SidebarTool moved = ordered.remove(idx);
        ordered.insert(clamped, moved);
        customOrder.clear();
        for(int i = 0; i < ordered.size; i++){
            customOrder.add(ordered.get(i).id);
        }
        saveOrderPrefs();
        notifyChanged();
        return true;
    }

    /**
     * Reorders a top-rail ({@code showInRail == true}) tool to {@code targetRailIndex} among top-rail tools only,
     * keeping non-rail tools (such as Schematics) cleanly outside the top-rail slot indices.
     */
    public static boolean reorderRailTool(String id, int targetRailIndex){
        if(id == null) return false;
        ensurePrefsLoaded();
        Seq<SidebarTool> ordered = all();
        Seq<SidebarTool> railTools = new Seq<>(ordered.size);
        Seq<SidebarTool> nonRailTools = new Seq<>();
        for(int i = 0; i < ordered.size; i++){
            SidebarTool t = ordered.get(i);
            if(t.showInRail) railTools.add(t);
            else nonRailTools.add(t);
        }
        int idx = -1;
        for(int i = 0; i < railTools.size; i++){
            if(railTools.get(i).id.equals(id)){
                idx = i;
                break;
            }
        }
        if(idx < 0) return false;
        int clamped = arc.math.Mathf.clamp(targetRailIndex, 0, railTools.size - 1);
        if(clamped == idx) return false;
        SidebarTool moved = railTools.remove(idx);
        railTools.insert(clamped, moved);
        customOrder.clear();
        for(int i = 0; i < railTools.size; i++) customOrder.add(railTools.get(i).id);
        for(int i = 0; i < nonRailTools.size; i++) customOrder.add(nonRailTools.get(i).id);
        saveOrderPrefs();
        notifyChanged();
        return true;
    }

    /** Resets tool ordering, hidden overrides, and collapsed pill toggles back to defaults. */
    public static void resetUserPreferences(){
        ensurePrefsLoaded();
        customOrder.clear();
        hiddenIds.clear();
        disabledPillIds.clear();
        saveOrderPrefs();
        saveHiddenPrefs();
        savePillPrefs();
        notifyChanged();
    }

    /**
     * @return true if the Left Sidebar is active AND currently hosting Console.
     * When the user hides Console from the sidebar, this returns false so vanilla Console (F8) resumes.
     */
    public static boolean isConsoleHostedInSidebar(){
        return ForkQoL.isLeftSidebarActive() && !isHiddenByUser(ID_CONSOLE);
    }

    // ---- Crash-isolated execution helpers ----

    public static boolean isToolCurrentlyVisible(ToolRecord rec){
        if(rec == null) return false;
        if(isHiddenByUser(rec.tool.id)) return false;
        if(rec.faulted) return true; // Keep faulted tab visible so the user sees the isolated error card & Disable button
        if(rec.tool.visibleCondition == null) return true;
        return callIsolated(rec, "visible", rec.tool.visibleCondition::get, false);
    }

    public static boolean runIsolated(ToolRecord rec, String stage, Runnable action){
        if(rec == null || action == null) return false;
        try{
            action.run();
            return true;
        }catch(Throwable t){
            rec.recordFault(stage, t);
            notifyChanged();
            return false;
        }
    }

    public static <T> T callIsolated(ToolRecord rec, String stage, Prov<T> fn, T fallback){
        if(rec == null || fn == null) return fallback;
        try{
            return fn.get();
        }catch(Throwable t){
            rec.recordFault(stage, t);
            notifyChanged();
            return fallback;
        }
    }

    public static void retryTool(String id){
        ToolRecord rec = byId.get(id);
        if(rec == null) return;
        rec.clearFault();
        notifyChanged();
    }

    /** Collects up to {@link #MAX_VISIBLE_TOOL_PILLS} active collapsed-edge pills in display order. */
    public static void collectActivePills(Seq<ResolvedPill> out){
        out.clear();
        Seq<ToolRecord> ordered = allRecords();
        for(int i = 0; i < ordered.size && out.size < MAX_VISIBLE_TOOL_PILLS; i++){
            ToolRecord rec = ordered.get(i);
            if(rec.faulted || rec.tool.pillProvider == null) continue;
            if(isHiddenByUser(rec.tool.id) || !isPillEnabledByUser(rec.tool.id)) continue;
            if(rec.tool.visibleCondition != null && !callIsolated(rec, "visible", rec.tool.visibleCondition::get, false)) continue;

            SidebarToolPill pill = callIsolated(rec, "pill", rec.tool.pillProvider, null);
            if(pill != null && pill.isDisplayable()){
                out.add(new ResolvedPill(rec.tool, pill));
            }
        }
    }

    // ---- Listener & test lifecycle ----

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

    /** Clears external (non-built-in) tools and reloads preferences (primarily for unit tests). */
    public static void clearExternalForTests(){
        for(int i = records.size - 1; i >= 0; i--){
            ToolRecord rec = records.get(i);
            if(!rec.tool.builtIn){
                byId.remove(rec.tool.id);
                records.remove(i);
            }else{
                rec.clearFault();
            }
        }
        resetUserPreferences();
    }

    /** Resets the entire registry including built-ins (for isolated headless tests). */
    public static void resetAllForTests(){
        records.clear();
        byId.clear();
        customOrder.clear();
        hiddenIds.clear();
        disabledPillIds.clear();
        prefsLoaded = false;
    }

    @SuppressWarnings("unchecked")
    private static void ensurePrefsLoaded(){
        if(prefsLoaded) return;
        prefsLoaded = true;
        if(Core.settings == null) return;

        Seq<String> savedOrder = Core.settings.getJson(KEY_ORDER, Seq.class, String.class, Seq::new);
        if(savedOrder != null){
            ObjectSet<String> seen = new ObjectSet<>();
            for(int i = 0; i < savedOrder.size; i++){
                String s = savedOrder.get(i);
                if(s != null && !s.isEmpty() && seen.add(s)){
                    customOrder.add(s);
                }
            }
        }

        Seq<String> savedHidden = Core.settings.getJson(KEY_HIDDEN, Seq.class, String.class, Seq::new);
        if(savedHidden != null){
            for(int i = 0; i < savedHidden.size; i++){
                String s = savedHidden.get(i);
                if(s != null && !s.isEmpty() && !ID_CHAT.equals(s) && !ID_ALERTS.equals(s)){
                    hiddenIds.add(s);
                }
            }
        }

        Seq<String> savedPills = Core.settings.getJson(KEY_PILLS_DISABLED, Seq.class, String.class, Seq::new);
        if(savedPills != null){
            for(int i = 0; i < savedPills.size; i++){
                String s = savedPills.get(i);
                if(s != null && !s.isEmpty()){
                    disabledPillIds.add(s);
                }
            }
        }
    }

    private static void saveOrderPrefs(){
        if(Core.settings == null) return;
        Core.settings.putJson(KEY_ORDER, String.class, customOrder);
    }

    private static void saveHiddenPrefs(){
        if(Core.settings == null) return;
        Seq<String> list = new Seq<>(hiddenIds.size);
        for(String s : hiddenIds){
            list.add(s);
        }
        Core.settings.putJson(KEY_HIDDEN, String.class, list);
    }

    private static void savePillPrefs(){
        if(Core.settings == null) return;
        Seq<String> list = new Seq<>(disabledPillIds.size);
        for(String s : disabledPillIds){
            list.add(s);
        }
        Core.settings.putJson(KEY_PILLS_DISABLED, String.class, list);
    }
}
