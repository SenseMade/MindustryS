package mindustry.launcher;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/**
 * Auto-detects the local Steam Mindustry installation directory without modifying any Steam files.
 */
public final class SteamLocator{
    private static final Pattern VDF_PAIR = Pattern.compile("\"([^\"]+)\"\\s+\"((?:\\\\.|[^\"])*)\"");

    private SteamLocator(){
    }

    public static boolean isWindows(){
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    public static boolean isMac(){
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    public static boolean isValidSteamMindustryDir(Path dir){
        if(dir == null || !Files.isDirectory(dir)) return false;
        return Files.exists(dir.resolve("steam_api64.dll"))
            || Files.exists(dir.resolve("libsteam_api.so"))
            || Files.exists(dir.resolve("libsteam_api.dylib"))
            || Files.exists(dir.resolve("steam_appid.txt"))
            || Files.isDirectory(dir.resolve("saves"));
    }

    public static Optional<Path> detectSteamMindustryDir(){
        Set<Path> libraryRoots = new LinkedHashSet<>();
        for(Path root : detectSteamRootDirs()){
            libraryRoots.add(root);
            Path vdf = root.resolve("steamapps").resolve("libraryfolders.vdf");
            if(Files.isRegularFile(vdf)){
                try{
                    String content = new String(Files.readAllBytes(vdf), StandardCharsets.UTF_8);
                    for(String lib : parseLibraryFoldersVdf(content)){
                        libraryRoots.add(Paths.get(lib));
                    }
                }catch(IOException ignored){
                }
            }
        }

        for(Path lib : libraryRoots){
            Path candidate = lib.resolve("steamapps").resolve("common").resolve("Mindustry");
            if(isValidSteamMindustryDir(candidate)){
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    public static List<Path> detectSteamRootDirs(){
        List<Path> candidates = new ArrayList<>();
        String home = System.getProperty("user.home", ".");

        if(isWindows()){
            String regPath = queryWindowsSteamPath();
            if(regPath != null && !regPath.trim().isEmpty()){
                candidates.add(Paths.get(regPath));
            }
            String pf86 = System.getenv("ProgramFiles(x86)");
            if(pf86 != null && !pf86.trim().isEmpty()){
                candidates.add(Paths.get(pf86, "Steam"));
            }
            candidates.add(Paths.get("C:\\Program Files (x86)\\Steam"));
            candidates.add(Paths.get("C:\\Program Files\\Steam"));
        }else if(isMac()){
            candidates.add(Paths.get(home, "Library", "Application Support", "Steam"));
        }else{
            candidates.add(Paths.get(home, ".local", "share", "Steam"));
            candidates.add(Paths.get(home, ".steam", "steam"));
            candidates.add(Paths.get(home, ".var", "app", "com.valvesoftware.Steam", ".local", "share", "Steam"));
        }

        Set<Path> existing = new LinkedHashSet<>();
        for(Path root : candidates){
            if(root != null && Files.isDirectory(root)){
                existing.add(root.toAbsolutePath().normalize());
            }
        }
        return new ArrayList<>(existing);
    }

    public static void openSteamGameUri(String appId) throws IOException{
        String uri = "steam://rungameid/" + appId;
        if(isWindows()){
            new ProcessBuilder("cmd.exe", "/c", "start", "\"\"", uri).start();
        }else if(isMac()){
            new ProcessBuilder("open", uri).start();
        }else{
            new ProcessBuilder("xdg-open", uri).start();
        }
    }

    public static List<String> parseLibraryFoldersVdf(String vdfContent){
        List<String> libraries = new ArrayList<>();
        if(vdfContent == null || vdfContent.trim().isEmpty()) return libraries;

        Set<String> seen = new LinkedHashSet<>();
        Matcher m = VDF_PAIR.matcher(vdfContent);
        while(m.find()){
            String key = m.group(1);
            String rawVal = m.group(2);
            boolean isPathKey = "path".equalsIgnoreCase(key)
                || (isNumeric(key) && (rawVal.contains("/") || rawVal.contains("\\") || rawVal.contains(":")));
            if(!isPathKey) continue;

            String unescaped = rawVal.replace("\\\\", "\\").trim();
            if(!unescaped.isEmpty() && seen.add(unescaped)){
                libraries.add(unescaped);
            }
        }
        return libraries;
    }

    private static boolean isNumeric(String s){
        if(s == null || s.isEmpty()) return false;
        for(int i = 0; i < s.length(); i++){
            if(!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    private static String queryWindowsSteamPath(){
        try{
            Process proc = new ProcessBuilder("reg", "query", "HKCU\\Software\\Valve\\Steam", "/v", "SteamPath")
                .redirectErrorStream(true)
                .start();
            boolean finished = proc.waitFor(3, TimeUnit.SECONDS);
            if(!finished){
                proc.destroyForcibly();
                return null;
            }
            String out = readAllUtf8(proc.getInputStream());
            for(String line : out.split("\\r?\\n")){
                String trimmed = line.trim();
                if(trimmed.startsWith("SteamPath")){
                    int regIdx = trimmed.indexOf("REG_SZ");
                    if(regIdx >= 0){
                        return trimmed.substring(regIdx + 6).trim().replace('/', '\\');
                    }
                }
            }
        }catch(Exception ignored){
        }
        return null;
    }

    static String readAllUtf8(InputStream in) throws IOException{
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while((n = in.read(buf)) >= 0){
            baos.write(buf, 0, n);
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }
}
