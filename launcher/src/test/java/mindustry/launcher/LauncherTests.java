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
}
