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
        Path dataDir = LauncherConfig.localTestDataDir();
        try{
            runLocalLauncher(args, dataDir);
        }catch(Throwable t){
            MultiCoreLauncher.reportStartupFailure(dataDir, t);
        }
    }

    private static void runLocalLauncher(String[] args, final Path dataDir){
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

        final Path configFile = dataDir.resolve("launcher.properties");
        LauncherConfig earlyCfg = LauncherConfig.load(configFile);
        Path earlySteam = SteamLocator.safePath(earlyCfg.steamDir);
        if(earlySteam == null){
            earlySteam = SteamLocator.detectSteamMindustryDir().orElse(null);
        }
        if(GameProcessLauncher.tryRelaunchOnModernJava(LocalTestLauncher.class, earlySteam, args)){
            return;
        }

        try{
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        }catch(Exception ignored){
        }

        SteamHandoffManager.recoverPendingHandoff(dataDir);
        final Path launcherDir = resolveLauncherDir();

        LauncherConfig config = earlyCfg;
        config.githubRepo = "";
        if(modeOverride != null){
            config.mode = modeOverride;
        }
        if(jarOverride != null && !jarOverride.trim().isEmpty()){
            config.localJarPath = jarOverride.trim();
        }

        boolean steamUpdated = false;
        Path currentSteamPath = SteamLocator.safePath(config.steamDir);
        if(!SteamLocator.hasSteamMindustryJson(currentSteamPath)){
            LauncherConfig mainConfig = LauncherConfig.load(LauncherConfig.defaultDataDir().resolve("launcher.properties"));
            Path mainSteamPath = SteamLocator.safePath(mainConfig.steamDir);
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
            Path resolved = SteamLocator.safePath(config.steamDir);
            if(SteamLocator.hasSteamMindustryJson(resolved)){
                config.mode = "steam";
            }else if(config.firstRun){
                config.mode = "standalone";
            }
        }else if(config.firstRun && SteamLocator.safePath(config.steamDir) == null && modeOverride == null){
            config.mode = "standalone";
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
            try{
                LauncherFrame frame = new LauncherFrame(finalConfig, dataDir, configFile, launcherDir, finalShowSettings, true);
                frame.setVisible(true);
                frame.startBackgroundPCoreProbe();
                if(!finalShowSettings){
                    frame.startAutoLaunchSequence();
                }else{
                    frame.setStatus(LauncherI18n.tr("status.ready.local"));
                }
            }catch(Throwable t){
                MultiCoreLauncher.reportStartupFailure(dataDir, t);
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
