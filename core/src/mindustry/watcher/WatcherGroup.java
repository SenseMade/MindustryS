package mindustry.watcher;

import arc.struct.*;
import arc.util.*;
import arc.util.serialization.*;

/**
 * First-class collapsible group for organizing Watchers with a non-destructive master ON/OFF gate.
 * Turning a group OFF silences all watchers in that group without erasing their individual
 * enabled/default states, so turning the group back ON restores them intact.
 */
public final class WatcherGroup{
    public static final String SETTINGS_KEY = "qol.watchergroups";

    public static final String ID_BUILTIN = "builtin";
    public static final String ID_CUSTOM = "custom";
    public static final String ID_SYSTEM = "system";

    public String id = ID_CUSTOM;
    public String name = "Custom";
    public boolean builtInGroup = false;
    public boolean enabled = true;
    public boolean collapsed = false;

    public WatcherGroup(){}

    public WatcherGroup(String id, String name, boolean builtInGroup, boolean enabled, boolean collapsed){
        this.id = id;
        this.name = name;
        this.builtInGroup = builtInGroup;
        this.enabled = enabled;
        this.collapsed = collapsed;
    }

    public String localizedName(){
        if(ID_BUILTIN.equals(id)) return arc.Core.bundle != null ? arc.Core.bundle.get("watcher.group.builtin", "Built-in") : "Built-in";
        if(ID_CUSTOM.equals(id)) return arc.Core.bundle != null ? arc.Core.bundle.get("watcher.group.custom", "Custom") : "Custom";
        if(ID_SYSTEM.equals(id)) return arc.Core.bundle != null ? arc.Core.bundle.get("watcher.group.system", "System") : "System";
        return name != null ? name : "";
    }

    public static void ensureDefaultGroups(Seq<WatcherGroup> groups){
        ensureFixed(groups, ID_BUILTIN, "Built-in", true, false, 0);
        ensureFixed(groups, ID_CUSTOM, "Custom", true, false, 1);
        ensureFixed(groups, ID_SYSTEM, "System", true, true, -1);
    }

    private static void ensureFixed(Seq<WatcherGroup> groups, String id, String defaultName, boolean defaultEnabled, boolean defaultCollapsed, int preferredIndex){
        for(int i = 0; i < groups.size; i++){
            WatcherGroup g = groups.get(i);
            if(g != null && id.equals(g.id)){
                g.builtInGroup = true;
                if(g.name == null || g.name.trim().isEmpty()) g.name = defaultName;
                return;
            }
        }
        WatcherGroup created = new WatcherGroup(id, defaultName, true, defaultEnabled, defaultCollapsed);
        if(preferredIndex >= 0 && preferredIndex <= groups.size){
            groups.insert(preferredIndex, created);
        }else{
            groups.add(created);
        }
    }

    public static @Nullable WatcherGroup findById(Seq<WatcherGroup> groups, @Nullable String id){
        if(id == null || id.isEmpty()) return null;
        for(int i = 0; i < groups.size; i++){
            WatcherGroup g = groups.get(i);
            if(g != null && id.equals(g.id)) return g;
        }
        return null;
    }

    public static String toJson(Seq<WatcherGroup> groups){
        JsonValue root = new JsonValue(JsonValue.ValueType.array);
        for(int i = 0; i < groups.size; i++){
            WatcherGroup g = groups.get(i);
            if(g == null || g.id == null || g.id.isEmpty()) continue;
            JsonValue obj = new JsonValue(JsonValue.ValueType.object);
            obj.addChild("id", new JsonValue(g.id));
            obj.addChild("name", new JsonValue(g.name != null ? g.name : g.id));
            obj.addChild("builtInGroup", new JsonValue(g.builtInGroup));
            obj.addChild("enabled", new JsonValue(g.enabled));
            obj.addChild("collapsed", new JsonValue(g.collapsed));
            root.addChild(obj);
        }
        return root.toJson(JsonWriter.OutputType.minimal);
    }

    public static Seq<WatcherGroup> fromJson(@Nullable String json){
        Seq<WatcherGroup> out = new Seq<>();
        if(json != null && !json.trim().isEmpty()){
            try{
                JsonValue arr = new JsonReader().parse(json);
                if(arr != null && arr.isArray()){
                    for(JsonValue v = arr.child; v != null; v = v.next){
                        if(!v.isObject()) continue;
                        String id = v.getString("id", "").trim();
                        if(id.isEmpty() || findById(out, id) != null) continue;
                        String name = v.getString("name", id).trim();
                        boolean builtIn = v.getBoolean("builtInGroup", ID_BUILTIN.equals(id) || ID_CUSTOM.equals(id) || ID_SYSTEM.equals(id));
                        boolean enabled = v.getBoolean("enabled", true);
                        boolean collapsed = v.getBoolean("collapsed", ID_SYSTEM.equals(id));
                        out.add(new WatcherGroup(id, name.isEmpty() ? id : name, builtIn, enabled, collapsed));
                    }
                }
            }catch(Throwable ignored){
            }
        }
        ensureDefaultGroups(out);
        return out;
    }
}
