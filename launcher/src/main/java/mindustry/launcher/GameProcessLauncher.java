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
        List<Path> candidates = new ArrayList<>();
        if(steamDir != null){
            candidates.add(steamDir.resolve("jre").resolve("bin").resolve(binName));
        }

        String javaHome = System.getenv("JAVA_HOME");
        if(javaHome != null && !javaHome.trim().isEmpty()){
            candidates.add(Paths.get(javaHome, "bin", binName));
        }

        if(SteamLocator.isWindows()){
            String[] roots = {
                System.getenv("ProgramFiles"),
                "C:\\Program Files"
            };
            String[] vendors = {
                "Eclipse Adoptium", "Java", "Microsoft", "Zulu", "BellSoft", "Amazon Corretto"
            };
            Set<Path> seenRoots = new LinkedHashSet<>();
            for(String r : roots){
                if(r == null || r.trim().isEmpty()) continue;
                for(String vendor : vendors){
                    Path vendorDir = Paths.get(r, vendor);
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

        if(useAffinity){
            cmd.add("cmd.exe");
            cmd.add("/c");
            cmd.add("start");
            cmd.add("\"\"");
            cmd.add("/b");
            cmd.add("/affinity");
            cmd.add(pCoreMask);
        }

        cmd.add(javaCmd);
        cmd.add("-XX:+ShowCodeDetailsInExceptionMessages");
        cmd.add(errorFlag);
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

        if(useAffinity){
            cmd.add("cmd.exe");
            cmd.add("/c");
            cmd.add("start");
            cmd.add("\"\"");
            cmd.add("/b");
            cmd.add("/affinity");
            cmd.add(pCoreMask);
        }

        cmd.add(javaCmd);
        cmd.add("-XX:+ShowCodeDetailsInExceptionMessages");
        cmd.add(errorFlag);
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

    public static Process launch(Path gameJar, LauncherConfig config, Path dataDir, String pCoreMask) throws IOException{
        Path steamPath = (config.isSteamMode() && config.steamDir != null && !config.steamDir.trim().isEmpty())
            ? Paths.get(config.steamDir) : null;
        Files.createDirectories(dataDir);
        if(steamPath != null && Files.isDirectory(steamPath)){
            Files.createDirectories(steamPath.resolve("saves"));
        }

        Path javaExe = resolveJavaExecutable(steamPath);
        ProcessBuilder pb = buildProcessBuilder(javaExe, gameJar, config, dataDir, pCoreMask, SteamLocator.isWindows());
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

        Path javaExe = resolveJavaExecutable(steamPath);
        ProcessBuilder pb = buildNoSteamProcessBuilder(javaExe, gameJar, config, dataDir, pCoreMask, SteamLocator.isWindows(), useSteamSaves);
        return pb.start();
    }
}
