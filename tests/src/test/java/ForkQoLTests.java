import arc.*;
import arc.struct.*;
import mindustry.*;
import mindustry.audio.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.game.*;
import mindustry.graphics.*;
import mindustry.mod.*;
import mindustry.type.*;
import mindustry.ui.*;
import org.junit.jupiter.api.*;

import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

public class ForkQoLTests{

    @BeforeAll
    public static void launch(){
        ApplicationTests.launchApplication(true);
    }

    @AfterAll
    static void restore(){
        DamagePopupRenderer.clear();
        ForkQoL.syncFromSettings();
    }

    @Test
    void testDamagePopupConcurrentRecordingAggregationAndCap() throws Exception{
        boolean prevHeadless = Vars.headless;
        boolean prevEnabled = ForkQoL.damagePopup;
        float prevMin = ForkQoL.damagePopupMin;
        try{
            Vars.headless = false;
            ForkQoL.damagePopup = true;
            ForkQoL.damagePopupMin = 10f;
            DamagePopupRenderer.clear();

            // 1. Concurrent recording across 8 worker threads at the same cluster coordinate (below & above threshold)
            int workers = 8;
            int hitsPerWorker = 20;
            ExecutorService pool = Executors.newFixedThreadPool(workers);
            CountDownLatch startLatch = new CountDownLatch(1);
            CountDownLatch doneLatch = new CountDownLatch(workers);
            try{
                for(int w = 0; w < workers; w++){
                    pool.execute(() -> {
                        try{
                            startLatch.await();
                            for(int i = 0; i < hitsPerWorker; i++){
                                DamagePopupRenderer.record(100f, 100f, 25f, false, Team.crux);
                                DamagePopupRenderer.record(100f, 100f, 5f, false, Team.crux); // below min=10
                                DamagePopupRenderer.record(240f, 240f, 15f, true, Team.sharded);
                            }
                        }catch(InterruptedException ignored){
                        }finally{
                            doneLatch.countDown();
                        }
                    });
                }
                startLatch.countDown();
                assertTrue(doneLatch.await(10, TimeUnit.SECONDS));
            }finally{
                pool.shutdownNow();
            }

            DamagePopupRenderer.drainPending();
            assertEquals(2, DamagePopupRenderer.activeCount());
            assertEquals(workers * hitsPerWorker * 25f, DamagePopupRenderer.activeAmount(0), 1e-3f);
            assertFalse(DamagePopupRenderer.activeIsHeal(0));
            assertEquals(workers * hitsPerWorker * 15f, DamagePopupRenderer.activeAmount(1), 1e-3f);
            assertTrue(DamagePopupRenderer.activeIsHeal(1));

            // 2. Cap enforcement (> 300 distinct coordinates -> capped at MAX_ACTIVE = 256)
            DamagePopupRenderer.clear();
            for(int i = 0; i < 320; i++){
                DamagePopupRenderer.record(i * 100f, 500f, 50f, false, Team.crux);
            }
            DamagePopupRenderer.drainPending();
            assertEquals(DamagePopupRenderer.MAX_ACTIVE, DamagePopupRenderer.activeCount());

            // 3. Clear resets active popups
            DamagePopupRenderer.clear();
            assertEquals(0, DamagePopupRenderer.activeCount());
        }finally{
            DamagePopupRenderer.clear();
            Vars.headless = prevHeadless;
            ForkQoL.damagePopup = prevEnabled;
            ForkQoL.damagePopupMin = prevMin;
        }
    }

    @Test
    void testCoreItemsRateTrackerEmaAndReset(){
        var tracker = new CoreItemsDisplay.RateTracker();

        tracker.sample(new int[]{100, 50}, 1.0f);
        assertEquals(0f, tracker.rate(0), 1e-4f);
        assertEquals(0f, tracker.rate(1), 1e-4f);

        tracker.sample(new int[]{120, 40}, 1.0f);
        assertEquals(7.0f, tracker.rate(0), 1e-4f); // 0 + 0.35 * 20
        assertEquals(-3.5f, tracker.rate(1), 1e-4f); // 0 + 0.35 * (-10)

        tracker.reset();
        assertEquals(0f, tracker.rate(0), 1e-4f);
        assertEquals(0f, tracker.rate(1), 1e-4f);
    }

    @Test
    void testForkQoLResetDefaults(){
        ForkQoL.minZoomMult = 0.4f;
        ForkQoL.maxZoomMult = 2.5f;
        ForkQoL.unitBars = true;
        ForkQoL.unitStatusTimers = true;
        ForkQoL.unitItemCounts = true;
        ForkQoL.turretRanges = true;
        ForkQoL.enemyTurretRanges = true;
        ForkQoL.enemyHoverInfo = true;
        ForkQoL.buildProgress = true;
        ForkQoL.logicLinks = true;
        ForkQoL.logicVarMaxRows = 20;
        ForkQoL.logicVarFontScale = 1.25f;
        ForkQoL.damagePopup = true;
        ForkQoL.coreItemRates = true;
        ForkQoL.wavePreview = true;
        ForkQoL.consumeItemBars = true;
        ForkQoL.liquidBarDetails = true;
        ForkQoL.compactPowerDisplay = true;
        ForkQoL.balancedAudio = true;
        ForkQoL.muteOnBackground = true;
        ForkQoL.flashTaskbarOnEnd = true;
        ForkQoL.buildingHealthBarNumbers = true;
        ForkQoL.hideDecorativeBlocks = true;

        try{
            ForkQoL.resetDefaults();

            assertEquals(1.0f, ForkQoL.minZoomMult, 1e-5f);
            assertEquals(1.0f, ForkQoL.maxZoomMult, 1e-5f);
            assertFalse(ForkQoL.unitBars);
            assertFalse(ForkQoL.unitStatusTimers);
            assertFalse(ForkQoL.unitItemCounts);
            assertFalse(ForkQoL.turretRanges);
            assertFalse(ForkQoL.enemyTurretRanges);
            assertFalse(ForkQoL.enemyHoverInfo);
            assertFalse(ForkQoL.buildProgress);
            assertFalse(ForkQoL.logicLinks);
            assertEquals(0, ForkQoL.logicVarMaxRows);
            assertEquals(1.0f, ForkQoL.logicVarFontScale, 1e-5f);
            assertFalse(ForkQoL.damagePopup);
            assertEquals(10f, ForkQoL.damagePopupMin, 1e-5f);
            assertFalse(ForkQoL.coreItemRates);
            assertFalse(ForkQoL.wavePreview);
            assertFalse(ForkQoL.consumeItemBars);
            assertFalse(ForkQoL.liquidBarDetails);
            assertFalse(ForkQoL.compactPowerDisplay);
            assertFalse(ForkQoL.balancedAudio);
            assertFalse(ForkQoL.muteOnBackground);
            assertFalse(ForkQoL.flashTaskbarOnEnd);
            assertFalse(ForkQoL.buildingHealthBarNumbers);
            assertFalse(ForkQoL.unitItemBar);
            assertFalse(ForkQoL.hideDecorativeBlocks);
            assertFalse(ForkQoL.hasAnyWorldOverlay());
        }finally{
            // Restore default settings keys cleanly so user preferences aren't altered
            ForkQoL.unitBars = true;
            ForkQoL.unitStatusTimers = true;
            ForkQoL.unitItemCounts = true;
            ForkQoL.enemyTurretRanges = true;
            ForkQoL.enemyHoverInfo = true;
            ForkQoL.buildProgress = true;
            ForkQoL.logicLinks = true;
            ForkQoL.logicVarMaxRows = 12;
            ForkQoL.logicVarFontScale = 1.0f;
            ForkQoL.damagePopup = true;
            ForkQoL.coreItemRates = true;
            ForkQoL.wavePreview = true;
            ForkQoL.consumeItemBars = true;
            ForkQoL.liquidBarDetails = true;
            ForkQoL.compactPowerDisplay = true;
            ForkQoL.balancedAudio = true;
            ForkQoL.muteOnBackground = true;
            ForkQoL.flashTaskbarOnEnd = true;
            ForkQoL.buildingHealthBarNumbers = true;
            ForkQoL.unitItemBar = true;
            ForkQoL.hideDecorativeBlocks = false;
        }
    }

    @Test
    void testWaveSummaryMath(){
        UnitType grunt = new UnitType("fork-qol-test-grunt");
        grunt.health = 200f;

        UnitType boss = new UnitType("fork-qol-test-boss");
        boss.health = 1000f;

        SpawnGroup g1 = new SpawnGroup(grunt);
        g1.begin = 1;
        g1.unitAmount = 4;
        g1.unitScaling = 1f;
        g1.shields = 25f;

        SpawnGroup g2 = new SpawnGroup(boss);
        g2.begin = 3;
        g2.spacing = 3;
        g2.unitAmount = 1;
        g2.shields = 500f;
        g2.effect = StatusEffects.boss;

        Seq<SpawnGroup> spawns = Seq.with(g1, g2);

        var wave1 = ForkQoL.summarizeWave(spawns, 1);
        assertEquals(4, wave1.totalUnits);
        assertFalse(wave1.hasBoss);
        assertEquals(800f, wave1.totalHp, 1e-3f);
        assertEquals(100f, wave1.totalShield, 1e-3f);

        var wave3 = ForkQoL.summarizeWave(spawns, 3);
        assertTrue(wave3.hasBoss);
        float expectedBossHp = 1000f * StatusEffects.boss.healthMultiplier;
        assertEquals(7, wave3.totalUnits);
        assertEquals(1200f + expectedBossHp, wave3.totalHp, 1e-2f);
        assertEquals(650f, wave3.totalShield, 1e-3f);
    }

    @Test
    void testForkModConfigIsolationAndIncompatibleRegistry(){
        String testMod = "qol-iso-test";
        String steamKey = "mod-" + testMod + "-enabled";
        String forkKey = ForkModConfig.enabledKey(testMod);
        String forkFailKey = ForkModConfig.failedKey(testMod);
        String steamQolKey = "mod-mindustry-qol-enabled";
        String forkQolKey = ForkModConfig.enabledKey("mindustry-qol");

        try{
            Core.settings.remove(forkKey);
            Core.settings.remove(forkFailKey);
            Core.settings.remove(forkQolKey);

            // 1. Unseen compatible mod seeds from Steam's setting; default-disabled mindustry-qol starts OFF.
            Core.settings.put(steamKey, true);
            assertTrue(ForkModConfig.isEnabled(testMod, "example.ModMain"));

            Core.settings.put(steamQolKey, true);
            assertFalse(ForkModConfig.isEnabled("mindustry-qol", "mindustryqol.QoLMod"));

            // 2. Toggling in Fork writes fork-mod-* only and never touches Steam's mod-* key.
            ForkModConfig.setEnabled(testMod, false);
            assertFalse(ForkModConfig.isEnabled(testMod, "example.ModMain"));
            assertTrue(Core.settings.getBool(steamKey, false));
            assertTrue(Core.settings.has(forkKey));

            // Explicitly enabling mindustry-qol in Fork overrides its initial OFF default.
            ForkModConfig.setEnabled("mindustry-qol", true);
            assertTrue(ForkModConfig.isEnabled("mindustry-qol", "mindustryqol.QoLMod"));

            // Failed flag isolation.
            ForkModConfig.setFailed(testMod, true);
            assertTrue(ForkModConfig.isFailed(testMod));
            assertFalse(Core.settings.getBool("mod-" + testMod + "-failed", false));

            // 3. Incompatible mods (by ID and by main class prefix) are always skipped & blocked.
            assertTrue(ForkModConfig.isIncompatible("mindustryx", "some.Main"));
            assertFalse(ForkModConfig.isEnabled("mindustryx", "some.Main"));
            assertTrue(ForkModConfig.isIncompatible("renamed-loader", "mindustryX.loader.Main"));
            assertFalse(ForkModConfig.isEnabled("renamed-loader", "mindustryX.loader.Main"));

            // 4. Extensible registry supports adding future conflicting mods cleanly.
            String customReason = "Overrides chunk renderer.";
            ForkModConfig.registerIncompatible("future-conflict-mod", customReason);
            assertTrue(ForkModConfig.isIncompatible("Future-Conflict-Mod", null));
            assertEquals(customReason, ForkModConfig.incompatibleReason("future-conflict-mod", null));
            assertFalse(ForkModConfig.isEnabled("future-conflict-mod", null));
        }finally{
            Core.settings.remove(steamKey);
            Core.settings.remove(forkKey);
            Core.settings.remove(forkFailKey);
            Core.settings.remove(steamQolKey);
            Core.settings.remove(forkQolKey);
        }
    }

    @Test
    void testConsumeBarsFormattingFractionAndColor(){
        assertEquals("0", ConsumeBars.formatCompact(0));
        assertEquals("600", ConsumeBars.formatCompact(600));
        assertEquals("1k", ConsumeBars.formatCompact(1000));
        assertEquals("1.5k", ConsumeBars.formatCompact(1500));
        assertEquals("12k", ConsumeBars.formatCompact(12000));
        assertEquals("1.5M", ConsumeBars.formatCompact(1_500_000));

        assertEquals("[#ff6b6b]0[]/1k", ConsumeBars.formatFraction(0, 1000));
        assertEquals("420/1k", ConsumeBars.formatFraction(420, 1000));

        assertEquals(0f, ConsumeBars.fraction(0, 1000), 1e-5f);
        assertEquals(0.5f, ConsumeBars.fraction(500, 1000), 1e-5f);
        assertEquals(1f, ConsumeBars.fraction(1500, 1000), 1e-5f);
        assertEquals(1f, ConsumeBars.fraction(1, 0), 1e-5f);
        assertEquals(0f, ConsumeBars.fraction(0, 0), 1e-5f);

        assertTrue(ConsumeBars.barColor(Items.coal.color).value() >= 0.44f);
        assertTrue(ConsumeBars.barColor(Items.plastanium.color).value() >= 0.44f);
        assertEquals(1f, ConsumeBars.payloadColor(UnitTypes.dagger).a, 1e-5f);
    }

    @Test
    void testLiquidBarVolumeAndFluxFormatting(){
        assertEquals("0", ConsumeBars.formatLiquidVolume(0f));
        assertEquals("0", ConsumeBars.formatLiquidVolume(-2f));
        assertEquals("8.5", ConsumeBars.formatLiquidVolume(8.5f));
        assertEquals("10", ConsumeBars.formatLiquidVolume(10f));
        assertEquals("420", ConsumeBars.formatLiquidVolume(420f));
        assertEquals("1.8k", ConsumeBars.formatLiquidVolume(1800f));

        assertEquals("", ConsumeBars.formatLiquidFlux(-1f));
        assertEquals("0/s", ConsumeBars.formatLiquidFlux(0f));
        assertEquals("24.5/s", ConsumeBars.formatLiquidFlux(24.5f));
        assertEquals("120/s", ConsumeBars.formatLiquidFlux(120f));
        assertEquals("1.2k/s", ConsumeBars.formatLiquidFlux(1200f));

        assertEquals("Cryofluid 420/1.8k [gray]|[] 24.5/s",
            ConsumeBars.formatLiquidBarText("Cryofluid", 420f, 1800f, 24.5f));
        assertEquals("Water 8.5/10",
            ConsumeBars.formatLiquidBarText("Water", 8.5f, 10f, -1f));
        assertEquals("Liquid 0/10 [gray]|[] 0/s",
            ConsumeBars.formatLiquidBarText("Liquid", 0f, 10f, 0f));
    }

    @Test
    void testPowerBalanceNetLoadFormatting(){
        assertEquals("0%", ConsumeBars.formatPowerNetLoadPercent(0f, 0f));
        assertEquals("--", ConsumeBars.formatPowerNetLoadPercent(10f, 0f));
        assertEquals("0%", ConsumeBars.formatPowerNetLoadPercent(0f, 10f));
        assertEquals("50%", ConsumeBars.formatPowerNetLoadPercent(5f, 10f));
        assertEquals("100%", ConsumeBars.formatPowerNetLoadPercent(10f, 10f));
        assertEquals("150%", ConsumeBars.formatPowerNetLoadPercent(15f, 10f));
        assertEquals(">999%", ConsumeBars.formatPowerNetLoadPercent(200f, 1f));
        assertEquals("0%", ConsumeBars.formatPowerNetLoadPercent(-5f, 10f));

        assertEquals("Power: +500/s [gray]|[] 150%",
            ConsumeBars.formatPowerBalanceText("Power: +500/s", 15f, 10f));
        assertEquals("Power: -500/s [gray]|[] 50%",
            ConsumeBars.formatPowerBalanceText("Power: -500/s", 5f, 10f));
    }

    @Test
    void testLiquidBarSpriteTextAndSupportedCycling(){
        assertEquals("420/1.8k [gray]|[] 24.5/s",
            ConsumeBars.formatLiquidBarText("", 420f, 1800f, 24.5f));
        assertEquals("8.5/10",
            ConsumeBars.formatLiquidBarText("", 8.5f, 10f, -1f));

        Seq<Liquid> waveLiquids = ConsumeBars.supportedLiquids(Blocks.wave);
        assertTrue(waveLiquids.contains(Liquids.water));
        assertTrue(waveLiquids.contains(Liquids.slag));
        assertTrue(waveLiquids.contains(Liquids.oil));
        assertTrue(waveLiquids.contains(Liquids.cryofluid));
        assertFalse(waveLiquids.contains(Liquids.ozone));

        Seq<Liquid> conduitLiquids = ConsumeBars.supportedLiquids(Blocks.conduit);
        assertFalse(conduitLiquids.isEmpty());
        assertTrue(conduitLiquids.contains(Liquids.water));

        assertEquals(waveLiquids.get(0), ConsumeBars.cycleLiquid(waveLiquids, 0f));
        if(waveLiquids.size > 1){
            assertEquals(waveLiquids.get(1), ConsumeBars.cycleLiquid(waveLiquids, 1.5f));
        }
        assertEquals(waveLiquids.get(0), ConsumeBars.cycleLiquid(waveLiquids, waveLiquids.size));
        assertNull(ConsumeBars.cycleLiquid(new Seq<>(), 0f));
    }

    @Test
    void testLiquidConsumptionIconsHiddenForTurretsAndCrafters(){
        boolean prev = ForkQoL.liquidBarDetails;
        ForkQoL.liquidBarDetails = true;
        try{
            mindustry.world.Block[] liquidBlocks = {
                Blocks.wave, Blocks.tsunami, Blocks.sublimate, Blocks.tetrativeReconstructor
            };
            for(var block : liquidBlocks){
                boolean sawLiquid = false;
                for(var cons : block.consumers){
                    if(cons instanceof mindustry.world.consumers.ConsumeLiquidBase ||
                        cons instanceof mindustry.world.consumers.ConsumeLiquids ||
                        cons instanceof mindustry.world.consumers.ConsumeLiquidsDynamic){
                        sawLiquid = true;
                        assertTrue(ConsumeBars.shouldHideLiquidConsumptionIcon(block, cons),
                            "Expected liquid icon hidden for " + block.name);
                    }else{
                        assertFalse(ConsumeBars.shouldHideLiquidConsumptionIcon(block, cons),
                            "Expected non-liquid icon kept for " + block.name);
                    }
                }
                assertTrue(sawLiquid, "Expected at least one liquid consumer on " + block.name);
            }

            ForkQoL.liquidBarDetails = false;
            for(var cons : Blocks.wave.consumers){
                assertFalse(ConsumeBars.shouldHideLiquidConsumptionIcon(Blocks.wave, cons));
            }
        }finally{
            ForkQoL.liquidBarDetails = prev;
        }
    }

    @Test
    void testCoreItemThreeSignificantDigits(){
        String k = UI.thousands != null ? UI.thousands : "k";
        String m = UI.millions != null ? UI.millions : "m";
        String b = UI.billions != null ? UI.billions : "b";

        assertEquals("0", CoreItemsDisplay.formatCoreAmount(0));
        assertEquals("42", CoreItemsDisplay.formatCoreAmount(42));
        assertEquals("999", CoreItemsDisplay.formatCoreAmount(999));
        assertEquals("-7", CoreItemsDisplay.formatCoreAmount(-7));

        assertEquals("1.00[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(1_000));
        assertEquals("1.23[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(1_234));
        assertEquals("9.99[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(9_994));
        assertEquals("10.0[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(9_995));
        assertEquals("13.0[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(13_000));
        assertEquals("21.6[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(21_640));
        assertEquals("99.9[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(99_949));
        assertEquals("100[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(99_950));
        assertEquals("123[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(123_400));
        assertEquals("999[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(999_499));

        assertEquals("1.00[gray]" + m + "[]", CoreItemsDisplay.formatCoreAmount(999_500));
        assertEquals("1.23[gray]" + m + "[]", CoreItemsDisplay.formatCoreAmount(1_234_567));
        assertEquals("12.3[gray]" + m + "[]", CoreItemsDisplay.formatCoreAmount(12_345_678));
        assertEquals("123[gray]" + m + "[]", CoreItemsDisplay.formatCoreAmount(123_456_789));
        assertEquals("1.00[gray]" + b + "[]", CoreItemsDisplay.formatCoreAmount(999_500_000));
        assertEquals("1.23[gray]" + b + "[]", CoreItemsDisplay.formatCoreAmount(1_234_000_000L));

        assertEquals("-12.3[gray]" + k + "[]", CoreItemsDisplay.formatCoreAmount(-12_340));
    }

    @Test
    void testBalancedAudioMath(){
        boolean prev = ForkQoL.balancedAudio;
        try{
            ForkQoL.balancedAudio = true;
            assertEquals(SoundControl.VANILLA_AUDIO_FALLOFF, SoundControl.computeBalancedFalloff(200f), 1e-3f);
            assertEquals(69120f, SoundControl.computeBalancedFalloff(960f), 0.1f);
            assertEquals(768_000f, SoundControl.computeBalancedFalloff(999999f), 0.1f);
            assertEquals(SoundControl.VANILLA_AUDIO_FALLOFF, SoundControl.computeBalancedFalloff(0f), 1e-3f);

            assertEquals(0.50f, SoundControl.computeSoundBusVolume(true), 1e-5f);
            assertEquals(1.0f, SoundControl.computeSoundBusVolume(false), 1e-5f);

            assertEquals(0f, SoundControl.compressAmbientVolume(0f), 1e-5f);
            assertEquals(0.4f, SoundControl.compressAmbientVolume(0.5f), 1e-5f);
            assertEquals(2f / 3f, SoundControl.compressAmbientVolume(1.0f), 1e-5f);
            assertEquals(1.5f / 1.75f, SoundControl.compressAmbientVolume(1.5f), 1e-5f);
            assertEquals(1.0f, SoundControl.compressAmbientVolume(4.0f), 1e-5f);

            ForkQoL.balancedAudio = false;
            assertEquals(SoundControl.VANILLA_AUDIO_FALLOFF, SoundControl.computeBalancedFalloff(960f), 1e-3f);
            assertEquals(1.0f, SoundControl.computeSoundBusVolume(true), 1e-5f);
            assertEquals(1.0f, SoundControl.compressAmbientVolume(4.0f), 1e-5f);
            assertEquals(0.5f, SoundControl.compressAmbientVolume(0.5f), 1e-5f);
        }finally{
            ForkQoL.balancedAudio = prev;
        }
    }

    @Test
    void testHealthBarFormatting(){
        assertEquals("0", ConsumeBars.formatHealthValue(0f));
        assertEquals("0", ConsumeBars.formatHealthValue(-5f));
        assertEquals("1", ConsumeBars.formatHealthValue(0.2f));
        assertEquals("5830", ConsumeBars.formatHealthValue(5830f));
        assertEquals("16000", ConsumeBars.formatHealthValue(16000f));
        assertEquals("250k", ConsumeBars.formatHealthValue(250_000f));
        assertEquals("1.5m", ConsumeBars.formatHealthValue(1_500_000f));
        assertEquals("Health: 420/5830", ConsumeBars.formatHealthBarText("Health", 420f, 5830f));
        assertEquals("5830/5830", ConsumeBars.formatHealthBarText("", 5830f, 5830f));

        boolean prevHpNums = ForkQoL.buildingHealthBarNumbers;
        try{
            mindustry.gen.Unit flare = UnitTypes.flare.create(Team.sharded);
            Bar bar = ConsumeBars.createHealthBar(flare);
            int maxHp = Math.round(flare.maxHealth);

            ForkQoL.buildingHealthBarNumbers = true;
            bar.act(0f);
            assertEquals("Health: " + maxHp + "/" + maxHp, arc.util.Reflect.<CharSequence>get(bar, "name").toString());

            flare.health = 34.2f;
            bar.act(0f);
            assertEquals("Health: 35/" + maxHp, arc.util.Reflect.<CharSequence>get(bar, "name").toString());

            ForkQoL.buildingHealthBarNumbers = false;
            bar.act(0f);
            assertEquals("Health", arc.util.Reflect.<CharSequence>get(bar, "name").toString());
        }finally{
            ForkQoL.buildingHealthBarNumbers = prevHpNums;
        }
    }

    @Test
    void testUnitCarriedItemFormatting(){
        assertEquals(arc.graphics.Color.white, ConsumeBars.unitItemCountColor(30, 70));
        assertEquals(Pal.accent, ConsumeBars.unitItemCountColor(70, 70));
        assertEquals(Pal.accent, ConsumeBars.unitItemCountColor(80, 70));
        assertEquals(arc.graphics.Color.white, ConsumeBars.unitItemCountColor(10, 0));

        assertEquals("30/70", ConsumeBars.formatUnitItemBarText(Items.copper, 30, 70));
        assertEquals("1.2k/1.5k", ConsumeBars.formatUnitItemBarText(Items.surgeAlloy, 1200, 1500));

        String expectedEmpty = Core.bundle != null ? Core.bundle.format("bar.items", "0/70") : "Items: 0/70";
        assertEquals(expectedEmpty, ConsumeBars.formatUnitItemBarText(null, 0, 70));
        assertEquals(expectedEmpty, ConsumeBars.formatUnitItemBarText(Items.copper, 0, 70));
    }

    @Test
    void testUnlimitedSchematicSelectionAndSerialization(){
        // 1. Placement.normalizeArea with maxLength = 0 does not clamp past 64
        var norm = mindustry.input.Placement.normalizeArea(0, 0, 150, 120, 0, false, 0);
        assertEquals(0, norm.x);
        assertEquals(0, norm.y);
        assertEquals(150, norm.x2);
        assertEquals(120, norm.y2);

        // 2. Create a 160x160 world with two blocks 141x126 apart (> 128x128)
        mindustry.world.Tiles tiles = Vars.world.resize(160, 160);
        Vars.world.beginMapLoad();
        tiles.fill();
        for(int x = 0; x < 160; x++){
            for(int y = 0; y < 160; y++){
                tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
            }
        }
        Vars.world.endMapLoad();

        mindustry.world.Tile t1 = Vars.world.tile(5, 5);
        mindustry.world.Tile t2 = Vars.world.tile(145, 130);
        t1.setBlock(Blocks.copperWall, Team.sharded);
        t2.setBlock(Blocks.copperWall, Team.sharded);
        t1.build.wasVisible = true;
        t2.build.wasVisible = true;

        Schematics schems = Vars.schematics != null ? Vars.schematics : new Schematics();

        Schematic large = schems.create(0, 0, 159, 159);
        assertEquals(141, large.width);
        assertEquals(126, large.height);
        assertEquals(2, large.tiles.size);

        // Clamping out-of-bounds selection coordinates to world bounds
        Schematic clamped = schems.create(-5000, -5000, 5000, 5000);
        assertEquals(141, clamped.width);
        assertEquals(126, clamped.height);
        assertEquals(2, clamped.tiles.size);

        // Completely out-of-bounds selection returns empty 1x1 schematic
        Schematic oob = schems.create(-100, -100, -50, -50);
        assertTrue(oob.tiles.isEmpty());

        // 3. Base64 round-trip succeeds without 128x128 size rejection
        String b64 = schems.writeBase64(large);
        Schematic reloaded = Schematics.readBase64(b64);
        assertEquals(141, reloaded.width);
        assertEquals(126, reloaded.height);
        assertEquals(2, reloaded.tiles.size);

        // 4. Preview resolution scales down cleanly above maxSchematicSize while keeping <= 64 at full 32px/tile
        assertEquals(32f, Schematics.previewResolution(64, 64), 1e-5f);
        float largeRes = Schematics.previewResolution(200, 200);
        assertTrue(largeRes > 0f && largeRes < 32f);
        assertTrue((200 + 2) * largeRes <= (Vars.maxSchematicSize + 2) * 32f + 0.01f);

        // 5. Corrupt/oversized schematics are rejected cleanly before OOM allocation
        assertThrows(java.io.IOException.class, () -> Schematics.read(new java.io.ByteArrayInputStream(
            craftRawSchematicHeader(2049, 10, false, 0))));
        assertThrows(java.io.IOException.class, () -> Schematics.read(new java.io.ByteArrayInputStream(
            craftRawSchematicHeader(10, 10, true, 101))));
    }

    private static byte[] craftRawSchematicHeader(int width, int height, boolean writeTotal, int total){
        try{
            java.io.ByteArrayOutputStream raw = new java.io.ByteArrayOutputStream();
            raw.write(new byte[]{'m', 's', 'c', 'h', 1});
            try(java.io.DataOutputStream dos = new java.io.DataOutputStream(new java.util.zip.DeflaterOutputStream(raw))){
                dos.writeShort(width);
                dos.writeShort(height);
                if(writeTotal){
                    dos.writeByte(0); // tags
                    dos.writeByte(0); // blocks dictionary
                    dos.writeInt(total);
                }
            }
            return raw.toByteArray();
        }catch(java.io.IOException e){
            throw new RuntimeException(e);
        }
    }

    @Test
    void testBackgroundMuteAndTaskbarFlashRules(){
        boolean prevBalanced = ForkQoL.balancedAudio;
        boolean prevMuteBg = ForkQoL.muteOnBackground;
        boolean prevFlash = ForkQoL.flashTaskbarOnEnd;
        Platform prevPlatform = Vars.platform;
        try{
            ForkQoL.balancedAudio = true;
            assertEquals(0f, SoundControl.computeSoundBusVolume(true, true), 1e-5f);
            assertEquals(0f, SoundControl.computeSoundBusVolume(false, true), 1e-5f);
            assertEquals(SoundControl.BALANCED_CENTER_TRIM, SoundControl.computeSoundBusVolume(true, false), 1e-5f);
            assertEquals(1.0f, SoundControl.computeSoundBusVolume(false, false), 1e-5f);

            ForkQoL.balancedAudio = false;
            assertEquals(0f, SoundControl.computeSoundBusVolume(true, true), 1e-5f);
            assertEquals(1.0f, SoundControl.computeSoundBusVolume(true, false), 1e-5f);

            assertEquals(0f, SoundControl.computeMusicBusVolume(true), 1e-5f);
            assertEquals(1.0f, SoundControl.computeMusicBusVolume(false), 1e-5f);

            final boolean[] bg = {false};
            Vars.platform = new Platform(){
                @Override
                public boolean isWindowInBackground(){
                    return bg[0];
                }
            };

            ForkQoL.muteOnBackground = true;
            bg[0] = false;
            assertFalse(SoundControl.shouldMuteInBackground());
            bg[0] = true;
            assertTrue(SoundControl.shouldMuteInBackground());

            ForkQoL.muteOnBackground = false;
            assertFalse(SoundControl.shouldMuteInBackground());

            assertTrue(Control.shouldFlashTaskbarOnGameEnd(true, true));
            assertFalse(Control.shouldFlashTaskbarOnGameEnd(false, true));
            assertFalse(Control.shouldFlashTaskbarOnGameEnd(true, false));
            assertFalse(Control.shouldFlashTaskbarOnGameEnd(false, false));
        }finally{
            Vars.platform = prevPlatform;
            ForkQoL.balancedAudio = prevBalanced;
            ForkQoL.muteOnBackground = prevMuteBg;
            ForkQoL.flashTaskbarOnEnd = prevFlash;
        }
    }

    @Test
    void testUnloaderAndDuctUnloaderItemFlowTracking(){
        arc.util.Time.setDeltaProvider(() -> 1f);
        mindustry.world.blocks.storage.Unloader.UnloaderBuild unloaderBuild = null;
        mindustry.world.blocks.distribution.DirectionalUnloader.DirectionalUnloaderBuild ductBuild = null;
        try{
            mindustry.world.Tiles tiles = Vars.world.resize(16, 16);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 16; x++){
                for(int y = 0; y < 16; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            // 1. Unloader: container at (4, 4) [2x2: 4..5, 4..5], unloader at (6, 4), itemVoid at (7, 4)
            Vars.world.tile(4, 4).setBlock(Blocks.container, Team.sharded);
            Vars.world.tile(6, 4).setBlock(Blocks.unloader, Team.sharded);
            Vars.world.tile(7, 4).setBlock(Blocks.itemVoid, Team.sharded);

            var container1 = Vars.world.tile(4, 4).build;
            unloaderBuild = (mindustry.world.blocks.storage.Unloader.UnloaderBuild)Vars.world.tile(6, 4).build;

            assertEquals(Category.distribution, Blocks.unloader.category);
            assertTrue(Blocks.unloader.displayFlow);
            assertNotNull(unloaderBuild.flowItems());

            unloaderBuild.sortItem = Items.titanium;
            for(int t = 0; t < 180; t++){
                if(container1.items.get(Items.titanium) < 10){
                    container1.items.add(Items.titanium, 10);
                }
                arc.util.Time.update();
                unloaderBuild.flowItems().updateFlow();
                unloaderBuild.update();
            }

            assertTrue(unloaderBuild.flowItems().hasFlowItem(Items.titanium));
            float unloaderRate = unloaderBuild.flowItems().getFlowRate(Items.titanium);
            assertTrue(unloaderRate >= 9.5f && unloaderRate <= 12.5f, "Expected unloader rate ~11/s, got " + unloaderRate);
            assertEquals(0, unloaderBuild.items.total());
            unloaderBuild.flowItems().stopFlow();

            // 2. Duct Unloader: container at (10, 4) [2x2: 10..11, 4..5], ductUnloader at (12, 4) rot=0, itemVoid at (13, 4)
            Vars.world.tile(10, 4).setBlock(Blocks.container, Team.sharded);
            Vars.world.tile(12, 4).setBlock(Blocks.ductUnloader, Team.sharded, 0);
            Vars.world.tile(13, 4).setBlock(Blocks.itemVoid, Team.sharded);

            var container2 = Vars.world.tile(10, 4).build;
            ductBuild = (mindustry.world.blocks.distribution.DirectionalUnloader.DirectionalUnloaderBuild)Vars.world.tile(12, 4).build;

            assertEquals(Category.distribution, Blocks.ductUnloader.category);
            assertTrue(Blocks.ductUnloader.displayFlow);
            assertNotNull(ductBuild.flowItems());

            // Filtered mode
            ductBuild.unloadItem = Items.silicon;
            for(int t = 0; t < 180; t++){
                if(container2.items.get(Items.silicon) < 10){
                    container2.items.add(Items.silicon, 10);
                }
                arc.util.Time.update();
                ductBuild.flowItems().updateFlow();
                ductBuild.update();
            }

            assertTrue(ductBuild.flowItems().hasFlowItem(Items.silicon));
            float filteredRate = ductBuild.flowItems().getFlowRate(Items.silicon);
            assertTrue(filteredRate >= 13.5f && filteredRate <= 16.5f, "Expected duct unloader rate ~15/s, got " + filteredRate);
            assertEquals(0, ductBuild.items.total());

            // Unfiltered mode
            ductBuild.flowItems().stopFlow();
            container2.items.clear();
            ductBuild.unloadItem = null;
            for(int t = 0; t < 180; t++){
                if(container2.items.get(Items.copper) < 10){
                    container2.items.add(Items.copper, 10);
                }
                if(container2.items.get(Items.lead) < 10){
                    container2.items.add(Items.lead, 10);
                }
                arc.util.Time.update();
                ductBuild.flowItems().updateFlow();
                ductBuild.update();
            }

            assertTrue(ductBuild.flowItems().hasFlowItem(Items.copper));
            assertTrue(ductBuild.flowItems().hasFlowItem(Items.lead));
            float combinedRate = ductBuild.flowItems().getFlowRate(Items.copper) + ductBuild.flowItems().getFlowRate(Items.lead);
            assertTrue(combinedRate >= 13.5f && combinedRate <= 16.5f, "Expected combined unfiltered duct unloader rate ~15/s, got " + combinedRate);
        }finally{
            if(unloaderBuild != null && unloaderBuild.flowItems() != null) unloaderBuild.flowItems().stopFlow();
            if(ductBuild != null && ductBuild.flowItems() != null) ductBuild.flowItems().stopFlow();
            arc.util.Time.setDeltaProvider(() -> arc.Core.graphics.getDeltaTime() * 60f);
        }
    }

    @Test
    void testCumulativeItemFluxBarAndPercentageOrdering(){
        arc.util.Time.setDeltaProvider(() -> 1f);
        mindustry.world.modules.ItemModule mod = new mindustry.world.modules.ItemModule();
        try{
            // 1. 0.5s warmup (30 ticks): < 30 ticks returns -1, >= 30 ticks computes cumulative rate
            mod.updateFlow();
            mod.handleFlow(Items.thorium, 4);
            mod.handleFlow(Items.copper, 6);
            for(int t = 0; t < 28; t++){
                arc.util.Time.update();
                mod.updateFlow();
            }
            assertTrue(mod.getTotalFlowRate() < 0f, "Expected warmup < 30 ticks");
            assertTrue(mod.getFlowRate(Items.copper) < 0f);

            // Advance past 61 ticks (~1.0s, triggering the 15-tick visual refresh)
            for(int t = 0; t < 33; t++){
                arc.util.Time.update();
                mod.updateFlow();
            }
            assertEquals(10.0f, mod.getTotalFlowRate(), 0.25f);
            assertEquals(6.0f, mod.getFlowRate(Items.copper), 0.25f);
            assertEquals(4.0f, mod.getFlowRate(Items.thorium), 0.25f);

            // 2. First-observed order preserved even when later items have lower item.id or higher count
            assertEquals(2, mod.flowOrder().size);
            assertSame(Items.thorium, mod.flowOrder().get(0));
            assertSame(Items.copper, mod.flowOrder().get(1));
            mod.handleFlow(Items.copper, 20);
            assertSame(Items.thorium, mod.flowOrder().get(0));
            assertSame(Items.copper, mod.flowOrder().get(1));

            // Unhover resets everything cleanly
            mod.stopFlow();
            assertTrue(mod.getTotalFlowRate() < 0f);
            assertEquals(0, mod.flowOrder().size);

            // Initial tie-break via bulk add(ItemModule) uses ascending item.id, then new arrivals append to tail
            mod.updateFlow();
            mindustry.world.modules.ItemModule bulk = new mindustry.world.modules.ItemModule();
            bulk.add(Items.titanium, 3);
            bulk.add(Items.copper, 2);
            mod.add(bulk);
            assertEquals(2, mod.flowOrder().size);
            assertTrue(mod.flowOrder().get(0).id < mod.flowOrder().get(1).id);
            assertSame(Items.copper, mod.flowOrder().get(0));
            assertSame(Items.titanium, mod.flowOrder().get(1));
            mod.handleFlow(Items.lead, 1);
            assertSame(Items.lead, mod.flowOrder().get(2));
            mod.stopFlow();

            // 3. Max flux rate + Overdrive timeScale scaling
            mindustry.world.Tiles tiles = Vars.world.resize(16, 16);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 16; x++){
                for(int y = 0; y < 16; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            Vars.world.tile(2, 2).setBlock(Blocks.titaniumConveyor, Team.sharded);
            var conv = Vars.world.tile(2, 2).build;
            assertEquals(10f, ConsumeBars.maxItemFluxRate(conv), 0.1f);
            conv.applyBoost(2.5f, 100f);
            assertEquals(25f, ConsumeBars.maxItemFluxRate(conv), 0.25f);

            Vars.world.tile(3, 2).setBlock(Blocks.unloader, Team.sharded);
            assertEquals(11f, ConsumeBars.maxItemFluxRate(Vars.world.tile(3, 2).build), 0.1f);

            Vars.world.tile(4, 2).setBlock(Blocks.ductUnloader, Team.sharded);
            assertEquals(15f, ConsumeBars.maxItemFluxRate(Vars.world.tile(4, 2).build), 0.1f);

            Vars.world.tile(5, 2).setBlock(Blocks.plastaniumConveyor, Team.sharded);
            assertEquals(40f, ConsumeBars.maxItemFluxRate(Vars.world.tile(5, 2).build), 0.5f);

            Vars.world.tile(6, 2).setBlock(Blocks.duct, Team.sharded);
            assertEquals(15f, ConsumeBars.maxItemFluxRate(Vars.world.tile(6, 2).build), 0.1f);

            Vars.world.tile(7, 2).setBlock(Blocks.router, Team.sharded);
            assertEquals(0f, ConsumeBars.maxItemFluxRate(Vars.world.tile(7, 2).build), 1e-5f);

            Vars.world.tile(8, 2).setBlock(Blocks.itemVoid, Team.sharded);
            assertEquals(0f, ConsumeBars.maxItemFluxRate(Vars.world.tile(8, 2).build), 1e-5f);

            // 4. Text & percentage formatting helpers
            assertEquals("...", ConsumeBars.formatTotalFluxBarText(-1f, 11f, " /sec"));
            assertEquals("8.5/11.0 /sec", ConsumeBars.formatTotalFluxBarText(8.5f, 11f, " /sec"));
            assertEquals("8.5 /sec", ConsumeBars.formatTotalFluxBarText(8.5f, 0f, " /sec"));
            assertEquals("...", ConsumeBars.formatItemFluxPercent(-1f, -1f));
            assertEquals("70.8%", ConsumeBars.formatItemFluxPercent(8.5f, 12.0f));
            assertEquals("100.0%", ConsumeBars.formatItemFluxPercent(11.0f, 11.0f));
            assertEquals("0.0%", ConsumeBars.formatItemFluxPercent(0f, 0f));
        }finally{
            mod.stopFlow();
            arc.util.Time.setDeltaProvider(() -> arc.Core.graphics.getDeltaTime() * 60f);
        }
    }

    @Test
    void testEnemyHoverInfoDisplayAndTeamColors(){
        boolean prevEnemyHover = ForkQoL.enemyHoverInfo;
        boolean prevFog = Vars.state.rules.fog;
        try{
            Core.settings.remove("qol.enemyhoverinfo");
            ForkQoL.syncFromSettings();
            assertTrue(ForkQoL.enemyHoverInfo);

            mindustry.world.Tiles tiles = Vars.world.resize(16, 16);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 16; x++){
                for(int y = 0; y < 16; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            Vars.state.rules.fog = false;
            Vars.world.tile(2, 2).setBlock(Blocks.duo, Team.sharded);
            Vars.world.tile(6, 6).setBlock(Blocks.duo, Team.crux);
            Vars.world.tile(10, 6).setBlock(Blocks.duo, Team.derelict);

            var allyBuild = Vars.world.tile(2, 2).build;
            var enemyBuild = Vars.world.tile(6, 6).build;
            var derelictBuild = Vars.world.tile(10, 6).build;

            // 1. Building inspection & select range visibility (ally, enemy, derelict, fog-of-war)
            ForkQoL.enemyHoverInfo = true;
            assertTrue(ForkQoL.canInspectBuilding(allyBuild, Team.sharded));
            assertTrue(ForkQoL.canInspectBuilding(enemyBuild, Team.sharded));
            assertTrue(ForkQoL.canInspectBuilding(derelictBuild, Team.sharded));

            assertFalse(ForkQoL.shouldDrawEnemySelect(allyBuild, Team.sharded, false));
            assertTrue(ForkQoL.shouldDrawEnemySelect(enemyBuild, Team.sharded, false));
            assertTrue(ForkQoL.shouldDrawEnemySelect(derelictBuild, Team.sharded, false));
            assertFalse(ForkQoL.shouldDrawEnemySelect(enemyBuild, Team.sharded, true));

            ForkQoL.enemyHoverInfo = false;
            assertTrue(ForkQoL.canInspectBuilding(allyBuild, Team.sharded));
            assertFalse(ForkQoL.canInspectBuilding(enemyBuild, Team.sharded));
            assertFalse(ForkQoL.canInspectBuilding(derelictBuild, Team.sharded));
            assertFalse(ForkQoL.shouldDrawEnemySelect(enemyBuild, Team.sharded, false));

            ForkQoL.enemyHoverInfo = true;
            Vars.state.rules.fog = true;
            Vars.fogControl.resetFog();
            assertTrue(ForkQoL.canInspectBuilding(allyBuild, Team.sharded));
            assertFalse(ForkQoL.canInspectBuilding(enemyBuild, Team.sharded));
            assertFalse(ForkQoL.canInspectBuilding(derelictBuild, Team.sharded));
            assertFalse(ForkQoL.shouldDrawEnemySelect(enemyBuild, Team.sharded, false));

            // 2. Unit inspection & weapon range visibility
            Vars.state.rules.fog = false;
            var allyUnit = UnitTypes.dagger.create(Team.sharded);
            allyUnit.set(2f * Vars.tilesize, 2f * Vars.tilesize);
            var enemyUnit = UnitTypes.dagger.create(Team.crux);
            enemyUnit.set(6f * Vars.tilesize, 6f * Vars.tilesize);

            ForkQoL.enemyHoverInfo = true;
            assertTrue(ForkQoL.canInspectUnit(allyUnit, Team.sharded));
            assertTrue(ForkQoL.canInspectUnit(enemyUnit, Team.sharded));
            assertFalse(ForkQoL.shouldDrawEnemyUnitRange(allyUnit, Team.sharded));
            assertTrue(ForkQoL.shouldDrawEnemyUnitRange(enemyUnit, Team.sharded));

            ForkQoL.enemyHoverInfo = false;
            assertTrue(ForkQoL.canInspectUnit(allyUnit, Team.sharded));
            assertFalse(ForkQoL.canInspectUnit(enemyUnit, Team.sharded));
            assertFalse(ForkQoL.shouldDrawEnemyUnitRange(enemyUnit, Team.sharded));

            ForkQoL.enemyHoverInfo = true;
            Vars.state.rules.fog = true;
            Vars.fogControl.resetFog();
            assertFalse(ForkQoL.canInspectUnit(enemyUnit, Team.sharded));
            assertFalse(ForkQoL.shouldDrawEnemyUnitRange(enemyUnit, Team.sharded));

            // 3. Team name color helper (both player & enemy teams when enabled, white when disabled)
            ForkQoL.enemyHoverInfo = true;
            assertEquals(Team.sharded.color, ForkQoL.hoverNameColor(Team.sharded));
            assertEquals(Team.crux.color, ForkQoL.hoverNameColor(Team.crux));
            assertEquals(Team.derelict.color, ForkQoL.hoverNameColor(Team.derelict));

            ForkQoL.enemyHoverInfo = false;
            assertEquals(arc.graphics.Color.white, ForkQoL.hoverNameColor(Team.sharded));
            assertEquals(arc.graphics.Color.white, ForkQoL.hoverNameColor(Team.crux));
        }finally{
            Vars.state.rules.fog = prevFog;
            ForkQoL.enemyHoverInfo = prevEnemyHover;
        }
    }

    @Test
    void testPlacementFlowTrackingResetsWhenHoverLeavesUnloader(){
        var prevState = Vars.state.getState();
        float prevDelta = arc.util.Time.delta;
        float prevTime = arc.util.Time.time;
        var fragment = new mindustry.ui.fragments.PlacementFragment();
        try{
            Vars.state.set(GameState.State.playing);

            mindustry.world.Tiles tiles = Vars.world.resize(16, 16);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 16; x++){
                for(int y = 0; y < 16; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            Vars.world.tile(3, 3).setBlock(Blocks.unloader, Team.sharded);
            Vars.world.tile(6, 3).setBlock(Blocks.ductUnloader, Team.sharded);
            Vars.world.tile(9, 3).setBlock(Blocks.sorter, Team.sharded);

            var unloaderA = Vars.world.tile(3, 3).build;
            var unloaderB = Vars.world.tile(6, 3).build;
            var sorter = Vars.world.tile(9, 3).build;
            var emptyTile = Vars.world.tile(1, 1);
            var unit = UnitTypes.dagger.create(Team.sharded);
            unit.set(12f * Vars.tilesize, 12f * Vars.tilesize);

            // 1. resolveFlowBuild checks: unloader/sorter allowed, empty/tile/unit/UI/menu/build-mode/paused/invalid blocked
            assertSame(unloaderA, mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, null, null, unloaderA));
            assertSame(unloaderB, mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, null, null, unloaderB));
            assertSame(sorter, mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, null, null, sorter));

            assertNull(mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, null, null, null));
            assertNull(mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, null, null, emptyTile));
            assertNull(mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, null, null, unit));
            assertNull(mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, Blocks.duo, null, unloaderA));
            assertNull(mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, null, Blocks.duo, unloaderA));
            assertNull(mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, false, null, null, unloaderA));
            assertNull(mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(false, true, null, null, unloaderA));

            // 2. Hover unloader A and accumulate flow beyond warmup
            arc.util.Time.delta = 1f;
            var flowA = unloaderA.flowItems();
            assertNotNull(flowA);

            for(int t = 0; t < 40; t++){
                arc.util.Time.time += 1f;
                fragment.updateFlowTracking(unloaderA);
                flowA.handleFlow(Items.copper, 1);
            }
            assertTrue(flowA.getTotalFlowRate() > 0f);
            assertTrue(flowA.getFlowRate(Items.copper) > 0f);
            assertTrue(flowA.flowOrder().contains(Items.copper));

            // 3. Move mouse away to empty ground -> must stop & reset immediately
            fragment.updateFlowTracking(null);
            assertTrue(flowA.getTotalFlowRate() < 0f);
            assertTrue(flowA.getFlowRate(Items.copper) < 0f);
            assertTrue(flowA.flowOrder().isEmpty());

            // Recording items while unhovered must not accumulate
            flowA.handleFlow(Items.copper, 5);
            assertTrue(flowA.getTotalFlowRate() < 0f);
            assertTrue(flowA.flowOrder().isEmpty());

            // 4. Re-hover the same unloader A with only lead -> prior copper cumulative state must be gone
            for(int t = 0; t < 40; t++){
                arc.util.Time.time += 1f;
                fragment.updateFlowTracking(unloaderA);
                flowA.handleFlow(Items.lead, 1);
            }
            assertFalse(flowA.flowOrder().contains(Items.copper));
            assertEquals(0f, flowA.getFlowRate(Items.copper), 1e-4f);
            assertTrue(flowA.getFlowRate(Items.lead) > 0f);
            assertTrue(flowA.flowOrder().contains(Items.lead));

            // 5. Move mouse from unloader A onto a unit -> resolveFlowBuild returns null -> flow stops immediately
            var unitTarget = mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, null, null, unit);
            assertNull(unitTarget);
            fragment.updateFlowTracking(unitTarget);
            assertTrue(flowA.getTotalFlowRate() < 0f);
            assertTrue(flowA.flowOrder().isEmpty());

            // 6. Hover unloader B, then destroy it -> resolveFlowBuild returns null
            for(int t = 0; t < 40; t++){
                arc.util.Time.time += 1f;
                fragment.updateFlowTracking(unloaderB);
                unloaderB.flowItems().handleFlow(Items.titanium, 1);
            }
            assertTrue(unloaderB.flowItems().getTotalFlowRate() > 0f);
            Vars.world.tile(6, 3).setAir();
            assertNull(mindustry.ui.fragments.PlacementFragment.resolveFlowBuild(true, true, null, null, unloaderB));
            fragment.updateFlowTracking(null);
            assertTrue(unloaderB.flowItems().getTotalFlowRate() < 0f);
        }finally{
            fragment.updateFlowTracking(null);
            arc.util.Time.delta = prevDelta;
            arc.util.Time.time = prevTime;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testLogicAutocompleteCollectionAndRanking(){
        // 1. Trigger rules
        assertFalse(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("", false));
        assertTrue(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("", true));
        assertFalse(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("\"hi\"", false));
        assertFalse(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("\"hi\"", true));
        assertFalse(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("0", false));
        assertFalse(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("-3.5", false));
        assertFalse(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("%ff00ff", false));
        assertTrue(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("@", false));
        assertTrue(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("@ammo", false));
        assertTrue(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("res", false));
        assertTrue(mindustry.logic.LogicAutocomplete.shouldAutoTrigger("block1", false));

        // 2. Built-in variable collection (non-privileged vs privileged)
        var nonPrivBuiltins = mindustry.logic.LogicAutocomplete.collectBuiltins(Vars.logicVars, false);
        var privBuiltins = mindustry.logic.LogicAutocomplete.collectBuiltins(Vars.logicVars, true);

        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("@this")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("@counter")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("@unit")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("@links")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("@ammoCapacity")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("@totalItems")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("@copper")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("@duo")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("true")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("false")));
        assertTrue(nonPrivBuiltins.contains(e -> e.text.equals("null")));

        assertFalse(nonPrivBuiltins.contains(e -> e.text.equals("the end")));
        assertFalse(nonPrivBuiltins.contains(e -> e.text.startsWith("section")));
        assertFalse(nonPrivBuiltins.contains(e -> e.text.equals("@clientName")));
        assertTrue(privBuiltins.contains(e -> e.text.equals("@clientName")));

        // 3. Program variable + linked building collection
        mindustry.world.Tiles tiles = Vars.world.resize(16, 16);
        Vars.world.beginMapLoad();
        tiles.fill();
        for(int x = 0; x < 16; x++){
            for(int y = 0; y < 16; y++){
                tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
            }
        }
        Vars.world.endMapLoad();

        Vars.world.tile(4, 4).setBlock(Blocks.microProcessor, Team.sharded);
        Vars.world.tile(6, 4).setBlock(Blocks.vault, Team.sharded);
        var proc = (mindustry.world.blocks.logic.LogicBlock.LogicBuild)Vars.world.tile(4, 4).build;
        var vault = Vars.world.tile(6, 4).build;
        proc.links.add(new mindustry.world.blocks.logic.LogicBlock.LogicLink(vault.tileX(), vault.tileY(), "vault1", true));

        var setSt = new mindustry.logic.LStatements.SetStatement();
        setSt.to = "myCounter";
        setSt.from = "0";
        var sensorSt = new mindustry.logic.LStatements.SensorStatement();
        sensorSt.to = "result";
        sensorSt.type = "@ammoCapacity";
        sensorSt.from = "vault1";

        Seq<mindustry.logic.LStatement> stmts = Seq.with(setSt, sensorSt);
        var programEntries = mindustry.logic.LogicAutocomplete.collectProgramEntries(stmts, proc.executor, false);

        assertTrue(programEntries.contains(e -> e.text.equals("vault1") && e.kind == mindustry.logic.LogicAutocomplete.Kind.link));
        assertTrue(programEntries.contains(e -> e.text.equals("myCounter") && e.kind == mindustry.logic.LogicAutocomplete.Kind.variable));
        assertTrue(programEntries.contains(e -> e.text.equals("result") && e.kind == mindustry.logic.LogicAutocomplete.Kind.variable));
        assertFalse(programEntries.contains(e -> e.text.startsWith("___")));
        assertFalse(programEntries.contains(e -> e.text.equals("@ammoCapacity")));

        // 4. Filtering & ranking
        var vaMatches = mindustry.logic.LogicAutocomplete.filterAndRank("va", programEntries, nonPrivBuiltins, 16, false);
        assertTrue(vaMatches.size >= 1);
        assertEquals("vault1", vaMatches.first().text);
        assertTrue(vaMatches.allMatch(e -> !e.text.startsWith("@")));
        assertFalse(vaMatches.contains(e -> e.text.equals("@vault")));

        // Forced empty query still excludes '@' entries
        var emptyForcedMatches = mindustry.logic.LogicAutocomplete.filterAndRank("", programEntries, nonPrivBuiltins, 16, true);
        assertFalse(emptyForcedMatches.isEmpty());
        assertTrue(emptyForcedMatches.allMatch(e -> !e.text.startsWith("@")));

        // Self-exclusion while typing exact/partial match
        var withRes = programEntries.copy();
        withRes.add(new mindustry.logic.LogicAutocomplete.Entry("res", mindustry.logic.LogicAutocomplete.Kind.variable, "var"));
        var resMatches = mindustry.logic.LogicAutocomplete.filterAndRank("res", withRes, nonPrivBuiltins, 16, false);
        assertFalse(resMatches.isEmpty());
        assertEquals("result", resMatches.first().text);
        assertFalse(resMatches.contains(e -> e.text.equals("res")));

        // '@' prefix requires '@' entries; @ammo ranks before @ammoCapacity
        var atAmMatches = mindustry.logic.LogicAutocomplete.filterAndRank("@am", programEntries, nonPrivBuiltins, 16, false);
        assertTrue(atAmMatches.size >= 2);
        assertTrue(atAmMatches.allMatch(e -> e.text.startsWith("@")));
        assertEquals("@ammo", atAmMatches.first().text);
        assertTrue(atAmMatches.contains(e -> e.text.equals("@ammoCapacity")));

        var atAmmoMatches = mindustry.logic.LogicAutocomplete.filterAndRank("@ammo", programEntries, nonPrivBuiltins, 16, false);
        assertTrue(atAmmoMatches.allMatch(e -> e.text.startsWith("@")));
        assertTrue(atAmmoMatches.contains(e -> e.text.equals("@ammoCapacity")));

        // Typing without '@' must not show '@' entries
        var ammoMatches = mindustry.logic.LogicAutocomplete.filterAndRank("ammo", programEntries, nonPrivBuiltins, 16, false);
        assertTrue(ammoMatches.allMatch(e -> !e.text.startsWith("@")));
        assertFalse(ammoMatches.contains(e -> e.text.equals("@ammo")));
        assertFalse(ammoMatches.contains(e -> e.text.equals("@ammoCapacity")));

        // Word-boundary camelCase matching
        var capMatches = mindustry.logic.LogicAutocomplete.filterAndRank("cap", programEntries, nonPrivBuiltins, 16, false);
        assertTrue(capMatches.allMatch(e -> !e.text.startsWith("@")));

        var countMatches = mindustry.logic.LogicAutocomplete.filterAndRank("count", programEntries, nonPrivBuiltins, 16, false);
        assertTrue(countMatches.contains(e -> e.text.equals("myCounter")));
        assertTrue(countMatches.allMatch(e -> !e.text.startsWith("@")));

        var atCapMatches = mindustry.logic.LogicAutocomplete.filterAndRank("@cap", programEntries, nonPrivBuiltins, 16, false);
        assertTrue(atCapMatches.allMatch(e -> e.text.startsWith("@")));
        assertTrue(atCapMatches.contains(e -> e.text.equals("@ammoCapacity")));
        assertTrue(atCapMatches.contains(e -> e.text.equals("@itemCapacity")));

        // Exact match is excluded when not forced (auto-dismisses after completion)
        var exactMatches = mindustry.logic.LogicAutocomplete.filterAndRank("@ammoCapacity", programEntries, nonPrivBuiltins, 16, false);
        assertFalse(exactMatches.contains(e -> e.text.equals("@ammoCapacity")));
    }

    @Test
    void testInfoLockStateAndTargets(){
        assertEquals(arc.input.KeyCode.altLeft, mindustry.input.Binding.lockInfo.value.key);

        boolean prevEnemyHover = mindustry.core.ForkQoL.enemyHoverInfo;
        var prevState = Vars.state.getState();
        mindustry.ui.fragments.PlacementFragment fragment = new mindustry.ui.fragments.PlacementFragment();
        try{
            Vars.state.set(mindustry.core.GameState.State.playing);
            mindustry.world.Tiles tiles = Vars.world.resize(16, 16);
            Vars.world.beginMapLoad();
            tiles.fill();
            for(int x = 0; x < 16; x++){
                for(int y = 0; y < 16; y++){
                    tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
                }
            }
            Vars.world.endMapLoad();

            Vars.world.tile(12, 12).setBlock(Blocks.coreShard, Team.sharded);
            Vars.world.tile(2, 12).setBlock(Blocks.coreShard, Team.crux);
            Vars.world.tile(4, 4).setBlock(Blocks.duo, Team.sharded);
            var build = Vars.world.tile(4, 4).build;
            assertNotNull(build);

            var friendlyUnit = UnitTypes.dagger.spawn(Team.sharded, 80f, 80f);
            var enemyUnit = UnitTypes.dagger.spawn(Team.crux, 96f, 96f);
            mindustry.gen.Groups.updatePooling();

            // 1. Lockable target filtering
            assertTrue(mindustry.ui.fragments.PlacementFragment.isLockableTarget(build));
            assertTrue(mindustry.ui.fragments.PlacementFragment.isLockableTarget(friendlyUnit));
            assertFalse(mindustry.ui.fragments.PlacementFragment.isLockableTarget(Vars.world.tile(1, 1)));
            assertFalse(mindustry.ui.fragments.PlacementFragment.isLockableTarget(null));

            assertTrue(mindustry.ui.fragments.PlacementFragment.shouldHighlightSpectated(build));
            assertTrue(mindustry.ui.fragments.PlacementFragment.shouldHighlightSpectated(friendlyUnit));
            assertFalse(mindustry.ui.fragments.PlacementFragment.shouldHighlightSpectated(null));
            var dummyPlayer = mindustry.gen.Player.create();
            dummyPlayer.unit(friendlyUnit);
            assertTrue(friendlyUnit.isPlayer());
            assertFalse(mindustry.ui.fragments.PlacementFragment.shouldHighlightSpectated(friendlyUnit));
            dummyPlayer.clearUnit();
            assertFalse(friendlyUnit.isPlayer());

            // 2. Alive & team-visibility checks
            assertTrue(mindustry.ui.fragments.PlacementFragment.isTargetAlive(build, -1));
            assertTrue(mindustry.ui.fragments.PlacementFragment.isTargetVisibleToTeam(build, -1, Team.sharded, false));
            assertTrue(mindustry.ui.fragments.PlacementFragment.isTargetAlive(friendlyUnit, friendlyUnit.id));
            assertFalse(mindustry.ui.fragments.PlacementFragment.isTargetAlive(friendlyUnit, friendlyUnit.id + 999));

            mindustry.core.ForkQoL.enemyHoverInfo = false;
            assertFalse(mindustry.ui.fragments.PlacementFragment.isTargetVisibleToTeam(enemyUnit, enemyUnit.id, Team.sharded, false));
            mindustry.core.ForkQoL.enemyHoverInfo = true;
            assertTrue(mindustry.ui.fragments.PlacementFragment.isTargetVisibleToTeam(enemyUnit, enemyUnit.id, Team.sharded, true));

            // 3. Bar freeze/unfreeze behavior
            int[] calls = {0};
            float[] val = {0.75f};
            mindustry.ui.Bar bar = new mindustry.ui.Bar(() -> "HP", () -> arc.graphics.Color.scarlet, () -> {
                calls[0]++;
                return val[0];
            });
            int callsAfterInit = calls[0];
            bar.freeze();
            assertTrue(bar.isFrozen());
            bar.act(1f);
            try{
                bar.draw();
            }catch(NullPointerException ignored){
                // headless Core.batch is null after the fraction check
            }
            assertEquals(callsAfterInit, calls[0], "Frozen bar must not query fraction supplier in draw().");
            bar.unfreeze();
            assertFalse(bar.isFrozen());

            // 4. Lock lifecycle & permanent greyscale/lost on destruction
            fragment.lockTarget(build);
            assertEquals(build, fragment.lockedTarget());
            assertFalse(fragment.isLockedLost());

            Vars.world.tile(4, 4).setAir();
            assertFalse(mindustry.ui.fragments.PlacementFragment.isTargetAlive(build, -1));
            fragment.lockTarget(build);
            assertTrue(fragment.isLockedLost());

            fragment.lockTarget(friendlyUnit);
            assertEquals(friendlyUnit, fragment.lockedTarget());
            assertFalse(fragment.isLockedLost());

            friendlyUnit.kill();
            assertFalse(mindustry.ui.fragments.PlacementFragment.isTargetAlive(friendlyUnit, friendlyUnit.id));

            fragment.clearLock();
            assertNull(fragment.lockedTarget());
            assertFalse(fragment.isLockedLost());
            assertNull(fragment.stampSpectatedTarget());

            // 5. Stamp spectate / focus highlight tracking
            if(Vars.control != null && Vars.control.input != null){
                var prevCamera = Core.camera;
                if(Core.camera == null){
                    Core.camera = new arc.graphics.Camera();
                }
                try{
                    Vars.world.tile(6, 6).setBlock(Blocks.duo, Team.sharded);
                    var b2 = Vars.world.tile(6, 6).build;
                    fragment.lockTarget(b2);
                    fragment.focusLockedTarget();
                    assertEquals(b2, fragment.stampSpectatedTarget());

                    // Moving camera away from building clears building highlight
                    Core.camera.position.add(32f, 0f);
                    assertNull(fragment.stampSpectatedTarget());

                    // Focusing locked unit starts spectating & highlights unit
                    var u2 = UnitTypes.dagger.spawn(Team.sharded, 112f, 112f);
                    mindustry.gen.Groups.updatePooling();
                    fragment.lockTarget(u2);
                    fragment.focusLockedTarget();
                    assertEquals(u2, fragment.stampSpectatedTarget());
                    assertEquals(u2, Vars.control.input.spectating);

                    // Clearing spectating clears highlight; clearLock also clears spectating
                    Vars.control.input.spectating = null;
                    assertNull(fragment.stampSpectatedTarget());
                    fragment.focusLockedTarget();
                    assertEquals(u2, fragment.stampSpectatedTarget());
                    fragment.clearLock();
                    assertNull(fragment.stampSpectatedTarget());
                    assertNull(Vars.control.input.spectating);
                }finally{
                    Core.camera = prevCamera;
                }
            }

            // 6. Table margin sentinel restores Drawable padding after locked margin override
            var padded = new arc.scene.style.BaseDrawable(){
                @Override public float getLeftWidth(){ return 12f; }
                @Override public float getRightWidth(){ return 14f; }
                @Override public float getTopHeight(){ return 10f; }
                @Override public float getBottomHeight(){ return 16f; }
            };
            arc.scene.ui.layout.Table marginTable = new arc.scene.ui.layout.Table(padded);
            assertEquals(12f, marginTable.getMarginLeft());
            assertEquals(10f, marginTable.getMarginTop());
            marginTable.margin(3f);
            assertEquals(3f, marginTable.getMarginLeft());
            marginTable.margin(Float.NEGATIVE_INFINITY);
            assertEquals(12f, marginTable.getMarginLeft());
            assertEquals(14f, marginTable.getMarginRight());
            assertEquals(10f, marginTable.getMarginTop());
            assertEquals(16f, marginTable.getMarginBottom());
        }finally{
            fragment.clearLock();
            mindustry.core.ForkQoL.enemyHoverInfo = prevEnemyHover;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testLogicBlockDisplayVarsAndFormatting(){
        assertTrue(mindustry.world.blocks.logic.LogicBlock.collectDisplayVars(null).isEmpty());
        var emptyExec = new mindustry.logic.LExecutor();
        assertTrue(mindustry.world.blocks.logic.LogicBlock.collectDisplayVars(emptyExec).isEmpty());

        String code = """
            set count 42
            set label "hello\\nworld"
            set ratio 3.1415926
            """;
        var asm = mindustry.logic.LAssembler.assemble(code, false);
        asm.putConst("vault1", null);
        var exec = new mindustry.logic.LExecutor();
        exec.load(asm);
        for(int i = 0; i < exec.instructions.length; i++){
            exec.runOnce();
        }

        Seq<mindustry.logic.LVar> collected = mindustry.world.blocks.logic.LogicBlock.collectDisplayVars(exec);
        Seq<String> names = collected.map(v -> v.name);
        assertEquals("@counter", names.get(0));
        assertTrue(names.contains("count"));
        assertTrue(names.contains("label"));
        assertTrue(names.contains("ratio"));
        assertFalse(names.contains("vault1"));
        assertFalse(names.contains("@unit"));
        for(String name : names){
            assertFalse(name.startsWith("___"));
        }

        // Setting bound unit inserts @unit right after @counter
        exec.unit.objval = UnitTypes.dagger;
        Seq<mindustry.logic.LVar> withUnit = mindustry.world.blocks.logic.LogicBlock.collectDisplayVars(exec);
        assertEquals("@counter", withUnit.get(0).name);
        assertEquals("@unit", withUnit.get(1).name);

        // Name formatting
        assertEquals("", mindustry.world.blocks.logic.LogicBlock.formatDisplayName(null));
        assertEquals("a b", mindustry.world.blocks.logic.LogicBlock.formatDisplayName("a\nb"));
        assertEquals("veryLongVar...", mindustry.world.blocks.logic.LogicBlock.formatDisplayName("veryLongVariableName"));

        // Value formatting
        assertEquals("null", mindustry.world.blocks.logic.LogicBlock.formatDisplayValue(null));

        var numVar = new mindustry.logic.LVar("n");
        numVar.setnum(42.0);
        assertEquals("42", mindustry.world.blocks.logic.LogicBlock.formatDisplayValue(numVar));

        numVar.setnum(-0.0);
        assertEquals("0", mindustry.world.blocks.logic.LogicBlock.formatDisplayValue(numVar));

        numVar.setnum(3.1415926);
        assertEquals("3.1415", mindustry.world.blocks.logic.LogicBlock.formatDisplayValue(numVar));

        numVar.setnum(1e20);
        String largeVal = mindustry.world.blocks.logic.LogicBlock.formatDisplayValue(numVar);
        assertFalse(largeVal.equals(Long.toString(Long.MAX_VALUE)));

        numVar.isobj = false;
        numVar.numval = Double.NaN;
        assertEquals("null", mindustry.world.blocks.logic.LogicBlock.formatDisplayValue(numVar));

        var strVar = new mindustry.logic.LVar("s");
        strVar.setobj("hello\r\nworld");
        assertEquals("hello world", mindustry.world.blocks.logic.LogicBlock.formatDisplayValue(strVar));

        strVar.setobj("abcdefghijklmnopqrstuvwxyz");
        assertEquals("abcdefghijklmno...", mindustry.world.blocks.logic.LogicBlock.formatDisplayValue(strVar));

        // Markup escaping
        assertEquals("", mindustry.world.blocks.logic.LogicBlock.escapeMarkup(null));
        assertEquals("plain", mindustry.world.blocks.logic.LogicBlock.escapeMarkup("plain"));
        assertEquals("[[object]", mindustry.world.blocks.logic.LogicBlock.escapeMarkup("[object]"));
        assertEquals("[[red]hi", mindustry.world.blocks.logic.LogicBlock.escapeMarkup("[red]hi"));

        // Value color
        arc.graphics.Color tmp = new arc.graphics.Color();
        assertEquals(arc.graphics.Color.gray, mindustry.world.blocks.logic.LogicBlock.displayValueColor(null, tmp));
        var nullObj = new mindustry.logic.LVar("u");
        nullObj.setobj(null);
        assertEquals(arc.graphics.Color.gray, mindustry.world.blocks.logic.LogicBlock.displayValueColor(nullObj, tmp));
        numVar.setnum(5);
        assertEquals(arc.graphics.Color.white, mindustry.world.blocks.logic.LogicBlock.displayValueColor(numVar, tmp));
        strVar.setobj("ok");
        assertEquals(mindustry.logic.LogicDialog.typeColor(strVar, new arc.graphics.Color()),
            mindustry.world.blocks.logic.LogicBlock.displayValueColor(strVar, tmp));

        // Settings sync and clamping for max rows and font scale
        try{
            Core.settings.remove("qol.logicvarmaxrows");
            Core.settings.remove("qol.logicvarfontpct");
            ForkQoL.syncFromSettings();
            assertEquals(12, ForkQoL.logicVarMaxRows);
            assertEquals(1.0f, ForkQoL.logicVarFontScale, 1e-5f);

            Core.settings.put("qol.logicvarmaxrows", -5);
            Core.settings.put("qol.logicvarfontpct", 10);
            ForkQoL.syncFromSettings();
            assertEquals(0, ForkQoL.logicVarMaxRows);
            assertEquals(0.5f, ForkQoL.logicVarFontScale, 1e-5f);

            Core.settings.put("qol.logicvarmaxrows", 99);
            Core.settings.put("qol.logicvarfontpct", 300);
            ForkQoL.syncFromSettings();
            assertEquals(40, ForkQoL.logicVarMaxRows);
            assertEquals(1.5f, ForkQoL.logicVarFontScale, 1e-5f);
        }finally{
            Core.settings.remove("qol.logicvarmaxrows");
            Core.settings.remove("qol.logicvarfontpct");
            ForkQoL.syncFromSettings();
        }
    }

    @Test
    void testProcessorControlJumpAndBuildingTracking(){
        var prevState = Vars.state.getState();
        boolean prevEnemyHover = ForkQoL.enemyHoverInfo;
        float prevTime = arc.util.Time.time;
        var prevCamera = Core.camera;

        mindustry.world.Tiles tiles = Vars.world.resize(16, 16);
        Vars.world.beginMapLoad();
        tiles.fill();
        for(int x = 0; x < 16; x++){
            for(int y = 0; y < 16; y++){
                tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
            }
        }
        Vars.world.endMapLoad();
        Vars.state.set(mindustry.core.GameState.State.playing);
        Vars.state.rules.fog = false;
        Vars.state.rules.allowEditWorldProcessors = false;
        if(Vars.player != null) Vars.player.team(Team.sharded);
        ForkQoL.enemyHoverInfo = true;
        if(Core.camera == null){
            Core.camera = new arc.graphics.Camera();
        }

        mindustry.ui.fragments.PlacementFragment fragment = new mindustry.ui.fragments.PlacementFragment();
        try{
            Vars.world.tile(2, 2).setBlock(Blocks.coreShard, Team.sharded);
            Vars.world.tile(4, 4).setBlock(Blocks.microProcessor, Team.sharded);
            Vars.world.tile(6, 4).setBlock(Blocks.duo, Team.sharded);
            Vars.world.tile(10, 4).setBlock(Blocks.microProcessor, Team.crux);
            Vars.world.tile(12, 4).setBlock(Blocks.worldProcessor, Team.sharded);

            var proc = (mindustry.world.blocks.logic.LogicBlock.LogicBuild)Vars.world.tile(4, 4).build;
            var duo = Vars.world.tile(6, 4).build;
            var enemyProc = Vars.world.tile(10, 4).build;
            var worldProc = Vars.world.tile(12, 4).build;

            assertNull(duo.logicController());

            arc.util.Time.time = 100f;
            var targetVar = new mindustry.logic.LVar("b");
            targetVar.setobj(duo);
            var p1 = new mindustry.logic.LVar("p1");
            p1.setnum(5);
            var p2 = new mindustry.logic.LVar("p2");
            p2.setnum(5);
            var p3 = new mindustry.logic.LVar("p3");
            p3.setnum(1);
            var p4 = new mindustry.logic.LVar("p4");
            var ctrlInst = new mindustry.logic.LExecutor.ControlI(mindustry.logic.LAccess.shoot, targetVar, p1, p2, p3, p4);
            proc.links.add(new mindustry.world.blocks.logic.LogicBlock.LogicLink(duo.tileX(), duo.tileY(), "duo1", true));
            ctrlInst.run(proc.executor);

            assertEquals(proc, duo.logicController());

            // Timeout expires when building is enabled
            arc.util.Time.time = 100f + mindustry.ai.types.LogicAI.logicControlTimeout + 10f;
            assertNull(duo.logicController());

            // Still reports controller while disabled by that processor
            var zero = new mindustry.logic.LVar("z");
            zero.setnum(0);
            new mindustry.logic.LExecutor.ControlI(mindustry.logic.LAccess.enabled, targetVar, zero, p2, p3, p4).run(proc.executor);
            arc.util.Time.time += mindustry.ai.types.LogicAI.logicControlTimeout + 10f;
            assertFalse(duo.enabled);
            assertEquals(proc, duo.logicController());

            // Processor focus visibility checks
            assertTrue(mindustry.ui.fragments.PlacementFragment.canFocusProcessor(proc, Team.sharded, true));
            assertFalse(mindustry.ui.fragments.PlacementFragment.canFocusProcessor(worldProc, Team.sharded, true));
            assertTrue(mindustry.ui.fragments.PlacementFragment.canFocusProcessor(enemyProc, Team.sharded, true));
            Vars.state.rules.fog = true;
            assertFalse(mindustry.ui.fragments.PlacementFragment.canFocusProcessor(enemyProc, Team.sharded, true));
            Vars.state.rules.fog = false;

            // Jumping to processor keeps stamped target, pans camera, and highlights processor
            if(Vars.control != null && Vars.control.input != null){
                var unit = UnitTypes.dagger.spawn(Team.sharded, 32f, 32f);
                mindustry.gen.Groups.updatePooling();
                assertFalse(mindustry.ui.fragments.PlacementFragment.isTargetHeaderInteractive(fragment, unit));
                fragment.lockTarget(unit);
                assertTrue(mindustry.ui.fragments.PlacementFragment.isTargetHeaderInteractive(fragment, unit));
                assertFalse(mindustry.ui.fragments.PlacementFragment.isTargetHeaderInteractive(fragment, proc));
                assertTrue(fragment.focusProcessor(proc));
                assertEquals(unit, fragment.lockedTarget());
                assertEquals(proc, fragment.stampSpectatedTarget());
                assertEquals(proc.x, Core.camera.position.x, 0.01f);
                assertEquals(proc.y, Core.camera.position.y, 0.01f);

                // Screenshake offset should not count as moving the camera away from target
                assertFalse(mindustry.ui.fragments.PlacementFragment.isCameraAwayFrom(proc.x + 6f, proc.y - 4f, 6f, -4f, proc.x, proc.y));
                assertTrue(mindustry.ui.fragments.PlacementFragment.isCameraAwayFrom(proc.x + 32f, proc.y, 0f, 0f, proc.x, proc.y));

                // Moving camera away clears processor highlight but keeps unit stamped
                Core.camera.position.add(32f, 0f);
                assertNull(fragment.stampSpectatedTarget());
                assertEquals(unit, fragment.lockedTarget());

                // Clicking stamp body focuses unit again
                fragment.focusLockedTarget();
                assertEquals(unit, fragment.stampSpectatedTarget());
            }
        }finally{
            fragment.clearLock();
            Core.camera = prevCamera;
            arc.util.Time.time = prevTime;
            ForkQoL.enemyHoverInfo = prevEnemyHover;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testUnitShieldBarFormattingAndVisibility(){
        assertEquals("Shield: 0", ConsumeBars.formatShieldBarText("Shield", 0f));
        assertEquals("Shield: 451", ConsumeBars.formatShieldBarText("Shield", 450.2f));
        assertEquals("Shield: 150k", ConsumeBars.formatShieldBarText("Shield", 150000f));
        assertFalse(ConsumeBars.shouldShowUnitShieldBar(null));
        assertFalse(ConsumeBars.hasForceFieldAbility(null));

        var prevState = Vars.state.getState();
        boolean prevNumbers = ForkQoL.buildingHealthBarNumbers;

        mindustry.world.Tiles tiles = Vars.world.resize(8, 8);
        Vars.world.beginMapLoad();
        tiles.fill();
        for(int x = 0; x < 8; x++){
            for(int y = 0; y < 8; y++){
                tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
            }
        }
        Vars.world.endMapLoad();
        Vars.state.set(mindustry.core.GameState.State.playing);

        try{
            Vars.world.tile(2, 2).setBlock(Blocks.coreShard, Team.sharded);
            var dagger = UnitTypes.dagger.spawn(Team.sharded, 24f, 24f);
            var oct = UnitTypes.oct.spawn(Team.sharded, 40f, 40f);
            mindustry.gen.Groups.updatePooling();

            assertFalse(ConsumeBars.hasForceFieldAbility(dagger));
            assertTrue(ConsumeBars.hasForceFieldAbility(oct));

            dagger.shield = 0f;
            assertFalse(ConsumeBars.shouldShowUnitShieldBar(dagger));
            dagger.shield = 0.05f;
            assertFalse(ConsumeBars.shouldShowUnitShieldBar(dagger));
            dagger.shield = 250f;
            assertTrue(ConsumeBars.shouldShowUnitShieldBar(dagger));

            oct.shield = 5000f;
            assertFalse(ConsumeBars.shouldShowUnitShieldBar(oct));

            ForkQoL.buildingHealthBarNumbers = true;
            var nameField = mindustry.ui.Bar.class.getDeclaredField("name");
            nameField.setAccessible(true);

            var shieldBar = ConsumeBars.createUnitShieldBar(dagger);
            shieldBar.act(0f);
            assertEquals("Shield: 250", nameField.get(shieldBar).toString());

            float[] cur = {1200f};
            float[] max = {4000f};
            var abilityBar = ConsumeBars.createAbilityShieldBar(() -> cur[0], () -> max[0]);
            abilityBar.act(0f);
            assertEquals("Shield: 1200/4000", nameField.get(abilityBar).toString());

            ForkQoL.buildingHealthBarNumbers = false;
            abilityBar.act(0f);
            assertEquals(Core.bundle.get("stat.shieldhealth", "Shield Health"), nameField.get(abilityBar).toString());
        }catch(ReflectiveOperationException e){
            throw new RuntimeException(e);
        }finally{
            ForkQoL.buildingHealthBarNumbers = prevNumbers;
            Vars.state.set(prevState);
        }
    }

    @Test
    void testQuickDropInfoHoldAndHideDecorativeBlocks(){
        var prevState = Vars.state.getState();
        boolean prevHide = ForkQoL.hideDecorativeBlocks;
        boolean prevEditor = Vars.state.rules.editor;

        mindustry.world.Tiles tiles = Vars.world.resize(8, 8);
        Vars.world.beginMapLoad();
        tiles.fill();
        for(int x = 0; x < 8; x++){
            for(int y = 0; y < 8; y++){
                tiles.getn(x, y).setFloor(Blocks.stone.asFloor());
            }
        }
        Vars.world.endMapLoad();
        Vars.state.set(mindustry.core.GameState.State.playing);
        Vars.state.rules.editor = false;

        mindustry.ui.fragments.PlacementFragment fragment = new mindustry.ui.fragments.PlacementFragment();
        try{
            assertEquals("fork_qol", mindustry.input.Binding.lockInfo.category);
            assertEquals(arc.input.KeyCode.altLeft, mindustry.input.Binding.lockInfo.value.key);
            assertNull(mindustry.input.Binding.quickLockInfo.category);
            assertTrue(arc.input.KeyBind.all.indexOf(mindustry.input.Binding.quickLockInfo) > arc.input.KeyBind.all.indexOf(mindustry.input.Binding.lockInfo));
            assertEquals(arc.input.KeyCode.mouseRight, mindustry.input.Binding.quickLockInfo.value.key);

            var bundleFile = Core.files.internal("bundles/bundle.properties");
            assertTrue(bundleFile.exists());
            var props = new java.util.Properties();
            try(var reader = bundleFile.reader(4096, "UTF-8")){
                props.load(reader);
            }catch(java.io.IOException e){
                throw new RuntimeException(e);
            }
            assertEquals("Fork QoL", props.getProperty("category.fork_qol.name"));
            assertNotNull(props.getProperty("keybind.lock_info.name"));
            assertNotNull(props.getProperty("keybind.quick_lock_info.name"));

            assertTrue(ForkQoL.isDecorativeBlock(Blocks.boulder));
            assertTrue(ForkQoL.isDecorativeBlock(Blocks.sandBoulder));
            assertTrue(ForkQoL.isDecorativeBlock(Blocks.arkyicBoulder));
            assertTrue(ForkQoL.isDecorativeBlock(Blocks.sporeCluster));
            assertTrue(ForkQoL.isDecorativeBlock(Blocks.purbush));
            assertTrue(ForkQoL.isDecorativeBlock(Blocks.redweed));

            assertFalse(ForkQoL.isDecorativeBlock(Blocks.stoneWall));
            assertFalse(ForkQoL.isDecorativeBlock(Blocks.pine));
            assertFalse(ForkQoL.isDecorativeBlock(Blocks.crystalCluster));
            assertFalse(ForkQoL.isDecorativeBlock(Blocks.duo));
            assertFalse(ForkQoL.isDecorativeBlock(Blocks.air));
            assertFalse(ForkQoL.isDecorativeBlock(null));

            ForkQoL.hideDecorativeBlocks = false;
            assertFalse(ForkQoL.shouldHideDecorativeBlock(Blocks.boulder));

            ForkQoL.hideDecorativeBlocks = true;
            assertTrue(ForkQoL.shouldHideDecorativeBlock(Blocks.boulder));
            assertFalse(ForkQoL.shouldHideDecorativeBlock(Blocks.stoneWall));

            Vars.state.rules.editor = true;
            assertFalse(ForkQoL.shouldHideDecorativeBlock(Blocks.boulder));
            Vars.state.rules.editor = false;

            assertFalse(fragment.tryQuickDropInfoHold());
            Vars.world.tile(3, 3).setBlock(Blocks.duo, Team.sharded);
            var build = Vars.world.tile(3, 3).build;
            var heldField = mindustry.ui.fragments.PlacementFragment.class.getDeclaredField("heldTarget");
            heldField.setAccessible(true);
            heldField.set(fragment, build);

            assertTrue(fragment.isHoldingInfoTarget());
            assertTrue(fragment.tryQuickDropInfoHold());
            assertFalse(fragment.isHoldingInfoTarget());
            assertEquals(build, fragment.lockedTarget());
        }catch(ReflectiveOperationException e){
            throw new RuntimeException(e);
        }finally{
            fragment.clearLock();
            ForkQoL.hideDecorativeBlocks = prevHide;
            Vars.state.rules.editor = prevEditor;
            Vars.state.set(prevState);
        }
    }
}
