package mindustry.launcher;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/**
 * Resolves a Java 17+ runtime (supporting launches even when the launcher itself starts under Java 8)
 * and constructs the child game {@link ProcessBuilder} with Steam env injection and Windows P-core affinity.
 */
public final class GameProcessLauncher{
    private static final Pattern VERSION_PATTERN = Pattern.compile("(?:version\\s+\"|^)(\\d+)(?:\\.(\\d+))?");

    private GameProcessLauncher(){
    }

    static boolean shouldRelaunchForHiDpi(int currentJavaMajor, String[] args){
        if(currentJavaMajor >= 9 || currentJavaMajor <= 0) return false;
        if(args != null){
            for(String arg : args){
                if("--no-relaunch".equalsIgnoreCase(arg)) return false;
            }
        }
        return true;
    }

    static Path preferJavawSibling(Path javaExe){
        if(javaExe == null || !SteamLocator.isWindows()) return javaExe;
        String name = javaExe.getFileName() == null ? "" : javaExe.getFileName().toString();
        if("java.exe".equalsIgnoreCase(name)){
            Path sibling = javaExe.resolveSibling("javaw.exe");
            if(Files.isRegularFile(sibling)) return sibling;
        }else if("java".equalsIgnoreCase(name)){
            Path sibling = javaExe.resolveSibling("javaw.exe");
            if(Files.isRegularFile(sibling)) return sibling;
        }
        return javaExe;
    }

    static boolean hasDesktopModuleOutput(String modulesOutput){
        if(modulesOutput == null) return false;
        String[] lines = modulesOutput.split("\\r?\\n");
        for(String line : lines){
            String t = line.trim();
            if(t.equals("java.desktop") || t.startsWith("java.desktop@")){
                return true;
            }
        }
        return false;
    }

    private static boolean probeHasDesktopModule(String javaCmd){
        try{
            Process proc = new ProcessBuilder(javaCmd, "--list-modules")
                .redirectErrorStream(true)
                .start();
            if(!proc.waitFor(4, TimeUnit.SECONDS)){
                proc.destroyForcibly();
                return false;
            }
            if(proc.exitValue() != 0) return false;
            return hasDesktopModuleOutput(SteamLocator.readAllUtf8(proc.getInputStream()));
        }catch(Exception e){
            return false;
        }
    }

    /**
     * Resolves a Java 9+ runtime that includes {@code java.desktop} (Swing/AWT) for native HiDPI UI rendering.
     * Deliberately excludes Steam's stripped {@code jlink} JRE (which only ships {@code java.base} + {@code jdk.unsupported}).
     */
    static Path resolveDesktopJavaExecutable(){
        String binName = SteamLocator.isWindows() ? "java.exe" : "java";
        List<Path> candidates = collectSystemJavaCandidates(null, binName);
        for(Path candidate : candidates){
            if(Files.isRegularFile(candidate)
                && probeJavaMajorVersion(candidate.toString()) >= 9
                && probeHasDesktopModule(candidate.toString())){
                return candidate;
            }
        }
        if(probeJavaMajorVersion("java") >= 9 && probeHasDesktopModule("java")){
            return Paths.get("java");
        }
        return null;
    }

    /**
     * When a user double-clicks the launcher JAR on Windows and their system {@code .jar} association
     * is Java 8 (which is not Windows HiDPI-aware and gets 2x bitmap-stretched on 1440p/4K screens),
     * silently re-execs the launcher JAR on a detected Java 9+ {@code javaw.exe} with {@code java.desktop}
     * before opening Swing.
     *
     * @return {@code true} if the modern JVM process was successfully launched (caller should exit immediately).
     */
    public static boolean tryRelaunchOnModernJava(Class<?> mainClass, Path steamDir, String[] args){
        int currentMajor = parseJavaMajorVersion(System.getProperty("java.version"));
        if(!shouldRelaunchForHiDpi(currentMajor, args)) return false;
        try{
            java.net.URI loc = mainClass.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path selfJar = Paths.get(loc);
            if(!Files.isRegularFile(selfJar) || !selfJar.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")){
                return false;
            }
            Path javaExe = resolveDesktopJavaExecutable();
            if(javaExe == null) return false;
            Path guiJava = preferJavawSibling(javaExe);
            List<String> cmd = new ArrayList<String>();
            cmd.add(guiJava.toString());
            cmd.add("-Dsun.java2d.uiScale.enabled=true");
            cmd.add("-Dawt.useSystemAAFontSettings=lcd");
            cmd.add("-Dswing.aatext=true");
            cmd.add("-jar");
            cmd.add(selfJar.toAbsolutePath().normalize().toString());
            cmd.add("--no-relaunch");
            if(args != null){
                for(String a : args){
                    if(a != null && !a.isEmpty()) cmd.add(a);
                }
            }
            Process child = new ProcessBuilder(cmd).start();
            // Crash-guard: if the relaunched modern JVM dies quickly with non-zero exit status,
            // fall back cleanly to the current JVM instead of leaving the user with no window.
            if(child.waitFor(900, TimeUnit.MILLISECONDS) && child.exitValue() != 0){
                return false;
            }
            return true;
        }catch(Throwable ignored){
            return false;
        }
    }

    public static int parseJavaMajorVersion(String versionText){
        if(versionText == null) return 0;
        String trimmed = versionText.trim();
        Matcher m = VERSION_PATTERN.matcher(trimmed);
        if(!m.find()){
            // Also check anywhere for quoted version "17.0..."
            Matcher quoted = Pattern.compile("\"(\\d+)(?:\\.(\\d+))?").matcher(trimmed);
            if(!quoted.find()) return 0;
            m = quoted;
        }
        try{
            int first = Integer.parseInt(m.group(1));
            if(first == 1 && m.group(2) != null){
                return Integer.parseInt(m.group(2));
            }
            return first;
        }catch(NumberFormatException e){
            return 0;
        }
    }

    /**
     * Reads the major Java version of a JRE/JDK directory quickly from its {@code release} file
     * (zero subprocesses), falling back to {@code java -version} only if absent.
     */
    public static int detectJavaMajorFromHome(Path javaHome){
        if(javaHome == null) return 0;
        Path releaseFile = javaHome.resolve("release");
        if(Files.isRegularFile(releaseFile)){
            try{
                String text = new String(Files.readAllBytes(releaseFile), java.nio.charset.StandardCharsets.UTF_8);
                for(String line : text.split("\\r?\\n")){
                    String trimmed = line.trim();
                    if(trimmed.startsWith("JAVA_VERSION=")){
                        int major = parseJavaMajorVersion(trimmed.substring("JAVA_VERSION=".length()));
                        if(major > 0) return major;
                    }
                }
            }catch(IOException ignored){
            }
        }
        String binName = SteamLocator.isWindows() ? "java.exe" : "java";
        Path bin = javaHome.resolve("bin").resolve(binName);
        if(Files.isRegularFile(bin)){
            return probeJavaMajorVersion(bin.toString());
        }
        return 0;
    }

    /** Detects the major Java version bundled inside a Steam Mindustry folder (typically Java 25). */
    public static int detectSteamJreMajorVersion(Path steamDir){
        if(steamDir == null) return 0;
        int direct = detectJavaMajorFromHome(steamDir.resolve("jre"));
        if(direct > 0) return direct;
        return detectJavaMajorFromHome(steamDir.resolve("Mindustry.app").resolve("Contents").resolve("Resources").resolve("jre"));
    }

    /** Detects the major Java version of a {@code java}/{@code java.exe} binary without spawning if possible. */
    public static int detectJavaMajorForBinary(Path javaExe){
        if(javaExe == null) return 0;
        Path binDir = javaExe.toAbsolutePath().normalize().getParent();
        if(binDir != null && binDir.getParent() != null){
            int fromHome = detectJavaMajorFromHome(binDir.getParent());
            if(fromHome > 0) return fromHome;
        }
        return probeJavaMajorVersion(javaExe.toString());
    }

    /**
     * Resolves the expected major Java version that will execute the game for the given config
     * (Steam bundled JRE in Steam Mode; current JVM or best detected 17+ JVM in Standalone Mode).
     */
    public static int resolveExpectedGameJavaMajor(LauncherConfig config){
        Path steamDir = config != null ? SteamLocator.safePath(config.steamDir) : null;
        if(config != null && config.isSteamMode()){
            int steamMajor = detectSteamJreMajorVersion(steamDir);
            if(steamMajor > 0) return steamMajor;
        }
        int currentMajor = parseJavaMajorVersion(System.getProperty("java.version"));
        if(currentMajor >= 17){
            return currentMajor;
        }
        try{
            Path resolved = resolveJavaExecutable(steamDir);
            return detectJavaMajorForBinary(resolved);
        }catch(IOException ignored){
            return currentMajor;
        }
    }

    public static Path resolveJavaExecutable(Path steamDir) throws IOException{
        String binName = SteamLocator.isWindows() ? "java.exe" : "java";

        // 1. Reuse current JVM if it is already Java 17+
        int currentMajor = parseJavaMajorVersion(System.getProperty("java.version"));
        String currentHome = System.getProperty("java.home");
        if(currentMajor >= 17 && currentHome != null && !currentHome.trim().isEmpty()){
            Path selfJava = Paths.get(currentHome, "bin", binName);
            if(Files.isRegularFile(selfJava)) return selfJava;
        }

        // 2. Collect candidate runtimes (Steam bundled JRE first, then JAVA_HOME, system installs, PATH)
        List<Path> candidates = collectSystemJavaCandidates(steamDir, binName);

        for(Path candidate : candidates){
            if(Files.isRegularFile(candidate) && probeJavaMajorVersion(candidate.toString()) >= 17){
                return candidate;
            }
        }

        if(probeJavaMajorVersion("java") >= 17){
            return Paths.get("java");
        }

        throw new IOException("Java 17 or newer is required to run Mindustry. Select your Steam Mindustry folder (which includes Java 17+) or install Java 17+.");
    }

    private static List<Path> collectSystemJavaCandidates(Path steamDir, String binName){
        List<Path> candidates = new ArrayList<Path>();
        if(steamDir != null){
            candidates.add(steamDir.resolve("jre").resolve("bin").resolve(binName));
        }

        String javaHome = System.getenv("JAVA_HOME");
        Path javaHomePath = SteamLocator.safePath(javaHome);
        if(javaHomePath != null){
            candidates.add(javaHomePath.resolve("bin").resolve(binName));
        }

        if(SteamLocator.isWindows()){
            String localAppData = System.getenv("LOCALAPPDATA");
            String[] roots = {
                System.getenv("ProgramFiles"),
                "C:\\Program Files",
                System.getenv("ProgramFiles(x86)"),
                "C:\\Program Files (x86)",
                localAppData != null ? localAppData + "\\Programs" : null
            };
            String[] vendors = {
                "Eclipse Adoptium", "Java", "Microsoft", "Zulu", "BellSoft", "Amazon Corretto",
                "Oracle", "OpenJDK", "Semeru", "SapMachine", "AdoptOpenJDK"
            };
            Set<Path> seenRoots = new LinkedHashSet<Path>();
            for(String r : roots){
                Path rootPath = SteamLocator.safePath(r);
                if(rootPath == null) continue;
                for(String vendor : vendors){
                    Path vendorDir = rootPath.resolve(vendor);
                    if(!seenRoots.add(vendorDir) || !Files.isDirectory(vendorDir)) continue;
                    try(DirectoryStream<Path> ds = Files.newDirectoryStream(vendorDir)){
                        for(Path sub : ds){
                            if(Files.isDirectory(sub)){
                                candidates.add(sub.resolve("bin").resolve("java.exe"));
                            }
                        }
                    }catch(IOException ignored){
                    }
                }
            }
        }
        return candidates;
    }

    private static int probeJavaMajorVersion(String javaCmd){
        try{
            Process proc = new ProcessBuilder(javaCmd, "-version")
                .redirectErrorStream(true)
                .start();
            if(!proc.waitFor(4, TimeUnit.SECONDS)){
                proc.destroyForcibly();
                return 0;
            }
            String out = SteamLocator.readAllUtf8(proc.getInputStream());
            return parseJavaMajorVersion(out);
        }catch(Exception e){
            return 0;
        }
    }

    public static ProcessBuilder buildProcessBuilder(
        Path javaExe,
        Path gameJar,
        LauncherConfig config,
        Path dataDir,
        String pCoreMask,
        boolean isWindows
    ){
        return buildProcessBuilder(javaExe, gameJar, config, dataDir, pCoreMask, isWindows, 0);
    }

    public static ProcessBuilder buildProcessBuilder(
        Path javaExe,
        Path gameJar,
        LauncherConfig config,
        Path dataDir,
        String pCoreMask,
        boolean isWindows,
        int targetJavaMajor
    ){
        boolean useSteam = config != null
            && config.isSteamMode()
            && config.steamDir != null
            && !config.steamDir.trim().isEmpty();

        Path workDir = useSteam ? Paths.get(config.steamDir) : dataDir;
        Path errorDir = useSteam ? workDir.resolve("saves") : dataDir;
        String errorFlag = "-XX:ErrorFile=" + errorDir.toAbsolutePath().resolve("hs_err_pid%p.log");
        String javaCmd = javaExe.toString();
        String jarPath = gameJar.toAbsolutePath().toString();

        List<String> cmd = new ArrayList<>();
        boolean useAffinity = isWindows
            && config != null
            && config.preferPCores
            && pCoreMask != null
            && !pCoreMask.trim().isEmpty();

        // Launch Java directly (never via cmd.exe /c start, which mangles &, (), %, ^ in user/install paths).
        // Pass P-core affinity via JVM property so DesktopLauncher applies it cleanly in-process.
        cmd.add(javaCmd);
        cmd.add("-XX:+ShowCodeDetailsInExceptionMessages");
        if(targetJavaMajor >= 22){
            cmd.add("--enable-native-access=ALL-UNNAMED");
        }
        cmd.add(errorFlag);
        if(useAffinity){
            cmd.add("-Dmindustry.multicore.affinity=" + pCoreMask.trim());
        }
        if(useSteam){
            cmd.add("-Dmindustry.steam=true");
        }
        cmd.add("-jar");
        cmd.add(jarPath);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir.toFile());
        pb.inheritIO();

        if(useSteam){
            pb.environment().put("SteamAppId", "1127400");
            pb.environment().put("SteamGameId", "1127400");
        }
        return pb;
    }

    public static ProcessBuilder buildNoSteamProcessBuilder(
        Path javaExe,
        Path gameJar,
        LauncherConfig config,
        Path dataDir,
        String pCoreMask,
        boolean isWindows,
        boolean useSteamSaves
    ){
        return buildNoSteamProcessBuilder(javaExe, gameJar, config, dataDir, pCoreMask, isWindows, useSteamSaves, 0);
    }

    public static ProcessBuilder buildNoSteamProcessBuilder(
        Path javaExe,
        Path gameJar,
        LauncherConfig config,
        Path dataDir,
        String pCoreMask,
        boolean isWindows,
        boolean useSteamSaves,
        int targetJavaMajor
    ){
        boolean steamSaves = useSteamSaves
            && config != null
            && config.steamDir != null
            && !config.steamDir.trim().isEmpty();

        Path workDir = steamSaves ? Paths.get(config.steamDir) : dataDir;
        Path savesDir = workDir.resolve("saves").toAbsolutePath().normalize();
        String errorFlag = "-XX:ErrorFile=" + savesDir.resolve("hs_err_pid%p.log");
        String javaCmd = javaExe.toString();
        String jarPath = gameJar.toAbsolutePath().toString();

        List<String> cmd = new ArrayList<>();
        boolean useAffinity = isWindows
            && config != null
            && config.preferPCores
            && pCoreMask != null
            && !pCoreMask.trim().isEmpty();

        cmd.add(javaCmd);
        cmd.add("-XX:+ShowCodeDetailsInExceptionMessages");
        if(targetJavaMajor >= 22){
            cmd.add("--enable-native-access=ALL-UNNAMED");
        }
        cmd.add(errorFlag);
        if(useAffinity){
            cmd.add("-Dmindustry.multicore.affinity=" + pCoreMask.trim());
        }
        cmd.add("-Dmindustry.nosteam=true");
        cmd.add("-Dmindustry.data.dir=" + savesDir);
        cmd.add("-jar");
        cmd.add(jarPath);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir.toFile());
        pb.inheritIO();
        pb.environment().remove("SteamAppId");
        pb.environment().remove("SteamGameId");
        return pb;
    }

    /**
     * Stages a dedicated runtime copy of {@code sourceJar} under {@code dataDir/runtime-jars/} so
     * rebuilding or replacing {@code Mindustry.jar} while the game is open can never invalidate the
     * running JVM's open {@code ZipFile} central directory or trigger lazy {@code NoClassDefFoundError}.
     * Best-effort cleans up stale unlocked staged JARs from previous sessions.
     */
    public static Path stageRuntimeJar(Path sourceJar, Path dataDir) throws IOException{
        if(sourceJar == null || !Files.isRegularFile(sourceJar)){
            return sourceJar;
        }
        Path stageDir = dataDir.resolve("runtime-jars");
        Files.createDirectories(stageDir);

        // Best-effort cleanup of older staged copies (still-running copies stay locked on Windows and are skipped).
        try(DirectoryStream<Path> ds = Files.newDirectoryStream(stageDir, "Mindustry-run-*.jar")){
            for(Path old : ds){
                try{
                    Files.deleteIfExists(old);
                }catch(IOException ignored){
                }
            }
        }catch(IOException ignored){
        }

        Path staged = stageDir.resolve("Mindustry-run-" + System.currentTimeMillis() + "-" + (System.nanoTime() & 0xffffL) + ".jar");
        Files.copy(sourceJar, staged, StandardCopyOption.REPLACE_EXISTING);
        return staged;
    }

    public static Process launch(Path gameJar, LauncherConfig config, Path dataDir, String pCoreMask) throws IOException{
        Path steamPath = (config.isSteamMode() && config.steamDir != null && !config.steamDir.trim().isEmpty())
            ? Paths.get(config.steamDir) : null;
        Files.createDirectories(dataDir);
        if(steamPath != null && Files.isDirectory(steamPath)){
            Files.createDirectories(steamPath.resolve("saves"));
        }

        Path runtimeJar = stageRuntimeJar(gameJar, dataDir);
        Path javaExe = resolveJavaExecutable(steamPath);
        int targetMajor = detectJavaMajorForBinary(javaExe);
        ProcessBuilder pb = buildProcessBuilder(javaExe, runtimeJar, config, dataDir, pCoreMask, SteamLocator.isWindows(), targetMajor);
        return pb.start();
    }

    public static Process launchWithoutSteam(
        Path gameJar,
        LauncherConfig config,
        Path dataDir,
        String pCoreMask,
        boolean useSteamSaves
    ) throws IOException{
        boolean steamSaves = useSteamSaves
            && config != null
            && config.steamDir != null
            && !config.steamDir.trim().isEmpty();
        Path steamPath = (config != null && config.steamDir != null && !config.steamDir.trim().isEmpty())
            ? Paths.get(config.steamDir) : null;
        Path workDir = steamSaves ? steamPath : dataDir;
        Files.createDirectories(dataDir);
        Files.createDirectories(workDir.resolve("saves"));

        Path runtimeJar = stageRuntimeJar(gameJar, dataDir);
        Path javaExe = resolveJavaExecutable(steamPath);
        int targetMajor = detectJavaMajorForBinary(javaExe);
        ProcessBuilder pb = buildNoSteamProcessBuilder(javaExe, runtimeJar, config, dataDir, pCoreMask, SteamLocator.isWindows(), useSteamSaves, targetMajor);
        return pb.start();
    }
}
