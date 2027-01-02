package mindustry.launcher;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.*;

import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class LauncherTests{

    @Test
    void testParseLibraryFoldersVdf(){
        String vdf = ""
            + "\"libraryfolders\"\n"
            + "{\n"
            + "    \"0\"\n"
            + "    {\n"
            + "        \"path\"        \"C:\\\\Program Files (x86)\\\\Steam\"\n"
            + "        \"label\"       \"\"\n"
            + "        \"apps\"\n"
            + "        {\n"
            + "            \"1127400\" \"158923410\"\n"
            + "        }\n"
            + "    }\n"
            + "    \"1\"\n"
            + "    {\n"
            + "        \"path\"        \"D:\\\\Games\\\\SteamLibrary\"\n"
            + "        \"apps\"\n"
            + "        {\n"
            + "            \"228980\" \"1024\"\n"
            + "        }\n"
            + "    }\n"
            + "}\n";

        List<String> libs = SteamLocator.parseLibraryFoldersVdf(vdf);
        assertEquals(2, libs.size());
        assertEquals("C:\\Program Files (x86)\\Steam", libs.get(0));
        assertEquals("D:\\Games\\SteamLibrary", libs.get(1));
    }

    @Test
    void testParseGithubReleaseJson(){
        String json = ""
            + "{\n"
            + "  \"tag_name\": \"v160.8-multicore.1\",\n"
            + "  \"author\": { \"login\": \"player\", \"id\": 1 },\n"
            + "  \"assets\": [\n"
            + "    {\n"
            + "      \"name\": \"Mindustry-steam.jar\",\n"
            + "      \"uploader\": { \"name\": \"bot\" },\n"
            + "      \"browser_download_url\": \"https://example.invalid/releases/Mindustry-steam.jar\"\n"
            + "    },\n"
            + "    {\n"
            + "      \"name\": \"Mindustry.jar\",\n"
            + "      \"browser_download_url\": \"https://example.invalid/releases/Mindustry.jar\"\n"
            + "    },\n"
            + "    {\n"
            + "      \"name\": \"checksums.sha256\",\n"
            + "      \"browser_download_url\": \"https://example.invalid/releases/checksums.sha256\"\n"
            + "    }\n"
            + "  ]\n"
            + "}\n";

        UpdateManager.ReleaseInfo info = UpdateManager.parseGithubReleaseJson(json);
        assertEquals("v160.8-multicore.1", info.tagName());
        assertEquals("https://example.invalid/releases/Mindustry-steam.jar", info.assets().get("Mindustry-steam.jar"));
        assertEquals("https://example.invalid/releases/Mindustry.jar", info.assets().get("Mindustry.jar"));
        assertEquals("https://example.invalid/releases/checksums.sha256", info.assets().get("checksums.sha256"));
    }

    @Test
    void testSha256Verification(@TempDir Path tempDir) throws Exception{
        Path jar = tempDir.resolve("Mindustry-steam.jar");
        Files.write(jar, "hello-mindustry-multicore".getBytes(StandardCharsets.UTF_8));
        String actualHash = UpdateManager.sha256Hex(jar);
        assertEquals(64, actualHash.length());

        String validChecksums = actualHash + " *Mindustry-steam.jar\n"
            + "0000000000000000000000000000000000000000000000000000000000000000  Mindustry.jar\n";
        assertTrue(UpdateManager.verifySha256(jar, validChecksums, "Mindustry-steam.jar"));
        assertFalse(UpdateManager.verifySha256(jar, validChecksums, "Mindustry.jar"));
        assertFalse(UpdateManager.verifySha256(jar, validChecksums, "missing.jar"));
    }

    @Test
    void testConfigRoundTrip(@TempDir Path tempDir) throws Exception{
        Path cfgFile = tempDir.resolve("nested").resolve("launcher.properties");

        LauncherConfig out = new LauncherConfig();
        out.mode = "steam";
        out.steamDir = "D:\\Steam\\steamapps\\common\\Mindustry";
        out.githubRepo = "user/Mindustry";
        out.installedTag = "v160.8-multicore.1";
        out.localJarPath = "C:\\Temp\\Mindustry.jar";
        out.preferPCores = false;
        out.cachedCpuId = "AMD64:24";
        out.cachedPCoreMask = "FF";
        out.autoLaunch = false;
        out.firstRun = false;
        out.useSteamSavesWithoutSteam = true;
        out.save(cfgFile);

        LauncherConfig in = LauncherConfig.load(cfgFile);
        assertEquals(out.mode, in.mode);
        assertEquals(out.steamDir, in.steamDir);
        assertEquals(out.githubRepo, in.githubRepo);
        assertEquals(out.installedTag, in.installedTag);
        assertEquals(out.localJarPath, in.localJarPath);
        assertFalse(in.preferPCores);
        assertEquals("AMD64:24", in.cachedCpuId);
        assertEquals("FF", in.cachedPCoreMask);
        assertFalse(in.autoLaunch);
        assertFalse(in.firstRun);
        assertTrue(in.useSteamSavesWithoutSteam);
    }

    @Test
    void testBuildLaunchCommandSteamAndAffinity(@TempDir Path tempDir){
        Path steamDir = tempDir.resolve("Steam Mindustry");
        Path cacheDir = tempDir.resolve("Cache");
        Path javaExe = Paths.get("C:\\Program Files\\Java\\bin\\java.exe");
        Path gameJar = cacheDir.resolve("Mindustry-steam.jar");

        LauncherConfig cfg = new LauncherConfig();
        cfg.mode = "steam";
        cfg.steamDir = steamDir.toString();
        cfg.preferPCores = true;

        ProcessBuilder steamAffinityPb = GameProcessLauncher.buildProcessBuilder(javaExe, gameJar, cfg, cacheDir, "FF", true);
        assertEquals(steamDir.toFile(), steamAffinityPb.directory());
        assertEquals("1127400", steamAffinityPb.environment().get("SteamAppId"));
        assertEquals("1127400", steamAffinityPb.environment().get("SteamGameId"));
        assertEquals(Arrays.asList(
            javaExe.toString(),
            "-XX:+ShowCodeDetailsInExceptionMessages",
            "-XX:ErrorFile=" + steamDir.toAbsolutePath().resolve("saves").resolve("hs_err_pid%p.log"),
            "-Dmindustry.multicore.affinity=FF",
            "-Dmindustry.steam=true",
            "-jar",
            gameJar.toAbsolutePath().toString()
        ), steamAffinityPb.command());

        cfg.mode = "standalone";
        ProcessBuilder standalonePb = GameProcessLauncher.buildProcessBuilder(javaExe, gameJar, cfg, cacheDir, "FF", false);
        assertEquals(cacheDir.toFile(), standalonePb.directory());
        assertNull(standalonePb.environment().get("SteamAppId"));
        assertEquals(javaExe.toString(), standalonePb.command().get(0));
        assertFalse(standalonePb.command().contains("-Dmindustry.steam=true"));
    }

    @Test
    void testLocalFallbackAndPCoreCache(@TempDir Path tempDir) throws Exception{
        Path dataDir = tempDir.resolve("data");
        Path launcherDir = tempDir.resolve("bin");
        Files.createDirectories(dataDir);
        Files.createDirectories(launcherDir);

        Path launcherSelf = launcherDir.resolve("Mindustry-MultiCore-Launcher.jar");
        Files.write(launcherSelf, "launcher".getBytes(StandardCharsets.UTF_8));
        Path gameJar = launcherDir.resolve("Mindustry.jar");
        try(java.util.jar.JarOutputStream jos = new java.util.jar.JarOutputStream(Files.newOutputStream(gameJar))){
            jos.putNextEntry(new java.util.jar.JarEntry("version.properties"));
            jos.write("number=8\nbuild=160.9\nmdtsVersion=v0.6.1\nmodifier=MindustryS\ntype=official\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }

        LauncherConfig cfg = new LauncherConfig();
        cfg.mode = "steam";
        cfg.githubRepo = "";
        Path resolved = UpdateManager.resolveOrUpdateJar(cfg, dataDir, dataDir.resolve("launcher.properties"), launcherDir, null);
        assertEquals(gameJar, resolved);

        cfg.cachedCpuId = PCoreAffinity.currentCpuKey();
        cfg.cachedPCoreMask = "CACHED1";
        cfg.preferPCores = true;
        if(SteamLocator.isWindows()){
            assertEquals("CACHED1", PCoreAffinity.resolveMask(cfg, dataDir, null));
        }
    }

    @Test
    void testParseJavaMajorVersion(){
        assertEquals(8, GameProcessLauncher.parseJavaMajorVersion("1.8.0_511"));
        assertEquals(17, GameProcessLauncher.parseJavaMajorVersion("17.0.21.1"));
        assertEquals(21, GameProcessLauncher.parseJavaMajorVersion("21.0.2"));
        assertEquals(25, GameProcessLauncher.parseJavaMajorVersion("openjdk version \"25.0.1\" 2025-10-21 LTS\nOpenJDK Runtime Environment"));
        assertEquals(0, GameProcessLauncher.parseJavaMajorVersion("invalid"));
    }

    @Test
    void testBuildPatchedMindustryJsonPreservesVanillaFieldsAndAddsArgs(@TempDir Path tempDir) throws Exception{
        String vanilla = "{\n"
            + "  \"jrePath\": \"jre\",\n"
            + "  \"classPath\": [\n"
            + "    \"jre/desktop.jar\"\n"
            + "  ],\n"
            + "  \"mainClass\": \"mindustry.desktop.DesktopLauncher\",\n"
            + "  \"useZgcIfSupportedOs\": false,\n"
            + "  \"vmArgs\": [\n"
            + "    \"-XX:+UseCompactObjectHeaders\"\n"
            + "  ]\n"
            + "}\n";
        Path gameJar = tempDir.resolve("Mindustry.jar");
        Path target = tempDir.resolve("Mindustry.json");
        Path backup = tempDir.resolve("backup.bak");
        Path marker = tempDir.resolve("active.marker");
        Path pending = tempDir.resolve("pending.properties");
        Path errLog = tempDir.resolve("saves").resolve("hs_err_pid%p.log");

        String patched = SteamHandoffManager.buildPatchedMindustryJson(
            vanilla, gameJar, target, backup, marker, pending, errLog, "00FF"
        );

        assertTrue(patched.contains("\"jrePath\": \"jre\""));
        assertTrue(patched.contains("\"mainClass\": \"mindustry.desktop.DesktopLauncher\""));
        assertTrue(patched.contains("\"-XX:+UseCompactObjectHeaders\""));
        assertTrue(patched.contains(gameJar.toAbsolutePath().normalize().toString().replace("\\", "\\\\")));
        assertFalse(patched.contains("jre/desktop.jar"));
        assertTrue(patched.contains("-D" + SteamHandoffManager.PROP_RESTORE_TARGET + "="));
        assertTrue(patched.contains("-D" + SteamHandoffManager.PROP_RESTORE_BACKUP + "="));
        assertTrue(patched.contains("-D" + SteamHandoffManager.PROP_RESTORE_MARKER + "="));
        assertTrue(patched.contains("-D" + SteamHandoffManager.PROP_AFFINITY + "=00FF"));
        assertTrue(patched.contains("-D" + SteamHandoffManager.PROP_STEAM + "=true"));
    }

    @Test
    void testSteamHandoffPrepareAcknowledgeAndCancelRestore(@TempDir Path tempDir) throws Exception{
        Path steamDir = tempDir.resolve("SteamMindustry");
        Path dataDir = tempDir.resolve("LauncherData");
        Files.createDirectories(steamDir);
        Path gameJar = tempDir.resolve("Mindustry.jar");
        Files.write(gameJar, "jar".getBytes(StandardCharsets.UTF_8));

        String vanilla = "{\n  \"jrePath\": \"jre\",\n  \"classPath\": [\"jre/desktop.jar\"],\n  \"mainClass\": \"mindustry.desktop.DesktopLauncher\",\n  \"vmArgs\": []\n}\n";
        Path mindustryJson = steamDir.resolve("Mindustry.json");
        Files.write(mindustryJson, vanilla.getBytes(StandardCharsets.UTF_8));

        SteamHandoffManager.HandoffSession session = SteamHandoffManager.prepareHandoff(steamDir, gameJar, dataDir, "FF");
        assertFalse(session.isAcknowledged());
        assertTrue(Files.isRegularFile(session.backupFile()));
        assertTrue(Files.isRegularFile(session.markerFile()));
        assertTrue(Files.isRegularFile(session.pendingFile()));
        // Zero extra files created in steamDir besides saves/
        assertFalse(Files.exists(steamDir.resolve(SteamHandoffManager.BACKUP_FILE_NAME)));

        String patchedOnDisk = new String(Files.readAllBytes(mindustryJson), StandardCharsets.UTF_8);
        assertTrue(patchedOnDisk.contains(SteamHandoffManager.PROP_RESTORE_TARGET));

        assertTrue(session.restoreVanillaNow());
        assertTrue(session.isAcknowledged());
        assertEquals(vanilla, new String(Files.readAllBytes(mindustryJson), StandardCharsets.UTF_8));
        assertFalse(Files.exists(session.backupFile()));
        assertFalse(Files.exists(session.pendingFile()));
    }

    @Test
    void testSteamHandoffCrashRecoveryOnStartup(@TempDir Path tempDir) throws Exception{
        Path steamDir = tempDir.resolve("SteamMindustry");
        Path dataDir = tempDir.resolve("LauncherData");
        Files.createDirectories(steamDir);
        Path gameJar = tempDir.resolve("Mindustry.jar");
        Files.write(gameJar, "jar".getBytes(StandardCharsets.UTF_8));

        String vanilla = "{\n  \"jrePath\": \"jre\",\n  \"classPath\": [\"jre/desktop.jar\"],\n  \"mainClass\": \"mindustry.desktop.DesktopLauncher\",\n  \"vmArgs\": []\n}\n";
        Path mindustryJson = steamDir.resolve("Mindustry.json");
        Files.write(mindustryJson, vanilla.getBytes(StandardCharsets.UTF_8));

        SteamHandoffManager.HandoffSession session = SteamHandoffManager.prepareHandoff(steamDir, gameJar, dataDir, "");
        assertNotEquals(vanilla, new String(Files.readAllBytes(mindustryJson), StandardCharsets.UTF_8));

        // Simulate launcher restart before DesktopLauncher ran
        assertTrue(SteamHandoffManager.recoverPendingHandoff(dataDir));
        assertEquals(vanilla, new String(Files.readAllBytes(mindustryJson), StandardCharsets.UTF_8));
        assertFalse(Files.exists(session.backupFile()));
        assertFalse(Files.exists(session.pendingFile()));
        assertFalse(Files.exists(session.markerFile()));
    }

    @Test
    void testBuildNoSteamProcessBuilderIsolatedAndSteamSaves(@TempDir Path tempDir){
        Path steamDir = tempDir.resolve("Steam Mindustry");
        Path cacheDir = tempDir.resolve("Cache");
        Path javaExe = Paths.get("C:\\Program Files\\Java\\bin\\java.exe");
        Path gameJar = cacheDir.resolve("Mindustry.jar");

        LauncherConfig cfg = new LauncherConfig();
        cfg.mode = "steam";
        cfg.steamDir = steamDir.toString();
        cfg.preferPCores = true;

        ProcessBuilder isolatedPb = GameProcessLauncher.buildNoSteamProcessBuilder(
            javaExe, gameJar, cfg, cacheDir, "FF", true, false
        );
        assertEquals(cacheDir.toFile(), isolatedPb.directory());
        assertNull(isolatedPb.environment().get("SteamAppId"));
        assertNull(isolatedPb.environment().get("SteamGameId"));
        assertTrue(isolatedPb.command().contains("-Dmindustry.nosteam=true"));
        assertTrue(isolatedPb.command().contains("-Dmindustry.data.dir=" + cacheDir.resolve("saves").toAbsolutePath().normalize()));

        ProcessBuilder steamSavesPb = GameProcessLauncher.buildNoSteamProcessBuilder(
            javaExe, gameJar, cfg, cacheDir, "FF", false, true
        );
        assertEquals(steamDir.toFile(), steamSavesPb.directory());
        assertNull(steamSavesPb.environment().get("SteamAppId"));
        assertTrue(steamSavesPb.command().contains("-Dmindustry.nosteam=true"));
        assertTrue(steamSavesPb.command().contains("-Dmindustry.data.dir=" + steamDir.resolve("saves").toAbsolutePath().normalize()));
    }

    @Test
    void testLocalTestJarResolutionAndDataDir(@TempDir Path tempDir) throws Exception{
        Path defaultDir = LauncherConfig.defaultDataDir();
        Path localDir = LauncherConfig.localTestDataDir();
        assertNotEquals(defaultDir, localDir);
        assertEquals("MindustryLocalTest", localDir.getFileName().toString());

        Path repoRoot = tempDir.resolve("repo");
        Path launcherDir = repoRoot.resolve("deploy").resolve("steam-windows64");
        Path workspaceBuild = repoRoot.resolve("desktop").resolve("build").resolve("libs").resolve("Mindustry.jar");
        Files.createDirectories(launcherDir);
        Files.createDirectories(workspaceBuild.getParent());

        LauncherConfig cfg = new LauncherConfig();
        assertThrows(java.io.IOException.class, () -> UpdateManager.resolveLocalTestJar(cfg, launcherDir));

        Files.write(workspaceBuild, new byte[]{1, 2});
        assertEquals(workspaceBuild.normalize(), UpdateManager.resolveLocalTestJar(cfg, launcherDir));

        Path adjSteam = launcherDir.resolve("Mindustry-steam.jar");
        Files.write(adjSteam, new byte[]{1, 2});
        assertEquals(adjSteam, UpdateManager.resolveLocalTestJar(cfg, launcherDir));

        Path adjGeneric = launcherDir.resolve("Mindustry.jar");
        Files.write(adjGeneric, new byte[]{1, 2});
        assertEquals(adjGeneric, UpdateManager.resolveLocalTestJar(cfg, launcherDir));

        Path customJar = tempDir.resolve("custom").resolve("Mindustry-dev.jar");
        Files.createDirectories(customJar.getParent());
        Files.write(customJar, new byte[]{1, 2});
        cfg.localJarPath = customJar.toString();
        assertEquals(customJar, UpdateManager.resolveLocalTestJar(cfg, launcherDir));

        // Manifest fallback works even when launcher is copied to an unrelated directory (e.g. Desktop)
        LauncherConfig blankCfg = new LauncherConfig();
        Path desktopDir = tempDir.resolve("Desktop");
        Files.createDirectories(desktopDir);
        assertEquals(customJar, UpdateManager.resolveLocalTestJar(blankCfg, desktopDir, Collections.singletonList(customJar)));

        // hasSteamMindustryJson distinguishes actual Steam folder from leftover saves folder
        Path leftoverSteam = tempDir.resolve("LeftoverSteam");
        Files.createDirectories(leftoverSteam.resolve("saves"));
        assertTrue(SteamLocator.isValidSteamMindustryDir(leftoverSteam));
        assertFalse(SteamLocator.hasSteamMindustryJson(leftoverSteam));

        Path realSteam = tempDir.resolve("RealSteam");
        Files.createDirectories(realSteam);
        Files.write(realSteam.resolve("Mindustry.json"), "{}".getBytes(StandardCharsets.UTF_8));
        assertTrue(SteamLocator.hasSteamMindustryJson(realSteam));
    }

    @Test
    void testStageRuntimeJarIsolatesSourceAndCleansStaleCopies(@TempDir Path tempDir) throws Exception{
        Path source = tempDir.resolve("Mindustry.jar");
        Path dataDir = tempDir.resolve("data");
        byte[] v1 = "jar-bytes-v1".getBytes(StandardCharsets.UTF_8);
        byte[] v2 = "jar-bytes-v2-rebuilt".getBytes(StandardCharsets.UTF_8);
        Files.write(source, v1);

        Path staged1 = GameProcessLauncher.stageRuntimeJar(source, dataDir);
        assertNotEquals(source, staged1);
        assertTrue(Files.isRegularFile(staged1));
        assertArrayEquals(v1, Files.readAllBytes(staged1));

        // Overwriting source JAR does NOT mutate the staged runtime copy used by an already-running JVM
        Files.write(source, v2);
        assertArrayEquals(v1, Files.readAllBytes(staged1));

        // Next launch cleans up the old unlocked staged copy and stages v2
        Path staged2 = GameProcessLauncher.stageRuntimeJar(source, dataDir);
        assertFalse(Files.exists(staged1), "Stale unlocked runtime jar should be cleaned on next launch");
        assertTrue(Files.isRegularFile(staged2));
        assertArrayEquals(v2, Files.readAllBytes(staged2));
    }

    @Test
    void testModernLauncherFrameConstructionAndViewToggle(@TempDir Path tempDir) throws Exception{
        if(java.awt.GraphicsEnvironment.isHeadless()) return;
        LauncherConfig cfg = new LauncherConfig();
        cfg.mode = "steam";
        cfg.cachedPCoreMask = "00FF";
        Path cfgFile = tempDir.resolve("launcher.properties");

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            LauncherFrame frame = new LauncherFrame(cfg, tempDir, cfgFile, tempDir, true, false);
            try{
                assertTrue(frame.isUndecorated());
                assertEquals("MindustryS Launcher", frame.getTitle());
                int homeHeight = frame.getHeight();
                frame.showSettingsView(true);
                int settingsHeight = frame.getHeight();
                assertTrue(settingsHeight > homeHeight, "Settings view should expand cleanly beyond Home view");
                frame.showSettingsView(false);
                assertEquals(homeHeight, frame.getHeight());
            }finally{
                frame.dispose();
            }
        });
    }

    @Test
    void testHiDpiRelaunchDetectionAndJavawSibling(@TempDir Path tempDir) throws Exception{
        assertTrue(GameProcessLauncher.shouldRelaunchForHiDpi(8, new String[0]));
        assertFalse(GameProcessLauncher.shouldRelaunchForHiDpi(8, new String[]{"--no-relaunch"}));
        assertFalse(GameProcessLauncher.shouldRelaunchForHiDpi(17, new String[0]));
        assertFalse(GameProcessLauncher.shouldRelaunchForHiDpi(21, null));

        // Steam's stripped jlink JRE lacks java.desktop and must NEVER be selected for Swing relaunch
        assertFalse(GameProcessLauncher.hasDesktopModuleOutput("java.base@25.0.1\njdk.unsupported@25.0.1\n"));
        assertTrue(GameProcessLauncher.hasDesktopModuleOutput("java.base@17.0.21\njava.desktop@17.0.21\n"));

        if(SteamLocator.isWindows()){
            Path javaExe = tempDir.resolve("java.exe");
            Path javawExe = tempDir.resolve("javaw.exe");
            Files.write(javaExe, new byte[0]);
            Files.write(javawExe, new byte[0]);
            assertEquals(javawExe, GameProcessLauncher.preferJavawSibling(javaExe));
        }
    }

    @Test
    void testEvaluateUpdateCheckStates(@TempDir Path tempDir) throws Exception{
        LauncherConfig cfg = new LauncherConfig();
        cfg.mode = "standalone";
        cfg.githubRepo = "SenseMade/MindustryS";
        cfg.installedTag = "v1.0.0";

        Map<String, String> assets = new LinkedHashMap<String, String>();
        assets.put("Mindustry.jar", "https://example.invalid/Mindustry.jar");
        UpdateManager.ReleaseInfo newer = new UpdateManager.ReleaseInfo("v1.1.0", assets);
        UpdateManager.ReleaseInfo same = new UpdateManager.ReleaseInfo("v1.0.0", assets);

        // Newer release available -> UPDATE_AVAILABLE
        UpdateManager.UpdateCheckResult rNew = UpdateManager.evaluateUpdateCheck(cfg, tempDir, newer);
        assertEquals(UpdateManager.UpdateCheckResult.State.UPDATE_AVAILABLE, rNew.state());
        assertEquals("v1.1.0", rNew.latestTag());

        // Same tag but JAR not cached locally yet -> still UPDATE_AVAILABLE
        UpdateManager.UpdateCheckResult rMissingJar = UpdateManager.evaluateUpdateCheck(cfg, tempDir, same);
        assertEquals(UpdateManager.UpdateCheckResult.State.UPDATE_AVAILABLE, rMissingJar.state());

        // Same tag AND JAR cached -> UP_TO_DATE
        Files.write(tempDir.resolve("Mindustry.jar"), "cached".getBytes(StandardCharsets.UTF_8));
        UpdateManager.UpdateCheckResult rCurrent = UpdateManager.evaluateUpdateCheck(cfg, tempDir, same);
        assertEquals(UpdateManager.UpdateCheckResult.State.UP_TO_DATE, rCurrent.state());
        assertEquals("v1.0.0", rCurrent.latestTag());

        // Blank repo -> NO_REPO without hitting network
        cfg.githubRepo = "";
        assertEquals(UpdateManager.UpdateCheckResult.State.NO_REPO, UpdateManager.checkForUpdate(cfg, tempDir).state());
    }

    @Test
    void testParseGithubReleasesListJsonIncludesPrereleaseAndSkipsDraft(){
        String json = "[\n"
            + "  {\n"
            + "    \"tag_name\": \"v0.6.2-draft\",\n"
            + "    \"draft\": true,\n"
            + "    \"prerelease\": true,\n"
            + "    \"assets\": [{\"name\": \"Mindustry.jar\", \"browser_download_url\": \"https://example.invalid/draft.jar\"}]\n"
            + "  },\n"
            + "  {\n"
            + "    \"tag_name\": \"v0.6.1\",\n"
            + "    \"draft\": false,\n"
            + "    \"prerelease\": true,\n"
            + "    \"assets\": [\n"
            + "      {\"name\": \"Mindustry.jar\", \"browser_download_url\": \"https://example.invalid/v0.6.1/Mindustry.jar\"},\n"
            + "      {\"name\": \"checksums.sha256\", \"browser_download_url\": \"https://example.invalid/v0.6.1/checksums.sha256\"}\n"
            + "    ]\n"
            + "  },\n"
            + "  {\n"
            + "    \"tag_name\": \"v0.5.0\",\n"
            + "    \"draft\": false,\n"
            + "    \"prerelease\": false,\n"
            + "    \"assets\": [{\"name\": \"Mindustry.jar\", \"browser_download_url\": \"https://example.invalid/v0.5.0/Mindustry.jar\"}]\n"
            + "  }\n"
            + "]\n";

        UpdateManager.ReleaseInfo info = UpdateManager.parseGithubReleasesListJson(json);
        assertEquals("v0.6.1", info.tagName());
        assertEquals("https://example.invalid/v0.6.1/Mindustry.jar", info.assets().get("Mindustry.jar"));
        assertEquals("https://example.invalid/v0.6.1/checksums.sha256", info.assets().get("checksums.sha256"));
    }

    @Test
    void testLauncherLocalizationParityAndLocaleDetection(@TempDir Path tempDir) throws Exception{
        Properties en = LauncherI18n.loadProperties(LauncherI18n.LANG_EN);
        Properties zh = LauncherI18n.loadProperties(LauncherI18n.LANG_ZH);
        Properties ru = LauncherI18n.loadProperties(LauncherI18n.LANG_RU);
        assertFalse(en.isEmpty());
        assertEquals(en.stringPropertyNames(), zh.stringPropertyNames(), "ZH bundle keys must match EN");
        assertEquals(en.stringPropertyNames(), ru.stringPropertyNames(), "RU bundle keys must match EN");

        assertEquals(LauncherI18n.LANG_ZH, LauncherI18n.detectLanguageForLocale(Locale.SIMPLIFIED_CHINESE));
        assertEquals(LauncherI18n.LANG_RU, LauncherI18n.detectLanguageForLocale(new Locale("ru", "RU")));
        assertEquals(LauncherI18n.LANG_EN, LauncherI18n.detectLanguageForLocale(Locale.US));

        assertEquals(LauncherI18n.LANG_ZH, LauncherI18n.nextLanguage(LauncherI18n.LANG_EN));
        assertEquals(LauncherI18n.LANG_RU, LauncherI18n.nextLanguage(LauncherI18n.LANG_ZH));
        assertEquals(LauncherI18n.LANG_EN, LauncherI18n.nextLanguage(LauncherI18n.LANG_RU));

        LauncherI18n.setLanguage(LauncherI18n.LANG_ZH);
        assertTrue(LauncherI18n.isChinese());
        assertEquals("设置", LauncherI18n.tr("header.settings"));

        LauncherI18n.setLanguage(LauncherI18n.LANG_RU);
        assertFalse(LauncherI18n.isChinese());
        assertEquals("Настройки", LauncherI18n.tr("header.settings"));

        LauncherI18n.setLanguage(LauncherI18n.LANG_EN);

        // Verify config persists language selection
        Path cfgFile = tempDir.resolve("lang.properties");
        LauncherConfig cfg = new LauncherConfig();
        cfg.language = LauncherI18n.LANG_RU;
        cfg.save(cfgFile);
        assertEquals(LauncherI18n.LANG_RU, LauncherConfig.load(cfgFile).language);
    }

    @Test
    void testSafePathAndCrashLogResilience(@TempDir Path tempDir) throws Exception{
        assertNull(SteamLocator.safePath(null));
        assertNull(SteamLocator.safePath("   "));
        assertNull(SteamLocator.safePath("\"\""));
        assertNotNull(SteamLocator.safePath("  \"C:\\Games\\Steam\"  "));
        if(SteamLocator.isWindows()){
            assertNull(SteamLocator.safePath("C:\\bad|path*<>\0name"), "Malformed Windows path must return null instead of throwing");
        }

        RuntimeException boom = new RuntimeException("simulated startup error");
        Path logFile = MultiCoreLauncher.writeCrashLog(tempDir, boom);
        assertNotNull(logFile);
        assertTrue(Files.isRegularFile(logFile));
        String content = new String(Files.readAllBytes(logFile), StandardCharsets.UTF_8);
        assertTrue(content.contains("simulated startup error"));
        assertTrue(content.contains("Java Version:"));
    }

    @Test
    void testFallbackRejectsVanillaJarAndHandoffSetsSteamDir(@TempDir Path tempDir) throws Exception{
        Path dataDir = tempDir.resolve("data");
        Path launcherDir = tempDir.resolve("downloads");
        Files.createDirectories(dataDir);
        Files.createDirectories(launcherDir);

        // Create a vanilla Mindustry.jar (no mdtsVersion / modifier=MindustryS) in Downloads next to launcher
        Path vanillaJar = launcherDir.resolve("Mindustry.jar");
        try(java.util.jar.JarOutputStream jos = new java.util.jar.JarOutputStream(Files.newOutputStream(vanillaJar))){
            jos.putNextEntry(new java.util.jar.JarEntry("version.properties"));
            jos.write("number=7\nbuild=146\nmodifier=release\ntype=official\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        assertFalse(UpdateManager.isMindustrySJar(vanillaJar));

        LauncherConfig cfg = new LauncherConfig();
        assertNull(UpdateManager.findLocalFallbackJar(cfg, dataDir, launcherDir),
            "Automatic fallback must NOT silently hijack an unrelated vanilla Mindustry.jar in Downloads");

        // Create a genuine MindustryS cached JAR and verify fallback accepts it
        Path mdtsJar = dataDir.resolve("Mindustry.jar");
        try(java.util.jar.JarOutputStream jos = new java.util.jar.JarOutputStream(Files.newOutputStream(mdtsJar))){
            jos.putNextEntry(new java.util.jar.JarEntry("version.properties"));
            jos.write("number=8\nbuild=160.9\nmdtsVersion=v0.6.1\nmodifier=MindustryS\ntype=official\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        assertTrue(UpdateManager.isMindustrySJar(mdtsJar));
        assertEquals(mdtsJar, UpdateManager.findLocalFallbackJar(cfg, dataDir, launcherDir));

        // Verify SteamHandoffManager emits -Dmindustry.steam.dir and detects non-ASCII paths
        assertTrue(SteamHandoffManager.isAsciiOnly("C:\\Users\\Alice\\AppData"));
        assertFalse(SteamHandoffManager.isAsciiOnly("C:\\Users\\\u5F20\u4E09\\AppData"));

        Path steamDir = tempDir.resolve("SteamMindustry");
        Files.createDirectories(steamDir);
        Path targetJson = steamDir.resolve("Mindustry.json");
        String vanillaJson = "{\"jrePath\":\"jre\",\"classPath\":[\"jre/desktop.jar\"],\"mainClass\":\"mindustry.desktop.DesktopLauncher\",\"vmArgs\":[]}";
        String patched = SteamHandoffManager.buildPatchedMindustryJson(
            vanillaJson, mdtsJar, targetJson, dataDir.resolve("b.bak"), dataDir.resolve("m.marker"), dataDir.resolve("p.props"), null, ""
        );
        assertTrue(patched.contains("-Dmindustry.steam=true"));
        assertTrue(patched.contains("-Dmindustry.steam.dir="));
    }

    @Test
    void testLauncherSelfUpdateHashDetectionAndStagedCopy(@TempDir Path tempDir) throws Exception{
        Path currentLauncher = tempDir.resolve("MindustryS-Launcher.jar");
        Path newStagedLauncher = tempDir.resolve("MindustryS-Launcher-v0.6.2.jar");
        Files.write(currentLauncher, "old-launcher-bytes".getBytes(StandardCharsets.UTF_8));
        Files.write(newStagedLauncher, "new-launcher-bytes-v0.6.2".getBytes(StandardCharsets.UTF_8));

        String oldHash = UpdateManager.sha256Hex(currentLauncher);
        String newHash = UpdateManager.sha256Hex(newStagedLauncher);
        assertNotEquals(oldHash, newHash);

        Map<String, String> assets = new LinkedHashMap<>();
        assets.put(UpdateManager.LAUNCHER_ASSET_NAME, "https://example.invalid/MindustryS-Launcher.jar");
        assets.put("checksums.sha256", "https://example.invalid/checksums.sha256");
        UpdateManager.ReleaseInfo rel = new UpdateManager.ReleaseInfo("v0.6.2", assets);

        // Same hash -> already up to date (returns null, prevents update loops)
        String sameChecksums = oldHash + "  MindustryS-Launcher.jar\n";
        assertNull(UpdateManager.evaluateLauncherSelfUpdate(rel, currentLauncher, sameChecksums));

        // Missing checksum -> refuses unverified self-update
        assertNull(UpdateManager.evaluateLauncherSelfUpdate(rel, currentLauncher, ""));

        // Newer hash -> detects self-update with expected SHA-256
        String newerChecksums = newHash + "  MindustryS-Launcher.jar\n";
        UpdateManager.LauncherSelfUpdateInfo info = UpdateManager.evaluateLauncherSelfUpdate(rel, currentLauncher, newerChecksums);
        assertNotNull(info);
        assertEquals("v0.6.2", info.tagName());
        assertEquals(newHash, info.expectedSha256());

        // Step 2 apply helper overwrites target JAR and verifies matching SHA-256
        assertTrue(MultiCoreLauncher.applyStagedSelfUpdate(newStagedLauncher, currentLauncher));
        assertEquals(newHash, UpdateManager.sha256Hex(currentLauncher));

        // SemVer & dev-build guards
        assertTrue(UpdateManager.compareSemVerTags("v0.6.3", "v0.6.2") > 0);
        assertTrue(UpdateManager.compareSemVerTags("v0.10.0", "v0.6.9") > 0);
        assertEquals(0, UpdateManager.compareSemVerTags("v0.6.2", "v0.6.2"));
        assertTrue(UpdateManager.compareSemVerTags("v0.6.2-rc1", "v0.6.2") < 0);

        // Local untagged 'dev' build must never overwrite itself with GitHub's release
        assertNull(UpdateManager.evaluateLauncherSelfUpdate(rel, currentLauncher, oldHash + "  MindustryS-Launcher.jar\n", "dev"));

        // Newer tagged launcher (v0.6.3) must never silently downgrade to an older GitHub release (v0.6.2)
        assertNull(UpdateManager.evaluateLauncherSelfUpdate(rel, currentLauncher, oldHash + "  MindustryS-Launcher.jar\n", "v0.6.3"));

        // Same tag with changed SHA-256 (hotfix re-upload) still updates cleanly
        UpdateManager.LauncherSelfUpdateInfo hotfix = UpdateManager.evaluateLauncherSelfUpdate(rel, currentLauncher, oldHash + "  MindustryS-Launcher.jar\n", "v0.6.2");
        assertNotNull(hotfix);
        assertEquals(oldHash, hotfix.expectedSha256());
    }

    @Test
    void testPCoreBufferParserAndJava22NativeAccessFlags(@TempDir Path tempDir) throws Exception{
        // Build a synthetic 64-bit SYSTEM_LOGICAL_PROCESSOR_INFORMATION_EX buffer:
        // 4 P-cores (2 threads each = 8 threads, efficiencyClass=1, bits 0..7) + 4 E-cores (1 thread each, efficiencyClass=0, bits 8..11)
        int recSize = 48; // 32-byte header + 16-byte GROUP_AFFINITY (64-bit)
        byte[] hybrid = new byte[recSize * 8];
        for(int i = 0; i < 4; i++){
            writeCoreRecord64(hybrid, i * recSize, 1, 0x3L << (i * 2), 0);
        }
        for(int i = 0; i < 4; i++){
            writeCoreRecord64(hybrid, (4 + i) * recSize, 0, 1L << (8 + i), 0);
        }
        assertEquals("FF", PCoreAffinity.parsePCoreMaskFromBuffer(hybrid, 8));

        // Symmetric CPU (all efficiencyClass=0) -> empty mask
        byte[] symmetric = new byte[recSize * 4];
        for(int i = 0; i < 4; i++){
            writeCoreRecord64(symmetric, i * recSize, 0, 0x3L << (i * 2), 0);
        }
        assertEquals("", PCoreAffinity.parsePCoreMaskFromBuffer(symmetric, 8));

        // Java 17 target must NOT get P-core affinity or --enable-native-access; Java 25 target MUST get both
        Path fakeJre = tempDir.resolve("jre");
        Files.createDirectories(fakeJre);
        Files.write(fakeJre.resolve("release"), "JAVA_VERSION=\"25.0.1\"\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(25, GameProcessLauncher.detectJavaMajorFromHome(fakeJre));

        LauncherConfig cfg = new LauncherConfig();
        cfg.preferPCores = true;
        assertEquals("", PCoreAffinity.resolveLaunchAffinityArg(cfg, tempDir, null, 17));
        if(SteamLocator.isWindows() && !PCoreAffinity.isFfmSupported()){
            assertEquals("auto", PCoreAffinity.resolveLaunchAffinityArg(cfg, tempDir, null, 25));
        }

        Path javaExe = Paths.get("C:\\Program Files\\Java\\bin\\java.exe");
        Path gameJar = tempDir.resolve("Mindustry.jar");
        ProcessBuilder pb17 = GameProcessLauncher.buildNoSteamProcessBuilder(javaExe, gameJar, cfg, tempDir, "", true, false, 17);
        assertFalse(pb17.command().contains("--enable-native-access=ALL-UNNAMED"));
        ProcessBuilder pb25 = GameProcessLauncher.buildNoSteamProcessBuilder(javaExe, gameJar, cfg, tempDir, "auto", true, false, 25);
        assertTrue(pb25.command().contains("--enable-native-access=ALL-UNNAMED"));
        assertTrue(pb25.command().contains("-Dmindustry.multicore.affinity=auto"));

        String vanilla = "{\"jrePath\":\"jre\",\"classPath\":[\"jre/desktop.jar\"],\"mainClass\":\"mindustry.desktop.DesktopLauncher\",\"vmArgs\":[]}";
        String patched25 = SteamHandoffManager.buildPatchedMindustryJson(
            vanilla, gameJar, tempDir.resolve("Mindustry.json"), tempDir.resolve("b.bak"), tempDir.resolve("m"), tempDir.resolve("p"), null, "auto", true
        );
        assertTrue(patched25.contains("--enable-native-access=ALL-UNNAMED"));
        assertTrue(patched25.contains("-Dmindustry.multicore.affinity=auto"));
    }

    private static void writeCoreRecord64(byte[] buf, int off, int efficiencyClass, long mask, int group){
        // Relationship = 0 (RelationProcessorCore)
        putIntLE(buf, off, 0);
        // Size = 48
        putIntLE(buf, off + 4, 48);
        // EfficiencyClass at offset 9
        buf[off + 9] = (byte)efficiencyClass;
        // GroupCount = 1 at offset 30
        buf[off + 30] = 1;
        buf[off + 31] = 0;
        // KAFFINITY mask at offset 32 (8 bytes)
        putIntLE(buf, off + 32, (int)(mask & 0xFFFFFFFFL));
        putIntLE(buf, off + 36, (int)((mask >>> 32) & 0xFFFFFFFFL));
        // Group at offset 40 (2 bytes)
        buf[off + 40] = (byte)(group & 0xFF);
        buf[off + 41] = (byte)((group >>> 8) & 0xFF);
    }

    private static void putIntLE(byte[] buf, int off, int val){
        buf[off] = (byte)(val & 0xFF);
        buf[off + 1] = (byte)((val >>> 8) & 0xFF);
        buf[off + 2] = (byte)((val >>> 16) & 0xFF);
        buf[off + 3] = (byte)((val >>> 24) & 0xFF);
    }

    @Test
    void testJarPatcherMultiVersionJumpModderForkAndTamperRejection(@TempDir Path tempDir) throws Exception{
        // 1. Create a vanilla 160.9 base JAR with large untouched media + vanilla code
        Path vanillaJar = tempDir.resolve("vanilla-160.9.jar");
        byte[] audioBytes = new byte[4096];
        new Random(42).nextBytes(audioBytes);
        byte[] spriteBytes = new byte[2048];
        new Random(99).nextBytes(spriteBytes);
        Map<String, byte[]> vanillaEntries = new LinkedHashMap<String, byte[]>();
        vanillaEntries.put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nMain-Class: mindustry.desktop.DesktopLauncher\n".getBytes(StandardCharsets.UTF_8));
        vanillaEntries.put("sounds/shoot.ogg", audioBytes);
        vanillaEntries.put("sprites/sprites.png", spriteBytes);
        vanillaEntries.put("mindustry/Core.class", "vanilla-core-v160.9".getBytes(StandardCharsets.UTF_8));
        vanillaEntries.put("mindustry/OldOnly.class", "removed-in-fork".getBytes(StandardCharsets.UTF_8));
        vanillaEntries.put("version.properties", "number=8\nbuild=160.9\nmodifier=release\n".getBytes(StandardCharsets.UTF_8));
        writeTestJar(vanillaJar, vanillaEntries);

        // 2. Create v0.6.1, v0.6.2, and v0.6.4 (or modder full fork) JARs evolving over multiple versions
        Path v061Jar = tempDir.resolve("Mindustry-v0.6.1.jar");
        Map<String, byte[]> v061Entries = new LinkedHashMap<String, byte[]>(vanillaEntries);
        v061Entries.remove("mindustry/OldOnly.class");
        v061Entries.put("mindustry/Core.class", "mdts-core-v0.6.1".getBytes(StandardCharsets.UTF_8));
        v061Entries.put("mindustry/ForkV1.class", "fork-v1".getBytes(StandardCharsets.UTF_8));
        v061Entries.put("version.properties", "number=8\nbuild=160.9\nmdtsVersion=v0.6.1\nmodifier=MindustryS\n".getBytes(StandardCharsets.UTF_8));
        writeTestJar(v061Jar, v061Entries);

        Path v063Jar = tempDir.resolve("Mindustry-v0.6.3.jar");
        Map<String, byte[]> v063Entries = new LinkedHashMap<String, byte[]>(v061Entries);
        v063Entries.put("mindustry/Core.class", "mdts-core-v0.6.3".getBytes(StandardCharsets.UTF_8));
        v063Entries.put("mindustry/ForkV3.class", "fork-v3".getBytes(StandardCharsets.UTF_8));
        v063Entries.put("version.properties", "number=8\nbuild=160.9\nmdtsVersion=v0.6.3\nmodifier=MindustryS\n".getBytes(StandardCharsets.UTF_8));
        writeTestJar(v063Jar, v063Entries);

        Path v064Jar = tempDir.resolve("Mindustry-v0.6.4.jar");
        Map<String, byte[]> v064Entries = new LinkedHashMap<String, byte[]>(v063Entries);
        v064Entries.remove("mindustry/ForkV1.class"); // deleted entry between v0.6.1 and v0.6.4
        v064Entries.put("mindustry/Core.class", "mdts-core-v0.6.4".getBytes(StandardCharsets.UTF_8));
        v064Entries.put("mindustry/ModderForkFeature.class", "modder-fork-feature".getBytes(StandardCharsets.UTF_8));
        v064Entries.put("version.properties", "number=8\nbuild=160.9\nmdtsVersion=v0.6.4\nmodifier=MindustryS\n".getBytes(StandardCharsets.UTF_8));
        writeTestJar(v064Jar, v064Entries);

        // Build Tier 1 delta (v0.6.3 -> v0.6.4) and Tier 2 universal patch (vanilla 160.9 -> v0.6.4)
        Path deltaZip = tempDir.resolve("Mindustry-delta.zip");
        JarPatcher.PatchStats deltaStats = JarPatcher.createPatch(v064Jar, v063Jar, deltaZip, "v0.6.4");
        assertEquals(3, deltaStats.patchedEntries, "Delta should only pack Core.class, ModderForkFeature.class, version.properties");
        assertTrue(deltaStats.reusedEntries >= 3, "Media and unchanged classes must be reused from donor");

        Path universalPatchZip = tempDir.resolve("Mindustry-patch.zip");
        JarPatcher.PatchStats univStats = JarPatcher.createPatch(v064Jar, vanillaJar, universalPatchZip, "v0.6.4");
        assertTrue(univStats.reusedEntries >= 3, "Universal patch reuses untouched vanilla audio/sprites/manifest");

        // Case A: Single-step Tier 1 delta (v0.6.3 -> v0.6.4)
        Path assembledFrom063 = tempDir.resolve("assembled-from-063.jar");
        JarPatcher.applyPatch(deltaZip, Collections.singletonList(v063Jar), assembledFrom063, null);
        assertJarEntriesEqual(v064Entries, assembledFrom063);

        // Case B: Skipped multi-version jump (v0.6.1 -> v0.6.4 using universal patch!)
        Path assembledFrom061 = tempDir.resolve("assembled-from-061.jar");
        JarPatcher.applyPatch(universalPatchZip, Collections.singletonList(v061Jar), assembledFrom061, null);
        assertJarEntriesEqual(v064Entries, assembledFrom061);

        // Case C: Brand-new Steam install or switching from vanilla 160.9 -> v0.6.4
        Path assembledFromVanilla = tempDir.resolve("assembled-from-vanilla.jar");
        JarPatcher.applyPatch(universalPatchZip, Collections.singletonList(vanillaJar), assembledFromVanilla, null);
        assertJarEntriesEqual(v064Entries, assembledFromVanilla);

        // Case D: Multi-donor assembly (modder fork JAR missing sprites + Steam vanilla JAR supplying sprites)
        Path partialForkJar = tempDir.resolve("partial-fork.jar");
        Map<String, byte[]> partialEntries = new LinkedHashMap<String, byte[]>(v061Entries);
        partialEntries.remove("sprites/sprites.png");
        writeTestJar(partialForkJar, partialEntries);
        Path assembledMultiDonor = tempDir.resolve("assembled-multi-donor.jar");
        JarPatcher.applyPatch(universalPatchZip, Arrays.asList(partialForkJar, vanillaJar), assembledMultiDonor, null);
        assertJarEntriesEqual(v064Entries, assembledMultiDonor);

        // Case E: Tampered/incompatible donor MUST fail cleanly and delete partial output
        Path corruptDonor = tempDir.resolve("corrupt-donor.jar");
        Map<String, byte[]> corruptEntries = new LinkedHashMap<String, byte[]>(vanillaEntries);
        corruptEntries.put("sounds/shoot.ogg", "corrupted-audio".getBytes(StandardCharsets.UTF_8));
        writeTestJar(corruptDonor, corruptEntries);
        Path failedOut = tempDir.resolve("should-not-exist.jar");
        assertThrows(java.io.IOException.class, () ->
            JarPatcher.applyPatch(universalPatchZip, Collections.singletonList(corruptDonor), failedOut, null)
        );
        assertFalse(Files.exists(failedOut), "Failed patch assembly must clean up output file");
    }

    @Test
    void testThreeTierPatchSelectionAndEndToEndHttpWaterfall(@TempDir Path tempDir) throws Exception{
        Path vanillaJar = tempDir.resolve("steam").resolve("jre").resolve("desktop.jar");
        Files.createDirectories(vanillaJar.getParent());
        byte[] audioBytes = new byte[2048];
        new Random(7).nextBytes(audioBytes);
        Map<String, byte[]> baseEntries = new LinkedHashMap<String, byte[]>();
        baseEntries.put("sounds/bg.ogg", audioBytes);
        baseEntries.put("mindustry/App.class", "v160.9".getBytes(StandardCharsets.UTF_8));
        baseEntries.put("version.properties", "number=8\nbuild=160.9\nmodifier=release\n".getBytes(StandardCharsets.UTF_8));
        writeTestJar(vanillaJar, baseEntries);

        Path v063Jar = tempDir.resolve("release-v063.jar");
        Map<String, byte[]> v063Entries = new LinkedHashMap<String, byte[]>(baseEntries);
        v063Entries.put("mindustry/App.class", "v0.6.3".getBytes(StandardCharsets.UTF_8));
        v063Entries.put("version.properties", "number=8\nbuild=160.9\nmdtsVersion=v0.6.3\nmodifier=MindustryS\n".getBytes(StandardCharsets.UTF_8));
        writeTestJar(v063Jar, v063Entries);

        Path v064Jar = tempDir.resolve("release-v064.jar");
        Map<String, byte[]> v064Entries = new LinkedHashMap<String, byte[]>(baseEntries);
        v064Entries.put("mindustry/App.class", "v0.6.4".getBytes(StandardCharsets.UTF_8));
        v064Entries.put("mindustry/NewFeature.class", "new-064".getBytes(StandardCharsets.UTF_8));
        v064Entries.put("version.properties", "number=8\nbuild=160.9\nmdtsVersion=v0.6.4\nmodifier=MindustryS\n".getBytes(StandardCharsets.UTF_8));
        writeTestJar(v064Jar, v064Entries);

        Path deltaZip = tempDir.resolve("Mindustry-delta.zip");
        Path patchZip = tempDir.resolve("Mindustry-patch.zip");
        JarPatcher.createPatch(v064Jar, v063Jar, deltaZip, "v0.6.4");
        JarPatcher.createPatch(v064Jar, vanillaJar, patchZip, "v0.6.4");

        JarPatcher.PatchInfo patchInfo = new JarPatcher.PatchInfo("Mindustry-delta.zip", "v0.6.3", "Mindustry-patch.zip", "160.9");
        String checksumsText = UpdateManager.sha256Hex(v064Jar) + "  Mindustry.jar\n"
            + UpdateManager.sha256Hex(deltaZip) + "  Mindustry-delta.zip\n"
            + UpdateManager.sha256Hex(patchZip) + "  Mindustry-patch.zip\n";

        // Test candidate selection logic
        Map<String, String> dummyAssets = new LinkedHashMap<String, String>();
        dummyAssets.put("Mindustry.jar", "http://127.0.0.1/Mindustry.jar");
        dummyAssets.put("Mindustry-delta.zip", "http://127.0.0.1/Mindustry-delta.zip");
        dummyAssets.put("Mindustry-patch.zip", "http://127.0.0.1/Mindustry-patch.zip");
        UpdateManager.ReleaseInfo dummyRel = new UpdateManager.ReleaseInfo("v0.6.4", dummyAssets);

        Path dataTier1 = tempDir.resolve("data-tier1");
        Files.createDirectories(dataTier1);
        Files.copy(v063Jar, dataTier1.resolve("Mindustry.jar"));
        LauncherConfig cfg1 = new LauncherConfig();
        cfg1.mode = "standalone";
        cfg1.installedTag = "v0.6.3";
        assertEquals(Arrays.asList("Mindustry-delta.zip", "Mindustry-patch.zip"),
            UpdateManager.selectPatchCandidateAssets(dummyRel, cfg1, dataTier1, Collections.singletonList(dataTier1.resolve("Mindustry.jar")), patchInfo));

        // Skipped version (v0.6.1 -> v0.6.4) skips Tier 1 delta and selects Tier 2 universal patch directly
        cfg1.installedTag = "v0.6.1";
        assertEquals(Collections.singletonList("Mindustry-patch.zip"),
            UpdateManager.selectPatchCandidateAssets(dummyRel, cfg1, dataTier1, Collections.singletonList(dataTier1.resolve("Mindustry.jar")), patchInfo));

        // Zero donors -> skips patches completely (straight to Tier 3 full JAR)
        assertTrue(UpdateManager.selectPatchCandidateAssets(dummyRel, cfg1, dataTier1, Collections.<Path>emptyList(), patchInfo).isEmpty());

        // End-to-end HTTP test via local JDK HttpServer
        final List<String> requestedPaths = Collections.synchronizedList(new ArrayList<String>());
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try{
            final Map<String, byte[]> files = new HashMap<String, byte[]>();
            files.put("/Mindustry.jar", Files.readAllBytes(v064Jar));
            files.put("/Mindustry-delta.zip", Files.readAllBytes(deltaZip));
            files.put("/Mindustry-patch.zip", Files.readAllBytes(patchZip));
            files.put("/patch-info.properties", patchInfo.format().getBytes(StandardCharsets.UTF_8));
            files.put("/checksums.sha256", checksumsText.getBytes(StandardCharsets.UTF_8));

            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                requestedPaths.add(path);
                byte[] body = files.get(path);
                if(body == null){
                    exchange.sendResponseHeaders(404, -1);
                }else{
                    exchange.sendResponseHeaders(200, body.length);
                    try(java.io.OutputStream os = exchange.getResponseBody()){
                        os.write(body);
                    }
                }
                exchange.close();
            });
            server.start();
            int port = server.getAddress().getPort();
            String baseUrl = "http://127.0.0.1:" + port;

            Map<String, String> liveAssets = new LinkedHashMap<String, String>();
            liveAssets.put("Mindustry.jar", baseUrl + "/Mindustry.jar");
            liveAssets.put("Mindustry-delta.zip", baseUrl + "/Mindustry-delta.zip");
            liveAssets.put("Mindustry-patch.zip", baseUrl + "/Mindustry-patch.zip");
            liveAssets.put("patch-info.properties", baseUrl + "/patch-info.properties");
            liveAssets.put("checksums.sha256", baseUrl + "/checksums.sha256");
            UpdateManager.ReleaseInfo liveRel = new UpdateManager.ReleaseInfo("v0.6.4", liveAssets);

            // 1. Tier 1 delta (v0.6.3 -> v0.6.4): full Mindustry.jar must NOT be downloaded
            requestedPaths.clear();
            cfg1.installedTag = "v0.6.3";
            Path out1 = UpdateManager.resolveOrUpdateJar(cfg1, dataTier1, dataTier1.resolve("launcher.properties"), null, liveRel, null);
            assertJarEntriesEqual(v064Entries, out1);
            assertEquals("v0.6.4", cfg1.installedTag);
            assertTrue(requestedPaths.contains("/Mindustry-delta.zip"));
            assertFalse(requestedPaths.contains("/Mindustry.jar"), "Tier 1 delta must avoid downloading full Mindustry.jar");

            // 2. Tier 2 fresh Steam install (donor = Steam vanilla jre/desktop.jar): full Mindustry.jar must NOT be downloaded
            requestedPaths.clear();
            Path dataSteamFresh = tempDir.resolve("data-steam-fresh");
            LauncherConfig cfgSteam = new LauncherConfig();
            cfgSteam.mode = "steam";
            cfgSteam.steamDir = tempDir.resolve("steam").toString();
            cfgSteam.installedTag = "";
            Path out2 = UpdateManager.resolveOrUpdateJar(cfgSteam, dataSteamFresh, dataSteamFresh.resolve("launcher.properties"), null, liveRel, null);
            assertJarEntriesEqual(v064Entries, out2);
            assertEquals("v0.6.4", cfgSteam.installedTag);
            assertTrue(requestedPaths.contains("/Mindustry-patch.zip"));
            assertFalse(requestedPaths.contains("/Mindustry-delta.zip"));
            assertFalse(requestedPaths.contains("/Mindustry.jar"), "Fresh Steam install should patch from Steam jre/desktop.jar");

            // 3. Tier 3 fallback: fresh Standalone with zero local donors downloads full Mindustry.jar directly
            requestedPaths.clear();
            Path dataStandaloneFresh = tempDir.resolve("data-standalone-fresh");
            LauncherConfig cfgFresh = new LauncherConfig();
            cfgFresh.mode = "standalone";
            cfgFresh.installedTag = "";
            Path out3 = UpdateManager.resolveOrUpdateJar(cfgFresh, dataStandaloneFresh, dataStandaloneFresh.resolve("launcher.properties"), null, liveRel, null);
            assertJarEntriesEqual(v064Entries, out3);
            assertTrue(requestedPaths.contains("/Mindustry.jar"));
            assertFalse(requestedPaths.contains("/Mindustry-patch.zip"), "With zero donors, should go straight to full Mindustry.jar");
        }finally{
            server.stop(0);
        }
    }

    private static void writeTestJar(Path path, Map<String, byte[]> entries) throws Exception{
        try(java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(path), StandardCharsets.UTF_8)){
            for(Map.Entry<String, byte[]> e : entries.entrySet()){
                zos.putNextEntry(new java.util.zip.ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
    }

    private static void assertJarEntriesEqual(Map<String, byte[]> expected, Path actualJar) throws Exception{
        Map<String, byte[]> actual = new LinkedHashMap<String, byte[]>();
        try(java.util.zip.ZipFile zf = new java.util.zip.ZipFile(actualJar.toFile(), StandardCharsets.UTF_8)){
            Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
            while(en.hasMoreElements()){
                java.util.zip.ZipEntry ze = en.nextElement();
                if(ze.isDirectory()) continue;
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                try(java.io.InputStream in = zf.getInputStream(ze)){
                    int n;
                    while((n = in.read(buf)) >= 0) baos.write(buf, 0, n);
                }
                actual.put(ze.getName(), baos.toByteArray());
            }
        }
        assertEquals(expected.keySet(), actual.keySet(), "Assembled JAR entry set must match target exactly");
        for(Map.Entry<String, byte[]> e : expected.entrySet()){
            assertArrayEquals(e.getValue(), actual.get(e.getKey()), "Mismatch in entry " + e.getKey());
        }
    }

    @Test
    void testChainedMultiHopDeltaStackingAndSizeCapFallback(@TempDir Path tempDir) throws Exception{
        byte[] sharedAudio = new byte[4096];
        new Random(123).nextBytes(sharedAudio);

        Map<String, byte[]> v063 = new LinkedHashMap<String, byte[]>();
        v063.put("sounds/music.ogg", sharedAudio);
        v063.put("mindustry/Core.class", "core-063".getBytes(StandardCharsets.UTF_8));
        v063.put("mindustry/Legacy.class", "legacy-removed-in-065".getBytes(StandardCharsets.UTF_8));
        v063.put("version.properties", "number=8\nbuild=160.9\nmdtsVersion=v0.6.3\nmodifier=MindustryS\n".getBytes(StandardCharsets.UTF_8));

        Map<String, byte[]> v064 = new LinkedHashMap<String, byte[]>(v063);
        v064.put("mindustry/Feat064.class", "added-in-064".getBytes(StandardCharsets.UTF_8));
        v064.put("version.properties", "number=8\nbuild=160.9\nmdtsVersion=v0.6.4\nmodifier=MindustryS\n".getBytes(StandardCharsets.UTF_8));

        Map<String, byte[]> v065 = new LinkedHashMap<String, byte[]>(v064);
        v065.remove("mindustry/Legacy.class");
        v065.put("mindustry/Feat065.class", "added-in-065".getBytes(StandardCharsets.UTF_8));
        v065.put("version.properties", "number=8\nbuild=160.9\nmdtsVersion=v0.6.5\nmodifier=MindustryS\n".getBytes(StandardCharsets.UTF_8));

        Map<String, byte[]> v066 = new LinkedHashMap<String, byte[]>(v065);
        v066.put("mindustry/Core.class", "core-066".getBytes(StandardCharsets.UTF_8));
        v066.put("mindustry/Feat066.class", "added-in-066".getBytes(StandardCharsets.UTF_8));
        v066.put("version.properties", "number=8\nbuild=160.9\nmdtsVersion=v0.6.6\nmodifier=MindustryS\n".getBytes(StandardCharsets.UTF_8));

        Path jar063 = tempDir.resolve("v063.jar");
        Path jar064 = tempDir.resolve("v064.jar");
        Path jar065 = tempDir.resolve("v065.jar");
        Path jar066 = tempDir.resolve("v066.jar");
        writeTestJar(jar063, v063);
        writeTestJar(jar064, v064);
        writeTestJar(jar065, v065);
        writeTestJar(jar066, v066);

        Path d064 = tempDir.resolve("delta-064.zip");
        Path d065 = tempDir.resolve("delta-065.zip");
        Path d066 = tempDir.resolve("delta-066.zip");
        Path univ066 = tempDir.resolve("patch-066.zip");
        JarPatcher.createPatch(jar064, jar063, d064, "v0.6.4");
        JarPatcher.createPatch(jar065, jar064, d065, "v0.6.5");
        JarPatcher.createPatch(jar066, jar065, d066, "v0.6.6");
        JarPatcher.createPatch(jar066, jar063, univ066, "v0.6.6");

        final List<String> requested = Collections.synchronizedList(new ArrayList<String>());
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try{
            final Map<String, byte[]> files = new HashMap<String, byte[]>();
            files.put("/064/Mindustry-delta.zip", Files.readAllBytes(d064));
            files.put("/064/patch-info.properties", new JarPatcher.PatchInfo("Mindustry-delta.zip", "v0.6.3", "", "160.9").format().getBytes(StandardCharsets.UTF_8));
            files.put("/064/checksums.sha256", (UpdateManager.sha256Hex(d064) + "  Mindustry-delta.zip\n").getBytes(StandardCharsets.UTF_8));

            files.put("/065/Mindustry-delta.zip", Files.readAllBytes(d065));
            files.put("/065/patch-info.properties", new JarPatcher.PatchInfo("Mindustry-delta.zip", "v0.6.4", "", "160.9").format().getBytes(StandardCharsets.UTF_8));
            files.put("/065/checksums.sha256", (UpdateManager.sha256Hex(d065) + "  Mindustry-delta.zip\n").getBytes(StandardCharsets.UTF_8));

            files.put("/066/Mindustry.jar", Files.readAllBytes(jar066));
            files.put("/066/Mindustry-delta.zip", Files.readAllBytes(d066));
            files.put("/066/Mindustry-patch.zip", Files.readAllBytes(univ066));
            files.put("/066/patch-info.properties", new JarPatcher.PatchInfo("Mindustry-delta.zip", "v0.6.5", "Mindustry-patch.zip", "160.9").format().getBytes(StandardCharsets.UTF_8));
            files.put("/066/checksums.sha256", (
                UpdateManager.sha256Hex(jar066) + "  Mindustry.jar\n"
                + UpdateManager.sha256Hex(d066) + "  Mindustry-delta.zip\n"
                + UpdateManager.sha256Hex(univ066) + "  Mindustry-patch.zip\n"
            ).getBytes(StandardCharsets.UTF_8));

            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                requested.add(path);
                byte[] body = files.get(path);
                if(body == null){
                    exchange.sendResponseHeaders(404, -1);
                }else{
                    exchange.sendResponseHeaders(200, body.length);
                    try(java.io.OutputStream os = exchange.getResponseBody()){
                        os.write(body);
                    }
                }
                exchange.close();
            });
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

            Map<String, String> a066 = new LinkedHashMap<String, String>();
            a066.put("Mindustry.jar", baseUrl + "/066/Mindustry.jar");
            a066.put("Mindustry-delta.zip", baseUrl + "/066/Mindustry-delta.zip");
            a066.put("Mindustry-patch.zip", baseUrl + "/066/Mindustry-patch.zip");
            a066.put("patch-info.properties", baseUrl + "/066/patch-info.properties");
            a066.put("checksums.sha256", baseUrl + "/066/checksums.sha256");
            Map<String, Long> s066 = new LinkedHashMap<String, Long>();
            s066.put("Mindustry-delta.zip", 1000L);
            s066.put("Mindustry-patch.zip", 50000L); // larger than 3 chained deltas (3000L)

            Map<String, String> a065 = new LinkedHashMap<String, String>();
            a065.put("Mindustry.jar", baseUrl + "/066/Mindustry.jar");
            a065.put("Mindustry-delta.zip", baseUrl + "/065/Mindustry-delta.zip");
            a065.put("patch-info.properties", baseUrl + "/065/patch-info.properties");
            a065.put("checksums.sha256", baseUrl + "/065/checksums.sha256");
            Map<String, Long> s065 = Collections.singletonMap("Mindustry-delta.zip", 1000L);

            Map<String, String> a064 = new LinkedHashMap<String, String>();
            a064.put("Mindustry.jar", baseUrl + "/066/Mindustry.jar");
            a064.put("Mindustry-delta.zip", baseUrl + "/064/Mindustry-delta.zip");
            a064.put("patch-info.properties", baseUrl + "/064/patch-info.properties");
            a064.put("checksums.sha256", baseUrl + "/064/checksums.sha256");
            Map<String, Long> s064 = Collections.singletonMap("Mindustry-delta.zip", 1000L);

            List<UpdateManager.ReleaseInfo> recent = Arrays.asList(
                new UpdateManager.ReleaseInfo("v0.6.6", a066, s066),
                new UpdateManager.ReleaseInfo("v0.6.5", a065, s065),
                new UpdateManager.ReleaseInfo("v0.6.4", a064, s064)
            );

            // 1. 3-hop chained upgrade (v0.6.3 -> v0.6.4 -> v0.6.5 -> v0.6.6) in ONE pass!
            Path dataChain = tempDir.resolve("data-chain");
            Files.createDirectories(dataChain);
            Files.copy(jar063, dataChain.resolve("Mindustry.jar"));
            LauncherConfig cfg = new LauncherConfig();
            cfg.mode = "standalone";
            cfg.installedTag = "v0.6.3";

            requested.clear();
            Path assembled = UpdateManager.resolveOrUpdateJar(cfg, dataChain, dataChain.resolve("launcher.properties"), null, recent, null);
            assertJarEntriesEqual(v066, assembled);
            assertEquals("v0.6.6", cfg.installedTag);
            assertTrue(requested.contains("/066/Mindustry-delta.zip"));
            assertTrue(requested.contains("/065/Mindustry-delta.zip"));
            assertTrue(requested.contains("/064/Mindustry-delta.zip"));
            assertFalse(requested.contains("/066/Mindustry-patch.zip"), "3-hop chain smaller than universal patch must NOT download universal patch");
            assertFalse(requested.contains("/066/Mindustry.jar"), "3-hop chain must NOT download full JAR");

            // 2. Size cap guard: when sum of chained deltas >= universal patch size, jump directly to Tier 2 universal patch
            Map<String, Long> s066SmallUniv = new LinkedHashMap<String, Long>();
            s066SmallUniv.put("Mindustry-delta.zip", 1000L);
            s066SmallUniv.put("Mindustry-patch.zip", 2500L); // smaller than 3x1000L = 3000L
            List<UpdateManager.ReleaseInfo> recentSmallUniv = Arrays.asList(
                new UpdateManager.ReleaseInfo("v0.6.6", a066, s066SmallUniv),
                new UpdateManager.ReleaseInfo("v0.6.5", a065, s065),
                new UpdateManager.ReleaseInfo("v0.6.4", a064, s064)
            );
            Path dataCap = tempDir.resolve("data-cap");
            Files.createDirectories(dataCap);
            Files.copy(jar063, dataCap.resolve("Mindustry.jar"));
            LauncherConfig cfgCap = new LauncherConfig();
            cfgCap.mode = "standalone";
            cfgCap.installedTag = "v0.6.3";

            requested.clear();
            Path assembledCap = UpdateManager.resolveOrUpdateJar(cfgCap, dataCap, dataCap.resolve("launcher.properties"), null, recentSmallUniv, null);
            assertJarEntriesEqual(v066, assembledCap);
            assertTrue(requested.contains("/066/Mindustry-patch.zip"), "Must prefer universal patch when smaller than chained deltas");
            assertFalse(requested.contains("/066/Mindustry-delta.zip"));
            assertFalse(requested.contains("/066/Mindustry.jar"));
        }finally{
            server.stop(0);
        }
    }
}
