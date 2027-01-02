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
        Path dataDir = LauncherConfig.defaultDataDir();
        try{
            runLauncher(args, dataDir);
        }catch(Throwable t){
            reportStartupFailure(dataDir, t);
        }
    }

    private static void runLauncher(String[] args, final Path dataDir){
        boolean forceConfig = false;
        boolean resumeLaunch = false;
        boolean skipSelfUpdate = false;
        String modeOverride = null;
        String applySelfUpdateTarget = null;
        String cleanupStagedJar = null;
        String updatedTag = null;

        if(args != null){
            for(int i = 0; i < args.length; i++){
                String arg = args[i];
                if("--config".equalsIgnoreCase(arg)){
                    forceConfig = true;
                }else if("--steam".equalsIgnoreCase(arg)){
                    modeOverride = "steam";
                }else if("--standalone".equalsIgnoreCase(arg)){
                    modeOverride = "standalone";
                }else if("--resume-launch".equalsIgnoreCase(arg)){
                    resumeLaunch = true;
                }else if("--skip-self-update".equalsIgnoreCase(arg)){
                    skipSelfUpdate = true;
                }else if("--apply-self-update".equalsIgnoreCase(arg) && i + 1 < args.length){
                    applySelfUpdateTarget = args[++i];
                }else if("--cleanup-self-update".equalsIgnoreCase(arg) && i + 1 < args.length){
                    cleanupStagedJar = args[++i];
                }else if("--updated-tag".equalsIgnoreCase(arg) && i + 1 < args.length){
                    updatedTag = args[++i];
                }
            }
        }

        // Step 2 of pure-Java self-update: overwrite the now-unlocked target launcher JAR and relaunch it.
        if(applySelfUpdateTarget != null){
            Path selfStaged = resolveSelfJar();
            Path targetJar = SteamLocator.safePath(applySelfUpdateTarget);
            if(selfStaged != null && targetJar != null && applyStagedSelfUpdate(selfStaged, targetJar)){
                List<String> relaunchArgs = new ArrayList<String>();
                relaunchArgs.add("--cleanup-self-update");
                relaunchArgs.add(selfStaged.toAbsolutePath().normalize().toString());
                relaunchArgs.add("--skip-self-update");
                if(updatedTag != null && !updatedTag.isEmpty()){
                    relaunchArgs.add("--updated-tag");
                    relaunchArgs.add(updatedTag);
                }
                if(resumeLaunch) relaunchArgs.add("--resume-launch");
                if(forceConfig) relaunchArgs.add("--config");
                if(modeOverride != null) relaunchArgs.add("--" + modeOverride);
                if(spawnLauncherJar(targetJar, relaunchArgs)){
                    return;
                }
            }
            // If target folder wasn't writable, fall through and run cleanly from the staged updated JAR.
            skipSelfUpdate = true;
        }

        if(cleanupStagedJar != null){
            scheduleStagedUpdateCleanup(SteamLocator.safePath(cleanupStagedJar));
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
        if(GameProcessLauncher.tryRelaunchOnModernJava(MultiCoreLauncher.class, earlySteam, args)){
            return;
        }

        try{
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        }catch(Exception ignored){
        }

        SteamHandoffManager.recoverPendingHandoff(dataDir);
        final Path launcherDir = resolveLauncherDir();

        LauncherConfig config = earlyCfg;
        if(modeOverride != null){
            config.mode = modeOverride;
        }

        if(config.firstRun){
            if(SteamLocator.safePath(config.steamDir) == null){
                Optional<Path> detectedSteam = SteamLocator.detectSteamMindustryDir();
                if(detectedSteam.isPresent()){
                    config.steamDir = detectedSteam.get().toAbsolutePath().toString();
                    if(modeOverride == null) config.mode = "steam";
                }else if(modeOverride == null){
                    config.mode = "standalone";
                }
            }
            try{
                config.save(configFile);
            }catch(IOException ignored){
            }
        }

        boolean showSettings = !resumeLaunch && (forceConfig || config.firstRun || !config.autoLaunch);
        final LauncherConfig finalConfig = config;
        final boolean finalShowSettings = showSettings;
        final boolean finalResumeLaunch = resumeLaunch;
        final boolean finalSkipSelfUpdate = skipSelfUpdate;
        final String finalUpdatedTag = updatedTag;

        LauncherI18n.applyConfigLanguage(finalConfig.language);
        SwingUtilities.invokeLater(() -> {
            try{
                LauncherFrame frame = new LauncherFrame(finalConfig, dataDir, configFile, launcherDir, finalShowSettings);
                frame.setSkipSelfUpdateOnce(finalSkipSelfUpdate);
                frame.setVisible(true);
                frame.startBackgroundPCoreProbe();
                if(finalResumeLaunch || !finalShowSettings){
                    frame.startAutoLaunchSequence();
                }else{
                    if(finalUpdatedTag != null && !finalUpdatedTag.trim().isEmpty()){
                        frame.setStatus(LauncherI18n.trf("status.launcher.updated", finalUpdatedTag.trim()));
                    }else{
                        frame.setStatus(LauncherI18n.tr("status.ready.home"));
                    }
                    frame.startBackgroundUpdateCheck(false);
                }
            }catch(Throwable t){
                reportStartupFailure(dataDir, t);
            }
        });
    }

    static Path resolveSelfJar(){
        try{
            URI loc = MultiCoreLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path p = Paths.get(loc).toAbsolutePath().normalize();
            if(Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")){
                return p;
            }
        }catch(Exception ignored){
        }
        return null;
    }

    static boolean applyStagedSelfUpdate(Path stagedJar, Path targetJar){
        if(stagedJar == null || targetJar == null || !Files.isRegularFile(stagedJar)) return false;
        try{
            String expectedHash = UpdateManager.sha256Hex(stagedJar);
            for(int attempt = 0; attempt < 50; attempt++){
                try{
                    Files.copy(stagedJar, targetJar, StandardCopyOption.REPLACE_EXISTING);
                    if(expectedHash.equalsIgnoreCase(UpdateManager.sha256Hex(targetJar))){
                        return true;
                    }
                }catch(IOException ignored){
                    // Old JVM may still hold the Windows file lock for a few dozen milliseconds
                }
                try{
                    Thread.sleep(100L);
                }catch(InterruptedException ie){
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }catch(IOException ignored){
        }
        return false;
    }

    static boolean launchSelfUpdateSwap(Path stagedNewJar, Path currentSelfJar, String tag, boolean resumeLaunch){
        if(stagedNewJar == null || currentSelfJar == null || !Files.isRegularFile(stagedNewJar)) return false;
        List<String> swapArgs = new ArrayList<String>();
        swapArgs.add("--apply-self-update");
        swapArgs.add(currentSelfJar.toAbsolutePath().normalize().toString());
        if(tag != null && !tag.trim().isEmpty()){
            swapArgs.add("--updated-tag");
            swapArgs.add(tag.trim());
        }
        if(resumeLaunch){
            swapArgs.add("--resume-launch");
        }
        return spawnLauncherJar(stagedNewJar, swapArgs);
    }

    private static boolean spawnLauncherJar(Path jarPath, List<String> extraArgs){
        try{
            String javaHome = System.getProperty("java.home");
            String binName = SteamLocator.isWindows() ? "java.exe" : "java";
            Path javaExe = (javaHome != null && !javaHome.trim().isEmpty())
                ? Paths.get(javaHome, "bin", binName)
                : Paths.get(binName);
            Path guiJava = GameProcessLauncher.preferJavawSibling(javaExe);
            List<String> cmd = new ArrayList<String>();
            cmd.add(guiJava.toString());
            cmd.add("-Dsun.java2d.uiScale.enabled=true");
            cmd.add("-Dawt.useSystemAAFontSettings=lcd");
            cmd.add("-Dswing.aatext=true");
            cmd.add("-jar");
            cmd.add(jarPath.toAbsolutePath().normalize().toString());
            if(extraArgs != null){
                cmd.addAll(extraArgs);
            }
            new ProcessBuilder(cmd).start();
            return true;
        }catch(Throwable ignored){
            return false;
        }
    }

    private static void scheduleStagedUpdateCleanup(final Path stagedJar){
        if(stagedJar == null) return;
        Thread cleaner = new Thread(() -> {
            for(int i = 0; i < 30; i++){
                try{
                    if(Files.deleteIfExists(stagedJar)) break;
                }catch(IOException ignored){
                }
                try{
                    Thread.sleep(150L);
                }catch(InterruptedException ie){
                    return;
                }
            }
        }, "Launcher-UpdateCleanup");
        cleaner.setDaemon(true);
        cleaner.start();
    }

    static void reportStartupFailure(Path dataDir, Throwable error){
        Path logFile = writeCrashLog(dataDir, error);
        try{
            error.printStackTrace(System.err);
        }catch(Throwable ignored){
        }
        try{
            if(!java.awt.GraphicsEnvironment.isHeadless()){
                String msg = "MindustryS Launcher failed to start.\n\n"
                    + error.getClass().getSimpleName() + (error.getMessage() != null ? ": " + error.getMessage() : "")
                    + "\nJava: " + System.getProperty("java.version", "unknown")
                    + " (" + System.getProperty("java.home", "unknown") + ")"
                    + (logFile != null ? "\n\nCrash log saved to:\n" + logFile.toAbsolutePath() : "");
                JOptionPane.showMessageDialog(null, msg, "MindustryS Launcher Error", JOptionPane.ERROR_MESSAGE);
            }
        }catch(Throwable ignored){
        }
    }

    static Path writeCrashLog(Path dataDir, Throwable error){
        try{
            Path dir = dataDir != null ? dataDir : Paths.get(System.getProperty("user.home", "."));
            Files.createDirectories(dir);
            Path logFile = dir.resolve("launcher-crash.log");
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            pw.println("MindustryS Launcher Startup Error");
            pw.println("Timestamp: " + new Date());
            pw.println("Java Version: " + System.getProperty("java.version", "unknown"));
            pw.println("Java Vendor: " + System.getProperty("java.vendor", "unknown"));
            pw.println("Java Home: " + System.getProperty("java.home", "unknown"));
            pw.println("OS: " + System.getProperty("os.name", "unknown") + " " + System.getProperty("os.version", "") + " (" + System.getProperty("os.arch", "") + ")");
            pw.println();
            if(error != null){
                error.printStackTrace(pw);
            }
            pw.flush();
            Files.write(logFile, sw.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return logFile;
        }catch(Throwable ignored){
            return null;
        }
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
