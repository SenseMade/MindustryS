package mindustry.launcher;

import javax.swing.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/**
 * Entry point for {@code MindustryS-LocalTest-Launcher.jar}.
 * Resolves only local builds (never GitHub Releases) and stores settings in {@code MindustryLocalTest}.
 */
public final class LocalTestLauncher{
    private LocalTestLauncher(){
    }

    public static void main(String[] args){
        boolean forceConfig = false;
        String modeOverride = null;
        String jarOverride = null;
        if(args != null){
            for(int i = 0; i < args.length; i++){
                String arg = args[i];
                if("--config".equalsIgnoreCase(arg)){
                    forceConfig = true;
                }else if("--steam".equalsIgnoreCase(arg)){
                    modeOverride = "steam";
                }else if("--standalone".equalsIgnoreCase(arg)){
                    modeOverride = "standalone";
                }else if("--jar".equalsIgnoreCase(arg) && i + 1 < args.length){
                    jarOverride = args[++i];
                }
            }
        }

        System.setProperty("sun.java2d.uiScale.enabled", "true");
        System.setProperty("awt.useSystemAAFontSettings", "lcd");
        System.setProperty("swing.aatext", "true");

        Path dataDir = LauncherConfig.localTestDataDir();
        Path configFile = dataDir.resolve("launcher.properties");
        LauncherConfig earlyCfg = LauncherConfig.load(configFile);
        Path earlySteam = (earlyCfg.steamDir != null && !earlyCfg.steamDir.trim().isEmpty())
            ? Paths.get(earlyCfg.steamDir.trim())
            : SteamLocator.detectSteamMindustryDir().orElse(null);
        if(GameProcessLauncher.tryRelaunchOnModernJava(LocalTestLauncher.class, earlySteam, args)){
            return;
        }

        try{
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        }catch(Exception ignored){
        }

        SteamHandoffManager.recoverPendingHandoff(dataDir);
        Path launcherDir = resolveLauncherDir();

        LauncherConfig config = earlyCfg;
        config.githubRepo = "";
        if(modeOverride != null){
            config.mode = modeOverride;
        }
        if(jarOverride != null && !jarOverride.trim().isEmpty()){
            config.localJarPath = jarOverride.trim();
        }

        boolean steamUpdated = false;
        Path currentSteamPath = (config.steamDir != null && !config.steamDir.trim().isEmpty())
            ? Paths.get(config.steamDir.trim()) : null;
        if(!SteamLocator.hasSteamMindustryJson(currentSteamPath)){
            LauncherConfig mainConfig = LauncherConfig.load(LauncherConfig.defaultDataDir().resolve("launcher.properties"));
            Path mainSteamPath = (mainConfig.steamDir != null && !mainConfig.steamDir.trim().isEmpty())
                ? Paths.get(mainConfig.steamDir.trim()) : null;
            if(SteamLocator.hasSteamMindustryJson(mainSteamPath)){
                config.steamDir = mainSteamPath.toAbsolutePath().normalize().toString();
                steamUpdated = true;
            }else{
                Optional<Path> detectedSteam = SteamLocator.detectSteamMindustryDir();
                if(detectedSteam.isPresent()){
                    config.steamDir = detectedSteam.get().toAbsolutePath().normalize().toString();
                    steamUpdated = true;
                }
            }
        }

        if(steamUpdated && modeOverride == null){
            Path resolved = Paths.get(config.steamDir.trim());
            if(SteamLocator.hasSteamMindustryJson(resolved)){
                config.mode = "steam";
            }else if(config.firstRun){
                config.mode = "standalone";
            }
        }else if(config.firstRun && (config.steamDir == null || config.steamDir.trim().isEmpty()) && modeOverride == null){
            config.mode = "standalone";
        }

        if(config.firstRun){
            PCoreAffinity.resolveMask(config, dataDir, null);
        }
        if(config.firstRun || steamUpdated){
            try{
                config.save(configFile);
            }catch(IOException ignored){
            }
        }

        boolean showSettings = forceConfig || config.firstRun || !config.autoLaunch;
        final LauncherConfig finalConfig = config;
        final boolean finalShowSettings = showSettings;

        LauncherI18n.applyConfigLanguage(finalConfig.language);
        SwingUtilities.invokeLater(() -> {
            LauncherFrame frame = new LauncherFrame(finalConfig, dataDir, configFile, launcherDir, finalShowSettings, true);
            frame.setVisible(true);
            if(!finalShowSettings){
                frame.startAutoLaunchSequence();
            }else{
                frame.setStatus(LauncherI18n.tr("status.ready.local"));
            }
        });
    }

    static Path resolveLauncherDir(){
        try{
            URI loc = LocalTestLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path p = Paths.get(loc);
            return Files.isDirectory(p) ? p : p.getParent();
        }catch(Exception e){
            return Paths.get("").toAbsolutePath();
        }
    }
}
