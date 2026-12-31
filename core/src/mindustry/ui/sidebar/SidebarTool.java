package mindustry.ui.sidebar;

import arc.*;
import arc.func.*;
import arc.scene.style.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.gen.*;

/**
 * Descriptor for a tool registered in the MindustryS Left Command Sidebar.
 * Used identically by all built-in sidebar tabs and by external Java/JavaScript mods.
 */
public class SidebarTool{
    public final String id;
    public String title;
    public @Nullable String titleKey;
    public @Nullable Prov<String> titleSupplier;
    public @Nullable Prov<String> headerTitleSupplier;
    public Drawable icon = Icon.info;
    public @Nullable Prov<Drawable> iconSupplier;
    public boolean preserveIconColor = false;
    public int order = 100;
    public boolean builtIn = false;
    public boolean core = false;
    public boolean showInRail = true;
    public @Nullable String sourceLabel;

    /** Required: populates the drawer page container when this tool is built. */
    public @Nullable Cons2<Table, SidebarToolContext> pageBuilder;
    /** Optional: populates compact action buttons in the top-right of the drawer header when active. */
    public @Nullable Cons2<Table, SidebarToolContext> headerActionsBuilder;

    /** Optional: dynamic visibility predicate (e.g. only when Console setting or Sandbox is enabled). */
    public @Nullable Boolp visibleCondition;
    /** Optional: live numeric badge count shown on the rail icon (0 hides badge). */
    public @Nullable Intp badgeCount;
    /** Optional: true to render the rail badge in pulsing critical red. */
    public @Nullable Boolp badgeCritical;
    /** Optional: supplies a structured compact status pill shown on the left edge when collapsed. */
    public @Nullable Prov<SidebarToolPill> pillProvider;

    /** Optional lifecycle hooks. */
    public @Nullable Cons<SidebarToolContext> onReveal;
    public @Nullable Cons<SidebarToolContext> onHide;
    public @Nullable Cons2<Boolean, SidebarToolContext> onUpdate;
    public @Nullable Cons<SidebarToolContext> onWorldLoad;
    public @Nullable Cons<SidebarToolContext> onReset;
    public @Nullable Runnable onDrawerReady;

    /** Optional keyboard/input/interaction hooks (used by Chat, Console, Schematics, or searchable mod tools). */
    public @Nullable Boolp typeableCondition;
    public @Nullable Cons<SidebarToolContext> onFocusInput;
    public @Nullable Boolp inputFocusedCheck;
    public @Nullable Cons<SidebarToolContext> onBlurInput;
    public @Nullable Boolp escapeHandler;
    public @Nullable Boolp keepOpenCondition;
    public @Nullable Boolp railDropHintCondition;

    public SidebarTool(String id){
        if(id == null || id.trim().isEmpty()){
            throw new IllegalArgumentException("SidebarTool id must not be blank.");
        }
        this.id = id.trim();
        this.title = this.id;
    }

    public SidebarTool(String id, String title, @Nullable Drawable icon, Cons2<Table, SidebarToolContext> pageBuilder){
        this(id);
        if(title != null && !title.isEmpty()) this.title = title;
        if(icon != null) this.icon = icon;
        this.pageBuilder = pageBuilder;
    }

    public SidebarTool title(String title){
        if(title != null && !title.isEmpty()) this.title = title;
        return this;
    }

    public SidebarTool titleKey(@Nullable String bundleKey, String fallback){
        this.titleKey = bundleKey;
        if(fallback != null && !fallback.isEmpty()) this.title = fallback;
        return this;
    }

    public SidebarTool titleSupplier(@Nullable Prov<String> supplier){
        this.titleSupplier = supplier;
        return this;
    }

    public SidebarTool headerTitleSupplier(@Nullable Prov<String> supplier){
        this.headerTitleSupplier = supplier;
        return this;
    }

    public SidebarTool icon(@Nullable Drawable icon){
        if(icon != null) this.icon = icon;
        return this;
    }

    public SidebarTool iconSupplier(@Nullable Prov<Drawable> supplier){
        this.iconSupplier = supplier;
        return this;
    }

    public SidebarTool preserveIconColor(boolean preserve){
        this.preserveIconColor = preserve;
        return this;
    }

    public SidebarTool order(int order){
        this.order = order;
        return this;
    }

    public SidebarTool source(@Nullable String label){
        this.sourceLabel = label;
        return this;
    }

    public SidebarTool page(Cons2<Table, SidebarToolContext> builder){
        this.pageBuilder = builder;
        return this;
    }

    public SidebarTool headerActions(@Nullable Cons2<Table, SidebarToolContext> builder){
        this.headerActionsBuilder = builder;
        return this;
    }

    public SidebarTool visible(@Nullable Boolp cond){
        this.visibleCondition = cond;
        return this;
    }

    public SidebarTool badge(@Nullable Intp count){
        this.badgeCount = count;
        return this;
    }

    public SidebarTool badge(@Nullable Intp count, @Nullable Boolp critical){
        this.badgeCount = count;
        this.badgeCritical = critical;
        return this;
    }

    public SidebarTool pill(@Nullable Prov<SidebarToolPill> provider){
        this.pillProvider = provider;
        return this;
    }

    public SidebarTool onReveal(@Nullable Cons<SidebarToolContext> callback){
        this.onReveal = callback;
        return this;
    }

    public SidebarTool onHide(@Nullable Cons<SidebarToolContext> callback){
        this.onHide = callback;
        return this;
    }

    public SidebarTool onUpdate(@Nullable Cons2<Boolean, SidebarToolContext> callback){
        this.onUpdate = callback;
        return this;
    }

    public SidebarTool onWorldLoad(@Nullable Cons<SidebarToolContext> callback){
        this.onWorldLoad = callback;
        return this;
    }

    public SidebarTool onReset(@Nullable Cons<SidebarToolContext> callback){
        this.onReset = callback;
        return this;
    }

    public SidebarTool onFocusInput(@Nullable Boolp typeable, @Nullable Cons<SidebarToolContext> focus,
                                    @Nullable Boolp isFocused, @Nullable Cons<SidebarToolContext> blur){
        this.typeableCondition = typeable;
        this.onFocusInput = focus;
        this.inputFocusedCheck = isFocused;
        this.onBlurInput = blur;
        return this;
    }

    public SidebarTool onEscape(@Nullable Boolp handler){
        this.escapeHandler = handler;
        return this;
    }

    public SidebarTool keepOpen(@Nullable Boolp cond){
        this.keepOpenCondition = cond;
        return this;
    }

    public boolean supportsPill(){
        return pillProvider != null;
    }

    public Drawable resolveIcon(){
        if(iconSupplier != null){
            Drawable d = iconSupplier.get();
            if(d != null) return d;
        }
        return icon != null ? icon : Icon.info;
    }

    public String resolveTitle(){
        if(titleSupplier != null){
            String s = titleSupplier.get();
            if(s != null && !s.isEmpty()) return s;
        }
        if(titleKey != null && Core.bundle != null && Core.bundle.has(titleKey)){
            return Core.bundle.get(titleKey);
        }
        return title != null ? title : id;
    }

    /** Resolves the title shown in the drawer header nameplate (may differ from {@link #resolveTitle()} for dynamic views). */
    public String resolveHeaderTitle(){
        if(headerTitleSupplier != null){
            String s = headerTitleSupplier.get();
            if(s != null && !s.isEmpty()) return s;
        }
        return resolveTitle();
    }

    public String resolveSourceLabel(){
        if(sourceLabel != null && !sourceLabel.isEmpty()) return sourceLabel;
        if(core) return Core.bundle != null ? Core.bundle.get("sidebar.tools.source.core", "Core") : "Core";
        if(builtIn) return Core.bundle != null ? Core.bundle.get("sidebar.tools.source.builtin", "Built-in") : "Built-in";
        return Core.bundle != null ? Core.bundle.get("sidebar.tools.source.mod", "Mod") : "Mod";
    }
}
