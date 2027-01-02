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

    /**
     * Parses a filesystem path safely, stripping stray surrounding quotes and returning {@code null}
     * instead of throwing {@link InvalidPathException} on malformed registry/VDF/user input.
     */
    public static Path safePath(String raw){
        if(raw == null) return null;
        String trimmed = raw.trim();
        if(trimmed.length() >= 2 && ((trimmed.startsWith("\"") && trimmed.endsWith("\"")) || (trimmed.startsWith("'") && trimmed.endsWith("'")))){
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        if(trimmed.isEmpty()) return null;
        try{
            return Paths.get(trimmed);
        }catch(InvalidPathException e){
            return null;
        }
    }

    public static boolean hasSteamMindustryJson(Path dir){
        return dir != null && Files.isRegularFile(dir.resolve("Mindustry.json"));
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
                        Path libPath = safePath(lib);
                        if(libPath != null) libraryRoots.add(libPath);
                    }
                }catch(IOException ignored){
                }
            }
        }

        // Pass 1: prefer a Steam Mindustry folder that actually has Mindustry.json
        for(Path lib : libraryRoots){
            Path candidate = lib.resolve("steamapps").resolve("common").resolve("Mindustry");
            if(hasSteamMindustryJson(candidate)){
                return Optional.of(candidate);
            }
        }
        // Pass 2: fallback to other Steam markers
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
            Path regPath = safePath(queryWindowsRegValue("HKCU\\Software\\Valve\\Steam", "SteamPath"));
            if(regPath != null){
                candidates.add(regPath);
            }
            Path regInstall = safePath(queryWindowsRegValue("HKLM\\SOFTWARE\\WOW6432Node\\Valve\\Steam", "InstallPath"));
            if(regInstall != null){
                candidates.add(regInstall);
            }
            String pf86 = System.getenv("ProgramFiles(x86)");
            if(pf86 != null && !pf86.trim().isEmpty()){
                Path pf86Steam = safePath(pf86);
                if(pf86Steam != null) candidates.add(pf86Steam.resolve("Steam"));
            }
            String[] drives = {"C:", "D:", "E:", "F:", "G:", "H:"};
            for(String d : drives){
                candidates.add(Paths.get(d + "\\Steam"));
                candidates.add(Paths.get(d + "\\SteamLibrary"));
                candidates.add(Paths.get(d + "\\Program Files (x86)\\Steam"));
                candidates.add(Paths.get(d + "\\Program Files\\Steam"));
                candidates.add(Paths.get(d + "\\Games\\Steam"));
                candidates.add(Paths.get(d + "\\Games\\SteamLibrary"));
            }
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

    private static String queryWindowsRegValue(String key, String valueName){
        try{
            Process proc = new ProcessBuilder("reg", "query", key, "/v", valueName)
                .redirectErrorStream(true)
                .start();
            boolean finished = proc.waitFor(3, TimeUnit.SECONDS);
            if(!finished){
                proc.destroyForcibly();
                return null;
            }
            // Windows reg.exe outputs in the active ANSI/OEM codepage (not UTF-8), so decode with system default charset
            String out = readAllSystemCharset(proc.getInputStream());
            for(String line : out.split("\\r?\\n")){
                String trimmed = line.trim();
                if(trimmed.startsWith(valueName)){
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

    static String readAllSystemCharset(InputStream in) throws IOException{
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while((n = in.read(buf)) >= 0){
            baos.write(buf, 0, n);
        }
        return new String(baos.toByteArray(), java.nio.charset.Charset.defaultCharset());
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
