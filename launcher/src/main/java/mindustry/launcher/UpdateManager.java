package mindustry.launcher;

import java.io.*;
import java.net.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.text.*;
import java.util.*;
import java.util.jar.*;

/**
 * Resolves local cached builds or checks GitHub Releases for newer Mindustry Multi-Core JARs
 * using pure JDK 8 {@link HttpURLConnection} and SHA-256 verification.
 */
public final class UpdateManager{
    public static final String LAUNCHER_ASSET_NAME = "MindustryS-Launcher.jar";
    private static final String USER_AGENT = "Mindustry-MultiCore-Launcher/1.0";
    private static final int MAX_REDIRECTS = 5;

    public static final class LauncherSelfUpdateInfo{
        private final String tagName;
        private final String downloadUrl;
        private final String expectedSha256;

        public LauncherSelfUpdateInfo(String tagName, String downloadUrl, String expectedSha256){
            this.tagName = tagName == null ? "" : tagName;
            this.downloadUrl = downloadUrl == null ? "" : downloadUrl;
            this.expectedSha256 = expectedSha256 == null ? "" : expectedSha256;
        }

        public String tagName(){ return tagName; }
        public String downloadUrl(){ return downloadUrl; }
        public String expectedSha256(){ return expectedSha256; }
    }

    private UpdateManager(){
    }

    public static final class ReleaseInfo{
        private final String tagName;
        private final Map<String, String> assets;

        public ReleaseInfo(String tagName, Map<String, String> assets){
            this.tagName = tagName;
            this.assets = assets;
        }

        public String tagName(){
            return tagName;
        }

        public Map<String, String> assets(){
            return assets;
        }
    }

    public static final class UpdateCheckResult{
        public enum State{
            UPDATE_AVAILABLE,
            UP_TO_DATE,
            NO_REPO,
            OFFLINE_OR_NONE
        }

        private final State state;
        private final String latestTag;
        private final String assetName;
        private final String detail;

        public UpdateCheckResult(State state, String latestTag, String assetName, String detail){
            this.state = state;
            this.latestTag = latestTag == null ? "" : latestTag;
            this.assetName = assetName == null ? "" : assetName;
            this.detail = detail == null ? "" : detail;
        }

        public State state(){ return state; }
        public String latestTag(){ return latestTag; }
        public String assetName(){ return assetName; }
        public String detail(){ return detail; }
    }

    public interface ProgressListener{
        void onProgress(String status, long bytesRead, long totalBytes);
    }

    static UpdateCheckResult evaluateUpdateCheck(LauncherConfig config, Path dataDir, ReleaseInfo release){
        if(release == null){
            return new UpdateCheckResult(UpdateCheckResult.State.OFFLINE_OR_NONE, "", "", LauncherI18n.tr("update.norelease"));
        }
        String desiredAsset = config.targetAssetName();
        String assetName = release.assets().containsKey(desiredAsset) ? desiredAsset
            : (release.assets().containsKey("Mindustry.jar") ? "Mindustry.jar" : null);
        if(assetName == null){
            return new UpdateCheckResult(UpdateCheckResult.State.OFFLINE_OR_NONE, release.tagName(), "", LauncherI18n.tr("update.nojar"));
        }
        Path cachedJar = dataDir != null ? dataDir.resolve(assetName) : null;
        String latestTag = release.tagName() == null ? "" : release.tagName().trim();
        boolean upToDate = !latestTag.isEmpty()
            && latestTag.equals(config.installedTag)
            && cachedJar != null
            && Files.isRegularFile(cachedJar);
        if(upToDate){
            return new UpdateCheckResult(UpdateCheckResult.State.UP_TO_DATE, latestTag, assetName, LauncherI18n.trf("update.uptodate", latestTag));
        }
        return new UpdateCheckResult(UpdateCheckResult.State.UPDATE_AVAILABLE, latestTag, assetName,
            latestTag.isEmpty() ? LauncherI18n.tr("update.available") : LauncherI18n.trf("update.available.tag", latestTag));
    }

    /**
     * Performs a lightweight read-only check against GitHub Releases without downloading the JAR.
     */
    public static UpdateCheckResult checkForUpdate(LauncherConfig config, Path dataDir){
        return checkForUpdate(config, dataDir, null);
    }

    /**
     * Performs a lightweight read-only check against GitHub Releases without downloading JARs.
     * Also checks whether {@code MindustryS-Launcher.jar} has a newer SHA-256 in {@code checksums.sha256}
     * when {@code selfJar} is provided.
     */
    public static UpdateCheckResult checkForUpdate(LauncherConfig config, Path dataDir, Path selfJar){
        String repo = (config == null || config.githubRepo == null) ? "" : config.githubRepo.trim();
        if(repo.isEmpty()){
            return new UpdateCheckResult(UpdateCheckResult.State.NO_REPO, "", "", LauncherI18n.tr("update.norepo"));
        }
        try{
            ReleaseInfo release = fetchLatestRelease(repo);
            UpdateCheckResult gameRes = evaluateUpdateCheck(config, dataDir, release);
            if(gameRes.state() == UpdateCheckResult.State.UP_TO_DATE && selfJar != null){
                LauncherSelfUpdateInfo launcherUpdate = evaluateLauncherSelfUpdate(release, selfJar, fetchReleaseChecksums(release));
                if(launcherUpdate != null){
                    String tag = launcherUpdate.tagName();
                    return new UpdateCheckResult(
                        UpdateCheckResult.State.UPDATE_AVAILABLE,
                        tag,
                        LAUNCHER_ASSET_NAME,
                        tag.isEmpty() ? LauncherI18n.tr("update.available") : LauncherI18n.trf("update.available.tag", tag)
                    );
                }
            }
            return gameRes;
        }catch(IOException e){
            return new UpdateCheckResult(UpdateCheckResult.State.OFFLINE_OR_NONE, "", "",
                LauncherI18n.trf("update.unavailable", e.getMessage()));
        }
    }

    private static String fetchReleaseChecksums(ReleaseInfo release){
        if(release == null) return null;
        String checksumUrl = release.assets().get("checksums.sha256");
        if(checksumUrl == null || checksumUrl.trim().isEmpty()) return null;
        try{
            return fetchText(checksumUrl, null);
        }catch(IOException ignored){
            return null;
        }
    }

    /**
     * Fetches the latest GitHub release metadata once for {@code config.githubRepo} so callers can
     * reuse a single API request across launcher self-update and game JAR update checks.
     */
    public static ReleaseInfo fetchLatestReleaseForConfig(LauncherConfig config) throws IOException{
        String repo = (config == null || config.githubRepo == null) ? "" : config.githubRepo.trim();
        if(repo.isEmpty()){
            throw new IOException("GitHub repo not configured.");
        }
        return fetchLatestRelease(repo);
    }

    /**
     * Reads the embedded {@code Implementation-Version} tag from a launcher JAR's manifest
     * (e.g. {@code "v0.6.3"} or {@code "dev"}), or {@code ""} if absent.
     */
    public static String readSelfVersionTag(Path selfJar){
        if(selfJar == null || !Files.isRegularFile(selfJar)) return "";
        try(JarFile jf = new JarFile(selfJar.toFile())){
            Manifest manifest = jf.getManifest();
            if(manifest == null) return "";
            String ver = manifest.getMainAttributes().getValue("Implementation-Version");
            return ver == null ? "" : ver.trim();
        }catch(IOException ignored){
            return "";
        }
    }

    /**
     * Compares two SemVer-like release tags (e.g. {@code v0.6.3} vs {@code v0.6.2} or {@code v0.10.0}).
     * Returns negative if {@code a < b}, {@code 0} if equal, positive if {@code a > b}.
     */
    static int compareSemVerTags(String a, String b){
        int[] pa = parseSemVerCore(a);
        int[] pb = parseSemVerCore(b);
        if(pa == null || pb == null){
            String na = a == null ? "" : a.trim();
            String nb = b == null ? "" : b.trim();
            return na.compareTo(nb);
        }
        for(int i = 0; i < 3; i++){
            if(pa[i] != pb[i]) return Integer.compare(pa[i], pb[i]);
        }
        boolean aPre = hasPrereleaseSuffix(a);
        boolean bPre = hasPrereleaseSuffix(b);
        if(aPre != bPre) return aPre ? -1 : 1;
        return 0;
    }

    private static int[] parseSemVerCore(String tag){
        if(tag == null) return null;
        String s = tag.trim();
        if(s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        if(dash >= 0) s = s.substring(0, dash);
        int plus = s.indexOf('+');
        if(plus >= 0) s = s.substring(0, plus);
        String[] parts = s.split("\\.");
        if(parts.length == 0 || parts.length > 4) return null;
        int[] nums = new int[3];
        try{
            for(int i = 0; i < Math.min(3, parts.length); i++){
                nums[i] = Integer.parseInt(parts[i]);
            }
            return nums;
        }catch(NumberFormatException e){
            return null;
        }
    }

    private static boolean hasPrereleaseSuffix(String tag){
        if(tag == null) return false;
        String s = tag.trim();
        int dash = s.indexOf('-');
        return dash >= 0 && dash + 1 < s.length();
    }

    static LauncherSelfUpdateInfo evaluateLauncherSelfUpdate(ReleaseInfo release, Path selfJar, String checksumsText){
        return evaluateLauncherSelfUpdate(release, selfJar, checksumsText, readSelfVersionTag(selfJar));
    }

    static LauncherSelfUpdateInfo evaluateLauncherSelfUpdate(ReleaseInfo release, Path selfJar, String checksumsText, String currentVersionTag){
        if(release == null || selfJar == null || !Files.isRegularFile(selfJar)) return null;
        String fileName = selfJar.getFileName() == null ? "" : selfJar.getFileName().toString().toLowerCase(Locale.ROOT);
        if(!fileName.endsWith(".jar")) return null;

        // Never overwrite an untagged local development build with an older GitHub release.
        String curVer = currentVersionTag == null ? "" : currentVersionTag.trim();
        if("dev".equalsIgnoreCase(curVer)){
            return null;
        }

        // Refuse to silently downgrade a newer tagged launcher to an older GitHub release tag.
        String remoteTag = release.tagName() == null ? "" : release.tagName().trim();
        if(!curVer.isEmpty() && !remoteTag.isEmpty() && compareSemVerTags(remoteTag, curVer) < 0){
            return null;
        }

        String downloadUrl = release.assets().get(LAUNCHER_ASSET_NAME);
        if(downloadUrl == null || downloadUrl.trim().isEmpty()) return null;

        String expectedHash = extractExpectedSha256(checksumsText, LAUNCHER_ASSET_NAME);
        if(expectedHash == null) return null;

        try{
            String currentHash = sha256Hex(selfJar);
            if(expectedHash.equalsIgnoreCase(currentHash)){
                return null;
            }
            return new LauncherSelfUpdateInfo(release.tagName(), downloadUrl, expectedHash);
        }catch(IOException e){
            return null;
        }
    }

    /**
     * Evaluates launcher self-update using an already-fetched {@link ReleaseInfo} to avoid duplicate GitHub API calls.
     */
    public static LauncherSelfUpdateInfo checkLauncherSelfUpdate(ReleaseInfo release, Path selfJar){
        if(release == null || selfJar == null || !Files.isRegularFile(selfJar)) return null;
        return evaluateLauncherSelfUpdate(release, selfJar, fetchReleaseChecksums(release));
    }

    /**
     * Checks whether the latest GitHub release contains a newer SHA-256-verified {@code MindustryS-Launcher.jar}
     * than the currently running {@code selfJar}. Returns {@code null} when up-to-date, offline, or not running from a JAR.
     */
    public static LauncherSelfUpdateInfo checkLauncherSelfUpdate(LauncherConfig config, Path selfJar){
        String repo = (config == null || config.githubRepo == null) ? "" : config.githubRepo.trim();
        if(repo.isEmpty() || selfJar == null || !Files.isRegularFile(selfJar)) return null;
        try{
            ReleaseInfo release = fetchLatestRelease(repo);
            return evaluateLauncherSelfUpdate(release, selfJar, fetchReleaseChecksums(release));
        }catch(IOException ignored){
            return null;
        }
    }

    /**
     * Downloads and SHA-256-verifies a newer launcher JAR into {@code dataDir/launcher-updates/}.
     */
    public static Path downloadVerifiedLauncherUpdate(LauncherSelfUpdateInfo info, Path dataDir, ProgressListener listener) throws IOException{
        if(info == null || info.downloadUrl().isEmpty() || info.expectedSha256().length() != 64){
            throw new IOException("Invalid launcher update metadata.");
        }
        Path updatesDir = dataDir.resolve("launcher-updates");
        Files.createDirectories(updatesDir);

        String safeTag = info.tagName().replaceAll("[^A-Za-z0-9._-]", "_");
        if(safeTag.isEmpty()) safeTag = "latest";
        Path staged = updatesDir.resolve("MindustryS-Launcher-" + safeTag + ".jar");
        Path part = updatesDir.resolve("MindustryS-Launcher-" + safeTag + ".jar.part");

        if(Files.isRegularFile(staged) && info.expectedSha256().equalsIgnoreCase(sha256Hex(staged))){
            return staged;
        }

        downloadFile(
            info.downloadUrl(),
            part,
            LauncherI18n.trf("update.launcher.downloading", info.tagName().isEmpty() ? LAUNCHER_ASSET_NAME : info.tagName()),
            listener
        );
        notify(listener, LauncherI18n.tr("update.verifying"), -1, -1);
        if(!info.expectedSha256().equalsIgnoreCase(sha256Hex(part))){
            Files.deleteIfExists(part);
            throw new IOException("SHA-256 checksum mismatch for " + LAUNCHER_ASSET_NAME);
        }
        Files.move(part, staged, StandardCopyOption.REPLACE_EXISTING);
        return staged;
    }

    public static Path resolveOrUpdateJar(
        LauncherConfig config,
        Path dataDir,
        Path configFile,
        Path launcherDir,
        ProgressListener listener
    ) throws IOException{
        return resolveOrUpdateJar(config, dataDir, configFile, launcherDir, null, listener);
    }

    public static Path resolveOrUpdateJar(
        LauncherConfig config,
        Path dataDir,
        Path configFile,
        Path launcherDir,
        ReleaseInfo preFetchedRelease,
        ProgressListener listener
    ) throws IOException{
        Files.createDirectories(dataDir);
        Path fallback = findLocalFallbackJar(config, dataDir, launcherDir);

        String repo = config.githubRepo == null ? "" : config.githubRepo.trim();
        if(repo.isEmpty() && preFetchedRelease == null){
            if(fallback != null){
                notify(listener, LauncherI18n.trf("update.local.ready", fallback.getFileName()), 1, 1);
                return fallback;
            }
            throw new IOException("No Mindustry JAR found locally. Place Mindustry.jar next to the launcher or configure a GitHub repo.");
        }

        try{
            ReleaseInfo release = preFetchedRelease;
            if(release == null){
                notify(listener, LauncherI18n.trf("status.check.checking", repo), -1, -1);
                release = fetchLatestRelease(repo);
            }
            String desiredAsset = config.targetAssetName();
            String assetName = release.assets().containsKey(desiredAsset) ? desiredAsset
                : (release.assets().containsKey("Mindustry.jar") ? "Mindustry.jar" : null);

            if(assetName == null){
                if(fallback != null){
                    notify(listener, LauncherI18n.tr("update.missing.jar"), 1, 1);
                    return fallback;
                }
                throw new IOException("Latest release '" + release.tagName() + "' does not contain " + desiredAsset + " or Mindustry.jar.");
            }

            Path cachedJar = dataDir.resolve(assetName);
            boolean upToDate = release.tagName() != null
                && release.tagName().equals(config.installedTag)
                && Files.isRegularFile(cachedJar);

            if(upToDate){
                notify(listener, LauncherI18n.trf("update.uptodate", release.tagName()), 1, 1);
                return cachedJar;
            }

            String downloadUrl = release.assets().get(assetName);
            Path partFile = dataDir.resolve(assetName + ".part");
            downloadFile(downloadUrl, partFile, LauncherI18n.trf("update.downloading", assetName, release.tagName()), listener);

            String checksumUrl = release.assets().get("checksums.sha256");
            if(checksumUrl != null){
                notify(listener, LauncherI18n.tr("update.verifying"), -1, -1);
                String checksumsText = fetchText(checksumUrl, null);
                if(!verifySha256(partFile, checksumsText, assetName)){
                    Files.deleteIfExists(partFile);
                    throw new IOException("SHA-256 checksum mismatch for " + assetName);
                }
            }

            Files.move(partFile, cachedJar, StandardCopyOption.REPLACE_EXISTING);
            config.installedTag = release.tagName() == null ? "" : release.tagName();
            if(configFile != null){
                config.save(configFile);
            }
            notify(listener, LauncherI18n.trf("update.updated", config.installedTag), 1, 1);
            return cachedJar;
        }catch(IOException e){
            if(fallback != null){
                notify(listener, LauncherI18n.tr("update.offline"), 1, 1);
                return fallback;
            }
            throw e;
        }
    }

    public static Path resolveLocalTestJar(LauncherConfig config, Path launcherDir) throws IOException{
        return resolveLocalTestJar(config, launcherDir, readManifestFallbackJars());
    }

    static Path resolveLocalTestJar(LauncherConfig config, Path launcherDir, List<Path> manifestFallbacks) throws IOException{
        if(config != null && config.localJarPath != null && !config.localJarPath.trim().isEmpty()){
            Path custom = Paths.get(config.localJarPath.trim());
            if(isGameJar(custom)) return custom;
        }
        if(launcherDir != null){
            Path adjGeneric = launcherDir.resolve("Mindustry.jar");
            if(isGameJar(adjGeneric)) return adjGeneric;

            Path adjSteam = launcherDir.resolve("Mindustry-steam.jar");
            if(isGameJar(adjSteam)) return adjSteam;

            Path workspaceDeploy = launcherDir.resolve("..").resolve("..").resolve("desktop").resolve("build").resolve("libs").resolve("Mindustry.jar").normalize();
            if(isGameJar(workspaceDeploy)) return workspaceDeploy;

            Path workspaceRoot = launcherDir.resolve("desktop").resolve("build").resolve("libs").resolve("Mindustry.jar").normalize();
            if(isGameJar(workspaceRoot)) return workspaceRoot;
        }
        if(manifestFallbacks != null){
            for(Path fallback : manifestFallbacks){
                if(isGameJar(fallback)) return fallback;
            }
        }
        throw new IOException("No local Mindustry.jar found. Place Mindustry.jar next to the launcher or select it via Local JAR.");
    }

    private static List<Path> readManifestFallbackJars(){
        List<Path> list = new ArrayList<>();
        try{
            URI loc = LocalTestLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path jarPath = Paths.get(loc);
            if(Files.isRegularFile(jarPath)){
                try(JarFile jf = new JarFile(jarPath.toFile())){
                    Manifest manifest = jf.getManifest();
                    if(manifest != null){
                        Attributes attrs = manifest.getMainAttributes();
                        String deployJar = attrs.getValue("Local-Deploy-Jar");
                        if(deployJar != null && !deployJar.trim().isEmpty()){
                            list.add(Paths.get(deployJar.trim()));
                        }
                        String buildJar = attrs.getValue("Local-Build-Jar");
                        if(buildJar != null && !buildJar.trim().isEmpty()){
                            list.add(Paths.get(buildJar.trim()));
                        }
                    }
                }
            }
        }catch(Exception ignored){
        }
        return list;
    }

    public static String formatJarTimestamp(Path jar){
        if(jar == null) return "";
        try{
            long millis = Files.getLastModifiedTime(jar).toMillis();
            return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(new Date(millis));
        }catch(IOException e){
            return "";
        }
    }

    static Path findLocalFallbackJar(LauncherConfig config, Path dataDir, Path launcherDir){
        if(config.localJarPath != null && !config.localJarPath.trim().isEmpty()){
            Path custom = SteamLocator.safePath(config.localJarPath);
            if(isGameJar(custom)) return custom;
        }
        Path cachedTarget = config.cachedGameJar(dataDir);
        if(isGameJar(cachedTarget) && isMindustrySJar(cachedTarget)) return cachedTarget;

        Path cachedGeneric = dataDir.resolve("Mindustry.jar");
        if(isGameJar(cachedGeneric) && isMindustrySJar(cachedGeneric)) return cachedGeneric;

        if(launcherDir != null){
            Path adjTarget = launcherDir.resolve(config.targetAssetName());
            if(isGameJar(adjTarget) && isMindustrySJar(adjTarget)) return adjTarget;

            Path adjGeneric = launcherDir.resolve("Mindustry.jar");
            if(isGameJar(adjGeneric) && isMindustrySJar(adjGeneric)) return adjGeneric;
        }
        return null;
    }

    /**
     * Verifies that a JAR is an actual MindustryS build (contains {@code mdtsVersion=} or
     * {@code modifier=MindustryS} in {@code version.properties}) so an unrelated vanilla
     * {@code Mindustry.jar} in Downloads can never silently hijack automatic fallback.
     */
    public static boolean isMindustrySJar(Path jar){
        if(jar == null || !Files.isRegularFile(jar)) return false;
        try(JarFile jf = new JarFile(jar.toFile())){
            JarEntry entry = jf.getJarEntry("version.properties");
            if(entry == null) return false;
            try(InputStream in = jf.getInputStream(entry)){
                String text = SteamLocator.readAllUtf8(in);
                return text.contains("mdtsVersion=") || text.contains("modifier=MindustryS");
            }
        }catch(IOException e){
            return false;
        }
    }

    private static boolean isGameJar(Path path){
        if(path == null || !Files.isRegularFile(path)) return false;
        String name = path.getFileName().toString();
        return !"Mindustry-MultiCore-Launcher.jar".equalsIgnoreCase(name)
            && !"MindustryS-Launcher.jar".equalsIgnoreCase(name)
            && !"MindustryS-LocalTest-Launcher.jar".equalsIgnoreCase(name);
    }

    private static void notify(ProgressListener listener, String status, long read, long total){
        if(listener != null){
            listener.onProgress(status, read, total);
        }
    }

    private static ReleaseInfo fetchLatestRelease(String repo) throws IOException{
        try{
            String listJson = fetchText("https://api.github.com/repos/" + repo + "/releases?per_page=10", "application/vnd.github+json");
            ReleaseInfo fromList = parseGithubReleasesListJson(listJson);
            if(fromList != null && !fromList.tagName().isEmpty() && !fromList.assets().isEmpty()){
                return fromList;
            }
        }catch(IOException ignored){
            // Fall through to /releases/latest
        }
        String json = fetchText("https://api.github.com/repos/" + repo + "/releases/latest", "application/vnd.github+json");
        return parseGithubReleaseJson(json);
    }

    private static String fetchText(String url, String accept) throws IOException{
        HttpURLConnection conn = openWithRedirects(url, accept, 15000);
        try(InputStream in = conn.getInputStream()){
            return SteamLocator.readAllUtf8(in);
        }finally{
            conn.disconnect();
        }
    }

    private static void downloadFile(String url, Path dest, String status, ProgressListener listener) throws IOException{
        HttpURLConnection conn = openWithRedirects(url, null, 180000);
        long total = conn.getContentLengthLong();
        byte[] buf = new byte[16384];
        long readTotal = 0;
        try(InputStream in = conn.getInputStream(); OutputStream out = Files.newOutputStream(dest)){
            int n;
            while((n = in.read(buf)) >= 0){
                out.write(buf, 0, n);
                readTotal += n;
                notify(listener, status, readTotal, total);
            }
        }finally{
            conn.disconnect();
        }
    }

    private static HttpURLConnection openWithRedirects(String urlStr, String accept, int readTimeoutMs) throws IOException{
        String current = urlStr;
        for(int hop = 0; hop <= MAX_REDIRECTS; hop++){
            URL url = new URL(current);
            HttpURLConnection conn = (HttpURLConnection)url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            if(accept != null){
                conn.setRequestProperty("Accept", accept);
            }
            int code = conn.getResponseCode();
            if(code == 301 || code == 302 || code == 303 || code == 307 || code == 308){
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if(loc == null || loc.trim().isEmpty()){
                    throw new IOException("Redirect without Location header (HTTP " + code + ")");
                }
                current = new URL(url, loc).toString();
                continue;
            }
            if(code < 200 || code >= 300){
                conn.disconnect();
                throw new IOException("HTTP " + code + " fetching " + urlStr);
            }
            return conn;
        }
        throw new IOException("Too many redirects fetching " + urlStr);
    }

    public static String sha256Hex(Path file) throws IOException{
        try{
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16384];
            try(InputStream in = Files.newInputStream(file)){
                int n;
                while((n = in.read(buf)) >= 0){
                    md.update(buf, 0, n);
                }
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for(byte b : digest){
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        }catch(NoSuchAlgorithmException e){
            throw new IllegalStateException(e);
        }
    }

    public static String extractExpectedSha256(String checksumsText, String assetName){
        if(checksumsText == null || assetName == null) return null;
        for(String line : checksumsText.split("\\r?\\n")){
            String trimmed = line.trim();
            if(trimmed.isEmpty()) continue;
            String[] parts = trimmed.split("\\s+");
            if(parts.length >= 2){
                String hash = parts[0].trim();
                String name = parts[parts.length - 1].trim();
                if(name.startsWith("*")) name = name.substring(1);
                int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
                if(slash >= 0) name = name.substring(slash + 1);
                if(assetName.equals(name) && hash.length() == 64){
                    return hash;
                }
            }
        }
        return null;
    }

    public static boolean verifySha256(Path file, String checksumsText, String assetName) throws IOException{
        String expected = extractExpectedSha256(checksumsText, assetName);
        if(expected == null) return false;
        return expected.equalsIgnoreCase(sha256Hex(file));
    }

    public static ReleaseInfo parseGithubReleaseJson(String json){
        if(json == null || json.trim().isEmpty()){
            return new ReleaseInfo("", Collections.<String, String>emptyMap());
        }
        Object parsed = new JsonScanner(json).parseValue();
        if(!(parsed instanceof Map<?, ?>)){
            return new ReleaseInfo("", Collections.<String, String>emptyMap());
        }
        return parseReleaseObject((Map<?, ?>)parsed);
    }

    /**
     * Parses a GitHub {@code /releases} JSON array and picks the newest non-draft release
     * (including pre-releases) that contains a game JAR asset.
     */
    public static ReleaseInfo parseGithubReleasesListJson(String json){
        if(json == null || json.trim().isEmpty()){
            return new ReleaseInfo("", Collections.<String, String>emptyMap());
        }
        Object parsed = new JsonScanner(json).parseValue();
        if(parsed instanceof Map<?, ?>){
            return parseReleaseObject((Map<?, ?>)parsed);
        }
        if(!(parsed instanceof List<?>)){
            return new ReleaseInfo("", Collections.<String, String>emptyMap());
        }
        ReleaseInfo firstNonDraft = null;
        for(Object entry : (List<?>)parsed){
            if(!(entry instanceof Map<?, ?>)) continue;
            Map<?, ?> obj = (Map<?, ?>)entry;
            if(Boolean.TRUE.equals(obj.get("draft"))) continue;
            ReleaseInfo info = parseReleaseObject(obj);
            if(firstNonDraft == null){
                firstNonDraft = info;
            }
            if(info.assets().containsKey("Mindustry.jar") || info.assets().containsKey("Mindustry-steam.jar")){
                return info;
            }
        }
        return firstNonDraft != null ? firstNonDraft : new ReleaseInfo("", Collections.<String, String>emptyMap());
    }

    private static ReleaseInfo parseReleaseObject(Map<?, ?> root){
        Object tagObj = root.get("tag_name");
        String tag = tagObj instanceof String ? (String)tagObj : "";
        Map<String, String> assets = new LinkedHashMap<>();
        Object assetsObj = root.get("assets");
        if(assetsObj instanceof List<?>){
            for(Object item : (List<?>)assetsObj){
                if(item instanceof Map<?, ?>){
                    Map<?, ?> assetMap = (Map<?, ?>)item;
                    Object nameObj = assetMap.get("name");
                    Object urlObj = assetMap.get("browser_download_url");
                    if(nameObj instanceof String && urlObj instanceof String){
                        assets.put((String)nameObj, (String)urlObj);
                    }
                }
            }
        }
        return new ReleaseInfo(tag, assets);
    }

    private static final class JsonScanner{
        private final String src;
        private int pos;

        JsonScanner(String src){
            this.src = src;
        }

        Object parseValue(){
            skipWs();
            if(pos >= src.length()) return null;
            char c = src.charAt(pos);
            switch(c){
                case '{': return parseObject();
                case '[': return parseArray();
                case '"': return parseString();
                case 't':
                case 'f':
                case 'n': return parseLiteral();
                default: return parseNumber();
            }
        }

        private Map<String, Object> parseObject(){
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if(pos < src.length() && src.charAt(pos) == '}'){
                pos++;
                return map;
            }
            while(pos < src.length()){
                skipWs();
                if(pos >= src.length() || src.charAt(pos) != '"') break;
                String key = parseString();
                skipWs();
                if(pos < src.length() && src.charAt(pos) == ':') pos++;
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if(pos < src.length() && src.charAt(pos) == ','){
                    pos++;
                }else if(pos < src.length() && src.charAt(pos) == '}'){
                    pos++;
                    break;
                }else{
                    break;
                }
            }
            return map;
        }

        private List<Object> parseArray(){
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWs();
            if(pos < src.length() && src.charAt(pos) == ']'){
                pos++;
                return list;
            }
            while(pos < src.length()){
                list.add(parseValue());
                skipWs();
                if(pos < src.length() && src.charAt(pos) == ','){
                    pos++;
                }else if(pos < src.length() && src.charAt(pos) == ']'){
                    pos++;
                    break;
                }else{
                    break;
                }
            }
            return list;
        }

        private String parseString(){
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while(pos < src.length()){
                char c = src.charAt(pos++);
                if(c == '"') return sb.toString();
                if(c == '\\' && pos < src.length()){
                    char esc = src.charAt(pos++);
                    switch(esc){
                        case '"':
                        case '\\':
                        case '/': sb.append(esc); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if(pos + 4 <= src.length()){
                                sb.append((char)Integer.parseInt(src.substring(pos, pos + 4), 16));
                                pos += 4;
                            }
                            break;
                        default: sb.append(esc); break;
                    }
                }else{
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private Object parseLiteral(){
            if(src.startsWith("true", pos)){ pos += 4; return Boolean.TRUE; }
            if(src.startsWith("false", pos)){ pos += 5; return Boolean.FALSE; }
            if(src.startsWith("null", pos)){ pos += 4; return null; }
            return null;
        }

        private String parseNumber(){
            int start = pos;
            while(pos < src.length()){
                char c = src.charAt(pos);
                if((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E'){
                    pos++;
                }else{
                    break;
                }
            }
            return src.substring(start, pos);
        }

        private void skipWs(){
            while(pos < src.length()){
                char c = src.charAt(pos);
                if(c == ' ' || c == '\t' || c == '\n' || c == '\r'){
                    pos++;
                }else{
                    break;
                }
            }
        }
    }
}
