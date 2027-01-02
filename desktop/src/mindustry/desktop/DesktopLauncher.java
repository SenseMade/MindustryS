package mindustry.desktop;

import arc.*;
import arc.Files.*;
import arc.backend.sdl.*;
import arc.backend.sdl.jni.*;
import arc.discord.*;
import arc.discord.DiscordRPC.*;
import arc.filedialogs.*;
import arc.files.*;
import arc.math.*;
import arc.profiling.*;
import arc.struct.*;
import arc.util.*;
import arc.util.Log.*;
import arc.util.serialization.*;
import mindustry.*;
import mindustry.core.*;
import mindustry.desktop.steam.*;
import mindustry.game.EventType.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.mod.Mods.*;
import mindustry.net.*;
import mindustry.net.Net.*;
import mindustry.service.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.ui.FileChooser.*;
import mindustry.ui.dialogs.*;
import steamworks.*;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.jar.*;

import static mindustry.Vars.*;

public class DesktopLauncher extends ClientLauncher{
    public final static long discordID = 610508934456934412L;
    public final String[] args;

    boolean useDiscord = !OS.hasProp("nodiscord"), loadError = false;
    private volatile boolean steamShutdown = false;
    private final AtomicBoolean flashingTaskbar = new AtomicBoolean(false);
    private volatile int detectedMonitorMaxHz = 0;
    private final AtomicBoolean monitorHzProbeStarted = new AtomicBoolean(false);
    private boolean windowsBorderlessFullscreen = false;
    private boolean savedWindowWasMaximized = true;
    private @Nullable int[] targetBorderlessRect = null;
    private long borderlessVerifyUntilMs = 0L;
    private long lastBorderlessReapplyMs = 0L;
    private final int[] drawableSizeScratch = new int[2];
    private boolean sdlUpdateSizeLookupDone = false;
    private @Nullable java.lang.reflect.Method sdlUpdateSizeMethod = null;
    Throwable steamError;

    public static void main(String[] arg){
        try{
            restorePackrConfigIfPending();
            applySelfAffinityIfRequested();
            Version.init();
            Vars.loadLogger();
            String customDataDir = System.getProperty("mindustry.data.dir", OS.env("MINDUSTRY_DATA_DIR"));
            Fi steamSavesDir = (Version.isSteam && !isSteamDisabled()) ? Vars.resolveSteamSavesDirectory() : null;
            Fi logDir = (customDataDir != null && !customDataDir.trim().isEmpty())
                ? new Fi(customDataDir)
                : (steamSavesDir != null ? steamSavesDir : new Fi((Version.isSteam && !isSteamDisabled()) ? "saves" : OS.getAppDataDirectoryString(appName)));
            Vars.loadFileLogger(logDir.child("last_log.txt"));

            check32Bit();
            checkJavaVersion();

            new SdlApplication(new DesktopLauncher(arg), new SdlConfig(){{
                title = "Mindustry";
                maximized = true;
                coreProfile = true;
                width = 900;
                height = 700;

                //on Windows, Intel drivers might be buggy with OpenGL 3.x, so only use 2.x. See https://github.com/Anuken/Mindustry/issues/11041
                if(IntelGpuCheck.wasIntel()){
                    allowGl30 = false;
                    coreProfile = false;
                    glVersions = new int[][]{{2, 1}, {2, 0}};
                }else if(OS.isMac){
                    //MacOS supports 4.1 at most
                    glVersions = new int[][]{{4, 1}, {3, 2}, {2, 1}, {2, 0}};
                }else{
                    //try essentially every OpenGL version
                    glVersions = new int[][]{{4, 6}, {4, 5}, {4, 4}, {4, 1}, {3, 3}, {3, 2}, {3, 1}, {2, 1}, {2, 0}};
                }

                for(int i = 0; i < arg.length; i++){
                    if(arg[i].charAt(0) == '-'){
                        String name = arg[i].substring(1);
                        switch(name){
                            case "width" -> width = Strings.parseInt(arg[i + 1], width);
                            case "height" -> height = Strings.parseInt(arg[i + 1], height);
                            case "gl" -> {
                                String str = arg[i + 1];
                                if(str.contains(".")){
                                    String[] split = str.split("\\.");
                                    if(split.length == 2 && Strings.canParsePositiveInt(split[0]) && Strings.canParsePositiveInt(split[1])){
                                        glVersions = new int[][]{{Strings.parseInt(split[0]), Strings.parseInt(split[1])}};
                                        allowGl30 = true; //when a version is explicitly specified always allow GL 3
                                        break;
                                    }
                                }
                                Log.err("Invalid GL version format string: '@'. GL version must be of the form <major>.<minor>", str);
                            }
                            case "coreGl" -> coreProfile = true;
                            case "compatibilityGl" -> coreProfile = false;
                            case "antialias" -> samples = 16;
                            case "debug" -> Log.level = LogLevel.debug;
                            case "maximized" -> maximized = Boolean.parseBoolean(arg[i + 1]);
                            case "testMobile" -> testMobile = true;
                            case "gltrace" -> {
                                Events.on(ClientCreateEvent.class, e -> {
                                    var profiler = new GLProfiler(Core.graphics);
                                    profiler.enable();
                                    Core.app.addListener(new ApplicationListener(){
                                        @Override
                                        public void update(){
                                            profiler.reset();
                                        }
                                    });
                                });
                            }
                        }
                    }
                }
                if(!(OS.isMac && Version.build != -1)){
                    setWindowIcon(FileType.internal, "icons/icon.png");
                }
            }});
        }catch(Throwable e){
            handleCrash(e);
        }
    }

    private static boolean isSteamDisabled(){
        return OS.hasProp("nosteam") || OS.hasProp("mindustry.nosteam");
    }

    private static void restorePackrConfigIfPending(){
        String target = System.getProperty("mindustry.multicore.restore.target");
        String backup = System.getProperty("mindustry.multicore.restore.backup");
        String marker = System.getProperty("mindustry.multicore.restore.marker");
        String pending = System.getProperty("mindustry.multicore.restore.pending");
        try{
            if(target != null && !target.trim().isEmpty() && backup != null && !backup.trim().isEmpty()){
                Path targetPath = Paths.get(target);
                Path backupPath = Paths.get(backup);
                if(java.nio.file.Files.isRegularFile(backupPath)){
                    byte[] original = java.nio.file.Files.readAllBytes(backupPath);
                    java.nio.file.Files.write(targetPath, original);
                    java.nio.file.Files.deleteIfExists(backupPath);
                    if(pending != null && !pending.trim().isEmpty()){
                        java.nio.file.Files.deleteIfExists(Paths.get(pending));
                    }
                }
            }
        }catch(Throwable t){
            System.err.println("Failed to restore Packr config: " + t.getMessage());
        }finally{
            if(marker != null && !marker.trim().isEmpty()){
                try{
                    java.nio.file.Files.deleteIfExists(Paths.get(marker));
                }catch(Throwable ignored){
                }
            }
        }
    }

    private static void applySelfAffinityIfRequested(){
        if(!OS.isWindows) return;
        String rawMask = System.getProperty("mindustry.multicore.affinity");
        if(rawMask == null) return;
        String mask = rawMask.trim();
        if(!mask.matches("^[0-9A-Fa-f]{1,16}$")) return;

        Thread t = new Thread(() -> {
            try{
                long pid = ProcessHandle.current().pid();
                String ps = "$p = [System.Diagnostics.Process]::GetProcessById(" + pid + "); $p.ProcessorAffinity = [IntPtr][Convert]::ToInt64('" + mask + "', 16)";
                Process proc = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", ps)
                    .redirectErrorStream(true)
                    .start();
                try(InputStream in = proc.getInputStream()){
                    in.readAllBytes();
                }
                proc.waitFor();
            }catch(Throwable ignored){
            }
        }, "P-Core Affinity");
        t.setDaemon(true);
        t.start();
    }

    static void checkJavaVersion(){
        if(OS.javaVersionNumber < 17){
            //this is technically a lie: Java 25 isn't actually required (17 is), but I want people to get the highest available version they can.
            //Java 25 *might* be required in the future for FFM bindings.
            ErrorDialog.show("Java 25 is required to run Mindustry. Your version: " + OS.javaVersionNumber + "\n" +
            "\n" +
            "Please uninstall your current Java version, and download Java 25.\n" +
            "\n" +
            "It is recommended to download Java from adoptium.net.\n" +
            "Do not download from java.com, as that will give you Java 8 by default.");
        }
    }

    static void check32Bit(){
        if(OS.isWindows && !OS.is64Bit){
            String versionWarning = "";

            if(Version.isSteam && !isSteamDisabled()){
                versionWarning = "\n\nIf you are unable to upgrade, consider switching to the legacy v7 branch on Steam, which is the last release that supported 32-bit windows:\n(properties -> betas -> select version-7.0 in the drop-down box).";
            }else if(OS.javaVersion.equals("1.8.0_151-1-ojdkbuild")){ //version string of JVM packaged with the 32-bit version of the game on itch/steam
                versionWarning = "\n\nMake sure you have downloaded the 64-bit version of the game, not the 32-bit one.";
            }else if(OS.javaVersionNumber < 25){
                //technically, java 25 isn't required yet, but it might be in the future, so tell users to get that one
                versionWarning = "\n\nYour current Java version is: " + OS.javaVersionNumber + ". To run the game, upgrade to Java 25 on a 64-bit machine.";
            }

            ErrorDialog.show("You are running a 32-bit installation of Windows and/or a 32-bit JVM. 32-bit windows is no longer supported." + versionWarning);
        }
    }

    public DesktopLauncher(String[] args){
        this.args = args;

        if(useDiscord){
            Runtime.getRuntime().addShutdownHook(new Thread(DiscordRPC::close));
            Threads.daemon(() -> {
                try{
                    DiscordRPC.connect(discordID);
                    Log.info("Initialized Discord rich presence.");
                }catch(NoDiscordClientException none){
                    //don't log if no client is found
                    useDiscord = false;
                }catch(Throwable t){
                    useDiscord = false;
                    Log.warn("Failed to initialize Discord RPC - you are likely using a JVM <16.");
                }
            });
        }

        if(Version.isSteam && !isSteamDisabled()){
            Events.on(ClientLoadEvent.class, event -> {
                if(steamError != null){
                    Core.app.post(() -> Core.app.post(() -> Core.app.post(() -> {
                        ui.showErrorMessage(Core.bundle.format("steam.error", (steamError.getMessage() == null) ? steamError.getClass().getSimpleName() : steamError.getClass().getSimpleName() + ": " + steamError.getMessage()));
                    })));
                }
            });

            try{
                loadSteamLibraries();

                if(!SteamAPI.init()){
                    loadError = true;
                    Log.err("Steam client not running.");
                }else{
                    initSteam(args);
                    Vars.steam = true;
                }

                if(SteamAPI.restartAppIfNecessary(SVars.steamID)){
                    System.exit(0);
                }
            }catch(Throwable e){
                steam = false;
                Log.err("Failed to load Steam native libraries.");
                logSteamError(e);
            }
        }
    }

    void loadSteamLibraries() throws SteamException{
        try{
            SteamAPI.loadLibraries();
        }catch(Throwable firstError){
            if(!tryLoadExternalSteamLibraries()){
                if(firstError instanceof SteamException se){
                    throw se;
                }
                throw new SteamException(firstError);
            }
        }
    }

    private boolean tryLoadExternalSteamLibraries(){
        String steamLib;
        String frogLib;
        if(OS.isWindows){
            steamLib = "steam_api64.dll";
            frogLib = "frogworks64.dll";
        }else if(OS.isMac){
            steamLib = "libsteam_api.dylib";
            frogLib = "libfrogworks.dylib";
        }else{
            steamLib = "libsteam_api.so";
            frogLib = "libfrogworks.so";
        }

        try{
            java.nio.file.Path tempDir = java.nio.file.Files.createTempDirectory("mindustrys-steam-");
            tempDir.toFile().deleteOnExit();

            List<File> searchDirs = collectSteamSearchDirs();
            java.nio.file.Path steamApiPath = resolveExternalSteamApiLibrary(steamLib, searchDirs, tempDir);
            if(steamApiPath == null){
                Log.err("Could not locate external Steam library '@' in @.", steamLib, searchDirs);
                return false;
            }

            java.nio.file.Path frogworksPath = resolveExternalOrResourceLibrary(frogLib, searchDirs, tempDir);
            if(frogworksPath == null){
                Log.err("Could not locate or extract '@'.", frogLib);
                return false;
            }

            System.load(steamApiPath.toAbsolutePath().toString());
            System.load(frogworksPath.toAbsolutePath().toString());
            SteamAPI.skipLoadLibraries();
            return true;
        }catch(Throwable ex){
            Log.err("External Steam library load failed: @", ex.toString());
            return false;
        }
    }

    private static List<File> collectSteamSearchDirs(){
        List<File> dirs = new ArrayList<>();
        String explicitDir = System.getProperty("mindustry.steam.dir");
        if(explicitDir != null && !explicitDir.trim().isEmpty()){
            File f = new File(explicitDir.trim());
            if(f.isDirectory()) dirs.add(f);
        }
        String restoreTarget = System.getProperty("mindustry.multicore.restore.target");
        if(restoreTarget != null && !restoreTarget.trim().isEmpty()){
            File p = new File(restoreTarget.trim()).getParentFile();
            if(p != null && p.isDirectory() && !dirs.contains(p)) dirs.add(p);
        }
        String javaHome = System.getProperty("java.home");
        if(javaHome != null && !javaHome.trim().isEmpty()){
            File p = new File(javaHome.trim()).getParentFile();
            if(p != null && p.isDirectory() && !dirs.contains(p)) dirs.add(p);
        }
        File cwd = new File(".").getAbsoluteFile();
        if(cwd.isDirectory() && !dirs.contains(cwd)) dirs.add(cwd);
        return dirs;
    }

    private static @Nullable java.nio.file.Path resolveExternalOrResourceLibrary(String libName, List<File> searchDirs, java.nio.file.Path tempDir){
        for(File dir : searchDirs){
            File loose = new File(dir, libName);
            if(loose.isFile()){
                return loose.toPath();
            }
        }
        return extractResourceLibrary(libName, tempDir);
    }

    private static @Nullable java.nio.file.Path resolveExternalSteamApiLibrary(String steamLib, List<File> searchDirs, java.nio.file.Path tempDir){
        for(File dir : searchDirs){
            File loose = new File(dir, steamLib);
            if(loose.isFile()){
                return loose.toPath();
            }
        }

        java.nio.file.Path selfJar = null;
        try{
            var codeSource = DesktopLauncher.class.getProtectionDomain().getCodeSource();
            if(codeSource != null && codeSource.getLocation() != null){
                selfJar = Paths.get(codeSource.getLocation().toURI()).toAbsolutePath().normalize();
            }
        }catch(Throwable ignored){
        }

        String[] candidateJars = {"jre/desktop.jar", "desktop.jar", "jre/Mindustry.jar", "Mindustry.jar"};
        for(File dir : searchDirs){
            for(String candidate : candidateJars){
                File jarFile = new File(dir, candidate);
                if(!jarFile.isFile()) continue;
                java.nio.file.Path jarPath = jarFile.toPath().toAbsolutePath().normalize();
                if(selfJar != null && jarPath.equals(selfJar)) continue;

                try(JarFile jf = new JarFile(jarFile)){
                    JarEntry entry = jf.getJarEntry(steamLib);
                    if(entry == null) continue;
                    java.nio.file.Path out = tempDir.resolve(steamLib);
                    try(InputStream in = jf.getInputStream(entry)){
                        java.nio.file.Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                    }
                    out.toFile().deleteOnExit();
                    return out;
                }catch(Throwable ignored){
                }
            }
        }
        return null;
    }

    private static @Nullable java.nio.file.Path extractResourceLibrary(String libName, java.nio.file.Path tempDir){
        try(InputStream in = DesktopLauncher.class.getResourceAsStream("/" + libName)){
            if(in == null) return null;
            java.nio.file.Path out = tempDir.resolve(libName);
            java.nio.file.Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
            out.toFile().deleteOnExit();
            return out;
        }catch(Throwable ignored){
            return null;
        }
    }

    void logSteamError(Throwable e){
        steamError = e;
        loadError = true;
        Log.err(e);
        try(OutputStream s = new FileOutputStream("steam-error-log-" + System.nanoTime() + ".txt")){
            String log = Strings.neatError(e);
            s.write(log.getBytes());
        }catch(Exception e2){
            Log.err(e2);
        }
    }

    void initSteam(String[] args){
        SVars.net = new SNet(new ArcNetProvider());
        SVars.stats = new SStats();
        SVars.workshop = new SWorkshop();
        SVars.user = new SUser();

        service = new GameService(){

            @Override
            public boolean enabled(){
                return true;
            }

            @Override
            public void completeAchievement(String name){
                SVars.stats.stats.setAchievement(name);
                SVars.stats.stats.storeStats();
            }

            @Override
            public void clearAchievement(String name){
                SVars.stats.stats.clearAchievement(name);
                SVars.stats.stats.storeStats();
            }

            @Override
            public boolean isAchieved(String name){
                return SVars.stats.stats.isAchieved(name, false);
            }

            @Override
            public int getStat(String name, int def){
                return SVars.stats.stats.getStatI(name, def);
            }

            @Override
            public void setStat(String name, int amount){
                SVars.stats.stats.setStatI(name, amount);
            }

            @Override
            public void storeStats(){
                SVars.stats.onUpdate();
            }
        };

        Events.on(ClientLoadEvent.class, event -> {
            Core.settings.defaults("name", SVars.net.friends.getPersonaName());
            if(player.name.isEmpty()){
                player.name = SVars.net.friends.getPersonaName();
                Core.settings.put("name", player.name);
            }
            steamPlayerName = SVars.net.friends.getPersonaName();
            //update callbacks
            Core.app.addListener(new ApplicationListener(){
                @Override
                public void update(){
                    if(SteamAPI.isSteamRunning()){
                        SteamAPI.runCallbacks();
                    }
                }
            });

            Core.app.post(() -> {
                if(args.length >= 2 && args[0].equals("+connect_lobby")){
                    try{
                        long id = Long.parseLong(args[1]);
                        ui.join.connect("steam:" + id, port);
                    }catch(Exception e){
                        Log.err("Failed to parse steam lobby ID: @", e.getMessage());
                        e.printStackTrace();
                    }
                }
            });
        });

        //steam shutdown hook (fallback if JVM terminates without ApplicationCore.dispose)
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdownSteam));
    }

    private synchronized void shutdownSteam(){
        if(!steam || steamShutdown) return;
        steamShutdown = true;
        SteamAPI.shutdown();
    }

    @Override
    public void dispose(){
        super.dispose();
        // Flush any dirty settings before notifying Steam of exit so saves/settings.bin is quiescent for AutoCloud.
        if(Core.settings != null){
            Core.settings.autosave();
        }
        shutdownSteam();
    }

    static void handleCrash(Throwable e){
        boolean badGPU = false;
        String finalMessage = Strings.getFinalMessage(e);
        String total = Strings.getCauses(e).toString();

        if(total.contains("Couldn't create window") || total.contains("OpenGL 2.0 or higher") || total.toLowerCase().contains("pixel format") || total.contains("GLEW")|| total.contains("unsupported combination of formats")){

            message(
                total.contains("Couldn't create window") ? "A graphics initialization error has occured! Try to update your graphics drivers:\n" + finalMessage :
                            "Your graphics card does not support the right OpenGL features.\n" +
                                    "Try to update your graphics drivers. If this doesn't work, your computer may not support Mindustry.\n\n" +
                                    "Full message: " + finalMessage);
            badGPU = true;
        }

        boolean fbgp = badGPU;

        LoadedMod cause = CrashHandler.getModCause(e);
        String causeString = cause == null ? (Structs.contains(e.getStackTrace(), st -> st.getClassName().contains("rhino.gen.")) ? "A mod or script has caused Mindustry to crash.\nConsider disabling your mods if the issue persists.\n" : "Mindustry has crashed.") :
            "'" + cause.meta.displayName + "' (" + cause.name + ") has caused Mindustry to crash.\nConsider disabling this mod if issues persist.\n";

        CrashHandler.handle(e, file -> {
            Throwable fc = Strings.getFinalCause(e);
            if(!fbgp){
                String firstStackTraces = "";

                try{
                    var s = Seq.with(fc.getStackTrace());
                    s.removeAll(st -> st.getClassName().contains("MethodAccessor") || st.getClassName().substring(st.getClassName().lastIndexOf(".") + 1).equals("Method"));
                    s.truncate(3);
                    firstStackTraces = "\n" + s.toString("\n", st -> {
                        String className = st.getClassName();
                        return className.substring(className.lastIndexOf(".") + 1) + "." + st.getMethodName() + ": " + st.getLineNumber();
                    });
                }catch(Throwable ignored){
                }

                message(causeString + "\nThe logs have been saved in:\n" + file.getAbsolutePath() + "\n" + fc.getClass().getSimpleName().replace("Exception", "") + (fc.getMessage() == null ? "" : ":\n" + fc.getMessage()) + firstStackTraces);
            }
        });
    }

    @Override
    public void showFileChooser(FileChooserParams params){
        Threads.daemon(() -> {
            try{
                FileDialogs.loadNatives();
                var ext = params.extensions;

                String result;
                String[] patterns = new String[ext.length];
                for(int i = 0; i < ext.length; i++){
                    patterns[i] = "*." + ext[i];
                }

                //on MacOS, .msav is not properly recognized until I put garbage into the array?
                if(patterns.length == 1 && OS.isMac && params.open){
                    patterns = new String[]{"", "*." + ext[0]};
                }

                if(params.open){
                    result = FileDialogs.openFileDialog(params.title, FileChooserDialog.getLastDirectory().absolutePath() + "/", patterns, "." + ext[0] + " files", params.allowMultiple);
                }else{
                    result = FileDialogs.saveFileDialog(params.title, FileChooserDialog.getLastDirectory().child(params.fileName).absolutePath(), patterns, "." + ext[0] + " files");
                }

                if(result == null) return;

                if(result.length() > 1 && result.contains("\n")){
                    result = result.split("\n")[0];
                }

                //cancelled selection, ignore result
                if(result.isEmpty() || result.equals("\n")) return;
                if(result.endsWith("\n")) result = result.substring(0, result.length() - 1);

                Fi[] resultFiles = Seq.with(result.split("\\|")).map(Core.files::absolute).toArray(Fi.class);

                if(result.isEmpty()) return;

                Core.app.post(() -> {
                    FileChooserDialog.setLastDirectory(resultFiles[0].isDirectory() ? resultFiles[0] : resultFiles[0].parent());

                    if(!params.open){
                        Fi single = resultFiles[0];
                        //fix extension to match filters
                        if(!Structs.contains(params.extensions, single::extEquals)){
                            single = single.parent().child(single.nameWithoutExtension() + "." + ext[0]);
                        }
                        params.handleChooseResult(single);
                    }else{
                        params.handleChooseResult(resultFiles);
                    }
                });
            }catch(Throwable error){
                Log.err("Failed to execute native file chooser", error);
                Core.app.post(() -> FileChooser.showFallbackFileChooser(params));
            }
        });
    }

    @Override
    public Seq<Fi> getWorkshopContent(Class<? extends Publishable> type){
        return !steam ? super.getWorkshopContent(type) : SVars.workshop.getWorkshopFiles(type);
    }

    @Override
    public void viewListing(Publishable pub){
        SVars.workshop.viewListing(pub);
    }

    @Override
    public void viewListingID(String id){
        SVars.net.friends.activateGameOverlayToWebPage("steam://url/CommunityFilePage/" + id);
    }

    @Override
    public NetProvider getNet(){
        return steam ? SVars.net : new ArcNetProvider();
    }

    @Override
    public void openWorkshop(){
        SVars.net.friends.activateGameOverlayToWebPage("https://steamcommunity.com/app/1127400/workshop/");
    }

    @Override
    public void publish(Publishable pub){
        SVars.workshop.publish(pub);
    }

    @Override
    public void inviteFriends(){
        SVars.net.showFriendInvites();
    }

    @Override
    public void updateLobby(){
        if(SVars.net != null){
            SVars.net.updateLobby();
        }
    }

    @Override
    public void updateRPC(){
        //if we're using neither discord nor steam, do no work
        if(!useDiscord && !steam) return;

        //common elements they each share
        boolean inGame = state.isGame();
        String gameMapWithWave = "Unknown Map";
        String gameMode = "";
        String gamePlayersSuffix = "";
        String uiState = "";

        if(inGame){
            gameMapWithWave = Strings.capitalize(Strings.stripColors(state.map.name()));

            if(state.rules.waves){
                gameMapWithWave += " | Wave " + state.wave;
            }
            gameMode = state.rules.pvp ? "PvP" : state.rules.attackMode ? "Attack" : state.rules.infiniteResources ? "Sandbox" : "Survival";
            if(net.active() && Groups.player.size() > 1){
                gamePlayersSuffix = " | " + Groups.player.size() + " Players";
            }
        }else{
            if(ui.editor != null && ui.editor.isShown()){
                uiState = "In Editor";
            }else if(ui.planet != null && ui.planet.isShown()){
                uiState = "In Launch Selection";
            }else{
                uiState = "In Menu";
            }
        }

        if(useDiscord){
            RichPresence presence = new RichPresence();

            if(inGame){
                presence.state = gameMode + gamePlayersSuffix;
                presence.details = gameMapWithWave;
                if(state.rules.waves){
                    presence.largeImageText = "Wave " + state.wave;
                }
            }else{
                presence.state = uiState;
            }

            presence.largeImageKey = "logo";

            try{
                DiscordRPC.send(presence);
            }catch(Exception ignored){}
        }

        if(steam){
            //Steam mostly just expects us to give it a nice string, but it apparently expects "steam_display" to always be a loc token, so I've uploaded this one which just passes through 'steam_status' raw.
            SVars.net.friends.setRichPresence("steam_display", "#steam_status_raw");

            if(inGame){
                SVars.net.friends.setRichPresence("steam_status", gameMapWithWave);
            }else{
                SVars.net.friends.setRichPresence("steam_status", uiState);
            }
        }
    }

    @Override
    public String getUUID(){
        if(steam){
            try{
                byte[] result = new byte[8];
                new Rand(SVars.user.user.getSteamID().getAccountID()).nextBytes(result);
                return new String(Base64Coder.encode(result));
            }catch(Exception e){
                e.printStackTrace();
            }
        }

        return super.getUUID();
    }

    @Override
    public void setup(){
        if(OS.isWindows){
            try{
                // Keep borderless windows composited cleanly across Alt+Tab and allow native OS IME candidate UI.
                SDL.SDL_SetHint("SDL_VIDEO_MINIMIZE_ON_FOCUS_LOSS", "0");
                SDL.SDL_SetHint("SDL_IME_SHOW_UI", "1");
            }catch(Throwable ignored){
            }
        }
        super.setup();
    }

    @Override
    public void update(){
        syncWindowsDrawableViewport(false);
        super.update();
    }

    @Override
    public boolean isFullscreen(){
        return windowsBorderlessFullscreen || super.isFullscreen();
    }

    private void applyWindowsBorderlessRect(long window, int flags, int[] rect){
        // Avoid SDL_WINDOW_FULLSCREEN_DESKTOP exact-monitor bounds on Windows so dGPU OpenGL drivers
        // remain in DWM composition (smooth Alt+Tab switching + visible IME candidate popups).
        if((flags & SDL.SDL_WINDOW_FULLSCREEN) != 0){
            SDL.SDL_SetWindowFullscreen(window, 0);
        }
        if((flags & (SDL.SDL_WINDOW_MAXIMIZED | SDL.SDL_WINDOW_MINIMIZED)) != 0){
            SDL.SDL_RestoreWindow(window);
        }
        SDL.SDL_SetWindowBordered(window, false);
        SDL.SDL_SetWindowPosition(window, rect[0], rect[1]);
        SDL.SDL_SetWindowSize(window, rect[2], rect[3]);
        // Re-apply position after size in case Windows adjusted coordinates on cross-DPI monitor switches.
        SDL.SDL_SetWindowPosition(window, rect[0], rect[1]);
    }

    private void invokeSdlGraphicsUpdateSize(SdlGraphics graphics, int logicalW, int logicalH){
        if(!sdlUpdateSizeLookupDone){
            sdlUpdateSizeLookupDone = true;
            try{
                java.lang.reflect.Method m = SdlGraphics.class.getDeclaredMethod("updateSize", int.class, int.class);
                m.setAccessible(true);
                sdlUpdateSizeMethod = m;
            }catch(Throwable t){
                Log.warn("Unable to access SdlGraphics.updateSize: @", t.getMessage());
            }
        }
        if(sdlUpdateSizeMethod != null){
            try{
                sdlUpdateSizeMethod.invoke(graphics, logicalW, logicalH);
                return;
            }catch(Throwable ignored){
            }
        }
        if(Core.gl20 != null && drawableSizeScratch[0] > 0 && drawableSizeScratch[1] > 0){
            arc.graphics.Gl.viewport(0, 0, drawableSizeScratch[0], drawableSizeScratch[1]);
        }
    }

    /**
     * Guards against startup/fullscreen Win32 DWM &amp; SDL resize races where {@code SdlGraphics} or
     * {@code glViewport} stays stuck at a smaller pre-resize / restored size while the OS window is
     * already fullscreen (which renders the game into a small bottom-left rectangle on a black screen).
     */
    private void syncWindowsDrawableViewport(boolean forceSync){
        if(!OS.isWindows || !(Core.app instanceof SdlApplication sdl) || !(Core.graphics instanceof SdlGraphics gfx)){
            return;
        }
        long window = sdl.getWindow();
        if(window == 0L) return;

        try{
            SDL.SDL_GL_GetDrawableSize(window, drawableSizeScratch);
            int dw = drawableSizeScratch[0];
            int dh = drawableSizeScratch[1];

            if(windowsBorderlessFullscreen && targetBorderlessRect != null){
                long now = Time.millis();
                if(now <= borderlessVerifyUntilMs){
                    int flags = SDL.SDL_GetWindowFlags(window);
                    boolean maximized = (flags & SDL.SDL_WINDOW_MAXIMIZED) != 0;
                    boolean minimized = (flags & SDL.SDL_WINDOW_MINIMIZED) != 0;
                    if(ForkQoL.needsBorderlessRectReapply(dw, dh, targetBorderlessRect, maximized, minimized)
                        && (now - lastBorderlessReapplyMs >= 120L)){
                        lastBorderlessReapplyMs = now;
                        applyWindowsBorderlessRect(window, flags, targetBorderlessRect);
                        SDL.SDL_GL_GetDrawableSize(window, drawableSizeScratch);
                        dw = drawableSizeScratch[0];
                        dh = drawableSizeScratch[1];
                        forceSync = true;
                    }
                }
            }

            if(dw <= 0 || dh <= 0) return;

            int curLogicalW = gfx.getWidth();
            int curLogicalH = gfx.getHeight();
            int curBackW = gfx.getBackBufferWidth();
            int curBackH = gfx.getBackBufferHeight();
            int[] activeBorderlessTarget = windowsBorderlessFullscreen ? targetBorderlessRect : null;
            int[] desiredLogical = ForkQoL.computeSyncedLogicalSize(
                dw, dh, curLogicalW, curLogicalH, curBackW, curBackH, activeBorderlessTarget
            );
            if(desiredLogical == null) return;

            boolean gfxOutOfSync = forceSync
                || curBackW != dw
                || curBackH != dh
                || curLogicalW != desiredLogical[0]
                || curLogicalH != desiredLogical[1];

            if(gfxOutOfSync){
                invokeSdlGraphicsUpdateSize(gfx, desiredLogical[0], desiredLogical[1]);
                resize(gfx.getWidth(), gfx.getHeight());
            }else if(clientLoaded && Core.scene != null
                && (Math.round(Core.scene.getWidth()) != curLogicalW || Math.round(Core.scene.getHeight()) != curLogicalH)){
                resize(curLogicalW, curLogicalH);
            }
        }catch(Throwable ignored){
        }
    }

    @Override
    public boolean setFullscreen(boolean fullscreen){
        if(!OS.isWindows || !(Core.app instanceof SdlApplication sdl)){
            return super.setFullscreen(fullscreen);
        }
        long window = sdl.getWindow();
        if(window == 0L){
            return super.setFullscreen(fullscreen);
        }

        try{
            SDL.SDL_SetHint("SDL_VIDEO_MINIMIZE_ON_FOCUS_LOSS", "0");
            SDL.SDL_SetHint("SDL_IME_SHOW_UI", "1");

            int flags = SDL.SDL_GetWindowFlags(window);
            int displayIdx = Math.max(0, SDL.SDL_GetWindowDisplayIndex(window));

            if(fullscreen){
                if(!windowsBorderlessFullscreen){
                    savedWindowWasMaximized = (flags & SDL.SDL_WINDOW_MAXIMIZED) != 0;
                }

                int numDisplays = Math.max(1, SDL.SDL_GetNumVideoDisplays());
                if(displayIdx >= numDisplays) displayIdx = 0;
                int[][] allBounds = new int[numDisplays][4];
                boolean targetValid = false;
                for(int i = 0; i < numDisplays; i++){
                    int[] b = new int[4];
                    if(SDL.SDL_GetDisplayBounds(i, b) == 0 && b[2] > 0 && b[3] > 0){
                        allBounds[i] = b;
                        if(i == displayIdx) targetValid = true;
                    }
                }
                if(!targetValid){
                    return super.setFullscreen(true);
                }

                int[] rect = ForkQoL.computeDwmBorderlessRect(displayIdx, allBounds);
                if(rect == null){
                    return super.setFullscreen(true);
                }

                applyWindowsBorderlessRect(window, flags, rect);

                windowsBorderlessFullscreen = true;
                targetBorderlessRect = rect;
                borderlessVerifyUntilMs = Time.millis() + 2500L;
                lastBorderlessReapplyMs = Time.millis();
                syncWindowsDrawableViewport(true);
                return true;
            }else{
                if((flags & SDL.SDL_WINDOW_FULLSCREEN) != 0){
                    SDL.SDL_SetWindowFullscreen(window, 0);
                }
                SDL.SDL_SetWindowBordered(window, true);

                int[] usable = new int[4];
                if(SDL.SDL_GetDisplayUsableBounds(displayIdx, usable) == 0 && usable[2] > 0 && usable[3] > 0){
                    int rw = Math.max(Math.min(900, usable[2]), Math.round(usable[2] * 0.82f));
                    int rh = Math.max(Math.min(700, usable[3]), Math.round(usable[3] * 0.82f));
                    int rx = usable[0] + Math.max(0, (usable[2] - rw) / 2);
                    int ry = usable[1] + Math.max(0, (usable[3] - rh) / 2);
                    SDL.SDL_SetWindowSize(window, rw, rh);
                    SDL.SDL_SetWindowPosition(window, rx, ry);
                }
                if(savedWindowWasMaximized){
                    SDL.SDL_MaximizeWindow(window);
                }

                windowsBorderlessFullscreen = false;
                targetBorderlessRect = null;
                borderlessVerifyUntilMs = 0L;
                syncWindowsDrawableViewport(true);
                return true;
            }
        }catch(Throwable t){
            Log.warn("Windows DWM borderless fullscreen fallback: @", t.getMessage());
            windowsBorderlessFullscreen = false;
            targetBorderlessRect = null;
            borderlessVerifyUntilMs = 0L;
            return super.setFullscreen(fullscreen);
        }
    }

    @Override
    public boolean isWindowInBackground(){
        if(Core.app instanceof SdlApplication sdl){
            long window = sdl.getWindow();
            if(window != 0L){
                int flags = SDL.SDL_GetWindowFlags(window);
                return (flags & SDL.SDL_WINDOW_INPUT_FOCUS) == 0
                    || (flags & (SDL.SDL_WINDOW_MINIMIZED | SDL.SDL_WINDOW_HIDDEN)) != 0;
            }
        }
        return super.isWindowInBackground();
    }

    @Override
    public void flashTaskbar(){
        if(OS.isWindows){
            if(!flashingTaskbar.compareAndSet(false, true)) return;
            long pid = ProcessHandle.current().pid();
            Thread t = new Thread(() -> {
                try{
                    // Call Win32 user32.dll FlashWindowEx directly in-process via standard Java 22+ FFM
                    // (no powershell.exe, no -EncodedCommand, no Add-Type/csc.exe -> zero anti-malware alerts).
                    tryFlashWindowsTaskbarInProcess(pid);
                }catch(Throwable ignored){
                }finally{
                    flashingTaskbar.set(false);
                }
            }, "Taskbar Flash");
            t.setDaemon(true);
            t.start();
        }else if(OS.isMac){
            try{
                if(java.awt.Taskbar.isTaskbarSupported()){
                    java.awt.Taskbar tb = java.awt.Taskbar.getTaskbar();
                    if(tb.isSupported(java.awt.Taskbar.Feature.USER_ATTENTION)){
                        tb.requestUserAttention(true, false);
                    }
                }
            }catch(Throwable ignored){
            }
        }
    }

    /**
     * Flashes the current process's Windows taskbar button orange until focused using Java 22+ Foreign Function
     * &amp; Memory API ({@code java.lang.foreign}) in-process with {@code user32.dll}. Safely no-ops on Java 17-21.
     */
    private static boolean tryFlashWindowsTaskbarInProcess(long pid){
        try{
            Class<?> arenaCls = Class.forName("java.lang.foreign.Arena");
            Class<?> linkerCls = Class.forName("java.lang.foreign.Linker");
            Class<?> lookupCls = Class.forName("java.lang.foreign.SymbolLookup");
            Class<?> descCls = Class.forName("java.lang.foreign.FunctionDescriptor");
            Class<?> layoutCls = Class.forName("java.lang.foreign.MemoryLayout");
            Class<?> valLayoutCls = Class.forName("java.lang.foreign.ValueLayout");
            Class<?> segCls = Class.forName("java.lang.foreign.MemorySegment");
            Class<?> optCls = Class.forName("java.lang.foreign.Linker$Option");

            Object linker = linkerCls.getMethod("nativeLinker").invoke(null);
            Object addrLayout = valLayoutCls.getField("ADDRESS").get(null);
            Object intLayout = valLayoutCls.getField("JAVA_INT").get(null);
            Object nullSeg = segCls.getField("NULL").get(null);
            long addrSize = (Long)layoutCls.getMethod("byteSize").invoke(addrLayout);

            java.lang.reflect.Method descOf = descCls.getMethod("of", layoutCls, java.lang.reflect.Array.newInstance(layoutCls, 0).getClass());
            java.lang.reflect.Method downcall = linkerCls.getMethod("downcallHandle", segCls, descCls, java.lang.reflect.Array.newInstance(optCls, 0).getClass());
            Object emptyOpts = java.lang.reflect.Array.newInstance(optCls, 0);

            AutoCloseable arena = (AutoCloseable)arenaCls.getMethod("ofConfined").invoke(null);
            try{
                Object user32 = lookupCls.getMethod("libraryLookup", String.class, arenaCls).invoke(null, "user32.dll", arena);
                java.lang.reflect.Method find = lookupCls.getMethod("find", String.class);

                Object fnGetTopWindow = findSymbolHandle(user32, find, "GetTopWindow", linker, downcall, descOf, emptyOpts, addrLayout, layoutCls, addrLayout);
                Object fnGetWindow = findSymbolHandle(user32, find, "GetWindow", linker, downcall, descOf, emptyOpts, addrLayout, layoutCls, addrLayout, intLayout);
                Object fnGetWindowPid = findSymbolHandle(user32, find, "GetWindowThreadProcessId", linker, downcall, descOf, emptyOpts, intLayout, layoutCls, addrLayout, addrLayout);
                Object fnIsVisible = findSymbolHandle(user32, find, "IsWindowVisible", linker, downcall, descOf, emptyOpts, intLayout, layoutCls, addrLayout);
                Object fnGetForeground = findSymbolHandle(user32, find, "GetForegroundWindow", linker, downcall, descOf, emptyOpts, addrLayout, layoutCls);
                Object fnFlashWindowEx = findSymbolHandle(user32, find, "FlashWindowEx", linker, downcall, descOf, emptyOpts, intLayout, layoutCls, addrLayout);
                if(fnGetTopWindow == null || fnGetWindow == null || fnGetWindowPid == null || fnIsVisible == null || fnFlashWindowEx == null){
                    return false;
                }

                java.lang.reflect.Method allocate = arenaCls.getMethod("allocate", long.class, long.class);
                java.lang.reflect.Method segAddr = segCls.getMethod("address");
                Class<?> ofIntCls = Class.forName("java.lang.foreign.ValueLayout$OfInt");
                Class<?> addrLayoutCls = Class.forName("java.lang.foreign.AddressLayout");
                java.lang.reflect.Method segGetInt = segCls.getMethod("get", ofIntCls, long.class);
                java.lang.reflect.Method segSetInt = segCls.getMethod("set", ofIntCls, long.class, int.class);
                java.lang.reflect.Method segSetAddr = segCls.getMethod("set", addrLayoutCls, long.class, segCls);

                Object pidBuf = allocate.invoke(arena, 4L, 4L);
                java.lang.invoke.MethodHandle mhTop = (java.lang.invoke.MethodHandle)fnGetTopWindow;
                java.lang.invoke.MethodHandle mhGetWin = (java.lang.invoke.MethodHandle)fnGetWindow;
                java.lang.invoke.MethodHandle mhGetPid = (java.lang.invoke.MethodHandle)fnGetWindowPid;
                java.lang.invoke.MethodHandle mhVis = (java.lang.invoke.MethodHandle)fnIsVisible;
                java.lang.invoke.MethodHandle mhFlash = (java.lang.invoke.MethodHandle)fnFlashWindowEx;

                Object targetHwnd = null;
                Object cur = mhTop.invokeWithArguments(nullSeg);
                int safety = 0;
                while(cur != null && ((Long)segAddr.invoke(cur)) != 0L && safety++ < 4096){
                    int vis = (Integer)mhVis.invokeWithArguments(cur);
                    if(vis != 0){
                        Object owner = mhGetWin.invokeWithArguments(cur, 4); // GW_OWNER
                        if(owner == null || ((Long)segAddr.invoke(owner)) == 0L){
                            segSetInt.invoke(pidBuf, intLayout, 0L, 0);
                            mhGetPid.invokeWithArguments(cur, pidBuf);
                            int winPid = (Integer)segGetInt.invoke(pidBuf, intLayout, 0L);
                            if(Integer.toUnsignedLong(winPid) == pid){
                                targetHwnd = cur;
                                break;
                            }
                        }
                    }
                    cur = mhGetWin.invokeWithArguments(cur, 2); // GW_HWNDNEXT
                }

                if(targetHwnd == null) return false;

                if(fnGetForeground != null){
                    Object fg = ((java.lang.invoke.MethodHandle)fnGetForeground).invokeWithArguments();
                    if(fg != null && ((Long)segAddr.invoke(fg)).equals(segAddr.invoke(targetHwnd))){
                        return true; // already in foreground
                    }
                }

                // FLASHWINFO layout: 64-bit = 32 bytes (0:cbSize, 8:hwnd, 16:dwFlags, 20:uCount, 24:dwTimeout)
                // 32-bit = 20 bytes (0:cbSize, 4:hwnd, 8:dwFlags, 12:uCount, 16:dwTimeout)
                boolean is64 = addrSize >= 8L;
                int structSize = is64 ? 32 : 20;
                long offHwnd = is64 ? 8L : 4L;
                long offFlags = is64 ? 16L : 8L;
                long offCount = is64 ? 20L : 12L;
                long offTimeout = is64 ? 24L : 16L;

                Object fwi = allocate.invoke(arena, (long)structSize, addrSize);
                segSetInt.invoke(fwi, intLayout, 0L, structSize);
                segSetAddr.invoke(fwi, addrLayout, offHwnd, targetHwnd);
                segSetInt.invoke(fwi, intLayout, offFlags, 15); // FLASHW_ALL (3) | FLASHW_TIMERNOFG (12)
                segSetInt.invoke(fwi, intLayout, offCount, 0);
                segSetInt.invoke(fwi, intLayout, offTimeout, 0);
                mhFlash.invokeWithArguments(fwi);
                return true;
            }finally{
                arena.close();
            }
        }catch(Throwable ignored){
            return false;
        }
    }

    private static @Nullable Object findSymbolHandle(
        Object lookup,
        java.lang.reflect.Method findMethod,
        String symbolName,
        Object linker,
        java.lang.reflect.Method downcallMethod,
        java.lang.reflect.Method descOfMethod,
        Object emptyOpts,
        Object retLayout,
        Class<?> layoutCls,
        Object... argLayouts
    ) throws Throwable{
        Optional<?> sym = (Optional<?>)findMethod.invoke(lookup, symbolName);
        if(sym == null || sym.isEmpty()) return null;
        Object argsArr = java.lang.reflect.Array.newInstance(layoutCls, argLayouts.length);
        for(int i = 0; i < argLayouts.length; i++){
            java.lang.reflect.Array.set(argsArr, i, argLayouts[i]);
        }
        Object desc = descOfMethod.invoke(null, retLayout, argsArr);
        return downcallMethod.invoke(linker, sym.get(), desc, emptyOpts);
    }

    @Override
    public int getMonitorMaxRefreshRate(){
        int cached = detectedMonitorMaxHz;
        if(cached >= 30 && cached <= 1000) return cached;
        if(monitorHzProbeStarted.compareAndSet(false, true)){
            // Avoid calling AWT on the SDL main thread on macOS (AppKit deadlock/crash risk)
            if(!OS.isMac){
                int awtHz = probeMonitorRefreshViaAwt();
                if(awtHz >= 30 && awtHz <= 1000){
                    detectedMonitorMaxHz = awtHz;
                    return awtHz;
                }
            }
            if(OS.isWindows){
                Thread t = new Thread(() -> {
                    int winHz = probeWindowsRefreshRate();
                    if(winHz >= 30 && winHz <= 1000){
                        detectedMonitorMaxHz = winHz;
                    }
                }, "Monitor-Refresh-Probe");
                t.setDaemon(true);
                t.start();
            }
        }
        return ClientLauncher.menuUnlimitedCapFps;
    }

    private static int probeMonitorRefreshViaAwt(){
        try{
            Class<?> geCls = Class.forName("java.awt.GraphicsEnvironment");
            if((Boolean)geCls.getMethod("isHeadless").invoke(null)) return 0;
            Object ge = geCls.getMethod("getLocalGraphicsEnvironment").invoke(null);
            Object[] devices = (Object[])geCls.getMethod("getScreenDevices").invoke(ge);
            int maxHz = 0;
            for(Object dev : devices){
                Object dm = dev.getClass().getMethod("getDisplayMode").invoke(dev);
                int hz = (Integer)dm.getClass().getMethod("getRefreshRate").invoke(dm);
                if(hz > maxHz) maxHz = hz;
            }
            return maxHz;
        }catch(Throwable ignored){
            return 0;
        }
    }

    private static int probeWindowsRefreshRate(){
        try{
            Process proc = new ProcessBuilder(
                "powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command",
                "(Get-CimInstance Win32_VideoController | Measure-Object -Property CurrentRefreshRate -Maximum).Maximum"
            ).redirectErrorStream(true).start();
            String out;
            try(InputStream in = proc.getInputStream()){
                out = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
            }
            if(!proc.waitFor(4, TimeUnit.SECONDS)){
                proc.destroyForcibly();
                return 0;
            }
            for(String line : out.split("\\r?\\n")){
                String trimmed = line.trim();
                if(trimmed.matches("\\d{2,3}")){
                    return Integer.parseInt(trimmed);
                }
            }
        }catch(Throwable ignored){
        }
        return 0;
    }

    @Override
    public void setWindowIcon(arc.graphics.Pixmap icon){
        if(icon == null) return;
        if(Core.app instanceof SdlApplication sdl){
            long window = sdl.getWindow();
            if(window != 0L){
                try{
                    long surface = SDL.SDL_CreateRGBSurfaceFrom(icon.pixels, icon.width, icon.height);
                    if(surface != 0L){
                        SDL.SDL_SetWindowIcon(window, surface);
                        SDL.SDL_FreeSurface(surface);
                    }
                }catch(Throwable ignored){
                }
            }
        }
    }

    private static void message(String message){
        SDL.SDL_ShowSimpleMessageBox(SDL.SDL_MESSAGEBOX_ERROR, "oh no", message);
    }
}
