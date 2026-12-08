package mindustry.launcher;

import javax.swing.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/**
 * Entry point for {@code Mindustry-MultiCore-Launcher.jar}.
 */
public final class MultiCoreLauncher{
    private MultiCoreLauncher(){
    }

    public static void main(String[] args){
        boolean forceConfig = false;
        String modeOverride = null;
        if(args != null){
            for(String arg : args){
                if("--config".equalsIgnoreCase(arg)){
                    forceConfig = true;
                }else if("--steam".equalsIgnoreCase(arg)){
                    modeOverride = "steam";
                }else if("--standalone".equalsIgnoreCase(arg)){
                    modeOverride = "standalone";
                }
            }
        }

        try{
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        }catch(Exception ignored){
        }

        Path dataDir = LauncherConfig.defaultDataDir();
        SteamHandoffManager.recoverPendingHandoff(dataDir);
        Path configFile = dataDir.resolve("launcher.properties");
        Path launcherDir = resolveLauncherDir();

        LauncherConfig config = LauncherConfig.load(configFile);
        if(modeOverride != null){
            config.mode = modeOverride;
        }

        if(config.firstRun){
            if(config.steamDir == null || config.steamDir.trim().isEmpty()){
                Optional<Path> detectedSteam = SteamLocator.detectSteamMindustryDir();
                if(detectedSteam.isPresent()){
                    config.steamDir = detectedSteam.get().toAbsolutePath().toString();
                    if(modeOverride == null) config.mode = "steam";
                }else if(modeOverride == null){
                    config.mode = "standalone";
                }
            }
            PCoreAffinity.resolveMask(config, dataDir, null);
            try{
                config.save(configFile);
            }catch(IOException ignored){
            }
        }

        boolean showSettings = forceConfig || config.firstRun || !config.autoLaunch;
        LauncherConfig finalConfig = config;
        boolean finalShowSettings = showSettings;

        SwingUtilities.invokeLater(() -> {
            LauncherFrame frame = new LauncherFrame(finalConfig, dataDir, configFile, launcherDir, finalShowSettings);
            frame.setVisible(true);
            if(!finalShowSettings){
                frame.startAutoLaunchSequence();
            }else{
                frame.setStatus("Review settings and click Launch Mindustry.");
            }
        });
    }

    static Path resolveLauncherDir(){
        try{
            URI loc = MultiCoreLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path p = Paths.get(loc);
            return Files.isDirectory(p) ? p : p.getParent();
        }catch(Exception e){
            return Paths.get("").toAbsolutePath();
        }
    }
}
