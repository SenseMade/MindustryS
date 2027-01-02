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
        private final Map<String, Long> assetSizes;

        public ReleaseInfo(String tagName, Map<String, String> assets){
            this(tagName, assets, Collections.<String, Long>emptyMap());
        }

        public ReleaseInfo(String tagName, Map<String, String> assets, Map<String, Long> assetSizes){
            this.tagName = tagName;
            this.assets = assets;
            this.assetSizes = assetSizes != null ? assetSizes : Collections.<String, Long>emptyMap();
        }

        public String tagName(){
            return tagName;
        }

        public Map<String, String> assets(){
            return assets;
        }

        public long assetSize(String assetName){
            Long v = assetSizes.get(assetName);
            return v != null ? v.longValue() : -1L;
        }
    }

    static final class DeltaHop{
        final ReleaseInfo release;
        final String deltaAsset;

        DeltaHop(ReleaseInfo release, String deltaAsset){
            this.release = release;
            this.deltaAsset = deltaAsset;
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
     * Fetches the recent non-draft GitHub releases (newest-first, up to 10) in a single API call
     * so callers can reuse them for launcher self-update, chained multi-hop delta patching, and game updates.
     */
    public static List<ReleaseInfo> fetchRecentReleasesForConfig(LauncherConfig config) throws IOException{
        String repo = (config == null || config.githubRepo == null) ? "" : config.githubRepo.trim();
        if(repo.isEmpty()){
            throw new IOException("GitHub repo not configured.");
        }
        return fetchRecentReleases(repo);
    }

    /**
     * Fetches the latest GitHub release metadata once for {@code config.githubRepo} so callers can
     * reuse a single API request across launcher self-update and game JAR update checks.
     */
    public static ReleaseInfo fetchLatestReleaseForConfig(LauncherConfig config) throws IOException{
        List<ReleaseInfo> list = fetchRecentReleasesForConfig(config);
        return list.isEmpty() ? new ReleaseInfo("", Collections.<String, String>emptyMap()) : list.get(0);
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
        return resolveOrUpdateJar(config, dataDir, configFile, launcherDir, (List<ReleaseInfo>)null, listener);
    }

    public static Path resolveOrUpdateJar(
        LauncherConfig config,
        Path dataDir,
        Path configFile,
        Path launcherDir,
        ReleaseInfo preFetchedRelease,
        ProgressListener listener
    ) throws IOException{
        List<ReleaseInfo> preList = preFetchedRelease != null ? Collections.singletonList(preFetchedRelease) : null;
        return resolveOrUpdateJar(config, dataDir, configFile, launcherDir, preList, listener);
    }

    public static Path resolveOrUpdateJar(
        LauncherConfig config,
        Path dataDir,
        Path configFile,
        Path launcherDir,
        List<ReleaseInfo> preFetchedReleases,
        ProgressListener listener
    ) throws IOException{
        Files.createDirectories(dataDir);
        Path fallback = findLocalFallbackJar(config, dataDir, launcherDir);

        String repo = config.githubRepo == null ? "" : config.githubRepo.trim();
        if(repo.isEmpty() && (preFetchedReleases == null || preFetchedReleases.isEmpty())){
            if(fallback != null){
                notify(listener, LauncherI18n.trf("update.local.ready", fallback.getFileName()), 1, 1);
                return fallback;
            }
            throw new IOException("No Mindustry JAR found locally. Place Mindustry.jar next to the launcher or configure a GitHub repo.");
        }

        try{
            List<ReleaseInfo> recentReleases = preFetchedReleases;
            if(recentReleases == null || recentReleases.isEmpty()){
                notify(listener, LauncherI18n.trf("status.check.checking", repo), -1, -1);
                recentReleases = fetchRecentReleases(repo);
            }
            ReleaseInfo release = recentReleases.isEmpty()
                ? new ReleaseInfo("", Collections.<String, String>emptyMap())
                : recentReleases.get(0);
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

            String checksumUrl = release.assets().get("checksums.sha256");
            String checksumsText = null;
            if(checksumUrl != null){
                try{
                    checksumsText = fetchText(checksumUrl, null);
                }catch(IOException ignored){
                    checksumsText = null;
                }
            }

            // Tier 1 (1-step or chained multi-hop deltas) & Tier 2 (universal multi-version / Steam-base patch)
            if(checksumsText != null){
                List<Path> donors = collectDonorJars(config, dataDir, launcherDir);
                if(!donors.isEmpty()){
                    Map<String, JarPatcher.PatchInfo> patchInfoCache = new HashMap<String, JarPatcher.PatchInfo>();
                    JarPatcher.PatchInfo latestPatchInfo = getPatchInfoCached(release, patchInfoCache);
                    boolean triedAnyPatch = false;

                    // Tier 1: Single-step or multi-hop chained deltas (assembled in ONE pass via donor stacking)
                    List<DeltaHop> deltaChain = resolveDeltaChain(recentReleases, config, dataDir, patchInfoCache);
                    if(!deltaChain.isEmpty()){
                        triedAnyPatch = true;
                        Path patched = tryDownloadAndApplyDeltaChain(
                            deltaChain, checksumsText, donors, dataDir, cachedJar, listener
                        );
                        if(patched != null){
                            config.installedTag = release.tagName() == null ? "" : release.tagName();
                            if(configFile != null){
                                config.save(configFile);
                            }
                            notify(listener, LauncherI18n.trf("update.updated", config.installedTag), 1, 1);
                            return patched;
                        }
                    }

                    // Tier 2: Universal patch (against vanilla base — fresh Steam installs, large skips, or modder forks)
                    String universalAsset = (latestPatchInfo != null && !latestPatchInfo.patchAsset.isEmpty())
                        ? latestPatchInfo.patchAsset : JarPatcher.PATCH_ASSET_NAME;
                    if(release.assets().containsKey(universalAsset)
                        && extractExpectedSha256(checksumsText, universalAsset) != null){
                        triedAnyPatch = true;
                        Path patched = tryDownloadAndApplyPatch(
                            release, universalAsset, checksumsText, donors, dataDir, cachedJar, listener
                        );
                        if(patched != null){
                            config.installedTag = release.tagName() == null ? "" : release.tagName();
                            if(configFile != null){
                                config.save(configFile);
                            }
                            notify(listener, LauncherI18n.trf("update.updated", config.installedTag), 1, 1);
                            return patched;
                        }
                    }

                    if(triedAnyPatch){
                        notify(listener, LauncherI18n.trf("update.patch.fallback", assetName), -1, -1);
                    }
                }
            }

            // Tier 3: Full JAR download fallback (SHA-256 verified)
            String downloadUrl = release.assets().get(assetName);
            Path partFile = dataDir.resolve(assetName + ".part");
            downloadFile(downloadUrl, partFile, LauncherI18n.trf("update.downloading", assetName, release.tagName()), listener);

            if(checksumUrl != null){
                notify(listener, LauncherI18n.tr("update.verifying"), -1, -1);
                if(checksumsText == null){
                    checksumsText = fetchText(checksumUrl, null);
                }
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

    private static JarPatcher.PatchInfo fetchPatchInfo(ReleaseInfo release){
        if(release == null) return null;
        String url = release.assets().get(JarPatcher.PATCH_INFO_ASSET_NAME);
        if(url == null || url.trim().isEmpty()) return null;
        try{
            return JarPatcher.PatchInfo.parse(fetchText(url, null));
        }catch(IOException ignored){
            return null;
        }
    }

    /**
     * Collects local donor JARs (cached game JAR, adjacent JAR, and Steam's vanilla {@code jre/desktop.jar})
     * whose untouched assets can be cryptographically verified and reused during delta/universal patching.
     */
    static List<Path> collectDonorJars(LauncherConfig config, Path dataDir, Path launcherDir){
        LinkedHashSet<Path> donors = new LinkedHashSet<Path>();
        if(config != null && dataDir != null){
            addIfRegularJar(donors, config.cachedGameJar(dataDir));
            addIfRegularJar(donors, dataDir.resolve("Mindustry.jar"));
        }
        if(launcherDir != null){
            if(config != null){
                addIfRegularJar(donors, launcherDir.resolve(config.targetAssetName()));
            }
            addIfRegularJar(donors, launcherDir.resolve("Mindustry.jar"));
        }
        if(config != null){
            Path steamDir = SteamLocator.safePath(config.steamDir);
            if(steamDir != null){
                addIfRegularJar(donors, steamDir.resolve("jre").resolve("desktop.jar"));
                addIfRegularJar(donors, steamDir.resolve("Mindustry.app").resolve("Contents").resolve("Resources").resolve("jre").resolve("desktop.jar"));
            }
        }
        return new ArrayList<Path>(donors);
    }

    private static void addIfRegularJar(Set<Path> dest, Path candidate){
        if(candidate != null && isGameJar(candidate)){
            dest.add(candidate.toAbsolutePath().normalize());
        }
    }

    /**
     * Selects ordered patch asset candidates to attempt before falling back to a full JAR download:
     * <ol>
     *   <li>Tier 1 ({@code Mindustry-delta.zip}): single-step incremental patch when the user's installed
     *       tag matches {@code delta.fromTag} and a cached JAR exists locally.</li>
     *   <li>Tier 2 ({@code Mindustry-patch.zip}): universal overlay patch against the vanilla base build,
     *       supporting skipped multi-version jumps, fresh Steam installs, and modder forks.</li>
     * </ol>
     */
    static List<String> selectPatchCandidateAssets(
        ReleaseInfo release,
        LauncherConfig config,
        Path dataDir,
        List<Path> donors,
        JarPatcher.PatchInfo patchInfo
    ){
        List<String> candidates = new ArrayList<String>();
        if(release == null || donors == null || donors.isEmpty()){
            return candidates;
        }

        String deltaAsset = (patchInfo != null && !patchInfo.deltaAsset.isEmpty())
            ? patchInfo.deltaAsset : JarPatcher.DELTA_ASSET_NAME;
        String deltaFromTag = patchInfo != null ? patchInfo.deltaFromTag : "";
        String installedTag = (config != null && config.installedTag != null) ? config.installedTag.trim() : "";
        boolean hasCachedGameJar = config != null && dataDir != null
            && (Files.isRegularFile(config.cachedGameJar(dataDir)) || Files.isRegularFile(dataDir.resolve("Mindustry.jar")));

        if(!deltaFromTag.isEmpty()
            && deltaFromTag.equals(installedTag)
            && hasCachedGameJar
            && release.assets().containsKey(deltaAsset)){
            candidates.add(deltaAsset);
        }

        String patchAsset = (patchInfo != null && !patchInfo.patchAsset.isEmpty())
            ? patchInfo.patchAsset : JarPatcher.PATCH_ASSET_NAME;
        if(release.assets().containsKey(patchAsset) && !candidates.contains(patchAsset)){
            candidates.add(patchAsset);
        }
        return candidates;
    }

    private static final int MAX_DELTA_CHAIN_HOPS = 8;

    private static JarPatcher.PatchInfo getPatchInfoCached(ReleaseInfo release, Map<String, JarPatcher.PatchInfo> cache){
        if(release == null) return null;
        String key = release.tagName() != null ? release.tagName() : "";
        if(cache != null && cache.containsKey(key)){
            return cache.get(key);
        }
        JarPatcher.PatchInfo info = fetchPatchInfo(release);
        if(cache != null){
            cache.put(key, info);
        }
        return info;
    }

    /**
     * Walks backward from {@code recentReleases.get(0)} through each release's {@code patch-info.properties}
     * ({@code delta.fromTag}) to build a multi-hop delta chain reaching {@code config.installedTag}.
     * Returns newest-first hops, or an empty list if no valid chain reaches {@code installedTag} or if
     * the combined chained delta download size is not smaller than the universal {@code Mindustry-patch.zip}.
     */
    static List<DeltaHop> resolveDeltaChain(
        List<ReleaseInfo> recentReleases,
        LauncherConfig config,
        Path dataDir,
        Map<String, JarPatcher.PatchInfo> patchInfoCache
    ){
        List<DeltaHop> empty = Collections.emptyList();
        if(recentReleases == null || recentReleases.isEmpty() || config == null || dataDir == null){
            return empty;
        }
        String installedTag = config.installedTag == null ? "" : config.installedTag.trim();
        if(installedTag.isEmpty()) return empty;

        boolean hasCachedGameJar = Files.isRegularFile(config.cachedGameJar(dataDir))
            || Files.isRegularFile(dataDir.resolve("Mindustry.jar"));
        if(!hasCachedGameJar) return empty;

        ReleaseInfo latest = recentReleases.get(0);
        if(installedTag.equals(latest.tagName())) return empty;

        Map<String, ReleaseInfo> byTag = new HashMap<String, ReleaseInfo>();
        for(ReleaseInfo r : recentReleases){
            if(r != null && r.tagName() != null && !r.tagName().trim().isEmpty()){
                byTag.put(r.tagName().trim(), r);
            }
        }

        List<DeltaHop> chain = new ArrayList<DeltaHop>();
        Set<String> visited = new HashSet<String>();
        long totalDeltaBytes = 0L;
        boolean allSizesKnown = true;

        ReleaseInfo cur = latest;
        for(int hop = 0; hop < MAX_DELTA_CHAIN_HOPS && cur != null; hop++){
            String curTag = cur.tagName() == null ? "" : cur.tagName().trim();
            if(curTag.isEmpty() || !visited.add(curTag)) return empty;

            JarPatcher.PatchInfo info = getPatchInfoCached(cur, patchInfoCache);
            if(info == null || info.deltaFromTag.isEmpty()) return empty;

            String deltaAsset = !info.deltaAsset.isEmpty() ? info.deltaAsset : JarPatcher.DELTA_ASSET_NAME;
            if(!cur.assets().containsKey(deltaAsset) || !cur.assets().containsKey("checksums.sha256")){
                return empty;
            }

            long sz = cur.assetSize(deltaAsset);
            if(sz > 0L){
                totalDeltaBytes += sz;
            }else{
                allSizesKnown = false;
            }
            chain.add(new DeltaHop(cur, deltaAsset));

            if(info.deltaFromTag.equals(installedTag)){
                // If combined chained delta size is >= universal patch size, let Tier 2 universal patch win.
                JarPatcher.PatchInfo latestInfo = getPatchInfoCached(latest, patchInfoCache);
                String univAsset = (latestInfo != null && !latestInfo.patchAsset.isEmpty())
                    ? latestInfo.patchAsset : JarPatcher.PATCH_ASSET_NAME;
                long univSize = latest.assetSize(univAsset);
                if(allSizesKnown && univSize > 0L && totalDeltaBytes >= univSize){
                    return empty;
                }
                return chain;
            }

            cur = byTag.get(info.deltaFromTag);
        }
        return empty;
    }

    /**
     * Downloads and SHA-256 verifies every hop in a newest-first delta chain, then stacks the intermediate
     * delta ZIPs ahead of the local donor JARs so {@link JarPatcher#applyPatch} assembles the final target
     * JAR in a single verified pass without writing intermediate 87 MB JARs.
     */
    private static Path tryDownloadAndApplyDeltaChain(
        List<DeltaHop> chainNewestFirst,
        String latestChecksumsText,
        List<Path> baseDonors,
        Path dataDir,
        Path targetCachedJar,
        final ProgressListener listener
    ){
        if(chainNewestFirst == null || chainNewestFirst.isEmpty()) return null;
        List<Path> downloadedParts = new ArrayList<Path>(chainNewestFirst.size());
        Path assembledPart = dataDir.resolve(targetCachedJar.getFileName().toString() + ".assembled.part");
        try{
            for(int i = 0; i < chainNewestFirst.size(); i++){
                DeltaHop hop = chainNewestFirst.get(i);
                String url = hop.release.assets().get(hop.deltaAsset);
                if(url == null || url.trim().isEmpty()) return null;

                String hopChecksums = (i == 0 && latestChecksumsText != null)
                    ? latestChecksumsText
                    : fetchReleaseChecksums(hop.release);
                if(hopChecksums == null || extractExpectedSha256(hopChecksums, hop.deltaAsset) == null){
                    return null;
                }

                String safeTag = hop.release.tagName().replaceAll("[^A-Za-z0-9._-]", "_");
                Path part = dataDir.resolve("delta-" + safeTag + "-" + i + ".part");
                downloadedParts.add(part);

                downloadFile(
                    url,
                    part,
                    LauncherI18n.trf("update.patch.downloading", hop.deltaAsset, hop.release.tagName()),
                    listener
                );
                notify(listener, LauncherI18n.tr("update.verifying"), -1, -1);
                if(!verifySha256(part, hopChecksums, hop.deltaAsset)){
                    return null;
                }
            }

            // Stack intermediate delta ZIPs newest-to-oldest ahead of cached/Steam donor JARs -> 1-pass assembly!
            Path newestDelta = downloadedParts.get(0);
            List<Path> stackedDonors = new ArrayList<Path>(downloadedParts.size() - 1 + baseDonors.size());
            for(int i = 1; i < downloadedParts.size(); i++){
                stackedDonors.add(downloadedParts.get(i));
            }
            stackedDonors.addAll(baseDonors);

            JarPatcher.applyPatch(newestDelta, stackedDonors, assembledPart, new JarPatcher.ApplyProgressListener(){
                @Override
                public void onEntryProgress(int completedEntries, int totalEntries){
                    UpdateManager.notify(listener, LauncherI18n.trf("update.patch.applying", completedEntries, totalEntries), completedEntries, totalEntries);
                }
            });
            Files.move(assembledPart, targetCachedJar, StandardCopyOption.REPLACE_EXISTING);
            return targetCachedJar;
        }catch(IOException ignored){
            return null;
        }finally{
            for(Path p : downloadedParts){
                try{ Files.deleteIfExists(p); }catch(IOException ignored){}
            }
            try{ Files.deleteIfExists(assembledPart); }catch(IOException ignored){}
        }
    }

    private static Path tryDownloadAndApplyPatch(
        ReleaseInfo release,
        String patchAssetName,
        String checksumsText,
        List<Path> donors,
        Path dataDir,
        Path targetCachedJar,
        final ProgressListener listener
    ){
        String patchUrl = release.assets().get(patchAssetName);
        if(patchUrl == null || patchUrl.trim().isEmpty()) return null;

        Path patchPart = dataDir.resolve(patchAssetName + ".part");
        Path assembledPart = dataDir.resolve(targetCachedJar.getFileName().toString() + ".assembled.part");
        try{
            downloadFile(
                patchUrl,
                patchPart,
                LauncherI18n.trf("update.patch.downloading", patchAssetName, release.tagName()),
                listener
            );
            notify(listener, LauncherI18n.tr("update.verifying"), -1, -1);
            if(!verifySha256(patchPart, checksumsText, patchAssetName)){
                return null;
            }
            JarPatcher.applyPatch(patchPart, donors, assembledPart, new JarPatcher.ApplyProgressListener(){
                @Override
                public void onEntryProgress(int completedEntries, int totalEntries){
                    UpdateManager.notify(listener, LauncherI18n.trf("update.patch.applying", completedEntries, totalEntries), completedEntries, totalEntries);
                }
            });
            Files.move(assembledPart, targetCachedJar, StandardCopyOption.REPLACE_EXISTING);
            return targetCachedJar;
        }catch(IOException ignored){
            return null;
        }finally{
            try{ Files.deleteIfExists(patchPart); }catch(IOException ignored){}
            try{ Files.deleteIfExists(assembledPart); }catch(IOException ignored){}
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

    private static List<ReleaseInfo> fetchRecentReleases(String repo) throws IOException{
        try{
            String listJson = fetchText("https://api.github.com/repos/" + repo + "/releases?per_page=10", "application/vnd.github+json");
            List<ReleaseInfo> fromList = parseGithubReleasesListAll(listJson);
            if(!fromList.isEmpty()){
                return fromList;
            }
        }catch(IOException ignored){
            // Fall through to /releases/latest
        }
        String json = fetchText("https://api.github.com/repos/" + repo + "/releases/latest", "application/vnd.github+json");
        ReleaseInfo single = parseGithubReleaseJson(json);
        return Collections.singletonList(single);
    }

    private static ReleaseInfo fetchLatestRelease(String repo) throws IOException{
        List<ReleaseInfo> list = fetchRecentReleases(repo);
        return list.isEmpty() ? new ReleaseInfo("", Collections.<String, String>emptyMap()) : list.get(0);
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
     * Parses a GitHub {@code /releases} JSON array and returns all non-draft releases (newest-first)
     * that contain a game JAR asset (or all non-draft releases if none have a game JAR yet).
     */
    public static List<ReleaseInfo> parseGithubReleasesListAll(String json){
        if(json == null || json.trim().isEmpty()){
            return Collections.emptyList();
        }
        Object parsed = new JsonScanner(json).parseValue();
        if(parsed instanceof Map<?, ?>){
            return Collections.singletonList(parseReleaseObject((Map<?, ?>)parsed));
        }
        if(!(parsed instanceof List<?>)){
            return Collections.emptyList();
        }
        List<ReleaseInfo> withJar = new ArrayList<ReleaseInfo>();
        List<ReleaseInfo> allNonDraft = new ArrayList<ReleaseInfo>();
        for(Object entry : (List<?>)parsed){
            if(!(entry instanceof Map<?, ?>)) continue;
            Map<?, ?> obj = (Map<?, ?>)entry;
            if(Boolean.TRUE.equals(obj.get("draft"))) continue;
            ReleaseInfo info = parseReleaseObject(obj);
            allNonDraft.add(info);
            if(info.assets().containsKey("Mindustry.jar") || info.assets().containsKey("Mindustry-steam.jar")){
                withJar.add(info);
            }
        }
        return !withJar.isEmpty() ? withJar : allNonDraft;
    }

    /**
     * Parses a GitHub {@code /releases} JSON array and picks the newest non-draft release
     * (including pre-releases) that contains a game JAR asset.
     */
    public static ReleaseInfo parseGithubReleasesListJson(String json){
        List<ReleaseInfo> all = parseGithubReleasesListAll(json);
        return all.isEmpty() ? new ReleaseInfo("", Collections.<String, String>emptyMap()) : all.get(0);
    }

    private static ReleaseInfo parseReleaseObject(Map<?, ?> root){
        Object tagObj = root.get("tag_name");
        String tag = tagObj instanceof String ? (String)tagObj : "";
        Map<String, String> assets = new LinkedHashMap<>();
        Map<String, Long> assetSizes = new LinkedHashMap<>();
        Object assetsObj = root.get("assets");
        if(assetsObj instanceof List<?>){
            for(Object item : (List<?>)assetsObj){
                if(item instanceof Map<?, ?>){
                    Map<?, ?> assetMap = (Map<?, ?>)item;
                    Object nameObj = assetMap.get("name");
                    Object urlObj = assetMap.get("browser_download_url");
                    if(nameObj instanceof String && urlObj instanceof String){
                        String name = (String)nameObj;
                        assets.put(name, (String)urlObj);
                        Object sizeObj = assetMap.get("size");
                        if(sizeObj instanceof String){
                            try{
                                assetSizes.put(name, Long.parseLong(((String)sizeObj).trim()));
                            }catch(NumberFormatException ignored){
                            }
                        }
                    }
                }
            }
        }
        return new ReleaseInfo(tag, assets, assetSizes);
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
