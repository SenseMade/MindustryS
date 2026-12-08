package mindustry.mod;

import arc.*;
import arc.struct.*;
import arc.util.*;

import java.util.*;

/**
 * Isolated per-mod configuration and extensible incompatible-mod registry for the Multi-Core Fork.
 * Stores enabled/failed states under {@code fork-mod-<name>-*} keys so vanilla Steam's
 * {@code mod-<name>-*} settings remain untouched even when sharing the same {@code saves/} folder.
 */
public final class ForkModConfig{
    private static final String DEFAULT_REASON_CORE_OVERRIDE =
        "Replaces core engine classes (e.g. Renderer), conflicting with Multi-Core & GPU Instancing.";

    private static final ObjectMap<String, String> incompatibleMods = new ObjectMap<>();
    private static final ObjectMap<String, String> incompatibleMainPrefixes = new ObjectMap<>();
    private static final ObjectSet<String> defaultDisabledMods = ObjectSet.with("mindustry-qol");

    static{
        registerIncompatible("mindustryx", DEFAULT_REASON_CORE_OVERRIDE);
        registerIncompatibleMainPrefix("mindustryX.", DEFAULT_REASON_CORE_OVERRIDE);
    }

    private ForkModConfig(){
    }

    public static String enabledKey(String modName){
        return "fork-mod-" + modName + "-enabled";
    }

    public static String failedKey(String modName){
        return "fork-mod-" + modName + "-failed";
    }

    public static void registerIncompatible(String modId, String reason){
        if(modId == null || modId.isEmpty() || reason == null) return;
        incompatibleMods.put(modId.toLowerCase(Locale.ROOT), reason);
    }

    public static void registerIncompatibleMainPrefix(String prefix, String reason){
        if(prefix == null || prefix.isEmpty() || reason == null) return;
        incompatibleMainPrefixes.put(prefix, reason);
    }

    public static void registerDefaultDisabled(String modId){
        if(modId == null || modId.isEmpty()) return;
        defaultDisabledMods.add(modId.toLowerCase(Locale.ROOT));
    }

    public static @Nullable String incompatibleReason(@Nullable String modName, @Nullable String mainClass){
        if(modName != null){
            String byId = incompatibleMods.get(modName.toLowerCase(Locale.ROOT));
            if(byId != null) return byId;
        }
        if(mainClass != null && !mainClass.isEmpty()){
            for(ObjectMap.Entry<String, String> entry : incompatibleMainPrefixes.entries()){
                if(mainClass.startsWith(entry.key)){
                    return entry.value;
                }
            }
        }
        return null;
    }

    public static boolean isIncompatible(@Nullable String modName, @Nullable String mainClass){
        return incompatibleReason(modName, mainClass) != null;
    }

    public static boolean isDefaultDisabled(@Nullable String modName){
        return modName != null && defaultDisabledMods.contains(modName.toLowerCase(Locale.ROOT));
    }

    public static boolean isEnabled(String modName, @Nullable String mainClass){
        if(isIncompatible(modName, mainClass)) return false;
        if(Core.settings == null) return !isDefaultDisabled(modName);

        String key = enabledKey(modName);
        if(Core.settings.has(key)){
            return Core.settings.getBool(key);
        }
        if(isDefaultDisabled(modName)){
            return false;
        }
        return Core.settings.getBool("mod-" + modName + "-enabled", true);
    }

    public static void setEnabled(String modName, boolean enabled){
        if(Core.settings != null && modName != null){
            Core.settings.put(enabledKey(modName), enabled);
        }
    }

    public static boolean isFailed(String modName){
        return Core.settings != null && modName != null && Core.settings.getBool(failedKey(modName), false);
    }

    public static void setFailed(String modName, boolean failed){
        if(Core.settings != null && modName != null){
            Core.settings.put(failedKey(modName), failed);
        }
    }
}
