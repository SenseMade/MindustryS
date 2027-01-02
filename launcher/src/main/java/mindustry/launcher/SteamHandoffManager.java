package mindustry.launcher;

import java.io.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;

/**
 * Manages temporary, instant-revert {@code Mindustry.json} handoff for native Steam launching
 * without leaving extra files in the Steam installation directory.
 */
public final class SteamHandoffManager{
    public static final String PROP_RESTORE_TARGET = "mindustry.multicore.restore.target";
    public static final String PROP_RESTORE_BACKUP = "mindustry.multicore.restore.backup";
    public static final String PROP_RESTORE_MARKER = "mindustry.multicore.restore.marker";
    public static final String PROP_RESTORE_PENDING = "mindustry.multicore.restore.pending";
    public static final String PROP_AFFINITY = "mindustry.multicore.affinity";
    public static final String PROP_STEAM = "mindustry.steam";
    public static final String PROP_STEAM_DIR = "mindustry.steam.dir";

    public static final String BACKUP_FILE_NAME = "mindustry-json-vanilla.bak";
    public static final String PENDING_FILE_NAME = "steam-handoff-pending.properties";
    public static final String MARKER_FILE_NAME = "steam-handoff-active.marker";

    private SteamHandoffManager(){
    }

    static boolean isAsciiOnly(String s){
        if(s == null) return true;
        for(int i = 0; i < s.length(); i++){
            if(s.charAt(i) > 127) return false;
        }
        return true;
    }

    /**
     * Returns an ASCII-safe directory for Packr ({@code Mindustry.exe}) Steam handoff files on Windows.
     * Packr passes {@code Mindustry.json} strings via ANSI {@code JNI_CreateJavaVM}, so non-ASCII Windows
     * usernames under {@code %LOCALAPPDATA%} can break classpath/property lookup unless staged in an ASCII path.
     */
    public static Path resolveHandoffDir(Path dataDir){
        if(dataDir == null || !SteamLocator.isWindows()) return dataDir;
        String norm = dataDir.toAbsolutePath().normalize().toString();
        if(isAsciiOnly(norm)) return dataDir;

        String pub = System.getenv("PUBLIC");
        Path pubPath = SteamLocator.safePath(pub);
        if(pubPath == null) pubPath = SteamLocator.safePath("C:\\Users\\Public");
        if(pubPath != null && isAsciiOnly(pubPath.toAbsolutePath().normalize().toString())){
            Path candidate = pubPath.resolve("MindustryS-Handoff");
            try{
                Files.createDirectories(candidate);
                return candidate;
            }catch(IOException ignored){
            }
        }
        return dataDir;
    }

    public static final class HandoffSession{
        private final Path targetJson;
        private final Path backupFile;
        private final Path markerFile;
        private final Path pendingFile;
        private final AtomicBoolean restored = new AtomicBoolean(false);

        HandoffSession(Path targetJson, Path backupFile, Path markerFile, Path pendingFile){
            this.targetJson = targetJson;
            this.backupFile = backupFile;
            this.markerFile = markerFile;
            this.pendingFile = pendingFile;
        }

        public Path targetJson(){
            return targetJson;
        }

        public Path backupFile(){
            return backupFile;
        }

        public Path markerFile(){
            return markerFile;
        }

        public Path pendingFile(){
            return pendingFile;
        }

        public boolean isAcknowledged(){
            return !Files.exists(markerFile);
        }

        public void cleanupAfterAck(){
            try{
                Files.deleteIfExists(pendingFile);
            }catch(IOException ignored){
            }
            try{
                Files.deleteIfExists(backupFile);
            }catch(IOException ignored){
            }
        }

        public synchronized boolean restoreVanillaNow(){
            if(restored.get()){
                return false;
            }
            boolean didRestore = false;
            try{
                if(Files.isRegularFile(backupFile)){
                    byte[] original = Files.readAllBytes(backupFile);
                    Files.write(targetJson, original);
                    Files.deleteIfExists(backupFile);
                    didRestore = true;
                }
                Files.deleteIfExists(pendingFile);
                Files.deleteIfExists(markerFile);
                restored.set(true);
            }catch(IOException ignored){
            }
            return didRestore;
        }
    }

    public static boolean recoverPendingHandoff(Path dataDir){
        if(dataDir == null) return false;
        boolean recovered = recoverPendingHandoffInDir(dataDir);
        Path handoffDir = resolveHandoffDir(dataDir);
        if(handoffDir != null && !handoffDir.equals(dataDir)){
            recovered |= recoverPendingHandoffInDir(handoffDir);
        }
        return recovered;
    }

    private static boolean recoverPendingHandoffInDir(Path dir){
        if(dir == null) return false;
        Path pendingFile = dir.resolve(PENDING_FILE_NAME);
        Path backupFile = dir.resolve(BACKUP_FILE_NAME);
        Path markerFile = dir.resolve(MARKER_FILE_NAME);

        boolean recovered = false;
        if(Files.isRegularFile(pendingFile)){
            Properties props = new Properties();
            try(Reader reader = Files.newBufferedReader(pendingFile, StandardCharsets.UTF_8)){
                props.load(reader);
            }catch(IOException ignored){
            }
            Path targetPath = SteamLocator.safePath(props.getProperty("targetPath", ""));
            if(targetPath != null && Files.isRegularFile(backupFile)){
                try{
                    byte[] original = Files.readAllBytes(backupFile);
                    Files.write(targetPath, original);
                    Files.deleteIfExists(backupFile);
                    recovered = true;
                }catch(IOException ignored){
                    return false;
                }
            }
            try{
                Files.deleteIfExists(pendingFile);
            }catch(IOException ignored){
            }
        }
        try{
            Files.deleteIfExists(markerFile);
        }catch(IOException ignored){
        }
        return recovered;
    }

    /** Resolves Steam's Mindustry.json across Windows/Linux and macOS (.app/Contents/Resources). */
    public static Path resolveSteamConfigJson(Path steamDir){
        if(steamDir == null) return null;
        Path direct = steamDir.resolve("Mindustry.json").toAbsolutePath().normalize();
        if(Files.isRegularFile(direct)) return direct;
        Path macApp = steamDir.resolve("Mindustry.app").resolve("Contents").resolve("Resources").resolve("Mindustry.json").toAbsolutePath().normalize();
        if(Files.isRegularFile(macApp)) return macApp;
        return direct;
    }

    public static HandoffSession prepareHandoff(Path steamDir, Path gameJar, Path dataDir, String affinityHexMask) throws IOException{
        if(steamDir == null){
            throw new IOException("Steam Mindustry directory is not configured.");
        }
        if(gameJar == null || !Files.isRegularFile(gameJar)){
            throw new IOException("Game JAR does not exist: " + gameJar);
        }

        recoverPendingHandoff(dataDir);

        Path targetJson = resolveSteamConfigJson(steamDir);
        if(targetJson == null || !Files.isRegularFile(targetJson)){
            throw new IOException("Steam Mindustry.json not found under: " + steamDir);
        }
        if(!canOpenForWrite(targetJson)){
            throw new IOException("Steam Mindustry.json is not writable: " + targetJson);
        }

        Path handoffDir = resolveHandoffDir(dataDir);
        Files.createDirectories(handoffDir);
        Path savesDir = steamDir.resolve("saves");
        Files.createDirectories(savesDir);

        byte[] vanillaBytes = Files.readAllBytes(targetJson);
        String vanillaText = new String(vanillaBytes, StandardCharsets.UTF_8);
        if(vanillaText.contains(PROP_RESTORE_TARGET)){
            throw new IOException("Steam Mindustry.json appears to be in an unrecovered patched state with no backup. Verify game files in Steam to restore it.");
        }

        Path backupFile = handoffDir.resolve(BACKUP_FILE_NAME).toAbsolutePath().normalize();
        Path pendingFile = handoffDir.resolve(PENDING_FILE_NAME).toAbsolutePath().normalize();
        Path markerFile = handoffDir.resolve(MARKER_FILE_NAME).toAbsolutePath().normalize();
        Path errorLogFile = savesDir.resolve("hs_err_pid%p.log").toAbsolutePath().normalize();

        boolean enableNativeAccess = GameProcessLauncher.detectSteamJreMajorVersion(steamDir) >= 22;
        String patchedJson = buildPatchedMindustryJson(
            vanillaText,
            gameJar,
            targetJson,
            backupFile,
            markerFile,
            pendingFile,
            errorLogFile,
            affinityHexMask,
            enableNativeAccess
        );

        Files.write(backupFile, vanillaBytes);

        Properties pendingProps = new Properties();
        pendingProps.setProperty("targetPath", targetJson.toString());
        try(Writer writer = Files.newBufferedWriter(pendingFile, StandardCharsets.UTF_8)){
            pendingProps.store(writer, "Pending Mindustry.json handoff");
        }
        Files.write(markerFile, "pending".getBytes(StandardCharsets.UTF_8));

        try{
            Files.write(targetJson, patchedJson.getBytes(StandardCharsets.UTF_8));
        }catch(IOException writeEx){
            HandoffSession rollback = new HandoffSession(targetJson, backupFile, markerFile, pendingFile);
            rollback.restoreVanillaNow();
            throw writeEx;
        }

        return new HandoffSession(targetJson, backupFile, markerFile, pendingFile);
    }

    public static String buildPatchedMindustryJson(
        String vanillaJson,
        Path gameJar,
        Path targetJson,
        Path backupFile,
        Path markerFile,
        Path pendingFile,
        Path errorLogFile,
        String affinityHexMask
    ) throws IOException{
        return buildPatchedMindustryJson(vanillaJson, gameJar, targetJson, backupFile, markerFile, pendingFile, errorLogFile, affinityHexMask, false);
    }

    public static String buildPatchedMindustryJson(
        String vanillaJson,
        Path gameJar,
        Path targetJson,
        Path backupFile,
        Path markerFile,
        Path pendingFile,
        Path errorLogFile,
        String affinityHexMask,
        boolean enableNativeAccess
    ) throws IOException{
        if(vanillaJson == null || vanillaJson.trim().isEmpty()){
            throw new IOException("Vanilla Mindustry.json is empty.");
        }
        if(vanillaJson.contains(PROP_RESTORE_TARGET)){
            throw new IOException("Vanilla Mindustry.json already contains restore properties.");
        }
        if(gameJar == null){
            throw new IOException("Game JAR path is required.");
        }

        int[] classPathSpan = findJsonArraySpan(vanillaJson, "classPath");
        if(classPathSpan == null){
            throw new IOException("Invalid Mindustry.json: missing classPath array.");
        }

        String jarStr = escapeJson(gameJar.toAbsolutePath().normalize().toString());
        String newClassPathArray = "[\n    \"" + jarStr + "\"\n  ]";
        String result = vanillaJson.substring(0, classPathSpan[0])
            + newClassPathArray
            + vanillaJson.substring(classPathSpan[1]);

        List<String> extraVmArgs = new ArrayList<>();
        if(enableNativeAccess){
            extraVmArgs.add("--enable-native-access=ALL-UNNAMED");
        }
        if(errorLogFile != null){
            extraVmArgs.add("-XX:ErrorFile=" + errorLogFile.toAbsolutePath().normalize().toString());
        }
        if(targetJson != null){
            extraVmArgs.add("-D" + PROP_RESTORE_TARGET + "=" + targetJson.toAbsolutePath().normalize().toString());
        }
        if(backupFile != null){
            extraVmArgs.add("-D" + PROP_RESTORE_BACKUP + "=" + backupFile.toAbsolutePath().normalize().toString());
        }
        if(markerFile != null){
            extraVmArgs.add("-D" + PROP_RESTORE_MARKER + "=" + markerFile.toAbsolutePath().normalize().toString());
        }
        if(pendingFile != null){
            extraVmArgs.add("-D" + PROP_RESTORE_PENDING + "=" + pendingFile.toAbsolutePath().normalize().toString());
        }
        if(affinityHexMask != null && !affinityHexMask.trim().isEmpty()){
            extraVmArgs.add("-D" + PROP_AFFINITY + "=" + affinityHexMask.trim());
        }
        if(targetJson != null && targetJson.getParent() != null){
            extraVmArgs.add("-D" + PROP_STEAM_DIR + "=" + targetJson.getParent().toAbsolutePath().normalize().toString());
        }
        extraVmArgs.add("-D" + PROP_STEAM + "=true");

        int[] vmArgsSpan = findJsonArraySpan(result, "vmArgs");
        if(vmArgsSpan != null){
            List<String> merged = parseJsonStringArray(result.substring(vmArgsSpan[0], vmArgsSpan[1]));
            merged.addAll(extraVmArgs);
            result = result.substring(0, vmArgsSpan[0])
                + formatJsonStringArray(merged)
                + result.substring(vmArgsSpan[1]);
        }else{
            int closeBrace = result.lastIndexOf('}');
            if(closeBrace < 0){
                throw new IOException("Invalid Mindustry.json: missing closing brace.");
            }
            String beforeClose = result.substring(0, closeBrace);
            String trimmedBefore = beforeClose.replaceAll("\\s+$", "");
            boolean needsComma = !trimmedBefore.endsWith("{") && !trimmedBefore.endsWith(",");
            String prefix = needsComma ? trimmedBefore + ",\n" : trimmedBefore + "\n";
            result = prefix + "  \"vmArgs\": " + formatJsonStringArray(extraVmArgs) + "\n}\n";
        }

        return result;
    }

    private static int[] findJsonArraySpan(String json, String key){
        int len = json.length();
        int i = 0;
        int depth = 0;
        while(i < len){
            char c = json.charAt(i);
            if(c == '{'){
                depth++;
                i++;
            }else if(c == '}'){
                depth--;
                i++;
            }else if(c == '"'){
                int endQuote = findEndOfJsonString(json, i);
                if(endQuote < 0) return null;
                String str = unescapeJson(json.substring(i + 1, endQuote));
                i = endQuote + 1;
                if(depth == 1 && key.equals(str)){
                    int j = skipWhitespace(json, i);
                    if(j < len && json.charAt(j) == ':'){
                        j = skipWhitespace(json, j + 1);
                        if(j < len && json.charAt(j) == '['){
                            int arrEnd = findEndOfJsonArray(json, j);
                            if(arrEnd > j){
                                return new int[]{j, arrEnd + 1};
                            }
                        }
                    }
                }
            }else{
                i++;
            }
        }
        return null;
    }

    private static int findEndOfJsonString(String json, int openQuoteIdx){
        int i = openQuoteIdx + 1;
        int len = json.length();
        while(i < len){
            char c = json.charAt(i);
            if(c == '\\'){
                i += 2;
            }else if(c == '"'){
                return i;
            }else{
                i++;
            }
        }
        return -1;
    }

    private static int findEndOfJsonArray(String json, int openBracketIdx){
        int i = openBracketIdx;
        int len = json.length();
        int depth = 0;
        while(i < len){
            char c = json.charAt(i);
            if(c == '"'){
                int endQuote = findEndOfJsonString(json, i);
                if(endQuote < 0) return -1;
                i = endQuote + 1;
            }else if(c == '['){
                depth++;
                i++;
            }else if(c == ']'){
                depth--;
                if(depth == 0){
                    return i;
                }
                i++;
            }else{
                i++;
            }
        }
        return -1;
    }

    private static int skipWhitespace(String s, int idx){
        int i = idx;
        while(i < s.length() && Character.isWhitespace(s.charAt(i))){
            i++;
        }
        return i;
    }

    private static List<String> parseJsonStringArray(String arrayText){
        List<String> items = new ArrayList<>();
        int i = 0;
        int len = arrayText.length();
        while(i < len){
            char c = arrayText.charAt(i);
            if(c == '"'){
                int endQuote = findEndOfJsonString(arrayText, i);
                if(endQuote < 0) break;
                items.add(unescapeJson(arrayText.substring(i + 1, endQuote)));
                i = endQuote + 1;
            }else{
                i++;
            }
        }
        return items;
    }

    private static String formatJsonStringArray(List<String> items){
        if(items.isEmpty()){
            return "[]";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[\n");
        for(int i = 0; i < items.size(); i++){
            sb.append("    \"").append(escapeJson(items.get(i))).append("\"");
            if(i + 1 < items.size()){
                sb.append(",");
            }
            sb.append("\n");
        }
        sb.append("  ]");
        return sb.toString();
    }

    private static String escapeJson(String raw){
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for(int i = 0; i < raw.length(); i++){
            char c = raw.charAt(i);
            switch(c){
                case '\\':
                    sb.append("\\\\");
                    break;
                case '"':
                    sb.append("\\\"");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }

    private static String unescapeJson(String escaped){
        StringBuilder sb = new StringBuilder(escaped.length());
        for(int i = 0; i < escaped.length(); i++){
            char c = escaped.charAt(i);
            if(c == '\\' && i + 1 < escaped.length()){
                char next = escaped.charAt(++i);
                switch(next){
                    case 'n':
                        sb.append('\n');
                        break;
                    case 'r':
                        sb.append('\r');
                        break;
                    case 't':
                        sb.append('\t');
                        break;
                    default:
                        sb.append(next);
                        break;
                }
            }else{
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static boolean canOpenForWrite(Path file){
        if(file == null || !Files.isRegularFile(file)) return false;
        if(Files.isWritable(file)) return true;
        try(FileChannel ignored = FileChannel.open(file, StandardOpenOption.WRITE)){
            return true;
        }catch(IOException | SecurityException e){
            return false;
        }
    }
}
