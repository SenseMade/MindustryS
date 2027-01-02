package mindustry.launcher;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

/**
 * Persisted configuration for {@link MultiCoreLauncher}.
 */
public final class LauncherConfig{
    public String mode = "steam";
    public String steamDir = "";
    public String githubRepo = "SenseMade/MindustryS";
    public String installedTag = "";
    public String localJarPath = "";
    public boolean preferPCores = true;
    public String cachedCpuId = "";
    public String cachedPCoreMask = null;
    public boolean autoLaunch = true;
    public boolean firstRun = true;
    public boolean useSteamSavesWithoutSteam = false;
    public String language = "";

    public boolean isSteamMode(){
        return "steam".equalsIgnoreCase(mode);
    }

    public String targetAssetName(){
        return isSteamMode() ? "Mindustry-steam.jar" : "Mindustry.jar";
    }

    public Path cachedGameJar(Path dataDir){
        return dataDir.resolve(targetAssetName());
    }

    public static Path defaultDataDir(){
        return resolveDataDir("MindustryMultiCore");
    }

    public static Path localTestDataDir(){
        return resolveDataDir("MindustryLocalTest");
    }

    private static Path resolveDataDir(String folderName){
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if(os.contains("win")){
            String localAppData = System.getenv("LOCALAPPDATA");
            if(localAppData != null && !localAppData.trim().isEmpty()){
                return Paths.get(localAppData, folderName);
            }
            return Paths.get(System.getProperty("user.home", "."), "AppData", "Local", folderName);
        }
        if(os.contains("mac")){
            return Paths.get(System.getProperty("user.home", "."), "Library", "Application Support", folderName);
        }
        String xdg = System.getenv("XDG_DATA_HOME");
        if(xdg != null && !xdg.trim().isEmpty()){
            return Paths.get(xdg, folderName);
        }
        return Paths.get(System.getProperty("user.home", "."), ".local", "share", folderName);
    }

    public static LauncherConfig load(Path file){
        LauncherConfig cfg = new LauncherConfig();
        if(file == null || !Files.isRegularFile(file)){
            return cfg;
        }
        Properties props = new Properties();
        try(Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)){
            props.load(reader);
            cfg.firstRun = Boolean.parseBoolean(props.getProperty("firstRun", "false"));
            cfg.mode = props.getProperty("mode", cfg.mode);
            cfg.steamDir = props.getProperty("steamDir", "");
            cfg.githubRepo = props.getProperty("githubRepo", "");
            cfg.installedTag = props.getProperty("installedTag", "");
            cfg.localJarPath = props.getProperty("localJarPath", "");
            cfg.preferPCores = Boolean.parseBoolean(props.getProperty("preferPCores", "true"));
            cfg.cachedCpuId = props.getProperty("cachedCpuId", "");
            cfg.cachedPCoreMask = props.containsKey("cachedPCoreMask") ? props.getProperty("cachedPCoreMask", "") : null;
            cfg.autoLaunch = Boolean.parseBoolean(props.getProperty("autoLaunch", "true"));
            cfg.useSteamSavesWithoutSteam = Boolean.parseBoolean(props.getProperty("useSteamSavesWithoutSteam", "false"));
            cfg.language = props.getProperty("language", "");
        }catch(IOException ignored){
        }
        return cfg;
    }

    public void save(Path file) throws IOException{
        if(file == null) return;
        Path parent = file.getParent();
        if(parent != null){
            Files.createDirectories(parent);
        }
        Properties props = new Properties();
        props.setProperty("mode", nonNull(mode));
        props.setProperty("steamDir", nonNull(steamDir));
        props.setProperty("githubRepo", nonNull(githubRepo));
        props.setProperty("installedTag", nonNull(installedTag));
        props.setProperty("localJarPath", nonNull(localJarPath));
        props.setProperty("preferPCores", Boolean.toString(preferPCores));
        props.setProperty("cachedCpuId", nonNull(cachedCpuId));
        if(cachedPCoreMask != null){
            props.setProperty("cachedPCoreMask", cachedPCoreMask);
        }
        props.setProperty("autoLaunch", Boolean.toString(autoLaunch));
        props.setProperty("firstRun", Boolean.toString(firstRun));
        props.setProperty("useSteamSavesWithoutSteam", Boolean.toString(useSteamSavesWithoutSteam));
        props.setProperty("language", nonNull(language));
        try(Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)){
            props.store(writer, "Mindustry Multi-Core Launcher Configuration");
        }
    }

    private static String nonNull(String s){
        return s == null ? "" : s;
    }
}
